package com.example.novaplayer

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

class PortalClient {
    private var stalkerToken: String = ""
    private var resolvedPortalEndpoint: String = ""

    fun verifyAndConnect(portal: PortalProfile): String {
        stalkerToken = ""
        resolvedPortalEndpoint = ""
        return when (portal.type) {
            PortalType.STALKER -> {
                ensureStalkerToken(portal, forceRefresh = true)
                val devParams = buildDeviceIdParams(portal)
                val profileJson = stalkerGet(
                    portal,
                    "type=stb&action=get_profile&hd=1&ver=ImageDescription:0.2.18-r14-pub-250&stb_type=MAG250$devParams"
                )
                val root = JSONObject(profileJson)
                val js = root.optJSONObject("js")
                    ?: throw Exception("Portal rejected MAC or Device ID")
                val msg = js.optString("msg", "")
                if (msg.contains("blocked", true) || msg.contains("denied", true) || msg.contains("not found", true)) {
                    throw Exception("Access denied: $msg")
                }
                val expire = js.optString("expire_billing_date", "")
                    .ifBlank { js.optString("tariff_expired_date", "") }
                if (expire.isNotBlank() && expire != "null" && expire != "0000-00-00 00:00:00") {
                    "Subscription active until $expire"
                } else {
                    "Connected • Stalker Portal"
                }
            }
            PortalType.XTREAM -> {
                val base = normalizeBaseUrl(portal.url)
                val raw = httpGet("$base/player_api.php?username=${enc(portal.username)}&password=${enc(portal.password)}")
                val user = JSONObject(raw).optJSONObject("user_info")
                    ?: throw Exception("Invalid Xtream server response")
                if (user.optInt("auth", 0) != 1) {
                    throw Exception("Invalid username or password")
                }
                val status = user.optString("status", "Active")
                if (!status.equals("Active", true)) {
                    throw Exception("Account status: $status")
                }
                val exp = user.optString("exp_date", "").toLongOrNull()
                if (exp != null && exp > 0) {
                    val date = java.text.SimpleDateFormat("MMM d, yyyy", Locale.US).format(java.util.Date(exp * 1000L))
                    "Subscription active until $date"
                } else {
                    "Connected • Xtream Codes"
                }
            }
            PortalType.M3U -> {
                val items = parseM3u(httpGet(portal.url))
                if (items.isEmpty()) throw Exception("No playable channels found in M3U")
                "Connected • ${items.size} channels"
            }
        }
    }

    fun getCategories(portal: PortalProfile, section: ContentSection): List<CategoryItem> {
        val list = mutableListOf(CategoryItem("ALL", "ALL", section))
        when (portal.type) {
            PortalType.STALKER -> {
                ensureStalkerToken(portal, forceRefresh = false)
                val query = when (section) {
                    ContentSection.LIVE -> "type=itv&action=get_genres"
                    ContentSection.VOD -> "type=vod&action=get_categories"
                    ContentSection.SERIES -> "type=series&action=get_categories"
                }
                val raw = stalkerGet(portal, query)
                val arr = JSONObject(raw).optJSONArray("js") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val id = o.optString("id")
                    val title = o.optString("title").ifBlank { o.optString("alias") }
                    if (id.isNotBlank() && id != "*" && title.isNotBlank()) {
                        list.add(CategoryItem(id, title.uppercase(Locale.US), section))
                    }
                }
            }
            PortalType.XTREAM -> {
                val base = normalizeBaseUrl(portal.url)
                val action = when (section) {
                    ContentSection.LIVE -> "get_live_categories"
                    ContentSection.VOD -> "get_vod_categories"
                    ContentSection.SERIES -> "get_series_categories"
                }
                val raw = httpGet("$base/player_api.php?username=${enc(portal.username)}&password=${enc(portal.password)}&action=$action")
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    list.add(CategoryItem(o.optString("category_id"), o.optString("category_name").uppercase(Locale.US), section))
                }
            }
            PortalType.M3U -> {
                val items = parseM3u(httpGet(portal.url))
                items.map { it.categoryId }.filter { it.isNotBlank() }.distinct().sorted().forEach {
                    list.add(CategoryItem(it, it.uppercase(Locale.US), ContentSection.LIVE))
                }
            }
        }
        return list
    }

    fun getItems(portal: PortalProfile, section: ContentSection, categoryId: String): List<MediaContent> {
        return when (portal.type) {
            PortalType.STALKER -> fetchStalkerItems(portal, section, categoryId)
            PortalType.XTREAM -> fetchXtreamItems(portal, section, categoryId)
            PortalType.M3U -> {
                val all = parseM3u(httpGet(portal.url))
                if (categoryId == "ALL") all else all.filter { it.categoryId.equals(categoryId, true) }
            }
        }
    }

    fun getSeriesEpisodes(portal: PortalProfile, seriesItem: MediaContent): List<MediaContent> {
        if (portal.type == PortalType.XTREAM) {
            val base = normalizeBaseUrl(portal.url)
            val raw = httpGet("$base/player_api.php?username=${enc(portal.username)}&password=${enc(portal.password)}&action=get_series_info&series_id=${seriesItem.id}")
            val episodesObj = JSONObject(raw).optJSONObject("episodes") ?: return emptyList()
            val out = mutableListOf<MediaContent>()
            val keys = episodesObj.keys()
            var idx = 1
            while (keys.hasNext()) {
                val seasonKey = keys.next()
                val arr = episodesObj.optJSONArray(seasonKey) ?: continue
                for (i in 0 until arr.length()) {
                    val ep = arr.getJSONObject(i)
                    val epId = ep.optString("id")
                    val ext = ep.optString("container_extension", "mp4").ifBlank { "mp4" }
                    val title = "S${seasonKey}E${ep.optString("episode_num", "${i + 1}")} • ${ep.optString("title", "Episode")}"
                    val stream = "$base/series/${enc(portal.username)}/${enc(portal.password)}/$epId.$ext"
                    out.add(MediaContent(epId, idx++, title, stream, "", seriesItem.logo, seriesItem.categoryId, ContentSection.SERIES))
                }
            }
            return out
        } else if (portal.type == PortalType.STALKER) {
            ensureStalkerToken(portal, forceRefresh = false)
            val raw = stalkerGet(portal, "type=series&action=get_ordered_list&movie_id=${enc(seriesItem.id)}&p=1")
            val data = JSONObject(raw).optJSONObject("js")?.optJSONArray("data") ?: JSONArray()
            val out = mutableListOf<MediaContent>()
            for (i in 0 until data.length()) {
                val o = data.getJSONObject(i)
                val seriesList = o.optJSONArray("series")
                if (seriesList != null && seriesList.length() > 0) {
                    for (s in 0 until seriesList.length()) {
                        val epNum = seriesList.getInt(s)
                        out.add(
                            MediaContent(
                                id = "${seriesItem.id}_$epNum",
                                number = epNum,
                                name = "${seriesItem.name} - Episode$epNum",
                                streamUrl = "",
                                cmd = o.optString("cmd"),
                                logo = seriesItem.logo,
                                categoryId = seriesItem.categoryId,
                                section = ContentSection.SERIES
                            )
                        )
                    }
                } else {
                    out.add(
                        MediaContent(
                            id = o.optString("id", "$i"),
                            number = i + 1,
                            name = o.optString("name", "Episode ${i + 1}"),
                            streamUrl = "",
                            cmd = o.optString("cmd"),
                            logo = seriesItem.logo,
                            categoryId = seriesItem.categoryId,
                            section = ContentSection.SERIES
                        )
                    )
                }
            }
            return out
        }
        return emptyList()
    }

    fun resolvePlayableUrl(portal: PortalProfile, item: MediaContent): String {
        if (item.streamUrl.startsWith("http://", true) || item.streamUrl.startsWith("https://", true)) {
            if (portal.type != PortalType.STALKER) return item.streamUrl
        }
        if (portal.type == PortalType.STALKER) {
            ensureStalkerToken(portal, forceRefresh = false)
            val typeParam = when (item.section) {
                ContentSection.LIVE -> "itv"
                ContentSection.VOD -> "vod"
                ContentSection.SERIES -> "vod"
            }
            val seriesParam = if (item.section == ContentSection.SERIES) "&series=${item.number}" else ""
            val raw = stalkerGet(portal, "type=$typeParam&action=create_link&cmd=${enc(item.cmd)}$seriesParam")
            val cmdOut = JSONObject(raw).optJSONObject("js")?.optString("cmd", "") ?: ""
            val clean = cmdOut.substringAfter(" ").trim().ifBlank { cmdOut.trim() }
            if (clean.startsWith("http", true)) return clean
            if (item.cmd.startsWith("http", true)) return item.cmd
        }
        return item.streamUrl
    }

    private fun fetchStalkerItems(portal: PortalProfile, section: ContentSection, categoryId: String): List<MediaContent> {
        ensureStalkerToken(portal, forceRefresh = false)
        val out = mutableListOf<MediaContent>()
        val typeParam = when (section) {
            ContentSection.LIVE -> "itv"
            ContentSection.VOD -> "vod"
            ContentSection.SERIES -> "series"
        }
        val catParam = if (categoryId == "ALL") "*" else enc(categoryId)
        for (page in 1..3) {
            val query = if (section == ContentSection.LIVE) {
                "type=itv&action=get_ordered_list&genre=$catParam&p=$page"
            } else {
                "type=$typeParam&action=get_ordered_list&category=$catParam&p=$page"
            }
            val raw = stalkerGet(portal, query)
            val js = JSONObject(raw).optJSONObject("js") ?: break
            val data = js.optJSONArray("data") ?: break
            if (data.length() == 0) break
            for (i in 0 until data.length()) {
                val o = data.getJSONObject(i)
                val logoRaw = o.optString("screenshot_uri")
                    .ifBlank { o.optString("logo") }
                    .ifBlank { o.optString("poster") }
                val logoUrl = resolveImageUrl(portal.url, logoRaw)
                out.add(
                    MediaContent(
                        id = o.optString("id", "${page}_$i"),
                        number = o.optInt("number", out.size + 1),
                        name = o.optString("name", "Item ${out.size + 1}"),
                        streamUrl = "",
                        cmd = o.optString("cmd", ""),
                        logo = logoUrl,
                        categoryId = categoryId,
                        section = section,
                        isSeriesContainer = (section == ContentSection.SERIES)
                    )
                )
            }
            val total = js.optInt("total_items", out.size)
            if (out.size >= total) break
        }
        return out
    }

    private fun resolveImageUrl(portalUrl: String, rawImg: String): String {
        val clean = rawImg.trim()
        if (clean.isBlank() || clean.equals("null", true)) return ""
        if (clean.startsWith("http://", true) || clean.startsWith("https://", true)) return clean
        if (clean.startsWith("//")) return "http:$clean"
        return try {
            val base = normalizeBaseUrl(portalUrl)
            val uri = URI(base)
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            val rootHost = "${uri.scheme ?: "http"}://${uri.host}$portPart"
            if (clean.startsWith("/")) {
                "$rootHost$clean"
            } else {
                "$rootHost/$clean"
            }
        } catch (_: Exception) {
            clean
        }
    }

    private fun fetchXtreamItems(portal: PortalProfile, section: ContentSection, categoryId: String): List<MediaContent> {
        val base = normalizeBaseUrl(portal.url)
        val action = when (section) {
            ContentSection.LIVE -> "get_live_streams"
            ContentSection.VOD -> "get_vod_streams"
            ContentSection.SERIES -> "get_series"
        }
        val catFilter = if (categoryId == "ALL") "" else "&category_id=${enc(categoryId)}"
        val raw = httpGet("$base/player_api.php?username=${enc(portal.username)}&password=${enc(portal.password)}&action=$action$catFilter")
        val arr = JSONArray(raw)
        val out = mutableListOf<MediaContent>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            when (section) {
                ContentSection.LIVE -> {
                    val id = o.optString("stream_id")
                    val url = "$base/live/${enc(portal.username)}/${enc(portal.password)}/$id.ts"
                    out.add(MediaContent(id, o.optInt("num", i + 1), o.optString("name"), url, "", resolveImageUrl(base, o.optString("stream_icon")), categoryId, ContentSection.LIVE))
                }
                ContentSection.VOD -> {
                    val id = o.optString("stream_id")
                    val ext = o.optString("container_extension", "mp4").ifBlank { "mp4" }
                    val url = "$base/movie/${enc(portal.username)}/${enc(portal.password)}/$id.$ext"
                    out.add(MediaContent(id, i + 1, o.optString("name"), url, "", resolveImageUrl(base, o.optString("stream_icon")), categoryId, ContentSection.VOD))
                }
                ContentSection.SERIES -> {
                    val id = o.optString("series_id")
                    out.add(MediaContent(id, i + 1, o.optString("name"), "", "", resolveImageUrl(base, o.optString("cover")), categoryId, ContentSection.SERIES, isSeriesContainer = true))
                }
            }
        }
        return out
    }

    private fun ensureStalkerToken(portal: PortalProfile, forceRefresh: Boolean) {
        if (!forceRefresh && stalkerToken.isNotBlank() && resolvedPortalEndpoint.isNotBlank()) return
        val base = normalizeBaseUrl(portal.url)
        val devParams = buildDeviceIdParams(portal)
        val candidates = if (base.endsWith(".php", true)) {
            listOf(base)
        } else {
            listOf(
                "$base/server/load.php",
                "$base/portal.php",
                "$base/c/server/load.php",
                "$base/c/portal.php",
                "$base/stalker_portal/server/load.php"
            )
        }
        var lastErr = "Portal unreachable or invalid URL"
        for (ep in candidates) {
            try {
                val res = rawRequest("$ep?type=stb&action=handshake&token=$devParams&JsHttpRequest=1-xml", portal.mac, "")
                val tok = JSONObject(res).optJSONObject("js")?.optString("token", "") ?: ""
                if (tok.isNotBlank()) {
                    resolvedPortalEndpoint = ep
                    stalkerToken = tok
                    rawRequest(
                        "$ep?type=stb&action=get_profile&hd=1&ver=ImageDescription:0.2.18-r14-pub-250&stb_type=MAG250$devParams&JsHttpRequest=1-xml",
                        portal.mac,
                        tok
                    )
                    return
                }
            } catch (e: Exception) {
                lastErr = e.localizedMessage ?: lastErr
            }
        }
        throw Exception("Stalker handshake failed: $lastErr")
    }

    private fun buildDeviceIdParams(portal: PortalProfile): String {
        val sb = StringBuilder()
        if (portal.deviceId1.isNotBlank()) sb.append("&device_id=").append(enc(portal.deviceId1.trim()))
        if (portal.deviceId2.isNotBlank()) sb.append("&device_id2=").append(enc(portal.deviceId2.trim()))
        return sb.toString()
    }

    private fun stalkerGet(portal: PortalProfile, query: String): String {
        val ep = resolvedPortalEndpoint.ifBlank { "${normalizeBaseUrl(portal.url)}/server/load.php" }
        val sep = if (ep.contains("?")) "&" else "?"
        return rawRequest("$ep$sep$query&JsHttpRequest=1-xml", portal.mac, stalkerToken)
    }

    private fun rawRequest(fullUrl: String, mac: String, token: String): String {
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3")
            setRequestProperty("X-User-Agent", "Model: MAG250; Link: WiFi")
            if (mac.isNotBlank()) setRequestProperty("Cookie", "mac=${mac.trim().lowercase(Locale.US)}; stb_lang=en; timezone=Asia/Kolkata")
            if (token.isNotBlank()) setRequestProperty("Authorization", "Bearer $token")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw Exception("HTTP $code")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
    }

    private fun httpGet(fullUrl: String): String {
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "IPTVSmartersPro")
        }
        val code = conn.responseCode
        if (code !in 200..299) {
            conn.disconnect()
            throw Exception("HTTP $code")
        }
        return conn.inputStream.bufferedReader().use { it.readText() }.also { conn.disconnect() }
    }

    private fun parseM3u(text: String): List<MediaContent> {
        val out = mutableListOf<MediaContent>()
        var name = ""; var group = ""; var logo = ""
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF", true)) {
                name = line.substringAfter(',', "Channel").trim()
                group = Regex("group-title=\\\"([^\\\"]*)\\\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1) ?: "GENERAL"
                logo = Regex("tvg-logo=\\\"([^\\\"]*)\\\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1) ?: ""
            } else if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                out.add(MediaContent("${out.size + 1}", out.size + 1, name.ifBlank { "Channel ${out.size + 1}" }, line, "", logo, group, ContentSection.LIVE))
                name = ""; group = ""; logo = ""
            }
        }
        return out
    }

    private fun normalizeBaseUrl(url: String): String {
        val u = url.trim().trimEnd('/')
        return if (u.startsWith("http://", true) || u.startsWith("https://", true)) u else "http://$u"
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")
}
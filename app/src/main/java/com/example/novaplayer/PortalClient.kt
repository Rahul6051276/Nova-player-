package com.example.novaplayer

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class ItemSortMeta(
    val addedTimestamp: Long = 0L,
    val popularityScore: Double = 0.0,
    val releaseYear: Int = 0
)

class PortalClient {
    companion object {
        val sortMetaMap = ConcurrentHashMap<String, ItemSortMeta>()

        fun extractYearFromText(text: String): Int {
            val match = Regex("\\b(19\\d{2}|20\\d{2})\\b").find(text)
            return match?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        }
    }

    private var stalkerToken: String = ""
    private var resolvedPortalEndpoint: String = ""
    private var sessionCookie: String = ""
    private var refererUrl: String = ""

    fun getPlaybackHeaders(portal: PortalProfile): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        if (portal.type == PortalType.STALKER) {
            headers["User-Agent"] = "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3"
            headers["X-User-Agent"] = "Model: MAG250; Link: WiFi"
            if (refererUrl.isNotBlank()) {
                headers["Referer"] = refererUrl
            }
            val cookieParts = mutableListOf<String>()
            if (portal.mac.isNotBlank()) {
                cookieParts.add("mac=${portal.mac.trim().lowercase(Locale.US)}")
                cookieParts.add("stb_lang=en")
                cookieParts.add("timezone=Asia/Kolkata")
            }
            if (sessionCookie.isNotBlank()) {
                cookieParts.add(sessionCookie)
            }
            if (cookieParts.isNotEmpty()) {
                headers["Cookie"] = cookieParts.joinToString("; ")
            }
        } else {
            headers["User-Agent"] = "IPTVSmartersPro"
        }
        return headers
    }

    fun verifyAndConnect(portal: PortalProfile): String {
        stalkerToken = ""
        resolvedPortalEndpoint = ""
        sessionCookie = ""
        refererUrl = ""

        return when (portal.type) {
            PortalType.STALKER -> {
                ensureStalkerToken(portal, forceRefresh = true)
                val devParams = buildDeviceIdParams(portal)
                val profileJson = stalkerGet(
                    portal,
                    "type=stb&action=get_profile&hd=1&ver=ImageDescription:0.2.18-r14-pub-250&num_banks=2&sn=${generateSerial(portal.mac)}&stb_type=MAG250&image_version=218&video_out=hdmi&device_id=${enc(portal.deviceId1)}&device_id2=${enc(portal.deviceId2)}&auth_second_step=1$devParams"
                )
                val root = parseJsonObjectSafe(profileJson)
                val js = root.optJSONObject("js")
                    ?: throw Exception("Portal rejected MAC or Device ID")
                val msg = js.optString("msg", "")
                if (msg.contains("blocked", true) || msg.contains("denied", true) || msg.contains("not found", true)) {
                    throw Exception("Access denied: $msg")
                }
                val expire = js.optString("expire_billing_date", "")
                    .ifBlank { js.optString("tariff_expired_date", "") }
                    .ifBlank { js.optString("end_date", "") }
                if (expire.isNotBlank() && expire != "null" && expire != "0000-00-00 00:00:00") {
                    "Subscription active until $expire"
                } else {
                    "Connected • Stalker Portal"
                }
            }
            PortalType.XTREAM -> {
                val base = normalizeBaseUrl(portal.url)
                val raw = httpGet("$base/player_api.php?username=${enc(portal.username)}&password=${enc(portal.password)}")
                val user = parseJsonObjectSafe(raw).optJSONObject("user_info")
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
                    val date = SimpleDateFormat("MMM d, yyyy", Locale.US).format(java.util.Date(exp * 1000L))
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
                val arr = parseJsonObjectSafe(raw).optJSONArray("js") ?: JSONArray()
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
                val arr = JSONArray(raw.trim())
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
            val episodesObj = parseJsonObjectSafe(raw).optJSONObject("episodes") ?: return emptyList()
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
                    val addedTs = ep.optString("added").toLongOrNull() ?: epId.toLongOrNull() ?: 0L
                    sortMetaMap["${ContentSection.SERIES}_$epId"] = ItemSortMeta(addedTimestamp = addedTs)
                    out.add(MediaContent(epId, idx++, title, stream, "", seriesItem.logo, seriesItem.categoryId, ContentSection.SERIES))
                }
            }
            return out
        } else if (portal.type == PortalType.STALKER) {
            ensureStalkerToken(portal, forceRefresh = false)
            val raw = stalkerGet(portal, "type=series&action=get_ordered_list&movie_id=${enc(seriesItem.id)}&p=1")
            val data = parseJsonObjectSafe(raw).optJSONObject("js")?.optJSONArray("data") ?: JSONArray()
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
                                name = "${seriesItem.name} - Episode $epNum",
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

    fun resolvePlayableUrl(portal: PortalProfile, item: MediaContent, forceNewToken: Boolean = false): String {
        if (item.streamUrl.startsWith("http://", true) || item.streamUrl.startsWith("https://", true)) {
            if (portal.type != PortalType.STALKER) return item.streamUrl
        }
        if (portal.type == PortalType.STALKER) {
            ensureStalkerToken(portal, forceRefresh = forceNewToken)
            val typeParam = when (item.section) {
                ContentSection.LIVE -> "itv"
                ContentSection.VOD -> "vod"
                ContentSection.SERIES -> "vod"
            }
            val seriesParam = if (item.section == ContentSection.SERIES) "&series=${item.number}" else ""
            val raw = stalkerGet(portal, "type=$typeParam&action=create_link&cmd=${enc(item.cmd)}$seriesParam")
            val cmdOut = parseJsonObjectSafe(raw).optJSONObject("js")?.optString("cmd", "") ?: ""
            val cleanedUrl = extractStreamUrl(cmdOut)
            if (cleanedUrl.isNotBlank()) return cleanedUrl

            val fallbackUrl = extractStreamUrl(item.cmd)
            if (fallbackUrl.isNotBlank()) return fallbackUrl
        }
        return item.streamUrl
    }

    private fun extractStreamUrl(rawCmd: String): String {
        val trimmed = rawCmd.trim()
        if (trimmed.isBlank()) return ""
        val httpIdx = trimmed.indexOf("http://", ignoreCase = true)
        val httpsIdx = trimmed.indexOf("https://", ignoreCase = true)
        val start = listOf(httpIdx, httpsIdx).filter { it >= 0 }.minOrNull() ?: return ""
        return trimmed.substring(start).substringBefore(" ").trim()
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
        for (page in 1..4) {
            val query = if (section == ContentSection.LIVE) {
                "type=itv&action=get_ordered_list&genre=$catParam&p=$page"
            } else {
                "type=$typeParam&action=get_ordered_list&category=$catParam&p=$page"
            }
            val raw = stalkerGet(portal, query)
            val js = parseJsonObjectSafe(raw).optJSONObject("js") ?: break
            val data = js.optJSONArray("data") ?: break
            if (data.length() == 0) break
            for (i in 0 until data.length()) {
                val o = data.getJSONObject(i)
                val itemId = o.optString("id", "${page}_$i")
                val itemName = o.optString("name", "Item ${out.size + 1}")
                val logoRaw = o.optString("screenshot_uri")
                    .ifBlank { o.optString("logo") }
                    .ifBlank { o.optString("poster") }
                val logoUrl = resolveImageUrl(portal.url, logoRaw)

                val addedStr = o.optString("added").ifBlank { o.optString("last_modified") }
                val addedTs = parseDateToMillis(addedStr).takeIf { it > 0L }
                    ?: itemId.filter { it.isDigit() }.toLongOrNull()
                    ?: 0L

                val ratingImdb = o.optString("rating_imdb").toDoubleOrNull() ?: 0.0
                val ratingKino = o.optString("rating_kinopoisk").toDoubleOrNull() ?: 0.0
                val viewsCount = o.optString("count").toDoubleOrNull() ?: 0.0
                val favBonus = if (o.optInt("fav", 0) == 1) 5.0 else 0.0
                val popScore = maxOf(ratingImdb, ratingKino) * 10.0 + viewsCount + favBonus

                val yearVal = o.optString("year").filter { it.isDigit() }.take(4).toIntOrNull()
                    ?: extractYearFromText(itemName)

                sortMetaMap["${section}_$itemId"] = ItemSortMeta(
                    addedTimestamp = addedTs,
                    popularityScore = popScore,
                    releaseYear = yearVal
                )

                out.add(
                    MediaContent(
                        id = itemId,
                        number = o.optInt("number", out.size + 1),
                        name = itemName,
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

    private fun parseDateToMillis(raw: String): Long {
        val clean = raw.trim()
        if (clean.isBlank() || clean == "null" || clean == "0000-00-00 00:00:00") return 0L
        clean.toLongOrNull()?.let { num ->
            return if (num < 10_000_000_000L) num * 1000L else num
        }
        val formats = listOf("yyyy-MM-dd HH:mm:ss", "yyyy-MM-dd", "dd-MM-yyyy")
        for (fmt in formats) {
            try {
                val parsed = SimpleDateFormat(fmt, Locale.US).parse(clean)
                if (parsed != null) return parsed.time
            } catch (_: Exception) {
            }
        }
        return 0L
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
            if (clean.startsWith("/")) "$rootHost$clean" else "$rootHost/$clean"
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
        val arr = JSONArray(raw.trim())
        val out = mutableListOf<MediaContent>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            when (section) {
                ContentSection.LIVE -> {
                    val id = o.optString("stream_id")
                    val name = o.optString("name")
                    val url = "$base/live/${enc(portal.username)}/${enc(portal.password)}/$id.ts"
                    val addedTs = parseDateToMillis(o.optString("added")).takeIf { it > 0L } ?: (id.toLongOrNull() ?: 0L)
                    sortMetaMap["${ContentSection.LIVE}_$id"] = ItemSortMeta(addedTimestamp = addedTs)
                    out.add(MediaContent(id, o.optInt("num", i + 1), name, url, "", resolveImageUrl(base, o.optString("stream_icon")), categoryId, ContentSection.LIVE))
                }
                ContentSection.VOD -> {
                    val id = o.optString("stream_id")
                    val name = o.optString("name")
                    val ext = o.optString("container_extension", "mp4").ifBlank { "mp4" }
                    val url = "$base/movie/${enc(portal.username)}/${enc(portal.password)}/$id.$ext"
                    val addedTs = parseDateToMillis(o.optString("added")).takeIf { it > 0L } ?: (id.toLongOrNull() ?: 0L)
                    val rating = o.optString("rating").toDoubleOrNull()
                        ?: o.optString("rating_5based").toDoubleOrNull()?.times(2.0)
                        ?: 0.0
                    val yearVal = extractYearFromText(name)
                    sortMetaMap["${ContentSection.VOD}_$id"] = ItemSortMeta(
                        addedTimestamp = addedTs,
                        popularityScore = rating * 10.0,
                        releaseYear = yearVal
                    )
                    out.add(MediaContent(id, i + 1, name, url, "", resolveImageUrl(base, o.optString("stream_icon")), categoryId, ContentSection.VOD))
                }
                ContentSection.SERIES -> {
                    val id = o.optString("series_id")
                    val name = o.optString("name")
                    val addedTs = parseDateToMillis(o.optString("last_modified")).takeIf { it > 0L } ?: (id.toLongOrNull() ?: 0L)
                    val rating = o.optString("rating").toDoubleOrNull()
                        ?: o.optString("rating_5based").toDoubleOrNull()?.times(2.0)
                        ?: 0.0
                    val yearVal = o.optString("releaseDate").filter { it.isDigit() }.take(4).toIntOrNull()
                        ?: extractYearFromText(name)
                    sortMetaMap["${ContentSection.SERIES}_$id"] = ItemSortMeta(
                        addedTimestamp = addedTs,
                        popularityScore = rating * 10.0,
                        releaseYear = yearVal
                    )
                    out.add(MediaContent(id, i + 1, name, "", "", resolveImageUrl(base, o.optString("cover")), categoryId, ContentSection.SERIES, isSeriesContainer = true))
                }
            }
        }
        return out
    }

    private fun buildStalkerEndpointCandidates(rawUrl: String): List<String> {
        val clean = normalizeBaseUrl(rawUrl)
        val list = LinkedHashSet<String>()

        if (clean.endsWith(".php", true)) {
            list.add(clean)
        }

        val parentBase = clean
            .replace(Regex("/c$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("/portal\\.php$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("/server/load\\.php$", RegexOption.IGNORE_CASE), "")
            .trimEnd('/')

        val rootHost = try {
            val uri = URI(parentBase)
            val portPart = if (uri.port != -1) ":${uri.port}" else ""
            "${uri.scheme ?: "http"}://${uri.host}$portPart"
        } catch (_: Exception) {
            parentBase
        }

        list.add("$parentBase/server/load.php")
        list.add("$parentBase/portal.php")
        list.add("$parentBase/stalker_portal/server/load.php")
        list.add("$parentBase/c/server/load.php")
        list.add("$parentBase/c/portal.php")
        list.add("$rootHost/stalker_portal/server/load.php")
        list.add("$rootHost/server/load.php")
        list.add("$rootHost/portal.php")
        list.add("$rootHost/c/portal.php")

        return list.toList()
    }

    private fun ensureStalkerToken(portal: PortalProfile, forceRefresh: Boolean) {
        if (!forceRefresh && stalkerToken.isNotBlank() && resolvedPortalEndpoint.isNotBlank()) return

        val cleanInput = normalizeBaseUrl(portal.url)
        refererUrl = if (cleanInput.endsWith("/c", true)) "$cleanInput/" else "$cleanInput/c/"

        val devParams = buildDeviceIdParams(portal)
        val sn = generateSerial(portal.mac)
        val candidates = if (!forceRefresh && resolvedPortalEndpoint.isNotBlank()) {
            listOf(resolvedPortalEndpoint) + buildStalkerEndpointCandidates(portal.url)
        } else {
            buildStalkerEndpointCandidates(portal.url)
        }.distinct()

        var lastErr = "Portal unreachable or invalid URL"

        for (ep in candidates) {
            try {
                sessionCookie = ""
                val sep = if (ep.contains("?")) "&" else "?"
                val handshakeUrl = "${ep}${sep}type=stb&action=handshake&token=&prehash=&JsHttpRequest=1-xml"
                val res = rawRequest(handshakeUrl, portal.mac, "")
                val tok = parseJsonObjectSafe(res).optJSONObject("js")?.optString("token", "") ?: ""
                if (tok.isNotBlank()) {
                    resolvedPortalEndpoint = ep
                    stalkerToken = tok
                    rawRequest(
                        "${ep}${sep}type=stb&action=get_profile&hd=1&ver=ImageDescription:0.2.18-r14-pub-250&num_banks=2&sn=$sn&stb_type=MAG250&image_version=218&video_out=hdmi&device_id=${enc(portal.deviceId1)}&device_id2=${enc(portal.deviceId2)}&auth_second_step=1$devParams&JsHttpRequest=1-xml",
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

    private fun generateSerial(mac: String): String {
        return try {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(mac.trim().uppercase(Locale.US).toByteArray())
            digest.joinToString("") { "%02X".format(it) }.take(13)
        } catch (_: Exception) {
            "0000000000000"
        }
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
        val firstRes = rawRequest("$ep$sep$query&JsHttpRequest=1-xml", portal.mac, stalkerToken)

        if (isAuthErrorResponse(firstRes)) {
            ensureStalkerToken(portal, forceRefresh = true)
            val refreshedEp = resolvedPortalEndpoint.ifBlank { ep }
            val refreshedSep = if (refreshedEp.contains("?")) "&" else "?"
            val retryRes = rawRequest("$refreshedEp$refreshedSep$query&JsHttpRequest=1-xml", portal.mac, stalkerToken)
            if (isAuthErrorResponse(retryRes)) {
                throw Exception("Portal session expired or MAC blocked by server")
            }
            return retryRes
        }
        return firstRes
    }

    private fun isAuthErrorResponse(raw: String): Boolean {
        val t = raw.trim().removePrefix("\uFEFF")
        return !t.startsWith("{") && (
            t.contains("Authorization failed", ignoreCase = true) ||
            t.contains("Access denied", ignoreCase = true) ||
            t.contains("Unauthorized", ignoreCase = true)
        )
    }

    private fun rawRequest(fullUrl: String, mac: String, token: String): String {
        val conn = (URL(fullUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3")
            setRequestProperty("X-User-Agent", "Model: MAG250; Link: WiFi")
            if (refererUrl.isNotBlank()) setRequestProperty("Referer", refererUrl)

            val cookieParts = mutableListOf<String>()
            if (mac.isNotBlank()) {
                cookieParts.add("mac=${mac.trim().lowercase(Locale.US)}")
                cookieParts.add("stb_lang=en")
                cookieParts.add("timezone=Asia/Kolkata")
            }
            if (sessionCookie.isNotBlank()) {
                cookieParts.add(sessionCookie)
            }
            if (cookieParts.isNotEmpty()) {
                setRequestProperty("Cookie", cookieParts.joinToString("; "))
            }
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }

        val code = conn.responseCode
        val setCookies = conn.headerFields["Set-Cookie"]
        if (!setCookies.isNullOrEmpty()) {
            val phpSess = setCookies.firstOrNull { it.contains("PHPSESSID", true) }
            if (phpSess != null) {
                sessionCookie = phpSess.substringBefore(";").trim()
            }
        }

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

    private fun parseJsonObjectSafe(raw: String): JSONObject {
        val cleaned = raw.trim().removePrefix("\uFEFF")
        val idx = cleaned.indexOf('{')
        if (idx < 0) {
            val snippet = cleaned.take(80).ifBlank { "Empty response" }
            throw Exception("Server returned non-JSON: $snippet")
        }
        return JSONObject(cleaned.substring(idx))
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
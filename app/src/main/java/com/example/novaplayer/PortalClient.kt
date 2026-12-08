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
    private val cookieJar = LinkedHashMap<String, String>()
    private var refererUrl: String = ""
    private var useUpperMacCookie: Boolean = true
    private var activeStbModel: String = "MAG250"
    private var activeSerial: String = ""
    private var resolvedDev1: String = ""
    private var resolvedDev2: String = ""

    fun getPlaybackHeaders(portal: PortalProfile): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        if (portal.type == PortalType.STALKER) {
            headers["User-Agent"] = buildMagUserAgent(activeStbModel)
            headers["X-User-Agent"] = "Model: $activeStbModel; Link: WiFi"
            headers["Accept"] = "*/*"
            if (refererUrl.isNotBlank()) {
                headers["Referer"] = refererUrl
            }
            val cookieStr = buildCookieHeader(portal.mac)
            if (cookieStr.isNotBlank()) {
                headers["Cookie"] = cookieStr
            }
        } else {
            headers["User-Agent"] = "IPTVSmartersPro"
            headers["Accept"] = "*/*"
        }
        return headers
    }

    fun verifyAndConnect(portal: PortalProfile): String {
        stalkerToken = ""
        resolvedPortalEndpoint = ""
        cookieJar.clear()
        refererUrl = ""

        return when (portal.type) {
            PortalType.STALKER -> {
                ensureStalkerToken(portal, forceRefresh = true)
                var expiryText = ""

                // Step 1: Try standard get_profile
                try {
                    val profileJson = stalkerGet(portal, buildGetProfileQuery(portal))
                    val js = parseJsonObjectSafe(profileJson).optJSONObject("js")
                    if (js != null) {
                        val msg = js.optString("msg", "")
                        if (msg.contains("blocked", true) || msg.contains("denied", true) || msg.contains("not found", true)) {
                            throw Exception("Access denied: $msg")
                        }
                        expiryText = js.optString("expire_billing_date", "")
                            .ifBlank { js.optString("tariff_expired_date", "") }
                            .ifBlank { js.optString("end_date", "") }
                    }
                } catch (e: Exception) {
                    if (e.message?.startsWith("Access denied") == true) throw e
                }

                // Step 2: Fallback / supplement with account_info get_main_info
                if (expiryText.isBlank()) {
                    try {
                        val infoJson = stalkerGet(portal, "type=account_info&action=get_main_info")
                        val js = parseJsonObjectSafe(infoJson).optJSONObject("js")
                        if (js != null) {
                            expiryText = js.optString("phone", "")
                                .ifBlank { js.optString("expire_billing_date", "") }
                                .ifBlank { js.optString("end_date", "") }
                        }
                    } catch (_: Exception) {
                    }
                }

                if (expiryText.isNotBlank() && expiryText != "null" && expiryText != "0000-00-00 00:00:00") {
                    "Active • $expiryText"
                } else {
                    "Connected • Stalker ($activeStbModel)"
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
                val queries = when (section) {
                    ContentSection.LIVE -> listOf("type=itv&action=get_genres", "type=itv&action=get_all_channels")
                    ContentSection.VOD -> listOf("type=vod&action=get_categories")
                    ContentSection.SERIES -> listOf("type=series&action=get_categories", "type=vod&action=get_categories")
                }
                for (q in queries) {
                    try {
                        val raw = stalkerGet(portal, q)
                        val arr = parseJsonObjectSafe(raw).optJSONArray("js") ?: continue
                        for (i in 0 until arr.length()) {
                            val o = arr.optJSONObject(i) ?: continue
                            val id = o.optString("id")
                            val title = o.optString("title").ifBlank { o.optString("alias") }
                            if (id.isNotBlank() && id != "*" && title.isNotBlank() && list.none { it.id == id }) {
                                list.add(CategoryItem(id, title.uppercase(Locale.US), section))
                            }
                        }
                        if (list.size > 1) break
                    } catch (_: Exception) {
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
        val seenIds = HashSet<String>()
        val typeParam = when (section) {
            ContentSection.LIVE -> "itv"
            ContentSection.VOD -> "vod"
            ContentSection.SERIES -> "series"
        }
        val catParam = if (categoryId == "ALL") "*" else enc(categoryId)

        // Support both 1-indexed and 0-indexed Stalker servers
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
            var addedThisPage = 0
            for (i in 0 until data.length()) {
                val o = data.getJSONObject(i)
                val itemId = o.optString("id", "${page}_$i")
                if (!seenIds.add(itemId)) continue
                addedThisPage++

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
            if (addedThisPage == 0) break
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

        val bases = listOf(parentBase, rootHost).distinct()
        for (b in bases) {
            list.add("$b/server/load.php")
            list.add("$b/portal.php")
            list.add("$b/stalker_portal/server/load.php")
            list.add("$b/c/server/load.php")
            list.add("$b/c/portal.php")
        }

        // Also add HTTPS fallback if HTTP fails
        val snapshot = list.toList()
        for (ep in snapshot) {
            if (ep.startsWith("http://", true)) {
                list.add("https://" + ep.substring(7))
            }
        }

        return list.toList()
    }

    private fun warmupPortalSession(portalPageUrl: String, mac: String) {
        try {
            val conn = (URL(portalPageUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", buildMagUserAgent(activeStbModel))
                setRequestProperty("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                setRequestProperty("Cookie", buildCookieHeader(mac))
            }
            conn.responseCode
            captureCookies(conn)
            conn.disconnect()
        } catch (_: Exception) {
        }
    }

    private fun ensureStalkerToken(portal: PortalProfile, forceRefresh: Boolean) {
        if (!forceRefresh && stalkerToken.isNotBlank() && resolvedPortalEndpoint.isNotBlank()) return

        val cleanInput = normalizeBaseUrl(portal.url)
        refererUrl = if (cleanInput.endsWith("/c", true)) "$cleanInput/" else "$cleanInput/c/"

        val macUpper = portal.mac.trim().uppercase(Locale.US)
        activeSerial = generateSerial(macUpper)

        // Smart Device ID resolution: if user entered 1 combined 64-char ID in Device ID 1, mirror to Device ID 2
        val rawD1 = portal.deviceId1.trim()
        val rawD2 = portal.deviceId2.trim()
        resolvedDev1 = rawD1
        resolvedDev2 = if (rawD2.isBlank() && rawD1.length >= 32) rawD1 else rawD2

        val candidates = if (!forceRefresh && resolvedPortalEndpoint.isNotBlank()) {
            listOf(resolvedPortalEndpoint) + buildStalkerEndpointCandidates(portal.url)
        } else {
            buildStalkerEndpointCandidates(portal.url)
        }.distinct()

        var lastErr = "Portal unreachable or invalid URL"
        val prehashMac = sha1Hex(macUpper)
        val prehashVariants = listOf("", "0", prehashMac)
        val profilesToTry = listOf(
            Pair("MAG250", true),
            Pair("MAG270", true),
            Pair("MAG254", true),
            Pair("MAG250", false)
        )

        for ((stbModel, upperMac) in profilesToTry) {
            activeStbModel = stbModel
            useUpperMacCookie = upperMac
            cookieJar.clear()
            warmupPortalSession(refererUrl, portal.mac)

            for (ep in candidates) {
                val sep = if (ep.contains("?")) "&" else "?"
                for (ph in prehashVariants) {
                    try {
                        val handshakeUrl = "${ep}${sep}type=stb&action=handshake&token=&prehash=$ph&JsHttpRequest=1-xml"
                        val res = rawRequest(handshakeUrl, portal.mac, "")
                        val tok = parseJsonObjectSafe(res).optJSONObject("js")?.optString("token", "") ?: ""
                        if (tok.isNotBlank()) {
                            resolvedPortalEndpoint = ep
                            stalkerToken = tok
                            try {
                                rawRequest(
                                    "${ep}${sep}${buildGetProfileQuery(portal)}&JsHttpRequest=1-xml",
                                    portal.mac,
                                    tok
                                )
                            } catch (_: Exception) {
                                // Retry profile without mirrored Device ID 2 in case server requires blank dev2
                                resolvedDev2 = rawD2
                                try {
                                    rawRequest(
                                        "${ep}${sep}${buildGetProfileQuery(portal)}&JsHttpRequest=1-xml",
                                        portal.mac,
                                        tok
                                    )
                                } catch (_: Exception) {
                                }
                            }
                            return
                        }
                    } catch (e: Exception) {
                        lastErr = e.localizedMessage ?: lastErr
                    }
                }
            }
        }
        throw Exception("Stalker handshake failed: $lastErr")
    }

    private fun buildGetProfileQuery(portal: PortalProfile): String {
        val macUpper = portal.mac.trim().uppercase(Locale.US)
        val sn = activeSerial.ifBlank { generateSerial(macUpper) }
        val sig = generateSignature(macUpper, sn, resolvedDev1, resolvedDev2)

        val metricsObj = JSONObject().apply {
            put("mac", macUpper)
            put("sn", sn)
            put("model", activeStbModel)
            put("type", "STB")
            put("uid", resolvedDev1)
            put("random", "")
        }

        val sb = StringBuilder()
        sb.append("type=stb&action=get_profile&hd=1")
        sb.append("&ver=").append(enc("ImageDescription: 0.2.18-r14-pub-250; ImageDate: Fri Jan 15 15:20:44 EET 2016; PORTAL version: 5.1.0; API Version: JS API version: 328; STB API version: 134; Player Engine version: 0x566"))
        sb.append("&num_banks=2")
        sb.append("&sn=").append(enc(sn))
        sb.append("&stb_type=").append(activeStbModel)
        sb.append("&image_version=218")
        sb.append("&video_out=hdmi")
        sb.append("&device_id=").append(enc(resolvedDev1))
        sb.append("&device_id2=").append(enc(resolvedDev2))
        sb.append("&signature=").append(enc(sig))
        sb.append("&auth_second_step=1")
        sb.append("&hw_version=1.7-BD-00")
        sb.append("&not_valid_token=0")
        sb.append("&metrics=").append(enc(metricsObj.toString()))
        return sb.toString()
    }

    private fun generateSerial(macUpper: String): String {
        return try {
            val md = MessageDigest.getInstance("MD5")
            val digest = md.digest(macUpper.toByteArray())
            digest.joinToString("") { "%02X".format(it) }.take(13)
        } catch (_: Exception) {
            "0000000000000"
        }
    }

    private fun sha1Hex(input: String): String {
        return try {
            val md = MessageDigest.getInstance("SHA-1")
            val digest = md.digest(input.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            "0"
        }
    }

    private fun generateSignature(macUpper: String, sn: String, dev1: String, dev2: String): String {
        if (dev1.isBlank() && dev2.isBlank()) return ""
        return try {
            val md = MessageDigest.getInstance("SHA-256")
            val payload = "$macUpper$sn$dev1$dev2"
            val digest = md.digest(payload.toByteArray())
            digest.joinToString("") { "%02X".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    private fun buildMagUserAgent(model: String): String {
        return "Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) $model stbapp ver: 2 rev: 250 Safari/533.3"
    }

    private fun buildCookieHeader(mac: String): String {
        val parts = LinkedHashMap<String, String>()
        if (mac.isNotBlank()) {
            val macFormatted = if (useUpperMacCookie) mac.trim().uppercase(Locale.US) else mac.trim().lowercase(Locale.US)
            parts["mac"] = macFormatted
            if (activeSerial.isNotBlank()) parts["sn"] = activeSerial
            parts["stb_lang"] = "en"
            parts["timezone"] = "Asia/Kolkata"
        }
        parts.putAll(cookieJar)
        return parts.entries.joinToString("; ") { "${it.key}=${it.value}" }
    }

    private fun captureCookies(conn: HttpURLConnection) {
        val setCookies = conn.headerFields["Set-Cookie"] ?: return
        for (rawCookie in setCookies) {
            val pair = rawCookie.substringBefore(";").trim()
            val eqIdx = pair.indexOf('=')
            if (eqIdx > 0) {
                val k = pair.substring(0, eqIdx).trim()
                val v = pair.substring(eqIdx + 1).trim()
                if (k.isNotBlank() && v.isNotBlank() && !v.equals("deleted", true)) {
                    cookieJar[k] = v
                }
            }
        }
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
            connectTimeout = 9000
            readTimeout = 14000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", buildMagUserAgent(activeStbModel))
            setRequestProperty("X-User-Agent", "Model: $activeStbModel; Link: WiFi")
            setRequestProperty("Accept", "*/*")
            setRequestProperty("Accept-Language", "en-US,en;q=0.9")
            setRequestProperty("Connection", "Keep-Alive")
            if (refererUrl.isNotBlank()) setRequestProperty("Referer", refererUrl)

            val cookieStr = buildCookieHeader(mac)
            if (cookieStr.isNotBlank()) {
                setRequestProperty("Cookie", cookieStr)
            }
            if (token.isNotBlank()) {
                setRequestProperty("Authorization", "Bearer $token")
            }
        }

        val code = conn.responseCode
        captureCookies(conn)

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
            setRequestProperty("Accept", "*/*")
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
package com.example.novaplayer

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

enum class PortalType { STALKER, XTREAM, M3U }
enum class ContentSection { LIVE, VOD, SERIES }

data class PortalProfile(
    val id: String,
    val name: String,
    val type: PortalType,
    val url: String,
    val mac: String = "",
    val deviceId1: String = "",
    val deviceId2: String = "",
    val username: String = "",
    val password: String = "",
    val expiry: String = "Active"
)

data class CategoryItem(
    val id: String,
    val title: String,
    val section: ContentSection
)

data class MediaContent(
    val id: String,
    val number: Int,
    val name: String,
    val streamUrl: String,
    val cmd: String = "",
    val logo: String = "",
    val categoryId: String = "",
    val section: ContentSection = ContentSection.LIVE,
    val isSeriesContainer: Boolean = false
)

class AppStore(context: Context) {
    private val prefs = context.getSharedPreferences("nova_stb_v2", Context.MODE_PRIVATE)

    var useVlcPlayer: Boolean
        get() = prefs.getBoolean("use_vlc", false)
        set(v) = prefs.edit().putBoolean("use_vlc", v).apply()

    var autoNextEpisode: Boolean
        get() = prefs.getBoolean("auto_next", true)
        set(v) = prefs.edit().putBoolean("auto_next", v).apply()

    var trackHistory: Boolean
        get() = prefs.getBoolean("track_history", true)
        set(v) {
            prefs.edit().putBoolean("track_history", v).apply()
            if (!v) prefs.edit().remove("continue_watching").apply()
        }

    var isGridView: Boolean
        get() = prefs.getBoolean("is_grid", false)
        set(v) = prefs.edit().putBoolean("is_grid", v).apply()

    fun getPortals(): MutableList<PortalProfile> {
        val raw = prefs.getString("portals", "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<PortalProfile>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                PortalProfile(
                    id = o.getString("id"),
                    name = o.getString("name"),
                    type = PortalType.valueOf(o.getString("type")),
                    url = o.getString("url"),
                    mac = o.optString("mac", ""),
                    deviceId1 = o.optString("deviceId1", ""),
                    deviceId2 = o.optString("deviceId2", ""),
                    username = o.optString("username", ""),
                    password = o.optString("password", ""),
                    expiry = o.optString("expiry", "Active")
                )
            )
        }
        return list
    }

    fun savePortals(list: List<PortalProfile>) {
        val arr = JSONArray()
        list.forEach { p ->
            arr.put(JSONObject().apply {
                put("id", p.id)
                put("name", p.name)
                put("type", p.type.name)
                put("url", p.url)
                put("mac", p.mac)
                put("deviceId1", p.deviceId1)
                put("deviceId2", p.deviceId2)
                put("username", p.username)
                put("password", p.password)
                put("expiry", p.expiry)
            })
        }
        prefs.edit().putString("portals", arr.toString()).apply()
    }

    fun getSelectedCategoryIds(portalId: String, section: ContentSection): Set<String>? {
        val key = "cat_filter_${portalId}_${section.name}"
        if (!prefs.contains(key)) return null
        val raw = prefs.getString(key, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val set = mutableSetOf<String>()
        for (i in 0 until arr.length()) set.add(arr.getString(i))
        return set
    }

    fun saveSelectedCategoryIds(portalId: String, section: ContentSection, ids: Set<String>?) {
        val key = "cat_filter_${portalId}_${section.name}"
        if (ids == null) {
            prefs.edit().remove(key).apply()
        } else {
            val arr = JSONArray()
            ids.forEach { arr.put(it) }
            prefs.edit().putString(key, arr.toString()).apply()
        }
    }

    fun getFavorites(portalId: String): MutableList<MediaContent> = readMediaList("fav_$portalId")

    fun toggleFavorite(portalId: String, item: MediaContent): Boolean {
        val list = getFavorites(portalId)
        val idx = list.indexOfFirst { it.id == item.id && it.section == item.section }
        val added = if (idx >= 0) {
            list.removeAt(idx); false
        } else {
            list.add(0, item); true
        }
        writeMediaList("fav_$portalId", list)
        return added
    }

    fun isFavorite(portalId: String, item: MediaContent): Boolean =
        getFavorites(portalId).any { it.id == item.id && it.section == item.section }

    fun getContinueWatching(portalId: String): MutableList<MediaContent> =
        if (!trackHistory) mutableListOf() else readMediaList("cw_$portalId")

    fun addContinueWatching(portalId: String, item: MediaContent) {
        if (!trackHistory) return
        val list = readMediaList("cw_$portalId")
        list.removeAll { it.id == item.id && it.section == item.section }
        list.add(0, item)
        if (list.size > 30) list.subList(30, list.size).clear()
        writeMediaList("cw_$portalId", list)
    }

    private fun readMediaList(key: String): MutableList<MediaContent> {
        val raw = prefs.getString(key, "[]") ?: "[]"
        val arr = JSONArray(raw)
        val list = mutableListOf<MediaContent>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            list.add(
                MediaContent(
                    id = o.getString("id"),
                    number = o.optInt("number", i + 1),
                    name = o.getString("name"),
                    streamUrl = o.optString("streamUrl", ""),
                    cmd = o.optString("cmd", ""),
                    logo = o.optString("logo", ""),
                    categoryId = o.optString("categoryId", ""),
                    section = ContentSection.valueOf(o.optString("section", "LIVE")),
                    isSeriesContainer = o.optBoolean("isSeriesContainer", false)
                )
            )
        }
        return list
    }

    private fun writeMediaList(key: String, list: List<MediaContent>) {
        val arr = JSONArray()
        list.forEach { m ->
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("number", m.number)
                put("name", m.name)
                put("streamUrl", m.streamUrl)
                put("cmd", m.cmd)
                put("logo", m.logo)
                put("categoryId", m.categoryId)
                put("section", m.section.name)
                put("isSeriesContainer", m.isSeriesContainer)
            })
        }
        prefs.edit().putString(key, arr.toString()).apply()
    }
}
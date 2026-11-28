package com.example.novaplayer

import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.setPadding
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.concurrent.thread

private data class Channel(val name: String, val url: String, val group: String, val country: String, val logo: String)


class MainActivity : AppCompatActivity() {
    private var player: ExoPlayer? = null
    private lateinit var playerView: PlayerView
    private lateinit var status: TextView
    private lateinit var urlInput: EditText
    private lateinit var searchInput: EditText
    private lateinit var countrySpinner: Spinner
    private lateinit var groupSpinner: Spinner
    private lateinit var channelBox: LinearLayout
    private lateinit var favoritesOnly: CheckBox
    private var channels: List<Channel> = emptyList()
    private var currentCountry = "All countries"
    private var currentGroup = "All categories"
    private var searchText = ""
    private val favorites = mutableSetOf<String>()
    private val prefs by lazy { getSharedPreferences("nova_player", MODE_PRIVATE) }

    private val pickPlaylist = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { readPlaylistFile(it) }
    }
    private val pickVideo = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        uri?.let { play(it.toString(), "Local video") }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(10, 11, 17)
        window.navigationBarColor = android.graphics.Color.BLACK
        favorites.addAll(prefs.getStringSet("favorites", emptySet()) ?: emptySet())
        buildUi()
        initializePlayer()
        val saved = prefs.getString("playlist_url", "") ?: ""
        if (saved.isNotBlank()) urlInput.setText(saved)
    }


    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16))
            setBackgroundColor(android.graphics.Color.rgb(10, 11, 17))
        }
        val scroll = ScrollView(this)
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = "NOVA PLAYER"
            textSize = 26f
            setTextColor(android.graphics.Color.WHITE)
            setPadding(0, dp(6), 0, dp(3))
        }
        val subtitle = TextView(this).apply {
            text = "LIVE TV  •  PLAYLIST PLAYER"
            textSize = 12f
            setTextColor(0xFFAAAFC0.toInt())
            setPadding(0, 0, 0, dp(10))
        }
        status = TextView(this).apply {
            text = "Load an authorized M3U playlist URL or file to begin."
            textSize = 14f
            setTextColor(0xFFCFD3DE.toInt())
            setPadding(0, 0, 0, dp(8))
        }
        urlInput = EditText(this).apply {
            hint = "M3U / M3U8 playlist URL"
            setSingleLine(true)
            setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(0xFF777B88.toInt())
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(0xFF20232C.toInt())
        }
        val loadUrl = makeButton("LOAD PLAYLIST URL") { loadPlaylistUrl(urlInput.text.toString().trim()) }
        val importFile = makeButton("IMPORT M3U FILE") { pickPlaylist.launch(arrayOf("text/*", "application/x-mpegURL", "application/octet-stream")) }
        val openLocal = makeButton("OPEN LOCAL VIDEO") { pickVideo.launch(arrayOf("video/*")) }
        playerView = PlayerView(this).apply {
            useController = true
            setBackgroundColor(android.graphics.Color.BLACK)
            resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        val playerParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(230)).apply { topMargin = dp(8); bottomMargin = dp(8) }
        searchInput = EditText(this).apply {
            hint = "Search channel"
            setSingleLine(true)
            setTextColor(android.graphics.Color.WHITE)
            setHintTextColor(0xFF777B88.toInt())
            setBackgroundColor(0xFF20232C.toInt())
            setPadding(dp(10), dp(7), dp(10), dp(7))
        }
        searchInput.addTextChangedListener(SimpleTextWatcher { searchText = it; renderChannels() })
        countrySpinner = Spinner(this)
        groupSpinner = Spinner(this)
        favoritesOnly = CheckBox(this).apply {
            text = "Favorites only"
            setTextColor(android.graphics.Color.WHITE)
            setOnCheckedChangeListener { _, _ -> renderChannels() }
        }
        channelBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        page.addView(title); page.addView(subtitle); page.addView(status)
        page.addView(urlInput, matchWrap()); page.addView(loadUrl, matchWrap()); page.addView(importFile, matchWrap()); page.addView(openLocal, matchWrap())
        page.addView(playerView, playerParams)
        page.addView(label("COUNTRY")); page.addView(countrySpinner, matchWrap())
        page.addView(label("CATEGORY")); page.addView(groupSpinner, matchWrap())
        page.addView(searchInput, matchWrap()); page.addView(favoritesOnly)
        page.addView(label("CHANNELS")); page.addView(channelBox)
        scroll.addView(page)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }


    private fun initializePlayer() {
        player = ExoPlayer.Builder(this).build().also { p ->
            playerView.player = p
            p.addListener(object : Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    status.text = "Playback error: ${error.errorCodeName}. Check stream URL and access."
                }
            })
        }
    }


    private fun loadPlaylistUrl(address: String) {
        if (address.isBlank() || !(address.startsWith("http://", true) || address.startsWith("https://", true))) {
            status.text = "Enter a valid HTTP or HTTPS playlist URL."
            return
        }
        status.text = "Loading playlist…"
        thread {
            try {
                val conn = (URL(address).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 12000; readTimeout = 20000; instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "NovaPlayer/1.0")
                }
                val content = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val parsed = parseM3u(content)
                runOnUiThread {
                    if (parsed.isEmpty()) status.text = "No playable entries found in this playlist."
                    else {
                        prefs.edit().putString("playlist_url", address).apply()
                        setPlaylist(parsed, "Loaded ${parsed.size} playlist entries")
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Could not load playlist: ${e.localizedMessage ?: "network error"}" }
            }
        }
    }

    private fun readPlaylistFile(uri: Uri) {
        status.text = "Reading playlist file…"
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: ""
            val parsed = parseM3u(text)
            if (parsed.isEmpty()) status.text = "No valid M3U entries found in selected file."
            else setPlaylist(parsed, "Imported ${parsed.size} playlist entries")
        } catch (e: Exception) {
            status.text = "File could not be read: ${e.localizedMessage ?: "error"}"
        }
    }

    private fun setPlaylist(list: List<Channel>, message: String) {
        channels = list
        status.text = message
        populateFilters()
        renderChannels()
    }

    private fun populateFilters() {
        val countries = listOf("All countries") + channels.map { it.country }.filter { it.isNotBlank() }.distinct().sorted()
        val groups = listOf("All categories") + channels.map { it.group }.filter { it.isNotBlank() }.distinct().sorted()
        setSpinner(countrySpinner, countries) { currentCountry = it; renderChannels() }
        setSpinner(groupSpinner, groups) { currentGroup = it; renderChannels() }
    }

    private fun setSpinner(spinner: Spinner, items: List<String>, onSelect: (String) -> Unit) {
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, items).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spinner.adapter = adapter
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = onSelect(items[position])
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }


    private fun renderChannels() {
        if (!::channelBox.isInitialized) return
        channelBox.removeAllViews()
        val filtered = channels.filter { channel ->
            (currentCountry == "All countries" || channel.country.equals(currentCountry, true)) &&
            (currentGroup == "All categories" || channel.group.equals(currentGroup, true)) &&
            (searchText.isBlank() || channel.name.contains(searchText, true)) &&
            (!favoritesOnly.isChecked || favorites.contains(channel.url))
        }
        if (filtered.isEmpty()) {
            channelBox.addView(label(if (channels.isEmpty()) "Playlist not loaded yet." else "No channels match these filters."))
            return
        }
        filtered.take(800).forEach { channel ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val playBtn = Button(this).apply {
                text = channel.name.take(45) + if (channel.group.isNotBlank()) "  ·  ${channel.group.take(20)}" else ""
                setTextColor(android.graphics.Color.WHITE)
                setOnClickListener { play(channel.url, channel.name) }
            }
            row.addView(playBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            val star = Button(this).apply {
                text = if (favorites.contains(channel.url)) "★" else "☆"
                setOnClickListener {
                    if (!favorites.add(channel.url)) favorites.remove(channel.url)
                    prefs.edit().putStringSet("favorites", favorites.toSet()).apply()
                    renderChannels()
                }
            }
            row.addView(star)
            channelBox.addView(row)
        }
    }

    private fun play(address: String, name: String) {
        val p = player ?: return
        status.text = "Opening $name…"
        try {
            p.setMediaItem(MediaItem.fromUri(address)); p.prepare(); p.playWhenReady = true
            status.text = "Now playing: $name"
        } catch (e: Exception) { status.text = "Unable to start stream: ${e.localizedMessage ?: "invalid URL"}" }
    }

    private fun playLocalVideo(address: String) = play(address, "Local video")

    private fun parseM3u(text: String): List<Channel> {
        val result = mutableListOf<Channel>()
        var name = ""
        var group = ""
        var country = ""
        var logo = ""
        for (line0 in text.lines()) {
            val line = line0.trim()
            if (line.startsWith("#EXTINF", true)) {
                name = line.substringAfter(',', "Channel").trim().ifBlank { "Channel" }
                group = Regex("group-title=\\\"([^\\\"]*)\\\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1) ?: ""
                country = Regex("tvg-country=\\\"([^\\\"]*)\\\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1)?.trim() ?: ""
                logo = Regex("tvg-logo=\\\"([^\\\"]*)\\\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1) ?: ""
            } else if (line.isNotEmpty() && !line.startsWith("#") && (line.startsWith("http://") || line.startsWith("https://"))) {
                result.add(Channel(name.ifBlank { line.substringAfterLast('/').take(60) }, line, group, country, logo))
                name = ""; group = ""; country = ""; logo = ""
            }
        }
        return result
    }

    private fun makeButton(text: String, click: () -> Unit) = Button(this).apply { this.text = text; setOnClickListener { click() } }
    private fun label(text: String) = TextView(this).apply { this.text = text; textSize = 13f; setTextColor(0xFFB8BDCC.toInt()); setPadding(0, dp(12), 0, dp(5)) }
    private fun matchWrap() = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(5) }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onStop() { playerView.player = null; player?.release(); player = null; super.onStop() }
    override fun onStart() { super.onStart(); if (player == null && ::playerView.isInitialized) initializePlayer() }
}


private class SimpleTextWatcher(val changed: (String) -> Unit) : android.text.TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { changed(s?.toString() ?: "") }
    override fun afterTextChanged(s: android.text.Editable?) {}
}

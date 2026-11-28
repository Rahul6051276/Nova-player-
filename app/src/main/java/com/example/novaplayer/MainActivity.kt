package com.example.novaplayer

import android.app.AlertDialog
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Rational
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity() {

    private enum class Screen { PORTALS, DASHBOARD, CATEGORIES, ITEMS, EPISODES, SETTINGS }
    private enum class SortMode(val label: String) {
        DEFAULT("Default"),
        NAME_ASC("Name (A-Z)"),
        NAME_DESC("Name (Z-A)"),
        NUM_ASC("Number (Asc)"),
        NUM_DESC("Number (Desc)")
    }

    private lateinit var store: AppStore
    private val client = PortalClient()

    private var currentScreen = Screen.PORTALS
    private var activePortal: PortalProfile? = null
    private var activeSection = ContentSection.LIVE
    private var activeCategory: CategoryItem? = null
    private var activeSeries: MediaContent? = null

    private var categoriesCache: List<CategoryItem> = emptyList()
    private var rawItemsCache: List<MediaContent> = emptyList()
    private var displayedItems: List<MediaContent> = emptyList()
    private var sortMode = SortMode.DEFAULT
    private var searchQuery = ""

    // Player state
    private var player: ExoPlayer? = null
    private var playerContainer: FrameLayout? = null
    private var playerView: PlayerView? = null
    private var playerTitleView: TextView? = null
    private var playerSpinner: ProgressBar? = null
    private var currentPlayingItem: MediaContent? = null
    private var isFullscreen = false

    // Root views
    private lateinit var rootFrame: FrameLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout

    // Palette matching MySTB OLED Dark
    private val cBg = Color.parseColor("#000000")
    private val cCard = Color.parseColor("#1C1C1E")
    private val cCardElevated = Color.parseColor("#2C2C2E")
    private val cBlue = Color.parseColor("#0A84FF")
    private val cPurple = Color.parseColor("#5E5CE6")
    private val cTextPrimary = Color.parseColor("#FFFFFF")
    private val cTextSecondary = Color.parseColor("#8E8E93")
    private val cGold = Color.parseColor("#FFD60A")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AppStore(this)
        window.statusBarColor = cBg
        window.navigationBarColor = cBg

        rootFrame = FrameLayout(this).apply { setBackgroundColor(cBg) }
        contentContainer = FrameLayout(this)
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        rootFrame.addView(contentContainer, matchParams())
        rootFrame.addView(fullscreenContainer, matchParams())
        setContentView(rootFrame)

        initPlayer()
        setupBackNavigation()
        renderScreen()
    }

    private fun initPlayer() {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("IPTVSmartersPro")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(20000)

        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        playerSpinner?.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        if (state == Player.STATE_ENDED && store.autoNextEpisode && currentScreen == Screen.EPISODES) {
                            playNextEpisode()
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        playerSpinner?.visibility = View.GONE
                        toast("Stream error: ${error.errorCodeName}")
                    }
                })
            }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isFullscreen) {
                    toggleFullscreen(false)
                    return
                }
                when (currentScreen) {
                    Screen.SETTINGS -> {
                        currentScreen = Screen.PORTALS
                        renderScreen()
                    }
                    Screen.EPISODES -> {
                        stopInlinePlayer()
                        currentScreen = Screen.ITEMS
                        renderScreen()
                    }
                    Screen.ITEMS -> {
                        stopInlinePlayer()
                        currentScreen = Screen.CATEGORIES
                        renderScreen()
                    }
                    Screen.CATEGORIES -> {
                        currentScreen = Screen.DASHBOARD
                        renderScreen()
                    }
                    Screen.DASHBOARD -> {
                        stopInlinePlayer()
                        activePortal = null
                        currentScreen = Screen.PORTALS
                        renderScreen()
                    }
                    Screen.PORTALS -> finish()
                }
            }
        })
    }

    private fun renderScreen() {
        contentContainer.removeAllViews()
        when (currentScreen) {
            Screen.PORTALS -> showPortalsScreen()
            Screen.DASHBOARD -> showDashboardScreen()
            Screen.CATEGORIES -> showCategoriesScreen()
            Screen.ITEMS -> showItemsScreen(isEpisodes = false)
            Screen.EPISODES -> showItemsScreen(isEpisodes = true)
            Screen.SETTINGS -> showSettingsScreen()
        }
    }

    // ==================== 1. PORTALS HOME (MySTB Style) ====================
    private fun showPortalsScreen() {
        val wrapper = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(16))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(18))
        }
        val title = TextView(this).apply {
            text = "Nova Player"
            textSize = 26f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
        }
        val gearBtn = TextView(this).apply {
            text = "⚙"
            textSize = 24f
            setTextColor(cTextSecondary)
            setPadding(dp(12), dp(4), dp(4), dp(4))
            setOnClickListener {
                currentScreen = Screen.SETTINGS
                renderScreen()
            }
        }
        topBar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(gearBtn)
        col.addView(topBar)

        val scroll = ScrollView(this)
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val portals = store.getPortals()

        if (portals.isEmpty()) {
            val emptyBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(80), dp(24), dp(24))
            }
            emptyBox.addView(TextView(this).apply {
                text = "No Portals Added"
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cTextPrimary)
                gravity = Gravity.CENTER
            })
            emptyBox.addView(TextView(this).apply {
                text = "Tap + below to add Stalker Portal, Xtream Codes, or M3U playlist."
                textSize = 14f
                setTextColor(cTextSecondary)
                gravity = Gravity.CENTER
                setPadding(0, dp(8), 0, 0)
            })
            listCol.addView(emptyBox)
        } else {
            portals.forEach { portal ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(cCard, 16)
                    setPadding(dp(14), dp(14), dp(16), dp(14))
                    setOnClickListener { openPortal(portal) }
                    setOnLongClickListener {
                        showPortalOptionsDialog(portal)
                        true
                    }
                }
                val iconBadge = TextView(this).apply {
                    text = "📺"
                    textSize = 20f
                    gravity = Gravity.CENTER
                    background = roundedBg(cPurple, 12)
                }
                card.addView(iconBadge, LinearLayout.LayoutParams(dp(46), dp(46)))

                val infoCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), 0, dp(8), 0)
                }
                infoCol.addView(TextView(this).apply {
                    text = portal.name
                    textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                })
                val typeLabel = when (portal.type) {
                    PortalType.STALKER -> "Stalker Portal"
                    PortalType.XTREAM -> "Xtream Codes"
                    PortalType.M3U -> "M3U Playlist"
                }
                infoCol.addView(TextView(this).apply {
                    text = typeLabel
                    textSize = 13f
                    setTextColor(cTextSecondary)
                    setPadding(0, dp(2), 0, 0)
                })
                card.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                card.addView(TextView(this).apply {
                    text = "›"
                    textSize = 22f
                    setTextColor(cTextSecondary)
                })

                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
                listCol.addView(card, lp)
            }
        }

        scroll.addView(listCol)
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        wrapper.addView(col, matchParams())

        // Blue '+' FAB (100% Unlocked - Unlimited Portals)
        val fab = TextView(this).apply {
            text = "+"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(cBlue)
            }
            elevation = dp(6).toFloat()
            setOnClickListener { showAddPortalDialog() }
        }
        val fabParams = FrameLayout.LayoutParams(dp(58), dp(58)).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(20)
            bottomMargin = dp(24)
        }
        wrapper.addView(fab, fabParams)
        contentContainer.addView(wrapper, matchParams())
    }

    private fun showAddPortalDialog(existing: PortalProfile? = null) {
        val types = arrayOf("Stalker Portal (MAG)", "Xtream Codes API", "M3U Playlist URL")
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(if (existing == null) "Add Connection" else "Edit Connection")
            .setItems(types) { _, which ->
                val chosenType = when (which) {
                    0 -> PortalType.STALKER
                    1 -> PortalType.XTREAM
                    else -> PortalType.M3U
                }
                showPortalFormDialog(chosenType, existing)
            }
            .show()
    }

    private fun showPortalFormDialog(type: PortalType, existing: PortalProfile?) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val nameInput = dialogInput("Profile Name (e.g. My TV)", existing?.name ?: "")
        val urlInput = dialogInput(
            when (type) {
                PortalType.STALKER -> "Portal URL (http://example.com/c/)"
                PortalType.XTREAM -> "Server URL (http://example.com:8080)"
                PortalType.M3U -> "M3U / M3U8 URL"
            },
            existing?.url ?: ""
        )
        val macInput = dialogInput("MAC Address (00:1A:79:XX:XX:XX)", existing?.mac ?: "")
        val userInput = dialogInput("Username", existing?.username ?: "")
        val passInput = dialogInput("Password", existing?.password ?: "")

        box.addView(nameInput)
        box.addView(urlInput)
        if (type == PortalType.STALKER) box.addView(macInput)
        if (type == PortalType.XTREAM) {
            box.addView(userInput)
            box.addView(passInput)
        }

        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(
                when (type) {
                    PortalType.STALKER -> "Stalker Portal"
                    PortalType.XTREAM -> "Xtream Codes"
                    PortalType.M3U -> "M3U Playlist"
                }
            )
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val pName = nameInput.text.toString().trim().ifBlank { "My Portal" }
                val pUrl = urlInput.text.toString().trim()
                if (pUrl.isBlank()) {
                    toast("URL is required")
                    return@setPositiveButton
                }
                val list = store.getPortals()
                val profile = PortalProfile(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = pName,
                    type = type,
                    url = pUrl,
                    mac = macInput.text.toString().trim(),
                    username = userInput.text.toString().trim(),
                    password = passInput.text.toString().trim()
                )
                if (existing != null) {
                    val idx = list.indexOfFirst { it.id == existing.id }
                    if (idx >= 0) list[idx] = profile
                } else {
                    list.add(profile)
                }
                store.savePortals(list)
                renderScreen()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPortalOptionsDialog(portal: PortalProfile) {
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(portal.name)
            .setItems(arrayOf("Edit", "Delete")) { _, which ->
                if (which == 0) {
                    showPortalFormDialog(portal.type, portal)
                } else {
                    val list = store.getPortals().filterNot { it.id == portal.id }
                    store.savePortals(list)
                    renderScreen()
                }
            }
            .show()
    }

    private fun openPortal(portal: PortalProfile) {
        activePortal = portal
        currentScreen = Screen.DASHBOARD
        renderScreen()
        thread {
            try {
                val info = client.connectAndFetchExpiry(portal)
                val updated = portal.copy(expiry = info)
                activePortal = updated
                val all = store.getPortals().map { if (it.id == portal.id) updated else it }
                store.savePortals(all)
                runOnUiThread {
                    if (currentScreen == Screen.DASHBOARD) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Connection warning: ${e.localizedMessage ?: "check URL/MAC"}") }
            }
        }
    }

    // ==================== 2. PORTAL DASHBOARD (Unlocked Live/Videos/Series) ====================
    private fun showDashboardScreen() {
        val portal = activePortal ?: return
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }

        // Top Bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        val backBtn = TextView(this).apply {
            text = "←"
            textSize = 24f
            setTextColor(cTextPrimary)
            setPadding(0, 0, dp(14), 0)
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        }
        val title = TextView(this).apply {
            text = portal.name
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
        }
        topBar.addView(backBtn)
        topBar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        col.addView(topBar)

        // Subscription / Status line
        col.addView(TextView(this).apply {
            text = "📅  ${portal.expiry}"
            textSize = 13f
            setTextColor(cTextSecondary)
            setPadding(0, 0, 0, dp(16))
        })

        // 3 Big Cards (All Unlocked!)
        col.addView(makeSectionCard("📺", "#2C2C3E", "Live") {
            openSectionCategories(ContentSection.LIVE)
        })
        if (portal.type != PortalType.M3U) {
            col.addView(makeSectionCard("🎬", "#3A2B26", "Videos") {
                openSectionCategories(ContentSection.VOD)
            })
            col.addView(makeSectionCard("🖥", "#382635", "Series") {
                openSectionCategories(ContentSection.SERIES)
            })
        }

        // Continue Watching (Unlocked)
        val cwList = store.getContinueWatching(portal.id)
        if (cwList.isNotEmpty()) {
            col.addView(sectionHeader("Continue Watching"))
            col.addView(buildHorizontalMediaRow(portal, cwList))
        }

        // Favourite Channels (Unlocked)
        val favList = store.getFavorites(portal.id)
        col.addView(sectionHeader("Favourite Channels"))
        if (favList.isEmpty()) {
            col.addView(TextView(this).apply {
                text = "Tap ★ on any channel to pin it here."
                textSize = 13f
                setTextColor(cTextSecondary)
                setPadding(0, dp(4), 0, dp(12))
            })
        } else {
            col.addView(buildHorizontalMediaRow(portal, favList))
        }

        scroll.addView(col)
        contentContainer.addView(scroll, matchParams())
    }

    private fun makeSectionCard(icon: String, badgeHex: String, label: String, onClick: () -> Unit): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = roundedBg(cCard, 16)
            setPadding(dp(14), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
        }
        val badge = TextView(this).apply {
            text = icon
            textSize = 20f
            gravity = Gravity.CENTER
            background = roundedBg(Color.parseColor(badgeHex), 12)
        }
        card.addView(badge, LinearLayout.LayoutParams(dp(46), dp(46)))
        card.addView(TextView(this).apply {
            text = label
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            setPadding(dp(16), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(TextView(this).apply {
            text = "›"
            textSize = 22f
            setTextColor(cTextSecondary)
        })
        return card.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }
    }

    private fun buildHorizontalMediaRow(portal: PortalProfile, items: List<MediaContent>): View {
        val hScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        items.take(20).forEach { item ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = roundedBg(cCard, 14)
                setPadding(dp(10), dp(10), dp(10), dp(10))
                setOnClickListener {
                    activeSection = item.section
                    if (item.isSeriesContainer) {
                        openSeriesEpisodes(item)
                    } else {
                        currentScreen = Screen.ITEMS
                        activeCategory = CategoryItem("ALL", "ALL", item.section)
                        rawItemsCache = listOf(item)
                        displayedItems = listOf(item)
                        renderScreen()
                        playMediaItem(portal, item)
                    }
                }
            }
            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(cCardElevated)
                if (item.logo.isNotBlank()) load(item.logo)
            }
            card.addView(img, LinearLayout.LayoutParams(dp(120), dp(76)))
            card.addView(TextView(this).apply {
                text = item.name
                textSize = 12f
                setTextColor(cTextPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, 0)
            }, LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT))

            val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = dp(10)
            }
            row.addView(card, lp)
        }
        hScroll.addView(row)
        return hScroll
    }

    // ==================== 3. CATEGORIES SCREEN ====================
    private fun openSectionCategories(section: ContentSection) {
        val portal = activePortal ?: return
        activeSection = section
        currentScreen = Screen.CATEGORIES
        categoriesCache = emptyList()
        renderScreen()

        thread {
            try {
                val cats = client.getCategories(portal, section)
                runOnUiThread {
                    categoriesCache = cats
                    if (currentScreen == Screen.CATEGORIES) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Failed to load categories: ${e.localizedMessage ?: "error"}") }
            }
        }
    }

    private fun showCategoriesScreen() {
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(12))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        topBar.addView(TextView(this).apply {
            text = "←"
            textSize = 24f
            setTextColor(cTextPrimary)
            setPadding(0, 0, dp(14), 0)
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        })
        val secTitle = when (activeSection) {
            ContentSection.LIVE -> "Live TV"
            ContentSection.VOD -> "Videos"
            ContentSection.SERIES -> "Series"
        }
        topBar.addView(TextView(this).apply {
            text = secTitle
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
        })
        col.addView(topBar)

        val searchBox = EditText(this).apply {
            hint = "Search categories..."
            setSingleLine(true)
            setTextColor(cTextPrimary)
            setHintTextColor(cTextSecondary)
            background = roundedBg(cCard, 12)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        col.addView(searchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        if (categoriesCache.isEmpty()) {
            val loader = ProgressBar(this)
            col.addView(loader, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(40)
            })
            contentContainer.addView(col, matchParams())
            return
        }

        val listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun renderCatList(filter: String) {
            listContainer.removeAllViews()
            categoriesCache.filter { filter.isBlank() || it.title.contains(filter, true) }.forEach { cat ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(cCard, 14)
                    setPadding(dp(14), dp(13), dp(16), dp(13))
                    setOnClickListener { openCategoryItems(cat) }
                }
                val folderBadge = TextView(this).apply {
                    text = "📁"
                    textSize = 18f
                    gravity = Gravity.CENTER
                    background = roundedBg(cBlue, 10)
                }
                card.addView(folderBadge, LinearLayout.LayoutParams(dp(42), dp(42)))
                card.addView(TextView(this).apply {
                    text = cat.title
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                    setPadding(dp(14), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                card.addView(TextView(this).apply {
                    text = "›"
                    textSize = 20f
                    setTextColor(cTextSecondary)
                })
                listContainer.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(10)
                })
            }
        }
        renderCatList("")
        searchBox.addTextChangedListener(SimpleWatcher { renderCatList(it) })

        val scroll = ScrollView(this).apply { addView(listContainer) }
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        contentContainer.addView(col, matchParams())
    }

    // ==================== 4. CHANNELS / MOVIES / EPISODES + INLINE PLAYER ====================
    private fun openCategoryItems(cat: CategoryItem) {
        val portal = activePortal ?: return
        activeCategory = cat
        currentScreen = Screen.ITEMS
        rawItemsCache = emptyList()
        displayedItems = emptyList()
        searchQuery = ""
        sortMode = SortMode.DEFAULT
        renderScreen()

        thread {
            try {
                val items = client.getItems(portal, activeSection, cat.id)
                runOnUiThread {
                    rawItemsCache = items
                    applyFilterAndSort()
                    if (currentScreen == Screen.ITEMS) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Failed to load items: ${e.localizedMessage ?: "error"}") }
            }
        }
    }

    private fun openSeriesEpisodes(seriesItem: MediaContent) {
        val portal = activePortal ?: return
        activeSeries = seriesItem
        currentScreen = Screen.EPISODES
        rawItemsCache = emptyList()
        displayedItems = emptyList()
        searchQuery = ""
        renderScreen()

        thread {
            try {
                val eps = client.getSeriesEpisodes(portal, seriesItem)
                runOnUiThread {
                    rawItemsCache = eps
                    applyFilterAndSort()
                    if (currentScreen == Screen.EPISODES) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Failed to load episodes: ${e.localizedMessage ?: "error"}") }
            }
        }
    }

    private fun applyFilterAndSort() {
        val filtered = if (searchQuery.isBlank()) rawItemsCache else {
            rawItemsCache.filter { it.name.contains(searchQuery, true) }
        }
        displayedItems = when (sortMode) {
            SortMode.DEFAULT -> filtered
            SortMode.NAME_ASC -> filtered.sortedBy { it.name.lowercase(Locale.US) }
            SortMode.NAME_DESC -> filtered.sortedByDescending { it.name.lowercase(Locale.US) }
            SortMode.NUM_ASC -> filtered.sortedBy { it.number }
            SortMode.NUM_DESC -> filtered.sortedByDescending { it.number }
        }
    }

    private fun showItemsScreen(isEpisodes: Boolean) {
        val portal = activePortal ?: return
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(8))
        }

        // Top Header with Grid/List Toggle & Sort Menu (Matches MySTB 92141 / 92143)
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        topBar.addView(TextView(this).apply {
            text = "←"
            textSize = 24f
            setTextColor(cTextPrimary)
            setPadding(0, 0, dp(12), 0)
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        })
        topBar.addView(TextView(this).apply {
            text = if (isEpisodes) (activeSeries?.name ?: "Episodes") else (activeCategory?.title ?: "Channels")
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val viewToggleBtn = TextView(this).apply {
            text = if (store.isGridView) "☰" else "⊞"
            textSize = 22f
            setTextColor(cTextPrimary)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                store.isGridView = !store.isGridView
                renderScreen()
            }
        }
        val sortBtn = TextView(this).apply {
            text = "⫶"
            textSize = 22f
            setTextColor(cTextPrimary)
            setPadding(dp(10), dp(4), dp(4), dp(4))
            setOnClickListener { showSortDialog() }
        }
        topBar.addView(viewToggleBtn)
        topBar.addView(sortBtn)
        col.addView(topBar)

        // Inline Mini-Player Box (Matches 92141 / 92142)
        val inlineBox = buildInlinePlayerBox()
        col.addView(inlineBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(215)).apply {
            bottomMargin = dp(10)
        })

        // Search Input
        val searchInput = EditText(this).apply {
            hint = if (isEpisodes) "Search episodes..." else "Search channels..."
            setText(searchQuery)
            setSingleLine(true)
            setTextColor(cTextPrimary)
            setHintTextColor(cTextSecondary)
            background = roundedBg(cCard, 12)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        col.addView(searchInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        if (rawItemsCache.isEmpty()) {
            col.addView(ProgressBar(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(36)
            })
            contentContainer.addView(col, matchParams())
            return
        }

        val recycler = RecyclerView(this).apply {
            layoutManager = if (store.isGridView) GridLayoutManager(this@MainActivity, 2) else LinearLayoutManager(this@MainActivity)
        }
        val adapter = MediaAdapter(portal, store.isGridView)
        recycler.adapter = adapter

        searchInput.addTextChangedListener(SimpleWatcher {
            searchQuery = it
            applyFilterAndSort()
            adapter.notifyDataSetChanged()
        })

        col.addView(recycler, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        contentContainer.addView(col, matchParams())
    }

    private fun buildInlinePlayerBox(): FrameLayout {
        val box = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = if (currentPlayingItem != null) View.VISIBLE else View.GONE
        }
        playerContainer = box

        val pv = PlayerView(this).apply {
            useController = true
            resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            player = this@MainActivity.player
        }
        playerView = pv
        box.addView(pv, matchParams())

        // Top Overlay: Channel Name + Close '✕'
        val topOverlay = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0x66000000)
            setPadding(dp(12), dp(6), dp(10), dp(6))
        }
        val titleTv = TextView(this).apply {
            text = currentPlayingItem?.name ?: ""
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        playerTitleView = titleTv
        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 18f
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(2), dp(6), dp(2))
            setOnClickListener { stopInlinePlayer() }
        }
        topOverlay.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topOverlay.addView(closeBtn)
        box.addView(topOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Center Buffering Spinner
        val spinner = ProgressBar(this).apply { visibility = View.GONE }
        playerSpinner = spinner
        box.addView(spinner, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))

        // Bottom-Right Fullscreen Button '⛶'
        val fsBtn = TextView(this).apply {
            text = "⛶"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(0x66000000)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener { toggleFullscreen(!isFullscreen) }
        }
        box.addView(fsBtn, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = dp(34)
            rightMargin = dp(8)
        })

        return box
    }

    private fun playMediaItem(portal: PortalProfile, item: MediaContent) {
        currentPlayingItem = item
        store.addContinueWatching(portal.id, item)

        playerContainer?.visibility = View.VISIBLE
        playerTitleView?.text = item.name
        playerSpinner?.visibility = View.VISIBLE

        thread {
            try {
                val finalUrl = client.resolvePlayableUrl(portal, item)
                runOnUiThread {
                    if (finalUrl.isBlank()) {
                        playerSpinner?.visibility = View.GONE
                        toast("No playable stream URL found")
                        return@runOnUiThread
                    }
                    if (store.useVlcPlayer) {
                        playerSpinner?.visibility = View.GONE
                        launchVlcPlayer(finalUrl, item.name)
                    } else {
                        player?.apply {
                            setMediaItem(MediaItem.fromUri(finalUrl))
                            prepare()
                            playWhenReady = true
                        }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    playerSpinner?.visibility = View.GONE
                    toast("Playback failed: ${e.localizedMessage ?: "error"}")
                }
            }
        }
    }

    private fun playNextEpisode() {
        val portal = activePortal ?: return
        val cur = currentPlayingItem ?: return
        val idx = displayedItems.indexOfFirst { it.id == cur.id }
        if (idx >= 0 && idx + 1 < displayedItems.size) {
            playMediaItem(portal, displayedItems[idx + 1])
        }
    }

    private fun stopInlinePlayer() {
        if (isFullscreen) toggleFullscreen(false)
        player?.stop()
        currentPlayingItem = null
        playerContainer?.visibility = View.GONE
    }

    private fun toggleFullscreen(enable: Boolean) {
        val box = playerContainer ?: return
        isFullscreen = enable
        if (enable) {
            (box.parent as? ViewGroup)?.removeView(box)
            fullscreenContainer.removeAllViews()
            fullscreenContainer.addView(box, matchParams())
            fullscreenContainer.visibility = View.VISIBLE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            fullscreenContainer.removeAllViews()
            fullscreenContainer.visibility = View.GONE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            renderScreen()
        }
    }

    private fun launchVlcPlayer(url: String, title: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setPackage("org.videolan.vlc")
                setDataAndType(Uri.parse(url), "video/*")
                putExtra("title", title)
            }
            startActivity(intent)
        } catch (_: Exception) {
            toast("VLC Player not installed — opening external chooser")
            val fallback = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(Uri.parse(url), "video/*")
            }
            startActivity(Intent.createChooser(fallback, "Play with"))
        }
    }

    private fun showSortDialog() {
        val modes = SortMode.values()
        val labels = modes.map { it.label }.toTypedArray()
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Sort By")
            .setSingleChoiceItems(labels, modes.indexOf(sortMode)) { dialog, which ->
                sortMode = modes[which]
                applyFilterAndSort()
                renderScreen()
                dialog.dismiss()
            }
            .show()
    }

    // ==================== 5. SETTINGS SCREEN (Matches 92136 / 92137) ====================
    private fun showSettingsScreen() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(24))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }
        topBar.addView(TextView(this).apply {
            text = "←"
            textSize = 24f
            setTextColor(cTextPrimary)
            setPadding(0, 0, dp(14), 0)
            setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        })
        topBar.addView(TextView(this).apply {
            text = "Settings"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
        })
        col.addView(topBar)

        // VIDEO PLAYER
        col.addView(settingsLabel("VIDEO PLAYER"))
        val playerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cCard, 16)
        }
        playerCard.addView(makePlayerChoiceRow("Built-in Player", "▶", !store.useVlcPlayer) {
            store.useVlcPlayer = false
            renderScreen()
        })
        playerCard.addView(makePlayerChoiceRow("VLC Player", "🟠", store.useVlcPlayer) {
            store.useVlcPlayer = true
            renderScreen()
        })
        col.addView(playerCard)

        // PLAYBACK
        col.addView(settingsLabel("PLAYBACK"))
        val playbackCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cCard, 16)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val autoNextSwitch = Switch(this).apply {
            text = "Auto-play Next Episode"
            textSize = 16f
            setTextColor(cTextPrimary)
            isChecked = store.autoNextEpisode
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, checked -> store.autoNextEpisode = checked }
        }
        playbackCard.addView(autoNextSwitch)

        val pipRow = TextView(this).apply {
            text = "Picture-in-Picture  (Press Home while playing)"
            textSize = 14f
            setTextColor(cTextSecondary)
            setPadding(0, dp(8), 0, dp(10))
        }
        playbackCard.addView(pipRow)
        col.addView(playbackCard)

        // WATCH HISTORY
        col.addView(settingsLabel("WATCH HISTORY"))
        val historyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(cCard, 16)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val historySwitch = Switch(this).apply {
            text = "Track Watch History"
            textSize = 16f
            setTextColor(cTextPrimary)
            isChecked = store.trackHistory
            setPadding(0, dp(10), 0, dp(10))
            setOnCheckedChangeListener { _, checked -> store.trackHistory = checked }
        }
        historyCard.addView(historySwitch)
        col.addView(historyCard)

        // STORAGE
        col.addView(settingsLabel("STORAGE"))
        val clearBtn = TextView(this).apply {
            text = "🗑   Clear Image Cache"
            textSize = 16f
            setTextColor(cTextPrimary)
            background = roundedBg(cCard, 16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener {
                cacheDir.deleteRecursively()
                toast("Cache cleared")
            }
        }
        col.addView(clearBtn)

        scroll.addView(col)
        contentContainer.addView(scroll, matchParams())
    }

    private fun makePlayerChoiceRow(title: String, icon: String, selected: Boolean, onClick: () -> Unit): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
            addView(TextView(this@MainActivity).apply {
                text = icon
                textSize = 18f
                setPadding(0, 0, dp(12), 0)
            })
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 16f
                setTextColor(cTextPrimary)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = if (selected) "✓" else ""
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cBlue)
            })
        }
    }

    // ==================== RECYCLERVIEW ADAPTER (List & 2-Col Grid) ====================
    private inner class MediaAdapter(
        private val portal: PortalProfile,
        private val gridMode: Boolean
    ) : RecyclerView.Adapter<MediaAdapter.VH>() {

        inner class VH(
            val root: LinearLayout,
            val logo: ImageView,
            val name: TextView,
            val sub: TextView,
            val star: TextView
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            return if (gridMode) {
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = roundedBg(cCard, 14)
                    setPadding(dp(10), dp(10), dp(10), dp(10))
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        setMargins(dp(5), dp(5), dp(5), dp(5))
                    }
                }
                val topBox = FrameLayout(this@MainActivity)
                val logo = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(cCardElevated)
                }
                val star = TextView(this@MainActivity).apply {
                    textSize = 18f
                    setPadding(dp(6), dp(2), dp(6), dp(2))
                }
                topBox.addView(logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(90)))
                topBox.addView(star, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
                card.addView(topBox)

                val name = TextView(this@MainActivity).apply {
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(8), 0, dp(2))
                }
                val sub = TextView(this@MainActivity).apply {
                    textSize = 12f
                    setTextColor(cTextSecondary)
                }
                card.addView(name)
                card.addView(sub)
                VH(card, logo, name, sub, star)
            } else {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = roundedBg(cCard, 14)
                    setPadding(dp(12), dp(10), dp(14), dp(10))
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                }
                val logo = ImageView(this@MainActivity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    background = roundedBg(cCardElevated, 10)
                }
                row.addView(logo, LinearLayout.LayoutParams(dp(54), dp(54)))

                val textCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(12), 0, dp(8), 0)
                }
                val name = TextView(this@MainActivity).apply {
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sub = TextView(this@MainActivity).apply {
                    textSize = 12f
                    setTextColor(cTextSecondary)
                    setPadding(0, dp(2), 0, 0)
                }
                textCol.addView(name)
                textCol.addView(sub)
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val star = TextView(this@MainActivity).apply {
                    textSize = 22f
                    setPadding(dp(8), dp(4), dp(4), dp(4))
                }
                row.addView(star)
                VH(row, logo, name, sub, star)
            }
        }

        override fun getItemCount(): Int = displayedItems.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = displayedItems[position]
            holder.name.text = item.name
            holder.sub.text = if (item.isSeriesContainer) "Tap to view episodes" else "Ch ${item.number}"
            if (item.logo.isNotBlank()) {
                holder.logo.load(item.logo)
            } else {
                holder.logo.setImageDrawable(null)
            }

            val isFav = store.isFavorite(portal.id, item)
            holder.star.text = if (isFav) "★" else "☆"
            holder.star.setTextColor(if (isFav) cGold else cTextSecondary)
            holder.star.setOnClickListener {
                store.toggleFavorite(portal.id, item)
                notifyItemChanged(position)
            }

            holder.root.setOnClickListener {
                if (item.isSeriesContainer) {
                    openSeriesEpisodes(item)
                } else {
                    playMediaItem(portal, item)
                }
            }
        }
    }

    // ==================== LIFECYCLE & PiP ====================
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && player?.isPlaying == true && !store.useVlcPlayer) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            enterPictureInPictureMode(params)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerView?.useController = !isInPictureInPictureMode
        if (isInPictureInPictureMode && !isFullscreen) {
            toggleFullscreen(true)
        }
    }

    override fun onStop() {
        super.onStop()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isInPictureInPictureMode) return
        player?.pause()
    }

    override fun onDestroy() {
        player?.release()
        player = null
        super.onDestroy()
    }

    // ==================== UI HELPERS ====================
    private fun roundedBg(color: Int, radiusDp: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun dialogInput(hintText: String, initial: String) = EditText(this).apply {
        hint = hintText
        setText(initial)
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setTextColor(Color.WHITE)
        setHintTextColor(Color.GRAY)
    }

    private fun sectionHeader(title: String) = TextView(this).apply {
        text = title
        textSize = 17f
        setTypeface(null, Typeface.BOLD)
        setTextColor(cTextPrimary)
        setPadding(0, dp(16), 0, dp(10))
    }

    private fun settingsLabel(title: String) = TextView(this).apply {
        text = title
        textSize = 12f
        setTypeface(null, Typeface.BOLD)
        setTextColor(cTextSecondary)
        setPadding(dp(4), dp(18), 0, dp(8))
    }

    private fun matchParams() = FrameLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT
    )

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}

private class SimpleWatcher(private val onText: (String) -> Unit) : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
    override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = onText(s?.toString() ?: "")
    override fun afterTextChanged(s: Editable?) {}
}
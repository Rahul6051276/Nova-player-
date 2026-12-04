package com.example.novaplayer

import android.app.AlertDialog
import android.app.Dialog
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Rational
import android.view.Gravity
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.*
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.Coil
import coil.ImageLoader
import coil.load
import okhttp3.OkHttpClient
import java.util.Locale
import java.util.UUID
import kotlin.concurrent.thread

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {

    private enum class Screen { PORTALS, DASHBOARD, CATEGORIES, ITEMS, EPISODES, SETTINGS }
    private enum class SortMode(val label: String, val badge: String) {
        DEFAULT("Default Order", "LIST"),
        NEWLY_ADDED("Newly Added (Upload Date)", "NEW"),
        LATEST_RELEASE("Latest Release (Newest Year)", "2026"),
        POPULAR("Popular (Top Rated & Trending)", "HOT"),
        NAME_ASC("Name (A → Z)", "A-Z"),
        NAME_DESC("Name (Z → A)", "Z-A"),
        NUM_ASC("Number (1 → 9)", "1-9"),
        NUM_DESC("Number (9 → 1)", "9-1")
    }

    private lateinit var store: AppStore
    private val client = PortalClient()

    private var currentScreen = Screen.PORTALS
    private var activePortal: PortalProfile? = null
    private var activeSection = ContentSection.LIVE
    private var activeCategory: CategoryItem? = null
    private var activeSeries: MediaContent? = null

    private var categoriesCache: List<CategoryItem> = emptyList()
    private var categoriesError: String? = null
    private var rawItemsCache: List<MediaContent> = emptyList()
    private var itemsError: String? = null
    private var displayedItems: List<MediaContent> = emptyList()
    private var sortMode = SortMode.DEFAULT
    private var searchQuery = ""

    // Player state
    private var player: ExoPlayer? = null
    private var httpDataSourceFactory: DefaultHttpDataSource.Factory? = null
    private var playerContainer: FrameLayout? = null
    private var playerView: PlayerView? = null
    private var playerSpinner: ProgressBar? = null
    private var miniCloseBtn: TextView? = null
    private var topFullscreenBtn: TextView? = null
    private var playerFullscreenBtn: TextView? = null
    private var zoomModeBtn: TextView? = null
    private var currentPlayingItem: MediaContent? = null
    private var isFullscreen = false
    // Default ZOOM in fullscreen removes top/bottom black letterbox bars without stretching faces
    private var currentResizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    private var cinemaColorBoost = true
    private var streamRecoveryAttempts = 0
    private var lastRecoveryTimeMs = 0L

    // Root views
    private lateinit var rootFrame: FrameLayout
    private lateinit var contentContainer: FrameLayout
    private lateinit var fullscreenContainer: FrameLayout

    // Premium Midnight Glass Palette with High-Contrast TV Focus
    private val cBgTop = Color.parseColor("#07090F")
    private val cBgBottom = Color.parseColor("#0E1422")
    private val cCard = Color.parseColor("#131927")
    private val cCardFocused = Color.parseColor("#243B63")
    private val cCardElevated = Color.parseColor("#1B2336")
    private val cBorder = Color.parseColor("#232E47")
    private val cAccent = Color.parseColor("#2563EB")
    private val cAccentCyan = Color.parseColor("#06B6D4")
    private val cAccentPurple = Color.parseColor("#7C3AED")
    private val cTextPrimary = Color.parseColor("#F8FAFC")
    private val cTextSecondary = Color.parseColor("#94A3B8")
    private val cGold = Color.parseColor("#FBBF24")
    private val cEmerald = Color.parseColor("#10B981")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = AppStore(this)
        setupCoilImageLoader()

        window.statusBarColor = cBgTop
        window.navigationBarColor = cBgBottom

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            window.colorMode = ActivityInfo.COLOR_MODE_HDR
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        rootFrame = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(cBgTop, cBgBottom)
            )
        }
        contentContainer = FrameLayout(this)
        fullscreenContainer = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
        }
        rootFrame.addView(contentContainer, matchParams())
        rootFrame.addView(fullscreenContainer, matchParams())

        ViewCompat.setOnApplyWindowInsetsListener(contentContainer) { view, windowInsets ->
            val insets = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(insets.left, insets.top, insets.right, insets.bottom)
            windowInsets
        }

        setContentView(rootFrame)

        initPlayer()
        setupBackNavigation()
        renderScreen()
    }

    private fun setupCoilImageLoader() {
        val okHttp = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", "IPTVSmartersPro")
                    .build()
                chain.proceed(req)
            }
            .build()
        val loader = ImageLoader.Builder(this)
            .okHttpClient(okHttp)
            .crossfade(true)
            .build()
        Coil.setImageLoader(loader)
    }

    private fun initPlayer() {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent("Mozilla/5.0 (QtEmbedded; U; Linux; C) AppleWebKit/533.3 (KHTML, like Gecko) MAG200 stbapp ver: 2 rev: 250 Safari/533.3")
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15000)
            .setReadTimeoutMs(30000)
        httpDataSourceFactory = httpFactory

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                30_000,
                120_000,
                2_000,
                4_000
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)

        val trackSelector = DefaultTrackSelector(this).apply {
            parameters = buildUponParameters()
                .setForceHighestSupportedBitrate(true)
                .setTunnelingEnabled(true)
                .build()
        }

        val movieAudioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        player = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setAudioAttributes(movieAudioAttrs, true)
            .setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onPlaybackStateChanged(state: Int) {
                        playerSpinner?.visibility = if (state == Player.STATE_BUFFERING) View.VISIBLE else View.GONE
                        if (state == Player.STATE_READY) {
                            streamRecoveryAttempts = 0
                        }
                        if (state == Player.STATE_ENDED && store.autoNextEpisode && currentScreen == Screen.EPISODES) {
                            playNextEpisode()
                        }
                    }

                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playerView?.keepScreenOn = isPlaying
                        if (isPlaying) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        val portal = activePortal
                        val item = currentPlayingItem
                        val resumePos = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
                        val now = System.currentTimeMillis()

                        val isRecoverableIo = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                                error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED

                        if (isRecoverableIo && portal != null && item != null && streamRecoveryAttempts < 3 && (now - lastRecoveryTimeMs) > 4000L) {
                            streamRecoveryAttempts++
                            lastRecoveryTimeMs = now
                            playerSpinner?.visibility = View.VISIBLE
                            recoverStreamPlayback(portal, item, resumePos, forceNewToken = (streamRecoveryAttempts >= 2))
                            return
                        }

                        playerSpinner?.visibility = View.GONE
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        toast("Stream error: ${error.errorCodeName}")
                    }
                })
            }
    }

    private fun recoverStreamPlayback(portal: PortalProfile, item: MediaContent, resumePosMs: Long, forceNewToken: Boolean) {
        thread {
            try {
                val freshUrl = client.resolvePlayableUrl(portal, item, forceNewToken = forceNewToken)
                val headers = client.getPlaybackHeaders(portal)
                runOnUiThread {
                    if (freshUrl.isBlank()) {
                        playerSpinner?.visibility = View.GONE
                        return@runOnUiThread
                    }
                    httpDataSourceFactory?.setDefaultRequestProperties(headers)
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    playerView?.keepScreenOn = true
                    player?.apply {
                        setMediaItem(MediaItem.fromUri(freshUrl))
                        if (resumePosMs > 2000L && item.section != ContentSection.LIVE) {
                            seekTo(resumePosMs)
                        }
                        prepare()
                        playWhenReady = true
                    }
                }
            } catch (_: Exception) {
                runOnUiThread {
                    playerSpinner?.visibility = View.GONE
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }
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
        contentContainer.post { contentContainer.requestFocus() }
    }

    // ==================== 1. PREMIUM PORTALS HOME ====================
    private fun showPortalsScreen() {
        val wrapper = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(14), dp(18), dp(16))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(20))
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val logoDot = TextView(this).apply {
            text = "▶"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = gradientBg(intArrayOf(cAccent, cAccentCyan), 10)
        }
        brandRow.addView(logoDot, LinearLayout.LayoutParams(dp(34), dp(34)))

        val title = TextView(this).apply {
            text = "Nova Player"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            setPadding(dp(10), 0, dp(8), 0)
        }
        brandRow.addView(title)

        val ultraBadge = TextView(this).apply {
            text = "HDR • ULTRA"
            textSize = 10f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cAccentCyan)
            background = borderedBg(0x2206B6D4, cAccentCyan, 6, 1)
            setPadding(dp(7), dp(2), dp(7), dp(2))
        }
        brandRow.addView(ultraBadge)

        val gearBtn = makeRemoteIconButton("⚙") {
            currentScreen = Screen.SETTINGS
            renderScreen()
        }
        topBar.addView(brandRow, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(gearBtn)
        col.addView(topBar)

        val scroll = ScrollView(this)
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val portals = store.getPortals()

        if (portals.isEmpty()) {
            val heroCard = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = borderedGradientBg(
                    intArrayOf(Color.parseColor("#131B2E"), Color.parseColor("#0E1422")),
                    cBorder,
                    22,
                    1
                )
                setPadding(dp(24), dp(38), dp(24), dp(34))
            }
            val heroIcon = TextView(this).apply {
                text = "✦"
                textSize = 28f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = gradientBg(intArrayOf(cAccent, cAccentPurple), 20)
            }
            heroCard.addView(heroIcon, LinearLayout.LayoutParams(dp(64), dp(64)))

            heroCard.addView(TextView(this).apply {
                text = "Welcome to Nova Ultra"
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cTextPrimary)
                gravity = Gravity.CENTER
                setPadding(0, dp(18), 0, dp(6))
            })
            heroCard.addView(TextView(this).apply {
                text = "Connect your Stalker Portal, Xtream Codes, or M3U playlist for 4K HDR Live TV, Movies & Series."
                textSize = 13.5f
                setTextColor(cTextSecondary)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(22))
            })

            val ctaBtn = TextView(this).apply {
                text = "+  Add Your First Portal"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isFocusable = true
                background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 14)
                setPadding(dp(24), dp(14), dp(24), dp(14))
                setOnClickListener { showAddPortalDialog() }
            }
            attachFocusZoom(ctaBtn)
            heroCard.addView(ctaBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            listCol.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(24)
            })
        } else {
            listCol.addView(TextView(this).apply {
                text = "CONNECTED PORTALS"
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cTextSecondary)
                setPadding(dp(4), 0, 0, dp(10))
            })

            portals.forEach { portal ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isFocusable = true
                    background = focusableGlassCardBg(18)
                    setPadding(dp(16), dp(16), dp(16), dp(16))
                    setOnClickListener { openPortal(portal) }
                    setOnLongClickListener {
                        showPortalOptionsDialog(portal)
                        true
                    }
                }
                attachFocusZoom(card)

                val badgeColors = when (portal.type) {
                    PortalType.STALKER -> intArrayOf(Color.parseColor("#6366F1"), Color.parseColor("#8B5CF6"))
                    PortalType.XTREAM -> intArrayOf(Color.parseColor("#0284C7"), Color.parseColor("#06B6D4"))
                    PortalType.M3U -> intArrayOf(Color.parseColor("#059669"), Color.parseColor("#10B981"))
                }
                val iconBadge = TextView(this).apply {
                    text = when (portal.type) {
                        PortalType.STALKER -> "STB"
                        PortalType.XTREAM -> "API"
                        PortalType.M3U -> "M3U"
                    }
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = gradientBg(badgeColors, 14)
                }
                card.addView(iconBadge, LinearLayout.LayoutParams(dp(50), dp(50)))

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
                    PortalType.STALKER -> "Stalker MAG Portal"
                    PortalType.XTREAM -> "Xtream Codes VIP"
                    PortalType.M3U -> "M3U Live Playlist"
                }
                infoCol.addView(TextView(this).apply {
                    text = "●  $typeLabel"
                    textSize = 12.5f
                    setTextColor(cEmerald)
                    setPadding(0, dp(3), 0, 0)
                })
                card.addView(infoCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val arrowPill = TextView(this).apply {
                    text = "›"
                    textSize = 20f
                    setTextColor(cTextPrimary)
                    gravity = Gravity.CENTER
                    background = roundedBg(cCardElevated, 10)
                }
                card.addView(arrowPill, LinearLayout.LayoutParams(dp(34), dp(34)))

                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
                listCol.addView(card, lp)
            }
        }

        scroll.addView(listCol)
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        wrapper.addView(col, matchParams())

        val fab = TextView(this).apply {
            text = "+"
            textSize = 28f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = true
            background = StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    colors = intArrayOf(cAccent, cAccentCyan)
                    orientation = GradientDrawable.Orientation.TL_BR
                    setStroke(dp(3), Color.WHITE)
                })
                addState(intArrayOf(), GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    colors = intArrayOf(cAccent, cAccentCyan)
                    orientation = GradientDrawable.Orientation.TL_BR
                })
            }
            elevation = dp(10).toFloat()
            setOnClickListener { showAddPortalDialog() }
        }
        attachFocusZoom(fab)
        val fabParams = FrameLayout.LayoutParams(dp(60), dp(60)).apply {
            gravity = Gravity.BOTTOM or Gravity.END
            rightMargin = dp(20)
            bottomMargin = dp(20)
        }
        wrapper.addView(fab, fabParams)
        contentContainer.addView(wrapper, matchParams())
    }

    // ==================== CUSTOM PREMIUM GLASS DIALOGS ====================
    private fun createGlassDialog(titleText: String, subtitleText: String, bodyView: View): Dialog {
        val dialog = Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = borderedGradientBg(
                intArrayOf(Color.parseColor("#161E31"), Color.parseColor("#0F1524")),
                cBorder,
                22,
                1
            )
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }

        card.addView(TextView(this).apply {
            text = titleText
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
        })
        if (subtitleText.isNotBlank()) {
            card.addView(TextView(this).apply {
                text = subtitleText
                textSize = 12.5f
                setTextColor(cTextSecondary)
                setPadding(0, dp(2), 0, dp(10))
            })
        }
        card.addView(bodyView)

        val outer = FrameLayout(this).apply {
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog.setContentView(outer)
        dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        return dialog
    }

    private fun showAddPortalDialog(existing: PortalProfile? = null) {
        val optionsCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        data class ConnOption(val type: PortalType, val title: String, val desc: String, val badge: String, val colors: IntArray)
        val items = listOf(
            ConnOption(PortalType.STALKER, "Stalker Portal (MAG)", "URL, MAC Address & Device ID 1/2", "STB", intArrayOf(Color.parseColor("#6366F1"), Color.parseColor("#8B5CF6"))),
            ConnOption(PortalType.XTREAM, "Xtream Codes API", "Server URL, Username & Password", "API", intArrayOf(Color.parseColor("#0284C7"), Color.parseColor("#06B6D4"))),
            ConnOption(PortalType.M3U, "M3U / M3U8 Playlist", "Direct live channel playlist link", "M3U", intArrayOf(Color.parseColor("#059669"), Color.parseColor("#10B981")))
        )

        var pickerDialog: Dialog? = null
        items.forEach { opt ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                background = focusableGlassCardBg(14)
                setPadding(dp(14), dp(14), dp(14), dp(14))
                setOnClickListener {
                    pickerDialog?.dismiss()
                    showPortalFormDialog(opt.type, existing)
                }
            }
            attachFocusZoom(row)

            val badge = TextView(this).apply {
                text = opt.badge
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = gradientBg(opt.colors, 10)
            }
            row.addView(badge, LinearLayout.LayoutParams(dp(44), dp(44)))

            val txtCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(12), 0, dp(6), 0)
            }
            txtCol.addView(TextView(this).apply {
                text = opt.title
                textSize = 15.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cTextPrimary)
            })
            txtCol.addView(TextView(this).apply {
                text = opt.desc
                textSize = 12f
                setTextColor(cTextSecondary)
                setPadding(0, dp(2), 0, 0)
            })
            row.addView(txtCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(this).apply {
                text = "›"
                textSize = 20f
                setTextColor(cTextSecondary)
            })

            optionsCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            })
        }

        pickerDialog = createGlassDialog(
            if (existing == null) "Add Connection" else "Edit Connection",
            "Choose your IPTV protocol type",
            optionsCol
        )
        pickerDialog.show()
    }

    private fun showPortalFormDialog(type: PortalType, existing: PortalProfile?) {
        val scroll = ScrollView(this)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val nameInput = styledDialogInput("Profile Name (e.g. Living Room TV)", existing?.name ?: "")
        val urlInput = styledDialogInput(
            when (type) {
                PortalType.STALKER -> "Portal URL (http://example.com/c/)"
                PortalType.XTREAM -> "Server URL (http://example.com:8080)"
                PortalType.M3U -> "M3U / M3U8 URL"
            },
            existing?.url ?: ""
        )
        val macInput = styledDialogInput("MAC Address (00:1A:79:XX:XX:XX)", existing?.mac ?: "")
        val devId1Input = styledDialogInput("Device ID 1 (Optional)", existing?.deviceId1 ?: "")
        val devId2Input = styledDialogInput("Device ID 2 (Optional)", existing?.deviceId2 ?: "")
        val userInput = styledDialogInput("Username", existing?.username ?: "")
        val passInput = styledDialogInput("Password", existing?.password ?: "")

        box.addView(nameInput, inputLp())
        box.addView(urlInput, inputLp())
        if (type == PortalType.STALKER) {
            box.addView(macInput, inputLp())
            box.addView(devId1Input, inputLp())
            box.addView(devId2Input, inputLp())
        }
        if (type == PortalType.XTREAM) {
            box.addView(userInput, inputLp())
            box.addView(passInput, inputLp())
        }

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(10), 0, 0)
        }
        val cancelBtn = TextView(this).apply {
            text = "Cancel"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            gravity = Gravity.CENTER
            isFocusable = true
            background = focusableGlassCardBg(12)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        val saveBtn = TextView(this).apply {
            text = "Connect & Save"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = true
            background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 12)
            setPadding(dp(18), dp(12), dp(18), dp(12))
        }
        attachFocusZoom(cancelBtn)
        attachFocusZoom(saveBtn)

        btnRow.addView(cancelBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(10)
        })
        btnRow.addView(saveBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        box.addView(btnRow)
        scroll.addView(box)

        val titleStr = when (type) {
            PortalType.STALKER -> "Stalker Portal"
            PortalType.XTREAM -> "Xtream Codes"
            PortalType.M3U -> "M3U Playlist"
        }
        val formDialog = createGlassDialog(titleStr, "We verify connection before saving", scroll)
        cancelBtn.setOnClickListener { formDialog.dismiss() }
        saveBtn.setOnClickListener {
            val pName = nameInput.text.toString().trim().ifBlank { "My Portal" }
            val pUrl = urlInput.text.toString().trim()
            val pMac = macInput.text.toString().trim()

            if (pUrl.isBlank()) {
                toast("Portal URL is required")
                return@setOnClickListener
            }
            if (type == PortalType.STALKER && pMac.isBlank()) {
                toast("MAC Address is required for Stalker")
                return@setOnClickListener
            }

            val draftProfile = PortalProfile(
                id = existing?.id ?: UUID.randomUUID().toString(),
                name = pName,
                type = type,
                url = pUrl,
                mac = pMac,
                deviceId1 = devId1Input.text.toString().trim(),
                deviceId2 = devId2Input.text.toString().trim(),
                username = userInput.text.toString().trim(),
                password = passInput.text.toString().trim()
            )
            verifyAndSavePortal(draftProfile, existing != null, formDialog)
        }
        formDialog.show()
    }

    private fun verifyAndSavePortal(profile: PortalProfile, isEdit: Boolean, parentDialog: Dialog) {
        val loadingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(6), dp(10))
            addView(ProgressBar(this@MainActivity))
            addView(TextView(this@MainActivity).apply {
                text = "Authenticating with server..."
                textSize = 14.5f
                setTextColor(cTextPrimary)
                setPadding(dp(16), 0, 0, 0)
            })
        }
        val progressDialog = createGlassDialog("Connecting", "Please wait a moment", loadingRow).apply {
            setCancelable(false)
        }
        progressDialog.show()

        thread {
            try {
                val expiryInfo = client.verifyAndConnect(profile)
                val verifiedProfile = profile.copy(expiry = expiryInfo)
                runOnUiThread {
                    progressDialog.dismiss()
                    parentDialog.dismiss()

                    val list = store.getPortals()
                    if (isEdit) {
                        val idx = list.indexOfFirst { it.id == verifiedProfile.id }
                        if (idx >= 0) list[idx] = verifiedProfile else list.add(verifiedProfile)
                    } else {
                        list.add(verifiedProfile)
                    }
                    store.savePortals(list)
                    activePortal = verifiedProfile

                    openCategoryFilterDialog(verifiedProfile, ContentSection.LIVE) {
                        currentScreen = Screen.DASHBOARD
                        renderScreen()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progressDialog.dismiss()
                    AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("Connection Failed")
                        .setMessage("Portal connect nahi ho paya (save nahi kiya gaya).\n\nReason: ${e.localizedMessage ?: "Invalid URL, MAC, or server offline"}")
                        .setPositiveButton("OK", null)
                        .show()
                }
            }
        }
    }

    // ==================== CATEGORY TICK / CHECKBOX FILTER DIALOG ====================
    private fun openCategoryFilterDialog(
        portal: PortalProfile,
        initialSection: ContentSection,
        onComplete: () -> Unit
    ) {
        val loadingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(6), dp(10))
            addView(ProgressBar(this@MainActivity))
            addView(TextView(this@MainActivity).apply {
                text = "Loading categories..."
                textSize = 14.5f
                setTextColor(cTextPrimary)
                setPadding(dp(16), 0, 0, 0)
            })
        }
        val loader = createGlassDialog("Preparing Filter", "Fetching Live, Movies & Series lists", loadingRow).apply {
            setCancelable(false)
        }
        loader.show()

        thread {
            val catsBySection = mutableMapOf<ContentSection, List<CategoryItem>>()
            val sectionsToFetch = if (portal.type == PortalType.M3U) {
                listOf(ContentSection.LIVE)
            } else {
                listOf(ContentSection.LIVE, ContentSection.VOD, ContentSection.SERIES)
            }
            for (sec in sectionsToFetch) {
                try {
                    val fetched = client.getCategories(portal, sec).filterNot { it.id == "ALL" }
                    catsBySection[sec] = fetched
                } catch (_: Exception) {
                    catsBySection[sec] = emptyList()
                }
            }

            runOnUiThread {
                loader.dismiss()
                showMultiSectionCheckboxDialog(portal, catsBySection, initialSection, onComplete)
            }
        }
    }

    private fun showMultiSectionCheckboxDialog(
        portal: PortalProfile,
        catsBySection: Map<ContentSection, List<CategoryItem>>,
        startSection: ContentSection,
        onComplete: () -> Unit
    ) {
        var selectedTab = startSection
        val checkedMap = mutableMapOf<ContentSection, MutableSet<String>>()

        for ((sec, list) in catsBySection) {
            val saved = store.getSelectedCategoryIds(portal.id, sec)
            checkedMap[sec] = if (saved != null) saved.toMutableSet() else list.map { it.id }.toMutableSet()
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        val tabRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val tabButtons = mutableMapOf<ContentSection, TextView>()

        val searchInput = styledDialogInput("Search categories (e.g. INDIA, HINDI, VIP)...", "")

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        val countLabel = TextView(this).apply {
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextSecondary)
        }
        val selectAllBtn = TextView(this).apply {
            text = "Tick All"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cAccentCyan)
            isFocusable = true
            background = focusableGlassCardBg(8)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val clearAllBtn = TextView(this).apply {
            text = "Untick All"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#F87171"))
            isFocusable = true
            background = focusableGlassCardBg(8)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        attachFocusZoom(selectAllBtn)
        attachFocusZoom(clearAllBtn)

        actionRow.addView(countLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actionRow.addView(selectAllBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(8)
        })
        actionRow.addView(clearAllBtn)

        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(listCol) }

        fun refreshCheckboxes() {
            val allInTab = catsBySection[selectedTab].orEmpty()
            val selectedSet = checkedMap.getOrPut(selectedTab) { mutableSetOf() }
            val filterText = searchInput.text.toString().trim()

            tabButtons.forEach { (sec, btn) ->
                val isActive = sec == selectedTab
                btn.background = if (isActive) {
                    focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 10)
                } else {
                    focusableGlassCardBg(10)
                }
                btn.setTextColor(if (isActive) Color.WHITE else cTextSecondary)
            }

            countLabel.text = "Selected: ${selectedSet.size} / ${allInTab.size}"
            listCol.removeAllViews()

            val visible = if (filterText.isBlank()) allInTab else {
                allInTab.filter { it.title.contains(filterText, true) }
            }

            if (visible.isEmpty()) {
                listCol.addView(TextView(this).apply {
                    text = "No categories found"
                    textSize = 14f
                    setTextColor(cTextSecondary)
                    setPadding(dp(8), dp(20), dp(8), dp(20))
                })
                return
            }

            visible.forEach { cat ->
                val cb = CheckBox(this).apply {
                    text = cat.title
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                    buttonTintList = ColorStateList.valueOf(cAccentCyan)
                    isFocusable = true
                    isChecked = selectedSet.contains(cat.id)
                    background = focusableCheckboxBg(10)
                    setPadding(dp(12), dp(11), dp(12), dp(11))
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) selectedSet.add(cat.id) else selectedSet.remove(cat.id)
                        countLabel.text = "Selected: ${selectedSet.size} / ${allInTab.size}"
                    }
                }
                val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(6)
                }
                listCol.addView(cb, lp)
            }
        }

        catsBySection.keys.forEach { sec ->
            val label = when (sec) {
                ContentSection.LIVE -> "Live TV"
                ContentSection.VOD -> "Movies"
                ContentSection.SERIES -> "Series"
            }
            val btn = TextView(this).apply {
                text = label
                textSize = 13.5f
                setTypeface(null, Typeface.BOLD)
                gravity = Gravity.CENTER
                isFocusable = true
                setPadding(dp(12), dp(9), dp(12), dp(9))
                setOnClickListener {
                    selectedTab = sec
                    searchInput.setText("")
                    refreshCheckboxes()
                }
            }
            attachFocusZoom(btn)
            tabButtons[sec] = btn
            tabRow.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                rightMargin = dp(6)
            })
        }

        selectAllBtn.setOnClickListener {
            val allInTab = catsBySection[selectedTab].orEmpty()
            val filterText = searchInput.text.toString().trim()
            val target = if (filterText.isBlank()) allInTab else allInTab.filter { it.title.contains(filterText, true) }
            checkedMap.getOrPut(selectedTab) { mutableSetOf() }.addAll(target.map { it.id })
            refreshCheckboxes()
        }

        clearAllBtn.setOnClickListener {
            val allInTab = catsBySection[selectedTab].orEmpty()
            val filterText = searchInput.text.toString().trim()
            val target = if (filterText.isBlank()) allInTab else allInTab.filter { it.title.contains(filterText, true) }
            checkedMap.getOrPut(selectedTab) { mutableSetOf() }.removeAll(target.map { it.id }.toSet())
            refreshCheckboxes()
        }

        searchInput.addTextChangedListener(SimpleWatcher { refreshCheckboxes() })

        val listHeight = (resources.displayMetrics.heightPixels * 0.38f).toInt().coerceIn(dp(180), dp(250))

        if (catsBySection.size > 1) root.addView(tabRow)
        root.addView(searchInput)
        root.addView(actionRow)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))

        val footerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        val showAllBtn = TextView(this).apply {
            text = "Show All"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            gravity = Gravity.CENTER
            isFocusable = true
            background = focusableGlassCardBg(12)
            setPadding(dp(14), dp(11), dp(14), dp(11))
        }
        val applyBtn = TextView(this).apply {
            text = "Apply Filter"
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            isFocusable = true
            background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 12)
            setPadding(dp(16), dp(11), dp(16), dp(11))
        }
        attachFocusZoom(showAllBtn)
        attachFocusZoom(applyBtn)

        footerRow.addView(showAllBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            rightMargin = dp(10)
        })
        footerRow.addView(applyBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f))
        root.addView(footerRow)

        refreshCheckboxes()

        val filterDialog = createGlassDialog("Filter Categories", "Use TV Remote Up/Down & OK to tick/untick", root)
        showAllBtn.setOnClickListener {
            for (sec in catsBySection.keys) store.saveSelectedCategoryIds(portal.id, sec, null)
            filterDialog.dismiss()
            onComplete()
        }
        applyBtn.setOnClickListener {
            for ((sec, list) in catsBySection) {
                val chosen = checkedMap[sec] ?: emptySet()
                if (chosen.size == list.size) {
                    store.saveSelectedCategoryIds(portal.id, sec, null)
                } else {
                    store.saveSelectedCategoryIds(portal.id, sec, chosen)
                }
            }
            toast("Filter applied!")
            filterDialog.dismiss()
            onComplete()
        }
        filterDialog.show()
        tabButtons[selectedTab]?.post { tabButtons[selectedTab]?.requestFocus() }
    }

    private fun showPortalOptionsDialog(portal: PortalProfile) {
        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(portal.name)
            .setItems(arrayOf("Filter Categories", "Edit Connection", "Delete")) { _, which ->
                when (which) {
                    0 -> openCategoryFilterDialog(portal, ContentSection.LIVE) { renderScreen() }
                    1 -> showPortalFormDialog(portal.type, portal)
                    else -> {
                        val list = store.getPortals().filterNot { it.id == portal.id }
                        store.savePortals(list)
                        renderScreen()
                    }
                }
            }
            .show()
    }

    private fun openPortal(portal: PortalProfile) {
        val loadingRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(10), dp(6), dp(10))
            addView(ProgressBar(this@MainActivity))
            addView(TextView(this@MainActivity).apply {
                text = "Connecting to ${portal.name}..."
                textSize = 14.5f
                setTextColor(cTextPrimary)
                setPadding(dp(16), 0, 0, 0)
            })
        }
        val progressDialog = createGlassDialog("Opening Portal", "Syncing server status", loadingRow).apply {
            setCancelable(false)
        }
        progressDialog.show()

        thread {
            try {
                val info = client.verifyAndConnect(portal)
                val updated = portal.copy(expiry = info)
                val all = store.getPortals().map { if (it.id == portal.id) updated else it }
                store.savePortals(all)
                runOnUiThread {
                    progressDialog.dismiss()
                    activePortal = updated
                    currentScreen = Screen.DASHBOARD
                    renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    progressDialog.dismiss()
                    AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
                        .setTitle("Portal Offline / Error")
                        .setMessage(e.localizedMessage ?: "Cannot connect to portal")
                        .setPositiveButton("Edit Portal") { _, _ -> showPortalFormDialog(portal.type, portal) }
                        .setNegativeButton("Close", null)
                        .show()
                }
            }
        }
    }

    // ==================== 2. PREMIUM DASHBOARD ====================
    private fun showDashboardScreen() {
        val portal = activePortal ?: return
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(8))
        }
        val backBtn = makeRemoteIconButton("←") { onBackPressedDispatcher.onBackPressed() }
        val title = TextView(this).apply {
            text = portal.name
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            setPadding(dp(10), 0, 0, 0)
        }
        val filterBtn = TextView(this).apply {
            text = "☑ Filter"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 10)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
                openCategoryFilterDialog(portal, ContentSection.LIVE) { renderScreen() }
            }
        }
        attachFocusZoom(filterBtn)
        val editBtn = makeRemoteIconButton("✎") { showPortalFormDialog(portal.type, portal) }
        topBar.addView(backBtn)
        topBar.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        topBar.addView(filterBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        })
        topBar.addView(editBtn)
        col.addView(topBar)

        val statusPill = TextView(this).apply {
            text = "●  ${portal.expiry}"
            textSize = 12f
            setTextColor(cEmerald)
            background = borderedBg(0x1810B981, 0x4410B981, 20, 1)
            setPadding(dp(12), dp(5), dp(12), dp(5))
        }
        col.addView(statusPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(18)
        })

        col.addView(
            makePremiumHeroCard(
                badgeText = "LIVE",
                gradColors = intArrayOf(Color.parseColor("#1E3A8A"), Color.parseColor("#0284C7")),
                title = "Live TV",
                subtitle = "HD & 4K Global Channels, Sports & News"
            ) { openSectionCategories(ContentSection.LIVE) }
        )
        if (portal.type != PortalType.M3U) {
            col.addView(
                makePremiumHeroCard(
                    badgeText = "VOD",
                    gradColors = intArrayOf(Color.parseColor("#7C2D12"), Color.parseColor("#EA580C")),
                    title = "Movies",
                    subtitle = "Latest Cinema, Bollywood & Multi-Audio HDR Films"
                ) { openSectionCategories(ContentSection.VOD) }
            )
            col.addView(
                makePremiumHeroCard(
                    badgeText = "SHOWS",
                    gradColors = intArrayOf(Color.parseColor("#4C1D95"), Color.parseColor("#9333EA")),
                    title = "Web Series",
                    subtitle = "Complete Seasons & Auto-Play Episodes"
                ) { openSectionCategories(ContentSection.SERIES) }
            )
        }

        val cwList = store.getContinueWatching(portal.id)
        if (cwList.isNotEmpty()) {
            col.addView(sectionHeader("Continue Watching"))
            col.addView(buildHorizontalMediaRow(portal, cwList))
        }

        val favList = store.getFavorites(portal.id)
        col.addView(sectionHeader("Favourite Channels & Movies"))
        if (favList.isEmpty()) {
            val hintCard = TextView(this).apply {
                text = "★  Tap the star icon on any channel or movie to pin it here."
                textSize = 13f
                setTextColor(cTextSecondary)
                background = borderedBg(cCard, cBorder, 14, 1)
                setPadding(dp(14), dp(14), dp(14), dp(14))
            }
            col.addView(hintCard)
        } else {
            col.addView(buildHorizontalMediaRow(portal, favList))
        }

        scroll.addView(col)
        contentContainer.addView(scroll, matchParams())
    }

    private fun makePremiumHeroCard(
        badgeText: String,
        gradColors: IntArray,
        title: String,
        subtitle: String,
        onClick: () -> Unit
    ): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            background = focusableGlassCardBg(18)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener { onClick() }
        }
        attachFocusZoom(card)

        val badge = TextView(this).apply {
            text = badgeText
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = gradientBg(gradColors, 14)
        }
        card.addView(badge, LinearLayout.LayoutParams(dp(54), dp(54)))

        val txtCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), 0, dp(8), 0)
        }
        txtCol.addView(TextView(this).apply {
            text = title
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
        })
        txtCol.addView(TextView(this).apply {
            text = subtitle
            textSize = 12f
            setTextColor(cTextSecondary)
            setPadding(0, dp(3), 0, 0)
        })
        card.addView(txtCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val arrow = TextView(this).apply {
            text = "›"
            textSize = 20f
            setTextColor(cTextPrimary)
            gravity = Gravity.CENTER
            background = roundedBg(cCardElevated, 10)
        }
        card.addView(arrow, LinearLayout.LayoutParams(dp(34), dp(34)))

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
            val isPoster = item.section != ContentSection.LIVE
            val cardW = if (isPoster) dp(112) else dp(134)
            val imgH = if (isPoster) dp(168) else dp(82)

            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isFocusable = true
                background = focusableGlassCardBg(14)
                setPadding(dp(7), dp(7), dp(7), dp(8))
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
            attachFocusZoom(card)

            val imgHolder = FrameLayout(this).apply {
                background = roundedBg(cCardElevated, 10)
                clipToOutline = true
            }
            val fallbackTxt = TextView(this).apply {
                text = item.name.take(2).uppercase(Locale.US)
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cTextSecondary)
                gravity = Gravity.CENTER
            }
            val img = ImageView(this).apply {
                scaleType = if (isPoster) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
            }
            imgHolder.addView(fallbackTxt, matchParams())
            imgHolder.addView(img, matchParams())
            if (item.logo.isNotBlank()) img.load(item.logo)

            card.addView(imgHolder, LinearLayout.LayoutParams(cardW, imgH))
            card.addView(TextView(this).apply {
                text = item.name
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cTextPrimary)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(7), 0, 0)
            }, LinearLayout.LayoutParams(cardW, ViewGroup.LayoutParams.WRAP_CONTENT))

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
        categoriesError = null
        renderScreen()

        thread {
            try {
                val allCats = client.getCategories(portal, section)
                val allowedIds = store.getSelectedCategoryIds(portal.id, section)
                val filteredCats = if (allowedIds == null) {
                    allCats
                } else {
                    allCats.filter { it.id == "ALL" || allowedIds.contains(it.id) }
                }
                runOnUiThread {
                    categoriesCache = filteredCats
                    categoriesError = null
                    if (currentScreen == Screen.CATEGORIES) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    categoriesError = e.localizedMessage ?: "Failed to load categories"
                    if (currentScreen == Screen.CATEGORIES) renderScreen()
                }
            }
        }
    }

    private fun showCategoriesScreen() {
        val portal = activePortal ?: return
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        topBar.addView(makeRemoteIconButton("←") { onBackPressedDispatcher.onBackPressed() })
        val secTitle = when (activeSection) {
            ContentSection.LIVE -> "Live TV"
            ContentSection.VOD -> "Movies"
            ContentSection.SERIES -> "Web Series"
        }
        topBar.addView(TextView(this).apply {
            text = secTitle
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            setPadding(dp(10), 0, 0, 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val filterBtn = TextView(this).apply {
            text = "☑ Filter"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 10)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            setOnClickListener {
                openCategoryFilterDialog(portal, activeSection) {
                    openSectionCategories(activeSection)
                }
            }
        }
        attachFocusZoom(filterBtn)
        topBar.addView(filterBtn)
        col.addView(topBar)

        val searchBox = styledDialogInput("Search categories...", "")
        col.addView(searchBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        })

        if (categoriesError != null) {
            col.addView(TextView(this).apply {
                text = "Error: $categoriesError"
                textSize = 14f
                setTextColor(Color.parseColor("#F87171"))
                setPadding(dp(8), dp(24), dp(8), dp(12))
            })
            val retryBtn = TextView(this).apply {
                text = "Retry"
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                isFocusable = true
                background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 12)
                setPadding(dp(20), dp(12), dp(20), dp(12))
                setOnClickListener { openSectionCategories(activeSection) }
            }
            col.addView(retryBtn)
            contentContainer.addView(col, matchParams())
            return
        }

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
                    isFocusable = true
                    background = focusableGlassCardBg(15)
                    setPadding(dp(14), dp(13), dp(16), dp(13))
                    setOnClickListener { openCategoryItems(cat) }
                }
                attachFocusZoom(card)

                val folderBadge = TextView(this).apply {
                    text = if (cat.id == "ALL") "★" else "▤"
                    textSize = 16f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = gradientBg(
                        if (cat.id == "ALL") intArrayOf(cAccentPurple, cAccent) else intArrayOf(cAccent, cAccentCyan),
                        11
                    )
                }
                card.addView(folderBadge, LinearLayout.LayoutParams(dp(42), dp(42)))
                card.addView(TextView(this).apply {
                    text = cat.title
                    textSize = 14.5f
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

    // ==================== 4. CHANNELS / MOVIES / EPISODES + CINEMA PLAYER ====================
    private fun openCategoryItems(cat: CategoryItem) {
        val portal = activePortal ?: return
        activeCategory = cat
        currentScreen = Screen.ITEMS
        rawItemsCache = emptyList()
        itemsError = null
        displayedItems = emptyList()
        searchQuery = ""
        sortMode = SortMode.DEFAULT
        renderScreen()

        thread {
            try {
                val items = client.getItems(portal, activeSection, cat.id)
                runOnUiThread {
                    rawItemsCache = items
                    itemsError = if (items.isEmpty()) "No items found in this category" else null
                    applyFilterAndSort()
                    if (currentScreen == Screen.ITEMS) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    itemsError = e.localizedMessage ?: "Failed to load items"
                    if (currentScreen == Screen.ITEMS) renderScreen()
                }
            }
        }
    }

    private fun openSeriesEpisodes(seriesItem: MediaContent) {
        val portal = activePortal ?: return
        activeSeries = seriesItem
        currentScreen = Screen.EPISODES
        rawItemsCache = emptyList()
        itemsError = null
        displayedItems = emptyList()
        searchQuery = ""
        renderScreen()

        thread {
            try {
                val eps = client.getSeriesEpisodes(portal, seriesItem)
                runOnUiThread {
                    rawItemsCache = eps
                    itemsError = if (eps.isEmpty()) "No episodes found" else null
                    applyFilterAndSort()
                    if (currentScreen == Screen.EPISODES) renderScreen()
                }
            } catch (e: Exception) {
                runOnUiThread {
                    itemsError = e.localizedMessage ?: "Failed to load episodes"
                    if (currentScreen == Screen.EPISODES) renderScreen()
                }
            }
        }
    }

    private fun getMeta(item: MediaContent): ItemSortMeta {
        return PortalClient.sortMetaMap["${item.section}_${item.id}"] ?: ItemSortMeta(
            addedTimestamp = item.id.filter { it.isDigit() }.toLongOrNull() ?: 0L,
            releaseYear = PortalClient.extractYearFromText(item.name)
        )
    }

    private fun applyFilterAndSort() {
        val filtered = if (searchQuery.isBlank()) rawItemsCache else {
            rawItemsCache.filter { it.name.contains(searchQuery, true) }
        }
        displayedItems = when (sortMode) {
            SortMode.DEFAULT -> filtered
            SortMode.NEWLY_ADDED -> filtered.sortedWith(
                compareByDescending<MediaContent> { getMeta(it).addedTimestamp }
                    .thenByDescending { it.id.filter { ch -> ch.isDigit() }.toLongOrNull() ?: 0L }
            )
            SortMode.LATEST_RELEASE -> filtered.sortedWith(
                compareByDescending<MediaContent> {
                    val y = getMeta(it).releaseYear
                    if (y > 0) y else PortalClient.extractYearFromText(it.name)
                }.thenByDescending { getMeta(it).addedTimestamp }
            )
            SortMode.POPULAR -> filtered.sortedWith(
                compareByDescending<MediaContent> { getMeta(it).popularityScore }
                    .thenByDescending { getMeta(it).addedTimestamp }
            )
            SortMode.NAME_ASC -> filtered.sortedBy { it.name.lowercase(Locale.US) }
            SortMode.NAME_DESC -> filtered.sortedByDescending { it.name.lowercase(Locale.US) }
            SortMode.NUM_ASC -> filtered.sortedBy { it.number }
            SortMode.NUM_DESC -> filtered.sortedByDescending { it.number }
        }
    }

    private fun getGridSpanCount(isPosterSection: Boolean): Int {
        val isLandscapeOrTv = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE ||
                resources.displayMetrics.widthPixels > resources.displayMetrics.heightPixels
        return if (isPosterSection) {
            if (isLandscapeOrTv) 5 else 3
        } else {
            if (isLandscapeOrTv) 4 else 2
        }
    }

    private fun showItemsScreen(isEpisodes: Boolean) {
        val portal = activePortal ?: return
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(8))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(10))
        }
        topBar.addView(makeRemoteIconButton("←") { onBackPressedDispatcher.onBackPressed() })
        topBar.addView(TextView(this).apply {
            text = if (isEpisodes) (activeSeries?.name ?: "Episodes") else (activeCategory?.title ?: "Channels")
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(10), 0, dp(6), 0)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val fsTopBtn = TextView(this).apply {
            text = "⛶ Fullscreen"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            background = focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 10)
            setPadding(dp(12), dp(7), dp(12), dp(7))
            visibility = if (currentPlayingItem != null && !store.useVlcPlayer) View.VISIBLE else View.GONE
            setOnClickListener { toggleFullscreen(true) }
        }
        attachFocusZoom(fsTopBtn)
        topFullscreenBtn = fsTopBtn

        val viewToggleBtn = makeRemoteIconButton(if (store.isGridView) "☰" else "⊞") {
            store.isGridView = !store.isGridView
            renderScreen()
        }
        val sortBtn = makeRemoteIconButton("⫶") { showSortDialog() }

        topBar.addView(fsTopBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        })
        topBar.addView(viewToggleBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = dp(6)
        })
        topBar.addView(sortBtn)
        col.addView(topBar)

        val inlineHeight = (resources.displayMetrics.heightPixels * 0.36f).toInt().coerceAtLeast(dp(260))
        val inlineBox = buildInlinePlayerBox()
        col.addView(inlineBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, inlineHeight).apply {
            bottomMargin = dp(10)
        })

        val searchInput = styledDialogInput(if (isEpisodes) "Search episodes..." else "Search channels or movies...", searchQuery)
        col.addView(searchInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        if (itemsError != null) {
            col.addView(TextView(this).apply {
                text = itemsError
                textSize = 14f
                setTextColor(cTextSecondary)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(32), dp(16), dp(16))
            })
            contentContainer.addView(col, matchParams())
            return
        }

        if (rawItemsCache.isEmpty()) {
            col.addView(ProgressBar(this), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(36)
            })
            contentContainer.addView(col, matchParams())
            return
        }

        val isPosterSection = activeSection != ContentSection.LIVE && !isEpisodes
        val spanCount = getGridSpanCount(isPosterSection)

        val recycler = RecyclerView(this).apply {
            layoutManager = if (store.isGridView) {
                GridLayoutManager(this@MainActivity, spanCount)
            } else {
                LinearLayoutManager(this@MainActivity)
            }
        }
        val adapter = MediaAdapter(portal, store.isGridView, isEpisodes, spanCount)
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
            background = borderedBg(Color.BLACK, cBorder, 14, 1)
            clipToOutline = true
            visibility = if (currentPlayingItem != null) View.VISIBLE else View.GONE
        }
        playerContainer = box

        // Inflate XML PlayerView with app:surface_type="surface_view" for direct hardware TV picture engine
        val pv = (LayoutInflater.from(this).inflate(R.layout.view_cinema_player, box, false) as PlayerView).apply {
            useController = true
            keepScreenOn = true
            resizeMode = if (isFullscreen) currentResizeMode else AspectRatioFrameLayout.RESIZE_MODE_FIT
            player = this@MainActivity.player
        }
        playerView = pv
        box.addView(pv, matchParams())
        applyCinemaPictureBoost(pv)

        val closeBtn = TextView(this).apply {
            text = "✕"
            textSize = 14f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            isFocusable = true
            background = focusableGlassCardBg(8)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = if (isFullscreen) View.GONE else View.VISIBLE
            setOnClickListener { stopInlinePlayer() }
        }
        miniCloseBtn = closeBtn
        box.addView(closeBtn, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
            topMargin = dp(8)
            rightMargin = dp(8)
        })

        val spinner = ProgressBar(this).apply { visibility = View.GONE }
        playerSpinner = spinner
        box.addView(spinner, FrameLayout.LayoutParams(dp(42), dp(42), Gravity.CENTER))

        val rightControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val pictureBtn = makePlayerPillButton(if (cinemaColorBoost) "✨ Cinema" else "Natural") { view ->
            cinemaColorBoost = !cinemaColorBoost
            (view as TextView).text = if (cinemaColorBoost) "✨ Cinema" else "Natural"
            playerView?.let { applyCinemaPictureBoost(it) }
            toast(if (cinemaColorBoost) "Cinema HDR Color Boost ON" else "Natural Color Mode")
        }
        val audioBtn = makePlayerPillButton("🔊 Audio") {
            showTrackSelectionDialog(C.TRACK_TYPE_AUDIO, "Select Audio Language")
        }
        val subBtn = makePlayerPillButton("💬 Sub") {
            showTrackSelectionDialog(C.TRACK_TYPE_TEXT, "Select Subtitles")
        }
        val zBtn = makePlayerPillButton(resizeLabel(currentResizeMode)) { view ->
            currentResizeMode = when (currentResizeMode) {
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                AspectRatioFrameLayout.RESIZE_MODE_FILL -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                else -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            }
            playerView?.resizeMode = currentResizeMode
            (view as TextView).text = resizeLabel(currentResizeMode)
        }
        zoomModeBtn = zBtn

        val fsBtn = makePlayerPillButton(if (isFullscreen) "🗗 Small" else "⛶ Full") {
            toggleFullscreen(!isFullscreen)
        }
        playerFullscreenBtn = fsBtn

        rightControls.addView(pictureBtn, pillMargin())
        rightControls.addView(audioBtn, pillMargin())
        rightControls.addView(subBtn, pillMargin())
        rightControls.addView(zBtn, pillMargin())
        rightControls.addView(fsBtn)

        box.addView(rightControls, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
            bottomMargin = dp(44)
            rightMargin = dp(12)
        })

        pv.setControllerVisibilityListener(PlayerView.ControllerVisibilityListener { visibility ->
            rightControls.visibility = visibility
            if (!isFullscreen) {
                closeBtn.visibility = visibility
            } else {
                closeBtn.visibility = View.GONE
            }
        })

        return box
    }

    private fun applyCinemaPictureBoost(pv: PlayerView) {
        val surface = pv.videoSurfaceView
        if (surface is SurfaceView && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            surface.setSecure(false)
        }
        if (cinemaColorBoost) {
            // Punchy Netflix/Hotstar-like contrast (1.12x), deep blacks, and rich saturation (1.18x)
            val contrast = 1.12f
            val translate = (-0.5f * contrast + 0.5f) * 255f
            val contrastMatrix = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f
                )
            )
            val satMatrix = ColorMatrix().apply { setSaturation(1.18f) }
            contrastMatrix.postConcat(satMatrix)
            val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(contrastMatrix) }
            pv.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            pv.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    private fun makePlayerPillButton(label: String, onClick: (View) -> Unit) = TextView(this).apply {
        text = label
        textSize = 11.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(Color.WHITE)
        isFocusable = true
        background = focusableGlassCardBg(8)
        setPadding(dp(9), dp(6), dp(9), dp(6))
        setOnClickListener { onClick(this) }
    }

    private fun pillMargin() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { rightMargin = dp(5) }

    private fun showTrackSelectionDialog(trackType: Int, dialogTitle: String) {
        val exo = player ?: return
        val tracks = exo.currentTracks

        data class TrackChoice(
            val label: String,
            val group: androidx.media3.common.Tracks.Group?,
            val trackIndex: Int,
            val isSelected: Boolean
        )

        val choices = mutableListOf<TrackChoice>()
        if (trackType == C.TRACK_TYPE_TEXT) {
            val isDisabled = exo.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
            choices.add(TrackChoice("Off (No Subtitles)", null, -1, isDisabled))
        }

        for (group in tracks.groups) {
            if (group.type == trackType) {
                for (i in 0 until group.length) {
                    if (!group.isTrackSupported(i)) continue
                    val fmt = group.getTrackFormat(i)
                    val langCode = fmt.language ?: ""
                    val langDisplay = if (langCode.isNotBlank() && langCode != "und") {
                        Locale(langCode).getDisplayLanguage(Locale.ENGLISH).replaceFirstChar { it.uppercase() }
                    } else ""
                    val rawLabel = fmt.label ?: ""
                    val finalName = listOf(langDisplay, rawLabel)
                        .filter { it.isNotBlank() }
                        .distinct()
                        .joinToString(" • ")
                        .ifBlank { "Track ${choices.size + 1}" }
                    choices.add(TrackChoice(finalName, group, i, group.isTrackSelected(i)))
                }
            }
        }

        if (choices.isEmpty() || (trackType == C.TRACK_TYPE_TEXT && choices.size == 1)) {
            toast(if (trackType == C.TRACK_TYPE_AUDIO) "Only 1 audio track available in this stream" else "No subtitles available in this stream")
            return
        }

        val labels = choices.map { it.label }.toTypedArray()
        val checkedIndex = choices.indexOfFirst { it.isSelected }.coerceAtLeast(0)

        AlertDialog.Builder(this, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle(dialogTitle)
            .setSingleChoiceItems(labels, checkedIndex) { dialog, which ->
                val chosen = choices[which]
                val builder = exo.trackSelectionParameters.buildUpon()
                if (chosen.group == null) {
                    builder.setTrackTypeDisabled(trackType, true)
                } else {
                    builder.setTrackTypeDisabled(trackType, false)
                    builder.setOverrideForType(TrackSelectionOverride(chosen.group.mediaTrackGroup, chosen.trackIndex))
                }
                exo.trackSelectionParameters = builder.build()
                toast("Selected: ${chosen.label}")
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun resizeLabel(mode: Int): String = when (mode) {
        AspectRatioFrameLayout.RESIZE_MODE_FILL -> "FILL"
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "ZOOM"
        else -> "FIT"
    }

    private fun playMediaItem(portal: PortalProfile, item: MediaContent) {
        currentPlayingItem = item
        streamRecoveryAttempts = 0
        lastRecoveryTimeMs = 0L
        store.addContinueWatching(portal.id, item)

        playerContainer?.visibility = View.VISIBLE
        topFullscreenBtn?.visibility = if (!store.useVlcPlayer) View.VISIBLE else View.GONE
        playerSpinner?.visibility = View.VISIBLE

        thread {
            try {
                val finalUrl = client.resolvePlayableUrl(portal, item, forceNewToken = false)
                val headers = client.getPlaybackHeaders(portal)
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
                        httpDataSourceFactory?.setDefaultRequestProperties(headers)
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        playerView?.keepScreenOn = true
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
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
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
        playerView?.keepScreenOn = false
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        currentPlayingItem = null
        playerContainer?.visibility = View.GONE
        topFullscreenBtn?.visibility = View.GONE
    }

    private fun toggleFullscreen(enable: Boolean) {
        val box = playerContainer ?: return
        isFullscreen = enable
        val insetsController = WindowCompat.getInsetsController(window, window.decorView)

        if (enable) {
            (box.parent as? ViewGroup)?.removeView(box)
            box.setBackgroundColor(Color.BLACK)
            // Edge-to-edge full TV screen (ZOOM removes black bars without stretching faces)
            playerView?.resizeMode = currentResizeMode
            zoomModeBtn?.text = resizeLabel(currentResizeMode)
            fullscreenContainer.removeAllViews()
            fullscreenContainer.addView(box, matchParams())
            fullscreenContainer.visibility = View.VISIBLE
            fullscreenContainer.bringToFront()
            contentContainer.visibility = View.GONE

            miniCloseBtn?.visibility = View.GONE
            playerFullscreenBtn?.text = "🗗 Small"
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE

            WindowCompat.setDecorFitsSystemWindows(window, false)
            insetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            insetsController.hide(WindowInsetsCompat.Type.systemBars())
            playerView?.showController()
            playerFullscreenBtn?.post { playerFullscreenBtn?.requestFocus() }
        } else {
            WindowCompat.setDecorFitsSystemWindows(window, true)
            insetsController.show(WindowInsetsCompat.Type.systemBars())
            box.background = borderedBg(Color.BLACK, cBorder, 14, 1)
            fullscreenContainer.removeAllViews()
            fullscreenContainer.visibility = View.GONE
            contentContainer.visibility = View.VISIBLE
            playerFullscreenBtn?.text = "⛶ Full"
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
        val listCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var sortDialog: Dialog? = null
        var focusedTarget: View? = null

        SortMode.values().forEach { mode ->
            val isSelected = mode == sortMode
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isFocusable = true
                background = if (isSelected) {
                    focusableGradientBg(intArrayOf(cAccent, cAccentCyan), 12)
                } else {
                    focusableGlassCardBg(12)
                }
                setPadding(dp(12), dp(11), dp(14), dp(11))
                setOnClickListener {
                    sortMode = mode
                    applyFilterAndSort()
                    sortDialog?.dismiss()
                    renderScreen()
                }
            }
            attachFocusZoom(row)

            val badge = TextView(this).apply {
                text = mode.badge
                textSize = 10f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                background = roundedBg(if (isSelected) 0x33000000 else cCardElevated, 8)
            }
            row.addView(badge, LinearLayout.LayoutParams(dp(42), dp(28)))

            row.addView(TextView(this).apply {
                text = mode.label
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
                setTextColor(if (isSelected) Color.WHITE else cTextPrimary)
                setPadding(dp(12), 0, dp(8), 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

            row.addView(TextView(this).apply {
                text = if (isSelected) "●" else "○"
                textSize = 16f
                setTextColor(if (isSelected) Color.WHITE else cTextSecondary)
            })

            if (isSelected) focusedTarget = row
            listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })
        }

        val scroll = ScrollView(this).apply { addView(listCol) }
        sortDialog = createGlassDialog("Sort By", "Choose upload date, latest release, popular or name order", scroll)
        sortDialog.show()
        focusedTarget?.post { focusedTarget?.requestFocus() }
    }

    // ==================== 5. PREMIUM SETTINGS SCREEN ====================
    private fun showSettingsScreen() {
        val scroll = ScrollView(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(16))
        }
        topBar.addView(makeRemoteIconButton("←") { onBackPressedDispatcher.onBackPressed() })
        topBar.addView(TextView(this).apply {
            text = "Settings"
            textSize = 24f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            setPadding(dp(10), 0, 0, 0)
        })
        col.addView(topBar)

        col.addView(settingsLabel("VIDEO ENGINE"))
        val playerCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = borderedBg(cCard, cBorder, 16, 1)
        }
        playerCard.addView(makePlayerChoiceRow("Media3 Cinema HDR (SurfaceView)", "▶", !store.useVlcPlayer) {
            store.useVlcPlayer = false
            renderScreen()
        })
        playerCard.addView(makePlayerChoiceRow("External VLC Player", "◈", store.useVlcPlayer) {
            store.useVlcPlayer = true
            renderScreen()
        })
        col.addView(playerCard)

        col.addView(settingsLabel("PLAYBACK & PIP"))
        val playbackCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = borderedBg(cCard, cBorder, 16, 1)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val autoNextSwitch = Switch(this).apply {
            text = "Auto-play Next Episode"
            textSize = 15.5f
            setTextColor(cTextPrimary)
            isFocusable = true
            background = focusableCheckboxBg(10)
            isChecked = store.autoNextEpisode
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnCheckedChangeListener { _, checked -> store.autoNextEpisode = checked }
        }
        playbackCard.addView(autoNextSwitch)

        val pipRow = TextView(this).apply {
            text = "Picture-in-Picture  •  Press Home while playing"
            textSize = 13f
            setTextColor(cTextSecondary)
            setPadding(dp(8), dp(6), dp(8), dp(10))
        }
        playbackCard.addView(pipRow)
        col.addView(playbackCard)

        col.addView(settingsLabel("WATCH HISTORY"))
        val historyCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = borderedBg(cCard, cBorder, 16, 1)
            setPadding(dp(14), dp(8), dp(14), dp(8))
        }
        val historySwitch = Switch(this).apply {
            text = "Track Continue Watching"
            textSize = 15.5f
            setTextColor(cTextPrimary)
            isFocusable = true
            background = focusableCheckboxBg(10)
            isChecked = store.trackHistory
            setPadding(dp(8), dp(10), dp(8), dp(10))
            setOnCheckedChangeListener { _, checked -> store.trackHistory = checked }
        }
        historyCard.addView(historySwitch)
        col.addView(historyCard)

        col.addView(settingsLabel("STORAGE"))
        val clearBtn = TextView(this).apply {
            text = "Clear Poster & Image Cache"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(cTextPrimary)
            isFocusable = true
            background = focusableGlassCardBg(16)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            setOnClickListener {
                cacheDir.deleteRecursively()
                toast("Image cache cleared")
            }
        }
        attachFocusZoom(clearBtn)
        col.addView(clearBtn)

        scroll.addView(col)
        contentContainer.addView(scroll, matchParams())
    }

    private fun makePlayerChoiceRow(title: String, icon: String, selected: Boolean, onClick: () -> Unit): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isFocusable = true
            background = focusableGlassCardBg(14)
            setPadding(dp(14), dp(14), dp(16), dp(14))
            setOnClickListener { onClick() }
            addView(TextView(this@MainActivity).apply {
                text = icon
                textSize = 16f
                setTextColor(cAccentCyan)
                setPadding(0, 0, dp(12), 0)
            })
            addView(TextView(this@MainActivity).apply {
                text = title
                textSize = 15.5f
                setTextColor(cTextPrimary)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = if (selected) "✓" else ""
                textSize = 18f
                setTypeface(null, Typeface.BOLD)
                setTextColor(cAccentCyan)
            })
        }
    }

    // ==================== 3-COL / 5-COL ZERO-STRETCH 2:3 POSTER ADAPTER ====================
    private inner class MediaAdapter(
        private val portal: PortalProfile,
        private val gridMode: Boolean,
        private val isEpisodes: Boolean,
        private val spanCount: Int
    ) : RecyclerView.Adapter<MediaAdapter.VH>() {

        inner class VH(
            val root: LinearLayout,
            val logo: ImageView,
            val fallbackText: TextView,
            val name: TextView,
            val sub: TextView,
            val star: TextView
        ) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val isPosterSection = activeSection != ContentSection.LIVE && !isEpisodes

            return if (gridMode) {
                val card = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    isFocusable = true
                    background = focusableGlassCardBg(12)
                    setPadding(dp(5), dp(5), dp(5), dp(8))
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        setMargins(dp(4), dp(4), dp(4), dp(4))
                    }
                }
                attachFocusZoom(card)

                val availableWidth = resources.displayMetrics.widthPixels - dp(24) - (spanCount * dp(18))
                val colWidth = (availableWidth / spanCount).coerceAtLeast(dp(80))
                val imgHeight = if (isPosterSection) {
                    (colWidth * 1.48f).toInt()
                } else {
                    (colWidth * 0.65f).toInt().coerceAtLeast(dp(80))
                }

                val topBox = FrameLayout(this@MainActivity).apply {
                    background = gradientBg(intArrayOf(Color.parseColor("#1A2338"), Color.parseColor("#111726")), 9)
                    clipToOutline = true
                }

                val fallbackText = TextView(this@MainActivity).apply {
                    textSize = 18f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextSecondary)
                    gravity = Gravity.CENTER
                    setPadding(dp(8), dp(8), dp(8), dp(8))
                }
                val logo = ImageView(this@MainActivity).apply {
                    scaleType = if (isPosterSection) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                    if (!isPosterSection) setPadding(dp(8), dp(8), dp(8), dp(8))
                }
                val star = TextView(this@MainActivity).apply {
                    textSize = 14f
                    isFocusable = true
                    background = focusableGlassCardBg(7)
                    setPadding(dp(6), dp(1), dp(6), dp(1))
                }
                topBox.addView(fallbackText, matchParams())
                topBox.addView(logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, imgHeight))
                topBox.addView(star, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(5)
                    rightMargin = dp(5)
                })
                card.addView(topBox, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, imgHeight))

                val name = TextView(this@MainActivity).apply {
                    textSize = if (spanCount >= 3) 12f else 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(2), dp(6), dp(2), dp(1))
                }
                val sub = TextView(this@MainActivity).apply {
                    textSize = 10f
                    setTextColor(cAccentCyan)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(2), 0, dp(2), 0)
                }
                card.addView(name)
                card.addView(sub)
                VH(card, logo, fallbackText, name, sub, star)
            } else {
                val row = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isFocusable = true
                    background = focusableGlassCardBg(14)
                    setPadding(dp(10), dp(10), dp(14), dp(10))
                    layoutParams = ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = dp(8)
                    }
                }
                attachFocusZoom(row)

                val thumbW = if (isPosterSection) dp(64) else dp(58)
                val thumbH = if (isPosterSection) dp(96) else dp(58)
                val thumbBox = FrameLayout(this@MainActivity).apply {
                    background = gradientBg(intArrayOf(Color.parseColor("#1A2338"), Color.parseColor("#111726")), 10)
                    clipToOutline = true
                }
                val fallbackText = TextView(this@MainActivity).apply {
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextSecondary)
                    gravity = Gravity.CENTER
                }
                val logo = ImageView(this@MainActivity).apply {
                    scaleType = if (isPosterSection) ImageView.ScaleType.CENTER_CROP else ImageView.ScaleType.FIT_CENTER
                }
                thumbBox.addView(fallbackText, matchParams())
                thumbBox.addView(logo, matchParams())
                row.addView(thumbBox, LinearLayout.LayoutParams(thumbW, thumbH))

                val textCol = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14), 0, dp(8), 0)
                }
                val name = TextView(this@MainActivity).apply {
                    textSize = 15.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(cTextPrimary)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sub = TextView(this@MainActivity).apply {
                    textSize = 11.5f
                    setTextColor(cAccentCyan)
                    setPadding(0, dp(4), 0, 0)
                }
                textCol.addView(name)
                textCol.addView(sub)
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                val star = TextView(this@MainActivity).apply {
                    textSize = 21f
                    isFocusable = true
                    background = focusableGlassCardBg(8)
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                }
                row.addView(star)
                VH(row, logo, fallbackText, name, sub, star)
            }
        }

        override fun getItemCount(): Int = displayedItems.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = displayedItems[position]
            val meta = getMeta(item)
            val isCurrentlyPlaying = currentPlayingItem?.id == item.id && currentPlayingItem?.section == item.section
            holder.name.text = item.name
            holder.fallbackText.text = item.name.take(2).uppercase(Locale.US)

            val yearSuffix = if (meta.releaseYear > 0) " • ${meta.releaseYear}" else ""
            holder.sub.text = when {
                item.isSeriesContainer -> if (gridMode) "SERIES$yearSuffix" else "SERIES$yearSuffix • View Episodes"
                isCurrentlyPlaying && !store.useVlcPlayer -> if (gridMode) "▶ PLAYING" else "▶ PLAYING • Press OK again for Fullscreen"
                isEpisodes -> "EPISODE ${item.number}"
                activeSection == ContentSection.VOD -> "HDR$yearSuffix"
                else -> "CH ${item.number}"
            }

            if (item.logo.isNotBlank()) {
                holder.logo.visibility = View.VISIBLE
                holder.logo.load(item.logo) {
                    listener(
                        onError = { _, _ -> holder.logo.visibility = View.GONE },
                        onSuccess = { _, _ -> holder.logo.visibility = View.VISIBLE }
                    )
                }
            } else {
                holder.logo.setImageDrawable(null)
                holder.logo.visibility = View.GONE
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
                } else if (isCurrentlyPlaying && !store.useVlcPlayer && !isFullscreen) {
                    toggleFullscreen(true)
                } else {
                    val prevId = currentPlayingItem?.id
                    playMediaItem(portal, item)
                    notifyItemChanged(position)
                    if (prevId != null && prevId != item.id) {
                        val oldIdx = displayedItems.indexOfFirst { it.id == prevId }
                        if (oldIdx >= 0) notifyItemChanged(oldIdx)
                    }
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
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        player?.release()
        player = null
        super.onDestroy()
    }

    // ==================== HIGH-CONTRAST TV REMOTE FOCUS & UI HELPERS ====================
    private fun attachFocusZoom(view: View) {
        view.setOnFocusChangeListener { v, hasFocus ->
            val scale = if (hasFocus) 1.03f else 1.0f
            v.animate().scaleX(scale).scaleY(scale).setDuration(120).start()
        }
    }

    private fun roundedBg(color: Int, radiusDp: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(color)
    }

    private fun borderedBg(fillColor: Int, strokeColor: Int, radiusDp: Int, strokeDp: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fillColor)
        setStroke(dp(strokeDp), strokeColor)
    }

    private fun gradientBg(colors: IntArray, radiusDp: Int) = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        colors
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun borderedGradientBg(colors: IntArray, strokeColor: Int, radiusDp: Int, strokeDp: Int) = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        colors
    ).apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radiusDp).toFloat()
        setStroke(dp(strokeDp), strokeColor)
    }

    private fun focusableGlassCardBg(radiusDp: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(cCardFocused)
            setStroke(dp(3), Color.WHITE)
        })
        addState(intArrayOf(), GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(cCard)
            setStroke(dp(1), cBorder)
        })
    }

    private fun focusableCheckboxBg(radiusDp: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(cCardFocused)
            setStroke(dp(3), Color.WHITE)
        })
        addState(intArrayOf(), GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setColor(0x55131927)
            setStroke(dp(1), cBorder)
        })
    }

    private fun focusableGradientBg(colors: IntArray, radiusDp: Int) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            colors
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(3), Color.WHITE)
        })
        addState(intArrayOf(), GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            colors
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(radiusDp).toFloat()
        })
    }

    private fun makeRemoteIconButton(symbol: String, onClick: () -> Unit) = TextView(this).apply {
        text = symbol
        textSize = 19f
        setTextColor(cTextPrimary)
        gravity = Gravity.CENTER
        isFocusable = true
        background = focusableGlassCardBg(11)
        setPadding(dp(11), dp(6), dp(11), dp(6))
        setOnClickListener { onClick() }
    }

    private fun styledDialogInput(hintText: String, initial: String) = EditText(this).apply {
        hint = hintText
        setText(initial)
        textSize = 14f
        setSingleLine(true)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        setTextColor(cTextPrimary)
        setHintTextColor(cTextSecondary)
        background = focusableGlassCardBg(12)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    private fun inputLp() = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply { bottomMargin = dp(10) }

    private fun sectionHeader(title: String) = TextView(this).apply {
        text = title
        textSize = 16.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(cTextPrimary)
        setPadding(dp(2), dp(18), 0, dp(10))
    }

    private fun settingsLabel(title: String) = TextView(this).apply {
        text = title
        textSize = 11.5f
        setTypeface(null, Typeface.BOLD)
        setTextColor(cAccentCyan)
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
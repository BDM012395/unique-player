// Build trigger: add swipeable movie-only Home hero carousel.
package com.manutech.universalstreamplayer

import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Rect
import android.os.Bundle
import android.app.Dialog
import android.app.PictureInPictureParams
import android.app.PendingIntent
import android.app.RemoteAction
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.content.pm.ActivityInfo
import android.view.View
import android.view.ViewGroup
import android.view.ScaleGestureDetector
import android.view.WindowManager
import android.text.InputType
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.LocalMediaDrmCallback
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.ui.PlayerView
import com.startapp.sdk.adsbase.StartAppAd.AdMode
import java.util.UUID
import java.net.HttpURLConnection
import java.net.URL
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import android.util.Base64

@UnstableApi
class MainActivity : AppCompatActivity() {
    private lateinit var pv: PlayerView
    private lateinit var url: EditText
    private lateinit var status: TextView
    private lateinit var rootContent: LinearLayout
    private lateinit var rootFrame: FrameLayout
    private lateinit var rootScroll: ScrollView
    private lateinit var bottomNavigation: LinearLayout
    private var sectionScreenContainer: LinearLayout? = null
    private var sectionPlayerOriginalParent: ViewGroup? = null
    private var sectionPlayerOriginalIndex: Int = -1
    private var sectionPlayerOriginalParams: ViewGroup.LayoutParams? = null
    private var activeBottomSection: String = "Home"
    // Invalidates delayed catalog callbacks when the user switches sections.
    private var sectionNavigationGeneration: Long = 0L
    private lateinit var playerContainer: FrameLayout
    private var isFullscreen = false
    private var pipRequestInProgress = false
    private val pipVisibilityState = LinkedHashMap<View, Int>()
    private val pipSizeState = LinkedHashMap<View, Pair<Int, Int>>()
    private var pipRootContentPadding: IntArray? = null
    private var player: ExoPlayer? = null
    @Volatile private var playbackRequestGeneration = 0
    private var currentPlaybackUri: Uri? = null
    private var currentPlaybackHeaders: Map<String, String> = emptyMap()
    private var currentPlaybackMime: String? = null
    private var currentPlaybackDrmPackage: JSONObject? = null
    private var currentPlaybackClearKey: String? = null
    private val channels = mutableListOf<Pair<String,String>>()
    private var drmUuid: UUID? = null
    private var licenseUrl: String? = null
    private var currentSpeed = 1.0f
    private var backgroundAudioOnly = false
    private var playerControlsLocked = false
    private var preAudioOnlySurfaceVisibility = View.VISIBLE
    private var currentResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
    private var savedRootContentPadding: IntArray? = null
    private var savedRootScrollPadding: IntArray? = null
    private var fullscreenOriginalParent: android.view.ViewGroup? = null
    private var fullscreenOriginalIndex: Int = -1
    private var fullscreenOriginalLayoutParams: android.view.ViewGroup.LayoutParams? = null
    private var fullscreenOriginalResizeMode: Int? = null
    private var videoZoom = 1f
    private var gestureStartX = 0f
    private var gestureStartY = 0f
    private var gestureStartVolume = 0
    private var gestureStartBrightness = 0.5f
    private var activeVerticalGesture = false
    private var gestureIndicator: LinearLayout? = null
    private var gestureIndicatorValue: TextView? = null
    private var gestureIndicatorBar: ProgressBar? = null
    private val gestureUiHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val hideGestureIndicator = Runnable { gestureIndicator?.visibility = View.GONE }
    private lateinit var zoomDetector: ScaleGestureDetector

    private data class LibraryEntry(val title: String, val uri: String, val category: String, val isPlaylist: Boolean = false, val logo: String = "", val language: String = "Other", val source: String = "user", val seriesName: String = "", val seasonName: String = "", val episodeNumber: Int = 0)
    private val libraryEntries = mutableListOf<LibraryEntry>()
    private val iptvLogoCache = object : android.util.LruCache<String, android.graphics.Bitmap>(4 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap): Int = value.byteCount / 1024
    }
    private val iptvLogoLoads = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val iptvLogoExecutor = java.util.concurrent.ThreadPoolExecutor(
        4, 4, 30L, java.util.concurrent.TimeUnit.SECONDS,
        java.util.concurrent.LinkedBlockingQueue(160)
    ) { task -> Thread(task, "iptv-logo-loader").apply { isDaemon = true } }
    private val libraryPrefs by lazy { getSharedPreferences("nova_local_library", MODE_PRIVATE) }

    private val playlistPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importPlaylist(it) }
    }
    private val mediaPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { importMedia(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Test ads only while validating the integration; disable before production release.
        com.startapp.sdk.adsbase.StartAppSDK.setTestAdsEnabled(BuildConfig.DEBUG)
        com.startapp.sdk.adsbase.StartAppSDK.init(this, "211255189")
        recordAdDiagnostic("SDK_INIT_CALLED appId=211255189 sdkVersion=" + runCatching { com.startapp.sdk.adsbase.StartAppSDK.getVersion() }.getOrDefault("unknown") + " buildDebug=" + BuildConfig.DEBUG)
        // Preload an automatic Start.io ad for the pre-roll before video playback; SDK 5.5.2 exposes the listener overload.
        loadStartIoPreRoll()
        // Preload an interstitial instance for section-entry placements.
        loadStartIoInterstitial()
        setContentView(R.layout.activity_main)
        setupStartIoBanner()
        // One startup interstitial attempt after the first screen is ready; never block app launch.
        window.decorView.postDelayed({ showStartIoInterstitial() }, 1800L)
        rootFrame = findViewById(R.id.root_frame)
        installBottomNavigation()
        rootContent = findViewById(R.id.root_content)
        showBrandSplash()
        rootScroll = findViewById(R.id.root_scroll)
        // Reserve a true non-interactive safe area above Android Back/Home navigation.
        // Keep the final home-screen controls scrollable but never underneath system buttons.
        rootScroll.clipToPadding = false
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { view, insets ->
            if (isFullscreen) view.setPadding(0, 0, 0, 0) else {
                val navBottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                val safeBottom = navBottom + dp(88)
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, safeBottom)
            }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(rootScroll)
        playerContainer = findViewById(R.id.player_container)
        pv = findViewById(R.id.player_view)
        applySavedPlayerLanguageDefaults()
        pv.controllerShowTimeoutMs = 2500
        pv.setControllerHideOnTouch(true)
        pv.setControllerAutoShow(false)
        installGestureIndicator()
        url = findViewById(R.id.url_input)
        status = findViewById(R.id.status_text)
        zoomDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                if (!isFullscreen || isInPictureInPictureMode) return false
                videoZoom = (videoZoom * detector.scaleFactor).coerceIn(1f, 4f)
                playerContainer.scaleX = videoZoom
                playerContainer.scaleY = videoZoom
                return true
            }
        })
        val playerTapDetector = android.view.GestureDetector(this, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event: android.view.MotionEvent): Boolean = true
            override fun onSingleTapConfirmed(event: android.view.MotionEvent): Boolean {
                if (playerControlsLocked) return true
                if (pv.isControllerFullyVisible) pv.hideController() else pv.showController()
                return true
            }
            override fun onDoubleTap(event: android.view.MotionEvent): Boolean {
                if (!playerControlsLocked) {
                    if (player?.isPlaying == true) player?.pause() else player?.play()
                }
                return true
            }
        })
        pv.setOnTouchListener { _, event ->
            if (!isFullscreen || isInPictureInPictureMode) {
                false
            } else {
                playerTapDetector.onTouchEvent(event)
                zoomDetector.onTouchEvent(event)
                val audio = getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                val maxVolume = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                when (event.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        gestureStartX = event.x
                        gestureStartY = event.y
                        gestureStartVolume = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                        val currentBrightness = window.attributes.screenBrightness
                        gestureStartBrightness = if (currentBrightness in 0.01f..1f) currentBrightness else 0.5f
                        activeVerticalGesture = false
                        true
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (playerControlsLocked) return@setOnTouchListener true
                        val dx = event.x - gestureStartX
                        val dy = event.y - gestureStartY
                        if (kotlin.math.abs(dy) > dpGestureThreshold() && kotlin.math.abs(dy) > kotlin.math.abs(dx) * 1.25f) {
                            activeVerticalGesture = true
                            val fraction = (-dy / playerContainer.height.coerceAtLeast(1).toFloat()).coerceIn(-1f, 1f)
                            if (gestureStartX < pv.width / 2f) {
                                val params = window.attributes
                                params.screenBrightness = (gestureStartBrightness + fraction).coerceIn(0.02f, 1f)
                                window.attributes = params
                                showGestureIndicator("☼", (params.screenBrightness * 100).toInt())
                            } else {
                                val newVolume = (gestureStartVolume + fraction * maxVolume).toInt().coerceIn(0, maxVolume)
                                audio.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, newVolume, 0)
                                showGestureIndicator("♪", newVolume * 100 / maxVolume)
                            }
                            true
                        } else activeVerticalGesture
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                        val handled = activeVerticalGesture
                        activeVerticalGesture = false
                        if (handled) gestureUiHandler.postDelayed(hideGestureIndicator, 550)
                        true
                    }
                    else -> true
                }
            }
        }
        loadLocalLibrary()
        loadCachedMediaCatalog()
        refreshRemoteMediaCatalog { renderHomeCatalogRows() }
        // Stream health is checked centrally against online source playlists, never against phone library entries.
        // Stop any older periodic refresh previously scheduled by an installed version.
        androidx.work.WorkManager.getInstance(applicationContext).apply {
            cancelUniqueWork("nova_iptv_periodic_refresh")
            // Stop any periodic phone-library health checker left by an older APK.
            cancelUniqueWork("universal_player_link_health_check")
        }
        findViewById<Button>(R.id.live_sports_button).visibility = View.GONE
        findViewById<Button>(R.id.movies_button).visibility = View.GONE
        findViewById<Button>(R.id.series_button).visibility = View.GONE
        findViewById<Button>(R.id.iptv_button).visibility = View.GONE
        findViewById<ImageButton>(R.id.home_menu_button).setOnClickListener { showAppDrawer() }
        findViewById<ImageButton>(R.id.home_search_button).setOnClickListener { showContentSearchDialog() }
        handleIncomingVideoIntent(intent)
        // The app reads only the centrally verified online IPTV catalog.
        checkOnlineCatalogUpdates()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        when (intent.action) {
            ACTION_PIP_CLOSE -> {
                player?.let { exo ->
                    exo.pause()
                    exo.stop()
                    exo.clearMediaItems()
                }
                finishAndRemoveTask()
            }
            else -> handleIncomingVideoIntent(intent)
        }
    }

    // PiP app action: close the player and stop playback.
    private fun buildPipActions(): List<RemoteAction> {
        val closeIntent = android.content.Intent(this, MainActivity::class.java).apply { action = ACTION_PIP_CLOSE }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_IMMUTABLE else 0)
        val closePending = PendingIntent.getActivity(this, 702, closeIntent, flags)
        return listOf(
            RemoteAction(Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), "Close", "Close player and stop playback", closePending)
        )
    }

    private fun stopPreviousPlaybackForIncomingLink() {
        synchronized(this) { playbackRequestGeneration++ }
        player?.let { exo ->
            exo.playWhenReady = false
            exo.stop()
            exo.clearMediaItems()
        }
        if (isFullscreen) exitFullscreen()
    }

    private fun handleIncomingVideoIntent(incoming: android.content.Intent?) {
        if (incoming == null) return
        // Invalidate any slower MPD inspection started for a previous incoming intent.
        synchronized(this) { playbackRequestGeneration++ }

        val action = incoming.action
        // Older working builds handed the resolved media URL and its browser
        // request context to the player through these extras. Read them for
        // ACTION_VIEW as well as custom actions; otherwise ACTION_VIEW returns
        // early and silently drops Referer/Cookie/User-Agent.
        val explicitMediaUrl = incoming.getStringExtra("media_url")
            ?.trim()?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        val intentHeaders = linkedMapOf<String, String>()
        incoming.getStringExtra("media_user_agent")?.takeIf { it.isNotBlank() }?.let { intentHeaders["User-Agent"] = it }
        incoming.getStringExtra("media_referer")?.takeIf { it.isNotBlank() }?.let { intentHeaders["Referer"] = it }
        incoming.getStringExtra("media_cookie")?.takeIf { it.isNotBlank() }?.let { intentHeaders["Cookie"] = it }
        // Optional JSON header map supplied by compatible external media senders.
        incoming.getStringExtra("media_headers")?.takeIf { it.isNotBlank() }?.let { raw ->
            runCatching {
                val obj = JSONObject(raw)
                obj.keys().forEach { key ->
                    obj.optString(key).takeIf { it.isNotBlank() }?.let { intentHeaders[key] = it }
                }
            }.onFailure { android.util.Log.w("UniversalPlayerIntent", "Ignoring malformed media_headers", it) }
        }
        val incomingDrmInfo = parseIncomingDrmInfo(incoming.getStringExtra("universal_player_drm"))

        var sharedUri: Uri? = explicitMediaUrl?.let { Uri.parse(it) } ?: incoming.data

        // External senders are inconsistent: even ACTION_VIEW may put
        // the media URI in EXTRA_STREAM, ClipData or EXTRA_TEXT instead of data.
        // Inspect every supported carrier for VIEW and SEND actions before opening
        // the player, so the app never silently launches with an empty media target.
        @Suppress("DEPRECATION")
        val streamUri = incoming.getParcelableExtra<Uri>(android.content.Intent.EXTRA_STREAM)
        @Suppress("DEPRECATION")
        val multipleStreams = if (action == android.content.Intent.ACTION_SEND_MULTIPLE) {
            incoming.getParcelableArrayListExtra<Uri>(android.content.Intent.EXTRA_STREAM)
        } else null
        val clipUri = incoming.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        val sharedText = incoming.getCharSequenceExtra(android.content.Intent.EXTRA_TEXT)?.toString()
            ?: incoming.getStringExtra(android.content.Intent.EXTRA_TEXT)
        val textUrl = sharedText?.let { text ->
            val candidate = text.trim()
            val urlMatch = Regex("https?://[^\\s<>\\\"]+").find(candidate)?.value
            (urlMatch ?: candidate).trim().trimEnd('.', ',', ';', ')', ']')
                .takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
                ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        }
        sharedUri = sharedUri ?: streamUri ?: multipleStreams?.firstOrNull() ?: clipUri ?: textUrl

        if (action == android.content.Intent.ACTION_VIEW ||
            action == android.content.Intent.ACTION_SEND ||
            action == android.content.Intent.ACTION_SEND_MULTIPLE) {
            if (sharedUri == null) {
                val detail = "An external app opened MultiPlayer but did not provide a media URL (action=$action, type=${incoming.type ?: "none"})."
                status.text = detail
                android.util.Log.e("UniversalPlayerIntent", "$detail extras=${incoming.extras?.keySet()?.joinToString() ?: "none"}")
                Toast.makeText(this, "वीडियो लिंक नहीं मिली। Share/Open with में URL भेजें।", Toast.LENGTH_LONG).show()
                setPlayerOnlyVisible(false)
                return
            }
        }

        if ((action == android.content.Intent.ACTION_VIEW ||
                action == android.content.Intent.ACTION_SEND ||
                action == android.content.Intent.ACTION_SEND_MULTIPLE) && sharedUri != null) {
            val mime = incoming.type ?: contentResolver.getType(sharedUri).orEmpty()
            val isRemoteStreamUrl = sharedUri.scheme == "http" || sharedUri.scheme == "https"
            val sharedPath = (sharedUri.path ?: sharedUri.toString().substringBefore('?'))
                .lowercase(java.util.Locale.ROOT)
            val displayName = queryDisplayName(sharedUri)
            // Restore the proven v1.10.57-v1.10.59 routing:
            // remote URLs are direct playback targets, including remote .m3u8 links.
            // Local/content playlist files are imported into the library.
            val isPlaylist = !isRemoteStreamUrl && (
                displayName.endsWith(".m3u", true) || displayName.endsWith(".m3u8", true) ||
                sharedPath.endsWith(".m3u") || sharedPath.endsWith(".m3u8") ||
                mime.contains("mpegurl", true) || mime == "text/plain"
            )
            if (isPlaylist) {
                importPlaylist(sharedUri)
                return
            }
            try {
                stopPreviousPlaybackForIncomingLink()
                keepUriPermission(sharedUri)
                url.setText(sharedUri.toString())
                // Keep external links temporary: they must never be persisted as IPTV entries.
                setPlayerOnlyVisible(true)
                isExternalPlayerOnly = true
                val effectiveMime = incoming.getStringExtra("media_mime")?.takeIf { it.isNotBlank() }
                    ?: mime.ifBlank { null }
                play(sharedUri, effectiveMime, intentHeaders, displayTitle = displayName, incomingDrmInfo = incomingDrmInfo)
            } catch (e: Exception) {
                status.text = "File open error: ${e.message.orEmpty()}"
            }
            return
        }

        // Compatibility fallback for integrations that use a custom action
        // rather than ACTION_VIEW/SEND.
        val mediaUrl = explicitMediaUrl ?: return
        val uri = Uri.parse(mediaUrl)
        if (uri.scheme !in listOf("http", "https")) {
            status.text = "Unsupported video source."
            return
        }
        val headers = intentHeaders
        stopPreviousPlaybackForIncomingLink()
        url.setText(mediaUrl)
        setPlayerOnlyVisible(true)
        isExternalPlayerOnly = true
        play(uri, incoming.getStringExtra("media_mime")?.takeIf { it.isNotBlank() }, headers, incomingDrmInfo = incomingDrmInfo)
    }



    private fun applySavedPlayerLanguageDefaults() {
        val prefs = getSharedPreferences(PlayerSettingsActivity.PREFS, MODE_PRIVATE)
        val appLanguage = prefs.getString("app_language", "system") ?: "system"
        val tags = when (appLanguage) { "hi" -> "hi"; "en" -> "en"; else -> "" }
        val current = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags()
        if (current != tags) androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(
            androidx.core.os.LocaleListCompat.forLanguageTags(tags)
        )
    }

    private fun showAppDrawer() {
        val drawer = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * resources.displayMetrics.density).toInt(), (28 * resources.displayMetrics.density).toInt(), (16 * resources.displayMetrics.density).toInt(), 16)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF17223A.toInt(), 0xFF080F1E.toInt())
            ).apply { setStroke((1 * resources.displayMetrics.density).toInt(), 0x665C68A0); cornerRadius = (22 * resources.displayMetrics.density) }
        }
        fun item(label: String, detail: String? = null, action: () -> Unit) {
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14, 15, 12, 15)
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0xFF1B2942.toInt(), 0xFF111B2D.toInt())
                ).apply { cornerRadius = (15 * resources.displayMetrics.density); setStroke((1 * resources.displayMetrics.density).toInt(), 0x554E6795) }
                isClickable = true
                isFocusable = true
                setOnClickListener { drawer.dismiss(); action() }
            }
            block.addView(TextView(this).apply { text = label; textSize = 17f; setTextColor(0xFFFFFFFF.toInt()) })
            if (detail != null) block.addView(TextView(this).apply {
                text = detail; textSize = 12f; setTextColor(0xFF9EADBF.toInt()); setPadding(0, 4, 0, 0)
            })
            panel.addView(block)
            panel.addView(View(this).apply { setBackgroundColor(0xFF283552.toInt()) }, LinearLayout.LayoutParams(-1, 1))
        }
        panel.addView(TextView(this).apply {
            text = "MULTIPLAYER  /  MENU"; textSize = 10f; letterSpacing = 0.16f
            setTextColor(0xFFB69BFF.toInt()); setPadding(12, 0, 0, 7)
        })
        panel.addView(TextView(this).apply {
            text = "Your media universe"; textSize = 21f; typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFFFFF.toInt()); setPadding(12, 0, 0, 18)
        })
        item("Home", "Back to the main screen") { returnToHomeAndClosePlayer() }
        item("Search", "Find movies, series, sports and channels") { showContentSearchDialog() }
        item("Add stream link", "Open a direct media URL") { showAddLinkDialog() }
        item("Local files", "Browse saved local media") { showLibrary(null) }
        item("Import local media", "Choose video or audio files from this device") {
            mediaPicker.launch(arrayOf("video/*", "audio/*"))
        }
        item("Import M3U playlist", "Add a local or online IPTV playlist") {
            playlistPicker.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "application/x-mpegURL", "text/plain", "*/*"))
        }
        item("DRM settings", "Configure authorized playback licenses") { showDrmSettings() }
        item("Settings", "App language, audio, subtitles, downloads, storage and more") {
            startActivity(android.content.Intent(this, PlayerSettingsActivity::class.java))
        }
        item("App Updates & About", "App version, latest APK and update information") { showAboutScreen() }
        drawer.setContentView(panel)
        drawer.window?.let { window ->
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setGravity(android.view.Gravity.START)
            window.setLayout((300 * resources.displayMetrics.density).toInt(), android.view.WindowManager.LayoutParams.MATCH_PARENT)
        }
        drawer.show()
        drawer.window?.setLayout((300 * resources.displayMetrics.density).toInt(), android.view.WindowManager.LayoutParams.MATCH_PARENT)
    }


    private fun showAboutScreen() {
        val info = packageManager.getPackageInfo(packageName, 0)
        val installedVersion = info.versionName ?: "Unknown"
        val installedCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 20, 22, 12)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF1B2945.toInt(), 0xFF0B1222.toInt())
            ).apply { cornerRadius = (20 * resources.displayMetrics.density); setStroke((1 * resources.displayMetrics.density).toInt(), 0x665C68A0) }
        }
        panel.addView(TextView(this).apply {
            text = "MULTIPLAYER  /  ABOUT"; textSize = 10f; letterSpacing = 0.15f
            setTextColor(0xFFB69BFF.toInt()); setPadding(0, 0, 0, 5)
        })
        panel.addView(TextView(this).apply { text = "Your media universe"; textSize = 21f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(android.graphics.Color.WHITE) })
        panel.addView(TextView(this).apply { text = "Installed Version: $installedVersion (Build $installedCode)"; textSize = 14f; setTextColor(0xFFB8C0CC.toInt()); setPadding(0, 10, 0, 8) })
        val latestStatus = TextView(this).apply { text = "Latest Available Version: Tap Check for Updates"; textSize = 14f; setTextColor(0xFFB8C0CC.toInt()); setPadding(0, 4, 0, 12) }
        panel.addView(latestStatus)
        val downloadButton = Button(this).apply {
            text = "DOWNLOAD UPDATE"
            visibility = View.GONE
        }
        panel.addView(downloadButton)
        val checkButton = Button(this).apply {
            text = "CHECK FOR UPDATES"
            setOnClickListener { checkForAppUpdates(installedCode, installedVersion, latestStatus, this, downloadButton) }
        }
        panel.addView(checkButton)

        panel.addView(Button(this).apply {
            text = "SHARE APP"
            setOnClickListener {
                val downloadLink = "https://github.com/BDM012395/unique-player/releases/latest/download/app-release.apk"
                val sendIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, "MultiPlayer")
                    putExtra(android.content.Intent.EXTRA_TEXT, "Download MultiPlayer:\n$downloadLink")
                }
                startActivity(android.content.Intent.createChooser(sendIntent, "Share MultiPlayer"))
            }
        })
        val aboutDialog = AlertDialog.Builder(this).setTitle("About").setView(panel).setPositiveButton("CLOSE", null).create()
        aboutDialog.setOnShowListener {
            // Check automatically when About opens; the manual button remains available.
            checkForAppUpdates(installedCode, installedVersion, latestStatus, checkButton, downloadButton)
        }
        aboutDialog.show()
    }

    private fun checkForAppUpdates(
        installedCode: Long,
        installedVersion: String,
        statusView: TextView,
        checkButton: Button,
        downloadButton: Button
    ) {
        checkButton.isEnabled = false
        checkButton.text = "CHECKING..."
        downloadButton.visibility = View.GONE
        statusView.text = "Checking the official update server..."
        Thread {
            var connection: java.net.HttpURLConnection? = null
            try {
                // Read the tiny release manifest directly from GitHub's raw CDN.
                // This avoids the slower Contents API response and Base64 decoding.
                val endpoint = "https://raw.githubusercontent.com/BDM012395/unique-player/multiplayer/multiplayer-latest.json?nocache=" + System.currentTimeMillis()
                connection = (java.net.URL(endpoint).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    useCaches = false
                    connectTimeout = 8000
                    readTimeout = 12000
                    setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("User-Agent", "MultiPlayer-UpdateChecker")
                }
                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    throw java.io.IOException("Update server HTTP $responseCode")
                }
                val body = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val manifest = JSONObject(body)
                val latestVersion = manifest.optString("version", "").trim()
                val targetPackage = manifest.optString("packageName", "").trim()
                val latestCode = manifest.optLong("versionCode", 0L)
                val apkUrl = manifest.optString("apkUrl", "").trim()
                val notes = manifest.optString("releaseNotes", "").trim()
                if (latestVersion.isBlank() || latestCode <= 0L || targetPackage != packageName || !apkUrl.startsWith("https://") || !apkUrl.startsWith("https://github.com/BDM012395/unique-player/releases/download/")) {
                    throw IllegalStateException("The official update manifest is invalid or belongs to a different app.")
                }
                runOnUiThread {
                    checkButton.isEnabled = true
                    checkButton.text = "CHECK AGAIN"
                    statusView.text = "Installed: v$installedVersion (build $installedCode)\nServer: v$latestVersion (build $latestCode)"
                    if (latestCode > installedCode) {
                        statusView.append("\nNEW UPDATE AVAILABLE\n$notes")
                        downloadButton.visibility = View.VISIBLE
                        downloadButton.text = "DOWNLOAD v$latestVersion"
                        downloadButton.setOnClickListener {
                            downloadAndInstallUpdate(apkUrl, downloadButton, statusView, latestCode)
                        }
                    } else {
                        statusView.append("\nYou are up to date.")
                        Toast.makeText(this, "You already have the latest version.", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                val detail = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
                runOnUiThread {
                    checkButton.isEnabled = true
                    checkButton.text = "TRY AGAIN"
                    statusView.text = "Update check failed: $detail\nInstalled: v$installedVersion (build $installedCode)"
                    Toast.makeText(this, "Update check failed: $detail", Toast.LENGTH_LONG).show()
                }
            } finally {
                connection?.disconnect()
            }
        }.start()
    }

    private fun downloadAndInstallUpdate(
        apkUrl: String,
        button: Button,
        statusView: TextView,
        expectedVersionCode: Long
    ) {
        try {
            val uri = Uri.parse(apkUrl)
            require(uri.scheme == "https" && uri.host == "github.com" &&
                uri.path.orEmpty().startsWith("/BDM012395/unique-player/releases/download/")) {
                "The official GitHub APK download link is invalid."
            }
            // Open the official release asset in Chrome so download progress is visible.
            val chromeIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri).apply {
                setPackage("com.android.chrome")
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                startActivity(chromeIntent)
                button.isEnabled = false
                button.text = "OPENED IN CHROME"
                statusView.text =
                    "Chrome में MultiPlayer APK डाउनलोड खुल गया है।\n\n" +
                    "Chrome के Downloads में प्रगति देखें। डाउनलोड पूरा होने पर APK पर टैप करके Install करें।"
                Toast.makeText(this, "Chrome में APK डाउनलोड शुरू करें।", Toast.LENGTH_LONG).show()
                android.util.Log.i("MultiPlayerUpdate", "Opened official APK in Chrome build=$expectedVersionCode")
            } catch (_: android.content.ActivityNotFoundException) {
                val browserIntent = android.content.Intent(android.content.Intent.ACTION_VIEW, uri)
                startActivity(android.content.Intent.createChooser(browserIntent, "Download MultiPlayer update"))
                button.isEnabled = false
                button.text = "OPENED IN BROWSER"
                statusView.text = "Chrome उपलब्ध नहीं है। APK डाउनलोड करने के लिए दूसरा browser खुल गया है।"
            }
        } catch (e: Exception) {
            button.isEnabled = true
            button.text = "DOWNLOAD AGAIN"
            statusView.text = "Update download could not start: ${e.message.orEmpty()}"
            Toast.makeText(this, "Update download शुरू नहीं हुआ: ${e.message.orEmpty()}", Toast.LENGTH_LONG).show()
        }
    }

    private fun openLatestDownloadPage() {
        val downloadUrl = "https://github.com/BDM012395/Ultimate-Player/releases/latest/download/Universal-Player-v0.7.1.apk"
        try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(downloadUrl))) }
        catch (_: android.content.ActivityNotFoundException) {
            AlertDialog.Builder(this).setTitle("Browser not available").setMessage("Please open this link in your browser:\n$downloadUrl").setPositiveButton("OK", null).show()
        }
    }

    private var lastStartIoInterstitialAt = 0L
    private var startIoInterstitial: com.startapp.sdk.adsbase.StartAppAd? = null
    @Volatile private var startIoInterstitialReady = false
    @Volatile private var startIoInterstitialLoading = false
    @Volatile private var startIoInterstitialLastState = "NOT_REQUESTED"
    @Volatile private var startIoInterstitialLastFailure = ""
    @Volatile private var startIoInterstitialLoadCount = 0
    @Volatile private var startIoInterstitialShowCount = 0
    @Volatile private var startIoInterstitialDisplayedCount = 0
    @Volatile private var startIoInterstitialNotDisplayedCount = 0
    @Volatile private var startIoBannerLastState = "NOT_INITIALIZED"
    @Volatile private var startIoBannerReceiveCount = 0
    @Volatile private var startIoBannerFailureCount = 0
    @Volatile private var startIoBannerImpressionCount = 0
    @Volatile private var startIoBannerClickCount = 0
    @Volatile private var startIoBannerLastEvent = ""
    private var startIoPreRoll: com.startapp.sdk.adsbase.StartAppAd? = null
    @Volatile private var startIoPreRollReady = false
    @Volatile private var startIoPreRollLoading = false
    @Volatile private var startIoPreRollLoadStartedAt = 0L
    @Volatile private var startIoPreRollLastState = "NOT_REQUESTED"
    @Volatile private var startIoPreRollLastFailure = ""
    @Volatile private var startIoPreRollLoadCount = 0
    @Volatile private var startIoPreRollShowCount = 0
    @Volatile private var startIoPreRollDisplayedCount = 0
    @Volatile private var startIoPreRollNotDisplayedCount = 0
    @Volatile private var startIoPreRollSkippedCount = 0
    private val adDiagnosticEvents = java.util.concurrent.CopyOnWriteArrayList<String>()
    private fun recordAdDiagnostic(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        adDiagnosticEvents.add("[$stamp] $message")
        while (adDiagnosticEvents.size > 150) adDiagnosticEvents.removeAt(0)
        android.util.Log.i("MultiPlayerAds", message)
    }
    private val movieAdHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var moviePlaybackElapsedMs = 0L
    private var movieLastTickAt = 0L
    private var movieMidRollPending = false
    private var isMoviePlaybackSession = false
    private val movieAdTick = object : Runnable {
        override fun run() {
            val exo = player
            val now = android.os.SystemClock.elapsedRealtime()
            if (isMoviePlaybackSession && exo?.isPlaying == true && !movieMidRollPending) {
                if (movieLastTickAt > 0L) moviePlaybackElapsedMs += (now - movieLastTickAt).coerceAtMost(2000L)
                if (moviePlaybackElapsedMs >= 30L * 60L * 1000L) {
                    movieMidRollPending = true
                    exo.pause()
                    showStartIoInterstitial {
                        movieMidRollPending = false
                        moviePlaybackElapsedMs = 0L
                        if (!isFinishing && !isDestroyed && player === exo) exo.play()
                    }
                    movieLastTickAt = 0L
                    return
                }
            }
            movieLastTickAt = if (isMoviePlaybackSession && exo?.isPlaying == true) now else 0L
            movieAdHandler.postDelayed(this, 1000L)
        }
    }

    private fun resetMovieMidRollTimer(isMovie: Boolean) {
        isMoviePlaybackSession = isMovie
        moviePlaybackElapsedMs = 0L
        movieLastTickAt = 0L
        movieMidRollPending = false
        movieAdHandler.removeCallbacks(movieAdTick)
        if (isMovie) movieAdHandler.postDelayed(movieAdTick, 1000L)
    }

    private fun setupStartIoBanner() {
        val container = findViewById<FrameLayout>(R.id.start_io_banner_container)
        startIoBannerLastState = "LOADING"
        startIoBannerLastEvent = "Banner view initialization requested"
        recordAdDiagnostic("BANNER_INIT_REQUEST")
        try {
            val banner = com.startapp.sdk.ads.banner.Banner(this, object : com.startapp.sdk.ads.banner.BannerListener {
                override fun onReceiveAd(view: View) {
                    startIoBannerReceiveCount++
                    startIoBannerLastState = "LOADED"
                    startIoBannerLastEvent = "onReceiveAd"
                    recordAdDiagnostic("BANNER_LOAD_SUCCESS count=$startIoBannerReceiveCount")
                }
                override fun onFailedToReceiveAd(view: View) {
                    startIoBannerFailureCount++
                    startIoBannerLastState = "LOAD_FAILED"
                    startIoBannerLastEvent = "onFailedToReceiveAd"
                    recordAdDiagnostic("BANNER_LOAD_FAILED count=$startIoBannerFailureCount")
                }
                override fun onImpression(view: View) {
                    startIoBannerImpressionCount++
                    startIoBannerLastEvent = "onImpression"
                    recordAdDiagnostic("BANNER_IMPRESSION count=$startIoBannerImpressionCount")
                }
                override fun onClick(view: View) {
                    startIoBannerClickCount++
                    startIoBannerLastEvent = "onClick"
                    recordAdDiagnostic("BANNER_CLICK count=$startIoBannerClickCount")
                }
            })
            container.removeAllViews()
            container.addView(banner, FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.CENTER
            ))
            recordAdDiagnostic("BANNER_VIEW_ATTACHED")
        } catch (e: Exception) {
            startIoBannerLastState = "INIT_EXCEPTION"
            startIoBannerLastEvent = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(240)
            recordAdDiagnostic("BANNER_INIT_EXCEPTION reason=$startIoBannerLastEvent")
        }
    }

    private fun loadStartIoInterstitial() {
        if (isFinishing || isDestroyed || startIoInterstitialReady || startIoInterstitialLoading) return
        startIoInterstitialLoading = true
        startIoInterstitialLoadCount++
        startIoInterstitialLastState = "LOADING"
        startIoInterstitialLastFailure = ""
        recordAdDiagnostic("INTERSTITIAL_LOAD_REQUEST count=$startIoInterstitialLoadCount")
        try {
            startIoInterstitial = com.startapp.sdk.adsbase.StartAppAd(this).also { ad ->
                ad.loadAd(object : com.startapp.sdk.adsbase.adlisteners.AdEventListener {
                    override fun onReceiveAd(ad: com.startapp.sdk.adsbase.Ad) {
                        startIoInterstitialLoading = false
                        startIoInterstitialReady = true
                        startIoInterstitialLastState = "READY"
                        recordAdDiagnostic("INTERSTITIAL_LOAD_SUCCESS")
                    }
                    override fun onFailedToReceiveAd(ad: com.startapp.sdk.adsbase.Ad?) {
                        startIoInterstitialLoading = false
                        startIoInterstitialReady = false
                        startIoInterstitialLastState = "LOAD_FAILED"
                        startIoInterstitialLastFailure = ad?.errorMessage?.take(240) ?: "SDK returned no error details"
                        recordAdDiagnostic("INTERSTITIAL_LOAD_FAILED errorMessage=$startIoInterstitialLastFailure")
                    }
                })
            }
        } catch (e: Exception) {
            startIoInterstitialLoading = false
            startIoInterstitialReady = false
            startIoInterstitialLastState = "LOAD_EXCEPTION"
            startIoInterstitialLastFailure = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(240)
            recordAdDiagnostic("INTERSTITIAL_LOAD_EXCEPTION reason=$startIoInterstitialLastFailure")
        }
    }

    private fun loadStartIoPreRoll() {
        if (isFinishing || isDestroyed || startIoPreRollReady || startIoPreRollLoading) return
        startIoPreRollLoading = true
        startIoPreRollLoadStartedAt = android.os.SystemClock.elapsedRealtime()
        startIoPreRollLoadCount++
        startIoPreRollLastState = "LOADING"
        startIoPreRollLastFailure = ""
        recordAdDiagnostic("PRE_ROLL_LOAD_REQUEST count=$startIoPreRollLoadCount")
        try {
            startIoPreRoll = com.startapp.sdk.adsbase.StartAppAd(this).also { nextAd ->
                nextAd.loadAd(AdMode.VIDEO, object : com.startapp.sdk.adsbase.adlisteners.AdEventListener {
                    override fun onReceiveAd(ad: com.startapp.sdk.adsbase.Ad) {
                        startIoPreRollLoading = false
                        startIoPreRollReady = true
                        startIoPreRollLastState = "READY"
                        val elapsed = android.os.SystemClock.elapsedRealtime() - startIoPreRollLoadStartedAt
                        recordAdDiagnostic("PRE_ROLL_LOAD_SUCCESS elapsedMs=$elapsed")
                    }
                    override fun onFailedToReceiveAd(ad: com.startapp.sdk.adsbase.Ad?) {
                        startIoPreRollLoading = false
                        startIoPreRollReady = false
                        startIoPreRollLastState = "LOAD_FAILED"
                        startIoPreRollLastFailure = ad?.errorMessage?.take(240) ?: "SDK returned no error details"
                        recordAdDiagnostic("PRE_ROLL_LOAD_FAILED errorMessage=$startIoPreRollLastFailure")
                    }
                })
            }
        } catch (e: Exception) {
            startIoPreRollLoading = false
            startIoPreRollReady = false
            startIoPreRollLastState = "LOAD_EXCEPTION"
            startIoPreRollLastFailure = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(240)
            recordAdDiagnostic("PRE_ROLL_LOAD_EXCEPTION reason=$startIoPreRollLastFailure")
        }
    }

    private fun showStartIoPreRoll(onContinue: () -> Unit) {
        val ad = startIoPreRoll
        if (isFinishing || isDestroyed || isInPictureInPictureMode || ad == null || !startIoPreRollReady) {
            startIoPreRollSkippedCount++
            recordAdDiagnostic("PRE_ROLL_SKIPPED state=$startIoPreRollLastState ready=$startIoPreRollReady loading=$startIoPreRollLoading reason=ad_not_ready")
            loadStartIoPreRoll()
            onContinue()
            return
        }
        startIoPreRollReady = false
        startIoPreRollShowCount++
        recordAdDiagnostic("PRE_ROLL_SHOW_REQUEST count=$startIoPreRollShowCount")
        var continued = false
        fun continuePlayback() {
            if (continued) return
            continued = true
            if (!isFinishing && !isDestroyed) onContinue()
            loadStartIoPreRoll()
        }
        try {
            ad.showAd(object : com.startapp.sdk.adsbase.adlisteners.AdDisplayListener {
                override fun adHidden(ad: com.startapp.sdk.adsbase.Ad) {
                    recordAdDiagnostic("PRE_ROLL_HIDDEN")
                    runOnUiThread { continuePlayback() }
                }
                override fun adDisplayed(ad: com.startapp.sdk.adsbase.Ad) {
                    startIoPreRollDisplayedCount++
                    startIoPreRollLastState = "DISPLAYED"
                    recordAdDiagnostic("PRE_ROLL_DISPLAYED count=$startIoPreRollDisplayedCount")
                }
                override fun adClicked(ad: com.startapp.sdk.adsbase.Ad) {
                    recordAdDiagnostic("PRE_ROLL_CLICKED")
                }
                override fun adNotDisplayed(ad: com.startapp.sdk.adsbase.Ad) {
                    startIoPreRollNotDisplayedCount++
                    startIoPreRollLastState = "NOT_DISPLAYED"
                    recordAdDiagnostic("PRE_ROLL_NOT_DISPLAYED count=$startIoPreRollNotDisplayedCount")
                    runOnUiThread { continuePlayback() }
                }
            })
        } catch (e: Exception) {
            startIoPreRollLastState = "SHOW_EXCEPTION"
            startIoPreRollLastFailure = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(240)
            recordAdDiagnostic("PRE_ROLL_SHOW_EXCEPTION reason=$startIoPreRollLastFailure")
            continuePlayback()
        }
    }

    private fun showStartIoInterstitial(onFinished: () -> Unit = {}) {
        val now = System.currentTimeMillis()
        if (isFinishing || isDestroyed || isFullscreen || isInPictureInPictureMode ||
            !startIoInterstitialReady || now - lastStartIoInterstitialAt < 120_000L) {
            onFinished()
            return
        }
        val ad = startIoInterstitial ?: run { onFinished(); return }
        startIoInterstitialReady = false
        startIoInterstitialShowCount++
        recordAdDiagnostic("INTERSTITIAL_SHOW_REQUEST count=$startIoInterstitialShowCount")
        lastStartIoInterstitialAt = now
        var finished = false
        fun finishAd() {
            if (finished) return
            finished = true
            if (!isFinishing && !isDestroyed) onFinished()
            loadStartIoInterstitial()
        }
        try {
            ad.showAd(object : com.startapp.sdk.adsbase.adlisteners.AdDisplayListener {
                override fun adHidden(ad: com.startapp.sdk.adsbase.Ad) {
                    recordAdDiagnostic("INTERSTITIAL_HIDDEN")
                    runOnUiThread { finishAd() }
                }
                override fun adDisplayed(ad: com.startapp.sdk.adsbase.Ad) {
                    startIoInterstitialDisplayedCount++
                    startIoInterstitialLastState = "DISPLAYED"
                    recordAdDiagnostic("INTERSTITIAL_DISPLAYED count=$startIoInterstitialDisplayedCount")
                }
                override fun adClicked(ad: com.startapp.sdk.adsbase.Ad) {
                    recordAdDiagnostic("INTERSTITIAL_CLICKED")
                }
                override fun adNotDisplayed(ad: com.startapp.sdk.adsbase.Ad) {
                    startIoInterstitialNotDisplayedCount++
                    startIoInterstitialLastState = "NOT_DISPLAYED"
                    recordAdDiagnostic("INTERSTITIAL_NOT_DISPLAYED count=$startIoInterstitialNotDisplayedCount")
                    runOnUiThread { finishAd() }
                }
            })
        } catch (e: Exception) {
            startIoInterstitialLastState = "SHOW_EXCEPTION"
            startIoInterstitialLastFailure = "${e.javaClass.simpleName}: ${e.message.orEmpty()}".take(240)
            recordAdDiagnostic("INTERSTITIAL_SHOW_EXCEPTION reason=$startIoInterstitialLastFailure")
            finishAd()
        }
    }

    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) updatePictureInPictureParams()
    }

    private fun showBrandSplash() {
        val splash = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(32, 32, 32, 32)
            setBackgroundColor(android.graphics.Color.rgb(5, 13, 37))
            isClickable = true
        }
        splash.addView(ImageView(this).apply { setImageResource(R.drawable.multiplayer_crown_logo); scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dpSplash(148), dpSplash(148)))
        splash.addView(TextView(this).apply { text = "MULTIPLAYER"; textSize = 25f; letterSpacing = 0.10f; gravity = android.view.Gravity.CENTER; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(-1); setPadding(0, dpSplash(22), 0, dpSplash(10)) })
        val made = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER }
        made.addView(TextView(this).apply { text = "MADE WITH "; textSize = 13f; setTextColor(0xFFE7EDF9.toInt()) })
        made.addView(TextView(this).apply { text = "♥"; textSize = 19f; setTextColor(0xFFFF304F.toInt()) })
        made.addView(TextView(this).apply { text = " IN INDIA"; textSize = 13f; setTextColor(0xFFE7EDF9.toInt()) })
        splash.addView(made)
        rootFrame.addView(splash, FrameLayout.LayoutParams(-1, -1))
        splash.postDelayed({ splash.animate().alpha(0f).setDuration(450).withEndAction { (splash.parent as? android.view.ViewGroup)?.removeView(splash) }.start() }, 1900)
    }
    private fun dpSplash(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    private fun installGestureIndicator() {
        val symbol = TextView(this).apply {
            textSize = 18f
            setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
        }
        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 50
            rotation = -90f
            progressTintList = android.content.res.ColorStateList.valueOf(0xFFB66BFF.toInt())
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(0xFF555B63.toInt())
        }
        val value = TextView(this).apply {
            textSize = 11f
            setTextColor(android.graphics.Color.WHITE)
            gravity = android.view.Gravity.CENTER
        }
        val overlay = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(10), dp(12), dp(10), dp(12))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xCC17191D.toInt())
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x665FFFFFFF.toInt())
            }
            visibility = View.GONE
            elevation = dp(10).toFloat()
            tag = symbol
        }
        overlay.addView(symbol, LinearLayout.LayoutParams(dp(34), dp(28)))
        overlay.addView(bar, LinearLayout.LayoutParams(dp(74), dp(12)).apply {
            topMargin = dp(8)
            bottomMargin = dp(8)
        })
        overlay.addView(value, LinearLayout.LayoutParams(dp(42), dp(20)))
        playerContainer.addView(overlay, FrameLayout.LayoutParams(dp(64), dp(142), android.view.Gravity.CENTER_VERTICAL or android.view.Gravity.START).apply { leftMargin = dp(14) })
        gestureIndicator = overlay
        gestureIndicatorValue = value
        gestureIndicatorBar = bar
    }

    private fun showGestureIndicator(symbol: String, percent: Int) {
        val indicator = gestureIndicator ?: return
        (indicator.tag as? TextView)?.text = symbol
        gestureIndicatorValue?.text = "$percent%"
        gestureIndicatorBar?.progress = percent.coerceIn(0, 100)
        val params = indicator.layoutParams as FrameLayout.LayoutParams
        params.gravity = android.view.Gravity.CENTER_VERTICAL or if (symbol == "☼") android.view.Gravity.START else android.view.Gravity.END
        params.leftMargin = if (symbol == "☼") dp(14) else 0
        params.rightMargin = if (symbol == "♪") dp(14) else 0
        indicator.layoutParams = params
        gestureUiHandler.removeCallbacks(hideGestureIndicator)
        indicator.visibility = View.VISIBLE
        gestureUiHandler.postDelayed(hideGestureIndicator, 900)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun dpGestureThreshold(): Float = 24f * resources.displayMetrics.density


    private fun scheduleLinkHealthChecks() {
        val constraints = androidx.work.Constraints.Builder()
            .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED).build()
        val request = androidx.work.PeriodicWorkRequestBuilder<LinkHealthWorker>(12, java.util.concurrent.TimeUnit.HOURS)
            .setConstraints(constraints).build()
        androidx.work.WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork(
            "universal_player_link_health_check",
            androidx.work.ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun showLinkHealthReport() {
        val prefs = getSharedPreferences("link_health_state", MODE_PRIVATE)
        val report = prefs.getString("last_removed_report", "").orEmpty()
        if (report.isBlank()) return
        prefs.edit().remove("last_removed_report").apply()
        android.os.Handler(mainLooper).postDelayed({
            if (!isFinishing && !isDestroyed) AlertDialog.Builder(this)
                .setTitle("Link checker — हटाए गए लिंक")
                .setMessage(report)
                .setPositiveButton("ठीक है", null).show()
        }, 900)
    }

    private fun loadLocalLibrary() {
        libraryEntries.clear()
        try {
            val array = JSONArray(libraryPrefs.getString("entries", "[]") ?: "[]")
            for (i in 0 until array.length()) {
                val item = array.getJSONObject(i)
                libraryEntries.add(LibraryEntry(
                    item.optString("title"), item.optString("uri"),
                    item.optString("category", "Movies & Videos"), item.optBoolean("playlist", false), item.optString("logo", ""), item.optString("language", "Other"), item.optString("source", "user"), item.optString("seriesName", ""), item.optString("seasonName", ""), item.optInt("episodeNumber", 0)
                ))
            }
        } catch (_: Exception) { libraryEntries.clear() }
    }

    // Fetch the remotely managed Live Sports list every time the app opens.
    // The list can be updated online without publishing a new APK.
    // A tiny manifest is checked at every launch. Large M3U files are fetched only
    // when their version changes; the full public IPTV catalogue remains daily-only.
    private fun checkOnlineCatalogUpdates() {
        Thread {
            // Always refresh Live Sports once on app launch. This is independent of
            // catalog-version changes so online list edits appear without an APK update.
            refreshOnlineLiveSports(force = true)
            try {
                val endpoint = "https://raw.githubusercontent.com/BDM012395/Universal-Player-Updates/main/catalog-version.json?nocache=" + System.currentTimeMillis()
                val connection = java.net.URL(endpoint).openConnection()
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                connection.setRequestProperty("Pragma", "no-cache")
                connection.connectTimeout = 10000
                connection.readTimeout = 12000
                val manifest = JSONObject(connection.getInputStream().bufferedReader().use { it.readText() })
                val iptvVersion = manifest.optInt("iptvVersion", 0)
                val sportsVersion = manifest.optInt("sportsVersion", 0)
                val extraVersion = manifest.optInt("extraIptvVersion", 0)
                val prefs = getSharedPreferences("iptv_refresh_control", MODE_PRIVATE)
                // A stored version number alone is not proof that the playlist is present.
                // If the local catalogue is missing, fetch it even when the manifest version is unchanged.
                val hasOwnOnlinePlaylist = libraryEntries.any { it.category.startsWith("IPTV: ") && it.source == "remote_base" }
                if (iptvVersion > prefs.getInt("iptv_catalog_version", 0) || !hasOwnOnlinePlaylist) {
                    refreshOnlineIptvPlaylist(force = true, catalogVersion = iptvVersion)
                }
                // Live Sports is refreshed unconditionally above on every app launch.
                // Keep the stored version for diagnostics/compatibility with older builds.
                if (extraVersion > prefs.getInt("extra_m3u_catalog_version", 0)) {
                    refreshOnlineExtraIptvPlaylist(force = true, catalogVersion = extraVersion)
                }
            } catch (_: Exception) {
                // Keep all last-known-good lists; retry the small manifest on next app launch.
            }
        }.start()
    }

    // The shared server-side checker builds this playlist from the configured India and global IPTV sources.
    // The app consumes only the cleaned online catalog; it does not health-check phone-library entries.
    private fun refreshOnlineIptvPlaylist(force: Boolean = false, catalogVersion: Int? = null) {
        val refreshPrefs = getSharedPreferences("iptv_refresh_control", MODE_PRIVATE)
        if (!force && catalogVersion == null && refreshPrefs.getInt("iptv_catalog_version", 0) > 0) return
        Thread {
            try {
                val endpoint = "https://raw.githubusercontent.com/BDM012395/Universal-Player-Updates/main/iptv.m3u?nocache=" + System.currentTimeMillis()
                val connection = java.net.URL(endpoint).openConnection()
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                connection.setRequestProperty("Pragma", "no-cache")
                connection.connectTimeout = 15000
                connection.readTimeout = 35000
                val playlistText = connection.getInputStream().bufferedReader().use { it.readText() }
                // The shared catalogue often omits group-title. Resolve channel IDs through
                // the upstream metadata file so News, Music, Movies, Entertainment, Kids,
                // Sports, Documentary and other categories remain distinct in the app.
                val channelMeta = HashMap<String, Pair<String, String>>()
                try {
                    val metadataUrl = "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/channel-meta.json"
                    val metaConnection = java.net.URL(metadataUrl).openConnection()
                    metaConnection.connectTimeout = 12000
                    metaConnection.readTimeout = 18000
                    val root = JSONObject(metaConnection.getInputStream().bufferedReader().use { it.readText() })
                    val channels = root.optJSONObject("channels")
                    if (channels != null) {
                        val keys = channels.keys()
                        while (keys.hasNext()) {
                            val id = keys.next()
                            val item = channels.optJSONObject(id) ?: continue
                            val language = item.optJSONArray("langs")?.optString(0).orEmpty()
                            val category = item.optJSONArray("cats")?.optString(0).orEmpty()
                            channelMeta[id.substringBefore('@').lowercase()] = category to language
                        }
                    }
                } catch (_: Exception) { }
                val parsed = parseM3u(playlistText, Uri.parse(endpoint), channelMeta)
                if (parsed.isEmpty()) throw IllegalStateException("Online IPTV catalog में कोई verified channel नहीं मिला।")
                runOnUiThread {
                    // Replace the previous online base catalog while preserving the separately managed extra M3U.
                    saveImportedPlaylist(playlistText, Uri.parse(endpoint), channelMeta, isIptvScreen, "remote_base")
                    if (catalogVersion != null) {
                        refreshPrefs.edit().putInt("iptv_catalog_version", catalogVersion).apply()
                    }
                    status.text = "Online IPTV catalog updated: ${parsed.size} verified channel(s)."
                }
            } catch (e: Exception) {
                // Keep last-known-good display list if the online catalog cannot be fetched.
                runOnUiThread { status.text = "Online IPTV catalog refresh failed; previous channels kept." }
            }
        }.start()
    }

    private fun refreshOnlineLiveSports(force: Boolean = false, catalogVersion: Int? = null) {
        val refreshPrefs = getSharedPreferences("iptv_refresh_control", MODE_PRIVATE)
        if (!force && catalogVersion == null && refreshPrefs.getInt("sports_catalog_version", 0) > 0) return
        Thread {
            try {
                val endpoint = "https://raw.githubusercontent.com/BDM012395/Universal-Player-Updates/main/sports.json?nocache=" + System.currentTimeMillis()
                val connection = java.net.URL(endpoint).openConnection()
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                connection.setRequestProperty("Pragma", "no-cache")
                connection.connectTimeout = 12000
                connection.readTimeout = 18000
                val root = JSONObject(connection.getInputStream().bufferedReader().use { it.readText() })
                val items = root.optJSONArray("items") ?: JSONArray()
                val refreshed = mutableListOf<LibraryEntry>()
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val title = item.optString("title").trim()
                    val streamUrl = item.optString("url").trim()
                    val parsed = Uri.parse(streamUrl)
                    if (title.isBlank() || parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()) continue
                    refreshed.add(LibraryEntry(title, streamUrl, "Live Sports", false, "__remote_sports__", "Online"))
                }
                runOnUiThread {
                    libraryEntries.removeAll { it.category == "Live Sports" && it.logo == "__remote_sports__" }
                    libraryEntries.addAll(0, refreshed)
                    saveLocalLibrary()
                    if (catalogVersion != null) refreshPrefs.edit().putInt("sports_catalog_version", catalogVersion).apply()
                    status.text = if (refreshed.isEmpty()) "Live Sports online list is empty."
                        else "Live Sports updated: ${refreshed.size} match(es) available."
                    // Also surface protected live entries from the private Worker catalog
                    // in Live Sports. DRM packages never need to be placed in public sports.json.
                    refreshRemoteMediaCatalog {
                        val catalogSports = remoteMediaEntries.filter { it.category == "Live TV & Sports" }
                        libraryEntries.removeAll { it.category == "Live Sports" && it.logo == "__remote_media_sports__" }
                        libraryEntries.addAll(0, catalogSports.map {
                            LibraryEntry(it.title, it.playbackValue, "Live Sports", false, "__remote_media_sports__", "Online")
                        })
                        saveLocalLibrary()
                    }
                }
            } catch (e: Exception) {
                // Keep the last successful online sports list available if refresh fails.
                runOnUiThread {
                    status.text = "Live Sports refresh failed; saved matches are unchanged."
                }
            }
        }.start()
    }

    private fun saveLocalLibrary() {
        val array = JSONArray()
        libraryEntries.forEach { entry ->
            array.put(JSONObject().put("title", entry.title).put("uri", entry.uri)
                .put("category", entry.category).put("playlist", entry.isPlaylist).put("logo", entry.logo).put("language", entry.language).put("source", entry.source).put("seriesName", entry.seriesName).put("seasonName", entry.seasonName).put("episodeNumber", entry.episodeNumber))
        }
        libraryPrefs.edit().putString("entries", array.toString()).apply()
    }

    private fun addLibraryEntry(entry: LibraryEntry) {
        libraryEntries.removeAll { it.uri == entry.uri }
        libraryEntries.add(0, entry)
        saveLocalLibrary()
        status.text = "${entry.title} — library में सेव हो गया।"
    }

    private data class LinkPreview(val title: String, val description: String, val image: String, val category: String)

    private fun detectLinkMetadata(rawUrl: String): LinkPreview {
        val connection = URL(rawUrl).openConnection() as HttpURLConnection
        connection.instanceFollowRedirects = true
        connection.connectTimeout = 9000
        connection.readTimeout = 9000
        connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/120 Mobile Safari/537.36")
        connection.setRequestProperty("Accept", "text/html,application/vnd.apple.mpegurl,application/x-mpegURL,text/plain,*/*")
        try {
            val body = connection.inputStream.bufferedReader().use { it.readText().take(1_500_000) }
            fun meta(vararg keys: String): String {
                for (key in keys) {
                    val k = Regex.escape(key)
                    val patterns = listOf(
                        Regex("<meta[^>]+(?:property|name)\\s*=\\s*['\"]$k['\"][^>]+content\\s*=\\s*['\"]([^'\"]+)['\"][^>]*>", RegexOption.IGNORE_CASE),
                        Regex("<meta[^>]+content\\s*=\\s*['\"]([^'\"]+)['\"][^>]+(?:property|name)\\s*=\\s*['\"]$k['\"][^>]*>", RegexOption.IGNORE_CASE)
                    )
                    for (p in patterns) p.find(body)?.groupValues?.getOrNull(1)?.let {
                        return android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim()
                    }
                }
                return ""
            }
            var title = meta("og:title", "twitter:title")
            if (title.isBlank()) title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
                .find(body)?.groupValues?.getOrNull(1)?.let { android.text.Html.fromHtml(it, android.text.Html.FROM_HTML_MODE_LEGACY).toString().trim() }.orEmpty()
            val description = meta("og:description", "description", "twitter:description")
            var image = meta("og:image", "og:image:url", "twitter:image")
            if (image.startsWith("//")) image = "https:$image"
            else if (image.startsWith("/")) image = URL(URL(rawUrl), image).toString()
            if (title.isBlank() && rawUrl.substringBefore('?').endsWith(".m3u8", true)) {
                title = Regex("""#EXT-X-SESSION-DATA:[^\r\n]*DATA-ID=["'][^"']*(?:title|name)[^"']*["'][^\r\n]*VALUE=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(body)?.groupValues?.getOrNull(1).orEmpty()
            }
            if (title.isBlank()) title = URL(rawUrl).host.removePrefix("www.")
            val search = "$title $description $rawUrl".lowercase()
            val category = when {
                listOf("cricket", "football", "soccer", "match", "sports", "ipl", "t20", "india vs", "sri lanka").any { search.contains(it) } -> "Live Sports"
                listOf("series", "season", "episode").any { search.contains(it) } -> "Series"
                listOf("movie", "film", "cinema", "trailer").any { search.contains(it) } -> "Movies"
                else -> "IPTV"
            }
            return LinkPreview(title.take(120), description.take(400), image, category)
        } finally { connection.disconnect() }
    }



private fun showAddLinkDialog() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 8, 28, 0) }
        val linkInput = EditText(this).apply {
            hint = "Stream URL paste करें"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 2; maxLines = 5; setSingleLine(false)
        }
        val detectButton = Button(this).apply { text = "लिंक से जानकारी पहचानें"; isAllCaps = false }
        val titleInput = EditText(this).apply { hint = "नाम अपने-आप आएगा (बदल भी सकते हैं)"; setSingleLine(true) }
        val category = Spinner(this)
        val categories = listOf("Live Sports", "Movies", "Series", "IPTV")
        category.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, categories)
        val seriesInput = EditText(this).apply { hint = "Series का नाम"; setSingleLine(true) }
        val seasonInput = EditText(this).apply { hint = "Season (जैसे Season 1)"; setSingleLine(true) }
        val episodeInput = EditText(this).apply { hint = "Episode नंबर"; inputType = InputType.TYPE_CLASS_NUMBER; setSingleLine(true) }
        fun updateSeriesFields() {
            val visible = categories.getOrNull(category.selectedItemPosition) == "Series"
            seriesInput.visibility = if (visible) View.VISIBLE else View.GONE
            seasonInput.visibility = if (visible) View.VISIBLE else View.GONE
            episodeInput.visibility = if (visible) View.VISIBLE else View.GONE
        }
        category.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) { updateSeriesFields() }
        }
        val previewStatus = TextView(this).apply {
            text = "लिंक डालकर Auto Detect दबाएँ। उपलब्ध नाम, इमेज और कैटेगरी अपने-आप भरेंगे।"
            textSize = 12f; setTextColor(0xFFD9C6E8.toInt()); setPadding(0, dp(6), 0, dp(6))
        }
        box.addView(linkInput); box.addView(detectButton); box.addView(titleInput); box.addView(category)
        box.addView(seriesInput); box.addView(seasonInput); box.addView(episodeInput); box.addView(previewStatus)
        updateSeriesFields()
        detectButton.setOnClickListener {
            val raw = linkInput.text.toString().trim()
            if (!raw.startsWith("http://", true) && !raw.startsWith("https://", true)) {
                linkInput.error = "पहले सही HTTP/HTTPS लिंक डालें"; return@setOnClickListener
            }
            detectButton.isEnabled = false
            previewStatus.text = "लिंक की जानकारी खोजी जा रही है…"
            Thread {
                try {
                    val info = detectLinkMetadata(raw)
                    runOnUiThread {
                        titleInput.setText(info.title)
                        category.setSelection(categories.indexOf(info.category).coerceAtLeast(0))
                        titleInput.tag = info.image
                        previewStatus.text = buildString {
                            append("पहचाना गया: \${info.title}")
                            if (info.description.isNotBlank()) append("\n\${info.description}")
                            append(if (info.image.isNotBlank()) "\nपोस्टर/इमेज मिली।" else "\nइमेज नहीं मिली; डिफॉल्ट इमेज रहेगी।")
                        }
                        detectButton.isEnabled = true
                    }
                } catch (_: Exception) {
                    runOnUiThread {
                        previewStatus.text = "इस लिंक से जानकारी नहीं मिली। नाम/कैटेगरी खुद भर सकते हैं।"
                        detectButton.isEnabled = true
                    }
                }
            }.start()
        }
        AlertDialog.Builder(this).setTitle("Add to Entertainment Library").setView(box)
            .setPositiveButton("SAVE", null).setNegativeButton("CANCEL", null).create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val title = titleInput.text.toString().trim()
                        val link = linkInput.text.toString().trim()
                        if (title.isBlank()) { titleInput.error = "Auto Detect करें या नाम लिखें"; return@setOnClickListener }
                        val parsed = try { parseStreamInput(link) } catch (e: Exception) {
                            linkInput.error = e.message ?: "Playback package पढ़ा नहीं जा सका"; return@setOnClickListener
                        }
                        val parsedUri = Uri.parse(parsed.manifestUrl)
                        if (parsedUri.scheme !in listOf("http", "https") || parsedUri.host.isNullOrBlank()) {
                            linkInput.error = "Valid http/https stream URL डालें"; return@setOnClickListener
                        }
                        val isPackage = link.startsWith("NOVA_PLAYBACK_V1:")
                        val isPlaylist = !isPackage && (parsed.manifestUrl.substringBefore('?').endsWith(".m3u", true) ||
                            parsed.manifestUrl.substringBefore('?').endsWith(".m3u8", true))
                        val selectedCategory = categories[category.selectedItemPosition]
                        val seriesName = if (selectedCategory == "Series") seriesInput.text.toString().trim().ifBlank { title } else ""
                        val seasonName = if (selectedCategory == "Series") seasonInput.text.toString().trim().ifBlank { "Season 1" } else ""
                        val episodeNumber = if (selectedCategory == "Series") episodeInput.text.toString().trim().toIntOrNull() ?: 0 else 0
                        if (selectedCategory == "Series" && episodeNumber <= 0) {
                            episodeInput.error = "Episode नंबर डालें"
                            return@setOnClickListener
                        }
                        addLibraryEntry(LibraryEntry(title, link, selectedCategory, isPlaylist, titleInput.tag as? String ?: "", "Other", "user", seriesName, seasonName, episodeNumber))
                        dialog.dismiss()
                    }
                }
                dialog.show()
            }
    }

    private fun queryDisplayName(uri: Uri): String {
        var name: String? = null
        try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) name = cursor.getString(index)
                }
            }
        } catch (_: Exception) { }
        return name?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
            ?: "Imported media"
    }

    private fun keepUriPermission(uri: Uri) {
        try {
            contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) { }
    }

    private fun importPlaylist(uri: Uri) {
        keepUriPermission(uri)
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalStateException("Playlist file पढ़ी नहीं जा सकी।")
            saveImportedPlaylist(text, uri)
        } catch (e: Exception) {
            status.text = "Playlist import error: ${e.message.orEmpty()}"
        }
    }

    private fun saveImportedPlaylist(text: String, base: Uri, channelMeta: Map<String, Pair<String, String>> = emptyMap(), showScreen: Boolean = true, sourceTag: String = "user") {
        val parsed = parseM3u(text, base, channelMeta)
        if (parsed.isEmpty()) {
            status.text = "इस M3U में कोई channel नहीं मिला।"
            return
        }
        val newEntries = parsed.map { channel ->
            LibraryEntry(channel.first, channel.second, "IPTV: ${channel.third}", false, channel.fourth, channel.fifth, sourceTag)
        }
        // Replace only the catalogue that initiated this refresh. User-imported playlists,
        // external-app links and other IPTV sources must never be erased by a remote refresh.
        if (sourceTag != "user") {
            libraryEntries.removeAll { it.category.startsWith("IPTV: ") && it.source == sourceTag }
        }
        val existingUris = libraryEntries.map { it.uri }.toHashSet()
        libraryEntries.addAll(0, newEntries.filter { it.uri !in existingUris })
        saveLocalLibrary()
        status.text = "${newEntries.size} IPTV channels आपकी NOVA Library में सेव हो गए।"
        if (showScreen) showIptvCategories()
    }

    private var iptvScreenContainer: LinearLayout? = null
    private var iptvOriginalScrollParent: android.view.ViewGroup? = null
    private var iptvSelectedCategory: String? = null
    private var isIptvScreen = false
    private var iptvRefreshError: String? = null

    // India-first native-player playlists, refreshed once per local calendar day.
    private fun loadIndiaFreeTvPlaylist(force: Boolean = false) {
        val refreshPrefs = getSharedPreferences("iptv_refresh_control", MODE_PRIVATE)
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        if (!force && refreshPrefs.getString("base_m3u_last_success_day", "") == today) {
            status.text = "IPTV playlists already refreshed today."
            return
        }
        val sources = listOf(
            "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/india-active.m3u",
            "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/india-active-http.m3u",
            "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/india-geo.m3u",
            "https://iptv-org.github.io/iptv/countries/in.m3u"
        )
        // Global sports playlist is used only for cricket-focused channels, never for all foreign sports channels.
        val globalCricketSource = "https://iptv-org.github.io/iptv/categories/sports.m3u"
        val cricketNamePattern = Regex("cricket|willow", RegexOption.IGNORE_CASE)
        val metadataUrl = "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/channel-meta.json"
        iptvRefreshError = null
        status.text = "Indian channels और global cricket feeds लोड हो रहे हैं…"
        Thread {
            try {
                val seen = HashSet<String>()
                val merged = StringBuilder("#EXTM3U\n")
                var loadedSources = 0
                for (source in sources) {
                    try {
                        val connection = java.net.URL(source).openConnection()
                        connection.connectTimeout = 15000
                        connection.readTimeout = 25000
                        val playlist = connection.getInputStream().bufferedReader().use { it.readLines() }
                        var block = mutableListOf<String>()
                        var addedFromSource = false
                        for (raw in playlist) {
                            val line = raw.trim()
                            if (line.isEmpty() || line.startsWith("#EXTM3U")) continue
                            if (line.startsWith("#EXTINF", true)) block = mutableListOf(line)
                            else if (line.startsWith("#")) { if (block.isNotEmpty()) block.add(line) }
                            else if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                                if (seen.add(line)) {
                                    block.forEach { merged.append(it).append('\n') }
                                    merged.append(line).append('\n')
                                    addedFromSource = true
                                }
                                block = mutableListOf()
                            }
                        }
                        if (addedFromSource) loadedSources++
                    } catch (_: Exception) { }
                }
                // From the global sports catalogue, import only explicitly cricket-branded feeds.
                try {
                    val connection = java.net.URL(globalCricketSource).openConnection()
                    connection.connectTimeout = 15000
                    connection.readTimeout = 25000
                    val playlist = connection.getInputStream().bufferedReader().use { it.readLines() }
                    var block = mutableListOf<String>()
                    var isCricketEntry = false
                    var addedCricket = false
                    for (raw in playlist) {
                        val line = raw.trim()
                        if (line.isEmpty() || line.startsWith("#EXTM3U")) continue
                        if (line.startsWith("#EXTINF", true)) {
                            block = mutableListOf(line)
                            isCricketEntry = cricketNamePattern.containsMatchIn(line)
                        } else if (line.startsWith("#")) {
                            if (block.isNotEmpty()) block.add(line)
                        } else if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                            if (isCricketEntry && seen.add(line)) {
                                val sportsBlock = block.map { item ->
                                    if (item.startsWith("#EXTINF", true)) {
                                        val groupTitleRegex = Regex("group-title=\"[^\"]*\"", RegexOption.IGNORE_CASE)
                                        if (groupTitleRegex.containsMatchIn(item))
                                            item.replace(groupTitleRegex, "group-title=\"Sports\"")
                                        else item.replaceFirst(",", " group-title=\"Sports\",")
                                    } else item
                                }
                                sportsBlock.forEach { merged.append(it).append('\n') }
                                merged.append(line).append('\n')
                                addedCricket = true
                            }
                            block = mutableListOf()
                            isCricketEntry = false
                        }
                    }
                    if (addedCricket) loadedSources++
                } catch (_: Exception) { }
                // Import the global IPTV-org music category and expose it inside IPTV as Music.
                // Each entry is relabelled so the app's category parser places it under Music.
                try {
                    val musicSource = "https://iptv-org.github.io/iptv/categories/music.m3u"
                    val connection = java.net.URL(musicSource).openConnection()
                    connection.connectTimeout = 15000
                    connection.readTimeout = 25000
                    val playlist = connection.getInputStream().bufferedReader().use { it.readLines() }
                    var block = mutableListOf<String>()
                    var addedMusic = false
                    for (raw in playlist) {
                        val line = raw.trim()
                        if (line.isEmpty() || line.startsWith("#EXTM3U")) continue
                        if (line.startsWith("#EXTINF", true)) {
                            val groupRegex = Regex("group-title=\"[^\"]*\"", RegexOption.IGNORE_CASE)
                            val musicInfo = if (groupRegex.containsMatchIn(line)) line.replace(groupRegex, "group-title=\"Music\"")
                                else line.replaceFirst(",", " group-title=\"Music\",")
                            block = mutableListOf(musicInfo)
                        } else if (line.startsWith("#")) {
                            if (block.isNotEmpty()) block.add(line)
                        } else if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                            if (seen.add(line)) {
                                block.forEach { merged.append(it).append('\n') }
                                merged.append(line).append('\n')
                                addedMusic = true
                            }
                            block = mutableListOf()
                        }
                    }
                    if (addedMusic) loadedSources++
                } catch (_: Exception) { }
                if (seen.isEmpty()) throw IllegalStateException("किसी भी source से channel list नहीं मिली।")
                val channelMeta = HashMap<String, Pair<String, String>>()
                try {
                    val connection = java.net.URL(metadataUrl).openConnection()
                    connection.connectTimeout = 12000
                    connection.readTimeout = 18000
                    val root = JSONObject(connection.getInputStream().bufferedReader().use { it.readText() })
                    val channels = root.optJSONObject("channels")
                    if (channels != null) {
                        val keys = channels.keys()
                        while (keys.hasNext()) {
                            val id = keys.next()
                            val item = channels.optJSONObject(id) ?: continue
                            val language = item.optJSONArray("langs")?.optString(0).orEmpty()
                            val category = item.optJSONArray("cats")?.optString(0).orEmpty()
                            channelMeta[id.substringBefore('@').lowercase()] = category to language
                        }
                    }
                } catch (_: Exception) { }
                val combined = merged.toString()
                val parsedChannels = parseM3u(combined, Uri.parse(sources.first()), channelMeta)
                if (parsedChannels.isEmpty()) throw IllegalStateException("M3U डाउनलोड हुई, लेकिन कोई पढ़ने योग्य चैनल नहीं मिला। Playlist format या EXTINF/stream URL entries जाँचें।")
                runOnUiThread {
                    // Rebuild the visible IPTV screen from the refreshed shared playlist.
                    val reopenIptv = isIptvScreen
                    if (reopenIptv) closeIptvScreen()
                    saveImportedPlaylist(combined, Uri.parse(sources.first()), channelMeta, reopenIptv, "india_base")
                    refreshPrefs.edit().putString("base_m3u_last_success_day", today).apply()
                    iptvRefreshError = null
                    status.text = "${parsedChannels.size} पढ़ने योग्य चैनल • $loadedSources sources • ${channelMeta.size} metadata entries."
                }
            } catch (e: Exception) {
                runOnUiThread {
                    // Keep the last saved channels intact when every remote source is unavailable.
                    iptvRefreshError = "IPTV डाउनलोड/रीड नहीं हो पाई। कारण: ${e.message ?: e.javaClass.simpleName}"
                    status.text = iptvRefreshError.orEmpty()
                    if (isIptvScreen) closeIptvScreen()
                    showIptvCategories()
                }
            }
        }.start()
    }

    // Fetch the user's separately managed M3U playlist without replacing built-in IPTV channels.
    // Updating extra-iptv.m3u online does not require another APK release.
    private fun refreshOnlineExtraIptvPlaylist(force: Boolean = false, catalogVersion: Int? = null) {
        val refreshPrefs = getSharedPreferences("iptv_refresh_control", MODE_PRIVATE)
        val today = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date())
        if (!force && refreshPrefs.getString("extra_m3u_last_success_day", "") == today) return
        Thread {
            try {
                val endpoint = "https://raw.githubusercontent.com/BDM012395/Universal-Player-Updates/main/extra-iptv.m3u?nocache=" + System.currentTimeMillis()
                val connection = java.net.URL(endpoint).openConnection()
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                connection.setRequestProperty("Pragma", "no-cache")
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                val playlistText = connection.getInputStream().bufferedReader().use { it.readText() }
                val parsed = parseM3u(playlistText, Uri.parse(endpoint))
                if (parsed.isEmpty() && playlistText.lineSequence().any { it.trim().startsWith("#EXTINF", true) }) {
                    throw IllegalStateException("Online M3U में valid channel links नहीं मिले।")
                }
                runOnUiThread {
                    libraryEntries.removeAll { it.logo == "__remote_extra_iptv__" }
                    val existingUris = libraryEntries.filter { it.category.startsWith("IPTV: ") }.map { it.uri }.toHashSet()
                    val additions = parsed.filter { it.second !in existingUris }.map { channel ->
                        LibraryEntry(channel.first, channel.second, "IPTV: ${channel.third}", false, "__remote_extra_iptv__", channel.fifth, "remote_extra")
                    }
                    libraryEntries.addAll(0, additions)
                    saveLocalLibrary()
                    refreshPrefs.edit().putString("extra_m3u_last_success_day", today).apply()
                    if (catalogVersion != null) refreshPrefs.edit().putInt("extra_m3u_catalog_version", catalogVersion).apply()
                    status.text = "Extra online M3U refreshed: ${additions.size} channel(s) added."
                    if (isIptvScreen) {
                        closeIptvScreen()
                        showIptvCategories()
                    }
                }
            } catch (e: Exception) {
                // Keep the last successful extra playlist if the server is unavailable.
                runOnUiThread { status.text = "Extra M3U refresh failed; saved extra channels are unchanged." }
            }
        }.start()
    }

    private fun showIptvCategories() {
        val entries = libraryEntries.filter { it.category.startsWith("IPTV: ") }
        val categories = entries.map { it.category.removePrefix("IPTV: ") }.distinct()
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val originalParent = rootScroll.parent as? android.view.ViewGroup ?: return

        isIptvScreen = true
        iptvOriginalScrollParent = originalParent
        (playerContainer.parent as? android.view.ViewGroup)?.removeView(playerContainer)
        originalParent.removeView(rootScroll)

        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF070B16.toInt())
            // Android 15 edge-to-edge can place app content behind the system
            // navigation bar. Keep the IPTV footer safely above Back/Home/Recents.
            // The footer stays well above the system navigation zone; the bottom
            // spacer is deliberately empty and cannot receive taps.
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
                val navBottom = insets.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.navigationBars()
                ).bottom
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, navBottom + dp(32))
                insets
            }
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(8))
            setBackgroundColor(0xFF121A2B.toInt())
        }
        header.addView(TextView(this).apply {
            text = "MULTIPLAYER  •  LIVE TV"
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(-1)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "✕  CLOSE"
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFC94A.toInt())
            setPadding(dp(12), dp(8), dp(8), dp(8))
            contentDescription = "Close IPTV section and return to Home"
            setOnClickListener { openBottomSection("Home") }
        })
        screen.addView(header)
        screen.addView(playerContainer, LinearLayout.LayoutParams(-1, dp(230)))

        val categoryStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF121A2B.toInt())
        }
        val categoryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(6), dp(8), dp(6))
        }
        categoryStrip.addView(categoryRow)
        screen.addView(categoryStrip, LinearLayout.LayoutParams(-1, -2))

        var selectedLanguage = "All"
        val favoritePrefs = getSharedPreferences("iptv_favorites", MODE_PRIVATE)
        val favoriteUris = favoritePrefs.getStringSet("uris", emptySet())?.toMutableSet() ?: mutableSetOf()
        val languageOptions = listOf("All languages") + entries.map { it.language.trim() }
            .filter { it.isNotBlank() && it != "Other" }
            .distinct().sorted()
            .let { it + if (entries.any { entry -> entry.language == "Other" }) listOf("Other") else emptyList() }
        val languageFilter = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, languageOptions)
            setPrompt("Filter by language")
            setPadding(dp(12), dp(3), dp(12), dp(3))
            setBackgroundColor(0xFF1B2635.toInt())
        }
        screen.addView(languageFilter, LinearLayout.LayoutParams(-1, dp(48)).apply {
            setMargins(dp(10), dp(6), dp(10), dp(4))
        })

        val searchBox = EditText(this).apply {
            hint = "चैनल खोजें — जैसे Star Sports, Zee, Sony…"
            isSingleLine = true
            textSize = 14f
            setTextColor(0xFFF4F6F9.toInt())
            setHintTextColor(0xFF9AA7B7.toInt())
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setBackgroundColor(0xFF1B2635.toInt())
        }
        screen.addView(searchBox, LinearLayout.LayoutParams(-1, dp(48)).apply {
            setMargins(dp(10), dp(6), dp(10), dp(4))
        })
        val favoritesOnly = CheckBox(this).apply {
            text = "★ पसंदीदा चैनल"
            setTextColor(0xFFFFD166.toInt())
            buttonTintList = android.content.res.ColorStateList.valueOf(0xFFFFD166.toInt())
        }
        screen.addView(favoritesOnly, LinearLayout.LayoutParams(-1, dp(40)).apply {
            setMargins(dp(12), 0, dp(10), 0)
        })
        val listScroll = ScrollView(this).apply { isFillViewport = true }
        val listContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(14))
        }
        listScroll.addView(listContent)
        screen.addView(listScroll, LinearLayout.LayoutParams(-1, 0, 1f))

        fun showCategory(category: String) {
            iptvSelectedCategory = category
            listContent.removeAllViews()
            val query = searchBox.text.toString().trim()
            val showFavorites = favoritesOnly.isChecked
            val items = entries.filter { entry ->
                val matchesCategory = query.isNotBlank() || showFavorites || entry.category.removePrefix("IPTV: ") == category
                val matchesLanguage = selectedLanguage == "All" || entry.language.equals(selectedLanguage, true)
                val matchesQuery = query.isBlank() || entry.title.contains(query, true) || entry.category.contains(query, true)
                val matchesFavorite = !showFavorites || favoriteUris.contains(entry.uri)
                matchesCategory && matchesLanguage && matchesQuery && matchesFavorite
            }
            items.forEach { entry ->
                val channelRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(10), dp(8), dp(10), dp(8))
                    background = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(0xFF1D2B45.toInt(), 0xFF121D31.toInt())
                    ).apply { cornerRadius = dp(15).toFloat(); setStroke(dp(1), 0x334C6A9C) }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        status.text = "Loading " + entry.title + "…"
                        playSavedStream(entry.uri, entry.title)
                    }
                }
                if (entry.logo.isNotBlank()) {
                    val artwork = ImageView(this).apply {
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setPadding(dp(3), dp(3), dp(3), dp(3))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF263653.toInt()); cornerRadius = dp(11).toFloat()
                        }
                        contentDescription = entry.title + " logo"
                        tag = entry.logo
                    }
                    channelRow.addView(artwork, LinearLayout.LayoutParams(dp(52), dp(46)))
                    val cachedLogo = iptvLogoCache.get(entry.logo)
                    if (cachedLogo != null) {
                        artwork.setImageBitmap(cachedLogo)
                    } else if (iptvLogoLoads.add(entry.logo)) {
                        try {
                            iptvLogoExecutor.execute {
                                try {
                                    val connection = (java.net.URL(entry.logo).openConnection() as java.net.HttpURLConnection).apply {
                                        connectTimeout = 3500
                                        readTimeout = 4500
                                        instanceFollowRedirects = true
                                        setRequestProperty("User-Agent", "UniversalPlayer/1.10")
                                    }
                                    try {
                                        val bytes = connection.inputStream.use { it.readBytes() }
                                        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                                        val sample = if (bounds.outWidth > 0 && bounds.outHeight > 0)
                                            maxOf(1, Integer.highestOneBit(maxOf(bounds.outWidth / 128, bounds.outHeight / 128))) else 1
                                        val bitmap = android.graphics.BitmapFactory.decodeByteArray(
                                            bytes, 0, bytes.size,
                                            android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
                                        )
                                        if (bitmap != null) {
                                            iptvLogoCache.put(entry.logo, bitmap)
                                            runOnUiThread {
                                                if (artwork.tag == entry.logo) artwork.setImageBitmap(bitmap)
                                            }
                                        }
                                    } finally { connection.disconnect() }
                                } catch (_: Exception) { }
                                finally { iptvLogoLoads.remove(entry.logo) }
                            }
                        } catch (_: java.util.concurrent.RejectedExecutionException) {
                            iptvLogoLoads.remove(entry.logo)
                        }
                    }
                } else {
                    val artwork = TextView(this).apply {
                        text = categoryEmoji(entry.category.removePrefix("IPTV: "))
                        textSize = 23f
                        gravity = android.view.Gravity.CENTER
                        setTextColor(0xFF9CEBFA.toInt())
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF263653.toInt()); cornerRadius = dp(11).toFloat()
                        }
                    }
                    channelRow.addView(artwork, LinearLayout.LayoutParams(dp(52), dp(46)))
                }
                channelRow.addView(TextView(this).apply {
                    text = entry.title
                    textSize = 14f
                    maxLines = 2
                    setTextColor(0xFFF4F6F9.toInt())
                    setPadding(dp(12), 0, dp(8), 0)
                }, LinearLayout.LayoutParams(0, -2, 1f))
                channelRow.addView(TextView(this).apply {
                    text = if (favoriteUris.contains(entry.uri)) "★" else "☆"
                    textSize = 22f
                    setTextColor(0xFFFFD166.toInt())
                    setPadding(dp(8), dp(4), dp(8), dp(4))
                    setOnClickListener {
                        if (!favoriteUris.add(entry.uri)) favoriteUris.remove(entry.uri)
                        favoritePrefs.edit().putStringSet("uris", HashSet(favoriteUris)).apply()
                        showCategory(iptvSelectedCategory ?: category)
                    }
                })
                listContent.addView(channelRow, LinearLayout.LayoutParams(-1, -2).apply {
                    setMargins(0, dp(3), 0, dp(3))
                })
            }
            if (items.isEmpty()) {
                listContent.addView(TextView(this).apply {
                    text = "इस कैटेगरी में कोई चैनल नहीं है।"
                    setTextColor(0xFFE5EAF1.toInt())
                    setPadding(dp(12), dp(18), dp(12), dp(18))
                })
            }
            for (index in 0 until categoryRow.childCount) {
                val child = categoryRow.getChildAt(index)
                if (child is TextView) {
                    val selected = child.tag == category
                    child.setTextColor(if (selected) 0xFF07111F.toInt() else 0xFFDCE7F7.toInt())
                    child.background = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        if (selected) intArrayOf(0xFFB66BFF.toInt(), 0xFF6B65F5.toInt())
                        else intArrayOf(0xFF263653.toInt(), 0xFF192840.toInt())
                    ).apply { cornerRadius = dp(18).toFloat(); setStroke(dp(1), if (selected) 0xFFBCA2FF.toInt() else 0x445C79A8) }
                }
            }
        }

        languageFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) { }
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedLanguage = if (position == 0) "All" else languageOptions[position]
                iptvSelectedCategory?.let { showCategory(it) }
            }
        }

        favoritesOnly.setOnCheckedChangeListener { _, _ ->
            iptvSelectedCategory?.let { showCategory(it) }
        }
        val searchHandler = android.os.Handler(mainLooper)
        var pendingSearch: Runnable? = null
        searchBox.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) { }
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                pendingSearch?.let { searchHandler.removeCallbacks(it) }
                val task = Runnable { iptvSelectedCategory?.let { showCategory(it) } }
                pendingSearch = task
                searchHandler.postDelayed(task, 180)
            }
            override fun afterTextChanged(s: android.text.Editable?) { }
        })

        if (entries.isEmpty()) {
            iptvRefreshError?.takeIf { it.isNotBlank() }?.let { errorMessage ->
                listContent.addView(TextView(this).apply {
                    text = errorMessage
                    textSize = 15f
                    setTextColor(0xFFFFC4A8.toInt())
                    setPadding(dp(18), dp(22), dp(18), dp(14))
                })
            }
            listContent.addView(TextView(this).apply {
                text = "अभी कोई चैनल सेव नहीं है। M3U playlist import करें।"
                textSize = 15f
                setTextColor(0xFFE5EAF1.toInt())
                setPadding(dp(18), dp(28), dp(18), dp(18))
            })
            listContent.addView(Button(this).apply {
                text = "RETRY ONLINE IPTV"
                setOnClickListener {
                    iptvRefreshError = null
                    status.text = "ऑनलाइन IPTV चैनल डाउनलोड हो रहे हैं…"
                    loadIndiaFreeTvPlaylist(force = true)
                    closeIptvScreen()
                    showIptvCategories()
                }
            })
            listContent.addView(Button(this).apply {
                text = "IMPORT M3U"
                setOnClickListener {
                    playlistPicker.launch(arrayOf("audio/x-mpegurl", "application/vnd.apple.mpegurl", "text/plain", "*/*"))
                }
            })
        } else {
            categories.forEach { category ->
                categoryRow.addView(TextView(this).apply {
                    tag = category
                    text = categoryEmoji(category) + "  " + category.uppercase()
                    textSize = 13f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    gravity = android.view.Gravity.CENTER
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    setTextColor(-1)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(0xFF263653.toInt()); cornerRadius = dp(18).toFloat()
                        setStroke(dp(1), 0x445C79A8)
                    }
                    setOnClickListener { showCategory(category) }
                }, LinearLayout.LayoutParams(-2, -2).apply {
                    setMargins(dp(4), 0, dp(4), 0)
                })
            }
            showCategory(iptvSelectedCategory?.takeIf { categories.contains(it) } ?: categories.first())
        }

        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(6), dp(5), dp(6), dp(5))
            setBackgroundColor(0xFF121A2B.toInt())
        }
        footer.addView(Button(this).apply {
            text = "MANAGE"
            setOnClickListener { showManageLibrary("IPTV"); showIptvCategories() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (entries.isNotEmpty()) screen.addView(footer)

        iptvScreenContainer = screen
        originalParent.addView(screen, android.view.ViewGroup.LayoutParams(-1, -1))
        activeBottomSection = "IPTV"
        updateBottomNavigationSelection()
        bottomNavigation.bringToFront()
    }

    private fun closeIptvScreen() {
        isIptvScreen = false
        val screen = iptvScreenContainer ?: return
        (screen.parent as? android.view.ViewGroup)?.removeView(screen)
        iptvScreenContainer = null
        val originalParent = iptvOriginalScrollParent
        if (originalParent != null) {
            (playerContainer.parent as? android.view.ViewGroup)?.removeView(playerContainer)
            originalParent.addView(rootScroll, android.view.ViewGroup.LayoutParams(-1, -1))
            rootContent.addView(playerContainer, 1, LinearLayout.LayoutParams(-1, (230 * resources.displayMetrics.density).toInt()))
            for (index in 0 until rootContent.childCount) rootContent.getChildAt(index).visibility = View.VISIBLE
        }
    }

    private fun categoryEmoji(category: String): String {
        val c = category.lowercase()
        return when { c.contains("devotional") || c.contains("bhakti") || c.contains("spiritual") -> "🛕"; c.contains("news") -> "📰"; c.contains("music") -> "🎵"; c.contains("sport") -> "🏏"; c.contains("movie") || c.contains("cinema") -> "🎬"; c.contains("kids") -> "🧸"; c.contains("entertain") -> "📺"; else -> "▶" }
    }

    private fun showIptvChannels(category: String) {
        val entries = libraryEntries.filter { it.category == "IPTV: $category" }
        if (entries.isEmpty()) return
        AlertDialog.Builder(this).setTitle(category)
            .setItems(entries.map { it.title }.toTypedArray()) { _, index ->
                status.text = "Loading ${entries[index].title}…"
                playSavedStream(entries[index].uri)
            }
            .setNegativeButton("BACK") { _, _ -> showIptvCategories() }
            .show()
    }

    private fun importMedia(uri: Uri) {
        keepUriPermission(uri)
        val mime = contentResolver.getType(uri).orEmpty()
        val category = if (mime.startsWith("audio/")) "Music" else "Movies & Videos"
        val title = queryDisplayName(uri)
        addLibraryEntry(LibraryEntry(title, uri.toString(), category, false))
        play(uri, mime.ifBlank { null })
    }


    // Remote Movies / Videos / Series catalog. Served by the Cloudflare Worker backed by the private GitHub catalog.
    private data class RemoteMediaEntry(
        val id: String,
        val title: String,
        val category: String,
        val streamUrl: String,
        val posterUrl: String = "",
        val year: String = "",
        val rating: String = "",
        val description: String = "",
        val season: String = "",
        val episode: String = "",
        val episodeTitle: String = "",
        val genre: String = "",
        val director: String = "",
        val cast: String = "",
        val language: String = "",
        val playbackValue: String = streamUrl,
        val isPlaylist: Boolean = false,
        val playbackConfigId: String = "",
        val seriesName: String = "",
        val seasonName: String = "",
        val country: String = "",
        val tags: String = "",
        val industry: String = "",
        val featured: Boolean = false,
        val trending: Boolean = false
    )

    private val remoteMediaEntries = mutableListOf<RemoteMediaEntry>()
    private val mediaCatalogPrefs by lazy { getSharedPreferences("universal_media_catalog", MODE_PRIVATE) }
    private val mediaCatalogApiUrl = "https://raw.githubusercontent.com/BDM012395/Universal-Player-Updates/main/media-catalog/catalog.json"
    private val privatePlaybackApiBase = "https://universal-player-catalog-admin.veersingh-dhaked93.workers.dev"

    private fun mediaPlaybackValue(item: JSONObject, streamUrl: String): String {
        val explicitPackage = item.optString("playbackPackage").trim()
            .ifBlank { item.optString("package").trim() }
        if (explicitPackage.startsWith("NOVA_PLAYBACK_V1:")) return explicitPackage
        val hasPlaybackOptions = item.has("headers") || item.has("drm") || item.has("clearKey") || item.has("mimeType")
        if (!hasPlaybackOptions) return streamUrl
        val payload = JSONObject().put("url", streamUrl)
        listOf("headers", "drm", "clearKey", "mimeType").forEach { key ->
            if (item.has(key) && !item.isNull(key)) payload.put(key, item.get(key))
        }
        return "NOVA_PLAYBACK_V1:" + payload.toString()
    }

    private fun refreshRemoteMediaCatalog(onComplete: (() -> Unit)? = null) {
        Thread {
            try {
                val catalogUrl = mediaCatalogApiUrl + "?refresh=" + System.currentTimeMillis()
                val connection = java.net.URL(catalogUrl).openConnection()
                connection.useCaches = false
                connection.setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                connection.setRequestProperty("Pragma", "no-cache")
                connection.connectTimeout = 12000
                connection.readTimeout = 18000
                val root = JSONObject(connection.getInputStream().bufferedReader().use { it.readText() })
                if (root.optInt("schemaVersion", -1) != 1) {
                    throw IllegalArgumentException("Unsupported catalog schema")
                }
                val categories = root.optJSONArray("categories")
                    ?: throw IllegalArgumentException("Catalog is missing categories")
                val categoryIds = mutableSetOf<String>()
                for (index in 0 until categories.length()) {
                    val group = categories.optJSONObject(index)
                        ?: throw IllegalArgumentException("Invalid catalog category")
                    val id = group.optString("id").trim().lowercase()
                    if (id in listOf("movies", "videos", "series")) {
                        if (group.optJSONArray("items") == null) {
                            throw IllegalArgumentException("Category items are missing")
                        }
                        categoryIds.add(id)
                    }
                }
                if (!categoryIds.containsAll(listOf("movies", "videos", "series"))) {
                    throw IllegalArgumentException("Catalog categories are incomplete")
                }
                val loaded = mutableListOf<RemoteMediaEntry>()
                for (i in 0 until categories.length()) {
                    val categoryObject = categories.optJSONObject(i) ?: continue
                    if (!categoryObject.optBoolean("enabled", true)) continue
                    val categoryId = categoryObject.optString("id").trim().lowercase()
                    val category = when (categoryId) {
                        "movies" -> "Movies"
                        "videos" -> "Live TV & Sports"
                        "series" -> "Series"
                        else -> continue
                    }
                    val items = categoryObject.optJSONArray("items") ?: JSONArray()
                    for (j in 0 until items.length()) {
                        val item = items.optJSONObject(j) ?: continue
                        if (!item.optBoolean("enabled", true)) continue
                        val title = item.optString("title").trim()
                        val streamUrl = item.optString("streamUrl").trim()
                            .ifBlank { item.optString("url").trim() }
                            .ifBlank { item.optString("uri").trim() }
                        val playbackConfigId = item.optString("playbackConfigId").trim()
                        val parsed = Uri.parse(streamUrl)
                        val hasPrivateConfig = playbackConfigId.isNotBlank()
                        if (title.isBlank() || (!hasPrivateConfig && (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()))) continue
                        loaded.add(RemoteMediaEntry(
                            item.optString("id", categoryId + "-" + j),
                            title, category, streamUrl,
                            item.optString("posterUrl").trim().ifBlank { item.optString("imageUrl").trim() }.ifBlank { item.optString("thumbnailUrl").trim() },
                            item.optString("year").trim(),
                            item.optString("rating").trim(),
                            item.optString("description").trim(),
                            item.optString("season").trim().ifBlank { item.optString("seasonNumber").trim() },
                            item.optString("episode").trim().ifBlank { item.optString("episodeNumber").trim() },
                            item.optString("episodeTitle").trim(),
                            item.optString("genre").trim(),
                            item.optString("director").trim(),
                            item.optString("cast").trim(),
                            item.optString("language").trim(),
                            mediaPlaybackValue(item, streamUrl),
                            item.optBoolean("playlist", false),
                            playbackConfigId,
                            item.optString("seriesName").trim(),
                            item.optString("seasonName").trim(),
                            item.optString("country").trim().ifBlank { item.optString("originCountry").trim() }.ifBlank { item.optString("productionCountry").trim() },
                            item.optString("tags").trim(),
                            item.optString("industry").trim(),
                            item.optBoolean("featured", false),
                            item.optBoolean("trending", false)
                        ))
                    }
                }
                runOnUiThread {
                    remoteMediaEntries.clear()
                    remoteMediaEntries.addAll(loaded)
                    mediaCatalogPrefs.edit().putString("cached_catalog", root.toString()).apply()
                    onComplete?.invoke()
                }
            } catch (_: Exception) {
                // Keep the last known-good catalog when the API is temporarily unavailable.
                // The caller may update dialogs/views, so always invoke it on the UI thread.
                runOnUiThread { onComplete?.invoke() }
            }
        }.start()
    }


    private val homeHeroHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var homeHeroTick: Runnable? = null

    private fun renderHomeCatalogRows() {
        val host = findViewById<LinearLayout>(R.id.home_catalog_sections) ?: return
        host.removeAllViews()
        val heroHost = findViewById<LinearLayout>(R.id.featured_media_carousel)
        heroHost?.removeAllViews()
        homeHeroTick?.let { homeHeroHandler.removeCallbacks(it) }
        val movies = remoteMediaEntries.filter { it.category == "Movies" && it.posterUrl.startsWith("http") }.distinctBy { it.id }
        val series = remoteMediaEntries.filter { it.category == "Series" && it.posterUrl.startsWith("http") }.distinctBy { it.id }
        val density = resources.displayMetrics.density
        fun hdp(v: Int) = (v * density).toInt()
        fun split(raw: String) = raw.split(",", ";", "|", "/").map { it.trim().lowercase() }.filter { it.isNotBlank() }
        fun has(entry: RemoteMediaEntry, vararg terms: String): Boolean {
            val haystack = (entry.genre + " " + entry.tags + " " + entry.language + " " + entry.country + " " + entry.industry).lowercase()
            return terms.any { term -> haystack.contains(term.lowercase()) }
        }
        // Home hero is a movie-only banner carousel. Movies and Series screens remain unchanged.
        val heroItems = movies.sortedWith(compareByDescending<RemoteMediaEntry> { it.featured || it.trending }
            .thenByDescending { it.year.toIntOrNull() ?: 0 }).take(10)
        if (heroHost != null && heroItems.isNotEmpty()) {
            val frame = FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(-1, hdp(350))
                background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFF18243A.toInt()); cornerRadius = hdp(16).toFloat() }
                clipToOutline = true
                isClickable = true
                isFocusable = true
            }
            val poster = ImageView(this).apply {
                layoutParams = FrameLayout.LayoutParams(-1, -1)
                scaleType = ImageView.ScaleType.CENTER_CROP
                contentDescription = "Featured movie"
            }
            frame.addView(poster)
            val shade = View(this).apply {
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                    intArrayOf(0x00000000, 0xE6000000.toInt())
                )
                layoutParams = FrameLayout.LayoutParams(-1, hdp(165), android.view.Gravity.BOTTOM)
            }
            frame.addView(shade)
            val overlay = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.BOTTOM
                setPadding(hdp(16), hdp(12), hdp(16), hdp(16))
                layoutParams = FrameLayout.LayoutParams(-1, -2, android.view.Gravity.BOTTOM)
            }
            val title = TextView(this).apply {
                textSize = 21f; maxLines = 2; setTextColor(-1)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
            }
            overlay.addView(title)
            val hint = TextView(this).apply {
                text = "FEATURED MOVIE  •  TAP TO WATCH  ›"
                textSize = 10f; letterSpacing = .08f; setTextColor(0xFFFFC94A.toInt())
                setPadding(0, hdp(5), 0, 0)
            }
            overlay.addView(hint)
            val position = TextView(this).apply {
                textSize = 11f; setTextColor(0xFFE6EAF2.toInt())
                setPadding(0, hdp(8), 0, 0)
            }
            overlay.addView(position)
            frame.addView(overlay)
            heroHost.addView(frame)
            var heroIndex = 0
            fun showHero(index: Int) {
                val item = heroItems[index]
                title.text = item.title + if (item.year.isNotBlank()) "  •  " + item.year else ""
                poster.contentDescription = item.title
                position.text = "${index + 1} / ${heroItems.size}     SWIPE  ‹  ›"
                loadRemoteSeriesPoster(poster, item.posterUrl, 350)
                frame.setOnClickListener { showRemoteMediaDetails(item) }
            }
            showHero(heroIndex)
            val tick = object : Runnable {
                override fun run() {
                    if (activeBottomSection != "Home" || isFinishing || isDestroyed) return
                    heroIndex = (heroIndex + 1) % heroItems.size
                    showHero(heroIndex)
                    homeHeroHandler.postDelayed(this, 5500L)
                }
            }
            homeHeroTick = tick
            if (heroItems.size > 1) {
                frame.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> true
                        android.view.MotionEvent.ACTION_UP -> {
                            val dx = event.x - event.downTime.toFloat() // replaced below by tracked gesture delta
                            true
                        }
                        else -> true
                    }
                }
                var swipeStartX = 0f
                frame.setOnTouchListener { view, event ->
                    when (event.actionMasked) {
                        android.view.MotionEvent.ACTION_DOWN -> {
                            swipeStartX = event.x
                            true
                        }
                        android.view.MotionEvent.ACTION_UP -> {
                            val dx = event.x - swipeStartX
                            if (kotlin.math.abs(dx) > hdp(36)) {
                                heroIndex = (heroIndex + if (dx < 0) 1 else heroItems.size - 1) % heroItems.size
                                showHero(heroIndex)
                                homeHeroHandler.removeCallbacks(tick)
                                homeHeroHandler.postDelayed(tick, 5500L)
                            } else {
                                view.performClick()
                            }
                            true
                        }
                        android.view.MotionEvent.ACTION_CANCEL -> true
                        else -> true
                    }
                }
                homeHeroHandler.postDelayed(tick, 5500L)
            }
        }

        fun addHomeRow(heading: String, items: List<RemoteMediaEntry>, target: String?) {
            if (items.isEmpty()) return
            val displayItems = if (target == "Series") {
                items.groupBy { remoteSeriesName(it) }.values.mapNotNull { group ->
                    group.firstOrNull { it.posterUrl.isNotBlank() } ?: group.firstOrNull()
                }
            } else items
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, hdp(14), 0, hdp(7))
            }
            titleRow.addView(TextView(this).apply {
                text = heading; textSize = 17f; setTextColor(-1); typeface = android.graphics.Typeface.DEFAULT_BOLD
            }, LinearLayout.LayoutParams(0, -2, 1f))
            if (target != null) titleRow.addView(TextView(this).apply {
                text = "MORE  ›"; textSize = 10f; letterSpacing = .08f; setTextColor(0xFFFFC94A.toInt())
                setPadding(hdp(8), hdp(8), 0, hdp(8))
                setOnClickListener { showRemoteMediaGrid(target) }
            })
            host.addView(titleRow)
            val strip = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; clipToPadding = false }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            displayItems.distinctBy { if (target == "Series") remoteSeriesName(it) else it.id }.take(30).forEach { entry ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(hdp(4), hdp(4), hdp(10), hdp(5))
                    isClickable = true; isFocusable = true
                    setOnClickListener {
                        if (target == "Series") {
                            val name = remoteSeriesName(entry)
                            val matching = remoteMediaEntries.filter { remoteSeriesName(it).equals(name, true) }
                            showRemoteSeriesSeasons(name, matching)
                        } else showRemoteMediaDetails(entry)
                    }
                }
                val image = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(hdp(116), hdp(164))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = android.graphics.drawable.GradientDrawable().apply { setColor(0xFF20283A.toInt()); cornerRadius = hdp(10).toFloat() }
                    contentDescription = entry.title
                }
                card.addView(image)
                if (entry.posterUrl.isNotBlank()) loadRemoteSeriesPoster(image, entry.posterUrl, 164)
                card.addView(TextView(this).apply {
                    text = if (target == "Series") remoteSeriesName(entry) else entry.title; textSize = 11f; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(0xFFF3F5FA.toInt())
                    setPadding(hdp(2), hdp(5), hdp(2), 0)
                }, LinearLayout.LayoutParams(hdp(116), -2))
                row.addView(card)
            }
            strip.addView(row); host.addView(strip)
        }
        // Combined Home shelves keep both content types discoverable together.
        val latestMixed = allHomeMedia.sortedByDescending { it.year.toIntOrNull() ?: 0 }.take(18)
        val trendingMixed = allHomeMedia.filter { it.trending || it.featured }
            .ifEmpty { allHomeMedia.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 } }.take(18)
        addHomeRow("Latest on MultiPlayer — Movies & Series", latestMixed, null)
        addHomeRow("Trending Now — Movies & Series", trendingMixed, null)
        addHomeRow("Latest Movies", movies.sortedByDescending { it.year.toIntOrNull() ?: 0 }.take(12), "Movies")
        addHomeRow("Latest Series", series.sortedByDescending { it.year.toIntOrNull() ?: 0 }.take(12), "Series")
        addHomeRow("Trending Movies", movies.filter { it.trending || it.featured }.ifEmpty { movies.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 } }.take(12), "Movies")
        addHomeRow("Popular Series", series.filter { it.trending || it.featured }.ifEmpty { series.sortedByDescending { it.rating.toDoubleOrNull() ?: 0.0 } }.take(12), "Series")
        addHomeRow("Bollywood Movies", movies.filter { it.industry.equals("Bollywood", true) || has(it, "bollywood") || split(it.language).any { v -> v in listOf("hindi") } }, "Movies")
        addHomeRow("Hollywood Movies", movies.filter { it.industry.equals("Hollywood", true) || has(it, "hollywood") }, "Movies")
        addHomeRow("South Indian Movies", movies.filter { it.industry.equals("South Indian", true) || has(it, "south indian", "tamil", "telugu", "malayalam", "kannada") }, "Movies")
        addHomeRow("Horror Movies", movies.filter { has(it, "horror") }, "Movies")
        addHomeRow("Action Movies", movies.filter { has(it, "action") }, "Movies")
        addHomeRow("Thriller & Mystery Movies", movies.filter { has(it, "thriller", "mystery", "crime") }, "Movies")
        addHomeRow("Romance Movies", movies.filter { has(it, "romance", "romantic") }, "Movies")
        addHomeRow("Comedy Movies", movies.filter { has(it, "comedy") }, "Movies")
        addHomeRow("Sci-Fi & Fantasy Movies", movies.filter { has(it, "sci-fi", "science fiction", "fantasy") }, "Movies")
        addHomeRow("Animation & Family Movies", movies.filter { has(it, "animation", "family") }, "Movies")
        // Discovery shelves use only explicit catalog metadata. Never infer a genre
        // from a title, poster artwork, or an unrelated field such as country.
        fun values(raw: String): Set<String> = split(raw).toSet()
        fun genreOrTag(entry: RemoteMediaEntry, vararg terms: String): Boolean {
            val explicit = values(entry.genre) + values(entry.tags)
            return terms.any { term -> explicit.any { value -> value == term.lowercase() } }
        }
        fun industryIs(entry: RemoteMediaEntry, vararg names: String): Boolean =
            values(entry.industry).any { value -> names.any { value == it.lowercase() } }
        fun languageIs(entry: RemoteMediaEntry, vararg names: String): Boolean =
            values(entry.language).any { value -> names.any { value == it.lowercase() } }
        fun countryIs(entry: RemoteMediaEntry, vararg names: String): Boolean =
            values(entry.country).any { value -> names.any { value == it.lowercase() } }

        addHomeRow("Adventure Movies", movies.filter { genreOrTag(it, "adventure") }, "Movies")
        addHomeRow("War & Military Movies", movies.filter { genreOrTag(it, "war", "military") }, "Movies")
        addHomeRow("Documentary Movies", movies.filter { genreOrTag(it, "documentary") }, "Movies")
        addHomeRow("Biography & True Story", movies.filter { genreOrTag(it, "biography", "true story", "based on true events") }, "Movies")
        addHomeRow("Superhero Movies", movies.filter { genreOrTag(it, "superhero") }, "Movies")
        addHomeRow("Sports Movies", movies.filter { genreOrTag(it, "sports", "sport") }, "Movies")
        addHomeRow("Historical & Period Movies", movies.filter { genreOrTag(it, "historical", "history", "period") }, "Movies")
        addHomeRow("Musical Movies", movies.filter { genreOrTag(it, "musical", "music") }, "Movies")
        addHomeRow("Kids & Family Movies", movies.filter { genreOrTag(it, "kids", "children", "family") }, "Movies")
        addHomeRow("Mind-Bending Movies", movies.filter { genreOrTag(it, "mind-bending", "psychological", "surreal") }, "Movies")

        // Build additional Home shelves directly from metadata present in the online catalog.
        // This keeps newly added genres, languages, industries and countries visible without
        // requiring another hard-coded shelf for each catalog value.
        fun addDynamicMovieShelves(heading: String, rawValues: (RemoteMediaEntry) -> String) {
            val available = movies.flatMap { entry -> values(rawValues(entry)).toList() }
                .filter { it.isNotBlank() }
                .distinct()
                .sorted()
            available.forEach { value ->
                val matching = movies.filter { entry -> values(rawValues(entry)).contains(value) }
                if (matching.isNotEmpty()) {
                    val label = value.split(" ").joinToString(" ") { word ->
                        word.replaceFirstChar { ch -> ch.uppercase() }
                    }
                    addHomeRow("$heading • $label Movies", matching, null)
                }
            }
        }
        addDynamicMovieShelves("Genre", { it.genre })
        addDynamicMovieShelves("Tag", { it.tags })
        addDynamicMovieShelves("Language", { it.language })
        addDynamicMovieShelves("Industry", { it.industry })
        addDynamicMovieShelves("Country", { it.country })

        addHomeRow("Hindi Series", series.filter { languageIs(it, "hindi") }, "Series")
        addHomeRow("Korean Series", series.filter { languageIs(it, "korean") || countryIs(it, "korea", "south korea") }, "Series")
        addHomeRow("International Series", series.filter { it.country.isNotBlank() && !countryIs(it, "india", "korea", "south korea") }, "Series")
        addHomeRow("Crime & Thriller Series", series.filter { genreOrTag(it, "crime", "thriller", "mystery") }, "Series")
        addHomeRow("Action Series", series.filter { genreOrTag(it, "action") }, "Series")
        addHomeRow("Romance & Drama Series", series.filter { genreOrTag(it, "romance", "drama") }, "Series")
        addHomeRow("Comedy Series", series.filter { genreOrTag(it, "comedy") }, "Series")
        addHomeRow("Adventure Series", series.filter { genreOrTag(it, "adventure") }, "Series")
        addHomeRow("Documentary Series", series.filter { genreOrTag(it, "documentary") }, "Series")
        addHomeRow("Fantasy Series", series.filter { genreOrTag(it, "fantasy") }, "Series")
        addHomeRow("Supernatural Series", series.filter { genreOrTag(it, "supernatural") }, "Series")
        addHomeRow("Historical Series", series.filter { genreOrTag(it, "historical", "history", "period") }, "Series")
        addHomeRow("Sci-Fi Series", series.filter { genreOrTag(it, "sci-fi", "science fiction") }, "Series")
        addHomeRow("Mini-Series", series.filter { genreOrTag(it, "mini-series", "miniseries", "limited series") }, "Series")
        if (host.childCount == 0) host.addView(TextView(this).apply {
            text = "Your movie and series collections will appear here when the online catalog is available."
            textSize = 13f; setTextColor(0xFF9AA8BD.toInt()); setPadding(0, hdp(14), 0, hdp(14))
        })
    }

    private fun loadCachedMediaCatalog() {
        try {
            val raw = mediaCatalogPrefs.getString("cached_catalog", null) ?: return
            val root = JSONObject(raw)
            if (root.optInt("schemaVersion", -1) != 1) return
            val categories = root.optJSONArray("categories") ?: return
            val cachedCategoryIds = mutableSetOf<String>()
            for (index in 0 until categories.length()) {
                val group = categories.optJSONObject(index) ?: return
                val id = group.optString("id").trim().lowercase()
                if (id in listOf("movies", "videos", "series")) {
                    if (group.optJSONArray("items") == null) return
                    cachedCategoryIds.add(id)
                }
            }
            if (!cachedCategoryIds.containsAll(listOf("movies", "videos", "series"))) return
            remoteMediaEntries.clear()
            for (i in 0 until categories.length()) {
                val group = categories.optJSONObject(i) ?: continue
                if (!group.optBoolean("enabled", true)) continue
                val id = group.optString("id").lowercase()
                val category = when (id) {
                    "movies" -> "Movies"
                    "videos" -> "Live TV & Sports"
                    "series" -> "Series"
                    else -> continue
                }
                val items = group.optJSONArray("items") ?: JSONArray()
                for (j in 0 until items.length()) {
                    val item = items.optJSONObject(j) ?: continue
                    if (!item.optBoolean("enabled", true)) continue
                    val stream = item.optString("streamUrl").trim()
                        .ifBlank { item.optString("url").trim() }
                        .ifBlank { item.optString("uri").trim() }
                    val playbackConfigId = item.optString("playbackConfigId").trim()
                    val parsed = Uri.parse(stream)
                    if (item.optString("title").isBlank() || (playbackConfigId.isBlank() && (parsed.scheme !in listOf("http", "https") || parsed.host.isNullOrBlank()))) continue
                    remoteMediaEntries.add(RemoteMediaEntry(
                        item.optString("id", id + "-" + j), item.optString("title"), category, stream,
                        item.optString("posterUrl").ifBlank { item.optString("imageUrl") }.ifBlank { item.optString("thumbnailUrl") }, item.optString("year"), item.optString("rating"), item.optString("description"),
                        item.optString("season").ifBlank { item.optString("seasonNumber") },
                        item.optString("episode").ifBlank { item.optString("episodeNumber") }, item.optString("episodeTitle"),
                        item.optString("genre"), item.optString("director"), item.optString("cast"), item.optString("language"),
                        mediaPlaybackValue(item, stream), item.optBoolean("playlist", false), playbackConfigId,
                        item.optString("seriesName").trim(), item.optString("seasonName").trim(),
                        item.optString("country").trim().ifBlank { item.optString("originCountry").trim() }.ifBlank { item.optString("productionCountry").trim() },
                        item.optString("tags").trim(), item.optString("industry").trim(),
                        item.optBoolean("featured", false), item.optBoolean("trending", false)
                    ))
                }
            }
        } catch (_: Exception) { }
    }

    private fun showMediaCategories() {
        loadCachedMediaCatalog()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(12))
            setBackgroundColor(0xFF0D1424.toInt())
        }
        panel.addView(TextView(this).apply {
            text = "MOVIES & ENTERTAINMENT"
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(4), dp(4), dp(4), dp(14))
        })
        val dialog = Dialog(this)
        val countLabels = linkedMapOf<String, TextView>()
        fun categoryCard(label: String, subtitle: String, category: String, symbol: String) {
            val count = remoteMediaEntries.count { it.category == category }
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(17), dp(14), dp(17))
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                    intArrayOf(0xFF202B49.toInt(), 0xFF141E34.toInt())
                ).apply {
                    cornerRadius = dp(20).toFloat()
                    setStroke(dp(1), 0xFF3A4168.toInt())
                }
                isClickable = true
                isFocusable = true
            }
            card.addView(TextView(this).apply {
                text = symbol; textSize = 27f; setTextColor(0xFFB66BFF.toInt())
                gravity = android.view.Gravity.CENTER; width = dp(48)
            })
            val textColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            textColumn.addView(TextView(this).apply {
                text = label; textSize = 16f; setTextColor(0xFFFFFFFF.toInt())
                setTypeface(null, android.graphics.Typeface.BOLD)
            })
            val countLabel = TextView(this).apply {
                text = "$subtitle  •  $count items"; textSize = 11f; setTextColor(0xFF9EADBF.toInt())
                setPadding(0, dp(3), 0, 0)
            }
            countLabels[category] = countLabel
            textColumn.addView(countLabel)
            card.addView(textColumn, LinearLayout.LayoutParams(0, -2, 1f))
            card.addView(TextView(this).apply { text = "›"; textSize = 28f; setTextColor(0xFF9EADBF.toInt()) })
            card.setOnClickListener {
                // A category may be tapped before the background refresh finishes.
                // Fetch once more and open the grid only after fresh entries are loaded.
                card.isEnabled = false
                refreshRemoteMediaCatalog {
                    dialog.dismiss()
                    showRemoteMediaGrid(category)
                }
            }
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
        }
        categoryCard("Movies", "Films and cinema", "Movies", "▶")
        categoryCard("Series", "Seasons and episodes", "Series", "▤")
        val refreshLabel = TextView(this).apply {
            text = "Refreshing online catalog…"
            textSize = 11f; setTextColor(0xFF9EADBF.toInt()); setPadding(dp(4), dp(6), dp(4), dp(8))
        }
        panel.addView(refreshLabel)
        dialog.setContentView(panel)
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(), -2)

        // Refresh after rendering cached data, then update the visible counts.
        // Previously the network refresh completed silently after the dialog had
        // already captured stale counts, making newly published items appear absent.
        refreshRemoteMediaCatalog {
            if (isFinishing || isDestroyed) return@refreshRemoteMediaCatalog
            countLabels.forEach { (category, labelView) ->
                val count = remoteMediaEntries.count { it.category == category }
                val subtitle = when (category) {
                    "Movies" -> "Films and cinema"
                    "Live TV & Sports" -> "Live channels and sports"
                    else -> "Seasons and episodes"
                }
                labelView.text = "$subtitle  •  $count items"
            }
            refreshLabel.text = "Online catalog refreshed."
        }
    }

    private fun loadRemoteSeriesPoster(image: ImageView, posterUrl: String, targetHeightDp: Int = 150) {
        image.setBackgroundColor(0xFF20283A.toInt())
        image.scaleType = ImageView.ScaleType.CENTER_CROP
        if (!posterUrl.startsWith("https://") && !posterUrl.startsWith("http://")) {
            image.scaleType = ImageView.ScaleType.CENTER_INSIDE
            return
        }
        image.tag = posterUrl
        Thread {
            try {
                val connection = java.net.URL(posterUrl).openConnection().apply {
                    connectTimeout = 7000
                    readTimeout = 9000
                }
                val bytes = connection.getInputStream().use { input ->
                    val output = java.io.ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        if (total > 5 * 1024 * 1024) throw java.io.IOException("Poster exceeds 5 MB limit")
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                }
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@Thread
                var sample = 1
                val targetWidth = dp(190).coerceAtLeast(1)
                val targetHeight = dp(targetHeightDp).coerceAtLeast(1)
                while (bounds.outWidth / sample > targetWidth * 2 ||
                    bounds.outHeight / sample > targetHeight * 2) sample *= 2
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(
                    bytes, 0, bytes.size,
                    android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                ) ?: return@Thread
                runOnUiThread {
                    if (!isFinishing && !isDestroyed && image.tag == posterUrl) image.setImageBitmap(bitmap)
                    else bitmap.recycle()
                }
            } catch (_: Exception) { }
        }.start()
    }

    private fun remoteSeasonLabel(entry: RemoteMediaEntry): String {
        val explicit = entry.seasonName.trim()
        if (explicit.isNotBlank()) return explicit
        val raw = entry.season.trim()
        if (raw.isBlank()) return "Season 1"
        return if (raw.startsWith("season", true)) raw else "Season $raw"
    }

    private fun remoteSeasonNumber(label: String): Int =
        Regex("""\d+""").find(label)?.value?.toIntOrNull() ?: Int.MAX_VALUE

    // Catalog publishers sometimes append the season to seriesName even though
    // seasonName/season are already stored separately. Normalize that suffix so
    // every season remains inside one original Series folder.
    private fun remoteSeriesName(entry: RemoteMediaEntry): String {
        val raw = entry.seriesName.trim().ifBlank { entry.title.trim() }
        val normalized = raw.replace(
            Regex("""\s*[-–—:]?\s*season\s*\d+\s*$""", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        return normalized.ifBlank { raw }
    }

    private fun showRemoteSeriesGrid(entries: List<RemoteMediaEntry>) {
        val seriesGroups = entries.groupBy { entry ->
            remoteSeriesName(entry)
        }.entries.sortedBy { it.key.lowercase() }
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF1A2541.toInt(), 0xFF0B1222.toInt())
            ).apply { cornerRadius = dp(20).toFloat(); setStroke(dp(1), 0x665C68A0) }
        }
        root.addView(TextView(this).apply {
            text = "SERIES"
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(4), dp(4), dp(4), dp(12))
        })
        if (seriesGroups.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "अभी कोई Series उपलब्ध नहीं है। नया कंटेंट कैटलॉग में जोड़ने के बाद यहाँ दिखाई देगा।"
                textSize = 14f
                setTextColor(0xFFB8C4D3.toInt())
                setPadding(dp(8), dp(12), dp(8), dp(18))
            })
        } else {
            val scroll = ScrollView(this)
            val grid = android.widget.GridLayout(this).apply { columnCount = 2; useDefaultMargins = false }
            val cardWidth = ((resources.displayMetrics.widthPixels * 0.92f).toInt() - dp(44)) / 2
            seriesGroups.forEach { (seriesName, seriesEntries) ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(5), dp(5), dp(5), dp(10))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        showRemoteSeriesSeasons(seriesName, seriesEntries)
                    }
                }
                val poster = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, dp(190))
                    setBackgroundColor(0xFF202B45.toInt())
                    contentDescription = "$seriesName poster"
                }
                card.addView(poster)
                val posterUrl = seriesEntries.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl.orEmpty()
                loadRemoteSeriesPoster(poster, posterUrl, 190)
                card.addView(TextView(this).apply {
                    text = seriesName
                    textSize = 14f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(3), dp(7), dp(3), 0)
                })
                val seasonCount = seriesEntries.map { remoteSeasonLabel(it) }.distinct().size
                card.addView(TextView(this).apply {
                    text = "$seasonCount Season(s)  •  ${seriesEntries.size} Episodes"
                    textSize = 10f
                    setTextColor(0xFF9EADBF.toInt())
                    setPadding(dp(3), dp(3), dp(3), 0)
                })
                grid.addView(card, android.widget.GridLayout.LayoutParams().apply {
                    width = cardWidth
                    height = -2
                    setMargins(dp(3), dp(3), dp(3), dp(8))
                })
            }
            scroll.addView(grid)
            root.addView(scroll, LinearLayout.LayoutParams(-1,
                minOf(dp(540), (resources.displayMetrics.heightPixels * 0.64f).toInt())))
        }
        root.addView(Button(this).apply {
            text = "CLOSE"
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(), -2)
    }

    private fun showRemoteSeriesSeasons(seriesName: String, seriesEntries: List<RemoteMediaEntry>) {
        val seasonGroups = seriesEntries.groupBy { remoteSeasonLabel(it) }.entries.sortedWith(
            compareBy<Map.Entry<String, List<RemoteMediaEntry>>> { remoteSeasonNumber(it.key) }
                .thenBy { it.key.lowercase() }
        )
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF1B2945.toInt(), 0xFF0B1222.toInt())
            ).apply { cornerRadius = dp(22).toFloat(); setStroke(dp(1), 0x665C68A0) }
        }
        root.addView(TextView(this).apply {
            text = "MULTIPLAYER  /  SERIES"
            textSize = 10f
            letterSpacing = 0.14f
            setTextColor(0xFFB69BFF.toInt())
            setPadding(dp(3), dp(2), dp(3), dp(5))
        })
        root.addView(TextView(this).apply {
            text = seriesName
            textSize = 20f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(3), dp(3), dp(3), dp(5))
        })
        root.addView(TextView(this).apply {
            text = "SELECT SEASON"
            textSize = 11f
            setTextColor(0xFF9EADBF.toInt())
            setPadding(dp(3), 0, dp(3), dp(12))
        })
        if (seasonGroups.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "इस Series में कोई Season उपलब्ध नहीं है।"
                setTextColor(0xFFB8C4D3.toInt())
                setPadding(dp(8), dp(12), dp(8), dp(18))
            })
        } else {
            val scroll = ScrollView(this)
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            seasonGroups.forEach { (seasonName, seasonEntries) ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(15), dp(12), dp(15))
                    background = android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                        intArrayOf(0xFF202F4D.toInt(), 0xFF151F36.toInt())
                    ).apply { cornerRadius = dp(16).toFloat(); setStroke(dp(1), 0x444D70A8) }
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        showRemoteSeriesEpisodes(seriesName, seasonName, seasonEntries, seriesEntries)
                    }
                }
                card.addView(TextView(this).apply {
                    text = "▤"
                    textSize = 24f
                    setTextColor(0xFFB66BFF.toInt())
                    setPadding(0, 0, dp(12), 0)
                })
                card.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(TextView(this@MainActivity).apply {
                        text = seasonName
                        textSize = 15f
                        setTextColor(0xFFFFFFFF.toInt())
                        setTypeface(null, android.graphics.Typeface.BOLD)
                    })
                    addView(TextView(this@MainActivity).apply {
                        text = "${seasonEntries.size} Episodes"
                        textSize = 11f
                        setTextColor(0xFF9EADBF.toInt())
                        setPadding(0, dp(3), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                card.addView(TextView(this).apply {
                    text = "›"
                    textSize = 27f
                    setTextColor(0xFF9EADBF.toInt())
                })
                list.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                    bottomMargin = dp(8)
                })
            }
            scroll.addView(list)
            root.addView(scroll, LinearLayout.LayoutParams(-1,
                minOf(dp(500), (resources.displayMetrics.heightPixels * 0.58f).toInt())))
        }
        root.addView(Button(this).apply {
            text = "CLOSE"
            setOnClickListener { dialog.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(), -2)
    }

    private fun showRemoteSeriesEpisodes(
        seriesName: String,
        seasonName: String,
        seasonEntries: List<RemoteMediaEntry>,
        allSeriesEntries: List<RemoteMediaEntry>
    ) {
        val episodes = seasonEntries.sortedWith(
            compareBy<RemoteMediaEntry> { it.episode.toIntOrNull() ?: Int.MAX_VALUE }
                .thenBy { it.episodeTitle.ifBlank { it.title }.lowercase() }
        )
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF1B2945.toInt(), 0xFF0B1222.toInt())
            ).apply { cornerRadius = dp(22).toFloat(); setStroke(dp(1), 0x665C68A0) }
        }
        root.addView(TextView(this).apply {
            text = "MULTIPLAYER  /  EPISODES"
            textSize = 10f
            letterSpacing = 0.14f
            setTextColor(0xFFB69BFF.toInt())
            setPadding(dp(3), dp(2), dp(3), dp(5))
        })
        root.addView(TextView(this).apply {
            text = seriesName
            textSize = 19f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(3), dp(3), dp(3), dp(2))
        })
        root.addView(TextView(this).apply {
            text = "$seasonName  •  ${episodes.size} Episodes"
            textSize = 12f
            setTextColor(0xFF9EADBF.toInt())
            setPadding(dp(3), 0, dp(3), dp(12))
        })
        val scroll = ScrollView(this)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        episodes.forEachIndexed { index, entry ->
            val episodeNumber = entry.episode.toIntOrNull() ?: (index + 1)
            val episodeTitle = entry.episodeTitle.ifBlank { entry.title }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(8), dp(8), dp(10), dp(8))
                background = android.graphics.drawable.GradientDrawable(
                    android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(0xFF202F4D.toInt(), 0xFF151F36.toInt())
                ).apply { cornerRadius = dp(15).toFloat(); setStroke(dp(1), 0x444D70A8) }
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog.dismiss()
                    showRemoteMediaDetails(entry)
                }
            }
            val thumbnail = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(104), dp(66))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(0xFF202B45.toInt())
                    cornerRadius = dp(10).toFloat()
                    setStroke(dp(1), 0x665C75A8)
                }
                clipToOutline = true
                contentDescription = "$episodeTitle thumbnail"
            }
            loadRemoteSeriesPoster(thumbnail, entry.posterUrl, 66)
            row.addView(thumbnail)
            row.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(10), 0, dp(6), 0)
                addView(TextView(this@MainActivity).apply {
                    text = "EPISODE $episodeNumber"
                    textSize = 10f
                    setTextColor(0xFFB66BFF.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply {
                    text = episodeTitle
                    textSize = 13f
                    setTextColor(0xFFFFFFFF.toInt())
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(0, dp(3), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = "›"
                textSize = 26f
                setTextColor(0xFF9EADBF.toInt())
            })
            list.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(7)
            })
        }
        scroll.addView(list)
        root.addView(scroll, LinearLayout.LayoutParams(-1,
            minOf(dp(520), (resources.displayMetrics.heightPixels * 0.60f).toInt())))
        root.addView(Button(this).apply {
            text = "BACK TO SEASONS"
            setOnClickListener {
                dialog.dismiss()
                showRemoteSeriesSeasons(seriesName, allSeriesEntries)
            }
        }, LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(), -2)
    }

    private fun showRemoteMediaGrid(category: String) {
        val catalogEntries = remoteMediaEntries.filter { it.category == category }
        val legacySportsEntries = if (category == "Live TV & Sports") {
            libraryEntries.filter { it.category == "Live Sports" && it.logo != "__remote_media_sports__" }
                .mapIndexed { index, item ->
                    RemoteMediaEntry("legacy-sports-$index", item.title, category, item.uri,
                        language = item.language, playbackValue = item.uri, isPlaylist = item.isPlaylist)
                }
        } else emptyList()
        // Catalog IDs are the stable identity. Deduplicating by title/playbackValue
        // incorrectly collapsed episodes from different Series because private
        // playbackConfigId entries have an empty playbackValue (and episode titles repeat).
        val entries = (catalogEntries + legacySportsEntries).distinctBy { it.id }
        renderIndependentCatalogScreen(category, entries)
    }

    private fun installBottomNavigation() {
        bottomNavigation = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER
            setPadding(dp(4), dp(5), dp(4), dp(5))
            setBackgroundColor(0xFF111A2B.toInt())
            elevation = dp(12).toFloat()
        }
        val destinations = listOf(
            Triple("Home", "⌂", "Home"),
            Triple("Movies", "🎬", "Movies"),
            Triple("Series", "▤", "Series"),
            Triple("Live TV", "◉", "Live TV"),
            Triple("IPTV", "▣", "IPTV")
        )
        destinations.forEach { (label, glyph, section) ->
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(2), dp(3), dp(2), dp(3))
                tag = section
                addView(TextView(this@MainActivity).apply {
                    text = glyph
                    textSize = if (section == "Home") 20f else 18f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(0xFFDCE7F7.toInt())
                }, LinearLayout.LayoutParams(-1, dp(25)))
                addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 9f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(0xFFDCE7F7.toInt())
                    maxLines = 1
                }, LinearLayout.LayoutParams(-1, -2))
                setOnClickListener { openBottomSection(section) }
            }
            bottomNavigation.addView(item, LinearLayout.LayoutParams(0, -1, 1f))
        }
        rootFrame.addView(bottomNavigation, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(58), android.view.Gravity.BOTTOM
        ))
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(bottomNavigation) { view, insets ->
            val navBottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
            view.setPadding(dp(4), dp(5), dp(4), navBottom + dp(5))
            view.layoutParams = (view.layoutParams as FrameLayout.LayoutParams).apply {
                height = dp(58) + navBottom
            }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(bottomNavigation)
        updateBottomNavigationSelection()
    }

    private fun updateBottomNavigationSelection() {
        if (!::bottomNavigation.isInitialized) return
        for (i in 0 until bottomNavigation.childCount) {
            val item = bottomNavigation.getChildAt(i) as? LinearLayout ?: continue
            val selected = item.tag == activeBottomSection
            val color = if (selected) 0xFFFFC94A.toInt() else 0xFFDCE7F7.toInt()
            for (j in 0 until item.childCount) (item.getChildAt(j) as? TextView)?.setTextColor(color)
            item.background = if (selected) android.graphics.drawable.GradientDrawable().apply {
                setColor(0x332E4B73); cornerRadius = dp(12).toFloat()
            } else null
        }
    }

    private fun attachPlayerToCatalogScreen(screen: LinearLayout) {
        if (sectionPlayerOriginalParent != null) return
        val parent = playerContainer.parent as? ViewGroup ?: return
        sectionPlayerOriginalParent = parent
        sectionPlayerOriginalIndex = parent.indexOfChild(playerContainer)
        sectionPlayerOriginalParams = playerContainer.layoutParams
        parent.removeView(playerContainer)
        screen.addView(playerContainer, 1, LinearLayout.LayoutParams(-1, dp(220)))
        playerContainer.visibility = View.VISIBLE
    }

    private fun restorePlayerFromCatalogScreen() {
        val parent = sectionPlayerOriginalParent ?: return
        (playerContainer.parent as? ViewGroup)?.removeView(playerContainer)
        val index = sectionPlayerOriginalIndex.coerceIn(0, parent.childCount)
        val params = sectionPlayerOriginalParams ?: ViewGroup.LayoutParams(-1, dp(220))
        parent.addView(playerContainer, index, params)
        sectionPlayerOriginalParent = null
        sectionPlayerOriginalIndex = -1
        sectionPlayerOriginalParams = null
    }

    private fun closeIndependentCatalogScreen() {
        restorePlayerFromCatalogScreen()
        sectionScreenContainer?.let { screen -> (screen.parent as? ViewGroup)?.removeView(screen) }
        sectionScreenContainer = null
        isExternalPlayerOnly = false
        for (index in 0 until rootContent.childCount) rootContent.getChildAt(index).visibility = View.VISIBLE
        playerContainer.visibility = if ((player?.mediaItemCount ?: 0) > 0) View.VISIBLE else View.GONE
        rootScroll.visibility = View.VISIBLE
    }

    private fun openBottomSection(section: String) {
        // Switching sections closes the current playback session, as expected.
        val previousSection = activeBottomSection
        if (previousSection != section && !isInPictureInPictureMode &&
            (player?.mediaItemCount ?: 0) > 0) {
            synchronized(this) { playbackRequestGeneration++ }
            player?.let { exo ->
                exo.playWhenReady = false
                exo.stop()
                exo.clearMediaItems()
                exo.release()
            }
            player = null
            pv.player = null
            playerContainer.visibility = View.GONE
            findViewById<TextView>(R.id.player_section_title)?.visibility = View.GONE
            backgroundAudioOnly = false
            playerControlsLocked = false
            isExternalPlayerOnly = false
        }
        // Every navigation action supersedes callbacks started by the previous section.
        val navigationRequest = ++sectionNavigationGeneration
        activeBottomSection = section
        updateBottomNavigationSelection()
        if (isIptvScreen) closeIptvScreen()
        closeIndependentCatalogScreen()
        if (section == "Home") {
            rootScroll.visibility = View.VISIBLE
            return
        }
        if (section == "IPTV") {
            showIptvCategories()
            bottomNavigation.bringToFront()
            return
        }
        val category = when (section) {
            "Movies" -> "Movies"
            "Series" -> "Series"
            else -> "Live TV & Sports"
        }
        refreshRemoteMediaCatalog {
            // A slower response from an earlier tap must never replace the current section.
            if (navigationRequest != sectionNavigationGeneration || activeBottomSection != section || isIptvScreen) {
                return@refreshRemoteMediaCatalog
            }
            showRemoteMediaGrid(category)
            bottomNavigation.bringToFront()
        }
    }

    private fun renderIndependentCatalogScreen(category: String, entries: List<RemoteMediaEntry>) {
        closeIndependentCatalogScreen()
        rootScroll.visibility = View.GONE
        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xFF070B16.toInt())
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(12), dp(17), dp(10))
            setBackgroundColor(0xFF111A2B.toInt())
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "MULTIPLAYER  /  ${category.uppercase()}"
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(-1)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(TextView(this).apply {
            text = "✕  CLOSE"
            textSize = 11f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(0xFFFFC94A.toInt())
            setPadding(dp(10), dp(8), dp(2), dp(8))
            setOnClickListener { openBottomSection("Home") }
        })
        header.addView(titleRow)
        val search = EditText(this).apply {
            hint = when (category) {
                "Movies" -> "Search movies…"
                "Series" -> "Search series…"
                else -> "Search live channels…"
            }
            isSingleLine = true
            textSize = 14f
            setTextColor(0xFFF4F6F9.toInt())
            setHintTextColor(0xFF9AA7B7.toInt())
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF1B2635.toInt()); cornerRadius = dp(12).toFloat()
                setStroke(dp(1), 0x445C79A8)
            }
        }
        header.addView(search, LinearLayout.LayoutParams(-1, dp(44)).apply { topMargin = dp(10) })
        screen.addView(header)
        val scroll = ScrollView(this).apply { isFillViewport = true }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(80))
        }
        scroll.addView(content)
        screen.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        fun playEntry(entry: RemoteMediaEntry) {
            stopPreviousPlaybackForIncomingLink()
            attachPlayerToCatalogScreen(screen)
            setPlayerOnlyVisible(true)
            if (entry.playbackConfigId.isNotBlank()) fetchAndPlayPrivatePackage(entry.playbackConfigId, entry.title)
            else if (entry.isPlaylist) loadPlaylistUrl(entry.streamUrl)
            else playSavedStream(entry.playbackValue, entry.title, isMovieContent = category == "Movies")
        }
        lateinit var render: (String, String, String) -> Unit
        lateinit var renderEntries: (List<RemoteMediaEntry>, List<RemoteMediaEntry>) -> Unit
        lateinit var addPosterRow: (String, List<RemoteMediaEntry>, () -> Unit) -> Unit

        fun splitMetadata(raw: String): List<String> =
            raw.split(",", ";", "|", "/").map { it.trim() }.filter { it.isNotBlank() }.distinctBy { it.lowercase() }

        fun categoryValues(entry: RemoteMediaEntry): List<Pair<String, String>> {
            val result = mutableListOf<Pair<String, String>>()
            splitMetadata(entry.genre).forEach { result.add("Genre" to it) }
            splitMetadata(entry.language).forEach { result.add("Language" to it) }
            splitMetadata(entry.country).forEach { result.add("Country" to it) }
            splitMetadata(entry.industry).forEach { result.add("Industry" to it) }
            splitMetadata(entry.tags).forEach { tag ->
                val normalized = tag.trim()
                if (normalized.isNotBlank()) result.add("Collection" to normalized)
            }
            return result.distinctBy { it.first.lowercase() + "|" + it.second.lowercase() }
        }

        render = fun(queryText: String, selectedKind: String, selectedValue: String) {
            content.removeAllViews()
            val query = queryText.trim()
            val filtered = entries.filter {
                query.isBlank() || it.title.contains(query, true) || it.seriesName.contains(query, true) ||
                    it.genre.contains(query, true) || it.language.contains(query, true) ||
                    it.country.contains(query, true) || it.tags.contains(query, true) ||
                    it.episodeTitle.contains(query, true)
            }
            if (query.isNotBlank() || selectedKind.isNotBlank()) {
                val selected = if (selectedKind.isBlank()) filtered else filtered.filter { entry ->
                    categoryValues(entry).any { it.first.equals(selectedKind, true) && it.second.equals(selectedValue, true) }
                }
                if (selectedKind.isNotBlank()) {
                    content.addView(TextView(this).apply {
                        text = "‹  ALL CATEGORIES"
                        textSize = 12f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                        setTextColor(0xFFB69BFF.toInt()); setPadding(dp(4), dp(5), dp(4), dp(12))
                        setOnClickListener { render(search.text.toString(), "", "") }
                    })
                }
                renderEntries(selected, selected)
                return
            }

            val browseEntries = if (category == "Series") {
                filtered.groupBy { remoteSeriesName(it) }
                    .toSortedMap(String.CASE_INSENSITIVE_ORDER).values.mapNotNull { group ->
                        group.firstOrNull { it.posterUrl.isNotBlank() } ?: group.firstOrNull()
                    }
            } else filtered.distinctBy { it.id }

            // Show the complete category list immediately. Do not hide entries behind
            // a horizontal preview shelf or a separate MORE action.
            if (category == "Series" || category == "Movies") {
                val total = if (category == "Series") browseEntries.size else entries.distinctBy { it.id }.size
                val detail = if (category == "Series") "  •  ${entries.size} EPISODES" else ""
                content.addView(TextView(this).apply {
                    text = "ALL ${category.uppercase()} ($total)$detail"
                    textSize = 16f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(0xFFB69BFF.toInt())
                    setPadding(dp(3), dp(8), dp(3), dp(12))
                })
                renderEntries(entries, entries)
                return
            }

            val categoryGroups = linkedMapOf<Pair<String, String>, MutableList<RemoteMediaEntry>>()
            browseEntries.forEach { entry ->
                categoryValues(entry).forEach { key ->
                    categoryGroups.getOrPut(key) { mutableListOf() }.add(entry)
                }
            }
            val orderedGroups = categoryGroups.entries
                .filter { it.value.isNotEmpty() }
                .sortedWith(compareBy<Map.Entry<Pair<String, String>, MutableList<RemoteMediaEntry>>>(
                    { when (it.key.first) { "Genre" -> 0; "Language" -> 1; "Country" -> 2; else -> 3 } },
                    { it.key.second.lowercase() }
                ))

            val featured = browseEntries.sortedByDescending { it.year.toIntOrNull() ?: 0 }.take(12)
            if (featured.isNotEmpty()) addPosterRow(
                if (category == "Movies") "Latest Movies" else "Latest Series",
                featured
            ) {
                val fullSelection = if (category == "Series") {
                    entries.filter { full -> featured.any { remoteSeriesName(full).equals(remoteSeriesName(it), true) } }
                } else browseEntries
                renderEntries(fullSelection, entries)
            }

            // Keep the compact Latest shelf, but always expose the complete catalog.
            // Missing genre/language/country metadata must never make valid items undiscoverable.
            if (browseEntries.isNotEmpty()) addPosterRow(
                if (category == "Movies") "All Movies (${browseEntries.size})" else "All Series (${browseEntries.size})",
                browseEntries.take(30)
            ) {
                renderEntries(entries, entries)
            }

            val curated = if (category == "Movies") listOf(
                "Bollywood" to listOf("industry:bollywood", "language:hindi"),
                "Hollywood" to listOf("industry:hollywood", "tag:hollywood"),
                "South Indian" to listOf("industry:south indian", "language:tamil", "language:telugu", "language:malayalam", "language:kannada"),
                "Horror Movies" to listOf("genre:horror"),
                "Action Movies" to listOf("genre:action"),
                "Thriller & Mystery" to listOf("genre:thriller", "genre:mystery", "genre:crime"),
                "Romance" to listOf("genre:romance", "genre:romantic"),
                "Comedy" to listOf("genre:comedy"),
                "Sci-Fi & Fantasy" to listOf("genre:sci-fi", "genre:science fiction", "genre:fantasy"),
                "Animation" to listOf("genre:animation"),
                "Family Movies" to listOf("genre:family")
            ) else listOf(
                "Popular Series" to listOf("tag:popular", "tag:trending", "tag:featured"),
                "Hindi Series" to listOf("language:hindi"),
                "Korean Series" to listOf("language:korean", "country:korea"),
                "International Series" to listOf("tag:international"),
                "Crime & Thriller" to listOf("genre:crime", "genre:thriller", "genre:mystery"),
                "Action" to listOf("genre:action"),
                "Romance & Drama" to listOf("genre:romance", "genre:drama"),
                "Comedy" to listOf("genre:comedy")
            )
            curated.forEach { (heading, rules) ->
                val matches = browseEntries.filter { entry -> rules.any { rule ->
                    val parts = rule.split(":", limit = 2)
                    val values = when (parts[0]) {
                        "industry" -> entry.industry
                        "language" -> entry.language
                        "country" -> entry.country
                        "genre" -> entry.genre
                        else -> entry.tags
                    }
                    splitMetadata(values).any { it.contains(parts[1], true) }
                } }
                if (matches.isNotEmpty()) addPosterRow(heading, matches.take(30)) {
                    val fullSelection = if (category == "Series") {
                        entries.filter { full -> matches.any { remoteSeriesName(full).equals(remoteSeriesName(it), true) } }
                    } else matches
                    renderEntries(fullSelection, entries)
                }
            }

            orderedGroups.forEach { group ->
                val kind = group.key.first
                val value = group.key.second
                val heading = when (kind) {
                    "Genre" -> value
                    "Language" -> "$value Language"
                    "Country" -> "$value"
                    else -> value
                }
                addPosterRow(heading, group.value.distinctBy { if (category == "Series") remoteSeriesName(it) else it.id }.take(30)) {
                    val fullSelection = if (category == "Series") {
                        entries.filter { full -> group.value.any { remoteSeriesName(full).equals(remoteSeriesName(it), true) } }
                    } else group.value
                    renderEntries(fullSelection, entries)
                }
            }
            if (orderedGroups.isEmpty() && featured.isEmpty()) content.addView(TextView(this).apply {
                text = "अभी कैटेगरी बनाने के लिए Genre, Language या Country metadata उपलब्ध नहीं है।"
                textSize = 14f; setTextColor(0xFFB8C4D3.toInt()); setPadding(dp(12), dp(22), dp(12), dp(22))
            })
        }

        renderEntries = fun(selected: List<RemoteMediaEntry>, allEntries: List<RemoteMediaEntry>) {
            if (category == "Series") {
                val groups = selected.groupBy { remoteSeriesName(it) }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
                groups.forEach { (seriesName, episodes) ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                        setPadding(dp(9), dp(9), dp(9), dp(9))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF18243A.toInt()); cornerRadius = dp(14).toFloat(); setStroke(dp(1), 0x443C5278)
                        }
                    }
                    val poster = ImageView(this).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(76), dp(100)); scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(0xFF263653.toInt())
                    }
                    loadRemoteSeriesPoster(poster, episodes.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl.orEmpty(), 100)
                    card.addView(poster)
                    card.addView(LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(12), 0, 0, 0)
                        addView(TextView(this@MainActivity).apply {
                            text = seriesName; textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(-1)
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = "${episodes.map { remoteSeasonLabel(it) }.distinct().size} Seasons  •  ${episodes.size} Episodes"
                            textSize = 11f; setTextColor(0xFF9EADBF.toInt()); setPadding(0, dp(5), 0, 0)
                        })
                        addView(TextView(this@MainActivity).apply {
                            text = "VIEW EPISODES  ›"; textSize = 10f; setTextColor(0xFFFFC94A.toInt()); setPadding(0, dp(9), 0, 0)
                        })
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                    card.setOnClickListener {
                        content.removeAllViews()
                        content.addView(TextView(this).apply {
                            text = "‹  ALL SERIES"; textSize = 12f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                            setTextColor(0xFFFFC94A.toInt()); setPadding(dp(4), dp(5), dp(4), dp(14))
                            setOnClickListener { render(search.text.toString(), "", "") }
                        })
                        episodes.groupBy { remoteSeasonLabel(it) }.toSortedMap().forEach { (season, seasonEpisodes) ->
                            content.addView(TextView(this).apply {
                                text = season; textSize = 15f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                                setTextColor(0xFFB69BFF.toInt()); setPadding(dp(4), dp(10), dp(4), dp(7))
                            })
                            seasonEpisodes.sortedBy { it.episode.toIntOrNull() ?: Int.MAX_VALUE }.forEach { episode ->
                                content.addView(TextView(this).apply {
                                    text = "▶  ${episode.episodeTitle.ifBlank { episode.title }}"
                                    textSize = 13f; setTextColor(-1); setPadding(dp(12), dp(12), dp(8), dp(12))
                                    background = android.graphics.drawable.GradientDrawable().apply {
                                        setColor(0xFF172238.toInt()); cornerRadius = dp(10).toFloat()
                                    }
                                    setOnClickListener { playEntry(episode) }
                                }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
                            }
                        }
                    }
                    content.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(9) })
                }
            } else if (category == "Live TV & Sports") {
                selected.forEach { entry ->
                    content.addView(TextView(this).apply {
                        text = "▶  ${entry.title}"; textSize = 14f; setTextColor(-1)
                        setPadding(dp(14), dp(14), dp(12), dp(14))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF18243A.toInt()); cornerRadius = dp(12).toFloat()
                        }
                        setOnClickListener { playEntry(entry) }
                    }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) })
                }
            } else {
                val grid = android.widget.GridLayout(this).apply { columnCount = 2; useDefaultMargins = false }
                val cardWidth = (resources.displayMetrics.widthPixels - dp(38)) / 2
                selected.forEach { entry ->
                    val card = LinearLayout(this).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(dp(5), dp(5), dp(5), dp(8))
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF18243A.toInt()); cornerRadius = dp(13).toFloat(); setStroke(dp(1), 0x443C5278)
                        }
                        setOnClickListener { playEntry(entry) }
                    }
                    val poster = ImageView(this).apply {
                        layoutParams = LinearLayout.LayoutParams(-1, dp(190)); scaleType = ImageView.ScaleType.CENTER_CROP
                        setBackgroundColor(0xFF263653.toInt())
                    }
                    loadRemoteSeriesPoster(poster, entry.posterUrl, 190)
                    card.addView(poster)
                    card.addView(TextView(this).apply {
                        text = entry.title; textSize = 12f; maxLines = 2; setTextColor(-1); setPadding(dp(4), dp(7), dp(4), 0)
                    })
                    grid.addView(card, android.widget.GridLayout.LayoutParams().apply {
                        width = cardWidth; height = -2; setMargins(dp(3), dp(3), dp(3), dp(8))
                    })
                }
                content.addView(grid)
            }
            if (selected.isEmpty()) content.addView(TextView(this).apply {
                text = "इस कैटेगरी में अभी कोई कंटेंट उपलब्ध नहीं है।"
                textSize = 14f; setTextColor(0xFFB8C4D3.toInt()); setPadding(dp(12), dp(22), dp(12), dp(22))
            })
        }

        addPosterRow = fun(title: String, rowEntries: List<RemoteMediaEntry>, onMore: () -> Unit) {
            if (rowEntries.isEmpty()) return
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(2), dp(12), dp(2), dp(7))
            }
            titleRow.addView(TextView(this).apply {
                text = title; textSize = 17f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFFB69BFF.toInt())
            }, LinearLayout.LayoutParams(0, -2, 1f))
            titleRow.addView(TextView(this).apply {
                text = "MORE  ›"; textSize = 11f; typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(0xFFFFFFFF.toInt()); setPadding(dp(8), dp(8), dp(2), dp(8))
                setOnClickListener { onMore() }
            })
            content.addView(titleRow)
            val horizontal = HorizontalScrollView(this).apply {
                isHorizontalScrollBarEnabled = false; clipToPadding = false
            }
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            rowEntries.forEach { entry ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(4), dp(4), dp(8), dp(5))
                    isClickable = true; isFocusable = true
                    setOnClickListener {
                        if (category == "Series") {
                            val matching = entries.filter { remoteSeriesName(it).equals(remoteSeriesName(entry), true) }
                            renderEntries(matching, entries)
                        } else showRemoteMediaDetails(entry)
                    }
                }
                val poster = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(116), dp(164)); scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(0xFF20283A.toInt()); contentDescription = entry.title
                }
                loadRemoteSeriesPoster(poster, entry.posterUrl, 164)
                card.addView(poster)
                card.addView(TextView(this).apply {
                    text = if (category == "Series") remoteSeriesName(entry) else entry.title; textSize = 12f; maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END; setTextColor(0xFFF3F5FA.toInt())
                    setPadding(dp(2), dp(5), dp(2), 0)
                }, LinearLayout.LayoutParams(dp(116), -2))
                row.addView(card)
            }
            horizontal.addView(row)
            content.addView(horizontal)
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { render(s?.toString().orEmpty(), "", "") }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        render("", "", "")
        sectionScreenContainer = screen
        rootFrame.addView(screen, FrameLayout.LayoutParams(-1, -1))
        bottomNavigation.bringToFront()
    }


    private fun showRemoteMediaDetails(entry: RemoteMediaEntry) {
        val detailDialog = Dialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF18243D.toInt(), 0xFF0A1121.toInt())
            ).apply { cornerRadius = dp(22).toFloat(); setStroke(dp(1), 0x665C68A0) }
        }
        content.addView(TextView(this).apply {
            text = entry.title
            textSize = 21f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(2), dp(2), dp(2), dp(12))
        })
        val poster = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(-1, dp(250))
            scaleType = ImageView.ScaleType.FIT_CENTER
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF202E49.toInt()); cornerRadius = dp(16).toFloat()
                setStroke(dp(1), 0x665B6C9B)
            }
            setImageResource(R.drawable.nova_logo)
            contentDescription = entry.title + " poster"
        }
        content.addView(poster)
        if (entry.posterUrl.startsWith("https://") || entry.posterUrl.startsWith("http://")) {
            Thread {
                try {
                    val connection = java.net.URL(entry.posterUrl).openConnection()
                    connection.connectTimeout = 8000
                    connection.readTimeout = 10000
                    val bytes = connection.getInputStream().use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > 5 * 1024 * 1024) throw java.io.IOException("Image too large")
                            output.write(buffer, 0, n)
                        }
                        output.toByteArray()
                    }
                    val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    var sample = 1
                    while (bounds.outWidth / sample > dp(700) || bounds.outHeight / sample > dp(900)) sample *= 2
                    val options = android.graphics.BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                    }
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
                    if (bitmap != null) runOnUiThread {
                        if (!isFinishing && !isDestroyed) poster.setImageBitmap(bitmap) else bitmap.recycle()
                    }
                } catch (_: Exception) { }
            }.start()
        }
        val meta = listOf(entry.year, entry.genre, entry.language,
            if (entry.rating.isNotBlank()) "★ " + entry.rating else "").filter { it.isNotBlank() }
        if (meta.isNotEmpty()) content.addView(TextView(this).apply {
            text = meta.joinToString("  •  ")
            textSize = 12f
            setTextColor(0xFFB8C4D3.toInt())
            setPadding(dp(2), dp(10), dp(2), dp(6))
        })
        if (entry.director.isNotBlank()) content.addView(TextView(this).apply {
            text = "Director: " + entry.director
            textSize = 13f; setTextColor(0xFFE0E7F0.toInt()); setPadding(dp(2), dp(3), dp(2), dp(3))
        })
        if (entry.cast.isNotBlank()) content.addView(TextView(this).apply {
            text = "Cast: " + entry.cast
            textSize = 13f; setTextColor(0xFFE0E7F0.toInt()); setPadding(dp(2), dp(3), dp(2), dp(3))
        })
        if (entry.description.isNotBlank()) content.addView(TextView(this).apply {
            text = entry.description
            textSize = 14f; setTextColor(0xFFB8C4D3.toInt()); setPadding(dp(2), dp(8), dp(2), dp(10))
        })
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(Button(this).apply {
            text = "PLAY"
            setOnClickListener {
                detailDialog.dismiss()
                stopPreviousPlaybackForIncomingLink()
                sectionScreenContainer?.let { screen ->
                    attachPlayerToCatalogScreen(screen)
                } ?: run {
                    rootScroll.visibility = View.VISIBLE
                    playerContainer.visibility = View.VISIBLE
                    rootScroll.post { rootScroll.smoothScrollTo(0, playerContainer.top) }
                }
                setPlayerOnlyVisible(true)
                if (entry.playbackConfigId.isNotBlank()) fetchAndPlayPrivatePackage(entry.playbackConfigId, entry.title)
                else if (entry.isPlaylist) loadPlaylistUrl(entry.streamUrl)
                else playSavedStream(entry.playbackValue, entry.title, isMovieContent = entry.category.equals("Movies", true))
            }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        buttons.addView(Button(this).apply {
            text = "CLOSE"
            setOnClickListener { detailDialog.dismiss() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        content.addView(buttons)
        val scroll = ScrollView(this).apply { addView(content) }
        detailDialog.setContentView(scroll)
        detailDialog.show()
        detailDialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        detailDialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92f).toInt(),
            (resources.displayMetrics.heightPixels * 0.82f).toInt())
    }

    private var homeSearchPanel: LinearLayout? = null
    private var homeSearchOriginalVisibility: Map<View, Int> = emptyMap()

    private fun showContentSearchDialog() {
        homeSearchPanel?.let { closeHomeInlineSearch(); return }
        if (activeBottomSection != "Home" || rootContent.childCount == 0) return

        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(14))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF101A2C.toInt()); cornerRadius = dp(18).toFloat()
                setStroke(dp(1), 0x665C68A0)
            }
        }
        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
        }
        titleRow.addView(TextView(this).apply {
            text = "SEARCH EVERYTHING"; textSize = 12f; letterSpacing = 0.10f
            setTextColor(0xFFB69BFF.toInt()); typeface = android.graphics.Typeface.DEFAULT_BOLD
        }, LinearLayout.LayoutParams(0, -2, 1f))
        titleRow.addView(TextView(this).apply {
            text = "✕  CLOSE"; textSize = 11f; setTextColor(0xFFFFC94A.toInt())
            setPadding(dp(8), dp(6), dp(2), dp(6))
            setOnClickListener { closeHomeInlineSearch() }
        })
        panel.addView(titleRow)
        val input = EditText(this).apply {
            hint = "Search movies, series, TV shows…"; setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setTextColor(-1); setHintTextColor(0xFF8D9AB8.toInt()); textSize = 15f
            setPadding(dp(13), dp(11), dp(13), dp(11))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xFF1B2942.toInt()); cornerRadius = dp(13).toFloat()
                setStroke(dp(1), 0x886A79B8.toInt())
            }
        }
        panel.addView(input, LinearLayout.LayoutParams(-1, dp(48)).apply { topMargin = dp(10) })
        val summary = TextView(this).apply {
            text = "Movies  •  Series  •  TV & Sports"; textSize = 11f
            setTextColor(0xFF9EADBF.toInt()); setPadding(dp(3), dp(8), dp(3), dp(7))
        }
        panel.addView(summary)
        val results = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        panel.addView(results)

        homeSearchOriginalVisibility = (0 until rootContent.childCount).map { rootContent.getChildAt(it) }
            .filterIndexed { index, view ->
                index > 0 && view.id != R.id.player_container && view.id != R.id.player_section_title
            }.associateWith { it.visibility }
        homeSearchOriginalVisibility.forEach { (view, _) -> view.visibility = View.GONE }
        rootContent.addView(panel, 1)
        homeSearchPanel = panel
        rootScroll.post { rootScroll.smoothScrollTo(0, 0) }

        fun renderSearch(rawQuery: String) {
            results.removeAllViews()
            val query = rawQuery.trim()
            if (query.isBlank()) {
                summary.text = "Movies  •  Series  •  TV & Sports"
                results.addView(TextView(this).apply {
                    text = "अपनी पसंद की Movie, Series या TV channel खोजें।"
                    textSize = 13f; setTextColor(0xFFB8C4D3.toInt())
                    setPadding(dp(4), dp(10), dp(4), dp(12))
                })
                return
            }
            fun matches(entry: RemoteMediaEntry): Boolean {
                val fields = listOf(entry.title, entry.category, entry.seriesName, entry.episodeTitle, entry.season,
                    entry.genre, entry.tags, entry.language, entry.country, entry.industry,
                    entry.description, entry.director, entry.cast)
                return fields.any { it.contains(query, true) }
            }
            val remote = remoteMediaEntries.filter(::matches).distinctBy { it.id }
            val movies = remote.filter { it.category.equals("Movies", true) }
            val seriesEpisodes = remote.filter { it.category.equals("Series", true) }
            val series = seriesEpisodes.groupBy { remoteSeriesName(it) }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            val tv = remote.filter { it.category.equals("Live TV & Sports", true) }
            val local = libraryEntries.filter { e ->
                !e.category.equals("IPTV", true) && !e.category.startsWith("IPTV:", true) &&
                    listOf(e.title, e.seriesName, e.seasonName, e.category).any { it.contains(query, true) }
            }
            val total = movies.size + series.size + tv.size + local.size
            summary.text = total.toString() + " RESULTS  •  Movies: " + movies.size +
                "  •  Series: " + series.size + "  •  TV: " + tv.size

            fun section(name: String, count: Int) {
                if (count == 0) return
                results.addView(TextView(this).apply {
                    text = name + "  (" + count + ")"; textSize = 13f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                    setTextColor(0xFFFFD36A.toInt()); setPadding(dp(3), dp(12), dp(3), dp(7))
                })
            }
            fun result(title: String, kind: String, detail: String, posterUrl: String, click: () -> Unit) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(8), dp(8), dp(10), dp(8))
                    background = android.graphics.drawable.GradientDrawable().apply {
                        setColor(0xFF1A263B.toInt()); cornerRadius = dp(12).toFloat()
                    }
                    isClickable = true; isFocusable = true; setOnClickListener { click() }
                }
                if (posterUrl.isNotBlank()) {
                    val poster = ImageView(this).apply {
                        layoutParams = LinearLayout.LayoutParams(dp(54), dp(72))
                        scaleType = ImageView.ScaleType.CENTER_CROP; clipToOutline = true
                        background = android.graphics.drawable.GradientDrawable().apply {
                            setColor(0xFF26344D.toInt()); cornerRadius = dp(7).toFloat()
                        }
                        contentDescription = title + " poster"
                    }
                    loadRemoteSeriesPoster(poster, posterUrl, 72)
                    row.addView(poster)
                }
                val textBox = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(10), 0, dp(4), 0)
                }
                textBox.addView(TextView(this).apply {
                    text = title; textSize = 14f; maxLines = 2; setTextColor(-1)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                textBox.addView(TextView(this).apply {
                    text = kind.uppercase(); textSize = 9f; letterSpacing = 0.08f
                    setTextColor(0xFFC18BFF.toInt()); setPadding(0, dp(3), 0, dp(2))
                })
                if (detail.isNotBlank()) textBox.addView(TextView(this).apply {
                    text = detail; textSize = 10f; maxLines = 2; setTextColor(0xFF9EADBF.toInt())
                })
                row.addView(textBox, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(TextView(this).apply { text = "›"; textSize = 24f; setTextColor(0xFF9EADBF.toInt()) })
                results.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
            }

            section("MOVIES", movies.size)
            movies.forEach { e ->
                result(e.title, "Movie", listOf(e.year, e.genre, e.language).filter { it.isNotBlank() }.joinToString("  •  "), e.posterUrl) {
                    showRemoteMediaDetails(e)
                }
            }
            section("SERIES", series.size)
            series.forEach { (name, episodes) ->
                val poster = episodes.firstOrNull { it.posterUrl.isNotBlank() } ?: episodes.first()
                val seasons = episodes.map { remoteSeasonLabel(it) }.distinct().size
                result(name, "Series", seasons.toString() + " Seasons  •  " + episodes.size + " Episodes", poster.posterUrl) {
                    val all = remoteMediaEntries.filter {
                        it.category.equals("Series", true) && remoteSeriesName(it).equals(name, true)
                    }
                    showRemoteSeriesSeasons(name, all)
                }
            }
            section("TV & SPORTS", tv.size)
            tv.forEach { e ->
                result(e.title, "TV / Sports", listOf(e.language, e.country, e.genre).filter { it.isNotBlank() }.joinToString("  •  "), e.posterUrl) {
                    stopPreviousPlaybackForIncomingLink(); setPlayerOnlyVisible(true)
                    if (e.playbackConfigId.isNotBlank()) fetchAndPlayPrivatePackage(e.playbackConfigId, e.title)
                    else if (e.isPlaylist) loadPlaylistUrl(e.streamUrl)
                    else playSavedStream(e.playbackValue, e.title)
                }
            }
            if (local.isNotEmpty()) {
                section("MY LIBRARY", local.size)
                local.forEach { e ->
                    result(e.title, e.category, e.seriesName.ifBlank { e.seasonName }, "") {
                        stopPreviousPlaybackForIncomingLink(); setPlayerOnlyVisible(true)
                        if (e.isPlaylist && !e.uri.startsWith("NOVA_PLAYBACK_V1:")) loadPlaylistUrl(e.uri)
                        else playSavedStream(e.uri, e.title, isMovieContent = e.category.contains("movie", true))
                    }
                }
            }
            if (total == 0) results.addView(TextView(this).apply {
                text = "“" + query + "” के लिए कोई matching Movie, Series या TV content नहीं मिला।"
                textSize = 13f; setTextColor(0xFFB8C4D3.toInt())
                setPadding(dp(4), dp(14), dp(4), dp(18))
            })
        }

        input.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { renderSearch(s?.toString().orEmpty()) }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
                imm.hideSoftInputFromWindow(input.windowToken, 0); true
            } else false
        }
        renderSearch("")
        refreshRemoteMediaCatalog {
            if (homeSearchPanel === panel && input.text.isNotBlank()) renderSearch(input.text.toString())
        }
        input.requestFocus()
        input.post {
            val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(input, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun closeHomeInlineSearch() {
        val panel = homeSearchPanel ?: return
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        currentFocus?.let { imm.hideSoftInputFromWindow(it.windowToken, 0); it.clearFocus() }
        (panel.parent as? android.view.ViewGroup)?.removeView(panel)
        homeSearchOriginalVisibility.forEach { (view, visibility) ->
            if (view.parent != null) view.visibility = visibility
        }
        homeSearchOriginalVisibility = emptyMap()
        homeSearchPanel = null
    }

    private fun showLibrary(category: String?) {
        val entries = libraryEntries.filter { category == null || it.category == category || (category == "IPTV" && it.category.startsWith("IPTV: ")) }
        val heading = category ?: "My Entertainment Library"
        if (entries.isEmpty()) {
            AlertDialog.Builder(this).setTitle(heading)
                .setMessage("इस section में अभी कोई content सेव नहीं है। ADD LINK या IMPORT से content जोड़ें।")
                .setPositiveButton("OK", null).show()
            return
        }
        if (category == "Series") {
            val seriesGroups = entries.groupBy { it.seriesName.ifBlank { it.title } }
            val seriesNames = seriesGroups.keys.sorted().toTypedArray()
            AlertDialog.Builder(this).setTitle("Series").setItems(seriesNames) { _, seriesIndex ->
                val seasons = seriesGroups[seriesNames[seriesIndex]].orEmpty().groupBy { it.seasonName.ifBlank { "Season 1" } }
                val seasonNames = seasons.keys.sorted().toTypedArray()
                AlertDialog.Builder(this).setTitle(seriesNames[seriesIndex]).setItems(seasonNames) { _, seasonIndex ->
                    val episodes = seasons[seasonNames[seasonIndex]].orEmpty().sortedWith(compareBy<LibraryEntry> { if (it.episodeNumber > 0) it.episodeNumber else Int.MAX_VALUE }.thenBy { it.title })
                    val episodeLabels = episodes.map { if (it.episodeNumber > 0) "Episode ${it.episodeNumber} • ${it.title}" else it.title }.toTypedArray()
                    AlertDialog.Builder(this).setTitle(seasonNames[seasonIndex]).setItems(episodeLabels) { _, episodeIndex ->
                        val episode = episodes[episodeIndex]
                        playSavedStream(episode.uri, episode.title)
                    }.setNegativeButton("CLOSE", null).show()
                }.setNegativeButton("CLOSE", null).show()
            }.setNegativeButton("CLOSE", null).show()
            return
        }
        val labels = entries.map { entry ->
            val icon = when (entry.category) {
                "Live Sports" -> "LIVE"
                "Music" -> "AUDIO"
                "IPTV" -> "IPTV"
                else -> "VIDEO"
            }
            "$icon  •  ${entry.title}"
        }.toTypedArray()
        AlertDialog.Builder(this).setTitle(heading).setItems(labels) { _, index ->
            val entry = entries[index]
            // Older v1.10.81 entries may already have isPlaylist=true because
            // their package wraps an .m3u8 URL. Recognize the package prefix first
            // so existing saved items work without asking the user to re-add them.
            if (entry.isPlaylist && !entry.uri.startsWith("NOVA_PLAYBACK_V1:")) {
                val uri = Uri.parse(entry.uri)
                if (uri.scheme == "content") loadPlaylistFile(uri) else loadPlaylistUrl(entry.uri)
            } else {
                playSavedStream(entry.uri, entry.title)
            }
        }.setNeutralButton("MANAGE") { _, _ -> showManageLibrary(category) }
            .setNegativeButton("CLOSE", null).show()
    }

    private fun showManageLibrary(category: String?) {
        val entries = libraryEntries.filter { category == null || it.category == category || (category == "IPTV" && it.category.startsWith("IPTV: ")) }
        if (entries.isEmpty()) return
        val labels = entries.map { it.title }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Remove saved item").setItems(labels) { _, index ->
            val entry = entries[index]
            libraryEntries.remove(entry)
            saveLocalLibrary()
            status.text = "${entry.title} हटाया गया।"
        }.setNegativeButton("CANCEL", null).show()
    }


    private fun showExtraPlayerTools() {
        val labels = arrayOf(
            "Playback speed", "Video quality (HD)", "Audio track", "Subtitles",
            "Screen ratio · Fit / Fill / Zoom", "Volume", "Background audio · Hide video",
            "Rotate screen", "Take screenshot", "Copy Link", "Save to My Library",
            "Picture-in-Picture", "Decoder information"
        )
        AlertDialog.Builder(this).setTitle("Player settings & tools").setItems(labels) { _, which ->
            when (which) {
                0 -> showSpeedGrid()
                1 -> showVideoQualityOnly()
                2 -> showTrackOptions(C.TRACK_TYPE_AUDIO)
                3 -> showTrackOptions(C.TRACK_TYPE_TEXT)
                4 -> showFitOptions()
                5 -> showVolumeOptions()
                6 -> toggleBackgroundAudio()
                7 -> togglePlayerOrientation()
                8 -> capturePlayerFrame()
                9 -> copyCurrentPlaybackLink()
                10 -> savePlayingLink()
                11 -> enterMiniPlayer()
                12 -> showPlayerSettings()
            }
        }.show()
    }

    private fun toggleBackgroundAudio() {
        val surface = pv.videoSurfaceView
        if (surface == null) {
            Toast.makeText(this, "इस वीडियो में background audio mode उपलब्ध नहीं है।", Toast.LENGTH_SHORT).show()
            return
        }
        backgroundAudioOnly = !backgroundAudioOnly
        if (backgroundAudioOnly) {
            preAudioOnlySurfaceVisibility = surface.visibility
            surface.visibility = View.GONE
            Toast.makeText(this, "Video hidden — audio playback जारी है", Toast.LENGTH_SHORT).show()
        } else {
            surface.visibility = preAudioOnlySurfaceVisibility
            Toast.makeText(this, "Video वापस दिखाया जा रहा है", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlayerOrientation() {
        requestedOrientation = if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        }
    }

    private fun togglePlayerControlsLock() {
        playerControlsLocked = !playerControlsLocked
        val ids = intArrayOf(
            R.id.nova_fullscreen, R.id.nova_audio, R.id.nova_subtitles, R.id.nova_quality,
            R.id.nova_quick_settings, R.id.nova_previous, R.id.nova_bottom_play_pause,
            R.id.nova_next, R.id.nova_fit, R.id.nova_pip
        )
        ids.forEach { id -> pv.findViewById<View>(id)?.isEnabled = !playerControlsLocked }
        pv.findViewById<ImageButton>(R.id.nova_lock)?.alpha = 1f
        Toast.makeText(this, if (playerControlsLocked) "Player controls locked" else "Player controls unlocked", Toast.LENGTH_SHORT).show()
    }

    @android.annotation.SuppressLint("NewApi")
    private fun capturePlayerFrame() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Toast.makeText(this, "इस Android version पर video screenshot उपलब्ध नहीं है (Android 8.0+ आवश्यक)।", Toast.LENGTH_SHORT).show()
            return
        }
        val width = playerContainer.width
        val height = playerContainer.height
        if (width <= 0 || height <= 0) {
            Toast.makeText(this, "वीडियो फ्रेम अभी उपलब्ध नहीं है।", Toast.LENGTH_SHORT).show()
            return
        }
        val bitmap = android.graphics.Bitmap.createBitmap(width, height, android.graphics.Bitmap.Config.ARGB_8888)
        val location = IntArray(2)
        playerContainer.getLocationInWindow(location)
        val rect = Rect(location[0], location[1], location[0] + width, location[1] + height)
        android.view.PixelCopy.request(window, rect, bitmap, { result ->
            if (result != android.view.PixelCopy.SUCCESS) {
                bitmap.recycle()
                Toast.makeText(this, "Screenshot नहीं लिया जा सका।", Toast.LENGTH_SHORT).show()
                return@request
            }
            try {
                val values = android.content.ContentValues().apply {
                    put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "UniversalPlayer_${System.currentTimeMillis()}.png")
                    put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
                    if (Build.VERSION.SDK_INT >= 29) put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, "Pictures/UniversalPlayer")
                }
                val uri = contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("Gallery location unavailable")
                contentResolver.openOutputStream(uri)?.use { output ->
                    if (!bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)) throw IllegalStateException("Image encoding failed")
                } ?: throw IllegalStateException("Image file unavailable")
                Toast.makeText(this, "Screenshot Gallery में सेव हो गया।", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Screenshot error: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                bitmap.recycle()
            }
        }, android.os.Handler(android.os.Looper.getMainLooper()))
    }

    private fun showVolumeOptions() {
        val exo = player ?: return
        val slider = SeekBar(this).apply {
            max = 100
            progress = (exo.volume * 100).toInt().coerceIn(0, 100)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 12, 28, 0)
            addView(slider)
        }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) exo.volume = progress / 100f
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        AlertDialog.Builder(this).setTitle("Volume").setView(box).setPositiveButton("Done", null).show()
    }

    private fun pictureInPictureAspectRatio(): Rational {
        val videoSize = player?.videoSize ?: return Rational(16, 9)
        val rawWidth = videoSize.width
        val rawHeight = videoSize.height
        if (rawWidth <= 0 || rawHeight <= 0) return Rational(16, 9)
        val displayRatio = (rawWidth * videoSize.pixelWidthHeightRatio / rawHeight)
            .toDouble()
            .coerceIn(1.0 / 2.39, 2.39)
        val denominator = 1000
        val numerator = (displayRatio * denominator).toInt().coerceIn(1, 2390)
        return Rational(numerator, denominator)
    }

    private fun updatePictureInPictureParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !::pv.isInitialized) return
        val exo = player
        val canEnter = exo != null && exo.playWhenReady &&
            (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(pictureInPictureAspectRatio())
            .setActions(buildPipActions())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setSeamlessResizeEnabled(true)
            // Android 12+ needs this set BEFORE the user leaves the activity.
            builder.setAutoEnterEnabled(canEnter)
        }
        if (canEnter) {
            val sourceRect = Rect()
            if (pv.getGlobalVisibleRect(sourceRect) && !sourceRect.isEmpty) {
                builder.setSourceRectHint(sourceRect)
            }
        }
        setPictureInPictureParams(builder.build())
    }

    private fun enterMiniPlayer() {
        val exo = player
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && exo != null && exo.playWhenReady &&
            (exo.playbackState == Player.STATE_READY || exo.playbackState == Player.STATE_BUFFERING)) {
            updatePictureInPictureParams()
            pipRequestInProgress = true
            val entered = enterPictureInPictureMode(
                PictureInPictureParams.Builder()
                    .setAspectRatio(pictureInPictureAspectRatio())
                    .setActions(buildPipActions())
                    .build()
            )
            if (!entered) {
                pipRequestInProgress = false
                status.text = "इस डिवाइस पर अभी Picture-in-Picture शुरू नहीं हो पाया।"
            }
        } else {
            status.text = "पहले वीडियो चलाएँ, फिर MINI दबाएँ।"
        }
    }

    private fun showSpeedOptions() {
        val speeds = floatArrayOf(0.25f, 0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f, 2.5f, 3.0f)
        val labels = speeds.map { if (it == 1f) "Normal · 1x" else "${it}x" }.toTypedArray()
        AlertDialog.Builder(this).setTitle("Playback speed")
            .setSingleChoiceItems(labels, speeds.indexOfFirst { it == currentSpeed }.coerceAtLeast(0)) { dialog, which ->
                currentSpeed = speeds[which]
                player?.setPlaybackSpeed(currentSpeed)
                status.text = "Playback speed: ${labels[which]}"
                Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }.setNegativeButton("CLOSE", null).show()
    }

    private fun fitVideoToScreen() {
        currentResizeMode = when (currentResizeMode) {
            AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
        videoZoom = 1f
        pv.resizeMode = currentResizeMode
        playerContainer.scaleX = 1f
        playerContainer.scaleY = 1f
    }


    private fun showPlayerSettings() {
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(22, 8, 22, 8) }
        fun row(title: String, detail: String, action: () -> Unit) {
            val item = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(12, 14, 12, 14); isClickable = true; isFocusable = true; setBackgroundResource(android.R.drawable.list_selector_background); setOnClickListener { action() } }
            item.addView(TextView(this).apply { text = title; textSize = 15f; setTextColor(0xFFF5F7FA.toInt()) })
            item.addView(TextView(this).apply { text = detail; textSize = 11f; setTextColor(0xFF9EADBF.toInt()); setPadding(0, 3, 0, 0) })
            panel.addView(item)
        }
        row("Screen ratio", "Fit / Fill / Zoom") { showFitOptions() }
        row("Decoder", "Media3 automatically selects an available decoder") {
            AlertDialog.Builder(this).setTitle("Decoder").setMessage("Media3 अभी डिवाइस के उपलब्ध hardware/software decoder को अपने-आप चुनता है। अलग decoder force करने का वास्तविक विकल्प उपलब्ध नहीं है, इसलिए कोई नकली switch नहीं दिखाया जाएगा।").setPositiveButton("OK", null).show()
        }
        row("Audio track", "Select an available language") { showTrackOptions(C.TRACK_TYPE_AUDIO) }
        row("Subtitles", "Select Off or an available subtitle") { showTrackOptions(C.TRACK_TYPE_TEXT) }
        AlertDialog.Builder(this).setTitle("Player settings").setView(panel).setPositiveButton("DONE", null).show()
    }

    private fun showFitOptions() {
        val labels = arrayOf("Fit screen", "Fill screen", "Zoom")
        val modes = intArrayOf(AspectRatioFrameLayout.RESIZE_MODE_FIT, AspectRatioFrameLayout.RESIZE_MODE_FILL, AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
        val selected = modes.indexOf(currentResizeMode).coerceAtLeast(0)
        AlertDialog.Builder(this).setTitle("Screen ratio").setSingleChoiceItems(labels, selected) { dialog, which ->
            currentResizeMode = modes[which]
            val fitValue = when (currentResizeMode) {
                AspectRatioFrameLayout.RESIZE_MODE_FILL -> "fill"
                AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "zoom"
                else -> "fit"
            }
            getSharedPreferences(PlayerSettingsActivity.PREFS, MODE_PRIVATE).edit().putString("fit", fitValue).apply()
            pv.resizeMode = currentResizeMode
            videoZoom = 1f
            playerContainer.scaleX = 1f
            playerContainer.scaleY = 1f
            dialog.dismiss()
        }.setNegativeButton("CLOSE", null).show()
    }

    private fun showVideoQualityOnly() {
        val exo = player ?: return
        data class Q(val label: String, val group: androidx.media3.common.TrackGroup?, val index: Int)
        val choices = mutableListOf(Q("Auto (recommended)", null, -1))
        exo.currentTracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }.forEach { group ->
            for (i in 0 until group.length) { val f = group.getTrackFormat(i); choices.add(Q((if (f.height > 0) f.height.toString() + "p" else "Video") + (if (f.bitrate > 0) " · " + (f.bitrate/1000) + " kbps" else ""), group.mediaTrackGroup, i)) }
        }
        var selected = 0
        val dialog = AlertDialog.Builder(this).setTitle("Video quality · HD").setSingleChoiceItems(choices.map { it.label }.toTypedArray(), 0) { _, which -> selected = which }.setNegativeButton("CANCEL", null).setPositiveButton("APPLY", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val c = choices[selected]
            if (c.group != null && c.index >= 0) {
                val stillAvailable = exo.currentTracks.groups.any { current ->
                    current.type == C.TRACK_TYPE_VIDEO &&
                        current.mediaTrackGroup == c.group &&
                        c.index < current.length
                }
                if (!stillAvailable) {
                    Toast.makeText(this, "यह video quality अब उपलब्ध नहीं है। सूची दोबारा खोलें।", Toast.LENGTH_LONG).show()
                    dialog.dismiss()
                    return@setOnClickListener
                }
            }
            val b = exo.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            if (c.group != null && c.index >= 0) b.addOverride(TrackSelectionOverride(c.group, c.index))
            exo.trackSelectionParameters = b.build()
            status.text = "Video quality: " + c.label
            dialog.dismiss()
        } }; dialog.show()
    }

    private fun showSpeedGrid() {
        val values = floatArrayOf(0.25f,0.5f,0.75f,1f,1.25f,1.5f,1.75f,2f,2.5f,3f)
        var selected = values.indexOfFirst { it == currentSpeed }.coerceAtLeast(0)
        val grid = android.widget.GridLayout(this).apply { columnCount = 3; setPadding(18,12,18,8) }
        val buttons = mutableListOf<Button>()
        values.forEachIndexed { i, v ->
            val b = Button(this).apply { text = v.toString() + "x"; textSize = 12f; minWidth = 0; minHeight = (44 * resources.displayMetrics.density).toInt(); backgroundTintList = android.content.res.ColorStateList.valueOf(if (i == selected) 0xFFB66BFF.toInt() else 0xFF344253.toInt()); setTextColor(if (i == selected) 0xFF07150F.toInt() else -1) }
            b.setOnClickListener { selected = i; buttons.forEachIndexed { j, item -> item.backgroundTintList = android.content.res.ColorStateList.valueOf(if (j == selected) 0xFFB66BFF.toInt() else 0xFF344253.toInt()); item.setTextColor(if (j == selected) 0xFF07150F.toInt() else -1) } }
            buttons.add(b); grid.addView(b, android.widget.GridLayout.LayoutParams().apply { width = 0; columnSpec = android.widget.GridLayout.spec(i % 3, 1f); setMargins(3,3,3,3) })
        }
        val dialog = AlertDialog.Builder(this).setTitle("Playback speed").setView(grid).setNegativeButton("CANCEL", null).setPositiveButton("APPLY", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { currentSpeed = values[selected]; player?.setPlaybackSpeed(currentSpeed); dialog.dismiss() } }; dialog.show()
    }

    private fun showQualitySettings() {
        val exo = player ?: run {
            status.text = "पहले कोई वीडियो या स्ट्रीम चलाएँ।"
            return
        }
        data class Choice(val label: String, val group: androidx.media3.common.TrackGroup?, val index: Int, val auto: Boolean)
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(18, 8, 18, 4) }
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val videoTab = TextView(this).apply { text = "VIDEO QUALITY"; textSize = 13f; gravity = android.view.Gravity.CENTER; setTextColor(-1); setPadding(12, 14, 12, 14) }
        val audioTab = TextView(this).apply { text = "AUDIO TRACK"; textSize = 13f; gravity = android.view.Gravity.CENTER; setTextColor(0xFFB8B8B8.toInt()); setPadding(12, 14, 12, 14) }
        tabs.addView(videoTab, LinearLayout.LayoutParams(0, -2, 1f))
        tabs.addView(audioTab, LinearLayout.LayoutParams(0, -2, 1f))
        val options = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroller = ScrollView(this).apply { addView(options); isFillViewport = true }
        panel.addView(tabs)
        panel.addView(View(this).apply { setBackgroundColor(0xFF555555.toInt()) }, LinearLayout.LayoutParams(-1, 1))
        panel.addView(scroller, LinearLayout.LayoutParams(-1, 360))
        var selectedType = C.TRACK_TYPE_VIDEO
        var selectedChoice = Choice("Auto (recommended)", null, -1, true)
        val dialog = AlertDialog.Builder(this).setTitle("Playback settings")
            .setView(panel).setNegativeButton("CANCEL", null).setPositiveButton("OK", null).create()
        fun renderOptions(type: Int) {
            selectedType = type
            options.removeAllViews()
            videoTab.setTextColor(if (type == C.TRACK_TYPE_VIDEO) -1 else 0xFFB8B8B8.toInt())
            audioTab.setTextColor(if (type == C.TRACK_TYPE_AUDIO) -1 else 0xFFB8B8B8.toInt())
            val choices = mutableListOf(Choice("Auto (recommended)", null, -1, true))
            exo.currentTracks.groups.filter { it.type == type }.forEach { group ->
                for (i in 0 until group.length) {
                    val format = group.getTrackFormat(i)
                    val label = if (type == C.TRACK_TYPE_VIDEO) {
                        val h = format.height.takeIf { it > 0 }?.let { "${it}p" } ?: "Video"
                        val bitrate = format.bitrate.takeIf { it > 0 }?.let { " · ${it / 1000} kbps" }.orEmpty()
                        h + bitrate
                    } else {
                        val language = format.language?.lowercase()?.substringBefore('-')
                        val name = when (language) {
                            "hi" -> "Hindi"; "en" -> "English"; "zh" -> "Chinese"; "ta" -> "Tamil"
                            "te" -> "Telugu"; "bn" -> "Bengali"; "mr" -> "Marathi"; "ur" -> "Urdu"
                            "pa" -> "Punjabi"; "ja" -> "Japanese"; "ko" -> "Korean"; "es" -> "Spanish"
                            "fr" -> "French"; "de" -> "German"; else -> format.label ?: format.language ?: "Audio ${i + 1}"
                        }
                        name + (format.channelCount.takeIf { it > 0 }?.let { " · ${it} ch" } ?: "")
                    }
                    choices.add(Choice(label, group.mediaTrackGroup, i, false))
                }
            }
            selectedChoice = choices.first()
            if (choices.size == 1) {
                options.addView(TextView(this).apply {
                    text = if (type == C.TRACK_TYPE_VIDEO) "इस stream में अलग-अलग quality उपलब्ध नहीं है। Auto mode इस्तेमाल होगा।" else "इस stream में alternate audio track उपलब्ध नहीं है।"
                    textSize = 14f; setTextColor(0xFFE0E0E0.toInt()); setPadding(16, 24, 16, 24)
                })
            }
            choices.forEachIndexed { index, choice ->
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(18, 12, 18, 12)
                    minimumHeight = (56 * resources.displayMetrics.density).toInt()
                    isClickable = true; isFocusable = true
                    background = android.util.TypedValue().let { value ->
                        theme.resolveAttribute(android.R.attr.selectableItemBackground, value, true)
                        androidx.core.content.ContextCompat.getDrawable(this@MainActivity, value.resourceId)
                    }
                }
                val label = TextView(this).apply { text = choice.label; textSize = 15f; setTextColor(0xFFF4F4F4.toInt()); isClickable = false }
                val marker = TextView(this).apply { text = ""; textSize = 18f; setTextColor(0xFF3EA6FF.toInt()); isClickable = false }
                row.addView(label, LinearLayout.LayoutParams(0, -2, 1f))
                row.addView(marker)
                fun markSelected() {
                    selectedChoice = choice
                    for (childIndex in 0 until options.childCount) {
                        val child = options.getChildAt(childIndex) as? LinearLayout ?: continue
                        val mark = child.getChildAt(1) as? TextView
                        mark?.text = if (child === row) "✓" else ""
                    }
                }
                row.setOnClickListener { markSelected() }
                options.addView(row)
                if (index < choices.lastIndex) options.addView(View(this).apply { setBackgroundColor(0xFF444444.toInt()) }, LinearLayout.LayoutParams(-1, 1))
            }
            if (options.childCount > 0) (options.getChildAt(0) as? LinearLayout)?.performClick()
        }
        videoTab.setOnClickListener { renderOptions(C.TRACK_TYPE_VIDEO) }
        audioTab.setOnClickListener { renderOptions(C.TRACK_TYPE_AUDIO) }
        renderOptions(C.TRACK_TYPE_VIDEO)
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val builder = exo.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(selectedType, false)
                    .clearOverridesOfType(selectedType)
                val choiceToApply = selectedChoice
                val selectedGroup = choiceToApply.group
                if (!choiceToApply.auto && selectedGroup != null && choiceToApply.index >= 0) {
                    builder.addOverride(TrackSelectionOverride(selectedGroup, choiceToApply.index))
                }
                exo.trackSelectionParameters = builder.build()
                val message = if (selectedType == C.TRACK_TYPE_AUDIO)
                    "Audio selected: ${selectedChoice.label}" else "Video quality: ${selectedChoice.label}"
                status.text = message
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun showTrackOptions(trackType: Int) {
        val exo = player ?: run { Toast.makeText(this, "पहले stream चलाएँ।", Toast.LENGTH_SHORT).show(); return }
        data class TrackChoice(val label: String, val group: androidx.media3.common.TrackGroup?, val index: Int)
        val isCaption = trackType == C.TRACK_TYPE_TEXT
        val choices = mutableListOf(TrackChoice(if (isCaption) "Off" else "Auto (recommended)", null, -1))
        exo.currentTracks.groups.filter { it.type == trackType }.forEach { group ->
            for (i in 0 until group.length) {
                val format = group.getTrackFormat(i)
                val lang = format.language?.lowercase()?.substringBefore('-')
                val name = when (lang) { "hi" -> "Hindi"; "en" -> "English"; "ta" -> "Tamil"; "te" -> "Telugu"; "bn" -> "Bengali"; "mr" -> "Marathi"; "ur" -> "Urdu"; "pa" -> "Punjabi"; "ja" -> "Japanese"; "ko" -> "Korean"; "es" -> "Spanish"; "fr" -> "French"; "de" -> "German"; else -> format.label ?: format.language ?: "Track ${i+1}" }
                choices.add(TrackChoice(name, group.mediaTrackGroup, i))
            }
        }
        if (isCaption && choices.size == 1) {
            AlertDialog.Builder(this).setTitle("Captions / Subtitles").setMessage("इस stream में कोई subtitle track उपलब्ध नहीं है।").setPositiveButton("OK", null).show(); return
        }
        val density = resources.displayMetrics.density
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((18*density).toInt(), (12*density).toInt(), (18*density).toInt(), (8*density).toInt()); setBackgroundColor(0xFF151D28.toInt()) }
        panel.addView(TextView(this).apply { text = if (isCaption) "Captions & subtitles" else "Audio track"; textSize = 18f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(-1); setPadding(0,0,0,(8*density).toInt()) })
        panel.addView(TextView(this).apply { text = if (isCaption) "Select subtitle language" else "Choose the audio language for playback"; textSize = 12f; setTextColor(0xFF9EADBF.toInt()); setPadding(0,0,0,(8*density).toInt()) })
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        var selected = 0
        choices.forEachIndexed { index, choice ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL; setPadding((12*density).toInt(), (11*density).toInt(), (12*density).toInt(), (11*density).toInt()); isClickable = true; isFocusable = true; setBackgroundResource(android.R.drawable.list_selector_background) }
            val label = TextView(this).apply { text = choice.label; textSize = 15f; setTextColor(0xFFF1F4F8.toInt()) }
            val check = TextView(this).apply { text = if (index == 0) "✓" else ""; textSize = 18f; setTextColor(0xFFB66BFF.toInt()) }
            row.addView(label, LinearLayout.LayoutParams(0, -2, 1f)); row.addView(check)
            row.setOnClickListener { selected = index; for (j in choices.indices) { val optionRow = list.getChildAt(j * 2) as? LinearLayout ?: continue; (optionRow.getChildAt(1) as? TextView)?.text = if (j == selected) "✓" else "" } }
            list.addView(row)
            list.addView(View(this).apply { setBackgroundColor(0xFF2B3542.toInt()) }, LinearLayout.LayoutParams(-1, 1))
        }
        val scroll = ScrollView(this).apply { addView(list) }
        panel.addView(scroll, LinearLayout.LayoutParams(-1, (minOf(choices.size, 5)*52*density).toInt().coerceAtLeast((104*density).toInt())))
        val dialog = AlertDialog.Builder(this).setView(panel).setNegativeButton("CANCEL", null).setPositiveButton("OK", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val choice = choices[selected]
            try {
                // Auto audio must remain enabled; only the subtitle "Off" choice disables its track type.
                val disableTrackType = isCaption && selected == 0
                val builder = exo.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(trackType)
                    .setTrackTypeDisabled(trackType, disableTrackType)
                if (selected > 0) {
                    val selectedGroup = choice.group
                    val selectedIndex = choice.index
                    val stillAvailable = selectedGroup != null && exo.currentTracks.groups.any { current ->
                        current.type == trackType &&
                            current.mediaTrackGroup == selectedGroup &&
                            selectedIndex >= 0 && selectedIndex < current.length
                    }
                    if (!stillAvailable) {
                        Toast.makeText(this, "यह track अब उपलब्ध नहीं है। Track list फिर से खोलें।", Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    builder.setTrackTypeDisabled(trackType, false)
                        .addOverride(TrackSelectionOverride(selectedGroup!!, selectedIndex))
                }
                exo.trackSelectionParameters = builder.build()
                status.text = (if (isCaption) "Subtitles: " else "Audio: ") + choice.label
                Toast.makeText(this, status.text, Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            } catch (error: Exception) {
                android.util.Log.e("UniversalPlayer", "Unable to apply selected track type=$trackType", error)
                Toast.makeText(this, "Track बदल नहीं पाया: ${error.message ?: "Playback error"}", Toast.LENGTH_LONG).show()
            }
        } }; dialog.show()
    }

    // Accept both legacy "?|key=value" and common "|key=value" stream syntax.
    private data class ParsedStreamInput(
        val manifestUrl: String,
        val headers: Map<String, String>,
        val clearKey: String?,
        val mimeType: String? = null,
        val drmInfo: IncomingDrmInfo? = null
    )

    private fun parseStreamInput(rawValue: String): ParsedStreamInput {
        val value = rawValue.trim()
        val packagePrefix = "NOVA_PLAYBACK_V1:"
        if (value.startsWith(packagePrefix)) {
            return runCatching {
                val payload = JSONObject(value.removePrefix(packagePrefix))
                val manifestUrl = payload.optString("url").trim()
                require(manifestUrl.startsWith("https://", true) || manifestUrl.startsWith("http://", true)) {
                    "Playback package में valid HTTP(S) URL नहीं है।"
                }
                val headersJson = payload.optJSONObject("headers") ?: JSONObject()
                val headers = linkedMapOf<String, String>()
                headersJson.keys().forEach { key ->
                    headersJson.optString(key).takeIf { it.isNotBlank() }?.let { headers[key] = it }
                }
                val drmJson = payload.optJSONObject("drm")
                ParsedStreamInput(
                    manifestUrl = manifestUrl,
                    headers = headers,
                    clearKey = payload.optString("clearKey").takeIf { it.isNotBlank() && it != "null" },
                    mimeType = payload.optString("mimeType").takeIf { it.isNotBlank() && it != "null" },
                    drmInfo = drmJson?.let { parseIncomingDrmInfo(it.toString()) }
                )
            }.getOrElse {
                throw IllegalArgumentException("Playback package पढ़ा नहीं जा सका: ${it.message.orEmpty()}")
            }
        }

        val pipeMarker = value.indexOf('|')
        if (pipeMarker < 0) return ParsedStreamInput(value, emptyMap(), null)

        val manifestUrl = value.substring(0, pipeMarker).trim().trimEnd('?')
        val parameterText = value.substring(pipeMarker + 1).trim().removePrefix("?")
        val headers = linkedMapOf<String, String>()
        var clearKeyText: String? = null
        parameterText.split('&').forEach { pair ->
            val equals = pair.indexOf('=')
            if (equals > 0) {
                val name = Uri.decode(pair.substring(0, equals)).trim()
                val content = Uri.decode(pair.substring(equals + 1)).trim()
                when {
                    name.equals("drmScheme", true) -> Unit
                    name.equals("drmLicense", true) -> clearKeyText = content
                    else -> headers[name] = content
                }
            }
        }
        return ParsedStreamInput(manifestUrl, headers, clearKeyText)
    }

    private fun fetchAndPlayPrivatePackage(configId: String, title: String) {
        status.text = "सुरक्षित Playback Package लोड हो रहा है…"
        Thread {
            try {
                require(configId.matches(Regex("[A-Za-z0-9_-]{1,120}"))) { "Invalid playback configuration ID." }
                val connection = (URL("$privatePlaybackApiBase/v1/viewer/playback/$configId").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = false
                    connectTimeout = 15000
                    readTimeout = 25000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Cache-Control", "no-store")
                }
                val code = connection.responseCode
                val body = (if (code in 200..299) connection.inputStream else connection.errorStream)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                connection.disconnect()
                if (code !in 200..299) {
                    val error = runCatching { JSONObject(body).optString("error") }.getOrDefault("")
                    throw java.io.IOException(error.ifBlank { "Playback API HTTP $code" })
                }
                val root = JSONObject(body)
                val playback = root.optJSONObject("playback") ?: throw IllegalStateException("Playback package missing.")
                val value = "NOVA_PLAYBACK_V1:" + playback.toString()
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        try { playSavedStream(value, title) }
                        catch (e: Exception) { status.text = "Playback package error: ${e.message}" }
                    }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        status.text = "Private playback error: ${e.message}"
                        Toast.makeText(this, "Playback configuration लोड नहीं हुई: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.start()
    }

    private fun playSavedStream(savedValue: String, displayTitle: String? = null, isMovieContent: Boolean = false) {
        val parsed = parseStreamInput(savedValue)
        // Catalog playback should use its own DRM license URL first, then the
        // manifest URL, and finally the Admin player's saved authorized license URL.
        play(Uri.parse(parsed.manifestUrl), parsed.mimeType, parsed.headers, parsed.clearKey, displayTitle,
            incomingDrmInfo = parsed.drmInfo, allowSavedLicenseFallback = true, isMovieContent = isMovieContent)
    }

    private fun playEnteredUrl() {
        val value = url.text.toString().trim()
        if (value.isBlank()) { status.text = "पहले URL डालें।"; return }
        val parsed = try { parseStreamInput(value) } catch (e: Exception) {
            status.text = e.message ?: "Playback package invalid है।"
            return
        }
        if (parsed.clearKey != null || parsed.headers.isNotEmpty() || parsed.drmInfo != null || parsed.mimeType != null) {
            play(Uri.parse(parsed.manifestUrl), parsed.mimeType, parsed.headers, parsed.clearKey,
                incomingDrmInfo = parsed.drmInfo)
        } else if (parsed.manifestUrl.substringBefore('?').endsWith(".m3u", true)) {
            loadPlaylistUrl(parsed.manifestUrl)
        } else {
            play(Uri.parse(parsed.manifestUrl), null)
        }
    }

    private fun loadPlaylistUrl(value: String) {
        status.text = "Playlist लोड हो रही है…"
        Thread {
            try {
                val base = Uri.parse(value)
                val text = java.net.URL(value).openStream().bufferedReader().use { it.readText() }
                runOnUiThread { saveImportedPlaylist(text, base) }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Playlist error: ${e.message}" }
            }
        }.start()
    }

    private fun loadPlaylistFile(uri: Uri) {
        try {
            val text = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                ?: throw IllegalStateException("Playlist file पढ़ी नहीं जा सकी।")
            saveImportedPlaylist(text, uri)
        } catch (e: Exception) {
            status.text = "File error: ${e.message}"
        }
    }

    private fun normalizeIptvCategory(group: String?, title: String, metadataCategory: String = ""): String {
        val g = group.orEmpty().trim().lowercase()
        val m = metadataCategory.trim().lowercase()
        val t = title.trim().lowercase()
        val source = if (g.isNotBlank() && g !in listOf("general", "other", "undefined", "misc", "miscellaneous")) g else m
        fun hasAny(value: String, words: List<String>) = words.any { value == it || value.startsWith("$it ") || value.startsWith("$it-") || value.contains(" $it ") }
        return when {
            hasAny(source, listOf("documentary", "documentaries", "docu", "infotainment", "wildlife", "nature", "history", "science", "discovery", "education", "educational", "animal planet", "national geographic", "nat geo")) -> "Documentary"
            hasAny(source, listOf("news", "samachar", "khabar", "current affairs")) -> "News"
            hasAny(source, listOf("music", "songs", "song", "radio")) -> "Music"
            hasAny(source, listOf("devotional", "bhakti", "spiritual", "religious", "religion", "temple")) -> "Devotional"
            hasAny(source, listOf("movie", "movies", "cinema", "film", "films")) -> "Movies"
            hasAny(source, listOf("sport", "sports", "cricket")) -> "Sports"
            hasAny(source, listOf("kids", "children", "cartoon", "animation", "family")) -> "Kids"
            hasAny(source, listOf("entertainment", "series", "serial", "drama", "comedy")) -> "Entertainment"
            hasAny(source, listOf("travel", "tourism", "outdoor")) -> "Travel"
            hasAny(source, listOf("cooking", "food", "lifestyle", "fashion")) -> "Lifestyle"
            g.isNotBlank() && g !in listOf("general", "other", "undefined", "misc", "miscellaneous") -> "Other"
            m.isNotBlank() && m !in listOf("general", "other", "undefined", "misc", "miscellaneous") -> "Other"
            group.isNullOrBlank() && hasAny(t, listOf("news", "samachar", "khabar")) -> "News"
            group.isNullOrBlank() && hasAny(t, listOf("bhajan", "aarti", "darshan", "satsang", "bhakti", "devotional")) -> "Devotional"
            group.isNullOrBlank() && hasAny(t, listOf("music", "songs", "radio")) -> "Music"
            else -> "Other"
        }
    }

    private fun parseM3u(text: String, base: Uri, channelMeta: Map<String, Pair<String, String>> = emptyMap()): List<Quintuple<String, String, String, String, String>> {
        val result = mutableListOf<Quintuple<String, String, String, String, String>>()
        var title = ""; var group = ""; var logo = ""; var tvgId = ""; var tvgLanguage = ""
        fun attribute(line: String, key: String): String {
            val pattern = """(?:^|\s)""" + Regex.escape(key) + """=(?:"([^"]*)"|'([^']*)'|([^\s,]+))"""
            val match = Regex(pattern, RegexOption.IGNORE_CASE).find(line)
            return match?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }.orEmpty()
        }
        fun resetEntry() { title = ""; group = ""; logo = ""; tvgId = ""; tvgLanguage = "" }
        for (raw in text.lineSequence()) {
            val line = raw.trim().removePrefix("\uFEFF")
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF", true)) {
                val comma = line.indexOf(',')
                val tvgName = attribute(line, "tvg-name")
                title = if (comma >= 0) line.substring(comma + 1).trim().ifBlank { tvgName } else tvgName
                if (title.isBlank()) title = "Live channel ${result.size + 1}"
                group = attribute(line, "group-title")
                logo = attribute(line, "tvg-logo")
                tvgId = attribute(line, "tvg-id").substringBefore('@').lowercase()
                tvgLanguage = attribute(line, "tvg-language")
            } else if (!line.startsWith("#")) {
                val resolved = try {
                    val candidate = java.net.URI(line)
                    if (candidate.isAbsolute) candidate.toString() else java.net.URI(base.toString()).resolve(candidate).toString()
                } catch (_: Exception) { line }
                val uri = Uri.parse(resolved)
                if (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) {
                    val safeTitle = title.ifBlank { uri.host?.removePrefix("www.") ?: "Live channel ${result.size + 1}" }
                    val metadata = channelMeta[tvgId]
                    val category = normalizeIptvCategory(group, safeTitle, metadata?.first.orEmpty())
                    val language = tvgLanguage.ifBlank { metadata?.second.orEmpty() }.ifBlank { "Other" }
                    result.add(Quintuple(safeTitle, resolved, category, logo, language))
                    resetEntry()
                }
            }
        }
        return result.distinctBy { it.second }
    }

    private data class Quintuple<A, B, C, D, E>(val first: A, val second: B, val third: C, val fourth: D, val fifth: E)
    private data class Quadruple<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private fun showChannels() {
        showIptvCategories()
    }

    private fun showDrmSettings() {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(32,12,32,0) }
        val type = Spinner(this)
        type.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, listOf("No DRM","Widevine license server","ClearKey license server"))
        type.setSelection(when (drmUuid) { C.WIDEVINE_UUID -> 1; C.CLEARKEY_UUID -> 2; else -> 0 })
        val license = EditText(this).apply { hint = "Authorized DRM license server URL"; inputType = InputType.TYPE_TEXT_VARIATION_URI; setSingleLine(true); setText(licenseUrl.orEmpty()) }
        box.addView(type); box.addView(license)
        AlertDialog.Builder(this).setTitle("DRM Settings")
            .setMessage("प्रदाता के अधिकृत License Server URL का उपयोग करें।")
            .setView(box).setPositiveButton("Save") { _, _ ->
                drmUuid = when (type.selectedItemPosition) { 1 -> C.WIDEVINE_UUID; 2 -> C.CLEARKEY_UUID; else -> null }
                licenseUrl = license.text.toString().trim().ifBlank { null }
                status.text = "DRM settings saved."
            }.setNegativeButton("Cancel", null).show()
    }


    private fun parseClearKey(value: String): Pair<ByteArray, ByteArray>? {
        return try {
            val parts = value.split(':', limit = 2)
            if (parts.size != 2) return null
            fun decodeHex(hex: String): ByteArray? {
                val clean = hex.trim().removePrefix("0x").removePrefix("0X")
                if (clean.isEmpty() || clean.length % 2 != 0 || !clean.matches(Regex("[0-9a-fA-F]+"))) return null
                return ByteArray(clean.length / 2) { i -> clean.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
            }
            val kid = decodeHex(parts[0]) ?: return null
            val key = decodeHex(parts[1]) ?: return null
            if (kid.size != 16 || key.size != 16) return null
            kid to key
        } catch (_: Exception) { null }
    }

    private fun base64Url(bytes: ByteArray): String =
        android.util.Base64.encodeToString(bytes, android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP)


    private data class MpdDrmInfo(
        val uuid: UUID?,
        val licenseUrl: String?,
        val isEncrypted: Boolean
    )

    /** DRM metadata explicitly supplied by an authorized external media sender. */
    private data class IncomingDrmInfo(
        val uuid: UUID,
        val licenseUrl: String?,
        val kid: String?,
        val key: String?,
        val kty: String?,
        val keyRequestParameters: Map<String, String>,
        val licenseRequestHeaders: Map<String, String>
    )

    private fun parseIncomingDrmInfo(raw: String?): IncomingDrmInfo? {
        if (raw.isNullOrBlank()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val uuidText = obj.optString("uuid").takeIf { it.isNotBlank() } ?: return null
            val uuid = UUID.fromString(uuidText)
            fun readMap(name: String): Map<String, String> {
                val value = obj.optJSONObject(name) ?: return emptyMap()
                val out = linkedMapOf<String, String>()
                value.keys().forEach { key ->
                    value.optString(key).takeIf { it.isNotBlank() }?.let { out[key] = it }
                }
                return out
            }
            IncomingDrmInfo(
                uuid = uuid,
                licenseUrl = obj.optString("licenseUrl").takeIf { it.isNotBlank() && it != "null" },
                kid = obj.optString("kid").takeIf { it.isNotBlank() && it != "null" },
                key = obj.optString("key").takeIf { it.isNotBlank() && it != "null" },
                kty = obj.optString("kty").takeIf { it.isNotBlank() && it != "null" },
                keyRequestParameters = readMap("keyRequestParameters"),
                licenseRequestHeaders = readMap("licenseRequestHeaders")
            )
        }.onFailure {
            android.util.Log.e("UniversalPlayerDRM", "Invalid incoming DRM metadata", it)
        }.getOrNull()
    }

    private fun base64UrlKey(value: String): String {
        val decoded = android.util.Base64.decode(
            value,
            android.util.Base64.DEFAULT or android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP
        )
        return android.util.Base64.encodeToString(
            decoded,
            android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP
        )
    }

    /** Reads public DASH manifest DRM metadata only; it never derives keys or bypasses DRM. */
    private fun inspectMpdDrm(manifestUrl: String, headers: Map<String, String>): MpdDrmInfo {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(manifestUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 10000
                readTimeout = 10000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
                headers.forEach { (name, value) -> setRequestProperty(name, value) }
            }
            val xml = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(2 * 1024 * 1024) }
            val widevine = Regex("(?i)urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed").containsMatchIn(xml)
            val clearKey = Regex("(?i)urn:uuid:e2719d58-a985-b3c9-781a-b030af78d30e").containsMatchIn(xml)
            val tagLicense = Regex(
                "(?is)<(?:[\\w.-]+:)?(?:laurl|license)\\b[^>]*(?:licenseUrl|url)\\s*=\\s*[\\\"']([^\\\"']+)[\\\"']"
            ).find(xml)?.groupValues?.getOrNull(1)
            val textLicense = Regex(
                "(?is)<(?:[\\w.-]+:)?laurl\\b[^>]*>\\s*(https?://[^<\\s]+)\\s*</(?:[\\w.-]+:)?laurl\\s*>"
            ).find(xml)?.groupValues?.getOrNull(1)
            val candidate = (tagLicense ?: textLicense)?.trim()?.takeIf { it.isNotBlank() }
            val resolvedLicense = candidate?.let {
                try { URL(URL(manifestUrl), it).toString() } catch (_: Exception) { null }
            }
            MpdDrmInfo(
                uuid = when { widevine -> C.WIDEVINE_UUID; clearKey -> C.CLEARKEY_UUID; else -> null },
                licenseUrl = resolvedLicense,
                isEncrypted = widevine || clearKey || Regex("(?i)cenc:pssh|default_KID").containsMatchIn(xml)
            )
        } catch (_: Exception) {
            MpdDrmInfo(null, null, false)
        } finally {
            connection?.disconnect()
        }
    }

    private fun isDescendantOf(view: View, ancestor: ViewGroup): Boolean {
        var parent: android.view.ViewParent? = view.parent
        while (parent != null) {
            if (parent === ancestor) return true
            parent = (parent as? View)?.parent
        }
        return false
    }

    private fun play(
        uri: Uri,
        mimeOverride: String?,
        requestHeaders: Map<String, String> = emptyMap(),
        clearKeyValue: String? = null,
        displayTitle: String? = null,
        manifestDrmInfo: MpdDrmInfo? = null,
        mpdInspectionComplete: Boolean = false,
        incomingDrmInfo: IncomingDrmInfo? = null,
        playbackGeneration: Int? = null,
        allowSavedLicenseFallback: Boolean = false,
        skipPreRoll: Boolean = false,
        isMovieContent: Boolean = false
    ) {
        val activeGeneration = playbackGeneration ?: synchronized(this) {
            playbackRequestGeneration++
            playbackRequestGeneration
        }
        currentPlaybackUri = uri
        currentPlaybackHeaders = requestHeaders.toMap()
        if (uri.scheme !in listOf("http","https","content","file")) { status.text = "Unsupported URL."; return }
        val path = uri.path.orEmpty().lowercase()
        val isDashManifest = path.substringBefore('?').endsWith(".mpd") ||
            mimeOverride?.contains("dash+xml", true) == true
        if (isDashManifest && !mpdInspectionComplete && uri.scheme in listOf("http", "https")) {
            status.text = "DASH / CENC DRM जानकारी जाँची जा रही है…"
            Thread {
                val drmInfo = inspectMpdDrm(uri.toString(), requestHeaders)
                runOnUiThread {
                    if (activeGeneration != playbackRequestGeneration || isFinishing || isDestroyed) return@runOnUiThread
                    play(uri, mimeOverride, requestHeaders, clearKeyValue, displayTitle, drmInfo, true, incomingDrmInfo, activeGeneration, allowSavedLicenseFallback, skipPreRoll, isMovieContent)
                }
            }.start()
            return
        }
        val videoPath = path.substringBefore("?")
        val isVideoMedia = mimeOverride?.startsWith("video/", true) == true ||
            mimeOverride?.contains("mpegurl", true) == true || mimeOverride?.contains("dash+xml", true) == true ||
            listOf(".m3u8", ".mpd", ".mp4", ".m4v", ".mkv", ".webm", ".ts", ".mov", ".avi").any { videoPath.endsWith(it) }
        if (isVideoMedia && !skipPreRoll) {
            resetMovieMidRollTimer(isMovieContent)
            showStartIoPreRoll {
                if (activeGeneration == playbackRequestGeneration && !isFinishing && !isDestroyed) {
                    play(uri, mimeOverride, requestHeaders, clearKeyValue, displayTitle, manifestDrmInfo, true, incomingDrmInfo, activeGeneration, allowSavedLicenseFallback, true, isMovieContent)
                }
            }
            return
        }
        if (!isMovieContent) resetMovieMidRollTimer(false)
        val inlineClearKey = clearKeyValue?.let { parseClearKey(it) }
        val selectedDrmUuid = incomingDrmInfo?.uuid ?: drmUuid ?: manifestDrmInfo?.uuid
        // Do not reuse a manually configured license server for a different external
        // sender handoff, use only its supplied URL or the URL
        // explicitly advertised by this manifest; manual settings remain for local playback.
        val selectedLicenseUrl = if (incomingDrmInfo != null) {
            incomingDrmInfo.licenseUrl
                ?: manifestDrmInfo?.licenseUrl
                ?: if (allowSavedLicenseFallback) licenseUrl else null
        } else {
            licenseUrl ?: manifestDrmInfo?.licenseUrl
        }
        // A redirecting app may label a real HLS/DASH manifest as
        // application/octet-stream or another generic MIME type. Prefer the
        // manifest extractor when the URL or MIME identifies HLS/DASH; otherwise
        // preserve a meaningful sender MIME before falling back to extension hints.
        val mime = when {
            path.substringBefore('?').endsWith(".m3u8") ||
                mimeOverride?.contains("mpegurl", true) == true -> MimeTypes.APPLICATION_M3U8
            path.substringBefore('?').endsWith(".mpd") ||
                mimeOverride?.contains("dash+xml", true) == true -> MimeTypes.APPLICATION_MPD
            mimeOverride != null && mimeOverride !in listOf("*/*", "application/octet-stream", "binary/octet-stream") -> mimeOverride
            path.substringBefore('?').endsWith(".mp4") || path.substringBefore('?').endsWith(".m4v") -> MimeTypes.VIDEO_MP4
            path.substringBefore('?').endsWith(".webm") -> MimeTypes.VIDEO_WEBM
            path.substringBefore('?').endsWith(".ts") -> MimeTypes.VIDEO_MP2T
            path.substringBefore('?').endsWith(".mp3") -> MimeTypes.AUDIO_MPEG
            path.substringBefore('?').endsWith(".aac") -> MimeTypes.AUDIO_AAC
            else -> mimeOverride?.takeIf { it != "*/*" }
        }
        currentPlaybackMime = mime
        currentPlaybackClearKey = clearKeyValue
        currentPlaybackDrmPackage = selectedDrmUuid?.let { uuid ->
            JSONObject().put("uuid", uuid.toString())
                .put("licenseUrl", selectedLicenseUrl)
                .put("kid", incomingDrmInfo?.kid)
                .put("key", incomingDrmInfo?.key)
                .put("kty", incomingDrmInfo?.kty ?: "oct")
                .put("keyRequestParameters", JSONObject(incomingDrmInfo?.keyRequestParameters ?: emptyMap<String, String>()))
                .put("licenseRequestHeaders", JSONObject(incomingDrmInfo?.licenseRequestHeaders ?: emptyMap<String, String>()))
        }
        player?.release()
        val resolvedTitle = displayTitle?.trim()?.takeIf { it.isNotBlank() } ?: run {
            val segment = Uri.decode(uri.lastPathSegment.orEmpty()).substringBefore("?").substringBeforeLast(".")
                .replace(Regex("[_\\-]+"), " ").trim()
            segment.takeIf { it.isNotBlank() } ?: uri.host?.removePrefix("www.") ?: "Now Playing"
        }
        val item = MediaItem.Builder().setUri(uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(resolvedTitle).build()).apply {
            if (mime != null) setMimeType(mime)
            val uuid = if (inlineClearKey != null) null else selectedDrmUuid
            val license = selectedLicenseUrl
            if (uuid != null && !license.isNullOrBlank()) {
                val drmBuilder = MediaItem.DrmConfiguration.Builder(uuid)
                    .setLicenseUri(license)
                    .setMultiSession(true)
                if (requestHeaders.isNotEmpty()) drmBuilder.setLicenseRequestHeaders(requestHeaders)
                setDrmConfiguration(drmBuilder.build())
            }
        }.build()
        // Use a mainstream Android browser User-Agent for servers that reject ExoPlayer's
        // default client identity. Caller-supplied headers override these defaults.
        val defaultHeaders = linkedMapOf(
            "User-Agent" to "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
            "Accept" to "*/*"
        )
        defaultHeaders.putAll(requestHeaders)
        val httpFactory = DefaultHttpDataSource.Factory()
            .setDefaultRequestProperties(defaultHeaders)
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)
        val mediaSourceFactory = DefaultMediaSourceFactory(this).setDataSourceFactory(dataSourceFactory)
        val incomingDrm = incomingDrmInfo
        if (incomingDrm != null) {
            val licenseHeaders = linkedMapOf<String, String>()
            licenseHeaders.putAll(requestHeaders)
            licenseHeaders.putAll(incomingDrm.licenseRequestHeaders)
            when {
                incomingDrm.uuid == C.CLEARKEY_UUID && !incomingDrm.kid.isNullOrBlank() && !incomingDrm.key.isNullOrBlank() -> {
                    val clearKeyResponse = runCatching {
                        val kid = base64UrlKey(incomingDrm.kid)
                        val key = base64UrlKey(incomingDrm.key)
                        JSONObject()
                            .put("keys", JSONArray().put(JSONObject()
                                .put("kty", incomingDrm.kty ?: "oct")
                                .put("kid", kid)
                                .put("k", key)))
                            .put("type", "temporary")
                            .toString()
                    }.getOrNull()
                    if (clearKeyResponse != null) {
                        val manager = DefaultDrmSessionManager.Builder()
                            .setPlayClearSamplesWithoutKeys(true)
                            .setMultiSession(false)
                            .setKeyRequestParameters(incomingDrm.keyRequestParameters)
                            .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                            .build(LocalMediaDrmCallback(clearKeyResponse.toByteArray(Charsets.UTF_8)))
                        mediaSourceFactory.setDrmSessionManagerProvider { manager }
                        status.text = "ClearKey DRM metadata received. Preparing stream…"
                    } else {
                        status.text = "ClearKey DRM metadata is invalid."
                    }
                }
                incomingDrm.uuid != C.CLEARKEY_UUID || !selectedLicenseUrl.isNullOrBlank() -> {
                    // ClearKey may be supplied either as local JWK key material or by an
                    // authorized provider license endpoint. Do not silently skip the
                    // license callback merely because the DRM scheme is ClearKey.
                    val licenseHeadersWithDefaults = defaultHeaders.toMutableMap().apply {
                        putAll(licenseHeaders)
                    }
                    val licenseFactory = DefaultHttpDataSource.Factory()
                        .setDefaultRequestProperties(licenseHeadersWithDefaults)
                    val callback = HttpMediaDrmCallback(selectedLicenseUrl, licenseFactory)
                    val manager = DefaultDrmSessionManager.Builder()
                        .setPlayClearSamplesWithoutKeys(true)
                        .setMultiSession(true)
                        .setKeyRequestParameters(incomingDrm.keyRequestParameters)
                        .setUuidAndExoMediaDrmProvider(incomingDrm.uuid, FrameworkMediaDrm.DEFAULT_PROVIDER)
                        .build(callback)
                    mediaSourceFactory.setDrmSessionManagerProvider { manager }
                    status.text = "DRM metadata received. Preparing authorized license session…"
                }
                else -> {
                    status.text = "DRM metadata received, but ClearKey key material is missing."
                    android.util.Log.e("UniversalPlayerDRM", "Missing ClearKey key material for incoming DRM")
                }
            }
        }
        if (incomingDrm == null && inlineClearKey != null) {
            val (kid, key) = inlineClearKey
            val response = "{\"keys\":[{\"kty\":\"oct\",\"kid\":\"" + base64Url(kid) + "\",\"k\":\"" + base64Url(key) + "\"}],\"type\":\"temporary\"}"
            val drmManager = DefaultDrmSessionManager.Builder()
                .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                .build(LocalMediaDrmCallback(response.toByteArray(Charsets.UTF_8)))
            mediaSourceFactory.setDrmSessionManagerProvider { drmManager }
            status.text = "ClearKey parameters detected. Preparing DRM stream…"
        }
        val languagePrefs = getSharedPreferences(PlayerSettingsActivity.PREFS, MODE_PRIVATE)
        val builder = ExoPlayer.Builder(this).setMediaSourceFactory(mediaSourceFactory)
        player = builder.build().also { exo ->
            val audioLanguage = languagePrefs.getString("audio_language", "hi") ?: "hi"
            val subtitleLanguage = languagePrefs.getString("subtitle_language", "off") ?: "off"
            currentSpeed = (languagePrefs.getString("speed", "1.0") ?: "1.0").toFloatOrNull()?.coerceIn(0.25f, 3f) ?: 1f
            currentResizeMode = when (languagePrefs.getString("fit", "fit")) {
                "fill" -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
            }
            pv.resizeMode = currentResizeMode
            playerContainer.scaleX = 1f
            playerContainer.scaleY = 1f
            exo.setPlaybackSpeed(currentSpeed)
            if (languagePrefs.getString("keep_awake", "on") == "on") {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(audioLanguage.takeUnless { it == "auto" })
                .setPreferredTextLanguage(subtitleLanguage.takeUnless { it == "off" || it == "auto" })
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, subtitleLanguage == "off")
                .build()
            pv.player = exo
            pv.findViewById<ImageButton>(R.id.nova_quick_settings)?.setOnClickListener { showExtraPlayerTools() }
            
            pv.findViewById<ImageButton>(R.id.nova_subtitles)?.setOnClickListener { showTrackOptions(C.TRACK_TYPE_TEXT) }
            pv.findViewById<Button>(R.id.nova_quality)?.setOnClickListener { showVideoQualityOnly() }
            pv.findViewById<ImageButton>(R.id.nova_audio)?.setOnClickListener { showTrackOptions(C.TRACK_TYPE_AUDIO) }
            pv.findViewById<ImageButton>(R.id.nova_fit)?.setOnClickListener { showFitOptions() }
            pv.findViewById<ImageButton>(R.id.nova_fullscreen)?.setOnClickListener { if (isFullscreen) exitFullscreen() else enterFullscreen() }
            pv.findViewById<ImageButton>(R.id.nova_pip)?.setOnClickListener { enterMiniPlayer() }
            pv.findViewById<ImageButton>(R.id.nova_lock)?.setOnClickListener { togglePlayerControlsLock() }
            val bottomPlayPause = pv.findViewById<ImageButton>(R.id.nova_bottom_play_pause)
            bottomPlayPause?.setOnClickListener { if (exo.isPlaying) exo.pause() else exo.play() }
            pv.findViewById<ImageButton>(R.id.nova_previous)?.setOnClickListener {
                if (exo.mediaItemCount > 1) exo.seekToPreviousMediaItem()
                else Toast.makeText(this, "इस playback session में पिछला वीडियो नहीं है।", Toast.LENGTH_SHORT).show()
            }
            pv.findViewById<ImageButton>(R.id.nova_next)?.setOnClickListener {
                if (exo.mediaItemCount > 1) exo.seekToNextMediaItem()
                else Toast.makeText(this, "इस playback session में अगला वीडियो नहीं है।", Toast.LENGTH_SHORT).show()
            }
            resources.getIdentifier("nova_save_link", "id", packageName).takeIf { it != 0 }?.let { saveLinkId ->
                pv.findViewById<Button>(saveLinkId)?.setOnClickListener { savePlayingLink() }
            }
            val bottomPlayPauseButton = pv.findViewById<ImageButton>(R.id.nova_bottom_play_pause)
            fun refreshPlayPauseIcon() {
                val icon = if (exo.playWhenReady) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                bottomPlayPauseButton?.setImageResource(icon)
                bottomPlayPauseButton?.contentDescription = if (exo.playWhenReady) "Pause" else "Play"
            }
            bottomPlayPauseButton?.setOnClickListener {
                if (exo.playWhenReady) exo.pause() else exo.play()
                refreshPlayPauseIcon()
            }
            val nowPlayingTitle = pv.findViewById<TextView>(R.id.nova_now_playing)
            fun refreshNowPlayingTitle(metadataTitle: CharSequence? = exo.mediaMetadata.title) {
                val title = metadataTitle?.toString()?.trim().orEmpty().ifBlank { resolvedTitle }
                nowPlayingTitle?.text = title
                nowPlayingTitle?.contentDescription = "Now playing: $title"
            }
            refreshNowPlayingTitle()
            fun refreshTrackAvailability() {
                val hasAudio = exo.currentTracks.groups.any { it.type == C.TRACK_TYPE_AUDIO && it.length > 0 }
                val hasText = exo.currentTracks.groups.any { it.type == C.TRACK_TYPE_TEXT && it.length > 0 }
                pv.findViewById<ImageButton>(R.id.nova_audio)?.apply {
                    isEnabled = hasAudio
                    alpha = if (hasAudio) 1f else 0.42f
                }
                pv.findViewById<ImageButton>(R.id.nova_subtitles)?.apply {
                    isEnabled = hasText
                    alpha = if (hasText) 1f else 0.42f
                    contentDescription = if (hasText) "Subtitles available" else "No subtitles in this stream"
                }
            }
            refreshTrackAvailability()
            exo.addListener(object : Player.Listener {
                override fun onTracksChanged(tracks: Tracks) {
                    refreshTrackAvailability()
                    val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
                    val selectedVideo = videoGroups.firstOrNull { it.isSelected }
                    val videoFormat = selectedVideo?.let { group ->
                        (0 until group.length).firstNotNullOfOrNull { index ->
                            if (group.isTrackSelected(index)) group.getTrackFormat(index) else null
                        }
                    }
                    status.text = when {
                        videoGroups.isEmpty() -> "Tracks loaded: no video track detected. Audio/manifest may load, but no picture stream was found."
                        videoFormat != null -> "Video track detected: ${videoFormat.width}×${videoFormat.height} • ${videoFormat.sampleMimeType ?: videoFormat.codecs ?: "codec unknown"} • selected"
                        else -> "Video track detected but not selected/decodable yet. Checking renderer…"
                    }
                    android.util.Log.i("UniversalPlayerVideo", "videoGroups=${videoGroups.size}, selected=${selectedVideo != null}, format=${videoFormat?.sampleMimeType}, size=${videoFormat?.width}x${videoFormat?.height}")
                }
                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    status.text = "Video output: ${videoSize.width}×${videoSize.height} • stream decoded"
                    android.util.Log.i("UniversalPlayerVideo", "videoSize=${videoSize.width}x${videoSize.height}, pixelRatio=${videoSize.pixelWidthHeightRatio}")
                    updatePictureInPictureParams()
                }
                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    refreshNowPlayingTitle(mediaMetadata.title)
                }
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    refreshPlayPauseIcon()
                    updatePictureInPictureParams()
                }
                override fun onPlaybackStateChanged(state: Int) {
                    refreshPlayPauseIcon()
                    updatePictureInPictureParams()
                    status.text = when (state) {
                        Player.STATE_BUFFERING -> "Buffering media… waiting for video/audio data."
                        Player.STATE_READY -> {
                            val hasVideo = exo.currentTracks.groups.any { it.type == C.TRACK_TYPE_VIDEO && it.length > 0 }
                            if (hasVideo) "Player ready • video track present; waiting for first rendered frame."
                            else "Player ready, but no video track is available in this stream."
                        }
                        Player.STATE_ENDED -> "Playback ended."
                        Player.STATE_IDLE -> "Player idle."
                        else -> status.text.ifBlank { "Player state changed." }
                    }
                }
                override fun onPlayerError(error: PlaybackException) {
                    if (incomingDrmInfo == null && manifestDrmInfo?.isEncrypted == true && selectedLicenseUrl.isNullOrBlank()) {
                        val drmName = when (selectedDrmUuid) {
                            C.WIDEVINE_UUID -> "Widevine"
                            C.CLEARKEY_UUID -> "ClearKey"
                            else -> "unknown CENC DRM"
                        }
                        status.text = "Encrypted DASH ($drmName) मिला, लेकिन MPD में अधिकृत DRM License URL नहीं मिला। इस स्ट्रीम के provider का license endpoint/authorization जरूरी है।"
                        return
                    }
                    val httpError = generateSequence<Throwable>(error) { it.cause }
                        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()
                    status.text = if (httpError != null) {
                        "HTTP ${httpError.responseCode}: ${httpError.message.orEmpty()}. Server ने stream request reject की। URL, access permission और required headers जाँचें।"
                    } else {
                        "Playback error: ${error.errorCodeName} — ${error.message.orEmpty()}"
                    }
                }
            })
            status.text = "Loading media…"
            status.visibility = if (isVideoMedia) View.GONE else View.VISIBLE
            playerContainer.visibility = if (isVideoMedia) View.VISIBLE else View.GONE
            if (isVideoMedia) {
                // Video selections can happen deep in a provider/playlist list. Bring the
                // embedded player into view automatically instead of making the user scroll
                // back to the top to find the playback surface.
                rootScroll.post {
                    // Playback can be started from a section screen or while the player is
                    // being moved into/out of fullscreen. The posted scroll callback may run
                    // after playerContainer has been re-parented and is no longer a child of
                    // rootScroll. Calling offsetDescendantRectToMyCoords in that state throws
                    // IllegalArgumentException and crashes the app.
                    if (!isFinishing &&
                        !isDestroyed &&
                        rootScroll.isAttachedToWindow &&
                        playerContainer.isAttachedToWindow &&
                        playerContainer.visibility == View.VISIBLE &&
                        isDescendantOf(playerContainer, rootScroll)
                    ) {
                        val playerBounds = Rect()
                        playerContainer.getDrawingRect(playerBounds)
                        rootScroll.offsetDescendantRectToMyCoords(playerContainer, playerBounds)
                        rootScroll.smoothScrollTo(0, playerBounds.top.coerceAtLeast(0))
                    }
                }
            }
            findViewById<TextView>(R.id.player_section_title)?.visibility = if (isVideoMedia) View.VISIBLE else View.GONE
            exo.setMediaItem(item); exo.prepare(); exo.playWhenReady = true
            // Start video in the embedded player area on Home/IPTV.
            // Fullscreen is entered only when the user explicitly taps the fullscreen control.
            pv.hideController()
            updatePictureInPictureParams()
        }
    }

    private fun copyCurrentPlaybackLink() {
        val uri = currentPlaybackUri
        if (uri == null) {
            Toast.makeText(this, "अभी कोई वीडियो लिंक उपलब्ध नहीं है।", Toast.LENGTH_SHORT).show()
            return
        }
        if (uri.scheme !in listOf("http", "https")) {
            Toast.makeText(this, "इस मीडिया का reusable internet URL उपलब्ध नहीं है।", Toast.LENGTH_LONG).show()
            return
        }
        val payload = JSONObject()
            .put("version", 1)
            .put("url", uri.toString())
            .put("mimeType", currentPlaybackMime)
            .put("headers", JSONObject(currentPlaybackHeaders))
            .put("drm", currentPlaybackDrmPackage)
            .put("clearKey", currentPlaybackClearKey)
        val clipboardText = "NOVA_PLAYBACK_V1:" + payload.toString()
        val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("MultiPlayer playback package", clipboardText))
        val details = buildList {
            add("Video URL")
            if (currentPlaybackHeaders.isNotEmpty()) add("request headers")
            if (currentPlaybackDrmPackage != null) add("DRM configuration")
            if (currentPlaybackClearKey != null) add("ClearKey configuration")
        }.joinToString(", ")
        Toast.makeText(this, "Playback package कॉपी हुआ: $details", Toast.LENGTH_LONG).show()
    }

    private fun savePlayingLink() {
        val uri = currentPlaybackUri
        if (uri == null) {
            Toast.makeText(this, "कोई मीडिया अभी प्ले नहीं हो रहा।", Toast.LENGTH_SHORT).show()
            return
        }
        if (uri.scheme !in listOf("http", "https")) {
            Toast.makeText(this, "अभी केवल online stream links सेव किए जा सकते हैं।", Toast.LENGTH_LONG).show()
            return
        }
        val pathName = Uri.decode(uri.lastPathSegment.orEmpty())
            .substringBefore('?').substringBeforeLast('.').replace('_', ' ').replace('-', ' ').trim()
        val suggestedTitle = pathName.takeIf { it.isNotBlank() } ?: "Saved Stream"
        val hint = (uri.toString() + " " + suggestedTitle).lowercase()
        val categories = listOf("Live Sports", "Movies", "Series", "Videos", "IPTV")
        val suggestedCategory = when {
            listOf("cricket", "football", "soccer", "sports", "match", "live", "ipl", "t20").any { hint.contains(it) } -> "Live Sports"
            listOf("series", "season", "episode", "s01", "e01").any { hint.contains(it) } -> "Series"
            listOf("movie", "film", "cinema").any { hint.contains(it) } -> "Movies"
            else -> "Videos"
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(28, 8, 28, 0)
        }
        val titleInput = EditText(this).apply {
            setText(suggestedTitle)
            setHint("नाम लिखें")
            setSingleLine(true)
        }
        val category = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, categories)
            setSelection(categories.indexOf(suggestedCategory))
        }
        box.addView(TextView(this).apply { text = "इस लिंक का नाम"; textSize = 13f })
        box.addView(titleInput)
        box.addView(TextView(this).apply { text = "किस फोल्डर में सेव करें?"; textSize = 13f; setPadding(0, 12, 0, 4) })
        box.addView(category)
        AlertDialog.Builder(this).setTitle("Save to My Library").setView(box)
            .setPositiveButton("SAVE", null).setNegativeButton("CANCEL", null).create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val title = titleInput.text.toString().trim()
                        if (title.isBlank()) {
                            titleInput.error = "नाम लिखें"
                            return@setOnClickListener
                        }
                        val selected = categories[category.selectedItemPosition]
                        addLibraryEntry(LibraryEntry(title, uri.toString(), selected, false))
                        Toast.makeText(this, "$title — $selected में सेव हो गया", Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                    }
                }
                dialog.show()
            }
    }

    private fun copyPlayingLink() {
        val uri = currentPlaybackUri
        if (uri == null) {
            Toast.makeText(this, "कोई मीडिया अभी प्ले नहीं हो रहा।", Toast.LENGTH_SHORT).show()
            return
        }
        if (uri.scheme !in listOf("http", "https")) {
            AlertDialog.Builder(this)
                .setTitle("Original link उपलब्ध नहीं")
                .setMessage("इस ऐप को स्रोत से केवल ${uri.scheme ?: "unknown"} URI मिला है। यह लोकल/शेयर किया गया फाइल संदर्भ है, मूल इंटरनेट स्ट्रीम URL नहीं।")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("Playing stream URL", uri.toString()))
        Toast.makeText(this, "Playing link copied", Toast.LENGTH_LONG).show()
    }

    private var isExternalPlayerOnly = false

    private fun setPlayerOnlyVisible(visible: Boolean) {
        isExternalPlayerOnly = visible
        for (index in 0 until rootContent.childCount) {
            val child = rootContent.getChildAt(index)
            // Keep playback diagnostics visible in player-only mode. Hiding this view
            // made catalog playback appear to have a permanently blank Status field.
            child.visibility = if (visible || child.id == R.id.player_container || child.id == R.id.status_text) View.VISIBLE else View.GONE
        }
        if (!visible) {
            rootScroll.visibility = View.VISIBLE
            playerContainer.visibility = View.VISIBLE
        }
    }

    private fun enterFullscreen() {
        if (isFullscreen) return
        // Close the URL keyboard/IME before switching orientation and hiding system bars.
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        currentFocus?.let { focused ->
            imm.hideSoftInputFromWindow(focused.windowToken, 0)
            focused.clearFocus()
        }
        url.clearFocus()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        isFullscreen = true
        bottomNavigation.visibility = View.GONE
        // The app-level bottom navigation is a sibling overlay of rootScroll, so hiding
        // the browsing page alone leaves the category bar over the video in landscape.
        bottomNavigation.visibility = View.GONE
        findViewById<View>(R.id.start_io_banner_container)?.visibility = View.GONE
        savedRootContentPadding = intArrayOf(rootContent.paddingLeft, rootContent.paddingTop, rootContent.paddingRight, rootContent.paddingBottom)
        savedRootScrollPadding = intArrayOf(rootScroll.paddingLeft, rootScroll.paddingTop, rootScroll.paddingRight, rootScroll.paddingBottom)
        rootScroll.scrollTo(0, 0)
        rootScroll.visibility = View.GONE
        // Detach the video surface from the scrolling home page. This guarantees
        // fullscreen uses the actual window bounds, not the 230dp home tile.
        fullscreenOriginalParent = playerContainer.parent as? android.view.ViewGroup
        fullscreenOriginalIndex = fullscreenOriginalParent?.indexOfChild(playerContainer) ?: -1
        fullscreenOriginalLayoutParams = playerContainer.layoutParams
        fullscreenOriginalParent?.removeView(playerContainer)
        rootFrame.addView(playerContainer, FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        ))
        pv.layoutParams = FrameLayout.LayoutParams(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT
        )
        playerContainer.scaleX = 1f
        playerContainer.scaleY = 1f
        videoZoom = 1f
        fullscreenOriginalResizeMode = pv.resizeMode
        pv.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
        // Follow the device sensor in both directions while immersive fullscreen is active.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR
        val keepAwake = getSharedPreferences(PlayerSettingsActivity.PREFS, MODE_PRIVATE)
            .getString("keep_awake", "on") == "on"
        if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        androidx.core.view.ViewCompat.requestApplyInsets(rootScroll)
        playerContainer.requestLayout()
    }

    private fun exitFullscreen() {
        if (!isFullscreen) return
        isFullscreen = false
        bottomNavigation.visibility = View.VISIBLE
        findViewById<View>(R.id.start_io_banner_container)?.visibility = View.VISIBLE
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        val keepAwake = getSharedPreferences(PlayerSettingsActivity.PREFS, MODE_PRIVATE)
            .getString("keep_awake", "on") == "on"
        if (keepAwake) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        (playerContainer.parent as? android.view.ViewGroup)?.removeView(playerContainer)
        fullscreenOriginalParent?.let { parent ->
            val index = fullscreenOriginalIndex.coerceIn(0, parent.childCount)
            parent.addView(playerContainer, index, fullscreenOriginalLayoutParams)
        }
        fullscreenOriginalParent = null
        fullscreenOriginalIndex = -1
        fullscreenOriginalLayoutParams = null
        fullscreenOriginalResizeMode?.let { pv.resizeMode = it }
        fullscreenOriginalResizeMode = null
        rootScroll.visibility = View.VISIBLE
        savedRootContentPadding?.let { rootContent.setPadding(it[0], it[1], it[2], it[3]) }
        savedRootContentPadding = null
        savedRootScrollPadding?.let { rootScroll.setPadding(it[0], it[1], it[2], it[3]) }
        savedRootScrollPadding = null
        rootContent.requestLayout()
        playerContainer.requestLayout()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && isFullscreen && !isInPictureInPictureMode) {
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (isInPictureInPictureMode) return
        if (newConfig.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
            if (!isFullscreen) enterFullscreen()
        } else if (newConfig.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT) {
            if (isFullscreen) exitFullscreen()
        }
    }

    /**
     * Playback is a temporary full-screen task, not a destination in the app's
     * browsing stack. Closing it always tears down the player and restores Home.
     */
    private fun returnToHomeAndClosePlayer() {
        synchronized(this) { playbackRequestGeneration++ }
        movieAdHandler.removeCallbacks(movieAdTick)
        resetMovieMidRollTimer(false)
        player?.let { exo ->
            exo.playWhenReady = false
            exo.stop()
            exo.clearMediaItems()
            exo.release()
        }
        player = null
        pv.player = null
        // Restore the Home hierarchy first. closeIptvScreen() makes its children
        // visible while reattaching rootScroll, so player visibility must be finalized
        // after that restoration or the released PlayerView reappears as a black tile.
        if (isIptvScreen) closeIptvScreen()
        closeIndependentCatalogScreen()
        activeBottomSection = "Home"
        updateBottomNavigationSelection()
        playerContainer.visibility = View.GONE
        findViewById<TextView>(R.id.player_section_title)?.visibility = View.GONE
        backgroundAudioOnly = false
        playerControlsLocked = false
        isExternalPlayerOnly = false
        rootScroll.visibility = View.VISIBLE
        rootScroll.post { rootScroll.scrollTo(0, 0) }
        status.visibility = View.VISIBLE
        status.text = "Ready"
        setIntent(android.content.Intent(this, MainActivity::class.java).apply {
            action = android.content.Intent.ACTION_MAIN
        })
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (homeSearchPanel != null) { closeHomeInlineSearch(); return }
        when {
            // One Back closes playback completely, even if it was launched from IPTV.
            isFullscreen -> {
                exitFullscreen()
                returnToHomeAndClosePlayer()
            }
            playerContainer.visibility == View.VISIBLE && (player?.mediaItemCount ?: 0) > 0 ->
                returnToHomeAndClosePlayer()
            isExternalPlayerOnly -> returnToHomeAndClosePlayer()
            isIptvScreen -> {
                closeIptvScreen()
                activeBottomSection = "Home"
                updateBottomNavigationSelection()
            }
            sectionScreenContainer != null -> openBottomSection("Home")
            else -> super.onBackPressed()
        }
    }


    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Home/background gesture is the PiP entry point; no separate on-screen MINI control.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            player?.let { it.playWhenReady && (it.playbackState == Player.STATE_READY || it.playbackState == Player.STATE_BUFFERING) } == true) {
            enterMiniPlayer()
        }
    }
    private fun viewContainsPlayer(view: View): Boolean {
        if (view === playerContainer) return true
        val group = view as? android.view.ViewGroup ?: return false
        for (i in 0 until group.childCount) {
            if (viewContainsPlayer(group.getChildAt(i))) return true
        }
        return false
    }

    private fun saveAndHideNonPlayerViews(group: android.view.ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (viewContainsPlayer(child)) {
                (child as? android.view.ViewGroup)?.let { saveAndHideNonPlayerViews(it) }
            } else {
                if (!pipVisibilityState.containsKey(child)) pipVisibilityState[child] = child.visibility
                child.visibility = View.GONE
            }
        }
    }

    private fun resizePlayerAncestorsForPip() {
        var current: View? = playerContainer
        while (current != null && current !== rootFrame) {
            val view = current
            val lp = view.layoutParams
            if (lp != null) {
                if (!pipSizeState.containsKey(view)) pipSizeState[view] = lp.width to lp.height
                lp.width = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                view.layoutParams = lp
            }
            current = (view.parent as? View)
        }
    }

    private fun restoreViewsAfterPip() {
        pipVisibilityState.forEach { (view, visibility) -> view.visibility = visibility }
        pipVisibilityState.clear()
        pipSizeState.forEach { (view, size) ->
            view.layoutParams?.let { lp ->
                lp.width = size.first
                lp.height = size.second
                view.layoutParams = lp
            }
        }
        pipSizeState.clear()
        pipRootContentPadding?.let { p -> rootContent.setPadding(p[0], p[1], p[2], p[3]) }
        pipRootContentPadding = null
        rootFrame.setBackgroundColor(0xFF101114.toInt())
        rootContent.setBackgroundColor(0xFF101114.toInt())
        pv.useController = true
        rootFrame.requestLayout()
        playerContainer.requestLayout()
        pv.requestLayout()
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        pipRequestInProgress = false
        if (inPip) {
            // Critical: never detach/re-parent PlayerView or its TextureView surface.
            // Hide every sibling view while preserving the original player/surface hierarchy.
            pipRootContentPadding = intArrayOf(rootContent.paddingLeft, rootContent.paddingTop, rootContent.paddingRight, rootContent.paddingBottom)
            rootContent.setPadding(0, 0, 0, 0)
            rootFrame.setBackgroundColor(android.graphics.Color.BLACK)
            rootContent.setBackgroundColor(android.graphics.Color.BLACK)
            saveAndHideNonPlayerViews(rootFrame)
            resizePlayerAncestorsForPip()
            playerContainer.visibility = View.VISIBLE
            pv.visibility = View.VISIBLE
            pv.useController = false
            pv.hideController()
            pv.setKeepContentOnPlayerReset(true)
            pv.requestLayout()
            playerContainer.requestLayout()
            rootFrame.requestLayout()
        } else {
            restoreViewsAfterPip()
        }
    }

    override fun onStop() {
        // Do not stop ExoPlayer here: moving the PiP task to the background
        // for audio-only playback also triggers onStop(). The player is released
        // in onDestroy when Android actually finishes the activity (for example,
        // when the user dismisses the PiP window with the system X).
        super.onStop()
    }
    override fun onDestroy() { homeHeroTick?.let { homeHeroHandler.removeCallbacks(it) }; movieAdHandler.removeCallbacks(movieAdTick); pv.player = null; player?.release(); player = null; super.onDestroy() }

    companion object {
        private const val ACTION_PIP_CLOSE = "com.manutech.universalstreamplayer.PIP_CLOSE"
    }
}
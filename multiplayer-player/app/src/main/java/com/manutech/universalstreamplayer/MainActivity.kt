// Build trigger: compile the repaired 1.10.63 IPTV external-share return flow.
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
import com.lagradost.cloudstream3.AnimeLoadResponse
import com.lagradost.cloudstream3.LiveStreamLoadResponse
import com.lagradost.cloudstream3.MovieLoadResponse
import com.lagradost.cloudstream3.TvSeriesLoadResponse
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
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
    private lateinit var playerContainer: FrameLayout
    private val cloudStreamCatalog by lazy { CloudStreamExtensionCatalog(applicationContext) }
    private val cloudStreamRuntime by lazy { CloudStreamPluginRuntime(applicationContext) }
    private val extensionScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var isCloudStreamPlayback = false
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
        rootContent = findViewById(R.id.root_content)
        showBrandSplash()
        rootScroll = findViewById(R.id.root_scroll)
        // Reserve a true non-interactive safe area above Android Back/Home navigation.
        // Keep the final home-screen controls scrollable but never underneath system buttons.
        rootScroll.clipToPadding = false
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { view, insets ->
            if (isFullscreen) view.setPadding(0, 0, 0, 0) else {
                val navBottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                val safeBottom = navBottom + (32 * resources.displayMetrics.density).toInt()
                view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, safeBottom)
            }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(rootScroll)
        playerContainer = findViewById(R.id.player_container)
        playerContainer.visibility = View.GONE
        pv = findViewById(R.id.player_view)
        setupInlineContentSearch()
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
        refreshRemoteMediaCatalog()
        // Stream health is checked centrally against online source playlists, never against phone library entries.
        // Stop any older periodic refresh previously scheduled by an installed version.
        androidx.work.WorkManager.getInstance(applicationContext).apply {
            cancelUniqueWork("nova_iptv_periodic_refresh")
            // Stop any periodic phone-library health checker left by an older APK.
            cancelUniqueWork("universal_player_link_health_check")
        }
        findViewById<Button>(R.id.add_link_button).setOnClickListener { showAddLinkDialog() }
        findViewById<Button>(R.id.import_playlist_button).setOnClickListener {
            playlistPicker.launch(arrayOf("audio/x-mpegurl","application/vnd.apple.mpegurl","application/x-mpegURL","text/plain","*/*"))
        }
        findViewById<Button>(R.id.import_file_button).setOnClickListener {
            mediaPicker.launch(arrayOf("video/*","audio/*"))
        }
        findViewById<Button>(R.id.live_sports_button).setOnClickListener {
            status.text = "Live TV & Sports कैटलॉग लोड हो रहा है…"
            refreshRemoteMediaCatalog {
                status.text = "Live TV & Sports तैयार है।"
                showRemoteMediaGrid("Live TV & Sports")
                showStartIoInterstitial()
            }
        }
        findViewById<Button>(R.id.movies_button).setOnClickListener { showMediaCategories(); showStartIoInterstitial() }
        findViewById<Button>(R.id.iptv_button).setOnClickListener { showIptvCategories(); showStartIoInterstitial() }
        findViewById<Button>(R.id.drm_button).setOnClickListener { showDrmSettings() }
        findViewById<ImageButton>(R.id.home_menu_button).setOnClickListener { showAppDrawer() }
        handleIncomingVideoIntent(intent)
        // The app reads only the centrally verified online IPTV catalog.
        checkOnlineCatalogUpdates()
        findViewById<Button>(R.id.provider_search_button)?.setOnClickListener { performProviderSearch() }
        extensionScope.launch {
            runCatching { cloudStreamRuntime.loadInstalledExtensions() }
                .onFailure { android.util.Log.e("MultiPlayerExtensions", "Could not restore installed providers", it) }
            renderProviderHome()
        }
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

    // Playback-linked HLS monitor. It keeps running when the diagnostics dialog is closed.
    private val hlsDiagnosticHandler = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var hlsDiagnosticGeneration = 0
    private var hlsDiagnosticDialog: AlertDialog? = null
    private var hlsDiagnosticOutput: TextView? = null
    private var hlsDiagnosticPolls = 0
    private var hlsDiagnosticLastResult = "लाइव स्ट्रीम मॉनिटर playback शुरू होने की प्रतीक्षा में है।"
    private var hlsAdBreakActive = false
    private var hlsLastAdSignal = ""
    private val diagnosticEvents = java.util.concurrent.CopyOnWriteArrayList<String>()
    private var diagnosticSessionStartedAt = 0L
    private var diagnosticLastFormat = "Unknown"
    private var diagnosticLastHost = "Unknown"
    private var diagnosticLastError = ""
    private val hlsDiagnosticInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
    private val hlsDiagnosticPoll = object : Runnable {
        override fun run() {
            val generation = hlsDiagnosticGeneration
            val target = currentPlaybackUri
            val exo = player
            val activePlayback = exo != null && exo.playWhenReady &&
                exo.playbackState != Player.STATE_IDLE && exo.playbackState != Player.STATE_ENDED
            if (target == null || !activePlayback) {
                hlsDiagnosticHandler.postDelayed(this, 12000L)
                return
            }
            if (hlsDiagnosticInFlight.compareAndSet(false, true)) {
                val headers = currentPlaybackHeaders.toMap()
                Thread {
                    val result = try { inspectHlsAdMarkers(target, headers) }
                    finally { hlsDiagnosticInFlight.set(false) }
                    runOnUiThread {
                        if (generation != hlsDiagnosticGeneration || isFinishing || isDestroyed) return@runOnUiThread
                        hlsDiagnosticPolls++
                        hlsDiagnosticLastResult = result.first
                        val markers = result.second
                        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                        diagnosticEvents.add("[$stamp] Poll $hlsDiagnosticPolls: ${result.first.replace('\n', ' ')}")
                        markers.forEach { diagnosticEvents.add("[$stamp] SIGNAL: $it") }
                        while (diagnosticEvents.size > 250) diagnosticEvents.removeAt(0)
                        val cueOut = markers.firstOrNull { it.startsWith("CUE-OUT") }
                        val cueIn = markers.any { it.startsWith("CUE-IN") }
                        val scteSignal = markers.firstOrNull { it.startsWith("SCTE-35") || it.startsWith("DATERANGE") }
                        if (cueIn) {
                            hlsAdBreakActive = false
                            hlsLastAdSignal = ""
                        } else if (cueOut != null || scteSignal != null) {
                            val signal = cueOut ?: scteSignal.orEmpty()
                            if (!hlsAdBreakActive || signal != hlsLastAdSignal) {
                                hlsAdBreakActive = true
                                hlsLastAdSignal = signal
                                Toast.makeText(this@MainActivity, "HLS ad-break संकेत मिला।", Toast.LENGTH_LONG).show()
                            }
                        }
                        hlsDiagnosticOutput?.text =
                            "HLS background monitor: चालू\nPlayback polls: $hlsDiagnosticPolls\nAd-break signal: " +
                            (if (hlsAdBreakActive) "संकेत मिला" else "अभी कोई संकेत नहीं") +
                            "\n\n" + result.first +
                            "\n\nयह मॉनिटर Diagnostics डायलॉग बंद होने पर भी playback के दौरान चलता रहता है। App/player बंद या playback pause होने पर सक्रिय scan रुकता है। Stream में ad markers न हों तो विज्ञापन की पहचान संभव नहीं होगी। यह अभी केवल संकेत पहचानता है; विज्ञापन बदलता या अपना विज्ञापन insert नहीं करता।"
                    }
                }.start()
            }
            hlsDiagnosticHandler.postDelayed(this, 8000L)
        }
    }

    private data class HlsProbeDocument(val url: URL, val body: String, val contentType: String)

    private fun fetchHlsProbeDocument(url: URL, headers: Map<String, String>): HlsProbeDocument {
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 5000
            readTimeout = 5000
            instanceFollowRedirects = true
            requestMethod = "GET"
            headers.forEach { (key, value) -> setRequestProperty(key, value) }
            setRequestProperty("Accept", "application/vnd.apple.mpegurl, application/x-mpegURL, */*")
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val body = connection.inputStream.bufferedReader().use { it.readText().take(1_000_000) }
            HlsProbeDocument(connection.url, body, connection.contentType.orEmpty())
        } finally { connection.disconnect() }
    }

    private fun inspectHlsAdMarkers(uri: Uri, headers: Map<String, String>): Pair<String, Set<String>> {
        if (uri.scheme !in listOf("http", "https")) return "वर्तमान source HTTP(S) नहीं है।" to emptySet()
        if (uri.path.orEmpty().substringBefore('?').endsWith(".mpd", true)) return inspectDashAdSignals(uri, headers)
        return try {
            val root = fetchHlsProbeDocument(URL(uri.toString()), headers)
            if (!root.body.trimStart().startsWith("#EXTM3U") &&
                !root.contentType.contains("mpegurl", true) &&
                !root.url.path.orEmpty().contains(".m3u8", true)
            ) return "Source से HLS playlist नहीं मिली (content-type: " + root.contentType.ifBlank { "unknown" } + ")." to emptySet()

            val docs = linkedMapOf<String, HlsProbeDocument>()
            docs[root.url.toString()] = root
            val childUrls = linkedSetOf<URL>()
            var expectVariantUri = false
            root.body.lineSequence().map { it.trim() }.forEach { line ->
                if (line.isBlank()) return@forEach
                if (expectVariantUri && !line.startsWith("#")) {
                    try { childUrls.add(URL(root.url, line)) } catch (_: Exception) { }
                    expectVariantUri = false
                }
                if (line.startsWith("#EXT-X-STREAM-INF", true)) expectVariantUri = true
                if (line.startsWith("#EXT-X-MEDIA:", true) || line.startsWith("#EXT-X-I-FRAME-STREAM-INF:", true)) {
                    val match = Regex("URI=\"([^\"]+)\"", RegexOption.IGNORE_CASE).find(line)
                    match?.groupValues?.getOrNull(1)?.let {
                        try { childUrls.add(URL(root.url, it)) } catch (_: Exception) { }
                    }
                }
            }
            childUrls.take(8).forEach { child ->
                try {
                    val doc = fetchHlsProbeDocument(child, headers)
                    if (doc.body.trimStart().startsWith("#EXTM3U")) docs[doc.url.toString()] = doc
                } catch (e: Exception) {
                    docs[child.toString()] = HlsProbeDocument(child, "PROBE_ERROR:" + (e.message ?: e.javaClass.simpleName), "")
                }
            }

            val markers = linkedSetOf<String>()
            docs.values.forEach { doc ->
                if (doc.body.startsWith("PROBE_ERROR:")) {
                    markers.add("PROBE-ERROR [" + doc.url.host + "]: " + doc.body.removePrefix("PROBE_ERROR:").take(100))
                } else {
                    doc.body.lineSequence().map { it.trim() }.filter { it.startsWith("#") }.forEach { line ->
                        val upper = line.uppercase()
                        when {
                            upper.startsWith("#EXT-X-CUE-OUT") -> markers.add("CUE-OUT [" + doc.url.host + "]: " + line.take(260))
                            upper.startsWith("#EXT-X-CUE-IN") -> markers.add("CUE-IN [" + doc.url.host + "]: " + line.take(260))
                            upper.startsWith("#EXT-X-DATERANGE") && (upper.contains("SCTE35") || upper.contains("CLASS") || upper.contains("START-DATE")) ->
                                markers.add("DATERANGE [" + doc.url.host + "]: " + line.take(320))
                            upper.contains("SCTE35") -> markers.add("SCTE-35 [" + doc.url.host + "]: " + line.take(320))
                        }
                    }
                }
            }
            val summary = "इस poll में " + docs.size + " HLS playlists जाँची गईं (root + अधिकतम 8 child playlists)।"
            val details = if (markers.isEmpty()) "जाँची गई playlists में कोई ad marker नहीं मिला।" else markers.joinToString("\n")
            (summary + "\n" + details) to markers
        } catch (e: Exception) {
            ("HLS probe error: " + e.javaClass.simpleName + ": " + (e.message ?: "unknown")).take(300) to emptySet()
        }
    }

    private fun inspectDashAdSignals(uri: Uri, headers: Map<String, String>): Pair<String, Set<String>> {
        return try {
            val doc = fetchHlsProbeDocument(URL(uri.toString()), headers)
            val body = doc.body
            if (!body.contains("<MPD", true)) {
                return "DASH probe: response was not an MPD manifest (content-type: ${doc.contentType.ifBlank { "unknown" }})." to emptySet()
            }
            val markers = linkedSetOf<String>()
            val eventStreams = Regex("<EventStream\\b([^>]*)>([\\s\\S]*?)</EventStream>", RegexOption.IGNORE_CASE)
            eventStreams.findAll(body).forEach { match ->
                markers.add("DASH EventStream: ${match.groupValues[1].take(400)}")
                Regex("<Event\\b([^>]*)>([\\s\\S]*?)</Event>", RegexOption.IGNORE_CASE).findAll(match.groupValues[2]).forEach { event ->
                    markers.add("DASH Event: ${(event.groupValues[1] + " " + event.groupValues[2]).take(500)}")
                }
            }
            Regex("scte[-_]?35|splice_insert|splice_info_section|adbreak|ad-break|advert", RegexOption.IGNORE_CASE)
                .findAll(body).take(40).forEach { hit ->
                    val from = (hit.range.first - 100).coerceAtLeast(0)
                    val to = (hit.range.last + 180).coerceAtMost(body.length)
                    markers.add("DASH ad/SCTE token: " + body.substring(from, to).replace(Regex("\\s+"), " ").take(320))
                }
            val count = eventStreams.findAll(body).count()
            val summary = "DASH MPD जाँचा गया। HTTP response सफल; content-type: ${doc.contentType.ifBlank { "unknown" }}. EventStream count: $count."
            val details = if (markers.isEmpty()) "MPD में कोई पहचाना हुआ EventStream / SCTE-35 / ad marker नहीं मिला।" else markers.joinToString("\n")
            (summary + "\n" + details) to markers
        } catch (e: Exception) {
            val message = "DASH probe error: ${e.javaClass.simpleName}: ${e.message ?: "unknown"}".take(300)
            message to setOf("PROBE-ERROR: $message")
        }
    }

    private fun startHlsBackgroundMonitor() {
        hlsDiagnosticGeneration++
        hlsDiagnosticHandler.removeCallbacks(hlsDiagnosticPoll)
        hlsDiagnosticPolls = 0
        hlsAdBreakActive = false
        hlsLastAdSignal = ""
        diagnosticEvents.clear()
        diagnosticSessionStartedAt = System.currentTimeMillis()
        diagnosticLastFormat = when {
            currentPlaybackUri?.path.orEmpty().contains(".m3u8", true) -> "HLS"
            currentPlaybackUri?.path.orEmpty().contains(".mpd", true) -> "DASH"
            else -> "Other / extension-detected"
        }
        diagnosticLastHost = currentPlaybackUri?.host ?: currentPlaybackUri?.scheme ?: "Local media"
        diagnosticLastError = ""
        hlsDiagnosticLastResult = "Live stream diagnostic session शुरू हुआ। Playback के दौरान background scan जारी रहेगा।"
        diagnosticEvents.add("[Session] Format=$diagnosticLastFormat Host=$diagnosticLastHost")
        hlsDiagnosticHandler.post(hlsDiagnosticPoll)
    }

    private fun buildDiagnosticFinalReport(): String {
        val duration = if (diagnosticSessionStartedAt > 0L)
            ((System.currentTimeMillis() - diagnosticSessionStartedAt) / 1000L) else 0L
        return buildString {
            appendLine("MULTIPLAYER LIVE STREAM DIAGNOSTIC REPORT")
            appendLine("Session duration: ${duration}s")
            appendLine("Stream format: $diagnosticLastFormat")
            appendLine("Host: $diagnosticLastHost")
            appendLine("Playback polls: $hlsDiagnosticPolls")
            appendLine("Ad-break currently active: $hlsAdBreakActive")
            appendLine("Last error: ${diagnosticLastError.ifBlank { "None" }}")
            appendLine()
            appendLine("START.IO BANNER")
            appendLine("State: $startIoBannerLastState")
            appendLine("Load success callbacks: $startIoBannerReceiveCount")
            appendLine("Load failure callbacks: $startIoBannerFailureCount")
            appendLine("Impressions: $startIoBannerImpressionCount")
            appendLine("Clicks: $startIoBannerClickCount")
            appendLine("Last event: $startIoBannerLastEvent")
            appendLine()
            appendLine("START.IO INTERSTITIAL")
            appendLine("State: $startIoInterstitialLastState")
            appendLine("Load requests: $startIoInterstitialLoadCount")
            appendLine("Show requests: $startIoInterstitialShowCount")
            appendLine("Displayed callbacks: $startIoInterstitialDisplayedCount")
            appendLine("Not displayed callbacks: $startIoInterstitialNotDisplayedCount")
            appendLine("Loading: $startIoInterstitialLoading")
            appendLine("Ready: $startIoInterstitialReady")
            appendLine("Last failure: ${startIoInterstitialLastFailure.ifBlank { "None reported by SDK" }}")
            appendLine()
            appendLine("START.IO VIDEO PRE-ROLL")
            appendLine("SDK app id configured: 211255189")
            appendLine("Load state: $startIoPreRollLastState")
            appendLine("Load requests: $startIoPreRollLoadCount")
            appendLine("Show requests: $startIoPreRollShowCount")
            appendLine("Displayed callbacks: $startIoPreRollDisplayedCount")
            appendLine("Not displayed callbacks: $startIoPreRollNotDisplayedCount")
            appendLine("Skipped (not ready): $startIoPreRollSkippedCount")
            appendLine("Loading: $startIoPreRollLoading")
            appendLine("Ready: $startIoPreRollReady")
            appendLine("Last load/show failure: ${startIoPreRollLastFailure.ifBlank { "None reported by SDK" }}")
            appendLine()
            appendLine("AD EVENT LOG")
            adDiagnosticEvents.forEach { appendLine(it) }
            appendLine()
            appendLine("STREAM EVENT LOG (latest 250 entries)")
            diagnosticEvents.forEach { appendLine(it) }
            appendLine()
            appendLine("LIMITATION: Signals are only detectable when exposed by the stream/manifest. This report does not infer ads from video pixels or audio and does not replace broadcaster ads.")
        }
    }

    private fun showHlsDiagnostics() {
        if (currentPlaybackUri == null) {
            AlertDialog.Builder(this).setTitle("Stream Diagnostics")
                .setMessage("पहले MultiPlayer में live stream चलाएँ, फिर यहाँ diagnostics खोलें।")
                .setPositiveButton("OK", null).show()
            return
        }
        val output = TextView(this).apply {
            text = "Background monitor: चालू\nStream: $diagnosticLastFormat\nPlayback polls: $hlsDiagnosticPolls\n\n$hlsDiagnosticLastResult\n\nडायलॉग बंद करने के बाद भी playback चलते समय मॉनिटर जारी रहेगा। Final report में session के signals और errors मिलेंगे।"
            textSize = 14f
            setTextColor(0xFFE5EAF1.toInt())
            setPadding(20, 16, 20, 16)
        }
        val scroll = ScrollView(this).apply { addView(output) }
        val dialog = AlertDialog.Builder(this).setTitle("Live Stream Diagnostics")
            .setView(scroll)
            .setNeutralButton("FINAL REPORT") { _, _ ->
                val report = buildDiagnosticFinalReport()
                android.app.AlertDialog.Builder(this)
                    .setTitle("Diagnostic Final Report")
                    .setMessage(report)
                    .setPositiveButton("COPY REPORT") { _, _ ->
                        val clipboard = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                        clipboard.setPrimaryClip(android.content.ClipData.newPlainText("MultiPlayer diagnostic report", report))
                        Toast.makeText(this, "Final report copied.", Toast.LENGTH_LONG).show()
                    }
                    .setNegativeButton("CLOSE", null)
                    .show()
            }
            .setPositiveButton("Close", null).create()
        hlsDiagnosticOutput = output
        hlsDiagnosticDialog = dialog
        dialog.setOnDismissListener {
            hlsDiagnosticOutput = null
            hlsDiagnosticDialog = null
        }
        dialog.show()
    }

    private fun showAppDrawer() {
        val drawer = Dialog(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * resources.displayMetrics.density).toInt(), (28 * resources.displayMetrics.density).toInt(), (16 * resources.displayMetrics.density).toInt(), 16)
            setBackgroundColor(0xFF101B2B.toInt())
        }
        fun item(label: String, detail: String? = null, action: () -> Unit) {
            val block = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(12, 14, 12, 14)
                isClickable = true
                isFocusable = true
                setOnClickListener { drawer.dismiss(); action() }
            }
            block.addView(TextView(this).apply { text = label; textSize = 17f; setTextColor(0xFFFFFFFF.toInt()) })
            if (detail != null) block.addView(TextView(this).apply {
                text = detail; textSize = 12f; setTextColor(0xFF9EADBF.toInt()); setPadding(0, 4, 0, 0)
            })
            panel.addView(block)
            panel.addView(View(this).apply { setBackgroundColor(0xFF26364A.toInt()) }, LinearLayout.LayoutParams(-1, 1))
        }
        panel.addView(TextView(this).apply {
            text = "MULTIPLAYER"; textSize = 19f; setTextColor(0xFF21D18B.toInt()); setPadding(12, 0, 0, 20)
        })
        item("Home", "Back to the main screen") { rootScroll.smoothScrollTo(0, 0) }
        item("Extensions", "Add repositories, install and update CloudStream-compatible extensions") {
            showExtensionsScreen()
        }
        item("Providers", "Choose which installed providers appear on Home and in universal search") {
            showProviderManager()
        }
        item("Settings", "App language, audio, subtitles, downloads, storage and more") {
            startActivity(android.content.Intent(this, PlayerSettingsActivity::class.java))
        }
        item("App Updates & About", "App version, latest APK and update information") { showAboutScreen() }
        item("Stream Diagnostics", "Live HLS ad-marker detection test") { showHlsDiagnostics() }
        drawer.setContentView(panel)
        drawer.window?.let { window ->
            window.setBackgroundDrawableResource(android.R.color.transparent)
            window.setGravity(android.view.Gravity.START)
            window.setLayout((300 * resources.displayMetrics.density).toInt(), android.view.WindowManager.LayoutParams.MATCH_PARENT)
        }
        drawer.show()
        drawer.window?.setLayout((300 * resources.displayMetrics.density).toInt(), android.view.WindowManager.LayoutParams.MATCH_PARENT)
    }


    private fun showExtensionsScreen() {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(12), dp(18), dp(8))
        }
        fun action(label: String, detail: String, callback: () -> Unit) {
            panel.addView(Button(this).apply {
                text = label
                isAllCaps = false
                setOnClickListener { callback() }
            })
            panel.addView(TextView(this).apply {
                text = detail
                textSize = 11f
                setTextColor(0xFF9EA8B6.toInt())
                setPadding(dp(4), 0, dp(4), dp(8))
            })
        }
        action("ADD REPOSITORY", "Paste a CloudStream repository manifest URL") { promptAddCloudStreamRepository() }
        action("MANAGE REPOSITORIES", "View or remove added extension repositories") { showCloudStreamRepositories() }
        action("BROWSE EXTENSIONS", "Find available extensions from your added repositories") { browseCloudStreamExtensions() }
        action("INSTALLED EXTENSIONS", "View or remove installed extension packages") { showInstalledCloudStreamExtensions() }
        action("MANAGE PROVIDERS", "Enable or disable providers registered by installed extensions") { showProviderManager() }
        AlertDialog.Builder(this).setTitle("Extensions").setView(panel).setPositiveButton("CLOSE", null).show()
    }

    private fun promptAddCloudStreamRepository() {
        val input = EditText(this).apply {
            hint = "https://raw.githubusercontent.com/owner/repository/branch/repo.json"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setTextColor(0xFF101114.toInt())
        }
        AlertDialog.Builder(this)
            .setTitle("Add extension repository")
            .setMessage("Only add repositories you trust. Extensions are executable third-party code.")
            .setView(input)
            .setNegativeButton("CANCEL", null)
            .setPositiveButton("ADD", null)
            .create().also { dialog ->
                dialog.setOnShowListener {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                        val urlValue = input.text.toString().trim()
                        if (urlValue.isBlank()) {
                            input.error = "Repository URL is required"
                            return@setOnClickListener
                        }
                        dialog.dismiss()
                        extensionScope.launch {
                            runCatching { cloudStreamCatalog.addRepository(urlValue) }
                                .onSuccess {
                                    Toast.makeText(this@MainActivity, "Repository added: ${it.name}", Toast.LENGTH_LONG).show()
                                }
                                .onFailure {
                                    Toast.makeText(this@MainActivity, "Repository error: ${it.message}", Toast.LENGTH_LONG).show()
                                }
                        }
                    }
                }
                dialog.show()
            }
    }

    private fun showCloudStreamRepositories() {
        val urls = cloudStreamCatalog.repositoryUrls()
        if (urls.isEmpty()) {
            AlertDialog.Builder(this).setMessage("No repositories have been added.")
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Extension repositories")
            .setItems(urls.toTypedArray()) { _, index ->
                val selected = urls[index]
                AlertDialog.Builder(this)
                    .setTitle("Remove repository?")
                    .setMessage(selected + "\n\nInstalled extensions from this repository will remain installed.")
                    .setNegativeButton("CANCEL", null)
                    .setPositiveButton("REMOVE") { _, _ ->
                        cloudStreamCatalog.removeRepository(selected)
                        Toast.makeText(this, "Repository removed", Toast.LENGTH_SHORT).show()
                    }.show()
            }.show()
    }

    private fun browseCloudStreamExtensions() {
        extensionScope.launch {
            Toast.makeText(this@MainActivity, "Loading extension repositories…", Toast.LENGTH_SHORT).show()
            val available = runCatching { cloudStreamCatalog.availableExtensions() }
                .getOrElse {
                    Toast.makeText(this@MainActivity, "Could not load extensions: ${it.message}", Toast.LENGTH_LONG).show()
                    return@launch
                }
            if (available.isEmpty()) {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage("No extensions were found. Add a valid CloudStream repository first.")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val labels = available.map { extension ->
                val installedVersion = cloudStreamRuntime.installedVersion(extension.internalName)
                val state = when {
                    installedVersion == null -> "AVAILABLE"
                    extension.version == -1 || extension.version > installedVersion -> "UPDATE AVAILABLE • installed v$installedVersion"
                    else -> "INSTALLED • v$installedVersion"
                }
                "${extension.name}  •  v${extension.version}\n$state  •  ${extension.repositoryName}"
            }.toTypedArray()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Available extensions")
                .setItems(labels) { _, index ->
                    val selected = available[index]
                    val installedVersion = cloudStreamRuntime.installedVersion(selected.internalName)
                    if (installedVersion != null && selected.version != -1 && selected.version <= installedVersion) {
                        Toast.makeText(this@MainActivity, "${selected.name} is already installed at v$installedVersion", Toast.LENGTH_LONG).show()
                        return@setItems
                    }
                    val action = if (installedVersion == null) "INSTALL" else "UPDATE"
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("$action ${selected.name}?")
                        .setMessage("Repository: ${selected.repositoryName}\nAuthors: ${selected.authors.joinToString().ifBlank { "Not specified" }}\n\nThis extension contains executable code.")
                        .setNegativeButton("CANCEL", null)
                        .setPositiveButton(action) { _, _ ->
                            extensionScope.launch {
                                Toast.makeText(this@MainActivity, "$action ${selected.name}…", Toast.LENGTH_SHORT).show()
                                runCatching { cloudStreamRuntime.install(selected) }
                                    .onSuccess {
                                        Toast.makeText(this@MainActivity, "${selected.name} installed. Enable its provider in Providers.", Toast.LENGTH_LONG).show()
                                        renderProviderHome()
                                    }
                                    .onFailure {
                                        Toast.makeText(this@MainActivity, "Install failed: ${it.message}", Toast.LENGTH_LONG).show()
                                    }
                            }
                        }.show()
                }.show()
        }
    }

    private fun showInstalledCloudStreamExtensions() {
        val files = cloudStreamRuntime.installedPackageFiles()
        if (files.isEmpty()) {
            AlertDialog.Builder(this).setMessage("No CloudStream extensions are installed.")
                .setPositiveButton("OK", null).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Installed extensions")
            .setItems(files.map { it.nameWithoutExtension }.toTypedArray()) { _, index ->
                val file = files[index]
                AlertDialog.Builder(this)
                    .setTitle("Remove ${file.nameWithoutExtension}?")
                    .setMessage("This will unload its providers and remove the local extension package.")
                    .setNegativeButton("CANCEL", null)
                    .setPositiveButton("REMOVE") { _, _ ->
                        extensionScope.launch {
                            runCatching { cloudStreamRuntime.removeExtension(file) }
                                .onSuccess {
                                    Toast.makeText(this@MainActivity, "Extension removed", Toast.LENGTH_SHORT).show()
                                    renderProviderHome()
                                }
                                .onFailure {
                                    Toast.makeText(this@MainActivity, "Remove failed: ${it.message}", Toast.LENGTH_LONG).show()
                                }
                        }
                    }.show()
            }.show()
    }

    private fun showProviderManager() {
        extensionScope.launch {
            runCatching { cloudStreamRuntime.loadInstalledExtensions() }
            val providers = cloudStreamRuntime.providers()
            if (providers.isEmpty()) {
                AlertDialog.Builder(this@MainActivity)
                    .setMessage("No providers are loaded. Install an extension first.")
                    .setPositiveButton("OK", null).show()
                return@launch
            }
            val enabled = cloudStreamRuntime.enabledProviderNames()
            val selected = providers.map { it.name in enabled }.toBooleanArray()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Active providers")
                .setMultiChoiceItems(providers.map { it.name }.toTypedArray(), selected) { _, index, checked ->
                    selected[index] = checked
                }
                .setNegativeButton("CANCEL", null)
                .setPositiveButton("SAVE") { _, _ ->
                    providers.forEachIndexed { index, provider ->
                        runCatching { cloudStreamRuntime.setProviderEnabled(provider.name, selected[index]) }
                    }
                    renderProviderHome()
                }.show()
        }
    }

    private fun renderProviderHome() {
        val sectionContainer = findViewById<LinearLayout>(R.id.provider_home_sections) ?: return
        val searchPanel = findViewById<View>(R.id.provider_search_panel) ?: return
        val active = cloudStreamRuntime.activeProviders()
        searchPanel.visibility = if (active.isEmpty()) View.GONE else View.VISIBLE
        sectionContainer.visibility = if (active.isEmpty()) View.GONE else View.VISIBLE
        sectionContainer.removeAllViews()
        if (active.isEmpty()) return

        sectionContainer.addView(TextView(this).apply {
            text = "YOUR PROVIDERS"
            textSize = 15f
            setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(0, dp(14), 0, dp(8))
        })
        extensionScope.launch {
            val sections = cloudStreamRuntime.loadHomeSections()
            if (isFinishing || isDestroyed) return@launch
            sectionContainer.removeAllViews()
            if (sections.isEmpty()) {
                sectionContainer.addView(TextView(this@MainActivity).apply {
                    text = "Providers are active. Their home catalogues are currently empty or unavailable."
                    setTextColor(0xFF9EA8B6.toInt())
                    textSize = 12f
                    setPadding(0, dp(8), 0, dp(12))
                })
                return@launch
            }
            val providerHeaders = linkedMapOf<String, TextView>()
            val tabsScroll = HorizontalScrollView(this@MainActivity).apply {
                isHorizontalScrollBarEnabled = false
            }
            val tabs = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4), 0, dp(6))
            }
            sections.map { it.providerName }.distinct().forEach { providerName ->
                tabs.addView(Button(this@MainActivity).apply {
                    text = providerName
                    isAllCaps = false
                    setOnClickListener {
                        val target = providerHeaders[providerName] ?: return@setOnClickListener
                        rootScroll.smoothScrollTo(0, sectionContainer.top + target.top)
                    }
                })
            }
            tabsScroll.addView(tabs)
            sectionContainer.addView(tabsScroll)
            sections.forEach { section ->
                val header = TextView(this@MainActivity).apply {
                    text = "${section.providerName}  •  ${section.sectionName}"
                    textSize = 15f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    setPadding(0, dp(12), 0, dp(6))
                }
                if (section.providerName !in providerHeaders) providerHeaders[section.providerName] = header
                sectionContainer.addView(header)
                section.items.take(12).forEach { item ->
                    sectionContainer.addView(Button(this@MainActivity).apply {
                        text = item.name
                        isAllCaps = false
                        setOnClickListener {
                            showProviderDetails(CloudStreamSearchHit(section.providerName, item))
                        }
                    })
                }
            }
        }
    }

    private fun performProviderSearch() {
        val query = findViewById<EditText>(R.id.provider_search_input)?.text?.toString().orEmpty().trim()
        if (query.isBlank()) return
        val resultsView = findViewById<LinearLayout>(R.id.provider_search_results) ?: return
        resultsView.visibility = View.VISIBLE
        resultsView.removeAllViews()
        resultsView.addView(TextView(this).apply {
            text = "Searching active providers…"
            setTextColor(0xFF9EA8B6.toInt())
        })
        extensionScope.launch {
            val results = cloudStreamRuntime.searchAll(query)
            resultsView.removeAllViews()
            if (results.isEmpty()) {
                resultsView.addView(TextView(this@MainActivity).apply {
                    text = "No results found for “$query”."
                    setTextColor(0xFF9EA8B6.toInt())
                })
                return@launch
            }
            results.forEach { hit ->
                resultsView.addView(Button(this@MainActivity).apply {
                    text = "${hit.response.name}\n${hit.providerName}"
                    isAllCaps = false
                    setOnClickListener { showProviderDetails(hit) }
                })
            }
        }
    }

    private fun showProviderDetails(hit: CloudStreamSearchHit) {
        extensionScope.launch {
            val response = runCatching { cloudStreamRuntime.loadDetails(hit) }.getOrElse {
                Toast.makeText(this@MainActivity, "Could not load title: ${it.message}", Toast.LENGTH_LONG).show()
                return@launch
            } ?: return@launch
            val description = buildString {
                append(response.name)
                response.year?.let { append("  •  ").append(it) }
                response.plot?.takeIf { it.isNotBlank() }?.let { append("\n\n").append(it) }
                append("\n\nProvider: ").append(hit.providerName)
            }
            when (response) {
                is MovieLoadResponse -> AlertDialog.Builder(this@MainActivity)
                    .setTitle(response.name)
                    .setMessage(description)
                    .setNegativeButton("CLOSE", null)
                    .setPositiveButton("PLAY") { _, _ -> playProviderEpisode(hit.providerName, response.name, response.dataUrl) }
                    .show()
                is LiveStreamLoadResponse -> AlertDialog.Builder(this@MainActivity)
                    .setTitle(response.name)
                    .setMessage(description)
                    .setNegativeButton("CLOSE", null)
                    .setPositiveButton("PLAY") { _, _ -> playProviderEpisode(hit.providerName, response.name, response.dataUrl) }
                    .show()
                is TvSeriesLoadResponse -> {
                    val episodes = response.episodes
                    if (episodes.isEmpty()) {
                        AlertDialog.Builder(this@MainActivity).setTitle(response.name)
                            .setMessage(description + "\n\nNo episodes were returned by this provider.")
                            .setPositiveButton("CLOSE", null).show()
                    } else {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle(response.name)
                            .setMessage(description)
                            .setItems(episodes.mapIndexed { index, episode ->
                                "${episode.season?.let { "S${it} " } ?: ""}${episode.episode?.let { "E${it} " } ?: ""}${episode.name ?: "Episode ${index + 1}"}"
                            }.toTypedArray()) { _, index ->
                                val episode = episodes[index]
                                playProviderEpisode(hit.providerName, episode.name ?: response.name, episode.data)
                            }.show()
                    }
                }
                is AnimeLoadResponse -> {
                    val episodes = response.episodes.entries.flatMap { (dub, items) ->
                        items.map { dub to it }
                    }
                    if (episodes.isEmpty()) {
                        AlertDialog.Builder(this@MainActivity).setTitle(response.name)
                            .setMessage(description + "\n\nNo episodes were returned by this provider.")
                            .setPositiveButton("CLOSE", null).show()
                    } else {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle(response.name)
                            .setMessage(description)
                            .setItems(episodes.mapIndexed { index, pair ->
                                "${pair.first.name}  •  ${pair.second.name ?: "Episode ${index + 1}"}"
                            }.toTypedArray()) { _, index ->
                                val episode = episodes[index].second
                                playProviderEpisode(hit.providerName, episode.name ?: response.name, episode.data)
                            }.show()
                    }
                }
                else -> AlertDialog.Builder(this@MainActivity)
                    .setTitle(response.name)
                    .setMessage(description + "\n\nThis title type is not yet mapped to a playable episode format.")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun playProviderEpisode(providerName: String, title: String, data: String) {
        extensionScope.launch {
            val subtitles = mutableListOf<com.lagradost.cloudstream3.SubtitleFile>()
            val links = runCatching {
                cloudStreamRuntime.extractLinks(providerName, data) { subtitles.add(it) }
                    .filter { link ->
                        link.type.name !in setOf("TORRENT", "MAGNET") &&
                            Uri.parse(link.url).scheme in setOf("http", "https")
                    }
            }.getOrElse {
                Toast.makeText(this@MainActivity, "Source extraction failed: ${it.message}", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (links.isEmpty()) {
                Toast.makeText(this@MainActivity, "No playable sources were returned.", Toast.LENGTH_LONG).show()
                return@launch
            }
            val labels = links.map { link ->
                "${link.name}  •  ${if (link.quality > 0) "${link.quality}p" else "Auto"}"
            }.toTypedArray()
            AlertDialog.Builder(this@MainActivity)
                .setTitle("Choose source")
                .setItems(labels) { _, index ->
                    val link = links[index]
                    val headers = link.headers.toMutableMap()
                    if (link.referer.isNotBlank()) headers["Referer"] = link.referer
                    val mime = when (link.type.name) {
                        "M3U8" -> "application/x-mpegURL"
                        "DASH" -> "application/dash+xml"
                        else -> "video/mp4"
                    }
                    val drm = (link as? DrmExtractorLink)?.let { drmLink ->
                        runCatching {
                            IncomingDrmInfo(
                                uuid = UUID.fromString(drmLink.uuid.toString()),
                                licenseUrl = drmLink.licenseUrl,
                                kid = drmLink.kid,
                                key = drmLink.key,
                                kty = drmLink.kty,
                                keyRequestParameters = drmLink.keyRequestParameters,
                                licenseRequestHeaders = headers
                            )
                        }.getOrNull()
                    }
                    playerContainer.visibility = View.VISIBLE
                    setPlayerOnlyVisible(true)
                    isCloudStreamPlayback = true
                    play(
                        Uri.parse(link.url),
                        mime,
                        headers,
                        displayTitle = title,
                        incomingDrmInfo = drm,
                        isMovieContent = true,
                        externalSubtitles = subtitles
                    )
                }.show()
        }
    }

    private fun showAboutScreen() {
        val info = packageManager.getPackageInfo(packageName, 0)
        val installedVersion = info.versionName ?: "Unknown"
        val installedCode = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        val panel = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(28, 20, 28, 8) }
        panel.addView(TextView(this).apply { text = "MULTIPLAYER"; textSize = 20f; typeface = android.graphics.Typeface.DEFAULT_BOLD; setTextColor(android.graphics.Color.WHITE) })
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
                // Use GitHub Contents API instead of raw CDN, which served stale latest.json.
                val endpoint = "https://api.github.com/repos/BDM012395/unique-player/contents/multiplayer-latest.json?ref=multiplayer&nocache=" + System.currentTimeMillis()
                connection = (java.net.URL(endpoint).openConnection() as java.net.HttpURLConnection).apply {
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                    useCaches = false
                    connectTimeout = 15000
                    readTimeout = 20000
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    setRequestProperty("Cache-Control", "no-cache, no-store, max-age=0")
                    setRequestProperty("Pragma", "no-cache")
                    setRequestProperty("User-Agent", "UniversalPlayer-UpdateChecker")
                }
                val responseCode = connection.responseCode
                if (responseCode !in 200..299) {
                    throw java.io.IOException("Update server HTTP $responseCode")
                }
                val apiBody = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val apiResponse = JSONObject(apiBody)
                val encodedManifest = apiResponse.optString("content", "").replace("\\n", "").trim()
                if (encodedManifest.isBlank()) {
                    throw IllegalStateException("GitHub update manifest content is empty.")
                }
                val body = String(android.util.Base64.decode(encodedManifest, android.util.Base64.DEFAULT), Charsets.UTF_8)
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
            val fileName = "MultiPlayer-update-build-$expectedVersionCode.apk"
            val request = android.app.DownloadManager.Request(uri).apply {
                setTitle("MultiPlayer update")
                setDescription("Downloading signed MultiPlayer update…")
                setMimeType("application/vnd.android.package-archive")
                setNotificationVisibility(android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(false)
                setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS, fileName)
            }
            val manager = getSystemService(android.content.Context.DOWNLOAD_SERVICE) as android.app.DownloadManager
            val downloadId = manager.enqueue(request)
            button.isEnabled = false
            button.text = "DOWNLOADING…"
            statusView.text =
                "MultiPlayer update डाउनलोड शुरू हो गया है।\n\n" +
                "Chrome नहीं खुलेगा। Android Download Manager डाउनलोड को notification में दिखाएगा। " +
                "पूरा होने पर उसी notification पर टैप करके Install करें।\n\n" +
                "अगर notification हट जाए, तो फोन के Downloads folder में $fileName खोलें।"
            Toast.makeText(this, "MultiPlayer update डाउनलोड शुरू हुआ।", Toast.LENGTH_LONG).show()
            android.util.Log.i("MultiPlayerUpdate", "DownloadManager enqueued update id=$downloadId build=$expectedVersionCode")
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
        splash.addView(ImageView(this).apply { setImageResource(R.drawable.nova_logo); scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams(dpSplash(148), dpSplash(148)))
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
            progressTintList = android.content.res.ColorStateList.valueOf(0xFF21D18B.toInt())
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
            setBackgroundColor(0xFF0D1017.toInt())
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
            setBackgroundColor(0xFF171F2B.toInt())
        }
        header.addView(TextView(this).apply {
            text = "NOVA  •  LIVE TV"
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(-1)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(TextView(this).apply {
            text = "✕"
            textSize = 23f
            setTextColor(-1)
            setPadding(dp(12), dp(4), dp(4), dp(4))
            setOnClickListener { closeIptvScreen() }
        })
        screen.addView(header)
        screen.addView(playerContainer, LinearLayout.LayoutParams(-1, dp(230)))

        val categoryStrip = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            setBackgroundColor(0xFF171F2B.toInt())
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
                    setBackgroundColor(0xFF1B2635.toInt())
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
                        setBackgroundColor(0xFF2A3A50.toInt())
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
                        setTextColor(-1)
                        setBackgroundColor(0xFF2A3A50.toInt())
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
                    child.setTextColor(if (selected) 0xFF07150F.toInt() else -1)
                    child.setBackgroundColor(if (selected) 0xFF21D18B.toInt() else 0xFF293849.toInt())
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
                    setBackgroundColor(0xFF293849.toInt())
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
            setBackgroundColor(0xFF171F2B.toInt())
        }
        footer.addView(Button(this).apply {
            text = "MANAGE"
            setOnClickListener { showManageLibrary("IPTV"); showIptvCategories() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (entries.isNotEmpty()) screen.addView(footer)

        iptvScreenContainer = screen
        originalParent.addView(screen, android.view.ViewGroup.LayoutParams(-1, -1))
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
        val playbackConfigId: String = ""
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
                            item.optString("season").trim(),
                            item.optString("episode").trim(),
                            item.optString("episodeTitle").trim(),
                            item.optString("genre").trim(),
                            item.optString("director").trim(),
                            item.optString("cast").trim(),
                            item.optString("language").trim(),
                            mediaPlaybackValue(item, streamUrl),
                            item.optBoolean("playlist", false),
                            playbackConfigId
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
                        item.optString("season"), item.optString("episode"), item.optString("episodeTitle"),
                        item.optString("genre"), item.optString("director"), item.optString("cast"), item.optString("language"),
                        mediaPlaybackValue(item, stream), item.optBoolean("playlist", false), playbackConfigId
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
            setBackgroundColor(0xFF101722.toInt())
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
                setBackgroundColor(0xFF202B3A.toInt())
                isClickable = true
                isFocusable = true
            }
            card.addView(TextView(this).apply {
                text = symbol; textSize = 27f; setTextColor(0xFF21D18B.toInt())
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

    private fun showRemoteMediaGrid(category: String) {
        val catalogEntries = remoteMediaEntries.filter { it.category == category }
        // Merge the legacy online Live Sports playlist into the single Live TV & Sports destination.
        // Catalog-backed sports are already present above, so exclude their mirror library rows.
        val legacySportsEntries = if (category == "Live TV & Sports") {
            libraryEntries.filter { it.category == "Live Sports" && it.logo != "__remote_media_sports__" }
                .mapIndexed { index, item ->
                    RemoteMediaEntry(
                        id = "legacy-sports-$index",
                        title = item.title,
                        category = "Live TV & Sports",
                        streamUrl = item.uri,
                        language = item.language,
                        playbackValue = item.uri,
                        isPlaylist = item.isPlaylist
                    )
                }
        } else emptyList()
        val entries = (catalogEntries + legacySportsEntries).distinctBy {
            (it.title.trim().lowercase() + "|" + it.playbackValue.trim())
        }
        val dialog = Dialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(0xFF101722.toInt())
        }
        root.addView(TextView(this).apply {
            text = category.uppercase()
            textSize = 18f; setTextColor(0xFFFFFFFF.toInt())
            setTypeface(null, android.graphics.Typeface.BOLD)
            setPadding(dp(4), dp(4), dp(4), dp(12))
        })
        if (entries.isEmpty()) {
            root.addView(TextView(this).apply {
                text = "अभी इस कैटेगरी में कोई कंटेंट उपलब्ध नहीं है। नया कंटेंट कैटलॉग में जोड़ने के बाद यहाँ अपने आप दिखाई देगा।"
                textSize = 14f; setTextColor(0xFFB8C4D3.toInt()); setPadding(dp(8), dp(12), dp(8), dp(18))
            })
        } else {
            val scroll = ScrollView(this)
            val grid = android.widget.GridLayout(this).apply { columnCount = 2; useDefaultMargins = false }
            val cardWidth = ((resources.displayMetrics.widthPixels * 0.92f).toInt() - dp(44)) / 2
            entries.forEach { entry ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(5), dp(5), dp(5), dp(10))
                    isClickable = true; isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        showRemoteMediaDetails(entry)
                    }
                }
                val poster = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(-1, dp(205))
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    setBackgroundColor(0xFF273446.toInt())
                    contentDescription = entry.title + " poster"
                }
                card.addView(poster)
                if (entry.posterUrl.startsWith("https://") || entry.posterUrl.startsWith("http://")) {
                    Thread {
                        try {
                            val connection = java.net.URL(entry.posterUrl).openConnection()
                            connection.connectTimeout = 8000; connection.readTimeout = 10000
                            if (connection.contentLength > 5 * 1024 * 1024) return@Thread
                            val imageBytes = connection.getInputStream().use { input ->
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
                            android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, bounds)
                            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                                throw java.io.IOException("Invalid poster image")
                            }
                            var sampleSize = 1
                            val targetWidth = dp(180).coerceAtLeast(1)
                            val targetHeight = dp(205).coerceAtLeast(1)
                            while (bounds.outWidth / sampleSize > targetWidth * 2 ||
                                bounds.outHeight / sampleSize > targetHeight * 2) {
                                sampleSize *= 2
                            }
                            val options = android.graphics.BitmapFactory.Options().apply {
                                inSampleSize = sampleSize
                                inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
                            }
                            val bitmap = android.graphics.BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, options)
                            if (bitmap != null) runOnUiThread {
                                if (!isFinishing && !isDestroyed) poster.setImageBitmap(bitmap) else bitmap.recycle()
                            }
                        } catch (_: Exception) { }
                    }.start()
                } else {
                    poster.setImageResource(R.drawable.nova_logo)
                    poster.scaleType = ImageView.ScaleType.CENTER_INSIDE
                }
                card.addView(TextView(this).apply {
                    text = entry.title; textSize = 13f; setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    setPadding(dp(3), dp(7), dp(3), 0)
                })
                val episodeLabel = if (entry.season.isNotBlank() || entry.episode.isNotBlank()) {
                    listOf(
                        if (entry.season.isNotBlank()) "S" + entry.season else "",
                        if (entry.episode.isNotBlank()) "E" + entry.episode else ""
                    ).filter { it.isNotBlank() }.joinToString(" ")
                } else ""
                val details = listOf(
                    entry.year,
                    episodeLabel,
                    entry.episodeTitle,
                    if (entry.rating.isNotBlank()) "★ " + entry.rating else ""
                ).filter { it.isNotBlank() }.joinToString("  •  ")
                if (details.isNotBlank()) card.addView(TextView(this).apply {
                    text = details; textSize = 10f; setTextColor(0xFF9EADBF.toInt())
                    setPadding(dp(3), dp(3), dp(3), 0)
                })
                val params = android.widget.GridLayout.LayoutParams().apply {
                    width = cardWidth; height = -2
                    setMargins(dp(3), dp(3), dp(3), dp(8))
                }
                grid.addView(card, params)
            }
            scroll.addView(grid)
            val availableGridHeight = minOf(dp(520), (resources.displayMetrics.heightPixels * 0.62f).toInt())
            root.addView(scroll, LinearLayout.LayoutParams(-1, availableGridHeight))
        }
        root.addView(Button(this).apply { text = "CLOSE"; setOnClickListener { dialog.dismiss() } },
            LinearLayout.LayoutParams(-1, -2))
        dialog.setContentView(root)
        dialog.show()
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.94f).toInt(), -2)
    }


    private fun showRemoteMediaDetails(entry: RemoteMediaEntry) {
        val detailDialog = Dialog(this)
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(14))
            setBackgroundColor(0xFF101722.toInt())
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
            setBackgroundColor(0xFF202B3A.toInt())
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

    private fun setupInlineContentSearch() {
        val searchInput = findViewById<EditText>(R.id.content_search_input)
        searchInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                refreshInlineContentSearch(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: android.text.Editable?) {}
        })
    }

    private fun refreshInlineContentSearch(queryText: String) {
        val scroll = findViewById<ScrollView>(R.id.content_search_scroll)
        val results = findViewById<LinearLayout>(R.id.content_search_results)
        results.removeAllViews()
        val query = queryText.trim()
        if (query.isBlank()) {
            scroll.visibility = View.GONE
            return
        }
        val localMatches = libraryEntries.filter {
            it.title.contains(query, true) ||
                it.seriesName.contains(query, true) ||
                it.seasonName.contains(query, true)
        }
        val remoteMatches = remoteMediaEntries.filter {
            it.title.contains(query, true) ||
                it.episodeTitle.contains(query, true) ||
                it.season.contains(query, true) ||
                it.genre.contains(query, true)
        }
        val seen = HashSet<String>()
        var count = 0
        fun addResult(title: String, subtitle: String, key: String, onClick: () -> Unit) {
            if (!seen.add(key.lowercase())) return
            count++
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                isClickable = true
                isFocusable = true
                setPadding(dp(10), dp(9), dp(10), dp(9))
                setBackgroundColor(if (count % 2 == 0) 0xFF202630.toInt() else 0xFF191D24.toInt())
                addView(TextView(this@MainActivity).apply {
                    text = title
                    textSize = 14f
                    setTextColor(0xFFFFFFFF.toInt())
                    setTypeface(null, android.graphics.Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply {
                    text = subtitle
                    textSize = 11f
                    setTextColor(0xFF9EADBF.toInt())
                    setPadding(0, dp(2), 0, 0)
                })
                setOnClickListener { onClick() }
            }
            results.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
        localMatches.forEach { entry ->
            addResult(entry.title, entry.category, entry.uri) {
                stopPreviousPlaybackForIncomingLink()
                setPlayerOnlyVisible(true)
                if (entry.isPlaylist) loadPlaylistUrl(entry.uri)
                else playSavedStream(entry.uri, entry.title, isMovieContent = entry.category.contains("movie", true))
            }
        }
        remoteMatches.forEach { entry ->
            addResult(entry.title, entry.category, entry.playbackValue) {
                stopPreviousPlaybackForIncomingLink()
                setPlayerOnlyVisible(true)
                if (entry.playbackConfigId.isNotBlank()) fetchAndPlayPrivatePackage(entry.playbackConfigId, entry.title)
                else if (entry.isPlaylist) loadPlaylistUrl(entry.streamUrl)
                else playSavedStream(entry.playbackValue, entry.title, isMovieContent = entry.category.equals("Movies", true))
            }
        }
        if (count == 0) {
            results.addView(TextView(this).apply {
                text = "कोई matching content नहीं मिला।"
                textSize = 13f
                setTextColor(0xFFB8C4D3.toInt())
                setPadding(dp(10), dp(14), dp(10), dp(14))
            })
        }
        scroll.visibility = View.VISIBLE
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
        val videoSize = player?.videoSize
        val rawWidth = videoSize?.width ?: 0
        val rawHeight = videoSize?.height ?: 0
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
            val b = Button(this).apply { text = v.toString() + "x"; textSize = 12f; minWidth = 0; minHeight = (44 * resources.displayMetrics.density).toInt(); backgroundTintList = android.content.res.ColorStateList.valueOf(if (i == selected) 0xFF21D18B.toInt() else 0xFF344253.toInt()); setTextColor(if (i == selected) 0xFF07150F.toInt() else -1) }
            b.setOnClickListener { selected = i; buttons.forEachIndexed { j, item -> item.backgroundTintList = android.content.res.ColorStateList.valueOf(if (j == selected) 0xFF21D18B.toInt() else 0xFF344253.toInt()); item.setTextColor(if (j == selected) 0xFF07150F.toInt() else -1) } }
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
            val check = TextView(this).apply { text = if (index == 0) "✓" else ""; textSize = 18f; setTextColor(0xFF21D18B.toInt()) }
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
        isMovieContent: Boolean = false,
        externalSubtitles: List<com.lagradost.cloudstream3.SubtitleFile> = emptyList()
    ) {
        playerContainer.visibility = View.VISIBLE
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
            externalSubtitles.forEach { subtitle ->
                val extension = Uri.parse(subtitle.url).lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()
                val subtitleMime = when (extension) {
                    "srt" -> MimeTypes.APPLICATION_SUBRIP
                    "ssa", "ass" -> "text/x-ssa"
                    "ttml", "xml" -> MimeTypes.APPLICATION_TTML
                    else -> MimeTypes.TEXT_VTT
                }
                addSubtitleConfiguration(
                    MediaItem.SubtitleConfiguration.Builder(Uri.parse(subtitle.url))
                        .setMimeType(subtitleMime)
                        .setLanguage(subtitle.langTag ?: subtitle.lang)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                )
            }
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
            exo.setMediaItem(item); exo.prepare(); exo.playWhenReady = true
            startHlsBackgroundMonitor()
            // Keep the video clean on start; the user reveals the custom controls with a tap.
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
            child.visibility = if (!visible || child.id == R.id.player_container || child.id == R.id.status_text) View.VISIBLE else View.GONE
        }
        if (visible) {
            rootScroll.visibility = View.VISIBLE
            playerContainer.visibility = View.VISIBLE
        } else {
            rootScroll.visibility = View.VISIBLE
            playerContainer.visibility = View.GONE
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

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            isFullscreen -> exitFullscreen()
            isCloudStreamPlayback -> {
                player?.let { exo ->
                    exo.playWhenReady = false
                    exo.stop()
                    exo.clearMediaItems()
                }
                isCloudStreamPlayback = false
                setPlayerOnlyVisible(false)
                renderProviderHome()
                status.text = "Ready"
            }
            // Handle the external link before the IPTV screen. When an external
            // stream is opened over IPTV, the IPTV screen is still attached;
            // closing it here used to discard the user's channel list view.
            isExternalPlayerOnly -> {
                player?.let { exo ->
                    exo.playWhenReady = false
                    exo.stop()
                    exo.clearMediaItems()
                }
                // Always rebuild the saved IPTV screen after returning from a shared link.
                closeIptvScreen()
                isExternalPlayerOnly = false
                loadLocalLibrary()
                showIptvCategories()
                val hasOwnOnlinePlaylist = libraryEntries.any {
                    it.category.startsWith("IPTV: ") && it.source in setOf("remote_base", "india_base", "user")
                }
                if (!hasOwnOnlinePlaylist) refreshOnlineIptvPlaylist(force = true)
                // Clear VIEW/SEND data so the previous external stream cannot relaunch.
                setIntent(android.content.Intent(this, MainActivity::class.java).apply {
                    action = android.content.Intent.ACTION_MAIN
                })
                status.text = "Ready"
            }
            isIptvScreen -> closeIptvScreen()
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
    override fun onDestroy() { extensionScope.cancel(); hlsDiagnosticGeneration++; hlsDiagnosticHandler.removeCallbacks(hlsDiagnosticPoll); movieAdHandler.removeCallbacks(movieAdTick); pv.player = null; player?.release(); player = null; super.onDestroy() }

    companion object {
        private const val ACTION_PIP_CLOSE = "com.manutech.universalstreamplayer.PIP_CLOSE"
    }
}
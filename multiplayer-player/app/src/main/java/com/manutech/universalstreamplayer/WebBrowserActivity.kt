package com.manutech.universalstreamplayer

import android.annotation.SuppressLint
import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.JavascriptInterface
import android.webkit.WebViewClient
import android.net.http.SslError
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AlertDialog
import org.json.JSONArray

class WebBrowserActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private lateinit var address: EditText
    private lateinit var pageHost: FrameLayout
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private val mainSiteHost = "prmovies.rentals"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(7, 11, 22))
        }
        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(23, 34, 57), Color.rgb(10, 17, 31))
            ).apply { setStroke(dp(1), 0x554E6795); cornerRadius = dp(18).toFloat() }
        }
        val back = button("‹") { if (web.canGoBack()) web.goBack() else finish() }
        val refresh = button("↻") { web.reload() }
        val openVideo = button("PLAY") { findVideoSources() }
        address = EditText(this).apply {
            setSingleLine(true)
            textSize = 14f
            setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY)
            hint = "Enter website address"
            setPadding(dp(10), 0, dp(10), 0)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(Color.rgb(31, 47, 75), Color.rgb(20, 31, 51))
            ).apply { cornerRadius = dp(13).toFloat(); setStroke(dp(1), 0x665D78A8) }
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_GO
            setOnEditorActionListener { _, action, _ ->
                if (action == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                    loadAddress(text.toString())
                    true
                } else false
            }
        }
        val go = button("GO") { loadAddress(address.text.toString()) }
        toolbar.addView(back, LinearLayout.LayoutParams(dp(42), dp(44)))
        toolbar.addView(address, LinearLayout.LayoutParams(0, dp(44), 1f).apply {
            setMargins(dp(5), 0, dp(5), 0)
        })
        toolbar.addView(go, LinearLayout.LayoutParams(dp(48), dp(44)))
        toolbar.addView(refresh, LinearLayout.LayoutParams(dp(42), dp(44)))
        toolbar.addView(openVideo, LinearLayout.LayoutParams(dp(58), dp(44)))
        root.addView(toolbar)

        pageHost = FrameLayout(this)
        root.addView(pageHost, LinearLayout.LayoutParams(-1, 0, 1f))
        val pageProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progress = 0
            progressTintList = android.content.res.ColorStateList.valueOf(Color.rgb(174, 112, 255))
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Color.rgb(31, 43, 65))
            visibility = View.GONE
        }
        setContentView(root)

        web = WebView(this)
        web.setBackgroundColor(Color.WHITE)
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.loadsImagesAutomatically = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.settings.javaScriptCanOpenWindowsAutomatically = false
        web.settings.setSupportMultipleWindows(false)
        web.addJavascriptInterface(VideoTapBridge(), "PlayerBridge")
        web.settings.allowFileAccess = false
        web.settings.allowContentAccess = false
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false)

        web.webViewClient = object : WebViewClient() {
            // Lightweight built-in privacy filter: common ad, pop-under and tracker hosts.
            // This is a generic blocklist, not a site-specific stream or redirect bypass.
            private val blockedAdHosts = listOf(
                "doubleclick.net", "googlesyndication.com", "googleadservices.com",
                "adservice.google.com", "adservice.google.co.in", "adnxs.com",
                "popads.net", "popcash.net", "propellerads.com", "exoclick.com",
                "trafficjunky.com", "onclicka.com", "adsterra.com", "juicyads.com",
                "richads.com", "hilltopads.net", "monetag.com", "taboola.com",
                "outbrain.com", "criteo.com", "rubiconproject.com", "openx.net",
                "pubmatic.com", "smartadserver.com", "adroll.com", "branch.io",
                "appsflyer.com", "adjust.com", "scorecardresearch.com",
                "quantserve.com", "hotjar.com", "clarity.ms", "segment.io",
                "mixpanel.com", "amplitude.com", "pixel.facebook.com",
                "connect.facebook.net", "analytics.google.com", "google-analytics.com",
                "googletagmanager.com"
            )

            private fun isBlockedAdHost(host: String?): Boolean {
                val normalized = host?.lowercase()?.trim('.') ?: return false
                return blockedAdHosts.any { normalized == it || normalized.endsWith(".$it") }
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                if (isBlockedAdHost(request.url.host)) {
                    return WebResourceResponse(
                        "text/plain", "utf-8", 204, "No Content",
                        emptyMap(), java.io.ByteArrayInputStream(ByteArray(0))
                    )
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val scheme = uri.scheme?.lowercase()
                if (scheme != "http" && scheme != "https") return true

                // Keep embedded frames and media working, but block top-level
                // cross-domain pop-up/ad redirects even when triggered by a tap.
                if (!request.isForMainFrame) return false
                val host = uri.host?.lowercase().orEmpty()
                return !(host == mainSiteHost || host.endsWith(".$mainSiteHost"))
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                super.onPageStarted(view, url, favicon)
                address.setText(url.orEmpty())
            }

            override fun onPageFinished(view: WebView, url: String?) {
                super.onPageFinished(view, url)
                address.setText(url.orEmpty())
                installVideoTapListener()
            }

            override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
                handler.cancel()
            }
        }
        // Handle ordinary user-initiated HTTP(S) downloads from webpages.
        // Android DownloadManager saves them to the public Downloads folder.
        web.setDownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
            val downloadUri = Uri.parse(url)
            if (downloadUri.scheme == "http" || downloadUri.scheme == "https") {
                val fileName = URLUtil.guessFileName(url, contentDisposition, mimeType)
                val request = DownloadManager.Request(downloadUri).apply {
                    setTitle(fileName)
                    setDescription("Universal Stream Player")
                    setMimeType(mimeType)
                    setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                    setDestinationInExternalPublicDir(
                        Environment.DIRECTORY_DOWNLOADS,
                        fileName
                    )
                    addRequestHeader("User-Agent", userAgent)
                    CookieManager.getInstance().getCookie(url)?.let {
                        addRequestHeader("Cookie", it)
                    }
                    web.url?.let { addRequestHeader("Referer", it) }
                    setAllowedOverMetered(true)
                    setAllowedOverRoaming(false)
                }
                val manager = getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
                manager.enqueue(request)
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message
            ): Boolean {
                // Do not create pop-up windows; they are a common ad redirect path.
                return false
            }

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                fullscreenView = view
                fullscreenCallback = callback
                pageHost.visibility = View.GONE
                root.removeView(toolbar)
                addContentView(view, ViewGroup.LayoutParams(-1, -1))
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }

            override fun onHideCustomView() {
                val view = fullscreenView ?: return
                (view.parent as? ViewGroup)?.removeView(view)
                fullscreenView = null
                fullscreenCallback?.onCustomViewHidden()
                fullscreenCallback = null
                root.addView(toolbar, 0)
                pageHost.visibility = View.VISIBLE
                requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }

            override fun onProgressChanged(view: WebView, progress: Int) {
                super.onProgressChanged(view, progress)
                title = if (progress < 100) "Web Browser • $progress%" else "Web Browser"
                pageProgress.progress = progress
                pageProgress.visibility = if (progress in 1..99) View.VISIBLE else View.GONE
            }
        }
        pageHost.addView(web, FrameLayout.LayoutParams(-1, -1))
        pageHost.addView(pageProgress, FrameLayout.LayoutParams(-1, dp(3), Gravity.TOP))
        val homePage = "https://prmovies.rentals/"
        address.setText(homePage)
        web.loadUrl(homePage)
    }

    private inner class VideoTapBridge {
        @JavascriptInterface
        fun onVideoTapped() {
            runOnUiThread {
                // The tap happens before many HTML5 players assign currentSrc.
                // Wait briefly for ordinary playback to initialize before checking.
                window?.decorView?.postDelayed({ findVideoSources(true) }, 1800)
            }
        }

        @JavascriptInterface
        fun onServerSelected(serverLabel: String) {
            // Selecting a server is not itself a video-play event. Do not scan here:
            // doing so produced a false "no source" dialog before playback began.
        }
    }

    // On a direct tap of an HTML5 video element, offer its exposed source to Media3.
    // If the site uses an iframe, blob URL, protected source, or custom player,
    // the normal website playback is left untouched.
    private fun installVideoTapListener() {
        val script = """
            (function() {
              function install(doc) {
                if (!doc || doc.__universalPlayerHooksInstalled) return;
                doc.__universalPlayerHooksInstalled = true;
                doc.addEventListener('click', function(event) {
                  const target = event.target;
                  const video = target && target.closest ? target.closest('video') : null;
                  if (video) {
                    try { window.top.PlayerBridge.onVideoTapped(); } catch (_) {}
                    return;
                  }
                  let node = target;
                  for (let depth = 0; node && depth < 6; depth++, node = node.parentElement) {
                    const label = ((node.innerText || node.textContent || '') + '').trim();
                    if (/\bserver\s*[12]\b/i.test(label) && label.length < 100) {
                      // Server selection alone is not a playback event. Avoid pausing
                      // the page player or scanning before the selected player starts.
                      try { window.top.PlayerBridge.onServerSelected(label.slice(0, 40)); } catch (_) {}
                      break;
                    }
                  }
                }, true);
                // Same-origin embedded frames can be monitored; cross-origin frames
                // remain subject to browser isolation.
                doc.querySelectorAll('iframe').forEach(frame => {
                  try { if (frame.contentDocument) install(frame.contentDocument); } catch (_) {}
                });
              }
              install(document);
            })();
        """.trimIndent()
        web.evaluateJavascript(script, null)
    }

    // Finds only ordinary HTTP(S) sources already exposed by HTML5 video elements.
    // It does not inspect hidden player internals or bypass access controls.
    private fun findVideoSources(playingOnly: Boolean = false) {
        val script = """
            (function() {
              const docs = [document];
              for (let i = 0; i < docs.length; i++) {
                docs[i].querySelectorAll('iframe').forEach(frame => {
                  try { if (frame.contentDocument) docs.push(frame.contentDocument); } catch (_) {}
                });
              }
              const found = [];
              docs.forEach(doc => doc.querySelectorAll('video').forEach((video, index) => {
                const source = video.currentSrc || video.src ||
                  Array.from(video.querySelectorAll('source')).map(item => item.src).find(Boolean) || '';
                if (/^https?:\/\//i.test(source)) {
                  found.push({ url: source, type: video.getAttribute('type') || '',
                    label: video.getAttribute('title') || ('Video ' + (index + 1)),
                    playing: !video.paused && !video.ended });
                }
              }));
              const active = found.filter(item => item.playing);
              return ${if (playingOnly) "active.length ? active : []" else "found"};
            })();
        """.trimIndent()
        web.evaluateJavascript(script) { result ->
            try {
                val sources = JSONArray(result ?: "[]")
                val unique = LinkedHashMap<String, Pair<String, String>>()
                for (index in 0 until sources.length()) {
                    val item = sources.getJSONObject(index)
                    val sourceUrl = item.optString("url")
                    if (sourceUrl.startsWith("https://") || sourceUrl.startsWith("http://")) {
                        unique[sourceUrl] = Pair(item.optString("label", "Video"), item.optString("type"))
                    }
                }
                if (unique.isEmpty()) {
                    // A missing directly exposed source is common with custom/embedded
                    // players. Stay on the webpage without interrupting playback.
                    return@evaluateJavascript
                }
                val urls = unique.keys.toList()
                val labels = urls.mapIndexed { index, sourceUrl ->
                    (unique[sourceUrl]?.first ?: ("Video " + (index + 1))) + " — " + sourceUrl.substringBefore('?').takeLast(52)
                }
                val openSelected: (Int) -> Unit = { selected ->
                    val selectedUrl = urls[selected]
                    val launch = android.content.Intent(this, MainActivity::class.java).apply {
                        flags = android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                        putExtra("media_url", selectedUrl)
                        putExtra("media_mime", unique[selectedUrl]?.second.orEmpty())
                        putExtra("media_referer", web.url.orEmpty())
                        putExtra("media_user_agent", web.settings.userAgentString)
                        putExtra("media_cookie", CookieManager.getInstance().getCookie(selectedUrl).orEmpty())
                    }
                    startActivity(launch)
                }
                if (urls.size == 1) openSelected(0) else AlertDialog.Builder(this)
                    .setTitle("Choose video").setItems(labels.toTypedArray()) { _, which -> openSelected(which) }
                    .setNegativeButton("CANCEL", null).show()
            } catch (_: Exception) {
                AlertDialog.Builder(this).setMessage("इस पेज से सामान्य video source पढ़ा नहीं जा सका।")
                    .setPositiveButton("OK", null).show()
            }
        }
    }

    private fun button(label: String, action: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 12f
            setTextColor(Color.WHITE)
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.rgb(57, 48, 105), Color.rgb(29, 48, 76))
            ).apply { cornerRadius = dp(12).toFloat(); setStroke(dp(1), 0x665F7DB0) }
            setPadding(dp(3), 0, dp(3), 0)
            setOnClickListener { action() }
        }

    private fun loadAddress(raw: String) {
        val value = raw.trim()
        if (value.isEmpty()) return
        val normalized = if (value.startsWith("http://", true) || value.startsWith("https://", true)) value else "https://$value"
        val uri = android.net.Uri.parse(normalized)
        if (uri.host.isNullOrBlank() || uri.scheme !in listOf("http", "https")) {
            address.error = "Valid website address डालें"
            return
        }
        web.loadUrl(uri.toString())
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @Deprecated("Deprecated in Android")
    override fun onBackPressed() {
        if (fullscreenView != null) {
            web.webChromeClient?.onHideCustomView()
        } else if (::web.isInitialized && web.canGoBack()) {
            web.goBack()
        } else {
            super.onBackPressed()
        }
    }

    override fun onDestroy() {
        if (::web.isInitialized) {
            web.stopLoading()
            web.destroy()
        }
        super.onDestroy()
    }
}

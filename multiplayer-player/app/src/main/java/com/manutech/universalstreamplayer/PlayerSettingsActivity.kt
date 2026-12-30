package com.manutech.universalstreamplayer

import android.os.Bundle
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

class PlayerSettingsActivity : AppCompatActivity() {
    companion object { const val PREFS = "universal_player_preferences" }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var page: LinearLayout
    private var pageTitle = "Settings"

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); showHome() }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (pageTitle != "Settings") showHome() else finish()
    }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun text(value: String, size: Float = 15f, color: Int = 0xFFF2F5FA.toInt()) =
        TextView(this).apply { text = value; textSize = size; setTextColor(color) }

    private fun shell(title: String, subtitle: String? = null) {
        pageTitle = title
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(0xFF070B16.toInt()) }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(18))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF29224B.toInt(), 0xFF182844.toInt(), 0xFF101A2C.toInt())
            ).apply { cornerRadius = dp(22).toFloat(); setStroke(dp(1), 0x665F5CEB) }
        }
        header.addView(text(if (title == "Settings") "‹   CLOSE SETTINGS" else "‹   ALL SETTINGS", 11f, 0xFF72E5F5.toInt()).apply {
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(18)); isClickable = true
            setOnClickListener { if (title == "Settings") finish() else showHome() }
        })
        header.addView(text("MULTIPLAYER  /  PREFERENCES", 10f, 0xFFB69BFF.toInt()).apply { letterSpacing = 0.12f })
        header.addView(text(title, 26f, 0xFFFFFFFF.toInt()).apply { setPadding(0, dp(5), 0, 0); setTypeface(typeface, android.graphics.Typeface.BOLD) })
        if (subtitle != null) header.addView(text(subtitle, 13f, 0xFFB8C5D8.toInt()).apply { setPadding(0, dp(8), 0, 0); setLineSpacing(dp(2).toFloat(), 1f) })
        root.addView(header, LinearLayout.LayoutParams(-1, -2).apply { setMargins(dp(16), dp(12), dp(16), dp(10)) })
        val scroll = ScrollView(this)
        page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(16), dp(4), dp(16), dp(24)) }
        scroll.addView(page); root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f)); setContentView(root)
    }

    private fun row(title: String, detail: String, markerText: String = "✦", action: () -> Unit = {}) {
        val item = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(17), dp(16), dp(17), dp(16))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0xFF202F4D.toInt(), 0xFF151F36.toInt())
            ).apply { cornerRadius = dp(18).toFloat(); setStroke(dp(1), 0x554D70A8) }
            isClickable = true; isFocusable = true; setOnClickListener { action() }
        }
        val heading = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        val marker = TextView(this).apply {
            text = markerText; textSize = 15f; gravity = android.view.Gravity.CENTER
            setTextColor(0xFF8DEBFA.toInt())
            background = android.graphics.drawable.GradientDrawable().apply { setColor(0x332E9DBA); cornerRadius = dp(10).toFloat() }
            layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply { rightMargin = dp(12) }
        }
        heading.addView(marker)
        heading.addView(text(title, 16f).apply { setTypeface(typeface, android.graphics.Typeface.BOLD) }, LinearLayout.LayoutParams(0, -2, 1f))
        heading.addView(text("›", 24f, 0xFF8B9DB8.toInt()))
        item.addView(heading)
        item.addView(text(detail, 12f, 0xFFB8C5E0.toInt()).apply { setPadding(dp(44), dp(7), 0, 0); setLineSpacing(dp(2).toFloat(), 1f) })
        page.addView(item, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })
    }

    private fun option(title: String, values: List<Pair<String,String>>, key: String, default: String, changed: (() -> Unit)? = null) {
        val current = prefs.getString(key, default) ?: default
        row(title, "अभी: " + (values.firstOrNull { it.second == current }?.first ?: current)) {
            val labels = values.map { it.first }.toTypedArray()
            val selected = values.indexOfFirst { it.second == current }.coerceAtLeast(0)
            androidx.appcompat.app.AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(labels, selected) { dialog, which ->
                    prefs.edit().putString(key, values[which].second).apply()
                    dialog.dismiss(); changed?.invoke()
                    when (pageTitle) { "Audio" -> showAudio(); "Subtitles" -> showSubtitles(); "App language" -> showLanguage() }
                }.setNegativeButton("Cancel", null).show()
        }
    }

    private fun showHome() {
        shell("Settings", "हर सेटिंग का अपना अलग पेज है।")
        val categories = listOf(
            Triple("Video Player", "Quality, playback speed और screen fit", { showVideo() }),
            Triple("Audio", "Default audio language और playback track preference", { showAudio() }),
            Triple("Subtitles", "Default subtitle language और captions", { showSubtitles() }),
            Triple("App language", "ऐप की भाषा — ऑडियो से अलग", { showLanguage() }),
            Triple("Download", "Download support और file options", { showDownload() }),
            Triple("Cache & Storage", "App cache और storage जानकारी", { showCache() }),
            Triple("Display", "Screen behaviour और display preferences", { showDisplay() }),
            Triple("Accessibility", "Text readability और control support", { showAccessibility() }),
            Triple("Privacy & Permissions", "App permissions और privacy जानकारी", { showPrivacy() })
        )
        categories.forEach { (name, detail, action) ->
            val marker = when (name) {
                "Video Player" -> "▶"
                "Audio" -> "♫"
                "Subtitles" -> "CC"
                "App language" -> "文"
                "Download" -> "↓"
                "Cache & Storage" -> "▤"
                "Display" -> "◐"
                "Accessibility" -> "◎"
                "Privacy & Permissions" -> "◆"
                else -> "✦"
            }
            row(name, detail, marker, action)
        }
        page.addView(text("MULTIPLAYER  •  PERSONAL MEDIA HUB", 9f, 0xFF7586A8.toInt()).apply {
            gravity = android.view.Gravity.CENTER
            letterSpacing = 0.12f
            setPadding(0, dp(12), 0, dp(8))
        })
    }

    private fun showVideo() {
        shell("Video Player", "Playback preferences")
        option("Default playback speed", listOf("0.25x" to "0.25","0.5x" to "0.5","0.75x" to "0.75","Normal · 1x" to "1.0","1.25x" to "1.25","1.5x" to "1.5","1.75x" to "1.75","2x" to "2.0","2.5x" to "2.5","3x" to "3.0"), "speed", "1.0")
        option("Default screen fit", listOf("Fit" to "fit","Zoom" to "zoom","Fill" to "fill"), "fit", "fit")
        row("Quality selection", "Stream में उपलब्ध quality ही दिखाई जाएगी।")
    }
    private fun showAudio() {
        shell("Audio", "नया stream खुलने पर उपलब्ध होने पर चुनी हुई भाषा प्राथमिकता बनेगी।")
        option("Default audio language", listOf("Hindi" to "hi","English" to "en","Auto (stream default)" to "auto"), "audio_language", "hi")
        row("Change audio during playback", "वीडियो चलाते समय player के Audio Track बटन से उपलब्ध भाषा चुनें।")
    }
    private fun showSubtitles() {
        shell("Subtitles", "Subtitle preference केवल captions को नियंत्रित करती है।")
        option("Default subtitle language", listOf("Off" to "off","Hindi" to "hi","English" to "en","Auto" to "auto"), "subtitle_language", "off")
        row("Subtitle availability", "केवल stream में मौजूद subtitle tracks चुने जा सकते हैं।")
    }
    private fun showLanguage() {
        shell("App language", "यह setting app के menus की भाषा बदलती है; audio और subtitles अलग रहते हैं।")
        option("Application language", listOf("System default" to "system","हिन्दी" to "hi","English" to "en"), "app_language", "system") {
            val tag = when (prefs.getString("app_language", "system")) { "hi" -> "hi"; "en" -> "en"; else -> "" }
            AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag))
        }
    }
    private fun showDownload() {
        shell("Download", "Download controls तभी काम करेंगे जब source download की अनुमति और engine उपलब्ध कराए।")
        row("Download availability", "इस build में सभी URL के लिए download engine उपलब्ध नहीं है। इसलिए Wi-Fi only, queue और resume को active controls के रूप में नहीं दिखाया गया।")
        row("Supported media", "केवल अपने या download की अनुमति वाले media को save करें।")
    }
    private fun showCache() {
        shell("Cache & Storage", "Temporary app cache")
        row("Clear app cache", "Android की temporary cache files हटाएँ। Saved playlists और IPTV catalog को नहीं छुएगा।") {
            val sizeBefore = cacheDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            cacheDir.deleteRecursively(); cacheDir.mkdirs()
            Toast.makeText(this, "App cache cleared (${sizeBefore / 1024} KB).", Toast.LENGTH_LONG).show()
        }
        row("Saved data", "Playlists और saved links app data में अलग रखे जाते हैं; Clear cache उन्हें delete नहीं करता।")
    }
    private fun showDisplay() {
        shell("Display", "Screen presentation")
        option("Keep screen awake during playback", listOf("On" to "on","Off" to "off"), "keep_awake", "on")
        row("Fullscreen gestures", "Fullscreen में बाईं ओर brightness और दाईं ओर volume swipe controls उपलब्ध हैं।")
    }
    private fun showAccessibility() {
        shell("Accessibility", "Readability and interaction")
        row("Text size and display scaling", "यह बदलाव Android की system display और accessibility settings से नियंत्रित होता है।") {
            try { startActivity(android.content.Intent(android.provider.Settings.ACTION_DISPLAY_SETTINGS)) } catch (_: Exception) {}
        }
        row("System accessibility", "Android की Accessibility settings खोलें।") {
            try { startActivity(android.content.Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } catch (_: Exception) {}
        }
    }
    private fun showPrivacy() {
        shell("Privacy & Permissions", "Permissions and data")
        row("App permissions", "Android के permission manager में Universal Player की permissions देखें।") {
            try { startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName"))) } catch (_: Exception) {}
        }
        row("Privacy", "App को media/playlist URLs चलाने के लिए network access चाहिए। इस पेज से IPTV या channel catalogue में कोई बदलाव नहीं होता।")
    }
}

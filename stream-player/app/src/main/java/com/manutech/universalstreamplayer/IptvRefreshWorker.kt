package com.manutech.universalstreamplayer

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.Worker
import androidx.work.WorkerParameters
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.net.URL
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

class IptvRefreshWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    private val indiaSources = listOf(
        "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/india-active.m3u",
        "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/india-active-http.m3u",
        "https://raw.githubusercontent.com/gnaidu05/iptv/main/playlists/india-geo.m3u",
        "https://iptv-org.github.io/iptv/countries/in.m3u"
    )
    private val cricketSource = "https://iptv-org.github.io/iptv/categories/sports.m3u"

    override fun doWork(): Result {
        return try {
            val seen = HashSet<String>()
            val entries = mutableListOf<JSONObject>()
            var successfulSources = 0

            for (source in indiaSources) {
                try {
                    val lines = download(source)
                    val parsed = parsePlaylist(lines, false, seen)
                    if (parsed.isNotEmpty()) successfulSources++
                    entries.addAll(parsed)
                } catch (_: Exception) { }
            }

            try {
                val parsed = parsePlaylist(download(cricketSource), true, seen)
                if (parsed.isNotEmpty()) successfulSources++
                entries.addAll(parsed)
            } catch (_: Exception) { }

            if (successfulSources == 0 || entries.isEmpty()) return Result.retry()

            val prefs = applicationContext.getSharedPreferences("nova_local_library", Context.MODE_PRIVATE)
            val existing = JSONArray(prefs.getString("entries", "[]") ?: "[]")
            val updated = JSONArray()
            for (i in 0 until existing.length()) {
                val item = existing.optJSONObject(i) ?: continue
                if (!item.optString("category").startsWith("IPTV: ")) updated.put(item)
            }
            entries.forEach { updated.put(it) }
            prefs.edit().putString("entries", updated.toString()).apply()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }

    private fun download(source: String): List<String> {
        val connection = URL(source).openConnection()
        connection.connectTimeout = 15000
        connection.readTimeout = 25000
        return connection.getInputStream().bufferedReader().use { it.readLines() }
    }

    private fun parsePlaylist(lines: List<String>, cricketOnly: Boolean, seen: MutableSet<String>): List<JSONObject> {
        val output = mutableListOf<JSONObject>()
        var info = ""
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#EXTM3U")) continue
            if (line.startsWith("#EXTINF", true)) {
                info = line
            } else if (line.startsWith("http://", true) || line.startsWith("https://", true)) {
                val title = info.substringAfterLast(',', "").trim().ifBlank { attribute(info, "tvg-name").ifBlank { "Live channel" } }
                val isCricket = Regex("cricket|willow", RegexOption.IGNORE_CASE).containsMatchIn(info + " " + title)
                if ((!cricketOnly || isCricket) && seen.add(line)) {
                    val group = if (cricketOnly) "Sports" else attribute(info, "group-title").ifBlank { inferCategory(title) }
                    output.add(JSONObject()
                        .put("title", title)
                        .put("uri", line)
                        .put("category", "IPTV: " + group)
                        .put("playlist", false)
                        .put("logo", attribute(info, "tvg-logo"))
                        .put("language", attribute(info, "tvg-language").ifBlank { "Other" }))
                }
                info = ""
            }
        }
        return output
    }

    private fun attribute(line: String, key: String): String =
        Regex(key + "=\"([^\"]*)\"", RegexOption.IGNORE_CASE).find(line)?.groupValues?.getOrNull(1).orEmpty()

    private fun inferCategory(title: String): String {
        val t = title.lowercase()
        return when {
            listOf("news", "samachar").any { t.contains(it) } -> "News"
            listOf("bhajan", "aarti", "darshan", "bhakti").any { t.contains(it) } -> "Devotional"
            listOf("music", "songs").any { t.contains(it) } -> "Music"
            listOf("movie", "cinema", "film").any { t.contains(it) } -> "Movies"
            else -> "Other"
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "nova_iptv_periodic_refresh"

        fun schedule(context: Context) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .setRequiresBatteryNotLow(true)
                .build()
            val request = PeriodicWorkRequestBuilder<IptvRefreshWorker>(12, TimeUnit.HOURS)
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}

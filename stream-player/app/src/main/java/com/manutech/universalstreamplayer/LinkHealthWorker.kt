package com.manutech.universalstreamplayer

import android.content.Context
import android.net.Uri
import androidx.work.Worker
import androidx.work.WorkerParameters
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Checks saved HTTP(S) links twice daily. Expired signed URLs are removed immediately.
 * HTTP authorization/not-found failures require three consecutive scheduled checks;
 * temporary server errors and network exceptions never count as dead-link failures.
 */
class LinkHealthWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        val prefs = applicationContext.getSharedPreferences("nova_local_library", Context.MODE_PRIVATE)
        val state = applicationContext.getSharedPreferences("link_health_state", Context.MODE_PRIVATE)
        val entries = try { JSONArray(prefs.getString("entries", "[]") ?: "[]") }
            catch (_: Exception) { return Result.success() }
        if (entries.length() == 0) return Result.success()

        val kept = JSONArray()
        val removed = mutableListOf<String>()
        val editor = state.edit()
        for (i in 0 until entries.length()) {
            val item = entries.optJSONObject(i) ?: continue
            val uri = item.optString("uri")
            val parsed = runCatching { Uri.parse(uri) }.getOrNull()
            if (parsed?.scheme !in listOf("http", "https") || parsed?.host.isNullOrBlank()) {
                kept.put(item)
                continue
            }
            val key = digest(uri)
            if (isExpired(parsed!!)) {
                removed.add(item.optString("title", uri))
                editor.remove("fail_$key")
                continue
            }

            when (probe(uri)) {
                Probe.OK -> editor.remove("fail_$key")
                Probe.DEAD -> {
                    val failures = state.getInt("fail_$key", 0) + 1
                    if (failures >= MAX_FAILURES) {
                        removed.add(item.optString("title", uri))
                        editor.remove("fail_$key")
                    } else {
                        editor.putInt("fail_$key", failures)
                        kept.put(item)
                    }
                }
                Probe.UNKNOWN -> kept.put(item)
            }
        }
        if (removed.isNotEmpty()) {
            prefs.edit().putString("entries", kept.toString()).apply()
            val old = state.getString("last_removed_report", "").orEmpty()
            val report = buildString {
                append("इस जाँच में ${removed.size} लिंक हटाए गए:\n")
                removed.take(30).forEach { append("• ").append(it).append("\n") }
                if (removed.size > 30) append("और ${removed.size - 30} लिंक…\n")
                if (old.isNotBlank()) append("\nपिछली जाँच: ").append(old.take(500))
            }
            editor.putString("last_removed_report", report)
        }
        editor.putLong("last_check_ms", System.currentTimeMillis()).apply()
        return Result.success()
    }

    private enum class Probe { OK, DEAD, UNKNOWN }

    private fun isExpired(uri: Uri): Boolean {
        val names = listOf("exp", "expires", "expiry", "expiration", "e")
        for (name in names) {
            val value = uri.getQueryParameter(name)?.toLongOrNull() ?: continue
            val epochSeconds = if (value > 100_000_000_000L) value / 1000L else value
            if (epochSeconds in 1_000_000_000L..9_999_999_999L &&
                epochSeconds <= System.currentTimeMillis() / 1000L) return true
        }
        return false
    }

    private fun probe(address: String): Probe {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(address).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = true
            connection.connectTimeout = 10000
            connection.readTimeout = 10000
            connection.requestMethod = "HEAD"
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
            connection.setRequestProperty("Accept", "*/*")
            var code = connection.responseCode
            connection.disconnect()
            if (code == HttpURLConnection.HTTP_BAD_METHOD || code == HttpURLConnection.HTTP_NOT_IMPLEMENTED) {
                connection = URL(address).openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = true
                connection.connectTimeout = 10000
                connection.readTimeout = 10000
                connection.requestMethod = "GET"
                connection.setRequestProperty("Range", "bytes=0-0")
                connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                code = connection.responseCode
            }
            when {
                code in 200..399 -> Probe.OK
                code == 401 || code == 403 || code == 404 || code == 410 -> Probe.DEAD
                else -> Probe.UNKNOWN
            }
        } catch (_: Exception) {
            Probe.UNKNOWN
        } finally {
            connection?.disconnect()
        }
    }

    private fun digest(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }

    companion object { private const val MAX_FAILURES = 3 }
}

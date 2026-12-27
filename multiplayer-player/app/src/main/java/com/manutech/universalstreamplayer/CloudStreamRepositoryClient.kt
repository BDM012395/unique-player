package com.manutech.universalstreamplayer

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Bounded HTTPS client and installer for CloudStream repository metadata and .cs3 packages.
 *
 * It intentionally does not load executable extension code. A compatible, pinned
 * CloudStream API runtime must be present before any installed package is executed.
 */
internal class CloudStreamRepositoryClient(private val context: Context) {
    companion object {
        private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
        private const val MAX_EXTENSION_BYTES = 100L * 1024L * 1024L
        private const val MAX_ARCHIVE_ENTRIES = 4096
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 25_000
    }

    suspend fun fetchRepository(rawUrl: String): CloudStreamRepository = withContext(Dispatchers.IO) {
        val url = requireHttpsUrl(rawUrl)
        val json = JSONObject(String(readBounded(url, MAX_MANIFEST_BYTES.toLong()), Charsets.UTF_8))
        val repository = CloudStreamRepository.fromJson(json, url)
        val resolvedLists = repository.pluginLists.map { resolveHttps(url, it) }
        repository.copy(pluginLists = resolvedLists)
    }

    suspend fun fetchExtensions(repository: CloudStreamRepository): List<CloudStreamSitePlugin> =
        withContext(Dispatchers.IO) {
            repository.pluginLists.flatMap { listUrl ->
                val json = JSONArray(String(readBounded(requireHttpsUrl(listUrl), MAX_MANIFEST_BYTES.toLong()), Charsets.UTF_8))
                buildList {
                    for (i in 0 until json.length()) {
                        val item = json.optJSONObject(i) ?: continue
                        runCatching {
                            CloudStreamSitePlugin.fromJson(item, repository.name).let { plugin ->
                                plugin.copy(url = resolveHttps(listUrl, plugin.url))
                            }
                        }.getOrNull()?.let(::add)
                    }
                }
            }.distinctBy { it.internalName.lowercase(Locale.ROOT) }
        }

    /**
     * Downloads, verifies and atomically installs a .cs3 package into app-private storage.
     * The previous package is not replaced until the new archive passes validation.
     */
    suspend fun installExtension(plugin: CloudStreamSitePlugin): InstalledCloudStreamExtension =
        withContext(Dispatchers.IO) {
            require(plugin.status != 0) { "This extension is marked unavailable by its repository" }
            val sourceUrl = requireHttpsUrl(plugin.url)
            val root = File(context.filesDir, "cloudstream/extensions").canonicalFile
            val safeName = plugin.internalName.replace(Regex("[^A-Za-z0-9_.-]"), "_")
                .take(80).ifBlank { throw IllegalArgumentException("Invalid extension name") }
            val directory = File(root, safeName).canonicalFile
            require(directory.parentFile == root) { "Invalid extension storage path" }
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("Could not create extension storage directory")
            }
            val temporary = File.createTempFile("extension-", ".download", directory)
            try {
                downloadToFile(sourceUrl, temporary)
                val expectedBytes = plugin.fileSize
                if (expectedBytes != null) require(temporary.length() == expectedBytes) {
                    "Extension package size does not match repository metadata"
                }
                plugin.fileHash?.let { expected ->
                    val normalized = expected.removePrefix("sha256-").lowercase(Locale.ROOT)
                    require(normalized.matches(Regex("[a-f0-9]{64}"))) { "Repository supplied an invalid SHA-256 value" }
                    require(sha256(temporary) == normalized) { "Extension package SHA-256 verification failed" }
                }
                val manifest = validateArchive(temporary)
                val destination = File(directory, "$safeName.cs3")
                val staged = File(directory, "$safeName.cs3.new")
                val backup = File(directory, "$safeName.cs3.bak")
                temporary.copyTo(staged, overwrite = true)
                try {
                    if (backup.exists()) backup.delete()
                    if (destination.exists() && !destination.renameTo(backup)) {
                        throw IllegalStateException("Could not preserve the previous extension package")
                    }
                    if (!staged.renameTo(destination)) {
                        if (backup.exists()) backup.renameTo(destination)
                        throw IllegalStateException("Could not commit installed extension package")
                    }
                    backup.delete()
                } finally {
                    staged.delete()
                    if (!destination.exists() && backup.exists()) backup.renameTo(destination)
                }
                InstalledCloudStreamExtension(
                    internalName = plugin.internalName,
                    displayName = manifest.name,
                    version = manifest.version,
                    packageFile = destination,
                    pluginClassName = manifest.pluginClassName,
                    requiresResources = manifest.requiresResources,
                    repositoryName = plugin.repositoryName
                )
            } finally {
                temporary.delete()
            }
        }

    private fun validateArchive(file: File): CloudStreamPluginManifest {
        ZipFile(file).use { zip ->
            val entries = zip.entries()
            var count = 0
            var totalUncompressed = 0L
            var manifestText: String? = null
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                count++
                require(count <= MAX_ARCHIVE_ENTRIES) { "Extension archive contains too many files" }
                val normalized = entry.name.replace('\\', '/')
                require(!normalized.startsWith("/") &&
                    normalized.split('/').none { it == ".." || it == "." }) {
                    "Extension archive contains an unsafe path"
                }
                if (!entry.isDirectory) {
                    totalUncompressed += entry.size.coerceAtLeast(0L)
                    require(totalUncompressed <= MAX_EXTENSION_BYTES * 4L) {
                        "Extension archive expands beyond the allowed size"
                    }
                    if (normalized == "manifest.json") {
                        require(entry.size in 1..64_000) { "Extension manifest has an invalid size" }
                        manifestText = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
                    }
                }
            }
            val raw = manifestText ?: throw IllegalArgumentException("Extension package has no root manifest.json")
            return CloudStreamPluginManifest.fromJson(JSONObject(raw))
        }
    }

    private fun readBounded(url: String, limit: Long): ByteArray {
        val connection = openHttps(url)
        try {
            val declared = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            require(declared <= limit || declared == -1L) { "Remote response exceeds the allowed size" }
            BufferedInputStream(connection.inputStream).use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= limit) { "Remote response exceeds the allowed size" }
                    output.write(buffer, 0, read)
                }
                return output.toByteArray()
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadToFile(url: String, destination: File) {
        val connection = openHttps(url)
        try {
            val declared = connection.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            require(declared == -1L || declared in 1..MAX_EXTENSION_BYTES) { "Extension package exceeds the limit" }
            BufferedInputStream(connection.inputStream).use { input ->
                FileOutputStream(destination).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        require(total <= MAX_EXTENSION_BYTES) { "Extension package exceeds the size limit" }
                        output.write(buffer, 0, read)
                    }
                    output.fd.sync()
                }
            }
            require(destination.length() > 0L && (declared == -1L || destination.length() == declared)) {
                "Extension download was incomplete"
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun openHttps(rawUrl: String): HttpURLConnection {
        var current = requireHttpsUrl(rawUrl)
        repeat(6) {
            val connection = URL(current).openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = CONNECT_TIMEOUT_MS
            connection.readTimeout = READ_TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "MultiPlayer-CloudStream-Extension-Manager")
            connection.setRequestProperty("Accept", "application/json, application/octet-stream, */*")
            val code = connection.responseCode
            if (code in 300..399) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                require(!location.isNullOrBlank()) { "Redirect response has no location" }
                current = resolveHttps(current, location)
            } else {
                if (code !in 200..299) {
                    connection.disconnect()
                    throw IllegalStateException("Repository server returned HTTP $code")
                }
                return connection
            }
        }
        throw IllegalStateException("Too many repository redirects")
    }

    private fun requireHttpsUrl(value: String): String {
        val parsed = URL(value.trim())
        require(parsed.protocol.equals("https", ignoreCase = true)) { "Only HTTPS repository and extension URLs are allowed" }
        require(parsed.host.isNotBlank() && parsed.userInfo == null) { "Repository URL is invalid" }
        return parsed.toExternalForm()
    }

    private fun resolveHttps(base: String, relative: String): String =
        requireHttpsUrl(URL(URL(base), relative).toExternalForm())

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

internal data class InstalledCloudStreamExtension(
    val internalName: String,
    val displayName: String,
    val version: Int,
    val packageFile: File,
    val pluginClassName: String,
    val requiresResources: Boolean,
    val repositoryName: String
)

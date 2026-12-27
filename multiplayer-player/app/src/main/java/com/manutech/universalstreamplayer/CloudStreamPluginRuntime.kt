package com.manutech.universalstreamplayer

import android.content.Context
import android.content.res.AssetManager
import android.content.res.Resources
import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.extractorApis
import dalvik.system.PathClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

/**
 * Executes installed CloudStream .cs3 packages against the pinned CloudStream 4.6.0 API.
 *
 * Extensions are arbitrary third-party code. This runtime only loads extensions after an
 * explicit install action, records their origin, and isolates provider calls with timeouts.
 */
internal class CloudStreamPluginRuntime(
    private val context: Context,
    private val repositoryClient: CloudStreamRepositoryClient = CloudStreamRepositoryClient(context)
) {
    companion object {
        private const val PREFS = "cloudstream_extension_runtime"
        private const val ENABLED_PROVIDERS = "enabled_provider_names"
        private const val PROVIDER_CALL_TIMEOUT_MS = 20_000L
        private const val MAX_CONCURRENT_PROVIDER_CALLS = 5
    }

    private data class LoadedPlugin(
        val file: File,
        val instance: BasePlugin,
        val classLoader: PathClassLoader,
        val manifest: CloudStreamPluginManifest
    )

    private val preferences by lazy {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }
    private val loaded = ConcurrentHashMap<String, LoadedPlugin>()

    init {
        // Initialize the shared CloudStream Requests client with normal TLS validation.
        // Do not use CloudStream's optional insecure-SSL client.
        app.baseClient = OkHttpClient.Builder()
            .followRedirects(true)
            .followSslRedirects(true)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    suspend fun install(plugin: CloudStreamSitePlugin): InstalledCloudStreamExtension = withContext(Dispatchers.IO) {
        val safeName = plugin.internalName.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            .take(80).ifBlank { throw IllegalArgumentException("Invalid extension name") }
        val folder = File(context.filesDir, "cloudstream/extensions/$safeName")
        val existing = File(folder, "$safeName.cs3")
        val backup = if (existing.isFile) File.createTempFile("extension-rollback-", ".cs3", context.cacheDir) else null
        if (backup != null) existing.copyTo(backup, overwrite = true)
        try {
            if (existing.exists()) unload(existing)
            val installed = repositoryClient.installExtension(plugin)
            load(installed.packageFile)
            installed
        } catch (error: Throwable) {
            val installedPath = File(folder, "$safeName.cs3")
            if (backup != null && backup.isFile) {
                backup.copyTo(installedPath, overwrite = true)
                runCatching { load(installedPath) }
            } else {
                installedPath.delete()
            }
            throw error
        } finally {
            backup?.delete()
        }
    }

    suspend fun loadInstalledExtensions(): List<String> = withContext(Dispatchers.IO) {
        val root = File(context.filesDir, "cloudstream/extensions")
        if (!root.exists()) return@withContext emptyList()
        val loadedNames = mutableListOf<String>()
        val folders = root.listFiles()?.filter { it.isDirectory }.orEmpty()
        for (folder in folders) {
            val packages = folder.listFiles { file -> file.isFile && file.extension.equals("cs3", true) }.orEmpty()
            for (file in packages) {
                val loadedOk = runCatching { load(file) }.getOrDefault(false)
                if (loadedOk) loadedNames.add(file.nameWithoutExtension)
            }
        }
        loadedNames
    }

    suspend fun load(packageFile: File): Boolean = withContext(Dispatchers.IO) {
        val canonical = packageFile.canonicalFile
        val extensionsRoot = File(context.filesDir, "cloudstream/extensions").canonicalFile
        require(canonical.path.startsWith(extensionsRoot.path + File.separator)) {
            "Extension package is outside the private extension directory"
        }
        if (!canonical.isFile || !canonical.extension.equals("cs3", true)) return@withContext false
        if (loaded.containsKey(canonical.path)) return@withContext true

        val manifest = readManifest(canonical)
        val loader = PathClassLoader(canonical.absolutePath, context.classLoader)
        try {
            val pluginClass = loader.loadClass(manifest.pluginClassName)
            require(BasePlugin::class.java.isAssignableFrom(pluginClass)) {
                "Extension class does not implement the pinned CloudStream BasePlugin API"
            }
            val instance = pluginClass.getDeclaredConstructor().newInstance() as BasePlugin
            instance.filename = canonical.absolutePath
            if (manifest.requiresResources && instance is Plugin) {
                val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
                val addAssetPath = AssetManager::class.java.getMethod("addAssetPath", String::class.java)
                addAssetPath.invoke(assets, canonical.absolutePath)
                instance.resources = Resources(
                    assets,
                    context.resources.displayMetrics,
                    context.resources.configuration
                )
            }
            loaded[canonical.path] = LoadedPlugin(canonical, instance, loader, manifest)
            if (instance is Plugin) instance.load(context) else instance.load()
            true
        } catch (error: Throwable) {
            loaded.remove(canonical.path)
            runCatching {
                val failedProviders = APIHolder.allProviders.filter { it.sourcePlugin == canonical.absolutePath }
                failedProviders.forEach { APIHolder.removePluginMapping(it) }
                APIHolder.allProviders.removeAll { it.sourcePlugin == canonical.absolutePath }
                extractorApis.removeAll { it.sourcePlugin == canonical.absolutePath }
            }
            throw IllegalStateException("Could not load CloudStream extension " + manifest.name, error)
        }
    }

    suspend fun unload(packageFile: File): Boolean = withContext(Dispatchers.IO) {
        val path = packageFile.canonicalPath
        val plugin = loaded.remove(path) ?: return@withContext true
        runCatching { plugin.instance.beforeUnload() }
        val ownedProviders = APIHolder.allProviders.filter { it.sourcePlugin == path }
        ownedProviders.forEach { provider ->
            runCatching { APIHolder.removePluginMapping(provider) }
        }
        APIHolder.allProviders.removeAll { it.sourcePlugin == path }
        extractorApis.removeAll { it.sourcePlugin == path }
        val remainingEnabled = enabledProviderNames() - ownedProviders.map { it.name }.toSet()
        preferences.edit().putStringSet(ENABLED_PROVIDERS, remainingEnabled).apply()
        true
    }

    fun installedVersion(internalName: String): Int? {
        val safeName = internalName.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80)
        val file = File(context.filesDir, "cloudstream/extensions/$safeName/$safeName.cs3")
        return if (file.isFile) runCatching { readManifest(file).version }.getOrNull() else null
    }

    fun installedPackageFiles(): List<File> {
        val root = File(context.filesDir, "cloudstream/extensions")
        return root.listFiles()?.filter { it.isDirectory }
            ?.flatMap { folder -> folder.listFiles { file -> file.isFile && file.extension.equals("cs3", true) }?.toList() ?: emptyList() }
            ?: emptyList()
    }

    suspend fun removeExtension(packageFile: File): Boolean {
        val canonical = packageFile.canonicalFile
        val root = File(context.filesDir, "cloudstream/extensions").canonicalFile
        require(canonical.path.startsWith(root.path + File.separator)) {
            "Extension package is outside the private extension directory"
        }
        unload(canonical)
        return withContext(Dispatchers.IO) {
            canonical.delete()
        }
    }

    fun providers(): List<MainAPI> {
        val loadedPaths = loaded.keys.toSet()
        return APIHolder.allProviders
            .filter { provider -> provider.sourcePlugin?.let { it in loadedPaths } == true }
            .distinctBy { it.name }
            .sortedBy { it.name.lowercase() }
    }

    fun enabledProviderNames(): Set<String> =
        preferences.getStringSet(ENABLED_PROVIDERS, emptySet())?.toSet() ?: emptySet()

    fun setProviderEnabled(providerName: String, enabled: Boolean) {
        require(providers().any { it.name == providerName }) { "Provider is not currently installed" }
        val updated = enabledProviderNames().toMutableSet()
        if (enabled) updated.add(providerName) else updated.remove(providerName)
        preferences.edit().putStringSet(ENABLED_PROVIDERS, updated).apply()
    }

    fun activeProviders(): List<MainAPI> {
        val enabled = enabledProviderNames()
        return providers().filter { it.name in enabled }
    }

    suspend fun loadHomeSections(): List<CloudStreamHomeSection> {
        val providers = activeProviders().filter { it.hasMainPage }.take(50)
        return coroutineScope {
            providers.chunked(MAX_CONCURRENT_PROVIDER_CALLS).flatMap { group ->
                group.map { provider ->
                    async(Dispatchers.IO) {
                        runCatching {
                            withTimeout(PROVIDER_CALL_TIMEOUT_MS) {
                                provider.mainPage.take(6).flatMap { page ->
                                    val request = MainPageRequest(page.name, page.data, page.horizontalImages)
                                    provider.getMainPage(1, request)?.items.orEmpty().map { section ->
                                        CloudStreamHomeSection(
                                            providerName = provider.name,
                                            sectionName = section.name,
                                            items = section.list
                                        )
                                    }
                                }
                            }
                        }.getOrDefault(emptyList())
                    }
                }.awaitAll().flatten()
            }
        }
    }

    suspend fun searchAll(query: String): List<CloudStreamSearchHit> {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return emptyList()
        val providers = activeProviders().take(100)
        return coroutineScope {
            providers.chunked(MAX_CONCURRENT_PROVIDER_CALLS).flatMap { group ->
                group.map { provider ->
                    async(Dispatchers.IO) {
                        runCatching {
                            withTimeout(PROVIDER_CALL_TIMEOUT_MS) {
                                provider.search(cleaned).orEmpty().map { response ->
                                    CloudStreamSearchHit(provider.name, response)
                                }
                            }
                        }.getOrDefault(emptyList())
                    }
                }.awaitAll().flatten()
            }
        }
    }

    suspend fun loadDetails(hit: CloudStreamSearchHit): LoadResponse? = withContext(Dispatchers.IO) {
        val provider = activeProviders().firstOrNull { it.name == hit.providerName }
            ?: throw IllegalStateException("The selected provider is disabled")
        withTimeout(PROVIDER_CALL_TIMEOUT_MS) {
            provider.load(hit.response.url)
        }
    }

    suspend fun extractLinks(
        providerName: String,
        data: String,
        onSubtitle: (SubtitleFile) -> Unit = {}
    ): List<ExtractorLink> = withContext(Dispatchers.IO) {
        val provider = activeProviders().firstOrNull { it.name == providerName }
            ?: throw IllegalStateException("The selected provider is disabled")
        val links = mutableListOf<ExtractorLink>()
        withTimeout(60_000L) {
            provider.loadLinks(
                data = data,
                isCasting = false,
                subtitleCallback = onSubtitle,
                callback = { link -> synchronized(links) { links.add(link) } }
            )
        }
        links.distinctBy { it.url to it.quality }.sortedByDescending { it.quality }
    }

    private fun readManifest(file: File): CloudStreamPluginManifest {
        ZipFile(file).use { zip ->
            val entry = zip.getEntry("manifest.json")
                ?: throw IllegalArgumentException("Extension package has no manifest.json")
            require(!entry.isDirectory && entry.size in 1..64_000) {
                "Extension manifest has an invalid size"
            }
            val text = zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readText() }
            return CloudStreamPluginManifest.fromJson(JSONObject(text))
        }
    }
}

internal data class CloudStreamSearchHit(
    val providerName: String,
    val response: SearchResponse
)

internal data class CloudStreamHomeSection(
    val providerName: String,
    val sectionName: String,
    val items: List<SearchResponse>
)

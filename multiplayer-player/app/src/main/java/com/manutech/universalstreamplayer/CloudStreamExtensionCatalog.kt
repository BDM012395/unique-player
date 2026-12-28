package com.manutech.universalstreamplayer

import android.content.Context
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

/** Persists user-added repository URLs and provides a merged available-extension catalogue. */
internal class CloudStreamExtensionCatalog(
    context: Context,
    private val client: CloudStreamRepositoryClient = CloudStreamRepositoryClient(context)
) {
    companion object {
        private const val PREFS = "cloudstream_extension_catalog"
        private const val REPOSITORIES = "repository_urls"
    }

    private val preferences = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val repositoryCache = ConcurrentHashMap<String, CloudStreamRepository>()

    fun repositoryUrls(): List<String> =
        preferences.getString(REPOSITORIES, "[]")
            ?.let { raw -> runCatching { JSONArray(raw) }.getOrNull() }
            ?.let { array -> (0 until array.length()).mapNotNull { array.optString(it).takeIf(String::isNotBlank) } }
            ?: emptyList()

    suspend fun addRepository(url: String): CloudStreamRepository {
        val repository = client.fetchRepository(url)
        val urls = (repositoryUrls() + repository.manifestUrl).distinct()
        saveRepositoryUrls(urls)
        repositoryCache[repository.manifestUrl] = repository
        return repository
    }

    fun removeRepository(url: String) {
        saveRepositoryUrls(repositoryUrls().filterNot { it == url })
        repositoryCache.remove(url)
    }

    suspend fun availableExtensions(): List<CloudStreamSitePlugin> {
        val all = mutableListOf<CloudStreamSitePlugin>()
        for (url in repositoryUrls()) {
            val repository = runCatching {
                repositoryCache[url] ?: client.fetchRepository(url).also { repositoryCache[url] = it }
            }.getOrNull() ?: continue
            runCatching { client.fetchExtensions(repository) }
                .getOrDefault(emptyList())
                .let(all::addAll)
        }
        return all.distinctBy { it.internalName.lowercase() }
            .sortedWith(compareBy({ it.repositoryName.lowercase() }, { it.name.lowercase() }))
    }

    private fun saveRepositoryUrls(urls: List<String>) {
        val json = JSONArray()
        urls.distinct().forEach(json::put)
        preferences.edit().putString(REPOSITORIES, json.toString()).apply()
    }
}

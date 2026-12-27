package com.manutech.universalstreamplayer

import org.json.JSONObject

/**
 * Models for the public CloudStream repository manifest format.
 *
 * These describe repository metadata only; loading executable .cs3 extensions
 * requires the pinned CloudStream API runtime and is handled separately.
 */
internal data class CloudStreamRepository(
    val name: String,
    val description: String?,
    val iconUrl: String?,
    val manifestVersion: Int,
    val pluginLists: List<String>,
    val manifestUrl: String
) {
    companion object {
        fun fromJson(json: JSONObject, manifestUrl: String): CloudStreamRepository {
            val name = json.optString("name").trim()
            require(name.isNotEmpty()) { "Repository name is missing" }
            val manifestVersion = json.optInt("manifestVersion", 1)
            require(manifestVersion == 1) { "Unsupported repository manifest version: $manifestVersion" }
            val list = json.optJSONArray("pluginLists")
                ?: throw IllegalArgumentException("Repository pluginLists is missing")
            val pluginLists = buildList {
                for (i in 0 until list.length()) {
                    val value = list.optString(i).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
            require(pluginLists.isNotEmpty()) { "Repository contains no plugin lists" }
            return CloudStreamRepository(
                name = name,
                description = json.optString("description").takeIf { it.isNotBlank() },
                iconUrl = json.optString("iconUrl").takeIf { it.isNotBlank() },
                manifestVersion = manifestVersion,
                pluginLists = pluginLists,
                manifestUrl = manifestUrl
            )
        }
    }
}

internal data class CloudStreamSitePlugin(
    val url: String,
    val status: Int,
    val version: Int,
    val apiVersion: Int,
    val name: String,
    val internalName: String,
    val authors: List<String>,
    val description: String?,
    val repositoryUrl: String?,
    val language: String?,
    val iconUrl: String?,
    val fileSize: Long?,
    val fileHash: String?,
    val repositoryName: String
) {
    companion object {
        fun fromJson(json: JSONObject, repositoryName: String): CloudStreamSitePlugin {
            val url = json.optString("url").trim()
            val name = json.optString("name").trim()
            val internalName = json.optString("internalName").trim()
            require(url.isNotEmpty() && name.isNotEmpty() && internalName.isNotEmpty()) {
                "Extension entry is missing url, name, or internalName"
            }
            val status = json.optInt("status", 1)
            require(status in 0..3) { "Invalid extension status" }
            val apiVersion = json.optInt("apiVersion", 1)
            require(apiVersion == 1) { "Unsupported CloudStream extension API version: $apiVersion" }
            val extensionVersion = json.optInt("version", 1)
            require(extensionVersion == -1 || extensionVersion >= 1) { "Extension version is invalid" }
            val authorsJson = json.optJSONArray("authors")
            val authors = buildList {
                if (authorsJson != null) for (i in 0 until authorsJson.length()) {
                    authorsJson.optString(i).trim().takeIf { it.isNotEmpty() }?.let(::add)
                }
            }
            return CloudStreamSitePlugin(
                url = url,
                status = status,
                version = extensionVersion,
                apiVersion = apiVersion,
                name = name,
                internalName = internalName,
                authors = authors,
                description = json.optString("description").takeIf { it.isNotBlank() },
                repositoryUrl = json.optString("repositoryUrl").takeIf { it.isNotBlank() },
                language = json.optString("language").takeIf { it.isNotBlank() },
                iconUrl = json.optString("iconUrl").takeIf { it.isNotBlank() },
                fileSize = json.optLong("fileSize").takeIf { it > 0L },
                fileHash = json.optString("fileHash").takeIf { it.isNotBlank() },
                repositoryName = repositoryName
            )
        }
    }
}

internal data class CloudStreamPluginManifest(
    val name: String,
    val pluginClassName: String,
    val version: Int,
    val requiresResources: Boolean
) {
    companion object {
        fun fromJson(json: JSONObject): CloudStreamPluginManifest {
            val name = json.optString("name").trim()
            val className = json.optString("pluginClassName").trim()
            require(name.isNotEmpty() && className.isNotEmpty()) {
                "Extension manifest must contain name and pluginClassName"
            }
            require(className.matches(Regex("[A-Za-z_$][A-Za-z0-9_$.]*"))) {
                "Extension plugin class name is invalid"
            }
            val version = json.optInt("version", 1)
            require(version >= 1) { "Extension manifest version must be positive" }
            return CloudStreamPluginManifest(
                name = name,
                pluginClassName = className,
                version = version,
                requiresResources = json.optBoolean("requiresResources", false)
            )
        }
    }
}

/** Stable, collision-resistant private folder name for an extension internalName. */
internal fun cloudStreamSafeFolderName(internalName: String): String {
    val base = internalName.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        .take(60).ifBlank { "extension" }
    val digest = java.security.MessageDigest.getInstance("SHA-256")
        .digest(internalName.toByteArray(Charsets.UTF_8))
        .take(6).joinToString("") { "%02x".format(it) }
    return "$base-$digest"
}

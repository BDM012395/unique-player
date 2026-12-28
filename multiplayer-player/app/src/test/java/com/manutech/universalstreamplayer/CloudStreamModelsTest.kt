package com.manutech.universalstreamplayer

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudStreamModelsTest {
    @Test
    fun parsesRepositoryManifestAndPluginListUrls() {
        val repository = CloudStreamRepository.fromJson(
            JSONObject()
                .put("name", "Example Repo")
                .put("manifestVersion", 1)
                .put("pluginLists", JSONArray().put("plugins.json")),
            "https://example.org/repo.json"
        )

        assertEquals("Example Repo", repository.name)
        assertEquals(listOf("plugins.json"), repository.pluginLists)
    }

    @Test
    fun rejectsUnsupportedRepositoryManifestVersion() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudStreamRepository.fromJson(
                JSONObject()
                    .put("name", "Example Repo")
                    .put("manifestVersion", 2)
                    .put("pluginLists", JSONArray().put("plugins.json")),
                "https://example.org/repo.json"
            )
        }
    }

    @Test
    fun parsesCloudStreamPluginManifest() {
        val manifest = CloudStreamPluginManifest.fromJson(
            JSONObject()
                .put("name", "Example Provider")
                .put("pluginClassName", "org.example.ExamplePlugin")
                .put("version", 7)
                .put("requiresResources", true)
        )

        assertEquals("Example Provider", manifest.name)
        assertEquals("org.example.ExamplePlugin", manifest.pluginClassName)
        assertEquals(7, manifest.version)
        assertTrue(manifest.requiresResources)
    }

    @Test
    fun rejectsInvalidPluginClassNames() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudStreamPluginManifest.fromJson(
                JSONObject()
                    .put("name", "Unsafe")
                    .put("pluginClassName", "../Unsafe")
            )
        }
    }

    @Test
    fun parsesExtensionMetadataAndChecksum() {
        val extension = CloudStreamSitePlugin.fromJson(
            JSONObject()
                .put("url", "https://example.org/provider.cs3")
                .put("status", 1)
                .put("version", 4)
                .put("apiVersion", 1)
                .put("name", "Example Provider")
                .put("internalName", "exampleprovider")
                .put("authors", JSONArray().put("Example Author"))
                .put("fileHash", "sha256-" + "a".repeat(64)),
            "Example Repo"
        )

        assertEquals("exampleprovider", extension.internalName)
        assertEquals(4, extension.version)
        assertEquals("Example Repo", extension.repositoryName)
        assertEquals(1, extension.authors.size)
        assertTrue(extension.fileHash!!.startsWith("sha256-"))
    }

    @Test
    fun rejectsUnavailableExtensionStatus() {
        assertThrows(IllegalArgumentException::class.java) {
            CloudStreamSitePlugin.fromJson(
                JSONObject()
                    .put("url", "https://example.org/provider.cs3")
                    .put("status", 9)
                    .put("name", "Example Provider")
                    .put("internalName", "exampleprovider"),
                "Example Repo"
            )
        }
    }
}

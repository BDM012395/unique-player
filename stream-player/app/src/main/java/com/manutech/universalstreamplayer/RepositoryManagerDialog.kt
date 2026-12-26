package com.manutech.universalstreamplayer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Reads CloudStream repository manifests and plugin metadata.
 * Third-party .cs3 code is deliberately not executed by this catalog browser.
 */
class RepositoryManagerDialog(private val context: Context) {
    private val prefs = context.getSharedPreferences("provider_repositories", Context.MODE_PRIVATE)
    private val executor = Executors.newSingleThreadExecutor()
    private val repos = linkedMapOf<String, String>()
    private val providers = mutableListOf<Provider>()
    private lateinit var status: TextView
    private lateinit var repoList: LinearLayout
    private lateinit var providerList: LinearLayout
    private lateinit var providerSearch: EditText
    private lateinit var dialog: AlertDialog

    private data class Provider(
        val name: String, val description: String, val language: String,
        val types: String, val version: String, val repository: String,
        val downloadUrl: String, val state: Int, val internalName: String,
        val fileSize: Long, val fileHash: String, val apiVersion: Int
    )

    fun show() {
        loadSaved()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 12)
        }
        status = TextView(context).apply {
            text = "Repositories are checked for manifests and provider catalogs."
            textSize = 12f
            setTextColor(Color.LTGRAY)
        }
        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val add = Button(context).apply { text = "ADD REPOSITORY"; setOnClickListener { addRepository() } }
        val refresh = Button(context).apply { text = "REFRESH"; setOnClickListener { refreshAll() } }
        actions.addView(add, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        actions.addView(refresh, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val content = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(TextView(context).apply { text = "SAVED REPOSITORIES"; textSize = 13f; setTextColor(0xFF21D18B.toInt()) })
        repoList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(repoList)
        content.addView(TextView(context).apply { text = "PROVIDER CATALOG • METADATA ONLY"; textSize = 13f; setTextColor(0xFF21D18B.toInt()) })
        providerSearch = EditText(context).apply {
            hint = "Filter providers by name, language or type"
            setSingleLine(true)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = renderProviders()
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
        }
        content.addView(providerSearch)
        providerList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        content.addView(providerList)
        val scroll = ScrollView(context).apply { addView(content) }
        root.addView(status)
        root.addView(actions)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        dialog = AlertDialog.Builder(context).setTitle("Provider Repository Manager")
            .setView(root).setNegativeButton("CLOSE", null).create()
        dialog.setOnDismissListener { executor.shutdownNow() }
        dialog.show()
        dialog.window?.setLayout((context.resources.displayMetrics.widthPixels * 0.94f).toInt(), (context.resources.displayMetrics.heightPixels * 0.82f).toInt())
        renderRepos()
        refreshAll()
    }

    private fun loadSaved() {
        repos.clear()
        val raw = prefs.getString("repositories", null)
        if (raw.isNullOrBlank()) {
            repos["CloudStream Official"] = "https://raw.githubusercontent.com/recloudstream/extensions/master/repo.json"
            repos["MegaRepo"] = "https://raw.githubusercontent.com/self-similarity/MegaRepo/builds/repo.json"
            repos["Megix / CSX"] = "https://raw.githubusercontent.com/SaurabhKaperwan/CSX/builds/CS.json"
            repos["Phisher Repo"] = "https://raw.githubusercontent.com/phisher98/cloudstream-extensions-phisher/builds/repo.json"
            save()
        } else {
            try {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) { val key = keys.next(); repos[key] = obj.optString(key) }
            } catch (_: Exception) { }
        }
    }

    private fun save() {
        val obj = JSONObject()
        repos.forEach { (name, url) -> obj.put(name, url) }
        prefs.edit().putString("repositories", obj.toString()).apply()
    }

    private fun addRepository() {
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(20, 8, 20, 0) }
        val name = EditText(context).apply { hint = "Repository name" }
        val url = EditText(context).apply { hint = "HTTPS repo.json URL"; setSingleLine(true) }
        box.addView(name); box.addView(url)
        AlertDialog.Builder(context).setTitle("Add repository").setView(box)
            .setPositiveButton("ADD") { _, _ ->
                val n = name.text.toString().trim()
                val u = url.text.toString().trim()
                try {
                    require(n.isNotBlank()) { "Enter a repository name." }
                    validateHttpsUrl(u)
                    repos[n] = u
                    save()
                    refreshAll()
                } catch (e: Exception) {
                    status.text = e.message ?: "Invalid repository URL."
                }
            }.setNegativeButton("CANCEL", null).show()
    }

    private fun refreshAll() {
        providers.clear()
        renderRepos()
        status.text = "Checking ${repos.size} repositories…"
        val snapshot = repos.toMap()
        executor.execute {
            var loaded = 0
            val errors = mutableListOf<String>()
            val discovered = mutableListOf<Provider>()
            snapshot.forEach { (name, manifestUrl) ->
                try {
                    val manifest = JSONObject(readHttps(manifestUrl))
                    val pluginLists = manifest.optJSONArray("pluginLists") ?: JSONArray()
                    for (i in 0 until pluginLists.length()) {
                        val catalogUrl = pluginLists.optString(i)
                        validateHttpsUrl(catalogUrl)
                        val array = JSONArray(readHttps(catalogUrl))
                        for (j in 0 until array.length()) {
                            val item = array.optJSONObject(j) ?: continue
                            val providerUrl = item.optString("url", "").trim()
                            // Provider package URLs are displayed only; still validate them before
                            // retaining metadata so a malformed or non-HTTPS link is never surfaced
                            // as an installable provider in the UI.
                            validateHttpsUrl(providerUrl)
                            discovered.add(Provider(
                                item.optString("name", item.optString("internalName", "Unknown provider")),
                                item.optString("description", ""),
                                item.optString("language", "—"),
                                item.optJSONArray("tvTypes")?.join(", ") ?: "—",
                                item.optString("version", "—"),
                                name,
                                providerUrl,
                                item.optInt("status", 0),
                                item.optString("internalName", item.optString("name", "provider")),
                                item.optLong("fileSize", -1L),
                                item.optString("fileHash", ""),
                                item.optInt("apiVersion", -1)
                            ))
                        }
                    }
                    loaded++
                } catch (e: Exception) { errors.add("$name: ${e.message ?: "unavailable"}") }
            }
            runOn {
                providers.clear()
                providers.addAll(discovered)
                status.text = "Loaded $loaded / ${snapshot.size} repositories • ${discovered.size} provider entries" +
                    if (errors.isEmpty()) "" else "\nSome repositories could not be reached."
                renderProviders()
            }
        }
    }

    private fun loadRepository(name: String, manifestUrl: String) {
        status.text = "Checking $name…"
        executor.execute {
            try {
                val manifest = JSONObject(readHttps(manifestUrl))
                val pluginLists = manifest.optJSONArray("pluginLists") ?: JSONArray()
                val found = mutableListOf<Provider>()
                for (i in 0 until pluginLists.length()) {
                    val catalogUrl = pluginLists.optString(i)
                    validateHttpsUrl(catalogUrl)
                    val array = JSONArray(readHttps(catalogUrl))
                    for (j in 0 until array.length()) {
                        val item = array.optJSONObject(j) ?: continue
                        val providerUrl = item.optString("url", "").trim()
                        validateHttpsUrl(providerUrl)
                        found.add(Provider(item.optString("name", item.optString("internalName", "Unknown")),
                            item.optString("description", ""), item.optString("language", "—"),
                            item.optJSONArray("tvTypes")?.join(", ") ?: "—", item.optString("version", "—"),
                            name, providerUrl, item.optInt("status", 0),
                            item.optString("internalName", item.optString("name", "provider")),
                            item.optLong("fileSize", -1L), item.optString("fileHash", ""),
                            item.optInt("apiVersion", -1)))
                    }
                }
                providers.removeAll { it.repository == name }
                providers.addAll(found)
                runOn { status.text = "$name: ${found.size} providers found."; renderProviders() }
            } catch (e: Exception) { runOn { status.text = "$name could not be loaded: ${e.message}" } }
        }
    }

    private fun validateHttpsUrl(address: String) {
        val uri = java.net.URI(address)
        require(uri.scheme.equals("https", ignoreCase = true)) { "HTTPS required" }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null) { "URL host is invalid" }
        val host = uri.host.lowercase()
        require(host != "localhost" && !host.endsWith(".localhost") && !host.endsWith(".local")) {
            "Local network hosts are not allowed"
        }
        require(!host.matches(Regex("[0-9.]+")) && !host.contains(":")) {
            "Use a public domain name, not an IP address"
        }
        require(uri.port == -1 || uri.port == 443) { "Only standard HTTPS port 443 is allowed" }
        require(uri.rawFragment == null) { "URL fragments are not supported" }
    }

    private fun readHttps(address: String): String {
        validateHttpsUrl(address)
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 12000
        connection.readTimeout = 18000
        connection.instanceFollowRedirects = false
        connection.requestMethod = "GET"
        connection.setRequestProperty("User-Agent", "UniversalPlayer/1.9.7")
        connection.setRequestProperty("Accept", "application/json")
        return try {
            val code = connection.responseCode
            require(code in 200..299) {
                if (code in 300..399) "Redirect blocked for security" else "HTTP $code"
            }
            require(connection.contentLengthLong <= MAX_RESPONSE_BYTES) { "Repository response is too large" }
            connection.inputStream.use { input ->
                val output = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    require(total <= MAX_RESPONSE_BYTES) { "Repository response exceeds size limit" }
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }
        } finally { connection.disconnect() }
    }


    private fun renderRepos() {
        if (!::repoList.isInitialized) return
        repoList.removeAllViews()
        repos.forEach { (name, address) ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(8, 8, 8, 8)
            }
            row.addView(TextView(context).apply {
                text = name
                textSize = 15f
                setTextColor(Color.WHITE)
            })
            row.addView(TextView(context).apply {
                text = address
                textSize = 10f
                setTextColor(Color.LTGRAY)
            })
            row.addView(TextView(context).apply {
                text = "REMOVE"
                textSize = 10f
                setTextColor(0xFFFF8A80.toInt())
                gravity = Gravity.END
                setOnClickListener {
                    repos.remove(name)
                    save()
                    providers.removeAll { it.repository == name }
                    renderRepos()
                    renderProviders()
                }
            })
            repoList.addView(row)
        }
    }

    private fun renderProviders() {
        if (!::providerList.isInitialized) return
        providerList.removeAllViews()
        val query = if (::providerSearch.isInitialized) providerSearch.text.toString().trim().lowercase() else ""
        providers.asSequence()
            .filter { provider ->
                query.isBlank() || listOf(provider.name, provider.description, provider.language,
                    provider.types, provider.repository, provider.internalName)
                    .any { it.lowercase().contains(query) }
            }
            .sortedBy { it.name.lowercase() }
            .forEach { provider ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(10, 9, 10, 9)
            }
            card.addView(TextView(context).apply {
                text = provider.name
                textSize = 14f
                setTextColor(Color.WHITE)
            })
            card.addView(TextView(context).apply {
                text = "${provider.repository} • ${provider.language} • v${provider.version} • metadata API ${provider.apiVersion}\n${provider.types}\n${provider.description}\nNot installed • not executable\nPackage URL validated (HTTPS)\nMetadata compatibility only; no provider runtime is available"
                textSize = 11f
                setTextColor(Color.LTGRAY)
            })
            val packageKey = provider.internalName.replace(Regex("[^A-Za-z0-9_.-]"), "_")
            val versionKey = provider.version.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(40)
            val hashKey = provider.fileHash.removePrefix("sha256-").take(12).lowercase()
            // Keep repository, internal name, version and content hash in the path.
            // A refreshed provider version must not be mistaken for an already
            // staged older package, and two repositories must never overwrite each other.
            val repositoryKey = java.security.MessageDigest.getInstance("SHA-256")
                .digest(provider.repository.toByteArray(Charsets.UTF_8))
                .take(8).joinToString("") { "%02x".format(it) }
            val stagedFile = java.io.File(
                context.filesDir,
                "provider_packages/$repositoryKey/${packageKey}_${versionKey}_${hashKey}.cs3"
            )
            val packageButton = Button(context).apply {
                text = if (stagedFile.exists()) "THIS VERSION DOWNLOADED • RUNTIME PENDING" else "DOWNLOAD VERIFIED PACKAGE"
                isEnabled = provider.state != 0 && provider.fileSize in 1..MAX_PLUGIN_BYTES &&
                    provider.fileHash.matches(Regex("(?i)^sha256-[0-9a-f]{64}$")) &&
                    provider.apiVersion == SUPPORTED_REPOSITORY_METADATA_API_VERSION && !stagedFile.exists()
                setOnClickListener { downloadVerifiedPackage(provider, stagedFile) }
            }
            card.addView(packageButton)
            providerList.addView(card)
        }
        if (providers.isEmpty()) providerList.addView(TextView(context).apply {
            text = "No providers loaded yet. Check repository URLs or refresh."
            setTextColor(Color.LTGRAY)
        })
    }

    /**
     * Stages a provider package only after HTTPS, declared-size and SHA-256 verification.
     * This does NOT load or execute the downloaded code; runtime integration is a separate phase.
     */
    private fun downloadVerifiedPackage(provider: Provider, destination: java.io.File) {
        if (provider.state == 0) { status.text = "This provider is disabled by its repository."; return }
        if (provider.apiVersion != SUPPORTED_REPOSITORY_METADATA_API_VERSION) {
            status.text = "Download blocked: repository metadata API v${provider.apiVersion} is not recognized."
            return
        }
        if (provider.fileSize !in 1..MAX_PLUGIN_BYTES ||
            !provider.fileHash.matches(Regex("(?i)^sha256-[0-9a-f]{64}$"))) {
            status.text = "Download blocked: repository did not provide a valid size and SHA-256."
            return
        }
        status.text = "Downloading and verifying ${provider.name}…"
        executor.execute {
            var temp: java.io.File? = null
            var backup: java.io.File? = null
            try {
                validateHttpsUrl(provider.downloadUrl)
                val parent = destination.parentFile
                    ?: throw IllegalStateException("Package destination has no parent directory")
                require(parent.exists() || parent.mkdirs()) { "Could not create package directory" }
                temp = java.io.File.createTempFile(destination.name + ".", ".part", parent)
                val connection = URL(provider.downloadUrl).openConnection() as HttpURLConnection
                connection.connectTimeout = 15000
                connection.readTimeout = 30000
                connection.instanceFollowRedirects = false
                connection.requestMethod = "GET"
                connection.setRequestProperty("User-Agent", "UNIQUE-PLAYER")
                try {
                    val code = connection.responseCode
                    require(code in 200..299) { if (code in 300..399) "Package redirect blocked" else "Package HTTP $code" }
                    require(connection.contentLengthLong == provider.fileSize) { "Package size does not match repository metadata" }
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    var total = 0L
                    connection.inputStream.use { input ->
                        temp!!.outputStream().buffered().use { output ->
                            val buffer = ByteArray(16384)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= MAX_PLUGIN_BYTES && total <= provider.fileSize) { "Package exceeds allowed size" }
                                digest.update(buffer, 0, count)
                                output.write(buffer, 0, count)
                            }
                        }
                    }
                    require(total == provider.fileSize) { "Downloaded package is incomplete" }
                    val actualHash = "sha256-" + digest.digest().joinToString("") { "%02x".format(it) }
                    require(actualHash.equals(provider.fileHash, ignoreCase = true)) { "SHA-256 verification failed" }
                    validateCloudStreamPackage(temp!!)
                    // Preserve any previously staged package until the new verified
                    // archive is safely moved into place. Roll back if the final rename fails.
                    if (destination.exists()) {
                        backup = java.io.File.createTempFile(destination.name + ".", ".bak", parent)
                        require(backup!!.delete() && destination.renameTo(backup!!)) {
                            "Could not preserve the previously downloaded package"
                        }
                    }
                    if (!temp!!.renameTo(destination)) {
                        backup?.takeIf { it.exists() }?.renameTo(destination)
                        throw IllegalStateException("Could not save verified package")
                    }
                    temp = null
                    backup?.delete()
                    backup = null
                    runOn {
                        status.text = "${provider.name}: package downloaded and verified. Runtime is not enabled yet."
                        renderProviders()
                    }
                } finally { connection.disconnect() }
            } catch (e: Exception) {
                temp?.delete()
                backup?.takeIf { it.exists() }?.let { saved ->
                    if (!destination.exists()) saved.renameTo(destination) else saved.delete()
                }
                runOn { status.text = "${provider.name}: download rejected — ${e.message ?: "verification error"}" }
            }
        }
    }
    /**
     * Performs bounded, non-executing inspection of the CloudStream .cs3 ZIP.
     * This validates the v4.8.0 manifest shape only; it does not load classes,
     * prove ABI compatibility, or make untrusted provider code safe to execute.
     */
    private fun validateCloudStreamPackage(file: java.io.File) {
        val seen = HashSet<String>()
        var manifestBytes: ByteArray? = null
        var classesDexBytes = 0L
        var entryCount = 0
        var expandedBytes = 0L
        java.util.zip.ZipInputStream(file.inputStream().buffered()).use { zip ->
            val buffer = ByteArray(8192)
            while (true) {
                val entry = zip.nextEntry ?: break
                entryCount++
                require(entryCount <= MAX_PACKAGE_ENTRIES) { "Package contains too many ZIP entries" }
                val name = entry.name
                require(name.isNotBlank() && !name.startsWith("/") && !name.startsWith("\\\\") &&
                    !name.split('/').any { it == ".." } && !name.contains('\\')) {
                    "Package contains an unsafe ZIP entry path"
                }
                require(seen.add(name)) { "Package contains duplicate ZIP entries" }
                if (!entry.isDirectory) {
                    val isManifest = name == "manifest.json"
                    val isClassesDex = name == "classes.dex"
                    val captured = if (isManifest) java.io.ByteArrayOutputStream() else null
                    var entryBytes = 0L
                    while (true) {
                        val count = zip.read(buffer)
                        if (count < 0) break
                        entryBytes += count
                        expandedBytes += count
                        require(expandedBytes <= MAX_EXPANDED_PACKAGE_BYTES) {
                            "Package expands beyond the allowed inspection limit"
                        }
                        if (isManifest) {
                            require(entryBytes <= MAX_MANIFEST_BYTES) { "Plugin manifest is too large" }
                            captured!!.write(buffer, 0, count)
                        }
                        if (isClassesDex) classesDexBytes = entryBytes
                    }
                    if (isManifest) {
                        require(manifestBytes == null) { "Package contains multiple manifests" }
                        manifestBytes = captured!!.toByteArray()
                    }
                }
                zip.closeEntry()
            }
        }
        require(classesDexBytes > 0L) { "CloudStream classes.dex is missing or empty" }
        val rawManifest = manifestBytes ?: throw IllegalArgumentException("CloudStream manifest.json is missing")
        val manifest = JSONObject(String(rawManifest, Charsets.UTF_8))
        val pluginClass = manifest.optString("pluginClassName", "").trim()
        require(pluginClass.matches(Regex("^[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)+$"))) {
            "Plugin manifest has an invalid pluginClassName"
        }
        val declaredVersion = manifest.opt("version")
        require(declaredVersion == null || (declaredVersion is Number && declaredVersion.toInt() >= 0)) {
            "Plugin manifest has an invalid version"
        }
        require(manifest.opt("requiresResources") == null ||
            manifest.opt("requiresResources") is Boolean) {
            "Plugin manifest has an invalid requiresResources value"
        }
    }

    private fun runOn(action: () -> Unit) {
        (context as? android.app.Activity)?.runOnUiThread {
            if (::dialog.isInitialized && dialog.isShowing) action()
        }
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024
        private const val MAX_PLUGIN_BYTES = 50L * 1024L * 1024L
        private const val MAX_PACKAGE_ENTRIES = 5000
        private const val MAX_MANIFEST_BYTES = 64L * 1024L
        private const val MAX_EXPANDED_PACKAGE_BYTES = 100L * 1024L * 1024L
        private const val SUPPORTED_REPOSITORY_METADATA_API_VERSION = 1
    }
}

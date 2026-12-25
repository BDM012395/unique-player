#!/usr/bin/env python3
"""Build the CloudStream runtime overlay inside the existing UNIQUE PLAYER app."""
from __future__ import annotations
import argparse, shutil, xml.etree.ElementTree as ET
from pathlib import Path

PKG = "com.manutech.universalstreamplayer"
APP_ID = "com.manutech.uniqueplayer"
APP_VERSION_CODE = 138
APP_VERSION_NAME = "1.10.97"
ANDROID = "http://schemas.android.com/apk/res/android"
TOOLS = "http://schemas.android.com/tools"

def once(s, old, new, label):
    n=s.count(old)
    if n != 1: raise SystemExit(f"{label}: expected one anchor, found {n}")
    return s.replace(old,new,1)

def main():
    p=argparse.ArgumentParser()
    p.add_argument("--cloudstream",required=True,type=Path)
    p.add_argument("--player-source",required=True,type=Path)
    a=p.parse_args(); cs=a.cloudstream.resolve(); src=a.player_source.resolve()
    app=cs/"app"; player=src/"stream-player"/"app"
    required=[cs/"settings.gradle.kts",app/"build.gradle.kts",
      app/"src/main/AndroidManifest.xml",
      app/"src/main/java/com/lagradost/cloudstream3/actions/VideoClickAction.kt",
      app/"src/main/java/com/lagradost/cloudstream3/ui/account/AccountSelectActivity.kt",
      app/"src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt",
      app/"src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt",
      app/"src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt",
      player/"src/main/java/com/manutech/universalstreamplayer/MainActivity.kt",
      player/"src/main/res/layout/activity_main.xml",
      player/"src/main/res/xml/file_paths.xml"]
    missing=[str(x) for x in required if not x.is_file()]
    if missing: raise SystemExit("Missing pinned inputs: "+", ".join(missing))
    main_src=(player/"src/main/java/com/manutech/universalstreamplayer/MainActivity.kt").read_text()
    if "handleIncomingVideoIntent(intent)" not in main_src or "media_headers" not in main_src:
        raise SystemExit("Player does not expose the required incoming stream metadata handler")

    # StreamBoost's precompiled BoostedIPlayer expects the Compose ABI marker
    # on CS3IPlayer. The pinned CloudStream source lacks it, so expose the
    # stable integer field explicitly to preserve binary compatibility.
    cs_player=app/"src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt"
    player_code=cs_player.read_text()
    player_code=once(player_code,"companion object {",
      "companion object {\n        @JvmField val `$stable`: Int = 0",
      "CS3IPlayer binary stability marker")
    cs_player.write_text(player_code)

    # Embed the current player source and its resources as an Android library.
    mod=cs/"universal-player"
    if mod.exists(): shutil.rmtree(mod)
    (mod/"src/main/java").mkdir(parents=True)
    shutil.copytree(player/"src/main/java/com/manutech",mod/"src/main/java/com/manutech",dirs_exist_ok=True)
    shutil.copytree(player/"src/main/res",mod/"src/main/res",dirs_exist_ok=True)
    layout=mod/"src/main/res/layout/activity_main.xml"
    layout.rename(mod/"src/main/res/layout/activity_universal_player.xml")
    activity=mod/"src/main/java/com/manutech/universalstreamplayer/MainActivity.kt"
    code=activity.read_text()
    code=once(code,"R.layout.activity_main","R.layout.activity_universal_player","Player layout rename")
    code=once(code,'findViewById<Button>(R.id.drm_button).setOnClickListener { showDrmSettings() }',
      'findViewById<Button>(R.id.drm_button).setOnClickListener { showDrmSettings() }\n'
      '        findViewById<Button>(R.id.cloudstream_button).setOnClickListener {\n'
      '            startActivity(android.content.Intent().setClassName(this, "com.lagradost.cloudstream3.ui.account.AccountSelectActivity"))\n'
      '        }',"CloudStream section navigation")
    activity.write_text(code)
    xml=mod/"src/main/res/layout/activity_universal_player.xml"
    x=xml.read_text()
    x=once(x,'  <TextView android:layout_width="match_parent" android:layout_height="wrap_content"\n   android:text="ADVANCED"',
      '  <Button android:id="@+id/cloudstream_button" android:layout_width="match_parent"\n'
      '   android:layout_height="52dp" android:layout_marginTop="12dp" android:text="CLOUDSTREAM  •  EXTENSIONS &amp; DISCOVER"\n'
      '   android:textAllCaps="false" android:textColor="#FFFFFF" android:backgroundTint="#214B3B"/>\n'
      '  <TextView android:layout_width="match_parent" android:layout_height="wrap_content"\n   android:text="ADVANCED"',
      "CloudStream home entry")
    xml.write_text(x)

    # Route the primary episode/movie play button directly to UNIQUE PLAYER.
    # CloudStream's persisted player_default_key can otherwise keep selecting its own player.
    episode_adapter=app/"src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt"
    episode_code=episode_adapter.read_text()
    episode_code=once(episode_code,
      '            return VideoClickActionHolder.uniqueIdToId(playerPref) ?: ACTION_PLAY_EPISODE_IN_PLAYER',
      '            return VideoClickActionHolder.uniqueIdToId("null:com.lagradost.cloudstream3.actions.temp.UniversalPlayerAction") ?: ACTION_PLAY_EPISODE_IN_PLAYER',
      "Force primary playback through UNIQUE PLAYER")
    episode_adapter.write_text(episode_code)

    # A unique FileProvider avoids collision with CloudStream's provider.
    (mod/"src/main/java/com/manutech/universalstreamplayer/UniversalPlayerFileProvider.kt").write_text(
      "package com.manutech.universalstreamplayer\nclass UniversalPlayerFileProvider : androidx.core.content.FileProvider()\n")
    (mod/"build.gradle.kts").write_text("""plugins { id("com.android.library") }
android {
 namespace = "com.manutech.universalstreamplayer"
 compileSdk = 36
 defaultConfig { minSdk = 23 }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
 implementation("androidx.core:core-ktx:1.15.0")
 implementation("androidx.work:work-runtime-ktx:2.10.1")
 implementation("androidx.appcompat:appcompat:1.7.0")
 implementation("com.google.android.material:material:1.12.0")
 implementation("androidx.media3:media3-exoplayer:1.5.1")
 implementation("androidx.media3:media3-exoplayer-hls:1.5.1")
 implementation("androidx.media3:media3-exoplayer-dash:1.5.1")
 implementation("androidx.media3:media3-exoplayer-smoothstreaming:1.5.1")
 implementation("androidx.media3:media3-exoplayer-rtsp:1.5.1")
 implementation("androidx.media3:media3-ui:1.5.1")
}
""")
    # Keep existing player VIEW/SEND filters and make it the sole launcher.
    srcroot=ET.parse(player/"src/main/AndroidManifest.xml").getroot()
    act=next((e for e in srcroot.findall("./application/activity") if e.get("{"+ANDROID+"}name")==".MainActivity"),None)
    if act is None: raise SystemExit("Player MainActivity manifest entry missing")
    filters=[]
    for f in act.findall("intent-filter"):
      actions={e.get("{"+ANDROID+"}name") for e in f.findall("action")}
      if "android.intent.action.MAIN" not in actions: filters.append(ET.tostring(f,encoding="unicode"))
    if not filters: raise SystemExit("No player media/share filters found")
    (mod/"src/main/AndroidManifest.xml").write_text(
      '<manifest xmlns:android="http://schemas.android.com/apk/res/android"><application>'
      f'<activity android:name="{PKG}.MainActivity" android:exported="true" '
      'android:launchMode="singleTask" android:taskAffinity="com.manutech.uniqueplayer.player" '
      'android:configChanges="orientation|screenSize|smallestScreenSize|screenLayout|keyboardHidden" '
      'android:supportsPictureInPicture="true" android:resizeableActivity="true" android:theme="@style/Theme.UniversalStreamPlayer">'
      '<intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>'
      + "".join(filters) + '</activity>'
      f'<activity android:name="{PKG}.PlayerSettingsActivity" android:exported="false"/>'
      f'<activity android:name="{PKG}.WebBrowserActivity" android:exported="false" android:configChanges="orientation|screenSize|keyboardHidden"/>'
      f'<provider android:name="{PKG}.UniversalPlayerFileProvider" android:authorities="${{applicationId}}.fileprovider" android:exported="false" android:grantUriPermissions="true">'
      '<meta-data android:name="android.support.FILE_PROVIDER_PATHS" android:resource="@xml/file_paths"/></provider>'
      '</application></manifest>')

    # Keep CloudStream's real runtime and account page; remove only its launcher role.
    mp=app/"src/main/AndroidManifest.xml"; tree=ET.parse(mp); root=tree.getroot()
    ET.register_namespace("android",ANDROID); ET.register_namespace("tools",TOOLS)
    account=next((e for e in root.findall("./application/activity") if e.get("{"+ANDROID+"}name")==".ui.account.AccountSelectActivity"),None)
    if account is None: raise SystemExit("CloudStream AccountSelectActivity not found")
    for f in list(account.findall("intent-filter")):
      actions={e.get("{"+ANDROID+"}name") for e in f.findall("action")}
      if "android.intent.action.MAIN" in actions: account.remove(f)
    appnode=root.find("application")
    appnode.set("{"+ANDROID+"}label","UNIQUE PLAYER")
    appnode.set("{"+ANDROID+"}taskAffinity",APP_ID)
    mp.write_text(ET.tostring(root,encoding="unicode"),encoding="utf-8")

    settings=cs/"settings.gradle.kts"; s=settings.read_text()
    # Resolve Android Gradle plugins directly to the AGP implementation module.
    # This avoids relying on the plugin marker artifact when the Google Maven
    # marker lookup is unavailable in a CI runner.
    s=once(s,"pluginManagement {\n    repositories {",
      "pluginManagement {\n    resolutionStrategy {\n        eachPlugin {\n            if (requested.id.id.startsWith(\"com.android.\")) {\n                useModule(\"com.android.tools.build:gradle:${requested.version}\")\n            }\n        }\n    }\n    repositories {",
      "Android Gradle plugin resolution")
    s=once(s,'include(":app", ":library", ":docs")','include(":app", ":library", ":docs", ":universal-player")',"Gradle module registration")
    settings.write_text(s)
    gp=app/"build.gradle.kts"; g=gp.read_text()
    g=once(g,'applicationId = "com.lagradost.cloudstream3"',f'applicationId = "{APP_ID}"',"Preserve UNIQUE PLAYER package identity")
    g=once(g,'versionCode = libs.versions.versionCode.get().toInt()',f'versionCode = {APP_VERSION_CODE}',"Preserve in-place upgrade version")
    g=once(g,'versionName = libs.versions.versionName.get()',f'versionName = "{APP_VERSION_NAME}"',"Preserve UNIQUE PLAYER version")
    g=once(g,'dependencies {','dependencies {\n    implementation(project(":universal-player"))',"Embed player module")
    gp.write_text(g)

    # Route CloudStream's in-app updater to UNIQUE PLAYER's own GitHub releases.
    # Keep the existing update UI/downloader, but make it discover our signed APK.
    updater = app/"src/main/java/com/lagradost/cloudstream3/utils/InAppUpdater.kt"
    updater_code = updater.read_text()
    updater_code = once(updater_code,
      'private const val GITHUB_USER_NAME = "recloudstream"',
      'private const val GITHUB_USER_NAME = "BDM012395"',
      "Route in-app update owner to UNIQUE PLAYER")
    updater_code = once(updater_code,
      'private const val GITHUB_REPO = "cloudstream"',
      'private const val GITHUB_REPO = "unique-player"',
      "Route in-app update repository to UNIQUE PLAYER")
    start = updater_code.index("    private suspend fun Activity.getReleaseUpdate(): Update {")
    end = updater_code.index("    private suspend fun Activity.getPreReleaseUpdate(): Update {", start)
    fixed_release_update = """    private suspend fun Activity.getReleaseUpdate(): Update {
        val url = "https://api.github.com/repos/$GITHUB_USER_NAME/$GITHUB_REPO/releases?per_page=100"
        val headers = mapOf("Accept" to "application/vnd.github.v3+json")
        val response = parseJson<Array<GithubRelease>>(
            app.get(url, headers = headers).text
        ).toList()

        val versionRegex = Regex("""(.*?((\\d+)\\.(\\d+)\\.(\\d+)\\.apk)""")
        val versionRegexLocal = Regex("""(.*?((\\d+)\\.(\\d+)\\.(\\d+)).*)""")
        fun versionCode(value: String): Long? = versionRegex.find(value)?.groupValues?.let {
            it[3].toLong() * 100_000_000L + it[4].toLong() * 10_000L + it[5].toLong()
        }
        val candidates = response.asSequence()
            .filterNot { it.prerelease }
            .mapNotNull { release ->
                val asset = release.assets
                    .filter { it.contentType == "application/vnd.android.package-archive" }
                    .firstOrNull { versionRegex.containsMatchIn(it.name) }
                    ?: return@mapNotNull null
                val version = versionCode(asset.name) ?: return@mapNotNull null
                Triple(release, asset, version)
            }
            .sortedBy { it.third }
            .toList()
        val latest = candidates.lastOrNull() ?: return Update(false, null, null, null, null)
        val (release, asset, latestCode) = latest
        val installedName = packageName?.let { packageManager.getPackageInfo(it, 0).versionName }
        val installedCode = installedName?.let { name ->
            versionRegexLocal.find(name)?.groupValues?.let {
                it[3].toLong() * 100_000_000L + it[4].toLong() * 10_000L + it[5].toLong()
            }
        }
        val shouldUpdate = !asset.browserDownloadUrl.isNullOrBlank() &&
            installedCode != null && installedCode < latestCode

        return Update(
            shouldUpdate,
            asset.browserDownloadUrl,
            versionRegex.find(asset.name)?.groupValues?.get(2),
            release.body,
            release.nodeId
        )
    }

"""
    updater_code = updater_code.substring(0, start) + fixed_release_update + updater_code.substring(end)
    updater.write_text(updater_code)

    # CloudStream action is app-level so the extension runtime and extractor registry stay intact.
    patch=src/"integration/patch/UniversalPlayerAction.kt"
    if not patch.is_file(): raise SystemExit("UniversalPlayerAction patch missing")
    action=patch.read_text()
    action=action.replace('import com.lagradost.cloudstream3.utils.AppContextUtils.isAppInstalled\n','')
    action=action.replace('context?.isAppInstalled("com.manutech.universalstreamplayer") != false','context != null')
    action=action.replace('setPackage("com.manutech.universalstreamplayer")',
                          f'setClass(context, {PKG}.MainActivity::class.java)')
    if 'setClass(context, '+PKG+'.MainActivity::class.java)' not in action:
      raise SystemExit("CloudStream playback action did not route to embedded player")
    dest=app/"src/main/java/com/lagradost/cloudstream3/actions/temp/UniversalPlayerAction.kt"
    dest.parent.mkdir(parents=True,exist_ok=True); dest.write_text(action)
    cp=app/"src/main/java/com/lagradost/cloudstream3/actions/VideoClickAction.kt"
    click=cp.read_text()
    click=once(click,'import com.lagradost.cloudstream3.actions.temp.ViewM3U8Action\n',
      'import com.lagradost.cloudstream3.actions.temp.ViewM3U8Action\nimport com.lagradost.cloudstream3.actions.temp.UniversalPlayerAction\n',"Playback action import")
    click=once(click,'        // Always Ask option\n        AlwaysAskAction(),',
      '        UniversalPlayerAction(),\n        // Always Ask option\n        AlwaysAskAction(),',"Playback action registration")
    cp.write_text(click)

    # Keep the repository-level download-all action visible in release builds.
    # CloudStream upstream hides this toolbar action behind BuildConfig.DEBUG,
    # which removed the download icon users had in the previous UNIQUE PLAYER build.
    plugins_fragment = app/"src/main/java/com/lagradost/cloudstream3/ui/settings/extensions/PluginsFragment.kt"
    plugins_code = plugins_fragment.read_text()
    plugins_code = once(plugins_code,
      "downloadAllButton?.isVisible = BuildConfig.DEBUG",
      "downloadAllButton?.isVisible = true",
      "Restore repository download-all toolbar action in release builds")
    plugins_fragment.write_text(plugins_code)

    # Make CloudStream search observable: show progress, empty results and failures.
    search_layouts = [
      app/"src/main/res/layout/fragment_search.xml",
      app/"src/main/res/layout/fragment_search_tv.xml",
    ]
    status_view = '''    <TextView
        android:id="@+id/search_status"
        android:layout_width="match_parent"
        android:layout_height="wrap_content"
        android:layout_margin="12dp"
        android:gravity="center"
        android:padding="12dp"
        android:textColor="?attr/textColor"
        android:visibility="gone" />
'''
    for search_layout in search_layouts:
      layout_text = search_layout.read_text()
      anchor_layout = '    <com.lagradost.cloudstream3.ui.AutofitRecyclerView'
      layout_text = once(layout_text, anchor_layout, status_view + anchor_layout,
                         "Search status view " + search_layout.name)
      search_layout.write_text(layout_text)

    search_fragment = app/"src/main/java/com/lagradost/cloudstream3/ui/search/SearchFragment.kt"
    search_code = search_fragment.read_text()
    search_code = once(search_code,
      '''                is Resource.Loading -> {
                    searchExitIcon?.alpha = 0f
                    binding.searchLoadingBar.alpha = 1f
                }''',
      '''                is Resource.Loading -> {
                    val status = binding.searchRoot.findViewById<TextView>(R.id.search_status)
                    status.text = "Searching providers…"
                    status.isVisible = true
                    searchExitIcon?.alpha = 0f
                    binding.searchLoadingBar.alpha = 1f
                }''',
      "Search loading indicator")
    search_code = once(search_code,
      '''                is Resource.Failure -> {
                    // Toast.makeText(activity, "Server error", Toast.LENGTH_LONG).show()
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }''',
      '''                is Resource.Failure -> {
                    val status = binding.searchRoot.findViewById<TextView>(R.id.search_status)
                    status.text = "Search failed. Check your connection and enabled providers."
                    status.isVisible = true
                    (binding.searchAutofitResults.adapter as? SearchAdapter)?.submitList(emptyList())
                    searchExitIcon?.alpha = 1f
                    binding.searchLoadingBar.alpha = 0f
                }''',
      "Search failure feedback")
    search_code = once(search_code,
      '''                        if (list.isNotEmpty()) {
                            (binding.searchAutofitResults.adapter as? SearchAdapter)?.submitList(
                                list
                            )
                        }''',
      '''                        (binding.searchAutofitResults.adapter as? SearchAdapter)?.submitList(list)
                        val status = binding.searchRoot.findViewById<TextView>(R.id.search_status)
                        status.text = if (list.isEmpty()) "No results found. Check enabled providers or try another title." else ""
                        status.isVisible = list.isEmpty()''',
      "Search empty result feedback")
    search_code = once(search_code,
      '                val showHistory = newText.isBlank()',
      '                binding.searchRoot.findViewById<TextView>(R.id.search_status).isVisible = false\n                val showHistory = newText.isBlank()',
      "Hide search status while editing query")
    # Search every loaded provider by default. Provider-specific result sections
    # remain individually expandable/selectable in ParentItemAdapter.
    search_code = once(search_code,
      '''providersActive = notFilteredBySelectedTypes.filter { (_, types) ->
                    types?.any { selectedSearchTypes.contains(it) } == true
                }.ifEmpty { notFilteredBySelectedTypes }.map { it.first }.toSet()''',
      'providersActive = emptySet()',
      "Search all providers by default")
    search_code = once(search_code,
      '        val isAdvancedSearch = settingsManager?.getBoolean("advanced_search", true) ?: true',
      '        val isAdvancedSearch = true // Always show provider-by-provider results, like official CloudStream',
      "Always show provider result sections")
    search_fragment.write_text(search_code)

    # Publish each provider's results as soon as it completes. Keep requests concurrent,
    # while serializing shared-map updates and posting immutable snapshots to the UI.
    search_vm = app/"src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt"
    vm_code = search_vm.read_text()

    upstream_block = """                repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }.amap { a -> // Parallel
                    val search = if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)
                    if (currentSearchIndex != currentIndex) return@amap
                    if (search is Resource.Success) {
                        val searchValue = search.value
                        expandableSearches[a.name] =
                            ExpandableSearchList(searchValue.items, 1, searchValue.hasNext)
                    }

                    _currentSearch.postValue(expandableSearches)
                }

                if (currentSearchIndex != currentIndex) return@withContext // this should prevent rewrite of existing data bug

                _currentSearch.postValue(expandableSearches)
                val list = bundleSearch(expandableSearches)

                _searchResponse.postValue(Resource.Success(list))"""
    intermediate_block = """                val activeRepos = repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }
                val providerResults = activeRepos.amap { a ->
                    val result = if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)
                    a to result
                }

                if (currentSearchIndex != currentIndex) return@withContext

                // Shared map is updated only here, never by parallel provider workers.
                expandableSearches.clear()
                providerResults.forEach { (provider, result) ->
                    if (result is Resource.Success) {
                        val value = result.value
                        val uniqueItems = value.items.distinctBy { it.url }
                        if (uniqueItems.isNotEmpty()) {
                            expandableSearches[provider.name] =
                                ExpandableSearchList(uniqueItems, 1, value.hasNext)
                        }
                    }
                }

                _currentSearch.postValue(expandableSearches.toMap())
                val list = bundleSearch(expandableSearches)
                _searchResponse.postValue(Resource.Success(list))"""
    vm_code = once(vm_code, upstream_block, intermediate_block, "Concurrent provider search aggregation")
    old_block = """                val activeRepos = repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }
                val providerResults = activeRepos.amap { a ->
                    val result = if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)
                    a to result
                }

                if (currentSearchIndex != currentIndex) return@withContext

                // Shared map is updated only here, never by parallel provider workers.
                expandableSearches.clear()
                providerResults.forEach { (provider, result) ->
                    if (result is Resource.Success) {
                        val value = result.value
                        val uniqueItems = value.items.distinctBy { it.url }
                        if (uniqueItems.isNotEmpty()) {
                            expandableSearches[provider.name] =
                                ExpandableSearchList(uniqueItems, 1, value.hasNext)
                        }
                    }
                }

                _currentSearch.postValue(expandableSearches.toMap())
                val list = bundleSearch(expandableSearches)
                _searchResponse.postValue(Resource.Success(list))"""
    new_block = """                val activeRepos = repos.filter { a ->
                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)
                }

                val resultsLock = Any()
                // One provider failure must not cancel every other provider's search.
                kotlinx.coroutines.supervisorScope {
                    activeRepos.forEach { provider ->
                        launch {
                            val result = try {
                                if (isQuickSearch) provider.quickSearch(query) else provider.search(query, 1)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                null
                            }
                            if (currentSearchIndex != currentIndex) return@launch

                            val snapshot = synchronized(resultsLock) {
                                if (result is Resource.Success) {
                                    val value = result.value
                                    val uniqueItems = value.items.distinctBy { it.url }
                                    if (uniqueItems.isNotEmpty()) {
                                        expandableSearches[provider.name] =
                                            ExpandableSearchList(uniqueItems, 1, value.hasNext)
                                    }
                                }
                                expandableSearches.toMap()
                            }
                            _currentSearch.postValue(snapshot)
                        }
                    }
                }

                if (currentSearchIndex != currentIndex) return@withContext
                val list = synchronized(resultsLock) { bundleSearch(expandableSearches) }
                _searchResponse.postValue(Resource.Success(list))"""
    vm_code = once(vm_code, old_block, new_block, "Incremental provider search publishing")
    search_vm.write_text(vm_code)

    print("CloudStream runtime embedded; UNIQUE PLAYER launcher retained; CloudStream opened as a separate section; provider search aggregation made thread-safe.")

if __name__=="__main__": main()

import tempfile, unittest, subprocess, sys
from pathlib import Path
SCRIPT=Path(__file__).resolve().parents[1]/"scripts"/"integrate.py"
A="http://schemas.android.com/apk/res/android"
def put(root,path,data):
 p=root/path;p.parent.mkdir(parents=True,exist_ok=True);p.write_text(data);return p
class Overlay(unittest.TestCase):
 def test_launcher_identity_and_separate_section(self):
  with tempfile.TemporaryDirectory() as d:
   r=Path(d); c=r/"cs"; p=r/"player"
   put(c,"settings.gradle.kts",'include(":app", ":library", ":docs")')
   put(c,"app/build.gradle.kts",'applicationId = "com.lagradost.cloudstream3"\nversionCode = libs.versions.versionCode.get().toInt()\nversionName = libs.versions.versionName.get()\ndependencies {\n}')
   put(c,"app/src/main/AndroidManifest.xml",f'<manifest xmlns:android="{A}"><uses-permission android:name="android.permission.INTERNET"/><application android:usesCleartextTraffic="true"><activity android:name=".ui.account.AccountSelectActivity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter><intent-filter><action android:name="android.intent.action.VIEW"/></intent-filter></activity></application></manifest>')
   put(c,"app/src/main/java/com/lagradost/cloudstream3/actions/VideoClickAction.kt",'import com.lagradost.cloudstream3.actions.temp.ViewM3U8Action\n        // Always Ask option\n        AlwaysAskAction(),')
   put(c,"app/src/main/java/com/lagradost/cloudstream3/ui/account/AccountSelectActivity.kt",'class AccountSelectActivity')
   put(c,"app/src/main/res/layout/fragment_search.xml",'<FrameLayout>\n    <com.lagradost.cloudstream3.ui.AutofitRecyclerView')
   put(c,"app/src/main/res/layout/fragment_search_tv.xml",'<FrameLayout>\n    <com.lagradost.cloudstream3.ui.AutofitRecyclerView')
   put(c,"app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchViewModel.kt","""                repos.filter { a ->\n                    (ignoreSettings || (providersActive.isEmpty() || providersActive.contains(a.name))) && (!isQuickSearch || a.hasQuickSearch)\n                }.amap { a -> // Parallel\n                    val search = if (isQuickSearch) a.quickSearch(query) else a.search(query, 1)\n                    if (currentSearchIndex != currentIndex) return@amap\n                    if (search is Resource.Success) {\n                        val searchValue = search.value\n                        expandableSearches[a.name] =\n                            ExpandableSearchList(searchValue.items, 1, searchValue.hasNext)\n                    }\n\n                    _currentSearch.postValue(expandableSearches)\n                }\n\n                if (currentSearchIndex != currentIndex) return@withContext // this should prevent rewrite of existing data bug\n\n                _currentSearch.postValue(expandableSearches)\n                val list = bundleSearch(expandableSearches)\n\n                _searchResponse.postValue(Resource.Success(list))""")\n   put(c,"app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchFragment.kt",'is Resource.Success -> {\n                    it.value.let { data ->\n                        val list = data.list\n                        if (list.isNotEmpty()) {\n                            (binding.searchAutofitResults.adapter as? SearchAdapter)?.submitList(\n                                list\n                            )\n                        }\n                    }\n                    searchExitIcon?.alpha = 1f\n                    binding.searchLoadingBar.alpha = 0f\n                }\n\n                is Resource.Failure -> {\n                    // Toast.makeText(activity, "Server error", Toast.LENGTH_LONG).show()\n                    searchExitIcon?.alpha = 1f\n                    binding.searchLoadingBar.alpha = 0f\n                }\n\n                is Resource.Loading -> {\n                    searchExitIcon?.alpha = 0f\n                    binding.searchLoadingBar.alpha = 1f\n                }\n                val showHistory = newText.isBlank()')
   put(c,"app/src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt",'            return VideoClickActionHolder.uniqueIdToId(playerPref) ?: ACTION_PLAY_EPISODE_IN_PLAYER')
   put(c,"app/src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt",'            return VideoClickActionHolder.uniqueIdToId(playerPref) ?: ACTION_PLAY_EPISODE_IN_PLAYER')
   put(c,"app/src/main/java/com/lagradost/cloudstream3/ui/player/CS3IPlayer.kt",'class CS3IPlayer { companion object { } }')
   put(p,"stream-player/app/src/main/java/com/manutech/universalstreamplayer/MainActivity.kt",'R.layout.activity_main handleIncomingVideoIntent(intent) media_headers if (!isExternalPlaybackIntent(intent)) showBrandSplash() incoming.getBooleanExtra("cloudstream_return_on_back", false) isCloudStreamPlayback -> isCloudStreamPlayback = false\n                finish() findViewById<Button>(R.id.drm_button).setOnClickListener { showDrmSettings() }')
   put(p,"stream-player/app/src/main/res/layout/activity_main.xml",'<LinearLayout>  <TextView android:layout_width="match_parent" android:layout_height="wrap_content"\n   android:text="ADVANCED"/></LinearLayout>')
   put(p,"stream-player/app/src/main/res/xml/file_paths.xml",'<paths/>')
   put(p,"stream-player/app/src/main/AndroidManifest.xml",f'<manifest xmlns:android="{A}"><application><activity android:name=".MainActivity" android:supportsPictureInPicture="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter><intent-filter><action android:name="android.intent.action.VIEW"/></intent-filter></activity></application></manifest>')
   put(p,"integration/patch/UniversalPlayerAction.kt",'import com.lagradost.cloudstream3.utils.AppContextUtils.isAppInstalled\ncontext?.isAppInstalled("com.manutech.universalstreamplayer") != false\nsetPackage("com.manutech.universalstreamplayer")\nFLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP\n            putExtra("cloudstream_return_on_back", true)\n            putExtra("media_headers", headersJson.toString())')
   x=subprocess.run([sys.executable,str(SCRIPT),"--cloudstream",str(c),"--player-source",str(p)],capture_output=True,text=True)
   self.assertEqual(x.returncode,0,x.stdout+x.stderr)
   m=(c/"app/src/main/AndroidManifest.xml").read_text()
   self.assertNotIn("android.intent.action.MAIN",m)
   self.assertIn("UNIQUE PLAYER",m)
   pm=(c/"universal-player/src/main/AndroidManifest.xml").read_text()
   self.assertIn("android.intent.category.LAUNCHER",pm)
   self.assertIn('android:launchMode="singleTask"',pm)
   self.assertIn('android:taskAffinity="com.manutech.uniqueplayer.player"',pm)
   self.assertIn('android:name="com.manutech.universalstreamplayer.MainActivity"',pm)
   action=(c/"app/src/main/java/com/lagradost/cloudstream3/actions/temp/UniversalPlayerAction.kt").read_text()
   self.assertIn("setClass(context, com.manutech.universalstreamplayer.MainActivity::class.java)",action)
   self.assertIn("FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP",action)
   self.assertIn('putExtra("cloudstream_return_on_back", true)',action)
   self.assertIn("context != null",action)
   self.assertNotIn("isAppInstalled",action)
   self.assertIn("cloudstream_button",(c/"universal-player/src/main/res/layout/activity_universal_player.xml").read_text())
   player=(c/"universal-player/src/main/java/com/manutech/universalstreamplayer/MainActivity.kt").read_text()
   self.assertIn("AccountSelectActivity",player)
   self.assertIn("if (!isExternalPlaybackIntent(intent)) showBrandSplash()",player)
   self.assertIn('incoming.getBooleanExtra("cloudstream_return_on_back", false)',player)
   self.assertIn("isCloudStreamPlayback ->",player)
   self.assertIn("isCloudStreamPlayback = false\n                finish()",player)
   self.assertIn('com.manutech.uniqueplayer',(c/"app/build.gradle.kts").read_text())
   self.assertIn("UniversalPlayerAction()", (c/"app/src/main/java/com/lagradost/cloudstream3/actions/VideoClickAction.kt").read_text())
   self.assertIn('null:com.lagradost.cloudstream3.actions.temp.UniversalPlayerAction',(c/"app/src/main/java/com/lagradost/cloudstream3/ui/result/EpisodeAdapter.kt").read_text())
   search=(c/"app/src/main/java/com/lagradost/cloudstream3/ui/search/SearchFragment.kt").read_text()
   self.assertIn('Searching providers…',search)
   self.assertIn('No results found.',search)
   self.assertIn('Search failed.',search)
   for layout in ("fragment_search.xml","fragment_search_tv.xml"):
    self.assertIn('android:id="@+id/search_status"',(c/"app/src/main/res/layout"/layout).read_text())
if __name__=="__main__": unittest.main()

# CloudStream 4.8.0 runtime integration assessment

## Current state

The repository browser in this branch reads CloudStream-compatible repository manifests and provider metadata. It does not download, install, load, or execute provider packages. It must not be described as a working CloudStream extension runtime.

## Upstream version examined

This assessment uses the official `recloudstream/cloudstream` tag `v4.8.0`.

Relevant upstream implementation:
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/plugins/BasePlugin.kt`
- `app/src/main/java/com/lagradost/cloudstream3/plugins/PluginManager.kt`
- `app/src/main/java/com/lagradost/cloudstream3/plugins/RepositoryManager.kt`
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/MainAPI.kt`

The upstream plugin manager uses Android `PathClassLoader`, reads plugin manifests, loads plugin classes, and registers `MainAPI` and extractor implementations. `BasePlugin` depends on CloudStream's provider registry, extractor registry, logging and API classes. The repository manager and plugin manager also rely on CloudStream application preferences, app context, UI callbacks, and internal utility classes.

## Compatibility findings

UNIQUE PLAYER currently uses:
- AGP 8.7.3 / Kotlin 2.0.21
- compile SDK 35 / target SDK 35 / min SDK 23
- Media3 1.5.1

CloudStream 4.8.0 uses:
- AGP 9.1.1 / Kotlin 2.3.20
- compile SDK 36 / target SDK 36 / min SDK 23
- Media3 1.9.3
- a Kotlin Multiplatform `:library` module plus a large Android `:app` module

The upstream repository's current provider catalog entries expose `apiVersion: 1`, `fileSize`, and `fileHash`. In the upstream v4.8.0 `SitePlugin` model, `apiVersion` is described as an unused/backwards-compatibility field (set to 1); it is **not** a declaration that an arbitrary host has a compatible runtime. UNIQUE PLAYER therefore treats this value only as a recognized repository-metadata field and does not claim runtime/API compatibility from it. Package staging remains separate from installation and execution.

The upstream `:library` module is not a self-contained plugin-runtime artifact. It depends on Jackson, Jsoup, Kotlin coroutines/date-time/serialization, Ktor HTTP, NiceHttp, Rhino, TMDB, cryptography and additional JVM/Android APIs. The plugin loader itself is in the upstream Android app module and references many CloudStream-specific app classes and globals.

Consequently, adding only the upstream library dependency or copying only `PluginManager.kt` cannot provide a functional and safe extension runtime. A runtime port must include a deliberately selected compatibility layer and the complete provider API surface required by real extensions.

## Reusable runtime artifact check

The v4.8.0 `library/build.gradle.kts` applies `maven-publish`, sets the publication group to `com.lagradost.api`, and declares the library version as `1.0.1`. The inspected project settings include Google, Maven Central, Maven Local and JitPack for dependency resolution. The library build script does not itself configure a remote publishing destination; the inspected release page publishes the CloudStream APK, not a standalone runtime library. Therefore, this source inspection does not establish a dependable public Maven coordinate that UNIQUE PLAYER can consume as a ready-made runtime. Do not add a guessed dependency such as `com.lagradost.api:library:1.0.1` without verifying that the artifact exists and is reproducibly resolvable.

The provider catalog currently publishes real package metadata including `apiVersion`, `fileSize` and `fileHash`. Those fields are useful for repository validation and package integrity checks, but they do not replace the host-side binary-compatible API and plugin loader.

## Provider-facing API surface confirmed in v4.8.0

Inspection of the official `MainAPI.kt` confirms that a usable host must support more than loading a provider class. The core provider calls include:

- `getMainPage(page, request)` for paginated home/catalog sections.
- `search(query)` and `search(query, page)` for provider search.
- `load(url)` to obtain a title/detail response from a search or catalog item.
- `loadLinks(data, isCasting, subtitleCallback, callback)` to resolve playable links and subtitles.
- `getVideoInterceptor(extractorLink)` for optional request interception when the provider needs it.

The returned model and callback types (including search/home-page/load responses, `ExtractorLink`, and `SubtitleFile`) are part of the binary/source compatibility contract. The link bridge must preserve URL, headers, referer, quality, MIME/stream type and subtitle data where provided, rather than passing only a bare URL to Media3. Extractor implementations and provider-specific HTTP helpers are additional dependencies. These signatures were identified from upstream source; no compatible implementation has yet been added to UNIQUE PLAYER.

## First host playback handoff added

UNIQUE PLAYER now has a small host-side handoff contract in `ProviderResolvedStream.kt` and a public `MainActivity.playResolvedProviderStream(...)` entry point. The request carries a resolved HTTP(S) URL, provider-supplied request headers, optional MIME type and title. It rejects non-HTTP(S) URLs and header names/values containing CR/LF, then dispatches on the UI thread into the existing `play(...)` / Media3 path. This keeps the existing player as the playback owner and avoids launching a second Activity or player.

This is only the final handoff boundary. It does not implement CloudStream's `MainAPI`, plugin class loading, extractor registry, provider search, `loadLinks`, subtitle callbacks or DRM mapping. A provider adapter must still produce a validated `ProviderResolvedStream` from a real, compatible runtime before this entry point can be used. No provider can currently call it through a working extension runtime.

## Exact upstream v4.8.0 lifecycle and compatibility details

The source-level follow-up confirms several implementation constraints that should shape the port:

- `BasePlugin` exposes `registerMainAPI(MainAPI)`, `registerExtractorAPI(ExtractorApi)`, `load()`, and `beforeUnload()`. Registration mutates CloudStream's global `APIHolder.allProviders`, provider mapping, and global `extractorApis` collections, and stamps each instance with the plugin filename. These globals must be replaced by host-owned registries with deterministic add/remove semantics; simply copying the class would retain hidden CloudStream global dependencies.
- The plugin manifest is a nested `BasePlugin.Manifest` with `name`, `pluginClassName`, `requiresResources`, and integer `version`. The class name is loaded reflectively by the upstream manager. Package validation must validate the manifest and class identity before any class is loaded; package hash/size validation alone does not establish API compatibility or safety.
- The v4.8.0 provider methods are Kotlin coroutines: `getMainPage(page, request)`, `search(query, page)`, `search(query)`, `load(url)`, and `loadLinks(data, isCasting, subtitleCallback, callback)` are suspend functions. The host adapter therefore needs a defined coroutine scope, cancellation on provider removal/activity teardown, bounded concurrency, and exception isolation. Calling these synchronously on the UI thread is not acceptable.
- `loadLinks` reports results through callbacks, including extractor links and subtitles. The bridge must collect all emitted links/subtitles and preserve their metadata, rather than treating the first callback as the only result. Extractor resolution can be asynchronous and may need provider-specific HTTP context.
- The upstream manager uses `PathClassLoader(filePath, context.classLoader)` and reflective loading of `manifest.pluginClassName`, then tracks plugin instances, URLs, classloaders, and persistent plugin records. A safe port needs explicit install/update rollback, classloader ownership, registration rollback if `load()` fails, `beforeUnload()` handling, and restart behavior. Classloader unloading is not guaranteed merely by dropping a reference; do not promise hot-unload without testing.
- The upstream loader also imports CloudStream application-specific state and UI classes (for example `CloudStreamApp`, `MainActivity`, `R`, repository storage, notifications, and provider settings). Those are not part of the standalone provider contract and must not be copied as-is into UNIQUE PLAYER.

### Non-executing .cs3 package structure inspection

The verified-download path now performs a bounded ZIP inspection after the declared size and SHA-256 checks and before the package is moved into its staged location. It requires root-level `manifest.json` and a non-empty regular-file `classes.dex` entry, validates the v4.8.0 manifest's `pluginClassName` format and the types of optional `version` and `requiresResources` fields, rejects duplicate or unsafe ZIP entry paths, caps the number of entries, caps the manifest size, and limits total expanded bytes inspected. The upstream v4.8.0 manifest defines `name`, `pluginClassName`, `requiresResources`, and optional integer `version`; the host follows that optional-version behavior.

This is archive hygiene and manifest-shape validation only. It does not extract files, load classes, verify that the named class extends `BasePlugin`, establish binary compatibility, sandbox provider code, or make third-party code safe to execute. Packages remain staged and non-executable until a real compatible runtime and explicit trust/security design are implemented.

### Repository browser hardening and usability

Verified provider packages are now staged under a repository-specific SHA-256-derived directory, so identical provider internal names from different repositories do not overwrite each other's staged package. The repository catalog also has a local text filter across provider name, description, language, types, repository and internal name. This is catalog filtering only; it is not yet CloudStream provider search or content search.

### Expanded host handoff implemented

The host handoff model now carries provider URL, request headers, referer, optional MIME type/title/quality, a constrained stream kind (VIDEO/HLS/DASH), and subtitle URL/language/label/MIME metadata. Referer is merged into request headers unless the provider already supplied a referer header. HLS and DASH stream kinds map to Media3 manifest MIME hints; torrent and magnet are intentionally not represented because UNIQUE PLAYER has no torrent source. Subtitle URLs are validated as HTTP(S), and subtitle MIME is supplied or inferred for VTT, SRT and SSA/ASS. The existing Media3 `MediaItem` receives subtitle configurations, and the DASH DRM-inspection retry preserves them.

This is a metadata bridge only. Per-subtitle custom headers are preserved in the provider handoff model and routed through Media3 1.5.1 ResolvingDataSource. The resolver matches the exact subtitle URI and merges the provider headers into that subtitle DataSpec only; unrelated stream requests retain the normal media request headers. This source change still requires compilation and device verification. Provider extractor interceptors, periodic verifier jobs, alternate audio tracks, torrent/magnet, and provider-side DRM negotiation are not implemented by this handoff. The existing player's generic request headers are used for the main media request and its configured DRM request; they are not a substitute for a full provider-specific networking stack.

### Provider calls and playback metadata that must not be dropped

The public provider contract also includes `quickSearch(query)`, `extractorVerifierJob(extractorData)`, and `getVideoInterceptor(extractorLink)`. The verifier is relevant to expiring streams that need periodic keep-alive/polling. The interceptor hook can affect the HTTP request used by Media3 and cannot be represented by a URL/header-only handoff in every case.

The upstream `ExtractorLink` model carries at least source/name, URL, referer, quality, headers, optional extractor data, stream type, and separate audio tracks. Its stream type distinguishes video, HLS/M3U8, DASH, torrent and magnet. The current UNIQUE PLAYER handoff preserves URL, headers, optional MIME type, title, quality, and subtitle metadata including per-track request headers routed to matching subtitle requests. It does not yet carry extractor-verifier state, OkHttp interceptor behavior, separate audio tracks, or torrent/magnet semantics. These need an explicit mapping decision before claiming full provider compatibility. Subtitle callbacks also need a defined subtitle format/language mapping into Media3's subtitle configuration.

A first working slice should deliberately scope itself to direct HTTP(S) video/HLS/DASH links and subtitles that Media3 can consume, and should report unsupported link types instead of silently trying to play them. A later phase can add verifier jobs, interceptor bridging, alternate audio and additional source types.

### Dependency and API compatibility implications

The upstream `:library` is a Kotlin Multiplatform project. Its Android/JVM source sets include shared provider API code plus networking, HTML parsing, JSON, serialization, date/time, coroutines, JavaScript/Rhino, TMDB and cryptography dependencies; the JVM-common source set also declares NewPipe Extractor and Kotlin reflection. A provider package compiled against CloudStream's exact package names and method descriptors can fail at class verification or invocation if any referenced type, annotation, overload, or dependency is missing—even when a particular provider never uses that method at runtime.

Do not implement a partial collection of look-alike classes under `com.lagradost.cloudstream3` and call it compatible. The next implementation gate is to produce a complete, version-pinned API inventory from the actual extension-facing public/protected types, then compile a small real v4.8.0 provider against the host API and verify class loading and invocation. Only after that should the full plugin manager and extractor stack be ported.

### Immediate engineering order

1. Freeze the v4.8.0 source/API baseline and enumerate every provider-visible class, annotation, enum, model, method descriptor and transitive runtime dependency.
2. Build a compile-time compatibility module with the exact package names and signatures, without executing downloaded code yet.
3. Add coroutine-based provider invocation and host-owned provider/extractor registries.
4. Port manifest parsing and class loading behind package-integrity checks, with rollback and lifecycle tests.
5. Port the extractor dependency surface and translate every resolved link/subtitle into the existing player handoff.
6. Run a real provider compatibility fixture, then one real provider end-to-end search and playback test.

## Detailed API inventory

The version-pinned provider-facing API and model inventory, including the v4.8.0 `MainAPI`, `ExtractorApi`, `BasePlugin`, playback metadata, annotation, lifecycle and compatibility-fixture requirements, is maintained in [`CLOUDSTREAM_V4_8_0_PROVIDER_API_INVENTORY.md`](CLOUDSTREAM_V4_8_0_PROVIDER_API_INVENTORY.md). This inventory is a source baseline, not evidence of runtime compatibility.

## Required implementation phases

1. **Provider API compatibility layer**
   - Port the exact v4.8.0 extension-facing API types and annotations.
   - Preserve package names and binary signatures expected by provider packages.
   - Add required networking, parsing, serialization, JavaScript and utility dependencies with explicit Android 6+ compatibility checks.
   - Keep UNIQUE PLAYER's application ID, launcher Activity and existing Media3 player.

2. **Isolated extension manager**
   - Implement repository metadata refresh, provider package download, checksum/size validation, local storage, install/update/uninstall and persistent state.
   - Load provider code only after package validation and with a defined trust boundary.
   - Handle classloader lifecycle, provider registration, unload and app restart safely.
   - Do not import CloudStream's app updater or create a second application/task.

3. **Provider-to-player bridge**
   - Invoke provider search and catalog APIs.
   - Resolve selected media to playable stream URLs and headers.
   - Hand the resolved source to UNIQUE PLAYER's existing ExoPlayer/Media3 playback path.
   - Keep subtitles, speed, volume, fullscreen and mini-player behavior in the existing player.

4. **Verification**
   - Compile debug and release variants.
   - Test repository parsing and malicious/invalid package rejection.
   - Test at least one real provider install, provider search, stream resolution and playback.
   - Verify one launcher icon and one Recent Apps task.
   - Verify the existing UNIQUE PLAYER updater and catalog workflow remain intact.

## Release and licensing gates

- Do not replace or rebuild any protected existing APK while implementing this work.
- Do not trigger a release build until the intended signing configuration is available and authorized.
- CloudStream is GPL-3.0. Before distributing a binary containing copied or derived CloudStream runtime code, review and satisfy the applicable source, license and notice obligations.

## Status

This document records a source-level compatibility assessment and implementation plan. It is not evidence of a compiled runtime, installed extension, successful provider playback, or device testing.


### External runtime artifact candidate audit (2026-12-26)

A second-party Android implementation was inspected as a possible shortcut. Its
repository publishes an AAR named
`cloudstream-runtime-api-4.8.0-3496e5f.aar`, with a recorded SHA-256 of
`b67a4384bea1f4072123b86c5f164471422d9c6c12845d5067f12db44674d427`.
Its NOTICE pins that binary to upstream CloudStream commit
`3496e5f8d2ebae4c1b5bdf264782f58375c1eb06` (CloudStream 4.8.0 / library
1.0.1). UNIQUE PLAYER's selected v4.8.0 source baseline is commit
`3796406e636356f556c16e04e1da4e37d6a19038`. These are different source
commits. The AAR's own integrity hash proves which binary was downloaded; it
does not prove ABI equivalence with the selected commit or with UNIQUE
PLAYER's Kotlin/Android toolchain.

That implementation also relies on a substantial Android host compatibility
surface (including CloudStream application/context classes, plugin manager,
repository manager, HTTP challenge helpers and persistent data-store classes)
in addition to the API AAR. Copying only the AAR or its PathClassLoader code
would leave providers with unresolved host references. Its runtime source and
binary are GPL-3.0; any reuse would require a deliberate source/license review
and attribution, not just copying a compiled artifact.

**Decision:** do not import this AAR or its runtime source into UNIQUE PLAYER
as a claimed v4.8.0-compatible runtime. Keep it as an architectural reference
only. Before using any binary, build a small real provider fixture against the
exact pinned API and compare the required class/method descriptors, then run
that fixture through the actual host classloader. No such compatibility test
has yet passed.

### Build-toolchain gate

The current UNIQUE PLAYER module is pinned to AGP 8.7.3 and Kotlin 2.0.21.
The inspected CloudStream v4.8.0 source tree declares AGP 9.1.1 and Kotlin
2.3.20, plus newer compile SDK and Media3 versions. A library built with that
newer Kotlin compiler cannot be assumed consumable by the older Kotlin 2.0.21
compiler. A broad toolchain upgrade would also affect the existing player
module and its signing/build pipeline. Do not change AGP, Kotlin, Gradle
wrapper, Media3, or signing configuration as an incidental part of adding the
runtime; first establish the smallest reproducible compatibility build in an
isolated module and verify it before integrating it into the app.


## Additional source-port reference reviewed

A second-party implementation was inspected as an architecture reference: `anilifecommunity/android-and-tv`, commit `e71a9421d5c56d514ab5cafd35ca5d7f42a62593`, module `:cloudstream-runtime`. Its `UPSTREAM.json` pins CloudStream v4.8.0 commit `3796406e636356f556c16e04e1da4e37d6a19038` and records 162 imported upstream files (144 verbatim, 18 adapted). This is materially more complete than a small API stub and demonstrates that a separately compiled Android runtime module is feasible in principle.

The reference is not a drop-in dependency for UNIQUE PLAYER. Its runtime module uses Kotlin 2.3.20, AGP 8.13.2, an Android KMP library plugin, a different dependency set, and host-specific bindings. UNIQUE PLAYER uses AGP 8.7.3 and Kotlin 2.0.21. Copying its Gradle configuration wholesale would change the app toolchain and risk the existing build. The reference also explicitly records that a detailed attribution audit remains outstanding. No source files from that third-party repository have been copied into UNIQUE PLAYER by this change.

## Licensing and integration decision

The project owner has instructed that work proceed with a CloudStream runtime integration, including the GPL-3.0 runtime route. Before distributing a build containing imported CloudStream code, the integration must preserve the upstream GPL license and copyright notices, identify all modified upstream files, provide the corresponding source and build scripts under the applicable GPL terms, and review notices/licenses for transitive dependencies. This repository should include a clear third-party notices/source location as part of the implementation rather than treating the runtime as a closed binary dependency.

## Port sequence (do not skip compatibility gates)

1. Pin the official v4.8.0 upstream revision and create a dedicated `:cloudstream-runtime` Android library module without changing UNIQUE PLAYER's applicationId, version, signing configuration, Media3 version, or existing player UI.
2. Port only the upstream library source sets and dependencies required for the Android plugin API; do not import CloudStream's application module, activities, preferences, playback UI, or second player.
3. Replace CloudStream app globals and registration collections with a host-owned runtime context and deterministic per-plugin provider/extractor registries. Keep exact public package names, method descriptors, model types and lifecycle signatures expected by compiled `.cs3` plugins.
4. Implement verified package install, class loading, manifest validation, plugin load/unload and rollback as one lifecycle. A failed plugin must not leave partial provider/extractor registrations or an active classloader.
5. Add provider search, home-page, detail, episode, subtitle, extractor and stream callbacks, then map VIDEO/HLS/DASH into the existing `ProviderResolvedStream` / Media3 path. Explicitly reject unsupported TORRENT/MAGNET and unsupported CloudStream app-only APIs instead of silently misplaying them.
6. Add binary compatibility fixtures built against the pinned v4.8.0 API and end-to-end tests for repository download/hash, install, provider registration, search, detail, loadLinks, subtitles, unload/reload and playback handoff.
7. Complete the GPL/source-notice audit and run compile/tests before marking the PR ready. Do not merge or claim runtime support until these gates pass.

The third-party reference establishes a credible implementation pattern, not proof that UNIQUE PLAYER currently has a working provider runtime. The implementation status above remains unchanged until actual source, host bindings and tests are committed.

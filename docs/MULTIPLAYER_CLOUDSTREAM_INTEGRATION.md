# MultiPlayer CloudStream Extension Integration

## Scope

Integrate CloudStream-compatible repository and `.cs3` extension support into MultiPlayer without shipping a second CloudStream app or replacing MultiPlayer's Media3 player. Preserve the existing MultiPlayer application ID, namespace, signing configuration, and existing user library/catalog behaviour.

This is an implementation specification, not a claim that extension support is already implemented.

## Current MultiPlayer baseline audited

- Android application module: `multiplayer-player/app`
- Application ID: `com.manutech.allinoneplayer`
- Kotlin namespace: `com.manutech.universalstreamplayer`
- Current branch baseline: `multiplayer`
- Current release baseline observed: `1.1.3 (versionCode 14)`
- UI is currently built programmatically in `MainActivity.kt` plus `activity_main.xml`.
- The current layout places `PlayerView` inside the home content. The integration must move playback to a dedicated player presentation and keep the normal home visible when no providers are enabled.
- Existing Media3 playback must remain the single playback engine. Provider link results must be converted into a validated playback request, retaining supported headers, subtitles, and authorized DRM metadata.

## CloudStream compatibility findings

The upstream CloudStream extension contract is not just a repository JSON parser:

1. Repository manifest (`Repository`) describes one or more plugin-list JSON URLs.
2. Plugin-list entries (`SitePlugin`) describe the `.cs3` package, internal name, version, status, and optional SHA-256.
3. A `.cs3` package contains a `manifest.json` with `pluginClassName`, `name`, `version`, and optional `requiresResources`.
4. The plugin class must be instantiated as a CloudStream `BasePlugin` subtype using a child class loader whose parent exposes the exact compatible CloudStream API classes.
5. Plugin `load()` registers `MainAPI` provider instances and extractor APIs. Provider search, homepage, detail/episode loading, and `loadLinks` are separate operations.

Consequently, a download-only implementation or a custom provider interface would not satisfy the requirement to install and run existing CloudStream `.cs3` extensions.

## Required implementation modules

### 1. CloudStream API compatibility layer

- Pin a specific upstream CloudStream stable source revision/API version.
- Integrate the compatible CloudStream library/API classes into the Android app class path.
- Keep the app's own package and namespace unchanged.
- Resolve the Kotlin, Android Gradle Plugin, Java toolchain, AndroidX, HTTP, JSON, and serialization dependency compatibility before selecting the upstream revision.
- Do not use the current upstream master blindly: its current build toolchain is newer than the existing MultiPlayer toolchain and cannot be assumed compatible.
- Include required upstream license notices and corresponding source/offer obligations before distributing an APK. Upstream CloudStream is GPL-3.0; the integration must be reviewed and packaged accordingly.

### 2. Repository manager

- Add, validate, list, refresh, and remove repositories.
- Parse repository manifests and plugin-list manifests.
- Support HTTPS URLs and the documented CloudStream repository URL forms where safe.
- Reject malformed manifests, unsupported manifest versions, invalid package URLs, and unsafe names.
- Deduplicate repositories and extensions by canonical URL/internal name.
- Persist repository state privately in app storage.

### 3. Extension installer and updater

- Download `.cs3` packages to app-private storage using temporary files and atomic replacement.
- Verify SHA-256 whenever the repository supplies a hash.
- Validate ZIP structure and required `manifest.json` before installation.
- Prevent path traversal, oversized archives, duplicate/conflicting entries, and unsafe extraction.
- Track installed version, source repository, package path, and update availability.
- Preserve the last known good extension when an update fails.
- Never install APKs or request package-install permission for provider extensions.

### 4. Extension runtime and provider registry

- Load compatible `.cs3` packages with a child class loader and the pinned CloudStream API as the parent.
- Validate the manifest and plugin class before loading.
- Register and unregister provider and extractor instances safely.
- Isolate failures with timeouts and error reporting; one faulty extension must not crash the app.
- Provide an explicit provider enable/disable setting. Installed does not mean automatically active.
- Unload providers cleanly and rebuild the provider registry after install/update/removal.

### 5. Provider experience

- Extensions screen: repositories, available extensions, installed extensions, update state, install/update/remove.
- Providers screen: list providers registered by installed extensions, show source extension, and enable/disable each provider.
- Provider content rows and provider tabs appear only when at least one provider is active.
- With zero active providers, preserve the existing MultiPlayer home experience.

### 6. Federated search and title details

- Search all active providers concurrently with per-provider timeouts and cancellation.
- Preserve provider attribution on every result and deduplicate conservatively.
- Support detail pages, seasons, episodes, and episode selection from provider `LoadResponse` data.
- Handle provider-specific errors without failing the entire search.
- Keep provider request context needed for link extraction.

### 7. Playback integration

- Invoke the provider's `loadLinks` flow for the selected episode/title.
- Present returned sources and quality labels, plus subtitles where available.
- Send the selected stream to the existing Media3 player.
- Preserve request headers and supported MIME types.
- DRM playback is limited to schemes and licences supported by Android/Media3 and legitimately authorized by the content provider. An extension cannot bypass DRM or licensing restrictions.

## Security and compatibility gates

- Only load packages from user-added or explicitly trusted repositories.
- Treat extension code as executable third-party code. Show repository and extension provenance before install.
- Enforce HTTPS by default, package size limits, hash checks when available, and strict archive validation.
- Use private app storage; do not use broad external-storage access.
- Add compatibility tests using a known, benign test extension built against the pinned API.
- Test cold-start loading, provider registration, search, detail/episode parsing, link extraction, failed install rollback, update, disable, uninstall, and corrupt-package handling.
- Confirm the existing player, local library, IPTV catalogue, external intents, PiP, and app update flow remain intact.
- Compare release signing certificate with the previously released MultiPlayer APK before publishing.

## Delivery and build gate

Work on a separate integration branch. Do not change or overwrite the existing `multiplayer` branch release or any existing release asset during implementation.

The Release APK build is a final gated action only after implementation, automated tests, compatibility checks, signing-identity checks, and review are complete. Do not run the build workflow for intermediate commits.

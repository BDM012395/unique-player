# CloudStream v4.8.0 provider API inventory (host-port baseline)

## Scope and source pin

This inventory is pinned to the official `recloudstream/cloudstream` tag `v4.8.0` (tag commit `3796406e636356f556c16e04e1da4e37d6a19038`). It is an engineering inventory for the UNIQUE PLAYER runtime port, not a claim that the host currently implements these types.

Primary source files inspected:
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/MainAPI.kt`
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/ExtractorApi.kt`
- `library/src/commonMain/kotlin/com/lagradost/cloudstream3/plugins/BasePlugin.kt`

The exact package names are part of the binary compatibility boundary. A source-compatible-looking substitute in another package is not sufficient.

## Provider entry points

### `com.lagradost.cloudstream3.MainAPI`

A provider normally subclasses the abstract `MainAPI` class. The v4.8.0 base class exposes the following provider-overridable members:

| Member | Contract |
|---|---|
| `getMainPage(page: Int, request: MainPageRequest): HomePageResponse?` | suspend; home/catalog sections |
| `search(query: String): List<SearchResponse>?` | suspend; basic search |
| `search(query: String, page: Int): SearchResponseList?` | suspend; paginated search; default delegates to basic search |
| `quickSearch(query: String): List<SearchResponse>?` | suspend; quick search |
| `load(url: String): LoadResponse?` | suspend; item detail page |
| `loadLinks(data: String, isCasting: Boolean, subtitleCallback, callback): Boolean` | suspend; emits zero or more subtitle and extractor-link callbacks |
| `extractorVerifierJob(extractorData: String?)` | suspend; optional keep-alive / expiring-link verifier |
| `getVideoInterceptor(extractorLink: ExtractorLink): okhttp3.Interceptor?` | synchronous optional interceptor for the media data source |
| `getLoadUrl(name: SyncIdName, id: String): String?` | suspend; optional external-ID to provider URL mapping |

Other provider-visible properties that affect host behavior include `name`, `mainUrl`, `lang`, `supportedTypes`, `providerType`, `vpnStatus`, `mainPage`, `hasMainPage`, `hasQuickSearch`, `sequentialMainPage`, request timeout hints, `instantLinkLoading`, `hasChromecastSupport`, `hasDownloadSupport`, `usesWebView`, and `supportedSyncNames`. The host should inventory and map these before enabling arbitrary providers; they are not merely display metadata.

### `com.lagradost.cloudstream3.utils.ExtractorApi`

A plugin can register extractor implementations as well as MainAPI providers. The base class exposes:
- abstract `name`, `mainUrl`, and `requiresReferer` properties;
- suspend callback-based `getUrl(url, referer, subtitleCallback, callback)`;
- suspend legacy/list-based `getUrl(url, referer): List<ExtractorLink>?`;
- suspend `getSafeUrl(...)`, which catches provider exceptions;
- `getExtractorUrl(id)`;
- `sourcePlugin` ownership metadata.

The callback-based method can emit multiple links and subtitles. A host must collect all emissions and isolate failures per provider/extractor.

## Required model and enum families

The following types are directly involved in the primary provider flow and should be treated as a minimum inventory, not the complete transitive API:

- Provider configuration and home: `MainPageData`, `MainPageRequest`, `HomePageResponse`, `HomePageList`, `ProvidersInfoJson`, `SettingsJson`.
- Search/detail contracts: `SearchResponse`, `SearchResponseList`, `LoadResponse`, `EpisodeResponse`, and concrete search/load response implementations such as movie, series, anime, live, and torrent variants.
- Playback: `ExtractorLink`, `ExtractorLinkType`, `SubtitleFile`, `AudioFile`, and quality enums/constants.
- Classification and metadata: `TvType`, `ProviderType`, `VPNStatus`, `DubStatus`, `ShowStatus`, `SearchQuality`, `Score`, actor/trailer/season/episode models, and sync-ID types.
- Plugin lifecycle: `BasePlugin` and nested `BasePlugin.Manifest`.

The provider-facing `SearchResponse` interface carries name, URL, API name, media type, poster URL/headers, ID, quality and score. `LoadResponse` carries detail metadata including title/URL/API/type, poster and background art, year, plot, score, tags, duration, trailers, recommendations, actors, coming-soon state, sync data, poster headers, logo, content rating and unique URL. Concrete response implementations and their helper/constructor functions must be included in the binary compatibility fixture.

## Playback mapping requirements

### Extractor links

v4.8.0 `ExtractorLink` includes:
- source and display name;
- URL and referer;
- quality integer;
- request headers;
- optional `extractorData` used by verifier jobs;
- `ExtractorLinkType` (VIDEO, M3U8, DASH, TORRENT, MAGNET);
- separate `audioTracks` (`AudioFile`) where provided.

`ExtractorLinkType` maps VIDEO, M3U8 and DASH to media MIME hints. TORRENT and MAGNET are explicitly marked unsupported in the upstream enum comments. UNIQUE PLAYER's current host handoff supports only HTTP(S) VIDEO/HLS/DASH. It must reject or visibly report TORRENT/MAGNET rather than silently treating them as video.

### Subtitles and audio

`SubtitleFile` contains `lang`, `url`, and nullable `headers`; language tags are derived through `langTag`. UNIQUE PLAYER's `ProviderSubtitle` now preserves subtitle request headers and validates header names/values, but the host now routes per-subtitle headers through a Media3 ResolvingDataSource resolver keyed by the exact subtitle URI. These headers are applied to the matching subtitle DataSpec only; unrelated media requests retain the stream's normal headers. This implementation still needs compile-time and device verification.

`AudioFile` carries a URL and optional request headers. UNIQUE PLAYER's current provider handoff does not carry separate audio tracks. Do not claim alternate-audio compatibility until this is implemented and tested.

### Interceptors and verifier jobs

A URL plus a static header map is not equivalent to an OkHttp interceptor. Providers may rely on `getVideoInterceptor` to dynamically modify requests. Some expiring links rely on `extractorVerifierJob` and `ExtractorLink.extractorData`. Both require lifecycle-managed host integration; neither is implemented by the current handoff.

## Plugin lifecycle and registration

The v4.8.0 `BasePlugin` contract provides:
- `registerMainAPI(MainAPI)`;
- `registerExtractorAPI(ExtractorApi)`;
- `load()`;
- `beforeUnload()`;
- `filename` (plus deprecated `__filename`);
- nested serializable `Manifest` fields: `name`, `pluginClassName`, `requiresResources`, and integer `version`.

Upstream registration mutates global `APIHolder.allProviders`, provider mappings and `extractorApis`. A standalone host must replace these with host-owned registries and explicit per-plugin ownership. Install/update must be transactional: validate package and manifest, create/load the classloader, instantiate and register, call `load()`, and roll back registrations and staged files on failure. Unload must call `beforeUnload()` and remove owned registrations. Dropping a classloader reference is not proof that Android has unloaded its classes; hot-unload behavior needs device testing.

## Runtime dependency boundary

The inspected provider API sources directly reference or import shared infrastructure including:
- Kotlin coroutines and Kotlin reflection;
- kotlinx serialization and kotlinx-datetime;
- Jackson annotations/databind/Kotlin module;
- OkHttp and Ktor HTTP types;
- NiceHttp request/response abstractions;
- Jsoup/Ksoup HTML parsing;
- Rhino JavaScript runtime;
- CloudStream utility, logging, serialization, subtitle-language and sync-provider packages;
- TMDB, cryptography and other shared helper types used by portions of MainAPI and provider code.

This is not a complete dependency lockfile. Before implementing a compatibility module, enumerate imports and bytecode references for the complete public/protected extension-facing surface and pin exact transitive versions. A partial set of stubs can fail class verification even if a provider never calls the missing method.

## Annotation and binary compatibility notes

The inspected MainAPI source defines `Prerelease`, `InternalAPI`, `UnsafeSSL`, and `SkipSerializationTest`. Their retention/targets and opt-in behavior are part of source compatibility. `Prerelease` and `InternalAPI` are IDE/compiler opt-in markers with BINARY retention; `UnsafeSSL` is a warning-level opt-in; `SkipSerializationTest` is runtime-retained and class-targeted.

Kotlin suspend methods compile to JVM methods with continuation parameters. Matching only their Kotlin source spelling is insufficient: the fixture must compile against the host API and inspect/invoke the resulting JVM descriptors with the same Kotlin compiler/metadata expectations as the pinned provider.

## Package archive validation implemented in the host branch

The repository manager now performs non-executing validation of downloaded `.cs3` ZIP archives after size and SHA-256 verification. It requires root-level `manifest.json` and a non-empty regular-file `classes.dex` entry, validates `pluginClassName` as a qualified Java/Kotlin class name, accepts `version` as optional (matching the upstream manifest model), validates `requiresResources` when present, rejects duplicate and unsafe ZIP entry paths, and applies entry-count, manifest-size, and expanded-byte limits.

This is deliberately not described as plugin installation or compatibility verification. It does not instantiate the plugin class, verify its superclass or method descriptors, extract resources, resolve dependencies, or execute provider code. The runtime compatibility fixture below remains a separate mandatory gate.
## Compatibility fixture acceptance criteria

Before loading third-party code in the app:
1. Select at least one small real provider package built for CloudStream v4.8.0 and retain its exact source/package version and license provenance.
2. Compile it against the proposed host API module without editing the provider source.
3. Verify manifest parsing and reflective class loading on Android API 23+.
4. Verify plugin `load()`, provider registration, every implemented provider call, callback collection, exception/cancellation handling, and `beforeUnload()`.
5. Verify at least one real search/detail/link-resolution path, including headers, referer, subtitles and link-type mapping.
6. Explicitly test unsupported features (alternate audio, interceptors, verifier jobs, torrent/magnet) and ensure they fail visibly rather than silently dropping metadata.
7. Only then connect the runtime to the existing Media3 playback path.

## Current UNIQUE PLAYER status

The repository browser, verified package staging and local catalog filter exist on the integration branch. The host playback handoff supports HTTP(S) VIDEO/HLS/DASH plus subtitle URL/language/label/MIME metadata and routes per-subtitle request headers through Media3 ResolvingDataSource to matching subtitle DataSpecs only. There is still no CloudStream-compatible plugin loader, complete API module, extractor runtime, provider search or real provider playback. No APK build, Kotlin compilation or device test is claimed.

## Upstream references

- [CloudStream v4.8.0 MainAPI.kt](https://github.com/recloudstream/cloudstream/blob/v4.8.0/library/src/commonMain/kotlin/com/lagradost/cloudstream3/MainAPI.kt)
- [CloudStream v4.8.0 ExtractorApi.kt](https://github.com/recloudstream/cloudstream/blob/v4.8.0/library/src/commonMain/kotlin/com/lagradost/cloudstream3/utils/ExtractorApi.kt)
- [CloudStream v4.8.0 BasePlugin.kt](https://github.com/recloudstream/cloudstream/blob/v4.8.0/library/src/commonMain/kotlin/com/lagradost/cloudstream3/plugins/BasePlugin.kt)
- [CloudStream v4.8.0 source tag](https://github.com/recloudstream/cloudstream/tree/v4.8.0)


## Follow-up source inspection: why a small hand-copied API module is not buildable

The pinned upstream source was reopened at commit
`3796406e636356f556c16e04e1da4e37d6a19038`:

- `BasePlugin.kt` imports Jackson `JsonProperty`, CloudStream `APIHolder`
  and `MainAPI`, CloudStream `ExtractorApi`, `com.lagradost.api.Log`,
  the global `extractorApis` registry, and kotlinx serialization annotations.
  Its registration methods mutate those registries and stamp the provider's
  `sourcePlugin` from `filename`.
- `MainAPI.kt` directly imports Jackson databind and Kotlin module, CloudStream
  MVVM helpers, sync-provider types, the broad `utils.*` surface, CloudStream
  JSON helpers and coroutine utilities, subtitle-language conversion, NiceHttp
  request-body types, Ktor URL types, OkHttp interceptors, kotlinx-datetime,
  kotlinx-serialization, Kotlin Base64, and Kotlin time APIs. It also declares
  the process-wide `APIHolder` and its atomic provider lists/maps.
- `ExtractorApi.kt` is not a small abstract callback class: it imports the
  built-in CloudStream extractor catalogue (a large number of concrete
  extractor implementations), Ksoup, CloudStream HTTP app state, audio and
  subtitle models, and shared provider utilities.

This confirms that copying only `MainAPI.kt`, `BasePlugin.kt` and a few model
classes into a new UNIQUE PLAYER package would not form the exact ABI. It
would either fail compilation, expose unresolved descriptors when a provider
class is verified, or require stubs that silently differ from upstream behavior.
In particular, the global provider/extractor registries and the CloudStream
HTTP `app` singleton are not optional details: provider bytecode can link to
them even before a particular method is called.

## Buildable compatibility strategy

The only defensible first build target is the complete upstream `:library`
module pinned to the exact source commit, not a hand-written subset. Its
published Gradle configuration declares a Kotlin Multiplatform Android/JVM
library with the upstream plugin and dependency catalog. The host integration
should therefore be prototyped in a separate Gradle included build or isolated
sample app first, using the upstream wrapper/toolchain and exact commit. That
sample must:

1. compile the exact upstream library without changing UNIQUE PLAYER's AGP,
   Kotlin, Media3 or signing configuration;
2. compile a tiny test extension against the library's published extension
   API, using the exact package names and a `BasePlugin` subclass;
3. package the fixture as a `.cs3` with a root manifest and DEX;
4. load it in an Android instrumentation/host test with the intended parent
   classloader and prove that the plugin registers one `MainAPI`;
5. invoke `search`, `load`, and `loadLinks` and assert that emitted link
   headers, referer, type and subtitle callbacks survive conversion to the
   UNIQUE PLAYER handoff contract.

A compile-only JVM test is not enough: Android `PathClassLoader`, DEX
verification, resources, Android framework references and the actual parent
classloader are part of the runtime contract. The test fixture must be
built by the same Kotlin compiler/API baseline as the extension ecosystem.

## Current integration decision

No source module or binary runtime is being added to the production app until
the isolated fixture passes. The existing app currently has only a staging
and validation path for `.cs3` packages and the final Media3 handoff contract;
it does not yet have the API implementation needed to load providers. Keep
the repository browser's status text explicit that staged packages are not
installed or executable.

# UNIQUE PLAYER + CloudStream runtime integration

This branch embeds the CloudStream Android app/runtime while retaining the UNIQUE PLAYER launcher and routing resolved CloudStream links into the existing Media3 player.

## Pinned upstream runtime
- Repository: https://github.com/recloudstream/cloudstream
- Commit: `3796406e636356f556c16e04e1da4e37d6a19038` (CloudStream 4.8.0 source snapshot)

The upstream app contains the real provider extension runtime: repository management, .cs3 plugin loading, provider/extractor registries, and provider home/search/detail/loadLinks flows. Providers are loaded from configured repositories at runtime; they are not copied individually into this repository.

## Apply overlay
The integration script requires verified next-version metadata. Do not guess the installed v1.10.97 versionCode. Supply the actual installed APK versionCode + 1 after checking the released APK manifest.

```bash
git clone https://github.com/recloudstream/cloudstream.git cloudstream
git -C cloudstream checkout 3796406e636356f556c16e04e1da4e37d6a19038
python3 integration/scripts/integrate.py \
  --cloudstream ./cloudstream \
  --player-source . \
  --version-code VERIFIED_NEXT_VERSION_CODE \
  --version-name VERIFIED_NEXT_VERSION_NAME
```

Then compile with the upstream wrapper after reviewing licensing and dependency notices. This branch intentionally contains no workflow that builds, signs, publishes, or replaces an APK.

## Provider diagnostics
A provider .cs3 plugin and its remote hosts are third-party dependencies. Runtime integration makes official CloudStream-compatible plugins loadable; it cannot guarantee every provider host is alive. For the reported Hotstar failure, compare the plugin's resolved URLs, DNS lookup and HTTP response inside this app against the official CloudStream app. Do not hardcode or silently replace a provider host without verifying its current repository source.

## Compatibility
- Keeps applicationId `com.manutech.uniqueplayer` and namespace `com.manutech.universalstreamplayer`.
- Uses the existing player source and signing environment variables.
- Requires verified version metadata before overlay generation.
- Does not run builds or publish releases.

# Third-party notices

## CloudStream extension API compatibility

MultiPlayer's CloudStream extension integration uses the CloudStream API library pinned to upstream tag `v4.6.0` from:

- Source: https://github.com/recloudstream/cloudstream
- API artifact: `com.github.recloudstream.cloudstream:library:v4.6.0`
- License: GNU General Public License version 3 (GPL-3.0)

The Android-side `com.lagradost.cloudstream3.plugins.Plugin` compatibility shim in this project is adapted from the upstream CloudStream plugin entry-point contract. The upstream license text is included alongside this notice.

The pinned CloudStream API is used to load compatible `.cs3` extensions. Compatibility with extensions compiled against other CloudStream API revisions is not guaranteed.

When distributing a MultiPlayer build containing this GPL-covered integration, comply with GPL-3.0 requirements for the combined covered work, including providing corresponding source and required notices to recipients.

package com.manutech.universalstreamplayer

import android.net.Uri

/**
 * Media stream types supported by UNIQUE PLAYER's Media3 playback path.
 * Torrent and magnet are intentionally excluded until a torrent source exists.
 */
enum class ProviderStreamType {
    VIDEO, HLS, DASH
}

/** A subtitle track resolved by a provider. */
data class ProviderSubtitle(
    val url: String,
    val language: String? = null,
    val label: String? = null,
    val mimeType: String? = null,
    /** CloudStream SubtitleFile.headers; applied to matching subtitle requests through Media3's resolving data source. */
    val headers: Map<String, String> = emptyMap()
) {
    fun validatedUri(): Uri {
        val uri = Uri.parse(url.trim())
        require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) {
            "Provider subtitle URL must use HTTP or HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "Provider subtitle URL has no host" }
        require(headers.keys.none { it.isBlank() || it.contains('\\n') || it.contains('\\r') }) {
            "Provider subtitle contains an invalid HTTP header name"
        }
        require(headers.values.none { it.contains('\\n') || it.contains('\\r') }) {
            "Provider subtitle contains an invalid HTTP header value"
        }
        return uri
    }

    fun resolvedMimeType(): String {
        mimeType?.takeIf { it.isNotBlank() }?.let { return it }
        return when (validatedUri().lastPathSegment.orEmpty().substringAfterLast('.', "").lowercase()) {
            "vtt" -> "text/vtt"
            "srt" -> "application/x-subrip"
            "ssa", "ass" -> "text/x-ssa"
            else -> throw IllegalArgumentException("Subtitle MIME type is required for this format")
        }
    }
}

/**
 * Host-side handoff contract for a future CloudStream provider adapter.
 * This is not a CloudStream provider API or a provider loader.
 */
data class ProviderResolvedStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val referer: String? = null,
    val mimeType: String? = null,
    val title: String? = null,
    val quality: Int? = null,
    val streamType: ProviderStreamType = ProviderStreamType.VIDEO,
    val subtitles: List<ProviderSubtitle> = emptyList()
) {
    fun validatedUri(): Uri {
        val uri = Uri.parse(url.trim())
        require(uri.scheme.equals("https", ignoreCase = true) ||
            uri.scheme.equals("http", ignoreCase = true)) {
            "Provider stream URL must use HTTP or HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "Provider stream URL has no host" }
        require(headers.keys.none { it.isBlank() || it.contains('\\n') || it.contains('\\r') }) {
            "Provider returned an invalid HTTP header name"
        }
        require(headers.values.none { it.contains('\\n') || it.contains('\\r') }) {
            "Provider returned an invalid HTTP header value"
        }
        require(referer?.contains('\\n') != true && referer?.contains('\\r') != true) {
            "Provider returned an invalid referer"
        }
        require(streamType != ProviderStreamType.HLS || mimeType.isNullOrBlank() ||
            mimeType.contains("mpegurl", ignoreCase = true)) {
            "HLS provider stream has an incompatible MIME type"
        }
        require(streamType != ProviderStreamType.DASH || mimeType.isNullOrBlank() ||
            mimeType.contains("dash+xml", ignoreCase = true)) {
            "DASH provider stream has an incompatible MIME type"
        }
        subtitles.forEach { it.validatedUri(); it.resolvedMimeType() }
        return uri
    }

    fun effectiveHeaders(): Map<String, String> {
        val result = LinkedHashMap(headers)
        if (!referer.isNullOrBlank() && result.keys.none { it.equals("referer", ignoreCase = true) }) {
            result["Referer"] = referer
        }
        return result
    }

    fun resolvedMimeType(): String? = when (streamType) {
        ProviderStreamType.VIDEO -> mimeType?.takeIf { it.isNotBlank() }
        ProviderStreamType.HLS -> "application/x-mpegURL"
        ProviderStreamType.DASH -> "application/dash+xml"
    }
}

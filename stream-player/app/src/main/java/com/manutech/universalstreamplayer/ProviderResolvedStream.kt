package com.manutech.universalstreamplayer

/**
 * Minimal host-side handoff contract for a future CloudStream provider adapter.
 *
 * This is a resolved stream description, not a CloudStream provider API and not
 * a provider loader. Headers are retained for protected/referer-gated streams.
 */
data class ProviderResolvedStream(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String? = null,
    val title: String? = null
) {
    fun validatedUri(): android.net.Uri {
        val uri = android.net.Uri.parse(url.trim())
        require(uri.scheme.equals("https", ignoreCase = true) ||
            uri.scheme.equals("http", ignoreCase = true)) {
            "Provider stream URL must use HTTP or HTTPS"
        }
        require(!uri.host.isNullOrBlank()) { "Provider stream URL has no host" }
        require(headers.keys.none { it.isBlank() || it.contains('\n') || it.contains('\r') }) {
            "Provider returned an invalid HTTP header name"
        }
        require(headers.values.none { it.contains('\n') || it.contains('\r') }) {
            "Provider returned an invalid HTTP header value"
        }
        return uri
    }
}

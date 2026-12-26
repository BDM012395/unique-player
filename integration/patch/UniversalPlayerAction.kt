package com.lagradost.cloudstream3.actions.temp

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.lagradost.cloudstream3.actions.VideoClickAction
import com.lagradost.cloudstream3.ui.result.LinkLoadingResult
import com.lagradost.cloudstream3.ui.result.ResultEpisode
import com.lagradost.cloudstream3.utils.DrmExtractorLink
import com.lagradost.cloudstream3.utils.CLEARKEY_DRM_UUID
import com.lagradost.cloudstream3.utils.PLAYREADY_DRM_UUID
import com.lagradost.cloudstream3.utils.WIDEVINE_DRM_UUID
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.UiText
import com.lagradost.cloudstream3.utils.txt
import kotlin.uuid.toJavaUuid
import org.json.JSONObject

/** Opens ordinary streams in Universal Player and automatically forwards DRM metadata
 * when the selected DASH source is a DrmExtractorLink. */
class UniversalPlayerAction : VideoClickAction() {
    override val name: UiText = txt("Universal Player")
    override val oneSource: Boolean = true
    override val isPlayer: Boolean = true
    // Accept every extractor link type CloudStream offers; the player determines the
    // actual stream format from the URL/MIME and receives DRM metadata when present.
    override val sourceTypes: Set<ExtractorLinkType> = ExtractorLinkType.entries.toSet()

    override fun shouldShow(context: Context?, video: ResultEpisode?): Boolean =
        context != null

    override suspend fun runAction(
        context: Context?,
        video: ResultEpisode,
        result: LinkLoadingResult,
        index: Int?
    ) {
        if (context == null) return
        val selectedIndex = index
            ?: throw IllegalStateException("CloudStream did not provide the selected source index.")
        val selectedLink = result.links.getOrNull(selectedIndex)
            ?: throw IllegalStateException("Selected stream source was not found.")

        val streamHeaders = linkedMapOf<String, String>().apply {
            putAll(selectedLink.headers)
            if (selectedLink.referer.isNotBlank() && keys.none { it.equals("Referer", true) }) {
                put("Referer", selectedLink.referer)
            }
        }
        val headersJson = JSONObject().apply {
            streamHeaders.forEach { (key, value) -> put(key, value) }
        }

        val mime = when (selectedLink.type) {
            ExtractorLinkType.DASH -> "application/dash+xml"
            ExtractorLinkType.M3U8 -> "application/x-mpegURL"
            else -> "video/*"
        }

        val intent = Intent(Intent.ACTION_VIEW).apply {
            setClass(context, com.manutech.universalstreamplayer.MainActivity::class.java)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            setDataAndType(Uri.parse(selectedLink.url), mime)
            putExtra("cloudstream_return_on_back", true)
            putExtra("media_headers", headersJson.toString())
            putExtra("media_mime", mime)
            streamHeaders.entries.firstOrNull { it.key.equals("User-Agent", true) }
                ?.value?.let { putExtra("media_user_agent", it) }
            streamHeaders.entries.firstOrNull { it.key.equals("Referer", true) }
                ?.value?.let { putExtra("media_referer", it) }
            streamHeaders.entries.firstOrNull { it.key.equals("Cookie", true) }
                ?.value?.let { putExtra("media_cookie", it) }

            // A DRM DASH source can also be opened from the main Universal Player action.
            val drmLink = selectedLink as? DrmExtractorLink
            if (drmLink != null) {
                val drmUuid = drmLink.uuid.toJavaUuid()
                if (drmUuid != CLEARKEY_DRM_UUID.toJavaUuid() &&
                    drmUuid != WIDEVINE_DRM_UUID.toJavaUuid() &&
                    drmUuid != PLAYREADY_DRM_UUID.toJavaUuid()
                ) {
                    throw IllegalStateException("This DRM type is not supported by the Universal Player integration.")
                }
                val drm = JSONObject()
                    .put("uuid", drmUuid.toString())
                    .put("licenseUrl", drmLink.licenseUrl)
                    .put("kid", drmLink.kid)
                    .put("key", drmLink.key)
                    .put("kty", drmLink.kty)
                    .put("keyRequestParameters", JSONObject().apply {
                        drmLink.keyRequestParameters.forEach { (key, value) -> put(key, value) }
                    })
                    .put("licenseRequestHeaders", JSONObject())
                putExtra("universal_player_drm", drm.toString())
            }
        }
        launch(intent)
    }
}

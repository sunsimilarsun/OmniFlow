package dev.omniflow.omniflow

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** One bounded WebView result keeps frame discovery and its media observations in one scan epoch. */
internal object BrowserMediaDocumentSnapshot {
    private const val MAX_PAYLOAD_BYTES = BrowserDynamicMediaSources.MAX_SCAN_JSON_BYTES +
        BrowserDynamicMediaSources.MAX_FRAME_SCAN_JSON_BYTES + BrowserMediaPageLinks.MAX_SCAN_JSON_BYTES + 128

    data class Snapshot(val frames: List<BrowserMediaFrameSources.Frame>, val media: JSONArray,
        val hasFrameSnapshot: Boolean, val links: JSONArray = JSONArray())

    val SCRIPT: String by lazy {
        "(function(){return JSON.stringify({frames:JSON.parse(" +
            BrowserDynamicMediaSources.FRAME_SCAN_JS + "),media:JSON.parse(" +
            MediaSniffer.DOM_SCAN_JS + "),links:JSON.parse(" + BrowserMediaPageLinks.SCAN_JS + ")});})()"
    }

    fun parse(raw: String): Snapshot? = try {
        // evaluateJavascript JSON-encodes the script's already serialized result.
        if (raw.length > MAX_PAYLOAD_BYTES * 6 + 2) null else {
            val payload = JSONTokener(raw).nextValue() as? String
            if (payload == null || payload.toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES) null else {
                when (val value = JSONTokener(payload).nextValue()) {
                    is JSONObject -> {
                        val frames = value.optJSONArray("frames")
                        val media = value.optJSONArray("media")
                        if (frames == null || media == null) null else Snapshot(
                            (0 until minOf(frames.length(), BrowserMediaFrameSources.MAX_FRAMES)).mapNotNull { index ->
                                frames.optJSONObject(index)?.let {
                                    BrowserMediaFrameSources.Frame(it.optString("documentUrl"), it.optString("parentDocumentUrl"))
                                }
                            }, media, true, value.optJSONArray("links") ?: JSONArray())
                    }
                    // Old in-flight/test snapshots contain media only; they cannot register frame trust.
                    is JSONArray -> Snapshot(emptyList(), value, false)
                    else -> null
                }
            }
        }
    } catch (_: Exception) { null }
}

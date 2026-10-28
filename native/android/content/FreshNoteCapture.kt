package dev.omniflow.omniflow.content

import android.content.Context

/**
 * User-confirmed external text/RSS/Browser capture into NEW Notes/Fresh only.
 *
 * This adapter must never instantiate ContentRepository or ContentDatabase.
 * It reuses the sole DocumentsWorkspace SAF writer. A retry MUST reuse the
 * exact ID, createdAt, title and body, especially after WRITE_UNCERTAIN.
 * Source attribution lives inside the visible Markdown body for now; it does
 * not pretend a link-only capture has fetched article content.
 */
internal object FreshNoteCapture {
    fun save(context: Context, itemId: String, createdAt: Long,
             title: String, body: String): Map<String, Any?> {
        val result = DocumentsWorkspace(context.applicationContext).createPrimaryNote(
            itemId, createdAt, title, body, emptyList())
        if (result["state"] != "file_primary" ||
            result["authority"] != "file" || result["itemId"] != itemId ||
            (result["revision"] as? Number)?.toLong() != 1L ||
            result["commitSha256"] !is String) {
            throw DocumentsFailure("PRIMARY_CAPTURE_RECEIPT_INVALID")
        }
        return result
    }

    /** No background fetch; save precisely the user-confirmed visible URL. */
    fun webBody(url: String, extracted: String?): String {
        val safeUrl = try { ContentContract.canonicalUrl(url) }
            catch (_: ContentRejected) { throw DocumentsFailure("PRIMARY_CAPTURE_URL_INVALID") }
        if (extracted != null) ContentContract.requireUnicode(extracted)
        val text = extracted?.takeIf { it.isNotBlank() }
        return if (text == null) "原始网页链接：$safeUrl"
            else "原始网页链接：$safeUrl\n\n以下为浏览器 Reader 提取的摘录，并非完整网页归档：\n\n$text"
    }
}

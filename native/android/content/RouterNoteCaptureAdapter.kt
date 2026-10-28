package dev.omniflow.omniflow.content

import android.content.Context
import androidx.annotation.Keep
import dev.omniflow.omniflow.ModulePortFailure
import dev.omniflow.omniflow.RouterNoteCapturePort

/**
 * Only Notes writes its authoritative file. Core Router preserves the same
 * immutable item identity on retries after uncertain SAF commit outcomes.
 */
@Keep
internal class RouterNoteCaptureAdapter : RouterNoteCapturePort {
    override fun saveUserConfirmed(
        context: Context, itemId: String, createdAt: Long,
        title: String, rawText: String, webLink: Boolean
    ) {
        try {
            val body = if (webLink) FreshNoteCapture.webBody(rawText, null)
                else rawText
            FreshNoteCapture.save(context.applicationContext, itemId,
                createdAt, title, body)
        } catch (error: DocumentsFailure) {
            throw ModulePortFailure(error.code)
        } catch (error: ContentRejected) {
            throw ModulePortFailure(error.code)
        }
    }
}

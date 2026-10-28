package dev.omniflow.omniflow

import android.content.Context
import androidx.annotation.Keep

/**
 * AI owns draft persistence and its non-transferable one-shot send permit.
 * The Router never loads this class until an explicit AI action.
 */
@Keep
internal class RouterAiDraftPortAdapter : RouterAiDraftPort {
    override fun createApprovedDraft(context: Context, rawInput: String): String =
        try {
            RouterAiDraftStore(context.applicationContext)
                .create(rawInput, grantAutomatic = true).requestId
        } catch (error: RouterAiDraftFailure) {
            throw ModulePortFailure(error.code)
        }

    override fun consumeFreshPermit(
        context: Context, requestId: String, originalInput: String?
    ): Boolean = try {
        RouterAiDraftStore(context.applicationContext)
            .takeFreshAutomaticPermit(requestId, originalInput)
    } catch (error: RouterAiDraftFailure) {
        throw ModulePortFailure(error.code)
    }
}

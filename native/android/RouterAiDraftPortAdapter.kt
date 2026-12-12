package dev.omniflow.omniflow

import android.content.Context
import android.os.SystemClock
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
        val granted = RouterAiDraftStore(context.applicationContext)
            .takeFreshAutomaticPermit(requestId, originalInput)
        if (granted && originalInput != null) {
            // A Core -> ZIP navigation is asynchronous. Keep only an in-process
            // second-hop grant; a restored Intent alone is never permission.
            AiZipFreshNavigationGrant.issue(requestId, originalInput)
        }
        granted
    } catch (error: RouterAiDraftFailure) {
        throw ModulePortFailure(error.code)
    }
}

/**
 * An ephemeral, one-use acknowledgment of Core having consumed Router's fresh
 * tap permit. In-memory only: process death, module update, timeout or reuse
 * of a navigation request removes permission.
 */
internal object AiZipFreshNavigationGrant {
    private const val WINDOW_MILLIS = 30_000L
    private val pending = linkedMapOf<String, Pair<String, Long>>()

    @Synchronized
    fun issue(requestId: String, originalInput: String) {
        pending.entries.removeAll { SystemClock.elapsedRealtime() > it.value.second }
        if (pending.size >= 64) pending.clear()
        pending[requestId] = originalInput to (SystemClock.elapsedRealtime() + WINDOW_MILLIS)
    }

    @Synchronized
    fun take(requestId: String, originalInput: String): Boolean {
        val (text, until) = pending.remove(requestId) ?: return false
        return SystemClock.elapsedRealtime() <= until && text == originalInput
    }
}

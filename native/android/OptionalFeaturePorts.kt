package dev.omniflow.omniflow

import android.content.Context
import android.os.CancellationSignal

/**
 * Stable Core-owned capabilities implemented only by trusted optional modules.
 * Callers must request a specific capability; there is no automatic fallback.
 */
/**
 * Public Core ABI for Media's lazily loaded v1 provider.
 * The provider owns persistence, task deduplication and eventual state;
 * Core only validates and routes the request. No Media3 dependency here.
 */
interface MediaCapabilityPort {
    fun execute(
        context: Context,
        request: MediaCapabilityProtocolV1.Request,
        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit
    )
}

interface RouterAiDraftPort {
    fun createApprovedDraft(context: Context, rawInput: String): String
    fun consumeFreshPermit(context: Context, requestId: String, originalInput: String?): Boolean
}

interface RouterNoteCapturePort {
    fun saveUserConfirmed(
        context: Context, itemId: String, createdAt: Long,
        title: String, rawText: String, webLink: Boolean
    )
}

data class TodoSearchHit(
    val id: String, val title: String, val subtitle: String,
    val matchType: String, val rank: Int
)
data class TodoSearchResult(val hits: List<TodoSearchHit>, val status: String)

interface NativeTodoSearchPort {
    fun search(
        context: Context, query: String, cancellation: CancellationSignal?,
        reading: (String) -> String?, queryReading: String?
    ): TodoSearchResult
}

class ModulePortFailure(val code: String) : IllegalStateException(code)

/**
 * The class names below are hardcoded in signed Core code. No network/index,
 * user supplied class names, DexClassLoader, downloaded code or ServiceLoader.
 * This object does not resolve or initialize any module at Core startup.
 */
object OptionalFeaturePorts {
    private fun <T : Any> resolve(
        context: Context, moduleId: String, providerName: String, contract: Class<T>
    ): T {
        if (moduleId !in ModuleBuildProfile.installedIds(context))
            throw ModulePortFailure("MODULE_NOT_INSTALLED")
        if (!ModulePreferences.isEnabled(context, moduleId))
            throw ModulePortFailure("MODULE_DISABLED")
        val instance = try {
            Class.forName(providerName, true, context.classLoader)
                .getDeclaredConstructor().newInstance()
        } catch (_: ClassNotFoundException) {
            throw ModulePortFailure("MODULE_NOT_INSTALLED")
        } catch (_: LinkageError) {
            throw ModulePortFailure("MODULE_INCOMPATIBLE")
        } catch (_: ReflectiveOperationException) {
            throw ModulePortFailure("MODULE_INIT_FAILED")
        } catch (_: SecurityException) {
            throw ModulePortFailure("MODULE_INIT_FAILED")
        }
        if (!contract.isInstance(instance))
            throw ModulePortFailure("MODULE_INCOMPATIBLE")
        return contract.cast(instance)
    }

    /**
     * A compiled-but-obsolete Media provider has no MediaCapabilityPortAdapter;
     * report an ABI mismatch, never pretend Media is uninstalled or dispatch to
     * Browser/third-party apps behind the user's back.
     */
    fun media(context: Context): MediaCapabilityPort = try {
        resolve(
            context, "media", "dev.omniflow.omniflow.MediaCapabilityPortAdapter",
            MediaCapabilityPort::class.java
        )
    } catch (failure: ModulePortFailure) {
        if (failure.code == "MODULE_NOT_INSTALLED" &&
            "media" in ModuleBuildProfile.installedIds(context)) {
            throw ModulePortFailure("MODULE_INCOMPATIBLE")
        }
        throw failure
    }

    fun ai(context: Context): RouterAiDraftPort = resolve(
        context, "ai", "dev.omniflow.omniflow.RouterAiDraftPortAdapter",
        RouterAiDraftPort::class.java
    )

    fun notes(context: Context): RouterNoteCapturePort = resolve(
        context, "notes", "dev.omniflow.omniflow.content.RouterNoteCaptureAdapter",
        RouterNoteCapturePort::class.java
    )

    fun homeOrNull(context: Context): HomeProjectionPort? {
        // Home snapshots are optional display-only mirrors, not authoritative
        // RSS/Tasks/Notes writes. Skipping them must not prevent those features.
        if (!ModulePreferences.isEnabled(context, "home")) return null
        return resolve(
            context, "home", "dev.omniflow.omniflow.HomeProjectionPortAdapter",
            HomeProjectionPort::class.java
        )
    }

    fun todoSearchOrNull(context: Context): NativeTodoSearchPort? {
        if (!ModulePreferences.isEnabled(context, "todo")) return null
        return resolve(
            context, "todo", "dev.omniflow.omniflow.NativeTodoSearchPortAdapter",
            NativeTodoSearchPort::class.java
        )
    }

    fun todoHomeOrNull(context: Context): TodoHomeSourcePort? {
        if ("todo" !in ModuleBuildProfile.installedIds(context) ||
            !ModulePreferences.isEnabled(context, "todo")) return null
        return resolve(
            context, "todo", "dev.omniflow.omniflow.TodoHomeSourcePortAdapter",
            TodoHomeSourcePort::class.java
        )
    }
}

package dev.omniflow.omniflow

import android.content.Context
import android.os.CancellationSignal
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Future
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException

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

/** Created on first use; idle threads expire. ZIP verification never runs on the caller's UI thread. */
internal object ModuleCapabilityWorker {
    private val executor = ThreadPoolExecutor(2, 2, 30L, TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(16), { work ->
            Thread(work, "omniflow-module-capability").apply { isDaemon = true }
        }).apply { allowCoreThreadTimeOut(true) }
    fun submit(action: () -> Unit): Future<*>? = try { executor.submit(action) }
        catch (_: RejectedExecutionException) { null }
}

/**
 * ZIP exports come only from Runtime's fully verified fixed entry. Full APKs
 * retain their hardcoded built-in provider constructors. Never resolve at
 * startup; ZIP verification is blocking and belongs on an action worker.
 */
object OptionalFeaturePorts {
    private fun <T : Any> resolve(
        context: Context, moduleId: String, providerName: String, contract: Class<T>,
        zipExport: (ZipModuleProviderEntrypointV1) -> T?
    ): T {
        if (!ModuleBuildProfile.isInstalled(context, moduleId))
            throw ModulePortFailure("MODULE_NOT_INSTALLED")
        if (!ModulePreferences.isRequestedEnabled(context, moduleId))
            throw ModulePortFailure("MODULE_DISABLED")
        if (!ModulePreferences.isEnabled(context, moduleId))
            throw ModulePortFailure("MODULE_INCOMPATIBLE")
        if (ModuleBuildProfile.isCoreOnlyHost(context)) {
            val verified = ZipProbeRuntime.loadProvider(context, moduleId)
            val exported = try { exportFromVerified(moduleId, verified.entry, zipExport) }
                catch (failure: ModulePortFailure) { throw failure }
                catch (_: Exception) { throw ModulePortFailure("MODULE_INIT_FAILED") }
                catch (_: LinkageError) { throw ModulePortFailure("MODULE_INCOMPATIBLE") }
                catch (_: AssertionError) { throw ModulePortFailure("MODULE_INIT_FAILED") }
            if (ZipProbeRuntime.registrationIdentity(context, moduleId) != verified.registration)
                throw ModulePortFailure("MODULE_CHANGED")
            if (!ModulePreferences.isEnabled(context, moduleId))
                throw ModulePortFailure("MODULE_DISABLED")
            return exported
        }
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

    internal fun <T : Any> exportFromVerified(
        moduleId: String, entry: ZipProbeEntrypoint,
        select: (ZipModuleProviderEntrypointV1) -> T?
    ): T = select(ZipProbeRuntime.providerFromVerifiedEntry(moduleId, entry))
        ?: throw ModulePortFailure("MODULE_CAPABILITY_UNAVAILABLE")

    /**
     * A compiled-but-obsolete Media provider has no MediaCapabilityPortAdapter;
     * report an ABI mismatch, never pretend Media is uninstalled or dispatch to
     * Browser/third-party apps behind the user's back.
     */
    fun media(context: Context): MediaCapabilityPort = try {
        resolve(
            context, "media", "dev.omniflow.omniflow.MediaCapabilityPortAdapter",
            MediaCapabilityPort::class.java, { it.createMediaCapabilityPort() }
        )
    } catch (failure: ModulePortFailure) {
        if (failure.code == "MODULE_NOT_INSTALLED" &&
            ModuleBuildProfile.isInstalled(context, "media")) {
            throw ModulePortFailure("MODULE_INCOMPATIBLE")
        }
        throw failure
    }

    fun ai(context: Context): RouterAiDraftPort = resolve(
        context, "ai", "dev.omniflow.omniflow.RouterAiDraftPortAdapter",
        RouterAiDraftPort::class.java, { it.createAiDraftPort() }
    )

    fun notes(context: Context): RouterNoteCapturePort = resolve(
        context, "notes", "dev.omniflow.omniflow.content.RouterNoteCaptureAdapter",
        RouterNoteCapturePort::class.java, { it.createNoteCapturePort() }
    )

    fun homeOrNull(context: Context): HomeProjectionPort? {
        // Home snapshots are optional display-only mirrors, not authoritative
        // RSS/Tasks/Notes writes. Skipping them must not prevent those features.
        if (!ModulePreferences.isEnabled(context, "home")) return null
        return resolve(
            context, "home", "dev.omniflow.omniflow.HomeProjectionPortAdapter",
            HomeProjectionPort::class.java, { it.createHomeProjectionPort() }
        )
    }

    fun todoSearchOrNull(context: Context): NativeTodoSearchPort? {
        if (!ModulePreferences.isEnabled(context, "todo")) return null
        return resolve(
            context, "todo", "dev.omniflow.omniflow.NativeTodoSearchPortAdapter",
            NativeTodoSearchPort::class.java, { it.createTodoSearchPort() }
        )
    }

    fun todoHomeOrNull(context: Context): TodoHomeSourcePort? {
        if (!ModuleBuildProfile.isInstalled(context, "todo") ||
            !ModulePreferences.isEnabled(context, "todo")) return null
        return resolve(
            context, "todo", "dev.omniflow.omniflow.TodoHomeSourcePortAdapter",
            TodoHomeSourcePort::class.java, { it.createTodoHomePort() }
        )
    }
}

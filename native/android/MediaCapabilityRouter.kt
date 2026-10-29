package dev.omniflow.omniflow

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.Future

/**
 * Public Core-owned gateway for native Browser/Router/other optional callers.
 * It never references Media3, the Browser implementation or a feature Activity.
 * Providers come from the verified typed ZIP entry or the full APK allowlist.
 *
 * A callback may arrive on a worker; UI callers must marshal to the main
 * thread. A provider must return promptly and do its own I/O off the UI thread.
 * No failed/unknown mutation is retried by Core.
 */
object MediaCapabilityRouter {
    fun invoke(
        context: Context,
        raw: Any?,
        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit
    ) {
        val parsed = MediaCapabilityProtocolV1.parseRequest(raw)
        val request = parsed.request
        if (request == null) {
            val map = raw as? Map<*, *>
            val id = (map?.get("requestId") as? String).orEmpty()
                .take(MediaCapabilityProtocolV1.MAX_REQUEST_ID_LENGTH)
            val capability = (map?.get("capabilityId") as? String).orEmpty().take(96)
            val key = (map?.get("idempotencyKey") as? String)
                ?.take(MediaCapabilityProtocolV1.MAX_IDEMPOTENCY_KEY_LENGTH)
            callback(MediaCapabilityProtocolV1.Receipt(
                id, capability, key,
                parsed.errorCode ?: MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS,
                MediaCapabilityProtocolV1.Outcome.REJECTED
            ))
            return
        }
        invoke(context, request, callback)
    }

    fun invoke(
        context: Context,
        request: MediaCapabilityProtocolV1.Request,
        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit
    ) = dispatchValidated(context, request, callback) {
        val app = context.applicationContext
        val zip = ModuleBuildProfile.isCoreOnlyHost(app)
        val registration = if (zip) ZipProbeRuntime.registrationIdentity(app, "media") else null
        val port = OptionalFeaturePorts.media(app)
        PortResolution(port) {
            when {
                !ModulePreferences.isRequestedEnabled(app, "media") -> "MODULE_DISABLED"
                !ModulePreferences.isEnabled(app, "media") -> "MODULE_INCOMPATIBLE"
                zip && ZipProbeRuntime.registrationIdentity(app, "media") != registration -> "MODULE_CHANGED"
                else -> null
            }
        }
    }

    internal data class PortResolution(
        val port: MediaCapabilityPort, val refusalBeforeDispatch: () -> String?
    )

    internal fun dispatchValidated(
        context: Context, request: MediaCapabilityProtocolV1.Request,
        callback: (MediaCapabilityProtocolV1.Receipt) -> Unit,
        resolve: () -> PortResolution
    ) {
        val errorCode = MediaCapabilityProtocolV1.validateRequest(request)
        if (errorCode != null) {
            callback(receipt(request, errorCode, MediaCapabilityProtocolV1.Outcome.REJECTED))
            return
        }

        // The callback can race with an exception or a duplicate response.
        // Exactly one receipt is delivered to the original caller.
        val once = AtomicBoolean(false)
        val mainHandler = Handler(Looper.getMainLooper())
        val pending = AtomicReference<Future<*>?>()
        lateinit var timeout: Runnable
        val deliver: (MediaCapabilityProtocolV1.Receipt) -> Unit = { incoming ->
            val finish = {
                if (once.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(timeout)
                    callback(if (matches(request, incoming)) incoming else receipt(
                        request, MediaCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE,
                        MediaCapabilityProtocolV1.Outcome.UNKNOWN
                    ))
                }
            }
            if (Looper.myLooper() == Looper.getMainLooper()) finish() else mainHandler.post { finish() }
        }

        // A provider that never calls back must not hang Flutter or Browser.
        // A late response is discarded; Media persists the authoritative task
        // state and the caller must query it rather than auto-replaying a write.
        timeout = Runnable {
            deliver(receipt(request, MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN,
                MediaCapabilityProtocolV1.Outcome.UNKNOWN))
            pending.get()?.cancel(true)
        }
        mainHandler.postDelayed(timeout, 30_000L)

        val task = ModuleCapabilityWorker.submit {
            if (once.get()) return@submit
            val resolved = try { resolve() }
            catch (error: ModulePortFailure) {
                deliver(receipt(request, error.code, MediaCapabilityProtocolV1.Outcome.REJECTED)); return@submit
            } catch (_: Exception) {
                deliver(receipt(request, MediaCapabilityProtocolV1.Code.EXECUTION_FAILED,
                    MediaCapabilityProtocolV1.Outcome.REJECTED)); return@submit
            } catch (_: LinkageError) {
                deliver(receipt(request, MediaCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE,
                    MediaCapabilityProtocolV1.Outcome.REJECTED)); return@submit
            }
            mainHandler.post {
                if (once.get()) return@post // Timed-out validation must never dispatch a late mutation.
                val refusal = try { resolved.refusalBeforeDispatch() }
                    catch (_: Exception) { MediaCapabilityProtocolV1.Code.EXECUTION_FAILED }
                if (refusal != null) {
                    deliver(receipt(request, refusal, MediaCapabilityProtocolV1.Outcome.REJECTED))
                    return@post
                }
                // After dispatch an exception cannot prove that no mutation occurred.
                try { resolved.port.execute(context, request, deliver) }
                catch (_: Exception) {
                    deliver(receipt(request, MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN,
                        MediaCapabilityProtocolV1.Outcome.UNKNOWN))
                } catch (_: LinkageError) {
                    deliver(receipt(request, MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN,
                        MediaCapabilityProtocolV1.Outcome.UNKNOWN))
                } catch (_: AssertionError) {
                    deliver(receipt(request, MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN,
                        MediaCapabilityProtocolV1.Outcome.UNKNOWN))
                }
            }
        }
        pending.set(task)
        if (task == null) deliver(receipt(request, "MODULE_BUSY", MediaCapabilityProtocolV1.Outcome.REJECTED))
        else if (once.get()) task.cancel(true)
    }

    private fun matches(
        request: MediaCapabilityProtocolV1.Request,
        reply: MediaCapabilityProtocolV1.Receipt
    ): Boolean {
        if (request.requestId != reply.requestId ||
            request.capabilityId != reply.capabilityId ||
            request.idempotencyKey != reply.idempotencyKey) return false
        // A signed query, Cookie or Authorization must never leak through
        // the provider's friendly message or untyped success data.
        val message = reply.message
        if (message != null && (message.length > 256 ||
                message.any { it.code < 32 || it.code == 127 } ||
                message.contains("://") ||
                message.contains("Authorization", ignoreCase = true) ||
                message.contains("Cookie", ignoreCase = true))) return false
        if ((reply.outcome == MediaCapabilityProtocolV1.Outcome.ACCEPTED ||
                reply.outcome == MediaCapabilityProtocolV1.Outcome.COMPLETED) &&
            !MediaCapabilityProtocolV1.validReceiptData(reply.capabilityId, reply.data)) {
            return false
        }
        return when (reply.outcome) {
            MediaCapabilityProtocolV1.Outcome.ACCEPTED ->
                reply.code == MediaCapabilityProtocolV1.Code.ACCEPTED ||
                    reply.code == MediaCapabilityProtocolV1.Code.ALREADY_IN_PROGRESS
            MediaCapabilityProtocolV1.Outcome.COMPLETED ->
                reply.code == MediaCapabilityProtocolV1.Code.OK ||
                    reply.code == MediaCapabilityProtocolV1.Code.ALREADY_COMPLETE
            MediaCapabilityProtocolV1.Outcome.REJECTED ->
                reply.code !in setOf(
                    MediaCapabilityProtocolV1.Code.OK,
                    MediaCapabilityProtocolV1.Code.ACCEPTED,
                    MediaCapabilityProtocolV1.Code.ALREADY_COMPLETE,
                    MediaCapabilityProtocolV1.Code.ALREADY_IN_PROGRESS,
                    MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN
                )
            MediaCapabilityProtocolV1.Outcome.UNKNOWN ->
                reply.code == MediaCapabilityProtocolV1.Code.STATUS_UNKNOWN ||
                    reply.code == MediaCapabilityProtocolV1.Code.EXECUTION_FAILED ||
                    reply.code == MediaCapabilityProtocolV1.Code.MODULE_INCOMPATIBLE ||
                    reply.code == MediaCapabilityProtocolV1.Code.HOST_DETACHED
        }
    }

    private fun receipt(
        request: MediaCapabilityProtocolV1.Request,
        code: String,
        outcome: MediaCapabilityProtocolV1.Outcome
    ) = MediaCapabilityProtocolV1.Receipt(
        request.requestId, request.capabilityId, request.idempotencyKey, code, outcome
    )
}

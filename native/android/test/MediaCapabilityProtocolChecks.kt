package dev.omniflow.omniflow

/** Pure JVM contract checks; no Android services or Media3 implementation required. */
internal object MediaCapabilityProtocolChecks {
    fun runAll(): Int {
        var checks = 0
        fun checkCase(value: Boolean) { check(value); checks++ }
        fun request(
            capability: String,
            args: Map<String, Any?>,
            key: String? = "idem-1",
            id: String = "req-1",
            version: Int = 1
        ) = MediaCapabilityProtocolV1.Request(version, id, capability, key, args)

        val play = request(MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("url" to "https://media.example/video.m3u8?sig=keep",
                "kind" to "HLS", "title" to "Demo", "refererOrigin" to "https://site.example/"))
        checkCase(MediaCapabilityProtocolV1.validateRequest(play) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(play.copy(requestId = "bad id")) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(play.copy(schemaVersion = 2)) ==
            MediaCapabilityProtocolV1.Code.UNSUPPORTED_VERSION)
        checkCase(MediaCapabilityProtocolV1.validateRequest(play.copy(capabilityId = "media.unknown")) ==
            MediaCapabilityProtocolV1.Code.UNKNOWN_CAPABILITY)
        checkCase(MediaCapabilityProtocolV1.validateRequest(play.copy(idempotencyKey = null)) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("url" to "file:///tmp/video.mp4"))) == MediaCapabilityProtocolV1.Code.INVALID_URL)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("url" to "https://user:pass@media.example/a.mp4"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_URL)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("url" to "https://media.example/a.mp4#fragment"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_URL)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("url" to "https://media.example/a.mp4", "refererOrigin" to "https://site.example/path"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("offlineTaskId" to "task-1"))) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("offlineTaskId" to "task-1",
                "url" to "https://media.example/a.mp4"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("offlineTaskId" to "task-1",
                "refererOrigin" to "https://site.example/"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("url" to "https://media.example/a.mp4", "unexpected" to true))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)

        val download = request(MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("action" to "start", "url" to "https://media.example/a.mp4", "confirmed" to true))
        checkCase(MediaCapabilityProtocolV1.validateRequest(download) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(download.copy(
            arguments = download.arguments + ("confirmed" to false))) ==
            MediaCapabilityProtocolV1.Code.USER_CONFIRMATION_REQUIRED)
        checkCase(MediaCapabilityProtocolV1.validateRequest(download.copy(idempotencyKey = null)) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("action" to "pause", "taskId" to "task-1"))) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("action" to "status", "taskId" to "task-1"), key = null)) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("action" to "status", "taskId" to "task-1"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("action" to "pause", "taskId" to "task-1", "url" to "https://media.example/a.mp4"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)

        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.LIBRARY,
            mapOf("action" to "open"))) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.LIBRARY,
            mapOf("action" to "open", "taskId" to "task-1", "mediaRef" to "media-1"))) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.SAVED_CANDIDATES,
            mapOf("url" to "https://media.example/a.mp4", "limit" to 50), key = null)) == null)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.SAVED_CANDIDATES,
            mapOf("url" to "https://media.example/a.mp4", "limit" to 0), key = null)) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)
        checkCase(MediaCapabilityProtocolV1.validateRequest(request(
            MediaCapabilityProtocolV1.Capability.SAVED_CANDIDATES,
            mapOf("url" to "https://media.example/a.mp4"), key = "not-allowed")) ==
            MediaCapabilityProtocolV1.Code.INVALID_ARGUMENTS)

        val wire = play.toWire()
        val parsed = MediaCapabilityProtocolV1.parseRequest(wire)
        checkCase(parsed.valid && parsed.request == play)
        checkCase(!MediaCapabilityProtocolV1.parseRequest("not-a-map").valid)
        checkCase(!MediaCapabilityProtocolV1.parseRequest(wire + ("unexpected" to 1)).valid)
        checkCase(!MediaCapabilityProtocolV1.parseRequest(wire + ("schemaVersion" to 1.5)).valid)

        val reordered = request(MediaCapabilityProtocolV1.Capability.PLAY,
            linkedMapOf("title" to "Demo", "kind" to "HLS",
                "url" to "https://media.example/video.m3u8?sig=keep",
                "refererOrigin" to "https://site.example/"),
            key = "idem-1", id = "req-retry")
        checkCase(MediaCapabilityProtocolV1.fingerprint(play) ==
            MediaCapabilityProtocolV1.fingerprint(reordered))
        checkCase(MediaCapabilityProtocolV1.fingerprint(play) !=
            MediaCapabilityProtocolV1.fingerprint(play.copy(
                arguments = play.arguments + ("title" to "Different"))))
        checkCase(MediaCapabilityProtocolV1.fingerprint(play).length == 64)

        val rejected = MediaCapabilityProtocolV1.Receipt(
            "req-1", MediaCapabilityProtocolV1.Capability.DOWNLOAD, "idem-1",
            MediaCapabilityProtocolV1.Code.LOW_SPACE,
            MediaCapabilityProtocolV1.Outcome.REJECTED,
            retryable = true,
            data = mapOf("private" to "must-not-leak"))
        val rejectedWire = rejected.toWire()
        checkCase(rejectedWire["ok"] == false)
        checkCase((rejectedWire["data"] as Map<*, *>).isEmpty())
        val accepted = MediaCapabilityProtocolV1.Receipt(
            "req-1", MediaCapabilityProtocolV1.Capability.DOWNLOAD, "idem-1",
            MediaCapabilityProtocolV1.Code.ACCEPTED,
            MediaCapabilityProtocolV1.Outcome.ACCEPTED,
            data = mapOf("taskId" to "task-1", "taskState" to "queued"))
        checkCase(accepted.toWire()["ok"] == true)
        checkCase(accepted.toWire()["outcome"] == "accepted")
        checkCase(MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("taskId" to "task-1", "taskState" to "queued",
                "cacheEvidence" to "unknown", "bytesDownloaded" to 0L)))
        checkCase(!MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("taskId" to "task-1", "url" to "https://media.example/?sig=private")))
        checkCase(!MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.DOWNLOAD,
            mapOf("taskId" to "task-1", "bytesDownloaded" to -1L)))
        checkCase(MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.PLAY,
            mapOf("operationId" to "op-1", "state" to "opening")))
        checkCase(MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.LIBRARY,
            mapOf("opened" to true)))
        checkCase(MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.SAVED_CANDIDATES,
            mapOf("matches" to listOf(mapOf(
                "taskId" to "task-1", "matchType" to "exact",
                "taskState" to "completed", "cacheEvidence" to "complete")),
                "hasMore" to false)))
        checkCase(!MediaCapabilityProtocolV1.validReceiptData(
            MediaCapabilityProtocolV1.Capability.SAVED_CANDIDATES,
            mapOf("matches" to listOf(mapOf(
                "taskId" to "task-1", "matchType" to "exact",
                "url" to "https://media.example/?sig=private")))))
        checkCase(MediaCapabilityProtocolV1.Capability.all.size == 4)
        return checks
    }
}

package dev.omniflow.omniflow.content

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * D1c explicit review of a stable legacy export. This works on an immutable,
 * SHA-verified copy of raw bytes; it NEVER trusts arbitrary Markdown frontmatter
 * as an ID, writes an existing stable .md or claims that a three-way merge ran.
 *
 * Historic exports store the base SHA but not a trustworthy original base body.
 * Therefore "both_changed" is an alert, not permission to auto-merge.
 */
internal object ExternalNoteImportPolicy {
    const val FORMAT = "omniflow.external-note-review.v1"
    private const val MAX_IMPORT_BYTES = ContentContract.MAX_BODY_BYTES
    private val sha = Regex("[0-9a-f]{64}")

    enum class State {
        UNCHANGED, ROOM_ONLY_CHANGED, EXTERNAL_ONLY_CHANGED,
        SAME_CONTENT_AS_ROOM, BOTH_CHANGED, RAW_ONLY
    }

    data class Review(
        val state: State, val snapshotSha256: String, val body: String?,
        val currentBodySha256: String, val canImportNewCopy: Boolean,
        val externalChanged: Boolean, val roomChanged: Boolean
    ) {
        val needsReview: Boolean get() = externalChanged
        val providerCasGuaranteed: Boolean get() = false
        val canOverwriteOriginal: Boolean get() = false
        val hasThreeWayMergeProof: Boolean get() = false
    }

    fun inspect(
        itemId: String, baseSha256: String, expectedSnapshotSha256: String,
        snapshotBytes: ByteArray, stableObservedSha256: String,
        currentRoomBody: String, currentRevision: Long, exportedRevision: Long
    ): Review {
        require(ContentContract.uuid(itemId) == itemId && listOf(
            baseSha256, expectedSnapshotSha256, stableObservedSha256
        ).all(sha::matches)) { "EXTERNAL_INVALID_IDENTITY" }
        require(currentRevision > 0 && exportedRevision > 0) { "EXTERNAL_INVALID_REVISION" }
        val actualHash = WorkspaceGroupProtocol.bytesSha256(snapshotBytes)
        require(actualHash == expectedSnapshotSha256) { "EXTERNAL_SNAPSHOT_CHANGED" }
        require(stableObservedSha256 == actualHash) { "EXTERNAL_SOURCE_DRIFT" }
        val currentHash = ContentContract.sha256(currentRoomBody)
        val externalChanged = actualHash != baseSha256
        val roomChanged = currentHash != baseSha256 || currentRevision != exportedRevision
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(snapshotBytes)).toString().also(ContentContract::requireUnicode)
        } catch (_: Exception) { null }
        val usable = text != null && snapshotBytes.size in 1..MAX_IMPORT_BYTES &&
            text.isNotBlank() && text.none {
                it == '\u0000' || it.isISOControl() && it !in "\n\r\t"
            }
        val state = when {
            !usable -> State.RAW_ONLY
            !externalChanged && !roomChanged -> State.UNCHANGED
            !externalChanged -> State.ROOM_ONLY_CHANGED
            actualHash == currentHash -> State.SAME_CONTENT_AS_ROOM
            !roomChanged -> State.EXTERNAL_ONLY_CHANGED
            else -> State.BOTH_CHANGED
        }
        // New NOTE gets a distinct B05 UUID via ContentRepository; unknown YAML
        // fields remain literal body bytes, never source/identity/permission fields.
        val canImport = usable && externalChanged && actualHash != currentHash
        return Review(state, actualHash, text, currentHash, canImport,
            externalChanged, roomChanged)
    }
}

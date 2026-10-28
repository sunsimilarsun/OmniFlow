package dev.omniflow.omniflow.content

import org.json.JSONObject
import java.security.MessageDigest
import java.util.Locale

/** D1a candidate format only: no SAF I/O, source capture, publication or authority change. */
internal object WorkspaceGroupProtocol {
    const val FORMAT = "omniflow.workspace-group.candidate.v1"
    const val OWNER_POLICY = "b05-note-owner.v1"
    const val MAX_MANIFEST_BYTES = 16 * 1024
    const val MAX_MEMBER_BYTES = 6 * 1024 * 1024L
    private val sha = Regex("[0-9a-f]{64}")

    enum class Owner(val wire: String) { NOTE("note"), EXCERPT("excerpt") }
    enum class Role(val wire: String, val fileFormat: String) {
        MARKDOWN("markdown", "note.v2"),
        LEGACY_METADATA("legacy_metadata", "omniflow.s01-note-continuity.v1")
    }

    data class Entity(val module: String, val nativeId: String, val owner: Owner)

    /** Hashes describe equality, never freshness or a total ordering of source snapshots. */
    data class SourceSnapshot(
        val rowRevision: Long,
        val fingerprintSha256: String,
        val graphWatermarkSha256: String,
        val scopeSha256: String
    )

    /** Logical member names are not a frozen SAF layout or stable-file overwrite instruction. */
    data class Member(
        val role: Role, val logicalPath: String, val formatVersion: String,
        val byteLength: Long, val sha256: String
    )

    data class Manifest(
        val entity: Entity,
        val source: SourceSnapshot,
        val generation: Long,
        val parentCommitSha256: String?,
        val members: List<Member>,
        val format: String = FORMAT,
        val ownerPolicy: String = OWNER_POLICY
    )

    data class ObservedMember(val role: Role, val bytes: ByteArray)
    data class Readback(
        val candidateCommitSha256: String,
        val memberSetSha256: String,
        val checkedMemberCount: Int
    ) {
        // Byte equality is not a domain decode, a durable write or source/authority proof.
        val canPublish: Boolean get() = false
        val authorityActivated: Boolean get() = false
    }

    enum class CandidateDisposition { NEW_CANDIDATE, IDENTICAL_RETRY }

    fun requireSha(value: String) {
        require(sha.matches(value)) { "GROUP_INVALID_SHA256" }
    }

    fun validateEntity(value: Entity) {
        require(value.module == "b05" && ContentContract.uuid(value.nativeId) == value.nativeId) {
            "GROUP_INVALID_ENTITY"
        }
    }

    fun validateSource(value: SourceSnapshot) {
        require(value.rowRevision > 0) { "GROUP_INVALID_ROW_REVISION" }
        requireSha(value.fingerprintSha256)
        requireSha(value.graphWatermarkSha256)
        requireSha(value.scopeSha256)
    }

    fun logicalPath(entity: Entity, role: Role): String {
        validateEntity(entity)
        require(entity.owner == Owner.NOTE) { "GROUP_OWNER_NOT_SUPPORTED" }
        return when (role) {
            Role.MARKDOWN -> "Notes/note-" + entity.nativeId + ".md"
            Role.LEGACY_METADATA -> ".omniflow/Metadata/b05/" + entity.nativeId + ".json"
        }
    }

    fun member(entity: Entity, role: Role, bytes: ByteArray): Member = Member(
        role, logicalPath(entity, role), role.fileFormat, bytes.size.toLong(), bytesSha256(bytes)
    )

    fun validate(value: Manifest): Manifest {
        require(value.format == FORMAT) { "GROUP_UNSUPPORTED_FORMAT" }
        require(value.ownerPolicy == OWNER_POLICY) { "GROUP_UNSUPPORTED_OWNER_POLICY" }
        validateEntity(value.entity)
        require(value.entity.owner == Owner.NOTE) { "GROUP_OWNER_NOT_SUPPORTED" }
        validateSource(value.source)
        require(value.generation > 0) { "GROUP_INVALID_GENERATION" }
        if (value.generation == 1L) {
            require(value.parentCommitSha256 == null) { "GROUP_UNEXPECTED_PARENT" }
        } else {
            require(value.parentCommitSha256 != null) { "GROUP_PARENT_REQUIRED" }
            requireSha(value.parentCommitSha256)
        }
        require(value.members.size == Role.values().size &&
            value.members.map { it.role }.toSet() == Role.values().toSet()) {
            "GROUP_MEMBER_SET_MISMATCH"
        }
        for (member in value.members) {
            require(member.logicalPath == logicalPath(value.entity, member.role)) {
                "GROUP_MEMBER_PATH_MISMATCH"
            }
            require(member.formatVersion == member.role.fileFormat) { "GROUP_MEMBER_FORMAT_MISMATCH" }
            val limit = if (member.role == Role.LEGACY_METADATA) 512 * 1024L else MAX_MEMBER_BYTES
            require(member.byteLength in 1..limit) { "GROUP_MEMBER_SIZE_LIMIT" }
            requireSha(member.sha256)
        }
        return value
    }

    private fun quoted(value: String) = JSONObject.quote(value)
    private fun sourceJson(value: SourceSnapshot): String =
        "{\"rowRevision\":" + value.rowRevision +
            ",\"fingerprintSha256\":" + quoted(value.fingerprintSha256) +
            ",\"graphWatermarkSha256\":" + quoted(value.graphWatermarkSha256) +
            ",\"scopeSha256\":" + quoted(value.scopeSha256) + "}"

    private fun membersJson(value: Manifest): String = value.members.sortedBy { it.role.ordinal }
        .joinToString(prefix = "[", postfix = "]", separator = ",") {
            "{\"role\":" + quoted(it.role.wire) + ",\"logicalPath\":" + quoted(it.logicalPath) +
                ",\"formatVersion\":" + quoted(it.formatVersion) +
                ",\"byteLength\":" + it.byteLength + ",\"sha256\":" + quoted(it.sha256) + "}"
        }

    /** Canonical encoding rejects ambiguous/duplicate/unknown keys when decoding. */
    fun encode(value: Manifest): String {
        validate(value)
        return "{\"format\":" + quoted(value.format) + ",\"ownerPolicy\":" + quoted(value.ownerPolicy) +
            ",\"module\":" + quoted(value.entity.module) +
            ",\"nativeId\":" + quoted(value.entity.nativeId) +
            ",\"owner\":" + quoted(value.entity.owner.wire) +
            ",\"source\":" + sourceJson(value.source) +
            ",\"generation\":" + value.generation +
            ",\"parentCommitSha256\":" + (value.parentCommitSha256?.let(::quoted) ?: "null") +
            ",\"members\":" + membersJson(value) + "}"
    }

    fun decode(text: String): Manifest {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_MANIFEST_BYTES) { "GROUP_MANIFEST_TOO_LARGE" }
        val value = try {
            val json = JSONObject(text)
            require(json.length() == 9)
            val source = json.getJSONObject("source")
            require(source.length() == 4)
            val members = json.getJSONArray("members")
            require(members.length() == Role.values().size)
            Manifest(
                Entity(json.getString("module"), json.getString("nativeId"),
                    Owner.values().single { it.wire == json.getString("owner") }),
                SourceSnapshot(source.getLong("rowRevision"), source.getString("fingerprintSha256"),
                    source.getString("graphWatermarkSha256"), source.getString("scopeSha256")),
                json.getLong("generation"),
                if (json.isNull("parentCommitSha256")) null else json.getString("parentCommitSha256"),
                (0 until members.length()).map { index ->
                    val member = members.getJSONObject(index)
                    require(member.length() == 5)
                    Member(Role.values().single { it.wire == member.getString("role") },
                        member.getString("logicalPath"), member.getString("formatVersion"),
                        member.getLong("byteLength"), member.getString("sha256"))
                },
                json.getString("format"), json.getString("ownerPolicy")
            )
        } catch (_: Exception) { throw IllegalArgumentException("GROUP_INVALID_MANIFEST") }
        // Includes integer syntax, key/array order, duplicate keys, trailing bytes and unicode spelling.
        require(encode(value) == text) { "GROUP_NON_CANONICAL_MANIFEST" }
        return value
    }

    fun commitSha256(value: Manifest): String = ContentContract.sha256(encode(value))
    fun memberSetSha256(value: Manifest): String {
        validate(value)
        return ContentContract.sha256(membersJson(value))
    }
    fun sourceSha256(value: SourceSnapshot): String {
        validateSource(value)
        return ContentContract.sha256(sourceJson(value))
    }
    fun bytesSha256(value: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(value)
        .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }

    /** Parent must be independently read/verified by a future caller. This does not scan a chain. */
    fun checkParent(value: Manifest, parent: Manifest?) {
        validate(value)
        if (parent == null) {
            require(value.generation == 1L && value.parentCommitSha256 == null) { "GROUP_PARENT_MISSING" }
            return
        }
        validate(parent)
        require(value.entity == parent.entity && value.ownerPolicy == parent.ownerPolicy) {
            "GROUP_PARENT_ENTITY_MISMATCH"
        }
        require(parent.generation < Long.MAX_VALUE && value.generation == parent.generation + 1L &&
            value.parentCommitSha256 == commitSha256(parent)) { "GROUP_PARENT_CONFLICT" }
        require(value.source.rowRevision >= parent.source.rowRevision) { "GROUP_ROW_REVISION_REGRESSION" }
        // Equal row revisions with new incoming relations are valid candidates, not freshness proofs.
    }

    /** Same candidate hash is an idempotent retry; another child of that parent is a conflict. */
    fun inspectCandidate(value: Manifest, parent: Manifest?, observedChildCommitSha256: String?): CandidateDisposition {
        checkParent(value, parent)
        if (observedChildCommitSha256 == null) return CandidateDisposition.NEW_CANDIDATE
        requireSha(observedChildCommitSha256)
        require(observedChildCommitSha256 == commitSha256(value)) { "GROUP_CHILD_FORK" }
        return CandidateDisposition.IDENTICAL_RETRY
    }

    fun inspectMembers(value: Manifest, observed: List<ObservedMember>): Readback {
        validate(value)
        require(observed.size == value.members.size &&
            observed.map { it.role }.toSet() == value.members.map { it.role }.toSet()) {
            "GROUP_READBACK_MEMBER_SET_MISMATCH"
        }
        for (member in value.members) {
            val bytes = observed.single { it.role == member.role }.bytes
            require(bytes.size.toLong() == member.byteLength) { "GROUP_READBACK_LENGTH_MISMATCH" }
            require(bytesSha256(bytes) == member.sha256) { "GROUP_READBACK_HASH_MISMATCH" }
        }
        return Readback(commitSha256(value), memberSetSha256(value), observed.size)
    }
}

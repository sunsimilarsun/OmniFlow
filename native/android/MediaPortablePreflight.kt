package dev.omniflow.omniflow

import java.security.MessageDigest

/**
 * S08M B1 pure domain-side preflight for the *future* S00 storage port.
 *
 * No Android Context, DocumentFile, SAF I/O, private prefs, Media3 cache,
 * active DownloadManager, second task store, writer or success receipt.
 * Every source/provider witness must be rechecked by S00 immediately before
 * a physical operation. READY means "safe to ask S00", not staged or committed.
 */
internal object MediaPortablePreflight {
    enum class Grant { UNCHECKED, READ_ONLY, READ_WRITE, PERMISSION_LOST, UNSUPPORTED }
    enum class Head { UNCHECKED, ABSENT, PRESENT }

    enum class Code(val wire: String) {
        READY_FOR_S00("S08M_READY_FOR_S00"),
        SAME_BYTES_NEED_READBACK("S08M_SAME_HEAD_NEEDS_READBACK"),
        INVALID_MANIFEST("S08M_INVALID_MANIFEST"),
        SOURCE_UNVERIFIED("S08M_SOURCE_UNVERIFIED"),
        SOURCE_STALE("S08M_SOURCE_STALE"),
        SOURCE_INCOMPLETE("S08M_SOURCE_INCOMPLETE"),
        CONSENT_REQUIRED("S08M_CONSENT_REQUIRED"),
        GRANT_UNCHECKED("S08M_GRANT_UNCHECKED"),
        PERMISSION_LOST("S08M_PERMISSION_LOST"),
        READ_ONLY("S08M_READ_ONLY"),
        UNSUPPORTED_PROVIDER("S08M_UNSUPPORTED_PROVIDER"),
        HEAD_UNCHECKED("S08M_HEAD_UNCHECKED"),
        DESTINATION_CONFLICT("S08M_DESTINATION_CONFLICT")
    }

    /** Source-side revision/hash must represent a consistent, complete, real
     * business snapshot. An expiring MediaPlaylistStore token is NOT one.
     */
    data class SourceAudit(
        val nativeId: String,
        val capturedRevision: String?,
        val capturedHash: String?,
        val latestRevision: String?,
        val latestHash: String?,
        val consistentSnapshot: Boolean,
        val relationsClosed: Boolean,
        val sourcePlaylistCount: Int?,
        val sourceEntryCount: Int?
    )

    /** Head data must be S00-observed, not a cached UI guess or SAF documentId. */
    data class ProviderAudit(
        val grant: Grant,
        val head: Head,
        val headSha256: String? = null
    )

    data class Receipt(
        val module: String,
        val nativeId: String,
        val sourceRevision: String?,
        val sourceHash: String?,
        val destinationLogicalPath: String,
        val destinationHash: String?,
        val fileFormatVersion: String,
        val authorityState: String,
        val checkedAt: String?,
        val lastErrorCode: String?
    )

    data class Plan(
        val code: Code,
        val receipt: Receipt,
        val candidateJson: String?,
        val coverage: MediaPortableManifest.Coverage?,
        val warnings: List<String>
    ) {
        val canRequestS00Stage: Boolean get() = code == Code.READY_FOR_S00
        val includesMediaFiles: Boolean get() = false
        val filePrimary: Boolean get() = false
    }

    private val opaqueId = Regex("[A-Za-z0-9][A-Za-z0-9_-]{7,127}")
    private val revision = Regex("[0-9]{1,18}")
    private val digest = Regex("[a-f0-9]{64}")

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 255) }

    fun plan(
        payload: ByteArray,
        source: SourceAudit,
        provider: ProviderAudit,
        explicitUserConsent: Boolean
    ): Plan {
        // Corrupt JSON and unsafe URL/metadata must never be reflected in error text.
        val library = runCatching { MediaPortableManifest.decodeBytes(payload) }.getOrNull()
        val canonical = library?.let {
            runCatching { MediaPortableManifest.encode(it) }.getOrNull()
        }
        val candidateHash = canonical?.toByteArray(Charsets.UTF_8)?.let(::sha256)
        val coverage = library?.let { MediaPortableManifest.coverage(it) }
        val warnings = buildList {
            add("S08M_PRIVATE_MEDIA3_INDEX_AND_CACHE_NOT_PORTABLE")
            if (coverage != null && coverage.missingSourceCount > 0)
                add("S08M_UNAVAILABLE_MEDIA_SOURCES")
            if (coverage != null && (coverage.workspaceFileRefCount > 0 ||
                coverage.subtitleFileRefCount > 0))
                add("S08M_FILE_REFS_NOT_YET_VERIFIED_OR_INCLUDED")
        }

        val code = when {
            canonical == null -> Code.INVALID_MANIFEST
            !explicitUserConsent -> Code.CONSENT_REQUIRED
            provider.grant == Grant.PERMISSION_LOST -> Code.PERMISSION_LOST
            provider.grant == Grant.UNSUPPORTED -> Code.UNSUPPORTED_PROVIDER
            provider.grant == Grant.READ_ONLY -> Code.READ_ONLY
            provider.grant != Grant.READ_WRITE -> Code.GRANT_UNCHECKED
            !opaqueId.matches(source.nativeId) ||
                source.capturedRevision == null ||
                !revision.matches(source.capturedRevision) ||
                source.capturedHash == null || !digest.matches(source.capturedHash) ||
                source.latestRevision == null ||
                !revision.matches(source.latestRevision) ||
                source.latestHash == null || !digest.matches(source.latestHash) ||
                !source.consistentSnapshot || !source.relationsClosed -> Code.SOURCE_UNVERIFIED
            source.capturedRevision != source.latestRevision ||
                source.capturedHash != source.latestHash -> Code.SOURCE_STALE
            source.sourcePlaylistCount == null || source.sourceEntryCount == null ||
                source.sourcePlaylistCount != coverage?.playlistCount ||
                source.sourceEntryCount != coverage?.itemCount -> Code.SOURCE_INCOMPLETE
            provider.head == Head.UNCHECKED -> Code.HEAD_UNCHECKED
            provider.head == Head.ABSENT && provider.headSha256 != null ->
                Code.HEAD_UNCHECKED
            provider.head == Head.PRESENT &&
                (provider.headSha256 == null || !digest.matches(provider.headSha256)) ->
                Code.HEAD_UNCHECKED
            provider.head == Head.PRESENT && provider.headSha256 != candidateHash ->
                Code.DESTINATION_CONFLICT
            provider.head == Head.PRESENT -> Code.SAME_BYTES_NEED_READBACK
            else -> Code.READY_FOR_S00
        }
        val available = code == Code.READY_FOR_S00
        return Plan(
            code = code,
            receipt = Receipt(
                module = "media",
                nativeId = source.nativeId.takeIf { opaqueId.matches(it) } ?: "invalid_media_id",
                sourceRevision = source.capturedRevision?.takeIf { revision.matches(it) },
                sourceHash = source.capturedHash?.takeIf { digest.matches(it) },
                destinationLogicalPath = MediaPortableManifest.LOGICAL_PATH,
                destinationHash = if (canonical != null) candidateHash else null,
                fileFormatVersion = MediaPortableManifest.SCHEMA,
                // B1 can NEVER assert staged/verified/activation_pending/file_primary.
                authorityState = "legacy_authority",
                checkedAt = null,
                lastErrorCode = if (available) null else code.wire
            ),
            candidateJson = if (available) canonical else null,
            coverage = coverage,
            warnings = warnings
        )
    }
}

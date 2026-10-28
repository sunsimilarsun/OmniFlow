package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Small opaque byte fixtures: domain decode/capture/restore are deliberately not simulated. */
internal object WorkspaceGroupFixture {
    val entity = WorkspaceGroupProtocol.Entity("b05", "550e8400-e29b-41d4-a716-446655440000",
        WorkspaceGroupProtocol.Owner.NOTE)
    val other = entity.copy(nativeId = "550e8400-e29b-41d4-a716-446655440001")
    val markdown = "# Original note\n\n正文\n".toByteArray(Charsets.UTF_8)
    val metadata = "{\"fixture\":\"full legacy metadata is domain owned\"}".toByteArray(Charsets.UTF_8)
    fun hash(value: String) = ContentContract.sha256(value)
    fun source() = WorkspaceGroupProtocol.SourceSnapshot(7, hash("row and complete graph"),
        hash("graph scope watermark"), hash("one selected entity and its closure"))
    fun manifest(source: WorkspaceGroupProtocol.SourceSnapshot = source(),
        generation: Long = 1, parent: String? = null) = WorkspaceGroupProtocol.Manifest(
        entity, source, generation, parent, listOf(
            WorkspaceGroupProtocol.member(entity, WorkspaceGroupProtocol.Role.MARKDOWN, markdown),
            WorkspaceGroupProtocol.member(entity, WorkspaceGroupProtocol.Role.LEGACY_METADATA, metadata)
        ))
    fun observed() = listOf(
        WorkspaceGroupProtocol.ObservedMember(WorkspaceGroupProtocol.Role.MARKDOWN, markdown.copyOf()),
        WorkspaceGroupProtocol.ObservedMember(WorkspaceGroupProtocol.Role.LEGACY_METADATA, metadata.copyOf())
    )
    fun readback(candidate: WorkspaceGroupProtocol.Manifest = manifest()) =
        WorkspaceGroupProtocol.inspectMembers(candidate, observed())
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class WorkspaceGroupProtocolTest {
    private val f = WorkspaceGroupFixture

    private fun rejected(code: String, action: () -> Unit) {
        assertEquals(code, assertThrows(IllegalArgumentException::class.java) { action() }.message)
    }

    @Test fun canonicalRoundTripIncludesFullHashesAndIsIndependentOfInputMemberOrder() {
        val candidate = f.manifest()
        val encoded = WorkspaceGroupProtocol.encode(candidate)
        assertEquals(candidate, WorkspaceGroupProtocol.decode(encoded))
        assertEquals(encoded, WorkspaceGroupProtocol.encode(candidate.copy(members = candidate.members.reversed())))
        assertTrue(encoded.contains(candidate.source.fingerprintSha256))
        assertTrue(encoded.contains(candidate.source.graphWatermarkSha256))
        assertTrue(encoded.contains(candidate.members[0].sha256))
        assertNotEquals(WorkspaceGroupProtocol.commitSha256(candidate),
            WorkspaceGroupProtocol.commitSha256(candidate.copy(source = candidate.source.copy(scopeSha256 = f.hash("another scope")))))
    }

    @Test fun readbackRequiresBothExactMembersAndDoesNotClaimPublicationOrAuthority() {
        val result = f.readback()
        assertEquals(2, result.checkedMemberCount)
        assertEquals(WorkspaceGroupProtocol.commitSha256(f.manifest()), result.candidateCommitSha256)
        assertFalse(result.canPublish)
        assertFalse(result.authorityActivated)
        rejected("GROUP_READBACK_MEMBER_SET_MISMATCH") {
            WorkspaceGroupProtocol.inspectMembers(f.manifest(), f.observed().take(1))
        }
        rejected("GROUP_READBACK_MEMBER_SET_MISMATCH") {
            WorkspaceGroupProtocol.inspectMembers(f.manifest(), listOf(f.observed()[0], f.observed()[0]))
        }
    }

    @Test fun missingCompanionAndDuplicateMemberRoleCannotFormAGroup() {
        val candidate = f.manifest()
        rejected("GROUP_MEMBER_SET_MISMATCH") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = candidate.members.take(1)))
        }
        rejected("GROUP_MEMBER_SET_MISMATCH") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = listOf(candidate.members[0], candidate.members[0])))
        }
    }

    @Test fun changedBytesAtEqualLengthAndTruncatedCompanionFailReadback() {
        val observed = f.observed()
        val changed = observed[0].bytes.copyOf().also { it[0] = (it[0] + 1).toByte() }
        rejected("GROUP_READBACK_HASH_MISMATCH") {
            WorkspaceGroupProtocol.inspectMembers(f.manifest(), listOf(observed[0].copy(bytes = changed), observed[1]))
        }
        rejected("GROUP_READBACK_LENGTH_MISMATCH") {
            WorkspaceGroupProtocol.inspectMembers(f.manifest(), listOf(observed[0],
                observed[1].copy(bytes = observed[1].bytes.dropLast(1).toByteArray())))
        }
    }

    @Test fun unsupportedGroupOwnerAndMemberVersionsFailClosed() {
        val candidate = f.manifest()
        rejected("GROUP_UNSUPPORTED_FORMAT") { WorkspaceGroupProtocol.encode(candidate.copy(format = "omniflow.workspace-group.v2")) }
        rejected("GROUP_UNSUPPORTED_OWNER_POLICY") { WorkspaceGroupProtocol.encode(candidate.copy(ownerPolicy = "b05-note-owner.v2")) }
        rejected("GROUP_OWNER_NOT_SUPPORTED") {
            WorkspaceGroupProtocol.encode(candidate.copy(entity = candidate.entity.copy(owner = WorkspaceGroupProtocol.Owner.EXCERPT)))
        }
        rejected("GROUP_MEMBER_FORMAT_MISMATCH") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = listOf(candidate.members[0].copy(formatVersion = "note.v1"), candidate.members[1])))
        }
        rejected("GROUP_MEMBER_FORMAT_MISMATCH") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = listOf(candidate.members[0], candidate.members[1].copy(formatVersion = "metadata.v9"))))
        }
    }

    @Test fun pathsLengthsAndHashSyntaxAreBoundedBeforeAnyIo() {
        val candidate = f.manifest()
        rejected("GROUP_MEMBER_PATH_MISMATCH") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = listOf(candidate.members[0].copy(logicalPath = "Notes/../other.md"), candidate.members[1])))
        }
        rejected("GROUP_MEMBER_SIZE_LIMIT") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = listOf(candidate.members[0], candidate.members[1].copy(byteLength = 512 * 1024L + 1))))
        }
        rejected("GROUP_INVALID_SHA256") {
            WorkspaceGroupProtocol.encode(candidate.copy(members = listOf(candidate.members[0].copy(sha256 = "a".repeat(63)), candidate.members[1])))
        }
    }

    @Test fun duplicateUnknownKeysNumericCoercionAndTrailingBytesAreRejected() {
        val text = WorkspaceGroupProtocol.encode(f.manifest())
        listOf(
            text.replace("\"generation\":1", "\"generation\":1,\"generation\":1"),
            text.replace("\"generation\":1", "\"generation\":1,\"unknown\":0"),
            text.replace("\"generation\":1", "\"generation\":1.0"),
            text.replace("\"rowRevision\":7", "\"rowRevision\":\"7\""),
            text + " trailing", text + "\n"
        ).forEach { invalid -> assertThrows(IllegalArgumentException::class.java) { WorkspaceGroupProtocol.decode(invalid) } }
    }

    @Test fun sameRowRevisionWithNewIncomingGraphCanBeANewCandidate() {
        val parent = f.manifest()
        val nextSource = parent.source.copy(fingerprintSha256 = f.hash("same row plus new incoming relation"),
            graphWatermarkSha256 = f.hash("new transaction graph watermark"))
        val child = f.manifest(nextSource, 2, WorkspaceGroupProtocol.commitSha256(parent))
        assertEquals(parent.source.rowRevision, child.source.rowRevision)
        WorkspaceGroupProtocol.checkParent(child, parent)
        assertNotEquals(WorkspaceGroupProtocol.commitSha256(parent), WorkspaceGroupProtocol.commitSha256(child))
    }

    @Test fun wrongParentSkippedGenerationAndSourceRowRegressionAreRejected() {
        val parent = f.manifest()
        val child = f.manifest(generation = 2, parent = WorkspaceGroupProtocol.commitSha256(parent))
        rejected("GROUP_PARENT_CONFLICT") { WorkspaceGroupProtocol.checkParent(child.copy(parentCommitSha256 = f.hash("wrong parent")), parent) }
        rejected("GROUP_PARENT_CONFLICT") { WorkspaceGroupProtocol.checkParent(child.copy(generation = 3), parent) }
        rejected("GROUP_PARENT_MISSING") { WorkspaceGroupProtocol.checkParent(child, null) }
        val anotherEntityParent = parent.copy(
            entity = f.other,
            members = parent.members.map {
                it.copy(logicalPath = WorkspaceGroupProtocol.logicalPath(f.other, it.role))
            }
        )
        rejected("GROUP_PARENT_ENTITY_MISMATCH") {
            WorkspaceGroupProtocol.checkParent(child, anotherEntityParent)
        }
        rejected("GROUP_ROW_REVISION_REGRESSION") { WorkspaceGroupProtocol.checkParent(child.copy(source = child.source.copy(rowRevision = 6)), parent) }
    }

    @Test fun identicalRetryIsIdempotentButAnotherChildOfSameParentIsAFork() {
        val parent = f.manifest()
        val child = f.manifest(generation = 2, parent = WorkspaceGroupProtocol.commitSha256(parent))
        val hash = WorkspaceGroupProtocol.commitSha256(child)
        assertEquals(WorkspaceGroupProtocol.CandidateDisposition.NEW_CANDIDATE,
            WorkspaceGroupProtocol.inspectCandidate(child, parent, null))
        assertEquals(WorkspaceGroupProtocol.CandidateDisposition.IDENTICAL_RETRY,
            WorkspaceGroupProtocol.inspectCandidate(child, parent, hash))
        assertEquals(hash, WorkspaceGroupProtocol.commitSha256(WorkspaceGroupProtocol.decode(WorkspaceGroupProtocol.encode(child))))
        rejected("GROUP_CHILD_FORK") { WorkspaceGroupProtocol.inspectCandidate(child, parent, f.hash("competing child")) }
    }

    @Test fun versionedHistoryRequiresContiguousVerifiedParentsAndAllowsReadOnlyRetry() {
        val one = f.manifest()
        val two = f.manifest(source = one.source.copy(rowRevision = 8,
            fingerprintSha256 = f.hash("second revision")), generation = 2,
            parent = WorkspaceGroupProtocol.commitSha256(one))
        val three = f.manifest(source = two.source.copy(rowRevision = 9,
            fingerprintSha256 = f.hash("third revision")), generation = 3,
            parent = WorkspaceGroupProtocol.commitSha256(two))
        assertEquals(WorkspaceGroupHistory.Decision.NEW_CANDIDATE,
            WorkspaceGroupHistory.inspectWrite(one, emptyList()))
        assertEquals(WorkspaceGroupHistory.Decision.NEW_CANDIDATE,
            WorkspaceGroupHistory.inspectWrite(two, listOf(one)))
        assertEquals(WorkspaceGroupHistory.Decision.NEW_CANDIDATE,
            WorkspaceGroupHistory.inspectWrite(three, listOf(two, one)))
        assertEquals(WorkspaceGroupHistory.Decision.IDENTICAL_RETRY,
            WorkspaceGroupHistory.inspectWrite(two, listOf(one, two, three)))
        assertEquals(three, WorkspaceGroupHistory.tip(f.entity, listOf(three, one, two)))
        rejected("GROUP_CHILD_FORK") {
            WorkspaceGroupHistory.inspectWrite(two.copy(source = two.source.copy(
                fingerprintSha256 = f.hash("conflicting second child"))), listOf(one, two))
        }
        rejected("GROUP_HISTORY_FORK_OR_GAP") { WorkspaceGroupHistory.tip(f.entity, listOf(one, three)) }
        rejected("GROUP_PARENT_CONFLICT") {
            WorkspaceGroupHistory.tip(f.entity, listOf(one, two.copy(parentCommitSha256 = f.hash("wrong"))))
        }
        rejected("GROUP_HISTORY_ENTITY_MISMATCH") { WorkspaceGroupHistory.tip(f.other, listOf(one)) }
        rejected("GROUP_HISTORY_LIMIT") {
            WorkspaceGroupHistory.inspectWrite(three, List(257) { one })
        }
    }

}

package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class OpenNotePrimaryChainTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val one = "a".repeat(64)
    private val two = "b".repeat(64)

    @Test fun singleNoteAndUpdatesAreRecoverableFromFilesAlone() {
        val first = OpenNotePrimaryChain.next(id, null, one, two)
        val f1 = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(first), OpenNotePrimaryChain.encode(first))
        val resolved1 = OpenNotePrimaryChain.resolve(id, listOf(f1))
        assertEquals(1L, resolved1?.record?.noteRevision)
        val second = OpenNotePrimaryChain.next(id, resolved1, two, one)
        val f2 = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(second), OpenNotePrimaryChain.encode(second))
        val resolved = OpenNotePrimaryChain.resolve(id, listOf(f2, f1))
        assertEquals(2L, resolved?.record?.generation)
        assertEquals(resolved1?.sha256, resolved?.record?.parentSha256)
    }

    @Test fun orphanAndForkCannotBecomeActivePrimaryNotes() {
        assertNull(OpenNotePrimaryChain.resolve(id, emptyList()))
        val first = OpenNotePrimaryChain.next(id, null, one, two)
        val f1 = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(first), OpenNotePrimaryChain.encode(first))
        val altered = first.copy(bodySha256 = one)
        val fork = OpenNotePrimaryChain.File(
            OpenNotePrimaryChain.markerName(altered), OpenNotePrimaryChain.encode(altered))
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.resolve(id, listOf(f1, fork))
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.resolve(id, listOf(fork.copy(
                content = fork.content + " ")))
        }
    }

    @Test fun nextMustFollowParentAndImmutableSha() {
        val first = OpenNotePrimaryChain.next(id, null, one, two)
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.next("not-a-uuid", null, one, two)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNotePrimaryChain.decode(OpenNotePrimaryChain.File(
                "note-$id-primary-g1-incorrect.json",
                OpenNotePrimaryChain.encode(first)))
        }
    }
}

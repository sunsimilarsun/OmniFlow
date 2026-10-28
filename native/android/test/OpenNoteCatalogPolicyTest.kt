package dev.omniflow.omniflow.content

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class OpenNoteCatalogPolicyTest {
    private val id1 = "550e8400-e29b-41d4-a716-446655440000"
    private val id2 = "550e8400-e29b-41d4-a716-446655440001"
    private val id3 = "550e8400-e29b-41d4-a716-446655440002"
    private val hash = "a".repeat(16)

    private fun filenames() = listOf(
        "note-$id3-commit-g1-$hash.json",
        "note-$id1-migration-r3-$hash.md", // no commit -> not listed
        "note-$id1-commit-g1-$hash.json",
        "note-$id2-commit-g1-$hash.json",
        "note-$id1-commit-g2-$hash.json", // no duplicate identity
        "other-file.txt"
    )

    @Test fun deterministicPagesCanBeReconstructedWithoutRoom() {
        val first = OpenNoteCatalogPolicy.page(filenames(), null, 2)
        assertEquals(listOf(id1, id2), first.ids)
        assertEquals(3, first.total)
        val second = OpenNoteCatalogPolicy.page(filenames().reversed(), first.nextCursor, 2)
        assertEquals(listOf(id3), second.ids)
        assertNull(second.nextCursor)
    }

    @Test fun directoryMutationsInvalidateCursorInsteadOfSkippingRecords() {
        val first = OpenNoteCatalogPolicy.page(filenames(), null, 1)
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCatalogPolicy.page(filenames() + "renamed.txt", first.nextCursor, 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCatalogPolicy.page(filenames(), "bad-cursor", 1)
        }
    }

    @Test fun malformedMarkerAndOutOfBoundsPagesFailClosed() {
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCatalogPolicy.page(listOf("note-$id1-commit-invalid.json"), null, 10)
        }
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCatalogPolicy.page(filenames(), null, 11)
        }
        assertEquals(emptyList<String>(),
            OpenNoteCatalogPolicy.page(listOf("readme.md"), null, 10).ids)
    }
    @Test fun primaryModeListsOnlyFileFirstNotesAndRejectsCorruptMarkers() {
        val names = listOf(
            "note-$id1-primary-g1-$hash.json",
            "note-$id2-primary-g1-$hash.json",
            "note-$id1-commit-g1-$hash.json",
            "note-$id3-v1-$hash.md"
        )
        val page = OpenNoteCatalogPolicy.page(names, null, 10, primary = true)
        assertEquals(listOf(id1, id2), page.ids)
        assertEquals(2, page.total)
        assertThrows(IllegalArgumentException::class.java) {
            OpenNoteCatalogPolicy.page(names +
                "note-$id3-primary-malformed.json", null, 10, primary = true)
        }
    }

}

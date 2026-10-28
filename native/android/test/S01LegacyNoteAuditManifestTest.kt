package dev.omniflow.omniflow.content

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class S01LegacyNoteAuditManifestTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val body = "算法\r\n🧭"
    private fun report(): S01LegacyNoteAudit.Report {
        val note = S01LegacyNoteAudit.Note(id, 8, "题目", body, "markdown",
            "user_authored", "full", null, "", ContentContract.sha256(body),
            1, 2, null, false, false, null, null,
            emptyList(), listOf(S01LegacyNoteAudit.Source("web", "private-guid", 2, null, null)),
            emptyList(), emptyList())
        return S01LegacyNoteAudit.audit(S01LegacyNoteAudit.Snapshot(3, 4, listOf(note), 0))
    }

    @Test fun canonicalAuditCanBeReopenedWithoutExposingBodyOrSourceKeys() {
        val report = report()
        val bytes = S01LegacyNoteAuditManifest.encode(report)
        assertEquals(report, S01LegacyNoteAuditManifest.decode(bytes))
        assertFalse(bytes.contains(body))
        assertFalse(bytes.contains("private-guid"))
        assertFalse(bytes.contains("题目"))
        assertEquals(bytes, S01LegacyNoteAuditManifest.encode(
            S01LegacyNoteAuditManifest.decode(bytes)))
    }

    @Test fun alteredCountsDuplicateKeysAndUnsupportedSchemaAreRejected() {
        val original = S01LegacyNoteAuditManifest.encode(report())
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteAuditManifest.decode(original.replace("\"sourceCount\":1", "\"sourceCount\":2"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteAuditManifest.decode(original.replace("\"schemaVersion\":3",
                "\"schemaVersion\":4"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteAuditManifest.decode(original.replace("\"module\":\"b05.note\"",
                "\"unexpected\":1,\"module\":\"b05.note\""))
        }
        assertThrows(IllegalArgumentException::class.java) {
            S01LegacyNoteAuditManifest.decode(original.replace("\"module\":\"b05.note\"",
                "\"module\":\"b05.note\",\"module\":\"b05.note\""))
        }
    }
}

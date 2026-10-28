package dev.omniflow.omniflow.content

/**
 * F0 new-data boundary. The previous Room business rows are not migrated,
 * displayed, searched, edited, restored or copied into the fresh workspace.
 *
 * Historical implementation files remain for binary/source compatibility and
 * audit; these MethodChannel entrypoints cannot re-enable old data. None of
 * these checks may instantiate a database, Provider, Flutter or preferences.
 */
internal object LegacyDataBoundary {
    private val retiredB05Calls = setOf(
        "get", "list", "search", "create", "update",
        "setFlags", "setNoteArchived", "delete", "linkSource",
        "relate", "receipt"
    )
    private val retiredMigrationCalls = setOf(
        "groupPrepareFromNote", "groupPrepareNoteCandidate",
        "groupWriteNoteCandidate", "groupReadNoteCandidate",
        "groupInspectNoteCandidate", "groupExportNoteBackup",
        "groupRestoreNoteBackup", "groupReadRestoredNoteCandidate",
        "inspectStableExportRecovery", "captureExternalNoteSnapshot",
        "inspectExternalNoteSnapshots", "publishNote", "publishCopy",
        "inspectNote", "stageNoteMigration", "inspectNoteMigration",
        "scanNoteMigrationCandidates", "inspectNoteOrphan",
        "preserveNoteOrphan", "recoverStagedNoteMigration",
        "previewPortableNote", "attestNoteCandidate",
        "commitNoteCandidate", "inspectCandidateCommit",
        "listPortableNoteCatalog"
    )

    fun retiredContentMethod(name: String): Boolean = name in retiredB05Calls
    fun retiredDocumentMethod(name: String): Boolean = name in retiredMigrationCalls

    /** Explicit allowlist; no legacy export fallback on any Fresh Notes call. */
    fun freshDocumentMethod(name: String): Boolean = name in setOf(
        "createPrimaryNote", "readPrimaryNote",
        "listPrimaryNotes", "searchPrimaryNotes", "updatePrimaryNote"
    )
}

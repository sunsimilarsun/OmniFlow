package dev.omniflow.omniflow

/**
 * Pure S06 B1 composition of the EXISTING bookmark/B08/ABP DTOs.
 *
 * Inputs must come from one source-consistent snapshot supplied by the future
 * B10/S00 integration. Individual UI list() calls are NOT such a snapshot.
 * This object never instantiates Room, SAF, WebView or any second store.
 */
internal object BrowserOpenDataBatchPreflight {
    data class LegacyInput(
        val bookmarks: List<BrowserBookmarkStore.Entry>,
        val scripts: List<BrowserUserScriptRules.Entry>,
        val filterConfig: BrowserOpenDataFilters.Config,
        val localFilterTextById: Map<String, String>,
        val sourceRevision: String,
        val sourceSha256: String,
        /** Only S00/B10 can establish this with old writers safely frozen. */
        val consistentCaptureConfirmed: Boolean = false
    )

    data class Result(
        /** B1 only: candidates in memory; no files have been written. */
        val candidateFiles: Map<String, String>,
        val plan: BrowserOpenDataStorageContract.Plan?,
        val blockers: List<String>
    ) {
        val readyForS00Planning: Boolean get() =
            blockers.isEmpty() && plan?.canStageViaS00 == true
    }

    fun prepare(source: LegacyInput): Result {
        val blockers = mutableListOf<String>()
        val files = linkedMapOf<String, String>()
        val entities = mutableListOf<BrowserOpenDataStorageContract.Entity>()
        val contract = BrowserOpenDataStorageContract

        fun include(
            nativeId: String,
            kind: String,
            sourceHash: String,
            candidates: Map<String, String>
        ) {
            if (candidates.keys.any { it in files }) {
                blockers.add("DUPLICATE_PORTABLE_FILE"); return
            }
            files.putAll(candidates)
            entities.add(BrowserOpenDataStorageContract.Entity(
                nativeId = nativeId, kind = kind, sourceHash = sourceHash,
                files = candidates.map { (path, body) ->
                    BrowserOpenDataStorageContract.DomainFile(path, body)
                }
            ))
        }

        try {
            val translated = source.bookmarks.mapIndexed { position, old ->
                BrowserOpenDataBookmarks.fromLegacy(old.url, old.title, position)
            }
            val html = BrowserOpenDataBookmarks.encode(translated)
            val decoded = BrowserOpenDataBookmarks.preview(html)
            if (decoded.ready != translated && translated.isNotEmpty())
                blockers.add("BOOKMARKS_NOT_ROUNDTRIPPABLE")
            else {
                // This hash describes the exact captured business projection.
                // source.sourceSha256 separately proves the whole raw legacy snapshot.
                include("bookmarks", "bookmark_collection",
                    BrowserOpenDataBookmarks.sha256(
                        source.bookmarks.joinToString("\u0000") {
                            it.url + "\u0000" + it.title
                        }),
                    mapOf(BrowserOpenDataBookmarks.LOGICAL_PATH to html))
            }
        } catch (_: Exception) {
            blockers.add("BOOKMARKS_UNSAFE_OR_CORRUPT")
        }

        val scriptRecords = mutableListOf<BrowserOpenDataScriptIndex.Record>()
        if (source.scripts.size > BrowserUserScriptRules.MAX_SCRIPTS ||
            source.scripts.map { it.id }.distinct().size != source.scripts.size)
            blockers.add("SCRIPT_LIST_INVALID")
        else for (script in source.scripts) {
            val prepared = BrowserOpenDataScriptIndex.prepare(script)
            val record = prepared.record
            if (prepared.error != null || record == null) {
                blockers.add("SCRIPT_NOT_PORTABLE:" + script.id.take(32))
            } else {
                scriptRecords.add(record)
                include(script.id, "userscript",
                    BrowserOpenDataBookmarks.sha256(
                        script.id + "\u0000" + script.name + "\u0000" +
                        script.version + "\u0000" +
                        script.matches.joinToString("\u0000") + "\u0000" +
                        script.excludes.joinToString("\u0000") + "\u0000" +
                        script.runAt + "\u0000" + script.enabled + "\u0000" +
                        script.source
                    ),
                    prepared.files)
            }
        }
        try {
            if (scriptRecords.size == source.scripts.size) {
                val manifest = BrowserOpenDataScriptIndex.encode(scriptRecords)
                val scriptPaths = files.filterKeys {
                    it.startsWith(BrowserOpenDataScripts.FOLDER + "/")
                }
                val inspected = BrowserOpenDataScriptIndex.inspect(manifest, scriptPaths)
                if (!inspected.canOfferReview) blockers.add("SCRIPT_MANIFEST_NOT_ROUNDTRIPPABLE")
                else include("scripts-index", "script_index",
                    BrowserOpenDataBookmarks.sha256(manifest),
                    mapOf(BrowserOpenDataScriptIndex.PATH to manifest))
            }
        } catch (_: Exception) {
            blockers.add("SCRIPT_INDEX_UNSAFE_OR_CORRUPT")
        }

        val locals = source.filterConfig.subscriptions.filter { it.url == null }
        if (locals.map { it.id }.toSet() != source.localFilterTextById.keys)
            blockers.add("LOCAL_FILTER_SOURCE_SET_MISMATCH")
        for (local in locals) {
            val text = source.localFilterTextById[local.id]
            val path = BrowserOpenDataFilters.localFilePath(local.id)
            if (text == null || path == null ||
                BrowserOpenDataFilters.inspectUserRules(text).error != null ||
                BrowserOpenDataBookmarks.sha256(text) != local.localRuleSha256) {
                blockers.add("LOCAL_FILTER_SOURCE_CHANGED:" + local.id.take(32))
                continue
            }
            include(local.id, "local_filter", BrowserOpenDataBookmarks.sha256(text),
                mapOf(path to text))
        }

        try {
            val encoded = BrowserOpenDataFilters.encode(source.filterConfig)
            val preparedLocals = files.filterKeys {
                it.startsWith(BrowserOpenDataFilters.LOCAL_DIRECTORY + "/")
            }
            val verified = BrowserOpenDataFilters.previewBundle(encoded, preparedLocals)
            if (!verified.canApply || verified.config != source.filterConfig)
                blockers.add("FILTER_CONFIG_NOT_ROUNDTRIPPABLE")
            else include("filters-config", "filter_config",
                BrowserOpenDataBookmarks.sha256(encoded),
                mapOf(BrowserOpenDataFilters.CONFIG to encoded))
        } catch (_: Exception) {
            blockers.add("FILTER_CONFIG_UNSAFE_OR_INCOMPLETE")
        }

        val snapshot = BrowserOpenDataStorageContract.SourceSnapshot(
            sourceRevision = source.sourceRevision,
            sourceSha256 = source.sourceSha256,
            complete = blockers.isEmpty(),
            consistentCaptureConfirmed = source.consistentCaptureConfirmed,
            capturedCount = entities.size
        )
        val plan = contract.validatePlan(snapshot, entities)
        return Result(
            candidateFiles = if (blockers.isEmpty() && plan.canStageViaS00)
                files.toMap() else emptyMap(),
            plan = plan,
            blockers = blockers + plan.errorCodes.map { it.name }
        )
    }
}

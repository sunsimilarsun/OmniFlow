package dev.omniflow.omniflow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * B1 follow-up regression SOURCE. No JVM/Android execution is claimed.
 * Registration into generated Host tests is B10's protected bootstrap work.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class BrowserOpenDataB1ContractTest {
    private val bookmarks = BrowserOpenDataBookmarks
    private val filters = BrowserOpenDataFilters
    private val scripts = BrowserOpenDataScripts
    private val index = BrowserOpenDataScriptIndex

    private val localA = "10203040-1020-4020-8020-102030405060"
    private val localB = "10303040-1020-4020-8020-102030405060"

    private fun exampleConfig(a: String, b: String) = BrowserOpenDataFilters.Config(
        subscriptions = listOf(
            BrowserOpenDataFilters.Subscription(localA, "本地规则一", null, true,
                bookmarks.sha256(a)),
            BrowserOpenDataFilters.Subscription(localB, "本地规则二", null, false,
                bookmarks.sha256(b)),
            BrowserOpenDataFilters.Subscription(
                "20303040-1020-4020-8020-102030405060", "远程规则",
                "https://filters.example.org/abp.txt", true)
        ),
        filteringDisabledHosts = setOf("news.example.org"),
        scriptsDisabledHosts = setOf("school.example.org")
    )

    @Test fun multipleLocalTxtSubscriptionsPreserveDistinctIdsNamesEnabledOrderAndBytes() {
        val first = "! 第一份\n||ads.example.org^\n"
        val second = "! 第二份\n||tracking.example.net^\n"
        val config = exampleConfig(first, second)
        val text = filters.encode(config)
        assertTrue(text.contains("\"schema\":2"))
        assertFalse(filters.preview(text).canApply)
        assertTrue(filters.preview(text).errors.contains("LOCAL_FILES_NOT_VERIFIED"))
        val paths = mapOf(
            filters.localFilePath(localA)!! to first,
            filters.localFilePath(localB)!! to second
        )
        val examined = filters.previewBundle(text, paths)
        assertTrue(examined.canApply)
        assertEquals(config, examined.config)
        val restored = examined.config ?: error("not decoded")
        assertEquals(3, restored.subscriptions.size)
        assertTrue(examined.localPaths.containsAll(paths.keys))
        assertEquals(first, paths[filters.localFilePath(localA)])
        assertEquals(second, paths[filters.localFilePath(localB)])
        assertEquals(text, filters.encode(restored))
    }

    @Test fun localContentMutationAndPartialOrExtraFilesAlwaysBlock() {
        val first = "||ads.example.org^\n"
        val second = "||tracking.example.net^\n"
        val config = exampleConfig(first, second)
        val text = filters.encode(config)
        val a = filters.localFilePath(localA)!!
        val b = filters.localFilePath(localB)!!
        assertTrue(filters.previewBundle(text, mapOf(a to first)).errors
            .contains("LOCAL_FILE_SET_MISMATCH"))
        assertTrue(filters.previewBundle(text, mapOf(a to first + "!edited", b to second))
            .errors.contains("LOCAL_RULE_HASH_OR_CONTENT_CONFLICT"))
        assertTrue(filters.previewBundle(text, mapOf(
            a to first, b to second, "Browser/filters/unknown.txt" to "anything"))
            .errors.contains("LOCAL_FILE_SET_MISMATCH"))
    }

    @Test fun v1RemoteOnlyDecodesButLocalRecordsFailClosedUntilContentRecovered() {
        val remote = """{"schema":1,"subscriptions":[{"id":"10203040-1020-4020-8020-102030405060",
            "title":"远程","url":"https://rules.example.org/list.txt","enabled":true}],
            "filteringDisabledHosts":[],"scriptsDisabledHosts":[]}"""
        val legacy = filters.preview(remote)
        assertTrue(legacy.canApply)
        assertEquals(1, legacy.decodedVersion)
        assertEquals(2, filters.preview(filters.encode(legacy.config!!)).decodedVersion)
        val local = remote.replace("https://rules.example.org/list.txt", "")
            .replace("\"url\":\"\"", "\"url\":null")
        val incomplete = filters.preview(local)
        assertFalse(incomplete.canApply)
        assertTrue(incomplete.errors.contains("V1_LOCAL_RULE_NOT_RESTORABLE"))
        assertTrue(runCatching { filters.encode(incomplete.config!!) }.isFailure)
    }

    @Test fun singleLocalV1CanUpgradeOnlyWithVerifiedOriginalTxt() {
        val old = """{"schema":1,"subscriptions":[{"id":"10203040-1020-4020-8020-102030405060",
            "title":"Local","url":null,"enabled":true}],
            "filteringDisabledHosts":[],"scriptsDisabledHosts":[]}"""
        val text = "||ads.example.org^\n"
        val absent = filters.preview(old)
        assertFalse(absent.canApply)
        val recovered = filters.previewBundle(old,
            mapOf(BrowserOpenDataFilters.USER_RULES to text))
        assertTrue(recovered.canApply)
        assertEquals(1, recovered.decodedVersion)
        assertEquals(filters.localFilePath(localA),
            recovered.remappedLegacyLocalFiles[BrowserOpenDataFilters.USER_RULES])
        val upgraded = recovered.config ?: error("missing recovered config")
        assertEquals(bookmarks.sha256(text),
            upgraded.subscriptions.single().localRuleSha256)
        val v2 = filters.encode(upgraded)
        assertTrue(filters.previewBundle(v2,
            mapOf(filters.localFilePath(localA)!! to text)).canApply)
    }

    @Test fun twoLocalRecordsInOldV1CannotShareOneAmbiguousTxt() {
        val old = """{"schema":1,"subscriptions":[
            {"id":"10203040-1020-4020-8020-102030405060",
             "title":"One","url":null,"enabled":true},
            {"id":"10303040-1020-4020-8020-103030405060",
             "title":"Two","url":null,"enabled":true}],
            "filteringDisabledHosts":[],"scriptsDisabledHosts":[]}"""
        val bad = filters.previewBundle(old,
            mapOf(BrowserOpenDataFilters.USER_RULES to "||ads.example.org^\n"))
        assertFalse(bad.canApply)
        assertTrue(bad.errors.contains("V1_MULTI_LOCAL_AMBIGUOUS"))
    }

    @Test fun invalidV2LocalRuleWithoutHashCannotBeSerializedOrApplied() {
        val config = BrowserOpenDataFilters.Config(
            listOf(BrowserOpenDataFilters.Subscription(localA, "Local", null, true)),
            emptySet(), emptySet()
        )
        assertTrue(runCatching { filters.encode(config) }.isFailure)
        val invalid = """{"schema":2,"subscriptions":[{"id":"$localA","title":"Local",
            "url":null,"enabled":true,"localRuleSha256":null}],
            "filteringDisabledHosts":[],"scriptsDisabledHosts":[]}"""
        assertFalse(filters.previewBundle(invalid, emptyMap()).canApply)
    }

    @Test fun duplicateJsonKeysAndTrailingObjectCannotOverrideFilterSettings() {
        val normal = filters.encode(BrowserOpenDataFilters.Config(
            listOf(BrowserOpenDataFilters.Subscription(localA, "Remote",
                "https://rules.example.org/list.txt", true)), emptySet(), emptySet()
        ))
        val repeatEnabled = normal.replace("\"enabled\":true",
            "\"enabled\":true,\"enabled\":false")
        val repeatRoot = normal.replace("\"schema\":2",
            "\"schema\":2,\"schema\":1")
        assertFalse(filters.preview(repeatEnabled).canApply)
        assertFalse(filters.preview(repeatRoot).canApply)
        assertFalse(filters.preview(normal + """{"schema":1}""").canApply)
        assertFalse(filters.preview(normal.replace("\"enabled\":true",
            "\"enabled\":\"true\"")).canApply)
    }

    @Test fun duplicateSubscriptionIdentityAndSignedSubscriptionAreRejected() {
        val ok = BrowserOpenDataFilters.Subscription(
            localA, "Rule", "https://rules.example.org/list.txt", true)
        val dup = BrowserOpenDataFilters.Config(listOf(ok, ok.copy(title = "copy")),
            emptySet(), emptySet())
        assertTrue(runCatching { filters.encode(dup) }.isFailure)
        for (bad in listOf(
            "http://rules.example.org/list.txt",
            "https://user:password@rules.example.org/list.txt",
            "https://rules.example.org/list.txt?access_token=abc",
            "https://rules.example.org/list.txt#fragment",
            "https://rules.example.org:444/list.txt"
        )) {
            val config = BrowserOpenDataFilters.Config(listOf(ok.copy(url = bad)),
                emptySet(), emptySet())
            assertTrue(runCatching { filters.encode(config) }.isFailure)
        }
    }

    @Test fun benignLegacyHttpsSubscriptionQueryAndControlTitleRemainLossless() {
        val subscription = BrowserOpenDataFilters.Subscription(
            localA, "ABP\n个人配置", "https://rules.example.org/list?format=abp&lang=zh", true)
        val original = BrowserOpenDataFilters.Config(
            listOf(subscription), emptySet(), emptySet())
        val encoded = filters.encode(original)
        val checked = filters.preview(encoded)
        assertTrue(checked.canApply)
        assertEquals(original, checked.config)
        val unsafe = original.copy(subscriptions = listOf(subscription.copy(
            url = "https://rules.example.org/list?%61ccess_token=secret")))
        assertTrue(runCatching { filters.encode(unsafe) }.isFailure)
    }

    @Test fun untitledLegacyBookmarkRetainsEmptyTitleExactly() {
        val input = listOf(bookmarks.fromLegacy("https://example.org/", "", 0))
        val html = bookmarks.encode(input)
        val decoded = bookmarks.preview(html)
        assertTrue(decoded.canApply)
        assertEquals("", decoded.ready.single().title)
        assertEquals(input, decoded.ready)
    }

    @Test fun localRuleContentIsNeverInterpretedAsCredentialOrUnboundedCache() {
        assertEquals("RULES_MAY_CONTAIN_CREDENTIALS",
            filters.inspectUserRules("! token\n||ads.test^?access_token=abc")
                .error)
        assertEquals("USER_RULES_TOO_LARGE",
            filters.inspectUserRules("!".repeat(BrowserAbpRules.MAX_BYTES + 1)).error)
        assertEquals("LOCAL_RULES_NO_SUPPORTED_LINES",
            filters.inspectUserRules("! just a comment\n").error)
        assertNull(filters.inspectUserRules("||ads.example.org^\n").error)
    }

    private fun storedScript(
        id: String = "legacy/script-id & 1",
        source: String = "document.body.dataset.omniflow = 'ok';",
        name: String = "脚本",
        enabled: Boolean = true
    ) = BrowserUserScriptRules.Entry(
        id = id, name = name, version = "2.0",
        matches = listOf("https://example.org/*"),
        excludes = listOf("https://example.org/private/*"),
        runAt = "document-idle", source = source, enabled = enabled
    )

    @Test fun opaqueB08IdAndOriginalPlainJsSurviveManifestRoundtripDisabled() {
        val raw = "document.body.dataset.x = '好';\r\nconsole.log('ok');\r\n"
        val legacy = storedScript(source = raw)
        val prepared = index.prepare(legacy)
        assertNull(prepared.error)
        val record = prepared.record ?: error("no record")
        assertEquals(legacy.id, record.nativeId)
        assertTrue(record.wasEnabledInLegacy)
        assertNotNull(record.rawSourcePath)
        assertEquals(raw, prepared.files[record.rawSourcePath])
        assertEquals(2, prepared.files.size)
        val manifest = index.encode(listOf(record))
        val inspected = index.inspect(manifest, prepared.files)
        assertTrue(inspected.canOfferReview)
        assertFalse(inspected.canRestoreAutomatically)
        val recovered = inspected.disabledCandidates.single()
        assertEquals(legacy.id, recovered.id)
        assertEquals(legacy.name, recovered.name)
        assertEquals(legacy.version, recovered.version)
        assertEquals(legacy.matches, recovered.matches)
        assertEquals(legacy.excludes, recovered.excludes)
        assertEquals(legacy.runAt, recovered.runAt)
        assertEquals(raw, recovered.source)
        assertFalse(recovered.enabled)
    }

    @Test fun matchingScriptNamesCannotCollideInStablePortablePaths() {
        val first = index.prepare(storedScript(id = "legacy.1", name = "Same"))
        val second = index.prepare(storedScript(id = "legacy.2", name = "Same"))
        assertNull(first.error)
        assertNull(second.error)
        val a = first.record ?: error("no first")
        val b = second.record ?: error("no second")
        assertNotEquals(a.portablePath, b.portablePath)
        val both = index.encode(listOf(a, b))
        val files = first.files + second.files
        val decoded = index.inspect(both, files)
        assertTrue(decoded.canOfferReview)
        assertEquals(listOf("legacy.1", "legacy.2"),
            decoded.disabledCandidates.map { it.id })
    }

    @Test fun damagedPortableAndOriginalScriptsNeverBecomeTrusted() {
        val original = index.prepare(storedScript())
        val record = original.record ?: error("missing prepared record")
        val manifest = index.encode(listOf(record))
        val portablePath = record.portablePath
        val rawPath = record.rawSourcePath ?: error("missing raw sidecar")
        assertFalse(index.inspect(manifest,
            original.files + (portablePath to "document.body.dataset.stolen = 'yes';"))
            .canOfferReview)
        assertFalse(index.inspect(manifest, original.files - rawPath).canOfferReview)
        assertFalse(index.inspect(manifest, original.files +
            ("Browser/userscripts/unreferenced.js" to "bad")).canOfferReview)
        assertFalse(index.inspect(manifest.replace(
            "\"wasEnabledInLegacy\":true",
            "\"wasEnabledInLegacy\":true,\"wasEnabledInLegacy\":false"
        ), original.files).canOfferReview)
    }

    @Test fun scriptManifestMetadataTamperingAndUnsafeIdAreRejected() {
        val source = index.prepare(storedScript())
        val manifest = index.encode(listOf(source.record!!))
        val changedRunAt = JSONObject(manifest).apply {
            getJSONArray("scripts").getJSONObject(0).put("runAt", "document-start")
        }.toString()
        assertNotEquals(manifest, changedRunAt)
        assertFalse(index.inspect(changedRunAt, source.files).canOfferReview)
        val changedIdentity = JSONObject(manifest).apply {
            getJSONArray("scripts").getJSONObject(0).put("nativeId", "../outside")
        }.toString()
        assertNotEquals(manifest, changedIdentity)
        assertFalse(index.inspect(changedIdentity, source.files).canOfferReview)
        assertNull(scripts.portablePath(""))
        assertNotNull(scripts.portablePath("legacy/id is opaque"))
    }

    @Test fun unrecognizedGrantAndSuspectedTokenBlockLosslessScriptExport() {
        val risky = """// ==UserScript==
            // @name Risk
            // @match https://example.org/*
            // @grant GM_xmlhttpRequest
            // ==/UserScript==
            console.log("hi");
        """.trimIndent()
        assertNotNull(index.prepare(storedScript(source = risky)).error)
        assertNotNull(index.prepare(storedScript(
            source = "const api_key='aLongSecretValue1234';")).error)
    }

    @Test fun scriptFilenameAndHashTamperingAreNotRestored() {
        val first = index.prepare(storedScript())
        val record = first.record!!
        assertTrue(runCatching { index.encode(listOf(
            record.copy(portablePath = "../steal.user.js")
        )) }.isFailure)
        val manifest = index.encode(listOf(record))
        assertFalse(index.inspect(manifest, first.files +
            (record.portablePath to "console.log('modified');")).canOfferReview)
        assertTrue(scripts.revisionMatches(record.rawSourceSha256,
            first.files[record.rawSourcePath]!!))
        assertFalse(scripts.revisionMatches(record.rawSourceSha256,
            first.files[record.rawSourcePath]!! + "external edit"))
    }

    @Test fun existingScriptNameCollisionRecognizesEffectiveStoredName() {
        val old = storedScript(id = "some-id", source = "console.log('old')",
            name = "Effective Name")
        val next = """// ==UserScript==
            // @name Effective Name
            // @match https://example.org/*
            // @run-at document-end
            // @grant none
            // ==/UserScript==
            console.log('new')
        """.trimIndent()
        val candidate = scripts.preview(next, existing = listOf(old))
        assertEquals(BrowserOpenDataScripts.ReviewState.EXISTING_CONFLICT, candidate.state)
        assertFalse(candidate.canAutoEnable)
    }

    @Test fun sourceSnapshotCannotBeStagedOnIncompleteOrNonAtomicCapture() {
        val contract = BrowserOpenDataStorageContract
        val body = "<DL><p></DL>"
        val entity = BrowserOpenDataStorageContract.Entity(
            nativeId = "bookmarks", kind = "bookmarks_collection",
            sourceHash = bookmarks.sha256(body),
            files = listOf(BrowserOpenDataStorageContract.DomainFile(
                "Browser/bookmarks.html", body))
        )
        val rev = bookmarks.sha256("legacy preference snapshot")
        val snapshot = BrowserOpenDataStorageContract.SourceSnapshot(
            sourceRevision = "sha256:$rev", sourceSha256 = rev,
            complete = true, consistentCaptureConfirmed = false, capturedCount = 1
        )
        assertFalse(contract.validatePlan(snapshot, listOf(entity)).canStageViaS00)
        assertEquals(BrowserOpenDataStorageContract.ErrorCode.SNAPSHOT_NOT_ATOMIC,
            contract.validatePlan(snapshot, listOf(entity)).errorCodes.single())
        assertFalse(contract.validatePlan(
            snapshot.copy(consistentCaptureConfirmed = true, capturedCount = 2),
            listOf(entity)).canStageViaS00)
        val planned = contract.validatePlan(
            snapshot.copy(consistentCaptureConfirmed = true), listOf(entity))
        assertTrue(planned.canStageViaS00)
        val request = contract.requests(planned).single()
        assertFalse(request.allowOverwrite)
        assertEquals(bookmarks.sha256(body), request.expectedDestinationSha256)
        assertEquals(body.toByteArray(Charsets.UTF_8).size,
            request.expectedDestinationByteLength)
    }

    @Test fun storageReceiptNeedsExactPathSourceHashAndIndependentReadback() {
        val contract = BrowserOpenDataStorageContract
        val source = "snapshot"
        val digest = bookmarks.sha256(source)
        val snap = BrowserOpenDataStorageContract.SourceSnapshot(
            "sha256:$digest", digest, true, true, 1)
        val entity = BrowserOpenDataStorageContract.Entity(
            "browser-bookmarks", "bookmarks_collection", digest,
            listOf(BrowserOpenDataStorageContract.DomainFile(
                "Browser/bookmarks.html", source)))
        val plan = contract.validatePlan(snap, listOf(entity))
        val request = contract.requests(plan).single()
        val evidence = BrowserOpenDataStorageContract.StorageReceipt(
            module = "browser",
            nativeId = entity.nativeId,
            sourceRevision = snap.sourceRevision,
            sourceHash = entity.sourceHash,
            destinationLogicalPath = request.destinationLogicalPath,
            destinationHash = request.expectedDestinationSha256,
            fileFormatVersion = request.fileFormatVersion,
            authorityState = BrowserOpenDataStorageContract.Authority.VERIFIED,
            checkedAt = 100L, lastErrorCode = null,
            readBackVerified = true, writerFrozen = false,
            independentlyReopened = true
        )
        val audited = contract.audit(plan, listOf(evidence))
        assertTrue(audited.errors.isEmpty())
        assertEquals(BrowserOpenDataStorageContract.Authority.LEGACY_AUTHORITY,
            audited.authority)
        assertFalse(audited.filePrimaryConfirmed)
        assertTrue(contract.audit(plan, listOf(
            evidence.copy(destinationHash = bookmarks.sha256("edited"))))
            .errors.contains(BrowserOpenDataStorageContract.ErrorCode.DESTINATION_HASH_CONFLICT))
        assertTrue(contract.audit(plan, listOf(
            evidence.copy(readBackVerified = false)))
            .errors.contains(BrowserOpenDataStorageContract.ErrorCode.UNVERIFIED_OR_MISSING_FILE))
        assertTrue(contract.audit(plan, emptyList()).errors
            .contains(BrowserOpenDataStorageContract.ErrorCode.FILE_SET_INCOMPLETE))
        assertTrue(contract.audit(plan, listOf(evidence), requireFilePrimary = true).errors
            .contains(BrowserOpenDataStorageContract.ErrorCode.ACTIVATION_NOT_VERIFIED))
    }

    @Test fun unifiedBatchPreflightPreservesSourcesWithoutTouchingStores() {
        val rawLocal = "||ads.example.org^\n"
        val config = BrowserOpenDataFilters.Config(
            listOf(BrowserOpenDataFilters.Subscription(localA, "local one", null,
                enabled = true, localRuleSha256 = bookmarks.sha256(rawLocal))),
            emptySet(), setOf("blocked.example.org")
        )
        val rawSourceHash = bookmarks.sha256("external consistent raw SharedPreferences")
        val input = BrowserOpenDataBatchPreflight.LegacyInput(
            bookmarks = listOf(BrowserBookmarkStore.Entry(
                "https://example.org/math", "数学收藏")),
            scripts = listOf(storedScript()),
            filterConfig = config,
            localFilterTextById = mapOf(localA to rawLocal),
            sourceRevision = "sha256:$rawSourceHash",
            sourceSha256 = rawSourceHash,
            consistentCaptureConfirmed = true
        )
        val plan = BrowserOpenDataBatchPreflight.prepare(input)
        assertTrue(plan.readyForS00Planning)
        assertTrue(plan.blockers.isEmpty())
        assertEquals(6, plan.candidateFiles.size)
        assertNotNull(plan.candidateFiles[BrowserOpenDataBookmarks.LOGICAL_PATH])
        assertNotNull(plan.candidateFiles[BrowserOpenDataScriptIndex.PATH])
        assertNotNull(plan.candidateFiles[BrowserOpenDataFilters.CONFIG])
        assertEquals(rawLocal, plan.candidateFiles[filters.localFilePath(localA)])
        val ready = plan.plan ?: error("no migration plan")
        assertEquals(6, BrowserOpenDataStorageContract.requests(ready).size)
        assertEquals(BrowserOpenDataStorageContract.Authority.LEGACY_AUTHORITY,
            ready.authority)
    }

    @Test fun missingRulesAndUnconfirmedSnapshotRefuseAnyStageableBatch() {
        val rawLocal = "||ads.example.org^\n"
        val input = BrowserOpenDataBatchPreflight.LegacyInput(
            bookmarks = emptyList(),
            scripts = listOf(storedScript()),
            filterConfig = BrowserOpenDataFilters.Config(
                listOf(BrowserOpenDataFilters.Subscription(localA, "Local", null,
                    true, bookmarks.sha256(rawLocal))), emptySet(), emptySet()),
            localFilterTextById = emptyMap(),
            sourceRevision = "snapshot-1",
            sourceSha256 = bookmarks.sha256("raw"),
            consistentCaptureConfirmed = false
        )
        val result = BrowserOpenDataBatchPreflight.prepare(input)
        assertFalse(result.readyForS00Planning)
        assertTrue(result.candidateFiles.isEmpty())
        assertTrue(result.blockers.any { it.startsWith("LOCAL_FILTER_SOURCE_SET_MISMATCH") })
        assertTrue(result.blockers.contains("SNAPSHOT_NOT_ATOMIC"))
        assertTrue(result.plan != null && !result.plan.canStageViaS00)
    }

    @Test fun unsafeBookmarkAndScriptSourceFailWholeBatchRatherThanPartialExport() {
        val hash = bookmarks.sha256("snapshot")
        val input = BrowserOpenDataBatchPreflight.LegacyInput(
            bookmarks = listOf(BrowserBookmarkStore.Entry("javascript:alert(1)", "X")),
            scripts = listOf(storedScript(
                source = "const api_key='abcdefghijklmnopqrst';")),
            filterConfig = BrowserOpenDataFilters.Config(
                emptyList(), emptySet(), emptySet()),
            localFilterTextById = emptyMap(),
            sourceRevision = "sha256:$hash",
            sourceSha256 = hash,
            consistentCaptureConfirmed = true
        )
        val candidate = BrowserOpenDataBatchPreflight.prepare(input)
        assertTrue(candidate.blockers.contains("BOOKMARKS_UNSAFE_OR_CORRUPT"))
        assertTrue(candidate.blockers.any { it.startsWith("SCRIPT_NOT_PORTABLE:") })
        assertFalse(candidate.readyForS00Planning)
        assertTrue(candidate.candidateFiles.isEmpty())
    }

    @Test fun vacuousEmptyPlanCannotClaimFilePrimaryOrSuccessfulMigration() {
        val hash = bookmarks.sha256("no captured legacy data")
        val state = BrowserOpenDataStorageContract.SourceSnapshot(
            "sha256:$hash", hash, true, true, 0)
        val plan = BrowserOpenDataStorageContract.validatePlan(state, emptyList())
        assertFalse(plan.canStageViaS00)
        assertTrue(plan.errorCodes.contains(
            BrowserOpenDataStorageContract.ErrorCode.SOURCE_INCOMPLETE))
        val audit = BrowserOpenDataStorageContract.audit(plan, emptyList())
        assertFalse(audit.filePrimaryConfirmed)
        assertEquals(BrowserOpenDataStorageContract.Authority.LEGACY_AUTHORITY,
            audit.authority)
    }

    @Test fun permissionLossAndDestructivePathsFailWithUserDataRetained() {
        val hash = bookmarks.sha256("snapshot")
        val revoked = BrowserOpenDataChanges.FileEvidence(
            "Browser/userscripts/index.json", hash, hash, false, true)
        assertEquals(BrowserOpenDataChanges.State.PERMISSION_LOST,
            BrowserOpenDataChanges.inspect(revoked).state)
        assertEquals(BrowserOpenDataChanges.State.CONFLICT,
            BrowserOpenDataChanges.inspect(revoked.copy(
                grantValid = true, logicalPath = "Browser/userscripts/../../private"))
                .state)
        val proposal = BrowserOpenDataChanges.proposeDelete(
            "legacy.id", revoked, explicitlyConfirmed = true)
        assertNull(proposal.first)
        assertFalse(proposal.second.canWrite)
    }
}

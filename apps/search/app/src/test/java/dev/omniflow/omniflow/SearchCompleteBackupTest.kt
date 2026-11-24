package dev.omniflow.omniflow

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.util.AtomicFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowApplicationPackageManager
import org.robolectric.shadows.ShadowSigningInfo

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], shadows = [BackupCreatorPackageManager::class, BackupAtomicFileRenameShadow::class])
class SearchCompleteBackupTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val replace = SearchImportPolicy.Mode.REPLACE_CONFLICTS
    private val keep = SearchImportPolicy.Mode.KEEP_CURRENT
    private fun <T> worker(block: () -> T): T {
        val task = FutureTask { block() }; Thread(task, "complete-backup-test").start()
        return try { task.get(30, TimeUnit.SECONDS) } catch (error: ExecutionException) { throw error.cause!! }
    }
    private fun rejected(block: () -> Unit) { assertTrue("Expected a rejected import", runCatching(block).isFailure) }
    private fun source() = NativeRouteStore.defaults().first { it.enabled && SearchSourcePolicy.acceptsQuery(it.actionType, it.entryType) }
    private fun image(color: Int = Color.BLUE): Pair<String, ByteArray> {
        val bitmap = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val bytes = try {
            bitmap.eraseColor(color)
            ByteArrayOutputStream().use { output -> check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)); output.toByteArray() }
        } finally { bitmap.recycle() }
        return StaticShortcutPolicy.digest(bytes) to bytes
    }
    private fun iconBundle(values: Map<String, String>, assets: Map<String, ByteArray> = emptyMap()) =
        SearchBackupStore.Bundle(mapOf("iconOverrides" to SearchIconOverrides.encode(values)), assets)
    private fun apply(bundle: SearchBackupStore.Bundle, section: String, mode: SearchImportPolicy.Mode = replace) =
        SearchBackupStore.apply(app, SearchBackupStore.preview(app, bundle, section, mode))

    @Before fun prepare() = worker {
        OmniUiPreferences.write(app, SearchUiPreferences())
        NativeRouteStore.save(app, NativeRouteStore.defaults())
        BackupCreatorPackageManager.signature = "backup-fixture-signer"
        BackupCreatorPackageManager.exported = true
    }

    @Test fun fullExportRoundTripRestoresEveryPersonalizationAuthorityAndDeduplicatesAssets() = worker {
        val (hash, bytes) = image()
        val asset = "asset:$hash"
        val text = SearchIconTextSpec("搜👩‍💻", background = Color.RED, shape = "circle", scale = 70).encode()
        SearchIconAssets.restore(app, mapOf(hash to bytes))
        val preferences = SearchUiPreferences(OmniThemeMode.DARK, source().id,
            SearchScopes(true, true, true, true, true, true), mapOf(source().id to asset), false)
        val display = SearchDisplayOptions(false, "highcontrast", 1.15f, true)
        val buttons = mapOf("button:clear" to asset, "category:app" to text)
        val actions = SearchQuickActionStore.defaults.reversed().mapIndexed { index, row -> row.copy(enabled = index == 0) }
        val overrides = mapOf("app:backup.example" to asset, "picked:${UUID.randomUUID()}" to text,
            actions[0].iconKey to asset, actions[1].iconKey to text)
        OmniUiPreferences.write(app, preferences)
        SearchDisplayOptions.update(app) { display }
        SearchButtonIconStore.replace(app, SearchButtonIconStore.read(app), buttons)
        SearchIconOverrides.replace(app, SearchIconOverrides.read(app), overrides)
        SearchQuickActionStore.replace(app, SearchQuickActionStore.read(app), actions)
        val exported = SearchBackupStore.export(app, SearchBackupStore.titles.keys)
        assertEquals(3, JSONObject(exported).getInt("version"))
        val bundle = SearchBackupStore.decode(exported)
        assertEquals(SearchBackupStore.titles.keys, bundle.sections.keys)
        assertEquals(setOf(hash), bundle.assets.keys)
        assertArrayEquals(bytes, bundle.assets.getValue(hash))
        assertEquals(bundle.sections, SearchBackupStore.decode(SearchBackupStore.encode(bundle)).sections)
        OmniUiPreferences.write(app, SearchUiPreferences())
        SearchDisplayOptions.update(app) { SearchDisplayOptions() }
        SearchButtonIconStore.replace(app, buttons, emptyMap())
        SearchIconOverrides.replace(app, overrides, emptyMap())
        SearchQuickActionStore.replace(app, actions, emptyList())
        for (section in listOf("appearance", "display", "buttonIcons", "iconOverrides", "quickActions")) apply(bundle, section)
        assertEquals(preferences, OmniUiPreferences.read(app))
        assertEquals(display, SearchDisplayOptions.read(app))
        assertEquals(buttons, SearchButtonIconStore.read(app))
        assertEquals(overrides, SearchIconOverrides.read(app))
        assertEquals(actions, SearchQuickActionStore.read(app))
        assertEquals(text, SearchIconOverrides.read(app)[actions[1].iconKey])
        assertArrayEquals(bytes, SearchIconAssets.export(app, listOf(asset)).getValue(hash))
        assertEquals(PackageManager.PERMISSION_DENIED, app.checkSelfPermission(android.Manifest.permission.READ_CONTACTS))
        assertTrue(NativeSystemShortcutStore.receipts(app).isEmpty())
    }

    @Test fun legacyRulesAndSchemaOneRemainReadableWithoutInventingNewSections() = worker {
        val rules = NativeRouteStore.encode(NativeRouteStore.defaults())
        assertEquals(mapOf("rules" to rules), SearchBackupStore.decode(rules).sections)
        val current = JSONObject(SearchBackupStore.encode(SearchBackupStore.Bundle(mapOf("rules" to rules))))
        current.put("version", 1).remove("assets")
        val restored = SearchBackupStore.decode(current.toString())
        assertEquals(setOf("rules"), restored.sections.keys)
        assertTrue(restored.assets.isEmpty())
    }

    @Test fun absentOrUnreferencedOrTamperedAssetsRejectBeforeConfigurationWrites() = worker {
        val (hash, bytes) = image()
        val bundle = iconBundle(mapOf("app:backup.example" to "asset:$hash"), mapOf(hash to bytes))
        val raw = SearchBackupStore.encode(bundle)
        val missing = JSONObject(raw).put("assets", JSONObject())
        rejected { SearchBackupStore.decode(missing.toString()) }
        val bad = JSONObject(raw)
        bad.getJSONObject("assets").put(hash, android.util.Base64.encodeToString("not png".toByteArray(), android.util.Base64.NO_WRAP))
        rejected { SearchBackupStore.decode(bad.toString()) }
        val extra = JSONObject(SearchBackupStore.encode(iconBundle(mapOf("app:backup.example" to "search"))))
        extra.put("assets", SearchBackupPersonalization.encodeAssets(mapOf(hash to bytes)))
        rejected { SearchBackupStore.decode(extra.toString()) }
        assertTrue(SearchIconOverrides.read(app).isEmpty())
    }

    @Test fun pathsAndMalformedTextIconsCannotEnterBackup() = worker {
        for (value in listOf("asset:../private", "content://other/icon", "file:///data/local/icon", "text:v1.broken")) {
            rejected { SearchBackupStore.decode(SearchBackupStore.encode(iconBundle(mapOf("app:backup.example" to value)))) }
        }
        val raw = JSONObject(SearchBackupStore.encode(iconBundle(emptyMap())))
        raw.getJSONObject("assets").put("../outside", "AA==")
        rejected { SearchBackupStore.decode(raw.toString()) }
    }

    @Test fun payloadChecksumAndUnknownPrivilegeFieldsReject() = worker {
        val raw = JSONObject(SearchBackupStore.encode(iconBundle(mapOf("app:backup.example" to "search"))))
        raw.getJSONObject("sections").getJSONObject("iconOverrides").put("payload", SearchIconOverrides.encode(emptyMap()))
        rejected { SearchBackupStore.decode(raw.toString()) }
        raw.put("permissions", JSONObject().put("contacts", true))
        rejected { SearchBackupStore.decode(raw.toString()) }
        val ref = """{"version":1,"references":[{"package":"backup.example","id":"one","label":"One","pinned":true}]}"""
        rejected { SearchBackupStore.encode(SearchBackupStore.Bundle(mapOf("systemRefs" to ref))) }
    }

    @Test fun conflictPreviewDoesNotWriteAndMergeModesRetainUnrelatedIcons() = worker {
        val current = mapOf("app:backup.example" to "search", "app:keep.example" to "bookmark")
        SearchIconOverrides.replace(app, emptyMap(), current)
        val incoming = iconBundle(mapOf("app:backup.example" to "globe", "app:add.example" to "chat"))
        val preview = SearchBackupStore.preview(app, incoming, "iconOverrides", keep)
        assertEquals(current, SearchIconOverrides.read(app))
        assertEquals(1, preview.rows.count { it.change == SearchImportPolicy.Change.CONFLICT })
        apply(incoming, "iconOverrides", keep)
        assertEquals("search", SearchIconOverrides.read(app)["app:backup.example"])
        apply(incoming, "iconOverrides", replace)
        assertEquals(mapOf("app:backup.example" to "globe", "app:keep.example" to "bookmark", "app:add.example" to "chat"), SearchIconOverrides.read(app))
    }

    @Test fun stalePreviewCannotOverwriteConcurrentIconEditOrStageItsAsset() = worker {
        val (hash, bytes) = image()
        val bundle = iconBundle(mapOf("app:backup.example" to "asset:$hash"), mapOf(hash to bytes))
        val preview = SearchBackupStore.preview(app, bundle, "iconOverrides", replace)
        SearchIconOverrides.update(app, "app:backup.example", null, "chat")
        rejected { SearchBackupStore.apply(app, preview) }
        assertEquals(mapOf("app:backup.example" to "chat"), SearchIconOverrides.read(app))
        rejected { SearchIconAssets.export(app, listOf("asset:$hash")) }
    }

    @Test fun invalidAssetAtCommitKeepsExistingReferencesAndTheirFiles() = worker {
        val (oldHash, oldBytes) = image(Color.RED)
        SearchIconAssets.restore(app, mapOf(oldHash to oldBytes))
        SearchIconOverrides.replace(app, emptyMap(), mapOf("app:backup.example" to "asset:$oldHash"))
        val (newHash, newBytes) = image(Color.BLUE)
        val preview = SearchBackupStore.preview(app, iconBundle(mapOf("app:backup.example" to "asset:$newHash"), mapOf(newHash to newBytes)), "iconOverrides", replace)
        rejected { SearchBackupStore.apply(app, preview.copy(assets = mapOf(newHash to byteArrayOf(1, 2, 3)))) }
        assertEquals("asset:$oldHash", SearchIconOverrides.read(app)["app:backup.example"])
        assertArrayEquals(oldBytes, SearchIconAssets.export(app, listOf("asset:$oldHash")).getValue(oldHash))
    }

    @Test fun appearanceMissingDefaultOrSourceDependencyIsRejected() = worker {
        for (preferences in listOf(SearchUiPreferences(defaultRuleId = "missing"),
            SearchUiPreferences(sourceIcons = mapOf("missing" to "search")))) {
            val bundle = SearchBackupStore.Bundle(mapOf("appearance" to SearchBackupPersonalization.encodePreferences(preferences)))
            rejected { SearchBackupStore.preview(app, bundle, "appearance", replace) }
        }
        assertEquals(SearchUiPreferences(), OmniUiPreferences.read(app))
    }

    @Test fun changedCurrentDefaultRuleRequiresExplicitTemporaryDefaultBeforeFullRestore() = worker {
        val original = NativeRouteStore.defaults()
        val restored = original.map { if (it.id == "google") it.copy(name = "My Google",
            urlTemplate = "https://www.google.com/search?hl=zh-CN&q={query}") else it }
        val appearance = SearchUiPreferences(defaultRuleId = "google", theme = OmniThemeMode.DARK)
        val bundle = SearchBackupStore.decode(SearchBackupStore.encode(SearchBackupStore.Bundle(mapOf(
            "rules" to NativeRouteStore.encode(restored),
            "appearance" to SearchBackupPersonalization.encodePreferences(appearance)))))
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = "google"))
        rejected { apply(bundle, "rules") }
        assertEquals(original, NativeRouteStore.loadAll(app))
        // Existing rule import safety remains: the user explicitly selects an unaffected default.
        OmniUiPreferences.write(app, SearchUiPreferences(defaultRuleId = "bing"))
        apply(bundle, "rules")
        apply(bundle, "appearance")
        assertEquals(restored, NativeRouteStore.loadAll(app))
        assertEquals(appearance, OmniUiPreferences.read(app))
    }

    @Test fun preferenceAndDisplayExpectedStateChecksPreserveLaterEdits() = worker {
        val bundle = SearchBackupStore.Bundle(mapOf("appearance" to SearchBackupPersonalization.encodePreferences(SearchUiPreferences(theme = OmniThemeMode.DARK)),
            "display" to SearchBackupPersonalization.encodeDisplay(SearchDisplayOptions(textScale = 1.3f))))
        val appearance = SearchBackupStore.preview(app, bundle, "appearance", replace)
        val display = SearchBackupStore.preview(app, bundle, "display", replace)
        OmniUiPreferences.write(app, SearchUiPreferences(theme = OmniThemeMode.LIGHT))
        SearchDisplayOptions.update(app) { it.copy(reduceMotion = true) }
        rejected { SearchBackupStore.apply(app, appearance) }
        rejected { SearchBackupStore.apply(app, display) }
        assertEquals(OmniThemeMode.LIGHT, OmniUiPreferences.read(app).theme)
        assertEquals(1f, SearchDisplayOptions.read(app).textScale)
        assertTrue(SearchDisplayOptions.read(app).reduceMotion)
    }

    @Test fun unrelatedPartitionAssetsAreNotNeededForAnIndependentRestore() = worker {
        val (hash, bytes) = image()
        val bundle = SearchBackupStore.Bundle(mapOf("iconOverrides" to SearchIconOverrides.encode(mapOf("app:backup.example" to "asset:$hash")),
            "display" to SearchBackupPersonalization.encodeDisplay(SearchDisplayOptions(keyboard = false))), mapOf(hash to bytes))
        apply(bundle, "display")
        assertFalse(SearchDisplayOptions.read(app).keyboard)
        rejected { SearchIconAssets.export(app, listOf("asset:$hash")) }
        assertTrue(SearchIconOverrides.read(app).isEmpty())
    }

    @Test fun creatorRoundTripRevalidatesSignedPublicTargetAndRejectsSignerChange() = worker {
        val target = Intent(Intent.ACTION_VIEW).setClassName(BackupCreatorPackageManager.OWNER, "${BackupCreatorPackageManager.OWNER}.Open")
        val draft = NativePickedShortcutStore.Draft("Creator", BackupCreatorPackageManager.OWNER,
            NativePickedShortcutStore.capture(BackupCreatorPackageManager.OWNER, target))
        val entry = NativePickedShortcutStore.add(app, draft, draft.label)
        val bundle = SearchBackupStore.decode(SearchBackupStore.export(app, setOf("pickedRefs")))
        NativePickedShortcutStore.delete(app, entry.id, entry)
        apply(bundle, "pickedRefs")
        assertEquals(listOf(entry), NativePickedShortcutStore.load(app))
        NativePickedShortcutStore.delete(app, entry.id, entry)
        BackupCreatorPackageManager.signature = "different-signer"
        rejected { apply(bundle, "pickedRefs") }
        assertTrue(NativePickedShortcutStore.load(app).isEmpty())
        BackupCreatorPackageManager.signature = "backup-fixture-signer"
        BackupCreatorPackageManager.exported = false
        rejected { apply(bundle, "pickedRefs") }
        assertTrue(NativePickedShortcutStore.load(app).isEmpty())
    }

    @Test fun staticRefsRoundTripButAbsentDeviceDeclarationCannotBeTrustedByImport() = worker {
        val reference = StaticShortcutPolicy.Ref("missing.example", "missing.example.Main", "scan", "a".repeat(64), "Scan", "Missing")
        val raw = NativeStaticShortcutStore.encode(listOf(reference))
        val bundle = SearchBackupStore.decode(SearchBackupStore.encode(SearchBackupStore.Bundle(mapOf("staticRefs" to raw))))
        assertEquals(listOf(reference), NativeStaticShortcutStore.decode(bundle.sections.getValue("staticRefs")))
        rejected { apply(bundle, "staticRefs") }
        assertTrue(NativeStaticShortcutStore.load(app).isEmpty())
    }

    @Test fun oldTwoMiBLimitRemainsDefaultAndLargeBackupHasExplicitBound() = worker {
        val raw = "{\"data\":\"" + "x".repeat(SearchImportPolicy.MAX_BYTES) + "\"}"
        rejected { SearchImportPolicy.checkShape(raw) }
        SearchImportPolicy.checkShape(raw, SearchImportPolicy.MAX_BACKUP_BYTES)
        rejected { SearchImportPolicy.readUtf8(ByteArrayInputStream(raw.toByteArray())) }
        assertEquals(raw, SearchImportPolicy.readUtf8(ByteArrayInputStream(raw.toByteArray()), SearchImportPolicy.MAX_BACKUP_BYTES))
        rejected { SearchImportPolicy.readUtf8(ByteArrayInputStream(byteArrayOf(0xc3.toByte(), 0x28)), SearchImportPolicy.MAX_BACKUP_BYTES) }
        rejected { SearchBackupPersonalization.decodeAssets(JSONObject().put("a".repeat(64), "A".repeat(700000))) }
    }

    @Test fun atomicFileReplacementUsesRealDiskAndReadsTheNewBytes() = worker {
        val file = AtomicFile(File(app.filesDir, "backup-atomic-replacement-probe"))
        for (value in listOf("old-longer-content", "new")) {
            val stream = file.startWrite()
            stream.write(value.toByteArray())
            file.finishWrite(stream)
            assertEquals(value, file.openRead().use { it.readBytes().toString(Charsets.UTF_8) })
        }
        file.delete()
    }
}

/** Android rename(2) replaces an existing file atomically. Host File.renameTo on Windows does
 * not. Adapt only that platform primitive; AtomicFile's actual staging, disk IO, reads, fsync,
 * failWrite and all production CAS/validation remain exercised. Device instrumentation uses
 * Android's unmodified implementation. No test returns a fabricated persistence receipt. */
@Implements(AtomicFile::class)
class BackupAtomicFileRenameShadow {
    companion object {
        @JvmStatic @Implementation(minSdk = 29)
        fun rename(source: File, target: File) {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING)
        }
    }
}

@Implements(className = "android.app.ApplicationPackageManager", isInAndroidSdk = false)
class BackupCreatorPackageManager : ShadowApplicationPackageManager() {
    companion object {
        const val OWNER = "backup.example"
        var signature = "backup-fixture-signer"
        var exported = true
    }
    @Implementation override fun getPackageInfo(packageName: String, flags: Int): PackageInfo {
        if (packageName != OWNER) return super.getPackageInfo(packageName, flags)
        return PackageInfo().apply {
            this.packageName = OWNER
            signingInfo = SigningInfo().also { Shadow.extract<ShadowSigningInfo>(it).setSignatures(arrayOf(Signature(signature.toByteArray()))) }
        }
    }
    @Implementation override fun resolveActivity(intent: Intent, flags: Int): ResolveInfo? {
        if (intent.component?.packageName != OWNER) return super.resolveActivity(intent, flags)
        return ResolveInfo().apply { activityInfo = ActivityInfo().apply {
            packageName = OWNER; name = "$OWNER.Open"; enabled = true; exported = BackupCreatorPackageManager.exported
            applicationInfo = ApplicationInfo().apply { packageName = OWNER; enabled = true }
        } }
    }
}

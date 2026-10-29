"""R5 optional-port integration checks, independent of Flutter and Android SDK."""
from pathlib import Path
import json
import sys
import unittest

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "tools"))
from module_boundary_guard import kotlin_code_tokens, load, report


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


class R5OptionalPortWiringTest(unittest.TestCase):
    def test_core_reference_closure_has_zero_feature_owner_edges(self):
        catalog, owners = load(ROOT)
        result = report(ROOT, catalog, owners, {"core"})
        self.assertEqual(result["sourceProfileBlockers"], [])
        self.assertIn("lib/main_core.dart", owners)
        self.assertEqual(owners["lib/main_core.dart"], "core")
        self.assertEqual(owners["lib/main.dart"], "full_shell")
        for path in ("native/android/content/DocumentsWorkspace.kt",
                     "native/android/content/DocumentsPickerActivity.kt",
                     "native/android/content/RouterNoteCaptureAdapter.kt"):
            self.assertEqual(owners[path], "notes", path)
        for module, paths in {
            "ai": ["native/android/RouterAiDraftPortAdapter.kt"],
            "home": ["native/android/HomeProjectionPortAdapter.kt"],
            "todo": ["native/android/NativeTodoSearchPortAdapter.kt"],
        }.items():
            for path in paths:
                self.assertEqual(owners[path], module)

    def test_core_router_never_calls_business_implementations_directly(self):
        router = read("native/android/RouterEntryActivity.kt")
        main = read("native/android/MainActivity.kt")
        search = read("native/android/NativeLocalSearch.kt")
        for type_name in ("RouterAiDraftStore", "RouterAiDraftFailure",
                          "FreshNoteCapture", "DocumentsFailure", "ContentContract"):
            self.assertNotIn(type_name, router, type_name)
        for type_name in ("RouterAiDraftStore", "TodoReminders",
                          "HomeSnapshotStore"):
            self.assertNotIn(type_name, main, type_name)
        for type_name in ("NativeTodoSuggestions", "TodoStore",
                          "TodoReminders", "ContentContract"):
            self.assertNotIn(type_name, search, type_name)
        self.assertIn("OptionalFeaturePorts.notes(applicationContext).saveUserConfirmed(", router)
        self.assertIn("OptionalFeaturePorts.ai(app).createApprovedDraft(app, original)", router)
        self.assertIn("OptionalFeaturePorts.ai(app)", main)
        self.assertIn("consumeFreshPermit(app, requestId, input)", main)
        self.assertIn("port.updateRss(app,", main)
        self.assertIn("port.updateInfoCards(app,", main)
        self.assertIn("port.updateFocusCards(app,", main)
        self.assertIn("OptionalFeaturePorts.todoSearchOrNull(context)", search)

    def test_trusted_static_provider_allowlist_and_semantic_guards(self):
        core = read("native/android/OptionalFeaturePorts.kt")
        code_tokens = kotlin_code_tokens(core)
        self.assertNotIn("DexClassLoader", code_tokens)
        self.assertNotIn("ServiceLoader", code_tokens)
        self.assertNotIn("URLClassLoader", code_tokens)
        self.assertIn("ModuleBuildProfile.isInstalled(context, moduleId)", core)
        self.assertIn("ZipProbeRuntime.loadProvider(context, moduleId)", core)
        self.assertIn("providerFromVerifiedEntry(moduleId, entry)", core)
        self.assertIn("ModulePreferences.isEnabled(context, moduleId)", core)
        self.assertIn("MODULE_NOT_INSTALLED", core)
        self.assertIn("MODULE_DISABLED", core)
        providers = {
            "native/android/RouterAiDraftPortAdapter.kt": "RouterAiDraftPort",
            "native/android/content/RouterNoteCaptureAdapter.kt": "RouterNoteCapturePort",
            "native/android/HomeProjectionPortAdapter.kt": "HomeProjectionPort",
            "native/android/NativeTodoSearchPortAdapter.kt": "NativeTodoSearchPort",
        }
        for path, iface in providers.items():
            implementation = read(path)
            self.assertIn("@Keep", implementation)
            self.assertIn(": " + iface, implementation)
            self.assertIn(Path(path).stem, core)

    def test_ai_one_time_send_permit_never_derived_from_intent(self):
        router = read("native/android/RouterEntryActivity.kt")
        ai = read("native/android/RouterAiDraftPortAdapter.kt")
        store = read("native/android/RouterAiDraftStore.kt")
        self.assertIn("createApprovedDraft(app, original)", router)
        self.assertIn("grantAutomatic = true", ai)
        self.assertIn("takeFreshAutomaticPermit(requestId, originalInput)", ai)
        self.assertIn("freshPermits.remove(requestId)", store)
        self.assertIn("aiAutoSendAllowed = result.getOrDefault(false)", read("native/android/MainActivity.kt"))
        self.assertIn("if (!ModulePreferences.isEnabled(this, \"ai\"))", router)

    def test_notes_retry_preserves_capture_identity_and_receipt(self):
        router = read("native/android/RouterEntryActivity.kt")
        adapter = read("native/android/content/RouterNoteCaptureAdapter.kt")
        self.assertIn('val noteId = key.removePrefix("share-")', router)
        self.assertIn("saveSharedContent(title, rawText, webLink, key, createdAt, generation)", router)
        self.assertIn("FreshNoteCapture.save(context.applicationContext, itemId,", adapter)
        self.assertIn("FreshNoteCapture.webBody(rawText, null)", adapter)
        self.assertIn("error.code", adapter)
        self.assertIn("PRIMARY_CAPTURE_RECEIPT_INVALID",
                      read("native/android/content/FreshNoteCapture.kt"))

    def test_uninstalled_home_and_todo_do_not_block_unrelated_features(self):
        gateway = read("native/android/OptionalFeaturePorts.kt")
        main = read("native/android/MainActivity.kt")
        search = read("native/android/NativeLocalSearch.kt")
        self.assertIn('if (!ModulePreferences.isEnabled(context, "home")) return null', gateway)
        self.assertIn('if (!ModulePreferences.isEnabled(context, "todo")) return null', gateway)
        self.assertIn("TodoSearchResult(emptyList(), \"module_not_installed\")", search)
        self.assertIn("WorkspaceIntentContracts.TODO_ITEM", search)
        self.assertIn('const val TODO_ITEM = "dev.omniflow.todos.ITEM_ID"',
                      read("native/android/WorkspaceContract.kt"))
        self.assertIn("result.success(null)", main)
        self.assertIn("ModulePortFailure", main)

    def test_full_build_scripts_copy_every_new_root_port(self):
        for p in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            script = read(p)
            for name in ("OptionalFeaturePorts.kt", "RouterAiDraftPortAdapter.kt",
                         "HomeProjectionPortAdapter.kt",
                         "NativeTodoSearchPortAdapter.kt",
                         "CoreTextPolicyChecks.kt", "OptionalFeaturePortsTest.kt"):
                self.assertIn(name, script, (p, name))
        sync = read("scripts/sync_content_sources.py")
        self.assertIn('for name in sorted(names):', sync)
        self.assertTrue((ROOT / "native/android/content/CoreTextPolicy.kt").is_file())

    def test_core_build_still_does_not_claim_split_apk_assembled(self):
        core = json.loads(read("modules/build_profiles/core.json"))
        self.assertEqual(core["installedModules"], [])
        stage = read("tools/stage_core_profile.py")
        self.assertIn('"apkGenerated": False', stage)
        self.assertIn('if plan_data["referenceBlockers"]:', stage)


if __name__ == "__main__":
    unittest.main()

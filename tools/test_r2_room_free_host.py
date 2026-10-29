"""R2 static compile-scope guards: legacy Room cannot reach new Notes/SAF.

This guard is NOT an Android compilation or a SAF Provider runtime test.
"""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


def src(name):
    return (ROOT / name).read_text(encoding="utf-8")


class RoomFreeHostGuard(unittest.TestCase):
    def test_legacy_room_production_sources_are_absent(self):
        self.assertFalse((ROOT / "native/android/NativeContentSuggestions.kt").exists())
        for name in ("ContentBridge.kt", "ContentDao.kt", "ContentDatabase.kt",
                     "ContentEntities.kt", "ContentRepository.kt",
                     "S01LegacyNoteRoomSnapshot.kt", "S02LegacyRoomSnapshot.kt",
                     "LegacyDataBoundary.kt"):
            self.assertFalse((ROOT / "native/android/content" / name).exists(), name)

    def test_documents_are_installed_directly_and_lazily(self):
        host = src("native/android/MainActivity.kt")
        bridge = src("native/android/content/DocumentsWorkspaceBridge.kt")
        self.assertIn("featureHost = WorkspaceFeatureHost(this,", host)
        self.assertIn("featureHost?.close()", host)
        self.assertNotIn("DocumentsWorkspaceBridge(", host)
        contract = src("native/android/WorkspaceFeatureBridge.kt")
        self.assertIn("dev.omniflow.omniflow.content.DocumentsWorkspaceBridge", contract)
        self.assertIn('"dev.omniflow/documents.v1"', contract)
        self.assertNotIn("ContentBridge(", host)
        self.assertIn("private var worker: ExecutorService? = null", bridge)
        self.assertIn("private fun ioWorker()", bridge)
        self.assertIn("val workspace = DocumentsWorkspace(context)", bridge)
        self.assertIn('MethodChannel(messenger, "dev.omniflow/documents.v1")', bridge)

    def test_only_new_notes_and_s00_operations_are_exposed(self):
        bridge = src("native/android/content/DocumentsWorkspaceBridge.kt")
        for method in ("chooseTree", "workspaceGrantStatus", "workspaceStageImmutable",
                       "workspaceCommitObservedHead", "workspaceReadVerified",
                       "workspaceReconcile", "createPrimaryNote", "readPrimaryNote",
                       "listPrimaryNotes", "searchPrimaryNotes", "updatePrimaryNote"):
            self.assertIn('"' + method + '"', bridge)
        for method in ("groupPrepareFromNote", "groupWriteNoteCandidate",
                       "inspectNoteMigration", "commitNoteCandidate",
                       "S01Legacy", "S02Legacy", "ContentDatabase",
                       "ContentRepository", "LegacyDataBoundary"):
            self.assertNotIn(method, bridge)

    def test_no_room_footprint_in_shipped_sources(self):
        for name in ("native/android/HomeFocusNativePublisher.kt",
                     "native/android/content/DocumentsWorkspace.kt"):
            text = src(name)
            for old in ("ContentDatabase", "ContentRepository", "androidx.room",
                        "S01LegacyNoteRoomSnapshot", "groupPrepareFromNote"):
                self.assertNotIn(old, text, name)
        linux = src("scripts/bootstrap.sh")
        windows = src("scripts/bootstrap.ps1")
        for text in (linux, windows):
            self.assertNotIn("patch_content_room_host.py", text)
            self.assertNotIn('NativeContentSuggestions.kt" "$kotlin_dir/NativeContentSuggestions.kt"', text)
            self.assertIn("retire_content_room_host.py", text)
            self.assertIn("org.robolectric:robolectric:4.14.1", text)
            self.assertIn("unitTests.isIncludeAndroidResources = true", text)
        sync = src("scripts/sync_content_sources.py")
        self.assertIn("RETIRED_GENERATED", sync)
        self.assertIn("retire_owned_file", sync)

    def test_modules_and_business_surfaces_survive(self):
        self.assertIn("ModuleCenterPage()", src("lib/src/pages/router_settings_page.dart"))
        self.assertIn("PrimaryMarkdownNotesPage()", src("lib/src/pages/router_settings_page.dart"))
        self.assertIn("WorkspaceDestination.TODOS.wireValue",
                      src("native/android/MainActivity.kt"))
        self.assertIn("HomeFocusNativePublisher.reconcileExisting",
                      src("native/android/OmniHomeActivity.kt"))
        self.assertIn("NativeRouteDispatch.execute",
                      src("native/android/RouterEntryActivity.kt"))

    def test_manual_only_actions_and_approval_policy(self):
        workflow = src(".github/workflows/android-apk.yml")
        self.assertIn("  workflow_dispatch:", workflow)
        self.assertNotRegex(workflow, r"(?m)^\s{2}(?:push|pull_request|schedule):")
        policy = src("AGENTS.md")
        self.assertIn("必须由用户逐次明确批准", policy)


if __name__ == "__main__":
    unittest.main()

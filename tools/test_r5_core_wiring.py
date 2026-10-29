"""Static wiring checks for R5. Not Flutter/Android compilation evidence."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


def source(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


class R5CoreWiringGuard(unittest.TestCase):
    def test_core_does_not_import_or_construct_feature_implementations(self):
        native = source("native/android/MainActivity.kt")
        for implementation in ("TodoBridge(", "ActionBridge(", "RouterAiDraftBridge(",
                               "DocumentsWorkspaceBridge(", "MediaPlaybackRuntime.",
                               "PlaybackSessionClient", "MediaPlayerActivity::class"):
            self.assertNotIn(implementation, native, implementation)
        self.assertIn("WorkspaceFeatureHost(this,", native)
        self.assertIn("featureHost?.onPermissionResult(requestCode)", native)
        self.assertIn("feature.dispatchRouterMedia(call, result)", native)
        self.assertIn('"openNativeRouter"', native)

    def test_core_lazy_host_only_allows_trusted_feature_contracts(self):
        contract = source("native/android/WorkspaceFeatureBridge.kt")
        host = source("native/android/WorkspaceFeatureHost.kt")
        for feature in ("notes", "todo", "ai", "actions", "media"):
            self.assertIn('WorkspaceFeatureSpec("' + feature + '"', contract)
        for value in ("Class.forName(spec.className", "WorkspaceFeatureContracts.specs",
                      "ModulePreferences.isEnabled", "MODULE_NOT_INSTALLED",
                      "MODULE_DISABLED", "FEATURE_HOST_DETACHED",
                      "openBuiltIn(spec)", "opened.obtain(spec.moduleId, verified.registration)",
                      "ZipProbeRuntime.loadProvider", "ModuleCapabilityWorker.submit",
                      "createWorkspaceBridge(activity, messenger)", "shim.setMethodCallHandler"):
            self.assertIn(value, host)
        self.assertNotIn("DexClassLoader", host)
        self.assertNotIn("URLClassLoader", host)

    def test_owners_do_not_steal_channel_handler_from_core(self):
        for path in (
            "native/android/TodoBridge.kt",
            "native/android/ActionBridge.kt",
            "native/android/RouterAiDraftBridge.kt",
            "native/android/content/DocumentsWorkspaceBridge.kt",
            "native/android/MediaWorkspaceBridge.kt",
        ):
            file = source(path)
            self.assertIn("WorkspaceFeatureBridge", file, path)
            self.assertIn("override fun dispatch(", file, path)
            self.assertIn("override fun close()", file, path)
            self.assertIn("@Keep", file, path)
            if not path.endswith("MediaWorkspaceBridge.kt"):
                self.assertIn("if (autoRegister) channel.setMethodCallHandler(", file, path)

    def test_media_session_is_exclusively_in_media_module(self):
        core = source("native/android/MainActivity.kt")
        media = source("native/android/MediaWorkspaceBridge.kt")
        for value in ("MediaPlaybackRuntime.currentWire()",
                      "PlaybackSessionClient.connect(",
                      "seek_to_checked", "MEDIA_COMMAND_REJECTED",
                      "private fun releaseMediaWorkspaceClient()"):
            self.assertNotIn(value, core)
            self.assertIn(value, media)
        self.assertIn("activity.runOnUiThread", media)

    def test_core_flutter_entrypoint_does_not_import_optional_flutter_code(self):
        core = source("lib/main_core.dart")
        shell = source("lib/src/core/core_settings_page.dart")
        self.assertNotIn("full_workspace_pages.dart", core)
        self.assertIn("CoreSettingsPage", core)
        self.assertIn("ModuleCenterPage", shell)
        for forbidden in ("src/todos/", "src/ai/", "src/media/", "src/info_sources/",
                          "src/actions/", "src/pages/ai_", "src/pages/action_"):
            self.assertNotIn(forbidden, core + shell)
        full = source("lib/main.dart")
        self.assertIn("full_workspace_pages.dart", full)
        self.assertNotRegex(full, r"import\s+['\"]src/(?:todos|ai|actions|info_sources)/")
        self.assertNotIn("TodosPage(", full)
        self.assertNotIn("AiChatPage(", full)
        self.assertIn("FullWorkspacePages.withLaunch", full)

    def test_core_build_profile_not_fake_installed(self):
        profile = source("native/android/ModuleBuildProfile.kt")
        catalog = source("native/android/ModuleCatalog.kt")
        preferences = source("native/android/ModulePreferences.kt")
        self.assertIn("omniflow/module_profile.json", profile)
        self.assertIn("installedIds(context)", preferences)
        self.assertIn('"not_installed"', catalog)
        self.assertIn('!ModuleBuildProfile.isInstalled(context, id)', preferences)
        self.assertIn("module_build_profile.py", source("scripts/bootstrap.sh"))
        self.assertIn("module_build_profile.py", source("scripts/bootstrap.ps1"))
        self.assertIn('"$flutter" build apk --release --target lib/main_core.dart --target-platform android-arm64',
                      source("scripts/build_core_only.sh"))
        self.assertIn('verify_core_release.py', source("scripts/build_core_only.sh"))
        self.assertIn('"profile": "core"', source("modules/build_profiles/core.json"))


if __name__ == "__main__":
    unittest.main()

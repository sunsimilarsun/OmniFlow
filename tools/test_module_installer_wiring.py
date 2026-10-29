"""Core installer wiring guard. Does not assert APK/device installation success."""
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


class ModuleInstallerWiringTest(unittest.TestCase):
    def test_core_only_owns_installer_implementation(self):
        owners = json.loads((ROOT / "modules/source_owners.json").read_text(encoding="utf-8"))["sources"]
        for name in ("ModuleInstallActivity.kt", "ModuleSplitInstallPolicy.kt",
                     "ModuleSplitApkInspector.kt"):
            self.assertEqual(owners["native/android/" + name], "core")
            for script in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
                text = (ROOT / script).read_text(encoding="utf-8")
                self.assertIn(name, text, script)
        code = (ROOT / "native/android/ModuleInstallActivity.kt").read_text(encoding="utf-8")
        self.assertIn("PackageInstaller.SessionParams.MODE_INHERIT_EXISTING", code)
        self.assertIn("PackageInstaller.STATUS_PENDING_USER_ACTION", code)
        self.assertIn("PackageInstaller.STATUS_SUCCESS", code)
        self.assertIn("Intent.ACTION_OPEN_DOCUMENT", code)
        self.assertIn("ModuleInstallJournal.begin(", code)
        self.assertIn("ModuleInstallJournal.matches(", code)
        self.assertIn("session.commit(sender.intentSender)", code)
        self.assertIn("PendingIntent.FLAG_MUTABLE", code)
        self.assertNotIn("DexClassLoader", code)

    def test_full_and_core_only_manifests_register_nonexported_installer(self):
        files = ("scripts/patch_android_manifest.py", "tools/stage_core_profile.py",
                 "scripts/bootstrap.ps1")
        for path in files:
            content = (ROOT / path).read_text(encoding="utf-8")
            self.assertIn('android:name=".ModuleInstallActivity"', content)
            self.assertIn('android:exported="false"', content)
            self.assertIn("android.permission.REQUEST_INSTALL_PACKAGES", content)

    def test_flutter_entry_does_not_claim_success(self):
        source = (ROOT / "lib/src/modules/module_center_page.dart").read_text(encoding="utf-8")
        native = (ROOT / "native/android/MainActivity.kt").read_text(encoding="utf-8")
        self.assertIn("'openModuleInstaller'", source)
        self.assertIn('"openModuleInstaller" ->', native)
        self.assertIn("_foreground = state == AppLifecycleState.resumed", source)
        self.assertRegex(source, r"if \(_foreground\)\s*\{\s*_reload\(\);")
        self.assertIn("dynamic_split", source)
        self.assertIn("ModuleBuildProfile.isCoreOnlyHost(this)", native)

    def test_module_names_are_not_user_controlled_classes(self):
        policy = (ROOT / "native/android/ModuleSplitInstallPolicy.kt").read_text(encoding="utf-8")
        self.assertIn("ModuleCatalog.find(moduleId)", policy)
        self.assertIn("WRONG_PACKAGE", policy)
        self.assertIn("WRONG_SPLIT", policy)
        self.assertIn("WRONG_VERSION", policy)
        inspector = (ROOT / "native/android/ModuleSplitApkInspector.kt").read_text(encoding="utf-8")
        self.assertIn('AndroidManifest.xml', inspector)
        self.assertIn("MAX_MANIFEST", inspector)
        self.assertIn("Invalid split manifest identity", inspector)


if __name__ == "__main__":
    unittest.main()

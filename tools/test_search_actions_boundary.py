"""Source/manifest guards for the authorized tools. These are not hardware camera tests."""
from pathlib import Path
import unittest
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "apps/search/app"
SRC = APP / "src/main/java/dev/omniflow/omniflow"
NS = "{http://schemas.android.com/apk/res/android}"


def source(name):
    return (SRC / (name + ".kt")).read_text(encoding="utf-8")


class SearchActionsBoundaryTest(unittest.TestCase):
    def test_camera_is_optional_and_does_not_add_storage_network_overlay_or_package_visibility(self):
        root = ET.parse(APP / "src/main/AndroidManifest.xml").getroot()
        self.assertEqual({node.get(NS + "name") for node in root.findall("uses-permission")}, {
            "android.permission.READ_CONTACTS", "android.permission.READ_CALENDAR", "android.permission.CAMERA"})
        features = {node.get(NS + "name"): node for node in root.findall("uses-feature")}
        for name in ("android.hardware.camera", "android.hardware.camera.any", "android.hardware.camera.autofocus"):
            self.assertEqual(features[name].get(NS + "required"), "false")
        # The only services remain Android-bound assistant services, never a camera/overlay daemon.
        services = root.findall("./application/service")
        self.assertEqual(len(services), 3)
        for node in services:
            self.assertIn(node.get(NS + "permission"), {
                "android.permission.BIND_VOICE_INTERACTION", "android.permission.BIND_SPEECH_RECOGNITION"})

    def test_new_tool_pages_are_private_and_use_safe_theme(self):
        root = ET.parse(APP / "src/main/AndroidManifest.xml").getroot()
        activities = {node.get(NS + "name").split(".")[-1]: node for node in root.findall("./application/activity")}
        for name in ("SearchQrActivity", "SearchTextSelectionActivity", "SearchAdvancedActionsActivity", "SearchQuickActionsActivity"):
            page = activities[name]
            self.assertEqual(page.get(NS + "exported"), "false")
            self.assertEqual(page.get(NS + "theme"), "@style/Theme.OmniFlowSearch.SafePage")
            self.assertFalse(page.findall("intent-filter"))

    def test_camera_request_is_user_initiated_and_pause_closes_capture(self):
        qr = source("SearchQrActivity")
        creation = qr.split("override fun onCreate", 1)[1].split("override fun onResume", 1)[0]
        self.assertNotIn("requestPermissions(", creation)
        self.assertIn('{ requestCamera() }', creation)
        self.assertIn('requestPermissions(arrayOf(Manifest.permission.CAMERA)', qr)
        self.assertIn('override fun onPause() { resumed = false; stopWork();', qr)
        self.assertIn('camera?.stop()', qr)
        self.assertIn('camera?.close()', qr)
        camera = source("SearchQrCamera")
        self.assertIn('context.checkSelfPermission(Manifest.permission.CAMERA)', camera)
        self.assertIn('token != generation', camera)
        self.assertIn('image.close()', camera)
        self.assertIn('decoder.cancel()', camera)
        self.assertIn('images.quitSafely()', camera)
        self.assertIn('registerDisplayListener(displayListener, ui)', camera)
        self.assertIn('unregisterDisplayListener(displayListener)', camera)

    def test_qr_image_path_is_bounded_and_result_has_no_automatic_execution(self):
        qr = source("SearchQrActivity")
        self.assertIn('Intent.ACTION_OPEN_DOCUMENT', qr)
        self.assertIn('.setType("image/*")', qr)
        self.assertIn('loader.submit', qr)
        result = qr.split('internal fun showDecoded', 1)[1].split('private fun renderResult', 1)[0]
        for forbidden in ('startActivity(', 'Intent.parseUri', 'SearchShellExecutor', 'ProcessBuilder('):
            self.assertNotIn(forbidden, result)
        decoder = source("SearchQrDecoder")
        for forbidden in ('android.content.Intent', 'android.content.Context', 'ProcessBuilder', 'URLConnection'):
            self.assertNotIn(forbidden, decoder)
        self.assertIn('MAX_IMAGE_BYTES', source("SearchQrImages"))
        self.assertIn('sampleSize(bounds.outWidth, bounds.outHeight)', source("SearchQrImages"))
        self.assertIn('setOf("http", "https")', decoder)
        self.assertIn('uri.rawUserInfo == null', decoder)

    def test_shell_backend_is_explicit_bounded_launch_only_and_not_run_by_read_import_or_discovery(self):
        callers = {p.name for p in SRC.glob("*.kt") if 'SearchShellExecutor.run(' in p.read_text(encoding="utf-8")}
        self.assertEqual(callers, {"NativeRouteDispatch.kt"})
        dispatch = source("NativeRouteDispatch")
        self.assertIn('route.rule.advancedAction && route.rule.enabled && currentSession()', dispatch)
        policy = source("SearchShellLaunchPolicy")
        self.assertIn('tokens[1] == "start"', policy)
        self.assertIn('return if (spec.root)', policy)
        self.assertIn('else command', policy)
        self.assertIn('transform = ::quote', policy)
        executor = source("SearchShellExecutor")
        self.assertIn('timeoutMillis in 1..30_000', executor)
        self.assertIn('bytes.size() + size > 4096', executor)
        self.assertIn('p.destroy()', executor)

    def test_quick_action_restore_and_target_resolution_do_not_execute(self):
        store = source("SearchQuickActionStore")
        target = source("SearchQuickActionTargets")
        for text in (store, target, source("SearchBackupStore")):
            self.assertNotIn('SearchShellExecutor.run(', text)
            self.assertNotIn('startActivity(', text)
        self.assertIn('expected.enabled && SearchQuickActionStore.read(context).any { it == expected }', target)
        self.assertIn('SearchImportPolicy.requireUnchanged(preview.expected, before)', source("SearchBackupStore"))
        self.assertIn('SearchImportPolicy.plan(current, incoming, { it.id }, mode, LIMIT)', store)


if __name__ == "__main__":
    unittest.main()

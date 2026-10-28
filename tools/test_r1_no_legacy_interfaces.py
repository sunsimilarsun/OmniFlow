"""R1 source contracts: one workspace mailbox and no retired business entrypoints.

Run: python -m unittest tools.test_r1_no_legacy_interfaces
This complements (not replaces) Flutter, Android, and device tests.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


def read(path: str) -> str:
    return (ROOT / path).read_text(encoding="utf-8")


class NewWorkspaceOnly(unittest.TestCase):
    def test_mail_artifacts_are_physically_gone(self):
        for path in (
            "lib/src/pages/retired_mail_page.dart",
            "lib/src/services/legacy_mail_retirement.dart",
            "lib/src/widgets/mail_retirement_status.dart",
            "test/legacy_mail_retirement_test.dart",
            "scripts/retire_mail_host.py",
            "tools/test_retire_mail_host.py",
            "tools/test_mail_retirement_contract.py",
        ):
            self.assertFalse((ROOT / path).exists(), path)

    def test_no_mail_startup_or_native_cleaner(self):
        for path in ("lib/main.dart", "lib/src/pages/router_settings_page.dart",
                     "native/android/MainActivity.kt", "native/android/HomeSnapshotStore.kt"):
            body = read(path)
            for forbidden in ("RetiredMailPage", "LegacyMailRetirement",
                              "retireLegacyMail", "retireLegacyMailSnapshot",
                              "updateHomeMail", "MailRetirementStatus"):
                self.assertNotIn(forbidden, body, path)
        for path in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            self.assertNotIn("retire_mail_host.py", read(path), path)

    def test_no_active_source_references_deleted_types(self):
        removed = ("RetiredMailPage", "LegacyMailRetirement",
                   "MailRetirementStatus", "destinationForCallback",
                   "WorkspaceDestination.contentDetail",
                   "WorkspaceDestination.retiredMail",
                   "takeTodoLaunchTarget", "EXTRA_CONTENT_ITEM_ID")
        for directory, extension in (("lib", "*.dart"), ("native/android", "*.kt")):
            for file in (ROOT / directory).rglob(extension):
                if "/test/" in file.as_posix():
                    continue
                text = file.read_text(encoding="utf-8")
                for forbidden in removed:
                    self.assertNotIn(forbidden, text, str(file))

    def test_one_mailbox_and_one_notification(self):
        kotlin = read("native/android/MainActivity.kt")
        flutter = read("lib/src/workspace/workspace_bridge.dart")
        contract = read("native/android/WorkspaceContract.kt")
        parsed = read("lib/src/workspace/workspace_launch.dart")
        self.assertIn('invokeMethod("workspaceLaunchUpdated", null)', kotlin)
        self.assertIn("static const wakeMethod = 'workspaceLaunchUpdated'", flutter)
        for forbidden in ("openMailFromNative", "openContentDetailFromNative",
                          "getWorkspaceDestination", "takeTodoLaunchTarget"):
            self.assertNotIn(forbidden, kotlin)
        self.assertNotIn("destinationForCallback", flutter)
        self.assertNotIn("getWorkspaceDestination')", flutter)
        for forbidden in ("RETIRED_MAIL", "CONTENT_DETAIL", "contentItemId"):
            self.assertNotIn(forbidden, contract)
        self.assertNotIn("retiredMail", parsed)
        self.assertNotIn("contentDetail", parsed)
        self.assertIn("raw.containsKey('contentItemId')", parsed)
        self.assertIn('WorkspaceLaunchMailbox()', kotlin)

    def test_todo_identity_is_delivered_only_in_workspace_envelope(self):
        host = read("native/android/MainActivity.kt")
        native = read("native/android/TodoBridge.kt")
        client = read("lib/src/todos/todo_client.dart")
        page = read("lib/src/todos/todos_page.dart")
        home = read("native/android/OmniHomeActivity.kt")
        self.assertIn("todoItemId = todoItemIdFor(source)", host)
        self.assertIn("if (widget.initialItemId != null)", page)
        self.assertIn("_consumeNotificationTarget(widget.initialItemId!)", page)
        self.assertIn("target.destination != \"todos\"", home)
        for part in (host, native, client, page):
            self.assertNotIn("takeLaunchTarget", part)
            self.assertNotIn("takeTodoLaunchTarget", part)
        self.assertNotIn("EXTRA_CONTENT_ITEM_ID", home)

    def test_no_regression_of_router_and_notes(self):
        router = read("native/android/RouterEntryActivity.kt")
        self.assertIn("NativeRouteDispatch.execute(this, route, ::openNativeBrowser)", router)
        settings = read("lib/src/pages/router_settings_page.dart")
        self.assertIn("PrimaryMarkdownNotesPage()", settings)
        self.assertIn("ModuleCenterPage()", settings)


if __name__ == "__main__":
    unittest.main()

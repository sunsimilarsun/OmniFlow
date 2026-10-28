"""R3 source checks only; not a Flutter/Android/SAF runtime test."""
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]
RETIRED = (
    "lib/src/content/content_library_page.dart",
    "lib/src/content/content_editor_page.dart",
    "lib/src/content/content_search_target_page.dart",
    "lib/src/content/notes_page.dart",
    "lib/src/content/documents_workspace_page.dart",
    "lib/src/content/markdown_preview_page.dart",
    "lib/src/content/portable_notes_catalog_page.dart",
    "lib/src/content/content_capture_identity.dart",
    "lib/src/excerpts/excerpts_page.dart",
    "lib/src/excerpts/excerpt_anchor.dart",
    "lib/src/pages/ai_content_process_page.dart",
)

class RetiredContentUiChecks(unittest.TestCase):
    def test_retired_production_files_absent(self):
        for path in RETIRED:
            self.assertFalse((ROOT / path).exists(), path)

    def test_no_orphaned_dart_imports(self):
        names = {Path(p).stem for p in RETIRED}
        for root in (ROOT / "lib", ROOT / "test"):
            for file in root.rglob("*.dart"):
                source = file.read_text(encoding="utf-8")
                pattern = r"(?m)^\s*(?:import|export)\s+['\"]([^'\"]+)['\"]"
                for match in re.findall(pattern, source):
                    self.assertNotIn(Path(match).stem, names, (file, match))

    def test_action_save_uses_file_and_no_room(self):
        source = (ROOT / "lib/src/actions/action_engine.dart").read_text(encoding="utf-8")
        for symbol in ("DocumentsWorkspaceClient", "createPrimaryNote(",
                       "readPrimaryNote(", "receiptKeyForPlan"):
            self.assertIn(symbol, source)
        self.assertNotIn("ContentClient", source)
        self.assertNotIn("recoverContentReceipt", source)
        documents = (ROOT / "lib/src/content/documents_workspace_client.dart").read_text(encoding="utf-8")
        self.assertIn("searchPrimaryNotes", documents)
        self.assertNotIn("stageNoteMigration", documents)
        self.assertNotIn("listPortableNoteCatalog", documents)

    def test_rss_shared_identity_survives_content_ui_cleanup(self):
        helper = (ROOT / "lib/src/services/rss_source_identity.dart").read_text(encoding="utf-8")
        page = (ROOT / "lib/src/pages/info_cards_page.dart").read_text(encoding="utf-8")
        self.assertIn("String rssSourceKey(", helper)
        self.assertIn("rss:v1:", helper)
        self.assertIn("../services/rss_source_identity.dart", page)
        self.assertIn("rssSourceKey(", page)

    def test_actions_remain_manual(self):
        for name in ("android-apk.yml", "cleanup-artifacts.yml"):
            workflow = (ROOT / ".github/workflows" / name).read_text(encoding="utf-8")
            self.assertRegex(workflow, r"(?m)^  workflow_dispatch:")
            self.assertNotRegex(workflow, r"(?m)^  (?:push|pull_request|schedule):")

if __name__ == "__main__":
    unittest.main()

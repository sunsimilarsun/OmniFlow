"""Ensure Windows PowerShell 5.1 can read Unicode bootstrap scripts.

Without a UTF-8 BOM, Windows PowerShell 5.1 decodes .ps1 files as ANSI.
"""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SCRIPTS = ROOT / "scripts"


class PowerShellEncodingTests(unittest.TestCase):
    def test_non_ascii_ps1_scripts_have_utf8_bom(self):
        scripts = list(SCRIPTS.rglob("*.ps1"))
        self.assertTrue(scripts)
        for path in scripts:
            with self.subTest(path=path.name):
                data = path.read_bytes()
                decoded = data.decode("utf-8-sig")
                if any(ord(ch) > 127 for ch in decoded):
                    self.assertTrue(data.startswith(bytes((0xEF, 0xBB, 0xBF))),
                                    f"Missing UTF-8 BOM: {path}")

    def test_bootstrap_chinese_literals_survive_decode(self):
        data = (SCRIPTS / "bootstrap.ps1").read_bytes()
        self.assertTrue(data.startswith(bytes((0xEF, 0xBB, 0xBF))))
        text = data.decode("utf-8-sig")
        self.assertIn("请先安装 Flutter SDK", text)
        self.assertIn("AndroidManifest application 元素缺失", text)

    def test_verifier_reports_child_process_failure(self):
        text = (SCRIPTS / "verify_p0_local.ps1").read_text(encoding="utf-8-sig")
        self.assertIn("Language.Parser]::ParseFile(", text)
        self.assertIn("& powershell.exe -NoProfile -ExecutionPolicy Bypass -File", text)
        self.assertIn("if ($LASTEXITCODE -ne 0)", text)


if __name__ == "__main__":
    unittest.main()

"""Regression: project text I/O must not depend on the Windows ANSI codepage.

On Windows with a Chinese locale, Path.read_text() with no explicit encoding
may decode UTF-8 Kotlin and PowerShell sources using GBK/CP936, raising
UnicodeDecodeError before Android/Flutter compilation even starts.
"""
import ast
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]
SOURCE_DIRS = (ROOT / "tools", ROOT / "scripts")
EXPECTED_ENCODINGS = {"utf-8", "utf-8-sig"}


class ExplicitSourceEncodingTests(unittest.TestCase):
    def test_python_project_text_io_uses_explicit_utf8(self):
        paths = [
            path for directory in SOURCE_DIRS
            for path in directory.rglob("*.py")
        ]
        self.assertTrue(paths, "No Python project source files found")
        for path in sorted(paths):
            source = path.read_text(encoding="utf-8")
            tree = ast.parse(source, filename=str(path))
            for call in ast.walk(tree):
                if not isinstance(call, ast.Call):
                    continue
                if not isinstance(call.func, ast.Attribute):
                    continue
                if call.func.attr not in {"read_text", "write_text"}:
                    continue
                encoding = next(
                    (kw.value for kw in call.keywords if kw.arg == "encoding"),
                    None
                )
                with self.subTest(
                    file=str(path.relative_to(ROOT)),
                    line=call.lineno,
                    operation=call.func.attr,
                ):
                    self.assertIsInstance(
                        encoding, ast.Constant,
                        "Pass encoding='utf-8' (or 'utf-8-sig') to "
                        f"{call.func.attr} in {path.name}:{call.lineno}",
                    )
                    if isinstance(encoding, ast.Constant):
                        self.assertIn(encoding.value, EXPECTED_ENCODINGS)

    def test_windows_verifier_forces_utf8_in_python_subprocesses(self):
        verifier = (ROOT / "scripts/verify_p0_local.ps1").read_text(
            encoding="utf-8"
        )
        self.assertIn("$env:PYTHONUTF8 = '1'", verifier)

    def test_utf8_reads_non_gbk_compatible_kotlin_source(self):
        # U+2022 is valid UTF-8 and cannot always be decoded as GBK.
        from tempfile import TemporaryDirectory
        with TemporaryDirectory() as tmp:
            sample = Path(tmp) / "Sample.kt"
            sample.write_text("// Android 媒体 • video\n", encoding="utf-8")
            self.assertIn("媒体 •", sample.read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()

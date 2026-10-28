"""Entry wiring guards; Bash hook executed in isolation, not a Flutter build."""
from pathlib import Path
import os
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[1]

class BootstrapHooksTests(unittest.TestCase):
    def test_bash_preflight_precedes_existing_copies(self):
        text = (ROOT / 'scripts/bootstrap.sh').read_text(encoding='utf-8')
        self.assertLess(text.index('sync_content_sources.py'), text.index('cp "$root/native/android/MainActivity.kt"'))
    def test_bash_apply_before_pub_get(self):
        text = '\n'.join(line for line in
                         (ROOT / 'scripts/bootstrap.sh').read_text(encoding='utf-8').splitlines()
                         if not line.lstrip().startswith('#'))
        self.assertEqual(text.count('sync_content_sources.py'), 2)
        self.assertLess(text.index('sync_content_sources.py" --project "$root" --apply'), text.index('(cd "$root" && flutter pub get)'))
    def test_powershell_preserves_bom_and_has_guard(self):
        raw = (ROOT / 'scripts/bootstrap.ps1').read_bytes()
        self.assertTrue(raw.startswith(b'\xef\xbb\xbf'))
        text = raw.decode('utf-8-sig').replace('\r\n', '\n')
        self.assertLess(text.index('\nSync-OmniContentSources\n'), text.index("Copy-Item (Join-Path $project 'native/android/MainActivity.kt')"))
        self.assertLess(text.index('Sync-OmniContentSources -Apply'), text.index('Push-Location $project'))
        self.assertIn('if ($LASTEXITCODE -ne 0)', text[text.index('function Sync-OmniContentSources'):text.index('\nSync-OmniContentSources\n')])
    @unittest.skipUnless(os.name != "nt" and shutil.which("bash"), "POSIX Bash runtime check")
    def test_bash_hook_propagates_failure_without_running_next_command(self):
        with tempfile.TemporaryDirectory() as t:
            root = Path(t); (root / 'scripts').mkdir()
            (root / 'scripts/sync_content_sources.py').write_text('raise SystemExit(2)\n', encoding="utf-8")
            line = next(line for line in (ROOT / 'scripts/bootstrap.sh').read_text(encoding='utf-8').splitlines()
                        if 'sync_content_sources.py' in line and '--apply' not in line)
            result = subprocess.run(['bash', '-c', 'set -e\nroot="$1"\n' + line + '\necho SHOULD_NOT_RUN', '_', str(root)], capture_output=True, text=True)
            self.assertEqual(result.returncode, 2); self.assertNotIn('SHOULD_NOT_RUN', result.stdout)
    @unittest.skipUnless(os.name != "nt" and shutil.which("bash"), "POSIX Bash runtime check")
    def test_bash_syntax(self):
        self.assertEqual(subprocess.run(['bash', '-n', str(ROOT / 'scripts/bootstrap.sh')], capture_output=True).returncode, 0)

    @unittest.skipUnless(os.name == "nt", "Windows PowerShell runtime check")
    def test_powershell_hook_propagates_failure(self):
        shell = shutil.which("powershell.exe")
        self.assertIsNotNone(shell, "Windows must execute the real PowerShell hook")
        text = (ROOT / 'scripts/bootstrap.ps1').read_text(encoding='utf-8-sig')
        start = text.index('function Sync-OmniContentSources')
        end = text.index("$main = Join-Path $android 'app/src/main'", start)
        with tempfile.TemporaryDirectory() as t:
            root = Path(t); (root / 'scripts').mkdir()
            (root / 'scripts/sync_content_sources.py').write_text('raise SystemExit(2)\n', encoding='utf-8')
            runner = root / 'probe.ps1'
            runner.write_text("$ErrorActionPreference = 'Stop'\n$project = $PSScriptRoot\n" +
                              text[start:end] + "\nWrite-Output 'SHOULD_NOT_RUN'\n", encoding='utf-8-sig')
            result = subprocess.run([shell, '-NoProfile', '-NonInteractive', '-File', str(runner)],
                                    capture_output=True, text=True, errors='replace', timeout=20)
            self.assertNotEqual(result.returncode, 0)
            self.assertNotIn('SHOULD_NOT_RUN', result.stdout)
            self.assertIn('Content source sync refused', result.stdout + result.stderr)

if __name__ == '__main__': unittest.main()

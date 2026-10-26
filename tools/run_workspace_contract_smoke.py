#!/usr/bin/env python3
"""Compile and execute the ACTUAL pure Kotlin workspace contract. No Android stubs.

Does not install tools or replace the project's Gradle/JVM/Flutter tests.
Missing local kotlinc/java is reported as NOT RUN (exit 2), never as a PASS.
"""
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]


def main():
    compiler, java = shutil.which('kotlinc'), shutil.which('java')
    if not compiler or not java:
        print('NOT RUN: kotlinc/java unavailable; use the existing Gradle JVM test later.')
        return 2
    sources = [ROOT / 'native/android/WorkspaceContract.kt',
               ROOT / 'native/android/test/WorkspaceContractChecks.kt',
               ROOT / 'tools/kotlin/WorkspaceContractSmoke.kt']
    if not all(path.is_file() for path in sources):
        print('NOT RUN: required source file missing.')
        return 2
    with tempfile.TemporaryDirectory(prefix='omniflow-workspace-') as temp:
        jar = Path(temp) / 'workspace-smoke.jar'
        built = subprocess.run([compiler, *(str(x) for x in sources),
                                '-include-runtime', '-d', str(jar)], check=False)
        if built.returncode:
            return built.returncode
        return subprocess.run([java, '-jar', str(jar)], check=False).returncode


if __name__ == '__main__':
    raise SystemExit(main())

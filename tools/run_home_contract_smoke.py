#!/usr/bin/env python3
"""Compile and run the same portable Home cases used by the Gradle JUnit wrapper."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import sys

ROOT = Path(__file__).resolve().parents[1]
NATIVE = ROOT / 'native/android'
def main():
    compiler, java = shutil.which('kotlinc'), shutil.which('java')
    if not compiler or not java:
        print('kotlinc/java unavailable; use the existing Gradle HomeContractTest instead. NOT PASSED.', file=sys.stderr)
        return 2
    names = ['HomeLayoutModel.kt', 'HomeGesturePolicy.kt', 'HomeWidgetState.kt', 'test/HomeContractChecks.kt']
    with tempfile.TemporaryDirectory(prefix='omniflow-home-check-') as directory:
        jar = Path(directory) / 'home-checks.jar'
        compile_cmd = [compiler, *[str(NATIVE / n) for n in names], '-include-runtime', '-d', str(jar)]
        subprocess.run(compile_cmd, check=True, timeout=120)
        subprocess.run([java, '-jar', str(jar)], check=True, timeout=40)
    return 0
if __name__ == '__main__':
    raise SystemExit(main())

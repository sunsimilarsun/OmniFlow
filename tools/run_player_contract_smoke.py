#!/usr/bin/env python3
"""Compile/run real pure-Kotlin player policies. Not an Android compilation."""
from pathlib import Path
import argparse
import shutil
import subprocess
import tempfile

def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--root',type=Path,default=Path(__file__).resolve().parents[1])
    args=parser.parse_args()
    compiler=shutil.which('kotlinc');java=shutil.which('java')
    if not compiler or not java:raise SystemExit('Existing Kotlin/JDK are required; no toolchain is installed by this script.')
    root=args.root
    with tempfile.TemporaryDirectory(prefix='omniflow-player-contract-') as tmp:
        runner=Path(tmp)/'PlayerChecksMain.kt'
        runner.write_text('package dev.omniflow.omniflow\nfun main() { println("PASS: ${PlaybackUiContractChecks.run()} pure Kotlin player checks; not Android UI/PiP tests") }\n',encoding='utf-8')
        jar=Path(tmp)/'checks.jar'
        subprocess.run([compiler,str(root/'native/android/PlaybackUiState.kt'),str(root/'native/android/test/PlaybackUiContractChecks.kt'),str(runner),'-jvm-target','17','-include-runtime','-d',str(jar)],check=True,timeout=90)
        subprocess.run([java,'-jar',str(jar)],check=True,timeout=30)
if __name__=='__main__':main()

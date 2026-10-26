#!/usr/bin/env python3
"""Compile/run pure Kotlin B05 contracts; no Android or production DB claim."""
from pathlib import Path
import argparse
import base64
import json
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--write-vectors', action='store_true', help='Explicitly regenerate reviewed test fixture')
    args = parser.parse_args()
    compiler, java = shutil.which('kotlinc'), shutil.which('java')
    if not compiler or not java:
        raise SystemExit('Requires existing kotlinc and java; no toolchain installation was attempted.')
    sources = [ROOT/'native/android/content'/name for name in ('ContentContract.kt','CjkTokenCodec.kt')]
    sources.append(ROOT/'native/android/test/ContentContractChecks.kt')
    with tempfile.TemporaryDirectory(prefix='omniflow-content-') as tmp:
        jar = Path(tmp)/'content-checks.jar'
        subprocess.run([compiler,*map(str,sources),'-include-runtime','-d',str(jar)],check=True,timeout=120)
        result = subprocess.run([java,'-jar',str(jar)],capture_output=True,text=True,encoding='utf-8',timeout=60)
        print(result.stdout,end='')
        if result.stderr:
            print(result.stderr,end='')
        result.check_returncode()
    vectors = []
    for line in result.stdout.splitlines():
        if line.startswith('VECTOR\t'):
            fields = line.split('\t')[1:]
            values = [base64.b64decode(v,validate=True).decode('utf-8') for v in fields]
            vectors.append(dict(zip(('text','index','query'),values)))
    if not vectors:
        raise SystemExit('Missing codec vectors; verification failed.')
    value = {'tokenizer_version':1,'vectors':vectors}
    target = ROOT/'native/android/content/schema/codec_v1_vectors.json'
    if args.write_vectors:
        target.write_text(json.dumps(value,ensure_ascii=False,indent=2)+'\n',encoding='utf-8')
        print('Explicitly wrote codec fixture; review changes before committing.')
    elif json.loads(target.read_text(encoding='utf-8')) != value:
        raise SystemExit('Tokenizer differs from reviewed fixture; do not silently relabel the index.')
    print('CODEC_VECTOR_PARITY_PASS',len(vectors))

if __name__=='__main__':
    main()

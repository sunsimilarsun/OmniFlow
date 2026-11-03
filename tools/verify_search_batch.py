#!/usr/bin/env python3
"""One local regression/build gate; no push, PR, Actions, install, root request or device mutation."""
from __future__ import annotations
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
from datetime import datetime, timezone


def source_fingerprint(root: Path) -> str:
    """Identity of build inputs, not generated files, keystores, secrets or absolute machine paths."""
    digest = hashlib.sha256()
    for base in ('apps/search', 'tools'):
        for path in sorted((root/base).rglob('*')):
            relative=path.relative_to(root)
            if not path.is_file() or any(part in {'build','.gradle','__pycache__'} for part in relative.parts):
                continue
            if path.name == 'local.properties' or path.suffix not in {'.kt','.kts','.xml','.py','.pro','.properties','.gradle'}:
                continue
            digest.update(str(relative).replace('\\','/').encode('utf-8')+b'\0')
            data=path.read_bytes().replace(b'\r\n',b'\n')
            digest.update(hashlib.sha256(data).digest())
    return digest.hexdigest()


def java_major(output: str) -> int | None:
    match=re.search(r'version\s+"(?:1\.)?(\d+)',output)
    return int(match.group(1)) if match else None


def preflight(root: Path, gradle_arg: str) -> tuple[list[str], str | None]:
    blockers=[]
    if not (root/'apps/search/settings.gradle.kts').is_file():
        blockers.append('Requires a full OmniFlow checkout; a replacement-source bundle cannot build standalone.')
    gradle=shutil.which(gradle_arg)
    if not gradle and Path(gradle_arg).is_file(): gradle=str(Path(gradle_arg).resolve())
    if not gradle: blockers.append('Gradle unavailable; configure the repository-required Gradle version.')
    sdk=os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_HOME')
    if not sdk or not (Path(sdk)/'platforms/android-36/android.jar').is_file():
        blockers.append('Android SDK API36 unavailable; configure ANDROID_SDK_ROOT/ANDROID_HOME.')
    java=Path(os.environ['JAVA_HOME'])/'bin'/('java.exe' if os.name=='nt' else 'java') if os.environ.get('JAVA_HOME') else None
    java_path=str(java) if java and java.is_file() else shutil.which('java')
    if java_path is None: blockers.append('Java unavailable; this project requires the JDK17 toolchain.')
    else:
        try:
            check=subprocess.run([java_path,'-version'],capture_output=True,text=True,encoding='utf-8',errors='replace',timeout=15)
            major=java_major(check.stderr+'\n'+check.stdout)
            if check.returncode or major is None or major < 17:
                blockers.append('Java version could not be verified as 17 or newer; configure the JDK17 toolchain.')
        except (OSError,subprocess.TimeoutExpired): blockers.append('Java version check failed or timed out.')
    return blockers,gradle


def main() -> int:
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--gradle',default=os.environ.get('GRADLE_BIN','gradle'))
    parser.add_argument('--out',type=Path,default=None)
    args=parser.parse_args()
    root=Path(__file__).resolve().parents[1]
    result={'status':'BLOCKED','utc_started':datetime.now(timezone.utc).isoformat(),
            'steps':[],'artifacts':[],'github_actions':'NOT INVOKED','device_tests':'NOT RUN'}
    def finish(code: int, reason: str) -> int:
        result['reason']=reason
        data=json.dumps(result,ensure_ascii=False,indent=2)+'\n'
        if args.out:
            args.out.parent.mkdir(parents=True,exist_ok=True)
            args.out.write_text(data,encoding='utf-8')
        print(data,end='')
        return code
    blockers,gradle=preflight(root,args.gradle)
    result['blockers']=blockers
    if blockers:return finish(2,'Preflight blocked; no build/test task ran. All detected blockers are listed.')
    before=source_fingerprint(root)
    result['source_sha256']=before
    commands=[
        [sys.executable,'-m','unittest','discover','-s','tools','-p','test_search_*.py','-v'],
        [str(gradle),'-p','apps/search',':app:testDebugUnitTest',':app:assembleDebug',':app:lintDebug',
         ':app:testBenchmarkUnitTest',':app:assembleBenchmark',':app:lintBenchmark','--no-daemon'],
    ]
    for command in commands:
        print('+',subprocess.list2cmdline(command),flush=True)
        try:code=subprocess.run(command,cwd=root,check=False).returncode
        except OSError as error:
            result['status']='FAILED'
            return finish(3,f'Unable to execute validation command: {type(error).__name__}')
        result['steps'].append({'command':command,'exit_code':code})
        if code:
            result['status']='FAILED'
            return finish(code,'Validation failed. Do not remove or skip existing security/data gates.')
        if source_fingerprint(root)!=before:
            result['status']='FAILED'
            return finish(4,'Build inputs changed during validation. Outputs are not accepted as evidence for a single snapshot.')
    for variant in ('debug','benchmark'):
        relative=f'apps/search/app/build/outputs/apk/{variant}/app-{variant}.apk'
        path=root/relative
        if not path.is_file():
            result['status']='FAILED'
            return finish(3,f'Expected artifact missing: {relative}')
        data=path.read_bytes()
        result['artifacts'].append({'variant':variant,'path':relative,'bytes':len(data),'sha256':hashlib.sha256(data).hexdigest()})
    result['status']='LOCAL_BUILD_PASS'
    return finish(0,'Local build only; not production signing, certificate verification, installation, upgrade or device acceptance. Benchmark is debug-signed.')

if __name__=='__main__':raise SystemExit(main())

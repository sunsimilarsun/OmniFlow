#!/usr/bin/env python3
"""Repeat exact-source JVM validation using locally supplied official dependencies.

This does NOT invoke Android Gradle, DEX, APK assembly, installation or GitHub Actions.
Windows delivery uses scripts/build_media_standalone.ps1 and Gradle instead.
--compiler-jars: Kotlin 2.3.0 compiler/stdlib, JUnit4, Hamcrest, org.json, OkHttp/Okio jars
--api-jars: Android 36 android.jar and actual Media3 1.9.4 classes + AndroidX dependency jars
--robolectric-jars: Robolectric 4.14.1 runtime deps and android-all-instrumented 15 i7
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import threading
from fixture_server import Evidence, MediaServer


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compiler-jars', type=Path, required=True)
    parser.add_argument('--api-jars', type=Path, required=True)
    parser.add_argument('--robolectric-jars', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--fixtures', type=Path, help='Generated MP4/HLS/DASH directory; enables HTTP integration')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    project = root / 'apps/media'
    args.output.mkdir(parents=True, exist_ok=True)
    names = [line.strip() for line in (project / 'native-sources.txt').read_text(encoding='utf-8').splitlines()
             if line.strip() and not line.startswith('#')]
    production = [root / 'native/android' / name for name in names]
    production += sorted((project / 'app/src/main/java').rglob('*.kt'))
    gradle = (project / 'app/build.gradle.kts').read_text(encoding='utf-8')
    native_test_block = gradle.split('val pureTests = listOf(', 1)[1].split('\n)', 1)[0]
    native_tests = [root / 'native/android/test' / name for name in re.findall(r'"([^"]+\.kt)"', native_test_block)]
    tests = native_tests + sorted((project / 'app/src/test/java').rglob('*.kt'))
    compiler = sorted(args.compiler_jars.glob('*.jar'))
    api = sorted(args.api_jars.glob('*.jar'))
    robo = [p for p in sorted(args.robolectric_jars.glob('*.jar')) if not p.name.startswith('android-all')]
    runtime_jvm = [p for p in compiler if p.name.startswith(('kotlin-stdlib-', 'okhttp-', 'okio-', 'json-'))]
    cp = os.pathsep.join(str(p.resolve()) for p in api + runtime_jvm + robo)
    classes = args.output / 'classes'
    command = ['java', '-Dfile.encoding=UTF-8', '-cp', os.pathsep.join(str(p.resolve()) for p in compiler),
               'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect', '-jvm-target', '17',
               '-classpath', cp, '-d', str(classes), *map(str, production + tests)]
    result = subprocess.run(command, text=True, capture_output=True, encoding='utf-8')
    (args.output / 'compiler.log').write_text(result.stdout + result.stderr, encoding='utf-8')
    evidence = {'scope': 'Exact-source JVM/API and Robolectric byte-plane validation; not APK or device validation',
                'sourceSha256': {str(p.relative_to(root)): hashlib.sha256(p.read_bytes()).hexdigest() for p in production + tests},
                'compileExit': result.returncode}
    if result.returncode:
        print(result.stdout + result.stderr)
    else:
        classes_to_run = []
        for path in tests:
            text = path.read_text(encoding='utf-8')
            if '@Test' not in text:
                continue
            package = re.search(r'^package\s+(\S+)', text, re.M).group(1)
            class_name = re.search(r'\bclass\s+(\w+Test)\b', text).group(1)
            classes_to_run.append(package + '.' + class_name)
        # Robolectric brings its matching Guava; do not load two Guava variants.
        runtime_api = [p for p in api if p.name not in ('guava.jar', 'listenablefuture.jar')]
        runtime_cp = os.pathsep.join(map(str, [classes, *runtime_jvm, *robo, *runtime_api]))
        command = ['java', '--add-opens=java.base/java.io=ALL-UNNAMED', '-Dfile.encoding=UTF-8', '-Drobolectric.offline=true', '-Drobolectric.dependency.dir=' + str(args.robolectric_jars.resolve()),
                   '-Domniflow.media.evidence=' + str((args.output / 'cache-byte-plane.json').resolve()),
                   '-cp', runtime_cp, 'org.junit.runner.JUnitCore', *classes_to_run]
        server = None
        if args.fixtures:
            server = MediaServer(('127.0.0.1', 0), args.fixtures, Evidence())
            threading.Thread(target=server.serve_forever, daemon=True).start()
            command.insert(1, '-Domniflow.media.fixtureUrl=http://127.0.0.1:' + str(server.server_port))
        try:
            result = subprocess.run(command, text=True, capture_output=True, encoding='utf-8')
        finally:
            if server:
                server.shutdown()
                server.server_close()
                (args.output / 'fixture-http-stats.json').write_text(json.dumps(server.evidence.summary(), indent=2) + '\n', encoding='utf-8')
        (args.output / 'junit.log').write_text(result.stdout + result.stderr, encoding='utf-8')
        evidence.update(testExit=result.returncode, testClasses=classes_to_run)
        print(result.stdout + result.stderr)
    (args.output / 'evidence.json').write_text(json.dumps(evidence, indent=2) + '\n', encoding='utf-8')
    return result.returncode


if __name__ == '__main__':
    raise SystemExit(main())

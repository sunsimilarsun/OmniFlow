"""Compile the actual Browser AAR and its private HTTP dependencies to a signed-ZIP input.

Core ABI/classes must remain outside this DEX. This tool emits an unsigned bundle;
the build script signs it with the same local debug key as Core.
"""
import argparse
from pathlib import Path
import subprocess
import tempfile
import zipfile
from zip_probe_bundle import build
from verify_module_artifact import dex_class_definitions

def package(feature, core, dependencies, android_jar, d8, output, version):
    with tempfile.TemporaryDirectory(prefix='omniflow-browser-dex-') as temp:
        work = Path(temp)
        for name, source in [('browser', feature), ('core', core)]:
            with zipfile.ZipFile(source) as aar:
                (work / (name + '.jar')).write_bytes(aar.read('classes.jar'))
        jars = sorted(Path(dependencies).glob('*.jar'))
        if not any('okhttp' in p.name for p in jars) or not any('okio' in p.name for p in jars):
            raise ValueError('Browser HTTP dependencies missing')
        dex = work / 'dex'; dex.mkdir()
        compiler = ['java', '-cp', str(d8), 'com.android.tools.r8.D8'] if Path(d8).suffix == '.jar' else [str(d8)]
        subprocess.run([*compiler, '--min-api', '24', '--lib', str(android_jar),
                        '--classpath', str(work/'core.jar'), '--output', str(dex),
                        str(work/'browser.jar'), *map(str,jars)], check=True)
        if [p.name for p in dex.iterdir()] != ['classes.dex']:
            raise ValueError('Browser ZIP ABI v1 requires a single bounded DEX')
        classes = dex_class_definitions((dex/'classes.dex').read_bytes())
        for name in ('BrowserZipEntry','BrowserScreen','BrowserSubscriptionsScreen'):
            assert f'Ldev/omniflow/omniflow/{name};' in classes, name
        for name in ('BrowserHostActivity','HostedBrowserScreen','ZipBrowserEntrypoint','ZipProbeRuntime'):
            assert f'Ldev/omniflow/omniflow/{name};' not in classes, name
        resources = {}
        resource = 'okhttp3/internal/publicsuffix/publicsuffixes.gz'
        for jar in jars:
            with zipfile.ZipFile(jar) as dependency:
                if resource in dependency.namelist(): resources[resource] = dependency.read(resource)
        if not resources: raise ValueError('Missing OkHttp public suffix resource')
        # The typed Media gateway and public host R8 ABI require Core 0.3.4+13.
        # ZIP v1 manifests remain unchanged; only newly built Browser ZIPs require 13.
        return build(dex/'classes.dex', Path(output), version=version, min_core=13, module='browser', resources=resources)

if __name__ == '__main__':
    p=argparse.ArgumentParser(description=__doc__)
    for arg in ('feature','core','dependencies','android-jar','d8','output'):p.add_argument('--'+arg,required=True,type=Path)
    p.add_argument('--version',type=int,default=1)
    a=p.parse_args()
    print(package(a.feature,a.core,a.dependencies,a.android_jar,a.d8,a.output,a.version))

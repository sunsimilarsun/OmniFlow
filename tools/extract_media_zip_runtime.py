"""Extract code from the exact AAR files exported by Gradle's resolved runtime."""
import argparse
import hashlib
import json
from pathlib import Path
import zipfile

def extract(folder):
    records = []
    for aar in sorted(folder.glob('*.aar')):
        if aar.is_symlink():
            raise ValueError('Runtime AAR must not be a symlink')
        with zipfile.ZipFile(aar) as archive:
            members = ['classes.jar'] + sorted(n for n in archive.namelist() if n.startswith('libs/') and n.endswith('.jar'))
            for i, member in enumerate(members):
                data = archive.read(member)
                target = folder / (aar.stem + f'-classes-{i}.jar')
                if target.exists():
                    raise ValueError('Refusing to overwrite runtime JAR')
                target.write_bytes(data)
                records.append({'aar': aar.name, 'aarSha256': hashlib.sha256(aar.read_bytes()).hexdigest(),
                                'member': member, 'jar': target.name, 'sha256': hashlib.sha256(data).hexdigest()})
    (folder / 'aar-extraction.json').write_text(json.dumps(records, indent=2) + '\n', encoding='utf-8')
    print(f'Extracted {len(records)} runtime JARs; Android resources are NOT installed')

if __name__ == '__main__':
    parser = argparse.ArgumentParser()
    parser.add_argument('folder', type=Path)
    extract(parser.parse_args().folder)

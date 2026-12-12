#!/usr/bin/env python3
"""Self-contained HTML build, standard library only. No downloads."""
import base64
import json
from pathlib import Path

BASE = Path(__file__).resolve().parent
SRC = BASE / 'src'


def read(name):
    return (SRC / name).read_text(encoding='utf-8').strip()


def js(value):
    return json.dumps(value, ensure_ascii=False, separators=(',', ':')).replace('</', r'<\/')


def encode(blob):
    return base64.b64encode(blob).decode('ascii')


def build():
    outer = read('shell.html')
    stories = json.loads(read('articles.json'))
    ids = [item['id'] for item in stories]
    assert len(ids) == len(set(ids)) and len(ids) == 6
    pictures = {key: 'data:image/webp;base64,' + encode((SRC / 'plates' / (key+'.webp')).read_bytes()) for key in ids}
    patches = {
        'CSS': read('styles.css'), 'ARTICLES': js(stories), 'PLATES': js(pictures),
        'ICON': encode(read('logo.svg').encode()), 'LOGO': js(read('logo.svg')),
        'ICONS': read('icons.js'), 'CLIP': read('clip.js'), 'STATE': read('state.js'), 'APP': read('app.js')
    }
    for key, value in patches.items():
        marker = '@@' + key + '@@'
        assert outer.count(marker) == 1
        outer = outer.replace(marker, value)
    assert '@@' not in outer
    payload = (outer+'\n').encode()
    for name in ['index.html', 'browser-v2.html']:
        (BASE/name).write_bytes(payload)
    print('index.html = browser-v2.html,', len(payload), 'bytes')


if __name__ == '__main__':
    build()

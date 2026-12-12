"""Build a single portable, offline HTML file using only Python's standard library."""
from base64 import b64encode
from pathlib import Path
import hashlib
import json
import re
ROOT = Path(__file__).resolve().parent
SRC = ROOT / 'src'

def build():
    html = (SRC / 'index.html').read_text('utf-8')
    css = (SRC / 'styles.css').read_text('utf-8')
    art = {p.stem:'data:image/webp;base64,'+b64encode(p.read_bytes()).decode('ascii')
           for p in sorted((SRC / 'art').glob('*.webp'))}
    assert len(art)==6
    html = html.replace('<link rel="stylesheet" href="styles.css">', '<style>\n'+css+'\n</style>')
    for name in ['logic.js', 'icons.js', 'app.js']:
        code=(SRC / name).read_text('utf-8')
        if name=='app.js':
            assert 'const art={}; // EMBED_ARTWORK' in code
            code=code.replace('const art={}; // EMBED_ARTWORK', 'const art='+json.dumps(art,separators=(',',':'))+';')
        assert '</script' not in code.lower()
        html=html.replace('<script src="'+name+'"></script>','<script>\n'+code+'\n</script>')
    # No URL is needed in the built app, including scripts, frames and styles.
    html=html.replace("img-src 'self' data:","img-src data:").replace("-src 'self' 'unsafe-inline'","-src 'unsafe-inline'")
    assert not re.search(r'<script[^>]*src=|<link[^>]*stylesheet|(?:src|href)="https?://',html)
    assert html.count('data:image/webp;base64,')==6
    return html.encode('utf-8')

if __name__=='__main__':
    data=build()
    for name in ('media.html','index.html'):
        (ROOT / name).write_bytes(data)
    print(len(data),'bytes',hashlib.sha256(data).hexdigest())

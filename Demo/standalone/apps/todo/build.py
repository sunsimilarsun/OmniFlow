"""Generate the self-contained demo. Uses only the Python standard library."""
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SRC = ROOT / 'src'
def read(name):
    return (SRC / name).read_text('utf-8').rstrip()

def build():
    html = read('template.html')
    files = {
        '/*__STYLE__*/': read('style.css'),
        '<!--__SCENE__-->': read('landscape.svg'),
        '/*__APP__*/': "'use strict';\n(()=>{\n" + '\n'.join(read(name) for name in ('model.js','icons.js','views.js','dialogs.js','app.js')) + '\n})();',
    }
    for key, value in files.items():
        assert html.count(key) == 1
        html = html.replace(key, value)
    assert html.count('<script>') == html.count('</script>') == 1
    return (html + '\n').encode('utf-8')

if __name__ == '__main__':
    target = ROOT / 'todo.html'
    target.write_bytes(build())
    print(target.name, target.stat().st_size, 'bytes')

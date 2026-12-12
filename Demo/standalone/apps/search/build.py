"""构建可双击离线运行的 Search，同一内容输出到两个入口。"""
from base64 import b64encode
from hashlib import sha256
from pathlib import Path

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src"


def inline(text, marker, value):
    if text.count(marker) != 1:
        raise ValueError(f"模板需要一个 {marker}")
    return text.replace(marker, value)


def build():
    html = (SRC / "index.html").read_text(encoding="utf-8")
    wallpaper = b64encode((SRC / "search-field.png").read_bytes()).decode("ascii")
    css = (SRC / "ui.css").read_text(encoding="utf-8")
    css = inline(css, "url(search-field.png)", f"url(data:image/png;base64,{wallpaper})")
    html = inline(html, "/* INLINE_STYLE */", css)
    for name in ("engine", "management", "icons", "ui"):
        script = (SRC / f"{name}.js").read_text(encoding="utf-8")
        html = inline(html, f"/* INLINE_{name.upper()} */", script.replace("</script", "<\\/script"))
    return html.encode("utf-8")


if __name__ == "__main__":
    data = build()
    for name in ("search.html", "index.html"):
        (ROOT / name).write_bytes(data)
        print(f"{name}  {len(data):,} 字节  SHA-256 {sha256(data).hexdigest()}")

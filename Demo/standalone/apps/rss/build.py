#!/usr/bin/env python3
"""Assemble one local file. All source and assets belong to this directory."""
from pathlib import Path
import hashlib
import re

BASE = Path(__file__).resolve().parent
SRC = BASE / "src"
js = ["content.js", "graphics.js", "model.js", "ui.js", "actions.js"]
template = (SRC / "index.html").read_text(encoding="utf-8")
css = (SRC / "ui.css").read_text(encoding="utf-8")
code = "\n".join(f"\n// {name}\n" + (SRC / name).read_text(encoding="utf-8") for name in js)
assert not re.search(r"</script",code,re.I)
html = template.replace("/* INLINE_CSS */", css).replace("/* INLINE_SCRIPTS */",code)
assert "/* INLINE_" not in html
assert "connect-src 'none'" in html
assert not re.search(r"\b(?:fetch|XMLHttpRequest|WebSocket|sendBeacon|EventSource)\s*\(",code)
file = BASE / "rss.html"
file.write_bytes(html.encode("utf-8"))
print(file.name, file.stat().st_size, hashlib.sha256(file.read_bytes()).hexdigest())

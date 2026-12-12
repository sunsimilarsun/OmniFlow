"""Reproducible offline build. No third-party Python packages required."""
import base64
import hashlib
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src"
sys.dont_write_bytecode = True
sys.path.insert(0, str(SRC))
from landscapes import artwork

def load(name):
    return (SRC / name).read_text("utf-8").strip()

def csp(value):
    return base64.b64encode(hashlib.sha256(value.encode()).digest()).decode()

def build():
    # The downloadable fixture is the exact packaged JSON, not a new clip each time.
    fixture = (ROOT / "fixtures/browser-sample.clip.json").read_bytes().decode("utf-8")
    sample = json.dumps(fixture, ensure_ascii=False).replace("<","\\u003c")
    chunks = ["(function () {","'use strict';","const PRACTICE_JSON = " + sample + ";",
              load("clip.js"),load("core.js"),load("import.js"),load("app.js"),"})();"]
    javascript = "\n".join(chunks)
    style = load("style.css") + "\n" + load("import.css")
    page = load("index.html")
    tokens = {"ICONS": load("icons.svg"), "LANDSCAPES": artwork(), "CSS_HASH": csp(style),
              "JS_HASH": csp(javascript), "JS": javascript, "CSS": style}
    for key, value in tokens.items():
        marker = "{{" + key + "}}"
        assert page.count(marker) == 1
        page = page.replace(marker, value)
    html = ROOT / "notes-v2.html"
    html.write_bytes((page + "\n").encode())
    print(html.name, html.stat().st_size, hashlib.sha256(html.read_bytes()).hexdigest())


if __name__ == "__main__":
    build()

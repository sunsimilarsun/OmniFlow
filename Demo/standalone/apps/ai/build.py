"""Build the double-clickable demo. Uses only Python 3.9+ standard library."""
from pathlib import Path
from hashlib import sha256
from base64 import b64encode
import argparse
import re

BASE = Path(__file__).resolve().parent
SRC = BASE / "src"


def read(name):
    return (SRC / name).read_text(encoding="utf-8").rstrip()


def build():
    script = "\n".join((
        '\n(() => {\n"use strict";',
        read("model.js"),
        read("icons.js"),
        read("app.js"),
        "startDemo();\n})();\n"
    ))
    assert "</script" not in script.lower()
    replacements = {
        "DIGEST": b64encode(sha256(script.encode()).digest()).decode(),
        "STYLE": read("styles.css"),
        "SCRIPT": script,
        **{"ART_" + name.upper(): read(name + ".svg") for name in ("notes", "web", "rss", "empty")}
    }
    html = read("template.html")
    for key, value in replacements.items():
        token = "{{" + key + "}}"
        assert html.count(token) == 1, key
        html = html.replace(token, value)
    assert not re.search(r"\{\{[A-Z_]+\}\}", html)
    assert not re.search(r"""(?:src|href)=["'](?:https?:|//)""", html)
    return (html + "\n").encode("utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--check", action="store_true", help="Compare the entry with a fresh build")
    args = parser.parse_args()
    target = BASE / "ai.html"
    data = build()
    if args.check:
        if target.read_bytes() != data:
            raise SystemExit("ai.html differs from src. Run python3 build.py")
    else:
        target.write_bytes(data)
    print(f"{target.name}  {len(data):,} bytes  sha256 {sha256(data).hexdigest()}")

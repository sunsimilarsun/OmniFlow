"""Rebuild the one-file demo with only the Python standard library."""
from pathlib import Path
from hashlib import sha256
from base64 import b64encode
import argparse
import re

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src"

def read(name):
    return (SRC / name).read_text(encoding="utf-8").strip()

def document():
    script = "(() => {\n'use strict';\n" + "\n\n".join(read(n) for n in (
        "model.js", "store.js", "render.js", "app.js")) + "\n})();"
    if "</script" in script.lower():
        raise ValueError("Inline script contains a closing tag")
    digest = b64encode(sha256(script.encode()).digest()).decode("ascii")
    page = (read("index.html").replace("@@CSS@@", read("ui.css"))
            .replace("@@SCENE@@", read("wetland.svg"))
            .replace("@@HASH@@", digest).replace("@@SCRIPT@@", script)) + "\n"
    if re.search(r"@@[A-Z]+@@", page):
        raise ValueError("Unresolved placeholder")
    return page.encode("utf-8")

if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="verify the current HTML byte for byte")
    args = parser.parse_args()
    target = ROOT / "actions.html"
    data = document()
    if args.check:
        if target.read_bytes() != data:
            raise SystemExit("actions.html does not match src/")
    else:
        target.write_bytes(data)
    print(f"{target.name}: {len(data)} bytes, sha256 {sha256(data).hexdigest()}")

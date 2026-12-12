"""Build the single-file distribution with the standard library, offline."""
from pathlib import Path
import argparse
import hashlib
import re

ROOT = Path(__file__).resolve().parent
SRC = ROOT / "src"
OUTPUT = ROOT / "home.html"


def render():
    text = (SRC / "index.html").read_text("utf-8")
    for item in ("styles.css", "model.js", "icons.js", "art.js", "app.js"):
        token = f"/* INLINE:{item} */"
        assert text.count(token) == 1, item
        body = (SRC / item).read_text("utf-8").rstrip()
        assert not re.search(r"</(?:style|script)\b", body, re.I), item
        text = text.replace(token, body)
    assert "/* INLINE:" not in text
    assert not re.search(r'(?:src|href|action)\s*=\s*["\'](?:https?:)?//', text, re.I)
    return (text.rstrip() + "\n").encode("utf-8")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Check existing output only")
    args = parser.parse_args()
    data = render()
    if args.check:
        if OUTPUT.read_bytes() != data:
            raise SystemExit("home.html differs from src/")
    elif not OUTPUT.exists() or OUTPUT.read_bytes() != data:
        OUTPUT.write_bytes(data)
    print(f"{OUTPUT.name} | {len(data):,} bytes | sha256 {hashlib.sha256(data).hexdigest()}")

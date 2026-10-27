#!/usr/bin/env python3
"""Idempotent, fail-closed registration of a non-exported SAF picker activity."""
import argparse
import os
from pathlib import Path
import tempfile
import xml.etree.ElementTree as ET

NAME = ".content.DocumentsPickerActivity"
XML_NS = "{http://schemas.android.com/apk/res/android}"
DECL = '''        <activity
            android:name=".content.DocumentsPickerActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Translucent.NoTitleBar" />
'''


def plan(text: str) -> str:
    root = ET.fromstring(text)
    app = root.find("application")
    if app is None:
        raise ValueError("Manifest application missing")
    matching = [node for node in app.findall("activity")
                if node.get(XML_NS + "name") == NAME]
    if len(matching) > 1:
        raise ValueError("Duplicate DocumentsPickerActivity")
    if matching:
        node = matching[0]
        if (node.get(XML_NS + "exported") != "false"
                or node.get(XML_NS + "theme")
                    != "@android:style/Theme.Translucent.NoTitleBar"
                or list(node)):
            raise ValueError("Unsafe picker activity; refusing overwrite")
        return text
    if text.count("</application>") != 1:
        raise ValueError("Expected one application closing tag")
    return text.replace("</application>", DECL + "    </application>", 1)


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    before = args.manifest.read_bytes()
    after = plan(before.decode("utf-8-sig")).encode("utf-8")
    if after != before and args.apply:
        staging = None
        try:
            with tempfile.NamedTemporaryFile(
                "wb", dir=args.manifest.parent,
                prefix=".omniflow-documents-", delete=False
            ) as output:
                staging = Path(output.name)
                output.write(after)
                output.flush()
                os.fsync(output.fileno())
            if args.manifest.read_bytes() != before:
                raise ValueError("Manifest changed concurrently")
            os.replace(staging, args.manifest)
            staging = None
        finally:
            if staging is not None:
                staging.unlink(missing_ok=True)
    print({"changed": after != before, "apply": args.apply})


if __name__ == "__main__":
    main()

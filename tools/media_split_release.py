#!/usr/bin/env python3
"""Verify a locally built/signed native Media Split against its matching Core base.

Only aapt/apksigner evidence is accepted; no APK installation or signing occurs.
"""
from __future__ import annotations

import argparse
import json
from pathlib import Path
import sys
from browser_split_release import Refused, create_offer


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--base", required=True, type=Path)
    parser.add_argument("--split", required=True, type=Path)
    parser.add_argument("--aapt", default="aapt")
    parser.add_argument("--apksigner", default="apksigner")
    parser.add_argument("--output", type=Path, help="New local offer file; never overwrite")
    parser.add_argument("--url", help="Verified official release asset URL (optional)")
    args = parser.parse_args(argv)
    try:
        result = create_offer(args.base, args.split, aapt=args.aapt,
            apksigner=args.apksigner, url=args.url, module_id="media",
            split_name="media")
        content = json.dumps(result, indent=2, ensure_ascii=False, sort_keys=True) + "\n"
        if args.output:
            with args.output.open("x", encoding="utf-8") as out:
                out.write(content)
        else:
            print(content, end="")
        return 0
    except (OSError, Refused) as error:
        print("MEDIA_SPLIT_RELEASE_REFUSED: " + str(error), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

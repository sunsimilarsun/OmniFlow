#!/usr/bin/env python3
"""Validate and write a signed-APK module membership asset.

This is a build-time compiler input, not a module installer or a claim that an
APK was built. Profile membership must match source/build inclusion separately.
"""
from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import re
import tempfile


class ProfileRejected(ValueError):
    pass


NAME = re.compile(r"[a-z][a-z0-9_]*\Z")
MAX_BYTES = 64 * 1024


def load_profile(repo: Path, profile: str) -> dict:
    if not NAME.fullmatch(profile):
        raise ProfileRejected("Invalid profile name")
    directory = repo / "modules" / "build_profiles"
    path = directory / (profile + ".json")
    catalog = repo / "modules" / "catalog.json"
    if path.is_symlink() or catalog.is_symlink():
        raise ProfileRejected("Refusing symlinked build descriptors")
    try:
        if path.stat().st_size > MAX_BYTES or catalog.stat().st_size > MAX_BYTES:
            raise ProfileRejected("Oversized build descriptor")
        obj = json.loads(path.read_text(encoding="utf-8"))
        registry = json.loads(catalog.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError) as exc:
        raise ProfileRejected("Missing or unreadable module descriptor") from exc
    if (not isinstance(obj, dict) or obj.get("schemaVersion") != 1 or
            obj.get("profile") != profile or
            registry.get("schemaVersion") != 1):
        raise ProfileRejected("Incompatible profile descriptor")
    ids = obj.get("installedModules")
    registered = registry.get("modules")
    if (not isinstance(ids, list) or
            not isinstance(registered, list) or
            any(not isinstance(module, dict) or
                not isinstance(module.get("id"), str) for module in registered)):
        raise ProfileRejected("Malformed module registry")
    known = {module["id"] for module in registered}
    if len(known) != len(registered):
        raise ProfileRejected("Duplicate module registration")
    if (any(not isinstance(value, str) or value not in known for value in ids)
            or len(ids) != len(set(ids))):
        raise ProfileRejected("Unknown or duplicate installed module")
    if profile == "core" and ids:
        raise ProfileRejected("Core-only profile must not include optional modules")
    if profile == "full" and set(ids) != known:
        raise ProfileRejected("Full profile must include every built-in module")
    return {"schemaVersion": 1, "profile": profile, "installedModules": ids}


def write_asset(target: Path, profile: dict) -> None:
    target.parent.mkdir(parents=True, exist_ok=True)
    if target.is_symlink() or (target.exists() and not target.is_file()):
        raise ProfileRejected("Unsafe module profile output")
    encoded = (json.dumps(profile, sort_keys=True, separators=(",", ":")) +
               "\n").encode("utf-8")
    if len(encoded) > MAX_BYTES:
        raise ProfileRejected("Oversized generated module profile")
    if target.is_file() and target.read_bytes() == encoded:
        return
    temporary: Path | None = None
    try:
        with tempfile.NamedTemporaryFile(
            "wb", dir=target.parent, prefix=".module-profile-", delete=False
        ) as stream:
            temporary = Path(stream.name)
            stream.write(encoded)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, target)
        temporary = None
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--repo", type=Path, required=True)
    parser.add_argument("--profile", required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        profile = load_profile(args.repo.resolve(), args.profile)
        write_asset(args.output, profile)
        print("MODULE_PROFILE: " + profile["profile"] +
              " / " + str(len(profile["installedModules"])) + " built-in features")
        return 0
    except (ProfileRejected, OSError) as exc:
        print("MODULE_PROFILE_REFUSED: " + str(exc))
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

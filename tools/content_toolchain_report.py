#!/usr/bin/env python3
"""Read generated Host declarations without executing Gradle or exposing local secrets.

This is an inventory, not a compatibility verdict or a dependency installer.
Unknown/catalog/delegated values remain unknown. No SDK or dependency is upgraded.
"""
from __future__ import annotations
import argparse
import hashlib
import json
from pathlib import Path
import re
import sys

FILES = (
    "android/settings.gradle.kts", "android/settings.gradle",
    "android/build.gradle.kts", "android/build.gradle",
    "android/app/build.gradle.kts", "android/app/build.gradle",
    "android/gradle/wrapper/gradle-wrapper.properties",
    "android/gradle/libs.versions.toml",
)
PLUGINS = {"agp": "com.android.application", "kotlin": "org.jetbrains.kotlin.android", "ksp": "com.google.devtools.ksp"}
VERSION = r"[0-9]+(?:\.[0-9]+)+(?:[-.][A-Za-z0-9]+)*"


def declaration(values):
    values = sorted(set(values))
    return {"status": "literal" if len(values) == 1 else "ambiguous" if values else "unresolved",
            "values": values}


def inspect_host(project: Path) -> dict:
    project = project.absolute()
    files = {}
    texts = {}
    for relative in FILES:
        p = project
        for component in relative.split("/"):
            p /= component
            if p.is_symlink() or getattr(p, "is_junction", lambda: False)():
                raise ValueError("Linked Host declaration refused: " + relative)
        if not p.exists():
            continue
        if not p.is_file() or p.stat().st_size > 1024 * 1024:
            raise ValueError("Unsupported Host declaration: " + relative)
        raw = p.read_bytes()
        files[relative] = {"bytes": len(raw), "sha256": hashlib.sha256(raw).hexdigest()}
        texts[relative] = raw.decode("utf-8-sig")
    gradle = "\n".join(v for k, v in texts.items() if k.endswith((".gradle.kts", ".gradle")))
    gradle = re.sub(r"/\*.*?\*/", "", gradle, flags=re.S)
    gradle = "\n".join(line for line in gradle.splitlines() if not line.lstrip().startswith("//"))
    plugins = {}
    for name, plugin in PLUGINS.items():
        pattern = r'''(?m)^\s*id\s*(?:\(\s*)?["']''' + re.escape(plugin) + r'''["']\s*\)?\s+version\s+["'](''' + VERSION + r''')["']'''
        plugins[name] = declaration(re.findall(pattern, gradle))
    wrapper = texts.get(FILES[-2], "")
    wrapper = "\n".join(line for line in wrapper.splitlines() if line.lstrip().startswith("distributionUrl="))
    gradle_version = declaration(re.findall(r"gradle-(" + VERSION + r")-(?:bin|all)\.zip(?:\s|$|[?#])", wrapper))
    room = declaration(re.findall(r'''["']androidx\.room:room-(?:runtime|ktx|compiler):(''' + VERSION + r''')["']''', gradle))
    sdk = {name: declaration(re.findall(r"(?m)^\s*" + name + r"(?:Version)?\s*(?:=\s*)?(\d+)\s*$", gradle))
           for name in ("compileSdk", "minSdk", "targetSdk")}
    return {"schema_version": 1, "kind": "static_host_declaration_inventory", "files": files,
            "plugins": plugins, "gradle_wrapper": gradle_version, "sdk_literals": sdk,
            "room_literals": room, "jdk_runtime": "not_probed", "flutter_runtime": "not_probed",
            "dependency_selection": "NOT_SELECTED", "android_build_verified": False,
            "next_gate": "Verify runtime toolchain, pin compatible Room/KSP, then compile an empty Room database",
            "limitations": ["Version catalogs, variables and Flutter-delegated SDK values are unresolved",
                            "No local.properties, environment values, signing files or file contents are exported",
                            "Literal declarations do not prove installed versions or compatibility"]}


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, default=Path(__file__).resolve().parents[1])
    args = parser.parse_args()
    try:
        print(json.dumps(inspect_host(args.project), ensure_ascii=False, indent=2))
        return 0
    except (ValueError, OSError, UnicodeError) as exc:
        print("REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

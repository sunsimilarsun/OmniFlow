#!/usr/bin/env python3
"""Audit OmniFlow source ownership before extracting optional Android splits.

This is an inventory and dependency analyzer, NOT a Split APK compiler.
No sources are moved, deleted, or silently left out of the current APK.
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path, PurePosixPath
import posixpath
import re
import sys


class BoundaryError(ValueError):
    pass


MODULE_ID = re.compile(r"[a-z][a-z0-9_]*\Z")
DART_IMPORT = re.compile(r"^\s*(?:import|export)\s+['\"]([^'\"]+)['\"]", re.MULTILINE)
IGNORED_ANDROID = "/test/"

# Kotlin source reference scanning is intentionally heuristic. In particular,
# optional component names may appear as allowlisted Class.forName strings;
# those are NOT compile-time dependencies and must not block Core-only builds.
KOTLIN_NONCODE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|'
    r"'(?:\\.|[^'\\])*'|//[^\n]*|/\*[\s\S]*?\*/"
)


def kotlin_code_tokens(raw: str) -> set[str]:
    no_literals = KOTLIN_NONCODE.sub(lambda m: " " * len(m.group(0)), raw)
    return set(re.findall(r"\b[A-Z][A-Za-z0-9_]{4,}\b", no_literals))




def production_paths(root: Path) -> set[str]:
    native = {p.relative_to(root).as_posix()
              for p in (root / "native/android").rglob("*.kt")
              if IGNORED_ANDROID not in p.relative_to(root).as_posix()}
    dart = {p.relative_to(root).as_posix()
            for p in (root / "lib/src").rglob("*.dart")}
    dart.update(p.relative_to(root).as_posix()
                for p in (root / "lib").glob("*.dart"))
    return native | dart


def _safe_source(path: str) -> bool:
    parts = PurePosixPath(path).parts
    return ((len(parts) == 2 and parts[0] == "lib" and path.endswith(".dart")) or
            (path.startswith("lib/src/") and path.endswith(".dart")) or
            (path.startswith("native/android/") and path.endswith(".kt") and
             IGNORED_ANDROID not in path)) and ".." not in parts and "\\" not in path


def load(root: Path) -> tuple[dict, dict[str, str]]:
    try:
        catalog = json.loads((root / "modules/catalog.json").read_text(encoding="utf-8"))
        owned = json.loads((root / "modules/source_owners.json").read_text(encoding="utf-8"))
    except (OSError, ValueError, TypeError) as e:
        raise BoundaryError("Invalid module catalog or ownership JSON") from e
    if catalog.get("schemaVersion") != 1 or owned.get("schemaVersion") != 1:
        raise BoundaryError("Unsupported module schema")
    if catalog.get("core", {}).get("id") != "core":
        raise BoundaryError("Core contract missing")
    defs = catalog.get("modules")
    if not isinstance(defs, list):
        raise BoundaryError("Module entries must be a list")
    ids = ["core"]
    used_capabilities: set[str] = set()
    for m in [catalog["core"], *defs]:
        if not isinstance(m, dict) or not isinstance(m.get("id"), str):
            raise BoundaryError("Invalid module descriptor")
        mid = m["id"]
        if not MODULE_ID.fullmatch(mid) or (m is not catalog["core"] and mid == "core") or mid in ids[1:]:
            raise BoundaryError("Invalid or duplicate module ID")
        if mid != "core":
            ids.append(mid)
        capabilities = m.get("capabilities")
        if not isinstance(capabilities, list) or any(
            not isinstance(c, str) or not re.fullmatch(r"[a-z][a-z0-9_.]*", c)
            for c in capabilities
        ):
            raise BoundaryError("Invalid capability descriptor")
        for cap in capabilities:
            if cap in used_capabilities:
                raise BoundaryError("Capability has more than one owner: " + cap)
            used_capabilities.add(cap)
    known = set(ids)
    for m in defs:
        mid = m["id"]
        required = m.get("required", [])
        optional = m.get("optional", [])
        if (not isinstance(required, list) or not isinstance(optional, list) or
            any(not isinstance(x, str) for x in [*required, *optional])):
            raise BoundaryError("Invalid module dependency list")
        if (len(set(required)) != len(required) or
            len(set(optional)) != len(optional) or
            mid in required or mid in optional or
            set(required) & set(optional) or
            (set(required) | set(optional)) - known):
            raise BoundaryError("Invalid or conflicting dependencies for " + mid)
    graph = {m["id"]: set(m.get("required", [])) - {"core"} for m in defs}
    visiting: set[str] = set()
    visited: set[str] = set()

    def visit(module: str) -> None:
        if module in visiting:
            raise BoundaryError("Required module dependency cycle")
        if module in visited:
            return
        visiting.add(module)
        for other in graph[module]:
            visit(other)
        visiting.remove(module)
        visited.add(module)

    for module in graph:
        visit(module)

    files = owned.get("sources")
    if not isinstance(files, dict):
        raise BoundaryError("Ownership sources must be an object")
    for name, module in files.items():
        if (not isinstance(name, str) or not _safe_source(name) or
            module not in (known | {"full_shell"})):
            raise BoundaryError("Invalid source owner: " + str(name))
        path = root / name
        if path.is_symlink() or not path.is_file():
            raise BoundaryError("Missing or symlinked production source: " + name)
    actual = production_paths(root)
    expected = set(files)
    if actual != expected:
        missing = sorted(actual - expected)
        extra = sorted(expected - actual)
        raise BoundaryError("Unowned or retired production source: missing=" +
                            repr(missing[:12]) + ", stale=" + repr(extra[:12]))
    return catalog, files


def _dart_target(source: str, uri: str) -> str | None:
    if uri.startswith("package:omniflow/"):
        return "lib/" + uri[len("package:omniflow/"):]
    if uri.startswith("./") or uri.startswith("../") or "/" in uri and ":" not in uri:
        return posixpath.normpath(posixpath.join(posixpath.dirname(source), uri))
    if uri.endswith(".dart") and ":" not in uri:
        return posixpath.normpath(posixpath.join(posixpath.dirname(source), uri))
    return None


KOTLIN_TOP_LEVEL_DECL = re.compile(
    r"(?m)^(?:(?:internal|public|private|protected|data|sealed|enum|"
    r"annotation|value|open|abstract|final|expect|actual|inline|fun)\s+)*"
    r"(?:class|object|interface|typealias)\s+([A-Z][A-Za-z0-9_]*)\b"
)


def kotlin_top_level_symbols(raw: str) -> set[str]:
    code = KOTLIN_NONCODE.sub(lambda m: " " * len(m.group(0)), raw)
    return set(KOTLIN_TOP_LEVEL_DECL.findall(code))


def dependencies(root: Path, owners: dict[str, str]) -> list[dict]:
    """Static candidates, not proof of a runtime call or a build failure."""
    edges: dict[tuple[str, str], list[str]] = defaultdict(list)
    native = {name: owner for name, owner in owners.items()
              if name.startswith("native/android/")}
    names: dict[str, list[tuple[str, str]]] = defaultdict(list)
    for name, owner in native.items():
        raw = (root / name).read_text(encoding="utf-8")
        # A Kotlin file can define multiple top-level classes. Filename-only
        # indexing misses code that imports DocumentsFailure from another file.
        for symbol in {Path(name).stem, *kotlin_top_level_symbols(raw)}:
            if any(previous_owner != owner for _, previous_owner in names[symbol]):
                # Signed modules are compiled and loaded in separate namespaces.
                # Their one contract entry intentionally has the same binary name;
                # it must never be resolved as a dependency of another owner.
                entry = symbol == "HostedModuleEntry" and owner not in {"core", "full_shell"}
                entry = entry and re.search(r"(?m)^package dev\.omniflow\.modules\s*$", raw)
                entry = entry and all(previous_owner not in {"core", "full_shell"} and
                    re.search(r"(?m)^package dev\.omniflow\.modules\s*$",
                              (root / previous).read_text(encoding="utf-8"))
                    for previous, previous_owner in names[symbol])
                if not entry:
                    raise BoundaryError("Ambiguous Kotlin top-level symbol: " + symbol)
            names[symbol].append((name, owner))
    for path, owner in owners.items():
        code = (root / path).read_text(encoding="utf-8")
        if path.endswith(".kt"):
            # Tokens are only a heuristic; docs/comments can create false positives.
            token_set = kotlin_code_tokens(code)
            for symbol in token_set & names.keys():
                candidates = names[symbol]
                if any(target_owner == owner for _, target_owner in candidates):
                    continue
                for target, target_owner in candidates:
                    detail = path + " -> " + target
                    key = (owner, target_owner)
                    if detail not in edges[key] and len(edges[key]) < 8:
                        edges[key].append(detail)
        elif path.endswith(".dart"):
            for uri in DART_IMPORT.findall(code):
                target = _dart_target(path, uri)
                if target in owners and owners[target] != owner:
                    detail = path + " -> " + target
                    key = (owner, owners[target])
                    if detail not in edges[key] and len(edges[key]) < 8:
                        edges[key].append(detail)
    return [{"from": a, "to": b, "examples": sorted(examples)}
            for (a, b), examples in sorted(edges.items())]


def report(root: Path, catalog: dict, owners: dict[str, str],
           selected: set[str] | None = None) -> dict:
    counts = dict(sorted(Counter(owners.values()).items()))
    edges = dependencies(root, owners)
    known = {"core", "full_shell"} | {m["id"] for m in catalog["modules"]}
    if selected is not None:
        if selected == {"full"}:
            selected = known
        else:
            if selected - known:
                raise BoundaryError("Unknown build profile modules: " +
                                    repr(sorted(selected - known)))
            selected = selected | {"core"}
    blocked = [item for item in edges
               if selected is not None and item["from"] in selected and item["to"] not in selected]
    return {
        "schemaVersion": 1,
        "featureCount": len(catalog["modules"]),
        "sourceCount": len(owners),
        "sourceCounts": counts,
        "selectedModules": sorted(selected) if selected is not None else None,
        "directReferenceCandidates": edges,
        "sourceProfileBlockers": blocked,
        "splitApkBuilt": False,
        "warning": "Source ownership alone is not a Gradle/Flutter compile boundary.",
    }


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[1])
    parser.add_argument("--report", action="store_true", help="Show cross-module reference candidates")
    parser.add_argument("--profile", help="Comma-separated modules, e.g. core,browser")
    parser.add_argument("--require-isolated", action="store_true",
                        help="Fail if selected modules directly reference omitted owners")
    args = parser.parse_args(argv)
    try:
        catalog, owners = load(args.root.resolve())
        selected = None
        if args.profile is not None:
            selected = set(args.profile.split(","))
            if not selected or "" in selected:
                raise BoundaryError("Invalid empty profile")
        if args.report or args.profile:
            payload = report(args.root.resolve(), catalog, owners, selected)
            print(json.dumps(payload, indent=2, ensure_ascii=False))
            if args.require_isolated and payload["sourceProfileBlockers"]:
                return 3
        else:
            print("Module ownership verified: " + str(len(owners)) +
                  " sources, " + str(len(catalog["modules"])) + " optional modules")
        return 0
    except BoundaryError as exc:
        print("MODULE_BOUNDARY_REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

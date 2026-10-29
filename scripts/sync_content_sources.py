#!/usr/bin/env python3
"""Synchronize only content Kotlin sources into an existing generated Android Host.

Default: read-only plan. --apply: individually atomic copies, then ownership ledger.
--check: exit 3 for drift. No dependency edits, database initialization or deletion.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import stat
import sys
import tempfile
from contextlib import contextmanager

PACKAGE = "dev.omniflow.omniflow.content"
MAIN = "app/src/main/kotlin/dev/omniflow/omniflow/content/"
TEST = "app/src/test/kotlin/dev/omniflow/omniflow/content/"
TEST_FILES = (
    "FreshNotesBackupArchiveTest.kt",
    "WorkspaceGroupArchiveTest.kt",
    "WorkspaceGroupProtocolTest.kt",
    "WorkspaceGroupPolicyTest.kt",
    "ContentContractChecks.kt",
    "ContentContractTest.kt",
    "ContentSharePayloadTest.kt",
    "DocumentsWorkspaceRecoveryTest.kt",
    "OpenFileRevisionPolicyTest.kt",
    "OpenNoteMarkdownTest.kt",
    "OpenNoteMigrationPolicyTest.kt",
    "OpenNotePortableReaderTest.kt",
    "OpenNoteAttestationTest.kt",
    "OpenNoteCommitChainTest.kt",
    "OpenNoteCatalogPolicyTest.kt",
    "OpenNotePrimaryChainTest.kt",
    "S01LegacyNoteAuditManifestTest.kt",
    "S01LegacyNoteAuditTest.kt",
    "S01LegacyNoteBatchReconciliationTest.kt",
    "S01LegacyNoteContinuityCodecTest.kt",
    "S01LegacyNoteStagingPreflightTest.kt",
    "S01WorkspaceReceiptVerifierTest.kt",
    "S02CompleteRecordCodecTest.kt",
    "S02OpenContentCodecTest.kt",
    "S02SourceRecheckGateTest.kt",
    "S02WorkspacePortWireTest.kt",
)
LEDGER = ".omniflow/content-sources-v1.json"
MAX_FILE = 2 * 1024 * 1024
MAX_TOTAL = 16 * 1024 * 1024
MAX_FILES = 256

# Generated code only. These former Room/ContentBridge owners were removed
# from the new product. Never prune an unknown file or any SAF user document.
# An existing generated copy is removed only if its bytes match the tracked
# ownership ledger SHA, and only under the worker lock.
RETIRED_GENERATED = frozenset(
    MAIN + filename for filename in (
        "ContentBridge.kt", "ContentDao.kt", "ContentDatabase.kt",
        "ContentEntities.kt", "ContentRepository.kt", "LegacyDataBoundary.kt",
        "S01LegacyNoteRoomSnapshot.kt", "S02LegacyRoomSnapshot.kt",
    )
) | frozenset(
    TEST + filename for filename in (
        "WorkspaceGroupIoTest.kt", "ContentRepositoryRoomTest.kt",
        "S01LegacyNoteRoomSnapshotTest.kt", "S02LegacyRoomSnapshotTest.kt",
    )
)


class Refused(ValueError):
    pass


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def linked(path: Path) -> bool:
    if path.is_symlink():
        return True
    try:
        # Also catches NTFS junctions on Python versions without Path.is_junction().
        return bool(getattr(path.lstat(), "st_file_attributes", 0) & 0x400)
    except FileNotFoundError:
        return False


def guarded(root: Path, relative: str) -> Path:
    """Reject escaping paths, symlinks and Windows junctions without resolving them."""
    parts = PurePosixPath(relative)
    if (not relative or parts.is_absolute() or "\\" in relative or ":" in relative
            or any(p in ("", ".", "..") for p in relative.split("/"))):
        raise Refused("Unsafe relative path")
    path = root
    for part in parts.parts:
        path /= part
        if linked(path):
            raise Refused("Linked path refused: " + relative)
        if path.exists() and not (path.is_dir() or path.is_file()):
            raise Refused("Special file refused: " + relative)
    return path


def read_regular(path: Path) -> bytes:
    if not path.is_file() or path.stat().st_nlink != 1:
        raise Refused("Expected an unlinked regular file: " + path.name)
    if path.stat().st_size > MAX_FILE:
        raise Refused("File too large: " + path.name)
    data = path.read_bytes()
    if len(data) > MAX_FILE:
        raise Refused("File grew beyond limit: " + path.name)
    return data


def unique_object(pairs):
    out = {}
    for key, value in pairs:
        if key in out:
            raise Refused("Duplicate JSON key")
        out[key] = value
    return out


def owned_path(path: str) -> bool:
    if not isinstance(path, str) or not path.endswith(".kt"):
        return False
    return any(path.startswith(prefix) and len(path) > len(prefix) for prefix in (MAIN, TEST))


def load_ledger(host: Path) -> dict[str, str]:
    path = guarded(host, LEDGER)
    if not path.exists():
        return {}
    data = json.loads(read_regular(path).decode("utf-8"), object_pairs_hook=unique_object)
    if (not isinstance(data, dict) or set(data) != {"schema_version", "files"}
            or type(data["schema_version"]) is not int or data["schema_version"] != 1
            or not isinstance(data["files"], dict) or len(data["files"]) > MAX_FILES):
        raise Refused("Unsupported or malformed ownership ledger")
    for name, sha in data["files"].items():
        guarded(host, name)
        if not owned_path(name) or not isinstance(sha, str) or not re.fullmatch(r"[0-9a-f]{64}", sha):
            raise Refused("Invalid ownership entry")
    return data["files"]


def sources(project: Path) -> dict[str, bytes]:
    root = guarded(project, "native/android/content")
    if not root.is_dir():
        raise Refused("Missing content source directory")
    found: dict[str, bytes] = {}
    seen: set[str] = set()
    total = 0

    def add(path: Path, target: str, suffix: str) -> None:
        nonlocal total
        if target.casefold() in seen:
            raise Refused("Case-insensitive target collision: " + target)
        data = read_regular(path)
        text = data.decode("utf-8-sig")
        declarations = re.findall(r"(?m)^\s*package\s+([A-Za-z_][\w.]*)\s*;?\s*$", text)
        expected = PACKAGE + ("." + suffix if suffix else "")
        if declarations != [expected]:
            raise Refused("Package/path mismatch: " + path.name)
        total += len(data)
        if total > MAX_TOTAL or len(found) >= MAX_FILES:
            raise Refused("Source budget exceeded")
        seen.add(target.casefold())
        found[target] = data

    for directory, dirs, names in os.walk(root, followlinks=False):
        dirs.sort()
        for name in dirs + sorted(names):
            path = Path(directory) / name
            rel = path.relative_to(project).as_posix()
            guarded(project, rel)
        for name in sorted(names):
            if name.endswith(".java"):
                raise Refused("Java source requires an explicit source-map change: " + name)
            if not name.endswith(".kt"):
                continue
            path = Path(directory) / name
            rel = path.relative_to(root)
            if any(p.lower() in ("schema", "test", "androidtest", "build") for p in rel.parts[:-1]):
                raise Refused("Kotlin found in a non-production subtree: " + rel.as_posix())
            if name.endswith(("Test.kt", "Checks.kt")):
                raise Refused("Test-like source in production subtree: " + name)
            suffix = ".".join(rel.parts[:-1])
            if suffix and any(not re.fullmatch(r"[A-Za-z_][A-Za-z0-9_]*", p) for p in rel.parts[:-1]):
                raise Refused("Unsupported package directory")
            add(path, MAIN + rel.as_posix(), suffix)
    if not found:
        raise Refused("Empty content production sources")
    for name in TEST_FILES:
        add(guarded(project, "native/android/test/" + name), TEST + name, "")
    return found


def plan(project: Path):
    project = project.absolute()
    if linked(project):
        raise Refused("Project root must not be a link")
    host = guarded(project, "android")
    if not guarded(host, "app/src/main").is_dir():
        raise Refused("Generate the Android Host first")
    desired = sources(project)
    previous = load_ledger(host)
    removed = set(previous) - set(desired)
    if removed - RETIRED_GENERATED:
        raise Refused("Unknown owned source removed or renamed; review before continuing")
    retired = []
    for name in sorted(removed):
        target = guarded(host, name)
        if target.exists():
            if digest(read_regular(target)) != previous[name]:
                raise Refused("Modified retired generated source preserved: " + name)
            retired.append((name, previous[name]))
    # Detect earlier manual flat copies which would compile the same test twice.
    for name in TEST_FILES:
        flat = guarded(host, TEST.removesuffix("content/") + name)
        if flat.exists():
            raise Refused("Flat duplicate content test must be reviewed: " + name)
    for prefix in (MAIN, TEST):
        target_root = guarded(host, prefix.rstrip("/"))
        if target_root.exists():
            for directory, dirs, names in os.walk(target_root, followlinks=False):
                for name in dirs + names:
                    rel = (Path(directory) / name).relative_to(host).as_posix()
                    guarded(host, rel)
                    if name.endswith((".kt", ".java")) and rel not in desired and rel not in removed:
                        raise Refused("Unmanaged compiled file in content output: " + rel)
    rows = []
    for name, content in sorted(desired.items()):
        target = guarded(host, name)
        old = read_regular(target) if target.exists() else None
        current = digest(old) if old is not None else None
        want = digest(content)
        if current not in (None, want, previous.get(name)):
            raise Refused("Local generated-source modification preserved: " + name)
        rows.append((name, content, current, "unchanged" if current == want else "copy"))
    ledger = {"schema_version": 1, "files": {name: digest(data) for name, data in sorted(desired.items())}}
    needs_ledger = previous != ledger["files"] or not guarded(host, LEDGER).exists()
    return host, rows, ledger, needs_ledger, retired


def retire_owned_file(root: Path, relative: str, expected_sha: str) -> None:
    target = guarded(root, relative)
    if not target.exists():
        return  # Interrupted previous attempt; ledger update is still pending.
    if digest(read_regular(target)) != expected_sha:
        raise Refused("Retired file changed before removal: " + relative)
    target.unlink()


def atomic_write(root: Path, relative: str, content: bytes, expected: str | None) -> None:
    target = guarded(root, relative)
    target.parent.mkdir(parents=True, exist_ok=True)
    guarded(root, relative)
    temp = None
    try:
        with tempfile.NamedTemporaryFile("wb", prefix=".omniflow-sync-", dir=target.parent, delete=False) as stream:
            temp = Path(stream.name)
            stream.write(content)
            stream.flush()
            os.fsync(stream.fileno())
        actual = digest(read_regular(target)) if target.exists() else None
        if actual != expected:
            raise Refused("Target changed during synchronization: " + relative)
        os.chmod(temp, stat.S_IMODE(target.stat().st_mode) if target.exists() else 0o644)
        os.replace(temp, target)
        temp = None
    finally:
        if temp is not None:
            temp.unlink(missing_ok=True)


@contextmanager
def writer_lock(project: Path):
    host = guarded(project, "android")
    metadata = guarded(host, ".omniflow")
    metadata.mkdir(exist_ok=True)
    lock = guarded(host, ".omniflow/content-sync.lock")
    try:
        with lock.open("xb") as stream:
            stream.write(str(os.getpid()).encode("ascii"))
    except FileExistsError as exc:
        raise Refused("Another sync may be active; inspect the lock, do not auto-delete it") from exc
    try:
        yield
    finally:
        lock.unlink()


def synchronize(project: Path, apply: bool = False) -> dict:
    def run():
        host, rows, ledger, needs_ledger, retired = plan(project)
        changes = [name for name, _, _, status in rows if status == "copy"]
        if apply:
            # All retired paths are preflighted against the ownership ledger.
            # Never delete a user's file, a foreign generated source or an edit.
            for name, expected in retired:
                retire_owned_file(host, name, expected)
            for name, content, before, status in rows:
                if status == "copy":
                    atomic_write(host, name, content, before)
            if needs_ledger:
                path = guarded(host, LEDGER)
                before = digest(read_regular(path)) if path.exists() else None
                atomic_write(host, LEDGER, (json.dumps(ledger, indent=2) + "\n").encode(), before)
        return {"schema_version": 1, "mode": "apply" if apply else "plan", "source_count": len(rows),
                "changed_paths": changes, "retired_paths": [p for p, _ in retired],
                "ledger_update": needs_ledger,
                "in_sync": apply or (not changes and not retired and not needs_ledger),
                "android_build_verified": False}
    if apply:
        # Preflight before even creating the writer lock; never create a Host implicitly.
        plan(project)
        with writer_lock(project):
            return run()
    return run()


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--project", type=Path, default=Path(__file__).resolve().parents[1])
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--apply", action="store_true")
    mode.add_argument("--check", action="store_true")
    args = parser.parse_args()
    try:
        report = synchronize(args.project, args.apply)
        print(json.dumps(report, ensure_ascii=False, indent=2))
        return 3 if args.check and not report["in_sync"] else 0
    except (Refused, OSError, UnicodeError, json.JSONDecodeError) as exc:
        print("REFUSED: " + str(exc), file=sys.stderr)
        return 2


if __name__ == "__main__":
    raise SystemExit(main())

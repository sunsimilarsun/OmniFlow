#!/usr/bin/env python3
"""Audit actual ZIP DEX external class closure; not a release/ART pass gate.

Includes executed member owners, instruction types, inheritance and declaration/
member signature types. Android platform resolution remains deferred. Optional
dependency evidence is restricted to exact descriptors/callers and verified local
library/evidence hashes. A JAR hash alone cannot establish the origin of transformed
DEX; this tool deliberately reports that limitation instead of claiming a gate.
The shared DEX parser does not extract annotations, exception-handler-only types
or method-handle/invoke-custom metadata; those are outside this audit's coverage.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import hashlib
import json
from pathlib import Path
import re
import sys
import zipfile

try:
    from .verify_zip_binary_compatibility import DexImage, read_archive
except ImportError:
    from verify_zip_binary_compatibility import DexImage, read_archive

PLATFORM_PREFIXES = (
    "Landroid/", "Ljava/", "Ljavax/", "Lorg/json/", "Lorg/xmlpull/",
    "Lorg/w3c/dom/", "Lorg/xml/sax/", "Ldalvik/",
)


def sha256(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def descriptors(value: str) -> set[str]:
    # Also extracts component types from arrays and parameters/return values.
    return set(re.findall(r"L[^;()]+;", value))


def is_platform(owner: str) -> bool:
    return owner.startswith(PLATFORM_PREFIXES) and not owner.startswith("Landroid/support/")


def references(image: DexImage) -> dict[str, list[dict]]:
    found: dict[str, set[tuple[str, str, str]]] = defaultdict(set)

    def add(caller: str, value: str, kind: str, detail: str) -> None:
        for owner in descriptors(value):
            found[owner].add((caller, kind, detail))

    for caller, kind, member, opcode in image.uses:
        owner, name, signature = member
        detail = f"{owner}->{name}{signature} opcode={hex(opcode)}"
        add(caller, owner, kind + "-owner", detail)
        add(caller, signature, kind + "-signature", detail)
    for caller, owner in image.type_uses:
        add(caller, owner, "instruction-type", owner)
    for caller, (_, parents) in image.classes.items():
        for owner in parents:
            add(caller, owner, "supertype", owner)
    for kind, members in (("declared-method", image.methods), ("declared-field", image.fields)):
        for caller, name, signature in members:
            add(caller, signature, kind + "-signature", name + signature)
    return {owner: [dict(caller=c, kind=k, reference=r) for c, k, r in sorted(rows)]
            for owner, rows in sorted(found.items())}


def load_optional_proof(path: Path | None) -> tuple[dict, dict[str, dict], list[str]]:
    if path is None:
        return {}, {}, ["No optional proof supplied; all missing external classes are hard missing."]
    proof = json.loads(path.read_text(encoding="utf-8-sig"))
    errors: list[str] = []
    if proof.get("schemaVersion") != 2 or proof.get("status") != "STATIC_GUARDS_VERIFIED_NOT_DEVICE_EXECUTED":
        return proof, {}, ["Unsupported optional proof schema/status; no optional allowances applied."]

    valid_artifacts = set()
    for artifact in proof.get("artifacts", []):
        source = Path(artifact["path"])
        expected = artifact.get("sha256", "")
        if not source.is_file() or sha256(source) != expected:
            errors.append(f"Library hash mismatch or unavailable: {source}")
        else:
            valid_artifacts.add(expected)
    evidence = proof.get("evidenceFiles", [])
    if not evidence:
        errors.append("No bytecode guard evidence files were supplied.")
    for item in evidence:
        source = Path(item["file"])
        if not source.is_file() or sha256(source) != item.get("sha256"):
            errors.append(f"Guard evidence hash mismatch or unavailable: {source}")
    if errors:
        return proof, {}, errors

    allowed = {}
    for item in proof.get("guardedReferences", []):
        owner = item.get("descriptor", "")
        callers = item.get("allowedCallers", [])
        if (not re.fullmatch(r"L[^;*]+;", owner) or not callers or
                not all(re.fullmatch(r"L[^;*]+;", c) for c in callers) or
                item.get("librarySha256") not in valid_artifacts or owner in allowed):
            errors.append(f"Invalid exact optional descriptor/caller/library binding: {owner}")
            continue
        allowed[owner] = item
    # Malformed evidence is never partly accepted.
    return proof, ({} if errors else allowed), errors


def inspect_closure(core: DexImage, module: DexImage, allowed: dict[str, dict]) -> dict:
    rows = []
    platform_count = 0
    for owner, refs in references(module).items():
        if owner in module.classes:
            continue
        if is_platform(owner):
            platform_count += 1
            continue
        callers = sorted({ref["caller"] for ref in refs})
        row = {"descriptor": owner, "callers": callers, "references": refs}
        if owner in core.classes:
            row["classification"] = "DEFINED_IN_CORE"
        else:
            proof = allowed.get(owner)
            unexpected = sorted(set(callers) - set(proof["allowedCallers"])) if proof else callers
            if proof and not unexpected:
                row.update(classification="GUARDED_OPTIONAL_STATIC_EVIDENCE",
                           librarySha256=proof["librarySha256"], guard=proof.get("guard", ""))
            else:
                row.update(classification="HARD_MISSING", unexpectedOptionalCallers=unexpected if proof else [],
                           reason="Optional descriptor has unreviewed callers" if proof else "No matching verified optional proof")
        rows.append(row)
    hard = [row for row in rows if row["classification"] == "HARD_MISSING"]
    optional = [row for row in rows if row["classification"] == "GUARDED_OPTIONAL_STATIC_EVIDENCE"]
    return {
        "status": "HARD_MISSING" if hard else "AUDIT_COMPLETE_NOT_RELEASE_GATE",
        "releaseGate": False,
        "hardMissingCount": len(hard), "optionalMissingCount": len(optional),
        "externalClassCount": len(rows), "platformClassesDeferred": platform_count,
        "hardMissing": hard, "optionalMissing": optional, "externalClasses": rows,
    }


def verify(core: Path, module: Path, optional_proof: Path | None) -> dict:
    proof, allowed, errors = load_optional_proof(optional_proof)
    report = inspect_closure(read_archive(core), read_archive(module), allowed)
    module_hash = sha256(module)
    report.update(
        core=str(core.resolve()), coreSha256=sha256(core),
        module=str(module.resolve()), moduleSha256=module_hash,
        optionalProof=str(optional_proof.resolve()) if optional_proof else None,
        optionalProofSha256=sha256(optional_proof) if optional_proof else None,
        proofErrors=errors,
        auditedModuleBytesMatch=module_hash == proof.get("module", {}).get("sha256"),
        limitations=[
            "Static class closure audit only; no ART execution or TLS handshake. Not a release pass gate.",
            "Exact descriptor/caller and local JAR/evidence hashes are checked. Transformed DEX origin is not inferred from a JAR hash; a new module hash requires provenance review.",
            "Platform namespace class resolution is deferred, excluding android.support which is external. Platform API levels are not verified.",
            "Member existence/access/inheritance resolution belongs to verify_zip_binary_compatibility.py; this report does not replace it.",
            "The shared DEX parser does not extract annotations, exception-handler-only types or method-handle/invoke-custom metadata; this is not an exhaustive raw-DEX reference graph.",
            "Reflection, native loading, resources and dynamic call targets require separate checks and Android runtime acceptance.",
            "Optional guards cover absent providers, not corrupt or partially installed provider implementations.",
        ],
    )
    return report


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--core", required=True, type=Path)
    parser.add_argument("--module", required=True, type=Path)
    parser.add_argument("--optional-proof", type=Path)
    parser.add_argument("--output", required=True, type=Path)
    args = parser.parse_args(argv)
    try:
        report = verify(args.core, args.module, args.optional_proof)
    except (ValueError, OSError, KeyError, zipfile.BadZipFile) as error:
        report = {"status": "AUDIT_ERROR", "releaseGate": False, "error": str(error)}
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(report, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    print(json.dumps({key: report[key] for key in ("status", "hardMissingCount", "optionalMissingCount") if key in report}))
    return 1 if report["status"] in ("AUDIT_ERROR", "HARD_MISSING") else 0


if __name__ == "__main__":
    sys.exit(main())

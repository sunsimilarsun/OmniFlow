"""Conservative reachability-only shrinking for Media's bounded single DEX.

All OmniFlow and Media3 definitions/members remain roots. Only dependencies
unreachable from those roots may be removed; optimization and renaming are off.
"""
import hashlib
import json
from pathlib import Path
import re
import subprocess
import zipfile

from verify_zip_binary_compatibility import parse_dex
from verify_media_runtime_closure import load_optional_proof

OPTIONAL_TYPES = {
    "Lorg/bouncycastle/jsse/BCSSLParameters;", "Lorg/bouncycastle/jsse/BCSSLSocket;",
    "Lorg/bouncycastle/jsse/provider/BouncyCastleJsseProvider;",
    "Lorg/conscrypt/Conscrypt$Version;", "Lorg/conscrypt/Conscrypt;",
    "Lorg/conscrypt/ConscryptHostnameVerifier;",
    "Lorg/openjsse/javax/net/ssl/SSLParameters;", "Lorg/openjsse/javax/net/ssl/SSLSocket;",
    "Lorg/openjsse/net/ssl/OpenJSSE;", "Lsun/misc/Unsafe;",
}

KEEP = """-dontoptimize
-dontobfuscate
-keepattributes *
-keep class dev.omniflow.** { *; }
-keep interface dev.omniflow.** { *; }
-keep class androidx.media3.** { *; }
-keep interface androidx.media3.** { *; }
-keep class **.R { *; }
-keep class **.R$* { *; }
-keep class androidx.** extends android.view.View { *; }
-keep class androidx.recyclerview.widget.*LayoutManager { *; }
-keep class ** implements android.os.Parcelable { public static final android.os.Parcelable$Creator CREATOR; }
-keep class **Parcelizer { *; }
-keep class com.google.common.util.concurrent.** { *; }
-keepclassmembers class com.google.common.** { volatile <fields>; }
-keepclassmembers class * implements java.io.Serializable {
    static final long serialVersionUID;
    private static final java.io.ObjectStreamField[] serialPersistentFields;
    private void writeObject(java.io.ObjectOutputStream);
    private void readObject(java.io.ObjectInputStream);
    java.lang.Object writeReplace();
    java.lang.Object readResolve();
}
"""


def sha(path: Path) -> str:
    return hashlib.sha256(path.read_bytes()).hexdigest()


def inventory(folder: Path) -> tuple[dict, set, dict, set]:
    classes, methods, fields, refs = set(), {}, set(), set()
    parts = []
    for path in sorted(folder.glob("*.dex")):
        dex = parse_dex(path.read_bytes())
        classes.update(dex.classes)
        methods.update(dex.methods)
        fields.update(dex.fields)
        refs.update(dex.method_refs)
        parts.append({"file": path.name, "sha256": sha(path), "classes": len(dex.classes),
                      "definedMethods": len(dex.methods), "methodReferences": len(dex.method_refs)})
    return {"dexFiles": parts, "classes": len(classes), "definedMethods": len(methods),
            "uniqueMethodReferences": len(refs)}, classes, methods, fields


def member_preservation(before_methods: dict, after_methods: dict, before_fields: set,
                        after_fields: set, protected: set) -> dict:
    methods = {m for m in before_methods if m[0] in protected}
    fields = {m for m in before_fields if m[0] in protected}
    missing = methods - after_methods.keys()
    # Only actual ACC_SYNTHETIC lambda bridges may be regenerated under R8's
    # own names. A source method merely named lambda$... never qualifies.
    synthetic_removed = {m for m in missing if before_methods[m] & 0x1000 and m[1].startswith("lambda$")}
    added = {m for m in after_methods.keys() - before_methods.keys() if m[0] in protected}
    synthetic_added = {m for m in added if after_methods[m] & 0x1000 and m[1].startswith("$r8$lambda$")}
    result = {"methodsBefore": len(methods), "fieldsBefore": len(fields),
              "missingMethods": sorted(missing - synthetic_removed), "missingFields": sorted(fields - after_fields),
              "compilerSyntheticMethodChanges": {
                  "removedD8": [list(m) + [before_methods[m]] for m in sorted(synthetic_removed)],
                  "addedR8": [list(m) + [after_methods[m]] for m in sorted(synthetic_added)]},
              "addedMethodsOnOriginalClasses": sorted(added)}
    if result["missingMethods"] or result["missingFields"]:
        raise ValueError("R8 removed protected original Media/Media3 members")
    if synthetic_removed and not synthetic_added:
        raise ValueError("Synthetic lambda removal has no R8 replacement evidence")
    return result


def exact_warning_inputs(jars: list[Path], output: Path) -> tuple[list[Path], list[dict]]:
    """Keep upstream consumer keep rules, replacing broad warning suppressions."""
    output.mkdir()
    result, removed = [], []
    for source in jars:
        target = output / source.name
        with zipfile.ZipFile(source) as original, zipfile.ZipFile(target, "w") as dest:
            for member in original.infolist():
                content = original.read(member)
                if member.filename.startswith("META-INF/proguard/") and not member.is_dir():
                    lines = content.decode("utf-8").splitlines()
                    kept = []
                    for line in lines:
                        if re.match(r"\s*-(?:dontwarn|ignorewarnings)\b", line):
                            if line.rstrip().endswith("\\"):
                                raise ValueError("Multiline dependency warning suppression requires review")
                            removed.append({"jar": source.name, "config": member.filename, "rule": line})
                        else:
                            kept.append(line)
                    content = ("\n".join(kept) + "\n").encode("utf-8")
                dest.writestr(member, content)
        result.append(target)
    return result, removed


def shrink(feature: Path, jars: list[Path], core: Path, android: Path, r8: Path,
           before: Path, output: Path, evidence: Path, shared_libraries: list[Path],
           optional_proof: Path, resource_info: dict, annotation_libraries: list[Path] | None = None) -> dict:
    if not shared_libraries or not optional_proof:
        raise ValueError("Single-DEX shrink requires actual shared library JARs and optional guard proof")
    proof, allowed, proof_errors = load_optional_proof(optional_proof)
    refs = proof.get("guardedReferences", [])
    if proof_errors or set(allowed) != OPTIONAL_TYPES:
        raise ValueError("Exact optional dependency guard proof missing")
    runtime_hashes = {r["sha256"] for r in resource_info["resolvedRuntime"]}
    if any(r["librarySha256"] not in runtime_hashes for r in refs):
        raise ValueError("Optional dependency proof does not match pinned runtime inputs")
    annotation_libraries = annotation_libraries or []
    for path in [*shared_libraries, *annotation_libraries]:
        if not path.is_file() or path.is_symlink():
            raise ValueError("Shared Core library JAR missing")
    output.mkdir()
    evidence.mkdir(parents=True, exist_ok=True)
    r8_jars, removed_suppressions = exact_warning_inputs(jars, output.parent / "r8-runtime")
    config = evidence / "media-reachability.pro"
    config.write_text(KEEP + "\n".join("-dontwarn " + name[1:-1].replace("/", ".")
                                       for name in sorted(OPTIONAL_TYPES)) + "\n" +
                      '-printusage "' + str(evidence / "removed-dependency-members.txt").replace("\\", "/") + '"\n', encoding="utf-8")
    version = subprocess.run(["java", "-cp", str(r8), "com.android.tools.r8.R8", "--version"],
                             capture_output=True, text=True, encoding="utf-8", check=True).stdout.strip()
    command = ["java", "-Xmx2048m", "-cp", str(r8), "com.android.tools.r8.R8", "--min-api", "28",
               "--thread-count", "2", "--lib", str(android), "--classpath", str(core),
               "--no-data-resources", "--force-passthrough-assertions", "--pg-conf", str(config),
               "--pg-conf-output", str(evidence / "effective-r8-config.pro"),
               "--output", str(output)]
    for path in [*shared_libraries, *annotation_libraries]:
        command.extend(["--classpath", str(path)])
    subprocess.run([*command, str(feature), *map(str, r8_jars)], check=True)
    effective = (evidence / "effective-r8-config.pro").read_text(encoding="utf-8")
    warning_types = set(re.findall(r"(?m)^-dontwarn\s+(\S+)\s*$", effective))
    if warning_types != {n[1:-1].replace("/", ".") for n in OPTIONAL_TYPES} or "-ignorewarnings" in effective:
        raise ValueError("Unexpected effective R8 warning suppression")
    before_info, before_classes, before_methods, before_fields = inventory(before)
    after_info, after_classes, after_methods, after_fields = inventory(output)
    protected = set()
    for path in [feature, *jars]:
        with zipfile.ZipFile(path) as jar:
            protected.update("L" + name[:-6] + ";" for name in jar.namelist()
                             if name.endswith(".class") and (name.startswith(("dev/omniflow/", "androidx/media3/"))
                                 or re.search(r"/R(?:\$[^/]+)?\.class$", name)))
    missing = protected - after_classes
    if missing:
        raise ValueError("R8 removed protected Media/Media3 definition: " + sorted(missing)[0])
    member_report = member_preservation(before_methods, after_methods, before_fields, after_fields, protected)
    member_report.update({"removedCompilerSyntheticOwners": sorted(c for c in before_classes - after_classes if c not in protected and "$$" in c),
                          "addedCompilerSyntheticOwners": sorted(c for c in after_classes - before_classes if "$$" in c)})
    (evidence / "protected-member-report.json").write_text(json.dumps(member_report, indent=2) + "\n", encoding="utf-8")
    removed = before_classes - after_classes
    # D8-generated companion/lambda classes may differ between compilers, but
    # every original Media/Media3 class is explicitly protected above.
    result = {"schemaVersion": 1, "mode": "reachability-only", "optimization": False,
              "obfuscation": False, "r8Version": version, "before": before_info, "after": after_info,
              "protectedOriginalDefinitions": len(protected), "protectedDefinitionsMissing": [],
              "protectedMembers": member_report,
              "originalMedia3Definitions": len([n for n in protected if n.startswith("Landroidx/media3/")]),
              "removedDefinitions": sorted(removed), "optionalProofSha256": sha(optional_proof),
              "exactOptionalWarningTypes": sorted(OPTIONAL_TYPES),
              "removedUpstreamWarningSuppressions": removed_suppressions,
              "effectiveConfigurationSha256": sha(evidence / "effective-r8-config.pro"),
              "sharedLibraries": [{"path": str(p), "sha256": sha(p)} for p in shared_libraries],
              "compileOnlyAnnotationLibraries": [{"path": str(p), "sha256": sha(p)} for p in annotation_libraries],
              "configSha256": sha(config), "androidDeviceTested": False}
    (evidence / "media-reachability-report.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result

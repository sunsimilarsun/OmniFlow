"""Pinned Media3 resource-only host AARs and APK-bound module R classes.

The Core receives original Android resources without Media3 implementation
bytecode. Module R fields are rebuilt only after inspecting the actual Core APK.
"""
from __future__ import annotations

import argparse
import hashlib
from io import BytesIO
import json
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET
import zipfile

VERSION = "1.9.4"
PACKAGES = {
    "media3-exoplayer": "androidx.media3.exoplayer",
    "media3-session": "androidx.media3.session",
    "media3-ui": "androidx.media3.ui",
}
APP_PACKAGE = "dev.omniflow.omniflow"
CONTRACT_CLASS = APP_PACKAGE + ".MediaResourceContract"
EMPTY_RESOURCE_NAMESPACES = {
    "androidx.core.ktx": ("core-ktx", "1.9.0"),
    "androidx.annotation.experimental": ("annotation-experimental", "1.4.0"),
}


class ResourceBridgeRejected(ValueError):
    pass


def digest(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def write_zip(path: Path, members: dict[str, bytes]) -> None:
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as out:
        for name, data in sorted(members.items()):
            info = zipfile.ZipInfo(name, (1980, 1, 1, 0, 0, 0))
            info.compress_type = zipfile.ZIP_DEFLATED
            out.writestr(info, data)


def parse_symbols(text: str) -> dict:
    scalars, arrays, indexes = {}, {}, {}
    for line in text.splitlines():
        if not line.strip():
            continue
        match = re.fullmatch(r"(int|int\[\]) (\w+) (\w+) (.+)", line.strip())
        if not match:
            raise ResourceBridgeRejected("Malformed R.txt symbol: " + line)
        form, kind, name, raw = match.groups()
        if form == "int[]":
            if kind != "styleable" or name in arrays or not re.fullmatch(r"\{[0-9a-fA-FxX, ]*\}", raw):
                raise ResourceBridgeRejected("Invalid/duplicate styleable array")
            arrays[name] = [int(v.strip(), 0) for v in raw[1:-1].split(",") if v.strip()]
        elif kind == "styleable":
            if name in indexes:
                raise ResourceBridgeRejected("Duplicate styleable index")
            indexes[name] = int(raw, 0)
        else:
            if (kind, name) in scalars:
                raise ResourceBridgeRejected("Duplicate resource symbol")
            scalars[kind, name] = int(raw, 0)
    return {"scalars": scalars, "arrays": arrays, "indexes": indexes}


def extract_resources(cache: Path, output: Path) -> dict:
    records = []
    for artifact, package in PACKAGES.items():
        matches = list((cache / artifact / VERSION).glob("*/*.aar"))
        if len(matches) != 1:
            raise ResourceBridgeRejected("Expected one pinned AAR: " + artifact)
        records.append({"path": matches[0], "artifact": artifact, "version": VERSION,
                        "group": "androidx.media3", "expectedPackage": package})
    return extract_aar_resources(records, output)


def extract_runtime_resources(runtime: Path, output: Path) -> dict:
    metadata = json.loads((runtime / "dependency-manifest.json").read_text(encoding="utf-8"))
    if not isinstance(metadata, list) or not metadata or len(metadata) > 96:
        raise ResourceBridgeRejected("Invalid resolved dependency inventory")
    records, seen, closure = [], {}, []
    for row in metadata:
        name = row["file"]
        identity = row["group"], row["artifact"], row["version"]
        if name in seen and seen[name] == identity:
            continue  # Same Gradle component may appear through two variants.
        if Path(name).name != name or name in seen:
            raise ResourceBridgeRejected("Duplicate/unsafe dependency artifact")
        seen[name] = identity
        artifact = runtime / name
        if not artifact.is_file() or artifact.is_symlink():
            raise ResourceBridgeRejected("Missing resolved runtime artifact")
        if row["group"] in ("org.jetbrains.kotlin", "io.flutter"):
            raise ResourceBridgeRejected("Shared runtime included in private inventory")
        closure.append({**row, "sha256": digest(artifact.read_bytes())})
        if artifact.suffix == ".aar":
            if not row["group"].startswith("androidx."):
                raise ResourceBridgeRejected("Unreviewed resource AAR group")
            records.append({**row, "path": artifact})
    result = extract_aar_resources(records, output)
    result["resolvedRuntime"] = closure
    (output / "resource-inputs.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def extract_aar_resources(records: list[dict], output: Path) -> dict:
    if output.exists():
        raise ResourceBridgeRejected("Resource bridge output must be fresh")
    output.mkdir(parents=True)
    (output / "resources-only").mkdir()
    (output / "symbols").mkdir()
    empty_jar = BytesIO()
    with zipfile.ZipFile(empty_jar, "w"):
        pass
    inputs, seen_packages = [], set()
    for row in records:
        source = row["path"]
        artifact = row["artifact"]
        version = row["version"]
        with zipfile.ZipFile(source) as aar:
            names = aar.namelist()
            if len(names) != len(set(names)) or any(".." in Path(n).parts or n.startswith(("/", "\\")) for n in names):
                raise ResourceBridgeRejected("Unsafe or duplicate AAR member")
            manifest = ET.fromstring(aar.read("AndroidManifest.xml"))
            package = manifest.get("package", "")
            if not re.fullmatch(r"androidx\.[A-Za-z0-9_.]+", package):
                raise ResourceBridgeRejected("Unreviewed AndroidX resource namespace")
            if artifact in PACKAGES and (package != PACKAGES[artifact] or version != VERSION):
                raise ResourceBridgeRejected("Pinned Media3 namespace/version mismatch")
            raw_symbols = aar.read("R.txt") if "R.txt" in names else b""
            symbols = parse_symbols(raw_symbols.decode("utf-8"))
            members = {n: aar.read(n) for n in names if n.startswith("res/") and not n.endswith("/")}
            if not members and not symbols["scalars"]:
                continue
            if package in seen_packages:
                raise ResourceBridgeRejected("Duplicate resource namespace")
            seen_packages.add(package)
            members["AndroidManifest.xml"] = ('<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="' + package + '"/>').encode()
            members["R.txt"] = raw_symbols
            members["classes.jar"] = empty_jar.getvalue()
            if "public.txt" in names:
                members["public.txt"] = aar.read("public.txt")
        basename = row["group"] + "." + artifact
        dest = output / "resources-only" / (basename + "-resources-" + version + ".aar")
        write_zip(dest, members)
        symbols_path = output / "symbols" / (basename + ".txt")
        symbols_path.write_bytes(raw_symbols)
        inputs.append({"artifact": artifact, "group": row["group"], "version": version, "package": package,
                       "sourceSha256": digest(source.read_bytes()),
                       "resourceAar": str(dest.relative_to(output)).replace("\\", "/"),
                       "resourceAarSha256": digest(dest.read_bytes()),
                       "symbols": str(symbols_path.relative_to(output)).replace("\\", "/"),
                       "symbolsSha256": digest(raw_symbols),
                       "resources": [{"type": k, "field": n} for k, n in sorted(symbols["scalars"])]})
    if not set(PACKAGES).issubset({r["artifact"] for r in inputs}):
        raise ResourceBridgeRejected("Incomplete mandatory Media3 resource closure")
    result = {"schemaVersion": 1, "media3Version": VERSION, "implementationClasses": 0, "inputs": inputs}
    (output / "resource-inputs.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result

def load_inputs(path: Path) -> tuple[dict, list[tuple[str, dict]]]:
    data = json.loads(path.read_text(encoding="utf-8"))
    if data.get("schemaVersion") != 1 or data.get("media3Version") != VERSION:
        raise ResourceBridgeRejected("Resource input version mismatch")
    if not set(PACKAGES).issubset({r.get("artifact") for r in data.get("inputs", [])}) or len(data["inputs"]) > 48:
        raise ResourceBridgeRejected("Incomplete Media3 resource closure")
    found, seen_packages = [], set()
    for record in data["inputs"]:
        if record["package"] in seen_packages:
            raise ResourceBridgeRejected("Duplicate resource namespace")
        seen_packages.add(record["package"])
        if not re.fullmatch(r"androidx\.[A-Za-z0-9_.]+", record["package"]) or \
                (record["artifact"] in PACKAGES and (record["package"] != PACKAGES[record["artifact"]] or record["version"] != VERSION)):
            raise ResourceBridgeRejected("Resource package mismatch")
        for key, hash_key in (("resourceAar", "resourceAarSha256"), ("symbols", "symbolsSha256")):
            candidate = (path.parent / record[key]).resolve()
            if not candidate.is_relative_to(path.parent.resolve()) or digest(candidate.read_bytes()) != record[hash_key]:
                raise ResourceBridgeRejected("Resource input hash/path mismatch")
        with zipfile.ZipFile(path.parent / record["resourceAar"]) as aar:
            if any(n.endswith((".dex", ".so")) or n.startswith("libs/") for n in aar.namelist()):
                raise ResourceBridgeRejected("Implementation leaked into resources-only AAR")
            with zipfile.ZipFile(BytesIO(aar.read("classes.jar"))) as jar:
                if any(n.endswith(".class") for n in jar.namelist()):
                    raise ResourceBridgeRejected("Implementation classes in resource host")
        found.append((record["package"], parse_symbols((path.parent / record["symbols"]).read_text(encoding="utf-8"))))
    return data, found


def parse_resource_dump(text: str) -> dict:
    packages = re.findall(r"^Package name=([^ ]+) id=([^\s]+)", text, re.M)
    if packages != [(APP_PACKAGE, "7f")]:
        raise ResourceBridgeRejected("Foreign/multiple APK resource package")
    table = {}
    for value, kind, name in re.findall(r"^\s+resource (0x[0-9a-fA-F]+) ([\w]+)/([\w.]+)", text, re.M):
        key = kind, name.replace(".", "_")
        if key in table or not (0x7f000000 < int(value, 16) <= 0x7fffffff):
            raise ResourceBridgeRejected("Ambiguous/foreign resource ID")
        table[key] = {"id": int(value, 16), "name": name, "type": kind}
    if not table:
        raise ResourceBridgeRejected("APK resource table empty")
    return table


def resource_keep_names(inputs: Path) -> list[str]:
    data, _ = load_inputs(inputs)
    keep, named = set(), {}
    for row in data["inputs"]:
        with zipfile.ZipFile(inputs.parent / row["resourceAar"]) as aar:
            for member in aar.namelist():
                if not re.match(r"res/values[^/]*/[^/]+\.xml$", member):
                    continue
                for element in ET.fromstring(aar.read(member)):
                    name = element.get("name")
                    if name:
                        kind = element.get("type") if element.tag == "item" else element.tag
                        key = kind, name.replace(".", "_")
                        if key in named and named[key] != name:
                            raise ResourceBridgeRejected("Ambiguous resource Java field")
                        named[key] = name
    # Some AndroidX AARs expose transitive R symbols but no corresponding XML.
    # Resolve dotted style names across the complete resources-only closure.
    for row in data["inputs"]:
        for resource in row["resources"]:
            kind, field = resource["type"], resource["field"]
            keep.add("@" + kind + "/" + named.get((kind, field), field))
    return sorted(keep)


def bind_symbols(package: str, symbols: dict, table: dict) -> dict:
    scalars = []
    for kind, field in sorted(symbols["scalars"]):
        if (kind, field) not in table:
            raise ResourceBridgeRejected("Missing Core resource: " + kind + "/" + field)
        scalars.append({"owner": package + ".R$" + kind, "field": field, **table[kind, field]})
    arrays, indexes = {}, {}
    for name, original in symbols["arrays"].items():
        slots, slot_fields = {}, {}
        for field, index in symbols["indexes"].items():
            # Longest matching array prefix disambiguates Foo and Foo_Bar.
            owner = next((a for a in sorted(symbols["arrays"], key=len, reverse=True) if field.startswith(a + "_")), None)
            if owner != name:
                continue
            attr = field[len(name) + 1:]
            if index < 0 or index >= len(original) or index in slots:
                raise ResourceBridgeRejected("Invalid styleable slot")
            if attr.startswith("android_"):
                value = original[index]
                if value >> 24 != 1:
                    raise ResourceBridgeRejected("Unresolved framework attribute")
            else:
                if ("attr", attr) not in table:
                    raise ResourceBridgeRejected("Missing styleable attribute: " + attr)
                value = table["attr", attr]["id"]
            slots[index] = value
            slot_fields[index] = field
        if set(slots) != set(range(len(original))):
            raise ResourceBridgeRejected("Incomplete styleable attributes")
        # Library R.txt may use lexical/source order, including unsorted
        # framework IDs. Android's linked R arrays use numeric ID order.
        # The pinned library consumers read index fields via getstatic (see
        # the runtime bytecode audit), so rebuild both arrays and indexes.
        if len(set(slots.values())) != len(slots):
            raise ResourceBridgeRejected("Duplicate styleable attribute ID")
        order = sorted(slots, key=slots.get)
        arrays[name] = [slots[i] for i in order]
        indexes.update({slot_fields[old]: new for new, old in enumerate(order)})
    if set(indexes) != set(symbols["indexes"]):
        raise ResourceBridgeRejected("Orphan styleable index")
    return {"package": package, "scalars": scalars, "arrays": arrays, "indexes": indexes}


def r_source(binding: dict) -> str:
    groups = {}
    for row in binding["scalars"]:
        groups.setdefault(row["type"], []).append("public static int " + row["field"] + " = " + hex(row["id"]) + ";")
    if binding["arrays"]:
        lines = groups.setdefault("styleable", [])
        for name, values in binding["arrays"].items():
            lines.append("public static int[] " + name + " = {" + ",".join(map(hex, values)) + "};")
        lines += ["public static int " + name + " = " + str(index) + ";" for name, index in binding["indexes"].items()]
    return "package " + binding["package"] + ";\npublic final class R {\n" + "\n".join(
        "public static final class " + kind + " {\n" + "\n".join(lines) + "\n}" for kind, lines in sorted(groups.items())) + "\n}\n"


def contract_source(bindings: list[dict]) -> str:
    scalars = [row for binding in bindings for row in binding["scalars"]]
    # One compact record per field; these are verified names from signed inputs.
    rows = [row["owner"] + "|" + row["field"] + "|" + row["type"] + "|" + row["name"] + "|" + str(row["id"]) for row in scalars]
    checks = []
    for b in bindings:
        if b["arrays"]:
            checks.append('if (loader.loadClass("' + b["package"] + '.R$styleable").getClassLoader() != loader) return false;')
        for name, ids in b["arrays"].items():
            checks.append('if (!java.util.Arrays.equals((int[]) loader.loadClass("' + b["package"] + '.R$styleable").getField("' + name + '").get(null), new int[]{' + ','.join(map(str, ids)) + '})) return false;')
        for name, index in b["indexes"].items():
            checks.append('if (loader.loadClass("' + b["package"] + '.R$styleable").getField("' + name + '").getInt(null) != ' + str(index) + ') return false;')
    return '''package dev.omniflow.omniflow;
public final class MediaResourceContract {
 private static final String[] FIELDS = {''' + ','.join(json.dumps(r) for r in rows) + '''};
 public static boolean verify(android.content.Context context, ClassLoader loader) {
  try {
   if (loader != MediaResourceContract.class.getClassLoader()) return false;
   android.content.res.Resources resources = context.getResources();
   for (String row : FIELDS) {
    String[] fields = row.split("\\\\|", -1);
    Class<?> owner = loader.loadClass(fields[0]);
    int expected = Integer.parseInt(fields[4]);
    if (owner.getClassLoader() != loader || owner.getField(fields[1]).getInt(null) != expected) return false;
    if (resources.getIdentifier(fields[3], fields[2], context.getPackageName()) != expected) return false;
    if (!resources.getResourceEntryName(expected).equals(fields[3]) ||
        !resources.getResourceTypeName(expected).equals(fields[2]) ||
        !resources.getResourcePackageName(expected).equals(context.getPackageName())) return false;
   }
''' + '\n'.join(checks) + '''
   return true;
  } catch (Exception | LinkageError failure) { return false; }
 }
}
'''


def build_r_jar(inputs: Path, apk: Path, expected_sha256: str, aapt2: Path,
                android_jar: Path, output: Path, javac: str = "javac") -> dict:
    actual = digest(apk.read_bytes())
    if not re.fullmatch(r"[0-9a-f]{64}", expected_sha256) or actual != expected_sha256:
        raise ResourceBridgeRejected("Foreign Core APK SHA-256")
    input_data, symbols = load_inputs(inputs)
    dumped = subprocess.run([str(aapt2), "dump", "resources", str(apk)], check=True, capture_output=True, text=True, encoding="utf-8").stdout
    table = parse_resource_dump(dumped)
    bindings = [bind_symbols(package, symbol, table) for package, symbol in symbols]
    output.mkdir(parents=True, exist_ok=True)
    jar_path = output / "media-resource-r.jar"
    if jar_path.exists():
        raise ResourceBridgeRejected("R jar output already exists")
    with tempfile.TemporaryDirectory(prefix="media-resource-r-") as folder:
        root = Path(folder)
        sources = []
        for binding in bindings:
            path = root / "src" / binding["package"].replace(".", "/") / "R.java"
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(r_source(binding), encoding="utf-8")
            sources.append(path)
        contract = root / "src/dev/omniflow/omniflow/MediaResourceContract.java"
        contract.parent.mkdir(parents=True, exist_ok=True)
        contract.write_text(contract_source(bindings), encoding="utf-8")
        sources.append(contract)
        classes = root / "classes"
        classes.mkdir()
        subprocess.run([javac, "-encoding", "UTF-8", "--release", "17", "-classpath", str(android_jar), "-d", str(classes), *map(str, sources)], check=True)
        write_zip(jar_path, {str(p.relative_to(classes)).replace("\\", "/"): p.read_bytes() for p in classes.rglob("*.class")})
    result = {"schemaVersion": 1, "media3Version": VERSION, "coreSha256": actual,
              "resourceInputsSha256": digest(inputs.read_bytes()), "resourceJarSha256": digest(jar_path.read_bytes()),
              "resourceJar": jar_path.name, "bindings": bindings,
              "resolvedRuntime": input_data.get("resolvedRuntime", []), "androidDeviceTested": False}
    result["emptyNamespaceEvidence"] = [
        {key: row[key] for key in ("package", "artifact", "version", "symbolsSha256")}
        for row in input_data["inputs"] if row["symbolsSha256"] == digest(b"")]
    (output / "host-resource-contract.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    return result


def verify_binding(report: Path, jar: Path, apk: Path) -> dict:
    data = json.loads(report.read_text(encoding="utf-8"))
    if data.get("schemaVersion") != 1 or data.get("media3Version") != VERSION or \
            data.get("coreSha256") != digest(apk.read_bytes()) or data.get("resourceJarSha256") != digest(jar.read_bytes()):
        raise ResourceBridgeRejected("Resource binding belongs to a different APK/JAR")
    if not set(PACKAGES.values()).issubset({b.get("package") for b in data.get("bindings", [])}):
        raise ResourceBridgeRejected("Incomplete resource binding packages")
    return data


def verify_runtime_inputs(data: dict, runtime: Path) -> None:
    """Require the exact resolved artifacts whose resources were put into Core."""
    rows = data.get("resolvedRuntime", [])
    if not rows or len(rows) > 96:
        raise ResourceBridgeRejected("Resolved runtime proof missing")
    jars, names = {}, set()
    for row in rows:
        name = row["file"]
        if Path(name).name != name or name in names:
            raise ResourceBridgeRejected("Duplicate/unsafe resolved runtime artifact")
        names.add(name)
        path = runtime / name
        if not path.is_file() or path.is_symlink() or digest(path.read_bytes()) != row["sha256"]:
            raise ResourceBridgeRejected("Runtime differs from Core resource inputs: " + name)
        if path.suffix == ".jar":
            jars[name] = row["sha256"]
        elif path.suffix == ".aar":
            with zipfile.ZipFile(path) as aar:
                members = ["classes.jar"] + sorted(n for n in aar.namelist() if n.startswith("libs/") and n.endswith(".jar"))
                for index, member in enumerate(members):
                    jars[path.stem + f"-classes-{index}.jar"] = digest(aar.read(member))
        else:
            raise ResourceBridgeRejected("Unsupported resolved runtime format")
    actual = {p.name: digest(p.read_bytes()) for p in runtime.glob("*.jar") if not p.is_symlink()}
    if actual != jars or any(p.is_symlink() for p in runtime.glob("*.jar")):
        raise ResourceBridgeRejected("Extracted runtime JAR closure differs from pinned inputs")


def verify_apk_mapping(data: dict, apk: Path, aapt2: Path) -> dict:
    if data.get("schemaVersion") != 1 or data.get("media3Version") != VERSION or \
            data.get("coreSha256") != digest(apk.read_bytes()):
        raise ResourceBridgeRejected("Embedded resource contract belongs to a foreign Core APK")
    if not set(PACKAGES.values()).issubset({b.get("package") for b in data.get("bindings", [])}) or len(data["bindings"]) > 48:
        raise ResourceBridgeRejected("Incomplete resource binding packages")
    raw = subprocess.run([str(aapt2), "dump", "resources", str(apk)], check=True,
                         capture_output=True, text=True, encoding="utf-8").stdout
    table = parse_resource_dump(raw)
    count = 0
    for binding in data["bindings"]:
        if not binding.get("scalars"):
            package = binding["package"]
            expected = EMPTY_RESOURCE_NAMESPACES.get(package)
            evidence = [r for r in data.get("emptyNamespaceEvidence", []) if r.get("package") == package]
            if (expected is None or binding["arrays"] or binding["indexes"] or len(evidence) != 1 or
                    (evidence[0].get("artifact"), evidence[0].get("version")) != expected or
                    evidence[0].get("symbolsSha256") != digest(b"")):
                raise ResourceBridgeRejected("Empty resource binding without pinned empty R.txt evidence")
        keys = set()
        for row in binding["scalars"]:
            key = row["type"], row["field"]
            if key in keys or row["owner"] != binding["package"] + ".R$" + row["type"] or \
                    table.get(key) != {"id": row["id"], "type": row["type"], "name": row["name"]}:
                raise ResourceBridgeRejected("Actual APK resource ID/name mismatch")
            keys.add(key)
            count += 1
        # Rebuild styleable positions from their named indexes and compare IDs.
        symbols = {"scalars": {(r["type"], r["field"]): 0 for r in binding["scalars"]},
                   "arrays": binding["arrays"], "indexes": binding["indexes"]}
        rebound = bind_symbols(binding["package"], symbols, table)
        if rebound != binding:
            raise ResourceBridgeRejected("Actual APK styleable mapping mismatch")
    return {"scalarFieldsVerified": count,
            "styleableArraysVerified": sum(len(b["arrays"]) for b in data["bindings"]),
            "resourceIdMappingVerified": True, "androidDeviceTested": False}


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest="command", required=True)
    extract = sub.add_parser("extract")
    extract.add_argument("--cache", type=Path, required=True, help="Gradle cache androidx.media3 directory")
    extract.add_argument("--output", type=Path, required=True)
    runtime = sub.add_parser("extract-runtime")
    runtime.add_argument("--runtime", type=Path, required=True)
    runtime.add_argument("--output", type=Path, required=True)
    bind = sub.add_parser("bind")
    for name in ("inputs", "apk", "aapt2", "android-jar", "output"):
        bind.add_argument("--" + name, type=Path, required=True)
    bind.add_argument("--expected-core-sha256", required=True)
    bind.add_argument("--javac", default="javac")
    args = parser.parse_args()
    if args.command == "extract":
        result = extract_resources(args.cache, args.output)
        print("MEDIA_RESOURCE_INPUTS_READY", len(result["inputs"]))
    elif args.command == "extract-runtime":
        result = extract_runtime_resources(args.runtime, args.output)
        print("MEDIA_RUNTIME_RESOURCE_INPUTS_READY", len(result["inputs"]))
    else:
        result = build_r_jar(args.inputs, args.apk, args.expected_core_sha256, args.aapt2, args.android_jar, args.output, args.javac)
        print("MEDIA_RESOURCE_R_BOUND", sum(len(b["scalars"]) for b in result["bindings"]))


if __name__ == "__main__":
    main()

"""Resource extraction, APK ID binding and executable JVM verifier regressions.

The JVM fixture tests generated checks; it does not claim Android inflation.
"""
from io import BytesIO
import json
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest import mock
import zipfile

from media_resource_bridge import (
    APP_PACKAGE, PACKAGES, ResourceBridgeRejected, bind_symbols, build_r_jar,
    contract_source, extract_resources, extract_runtime_resources, load_inputs, parse_resource_dump,
    parse_symbols, r_source, resource_keep_names, verify_binding, verify_apk_mapping,
    verify_runtime_inputs, digest,
)

SYMBOLS = """int attr alpha 0x0
int attr zoom 0x0
int layout player_view 0x0
int style Player_Button 0x0
int[] styleable Player { 0x0, 0x0 }
int styleable Player_alpha 0
int styleable Player_zoom 1
"""
DUMP = """Binary APK
Package name=dev.omniflow.omniflow id=7f
  resource 0x7f010005 attr/alpha
  resource 0x7f010008 attr/zoom
  resource 0x7f02000a layout/player_view
  resource 0x7f030002 style/Player.Button
"""


class MediaResourceBridgeTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)

    def inputs(self):
        cache = self.root / "cache"
        classes = BytesIO()
        with zipfile.ZipFile(classes, "w") as jar:
            jar.writestr("androidx/media3/Implementation.class", b"original implementation")
        for artifact, package in PACKAGES.items():
            p = cache / artifact / "1.9.4/hash" / (artifact + ".aar")
            p.parent.mkdir(parents=True)
            with zipfile.ZipFile(p, "w") as aar:
                aar.writestr("AndroidManifest.xml", '<manifest package="' + package + '"><application><service name="DoNotCopy"/></application></manifest>')
                aar.writestr("classes.jar", classes.getvalue())
                aar.writestr("R.txt", SYMBOLS)
                aar.writestr("res/layout/player_view.xml", "<FrameLayout/>")
                aar.writestr("res/values/styles.xml", '<resources><style name="Player.Button"/></resources>')
        output = self.root / "bridge"
        extract_resources(cache, output)
        return output / "resource-inputs.json"

    def test_extracts_all_real_resource_bytes_but_no_implementation_or_component(self):
        path = self.inputs()
        data, symbols = load_inputs(path)
        self.assertEqual(3, len(symbols))
        for row in data["inputs"]:
            with zipfile.ZipFile(path.parent / row["resourceAar"]) as aar:
                self.assertEqual(b"<FrameLayout/>", aar.read("res/layout/player_view.xml"))
                self.assertNotIn(b"service", aar.read("AndroidManifest.xml"))
                with zipfile.ZipFile(BytesIO(aar.read("classes.jar"))) as jar:
                    self.assertEqual([], jar.namelist())
        self.assertIn("@style/Player.Button", resource_keep_names(path))

    def test_hash_mismatch_or_incomplete_resource_closure_rejected(self):
        path = self.inputs()
        data = json.loads(path.read_text(encoding="utf-8"))
        symbols = path.parent / data["inputs"][0]["symbols"]
        symbols.write_text(SYMBOLS + "int id injected 0\n", encoding="utf-8")
        with self.assertRaisesRegex(ResourceBridgeRejected, "hash/path"):
            load_inputs(path)
        data["inputs"].pop()
        path.write_text(json.dumps(data), encoding="utf-8")
        with self.assertRaisesRegex(ResourceBridgeRejected, "Incomplete"):
            load_inputs(path)

    def test_transitive_style_symbols_resolve_across_all_aars(self):
        path = self.inputs()
        data = json.loads(path.read_text(encoding="utf-8"))
        row = data["inputs"][0]
        archive = path.parent / row["resourceAar"]
        with zipfile.ZipFile(archive) as source:
            members = {n: source.read(n) for n in source.namelist() if n != "res/values/styles.xml"}
        with zipfile.ZipFile(archive, "w") as dest:
            for name, content in members.items():
                dest.writestr(name, content)
        row["resourceAarSha256"] = digest(archive.read_bytes())
        path.write_text(json.dumps(data), encoding="utf-8")
        names = resource_keep_names(path)
        self.assertIn("@style/Player.Button", names)
        self.assertNotIn("@style/Player_Button", names)

    def test_runtime_export_records_exact_versions_hashes_and_deduplicates_variants(self):
        self.inputs()
        runtime = self.root / "runtime"
        runtime.mkdir()
        metadata = []
        for artifact in PACKAGES:
            source = self.root / "cache" / artifact / "1.9.4/hash" / (artifact + ".aar")
            shutil.copyfile(source, runtime / source.name)
            metadata.append({"group": "androidx.media3", "artifact": artifact,
                             "version": "1.9.4", "file": source.name})
        metadata.append(metadata[0])
        (runtime / "dependency-manifest.json").write_text(json.dumps(metadata), encoding="utf-8")
        result = extract_runtime_resources(runtime, self.root / "runtime-bridge")
        self.assertEqual(3, len(result["resolvedRuntime"]))
        self.assertEqual(3, len(result["inputs"]))
        self.assertTrue(all(len(r["sha256"]) == 64 for r in result["resolvedRuntime"]))
        for artifact in PACKAGES:
            with zipfile.ZipFile(runtime / (artifact + ".aar")) as aar:
                (runtime / (artifact + "-classes-0.jar")).write_bytes(aar.read("classes.jar"))
        verify_runtime_inputs(result, runtime)
        (runtime / "unexpected.jar").write_bytes(b"foreign dependency")
        with self.assertRaisesRegex(ResourceBridgeRejected, "closure"):
            verify_runtime_inputs(result, runtime)

    def test_actual_resource_ids_replace_zero_and_styleable_positions_preserved(self):
        binding = bind_symbols("androidx.media3.ui", parse_symbols(SYMBOLS), parse_resource_dump(DUMP))
        self.assertEqual([0x7f010005, 0x7f010008], binding["arrays"]["Player"])
        self.assertEqual(1, binding["indexes"]["Player_zoom"])
        self.assertIn("0x7f02000a", r_source(binding))
        self.assertEqual("Player.Button", next(r["name"] for r in binding["scalars"] if r["type"] == "style"))

    def test_missing_resource_and_wrong_apk_namespace_fail_closed(self):
        table = parse_resource_dump(DUMP)
        del table["layout", "player_view"]
        with self.assertRaisesRegex(ResourceBridgeRejected, "Missing Core"):
            bind_symbols("androidx.media3.ui", parse_symbols(SYMBOLS), table)
        with self.assertRaisesRegex(ResourceBridgeRejected, "Foreign"):
            parse_resource_dump(DUMP.replace(APP_PACKAGE, "foreign.example"))

    def test_framework_and_local_ids_sorted_with_every_index_remapped(self):
        symbols = parse_symbols("""int attr alpha 0x0
int[] styleable Item { 0x0, 0x0101031f, 0x010101a5 }
int styleable Item_alpha 0
int styleable Item_android_alpha 1
int styleable Item_android_color 2
""")
        binding = bind_symbols("androidx.core", symbols, parse_resource_dump(DUMP))
        self.assertEqual([0x010101a5, 0x0101031f, 0x7f010005], binding["arrays"]["Item"])
        self.assertEqual({"Item_android_color": 0, "Item_android_alpha": 1, "Item_alpha": 2}, binding["indexes"])

    def test_missing_styleable_slot_and_duplicate_id_table_are_rejected(self):
        symbols = parse_symbols(SYMBOLS.replace("int styleable Player_zoom 1\n", ""))
        with self.assertRaisesRegex(ResourceBridgeRejected, "Incomplete styleable"):
            bind_symbols("androidx.media3.ui", symbols, parse_resource_dump(DUMP))
        with self.assertRaisesRegex(ResourceBridgeRejected, "Ambiguous"):
            parse_resource_dump(DUMP + "  resource 0x7f020001 layout/player_view\n")

    def test_foreign_apk_hash_rejected_before_tool_execution(self):
        apk = self.root / "foreign.apk"
        apk.write_bytes(b"foreign APK")
        with self.assertRaisesRegex(ResourceBridgeRejected, "Foreign Core APK"):
            build_r_jar(self.root / "absent.json", apk, "0" * 64, self.root / "aapt2",
                        self.root / "android.jar", self.root / "result")

    def test_report_cannot_be_reused_for_different_artifact(self):
        jar, apk, report = (self.root / n for n in ("r.jar", "core.apk", "report.json"))
        jar.write_bytes(b"compiled R")
        apk.write_bytes(b"foreign APK")
        report.write_text(json.dumps({"schemaVersion": 1, "media3Version": "1.9.4",
                                     "coreSha256": "0" * 64, "resourceJarSha256": "0" * 64}), encoding="utf-8")
        with self.assertRaisesRegex(ResourceBridgeRejected, "different APK/JAR"):
            verify_binding(report, jar, apk)

    def test_actual_table_rechecked_and_changed_styleable_rejected(self):
        apk = self.root / "core.apk"
        apk.write_bytes(b"actual core bytes")
        contract = {"schemaVersion": 1, "media3Version": "1.9.4", "coreSha256": digest(apk.read_bytes()),
                    "bindings": [bind_symbols(p, parse_symbols(SYMBOLS), parse_resource_dump(DUMP)) for p in PACKAGES.values()]}
        # AndroidX core-ktx has resource XML but no own R.txt symbols.
        contract["bindings"].append({"package": "androidx.core.ktx", "scalars": [], "arrays": {}, "indexes": {}})
        contract["emptyNamespaceEvidence"] = [{"package": "androidx.core.ktx", "artifact": "core-ktx",
                                                "version": "1.9.0", "symbolsSha256": digest(b"")}]
        with mock.patch("media_resource_bridge.subprocess.run", return_value=mock.Mock(stdout=DUMP)):
            self.assertTrue(verify_apk_mapping(contract, apk, Path("aapt2"))["resourceIdMappingVerified"])
            contract["bindings"][0]["arrays"]["Player"][0] += 1
            with self.assertRaisesRegex(ResourceBridgeRejected, "styleable"):
                verify_apk_mapping(contract, apk, Path("aapt2"))

    def test_same_names_with_different_apk_ids_are_not_accepted(self):
        apk = self.root / "core.apk"
        apk.write_bytes(b"actual core bytes")
        contract = {"schemaVersion": 1, "media3Version": "1.9.4", "coreSha256": digest(apk.read_bytes()),
                    "bindings": [bind_symbols(p, parse_symbols(SYMBOLS), parse_resource_dump(DUMP)) for p in PACKAGES.values()]}
        with mock.patch("media_resource_bridge.subprocess.run", return_value=mock.Mock(stdout=DUMP.replace("0x7f02000a", "0x7f02000b"))):
            with self.assertRaisesRegex(ResourceBridgeRejected, "ID/name"):
                verify_apk_mapping(contract, apk, Path("aapt2"))

    @unittest.skipUnless(shutil.which("javac") and shutil.which("java"), "JDK unavailable")
    def test_generated_verifier_executes_and_rejects_changed_host_or_mutated_styleable(self):
        binding = bind_symbols("androidx.media3.ui", parse_symbols(SYMBOLS), parse_resource_dump(DUMP))
        sources = {
            "androidx/media3/ui/R.java": r_source(binding),
            "dev/omniflow/omniflow/MediaResourceContract.java": contract_source([binding]),
            "android/content/Context.java": '''package android.content;
public class Context {
 public final android.content.res.Resources resources = new android.content.res.Resources();
 public android.content.res.Resources getResources(){return resources;}
 public String getPackageName(){return "dev.omniflow.omniflow";}
}''',
            "android/content/res/Resources.java": '''package android.content.res;
public class Resources {
 public boolean wrong = false;
 private final String[] names={"alpha","zoom","player_view","Player.Button"};
 private final String[] types={"attr","attr","layout","style"};
 private final int[] ids={0x7f010005,0x7f010008,0x7f02000a,0x7f030002};
 public int getIdentifier(String n,String t,String p){for(int i=0;i<ids.length;i++)if(names[i].equals(n)&&types[i].equals(t))return wrong?0:ids[i];return 0;}
 public String getResourceEntryName(int id){for(int i=0;i<ids.length;i++)if(ids[i]==id)return names[i];throw new RuntimeException();}
 public String getResourceTypeName(int id){for(int i=0;i<ids.length;i++)if(ids[i]==id)return types[i];throw new RuntimeException();}
 public String getResourcePackageName(int id){return "dev.omniflow.omniflow";}
}''',
            "Harness.java": '''public class Harness {
 public static void main(String[] args) {
  android.content.Context c=new android.content.Context();ClassLoader l=Harness.class.getClassLoader();
  if(!dev.omniflow.omniflow.MediaResourceContract.verify(c,l))throw new AssertionError("valid IDs refused");
  c.resources.wrong=true;
  if(dev.omniflow.omniflow.MediaResourceContract.verify(c,l))throw new AssertionError("foreign mapping accepted");
  c.resources.wrong=false;androidx.media3.ui.R.styleable.Player[0]=123;
  if(dev.omniflow.omniflow.MediaResourceContract.verify(c,l))throw new AssertionError("mutated styleable accepted");
  androidx.media3.ui.R.styleable.Player[0]=0x7f010005;androidx.media3.ui.R.styleable.Player_zoom=0;
  if(dev.omniflow.omniflow.MediaResourceContract.verify(c,l))throw new AssertionError("mutated styleable index accepted");
 }
}'''}
        paths = []
        for name, code in sources.items():
            p = self.root / "src" / name
            p.parent.mkdir(parents=True, exist_ok=True)
            p.write_text(code, encoding="utf-8")
            paths.append(p)
        classes = self.root / "classes"
        classes.mkdir()
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", str(classes), *map(str, paths)], check=True, capture_output=True)
        subprocess.run(["java", "-cp", str(classes), "Harness"], check=True, capture_output=True)


if __name__ == "__main__":
    unittest.main()

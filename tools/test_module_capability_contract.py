"""Guard native capability IDs against the build catalog and Core-only staging.

Run: python -m unittest discover -s tools -p test_module_capability_contract.py -v
This test deliberately does not treat a declared capability as a runnable module.
"""
import json
from pathlib import Path
import re
import unittest

ROOT = Path(__file__).resolve().parents[1]


class ModuleCapabilityContractTest(unittest.TestCase):
    def test_signed_catalog_and_native_ids_match_exactly(self):
        registry = json.loads((ROOT / "modules/catalog.json").read_text(encoding="utf-8"))
        self.assertEqual(registry["schemaVersion"], 1)
        self.assertEqual(registry["capabilityProtocolVersion"], 1)
        native = (ROOT / "native/android/ModuleCatalog.kt").read_text(encoding="utf-8")
        entries = re.findall(
            r'ModuleDefinition\\(\\s*(BROWSER|"[a-z]+"),.*?setOf\\(([^)]*)\\)',
            native, re.S
        )
        actual = {}
        for module, capabilities in entries:
            module_id = "browser" if module == "BROWSER" else module.strip('"')
            self.assertNotIn(module_id, actual, module_id)
            actual[module_id] = set(re.findall(r'"([a-z][a-z0-9_.]*)"', capabilities))
        expected = {m["id"]: set(m["capabilities"]) for m in registry["modules"]}
        self.assertEqual(actual, expected)
        core_code = (ROOT / "native/android/ModuleCapabilityProtocolV1.kt"
                     ).read_text(encoding="utf-8")
        declared = re.search(r'val coreCapabilities: Set<String> = setOf\\((.*?)\\)', core_code, re.S)
        self.assertIsNotNone(declared)
        self.assertEqual(set(re.findall(r'"([a-z][a-z0-9_.]*)"', declared.group(1))),
                         set(registry["core"]["capabilities"]))
        all_caps = list(registry["core"]["capabilities"])
        for module in registry["modules"]:
            all_caps.extend(module["capabilities"])
        self.assertEqual(len(set(all_caps)), len(all_caps))

    def test_core_owns_protocol_and_bootstraps_include_tests(self):
        owned = json.loads((ROOT / "modules/source_owners.json").read_text(encoding="utf-8"))
        self.assertEqual(owned["sources"]["native/android/ModuleCapabilityProtocolV1.kt"], "core")
        for script in ("scripts/bootstrap.sh", "scripts/bootstrap.ps1"):
            source = (ROOT / script).read_text(encoding="utf-8")
            for name in ("ModuleCapabilityProtocolV1.kt", "ModuleCapabilityProtocolChecks.kt",
                         "ModuleCapabilityProtocolTest.kt"):
                self.assertIn(name, source, (script, name))
        native = (ROOT / "native/android/MainActivity.kt").read_text(encoding="utf-8")
        self.assertIn('"getModuleCapabilities" ->', native)
        self.assertIn('"resolveModuleCapability" ->', native)
        self.assertIn('ModulePreferences.resolveCapability(', native)

    def test_discovery_distinguishes_missing_from_disabled(self):
        code = (ROOT / "native/android/ModuleCapabilityProtocolV1.kt"
                ).read_text(encoding="utf-8")
        for status in ("AVAILABLE", "UNKNOWN_CAPABILITY", "MODULE_NOT_INSTALLED",
                       "MODULE_DISABLED", "MODULE_INCOMPATIBLE", "PERMISSION_DENIED",
                       "USER_CANCELLED", "INVALID_ARGUMENTS", "EXECUTION_FAILED",
                       "HOST_DETACHED"):
            self.assertIn('const val ' + status + ' = "' + status + '"', code)
        self.assertLess(code.index("provider.id !in installedModules"),
                        code.index("provider.canDisable && provider.id in disabledModules"))
        self.assertLess(code.index("provider.canDisable && provider.id in disabledModules"),
                        code.index("requestedVersion != VERSION"))
        self.assertIn('"ok" to (code == Code.AVAILABLE)', code)
        self.assertIn('if (code == Code.AVAILABLE) data else emptyMap', code)


if __name__ == "__main__":
    unittest.main()

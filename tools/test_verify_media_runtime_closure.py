import json
from pathlib import Path
import tempfile
import unittest

from tools.verify_media_runtime_closure import inspect_closure, load_optional_proof, main, sha256
from tools.verify_zip_binary_compatibility import DexImage


class RuntimeClosureTest(unittest.TestCase):
    def test_unreadable_archive_produces_failure_report(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            archive, output = root/'invalid.zip', root/'report.json'
            archive.write_bytes(b'not a zip')
            self.assertEqual(1, main(['--core', str(archive), '--module', str(archive), '--output', str(output)]))
            self.assertEqual('AUDIT_ERROR', json.loads(output.read_text(encoding='utf-8'))['status'])

    def test_android_support_is_external_but_framework_is_deferred(self):
        image = DexImage(type_uses={('Lfeature/Player;', 'Landroid/support/v4/media/MediaDescriptionCompat;'),
                                    ('Lfeature/Player;', 'Landroid/view/View;')})
        result = inspect_closure(DexImage(), image, {})
        self.assertEqual(1, result['hardMissingCount'])
        self.assertEqual('Landroid/support/v4/media/MediaDescriptionCompat;', result['hardMissing'][0]['descriptor'])

    def test_array_component_signature_and_supertype_are_checked(self):
        image = DexImage(classes={'Lfeature/Child;': (1, ('Lexternal/Parent;',))},
                         methods={('Lfeature/Child;', 'read', '()[Lexternal/Result;'): 1},
                         type_uses={('Lfeature/Child;', '[[Lexternal/ArrayItem;')})
        result = inspect_closure(DexImage(), image, {})
        self.assertEqual({'Lexternal/Parent;', 'Lexternal/Result;', 'Lexternal/ArrayItem;'},
                         {row['descriptor'] for row in result['hardMissing']})

    def test_core_and_zip_definitions_close_class_references(self):
        module = DexImage(classes={'Lfeature/Local;': (1, ())},
                          type_uses={('Lfeature/Test;', 'Lfeature/Local;'), ('Lfeature/Test;', 'Lcore/Service;')})
        result = inspect_closure(DexImage(classes={'Lcore/Service;': (1, ())}), module, {})
        self.assertEqual(0, result['hardMissingCount'])
        self.assertFalse(result['releaseGate'])

    def test_exact_optional_caller_allowed_but_new_caller_is_hard_missing(self):
        proof = {'Lsun/misc/Unsafe;': {'allowedCallers': ['Lreviewed/Helper;'], 'librarySha256': 'a' * 64}}
        image = DexImage(type_uses={('Lreviewed/Helper;', 'Lsun/misc/Unsafe;')})
        self.assertEqual(1, inspect_closure(DexImage(), image, proof)['optionalMissingCount'])
        image.type_uses.add(('Lfeature/Unreviewed;', 'Lsun/misc/Unsafe;'))
        result = inspect_closure(DexImage(), image, proof)
        self.assertEqual(1, result['hardMissingCount'])
        self.assertEqual(['Lfeature/Unreviewed;'], result['hardMissing'][0]['unexpectedOptionalCallers'])

    def test_member_argument_class_is_checked_even_when_owner_exists(self):
        image = DexImage(uses={('Lfeature/Caller;', 'method', ('Lcore/Service;', 'take', '(Lexternal/Argument;)V'), 0x6e)})
        core = DexImage(classes={'Lcore/Service;': (1, ())})
        self.assertEqual('Lexternal/Argument;', inspect_closure(core, image, {})['hardMissing'][0]['descriptor'])

    def test_library_or_evidence_tampering_disables_optional_proof(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            library, evidence, proof_file = root/'lib.jar', root/'javap.txt', root/'proof.json'
            library.write_bytes(b'audited-library')
            evidence.write_text('audited bytecode guards', encoding='utf-8')
            proof = {'schemaVersion': 2, 'status': 'STATIC_GUARDS_VERIFIED_NOT_DEVICE_EXECUTED',
                     'artifacts': [{'path': str(library), 'sha256': sha256(library)}],
                     'evidenceFiles': [{'file': str(evidence), 'sha256': sha256(evidence)}],
                     'guardedReferences': [{'descriptor': 'Lsun/misc/Unsafe;', 'allowedCallers': ['Lreviewed/Helper;'],
                                             'librarySha256': sha256(library)}]}
            proof_file.write_text(json.dumps(proof), encoding='utf-8')
            self.assertTrue(load_optional_proof(proof_file)[1])
            library.write_bytes(b'changed-library')
            self.assertFalse(load_optional_proof(proof_file)[1])
            library.write_bytes(b'audited-library')
            evidence.write_text('changed evidence', encoding='utf-8')
            self.assertFalse(load_optional_proof(proof_file)[1])

    def test_wildcard_caller_is_rejected(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            library = root/'lib.jar'
            library.write_bytes(b'audited')
            proof = {'schemaVersion': 2, 'status': 'STATIC_GUARDS_VERIFIED_NOT_DEVICE_EXECUTED',
                     'artifacts': [{'path': str(library), 'sha256': sha256(library)}],
                     'evidenceFiles': [{'file': str(library), 'sha256': sha256(library)}],
                     'guardedReferences': [{'descriptor': 'Lsun/misc/Unsafe;', 'allowedCallers': ['Lreviewed/*;'],
                                             'librarySha256': sha256(library)}]}
            path = root/'proof.json'
            path.write_text(json.dumps(proof), encoding='utf-8')
            self.assertFalse(load_optional_proof(path)[1])


if __name__ == '__main__':
    unittest.main()

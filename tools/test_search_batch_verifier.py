from pathlib import Path
import tempfile
import unittest
from unittest import mock
import verify_search_batch as verifier
class SearchBatchVerifierTest(unittest.TestCase):
    def test_java_versions(self):
        self.assertEqual(17,verifier.java_major('openjdk version "17.0.9"'))
        self.assertEqual(8,verifier.java_major('java version "1.8.0_202"'))
        self.assertIsNone(verifier.java_major('unknown'))
    def test_all_missing_blockers_reported(self):
        with tempfile.TemporaryDirectory() as temp, mock.patch.dict(verifier.os.environ,{},clear=True),mock.patch.object(verifier.shutil,'which',return_value=None):
            blockers,gradle=verifier.preflight(Path(temp),'missing')
            self.assertEqual(4,len(blockers));self.assertIsNone(gradle)
    def test_fingerprint_tracks_source_not_generated_or_secrets(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);p=root/'apps/search/app/src/Main.kt';p.parent.mkdir(parents=True);p.write_bytes(b'initial\n')
            a=verifier.source_fingerprint(root)
            generated=root/'apps/search/app/build/output.kt';generated.parent.mkdir(parents=True);generated.write_bytes(b'generated')
            (root/'apps/search/local.properties').write_text('sdk.dir=/private/path',encoding='utf-8')
            self.assertEqual(a,verifier.source_fingerprint(root))
            p.write_bytes(b'changed\n');self.assertNotEqual(a,verifier.source_fingerprint(root))
    def test_fingerprint_normalizes_windows_newlines(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);p=root/'apps/search/Main.kt';p.parent.mkdir(parents=True);p.write_bytes(b'a\nb\n')
            first=verifier.source_fingerprint(root);p.write_bytes(b'a\r\nb\r\n');self.assertEqual(first,verifier.source_fingerprint(root))
if __name__=='__main__':unittest.main()

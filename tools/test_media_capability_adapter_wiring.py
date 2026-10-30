"""Guard Media M1 ABI and full-host source synchronization without Android SDK."""
import json
import pathlib
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[1]


class MediaCapabilityAdapterWiringTest(unittest.TestCase):
    def test_media_owns_real_adapter_while_core_owns_wire(self):
        sources = json.loads((ROOT / 'modules/source_owners.json').read_text(encoding='utf-8'))['sources']
        self.assertEqual(sources['native/android/MediaCapabilityPortAdapter.kt'], 'media')
        self.assertEqual(sources['native/android/MediaCapabilityRouter.kt'], 'core')
        self.assertEqual(sources['native/android/MediaCapabilityProtocolV1.kt'], 'core')

    def test_full_host_bootstraps_include_adapter_and_tests(self):
        for path in ('scripts/bootstrap.sh', 'scripts/bootstrap.ps1'):
            text = (ROOT / path).read_text(encoding='utf-8')
            self.assertIn('MediaCapabilityPortAdapter.kt', text)
            self.assertIn('MediaCapabilityPortAdapterTest.kt', text)

    def test_adapter_uses_existing_media_engine_and_replays_journal(self):
        source = (ROOT / 'native/android/MediaCapabilityPortAdapter.kt').read_text(encoding='utf-8')
        for symbol in ('class MediaCapabilityPortAdapter : MediaCapabilityPort',
                       'MediaOfflineDownloads.enqueue(', 'MediaOfflineDownloads.pause(',
                       'MediaOfflineDownloads.resume(', 'MediaOfflineDownloads.retry(',
                       'MediaOfflineDownloads.remove(', 'MediaOfflineDownloads.listSource(',
                       'MediaCapabilityMutationLedger.begin(',
                       'MediaCapabilityMutationLedger.complete(', 'MediaSavedCandidateMatch.sameLocationDifferentQuery('):
            self.assertIn(symbol, source)
        self.assertNotIn('MediaSniffer', source)
        self.assertNotIn('MediaRequestContext', source)
        self.assertIn('Context.MODE_PRIVATE', source)
        self.assertIn('putString(key, encoded(request, pending)).commit()', source)
        self.assertLess(source.index('MediaCapabilityMutationLedger.begin('),
                        source.index('MediaOfflineDownloads.enqueue('))


if __name__ == '__main__':
    unittest.main()

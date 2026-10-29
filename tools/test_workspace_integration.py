"""Source wiring guards; NOT a substitute for Flutter/Gradle/Android execution."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[1]


def read(path):
    return (ROOT / path).read_text(encoding='utf-8-sig')


class WorkspaceIntegrationTests(unittest.TestCase):
    def test_native_mailbox_is_created_before_flutter_engine(self):
        source = read('native/android/MainActivity.kt')
        start = source.index('override fun onCreate(')
        body = source[start:source.index('override fun onNewIntent(', start)]
        self.assertLess(body.index('captureWorkspaceLaunch(intent)'), body.index('super.onCreate('))
        capture = source[source.index('private fun captureWorkspaceLaunch('):
                         source.index('private fun todoItemIdFor(')]
        self.assertIn('workspaceLaunches.offer(', capture)
        self.assertIn('OptionalFeaturePorts.ai(app)', capture)
        self.assertIn('consumeFreshPermit(app, requestId, input)', capture)
        self.assertIn('getOrDefault(false)', capture)
        self.assertLess(capture.index('if (requestId == null)'), capture.index('background({'))
        self.assertIn('if (generation != workspaceGeneration)', capture)
        self.assertIn('aiAutoSendAllowed = result.getOrDefault(false)', capture)
        adapter = read('native/android/RouterAiDraftPortAdapter.kt')
        self.assertIn('takeFreshAutomaticPermit(requestId, originalInput)', adapter)
        self.assertNotIn('getBooleanExtra(', capture)
        self.assertIn('"getWorkspaceLaunch"', source)
        self.assertIn('"ackWorkspaceLaunch"', source)
        self.assertIn('workspaceLaunches.acknowledge(requestId)', source)
        self.assertIn('"workspaceLaunchUpdated"', source)
        self.assertNotIn('"updateHomeMail"', source)
        self.assertNotIn('retireLegacyMailSnapshot', source)

    def test_callback_is_only_a_wakeup_not_direct_navigation(self):
        source = read('lib/src/workspace/workspace_bridge.dart')
        self.assertIn('channel.setMethodCallHandler', source)
        self.assertIn('unawaited(retry())', source)
        code = '\n'.join(line for line in source.splitlines()
                         if not line.lstrip().startswith('//'))
        self.assertNotIn('Navigator.', code)
        pump = read('lib/src/workspace/workspace_launch.dart')
        self.assertIn('await _navigate(launch.destination)', pump)
        self.assertIn('await _transport.acknowledge(launch.requestId)', pump)
        self.assertIn('attempts > 16', pump)
        self.assertNotIn('Timer.periodic', pump)

    def test_single_root_and_explicit_search_configuration(self):
        source = read('lib/main.dart')
        self.assertIn("initialRoute: '/'", source)
        self.assertIn('home: FullWorkspacePages.destination(', source)
        self.assertIn('const RouterSettingsPage(searchOnly: true)',
                      read('lib/src/workspace/full_workspace_pages.dart'))
        self.assertIn('navigator.pushNamedAndRemoveUntil<void>(destination.route', source)
        self.assertNotIn('MailAccountsPage', source)
        self.assertNotIn('home_page.dart', source)

    def test_router_entry_preserves_laziness_and_existing_ime_contract(self):
        source = read('native/android/RouterEntryActivity.kt')
        self.assertIn('FloatingSearchPanel', source)
        self.assertIn('floatingPanel.finishSources', source)
        panel = read('native/android/FloatingSearchPanel.kt')
        self.assertIn('sourceTile("设置","settings"', panel)
        self.assertIn('切换本次搜索来源', panel)
        self.assertIn('WorkspaceDestination.SEARCH_CONFIG.wireValue', source)
        self.assertIn('SOFT_INPUT_ADJUST_RESIZE', source)
        self.assertIn('EditorInfo.IME_ACTION_SEARCH', source)
        self.assertIn('pendingSubmission = query.text.toString()', source)
        self.assertIn('NativeRouteStore.resolve(input, chosen, loaded, honorAlias)', source)
        for forbidden in ('FlutterEngine(', 'WebView(', 'ExoPlayer(', 'LegacyMailRetirement'):
            self.assertNotIn(forbidden, source)
        helper = source.split('private fun openSearchConfiguration()', 1)[1].split(
            'private fun openFlutterHost()', 1)[0]
        self.assertNotRegex(helper, r'(?m)^\s*finish\(\)')
        self.assertIn('launchRequested = null', helper)

    def test_source_configuration_reuses_existing_rule_writer(self):
        source = read('lib/src/pages/router_settings_page.dart')
        self.assertIn('final bool searchOnly;', source)
        self.assertIn('RuleManagerPage(initialRules: rules, repository: _repository)', source)
        self.assertIn('if (rules == null || _managingRules) return', source)
        self.assertIn('不会自动覆盖原有规则', source)
        self.assertNotIn('MailAccountsPage', source)
        self.assertNotIn('SharedPreferences', source)

    def test_both_generators_copy_the_exact_sources_and_tests(self):
        for path in ('scripts/bootstrap.sh', 'scripts/bootstrap.ps1'):
            source = read(path)
            for name in ('WorkspaceContract.kt', 'WorkspaceContractTest.kt', 'WorkspaceContractChecks.kt'):
                self.assertIn(name, source)
            self.assertNotIn('retire_mail_host.py', source)
            self.assertNotIn('appAuthRedirectScheme', source)

    def test_production_contract_has_no_heavy_dependencies(self):
        source = read('native/android/WorkspaceContract.kt')
        self.assertIn('enum class WorkspaceDestination', source)
        self.assertIn('class WorkspaceLaunchMailbox', source)
        for forbidden in ('import android.', 'import io.flutter', 'SharedPreferences', 'HttpClient(', 'WebView('):
            self.assertNotIn(forbidden, source)


if __name__ == '__main__':
    unittest.main()

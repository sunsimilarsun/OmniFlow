#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
command -v flutter >/dev/null || { echo '请先安装 Flutter SDK，并加入 PATH' >&2; exit 1; }
if [[ ! -d "$root/android" ]]; then
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  flutter create --no-pub --platforms=android --org dev.omniflow --project-name omniflow "$tmp/omniflow"
  cp -R "$tmp/omniflow/android" "$root/android"
  [[ ! -f "$tmp/omniflow/.metadata" ]] || cp "$tmp/omniflow/.metadata" "$root/.metadata"
fi

# Every production Kotlin/Dart source must have one explicit Core/feature owner.
python3 "$root/tools/module_boundary_guard.py" --root "$root"

# Check content conflicts before the existing root-source copy steps.
python3 "$root/scripts/sync_content_sources.py" --project "$root"

main_dir="$root/android/app/src/main"
kotlin_dir="$main_dir/kotlin/dev/omniflow/omniflow"
mkdir -p "$kotlin_dir" "$main_dir/res/xml" "$main_dir/res/values"
for retired in ModuleInstallActivity.kt ModuleSplitApkInspector.kt ModuleSplitInstallPolicy.kt BrowserSplitInstallPolicy.kt; do
  rm -f -- "$kotlin_dir/$retired"
done
for retired in ModuleInstallJournalTest.kt ModuleSplitInstallPolicyTest.kt BrowserSplitInstallPolicyTest.kt BrowserSplitInstallChecks.kt; do
  rm -f -- "$root/android/app/src/test/kotlin/dev/omniflow/omniflow/$retired"
done
python3 "$root/tools/module_build_profile.py" --repo "$root" --profile full   --output "$main_dir/assets/omniflow/module_profile.json"
cp "$root/native/android/MainActivity.kt" "$kotlin_dir/MainActivity.kt"
cp "$root/native/android/ModuleCatalog.kt" "$kotlin_dir/ModuleCatalog.kt"
cp "$root/native/android/ModulePreferences.kt" "$kotlin_dir/ModulePreferences.kt"
for host_source in ModuleBuildProfile.kt WorkspaceFeatureBridge.kt WorkspaceFeatureHost.kt; do
  cp "$root/native/android/$host_source" "$kotlin_dir/$host_source"
done
for core_port in ZipProbePolicy.kt ZipProbeRuntime.kt ZipProbeInstallActivity.kt ZipProbeOperation.kt HostedBrowserScreen.kt ZipMediaEntrypoint.kt ModuleHostContractV1.kt HostedModuleScreen.kt ModuleHostActivity.kt ModuleHostService.kt ModuleSystemComponentSwitch.kt HomeModuleMutationGuard.kt OmniHostApplication.kt OmniHostComponentFactory.kt BrowserHostActivity.kt FeatureEntryPoints.kt OptionalFeaturePorts.kt HomeProjectionContracts.kt TodoHomeProjectionPublisher.kt ModuleCapabilityProtocolV1.kt MediaCapabilityProtocolV1.kt MediaCapabilityRouter.kt ExternalMediaRoutePolicy.kt ExternalMediaLauncher.kt; do
  cp "$root/native/android/$core_port" "$kotlin_dir/$core_port"
done
for task_source in TodoStore.kt TodoReminders.kt TodoBridge.kt; do
  cp "$root/native/android/$task_source" "$kotlin_dir/$task_source"
done
cp "$root/native/android/ActionBridge.kt" "$kotlin_dir/ActionBridge.kt"
cp "$root/native/android/ActionRequestPolicy.kt" "$kotlin_dir/ActionRequestPolicy.kt"
cp "$root/native/android/WorkspaceContract.kt" "$kotlin_dir/WorkspaceContract.kt"
cp "$root/native/android/RouterAiDraftStore.kt" "$kotlin_dir/RouterAiDraftStore.kt"
cp "$root/native/android/RouterAiDraftPortAdapter.kt" "$kotlin_dir/RouterAiDraftPortAdapter.kt"
cp "$root/native/android/RouterAiDraftBridge.kt" "$kotlin_dir/RouterAiDraftBridge.kt"
cp "$root/native/android/SearchUiContract.kt" "$kotlin_dir/SearchUiContract.kt"
cp "$root/native/android/OmniUiPreferences.kt" "$kotlin_dir/OmniUiPreferences.kt"
cp "$root/native/android/OmniNativeUi.kt" "$kotlin_dir/OmniNativeUi.kt"
cp "$root/native/android/FloatingSearchPanel.kt" "$kotlin_dir/FloatingSearchPanel.kt"
cp "$root/native/android/BrowserChromePanel.kt" "$kotlin_dir/BrowserChromePanel.kt"
cp "$root/native/android/BrowserGestureController.kt" "$kotlin_dir/BrowserGestureController.kt"
cp "$root/native/android/BrowserBookmarkStore.kt" "$kotlin_dir/BrowserBookmarkStore.kt"
cp "$root/native/android/NativeRouteDispatch.kt" "$kotlin_dir/NativeRouteDispatch.kt"
cp "$root/native/android/RouterEntryActivity.kt" "$kotlin_dir/RouterEntryActivity.kt"
cp "$root/native/android/ContentShareActivity.kt" "$kotlin_dir/ContentShareActivity.kt"
cp "$root/native/android/OmniHomeActivity.kt" "$kotlin_dir/OmniHomeActivity.kt"
# Older build directories may still contain the removed external mail delegate.
rm -f "$kotlin_dir/MailActions.kt"
cp "$root/native/android/HomeSnapshotStore.kt" "$kotlin_dir/HomeSnapshotStore.kt"
cp "$root/native/android/HomeProjectionPortAdapter.kt" "$kotlin_dir/HomeProjectionPortAdapter.kt"
cp "$root/native/android/HomeFocusNativePublisher.kt" "$kotlin_dir/HomeFocusNativePublisher.kt"
cp "$root/native/android/HomeLayoutStore.kt" "$kotlin_dir/HomeLayoutStore.kt"
cp "$root/native/android/HomeLayoutModel.kt" "$kotlin_dir/HomeLayoutModel.kt"
cp "$root/native/android/HomeGesturePolicy.kt" "$kotlin_dir/HomeGesturePolicy.kt"
cp "$root/native/android/HomeGestureLayout.kt" "$kotlin_dir/HomeGestureLayout.kt"
cp "$root/native/android/HomeWidgetState.kt" "$kotlin_dir/HomeWidgetState.kt"
cp "$root/native/android/HomeWidgetCoordinator.kt" "$kotlin_dir/HomeWidgetCoordinator.kt"
cp "$root/native/android/HomeUi.kt" "$kotlin_dir/HomeUi.kt"
cp "$root/native/android/NativeRouteStore.kt" "$kotlin_dir/NativeRouteStore.kt"
cp "$root/native/android/BrowserUrlPolicy.kt" "$kotlin_dir/BrowserUrlPolicy.kt"
cp "$root/native/android/BrowserHistoryStore.kt" "$kotlin_dir/BrowserHistoryStore.kt"
cp "$root/native/android/BrowserActivity.kt" "$kotlin_dir/BrowserActivity.kt"
cp "$root/native/android/MediaSniffer.kt" "$kotlin_dir/MediaSniffer.kt"
cp "$root/native/android/MediaRequestContext.kt" "$kotlin_dir/MediaRequestContext.kt"
cp "$root/native/android/MediaProbePolicy.kt" "$kotlin_dir/MediaProbePolicy.kt"
cp "$root/native/android/MediaProbeVerifier.kt" "$kotlin_dir/MediaProbeVerifier.kt"
cp "$root/native/android/MediaPlayerActivity.kt" "$kotlin_dir/MediaPlayerActivity.kt"
cp "$root/native/android/MediaWorkspaceBridge.kt" "$kotlin_dir/MediaWorkspaceBridge.kt"
cp "$root/native/android/PlaybackUiState.kt" "$kotlin_dir/PlaybackUiState.kt"
cp "$root/native/android/PlaybackSessionOwner.kt" "$kotlin_dir/PlaybackSessionOwner.kt"
cp "$root/native/android/MediaPlaylistStore.kt" "$kotlin_dir/MediaPlaylistStore.kt"
cp "$root/native/android/MediaPlaylistUi.kt" "$kotlin_dir/MediaPlaylistUi.kt"
cp "$root/native/android/MediaEntryState.kt" "$kotlin_dir/MediaEntryState.kt"
cp "$root/native/android/DownloadTaskProjection.kt" "$kotlin_dir/DownloadTaskProjection.kt"
cp "$root/native/android/MediaPlayerPanel.kt" "$kotlin_dir/MediaPlayerPanel.kt"
cp "$root/native/android/PlayerModeController.kt" "$kotlin_dir/PlayerModeController.kt"
cp "$root/native/android/PlayerPipActionReceiver.kt" "$kotlin_dir/PlayerPipActionReceiver.kt"
cp "$root/native/android/MediaPlaybackCache.kt" "$kotlin_dir/MediaPlaybackCache.kt"
cp "$root/native/android/MediaOfflineDownloads.kt" "$kotlin_dir/MediaOfflineDownloads.kt"
cp "$root/native/android/MediaAdaptiveExport.kt" "$kotlin_dir/MediaAdaptiveExport.kt"
cp "$root/native/android/MediaCapabilityPortAdapter.kt" "$kotlin_dir/MediaCapabilityPortAdapter.kt"
cp "$root/native/android/MediaZipEntry.kt" "$kotlin_dir/MediaZipEntry.kt"
cp "$root/native/android/MediaRecentItems.kt" "$kotlin_dir/MediaRecentItems.kt"
cp "$root/native/android/MediaDownloadPresentation.kt" "$kotlin_dir/MediaDownloadPresentation.kt"
cp "$root/native/android/MediaOfflinePolicy.kt" "$kotlin_dir/MediaOfflinePolicy.kt"
cp "$root/native/android/MediaSavedCandidateMatch.kt" "$kotlin_dir/MediaSavedCandidateMatch.kt"
cp "$root/native/android/MediaPendingSaveGuard.kt" "$kotlin_dir/MediaPendingSaveGuard.kt"
cp "$root/native/android/MediaStoragePolicy.kt" "$kotlin_dir/MediaStoragePolicy.kt"
cp "$root/native/android/MediaHlsScope.kt" "$kotlin_dir/MediaHlsScope.kt"
cp "$root/native/android/MediaHlsHeaderIndex.kt" "$kotlin_dir/MediaHlsHeaderIndex.kt"
cp "$root/native/android/MediaNetworkStats.kt" "$kotlin_dir/MediaNetworkStats.kt"
cp "$root/native/android/MediaRangeOverlapLedger.kt" "$kotlin_dir/MediaRangeOverlapLedger.kt"
cp "$root/native/android/MediaDownloadService.kt" "$kotlin_dir/MediaDownloadService.kt"
cp "$root/native/android/MediaDownloadsActivity.kt" "$kotlin_dir/MediaDownloadsActivity.kt"
cp "$root/native/android/MediaDownloadSelectionUi.kt" "$kotlin_dir/MediaDownloadSelectionUi.kt"
cp "$root/native/android/MediaDownloadListPolicy.kt" "$kotlin_dir/MediaDownloadListPolicy.kt"
cp "$root/native/android/BrowserAdBlockPolicy.kt" "$kotlin_dir/BrowserAdBlockPolicy.kt"
cp "$root/native/android/BrowserSitePreferences.kt" "$kotlin_dir/BrowserSitePreferences.kt"
cp "$root/native/android/BrowserContentScripts.kt" "$kotlin_dir/BrowserContentScripts.kt"
cp "$root/native/android/BrowserAbpRules.kt" "$kotlin_dir/BrowserAbpRules.kt"
cp "$root/native/android/BrowserSubscriptionManager.kt" "$kotlin_dir/BrowserSubscriptionManager.kt"
cp "$root/native/android/BrowserSubscriptionsActivity.kt" "$kotlin_dir/BrowserSubscriptionsActivity.kt"
# Batch B: exact root-package production source map (files remain non-authoritative).
for batch_b_source in BrowserOpenDataBatchPreflight.kt BrowserOpenDataBookmarks.kt BrowserOpenDataChanges.kt BrowserOpenDataFilters.kt BrowserOpenDataScriptIndex.kt BrowserOpenDataScripts.kt BrowserOpenDataStorageContract.kt HomePortableLayout.kt HomePortableLayoutJson.kt HomePortableStoragePlan.kt MediaPortableJsonGuard.kt MediaPortableManifest.kt MediaPortablePreflight.kt MediaTaskProjection.kt PortableTodoCalendar.kt PortableTodoJson.kt PortableTodoJsonGuard.kt PortableTodoLegacyAudit.kt PortableTodoLegacySqliteCapture.kt PortableTodoModel.kt PortableTodoReconcile.kt PortableTodoRestorePlan.kt PortableTodoS00Interop.kt PortableTodoStorageHandshake.kt RouterOpenConfig.kt; do
  cp "$root/native/android/$batch_b_source" "$kotlin_dir/$batch_b_source"
done

test_dir="$root/android/app/src/test/kotlin/dev/omniflow/omniflow"
mkdir -p "$test_dir"
# Batch B: exact root-package test source map; content tests use sync_content_sources.py.
for batch_b_test in BrowserOpenDataB1ContractTest.kt BrowserOpenDataTest.kt HomePortableLayoutChecks.kt HomePortableLayoutTest.kt MediaPortableJsonGuardTest.kt MediaPortableManifestTest.kt MediaPortableManifestV2Test.kt MediaPortablePreflightTest.kt MediaTaskProjectionTest.kt PortableTodoCodecTest.kt PortableTodoCompatibilityTest.kt PortableTodoContinuityTest.kt PortableTodoLegacySqliteCaptureTest.kt RouterOpenConfigChecks.kt RouterOpenConfigTest.kt; do
  cp "$root/native/android/test/$batch_b_test" "$test_dir/$batch_b_test"
done

cp "$root/native/android/test/BrowserAbpRulesTest.kt" "$test_dir/BrowserAbpRulesTest.kt"
cp "$root/native/android/test/ModuleCatalogChecks.kt" "$test_dir/ModuleCatalogChecks.kt"
cp "$root/native/android/test/ModuleCatalogTest.kt" "$test_dir/ModuleCatalogTest.kt"
cp "$root/native/android/test/ModuleHostTestFixtures.kt" "$test_dir/ModuleHostTestFixtures.kt"
cp "$root/native/android/test/ModuleHostLifecycleTest.kt" "$test_dir/ModuleHostLifecycleTest.kt"
cp "$root/native/android/test/BrowserHostFailureTest.kt" "$test_dir/BrowserHostFailureTest.kt"
cp "$root/native/android/test/NativeSearchUtilitiesTest.kt" "$test_dir/NativeSearchUtilitiesTest.kt"
cp "$root/native/android/test/NativeShortcutSearchTest.kt" "$test_dir/NativeShortcutSearchTest.kt"
cp "$root/native/android/test/NativeSearchProvidersTest.kt" "$test_dir/NativeSearchProvidersTest.kt"
cp "$root/native/android/test/SystemSearchBridgeTest.kt" "$test_dir/SystemSearchBridgeTest.kt"
cp "$root/native/android/test/NativeSearchIconResolverTest.kt" "$test_dir/NativeSearchIconResolverTest.kt"
cp "$root/native/android/test/OmniUiPreferencesTest.kt" "$test_dir/OmniUiPreferencesTest.kt"
cp "$root/native/android/test/FloatingSearchPanelTest.kt" "$test_dir/FloatingSearchPanelTest.kt"
cp "$root/native/android/test/RouterInsetsPolicyTest.kt" "$test_dir/RouterInsetsPolicyTest.kt"
cp "$root/native/android/test/CoreModuleProviderTest.kt" "$test_dir/CoreModuleProviderTest.kt"
cp "$root/native/android/test/MediaCapabilityRouterTest.kt" "$test_dir/MediaCapabilityRouterTest.kt"
cp "$root/native/android/test/ZipSignedProviderVerificationTest.kt" "$test_dir/ZipSignedProviderVerificationTest.kt"
cp "$root/native/android/test/ZipModuleRemovalTest.kt" "$test_dir/ZipModuleRemovalTest.kt"
cp "$root/native/android/test/ZipModuleUninstallUiTest.kt" "$test_dir/ZipModuleUninstallUiTest.kt"
cp "$root/native/android/test/ModulePreferencesTest.kt" "$test_dir/ModulePreferencesTest.kt"
cp "$root/native/android/test/ModuleBuildProfileTest.kt" "$test_dir/ModuleBuildProfileTest.kt"
for installer_test in ZipProbePolicyTest.kt ZipProbeInstallActivityTest.kt ZipProbeOperationTest.kt; do
  cp "$root/native/android/test/$installer_test" "$test_dir/$installer_test"
done
for port_test in CoreTextPolicyChecks.kt CoreTextPolicyTest.kt OptionalFeaturePortsTest.kt TodoHomePortBoundaryTest.kt ModuleCapabilityProtocolChecks.kt ModuleCapabilityProtocolTest.kt MediaCapabilityProtocolChecks.kt MediaCapabilityProtocolTest.kt; do
  cp "$root/native/android/test/$port_test" "$test_dir/$port_test"
done
cp "$root/native/android/test/WorkspaceFeatureContractsTest.kt" "$test_dir/WorkspaceFeatureContractsTest.kt"
cp "$root/native/android/test/BrowserZipIntegrationTest.kt" "$test_dir/BrowserZipIntegrationTest.kt"
cp "$root/native/android/test/FeatureEntryPointsTest.kt" "$test_dir/FeatureEntryPointsTest.kt"
for core_test in ExternalMediaRouteChecks.kt ExternalMediaRoutePolicyTest.kt; do
  cp "$root/native/android/test/$core_test" "$test_dir/$core_test"
done
cp "$root/native/android/test/WorkspaceContractTest.kt" "$test_dir/WorkspaceContractTest.kt"
cp "$root/native/android/test/RouterAiDraftStoreTest.kt" "$test_dir/RouterAiDraftStoreTest.kt"
cp "$root/native/android/test/WorkspaceContractChecks.kt" "$test_dir/WorkspaceContractChecks.kt"
cp "$root/native/android/test/ActionRequestPolicyTest.kt" "$test_dir/ActionRequestPolicyTest.kt"
cp "$root/native/android/test/SearchUiContractTest.kt" "$test_dir/SearchUiContractTest.kt"
cp "$root/native/android/test/SearchUiContractChecks.kt" "$test_dir/SearchUiContractChecks.kt"
cp "$root/native/android/test/MediaSnifferTest.kt" "$test_dir/MediaSnifferTest.kt"
cp "$root/native/android/test/MediaRequestContextTest.kt" "$test_dir/MediaRequestContextTest.kt"
cp "$root/native/android/test/MediaProbePolicyTest.kt" "$test_dir/MediaProbePolicyTest.kt"
cp "$root/native/android/test/MediaPlaybackCacheTest.kt" "$test_dir/MediaPlaybackCacheTest.kt"
cp "$root/native/android/test/HomeContractChecks.kt" "$test_dir/HomeContractChecks.kt"
cp "$root/native/android/test/HomeContractTest.kt" "$test_dir/HomeContractTest.kt"
cp "$root/native/android/test/HomeFocusBoundaryTimerTest.kt" "$test_dir/HomeFocusBoundaryTimerTest.kt"
cp "$root/native/android/test/HomeFocusFileFirstTest.kt" "$test_dir/HomeFocusFileFirstTest.kt"
cp "$root/native/android/test/PlaybackUiContractChecks.kt" "$test_dir/PlaybackUiContractChecks.kt"
cp "$root/native/android/test/PlaybackUiContractTest.kt" "$test_dir/PlaybackUiContractTest.kt"
cp "$root/native/android/test/MediaOfflineDownloadsTest.kt" "$test_dir/MediaOfflineDownloadsTest.kt"
cp "$root/native/android/test/MediaCapabilityPortAdapterTest.kt" "$test_dir/MediaCapabilityPortAdapterTest.kt"
cp "$root/native/android/test/MediaRecentItemsTest.kt" "$test_dir/MediaRecentItemsTest.kt"
cp "$root/native/android/test/MediaDownloadPresentationTest.kt" "$test_dir/MediaDownloadPresentationTest.kt"
cp "$root/native/android/test/MediaOfflinePolicyTest.kt" "$test_dir/MediaOfflinePolicyTest.kt"
cp "$root/native/android/test/MediaStoragePolicyTest.kt" "$test_dir/MediaStoragePolicyTest.kt"
cp "$root/native/android/test/MediaHlsScopeTest.kt" "$test_dir/MediaHlsScopeTest.kt"
cp "$root/native/android/test/MediaHlsHeaderIndexTest.kt" "$test_dir/MediaHlsHeaderIndexTest.kt"
cp "$root/native/android/test/MediaNetworkStatsTest.kt" "$test_dir/MediaNetworkStatsTest.kt"
cp "$root/native/android/test/MediaRangeOverlapLedgerTest.kt" "$test_dir/MediaRangeOverlapLedgerTest.kt"
cp "$root/native/android/test/MediaSavedReuseTest.kt" "$test_dir/MediaSavedReuseTest.kt"
cp "$root/native/android/test/NativeLocalSearchInputTest.kt" "$test_dir/NativeLocalSearchInputTest.kt"
cp "$root/native/android/test/NativeTodoSearchTest.kt" "$test_dir/NativeTodoSearchTest.kt"
cp "$root/native/android/test/MediaSavedCandidateMatchTest.kt" "$test_dir/MediaSavedCandidateMatchTest.kt"
cp "$root/native/android/test/MediaPendingSaveGuardTest.kt" "$test_dir/MediaPendingSaveGuardTest.kt"
# Remove only exact, unchanged legacy generated root Kotlin copies.
# A local edit to a generated source is an error, not a silent deletion.
for old_test in HomeFocusPublisherTest.kt HomeFocusRecoveryTest.kt; do
  target="$test_dir/$old_test"
  if [ -f "$target" ]; then
    cmp -s "$target" "$root/native/android/test/$old_test" || {
      echo "Legacy generated test changed: $old_test; regenerate Android Host" >&2
      exit 1
    }
    rm "$target"
  fi
done
legacy_suggestions="$kotlin_dir/NativeContentSuggestions.kt"
if [ -f "$legacy_suggestions" ]; then
  cmp -s "$legacy_suggestions" "$root/scripts/retired/NativeContentSuggestions.kt.txt" || {
    echo "Legacy native suggestions generated source changed; regenerate Android Host" >&2
    exit 1
  }
  rm "$legacy_suggestions"
fi
# The generated Flutter Android host does not track the test dependency in Git.
# Keep the unit test dependency idempotent after flutter create/bootstrap.
build_gradle="$root/android/app/build.gradle.kts"
if ! grep -q 'testImplementation("junit:junit:4.13.2")' "$build_gradle"; then
  printf '\ndependencies {\n    testImplementation("junit:junit:4.13.2")\n}\n' >> "$build_gradle"
fi
# Fresh generated hosts do not include mail OAuth or its old redirect.
# Media3 is used only by an explicit PlayerActivity; no startup initialization.
if ! grep -q 'media3-exoplayer:1.9.4' "$build_gradle"; then
  cat >> "$build_gradle" <<'GRADLE'

dependencies {
    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.4")
    implementation("androidx.media3:media3-exoplayer-dash:1.9.4")
    implementation("androidx.media3:media3-ui:1.9.4")
    implementation("androidx.media3:media3-database:1.9.4")
    implementation("androidx.media3:media3-transformer:1.9.4")
    implementation("androidx.media3:media3-datasource:1.9.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
GRADLE
fi
cp "$root/native/android/NativeAppNameMatcher.kt" "$kotlin_dir/NativeAppNameMatcher.kt"
cp "$root/native/android/NativeTodoSuggestions.kt" "$kotlin_dir/NativeTodoSuggestions.kt"
cp "$root/native/android/NativeTodoSearchPortAdapter.kt" "$kotlin_dir/NativeTodoSearchPortAdapter.kt"
cp "$root/native/android/NativeLocalSearch.kt" "$kotlin_dir/NativeLocalSearch.kt"
cp "$root/native/android/NativeSearchUtilities.kt" "$kotlin_dir/NativeSearchUtilities.kt"
cp "$root/native/android/RouterInsetsPolicy.kt" "$kotlin_dir/RouterInsetsPolicy.kt"
cp "$root/native/android/NativeShortcutSearch.kt" "$kotlin_dir/NativeShortcutSearch.kt"
cp "$root/native/android/NativeSearchIconResolver.kt" "$kotlin_dir/NativeSearchIconResolver.kt"
cp "$root/native/android/SystemSearchBridge.kt" "$kotlin_dir/SystemSearchBridge.kt"
cp "$root/native/android/OmniFlowAccessibilityService.kt" "$kotlin_dir/OmniFlowAccessibilityService.kt"
cp "$root/native/android/res/xml/omniflow_accessibility_service.xml" "$main_dir/res/xml/"
cp "$root/native/android/res/values/omniflow_accessibility_strings.xml" "$main_dir/res/values/"
cp "$root/native/android/res/values/omniflow_glass_theme.xml" "$main_dir/res/values/"

ROOT="$root" python3 - <<'PYS'
import os
from pathlib import Path
manifest=Path(os.environ['ROOT'])/'android/app/src/main/AndroidManifest.xml'
raw=manifest.read_text(encoding='utf-8')
assert '<application' in raw and '</application>' in raw, 'AndroidManifest application 元素缺失'
for p in ('android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR'):
    if p not in raw:
        raw=raw.replace('<application',f'    <uses-permission android:name="{p}" />\n    <application',1)
for p in ('android.permission.FOREGROUND_SERVICE',
          'android.permission.FOREGROUND_SERVICE_DATA_SYNC',
          'android.permission.ACCESS_NETWORK_STATE',
          'android.permission.POST_NOTIFICATIONS'):
    if p not in raw:
        raw=raw.replace('<application', f'    <uses-permission android:name="{p}" />\n    <application', 1)
if 'android.permission.INTERNET' not in raw:
    raw=raw.replace('<application','    <uses-permission android:name="android.permission.INTERNET" />\n    <application',1)
if 'android.intent.category.LAUNCHER' not in raw.split('<application')[0]:
    raw=raw.replace('<application', '''    <queries>
      <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent>
    </queries>
    <application''',1)
if 'org.adw.launcher.THEMES' not in raw:
    raw=raw.replace('</queries>', '''      <intent><action android:name="org.adw.launcher.THEMES" /></intent>
      <intent><action android:name="org.adw.ActivityStarter.THEMES" /></intent>
      <intent><action android:name="com.novalauncher.THEME" /></intent>
      <intent><action android:name="com.gau.go.launcherex.theme" /></intent>
      <intent><action android:name="com.dlto.atom.launcher.THEME" /></intent>
      <intent><action android:name="ch.deletescape.lawnchair.ICONPACK" /></intent>
      <intent><action android:name="android.intent.action.MAIN" /><category android:name="com.anddoes.launcher.THEME" /></intent>
    </queries>''',1)
if 'android:name=".OmniFlowAccessibilityService"' not in raw:
    service='''        <service
            android:name=".OmniFlowAccessibilityService"
            android:label="@string/omniflow_accessibility_label"
            android:exported="true"
            android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE">
            <intent-filter>
                <action android:name="android.accessibilityservice.AccessibilityService" />
            </intent-filter>
            <meta-data
                android:name="android.accessibilityservice"
                android:resource="@xml/omniflow_accessibility_service" />
        </service>
'''
    raw=raw.replace('</application>',service+'    </application>',1)
# Flutter swaps LaunchTheme to NormalTheme after initialization.
# Use a translucent NormalTheme for the search window.
raw=raw.replace('android:resource="@style/NormalTheme"',
                'android:resource="@style/OmniFlowGlassTheme"')
raw=raw.replace('android:theme="@style/LaunchTheme"',
                'android:theme="@style/OmniFlowGlassLaunchTheme"')
assert 'android:resource="@style/OmniFlowGlassTheme"' in raw, 'Flutter NormalTheme metadata not found'
assert 'android:theme="@style/OmniFlowGlassLaunchTheme"' in raw, 'translucent Activity launch theme not found'
manifest.write_text(raw,encoding='utf-8')
PYS
python3 "$root/scripts/patch_android_manifest.py" "$main_dir/AndroidManifest.xml"
python3 "$root/scripts/patch_home_host.py" "$main_dir/AndroidManifest.xml" --apply
python3 "$root/scripts/patch_player_host.py" "$root/android/app/src/main/AndroidManifest.xml" --apply
python3 "$root/scripts/patch_action_host.py" "$root/android/app/src/main/AndroidManifest.xml" --apply
python3 "$root/scripts/patch_todo_host.py" "$root/android/app/src/main/AndroidManifest.xml"
python3 "$root/scripts/patch_content_share_host.py" "$main_dir/AndroidManifest.xml"
# Keep file-authoritative Notes + S00 SAF; remove compiled legacy Room classes.
python3 "$root/scripts/sync_content_sources.py" --project "$root" --apply
python3 "$root/scripts/retire_content_room_host.py" "$root/android" --apply
# JUnit is already installed above. Robolectric remains necessary for Todo,
# native Browser and SAF tests; it is NOT a Room/annotation-processor dependency.
if ! grep -q 'testImplementation("org.robolectric:robolectric:4.14.1")' "$build_gradle"; then
  printf '\ndependencies {\n    testImplementation("org.robolectric:robolectric:4.14.1")\n    testImplementation("androidx.test:core:1.6.1")\n}\n' >> "$build_gradle"
fi
# Robolectric needs Android resources independently of retired Room/KAPT.
if ! grep -q 'unitTests.isIncludeAndroidResources = true' "$build_gradle"; then
  printf '\nandroid {\n    testOptions {\n        unitTests.isIncludeAndroidResources = true\n    }\n}\n' >> "$build_gradle"
fi
# R3 SAF user-selected Documents tree; non-exported permission picker only.
python3 "$root/scripts/patch_documents_host.py" "$root/android/app/src/main/AndroidManifest.xml" --apply
(cd "$root" && flutter pub get)
echo 'OmniFlow P0：原生路由入口与按需 Flutter Host 已同步。'

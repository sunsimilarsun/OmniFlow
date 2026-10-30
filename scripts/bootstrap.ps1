# Windows PowerShell: generate/sync native Android host and optional AccessibilityService.
$ErrorActionPreference = 'Stop'
$project = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
if (-not (Get-Command flutter -ErrorAction SilentlyContinue)) {
  throw '未找到 flutter。请先安装 Flutter SDK，并将 flutter/bin 加入 PATH。'
}
$android = Join-Path $project 'android'
if (-not (Test-Path $android)) {
  $tmp = Join-Path ([System.IO.Path]::GetTempPath()) ('omniflow_' + [guid]::NewGuid().ToString('N'))
  New-Item -ItemType Directory -Path $tmp | Out-Null
  try {
    $staging = Join-Path $tmp 'omniflow'
    & flutter create --no-pub --platforms=android --org dev.omniflow --project-name omniflow $staging
    if ($LASTEXITCODE -ne 0) { throw 'flutter create 执行失败' }
    Copy-Item -Path (Join-Path $staging 'android') -Destination $android -Recurse
    if (Test-Path (Join-Path $staging '.metadata')) {
      Copy-Item (Join-Path $staging '.metadata') (Join-Path $project '.metadata')
    }
  } finally {
    if (Test-Path -LiteralPath $tmp) {
      $resolvedTemp = (Resolve-Path -LiteralPath $tmp).Path
      $tempParent = [IO.Path]::GetFullPath([IO.Path]::GetTempPath()).TrimEnd('\')
      if ([IO.Path]::GetDirectoryName($resolvedTemp) -ne $tempParent -or
          [IO.Path]::GetFileName($resolvedTemp) -notmatch '^omniflow_[0-9a-f]{32}$') {
        throw 'Refusing cleanup outside the generated bootstrap staging directory'
      }
      Remove-Item -LiteralPath $resolvedTemp -Recurse -Force
    }
  }
}
# Check content conflicts before the existing root-source copy steps.
function Sync-OmniContentSources {
  param([switch]$Apply)
  $contentSyncScript = Join-Path $project 'scripts/sync_content_sources.py'
  $syncArgs = @('--project', $project)
  if ($Apply) { $syncArgs += '--apply' }
  if (Get-Command python -ErrorAction SilentlyContinue) {
    & python $contentSyncScript @syncArgs
  } elseif (Get-Command py -ErrorAction SilentlyContinue) {
    & py -3 $contentSyncScript @syncArgs
  } else { throw 'Content source synchronization requires existing Python 3.' }
  if ($LASTEXITCODE -ne 0) { throw 'Content source sync refused; inspect conflicts before continuing.' }
}
Sync-OmniContentSources
# Audit all feature source owners before constructing the generated Android Host.
$boundaryGuard = Join-Path $project 'tools/module_boundary_guard.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $boundaryGuard --root $project
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $boundaryGuard --root $project
} else { throw 'Module ownership guard requires Python 3.' }
if ($LASTEXITCODE -ne 0) { throw 'Module source boundary audit refused.' }

$main = Join-Path $android 'app/src/main'
$kotlin = Join-Path $main 'kotlin/dev/omniflow/omniflow'
$xml = Join-Path $main 'res/xml'
$values = Join-Path $main 'res/values'
foreach ($folder in @($kotlin,$xml,$values)) { New-Item -ItemType Directory -Force -Path $folder | Out-Null }
# Retire copies left in previously generated hosts as well as checked-in sources.
foreach ($retired in @('ModuleInstallActivity.kt', 'ModuleSplitApkInspector.kt', 'ModuleSplitInstallPolicy.kt', 'BrowserSplitInstallPolicy.kt')) {
  $obsolete = Join-Path $kotlin $retired
  if (Test-Path -LiteralPath $obsolete) { Remove-Item -LiteralPath $obsolete -Force }
}
foreach ($retired in @('ModuleInstallJournalTest.kt', 'ModuleSplitInstallPolicyTest.kt', 'BrowserSplitInstallPolicyTest.kt', 'BrowserSplitInstallChecks.kt')) {
  $obsolete = Join-Path $android ('app/src/test/kotlin/dev/omniflow/omniflow/' + $retired)
  if (Test-Path -LiteralPath $obsolete) { Remove-Item -LiteralPath $obsolete -Force }
}
$profileScript = Join-Path $project 'tools/module_build_profile.py'
$profileOutput = Join-Path $main 'assets/omniflow/module_profile.json'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $profileScript --repo $project --profile full --output $profileOutput
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $profileScript --repo $project --profile full --output $profileOutput
} else { throw 'Module build profiles require Python 3.' }
if ($LASTEXITCODE -ne 0) { throw 'Full module profile generation refused.' }
Copy-Item (Join-Path $project 'native/android/MainActivity.kt') (Join-Path $kotlin 'MainActivity.kt') -Force
foreach ($moduleSource in @('ModuleCatalog.kt', 'ModulePreferences.kt', 'ModuleBuildProfile.kt', 'WorkspaceFeatureBridge.kt', 'WorkspaceFeatureHost.kt', 'ZipProbePolicy.kt', 'ZipProbeRuntime.kt', 'ZipProbeInstallActivity.kt', 'ZipProbeOperation.kt', 'HostedBrowserScreen.kt', 'ZipMediaEntrypoint.kt', 'ModuleHostContractV1.kt', 'HostedModuleScreen.kt', 'ModuleHostActivity.kt', 'ModuleHostService.kt', 'ModuleSystemComponentSwitch.kt', 'OmniHostApplication.kt', 'OmniHostComponentFactory.kt', 'BrowserHostActivity.kt', 'FeatureEntryPoints.kt', 'OptionalFeaturePorts.kt', 'HomeProjectionContracts.kt', 'TodoHomeProjectionPublisher.kt', 'ModuleCapabilityProtocolV1.kt', 'MediaCapabilityProtocolV1.kt', 'MediaCapabilityRouter.kt', 'ExternalMediaRoutePolicy.kt', 'ExternalMediaLauncher.kt')) {
  Copy-Item (Join-Path $project ('native/android/' + $moduleSource)) (Join-Path $kotlin $moduleSource) -Force
}
foreach ($taskSource in @('TodoStore.kt', 'TodoReminders.kt', 'TodoBridge.kt')) {
  Copy-Item (Join-Path $project ('native/android/' + $taskSource)) (Join-Path $kotlin $taskSource) -Force
}
Copy-Item (Join-Path $project 'native/android/ActionBridge.kt') (Join-Path $kotlin 'ActionBridge.kt') -Force
Copy-Item (Join-Path $project 'native/android/ActionRequestPolicy.kt') (Join-Path $kotlin 'ActionRequestPolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/WorkspaceContract.kt') (Join-Path $kotlin 'WorkspaceContract.kt') -Force
foreach ($draftSource in @('RouterAiDraftStore.kt', 'RouterAiDraftBridge.kt', 'RouterAiDraftPortAdapter.kt')) {
  Copy-Item (Join-Path $project ('native/android/' + $draftSource)) (Join-Path $kotlin $draftSource) -Force
}
Copy-Item (Join-Path $project 'native/android/SearchUiContract.kt') (Join-Path $kotlin 'SearchUiContract.kt') -Force
Copy-Item (Join-Path $project 'native/android/OmniUiPreferences.kt') (Join-Path $kotlin 'OmniUiPreferences.kt') -Force
Copy-Item (Join-Path $project 'native/android/OmniNativeUi.kt') (Join-Path $kotlin 'OmniNativeUi.kt') -Force
Copy-Item (Join-Path $project 'native/android/FloatingSearchPanel.kt') (Join-Path $kotlin 'FloatingSearchPanel.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserChromePanel.kt') (Join-Path $kotlin 'BrowserChromePanel.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserGestureController.kt') (Join-Path $kotlin 'BrowserGestureController.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserBookmarkStore.kt') (Join-Path $kotlin 'BrowserBookmarkStore.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeRouteDispatch.kt') (Join-Path $kotlin 'NativeRouteDispatch.kt') -Force
Copy-Item (Join-Path $project 'native/android/RouterEntryActivity.kt') (Join-Path $kotlin 'RouterEntryActivity.kt') -Force
Copy-Item (Join-Path $project 'native/android/ContentShareActivity.kt') (Join-Path $kotlin 'ContentShareActivity.kt') -Force
Copy-Item (Join-Path $project 'native/android/OmniHomeActivity.kt') (Join-Path $kotlin 'OmniHomeActivity.kt') -Force
# Delete the retired delegate from older generated Android projects.
Remove-Item (Join-Path $kotlin 'MailActions.kt') -Force -ErrorAction SilentlyContinue
Copy-Item (Join-Path $project 'native/android/HomeSnapshotStore.kt') (Join-Path $kotlin 'HomeSnapshotStore.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeProjectionPortAdapter.kt') (Join-Path $kotlin 'HomeProjectionPortAdapter.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeFocusNativePublisher.kt') (Join-Path $kotlin 'HomeFocusNativePublisher.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeLayoutStore.kt') (Join-Path $kotlin 'HomeLayoutStore.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeLayoutModel.kt') (Join-Path $kotlin 'HomeLayoutModel.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeGesturePolicy.kt') (Join-Path $kotlin 'HomeGesturePolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeGestureLayout.kt') (Join-Path $kotlin 'HomeGestureLayout.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeWidgetState.kt') (Join-Path $kotlin 'HomeWidgetState.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeWidgetCoordinator.kt') (Join-Path $kotlin 'HomeWidgetCoordinator.kt') -Force
Copy-Item (Join-Path $project 'native/android/HomeUi.kt') (Join-Path $kotlin 'HomeUi.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeRouteStore.kt') (Join-Path $kotlin 'NativeRouteStore.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserUrlPolicy.kt') (Join-Path $kotlin 'BrowserUrlPolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserHistoryStore.kt') (Join-Path $kotlin 'BrowserHistoryStore.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserActivity.kt') (Join-Path $kotlin 'BrowserActivity.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaSniffer.kt') (Join-Path $kotlin 'MediaSniffer.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaRequestContext.kt') (Join-Path $kotlin 'MediaRequestContext.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaProbePolicy.kt') (Join-Path $kotlin 'MediaProbePolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaProbeVerifier.kt') (Join-Path $kotlin 'MediaProbeVerifier.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaPlayerActivity.kt') (Join-Path $kotlin 'MediaPlayerActivity.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaWorkspaceBridge.kt') (Join-Path $kotlin 'MediaWorkspaceBridge.kt') -Force
Copy-Item (Join-Path $project 'native/android/PlaybackUiState.kt') (Join-Path $kotlin 'PlaybackUiState.kt') -Force
Copy-Item (Join-Path $project 'native/android/PlaybackSessionOwner.kt') (Join-Path $kotlin 'PlaybackSessionOwner.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaPlaylistStore.kt') (Join-Path $kotlin 'MediaPlaylistStore.kt') -Force
Copy-Item (Join-Path $project 'native/android/DownloadTaskProjection.kt') (Join-Path $kotlin 'DownloadTaskProjection.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaPlayerPanel.kt') (Join-Path $kotlin 'MediaPlayerPanel.kt') -Force
Copy-Item (Join-Path $project 'native/android/PlayerModeController.kt') (Join-Path $kotlin 'PlayerModeController.kt') -Force
Copy-Item (Join-Path $project 'native/android/PlayerPipActionReceiver.kt') (Join-Path $kotlin 'PlayerPipActionReceiver.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaPlaybackCache.kt') (Join-Path $kotlin 'MediaPlaybackCache.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaOfflineDownloads.kt') (Join-Path $kotlin 'MediaOfflineDownloads.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaCapabilityPortAdapter.kt') (Join-Path $kotlin 'MediaCapabilityPortAdapter.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaZipEntry.kt') (Join-Path $kotlin 'MediaZipEntry.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaRecentItems.kt') (Join-Path $kotlin 'MediaRecentItems.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaDownloadPresentation.kt') (Join-Path $kotlin 'MediaDownloadPresentation.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaOfflinePolicy.kt') (Join-Path $kotlin 'MediaOfflinePolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaSavedCandidateMatch.kt') (Join-Path $kotlin 'MediaSavedCandidateMatch.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaPendingSaveGuard.kt') (Join-Path $kotlin 'MediaPendingSaveGuard.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaStoragePolicy.kt') (Join-Path $kotlin 'MediaStoragePolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaHlsScope.kt') (Join-Path $kotlin 'MediaHlsScope.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaHlsHeaderIndex.kt') (Join-Path $kotlin 'MediaHlsHeaderIndex.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaNetworkStats.kt') (Join-Path $kotlin 'MediaNetworkStats.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaRangeOverlapLedger.kt') (Join-Path $kotlin 'MediaRangeOverlapLedger.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaDownloadService.kt') (Join-Path $kotlin 'MediaDownloadService.kt') -Force
Copy-Item (Join-Path $project 'native/android/MediaDownloadsActivity.kt') (Join-Path $kotlin 'MediaDownloadsActivity.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserAdBlockPolicy.kt') (Join-Path $kotlin 'BrowserAdBlockPolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserSitePreferences.kt') (Join-Path $kotlin 'BrowserSitePreferences.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserContentScripts.kt') (Join-Path $kotlin 'BrowserContentScripts.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserAbpRules.kt') (Join-Path $kotlin 'BrowserAbpRules.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserSubscriptionManager.kt') (Join-Path $kotlin 'BrowserSubscriptionManager.kt') -Force
Copy-Item (Join-Path $project 'native/android/BrowserSubscriptionsActivity.kt') (Join-Path $kotlin 'BrowserSubscriptionsActivity.kt') -Force
# Batch B root-package Kotlin production sources.
foreach ($batchBSource in @('BrowserOpenDataBatchPreflight.kt', 'BrowserOpenDataBookmarks.kt', 'BrowserOpenDataChanges.kt', 'BrowserOpenDataFilters.kt', 'BrowserOpenDataScriptIndex.kt', 'BrowserOpenDataScripts.kt', 'BrowserOpenDataStorageContract.kt', 'HomePortableLayout.kt', 'HomePortableLayoutJson.kt', 'HomePortableStoragePlan.kt', 'MediaPortableJsonGuard.kt', 'MediaPortableManifest.kt', 'MediaPortablePreflight.kt', 'MediaTaskProjection.kt', 'PortableTodoCalendar.kt', 'PortableTodoJson.kt', 'PortableTodoJsonGuard.kt', 'PortableTodoLegacyAudit.kt', 'PortableTodoLegacySqliteCapture.kt', 'PortableTodoModel.kt', 'PortableTodoReconcile.kt', 'PortableTodoRestorePlan.kt', 'PortableTodoS00Interop.kt', 'PortableTodoStorageHandshake.kt', 'RouterOpenConfig.kt')) {
  Copy-Item (Join-Path $project ('native/android/' + $batchBSource)) (Join-Path $kotlin $batchBSource) -Force
}

$testDir = Join-Path $android 'app/src/test/kotlin/dev/omniflow/omniflow'
New-Item -ItemType Directory -Force -Path $testDir | Out-Null
# Batch B root-package tests. B05 content tests are installed by the dedicated sync.
foreach ($batchBTest in @('BrowserOpenDataB1ContractTest.kt', 'BrowserOpenDataTest.kt', 'HomePortableLayoutChecks.kt', 'HomePortableLayoutTest.kt', 'MediaPortableJsonGuardTest.kt', 'MediaPortableManifestTest.kt', 'MediaPortableManifestV2Test.kt', 'MediaPortablePreflightTest.kt', 'MediaTaskProjectionTest.kt', 'PortableTodoCodecTest.kt', 'PortableTodoCompatibilityTest.kt', 'PortableTodoContinuityTest.kt', 'PortableTodoLegacySqliteCaptureTest.kt', 'RouterOpenConfigChecks.kt', 'RouterOpenConfigTest.kt')) {
  Copy-Item (Join-Path $project ('native/android/test/' + $batchBTest)) (Join-Path $testDir $batchBTest) -Force
}

Copy-Item (Join-Path $project 'native/android/test/BrowserAbpRulesTest.kt') (Join-Path $testDir 'BrowserAbpRulesTest.kt') -Force
foreach ($moduleTest in @('ModuleCatalogChecks.kt', 'ModuleCatalogTest.kt', 'ModuleHostTestFixtures.kt', 'ModuleHostLifecycleTest.kt', 'BrowserHostFailureTest.kt', 'NativeSearchUtilitiesTest.kt', 'SearchCorePipelineTest.kt', 'NativeShortcutSearchTest.kt', 'NativeSearchProvidersTest.kt', 'SystemSearchBridgeTest.kt', 'NativeSearchIconResolverTest.kt', 'OmniUiPreferencesTest.kt', 'FloatingSearchPanelTest.kt', 'RouterInsetsPolicyTest.kt', 'CoreModuleProviderTest.kt', 'MediaCapabilityRouterTest.kt', 'ZipSignedProviderVerificationTest.kt', 'ZipModuleRemovalTest.kt', 'ZipModuleUninstallUiTest.kt')) {
  Copy-Item (Join-Path $project ('native/android/test/' + $moduleTest)) (Join-Path $testDir $moduleTest) -Force
}
Copy-Item (Join-Path $project 'native/android/test/ModulePreferencesTest.kt') (Join-Path $testDir 'ModulePreferencesTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/ModuleBuildProfileTest.kt') (Join-Path $testDir 'ModuleBuildProfileTest.kt') -Force
foreach ($installerTest in @('ZipProbePolicyTest.kt', 'ZipProbeInstallActivityTest.kt', 'ZipProbeOperationTest.kt')) {
  Copy-Item (Join-Path $project ('native/android/test/' + $installerTest)) (Join-Path $testDir $installerTest) -Force
}
foreach ($portTest in @('CoreTextPolicyChecks.kt', 'CoreTextPolicyTest.kt', 'OptionalFeaturePortsTest.kt', 'TodoHomePortBoundaryTest.kt', 'ModuleCapabilityProtocolChecks.kt', 'ModuleCapabilityProtocolTest.kt', 'MediaCapabilityProtocolChecks.kt', 'MediaCapabilityProtocolTest.kt')) {
  Copy-Item (Join-Path $project ('native/android/test/' + $portTest)) (Join-Path $testDir $portTest) -Force
}
Copy-Item (Join-Path $project 'native/android/test/WorkspaceFeatureContractsTest.kt') (Join-Path $testDir 'WorkspaceFeatureContractsTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/BrowserZipIntegrationTest.kt') (Join-Path $testDir 'BrowserZipIntegrationTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/FeatureEntryPointsTest.kt') (Join-Path $testDir 'FeatureEntryPointsTest.kt') -Force
foreach ($coreTest in @('ExternalMediaRouteChecks.kt', 'ExternalMediaRoutePolicyTest.kt')) {
  Copy-Item (Join-Path $project ('native/android/test/' + $coreTest)) (Join-Path $testDir $coreTest) -Force
}

Copy-Item (Join-Path $project 'native/android/test/WorkspaceContractTest.kt') (Join-Path $testDir 'WorkspaceContractTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/RouterAiDraftStoreTest.kt') (Join-Path $testDir 'RouterAiDraftStoreTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/WorkspaceContractChecks.kt') (Join-Path $testDir 'WorkspaceContractChecks.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/ActionRequestPolicyTest.kt') (Join-Path $testDir 'ActionRequestPolicyTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/SearchUiContractTest.kt') (Join-Path $testDir 'SearchUiContractTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/SearchUiContractChecks.kt') (Join-Path $testDir 'SearchUiContractChecks.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaSnifferTest.kt') (Join-Path $testDir 'MediaSnifferTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaRequestContextTest.kt') (Join-Path $testDir 'MediaRequestContextTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaProbePolicyTest.kt') (Join-Path $testDir 'MediaProbePolicyTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaPlaybackCacheTest.kt') (Join-Path $testDir 'MediaPlaybackCacheTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/HomeContractChecks.kt') (Join-Path $testDir 'HomeContractChecks.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/HomeContractTest.kt') (Join-Path $testDir 'HomeContractTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/HomeFocusBoundaryTimerTest.kt') (Join-Path $testDir 'HomeFocusBoundaryTimerTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/HomeFocusFileFirstTest.kt') (Join-Path $testDir 'HomeFocusFileFirstTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/PlaybackUiContractChecks.kt') (Join-Path $testDir 'PlaybackUiContractChecks.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/PlaybackUiContractTest.kt') (Join-Path $testDir 'PlaybackUiContractTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaOfflineDownloadsTest.kt') (Join-Path $testDir 'MediaOfflineDownloadsTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaCapabilityPortAdapterTest.kt') (Join-Path $testDir 'MediaCapabilityPortAdapterTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaDownloadPresentationTest.kt') (Join-Path $testDir 'MediaDownloadPresentationTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaOfflinePolicyTest.kt') (Join-Path $testDir 'MediaOfflinePolicyTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaRecentItemsTest.kt') (Join-Path $testDir 'MediaRecentItemsTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaStoragePolicyTest.kt') (Join-Path $testDir 'MediaStoragePolicyTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaHlsScopeTest.kt') (Join-Path $testDir 'MediaHlsScopeTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaHlsHeaderIndexTest.kt') (Join-Path $testDir 'MediaHlsHeaderIndexTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaNetworkStatsTest.kt') (Join-Path $testDir 'MediaNetworkStatsTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaRangeOverlapLedgerTest.kt') (Join-Path $testDir 'MediaRangeOverlapLedgerTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaSavedReuseTest.kt') (Join-Path $testDir 'MediaSavedReuseTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/NativeLocalSearchInputTest.kt') (Join-Path $testDir 'NativeLocalSearchInputTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/NativeTodoSearchTest.kt') (Join-Path $testDir 'NativeTodoSearchTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaSavedCandidateMatchTest.kt') (Join-Path $testDir 'MediaSavedCandidateMatchTest.kt') -Force
Copy-Item (Join-Path $project 'native/android/test/MediaPendingSaveGuardTest.kt') (Join-Path $testDir 'MediaPendingSaveGuardTest.kt') -Force
# Retire only hash-matched obsolete generated Kotlin files; preserve any local edits.
foreach ($oldTest in @('HomeFocusPublisherTest.kt', 'HomeFocusRecoveryTest.kt')) {
  $oldTarget = Join-Path $testDir $oldTest
  if (Test-Path $oldTarget) {
    $oldSource = Join-Path $project ('native/android/test/' + $oldTest)
    if ((Get-FileHash $oldTarget -Algorithm SHA256).Hash -ne (Get-FileHash $oldSource -Algorithm SHA256).Hash) {
      throw "Legacy generated test was edited: $oldTest; regenerate Android Host."
    }
    Remove-Item $oldTarget -Force
  }
}
$oldSuggestion = Join-Path $kotlin 'NativeContentSuggestions.kt'
if (Test-Path $oldSuggestion) {
  $oldSource = Join-Path $project 'scripts/retired/NativeContentSuggestions.kt.txt'
  if ((Get-FileHash $oldSuggestion -Algorithm SHA256).Hash -ne (Get-FileHash $oldSource -Algorithm SHA256).Hash) {
    throw 'Legacy generated suggestions were edited; regenerate Android Host.'
  }
  Remove-Item $oldSuggestion -Force
}
$gradleFile = Join-Path $android 'app/build.gradle.kts'
$gradleText = Get-Content -Path $gradleFile -Raw -Encoding UTF8
# Fresh generated hosts never include mail OAuth configuration.
if (-not $gradleText.Contains('testImplementation("junit:junit:4.13.2")')) {
  Add-Content -Path $gradleFile -Encoding UTF8 -Value @'
dependencies {
    testImplementation("junit:junit:4.13.2")
}
'@
}
$gradleText = Get-Content -Path $gradleFile -Raw -Encoding UTF8
if (-not $gradleText.Contains('media3-exoplayer:1.9.4')) {
  Add-Content -Path $gradleFile -Encoding UTF8 -Value @'
dependencies {
    implementation("androidx.media3:media3-exoplayer:1.9.4")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.4")
    implementation("androidx.media3:media3-exoplayer-dash:1.9.4")
    implementation("androidx.media3:media3-ui:1.9.4")
    implementation("androidx.media3:media3-database:1.9.4")
    implementation("androidx.media3:media3-datasource:1.9.4")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
'@
}
Copy-Item (Join-Path $project 'native/android/NativeAppNameMatcher.kt') (Join-Path $kotlin 'NativeAppNameMatcher.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeTodoSuggestions.kt') (Join-Path $kotlin 'NativeTodoSuggestions.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeTodoSearchPortAdapter.kt') (Join-Path $kotlin 'NativeTodoSearchPortAdapter.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeLocalSearch.kt') (Join-Path $kotlin 'NativeLocalSearch.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeSearchUtilities.kt') (Join-Path $kotlin 'NativeSearchUtilities.kt') -Force
Copy-Item (Join-Path $project 'native/android/SearchQueryParser.kt') (Join-Path $kotlin 'SearchQueryParser.kt') -Force
Copy-Item (Join-Path $project 'native/android/UnifiedSearchRanking.kt') (Join-Path $kotlin 'UnifiedSearchRanking.kt') -Force
Copy-Item (Join-Path $project 'native/android/RouterInsetsPolicy.kt') (Join-Path $kotlin 'RouterInsetsPolicy.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeShortcutSearch.kt') (Join-Path $kotlin 'NativeShortcutSearch.kt') -Force
Copy-Item (Join-Path $project 'native/android/NativeSearchIconResolver.kt') (Join-Path $kotlin 'NativeSearchIconResolver.kt') -Force
Copy-Item (Join-Path $project 'native/android/SystemSearchBridge.kt') (Join-Path $kotlin 'SystemSearchBridge.kt') -Force
Copy-Item (Join-Path $project 'native/android/OmniFlowAccessibilityService.kt') (Join-Path $kotlin 'OmniFlowAccessibilityService.kt') -Force
Copy-Item (Join-Path $project 'native/android/res/xml/omniflow_accessibility_service.xml') (Join-Path $xml 'omniflow_accessibility_service.xml') -Force
Copy-Item (Join-Path $project 'native/android/res/values/omniflow_accessibility_strings.xml') (Join-Path $values 'omniflow_accessibility_strings.xml') -Force
Copy-Item (Join-Path $project 'native/android/res/values/omniflow_glass_theme.xml') (Join-Path $values 'omniflow_glass_theme.xml') -Force
$manifest = Join-Path $main 'AndroidManifest.xml'
$raw = Get-Content -Path $manifest -Raw -Encoding UTF8
if (-not $raw.Contains('<application') -or -not $raw.Contains('</application>')) {
  throw 'AndroidManifest application 元素缺失'
}
foreach ($permission in @('android.permission.READ_CONTACTS', 'android.permission.READ_CALENDAR')) {
  if (-not $raw.Contains($permission)) {
    $raw = $raw.Replace('<application', '    <uses-permission android:name="' + $permission + '" />' + "`r`n    <application")
  }
}
foreach ($permission in @('android.permission.FOREGROUND_SERVICE', 'android.permission.FOREGROUND_SERVICE_DATA_SYNC', 'android.permission.ACCESS_NETWORK_STATE', 'android.permission.POST_NOTIFICATIONS')) {
  if (-not $raw.Contains($permission)) {
    $raw = $raw.Replace('<application', '    <uses-permission android:name="' + $permission + '" />' + "`r`n    <application")
  }
}
if (-not $raw.Contains('android.permission.INTERNET')) {
  $raw = $raw.Replace('<application', '    <uses-permission android:name="android.permission.INTERNET" />' + "`r`n    <application")
}
if (-not $raw.Substring(0,$raw.IndexOf('<application')).Contains('android.intent.category.LAUNCHER')) {
  $queries = @'
    <queries>
      <intent>
        <action android:name="android.intent.action.MAIN" />
        <category android:name="android.intent.category.LAUNCHER" />
      </intent>
    </queries>
'@
  $raw = $raw.Replace('<application', "$queries`r`n    <application")
}
if (-not $raw.Contains('org.adw.launcher.THEMES')) {
  $iconQueries = @'
      <intent><action android:name="org.adw.launcher.THEMES" /></intent>
      <intent><action android:name="org.adw.ActivityStarter.THEMES" /></intent>
      <intent><action android:name="com.novalauncher.THEME" /></intent>
      <intent><action android:name="com.gau.go.launcherex.theme" /></intent>
      <intent><action android:name="com.dlto.atom.launcher.THEME" /></intent>
      <intent><action android:name="ch.deletescape.lawnchair.ICONPACK" /></intent>
      <intent><action android:name="android.intent.action.MAIN" /><category android:name="com.anddoes.launcher.THEME" /></intent>
'@
  $raw = $raw.Replace('</queries>', $iconQueries + '</queries>')
}
if (-not $raw.Contains('android:name=".OmniFlowAccessibilityService"')) {
  $service = @'
        <service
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
'@
  $raw = $raw.Replace('</application>', "$service`r`n    </application>")
}
$raw = $raw.Replace('android:resource="@style/NormalTheme"', 'android:resource="@style/OmniFlowGlassTheme"')
$raw = $raw.Replace('android:theme="@style/LaunchTheme"', 'android:theme="@style/OmniFlowGlassLaunchTheme"')
if (-not $raw.Contains('android:resource="@style/OmniFlowGlassTheme"')) {
  throw 'Flutter NormalTheme 元数据缺失'
}
if (-not $raw.Contains('android:theme="@style/OmniFlowGlassLaunchTheme"')) {
  throw 'Android Activity 透明启动主题缺失'
}

# Keep Windows bootstrap independent of Python: same idempotent host split.
$pattern = '<activity\b[^>]*android:name="\.MainActivity"[^>]*>.*?</activity>'
$match = [regex]::Match($raw, $pattern, [Text.RegularExpressions.RegexOptions]::Singleline)
if (-not $match.Success) { throw 'Flutter MainActivity 声明缺失' }
$flutterBlock = $match.Value
$filterMatches = [regex]::Matches($flutterBlock, '<intent-filter\b[^>]*>.*?</intent-filter>', [Text.RegularExpressions.RegexOptions]::Singleline)
foreach ($filter in $filterMatches) {
  if ($filter.Value.Contains('android.intent.action.MAIN') -and $filter.Value.Contains('android.intent.category.LAUNCHER')) {
    $flutterBlock = $flutterBlock.Replace($filter.Value, '')
  }
}
$flutterBlock = $flutterBlock.Replace('android:exported="true"', 'android:exported="false"')
if (-not $flutterBlock.Contains('android:taskAffinity=')) {
  $flutterBlock = $flutterBlock.Replace('android:name=".MainActivity"', 'android:name=".MainActivity"' + [Environment]::NewLine + '            android:taskAffinity="dev.omniflow.omniflow.workspace"')
}
$raw = $raw.Substring(0,$match.Index) + $flutterBlock + $raw.Substring($match.Index + $match.Length)
if (-not $raw.Contains('android:name=".RouterEntryActivity"')) {
  $router = @'
        <activity
            android:name=".RouterEntryActivity"
            android:exported="true"
            android:theme="@style/OmniFlowRouterTheme"
            android:taskAffinity="dev.omniflow.omniflow.router"
            android:launchMode="singleTask"
            android:excludeFromRecents="true"
            android:windowSoftInputMode="adjustResize">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.SEND" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
            <intent-filter>
                <action android:name="android.intent.action.PROCESS_TEXT" />
                <category android:name="android.intent.category.DEFAULT" />
                <data android:mimeType="text/plain" />
            </intent-filter>
        </activity>
'@
  $raw = $raw.Replace('</application>', $router + [Environment]::NewLine + '    </application>')
}
if (-not $raw.Contains('android:name=".OmniHomeActivity"')) {
  $homeActivity = @'
        <activity
            android:name=".OmniHomeActivity"
            android:exported="true"
            android:theme="@style/OmniFlowHomeTheme"
            android:taskAffinity="dev.omniflow.omniflow.home"
            android:launchMode="singleTask"
            android:excludeFromRecents="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.HOME" />
                <category android:name="android.intent.category.DEFAULT" />
            </intent-filter>
        </activity>
'@
  $raw = $raw.Replace('</application>', $homeActivity + [Environment]::NewLine + '    </application>')
} else {
  $homeMatch = [regex]::Match($raw, '<activity\b[^>]*android:name="\.OmniHomeActivity"[^>]*>.*?</activity>', [Text.RegularExpressions.RegexOptions]::Singleline)
  if (-not $homeMatch.Success -or -not $homeMatch.Value.Contains('android:exported="true"') -or
      -not $homeMatch.Value.Contains('android.intent.category.HOME') -or
      -not $homeMatch.Value.Contains('android.intent.category.DEFAULT') -or
      -not $homeMatch.Value.Contains('android:theme="@style/OmniFlowHomeTheme"')) {
    throw 'Unsafe OmniHomeActivity declaration'
  }
}
if (-not $raw.Contains('android:name=".BrowserActivity"')) {
  $browser = @'
        <activity
            android:name=".BrowserActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme"
            android:taskAffinity="dev.omniflow.omniflow.browser"
            android:launchMode="standard"
            android:documentLaunchMode="always"
            android:excludeFromRecents="false"
            android:configChanges="orientation|screenSize|keyboardHidden" />
'@
  $raw = $raw.Replace('</application>', $browser + [Environment]::NewLine + '    </application>')
}
if (-not $raw.Contains('android:name=".MediaPlayerActivity"')) {
  $playerScreen = @'
        <activity
            android:name=".MediaPlayerActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme" />
'@
  $raw = $raw.Replace('</application>', $playerScreen + [Environment]::NewLine + '    </application>')
}
if (-not $raw.Contains('android:name=".MediaDownloadsActivity"')) {
  $downloadsScreen = @'
        <activity
            android:name=".MediaDownloadsActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme" />
'@
  $raw = $raw.Replace('</application>', $downloadsScreen + [Environment]::NewLine + '    </application>')
}
if (-not $raw.Contains('android:name=".MediaDownloadService"')) {
  $downloadService = @'
        <service
            android:name=".MediaDownloadService"
            android:exported="false"
            android:foregroundServiceType="dataSync">
            <intent-filter>
                <action android:name="androidx.media3.exoplayer.downloadService.action.RESTART" />
                <category android:name="android.intent.category.DEFAULT" />
            </intent-filter>
        </service>
'@
  $raw = $raw.Replace('</application>', $downloadService + [Environment]::NewLine + '    </application>')
}
if (-not $raw.Contains('android:name=".BrowserSubscriptionsActivity"')) {
  $subscriptionScreen = @'
        <activity
            android:name=".BrowserSubscriptionsActivity"
            android:exported="false"
            android:theme="@style/OmniFlowBrowserTheme" />
'@
  $raw = $raw.Replace('</application>', $subscriptionScreen + [Environment]::NewLine + '    </application>')
}
# Android 9+ blocks plain HTTP by default. Native BrowserActivity accepts
# explicitly entered HTTP sites and displays an unencrypted-connection warning.
if (-not $raw.Contains('android:usesCleartextTraffic=')) {
  $raw = $raw.Replace('<application', '<application android:usesCleartextTraffic="true"')
} elseif (-not $raw.Contains('android:usesCleartextTraffic="true"')) {
  throw '现有明文传输策略与浏览器 HTTP 兼容要求冲突'
}
$raw = [regex]::Replace($raw, '<activity\b[^>]*android:name="\.ModuleInstallActivity"[^>]*/>', '')
$raw = [regex]::Replace($raw, '<uses-permission\b[^>]*android:name="android.permission.REQUEST_INSTALL_PACKAGES"[^>]*/>', '')
# Independent Z1 ZIP experiment activity: no Android app installer permission.
$zipProbeActivity = @'
        <activity
            android:name=".ZipProbeInstallActivity"
            android:exported="false"
            android:theme="@android:style/Theme.Material.Light.NoActionBar" />
'@
if (-not $raw.Contains('android:name=".ZipProbeInstallActivity"')) {
  $raw = $raw.Replace('</application>', $zipProbeActivity + [Environment]::NewLine + '    </application>')
} elseif ($raw -notmatch '<activity\b(?=[^>]*android:name="\.ZipProbeInstallActivity")(?=[^>]*android:exported="false")[^>]*/>') {
  throw 'Unsafe ZIP probe installer manifest'
}
if (-not $raw.Contains('android:name=".BrowserHostActivity"')) {
  $raw = $raw.Replace('</application>', '<activity android:name=".BrowserHostActivity" android:exported="false" android:theme="@android:style/Theme.Material.Light.NoActionBar" /></application>')
} elseif ($raw -notmatch '<activity\b(?=[^>]*android:name="\.BrowserHostActivity")(?=[^>]*android:exported="false")[^>]*/>') {
  throw 'Unsafe browser ZIP host manifest'
}
# Keep the Windows host aligned with patch_android_manifest.py: migrate a
# pre-existing Router too, and reject partial/unsafe declarations.
[xml]$hostManifest = $raw
$androidNs = 'http://schemas.android.com/apk/res/android'
$routerNodes = @($hostManifest.manifest.application.activity | Where-Object { $_.GetAttribute('name', $androidNs) -eq '.RouterEntryActivity' })
if ($routerNodes.Count -ne 1) { throw 'Expected one complete RouterEntryActivity declaration' }
$routerNode = $routerNodes[0]
$viewFilters = @($routerNode.'intent-filter' | Where-Object {
  @($_.action | Where-Object { $_.GetAttribute('name', $androidNs) -eq 'android.intent.action.VIEW' }).Count -gt 0
})
if ($viewFilters.Count -eq 0) {
  $launcherFilters = @($routerNode.'intent-filter' | Where-Object {
    @($_.action | Where-Object { $_.GetAttribute('name', $androidNs) -eq 'android.intent.action.MAIN' }).Count -gt 0 -and
    @($_.category | Where-Object { $_.GetAttribute('name', $androidNs) -eq 'android.intent.category.LAUNCHER' }).Count -gt 0
  })
  if ($launcherFilters.Count -ne 1) { throw 'Legacy RouterEntryActivity has no unique launcher; refusing migration' }
  $viewFilter = @'
<intent-filter xmlns:android="http://schemas.android.com/apk/res/android">
  <action android:name="android.intent.action.VIEW" />
  <category android:name="android.intent.category.DEFAULT" />
  <category android:name="android.intent.category.BROWSABLE" />
  <data android:scheme="http" />
  <data android:scheme="https" />
</intent-filter>
'@
  $fragment = $hostManifest.CreateDocumentFragment()
  $fragment.InnerXml = $viewFilter
  [void]$routerNode.AppendChild($fragment)
} elseif ($viewFilters.Count -ne 1) {
  throw 'Expected one Router VIEW filter'
} else {
  $schemes = @($viewFilters[0].data | ForEach-Object { $_.GetAttribute('scheme', $androidNs) } | Sort-Object -Unique)
  $categories = @($viewFilters[0].category | ForEach-Object { $_.GetAttribute('name', $androidNs) })
  if (($schemes -join ',') -ne 'http,https' -or
      $categories -notcontains 'android.intent.category.DEFAULT' -or
      $categories -notcontains 'android.intent.category.BROWSABLE') {
    throw 'Unexpected Router VIEW filter; refusing partial migration'
  }
}
$schedulerName = 'androidx.media3.exoplayer.scheduler.PlatformScheduler$PlatformSchedulerService'
$schedulerNodes = @($hostManifest.manifest.application.service | Where-Object { $_.GetAttribute('name', $androidNs) -eq $schedulerName })
if ($schedulerNodes.Count -eq 0) {
  $scheduler = $hostManifest.CreateElement('service')
  [void]$scheduler.SetAttribute('name', $androidNs, $schedulerName)
  [void]$scheduler.SetAttribute('permission', $androidNs, 'android.permission.BIND_JOB_SERVICE')
  [void]$scheduler.SetAttribute('exported', $androidNs, 'true')
  [void]$hostManifest.manifest.application.AppendChild($scheduler)
} elseif ($schedulerNodes.Count -ne 1 -or
          $schedulerNodes[0].GetAttribute('permission', $androidNs) -ne 'android.permission.BIND_JOB_SERVICE' -or
          $schedulerNodes[0].GetAttribute('exported', $androidNs) -ne 'true') {
  throw 'Unsafe PlatformSchedulerService declaration'
}
$bootPermission = @($hostManifest.manifest.'uses-permission' | Where-Object { $_.GetAttribute('name', $androidNs) -eq 'android.permission.RECEIVE_BOOT_COMPLETED' })
if ($bootPermission.Count -eq 0) {
  $permission = $hostManifest.CreateElement('uses-permission')
  [void]$permission.SetAttribute('name', $androidNs, 'android.permission.RECEIVE_BOOT_COMPLETED')
  [void]$hostManifest.manifest.InsertBefore($permission, $hostManifest.manifest.application)
}
# Normalize fragment whitespace on the first pass as well as subsequent runs.
[xml]$hostManifest = $hostManifest.OuterXml
[System.IO.File]::WriteAllText($manifest, $hostManifest.OuterXml, [System.Text.UTF8Encoding]::new($false))

# B04: optional HOME / Widget capability declaration; never a permission grant.
$homeScript = Join-Path $project 'scripts/patch_home_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $homeScript $manifest --apply
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $homeScript $manifest --apply
} else { throw 'Home Host 配置需要既有 Python 3。' }
if ($LASTEXITCODE -ne 0) { throw 'B04 HOME/Widget 声明检查失败，请核对 Manifest。' }
# B03: identical, fail-closed private Player/PiP migration on fresh and legacy hosts.
$playerScript = Join-Path $project 'scripts/patch_player_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $playerScript $manifest --apply
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $playerScript $manifest --apply
} else { throw '播放器 Host 配置需要既有 Python 3。' }
if ($LASTEXITCODE -ne 0) { throw 'B03 私有播放器声明检查失败；请核对 Manifest。' }
# B09: PROCESS_TEXT entry + calendar target visibility; no Router initialization.
$actionScript = Join-Path $project 'scripts/patch_action_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $actionScript $manifest --apply
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $actionScript $manifest --apply
} else { throw 'Action Hub Host 配置需要既有 Python 3。' }
if ($LASTEXITCODE -ne 0) { throw 'B09 Action Hub Manifest 配置失败；请核对 MainActivity。' }
# R3 Todo receiver: same idempotent post-process as Linux, no extra launcher.
$todoHostScript = Join-Path $project 'scripts/patch_todo_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $todoHostScript $manifest
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $todoHostScript $manifest
} else { throw 'R3 Todo Host 需要既有 Python 3。' }
if ($LASTEXITCODE -ne 0) { throw 'R3 Todo 通知 Manifest 配置失败。' }
# Share target is additive; the original Router SEND entry stays untouched.
$sharePatch = Join-Path $project 'scripts/patch_content_share_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $sharePatch $manifest
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $sharePatch $manifest
} else { throw '内容分享 Host 配置需要现有 Python 3。' }
if ($LASTEXITCODE -ne 0) { throw '内容分享 Activity 的 Manifest 接线失败。' }
# File-primary Notes / S00 sources, without the old B05 Room backend.
Sync-OmniContentSources -Apply
$noRoomScript = Join-Path $project 'scripts/retire_content_room_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $noRoomScript $android --apply
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $noRoomScript $android --apply
} else { throw 'Room declaration cleanup requires Python 3.' }
if ($LASTEXITCODE -ne 0) { throw 'Unexpected Room/KAPT Gradle configuration; manual review required.' }
$gradleText = Get-Content -Path $gradleFile -Raw -Encoding UTF8
if (-not $gradleText.Contains('testImplementation("org.robolectric:robolectric:4.14.1")')) {
  Add-Content -Path $gradleFile -Encoding UTF8 -Value @'
dependencies {
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
}
'@
}
# Preserve Android resources in standalone Robolectric tests after removing Room.
$gradleText = Get-Content -Path $gradleFile -Raw -Encoding UTF8
if (-not $gradleText.Contains('unitTests.isIncludeAndroidResources = true')) {
  Add-Content -Path $gradleFile -Encoding UTF8 -Value @'
android {
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}
'@
}
# R3 SAF user file picker; same conservative manifest patch as Bash.
$documentsScript = Join-Path $project 'scripts/patch_documents_host.py'
if (Get-Command python -ErrorAction SilentlyContinue) {
  & python $documentsScript $manifest --apply
} elseif (Get-Command py -ErrorAction SilentlyContinue) {
  & py -3 $documentsScript $manifest --apply
} else { throw 'R3 Documents Picker registration requires Python 3.' }
if ($LASTEXITCODE -ne 0) { throw 'R3 SAF manifest registration failed.' }

Push-Location $project
try {
  & flutter pub get
  if ($LASTEXITCODE -ne 0) { throw 'flutter pub get 执行失败' }
  Write-Host 'OmniFlow P0：原生路由入口与按需 Flutter Host 已同步。'
} finally { Pop-Location }

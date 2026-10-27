# B06 Unified Info Hub / Home continuation — 2026-10-27

## Baseline and scope

- Base: `integration/b05-b08-audio-20261027@11f13e800d8286613be783f6bd0fa57af77a115f`.
- Continuation branch: `feature/info-hub-unified-home-20261027`.
- This slice reuses the existing B06 Source/Metric/Card, RestrictedHttpClient,
  CredentialStore, v1 projection and refresh controller. It does not introduce a
  second HTTP/RSS/credential repository.
- No Room/content schema change.
- PR #61 currently owns B05 RSS/content capture wiring in
  `info_cards_page.dart` / `router_settings_page.dart`; this slice does not
  modify those overlapping files.

## Implemented user flow

1. User opens the existing Info Hub and its API source/card surface.
2. Cached API cards are projected into a bounded display-only Home payload.
3. A successful refresh updates that payload; a failed refresh keeps the last
   successful value and marks it stale instead of fabricating zero.
4. Source configuration changes publish the stale/config-changed state before
   a replacement request can succeed.
5. Native Host validates and stores at most four display projections.
6. Native Home reads the projection only after its first frame and shows the
   first configured API card. Returning from the Info Hub refreshes the local
   Home state. Home performs no API request and does not decrypt credentials.

The Home payload contains only bounded `cardId`, `sourceId`, title, display
strings, status and last-success timestamp. It contains no URL, authRef, secret,
request body or raw response.

## Additional repair

Legacy re-projection now keeps v1 legacy cards in their original order before
custom API cards, matching `saveCustom()`. A legacy edit/import therefore no
longer flips the two groups.

## Verification added

- `test/home_info_snapshot_test.dart`: zero vs missing, stale semantics,
  URL-free list projection, four-card bound.
- `test/info_sources_v2_test.dart`: legacy ordering regression.
- `native/android/test/HomeContractChecks.kt`: native snapshot count/status/
  control-character guards.
- `tools/test_info_center_integration.py`: existing integration guard extended
  for the Flutter -> Host -> Home snapshot path.

Local execution environment available to this continuation has Java/Kotlin and
Python but no Flutter/Dart SDK. A portable Kotlin policy check is run locally;
full Flutter analysis/tests, generated Android Host tests and debug APK build
must be taken from the PR workflow and reported separately.

## Not completed in this slice

This is not a claim that all B06-U1/M1/M2 is complete. Remaining U1 work includes
one visual card list across legacy/API cards, cross-type drag ordering, exact
Home deep-link to a specific card/source, and coordinated final wiring with the
B05 RSS/content-capture PR. M1 change-event history/thresholds and M2 scheduled
monitoring are untouched.

## Optimization pass (same Draft PR)

- Source/account/metric version changes call `invalidateForVersion` to
  replace prior extracted values and last-success time with an empty,
  explicitly stale generation. A failed first refresh of the new generation
  cannot inherit successful values from the previous generation.
- `SourceRefreshController` rechecks the complete source signature at the
  queued persistence boundary, preventing a late request from writing
  snapshots after the source was edited/deleted. The earlier redundant
  repository read was removed.
- Source refresh UI activity is keyed by the complete source generation
  through `SourceRefreshBusyTracker`. Editing a source while an older request
  is active no longer suppresses the new request or lets the old completion
  clear the new loading state.
- `InfoSourcesPage` discards results whose full source configuration no
  longer matches; Home publishing is serialized, deduplicated after a
  successful publish and canceled for obsolete pending generations.
- Dart-to-native Home projections reject old `sourceVersion` snapshots.
  The bounded protocol now also carries `refreshMinutes` (0/15/30/60);
  prior persisted payloads without the field default to manual mode.
- Native Home derives local TTL expiry from the last successful timestamp,
  so reopening Home does not claim an old API value is fresh. The Router's
  startup path, API transport and credentials are unchanged.

### Regression coverage added

- Dart: previous-generation secret/account value never reaches Home projection;
  source invalidation JSON round-trip; authentication failure after source
  switch keeps values empty; deterministic queued-write race after editing.
  The UI busy tracker also has a regression for overlapping old/new
  generations and the obsolete completion path.
- Kotlin Home contract: TTL boundary, manual refresh exemption, legacy
  payload without TTL and unsupported TTL rejection.
- Existing Python integration guard checks TTL, source generation and
  publication queue entrypoints without a second test framework.

### Verification boundary

- On this execution host, Flutter/Dart and Android SDK are unavailable.
- Local Kotlin  policy subset compiled with `kotlinc` and ran 9 focused
  checks (value zero, 15-minute boundary, stale status, manual mode,
  backward-compatible absence, invalid types/intervals, count and text
  bounds). This validates the extracted pure Kotlin policy, **not** the
  Android Host or UI.
- Previous PR workflow attempts returned an Android job with zero executed
  steps; source analysis, Flutter tests, Debug APK, same-signature update,
  API and device Home behavior are **not** verified.

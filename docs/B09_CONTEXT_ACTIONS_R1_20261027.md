# B09 Context Actions R1 — continuation record

Date: 2026-10-27  
Branch: `feature/b09-context-actions-r1-20261027`

## Baseline and reuse

- Current repository `main` observed at start: `58b453b263e39fb4abd04455c51e6a59cf858136`.
- B05/B06/B07/B08/audio dependencies are still stacked on
  `integration/b05-b08-audio-20261027` (PR #60), observed at
  `11f13e800d8286613be783f6bd0fa57af77a115f`.
- Existing B09 work was found on `feature/b09-action-hub-20261027` at
  `4f88dad64226823639a619d2ab8d59a2993fb471`. R1 continues from that
  exact existing result instead of creating a second action engine.
- The existing B09 branch already contained the action registry/parser,
  confirmation signature, audit store, B07 planner adapter, B05 content save,
  native ActionBridge and Action Hub UI. It did **not** contain Host/Workspace
  wiring: the generated Host did not copy ActionBridge/ActionRequestPolicy,
  MainActivity did not instantiate ActionBridge or implement its seed method,
  and no Action Hub workspace destination existed.

No local worktree supplied by another task was reset, cleaned or modified.
This execution surface exposes repository branch mutations rather than an
existing developer checkout, so R1 was isolated as a new remote branch.

## First real flow implemented

1. A host app explicitly invokes Android `ACTION_PROCESS_TEXT` for selected
   text.
2. MainActivity captures only `EXTRA_PROCESS_TEXT`, its read-only flag and a
   fixed source scope. OmniFlow does not scan the screen, clipboard or library.
3. The workspace routes to `action_hub`. The Action Hub consumes the context
   once and applies deterministic local suggestions.
4. A meeting notice with an explicit date/time becomes an editable calendar
   draft. Date/time/location are visible in the UI.
5. Android enumerates actual handlers for the standard calendar event
   `ACTION_INSERT` signature. The user must choose one target package.
6. Preview binds the selected package and effective parameters into the action
   plan. Confirmation consumes one approval.
7. Native dispatch re-checks that the same package still handles the calendar
   intent, sets that package explicitly, and opens the calendar event draft.
   There is no fallback to another calendar app.
8. The result is displayed as “opened / waiting for you to continue in the
   target app”. It is never reported as “event saved”. A separate user-marked
   completion state is recorded distinctly from program-confirmed completion.

## Capability and approval hardening

- Calendar target capability is checked when previewing and again immediately
  before native handoff.
- Search plans now bind the execution-relevant source configuration
  (name/alias/template/mode/action type/package/activity) as well as source ID
  and query. Native dispatch rejects a changed source with `STALE_PLAN`.
- Model JSON is still restricted to the local action whitelist. AI output may
  suggest event location but cannot supply an arbitrary package/activity.
- Native action IDs remain allowlisted. Shell, arbitrary Intent URI and generic
  activity/package fields are not exposed to model output.
- Existing durable native one-time reservation remains in use. A process
  interruption after reservation is not automatically replayed.
- Existing Action Hub audit still stores only opaque plan/action/status/time
  metadata plus a content receipt key; it does not persist selected text or
  action arguments.

## Shared wiring kept separate

Shared files changed by R1:

- `native/android/MainActivity.kt`
- `native/android/WorkspaceContract.kt`
- `lib/src/workspace/workspace_launch.dart`
- `lib/src/workspace/workspace_bridge.dart`
- `lib/main.dart`
- `scripts/bootstrap.sh`
- `scripts/bootstrap.ps1`
- `scripts/patch_action_host.py`

The contemporaneous B05 UI PR #61 changes
`lib/src/pages/router_settings_page.dart`,
`lib/src/pages/info_cards_page.dart` and
`native/android/BrowserActivity.kt`. R1 intentionally does not edit those
three files. Browser/RSS/content-detail context buttons therefore remain a
later serial integration slice rather than competing shared edits.

## Interface changes

No B05 Room/content schema version is changed.

- Workspace wire destination: adds `action_hub`.
- Flutter/native action channel `dev.omniflow/actions.v1`:
  - `takeContext` returns a bounded schema-v1 explicit context envelope.
  - `listTargets({actionId})` currently enumerates calendar-draft handlers.
- Generated Android manifest:
  - MainActivity advertises `ACTION_PROCESS_TEXT` for `text/plain`.
  - package visibility adds the standard calendar event INSERT signature.
- Existing `dispatch` envelope remains versioned by plan ID/revision/signature;
  calendar arguments add `targetPackage` and optional `location`; prepared
  search arguments add source-configuration binding fields.

## Verification actually executed in this environment

The available container has Python 3, Java and Kotlin, but no Flutter or Dart
CLI and no generated Android SDK Host.

Executed against copies of the exact branch source fetched from GitHub:

- `python3 -m unittest discover -s tools -p test_action_host.py -v`
  - 4/4 passed: PROCESS_TEXT patch, calendar visibility query, idempotence,
    existing queries preserved, missing MainActivity refused.
- `python3 -m py_compile scripts/patch_action_host.py tools/test_action_host.py`
  - passed.
- Kotlin smoke for `ActionRequestPolicy.kt`
  - 12 assertions passed.
- Kotlin smoke for `WorkspaceContract.kt` +
  `WorkspaceContractChecks.kt`
  - 15 scenarios passed, including `action_hub`.

Source tests added/updated but **not locally executed here** because Flutter/Dart
is absent:

- `test/action_context_test.dart`
- `test/action_core_test.dart`
- `test/action_engine_test.dart`
- `test/action_hub_page_test.dart`
- `test/workspace_launch_test.dart`
- `native/android/test/ActionRequestPolicyTest.kt`
- `native/android/test/WorkspaceContractTest.kt`

A repository CI run and Android Debug build must be reported separately.
No physical-device handoff has been claimed.

## Device acceptance still required

At minimum on a real Android device:

1. Select a meeting notice in an app that exposes PROCESS_TEXT actions and
   choose OmniFlow.
2. Verify the selected text alone appears, the read-only state is accurate,
   and a meeting draft is recognized without AI.
3. Select an installed calendar app, edit time/location, preview, confirm, and
   verify **that exact app** opens an unsaved event draft.
4. Remove/disable the selected target after preview and verify dispatch fails
   without fallback.
5. Verify copy is program-confirmed locally while calendar handoff remains
   “opened / awaiting continuation”; user-marked completion remains distinct.
6. Kill/recreate around an executing external handoff and verify no automatic
   replay and no restored approval.

## Deliberate R1 stop boundary

This R1 does not claim the whole B09-C2 matrix is integrated.

Still pending serial slices:

- browser selection/URL context entry;
- content-detail and RSS context entry;
- URL open/extract actions (currently shown unavailable rather than simulated);
- translation/annotation/package actions without a real backing module;
- writable PROCESS_TEXT result return (R1 reads and preserves the read-only
  contract but never writes selected text back);
- recurring calendar rules;
- physical-device evidence for external handoffs;
- full Flutter analyze/test and Android Debug build on a suitable toolchain.

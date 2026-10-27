# S00 · Open File Storage Core — slice 1 handoff

Date: 2026-10-27. Base main: `ad958d2057d249be4ba738ac8f72ac4609b65bfb`.
Branch: `feature/s00-open-file-core-20261027`.

## Scope actually implemented

- Added pure Kotlin `OpenFileRevisionPolicy` to define stable note filenames, accepted SHA-256/revision invariants, idempotent retry, external-edit conflict and stale revision rejection.
- Wired the policy into **existing explicit** `DocumentsWorkspace.publishNote` SAF export path. Unchanged export returns the old receipt; mismatched file hashes and revisions are rejected before overwrite.
- Added JUnit test source and updated `scripts/sync_content_sources.py` TEST_FILES so the generated Android host receives it. Existing source synchronization already recursively copies Kotlin production files in `native/android/content`.
- No migration, no change in B05 Room source of truth, no new storage permission, no change to media/Router/Home startup paths. This is a focused risk-reduction slice **not** an implementation of Markdown as the authoritative primary store.

## Execution evidence

- Queried GitHub main and AGENTS.md, verified no open PR at start, inspected existing `DocumentsWorkspace.kt`, `ContentDatabase.kt`, Todo and Home storage.
- Re-fetched three actual committed files; **11/11 read-only structural checks passed**, verifying shared policy, use in SAF write path, fail-closed dispositions, filenames, permission logic and presence of tests. Structural checks are NOT execution tests.
- **Not run:** Python sync test, Kotlin JUnit, Android Gradle, Room, Flutter, Debug APK, device SAF provider tests, migration. GitHub-connected environment has no verified local repo/Android SDK checkout. These remain UNKNOWN, not PASS.

## Risk / next action

- SAF `openOutputStream("wt")` still cannot guarantee atomic CAS against other editors. Existing export is a Room projection, not the authoritative store.
- Proposed revisions are checked against a known old file hash but an external writer can race between read and write. A genuine file-authoritative store must use versioned staging, read-back verification, a durable commit pointer and recovery journal.
- Current UI does not switch to Markdown file source-of-truth. Existing Room note data must remain untouched.
- Next S00 slice: add versioned SAF commit/recovery mechanics to the one existing DocumentsWorkspace, with actual provider/JUnit tests and safe rollback; only then begin S01 non-destructive Room-to-Markdown migration. Do not open S01–S09 implementation PRs claiming completed dependencies.


## Slice 2: explicitly staged Markdown migration candidates (2026-10-27)

- Added `OpenNoteMarkdown.kt`: portable Markdown with bounded UUID/revision identity and YAML-frontmatter fields; original body appended without rewriting its content.
- `DocumentsWorkspace.stageNoteMigration` creates an **immutable named candidate** (`note-<uuid>-migration-r<revision>-<hash12>.md`) only after the user has granted a writable SAF tree. It reads the file back and validates SHA-256; retries with identical content read/verify rather than overwrite; different payloads get a distinct filename. Store `migration:<id>` projection only after validation; protect existing mapped candidates against silent tree changes.
- Exposed `stageNoteMigration` through the existing Documents MethodChannel and `DocumentsWorkspaceClient`, with an explicit per-note action in `DocumentsWorkspacePage`. This does not silently migrate or activate any records, and leaves all Room writers unchanged.
- Added `OpenNoteMarkdownTest.kt` JUnit source and registered it in `scripts/sync_content_sources.py` for generated Host syncing. **Not executed**, per user decision to batch acceptance after S00–S09 code migration.
- **Critical outstanding safety limitations:** no authority cutover, no crash-safe version pointer, no bulk migration, no application-file index rebuild, no protection against stale Room changes after a candidate is made, and no provider-level true atomic CAS. On any error the old Room record is untouched. The exported candidates must not be treated as complete user backups or current primary data.
- Next S00 step: verified commit registry and recovery for staged files, provider capability policy; then S01 bulk candidate enumeration/format preservation, hash audit and opt-in per-user cutover after code is completed. Do not clear old databases.

## Slice 3: reopen and inspect staged candidate (2026-10-27)

- Added `DocumentsWorkspace.inspectNoteMigration(itemId)` to read the persisted `migration:<UUID>` projection on demand, recheck the same SAF tree, validate recorded candidate filename, revision and SHA-256, locate document ID and recompute the actual bytes hash. Returns separate `not_staged`, `verified`, `missing`, `conflict` states; invalid projection, unavailable tree and revoked grant fail closed.
- Exposed `inspectNoteMigration` via existing channel, client and an explicit workspace UI action. It does not write, promote, delete or change the Room note.
- Validation this continuation: remote source inspection / static wiring checks only, no Kotlin/JUnit/Gradle/Flutter or Android-device execution, in accordance with deferred central acceptance. New paths remain unvalidated at runtime.
- Not complete: durable multi-version **commit pointer**, interruption journal, staged-but-unmapped orphan discovery, portable reversible migration audit, and S01 cutover. `verified` only proves candidate bytes equal the mapping hash; it does **not** prove the old Room source has not changed since staging. Old databases untouched.
- Next step: detect orphan candidates by bounded directory scan and correlate with the latest Room source revision/hash before committing; design a no-overwrite version pointer with crash recovery. Do not claim the Markdown authority transition complete.

# Internal memo compatibility, not a visible module

## Current scope

The latest user instruction is to match the current website's module visibility: memo is hidden. This work is retained only for data compatibility and recovery. Do not add a memo navigation item, dashboard shortcut or ordinary Activity launch. The parent integration owns the current shared module catalog. The earlier b242 five-item catalog and memo renders are historical development references, not the final visible navigation or an accepted memo screen.

The dedicated `NativeMemosActivity` is internal, not exported, disabled by default and is not wired into `NativeWorkbenchActivity`. All existing memo groups, group associations, bodies, titles, outbox entries, frozen requests and recoverable deletions remain intact. No migration deletes or flattens stored group data.

## Storage and ownership

`NativeMemoEditor` reuses the existing process owner and serial local executor. A nested `DraftWriteExecutor` coalesces draft snapshots while preserving FIFO boundaries around saves, navigation checkpoints and structural actions. Each memo owns an identity-scoped JSON envelope. The Activity saved state contains only record pointers, selection, scroll and fullscreen flags; EditText hierarchy text saving is disabled.

SQLite remains authoritative for records and outbox state. `MemoDraftJournal` keeps bounded atomic app-private recovery copies, including invalid or oversized content that cannot become a memo record. It escapes unpaired UTF-16 surrogates before UTF-8 storage and rejects malformed UTF-8 without resetting files. Per-file size is capped at 8 MiB, the recovery directory at 32 MiB, and each editor field at 1 Mi UTF-16 code units. An over-limit insertion is rejected whole with a visible error, never silently truncated. If neither store can accept a draft, navigation is blocked and the input remains visible for copying.

Core primitives are narrowly memo-scoped:

- `createNativeMemo` commits a default group only when required, the new memo, action receipt and selection together. Per-entity action receipts prevent duplicate records when an older creation is retried after another creation.
- `retainNativeMemoDraft` checks the frozen account/scope and envelope identity atomically. After an identity change, only the original scoped private journal may retain the old input; the new core owner is not modified.
- `saveNativeMemoDraft` checks exact record/content baseline, envelope target/content, current identity, live parent group, conflict and frozen-request protection. It consumes a draft only when its raw envelope still equals that save's frozen snapshot. Newer input is never copied back into widgets from an older callback.
- `nativeMemoSavedBaseline` uses the core's own validation and Unicode whitespace normalization. A newer draft can recognize its own predecessor save after process restart.
- `setNativeMemoLocation` is an advisory atomic scoped pointer; failure to persist navigation does not prevent viewing an already durable recovery draft.

The compatibility UI can edit locally without the user's computer or a live website. It does not call APIs, request sync, create credentials, grant upload consent or change global synchronization settings. Existing shared runtime scheduling, operation order, remote CAS handling and prior consent gates are left unchanged. No new permission to upload or publish is inferred.

## Historical visual evidence

The earlier implementation used frozen `reference-301/deployed-b242/public` final DOM/CSS, not the obsolete standalone UI or the APK branch's differing web source. The Oct 27 memo phone image is a supplement from the same deployed frontend; it is not a proven 3.0.1 APK memo photograph. Native 360/320 synthetic View.draw/Skia renders used NoActionBar before onCreate and explicit zero system-bar/cutout/IME Insets, with no cropping. They do not establish phone, OPPO, real-IME, tablet or device acceptance, and are not a current visible-module deliverable.

## Verification

The default `nativeMemoTest` task is nonvisual compatibility coverage: 20 real native SQLite repository cases and 28 deterministic editor/journal cases. Existing broader domain and SQLite regressions are run separately. The Activity widget tests remain compiled for internal regression work but are not part of the default memo compatibility task or default visible navigation.

No production data, network service, login, signature, private key, computer installation or phone installation is involved in these tests.

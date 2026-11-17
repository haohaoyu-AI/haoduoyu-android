# Native daily-todo remarks

This implements the current website's daily-todo remark interaction with native
Java Views and standalone local persistence. It does not implement or call the
new website PATCH `/todos/:id/note` endpoint, which is outside the verified native
sync contract. The UI identifies the text as 本机备注 and explains that it is not
synchronized to the website.

## Website basis

The 2026-11-09 public deployed source in the separately retained
`reference-current/live-app.js` has 添加备注 / 编辑备注 in each daily row menu
(lines 7960–7993), a 待办备注 editor, 备注或未完成原因 input, and a 4000 UTF-16-unit
limit. Row rendering includes the remark at line 8418. Native menus preserve the
existing edit/copy first choice and recoverable-delete last choice.

## Local contract

- Optional `todo_remarks` sidecar inside `native_local_features_v1`. Missing data
  reads as no remark without a write; malformed/unknown state is never reset.
- Entries are bound to the exact daily todo entity key and date. Existing opaque
  server identifiers are supported. Only an existing live daily todo and the
  same account/scope may receive a save. Completion is independent of remark CAS.
- Local remark versions and idempotency receipts never enter remote records,
  outbox payloads, frozen requests, workspace identity, or upload consent.
- Text is exact, including leading/trailing whitespace and line endings. Empty
  text clears the visible remark while retaining a versioned tombstone. Invalid
  UTF-16, unsupported controls, and >4000 units are rejected without truncation.
- Recoverable drafts store ASCII-encoded UTF-16 units so even rejected unpaired
  surrogates survive SQLite close/reopen and native backup export.
- Note save and exact frozen-draft consumption are one transaction in the
  existing process-wide SQLite writer. A newer draft is never consumed. A local
  lost-response outcome is read-only reconciled; unresolved outcomes block later
  writes until one of the two exact states is confirmed. Retrying one frozen
  intent cannot create another semantic version or overwrite a later remark.
- The editor keeps accepting input during a save. A completed older save cannot
  close or clear newer typing. Activity saved state retains the same target and
  in-flight receipt, and rebases newer input only after confirming that receipt.
- Close/Back checks that its exact draft is durable before hiding the editor.
  Failed retention leaves the input visible and copyable. A stale-window save
  keeps its draft; updating the current version requires explicit review of both
  the current saved remark and the draft.
- Todo completion, recoverable deletion/restoration, and reopen leave the
  date-bound sidecar intact. No other entity/date receives the text.

## Verification

New tests: `TodoRemarksTest` (15 pure contracts), `TodoRemarksSqliteTest` (4 real
Robolectric NATIVE SQLite contracts), and 9 remark methods in
`NativeWorkbenchActivityTest`. The latter cover UI save/edit/clear, rejected
input, close/Back retention failure, old-window review, newer typing during
save, Activity recreation during save, deleted targets, and native 360/320
rendering. Existing tests and assertions are unchanged.

The programmatic daily-row screenshots use real Android View.draw/Skia at
360x800 and 320x740. Modal artifacts are actual native dialog decor, not a full
phone-window screenshot. No physical device, IME, system-bar acceptance,
installation, signing, production data, or network writes are exercised.

Validation logs and screenshots are kept under the task's ignored `validation/`
and verification results directories. The parent integrates and revalidates the
focused change with its independently developed navigation/notes changes.

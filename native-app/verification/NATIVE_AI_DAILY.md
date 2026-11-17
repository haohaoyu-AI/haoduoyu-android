# Native AI 日报 checkpoint

## Scope and verified sources

The main module is `modules.NativeAiDailyActivity`. It uses real Android Views and the shared native frame, not WebView. The final module catalog and cross-module routes remain owned by parent integration. Hidden memo data/code is untouched.

- Structure and date semantics: the current public `live-app.js`, SHA256 `209767820e131e0e4315a2dca6afcbe74e7b2a3b4d0b632d8a279af04d1cc226`, verified from the saved HTTP 200 script on 2026-11-09. Relevant sections: lines 6299–6416 and 13375–13480.
- Visual frame: the approved old APP 3.0.1 deployed-b242 source. All 11 saved frontend blobs were independently rechecked against the source manifest. Current versioned CSS returned HTTP 403; no retry or alternate route was used to bypass that restriction. Therefore this is not a current-CSS pixel-match claim.
- A selected calendar date D shows reminders for D and reports whose work date is D−1. A valid ISO date on the content's first line takes precedence; otherwise the report submission instant is converted to Asia/Shanghai. Month arrows move only the visible month.
- Author groups use the current exact aliases and the fixed Grok bot, Gemini, GPT, other-author order. Original bodies, unknown fields and opaque server hashes are retained. Unknown work dates remain stored and are disclosed separately, never assigned to the selected day.

## Local-first and import boundaries

Initial entry, calendar/date changes, tab changes, and resume/recreation read only private phone-local files. They do not open a module session, verify a web identity, request HTTP, create a notification channel, or generate a report. Missing local data, a valid empty collection, a damaged file and a failed read have distinct states.

- `LocalRemindersStore.readDay(day)` returns a complete explicitly imported day or null. `importCompleteDay(day, data, importedAt, origin, sourceScope)` validates all reminder rows and timestamps before an atomic write. The older four-argument overload remains compatible with existing explicit local copies.
- `LocalAiReportsStore.read()` and `importComplete(data, importedAt, origin, sourceScope)` provide an independent complete report collection. Partial/incomplete pagination, duplicate IDs, bad checksums, malformed UTF-8 and damaged envelopes cannot become current data or replace the previous copy. Online imports require a nonempty verified source scope.
- The gear contains explicit online import actions. These reuse the existing read-only `RemindersReader` / `AIReportsReader` and `ModuleRuntime.scopedLoaded` contract. Only a complete fresh result with a verified scope can be imported automatically after that action. Cached data and partial reads never trigger adoption.
- A previous unverified remote identity requires an explicit choice to view. A second, separate action is required to adopt that viewed copy into device-owned records. Its provenance records `EXPLICIT_OFFLINE_CHOICE`, rather than claiming a verified current identity.
- `NativeRemindersActivity` remains a secondary compatibility/local-notification page. `EXTRA_NOTIFICATION_SETTINGS` opens its opt-in notification controls from AI 日报. Entry itself never requests permission. The original notification engine, alarm IDs, channel and receivers remain unchanged.

The parent owns the notification PendingIntent target change to `NativeAiDailyActivity`, while retaining the legacy Activity registration for old PendingIntents.

## Validation and evidence

The focused first screenshots were rendered and visually inspected before the aggregate module regression. They are actual Android `View.draw` / Skia renders through Robolectric native graphics at 360×800 and 320×700, with NoActionBar applied before onCreate and explicit zero system-bar/cutout/IME app-content insets. They are uncropped. Report screenshots are natively scrolled, with the scroll offset recorded in each receipt.

Evidence directories in the isolated worktree:

- `validation/native-ai-daily-renders/`: five current-module PNGs, JSON rendering receipts, module counts and unsigned-APK verification.
- `validation/native-301-reminders-renders/`: reminder compatibility renders, source-blob verification and command logs.

Latest module regression: 314 tests, 0 failures/errors/skips, including 58 owned reminder/AI 日报 tests. This is module regression coverage, not full merged-app or physical-device acceptance. Android unsigned `assembleRelease` and `lintRelease` passed. Existing lint warnings and toolchain analytics/platform-tools notices are not claimed as zero-warning results.

## Remaining limits

No production records, account sign-in, credentials, phone actions, installation, signing, generation or notification delivery were used. No authentic 3.0.1 AI 日报/reminder phone screenshot exists for a pixel comparison. The current stylesheet could not be read, so calendar styling is a native mobile interpretation of the current verified structure in the approved old visual frame.

Report/reminder Markdown uses the existing safe native span subset. Rich browser-only formatting such as tables/images can remain visible text; remote images and automatic external links are not loaded. Device-owned imported copies are independent of the core work-record database; they are not automatically added to its existing backup/export schema in this change. Final shared-shell inset/routing integration and physical-device/background-notification acceptance remain parent/device checks.

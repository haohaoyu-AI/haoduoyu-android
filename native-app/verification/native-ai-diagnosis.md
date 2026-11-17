# Native AI诊断, cloud implementation 2026-11-09

## Implemented

- Native Java Views under `NativeAiDiagnosisActivity`, using the accepted 3.0.1 `NativePageShell` and `WorkbenchTheme`. Current website module names and two subpages are retained: 求助API / 诊断报告. Calendar is Sunday-first; reports are archived by creation time in Asia/Shanghai and every run is kept separately.
- `LocalDiagnosisStore` uses its own app-private SQLite database. Opening it, returning to it, choosing a date/month, reading a full report and explicitly switching saved local sources do not require network, login, permissions, the website or `OfflineRuntime`. The core database, outbox, drafts and existing module cache are not adopted or mutated by these local operations.
- Existing records can be explicitly imported with the button “从网站只读导入诊断记录”. Only GET requests are exposed to the reader. The current verified `ModuleRuntime` scope is received only for a fresh complete response. Cached, unverified/offline, partial, failed, denied and cancelled results are never imported as a newly verified identity.
- A full set is validated before a SQLite transaction. Rows, original strings, unknown JSON fields, provenance, exact previous row revisions and selected source commit atomically. Distinct scopes are retained separately. A later online list omitting an older saved run does not delete it. Re-importing an identical run does not add another revision. SHA-256 integrity checks apply to saved current rows before display.
- A fresh device with no saved data is distinct from a completed import containing zero runs. Missing, null, non-integer and invalid metrics are rejected rather than replaced with zero. Failed/uncertain/running records retain their real statuses; the UI does not turn a saved running observation into a live progress indicator. Uncertain states explicitly warn that cost may already have occurred and no retry is performed.
- Native text/spans display Markdown. A full-original toggle, original text copy and complete JSON-record inspection preserve exact report content. HTML, scripts, remote images and automatic links are not executed. There is no WebView in this module.
- Source switching is explicit, offline and labelled as device-owned data whose current website identity has not been verified. Existing remote `readLast` or scoped caches are not silently adopted on entry.
- Configuration writes, credentials, diagnosis generation, release/acknowledgement mutations and provider calls are deliberately not implemented. 求助API is visibly unavailable, rather than producing an invented report. This is a native report-reading/import implementation, not completion of the external paid diagnosis flow.

## Contract evidence

- Current public deployed `live-app.js`, SHA-256 `209767820e131e0e4315a2dca6afcbe74e7b2a3b4d0b632d8a279af04d1cc226`, independently HTTP 200 verified by the parent. Source receipt: `current-website/LIVE_RECEIPT.json`. Relevant current web functions: `readOpenAiRuns`, `renderOpenAiRun`, `renderAiDiagnosis`, `paintAiCalendar`, `paintOpenAiDiary`.
- Exact server projection and list contract: `haohaoyu-AI/haoduoyu-web`, fixed commit `5044ed66af80f9593879453d23c88c3851a06f12`, `src/openai-review.mjs`, Git blob `ded7fa4b536234c24e857696d29fc49e54bc7978`. https://github.com/haohaoyu-AI/haoduoyu-web/blob/5044ed66af80f9593879453d23c88c3851a06f12/src/openai-review.mjs
- Account constant: same fixed commit, `src/openai-review-data.mjs`, blob `1fa510b4a7dce4d54c5a18f61363fe9057c6f788`, `REVIEW_ACCOUNT='V字'`.
- Existing records endpoint: GET `/api/v1/openai-review/runs?offset=0`, then offsets increasing by observed rows. Server query uses LIMIT 51, exposes at most 50 rows plus Boolean `has_more`. A continuing page must contain 50 unique runs. Duplicates, bad pages, interrupted reads, an incomplete continuation or schema drift reject the entire import.
- Required `runView` fields are checked, including status/stage, mode, UUIDs, account, created/completed/released timestamps, Beijing archive date, original report/model/error strings and safe nonnegative integer metrics. Unknown fields are retained. The current production frontend and the fixed server branch may evolve separately. If the actual response differs from this verified schema, import fails closed and the old device data remains; no production API was queried to claim otherwise.

## Limits and retention

Each full import is bounded to 1,000 pages, 50,000 runs and 16 MiB. One row is bounded to 2 MiB. The independent store permits eight scope sources and 64 MiB of current-plus-revision payloads. No automatic data eviction or deletion is implemented. A capacity failure rolls back the complete import and keeps existing sources and source selection.

## Backup boundary

The existing Main “导出本机备份” covers the existing core SQLite repository only. It does **not** include `haoduoyu-diagnosis.db`, imported source records or retained diagnostic revisions. This task does not implement a whole-store diagnosis JSON export or restore. A single report's exact original text and its current full JSON record can be copied from the native detail dialog; this is not a complete backup and does not include all previous revisions. The native report page explicitly discloses this boundary. Re-reading records from the website is not a backup guarantee, particularly for older saved versions or records no longer present online. No automatic local deletion occurs, but uninstall, data clearing or device loss can still lose this independent data.

## Verification workflow

Use the existing cloud toolchain, not a user computer:

1. `python ../tools/run-gradle.py -p native-app/verification/jvm-tests writeVerificationClasspath`
2. `python native-app/verification/run-direct-junit.py --java-home ../tools/jdk-17.0.2 --name native-ai-diagnosis-final --heap-mib 512 --metaspace-mib 384 --class-name xyz.haoduoyu.personal.modules.DiagnosisReaderTest --class-name xyz.haoduoyu.personal.modules.LocalDiagnosisStoreTest --class-name xyz.haoduoyu.personal.modules.NativeAiDiagnosisActivityTest --class-name xyz.haoduoyu.personal.modules.ModuleRuntimeTest`

Focused coverage includes exact GET pagination, interruption, second-page failure, duplicate IDs, schema/Unicode/date/metric rejection, unknown-field preservation, SQLite rollback on mid-import failure/capacity failure, persistence, separate identity sources, previous-version retention, damaged checksums, no fallback selection, no automatic network, raw original text, dialogs and Back, recreation, repeated taps, cancellation, denied/offline imports, same-scope old cache rejection, source chooser and native navigation/settings.

Synthetic View.draw/Skia renders are generated in `validation/native-ai-diagnosis-renders` at 360×800 and 320×800. Receipts identify cloud rendering, synthetic data, zero network, zero WebViews and explicit zero system-bar/cutout/IME insets. Theme.Material.Light.NoActionBar is applied before onCreate. The report close-up uses real native ScrollView scrolling, not image cropping. These are not screenshots from an emulator or physical device and do not establish OPPO rendering, upgrade persistence or final 3.0.1 visual acceptance.

The build remains unsigned and preserves the production package/signing configuration. No key, phone install, user data clearing, website change, production API read/write or paid API execution is part of this work. Parent owns the final shared navigation/Main integration and aggregate release verification.

## Fresh result

The final unchanged sources passed 44 focused checks (9 reader, 8 SQLite, 14 native UI, 13 shared-runtime), including a damaged-local-store unavailable state rather than an invented empty list. Release assemble and release lint passed on the final sources, with 0 errors and 106 warnings; no suppression or baseline was added. The unsigned module validation APK has a valid ZIP CRC and intentionally fails signature verification. It is not a final integrated launcher candidate and is not a signed installable release. `native-ai-diagnosis-result.json` records source hashes, validation and the four exact render receipts. The 360 report image has native ScrollView scrollY 430 and viewport top 64; a native pixel assertion verifies that scrolling leaves the fixed 64-pixel header unchanged.

The worker uses the parent's exact `NativeNavigation`/`NativeModuleCatalog` files for verification, without including them in this focused module commit. Parent integration must include the matching shared navigation with `openSettings` support.

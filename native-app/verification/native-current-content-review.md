# Native current content review, device-local first

## Scope and source boundary

This is the current website's content-review module in the accepted historical APP 3.0.1 visual shell. It is not the old media overview, and it does not expose memos, reminders or historical media navigation.

The parent verified the public current script on 2026-11-09:

- Current app.js SHA256: 209767820e131e0e4315a2dca6afcbe74e7b2a3b4d0b632d8a279af04d1cc226.
- Public shell query: 9ee30aaf90e1117f092292da432619cecbc62abd63443b5bd4c8b06d92e9d59a.
- Functional source: web/pages/content-review.mjs, web/review-controller.mjs, review-overview-metrics, review-list-observation, review-list-metrics, review-traffic-card, review-imitation and review-benchmark-library as present in that script.
- The exact current production CSS request returned HTTP 403. It was not retried or bypassed. No claim of current CSS pixel parity is made.
- GitHub main was an older tree, not current production. The compatible service source was independently read from feature/openai-review-20261108, commit 5044ed66af80f9593879453d23c88c3851a06f12, tree a80a139cc4d71bc24a246c6805cd449d8842a882. src/content-review.mjs blob 26133f408b11646e847d4154a63451fc0b43f100; src/review-resources.mjs blob 812143366aa3bdd495afcc33947d6f1d069fe3af; validation blob 198ab9b13935ac3350c3dc473b387265997725ad. These sources confirm the existing reader contracts; they are not evidence of a new production deployment.

## Native behavior

NativeContentReviewActivity uses NativePageShell and the parent's closed NativeNavigation. The current bottom catalogue is todo / notes / review / ai-reports / ai-diagnosis. The gear opens the parent's settings route. The header is 内容复盘; no obsolete top tabs are added.

The current DOM order is preserved: 本周 / 上周 and explicit refresh, six actual review metric cards, a default-collapsed article list, then 对标账号 / 规则. The list supports local range and verdict filters, persistent metric columns, a horizontal native wide list when multiple metrics are selected, collapse and fullscreen. A virtualized Android ListView avoids creating one widget per dataset row. Back closes the detail sheet before leaving fullscreen; filters, columns and selected article recover from local data across recreation.

All calculations reuse the existing ReviewMetrics port. It preserves the 12–72 hour sample selection, 24-hour nearest sample, recorded zero versus missing, long-tail list-only fallback, Shanghai week boundaries and recorded rule references. The visible current time control has 本周 / 上周 only. No synthetic AI judgement, model generation, paid action or server mutation is introduced.

The detail sheet reads exclusively from the full loaded device dataset: original title/time, an explicitly tapped safe original link, latest actually recorded traffic (not an invented daily increment or the 24h median), and the imitation/reference source. The reference returns to its native benchmark entry. Unknown metrics remain —. Rules show the actual active book, full rule text, first-sentence evidence and source grouping.

## Device independence and optional remote read

Startup and resume use ModuleRuntime.loadLocal and ContentReviewLocalStore. They do not open the online identity factory, consult cookies, call an HTTP service, select a previous remote identity, or require the website/computer to run. With no valid local dataset, the page states that statistics are unknown and offers a local import. It does not fabricate zero.

Manual refresh is optional. It uses the unmodified ReviewReader GET-only protocol over all eight collections, 100-row pagination and a single safe read_revision. Existing ModuleRuntime / ModuleCache identity checks, cancellation and explicit offline fallback remain in force. A fresh complete scopedLoaded callback supplies the verified source scope for an explicitly saved local dataset. Partial, cached or unknown-scope callbacks cannot manufacture that scope. The saved source scope is provenance, not a login credential and not a startup gate.

ContentReviewLocalStore validates all eight complete arrays, the chosen account, UUIDs, opaque service hashes, snapshot/article and benchmark parent references, deletion state, safe revision, complete Unicode and bounded JSON depth. It preserves all raw fields and keeps metric enrichment out of storage. Limits are 12 MiB JSON, 20,000 records and a 96 MiB device directory. AtomicFile and checksum verification protect existing complete data; invalid imports do not replace it. No automatic destructive eviction occurs. Account datasets remain separate.

## Local files

The page's ⋯ menu provides local import/export, account selection and optional website read. Import accepts one explicitly requested SAF content URI, with no persistent permission grant, no URL fetch and no upload. Cancelled, unsolicited, stale, multiple or non-content results are rejected. The imported envelope is:

    {"format":"haoduoyu-native-review-v1","account":"chosen account","data":{...complete ReviewReader payload...}}

data contains account, read_revision, and articles / snapshots / reports / playbooks / benchmarkAccounts / benchmarkArticles / notes / accountHealth. This is a native exchange format, not a generic arbitrary JSON importer. Export freezes validated data in a private checksum-protected copy before asking for a user-selected destination. The saved bundle contains only the token, not article text. Cancellation cleans up, rotation retains the frozen copy, and a duplicate result cannot replay a file write. A failed target write reports uncertain/incomplete output and is not retried automatically. The shared frozen-export helper currently has an 8 MiB export limit; larger complete datasets remain safely stored, but export preparation fails rather than truncating them.

## Verification and limits

The first current 360x800 and 320x800 native renders were inspected before the interaction suite. They use Android View.draw / Skia, Robolectric GraphicsMode.NATIVE, API 35, NoActionBar applied before onCreate with manifest=--none and explicit zero system-bar / cutout / IME Insets. There is no cropping, browser rendering, WebView or physical-phone match claim. The current catalogue is visible and the article list starts collapsed. The synthetic source-handler dataset is loaded from the actual device store while the online identity factory is configured to fail if called.

Final receipts and screenshots are generated under ignored verification/results and validation/native-current-review. The current module suite covers native opening/empty state, week statistics, article filters, metric persistence, fullscreen/back, latest recorded detail, benchmark/rule navigation, recreation, real-zero/unknown separation, manual remote success/scope/failure/403/cancel, local file import/cancel/invalid data and exact frozen export across rotation.

No production business request, phone installation, signing, login, credential access, model call or website mutation was performed. Device acceptance, real fonts/scale/IME, large-screen layout and production service compatibility remain unverified. The parent must rerun the integrated app's required checks after merging its shared shell and route changes. Historical media remains a separate unregistered internal checkpoint and is not a dependency of the current module's implementation or tests.

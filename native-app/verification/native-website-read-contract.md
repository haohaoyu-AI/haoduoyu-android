# Native explicit website read contract

Preview 13 adds a separate, user-requested **从网页版读取数据** action. It imports actual records at phone runtime from the existing `https://haoduoyu.xyz` website. No production record, account secret, downloaded JSON, or audit response is packaged as an APK asset, fixture or screenshot.

## Read-only boundary

- `ReadOnlyWebsiteImport` issues only bodyless GETs to `/api/v1/auth/me`, the snapshot index, and dated snapshot partitions. It never calls `SyncEngine.run`, label-write paths, operation receipts, paid diagnosis, upload consent or remote mutations.
- It requires the explicit existing public-business identity. That identity is **not** proof of private-account login. HTTP 401/403, unsupported identity and scope changes fail closed. HTTP success must be exactly 200.
- First connection is a deliberate tap. Opening Settings, starting the app, rotating, reconnecting, a stale job and saving local content do not start a first import.
- An already configured workspace keeps its exact consent and original queues. A previously unbound installation receives `read_only_import: true` on the successful atomic commit; it does not start ordinary background sync. Explicit later upload consent remains separate.

## Verified completeness before visibility

The coordinator negotiates v2, falling back to v1 only for an explicit unsupported response. It verifies the existing native snapshot format, `projection=current`, `timezone=Asia/Shanghai`, boolean `complete=true`, sorted unique descriptors, stable scope, all row/content/date/global/index SHA-256 hashes, expected collections and entity coverage. Pagination markers with remaining pages/cursors are rejected rather than interpreted as an empty or complete dataset.

All date partitions and global records are staged privately. A complete stable final index and a second identity check are required before one atomic target-binding, row reconciliation and provenance commit. Bounded passes resume the verified stage after an interruption or process restart. A changed manifest never makes a partial download visible. No source date is invented or changed.

The existing per-entity preserving merge is reused. Offline entities, draft slots, pending payloads and frozen wire bytes survive. Remote changes create retained conflicts where needed. The read does not replace the database, reset local catalogs, discard old conflict copies, repurpose existing sync staging, or send locally stored text to the server. Unknown storage outcomes are checked against the exact candidate, with a fence against semantic replay until the durable state can be read.

## Observable result

The native read dialog shows the verified origin, exact source scope/manifest, read time, total/current-active counts, covered date count and the currently selected date's active count. Date, filter, composer and scroll position remain selected. Historical data is available through the existing native history/calendar rather than an automatic jump to another date.

`repository.websiteReadState()` owns the import status, optional private stage and retained `last_success` provenance. `hasVerifiedWebsiteRead()` checks current origin, public derived account and scope against the successful receipt. A failed refresh retains the prior verified records and receipt. Retry-After is honored. Repeated taps share one runtime owner; cancellation cannot cross the atomic commit's linearization point. Closing the dialog does not cancel the read; the explicit cancel control does.

## Known parity scope

This is the full existing core snapshot projection, not a claim of full website feature parity. Snapshot v2's `note_labels` and singular note `label` are legacy shadows, not full v3 `labels[]`. The v3 label sidecar, explicit pending selections and label drafts are preserved; unknown label sets are not treated as known-empty sets. Website preferences/templates are outside this snapshot and do not reset native catalogs. Memos remain hidden compatibility data, not a newly exposed module. Review, AI reports and diagnosis keep their separate explicit read paths.

## Verification

Synthetic contract tests cover successful/repeated/empty imports, process interruption and resume, cancellation, native recreation, identity/scope/consent changes, content corruption, partial HTTP/page markers, bounded continuation, queued/frozen conflicts, unchanged upload consent, v3 label/catalog preservation, Retry-After and uncertain commit outcomes. Native SQLite tests confirm durable read receipts and zero automatic sync jobs after a fresh read-only connection.

Run the pinned JVM build offline with a private copied Gradle cache. After `writeVerificationClasspath`, use `run-direct-junit.py --tier1` for the archived JDK, with the current compiled source hash receipt. Live read audit checks compatibility separately and is not a production-content test fixture. Actual device runtime HTTP, install/upgrade behavior and phone rendering still require device acceptance; no signing, phone installation or data clearing is performed by this work.

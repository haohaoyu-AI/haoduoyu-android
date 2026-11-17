# Phase16 selected-unit backup verification

Root format: haoduoyu-native-module-backup, version1. It is separate from Android native-backup v1 and website backup v9/v16.

Required fields: format, version, exported_at, coverage and module_copy. state and independent_modules are forbidden. coverage contains exactly kind=selected_unit, core=not_included, module, identity, other_units=not_included_not_checked and other_modules=not_included_not_checked. module_copy is present with exactly one complete entry matching the identity; an actually missing unit cannot become an empty export. Genuine empty business collections remain one present entry.

Supported units: review/account, ai_reports/ai_reports collection, reminders/ISO date, diagnosis/64-hex source. Diagnosis retains the real selected_scope and validates selected_scope_included against the exported identity. Current rows and all historical revisions must have valid hashes and references.

The existing private archive container and final40MiB raw-file limit remain. Strict JSON scanner handles both root families in arbitrary key order, detects duplicate keys, and preserves old native-v1 unknown-root compatibility. Statistics/confirmation/UI distinguish excluded core from zero core records. Catalog parses only selected coverage and module_copy subtrees, avoiding reinterpretation of huge unknown root numbers. Exact retained archive bytes remain re-exportable.

Selected capture must never call full aggregate capture then filter. Review/date file sources are frozen under existing per-store locks; diagnosis uses an existing-only database and a consistent SELECT transaction for one source. Other sources' histories are not materialized. Original source selection is not changed.

Synthetic evidence includes one source disappearing, absent versus valid empty, malformed/unfinished/symlink files, two accounts/dates/sources, unknown fields and exact text, exclusion of unrelated damaged modules, current/history integrity, true other selected source, and no new database/network identity. Capacity tests use >40MiB valid aggregate reminders, 29 revisions in one diagnosis source, and 7MiB of newline text whose serialized control escapes exceed40MiB. This is not arbitrary multipart backup support.

Activity/Actions tests exercise off-main freeze, explicit selection before SAF, immutable frozen bytes, exact destination writes, lifecycle/generation fencing, corruption before destination open, cancellation, stale/repeated callbacks, destination denial/null stream/partial write/close failure, process-loss receipts, no automatic retry, explicit cache-only acknowledgment, and an active SQLite sentinel. Native rendering includes narrow/enlarged/landscape viewports and synthetic unknown-result receipts. See final class receipts for exact executed counts.

## Final preserved run

2026-11-09 UTC: partition16-final-full completed 92 classes / 1260 tests / 0 failures with stable source inputs. partition16-final-build completed release/debug assembly, APK ZIP/zipalign and package-version checks, and lint with 0 errors / 132 warnings. Production-identity output remains unsigned; development-preview package retains its existing development certificate. Nine synthetic native render images and provenance receipts cover three screen states at three viewport/font configurations. No physical-device, real SAF-provider or production signing acceptance is claimed.

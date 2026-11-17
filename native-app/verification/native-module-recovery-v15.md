# Phase 15 verification scope

New module archive catalogue and native read-only Activity use only the retained archive store. Production source inputs, code, tests, checks and output hashes are frozen together for final verification. The test plan is explicitly enumerated in jvm-tests/build.gradle; historical tests excluded from that plan are not claimed to have run.

Synthetic catalogue coverage includes all module families, two review accounts and eight collections, diagnosis current/history linkage, empty and absent sections, strict version/timestamp/integer checks, unknown data retention, whitelisted display fields, immutable results, interruption, and corrupted archive handling. UI coverage includes explicit entry from retained selection, paging/copy, lifecycle, invalid references/failures and native rendering. Read the final per-class receipts for exact assertions and counts.

Retained-module viewing is intentionally different from restoring current stores. It invokes no store save/import method, transport, notification scheduler, account switch or queue executor. A failure does not cause fallback to a different archive, partial data display or any data deletion. The older core inspector and exact raw re-export remain available.

Only sanitized counts/hashes/methods from the fresh read-only website audit are committed. Real website records remain outside source, test fixtures, screenshots and deliverables. Live evidence pertains to source commit 30123d160164445edadb86b6de6d211ace293d2e; phase15 does not change the reader, data validators or website metric functions used in that audit.

Cloud native screenshots set Theme.Material.Light.NoActionBar before onCreate, use Android Views/Skia at recorded dimensions with synthetic fixtures, and explicitly zero system bar/cutout/IME insets. They do not show OPPO system chrome, real production records, a device install or physical-device acceptance.

## Final result

2026-11-09: all 87 classes in the preserved verification plan passed, 1,188 checks, zero failures, source input hashes unchanged throughout. The phase15 catalogue/UI/render classes account for 54 checks, plus one new integration-entry check. Release/debug assembly, APK ZIP integrity/alignment, package/version checks and retained development-certificate verification passed. Release remains unsigned. Lint: zero errors, 131 warnings; this is not a warning-free release.

Native screenshots: eight images, covering list/field at 360×800, 320×800, 320×800 with font scale 1.3, and 640×360 landscape with font scale 1.3. Body and scrolling viewport remain measurable and visible; paging/copy controls fit within the recorded window. This is cloud-render evidence, not hardware or OPPO acceptance.

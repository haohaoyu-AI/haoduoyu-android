# Native local-first synchronization default

Branch: `android/native-local-sync-default`, based on `450a54e`.

## Behavior

- An unconfigured database has no workspace metadata and no account/scope binding. Opening, resuming, saving local records or drafts, reconnecting, and receiving an old job callback cannot initiate identity discovery or schedule periodic/recovery synchronization jobs.
- Manual “立即同步”, “请求同步”, “联网核实” and pending-schedule verification use `requestSyncExplicit()`. This permits the existing public read/discovery protocol; it does not grant upload consent.
- Once the existing protocol has verified and persisted a target, normal periodic/reconnect/job behavior remains available. Read-only discovery preserves queued local edits. Upload still requires the unchanged explicit consent for that exact target.
- Existing workspace metadata or any existing account/scope pin counts as configured, including legacy data without a workspace object and account-only or scope-only bindings. The unchanged engine owns identity compatibility, read migration, public visibility consent, conflict handling and frozen request validation.
- A failed policy read fails closed. No identity, consent, local scope, queue or status is fabricated/reset. The job completion path also tolerates an unreadable policy without throwing on the main thread.
- No schema or sync wire protocol changed. No job is canceled, pending/frozen operation rewritten, recovery owner bypassed or retry deadline relaxed. A discovery attempt that fails before it has verified a target does not silently subscribe an unbound database to future automatic discovery.

## Verification

All checks use synthetic transport and isolated real SQLite. A proxy guard rejects any escaped real network request. No production API, user database, account credentials, signing, installation or phone interaction was used.

The pinned JDK 17.0.2 / Gradle 8.9 installation was used with a private copied cache and `--offline`. Robolectric checks use the existing direct JUnit runner with `--tier1`; no `JAVA_TOOL_OPTIONS` override or lock deletion was used.

Commands, from the worktree root:

```sh
python3 ../tools/run-gradle.py -g "$PWD/validation/gradle-cache" \
  -p native-app/verification/jvm-tests --offline writeVerificationClasspath
python3 native-app/verification/run-direct-junit.py \
  --java-home ../tools/jdk-17.0.2 --tier1 \
  --class-name xyz.haoduoyu.personal.offline.OfflineRuntimeLocalFirstTest \
  --class-name xyz.haoduoyu.personal.NativeWorkbenchActivityTest \
  --class-name xyz.haoduoyu.personal.offline.SyncEngineTest \
  --class-name xyz.haoduoyu.personal.offline.LocalRepositoryTest \
  --class-name xyz.haoduoyu.personal.offline.LegacyRecoveryOwnerTest \
  --class-name xyz.haoduoyu.personal.offline.SqliteStateStoreTest \
  --name local-sync-default-final
```

New coverage: 15 runtime/native-widget tests, including zero-request/zero-job startup and local save across resume/restart, stale jobs, connectivity callbacks, explicit discovery, consent-controlled uploads, paused sync, all legacy binding forms, retained frozen requests, retry/owner gates, and transient/unreadable policy reads.

The first unchanged 87-test workbench run exposed an existing asynchronous test race: its completion assertion waited for the durable repository write and pending guard, but not the rendered revert button. Its wait now also checks that button. The production completion method was not changed.

Final check: **193 tests passed, 0 failures** (15 new runtime/native-widget, 87 workbench, 31 engine, 40 repository, 5 legacy-owner, 15 SQLite). Sources remained unchanged during the run.

Final result and source-hash receipts are retained under `verification/results/local-sync-default-final/`; parent integration owns Android packaging/lint and aggregate verification after merging parallel work.

# SDK-free JVM verification

This independent Gradle Java project compiles the current production Java sources
and selected existing tests. It does not apply the Android Gradle plugin, install
or use Google's Android SDK, accept an SDK license, package an APK, or validate
device behavior.

Dependencies are pinned in `build.gradle` and fetched only from official Maven
Central and Google Maven. Google Maven is restricted to AndroidX groups.
Robolectric's Maven-hosted AOSP `android-all` is used for Java compilation. API 28
preinstrumented AOSP runtime and API 35 compile-resource framework artifacts are
obtained once by `../fetch-robolectric-frameworks.py` from official Maven Central,
checked against its published SHA256/SHA512, and saved in `../robolectric-deps`.
Existing matching artifacts are reused. An interrupted download is retained and
never automatically retried. `prepareRobolectricRuntime` verifies local bytes and
SHA256 against the receipt, with no dependency download. Robolectric's offline
resolver points directly to that directory; test JVMs do not fetch dependencies.
Keeping the two versions as verified files also avoids Gradle module conflict
resolution evicting the API 28 runtime in favor of API 35.

AndroidX AARs are transformed by extracting their actual `classes.jar`. Their
resources are not fabricated or compiled. The manifest-free SQLite tests retain
their existing `SQLiteMode.NATIVE` annotations.

`BuildConfig` is generated only under this project's `build` directory from the
current `android/app/build.gradle` release metadata. No production source is
modified. `LegacyEntryCompatibilityTest`, its UI fixture, and the old UI tests are
not compiled here because real compiled XML resources require a separate
validation path. The new programmatic `NativeWorkbenchActivityTest` has its own
task and is not included in the default non-UI `test` task.

Tasks:

- `prepareVerificationDependencies`: resolves dependencies without compiling app code or running tests.
- `domainTest`: LocalRepositoryTest, SyncEngineTest, NativeCoreRepositoryTest, UrlPolicyTest.
- `domainRegressionTest`: the core tests plus non-UI archive/migration/policy tests.
- `sqliteTest`: SqliteStateStoreTest and LegacyMigrationSqliteTest using Robolectric.
- `nativeEnvironmentCheck`: separate synthetic native SQLite path diagnostic; not an application regression.
- `legacyOwnerTest`: only LegacyRecoveryOwnerTest (single writer, no hidden sync).
- `nativeUiTest`: only the new NativeWorkbenchActivityTest, after storage validation.
- `nativeRegression`: SQLite, owner, then native UI in one Gradle invocation with separate reports.
- `test`: selected domain, archive/policy, SQLite, and owner tests; excludes UI.

First run `../fetch-robolectric-frameworks.py` with Python 3 to prepare the two
verified runtime JARs. Then run `run-verification.ps1` with `-Task domainTest`,
`domainRegressionTest`, `sqliteTest`, or `nativeRegression`. Once the pinned
classpath dependencies have been prepared, pass `-Offline` for the test run.
For a single Test task, `-TestFilter 'package.Class.method'` restricts execution
to that exact regression method without changing its assertion or test body.
The script uses workspace-local Java/Gradle, caches, and home. Native test JVMs
use a short directory under the Windows temporary directory. Its name includes
a hash of the checkout path, and an owner marker identifies the checkout.
Robolectric appends the real
class/method names to this root; using the deeper workspace path produced a
282-character database path that Java could write but Windows native SQLite
could not open. The original test names and `SQLiteMode.NATIVE` are retained.
Gradle daemon temporary files remain under the workspace, and no system settings
are changed. The script sets environment variables only for its process.
Test reports are written under `build/reports/tests/<task>` and XML results under
`build/test-results/<task>`.

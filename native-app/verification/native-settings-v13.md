# Native settings, preview13 candidate

The preview12 gear exposed a standard Android PopupMenu: 16 rows on the todo page and 19 on notes. The cloud reproduction at both 320 and 360 app-content widths gives a 196px-wide native popup, with most of the phone height consumed by a narrow scrolling list. This matches the reported long-strip problem.

The replacement is a native, full-width settings panel with a fixed title, Close, and nested Back. Only its content scrolls. The home has one explicit website-read entry and four groups: data/sync, backup, recovery, and workbench tools. The existing warm WorkbenchTheme background and glass cards are reused. The approved main pages, current centralized five-module navigation, and hidden memo data are unchanged.

All prior functional callbacks and their existing confirmations remain. Opening settings or a group does not read online data, grant upload consent, or mutate records. The new website-read entry uses action 100 and the real showWebsiteRead() review/start path from the separate GET-only import implementation. It does not reuse upload approval. Security, API-key configuration, paid generation, and other unimplemented website settings are not presented as working native controls.

The settings panel has no input fields and does not detach or replace the underlying editors. Tests retain todo selection and both todo/note draft text across Close, Back, and Activity recreation. Saved settings navigation restores the group and scroll without replaying any action. The Android dialog and the native Activity both handle Back. No new exported route was added.

Cloud renders are real Android View.draw/Skia, with synthetic fixtures, Theme.Material.Light.NoActionBar and explicit zero app-content system/cutout/IME insets. The old-menu reproduction is the native popup decor at its measured width, bounded to the available phone height. New panel captures include 360x800 and 320x740; tools also include 320x540 and 740x320 at 150% font scale. Images are not cropped or HTML mockups. They are not OPPO or physical-device acceptance.

The full previous PopupMenu-based regression interactions now click the actual settings groups and rows. Consent, backup export, no-network, recovery and hidden-memo safety assertions remain. The async AlertDialog discovery test now drains the main-thread click handler before waiting on network completion, rather than depending on handler scheduling luck.

Tooling: offline private Gradle cache, archived JDK 17 with direct JUnit C1 tier-1 mode; no JAVA_TOOL_OPTIONS banner. No phone installation, signing key, production write, paid request, or website deployment is part of this work.

## Final focused verification

- Offline compile + frozen direct JUnit run `native-settings-v13-final`: 127 tests passed, zero failures: 103 Main Activity regressions, 9 settings tests, 15 SQLite/local-first/consent tests. Receipts report stable source inputs, synthetic data only and no device installation.
- Android `lintRelease`, frozen run `native-settings-v13-final-lint`: passed with stable source inputs. This also compiles the production release source. No APK assembly, signing or installation was performed by this focused settings task.
- Final tested source includes the separate read-only core increments corresponding to 372bb84 and 702836a. The settings change is a focused subsequent commit; do not cherry-pick those local duplicate core commits when they are already integrated by the parent.
- Twelve PNG cloud renders and per-image JSON receipts are under the separately packaged validation directory `validation/native-settings-v13/`.

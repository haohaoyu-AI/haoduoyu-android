# 好多鱼 Android 云端交接

当前正式版为 **5.2.3**（versionCode **50204**）。从 [v5.2.3 Release](https://github.com/haohaoyu-AI/haoduoyu-android/releases/tag/v5.2.3) 下载固定签名的 `haoduoyu-android-5.2.3.apk`，可直接覆盖安装 5.2.2-preview 和 5.2.3-preview，保留本机草稿。

## 发版

每次发版，在同一 PR 更新 `native-app/android/app/build.gradle` 的版本名和编号、两份 README、CLOUD_HANDOFF.md、CLOUD_CHECKPOINT.json、DEVICE_ACCEPTANCE_PLAN.md 和 CHANGELOG.md。versionCode 只增不减，下一版必须大于 50204。PR 检查通过并经主人批准后，打对应的 v 标签，由 Android Release 流水线签名并发布 APK。

## 历史记录 · 2026-11-08 原始移交

以下为当时的工程、签名和验证记录。

Original source: C:\Users\Thinkpad\Documents\Codex\2026-11-04\task-2\native-app.
The workspace, native-app, and android directories are NOT Git repositories. There is no APP remote, branch or last commit, and no Git clean/dirty claim can be made. All app work exists as unversioned local files. SOURCE_MANIFEST.json is the content identity of this transfer. Website commit e01b58c90a90dc025a7d9d72a496a2b21127c79c is only a historical backend contract reference, NOT the APP revision.

App at the time of transfer: xyz.haoduoyu.personal, 4.0.0-native-preview.3, versionCode 9. Default launcher is NativeWorkbenchActivity. The legacy explicit web/recovery entry is retained for compatibility; do not replace the native app with a web wrapper.

## What is implemented
Native todos, notes and memos with SQLite/outbox/conflict/draft protection; undated future items and atomic date transitions; v3 multi-label selection, registry and safe unknown-result handling; reusable todo templates and completed-item display preferences; unified notes and cross-category month history; native reminders, review and AI-report reading.
Admin password/credential management, audit, CSV and permanent trash clearing remain incomplete. AI reports/review match the existing website's reading workflows, not paid generation or dispatch.

## Resume state and validation
The previous Windows release build was interrupted, did not produce a success receipt, and was never signed as preview3. Do not infer a usable preview3 APK from partial build outputs. Prior preview2/code8 was signed locally and remains outside this package.
209 unit/UI/SQLite checks and 8 isolated Worker/D1 HTTP cases passed on 2026-11-04. These are HISTORICAL observations only, not fresh cloud acceptance. HISTORICAL_STATUS.json summarizes them without raw logs or user databases. It also compares the current main sources with the last successful historical home-UI source map.

## Cloud first steps
1. Verify the archive SHA256 supplied with this handoff and all entries in SOURCE_MANIFEST.json after extraction. Keep all imported files and pending behaviors; do not reconstruct from preview1/preview2.
2. Use an independent cloud worktree/repository and record the imported source manifest as its base. Review the inherited scripts before adapting paths; they contain Windows .exe/.bat and local directories. No Gradle wrapper is included.
3. Required pinned toolchain: JDK17, Gradle8.9, Android Gradle Plugin8.7.3, SDK platform35/build-tools35.0.0; minSdk26 and targetSdk35. Standard app entry: native-app/android, :app:assembleRelease. Resolve normal public Maven dependencies under the cloud environment's network policy. Do not run anything on the Windows computer as part of cloud continuation.
4. Adapt and run appropriate tests afresh on Linux/cloud. The jvm-tests build, resources and NativeEnvironmentCheck are included. Pure domain tests have synthetic fixtures in app/src/test/resources and verification. Local tools-portable/JDK/SDK/cache/binaries are intentionally omitted.
5. Real Worker HTTP tests and fixture rebuild scripts additionally need the separately available reviewed backend source, its dist Worker, migration contract, Node24 and Miniflare. The website/backend source is NOT in this APP package. Do not contact production or claim those integrations ran merely because historical fixture JSON is present.

## Signing and data boundaries
Release builds deliberately remain UNSIGNED. No private key, password, credential store, signing helper, APK, user database, backup, raw log or build cache is included. Never create a replacement production identity or upload a private key to the cloud.
Preserve package/version upgrade compatibility. Existing release certificate SHA256: f65c547294ac358bc9c3e3ab8edb3a29d0483182fe01ab74c1fe4e30cbbe0ac5. An eventual cloud unsigned candidate must be returned for the separately authorized existing local signing process. Debug uses .debug and is not a production upgrade.
Do not install/uninstall a phone, clear data, alter security settings, write production records, modify the website or desktop code. Real OPPO A6G 5G OS/version, upgrade persistence, HTTPS sessions, notifications/background behavior and performance still require user-participating device acceptance.
Historical local RESUME/README instructions are isolated in native-app/historical. This cloud handoff supersedes their local 'run signer next' instructions.

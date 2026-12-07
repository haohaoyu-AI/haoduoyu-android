# 给接手好多鱼 Android 的开发者和 AI

这是 haoduoyu.xyz 工作台的原生 Android 客户端。用户在手机上记待办和碎碎念、整理想法、查看日报与内容复盘。日常记录先存本机，再按授权和网站同步。交接用中文，先写主人可以怎么用，再写验证结果和待核事项。

本文件是仓库协作规矩的唯一维护入口。CLAUDE.md 和 GEMINI.md 指向这里。Antigravity 和 Cursor 都识别根目录 AGENTS.md。[Antigravity 官方规则说明](https://antigravity.google/docs/rules/) · [Cursor 官方规则说明](https://cursor.com/docs/rules)

## 开工前

- 用 Orca 分配的 Git worktree。先看 `git status -sb`、远端工作分支和当前 PR，确认同一页面有没有其他人正在改。
- 用 rclone 读 Drive 的 `gdrive:Obsidian知识库/AI共享记忆/00-总入口.md`。写代码时，除总入口外只读 `软件开发/` 和 `AI入口与规则/共享规则/`，从 `软件开发/好多鱼/` 找项目状态，跳过 `个人/`。
- 涉及字段、写入版本或日期时，在只读参照库 `/var/lib/orca-mobile/projects/haoduoyu-web` 对 main 执行 `git pull --ff-only`，对照实际的 `/api/v1` 路由。业务日期按北京时间。数据边界、平台交互与已知差距见[架构总纲](docs/design-principles.md)和[模块对照表](docs/parity-gap-20261201.md)。

## 从哪里读代码

| 位置 | 内容 |
| --- | --- |
| `native-app/android/` | Gradle 根工程。JDK 17、Gradle 8.9、Android SDK 35。应用支持 Android 8.0（API 26）及以上。 |
| `native-app/android/app/build.gradle` | 应用 ID、各构建类型、依赖及版本。所有构建类型共用 `defaultConfig` 的版本名和编号。 |
| `native-app/android/app/src/main/java/xyz/haoduoyu/personal/` | 原生 Java、Android Views、Material 3 和 RecyclerView。今日待办从 NativeWorkbenchActivity 进入，日报与复盘在 `modules/`，SQLite、副本和同步队列在 `offline/`。 |
| `native-app/android/app/src/main/res/` | 深浅色、尺寸、图标、小部件布局；桌面入口在同级的 AndroidManifest.xml 注册。 |
| `native-app/android/app/src/test/`、`native-app/verification/` | JUnit、Robolectric 原生视图回归与截图，以及合成契约样例、历史验证记录。 |
| `.github/workflows/`、`.github/screenshots/` | CI、标签发布和历次深浅色截图基线。版本变化和手机安装分别见[更新记录](CHANGELOG.md)和[安装指南](docs/install-preview.md)。 |

## 构建和验证

- **只在 GitHub Actions 构建和运行测试。** 本机可读改源码、检查差异、提交、推分支、用 `gh` 看日志或下载成品。本机不装 JDK、Android SDK，不运行 Gradle、模拟器、单测或截图测试。
- **Android CI**（`.github/workflows/android-ci.yml`）随 PR 运行。在 `native-app/android/` 执行 `gradle :app:assembleCloudPreview` 和 `gradle :app:testCloudPreviewUnitTest`，校验 APK 的包名、版本与固定签名，生成合成截图。用 `gh pr checks` 看检查项，失败时用 `gh run view <run-id> --log-failed` 查原因。APK 在 `cloud-preview`，新截图在 `android-visual-after`。
- **冷启动实测**（同一工作流的 `cold-start` 作业）在 Android 14 模拟器上，实测 PR base 和本分支。每个包依次全新安装，断网、联网各冷启动一次；再经快记写入三条合成待办，断网、联网各冷启动一次；同包名时用同一调试签名验证原地升级；轻量版与旧包并存时，使用不同签名，并验证安装新包后仍可从旧图标找回两类待办草稿。产物 `android-cold-start` 含首帧和稳定后的截图、界面树、TotalTime 与 Fully drawn 耗时、应用套接字数和 WebView 映射数。轻量版脚本在 `.github/scripts/pwa_cold_start.py`，写入仅走隔离测试网站。
- **Android Release**（`.github/workflows/release.yml`）处理 `v*` 标签。先在 CHANGELOG 写好与 APK 实际版本一致的条目，等 PR 全绿。经主人批准才推相应标签，也可以在 Actions 里手动运行 Android Release 并填版本标签（如 `v5.2.4`），标签不存在时会在 main 最新提交上自动创建（AI 会话推不了标签时用这个）；含 `-preview` 的标签创建预发布。Release 附件包含固定签名的体验 APK 和 SHA-256 文件。

## 分支、签名和数据

- 从最新工作分支拉 `codex/<主题>` 或 `claude/<主题>`。PR 的 base 填上一层工作分支；这次体验版是 `codex/app-v5-parity-ux` → `codex/native-web-parity-1130`。不直接推 main。合并、打发布标签及发布只由主人决定。
- 提交信息用 `类型: 简述`，类型从 `feat`、`fix`、`docs`、`ci`、`refactor`、`test`、`chore` 中选，例如 `ci: 校验体验 APK 的签名与版本`。PR 按仓库模板填写。
- 签名证书、keystore、口令、令牌一律不进 Git 或 Actions 日志。从 5.2.1-preview 起，体验包由 CI 在 Gradle 构建后单独签名，并核对固定证书指纹。后续体验包保持包名与签名，可原地升级。
- 客户端会连接正式网站。测试只用合成数据和模拟接口，禁止拿生产数据测试或向生产写入。保留本机草稿、待同步记录和冲突双方内容。未核准的写入契约先按只读处理。

## 每个阶段结束

在 `gdrive:Obsidian知识库/AI共享记忆/AI入口与规则/更新日志/` **新建** 阶段日志，保留已有日志。文件名沿用 `codex-阿雅派单-YYYYMMDD-主题.md`，其他执行者用自己的署名。普通阶段记录署名、日期、依据、改动、PR、CI 和待核事项。发布阶段的 Drive 日志只写版本号、Release 链接和 APK 的 SHA-256。安装包以 GitHub Release 附件为准，不向共享记忆上传 APK 或 MSI。

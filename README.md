# 好多鱼 Android APP

好多鱼工作台的原生 Android 客户端，可在手机上管理待办、记碎碎念、整理想法、查看日报和内容复盘。

当前正式版为 **5.2.3**（versionCode **50204**）。从 [v5.2.3 Release](https://github.com/haohaoyu-AI/haoduoyu-android/releases/tag/v5.2.3) 下载固定签名的 `haoduoyu-android-5.2.3.apk`，可直接覆盖安装 5.2.2-preview 和 5.2.3-preview，保留本机草稿。 [OPPO 安装说明](docs/install-preview.md)

开发者和 AI 从[仓库协作说明](AGENTS.md)开始。Android 工程在 `native-app/android/`。[架构与设计总纲](docs/design-principles.md) · [网页功能对照](docs/parity-gap-20261201.md)

## 发版

每次发版，在同一 PR 更新 `native-app/android/app/build.gradle` 的版本名和编号、两份 README、CLOUD_HANDOFF.md、CLOUD_CHECKPOINT.json、DEVICE_ACCEPTANCE_PLAN.md 和 CHANGELOG.md。versionCode 只增不减，下一版必须大于 50204。PR 检查通过并经主人批准后，打对应的 v 标签，由 Android Release 流水线签名并发布 APK。

## 源码来历

本仓库于 2026-11-17 从家庭电脑的开发工程建立源码快照，保留了当时未提交的改动，原工程没有改动。建库时的 r26 基线为 preview.17（code 24），226 个输入中 225 个哈希与当时 APK 构建记录一致，差异文件是 ReadOnlyWebsiteImportTest.java。早期检查点和验证范围可查阅[原始建库记录](https://github.com/haohaoyu-AI/haoduoyu-android/blob/b8af2fc3eb0c4b9fca1a31af2dcc8ccb452d38b7/README.md)。

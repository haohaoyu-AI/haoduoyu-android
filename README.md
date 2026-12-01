# 好多鱼 Android APP

好多鱼工作台的原生 Android 客户端，可在手机上管理待办、记碎碎念、整理想法、查看日报和内容复盘。

**[下载 5.0.0-preview 体验版](https://github.com/haohaoyu-AI/haoduoyu-android/releases/tag/v5.0.0-preview)**。在 Assets（附件）下点 APK，可与旧 3.0.2 同时安装。[OPPO 安装和回退说明](docs/install-preview.md) · [版本更新日志](CHANGELOG.md)

开发者和 AI 从[仓库协作说明](AGENTS.md)开始。Android 工程在 `native-app/android/`。[架构与设计总纲](docs/design-principles.md) · [网页功能对照](docs/parity-gap-20261201.md)

## 源码来历

本仓库于 2026-11-17 从家庭电脑的开发工程建立源码快照，保留了当时未提交的改动，原工程没有改动。建库时的 r26 基线为 preview.17（code 24），226 个输入中 225 个哈希与当时 APK 构建记录一致，差异文件是 ReadOnlyWebsiteImportTest.java。早期检查点和验证范围可查阅[原始建库记录](https://github.com/haohaoyu-AI/haoduoyu-android/blob/b8af2fc3eb0c4b9fca1a31af2dcc8ccb452d38b7/README.md)。

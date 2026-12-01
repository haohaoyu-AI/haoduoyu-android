# 好多鱼 Android APP

当前体验版为 **5.0.0-preview**。下载后直接点 APK 安装。[固定下载页](https://github.com/haohaoyu-AI/haoduoyu-android/releases/tag/v5.0.0-preview) · [OPPO 安装指南](docs/install-preview.md) · [更新日志](CHANGELOG.md) · [开发者与 AI 接手说明](AGENTS.md)

## 2026-11-17 源码快照记录

2026-11-17 从现有家庭电脑开发工程建立的源码快照，包含当时未提交的源代码改动；原工程未修改。

### 建库时的协作约定
- Claude、Codex、Gemini 各用独立分支，通过 Pull Request 汇合，不直接覆盖其他人的修改。
- 代码与技术说明放本仓库，进展与决定放 Google Drive「AI共享记忆/更新日志」，安装包另存 Drive。
- 各 AI 需由所有者分别授予本私有仓库访问权限。仓库创建本身不等于接入已验证。
- 本次仅上传源码，没有开启自动打包、部署或外部 AI 授权。

### 当时的验证范围
不含原 Git 历史、签名私钥/证书、登录凭据、设备数据库、APK/MSI、缓存和依赖目录。上传前进行了文件类型排除及常见密钥模式检查，不等同于完整安全审计。
本次未重新编译或执行完整测试；已有说明里的历史测试结果应按日期和范围理解。

### 当时的构建基线
`native-app/android` 是 Gradle 项目，快照版本为 preview.17 / versionCode 24（r26 开发基线）。需要 JDK 17、Gradle 8.9、Android SDK 35；具体依赖以 Gradle 文件为准。release 构建刻意不签名；正式升级仍需原签名密钥，不能提交到 Git。
与最新 r26-8fa6cc APK 构建记录核对：226 个输入中 225 个哈希一致，只有 ReadOnlyWebsiteImportTest.java 测试文件已发生变化；本次保留现有较新测试，不回退。应用正式源码输入一致，但不声称完整快照与 APK 构建时逐字相同。

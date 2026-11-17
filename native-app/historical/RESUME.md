HISTORICAL LOCAL REFERENCE ONLY. CLOUD_HANDOFF.md supersedes local resume/signing instructions.

# APP 安全停工节点

用户要求：停在当前安全节点，明天开机后继续。此节点之后不启动开发、测试、构建、签名或设备安装，也不设置自动任务。

记录时间：2026-11-05 00:50 北京时间（2026-11-04 UTC）。

## 已保存的代码

当前候选是 `4.0.0-native-preview.3` / `versionCode 9` / `xyz.haoduoyu.personal`。

已写入未来清单的离线新增、删除恢复、指定日期移动及今日完成，保留原请求与双实体冲突；完整 v3 多标签、标签管理及独立辅助队列；常用待办及显示偏好；统一碎碎念与跨类月历。管理员工具、审计、CSV 和永久清空回收站尚未原生接入。源码都是工作区的实际文件；本节点未新建 Git 提交，勿用 reset/clean 覆盖这些改动。

## 已保存的验证

- `verification/preview3-all-domains-final/`：152/152，源码前后稳定。
- `verification/results/preview3-native-final/`：首次 57 项中 36 项通过；仅首页 3 项测试准备失败，其余六个分组零失败、零跳过。
- `verification/results/preview3-home-ui-final/`：修正夹具后首页 21/21，业务源码未变。与上述 36 项合计本版 57 项 Android UI／SQLite／恢复检查通过。
- `verification/native-preview3-integration-results.json`：实际 Worker／隔离 D1 HTTP 6/6。
- `verification/native-preview3-builtin-integration-results.json`：内置标签补充 HTTP 1/1。
- `verification/native-preview3-todo-integration-results.json`：模板及偏好 HTTP 1/1。
- 共 209 项单元／界面／数据库检查及 8 个隔离 HTTP 案例；不能把历史重复轮次再相加。
- `verification/preview3-source-provenance.json`、`preview3-api-contracts.md`、`preview3-extra-contracts.md` 保存实际生产源码契约；未改生产记录。

## 构建、签名与进程

上次 `assembleRelease --offline` 于 2026-11-04 16:08 UTC 启动，断线后未得到最终回执。

本次停工只读核验：`android-build-result.json` 的 `finished_utc` 和 `exit_code` 仍为 null；日志末尾是 `optimizeReleaseResources`，没有 BUILD SUCCESSFUL。`android/app/build/outputs/apk/release/app-release-unsigned.apk` 不存在，`releases/4.0.0-native-preview.3` 不存在。第三版签名命令没有执行。

以可查看本机任务进程的权限核验，工作区 portable JDK／build-tools 下没有 Java、javaw 或 aapt2 在运行。没有待继续的 APP 构建写入。可安全关机；不需要卸载、清数据或处理手机。

preview1、preview2 的签名 APK、源码压缩包及收据仍保存在各自 `releases/` 目录，禁止覆盖。官方 SDK 和许可已安装／接受，见 `tools-portable/android-sdk-installation.json`（工作区根目录）；不要重复安装。

## 明天第一步

先只读检查文件、进程、构建日志与回执，再确认源码仍与已通过的回执指纹一致。不要恢复已经失效的旧会话，也不要假定上次构建成功。

确认没有在途进程及可复用有效 APK 后，才重新完成未完成的构建：`verification/run-android-build.py --offline`。成功且源码稳定后，使用已准备好的 `verification/sign_native_release.py --sign`（原签名身份，密码只经本机私有 stdin），再运行 `verification/finalize_preview3.py` 核对 209 项检查／8 个 HTTP 案例、版本及源指纹并冻结交付。它们只是明天的接续步骤，本次没有执行。

不擅自安装 OPPO A6G 5G；实际 Android／ColorOS、已装版本、保留数据升级、HTTPS 会话、后台通知和流畅度仍须用户参与验收。

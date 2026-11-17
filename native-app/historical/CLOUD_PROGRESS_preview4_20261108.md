# Android 原生第四版云端续开发记录

2026-11-08。应用仍为 `xyz.haoduoyu.personal`，原生工作台启动，当前候选 `4.0.0-native-preview.4` / code 10。接续第三版提交 `89d5946fe9d77133c20ae20b177ec01e9335708e`，未重建旧网页壳或改动桌面/网站。

## 本次新增

- 单份未提交本机草稿导出：正文、对应标题与标签保留为 JSON 或可读 TXT；由用户选择系统文件保存位置。冻结所选副本，不混入其他草稿、队列或授权。取消、旋转、部分写入失败和重启后的未知结果都不改变原稿，不自动重放保存。
- 原生只读待办月历：月份切换、逐日完成/总数、选日明细、完成状态筛选、原文查看/复制，并可跳回主待办该日。跳转先保留当前输入，只传日期，不传远端版本代替本机编辑依据。
- 月历明确显示工作台逐日读取副本，不含本机未同步变更，不是同一时刻的原子快照。任一天读取失败就不接受完整月，也不覆盖旧完整缓存。

详细功能边界：`verification/preview4-feature-contracts.md`。

## 新鲜验证

- 390 项 Java 检查全部通过，其中 389 项应用检查、1 项环境探针。
- 23 项 JS 检查全部通过。
- 9 项实际本地 Worker/D1 联调通过，包括第三版8项完整复跑及新增整月读取。全部使用合成数据，外部请求为0。
- Android 完整 lint 和 release assemble 都成功。具体警告分类、源码指纹和产物哈希见 `CLOUD_CHECKPOINT.json` 与 `verification/evidence/cloud-20261108-preview4/`。

后端是独立导出的旧源码快照 `7bdda95dea2393479f69298346ddea21849d8e78`，这不是对实时生产或未部署候选的验证。原有第三版验证保留在独立历史目录，没有把旧通过数与新全量重复相加。

## 仍未完成

- 本候选未签名，不能直接安装/覆盖升级；未连接用户手机，也未上传或新建生产签名密钥。后续须保留原证书 SHA256 `f65c547294ac358bc9c3e3ab8edb3a29d0483182fe01ab74c1fe4e30cbbe0ac5`。
- OPPO 真机升级数据保留、系统通知/后台、实际 HTTPS 会话及性能未验收。
- 管理员/凭证、审计/CSV、永久清空、完整备份回导仍属后续。当前新增导出只涵盖所选未提交草稿；冲突副本和旧恢复模块继续保留原有查看/复制与导出边界，不冒称统一完整备份。
- 开发继续进行。当前检查点只冻结本次已验证能力，不表示整个 App 已完成。

## 复跑

沿用 `verification/run-direct-junit.py` 前先运行 Gradle `writeVerificationClasspath`，源码有变化会拒绝旧编译结果。Node测试通过 `HAODUOYU_BACKEND_ROOT` 指向已审查的独立本地后端。3个 `native-preview3-*-integration.mjs` 和 `native-preview4-month-integration.mjs` 均要求明确本地后端目录、已批准的 `JAVA_HOME` 与 `HAODUOYU_ANDROID_TOOLS`。

`run-cloud-build.py --mode lint` 和 `--mode assemble` 须分别成功。工具不安装 SDK、不接受许可、不签名、不安装手机，也不部署网站。旧第三版的完整工具参数示例留在 `historical/CLOUD_PROGRESS_preview3_20261108.md`。

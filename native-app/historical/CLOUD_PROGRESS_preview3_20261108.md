# Android 原生第三版云端续开发记录

日期：2026-11-08。当前身份仍为 `xyz.haoduoyu.personal`，版本 `4.0.0-native-preview.3`、versionCode `9`。入口仍是原生工作台，不是网页套壳，也不是 Windows 客户端。

## 来源与隔离

本次从暂停时保留的第三版原始源码包接续，校验了 ZIP SHA256 与包内全部 140 个清单项。原始导入提交为 `d3bd78db4eaa863fa90922e0d81e723190f5dc94`。`SOURCE_MANIFEST.json` 只表示原始交接包，不表示这次修改后的内容。

代码位于独立云端 Git 分支 `android/native-preview3-cloud`。没有修改家中电脑代码、桌面客户端或网站源码，没有连接手机、清数据或访问生产记录。

## 本次修复

1. 复制已同步待办为新待办时，创建独立草稿槽，不再覆盖原先未完成的输入。旋转屏幕后仍恢复正确的副本草稿，保存副本后原记录和原草稿保留。
2. 常用待办页面在请求期间切换日期时，合并为最新日期的刷新。旧请求不再把新日期误标为已核实，不取消或重放正在提交的写入。401/403 后清除待刷新状态并隐藏不应展示的内容，不自动重试。
3. 修复复盘页字体样式的 Android lint 常量错误，保持原有加粗外观。
4. 将验证脚本适配 Linux/JDK17，保留 Windows 兼容。云端逐类运行 JUnit，避免构建守护进程与 Robolectric 同时驻留。编译时写入源码哈希，测试前拒绝使用已经过期的编译结果。
5. 旧网页兼容测试使用真实的移动菜单焦点函数，合成协议测试跟随已有 v3 多标签协议，并明确验证跨日新建限制。

## 验证范围

本次最终通过：339 项 Java 检查（338 项应用检查和 1 项环境探针）、23 项 JS 检查、8 项隔离 Worker/D1 场景。完整 lint 为 0 错误、47 条非阻断警告；release assemble 成功。未签名 APK 为 257,000 字节，SHA256 `5b5616df63cc6fe5f6986bc0931be6fe901d06e92332d4db85f27945078c4d9f`。

详细数字、构建与产物哈希以 `CLOUD_CHECKPOINT.json` 和 `verification/evidence/cloud-20261108/` 为准。测试只使用合成记录。

Worker/D1 联调从已知网站旧生产源码对应提交 `7bdda95dea2393479f69298346ddea21849d8e78` 单独导出并在本地构建，后端身份参考为 `86eb686e`。这不是对生产实时部署状态的验证，也不是尚未部署的网站修复候选。8 个隔离场景覆盖待办、笔记、备忘、保存应答丢失、未来事项移动应答丢失、标签应答丢失，以及模板和显示偏好；外部请求数为 0。

JVM 与 Worker 联调不能替代真机上的 Android HTTPS 传输、系统通知、升级数据保留和性能验收。没有把历史 209 项计数当成此次结果，单独领域测试也不与全量 JUnit 重复相加。

## 未完成与交付限制

- 云端只生成未签名候选。没有上传旧私钥、创建替代生产密钥或在手机上安装。未签名包不能直接覆盖升级现有安装。
- 后续签名须保留原发行证书 SHA256 `f65c547294ac358bc9c3e3ab8edb3a29d0483182fe01ab74c1fe4e30cbbe0ac5`，走已有本地签名流程，并另行核对授权。
- OPPO A6G 5G 的系统版本、升级后离线记录与草稿、网络会话、后台提醒、通知权限及长列表性能还未验收。
- 原生管理员登录/改密码/凭证管理、审计、发布记录 CSV、回收站永久清空、细粒度草稿导出和完整备份回导仍是后续范围，不能把旧网页入口或整体仓库 JSON 导出当成已完成。
- 本轮没有发布上架、部署网站或更改线上权限。

## 云端复跑

在此源码根目录，使用已经获准的工具目录；脚本本身不安装 SDK、接受许可、签名或安装设备。

```sh
JAVA_HOME=/path/to/jdk17 GRADLE_USER_HOME=/path/to/test-cache \
  bash /path/to/gradle-8.9/bin/gradle --no-daemon --offline --max-workers=1 \
  -p native-app/verification/jvm-tests writeVerificationClasspath
python3 native-app/verification/run-direct-junit.py --java-home /path/to/jdk17 \
  --group all --name fresh-junit
HAODUOYU_BACKEND_ROOT=/path/to/reviewed-backend \
  node --test native-app/android/tests/*.test.mjs
JAVA_HOME=/path/to/jdk17 HAODUOYU_ANDROID_TOOLS=/path/to/tools \
  node native-app/verification/native-preview3-integration.mjs /path/to/reviewed-backend
```

另外运行同目录的 `native-preview3-todo-integration.mjs` 与 `native-preview3-builtin-integration.mjs`，参数相同。后端构建产物、迁移合同及 Miniflare 依赖必须已核验，不能把远程 URL 作为目录传入。

```sh
python3 native-app/verification/run-cloud-build.py --java-home /path/to/jdk17 \
  --gradle-home /path/to/gradle-8.9 --sdk /path/to/android-sdk \
  --cache /path/to/build-cache --mode lint --name fresh-lint
python3 native-app/verification/run-cloud-build.py --java-home /path/to/jdk17 \
  --gradle-home /path/to/gradle-8.9 --sdk /path/to/android-sdk \
  --cache /path/to/build-cache --mode assemble --name fresh-assemble
```

两步都必须成功才可称为通过构建与静态检查。保留 lint 警告，不通过降低严重级别或建立基线掩盖错误。

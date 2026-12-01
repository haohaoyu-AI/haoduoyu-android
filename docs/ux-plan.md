# Android 第二阶段交互提案

目前在 NativeWorkbenchActivity 与 NativeNotesPanel 内，录入、日期、列表操作和同步说明占用同一块窄屏；想法转待办后，很难一眼知道另一台设备能否看到。WorkbenchTheme 把浅色和渐变直接画在 Canvas 上，按钮最低 44dp。复盘已有原生图表和长列表，日报已有本机缓存；改造从这些入口渐进迁移。以下为静态源码评估，OPPO 手感、耗时和对比度仍需实测。

## P0 · 第一批交付

| 页面、文件 | 实现和验收 | 风险及处理 |
|---|---|---|
| 全局外壳 NativePageShell、WorkbenchTheme、res/values | 将控件样式迁入 Material 3 DayNight 主题，处理状态栏、手势栏和键盘 WindowInsets；48dp 点击面、TalkBack 动作名称、字体放大 200% 后可换行。 | 旧页面手工留白可能重复；先迁待办和碎碎念，在 API 26/35、横屏及三键导航验证。 |
| 待办列表 NativeWorkbenchActivity | RecyclerView + ItemTouchHelper；右滑完成，左滑选择推迟或删除。Snackbar 可撤销；完成时短震动、勾选及删除线渐变。读屏菜单提供同样操作。 | 用稳定 UUID 和原版本发命令，过期或失败恢复行；先标本机待删除，撤销期满才入队，覆盖进程重启。 |
| 快记 NativeNotesPanel、NativeVoiceInput | 底部面板切换待办/碎碎念，保留日期、常用标签和选区；长按 FAB 开始语音，仍由用户确认发送，拒绝权限可继续打字。 | 复用原录音和草稿生命周期；后台、转屏及识别迟到不覆盖其他输入框。 |
| 同步与冲突 NativeWorkbenchActivity、offline/SyncEngine | 顶栏显示已同步、同步中、离线、冲突；点开比较本机与服务器，支持保留本机副本或采用网站版。冷启动先读本机，已有授权的来源后台刷新。 | 账号或范围改变时隔离副本，重新读 version 再写；离线、限流、并发修改分别以双端合成样例验收。 |

## P1 · 高频操作与内容阅读

| 页面、文件 | 实现和验收 | 风险及处理 |
|---|---|---|
| 待办、碎碎念列表 | 长按多选，按权限列出批量操作；拖动手柄排序、下拉刷新；DiffUtil 以 UUID 更新，测试千行滚动。 | 服务端无排序契约的列表只保留本机顺序并标明；逐项呈现部分失败，恢复滚动位置。 |
| 想法池 NativeIdeasPanel | 卡片保留“转成待办”主动作；同一面板显示关联、日期和保存位置，失败可继续关联已有待办。 | 建待办和链接是两次写；持久化 todo_id，进程重启后核对关联，避免再建一条。 |
| 日报与复盘 NativeAiDailyActivity、NativeContentReviewActivity | 顶部待拍板区，下设一页纸/日报/周报；指标按阅读任务分组，详情可展开来源和备注。为所有页面提供首载、空、旧缓存、失败重试四种状态。 | 跨天使用 Asia/Shanghai；样本不足与零值采用不同文案，副本刷新失败保留上次完整数据。 |

## P2 · 系统入口与动效

| 页面、文件 | 实现和验收 | 风险及处理 |
|---|---|---|
| AndroidManifest、res/xml、NativeWorkbenchActivity | 今日待办和一键碎碎念桌面小部件、长按图标快捷方式、快速设置磁贴统一跳至快记；切账号后重绑。 | 锁屏避免显示正文，过期 PendingIntent 验证账号；无磁贴支持时保留普通入口。 |
| modules/ReminderNotifications、ReminderReceiver | 提醒通知直接完成或稍后，复用同一业务命令；验证同一通知连点与离线重试。 | 通知权限拒绝仍可在 APP 内操作；核对记录版本并仅在本机写入成功后更新通知。 |
| NativePageShell、文章详情 | 列表增删和详情共享元素过渡约 180ms；禁用系统动画时直接切换并恢复读屏焦点。 | 长列表复用时检查稳定 ID；退出详情回到原列表项。 |

## 网站变量到原生资源

来源为网页 main 4484aa5 的 public/tokens.css；以下资源名是拟新增名称。视觉上在正文用纯色面板，在选中态和品牌入口保留网站暖色。

| 网页变量和值 | Android 资源 / 用途 |
|---|---|
| --color-primary #a44e38、--color-primary-muted #f7e2d7 | colorPrimary、colorPrimaryContainer；品牌按钮、选中标签 |
| --color-background #eee7e2、--color-surface #fffaf7 | colorSurfaceContainer、colorSurface；页面和底部面板 |
| --color-text #24323f、--color-text-secondary #62646b | colorOnSurface、colorOnSurfaceVariant；标题、来源、时间 |
| --color-success #366b59、--color-warning #80551e、--color-danger #a03638 | sync_success、sync_warning、colorError；图标与文字同时表达状态 |
| --font-size-14/16/22、--font-weight-medium 500、--font-weight-heading 650 | TextAppearance 标签 14sp、正文 16sp、标题 22sp；系统中文字体按字重回退 |
| --space-8/12/16/24、--radius-12/16/24 | dimens.xml 中同数值 dp；行距、卡片、底部面板分级 |
| --duration-180、--duration-0 | integers.xml 180ms；系统关闭动画时 0ms |
| WorkbenchTheme.icon 现有线性图标 | 迁为 24dp vector drawable，选中用色块和形状双重提示 |

深色使用 values-night 配置对应语义角色；Android 12+ 开启动态取色时只覆盖表面及辅助角色，品牌标识保留暖色。验收时分别测浅色、深色和动态色组合，正文对比度至少 4.5:1，大字和必要图形至少 3:1。

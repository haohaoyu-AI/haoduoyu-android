# 网页工作台与 Android 体验版对照 · 2026-12-01

阶段一基线为网页 main 的 4484aa5 与 Android PR #2 的 34abc0e。按网页 web/core/constants.mjs 的六个导航入口和 router.mjs 的实际跳转拆分。overview、dashboard 都进入内容复盘；驾驶舱已存在。表内“一致”指所列业务能力在源码中对应，不代表通过 OPPO 真机验收。接口均相对 /api/v1。小约 1–2 人日，中约 3–5 人日，大约一周以上，包含合成数据回归。

| 页面或操作（网页源码） | 状态 | Android 证据、差距和需要核对的契约 | 量 |
|---|---|---|---|
| 每日待办、翻日、备注（todos、todo-note-field） | 已有且一致 | NativeWorkbenchActivity、NativeTodoRemarkEditor 对应 /todos 的日期、正文、完成和备注；跨日保留独立草稿。 | 小 |
| 未来待办（unscheduled-todos） | 已有且一致 | 第二阶段已对齐截止日设置、显式清除、按北京时间分为本周／下周／本月／下个月／不定五组，今日页展示三天内到期及已逾期事项。PATCH /unscheduled-todos/{id}/period 保留周期规则，按版本写入。 | 中 |
| 周期计次（shared/todo-times） | 已有且一致 | FutureTodoTimes 按独立副本 UUID 合组，周/月和 1–7 次；验收覆盖北京时间跨年周、额外完成及离线重试。 | 小 |
| 待办月历、常用和偏好（todo-month、todo-templates、todo-preferences） | 已有但落后 | TodoMonthActivity、TodoFeaturesActivity 区分本机与网站目录；同一模板的日期关联要先选择来源再刷新，网页直接从当前账号操作。 | 中 |
| 待办智能解析与指令（todo-smart、todo-command） | 缺失 | 现有本机周期词解析只覆盖部分句式，未接 /todo-parse 与 /todo-command 的候选、确认和执行流程。 | 中 |
| 录音转文字（core/voice-input） | 已有且一致 | NativeVoiceInput 对待办和碎碎念复用识别服务，手动发送、55 秒截止、原稿和选区保护；需真机检验权限被拒、切后台。 | 小 |
| 碎碎念、标签与历史（daily-notes、notes-month-controller） | 已有但落后 | NativeNotesPanel、NativeNotesHistoryPanel 有生活/工作、历史与标签；本机目录和网站目录分开，完整标签未知时需再读取，避免空集合误覆盖。 | 中 |
| 建议和历史补标签（note-suggest、label-backfill） | 缺失 | 未见 /note-suggest、/note-entries/label-backfill 的建议预览、选择和批量应用。 | 中 |
| 身体周小结（body-summary-controller） | 缺失 | 标签“大小便记录”下缺 /body-summary 的本周/上周统计、背景说明、生成及重做入口。 | 中 |
| 日记小标题（diary-title-controller） | 已有且一致 | NativeDiaryTitleActivity 读取所选日的小标题、版本和身份再提交；保留空标题、拒绝非法字符、冲突保留本机输入。 | 小 |
| 想法池（ideas） | 已有但落后 | 第二阶段已打通新转换的待办关联。先保存待办和稳定的 UUID，写入授权生效、网站确认待办后，POST /ideas/{id}/todos；丢失回执时重放同一关联。旧版仅本机的历史关联维持原授权边界。网页另有 /ideas/todo-text；公开想法目录展示仍有差距。 | 大 |
| AI 日报与一页纸（ai-reports） | 已有但落后 | NativeAiDailyActivity 可从完整本机汇报取最新一页纸、按北京时间的次日显示日报；网页按需读取汇报和实验区，APP 需显式刷新副本。 | 中 |
| 待拍板、近七日历史和周报（ai-decisions、review-weekly） | 缺失 | 每日提醒已有；网页合并按日 work-reminders 形成待拍板区，另有 weekly 页签，原生日报尚无对应组合视图。 | 大 |
| 驾驶舱（content-review、review-trends） | 已有但落后 | NativeContentReviewActivity 已有本周/上周/近30天、七日走势、散点和排行；网页直接载入账号数据，APP 依赖完整本机副本或手动读取，需补后台刷新与前期对比验收。 | 中 |
| 文章指标与详情（review-article-list、review-traffic-card、review-remarks） | 已有但落后 | 已有阅读/展现、点击率、套路、原文与参考文章。网页详情还组合流量来源、读完曲线和关联备注；原生主详情未呈现完整组合。应区分无数据和真实零。 | 大 |
| 对标账号与爆文库（content-review、review-benchmark-library） | 已有且一致 | NativeReviewParity 对应 benchmarkAccounts、benchmarkArticles；主页面有特征、分页和仿写引用。 | 小 |
| 规则与提示词（content-review、review-prompt-page） | 已有且一致 | NativeReviewParity、NativeContentReviewActivity 按账号显示手册和提示词，分页检查 read_revision，支持复制全文。 | 小 |
| AI 与授权、安全管理（settings、ai-settings-controller） | 有意只放网页端 | 原生设置已有本机恢复和诊断；缺网页的账号范围凭证创建/撤销、安全设置及 AI 配置入口。此项属于网站管理端，APP 不安排实现。 | — |
| 操作日志（settings） | 已有但落后 | AuditActivity/AuditReader 有 /audit 的读取页；入口在设置→工作台工具，比网页日志页多一层；按架构审查意见保持只读。 | 小 |

共 19 项：阶段一基线一致 6，落后 8，缺失 4，有意只放网页端 1。建议先处理想法转待办跨端关联、未来待办截止日、待拍板与周报、文章详情指标、待办智能指令。前两项影响跨端数据完整和到期提醒；后三项影响每日决策、阅读判断和高频录入。验证使用模拟身份、两个设备版本、跨北京时间零点样例；写入先读并携带 version，遇到冲突让用户选择，接口允许时复用原请求标识。状态来自源码，本轮未操作生产数据。

第二阶段复核后，一致 7 项、落后 7 项、缺失 4 项、仅网页管理 1 项。想法池的关联写入已交付，整页仍计入落后。

## 第四阶段复核（2026-12-01）

| 模块 | APP 当前行为 | 核对依据 |
|---|---|---|
| 待办、碎碎念 | 每日待办可多选完成、推迟或删除。碎碎念可多选复制、移至回收站。两页支持拖动调整本机顺序和下拉读取；日期、工作台分开保存顺序。 | 原生仓库事务及本机 UI 状态。没有向网站写排序字段。 |
| 想法池 | 卡片显示日期、保存位置和关联状态。两端实体核实后提交已保存的 `todo_id`。401 会暂停这条关联，重新登录后可手动重试。 | 网站 `src/idea-pool.mjs`、`src/public-business.mjs` 和 APP 的 `AndroidApiTransport`。APP 携带网站 Cookie，但核心同步按公开工作台核验；关联 POST 不在公开写入清单。依据源码和模拟 401 核对。 |
| 日报和内容复盘 | 顶部列出未拍板事项；一页纸、日报、账号周报可分别查看。文章可展开流量来源、带百分比坐标数据的读完曲线与关联备注。 | `work-reminders`、`ai-reports`、`review/reports`、`review/snapshots`、`review/notes`。 |
| 智能待办和碎碎念 | 在快记中主动分析。展示候选、目标日期或周期，再确认执行。已保存的碎碎念可取建议，历史页可选择标签并勾选需要补标的条目。 | `todo-command`、`todo-parse`、`note-suggest`、`note-entries/label-backfill`；补标保留原标签、验证版本并使用标签 v3 协议。 |
| 身体周小结 | 在历史标签「大小便记录」下查看本周与上周摘要、统计、背景。生成、重做、保存背景由用户主动触发。 | `GET/POST /body-summary` 和 `PUT /body-summary/context`。 |
| 每日指标、管理和审计 | 内容复盘右上角菜单支持按日期只读查看每日指标。管理入口保留在网站；操作日志保持只读。 | 每日指标只调用 `GET /daily-metrics?from=…&to=…`。 |

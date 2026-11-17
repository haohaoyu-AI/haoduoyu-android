# Preview 3：常用待办、完成显示偏好、统一碎碎念历史

只读核对 `safe-notes-release` 当前源码，范围以 `preview3-feature-parity.md` 已核可达 UI 为准。源码 HEAD `e01b58c90a90dc025a7d9d72a496a2b21127c79c`，54 输入 write:false 重建与已知发布产物一致（`preview3-source-provenance.json`）；本轮不访问生产业务记录、不改后端或 APP。下述路径统一加 `https://haoduoyu.xyz/api/v1`，成功外层 `{data:...}`。

## 常用待办模板

实际 UI：每日待办“常用待办”可新建、改名、删除、点单项加入当前选定日期；普通待办菜单可“添加为常用待办／取消常用待办”。不是批量“全部添加”功能。`web/pages/todo-templates.mjs:14-70,130-265`、`web/pages/todos.mjs:445-454`、`web/pages/todo-actions.mjs:22-33`。

来源 `src/todo-templates.mjs:6-101`：

| 请求 | 严格参数／data |
| --- | --- |
| GET `/todo-templates` | 无 query、无分页；`{today,window_start,items:[{id,text,version,created_at,updated_at,completed_days,habit_status}]}`；仅 active，按 created_at,rowid |
| POST `/todo-templates` | `{id,text}`；首次201；响应单个完整模板项 |
| PATCH `/todo-templates/{uuid}` | `{text,version}`，返回单项，version+1 |
| DELETE `/todo-templates/{uuid}` | `{version}`，软删 version+1；响应 `{id,deleted:true}` |

没有单项 GET、分页、save_id、receipt GET、普通 restore 或重排接口。text 使用 JS trim，原始 UTF16 length≤500、trim 非空、不含 NUL；UUID 版本1–8/RFC variant，lowercase；PATCH/DELETE version 为1..MAX_SAFE_INTEGER-1。未知字段／query 拒绝。没有代码级模板数量上限；APP 仍需独立响应容量预算并明确失败，不能截断后称完整。

POST 相同 id 若 active 且文本匹配，可回放当前项（可能已有后续版本）；文本不同409 IDEMPOTENCY_CONFLICT，已删410 TEMPLATE_DELETED。PATCH/DELETE 严格 CAS，PATCH 成功后同旧 version 重发409，DELETE 后重发404。没有操作收据；未知结果应保存原 UUID/冻结请求并读取完整列表核实当前状态，不能自动生成新 id 重发。既有版本被其他端更改时保留本地输入，不自动升级 version 覆盖。

`completed_days` 是北京时间今天及向前29天内关联的 active、completed dated todos 的 DISTINCT date 数；不是任务条数，也不是所选历史日期为止的天数。`habit_status` 在 completed_days≥21 时为 `habit`，其余 `todo`。模板改名不改既有待办正文；模板软删不删除既有待办或关联，旧待办的 `template_active` 变 false。

### 单项加入所选日期

来源 `src/todos.mjs:35-40,63-101`：POST `/todos` 严格 `{id,date,text,template_id}`。它在同一 batch 插入 dated todo 和 template link，模板必须当时 active。没有传 template_version，且服务端不会用模板当前 text 替换客户端冻结的 text。响应包含普通 todo＋`template_id,template_version,template_active`。同 UUID 重放要求 date/text/最初 template_id 匹配；原创建 link 的 `created_with_todo` 也参与判断，不能将后来“设为常用”的 link 当成原创建参数。

**一项一次原子，无批量原子接口。** 迁移 `0002_todo_templates.sql` 的 link 主键只有 user_id,todo_id；没有 template_id/date 唯一约束。不同 UUID 可以在同一天添加同一模板多次。网站仅在前端通过当前日 active todo 的 template_id 判断“今日／当日已添加”并禁用（`web/core/todos-state.mjs:47-48`）。APP 必须持久化每个使用意图的 UUID，在未知结果核实前不能另造 UUID；不能宣称服务端 exactly-once 地限制每天一项。

GET `/todos?date=YYYY-MM-DD` 返回 `{date,today,completed_mode,preferences_version,items}`，每项按关联情况带 `template_id,template_version,template_active`，日期默认北京今天，无分页。普通 core v1/v2 snapshot **不投影 template link 元数据**，亦不含模板集合；仅比 index_hash 无法核模板改名／删除／偏好变化，不能用快照缺失将模板标删除。

### 把既有 dated todo 加为常用／取消常用

POST `/todos/{todo_id}/template` 严格 `{date,version,template_id,template_version}`（`src/todos.mjs:50-60,128-156`）。

- 首次关联使用新 template_id、template_version0。要求 active todo CAS version 相同且该模板 id 尚未用过；原子插模板、link(created_with_todo0)，todo.version+1／updated_at 更新，返回 `{todo,template}`。不是客户端先建模板再另发关联的两次请求。
- 已有同一 link 的重试有特定版本回放；已有其他 template link 为409。若原模板已删，可在 todo 当前版本和 template 当前版本都匹配时原子恢复该已关联模板（template.version+1）；这是该路径的特殊恢复能力，不是任意模板 restore API。
- 取消常用使用 DELETE `/todo-templates/{template_id}` `{version:template_version}`，是全局软删该常用模板，不是仅 unlink 今天这一条；既有 todo/text 及 link 保留。

## 完成后划线／隐藏偏好

来源 `src/todo-preferences.mjs:6-35`；真实 UI `web/pages/todo-preferences.mjs:18-28,38-88`，入口是待办列表及设置“待办切换”。

| 请求 | 严格参数／data |
| --- | --- |
| GET `/todo-preferences` | 无 query；`{completed_mode:'strike'|'hide',version}`；尚无记录默认 strike/version0 |
| PATCH `/todo-preferences` | `{completed_mode:'strike'|'hide',version}`；version0..MAX_SAFE_INTEGER-1；返回新状态 |

同 mode 且 current.version 等于输入 version 或 version+1，可重放当前值；否则 CAS 不等409 VERSION_CONFLICT。真正修改时 version+1，首写从0到1；相同默认 strike/version0 的请求可能直接 replay 而不建行。无 save_id／receipt GET，无副作用的 GET 可用于未知结果核实。当前 HTTP 偏好变化仍递增 control revision，但不在 v1/v2 manifest，不能靠 core index 保持偏好同步。

`hide` 只影响普通每日待办显示，不删除、不完成、不改变 todo 数据；用户应能切回 strike 找回已完成项。当前网站未来待办列表没有应用该完成显示偏好。读取失败保留已核实模式并显示错误，不要在远端失败后伪称服务器已保存本机选择。

## 跨分类统一碎碎念与月历／时间线

真实今日列表合并两类 entry store 和两类 legacy 日记录，按 `createdAt || localCreatedAt` 后 entity ID 升序；category 仍是不可更改的底层 life/work，用户选的是可多选标签，不是把分类删掉。当前编辑器允许切换要编辑的记录、保留草稿及冲突。证据 `web/daily-notes-controller.mjs:353-400`。

历史入口按以下 **一次完整月读取**，不是分页重复取每日 API：

GET `/note-entries/month?month=YYYY-MM`，header `X-Note-Labels-Version:3`；仅允许 month 一次，严格有效 YYYY-MM、排除0000年；只支持 GET（其他405）。来源 `src/note-month.mjs:9-76`。

```json
{"format":"haoduoyu-note-month-v1","month":"2026-11","complete":true,"labels_version":3,
 "days":[{"date":"2026-11-04","items":[
  {"entity_id":"note-entry:UUID","source":"note_entry","category":"work","labels":["工作"],
   "text":"原文","created_at":"ISO时间","updated_at":"ISO时间"}
 ]}]}
```

- 同一响应包含 life/work 新 entry 和两种 legacy_daily_note，active 记录；旧 legacy 空 text 不显示，新 entry 的空 text 不被此查询排除。
- legacy entity_id 为 `legacy-life:YYYY-MM-DD`／`legacy-work:YYYY-MM-DD`，created_at 为 null，v3 labels 为对应内建生活／工作；不伪造创建时刻、不与 entry 去重覆盖。
- days 日期升序；items 按 created_at（null 当空字符串）后 entity_id 排序。每项没有 version、change_seq、deleted_at、content_hash、source_id、can_edit，不是 core canonical，不能用于直接覆盖队列／给编辑操作设 CAS。
- 全部四类来源合计最多2000行、正文原始UTF8预算1MiB，最终序列化响应也最多1MiB。超限413 NOTES_MONTH_LIMIT，内部数量／日期不一致503 NOTES_DATA；没有 offset/page_size/from/to/label/category 查询参数。失败保留上次完整月份，不能将坏月当空月。
- 月历按周和选定日期显示；时间线跨类按日期分组，用户可切换日期／updated_at 的升降序；标签、周次及日期过滤全部在客户端，非服务器分页。网站时间线排序使用 updated_at，今日混合列表使用 created/localCreated，不能混为同一排序口径（controller503-579,671-690）。
- 这次 GET 自身有 consistentRead；不包含 control read_revision，无法与另一次 registry GET 或逐日 note GET 宣称原子跨请求快照。已有69案例 fixture 的 `note-v3-month` 是真实 handler 返回，可直接作为 schema Golden；复杂UI过滤应另做少量定向测试。

## 鉴权、同步与原子边界

模板／偏好与普通 dated todos 使用 `authenticateBusiness/requireBusinessUser/requireBusinessCsrf`：当前 public route allowlist 含其 GET、POST模板、PATCH模板/偏好、DELETE模板，以及 POST `/todos/{id}/template`。public mode 需明确 owner、同源 Origin、`X-Public-Business:1`；已有有效身份不擅自降级，private 会话最终要求 admin 和CSRF。公共业务请求仍受每天1000、分钟60请求／20写、16KiB body限制，429要尊重退避（`src/public-business.mjs:6-14,19-87`）。

每个单项 write 由 mutate 在 D1 batch 内推进 control revision，并保原 CAS；没有批量模板应用／跨日多项原子事务。模板和偏好没有 save_id/receipt，不能直接复用 note-entry 收据规则。若本版不实现耐久队列，可明确限定联网操作、预读取+CAS、冻结未知意图并提供核实；只增加原生列表而缺少写入操作不等于完成该功能。若实现离线操作，必须保证同 scope 上传同意、原 UUID 与版本冻结、冲突保留输入，并单独解决未进 core snapshot 的资源覆盖规则。

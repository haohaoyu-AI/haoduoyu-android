# Preview 3：未来清单与新标签生产契约

只读核验本机 `2026-11-03/task-2/safe-notes-release`。`.git/HEAD` 直接读得 `e01b58c90a90dc025a7d9d72a496a2b21127c79c`；Git 子进程 `-C` 受限失败，不把该失败当作版本不同。`dist/server/index.js` SHA256 为 `102aff57078d602eb0c77a37abe91e25cd35b875be6a14d1d8b5896a7dc92bd2`。最新本地成功发布安全摘要仍为 `Temp/haoduoyu-release/2026-11-04T10-18-10-408Z-ee84c46d-358c-4738-9d7b-3332fd5cc1dc/release-result.json`，目标提交、Worker 指纹及 2642442 字节相同；没有重新读取生产控制面或业务记录。上轮父代理 13:16 UTC 的公开前端指纹是独立证据，不能把本轮本地文件核验描述成新的线上实测。

以下路径均加固定来源 `https://haoduoyu.xyz/api/v1`；成功响应外层 `{data:...}`。本次只修改验证文档／合成夹具，不改服务端或生产数据。

## 可执行合成证据

`preview3-api.synthetic.json` 有 69 个实际源 handler 的请求／响应或预期错误，SHA256 `05a93fa7ddd83aa0fa2464cfb7a67834a8808b0a0ba760d9f02a6934586ff3d5`。生成入口 `node verification/generate-preview3-contract-fixture.mjs`。Node24 内存 SQLite 应用 19 个实际 migration，初始 revision42／固定时钟，31 个相关源码和 SQL 前后指纹一致，数据库已关闭，外联0；完整指纹在 fixture.source_sha256。没有执行 Worker HTTP 包装器；错误记录是 handler 抛出的状态／code。D1 rows_read 由 adapter 模拟为返回行计数，不能将此描述成 D1 扫描预算实测。

`rebuild-preview3-provenance.mjs` 使用 esbuild(write:false) 重建实际 Worker，54 个全部输入指纹及重建前后稳定检查保存在 `preview3-source-provenance.json`，输出与现有 dist/成功部署摘要完全相同。未读取凭据或生产业务记录。

## 无日期未来清单

网站用户界面（`web/pages/unscheduled-todos.mjs:19-39,119-145,204`）提供创建、删除、选日期移动和勾选“移至今日已完成”。勾选实际走 complete-today，不是单纯 PATCH true 留在未来列表；取消勾选才 PATCH false。原生应保持该关键语义，不能只增加未来入口或完成态。

来源：`src/unscheduled-todos.mjs:6-123`。普通事项来自 `matrix_unscheduled_todos`，字段为 `id,text,completed,version,created_at,updated_at,deleted_at`，没有 date。原始 API 的 completed 为 boolean；快照投影是整数 0/1。

| 请求 | 严格请求体／结果 |
| --- | --- |
| GET `/unscheduled-todos` | 无 query；`{items:[...]}`，仅 active，`created_at,id` 升序，无分页 |
| GET `/unscheduled-todos/{uuid}` | 无 query；单项，包括已软删项；不存在 404 |
| POST `/unscheduled-todos` | `{id,text}`；返回完整项，首次 201；相同 UUID、同 server-trim 文本且未删除可重放 |
| PATCH `/unscheduled-todos/{uuid}` | `{completed:boolean,version}`；只能切换完成状态，不支持改正文／排序 |
| DELETE `/unscheduled-todos/{uuid}` | `{version}`，软删除，保留记录 |
| POST `/unscheduled-todos/{uuid}/restore` | `{version}`，恢复软删项 |
| POST `/unscheduled-todos/{uuid}/move` | `{date,version}`，原子转换为该日期同 UUID 的 dated todo |
| POST `/unscheduled-todos/{uuid}/complete-today` | `{date,version}`，原子转为北京时间今天的已完成 dated todo |

验证：UUID 是 1–8 版、RFC variant 的 UUID，转小写。create 的 text 原始 JS UTF16 长度最多 500，必须 trim 后非空、不能含 NUL，落库使用 JS `String.trim()`，不是 UTF8 字节数或 codepoint 数。所有 version 为 `1..MAX_SAFE_INTEGER-1` 整数；date 严格 Gregorian `YYYY-MM-DD`，排除 0000 年。未知字段拒绝。没有 `save_id`、receipt GET 或 text-edit 接口（第 9–38、102–119 行）。

create 同 UUID 不同文本为 409 IDEMPOTENCY_CONFLICT；该 UUID 已删为 410 TODO_DELETED。complete PATCH 无幂等收据，旧版本重放会 409。delete/restore 若当前已经处于请求状态，且 current.version 等于输入 version 或 version+1，则回放当前对象（第 43–98 行）。未知请求结果必须以原 UUID/current version、快照核实，不能发新 UUID 作为“重试”。

### 原子转换与重放

第 57–83 行：先核同 UUID 目标 dated todo。目标已删除为 410；目标 date 或 text 不符、存在 template link 为 409，不覆盖目标。源 active 要求 CAS version 相等；complete-today 的 date 必须是操作时的北京今天，跨日为 409 TODO_DAY_CHANGED。normal move 若已有 target.completed 与 source.completed 不同，为 409。

成功在同一 storage batch 插入／更新 dated target，源变 tombstone 且 version+1，返回 `{todo,source}`。complete-today 将两者 completed 置 true；若已有 target 尚未完成，该 target.version 也递增。

源已删除时，仅 `source.version == request.version+1 && target存在 && (!complete || source.completed && target.completed)` 可重放。正常 move 的这一回放分支不核 target.completed/version，因此返回的 target 可以包含后续完成状态；不能假设重放必为第一次响应的字节副本。

## Workbench snapshot v2

来源 `src/workbench-snapshot.mjs:9-13,31-43,49-99,131-193`。

- index：GET `/workbench-snapshot/index?version=2`。
- 日期：GET `/workbench-snapshot?date=YYYY-MM-DD&version=2`；query 顺序无关，date/version 不得重复；只允许 version 字符串 `2`，省略才是 v1（`version=1` 不合法）。
- format 为 `haoduoyu-workbench-snapshot-v2`。8 集合精确名称：`todos,life_notes,work_notes,work_reminders,memo_groups,memos,unscheduled_todos,note_labels`。
- scope 算法保持 v1 不变。新集合都是 global date:null，包含在每个日期 payload；index descriptor 仍为 `entity_id,entity_type,date,updated_at,deleted_at,content_hash` 六键。
- 服务端预算仍为 maxQueries45、materialized rows4000／1MiB、dates1000、response1MiB、hash8MiB、D1 rows_read100000；超限失败不返回部分成功。新 APP 不能因 413 改用不完整结果覆盖旧数据。
- future active canonical 为 `{entity_id:'unscheduled_todo:'+id,entity_type:'unscheduled_todo',source:'unscheduled_todo',source_id:id,date:null,version,created_at,updated_at,deleted_at:null,text,completed:0|1}`，没有 change_seq。tombstone 去掉 text/completed，其余身份／版本／时间仍在。
- canonical content_hash 是递归稳定排序 JSON 的 SHA256，排除 content_hash 自身。manifest_hash 则 hash `{snapshot_format,scope_id,entities}`。旧 v1 缺新集合不能被解释为新实体已删除。
- note_labels 投影为 `{entity_id:'note-label:'+encodeURIComponent(name),entity_type:'note_label',source:'note_label',source_id:encodeURIComponent(name),date:null,version:1,created_at,updated_at:created_at,deleted_at:null,name,content_hash}`；删除自建标签后该投影直接消失，无标签 tombstone。

**v2 不是新标签完整快照。** 第 69、82–86 行以旧 labelsFor 默认 protocol0，只投影 life 的首个 custom label，完全没有 v3 labels 数组／work label sets／archive。不得用该影子集合覆盖完整的新标签缓存。

## 新标签 v3：读与写

来源 `src/note-entries.mjs:16-47,59-105,108-174`；`src/note-entry-validation.mjs:15-49`；`src/note-labels.mjs:5-115`。

请求 header：`X-Note-Labels-Version: 3`。标签 registry 另带 `X-Note-Labels-Archive: 1`，名称中没有 `-Version`。

| 请求 | 返回 data／严格请求体 |
| --- | --- |
| GET `/note-entries/labels` | 无 query；`{labels_version:3,labels:[{name,created_at}],archived_labels:[{name,archived_at}]}`；labels 最多 200，按 created_at,name；archive 按 name |
| POST `/note-entries/labels` create | `{name,save_id}`；自建标签可重用已有同名 registry；返回 `{name,created_at,labels_version:3}` |
| 同 POST archive/restore | `{action:'archive'|'restore',name,save_id}`，返回 `{name,archived_at:timestamp|null,labels_version:3}` |
| 同 POST delete | `{action:'delete',name,save_id}`，返回 `{name,deleted:true,mode:'deleted'|'builtin-hidden',labels_version:3}` |
| GET `/note-entries?category=life|work&date=YYYY-MM-DD` | date 默认北京今天；每 category/date 完整最多 200，无分页；`{category,date,labels_version:3,entries:[完整行+labels_version:3,labels,deleted,can_edit,content_hash],can_edit}` |
| GET `/note-entries/{uuid}` | 无 query；同完整行；已删行仅 can_edit 时可读，否则 404 |
| GET `/note-entries/dates?category=...&before=...&page_size=30` | category 默认 life；before 严格日期；page_size 1..100，默认30；active dates 降序，`{dates,has_more,next_before}` |
| GET `/note-entries/month?month=YYYY-MM` | 全月或失败，最多2000行／1MiB；包含legacy+entry；header3 有完整 labels；legacy映射内建分类；没有 version/CAS 字段，不能直接当 core canonical |
| PUT `/note-entries/{uuid}` | `{category,date,text,version,save_id,labels:[...]}`；labels 可省略以保旧标签，不能与 label 同时出现；create version0，update ≥1 |
| DELETE `/note-entries/{uuid}` / POST `/note-entries/{uuid}/restore` | `{version,save_id}` |
| GET `/note-entries/operations/{save_id}` | 无 query；`{found:false,labels_version:3}` 或 receipt 基础字段加 `labels_version:3,labels` |

自建名 `trim().normalize('NFC')` 后 1–32 Unicode codepoints，必须有效 UTF16，无 C0／DEL，不能与 `生活`／`工作` 同名。两内建标签不是 registry 创建项，却可在 v3 选中、归档和隐藏。v3 多标签支持 life/work 两分类，最多 202 个（200 自建+2内建），规范后不重复、按 UTF16 排序，允许空数组。已有 note 的 category/date 不能改，labels 可以改；仅当天可 create，历史已存在 note 可编辑／恢复。正文规范 CR/CRLF 为 LF，最多64KiB，纯文字字符限制按验证器。

当前网站可见管理操作在 `web/daily-notes-controller.mjs:411-482`：先 GET header3+Archive1 验证 registry，允许 create（当前页面 POST 使用 header2）和明确确认的 delete（header3+Archive1），写后再读取核实；失败保存同一 intent。已有 archived 名单用于隐藏 active 列表，不能直接视为 deleted。未见当前标签管理暴露 archive／restore 按钮；这些是后端真实能力，可作为原生可逆增强，不能声称网站已有同名按钮。

归档只隐藏标签，不删正文或关联；归档项不能直接 delete。custom delete 真正删除 registry 与所有关联，但保正文和既有 edit timestamp，并将所有受影响 note.version+1、change_seq 更新，防止旧版本悄悄恢复被删关联。builtin delete 实际写 archive marker。没有标签改名／排序接口。

### 旧冻结请求与未知结果

- 旧 v8 PUT 无 label/labels 时不删除 DB 的完整 v3 关联。第155行只有新建或 hasOwn(labels) 才写 overrides，第166行只有 protocol3 且 hasOwn(labels) 才写 sets。旧响应可能不带完整 labels，不能因缺字段清空本机 v3 数据；保留原冻结 wire，之后 hydrate。
- note-entry PUT/DELETE/restore 幂等 key 为 `note-entry:{save_id}`；请求摘要包括 method/id/restore/规范请求体。重复同 key 不同内容 409。相同 key 若当前行已非原 receipt version/hash，write replay 仍返回 VERSION_CONFLICT。
- note-entry receipt 的 content_hash **不含 labels**；GET operation header3 返回的是旧 receipt 字段＋当前 labels。必须核 row version/hash 和冻结输入，不能仅凭 found:true 证明当前 labels 与首次写入相同。
- registry create/archive/delete 分别用 `note-label:`／`note-label-archive:`／`note-label-delete:` 加 save_id。各自同 key 不同规范 payload 409 IDEMPOTENCY_CONFLICT；不同 namespace 之间服务端不冲突，客户端仍应每操作独立 UUID。无 registry version/CAS、无 receipt GET；重放旧成功响应不保证 registry 当前仍保持该状态。
- custom delete 无目标 note 版本 CAS，晚到离线删除会影响他端新关联。应只在联网刷新影响范围、用户明确即时确认后提交；未知结果保留原 wire，不自动发新 ID。归档／恢复可逆也仍没有跨端 CAS，不能宣称有版本冲突保障。

## 一致性与鉴权边界

`src/storage.mjs:38-102`：所有非 replay 的 mutate 原子递增 control.revision；同请求的 GET 通过 consistentRead 核前后 revision。所有 v3 note PUT，即使只改 labels，均递增 version/change_seq/updated_at，因此 v2 note canonical hash 和 index_hash 也改变。

但 **index 没有 control revision/read_revision 字段**。registry archive/restore、builtin delete 只改 archives，v2 index_hash 不变；不能用 index 前后相同 hash 证明 registry＋多页 notes 的整体原子快照。可用前后 index_hash、各 note id/version/字段对齐核 note hydration；registry 单独 GET 自身一致，缓存需保留独立读取边界，不能伪称跨请求事务一致。

future 通过 public-business route allowlist（`public-business.mjs:8-14,44-87`），匿名 public mode 需明确 configured owner，写需固定同源 Origin 和 `X-Public-Business:1`；显式有效已有身份保留，不擅自转匿名 owner；private requireBusinessUser 最终 requireAdmin。public future body 最大16KiB，限每分钟20写／60请求、每天1000请求，429需尊重退避。

notes/registry 使用专门 noteEditor（`public-note-access.mjs:5-32`），有效 owner admin session 需 CSRF；非owner／API key 不获得编辑；public mode 的匿名写仍需同源 Origin 和 X-Public-Business:1。note 写限每分钟60／每天2000。APP 应继续使用既有显式 origin/scope/account 上传同意；不能因为新增读取而自动上传旧本机记录。

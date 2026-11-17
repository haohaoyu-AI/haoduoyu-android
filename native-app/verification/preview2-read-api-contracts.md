# 原生 Preview 2：网站现有模块读取契约

基线：`C:\Users\Thinkpad\Documents\Codex\2026-11-03\task-2\safe-notes-release`，HEAD `e01b58c90a90dc025a7d9d72a496a2b21127c79c`。2026-11-04 13:16:08 UTC 的公开 shell/app 指纹与本机产物、成功发布摘要吻合；当前 54 个源输入经 `esbuild(write:false)` 生成的 Worker 也与该产物完全一致。精确证据见 [preview2-api-provenance.json](preview2-api-provenance.json)。本次没有读取生产业务记录、凭据或修改 APP/服务端源码。

本轮范围是当前网站用户可见功能的原生读取、检索、筛选、统计、详情、手册、离线副本和刷新。客户端仅发下述 GET，不新增服务器编辑、删除、生成、发布或派发动作。用户主动设置的本地定时提醒属于单独的本机功能。

## 可复用夹具与验证口径

- [modules-read-contracts.synthetic.json](modules-read-contracts.synthetic.json)：204690 字节，SHA256 `391448a59668fdf9f990545b7ad48235fb7de251940a193cf0a03f4cf4eab774`。29 个实际源 handler 的 GET 成功 Response，覆盖提醒、复盘 8 集合、详情、3 种服务端 overview、100+1 分页，以及网站纯算法输出。使用 Node 24 内存 SQLite/D1 adapter，固定时钟 `2026-11-04T08:00:00Z`、初始 revision 42；没有 workerd/真实 HTTP，Worker 错误包装器未运行。3 个错误样例明确是 handler 抛出的状态/错误。13 个相关源文件前后哈希一致，数据库全部关闭，外联 0。
- [ai-reports-read.synthetic.json](ai-reports-read.synthetic.json)：48099 字节，SHA256 `111aeda9cb99ac4b4980156d7acb9f4babeb8e04b9a19975fa41eb6c87314df7`。按真实源码契约构造并计算真实内容哈希的合成响应；未调用 HTTP。包括迟交报告、北京日期回退、原文保留、空页、100 条分页、跨页重复、部分失败、非法分页。

两份文件均明确标注 synthetic，不是生产数据、真机网络或生产同步验证。完整字段/实际嵌套响应优先以夹具中的 `golden`、`core_fields_from_exported_schema`、`browser_computed_golden` 和 AI `response/expected/pagination_cases` 为准。

## 公共约定

所有路径加固定来源 `https://haoduoyu.xyz/api/v1`。成功包为 `{ "data": ... }`；当前新增模块不接受未知、重复查询参数。详情 GET 不接受任何 query，包括 `read_revision`。错误由 Worker 包装为 `{error:{code,message},request_id}` 并附 `X-Request-Id`；界面保留已有完整缓存并展示刷新失败，不能把错误当成功空结果。

提醒 GET 只要求配置的 owner 存在，匿名或非 owner 也可读取，`can_edit` 可以为 false。复盘与 AI 汇报在当前公开模式可匿名读；显式无效凭据不会降级公开身份，API key/非 owner session 不获得这些模块的读取权限。不要为本轮只读功能引入登录、凭据或写入授权流程。配置/初始化错误可为 503；`BUSY` 503 带 `Retry-After: 1`，应尊重实际响应头。GET 不调用模型、抓取、发布或派发代码。

复盘 `account` 是 trim 后非空、单行、最多 120 UTF8 字节的字符串，非枚举、非普通 `/accounts` 的 UUID。网页默认 `V字`；列表省略 account 表示所有账号。原生应显式携带选择的 account，并按固定来源、当前工作区身份和 account 隔离缓存。所有日期窗口使用 `Asia/Shanghai`，不能跟随手机默认时区改变业务日期。

## 每日工作提醒

`GET /work-reminders?date=YYYY-MM-DD`，唯一可选参数 date，省略取北京今天。响应：

```json
{"data":{"date":"2026-11-04","items":[],"can_edit":false}}
```

每项完整字段为 `id,date,source_key,summary,version,change_seq,created_at,updated_at,deleted_at,deleted,can_edit,content_hash`。GET 仅返回 active，按 `created_at,id` 升序，最多 100 条，**无分页**；超过完整读取上限为 413 `WORK_REMINDERS_TOO_LARGE`，不能截断后标成功。summary 为最多 16KiB UTF8 的文本；source_key 为 1–100 字符的 ASCII 字母、数字或 `_.:-`。保留换行、空格和完整原文。

当前网站仅按日读取、切换日期和今天按钮。这是每日文本工作提醒，没有 `notify_at/repeat/push`，不能当作服务端闹钟。可新增用户明确设置的本机通知，使用独立本地偏好，不反写服务器提醒字段。

workbench v1/v2 日期快照已经包含 `work_reminders` 及 tombstone；GET 的显示对象不应直接塞进核心快照解析器。独立日期缓存可离线展示，刷新失败保留该日上次完整副本。

## AI 汇报

`GET /ai-reports?offset=0`。仅允许单个十进制 offset，范围 `0..999999999`，无前导零；不支持 `date/from/to/search/author/limit`。

```json
{"data":{"items":[{"id":"00000000-0000-4000-8000-000000000001","author":"GPT","content":"2026-11-03\n合成报告正文。","created_at":"2026-11-04T00:30:00.000Z","content_hash":"由服务器提供的64位小写十六进制值"}],"has_more":false}}
```

此短例仅说明结构；可执行测试使用 Golden 中计算好的真实 hash。没有 total、revision、cursor、can_edit 或日期 meta。每页最多 100 条，按 `created_at DESC,id DESC`。`has_more:true` 必须恰为 100 条，固定 `offset += 100`，直到 false；终页恰好 100 条也是合法的。跨页没有一致性快照，按 id 保留首次结果，不能按去重后数量推进 offset。

必须遍历全部页后再完成工作日筛选，避免遗漏迟交汇报。可逐步展示，但未遍历完必须标明 partial/loading；中途失败保留上次完整缓存，不把部分数据替换成完整副本。完成遍历表示完成这轮读取，不保证跨页数据库快照一致。

原始 `author/content/created_at/content_hash` 原样缓存；不得 trim 原文、折叠空格、改署名或删除原始日期行。仅派生显示字段：

1. 按 `\r?\n` 取首行。若严格为有效 `YYYY-MM-DD`，UTC 日期 round-trip 也相同，则作为 workDate，显示正文移除这一行和最多一个换行。
2. 否则 workDate 取 created_at 的北京时间日期，完整显示原正文；created_at 无效时 workDate 为空。
3. 默认北京昨天，下一天最多北京今天。原文中的 `<b>` 等内容是文本，不执行 HTML。

GET 不消耗该模块写限流，不调用模型。配置、初始化、认证或 BUSY 错误须保留缓存；不要虚构“生成中”任务。当前服务器没有 AI 汇报生成/取消接口。

## 复盘 8 集合

以下列表均支持 offset/read_revision，固定 100 条：

```json
{"data":{"items":[],"has_more":false,"read_revision":42}}
```

offset 默认 0；offset/read_revision 为 `0..9007199254740991` 的非负安全整数，不能用 32 位 int 限制协议。除 articles 的 page 模式外，无 total/page_size。articles 的 `page>=1` 与 offset 互斥，固定 page_size=100，额外返回 `page,page_size,total`；不能混用普通 `/articles` 的 page_size/limit 参数。

| GET 列表 | 额外筛选参数 | 默认服务端排序 |
|---|---|---|
| `/review/articles` | account,from,to,verdict；verdict=爆/中/扑/pending | published_at DESC,created_at DESC,id DESC |
| `/review/snapshots` | account,article_id | snapshot_date DESC,id DESC |
| `/review/reports` | account,period_type,from,to；period_type=daily/three_day/weekly | period_start DESC,created_at DESC,id DESC |
| `/review/playbooks` | account | version DESC,created_at DESC,id DESC |
| `/review/benchmark-accounts` | account,platform,include_deleted=0/1 | name,id |
| `/review/benchmark-articles` | account,benchmark_account_id,collected_on,sort,include_deleted=0/1 | reads DESC,collected_on DESC,id |
| `/review/notes` | account,from,to,kind,include_deleted=0/1 | note_date DESC,created_at DESC,id |
| `/review/account-health` | account,platform,from,to,include_deleted=0/1 | observed_on DESC,created_at DESC,id |

对标文章 sort 仅 `benchmark_account_id/collected_on/reads`；分别排序为 `benchmark_account_id,id`、`collected_on DESC,id`、`reads DESC,id`。日期必须有效 ISO 日、from<=to。附属资源默认只读 active；本轮网站可见功能不需要 include_deleted=1 或回收站动作。任一集合详情为 `GET /review/{kind}/{uuid}`，返回 `{data:记录}`，不接受查询参数。

### 字段与详情

所有记录均有 id/content_hash，时间字段按实际类型保留，不可假定每类都有 version、updated_at 或 deleted_at。content_hash 是服务端不透明值，不对展示 JSON 重算。

- **articles**：account,platform,title,platform_article_id,url,published_at,topic_category,title_pattern,sample_title,sample_url,reference_article_id,image_count,source_chat,playbook_version_used,applied_rule_ids；平台当前 toutiao。列表含服务端派生 `sample24h,reads_24h,ctr_24h,completion_24h,applied_rules,verdict,reliable,verdict_reliable,verdict_basis`。详情再含完整 snapshots。verdict 可能 null；sample/各指标可能 null。文章来源、参考链接、应用规则及手册版本不可丢失。
- **snapshots**：article_id,snapshot_date,age_hours,source,impressions,fan_impressions,reads,fan_reads,ctr,completion_rate,avg_read_seconds,likes,comments,reposts,shares,favorites,revenue,traffic_sources,completion_curve,audience。source 为 toutiao_excel/manual/null。指标可 null；traffic_sources/audience 为 object|null，completion_curve 为 object|array|null。
- **reports**：account,period_type,period_start,period_end,verdicts,findings,summary_md,metrics,playbook_version；后三种结构字段完整保留，历史 three_day 也能读取。period 详情、结论、核实/推翻证据及正文应可离线阅读。
- **playbooks**：account,status,version,published_on,content_md,rules,changelog_md,sent_to_gemini_at。status=draft/active/archived；规则状态 candidate/trial/kept/dropped/hold。保留 rules 全部嵌套对象及未知兼容字段，正文、规则、证据、版本变更可读可比较。GET 会兼容补缺失状态：规则 candidate；指定 V 旧手册 draft，其他 raw-null 手册 active。显示默认值不改变原始 content_hash。默认手册应选最高 active，draft/archived 可浏览但不冒充已生效手册。
- **benchmark-accounts**：account,platform,name,profile_url,fans,is_featured_author,posting_cadence,topic_focus,title_patterns,structure_notes_md，及 created_at/updated_at/deleted_at。
- **benchmark-articles**：benchmark_account_id,title,url,reads,published_at,title_pattern,topic,news_hook,word_count,image_count,collected_on，及 created_at/updated_at/deleted_at；另有派生 account,used_by_article_ids。title_pattern 为 dialogue/外媒/又一/数字开头/央视曝光/其他/null。
- **notes**：account,note_date,kind,title,body_md,tags,related_article_ids,related_rule_ids,decided_by，及 created_at/updated_at/deleted_at。kind=insight/decision/diagnosis/account_health。
- **account-health**：account,platform,observed_on,impressions_per_day,reads_per_day,ctr,since_date,platform_notice,judgement,action,resume_on，及 created_at/updated_at/deleted_at。judgement=normal/限流/降权/封禁/null；platform_notice 可 string、{text,date} 或 null。

缺失指标必须保持 null/未知，不能写成 0。**所有百分率为 0..100 百分值**：CTR 5 显示 5.0%，completion_rate 60 显示 60.0%，hit_rate 100 显示 100.0%，不再乘 100。changes 的 percentage_points 是百分点，也不再乘 100。

### 分页、一致性与原子缓存

复盘不在 workbench v1/v2 快照里，需要独立缓存。正确的一轮读取应：

1. 固定来源、工作区身份、selectedAccount 和加载 ticket；切换账号/身份后丢弃旧请求结果。
2. 读取 8 集合，每集合从 offset0 开始，其后 +100；后续页携带该轮 read_revision。校验 items 数组、has_more boolean、每页<=100、has_more 时恰好100。
3. 每集合重复/无效 id **直接拒绝**，不能照 AI 汇报按首见去重后当成功。校验所有页与8集合 revision 一致。
4. 非 snapshots 记录 account 必须属于选择的账号；网页会过滤 foreign 记录并记 foreign article IDs。snapshot 必须能连到已加载文章或已知 foreign article，后者过滤；未知孤儿 snapshot 是整轮失败。
5. 成功后一次原子提交完整 8 集合。异常/不完整分页/409 READ_REVISION_CHANGED 保留旧完整缓存；只有 READ_REVISION_CHANGED 类异常最多整轮重读一次，不能无限循环或提交半包。

原始对象应完整缓存，包括不透明 content_hash。详情可能含额外字段；手册显示默认值与文章 enriched JSON 不适合复用核心快照的 canonical hash 校验。界面显示上次成功时间、离线/刷新状态，不将旧缓存称为刚刚刷新成功。

## 总览与网站展示算法

后端 `GET /review/overview?account=...&range=7d|30d&week=this|last` 存在，account 必填，range 默认7d、week默认this；不接受 read_revision query，但响应含 read_revision。顶层为：

`account,week,range,today,start,end,previousStart,previousEnd,rows,previousRows,current,previous,changes,trend,alerts,summary,conclusion,cards,read_revision`。

current 包含 `count,published_count,hits,flops,judged_count,hit_rate,flop_rate,miss_rate,median_ctr,ctr_median,ctr_count,missing_24h_count,reliable_count,rate_denominator`；changes 每项为 `{current,previous,delta,unit}`；trend 含 date/count/published_count 和 reads_24h/ctr_24h/completion_24h、各自样本数与中位数。无前期值时 delta 可 null，不能代填零。与8集合一起使用时比较响应 revision，不能拼接不同版本的数据。

**此后端 overview 不等同于最新网站可见总览。** 网站从8集合执行 `web/core/review-overview-metrics.mjs` 的 24h/this/last 统计，原生网站功能对齐应使用 Golden 的 `browser_computed_golden`，不能用7d/30d接口结果冒充它。

- 24h sample 规则见 `shared/review-analytics.mjs:50–57`：记录的整数 age 12..72，取最接近24的样本，同距离按较小 age/date/id 决定。判定阈值和可靠性见该文件91–117。
- 文章库显示可按 `web/core/review-list-observation.mjs:12–29` 在 sample、最早>72h长尾、<12h未成熟、缺失之间回退；长尾不能混入24h统计。
- 详情流量卡使用一个最新快照，不跨日期拼装指标，见 `web/pages/review-traffic-card.mjs:24–35`。
- 手册默认选择 active，版本比较与规则证据来自已缓存完整手册，不存在额外 compare 执行接口。

## 最小客户端契约验证

1. GET-only transport 白名单：提醒、AI、8集合/详情/overview；整轮不出现 PUT/PATCH/POST/DELETE、provider或派发调用。
2. 提醒：空日、完整100、can_edit false均可阅读；过量413/配置错误保留旧日期缓存；本机定时不发送服务器写入。
3. 复盘：真实101条100+1、跨页/跨集合 revision变化、重复id、非法has_more、账号切换和孤儿snapshot，失败均不替换旧完整缓存。
4. 原样解析真实文章详情、snapshots 的 object/array/null、报告JSON、旧手册默认状态、规则证据和附属资源关系；不重算 enriched hash。
5. 使用 browser Golden 核对 sample/longtail/immature/missing、可见总览和详情流量卡；5=>5.0%、未知=>未知，避免单位或样本口径错误。
6. AI：严格日期首行、迟交、北京日期回退、坏日期保留、HTML样文本/多空格、终页100、100+重复页正确推进offset，以及中途失败保留完整缓存。
7. 离线重启后账号隔离、完整缓存与成功时间可恢复；刷新取消/过时请求不能覆盖新账号结果。

## 后续写入边界，仅作记录

本轮不接入这些 mutation：提醒是 version+save_id 的可恢复软删；AI PUT 是不可变创建，DELETE(expected_hash+save_id)永久删除，无restore/收据查询；复盘四核心资源永久删除并留墓碑，四附属资源才有软删/restore。普通复盘 PATCH 无save_id；rules PATCH重放可返回较早整份手册，未来实现需再GET。列表查无不能证明未知删除已提交。所有这些模块目前都没有模型生成或发往 Gemini 的执行接口，sent_to_gemini_at/regex仅为数据元信息。

## 既有普通文章台账，不与复盘混用

`/articles` 与 `/review/articles` 是两套资源。核心 SyncEngine 已有可选 `/articles` 读取继续保持；它不等于本轮内容复盘。普通台账 GET 支持 account_id UUID、platform、mode、q、from/to、sort/order、topic/data_status、pipeline过滤及 fields=index。分页位于 envelope.meta：`{data:[...],meta:{total,unfiltered_total,page,page_size,offset,has_more,pagination}}`，page/page_size 与 limit/offset 互斥，每页最大200；不带分页参数为兼容 legacy。普通 `/accounts` 的 UUID 不能拿来替换复盘 account 字符串。

普通台账写入仅为D1登记/流水线状态，并不会自动写作或发布；其公开 DELETE 是永久删除，文章会级联删 observations/daily_metrics，也不能挂到核心软删除回收站。本轮不扩展这些写能力。

证据入口：`src/work-reminders.mjs:82–95`、`src/ai-reports.mjs:20–44`、`src/content-review.mjs:212–275`、`src/review-resources.mjs:23–47`、`src/public-note-access.mjs:5–32`、`web/review-controller.mjs:24–68`、`web/ai-reports-controller.mjs:29–56`。具体源文件 SHA256 与更多行号见两份 Golden。

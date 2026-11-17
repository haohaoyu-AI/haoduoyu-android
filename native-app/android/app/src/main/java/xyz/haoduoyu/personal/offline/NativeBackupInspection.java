package xyz.haoduoyu.personal.offline;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Isolated, non-executable projection of native-backup v1. No repository or JSON runtime is used.
 * Strict JSON parser retains numeric lexemes without a double conversion, rejects ALL duplicate
 * keys, limits allocation/depth, and never emits source values in errors. Unknown fields are
 * counted but not interpreted. Original bytes remain in the caller's private read-only copy.
 * This is a format/readability inspection, never authentication or a restore validator.
 */
public final class NativeBackupInspection {
    public static final String FORMAT = "haoduoyu-native-backup";
    public static final int MAX_BYTES = 40 * 1024 * 1024, MAX_DEPTH = 64, MAX_NODES = 200000;
    public static final int MAX_ITEMS = 10000, MAX_ENTRIES = 50000;
    public static final int MAX_STRING_CHARS=1024*1024, MAX_TEXT_CHARS=4*1024*1024;
    public static final String NOTICE = "仅离线只读检查 · 未恢复、未上传 · 非完整 App 备份。\n"
            + "v1 没有来源认证或导出时摘要；格式可读不代表真实、最新、未篡改或可以完整回导。\n"
            + "独立模块是否包含，以文件检查摘要为准。各库依次冻结，不是同一时刻全机快照。\n不含模块网络缓存、通知设置、旧网页、独立恢复草稿／正文副本／整份备份副本或登录会话。未知字段仍在原文件，本页不执行。\n支持上限：文件 40 MiB、64 层、20 万节点、单容器 1 万项；单文本 1 Mi UTF-16 字符、累计文本 4 Mi UTF-16 字符。超过任一限制会停止检查，不展示部分结果。";
    private final String summary, digest;
    private final List<Entry> entries;
    public final int entityCount, draftCount, conflictCount, operationCount;
    public static final class Entry {
        private final String label, detail, body, kind;
        private Entry(String kind, String label, String detail, String body) {
            this.kind=kind;this.label=label;this.detail=detail;this.body=body;
        }
        public String kind(){return kind;}
        public String label(){return label;}
        public String detail(){return detail;}
        /** Null means no supported text, NOT an empty body. Empty strings are copyable original text. */
        public String body(){return body;}
        @Override public String toString(){return label;}
    }
    private NativeBackupInspection(String summary,String digest,List<Entry> entries,int entities,int drafts,int conflicts,int operations){
        this.summary=summary;this.digest=digest;this.entries=Collections.unmodifiableList(new ArrayList<>(entries));
        entityCount=entities;draftCount=drafts;conflictCount=conflicts;operationCount=operations;
    }
    public String summary(){return summary;}
    public String sha256(){return digest;}
    public List<Entry> entries(){return entries;}

    public static byte[] readBounded(InputStream input) throws IOException {
        if(input==null)throw invalid("无法打开所选文件");
        ByteArrayOutputStream output=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int count;
        while((count=input.read(buffer))!=-1){interrupted();if((long)output.size()+count>MAX_BYTES)throw invalid("文件超过 40 MiB 上限");if(count==0){int one=input.read();if(one<0)break;if(output.size()==MAX_BYTES)throw invalid("文件超过 40 MiB 上限");output.write(one);}else output.write(buffer,0,count);}
        interrupted();return output.toByteArray();
    }
    public static NativeBackupInspection inspect(byte[] bytes) throws IOException {
        if(bytes==null||bytes.length==0||bytes.length>MAX_BYTES)throw invalid("文件为空或超过 40 MiB 上限");
        interrupted();Map<String,Object> root;
        // Stream UTF-8 decoding: never materialize a second full UTF-16 file. Even ignored unknown
        // strings have per-value and aggregate character budgets before StringBuilder growth.
        try(java.io.Reader reader=new java.io.BufferedReader(new java.io.InputStreamReader(
                new java.io.ByteArrayInputStream(bytes),StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)),8192)){
            root=object(new Parser(reader).parse(),"根对象");
        }catch(java.nio.charset.CharacterCodingException bad){throw invalid("文件不是完整有效 UTF-8");}
        if(!FORMAT.equals(root.get("format")))throw invalid("不是本机 native-backup 格式（旧归档或其他导出不适用）");
        version(root.get("version"),"备份版本");
        String time=string(root.get("exported_at"),"导出时间");
        if(time.length()>64)throw invalid("导出时间格式无效");
        try{Instant.parse(time);}catch(RuntimeException bad){throw invalid("导出时间格式无效");}
        Map<String,Object> state=object(root.get("state"),"state");version(state.get("schema"),"状态版本");
        String account=string(state.get("account_id"),"来源账号"),scope=string(state.get("scope_id"),"来源范围");
        Map<String,Object> entities=object(state.get("entities"),"实体列表"),drafts=object(state.get("drafts"),"草稿列表");
        List<Object> conflicts=array(state.get("conflicts"),"冲突列表"),operations=array(state.get("operations"),"队列列表");
        for(String field:new String[]{"ui","manifest","status"})object(state.get(field),"状态元数据");
        List<Entry> entries=new ArrayList<>();int ordinal=0;
        for(Map.Entry<String,Object> record:entities.entrySet()){
            interrupted();Map<String,Object> entry=object(record.getValue(),"实体条目"),local=object(entry.get("local"),"实体本机值");
            if(!record.getKey().equals(string(local.get("entity_id"),"实体标识")))throw invalid("实体标识不一致");
            if(!(entry.get("dirty") instanceof Boolean)||!entry.containsKey("server"))throw invalid("实体状态字段缺失或类型无效");
            if(entry.get("server")!=null)object(entry.get("server"),"实体线上基线");
            addRow(entries,"实体","实体 "+(++ordinal),local);
        }
        ordinal=0;
        for(Map.Entry<String,Object> draft:drafts.entrySet()){
            String body=string(draft.getValue(),"草稿原文");String label="草稿槽 "+(++ordinal);
            if(sensitiveKey(draft.getKey()))entries.add(new Entry("草稿",label+" · 已隐藏", "槽名疑似凭据字段，不显示或复制；原文件未改变。",null));
            else entries.add(new Entry("草稿",label+" · "+display(draft.getKey()),"草稿槽原文 · "+(body.isEmpty()?"明确空文本":"完整文本")+"\n非恢复，不创建新的本机草稿。",body));
        }
        ordinal=0;
        for(Object raw:conflicts){
            Map<String,Object> conflict=object(raw,"冲突条目");String id=string(conflict.get("entity_id"),"冲突标识");
            if(!(conflict.get("resolved") instanceof Boolean))throw invalid("冲突处理状态缺失或类型无效");
            String prefix="冲突 "+(++ordinal)+" · "+(Boolean.TRUE.equals(conflict.get("resolved"))?"文件记载已处理":"文件记载未处理");
            for(String field:new String[]{"local","baseline","remote"}){
                if(!conflict.containsKey(field))throw invalid("冲突正文版本缺失");
                if(conflict.get(field)==null){if("local".equals(field))throw invalid("冲突本机值不能是 null");entries.add(new Entry("冲突",prefix+" · "+rowName(field),"文件显式记载 null，没有该版本正文。",null));}
                else{Map<String,Object> row=object(conflict.get(field),"冲突正文版本");if(!id.equals(string(row.get("entity_id"),"冲突版本标识")))throw invalid("冲突版本标识不一致");addRow(entries,"冲突",prefix+" · "+rowName(field),row);}
            }
            for(String field:new String[]{"transition_target_local","transition_remote_target"})if(conflict.containsKey(field)){
                if(conflict.get(field)==null)entries.add(new Entry("冲突",prefix+" · "+rowName(field),"文件显式记载 null，没有该版本正文。",null));
                else addRow(entries,"冲突",prefix+" · "+rowName(field),object(conflict.get(field),"冲突迁移目标"));
            }
            object(conflict.get("operation"),"冲突历史操作"); // Never project operation, headers, reason, or arbitrary metadata.
        }
        int queued=0,frozen=0,conflicted=0,unsupported=0;Set<String> operationIds=new HashSet<>();
        for(Object raw:operations){
            Map<String,Object> operation=object(raw,"队列条目");String id=string(operation.get("op_id"),"操作标识"),entity=string(operation.get("entity_id"),"操作实体标识");
            if(id.isEmpty()||!operationIds.add(id)||!entities.containsKey(entity))throw invalid("队列标识重复、缺失或引用未知实体");
            object(operation.get("payload"),"队列内容");String status=string(operation.get("status"),"队列状态");
            if(operation.containsKey("wire")&&operation.get("wire")!=null)object(operation.get("wire"),"历史请求结构");
            switch(status){case "queued":queued++;break;case "frozen":object(operation.get("wire"),"冻结请求结构");frozen++;break;case "conflict":conflicted++;break;default:unsupported++;}
        }
        if(entries.size()>MAX_ENTRIES)throw invalid("可查看正文项目超过安全上限");
        String digest=sha256(bytes);StringBuilder summary=new StringBuilder("格式／结构可读（仅本页已检查范围）\n文件记载导出时间：").append(time)
            .append("\n版本：native-backup 1 · state schema 1\n大小：").append(bytes.length).append(" 字节\nSHA-256：").append(digest)
            .append("\n仅本次文件指纹，没有可信原摘要可对照，不能证明真实性。\n\n来源账号（未核实）：").append(display(account))
            .append("\n来源范围（未核实）：").append(display(scope)).append("\n");
        if(state.containsKey("workspace")){
            Map<String,Object> workspace=object(state.get("workspace"),"工作台来源");
            if(!workspace.isEmpty()){
                String mode=string(workspace.get("mode"),"工作台模式");
                summary.append("文件记载工作台：").append("public".equals(mode)?"公开":"private".equals(mode)?"私有":"不支持的模式").append(" · ");
                summary.append(safeOrigin(workspace.get("origin"))).append("\n");
                if(!account.equals(workspace.get("account_id"))||!scope.equals(workspace.get("scope_id")))summary.append("警告：文件来源标识不一致，本页不修正、不授权。\n");
            }else summary.append("工作台来源：空对象，未绑定\n");
        }else summary.append("工作台来源：未提供\n");
        summary.append("\n实体 ").append(entities.size()).append(" 项（仅浏览本机正文）\n草稿 ").append(drafts.size()).append(" 个原始槽（包括空文本）\n冲突 ").append(conflicts.size()).append(" 份\n主队列 ").append(operations.size())
            .append(" 项：queued ").append(queued).append("、frozen ").append(frozen).append("、conflict ").append(conflicted).append("、不支持的状态 ").append(unsupported)
            .append("\n队列仅计数，未检查服务器结果，未执行或授权重试。\n");
        for(String field:new String[]{"sync_stage","note_labels_v3","todo_features_v1"}){
            if(!state.containsKey(field))summary.append(field).append("：未提供，不能视为 0 项\n");
            else{Map<String,Object> section=object(state.get(field),"附加域");summary.append(field).append("：对象存在（").append(section.size()).append(" 个顶层字段），内容及队列未解释\n");}
        }
        int unknown=0;Set<String> known=new HashSet<>();Collections.addAll(known,"schema","account_id","scope_id","entities","drafts","conflicts","operations","ui","manifest","status","workspace","sync_stage","note_labels_v3","todo_features_v1");
        for(String key:state.keySet())if(!known.contains(key))unknown++;
        inspectModules(root, entries, summary);
        summary.append("未解释的 state 字段：").append(unknown).append("；未知嵌套字段不在预览中展开。\n上传许可、重试许可、确认期限及凭据不会继承；不显示原始请求或请求头。\n").append(NICE_END);
        return new NativeBackupInspection(summary.toString(),digest,entries,entities.size(),drafts.size(),conflicts.size(),operations.size());
    }
    /** Display-only allowlist. Provenance is file text, never a verified identity or permission. */
    private static void inspectModules(Map<String,Object> root, List<Entry> output, StringBuilder summary) throws IOException {
        if (!root.containsKey("independent_modules")) {
            summary.append("\n独立模块：旧版或核心单独备份未包含；不能据此判断手机是否有资料。\n"); return;
        }
        Map<String,Object> modules = object(root.get("independent_modules"), "独立模块");
        if (!"haoduoyu-native-module-copies".equals(modules.get("format"))) throw invalid("独立模块格式不支持");
        version(modules.get("version"), "独立模块版本");
        stamp(modules.get("capture_started_at")); stamp(modules.get("capture_completed_at"));
        summary.append("\n独立模块 v1：逐库冻结，只读归档；下列来源与时间均为文件记载，未认证。\n");
        String[] keys = {"review", "ai_reports", "reminders", "diagnosis"};
        String[] names = {"复盘", "AI 日报", "提醒", "诊断"};
        for (int m = 0; m < keys.length; m++) {
            interrupted(); Map<String,Object> section = object(modules.get(keys[m]), "独立模块分区");
            String status = string(section.get("status"), "模块保存状态");
            List<Object> entries = array(section.get("entries"), "模块副本集合");
            stamp(section.get("captured_at"));
            if (!"absent".equals(status) && !"present".equals(status) || "absent".equals(status) && !entries.isEmpty())
                throw invalid("模块缺失与空集合状态不一致");
            summary.append(names[m]).append("：").append("absent".equals(status) ? "冻结时没有已提交的本机资料库" : "已包含 " + entries.size() + " 组副本").append("\n");
            Set<String> identities = new HashSet<>();
            for (Object raw : entries) {
                Map<String,Object> entry = object(raw, "模块副本"); String identity = string(entry.get("identity"), "模块副本标识");
                if (!identities.add(identity)) throw invalid("模块副本标识重复");
                if (!(entry.get("saved_at") instanceof NumberToken) || !((NumberToken)entry.get("saved_at")).literal.matches("0|[1-9][0-9]*"))
                    throw invalid("模块保存时间类型无效");
                object(entry.get("provenance"), "模块来源元数据");
                Map<String,Object> data = object(entry.get("data"), "模块资料");
                String prefix = names[m] + " · " + display(identity);
                if ("review".equals(keys[m])) {
                    for (String collection : new String[]{"articles", "snapshots", "reports", "playbooks", "benchmarkAccounts", "benchmarkArticles", "notes", "accountHealth"})
                        moduleRows(output, prefix + " · " + collection, array(data.get(collection), "复盘集合"),
                                new String[]{"title", "summary", "content", "body", "notes", "summary_md", "content_md", "changelog_md", "body_md"});
                } else if ("diagnosis".equals(keys[m])) {
                    moduleRows(output, prefix + " · 当前记录", array(data.get("items"), "诊断当前记录"), new String[]{"report_markdown"});
                    List<Object> revisions = array(data.get("revisions"), "诊断历史修订"); int ordinal = 0;
                    for (Object revision : revisions) {
                        Map<String,Object> saved = object(revision, "诊断修订");
                        moduleText(output, prefix + " · 历史修订 " + (++ordinal), object(saved.get("data"), "诊断修订正文"), new String[]{"report_markdown"});
                    }
                } else moduleRows(output, prefix, array(data.get("items"), "模块条目"),
                        "ai_reports".equals(keys[m]) ? new String[]{"content"} : new String[]{"summary"});
            }
        }
        summary.append("模块仅投影已知正文，不执行来源、队列或通知。未知字段与完整原文留在整份文件；这不是活动数据库恢复验证。\n");
    }
    private static void stamp(Object raw) throws IOException {
        String value = string(raw, "模块冻结时间");
        if (value.length() > 64) throw invalid("模块冻结时间无效");
        try { Instant.parse(value); } catch (RuntimeException invalid) { throw invalid("模块冻结时间无效"); }
    }
    private static void moduleRows(List<Entry> output, String prefix, List<Object> rows, String[] fields) throws IOException {
        int ordinal = 0;
        for (Object row : rows) moduleText(output, prefix + " · 条目 " + (++ordinal), object(row, "模块条目"), fields);
    }
    private static void moduleText(List<Entry> output, String prefix, Map<String,Object> row, String[] fields) throws IOException {
        interrupted(); boolean added = false;
        for (String field : fields) if (row.get(field) instanceof String) {
            if (output.size() >= MAX_ENTRIES) throw invalid("可查看正文项目超过安全上限");
            output.add(new Entry("模块正文", prefix + " · " + field, "独立模块文件记载的原正文；未认证来源、不恢复、不上传。\n仅此字段，其他原字段保留在整份归档中。", (String)row.get(field))); added = true;
        }
        if (!added) {
            if (output.size() >= MAX_ENTRIES) throw invalid("可查看正文项目超过安全上限");
            output.add(new Entry("模块正文", prefix, "没有本页支持的文本字段；不等于原记录为空。完整字段仍在整份归档中。", null));
        }
    }
    private static final String NICE_END="这里只是可读性检查，不是完整回导验证。";
    private static void addRow(List<Entry> entries,String kind,String prefix,Map<String,Object> row)throws IOException{
        Object source=row.get("source");String field;
        if(!(source instanceof String)){entries.add(new Entry(kind,prefix+" · 类型未提供","缺少可识别的原生记录类型；未显示任意原始字段，不能视为无正文。",null));return;}
        switch((String)source){case "todo":case "unscheduled_todo":case "note_entry":case "legacy_daily_note":field="text";break;case "memo_note":field="body";break;case "memo_group":field="title";break;default:entries.add(new Entry(kind,prefix+" · 不支持的记录类型","记录存在，但本页不支持其正文结构；未知字段仅留在原文件。",null));return;}
        Object value=row.get(field);
        if(!row.containsKey(field)||value==null){entries.add(new Entry(kind,prefix+" · "+source,"正文 "+(row.containsKey(field)?"显式为 null":"字段缺失")+"，不能视为空文本。",null));return;}
        String body=string(value,"记录正文");String detail="文件记载类型："+source+"\n"+(body.isEmpty()?"正文是明确空文本。":"以下为选中版本的完整正文。")+"\n正文可能含私人信息，复制时请注意。";
        if("memo_note".equals(source)){
            if(row.get("title") instanceof String)detail+="\n标题预览："+display((String)row.get("title"));
            else detail+="\n标题未提供或类型不支持。";
        }
        entries.add(new Entry(kind,prefix+" · "+source,detail,body));
    }
    private static String rowName(String field){switch(field){case "local":return "本机版本";case "baseline":return "历史基线";case "remote":return "保留的远端版本";case "transition_target_local":return "迁移目标本机版本";default:return "迁移目标远端版本";}}
    private static String safeOrigin(Object value){
        if(!(value instanceof String))return "来源地址缺失或类型不支持";
        try{java.net.URI uri=new java.net.URI((String)value);if(!"https".equalsIgnoreCase(uri.getScheme())||uri.getHost()==null||uri.getRawUserInfo()!=null||uri.getRawQuery()!=null||uri.getRawFragment()!=null||uri.getRawPath()!=null&&!uri.getRawPath().isEmpty()&&!"/".equals(uri.getRawPath()))return "来源地址不支持，未显示";return "https://"+display(uri.getHost())+(uri.getPort()==-1?"":":"+uri.getPort());}
        catch(Exception invalid){return "来源地址不支持，未显示";}
    }
    private static String display(String value){if(value.isEmpty())return "（明确空值）";StringBuilder out=new StringBuilder();int i=0,n=0;while(i<value.length()&&n++<120){int cp=value.codePointAt(i);i+=Character.charCount(cp);out.appendCodePoint(Character.isISOControl(cp)||Character.getType(cp)==Character.FORMAT?' ':cp);}if(i<value.length())out.append("…（标识已缩短）");return out.toString();}
    private static boolean sensitiveKey(String key){String n=key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");return n.contains("password")||n.contains("passwd")||n.contains("passphrase")||n.equals("authentication")||n.equals("auth")||n.contains("cookie")||n.contains("csrf")||n.contains("xsrf")||n.contains("credential")||n.contains("secret")||n.contains("authorization")||n.contains("token")||n.contains("apikey")||n.contains("privatekey")||n.contains("session");}
    @SuppressWarnings("unchecked") private static Map<String,Object> object(Object value,String name)throws IOException{if(!(value instanceof Map))throw invalid(name+"缺失或不是对象");return(Map<String,Object>)value;}
    @SuppressWarnings("unchecked") private static List<Object> array(Object value,String name)throws IOException{if(!(value instanceof List))throw invalid(name+"缺失或不是数组");return(List<Object>)value;}
    private static String string(Object value,String name)throws IOException{if(!(value instanceof String))throw invalid(name+"缺失或不是字符串");return(String)value;}
    private static void version(Object value,String name)throws IOException{if(!(value instanceof NumberToken)||!"1".equals(((NumberToken)value).literal))throw invalid(name+"不支持，必须是整数 1");}
    static String sha256(byte[] bytes)throws IOException{try{byte[] hash=MessageDigest.getInstance("SHA-256").digest(bytes);StringBuilder out=new StringBuilder(64);for(byte b:hash)out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}catch(java.security.NoSuchAlgorithmException impossible){throw invalid("设备不支持 SHA-256");}}
    public static final class InspectionException extends IOException { private InspectionException(String message){super(message);} }
    private static InspectionException invalid(String reason){return new InspectionException(reason+"；未恢复、未上传，原文件与本机仓库未改变");}
    private static void interrupted()throws IOException{if(Thread.currentThread().isInterrupted())throw invalid("检查已取消");}
    private static final class NumberToken{final String literal;NumberToken(String value){literal=value;}}
    /** RFC 8259 grammar, without JSONObject's lenient literals, coercion or lossy numeric parser. */
    private static final class Parser {
        final java.io.Reader reader;int look=-2,nodes,textChars,steps;
        Parser(java.io.Reader reader){this.reader=reader;}
        int peek()throws IOException{if(look==-2)look=reader.read();return look;}
        int next()throws IOException{int value=peek();look=-2;if((++steps&8191)==0)interrupted();return value;}
        Object parse()throws IOException{Object value=value(0);white();if(peek()!=-1)throw invalid("JSON 后有多余内容");return value;}
        void white()throws IOException{int c;while((c=peek())==' '||c=='\t'||c=='\r'||c=='\n')next();}
        Object value(int depth)throws IOException{
            interrupted();if(depth>MAX_DEPTH||++nodes>MAX_NODES)throw invalid("JSON 深度或节点数量超过安全上限");white();int c=peek();if(c==-1)throw invalid("JSON 已截断");
            if(c=='{'){next();Map<String,Object> out=new LinkedHashMap<>();white();if(take('}'))return out;while(true){white();if(peek()!='"')throw invalid("JSON 对象字段名无效");String key=string();if(out.containsKey(key))throw invalid("JSON 含重复字段");white();expect(':');if(out.size()>=MAX_ITEMS)throw invalid("JSON 对象字段数量超过 10000");out.put(key,value(depth+1));white();if(take('}'))return out;expect(',');}}
            if(c=='['){next();List<Object> out=new ArrayList<>();white();if(take(']'))return out;while(true){if(out.size()>=MAX_ITEMS)throw invalid("JSON 数组数量超过 10000");out.add(value(depth+1));white();if(take(']'))return out;expect(',');}}
            if(c=='"')return string();if(c=='t'){literal("true");return Boolean.TRUE;}if(c=='f'){literal("false");return Boolean.FALSE;}if(c=='n'){literal("null");return null;}
            if(c=='-'||c>='0'&&c<='9')return number();throw invalid("JSON 值无效");
        }
        boolean take(char c)throws IOException{if(peek()==c){next();return true;}return false;}
        void expect(char c)throws IOException{if(!take(c))throw invalid("JSON 结构无效或已截断");}
        void literal(String word)throws IOException{for(int i=0;i<word.length();i++)if(next()!=word.charAt(i))throw invalid("JSON 字面值无效");}
        Object number()throws IOException{
            StringBuilder out=new StringBuilder();if(take('-'))out.append('-');
            if(take('0'))out.append('0');else{if(peek()<'1'||peek()>'9')throw invalid("JSON 数字无效");digits(out);}
            if(take('.')){out.append('.');if(!digit())throw invalid("JSON 小数无效");digits(out);}
            int c=peek();if(c=='e'||c=='E'){out.append((char)next());c=peek();if(c=='+'||c=='-')out.append((char)next());if(!digit())throw invalid("JSON 指数无效");digits(out);}
            return new NumberToken(out.toString());
        }
        void digits(StringBuilder out)throws IOException{while(digit()){if(out.length()>=1024)throw invalid("JSON 数字长度超过安全上限");out.append((char)next());}}
        boolean digit()throws IOException{return peek()>='0'&&peek()<='9';}
        String string()throws IOException{
            expect('"');StringBuilder out=new StringBuilder();boolean closed=false;
            while(peek()!=-1){
                char c=(char)next();if(c=='"'){closed=true;break;}if(c<' ')throw invalid("JSON 字符串含未转义控制字符");
                if(c=='\\'){if(peek()==-1)throw invalid("JSON 转义已截断");char e=(char)next();switch(e){case '"':case '\\':case '/':c=e;break;case 'b':c='\b';break;case 'f':c='\f';break;case 'n':c='\n';break;case 'r':c='\r';break;case 't':c='\t';break;case 'u':int hex=0;for(int k=0;k<4;k++){int h=next();int digit=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;if(digit<0)throw invalid("Unicode 转义无效或已截断");hex=(hex<<4)|digit;}c=(char)hex;break;default:throw invalid("JSON 转义无效");}}
                if(out.length()>=MAX_STRING_CHARS||++textChars>MAX_TEXT_CHARS)throw invalid("单文本超过 1 Mi 字符或累计文本超过 4 Mi 字符的显示安全上限");
                out.append(c);
            }
            if(!closed)throw invalid("JSON 字符串已截断");for(int i=0;i<out.length();i++){char c=out.charAt(i);if(Character.isHighSurrogate(c)){if(++i==out.length()||!Character.isLowSurrogate(out.charAt(i)))throw invalid("Unicode 代理对不完整");}else if(Character.isLowSurrogate(c))throw invalid("Unicode 代理对不完整");}
            return out.toString();
        }
    }
}

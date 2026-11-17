package xyz.haoduoyu.personal.modules;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.JsonUtil;
import xyz.haoduoyu.personal.offline.NativeBackupArchive;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;

/** A detached, non-executable projection of an already-retained archive.
 * No runtime, active database, identity, network, notifications, or import APIs. */
public final class RecoveredModulesCatalog {
    public static final int MAX_RECORDS=50000, MAX_TEXT_CHARS=32*1024*1024;
    public final String archiveId, fingerprint, exportedAt, summary;
    public final List<Group> groups;
    public final int recordCount;
    public static final class Part {
        public final String name, text;
        public final boolean copyable;
        private Part(String name,String text,boolean copyable){this.name=name;this.text=text;this.copyable=copyable;}
    }
    public static final class Record {
        public final String title, date;
        public final List<Part> parts;
        private Record(String title,String date,List<Part> parts){this.title=title;this.date=date;this.parts=Collections.unmodifiableList(parts);}
    }
    public static final class Group {
        public final String name;
        public final List<Record> records;
        private Group(String name,List<Record> records){this.name=name;this.records=Collections.unmodifiableList(records);}
    }
    private RecoveredModulesCatalog(NativeBackupArchive source,List<Group> groups,String summary,int count){
        archiveId=source.id();fingerprint=source.sourceSha256();exportedAt=source.statistics().exportedAt();
        this.groups=Collections.unmodifiableList(groups);this.summary=summary;recordCount=count;
    }
    public static RecoveredModulesCatalog read(File directory,String id)throws Exception {
        NativeBackupArchive source=NativeBackupArchiveStore.read(directory,id);
        byte[] bytes=NativeBackupArchiveStore.readOriginal(directory,id); // Strict JSON grammar + all duplicate keys + hash/length are verified by the archive store.
        if(!source.sourceSha256().equals(hash(bytes)))throw invalid("读取期间备份发生变化");
        String original=new String(bytes,StandardCharsets.UTF_8);
        if(!source.statistics().hasCore())return readSelected(source,original);
        String moduleText=NumericGuard.extract(original,"independent_modules");
        if(moduleText==null)throw invalid("该备份未包含独立模块，请使用核心记录只读检查");
        // Never parse the unrelated core JSON using Android's lossy numeric parser.
        JSONObject modules=new JSONObject(moduleText);
        if(!ModuleBackupSnapshot.FORMAT.equals(modules.opt("format"))||integer(modules.opt("version"),1)!=1)throw invalid("模块备份版本不支持");
        stamp(modules.opt("capture_started_at"));stamp(modules.opt("capture_completed_at"));
        Builder b=new Builder();StringBuilder summary=new StringBuilder();
        JSONArray reviews=entries(modules,"review","复盘",summary);
        for(int i=0;i<reviews.length();i++){
            JSONObject entry=entry(reviews,i);String account=entry.getString("identity");
            JSONObject data=ContentReviewLocalStore.validate(entry.getJSONObject("data"),account);
            String[] names={"文章","数据快照","复盘报告","创作手册","对标账号","对标文章","观察笔记","账号健康"};
            for(int j=0;j<ContentReviewLocalStore.KEYS.length;j++)b.group("复盘 · "+display(account)+" · "+names[j],data.getJSONArray(ContentReviewLocalStore.KEYS[j]));
        }
        JSONArray reports=entries(modules,"ai_reports","AI 日报",summary);
        if(reports.length()>1)throw invalid("AI 日报副本集合不唯一");
        if(reports.length()==1){JSONObject e=entry(reports,0);if(!"ai_reports".equals(e.getString("identity")))throw invalid("AI 日报副本标识不匹配");
            b.group("AI 日报 · 全部已保存汇报",AiDailyPresentation.validateReports(ModuleData.complete(e.getJSONObject("data"))).getJSONArray("items"));}
        JSONArray reminders=entries(modules,"reminders","提醒",summary);
        for(int i=0;i<reminders.length();i++){
            JSONObject e=entry(reminders,i);String day=e.getString("identity");RemindersReader.requireDay(day);
            ModuleData data=ModuleData.complete(e.getJSONObject("data"));ReminderPresentation.cards(data,day);b.group("提醒 · "+day,data.payload.getJSONArray("items"));
        }
        JSONArray diagnoses=entries(modules,"diagnosis","诊断",summary);Set<String> scopes=new HashSet<>();
        for(int i=0;i<diagnoses.length();i++){
            JSONObject e=entry(diagnoses,i);String scope=e.getString("identity");if(!scope.matches("[a-f0-9]{64}")||!scopes.add(scope))throw invalid("诊断来源无效");
            JSONObject d=e.getJSONObject("data");JSONArray current=DiagnosisReader.validate(DiagnosisReader.envelope(d.getJSONArray("items"))).getJSONArray("items");
            JSONArray revisions=d.getJSONArray("revisions"),historic=new JSONArray();Set<String> ids=new HashSet<>(),hashes=new HashSet<>();
            for(int j=0;j<current.length();j++)ids.add(current.getJSONObject(j).getString("id"));
            for(int j=0;j<revisions.length();j++){
                interrupted();JSONObject revision=revisions.getJSONObject(j),row=DiagnosisReader.validateRow(revision.getJSONObject("data"));
                String run=revision.getString("run_id"),sum=revision.getString("sha256");
                if(!ids.contains(run)||!run.equals(row.getString("id"))||!sum.equals(JsonUtil.sha256(row))||!hashes.add(run+":"+sum))throw invalid("诊断历史修订或关联无法核验");
                integer(revision.opt("imported_at"),Long.MAX_VALUE);historic.put(row);
            }
            for(int j=0;j<current.length();j++){JSONObject row=current.getJSONObject(j);if(!hashes.contains(row.getString("id")+":"+JsonUtil.sha256(row)))throw invalid("诊断当前记录缺少对应历史版本");}
            b.group("诊断 · 来源 "+(i+1)+" · 当前记录",current);b.group("诊断 · 来源 "+(i+1)+" · 历史版本",historic);
        }
        JSONObject diagnosis=modules.getJSONObject("diagnosis");
        if("present".equals(diagnosis.getString("status"))){String selected=diagnosis.getString("selected_scope");if(scopes.isEmpty()?!selected.isEmpty():!scopes.contains(selected))throw invalid("诊断来源选择无法核验");}
        return new RecoveredModulesCatalog(source,b.groups,summary.toString(),b.records);
    }
    private static RecoveredModulesCatalog readSelected(NativeBackupArchive source,String original)throws Exception{
        if(!SelectedModuleBackup.FORMAT.equals(source.statistics().format()))throw invalid("所选模块备份格式不支持");
        String sectionText=NumericGuard.extract(original,"module_copy"),coverageText=NumericGuard.extract(original,"coverage");
        if(sectionText==null||coverageText==null)throw invalid("所选范围或完整单元缺失");
        // Parse only the guarded selected subtrees. Unknown root numeric lexemes remain raw bytes.
        JSONObject section=new JSONObject(sectionText),coverage=new JSONObject(coverageText);
        SelectedModuleBackup.validate(new JSONObject().put("format",SelectedModuleBackup.FORMAT).put("version",1)
                .put("exported_at",source.statistics().exportedAt()).put("coverage",coverage).put("module_copy",section));
        String module=coverage.getString("module"),identity=coverage.getString("identity");
        JSONObject data=section.getJSONArray("entries").getJSONObject(0).getJSONObject("data");
        Builder b=new Builder();
        switch(module){
            case "review":
                String[] names={"文章","数据快照","复盘报告","创作手册","对标账号","对标文章","观察笔记","账号健康"};
                for(int i=0;i<ContentReviewLocalStore.KEYS.length;i++)b.group("复盘 · "+display(identity)+" · "+names[i],data.getJSONArray(ContentReviewLocalStore.KEYS[i]));
                break;
            case "ai_reports":b.group("AI 日报 · 全部已保存汇报",data.getJSONArray("items"));break;
            case "reminders":b.group("提醒 · "+identity,data.getJSONArray("items"));break;
            case "diagnosis":
                JSONArray historic=new JSONArray(),revisions=data.getJSONArray("revisions");
                for(int i=0;i<revisions.length();i++){interrupted();historic.put(revisions.getJSONObject(i).getJSONObject("data"));}
                b.group("诊断 · 所选来源 · 当前记录",data.getJSONArray("items"));b.group("诊断 · 所选来源 · 历史版本",historic);break;
            default:throw invalid("所选模块不支持");
        }
        String summary=source.statistics().coverageSummary()+"\n所选单元完整结构已核验；不认证来源或授权。";
        if("diagnosis".equals(module))summary+="\n文件记载当时选中的来源"+(section.getBoolean("selected_scope_included")?"在本文件内。":"未包含在本文件内，选择标记仅作历史记录。");
        return new RecoveredModulesCatalog(source,b.groups,summary,b.records);
    }
    private static JSONArray entries(JSONObject modules,String key,String name,StringBuilder summary)throws Exception{
        interrupted();JSONObject section=modules.getJSONObject(key);stamp(section.opt("captured_at"));
        String status=section.getString("status");JSONArray entries=section.getJSONArray("entries");
        if(!status.equals("present")&&!status.equals("absent")||status.equals("absent")&&entries.length()!=0)throw invalid("模块覆盖状态无法核验");
        Set<String> identities=new HashSet<>();for(int i=0;i<entries.length();i++){JSONObject e=entry(entries,i);if(!identities.add(e.getString("identity")))throw invalid("模块来源重复");}
        summary.append(name).append("：").append(status.equals("absent")?"未保存":entries.length()+" 组").append("；");return entries;
    }
    private static JSONObject entry(JSONArray entries,int i)throws Exception{
        JSONObject e=entries.getJSONObject(i);if(!(e.opt("identity") instanceof String)||!(e.opt("data") instanceof JSONObject)||!(e.opt("provenance") instanceof JSONObject))throw invalid("模块副本结构不完整");
        integer(e.opt("saved_at"),Long.MAX_VALUE);return e;
    }
    private static long integer(Object value,long max)throws IOException{
        if(!(value instanceof Integer)&&!(value instanceof Long))throw invalid("备份整数类型不支持");long n=((Number)value).longValue();if(n<0||n>max)throw invalid("备份整数超出范围");return n;
    }
    private static void stamp(Object value)throws IOException{if(!(value instanceof String)||((String)value).length()>64)throw invalid("冻结时间类型无效");try{Instant.parse((String)value);}catch(RuntimeException bad){throw invalid("冻结时间无效");}}
    private static final String[] FIELDS={"id","account","title","name","author","date","beijing_date","note_date","snapshot_date","created_at","updated_at","published_at","published_on","summary","content","body","notes","summary_md","content_md","changelog_md","body_md","structure_notes_md","report_markdown","platform","topic","topic_focus","news_hook","judgement","action","platform_notice","status","stage","mode","model","error_code","error_message","content_hash","version","instruction_version","reads","impressions","fan_impressions","fan_reads","ctr","avg_read_seconds","completion_rate","likes","comments","reposts","shares","favorites","revenue","fans","word_count","image_count","age_hours","elapsed_ms","provider_calls","collected_on","observed_on","since_date","resume_on","kind","url","profile_url","source_chat","sample_title","sample_url","posting_cadence","is_featured_author"};
    private static final Set<String> NESTED=new HashSet<>(Arrays.asList("verdict","rules","findings","verdicts","metrics","traffic_sources","completion_curve","audience","tags","related_rule_ids","id","title","name","section","text","body","status","evidence","evidence_note","trials","check","type","value","metric","with_median","without_median","n_with","n_without","sample_count","sample_ids","rule_id","judgement","recommendation","reason","date","support_ids","counter_ids","verified","overturned","high_threshold","low_threshold","method","readsMedian","ctrMedian","avgReadSeconds","completion","keep_topic","drop_topic"));
    private static final class Builder {
        final List<Group> groups=new ArrayList<>();int records,textChars;
        void group(String name,JSONArray items)throws Exception{
            if(groups.size()>=10000)throw invalid("分组超过浏览安全上限");List<Record> rows=new ArrayList<>();
            for(int i=0;i<items.length();i++){
                interrupted();if(++records>MAX_RECORDS)throw invalid("记录超过五万条浏览上限");JSONObject row=items.getJSONObject(i);List<Part> parts=new ArrayList<>();
                for(String key:FIELDS)if(row.has(key))scalar(parts,key,row.opt(key));
                for(String key:new String[]{"rules","findings","verdicts","metrics","traffic_sources","completion_curve","audience","tags","related_rule_ids","title_patterns"})if(row.has(key))nested(parts,key,row.opt(key),0);
                String title=first(row,"title","name","author","id");String date=first(row,"beijing_date","date","note_date","snapshot_date","created_at","published_at");
                rows.add(new Record(title.isEmpty()?"条目 "+(i+1):display(title),display(date),parts));
            }
            groups.add(new Group(name,rows));
        }
        void scalar(List<Part> parts,String name,Object value)throws IOException{
            boolean copyable=value!=null&&value!=JSONObject.NULL;
            if(!copyable)value="（JSON null 空值，不是文本；不提供原文复制）";
            if(!(value instanceof String)&&!(value instanceof Number)&&!(value instanceof Boolean))throw invalid("已知字段类型无法完整浏览");
            if(value instanceof Number){double number=((Number)value).doubleValue();if(Double.isNaN(number)||Double.isInfinite(number)||Math.abs(number)>9007199254740991d)throw invalid("数值超过无损浏览范围");}
            String text=value.toString();if(text.length()>MAX_TEXT_CHARS-textChars)throw invalid("正文超过32Mi字符浏览预算");textChars+=text.length();
            if(parts.size()>=10000)throw invalid("单记录字段超过浏览上限");parts.add(new Part(name,text,copyable));
        }
        void nested(List<Part> parts,String path,Object value,int depth)throws Exception{
            interrupted();if(depth>8)throw invalid("已知结构超过浏览层级上限");
            if(value instanceof JSONObject){JSONObject object=(JSONObject)value;for(String key:JsonUtil.keys(object))if(NESTED.contains(key)||"verdicts".equals(path)&&key.matches("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}"))nested(parts,path+" / "+key,object.opt(key),depth+1);}
            else if(value instanceof JSONArray){JSONArray array=(JSONArray)value;for(int i=0;i<array.length();i++)nested(parts,path+" ["+(i+1)+"]",array.opt(i),depth+1);}
            else scalar(parts,path,value);
        }
    }
    /** The archive scanner has already verified grammar and duplicates. This second bounded
     * walk prevents Android JSONObject from silently rounding numeric module values before
     * validation/display. Unknown core/root numbers remain only in the immutable original file. */
    private static final class NumericGuard {
        final String text,target;int at,steps,begin=-1,end=-1;
        NumericGuard(String text,String target){this.text=text;this.target=target;}
        static String extract(String text,String target)throws Exception{NumericGuard guard=new NumericGuard(text,target);guard.value(0,false);return guard.begin<0?null:text.substring(guard.begin,guard.end);}
        void white(){while(at<text.length()&&Character.isWhitespace(text.charAt(at)))at++;}
        int string()throws IOException{int start=at++;while(at<text.length()){char c=text.charAt(at++);if(c=='"')return start;if(c=='\\')at++;if((++steps&8191)==0)interrupted();}throw invalid("字符串未闭合");}
        void value(int depth,boolean module)throws Exception{
            interrupted();white();if(depth>64||at>=text.length())throw invalid("数值核验结构无效");char c=text.charAt(at);
            if(c=='{'){at++;white();if(text.charAt(at)=='}'){at++;return;}while(true){white();int keyStart=string();String key=depth==0?new JSONArray("["+text.substring(keyStart,at)+"]").getString(0):"";white();at++;white();boolean selected=depth==0&&target.equals(key);if(selected)begin=at;value(depth+1,module||selected);if(selected)end=at;white();char stop=text.charAt(at++);if(stop=='}')return;}}
            if(c=='['){at++;white();if(text.charAt(at)==']'){at++;return;}while(true){value(depth+1,module);white();if(text.charAt(at++)==']')return;}}
            if(c=='"'){string();return;}
            int start=at;while(at<text.length()&&",]} \t\r\n".indexOf(text.charAt(at))<0){at++;if((++steps&8191)==0)interrupted();}
            if(module&&(c=='-'||c>='0'&&c<='9')){
                if(at-start>128)throw invalid("模块数字过长，不能无损浏览");String token=text.substring(start,at);
                try{double parsed=Double.parseDouble(token);if(!Double.isFinite(parsed)||Math.abs(parsed)>9007199254740991d||new java.math.BigDecimal(token).compareTo(new java.math.BigDecimal(Double.toString(parsed)))!=0)throw invalid("模块数字无法无损浏览");}
                catch(NumberFormatException unsupported){throw invalid("模块数字无法无损浏览");}
            }
        }
    }
    private static String first(JSONObject object,String... keys){for(String key:keys)if(object.opt(key) instanceof String&&!object.optString(key).isEmpty())return object.optString(key);return "";}
    private static String display(String value){StringBuilder out=new StringBuilder();int at=0,count=0;while(at<value.length()&&count++<100){int cp=value.codePointAt(at);at+=Character.charCount(cp);out.appendCodePoint(Character.isISOControl(cp)||Character.getType(cp)==Character.FORMAT?' ':cp);}if(at<value.length())out.append('…');return out.toString();}
    private static String hash(byte[] bytes)throws Exception{StringBuilder out=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(bytes))out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}
    private static IOException invalid(String text){return new IOException(text+"；原始归档仍保留，未恢复到当前资料库");}
    private static void interrupted()throws IOException{if(Thread.currentThread().isInterrupted())throw invalid("读取已取消");}
}

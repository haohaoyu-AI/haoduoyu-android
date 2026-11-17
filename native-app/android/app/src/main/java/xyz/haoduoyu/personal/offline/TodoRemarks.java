package xyz.haoduoyu.personal.offline;

import org.json.JSONObject;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Local-only sidecar. Remote todo rows and their versions are deliberately not extended. */
public final class TodoRemarks {
    public static final String SECTION = "todo_remarks";
    public static final int MAX_LENGTH = 4000;
    private static final long MAX_VERSION = 9007199254740991L;
    private TodoRemarks() { }

    public static final class Saved {
        public final long version;
        public final boolean consumedDraft;
        Saved(long value, boolean consumed) { version = value; consumedDraft = consumed; }
    }

    /** A frozen intent also identifies its exact recoverable editor revision. */
    public static final class Draft {
        public final String key, date, account, scope, text, token;
        public final long version;
        public Draft(String key, String date, String account, String scope, long version, String text) {
            this(key, date, account, scope, version, text, UUID.randomUUID().toString());
        }
        private Draft(String key, String date, String account, String scope, long version, String text, String token) {
            target(key, date); uuid(token); version(version, true);
            if (account == null || scope == null || text == null) throw invalid();
            this.key=key; this.date=date; this.account=account; this.scope=scope;
            this.version=version; this.text=text; this.token=token;
        }
        public String slot() { return "todo-remark:" + key + "@" + date; }
        public Draft withText(String value) { return new Draft(key,date,account,scope,version,value); }
        public Draft rebase(long value) { return new Draft(key,date,account,scope,value,text); }
        /** ASCII encoding preserves even rejected/unpaired UTF-16 input in drafts and backups. */
        public String encode() throws Exception {
            StringBuilder units = new StringBuilder(text.length()*4);
            for (int i=0;i<text.length();i++) {
                String hex=Integer.toHexString(text.charAt(i));
                for(int pad=hex.length();pad<4;pad++)units.append('0');
                units.append(hex);
            }
            return new JSONObject().put("kind","native-todo-remark-draft-v1").put("key",key).put("date",date)
                    .put("account",account).put("scope",scope).put("version",version).put("token",token)
                    .put("text_utf16",units.toString()).toString();
        }
        public static Draft decode(String raw) throws Exception {
            JSONObject row=new JSONObject(raw);
            if (!"native-todo-remark-draft-v1".equals(row.opt("kind"))
                    || !(row.opt("key") instanceof String) || !(row.opt("date") instanceof String)
                    || !(row.opt("account") instanceof String) || !(row.opt("scope") instanceof String)
                    || !(row.opt("text_utf16") instanceof String) || !(row.opt("token") instanceof String)) throw invalid();
            long v=integer(row.opt("version"),true);
            String hex=row.getString("text_utf16");
            if (hex.length()%4!=0 || !hex.matches("[0-9a-f]*")) throw invalid();
            StringBuilder text=new StringBuilder(hex.length()/4);
            for(int i=0;i<hex.length();i+=4)text.append((char)Integer.parseInt(hex.substring(i,i+4),16));
            return new Draft(row.getString("key"),row.getString("date"),row.getString("account"),row.getString("scope"),v,text.toString(),row.getString("token"));
        }
    }

    public static JSONObject read(JSONObject features, String key, String date) throws Exception {
        target(key,date);
        JSONObject rows=features.optJSONObject(SECTION);
        if(features.has(SECTION) && rows==null || rows!=null && rows.length()>10000)throw invalid();
        String entryKey=mapKey(key,date);
        JSONObject row=rows==null?null:rows.optJSONObject(entryKey);
        if(row!=null)validateRow(entryKey,row);
        else if(rows!=null && rows.has(entryKey))throw invalid();
        return row==null?new JSONObject().put("key",key).put("date",date).put("text","").put("version",0):JsonUtil.copy(row);
    }

    static long saveIn(JSONObject features, Draft draft) throws Exception {
        JSONObject previous=read(features,draft.key,draft.date);
        long current=previous.getLong("version");
        if (draft.token.equals(previous.optString("last_token"))) {
            if (!draft.text.equals(previous.getString("text")) || draft.version!=previous.getLong("previous_version")) throw invalid();
            return current;
        }
        if (current!=draft.version) throw new IllegalStateException("本机备注已在其他窗口更新；这份草稿已保留，请先复制保留并核对当前备注");
        if (draft.text.equals(previous.getString("text"))) return current;
        if (current>=MAX_VERSION) throw new IllegalStateException("本机备注版本已达安全上限，输入已保留");
        JSONObject rows=features.optJSONObject(SECTION);
        if(rows==null){rows=new JSONObject();features.put(SECTION,rows);}
        if(!rows.has(mapKey(draft.key,draft.date)) && rows.length()>=10000)
            throw new IllegalStateException("本机备注已达安全容量，输入已保留");
        long next=current+1;
        rows.put(mapKey(draft.key,draft.date),new JSONObject().put("key",draft.key).put("date",draft.date)
                .put("text",draft.text).put("version",next).put("previous_version",current)
                .put("last_token",draft.token).put("updated_at",Instant.now().toString()));
        return next;
    }

    static void requireLiveTarget(JSONObject state, Draft draft) throws Exception {
        if (!draft.account.equals(state.opt("account_id")) || !draft.scope.equals(state.opt("scope_id")))
            throw new IllegalStateException("工作台身份或范围已变化，备注草稿保留，未改写其他资料");
        JSONObject entry=state.getJSONObject("entities").optJSONObject(draft.key);
        JSONObject row=entry==null?null:entry.optJSONObject("local");
        if (row==null || !"todo".equals(row.opt("source")) || !draft.key.equals(row.opt("entity_id"))
                || !draft.date.equals(row.opt("date")) || entry.has("transition_archive_source")
                || !row.isNull("deleted_at") && !row.optString("deleted_at").isEmpty() || row.optBoolean("remote_missing"))
            throw new IllegalStateException("原日期的待办已不可编辑，备注草稿已保留，可复制内容；恢复原待办后可再编辑");
    }

    /** Do not trim, normalize or truncate accepted text. Java length is the website's UTF-16 bound. */
    public static void requireText(String value) {
        if(value==null || value.length()>MAX_LENGTH)throw new IllegalArgumentException("备注最多 4000 个字符；输入已保留，未截断");
        for(int i=0;i<value.length();i++){
            char c=value.charAt(i);
            if(Character.isISOControl(c) && c!='\t' && c!='\r' && c!='\n')
                throw new IllegalArgumentException("备注含不支持的控制字符；输入已保留");
            if(Character.isHighSurrogate(c)){
                if(i+1>=value.length() || !Character.isLowSurrogate(value.charAt(++i)))
                    throw new IllegalArgumentException("文字编码不完整；输入已保留");
            }else if(Character.isLowSurrogate(c))throw new IllegalArgumentException("文字编码不完整；输入已保留");
        }
    }

    static void validate(JSONObject features) throws Exception {
        if(!features.has(SECTION))return;
        JSONObject rows=features.optJSONObject(SECTION);
        if(rows==null || rows.length()>10000)throw invalid();
        for(String key:JsonUtil.keys(rows))validateRow(key,rows.optJSONObject(key));
    }
    private static void validateRow(String key,JSONObject row) throws Exception {
        if(row==null || !(row.opt("key") instanceof String) || !(row.opt("date") instanceof String)
                || !(row.opt("text") instanceof String) || !(row.opt("last_token") instanceof String)
                || !(row.opt("updated_at") instanceof String))throw invalid();
        target(row.getString("key"),row.getString("date"));
        if(!key.equals(mapKey(row.getString("key"),row.getString("date"))))throw invalid();
        requireText(row.getString("text")); uuid(row.getString("last_token"));
        long v=integer(row.opt("version"),false),previous=integer(row.opt("previous_version"),true);
        if(previous!=v-1)throw invalid();
        try{Instant.parse(row.getString("updated_at"));}catch(RuntimeException bad){throw invalid();}
    }
    private static String mapKey(String key,String date){return key+"@"+date;}
    private static void target(String key,String date){
        // Existing imported/server ids are opaque; only newly created ids are necessarily UUIDs.
        if(key==null || !key.startsWith("todo:") || key.length()<=5 || key.length()>512)throw invalid();
        requireText(key);for(int i=0;i<key.length();i++)if(Character.isISOControl(key.charAt(i)))throw invalid();
        try{LocalDate day=LocalDate.parse(date);if(day.getYear()<1 || day.getYear()>9999 || !day.toString().equals(date))throw invalid();}
        catch(RuntimeException bad){throw invalid();}
    }
    private static long integer(Object raw,boolean zero){
        if(!(raw instanceof Integer || raw instanceof Long || raw instanceof Short || raw instanceof Byte))throw invalid();
        long value=((Number)raw).longValue();version(value,zero);return value;
    }
    private static void version(long value,boolean zero){if(value<(zero?0:1) || value>MAX_VERSION)throw invalid();}
    private static void uuid(String value){try{if(value==null || !UUID.fromString(value).toString().equals(value))throw invalid();}catch(RuntimeException bad){throw invalid();}}
    private static IllegalStateException invalid(){return new IllegalStateException("本机备注或草稿格式无法识别，原资料保留，未重置");}
}

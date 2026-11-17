package xyz.haoduoyu.personal.offline;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Note-label v3 wire validation. No storage, network, label deletion or note-body mutation.
 * Registry/entry validators return detached copies and fail closed on incomplete old projections.
 * A raw note hash authenticates the nine source columns, not labels; the snapshot canonical hash
 * authenticates its different projection. Neither hash proves an atomic registry-plus-note snapshot.
 */
public final class NoteLabelsProtocol {
    private static final long MAX_SAFE_INTEGER=9007199254740991L;
    private static final String LIFE="生活", WORK="工作";
    private static final String[] HASH_FIELDS={"id","category","date","text","version","change_seq","created_at","updated_at","deleted_at"};
    private static final Pattern UUID=Pattern.compile("[a-fA-F0-9]{8}-(?:[a-fA-F0-9]{4}-){3}[a-fA-F0-9]{12}");
    private static final Pattern STAMP=Pattern.compile("^(\\d{4}-\\d{2}-\\d{2})T(\\d{2}):(\\d{2}):(\\d{2})(?:\\.\\d{1,9})?(Z|[+-]\\d{2}:\\d{2})$");
    private NoteLabelsProtocol() {}

    /** Fresh request-header object; both values are HTTP strings, not numeric protocol fields. */
    public static JSONObject headers() throws JSONException {
        return new JSONObject().put("X-Note-Labels-Version","3").put("X-Note-Labels-Archive","1");
    }

    /** Exact JS trim followed by NFC; 1..32 Unicode code points, no malformed UTF16/C0/DEL/builtins. */
    public static String normalizeCustomName(String value) { return normalizeName(value,false); }

    /**
     * Normalize a local selection (at most 202 input elements), deduplicate normalized names and sort
     * by UTF16 code units, as JS Array.sort(). Builtins are legal. Never adds a category label.
     * Wire validators separately reject duplicates/non-normalized names instead of repairing data.
     */
    public static JSONArray normalizeLabels(JSONArray values) {
        if(values==null||values.length()>202)throw invalid("完整标签数组最多 202 项");
        TreeSet<String> selected=new TreeSet<>();
        for(int i=0;i<values.length();i++)selected.add(normalizeName(string(values.opt(i),"标签名称"),true));
        JSONArray result=new JSONArray();for(String name:selected)result.put(name);return result;
    }

    /**
     * Validate the complete GET registry with protocol and archive headers. Preserves server order,
     * archive markers, timestamps and unknown extension fields in a deep copy. Builtins remain
     * implicit: they are never invented as custom registry rows. Archives do not delete a label.
     */
    public static JSONObject validateRegistry(JSONObject raw) throws JSONException {
        requireObject(raw,"标签目录");protocol(raw);
        JSONArray labels=raw.optJSONArray("labels"),archives=raw.optJSONArray("archived_labels");
        if(labels==null||labels.length()>200||archives==null)throw invalid("需要完整的标签和归档目录");
        Set<String> names=new HashSet<>();
        for(int i=0;i<labels.length();i++) {
            JSONObject row=labels.optJSONObject(i);requireObject(row,"自建标签");
            String name=wireName(row.opt("name"),false);
            if(!names.add(name))throw invalid("标签目录有重复名称");
            timestamp(row,"created_at",false);
        }
        names.clear();
        for(int i=0;i<archives.length();i++) {
            JSONObject row=archives.optJSONObject(i);requireObject(row,"归档标签");
            String name=wireName(row.opt("name"),true);
            if(!names.add(name))throw invalid("归档目录有重复名称");
            timestamp(row,"archived_at",false);
        }
        return JsonUtil.copy(raw);
    }

    /** Fresh UTF16-sorted names: unarchived implicit builtins and registered custom labels only. */
    public static JSONArray availableNames(JSONObject registry) throws JSONException {
        JSONObject valid=validateRegistry(registry);Set<String> archived=new HashSet<>();
        JSONArray archives=valid.getJSONArray("archived_labels");
        for(int i=0;i<archives.length();i++)archived.add(archives.getJSONObject(i).getString("name"));
        TreeSet<String> names=new TreeSet<>();names.add(LIFE);names.add(WORK);
        JSONArray labels=valid.getJSONArray("labels");for(int i=0;i<labels.length();i++)names.add(labels.getJSONObject(i).getString("name"));
        names.removeAll(archived);JSONArray result=new JSONArray();for(String name:names)result.put(name);return result;
    }

    /**
     * Validate a full v3 GET note view against an unmodified authenticated snapshot server row.
     * Returns a deep copy of RAW (not canonical), with a normalized complete labels:string[] set.
     * Bodies, identity, versions, timestamps and both inputs remain untouched. A tombstone canonical
     * omits its body; raw body still has its own source hash checked and is never added to canonical.
     * Old label/labels projections, operation receipts and legacy_daily_note rows are not hydration.
     */
    public static JSONObject validateEntry(JSONObject raw,JSONObject canonicalServer) throws JSONException {
        requireObject(raw,"原始记录");requireObject(canonicalServer,"服务端快照记录");protocol(raw);
        JSONArray labels=raw.optJSONArray("labels");if(labels==null)throw invalid("缺少完整 v3 标签数组");
        JSONArray normalized=normalizeLabels(labels);
        if(normalized.length()!=labels.length())throw invalid("记录标签有重复名称");
        for(int i=0;i<labels.length();i++)wireName(labels.opt(i),true);
        String id=string(raw.opt("id"),"记录标识");if(!UUID.matcher(id).matches())throw invalid("记录标识无效");
        String category=string(raw.opt("category"),"记录分类");if(!"life".equals(category)&&!"work".equals(category))throw invalid("记录分类无效");
        day(string(raw.opt("date"),"记录日期"));plainText(string(raw.opt("text"),"记录正文"));
        integer(raw.opt("version"),1,"记录版本");integer(raw.opt("change_seq"),0,"变更序号");
        timestamp(raw,"created_at",false);timestamp(raw,"updated_at",false);timestamp(raw,"deleted_at",true);
        if(!(raw.opt("deleted") instanceof Boolean)||raw.getBoolean("deleted")!=!raw.isNull("deleted_at"))throw invalid("记录删除状态不一致");
        if(!(raw.opt("can_edit") instanceof Boolean))throw invalid("记录编辑权限不完整");
        JSONObject source=new JSONObject();
        for(String key:HASH_FIELDS)source.put(key,"version".equals(key)||"change_seq".equals(key)?integer(raw.opt(key),"version".equals(key)?1:0,key):raw.get(key));
        if(!hash(raw,"content_hash").equals(JsonUtil.sha256(source)))throw invalid("原始记录内容摘要不匹配");

        JSONObject canonical=JsonUtil.copy(canonicalServer);String canonicalHash=hash(canonical,"content_hash");canonical.remove("content_hash");
        if(!canonicalHash.equals(JsonUtil.sha256(canonical)))throw invalid("快照记录内容摘要不匹配");
        if(!"note_entry".equals(canonical.opt("source"))||!id.equals(canonical.opt("source_id"))
                ||!("note-entry:"+id).equals(canonical.opt("entity_id"))||!(category+"_note").equals(canonical.opt("entity_type")))throw invalid("快照不是同一独立记录");
        for(String key:new String[]{"category","date","created_at","updated_at","deleted_at"})
            if(!canonical.has(key)||!JsonUtil.equal(raw.get(key),canonical.get(key)))throw invalid("原始记录与快照字段不一致："+key);
        for(String key:new String[]{"version","change_seq"})if(integer(raw.opt(key),"version".equals(key)?1:0,key)!=integer(canonical.opt(key),"version".equals(key)?1:0,key))throw invalid("原始记录与快照版本不一致");
        if(raw.isNull("deleted_at")&&(!canonical.has("text")||!JsonUtil.equal(raw.get("text"),canonical.get("text"))))throw invalid("原始记录与快照正文不一致");
        JSONObject result=JsonUtil.copy(raw);result.put("labels",normalized);return result;
    }

    private static String normalizeName(String value,boolean allowBuiltins) {
        if(value==null||!wellFormed(value))throw invalid("标签不是合法 Unicode 文本");
        int first=0,last=value.length();while(first<last&&space(value.charAt(first)))first++;while(last>first&&space(value.charAt(last-1)))last--;
        String name=Normalizer.normalize(value.substring(first,last),Normalizer.Form.NFC);
        if(name.isEmpty()||name.codePointCount(0,name.length())>32)throw invalid("标签需为 1—32 个 Unicode 字符");
        for(int i=0;i<name.length();i++)if(name.charAt(i)<0x20||name.charAt(i)==0x7f)throw invalid("标签不能包含控制字符");
        if(!allowBuiltins&&(LIFE.equals(name)||WORK.equals(name)))throw invalid("自建标签不能使用内置名称");
        return name;
    }
    private static boolean space(char c){return c>=9&&c<=13||c==0x20||c==0xa0||c==0x1680||c>=0x2000&&c<=0x200a||c==0x2028||c==0x2029||c==0x202f||c==0x205f||c==0x3000||c==0xfeff;}
    private static boolean wellFormed(String text){for(int i=0;i<text.length();i++){char c=text.charAt(i);if(Character.isHighSurrogate(c)){if(i+1>=text.length()||!Character.isLowSurrogate(text.charAt(++i)))return false;}else if(Character.isLowSurrogate(c))return false;}return true;}
    private static String wireName(Object raw,boolean builtins){String name=string(raw,"标签名称");if(!name.equals(normalizeName(name,builtins)))throw invalid("服务端标签不是规范名称");return name;}
    private static void protocol(JSONObject object){if(integer(object.opt("labels_version"),3,"标签协议版本")!=3)throw invalid("需要完整标签协议 v3，不能用旧投影覆盖");}
    private static String string(Object value,String field){if(!(value instanceof String))throw invalid(field+"需要字符串");return(String)value;}
    private static void requireObject(JSONObject value,String field){if(value==null)throw invalid("缺少"+field);}
    private static long integer(Object value,long min,String field){if(!(value instanceof Number))throw invalid(field+"需要安全整数");try{BigDecimal n=new BigDecimal(value.toString());if(n.stripTrailingZeros().scale()>0||n.compareTo(BigDecimal.valueOf(min))<0||n.compareTo(BigDecimal.valueOf(MAX_SAFE_INTEGER))>0)throw invalid(field+"超出安全整数范围");return n.longValueExact();}catch(NumberFormatException|ArithmeticException invalid){throw invalid(field+"需要安全整数");}}
    private static void day(String value){if(!value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw invalid("记录日期无效");try{if(!LocalDate.parse(value).toString().equals(value))throw invalid("记录日期无效");}catch(java.time.DateTimeException invalid){throw invalid("记录日期无效");}}
    private static void timestamp(JSONObject row,String key,boolean nullable){if(!row.has(key))throw invalid("缺少时间字段："+key);Object raw=row.opt(key);if(raw==JSONObject.NULL&&nullable)return;String value=string(raw,key);Matcher match=STAMP.matcher(value);if(!match.matches())throw invalid("时间字段无效："+key);day(match.group(1));if(Integer.parseInt(match.group(2))>23||Integer.parseInt(match.group(3))>59||Integer.parseInt(match.group(4))>59)throw invalid("时间字段无效："+key);String zone=match.group(5);if(!"Z".equals(zone)&&(Integer.parseInt(zone.substring(1,3))>23||Integer.parseInt(zone.substring(4))>59))throw invalid("时间偏移无效："+key);}
    private static void plainText(String text){if(!wellFormed(text)||text.getBytes(StandardCharsets.UTF_8).length>65536)throw invalid("记录正文无效或超过 64 KiB");for(int i=0;i<text.length();i++){char c=text.charAt(i);if(c<=8||c==11||c==12||c>=14&&c<=31||c==127)throw invalid("记录正文含非法控制字符");}}
    private static String hash(JSONObject object,String key){String value=string(object.opt(key),key);if(!value.matches("[a-f0-9]{64}"))throw invalid("内容摘要无效");return value;}
    private static IllegalArgumentException invalid(String message){return new IllegalArgumentException(message);}
}

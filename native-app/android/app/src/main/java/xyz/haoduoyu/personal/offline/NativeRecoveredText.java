package xyz.haoduoyu.personal.offline;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** Immutable independent text copy. Never a LocalRepository row, legacy restore or permission.
 * The checksum detects private-file damage only; neither it nor sourceSha256 authenticates a source.
 */
public final class NativeRecoveredText {
    public static final String FORMAT = "haoduoyu-independent-native-text";
    public static final int VERSION = 1;
    public static final int MAX_BYTES = 8 * 1024 * 1024;
    public static final String NOTICE = "独立正文副本，仅保留所选完整正文；不恢复整库，不进入主仓库或同步队列。\n"
            + "不继承账号、来源地址、实体标识、上传许可或历史请求。来源 SHA-256 仅为文件指纹，不证明真实性。";
    public enum Kind { ENTITY, DRAFT, CONFLICT, MODULE }
    private final String id, body, sourceSha256, label;
    private final long savedAtMillis;
    private final int sourceOrdinal;
    private final Kind kind;

    private NativeRecoveredText(String id, String body, long savedAtMillis, String sourceSha256,
                                Kind kind, int sourceOrdinal) throws IOException {
        if (!NativeRecoveredTextStore.validActionId(id)) throw invalid("副本标识无效");
        if (body == null || body.length() > NativeBackupInspection.MAX_STRING_CHARS) throw invalid("完整正文缺失或超过支持上限");
        unicode(body);
        if (savedAtMillis < 0 || savedAtMillis > 253402300799999L) throw invalid("保留时间无效");
        if (sourceSha256 == null || !sourceSha256.matches("[a-f0-9]{64}")) throw invalid("来源文件指纹无效");
        if (kind == null || sourceOrdinal < 1 || sourceOrdinal > NativeBackupInspection.MAX_ENTRIES) throw invalid("正文选择位置无效");
        this.id=id; this.body=body; this.savedAtMillis=savedAtMillis;
        this.sourceSha256=sourceSha256; this.kind=kind; this.sourceOrdinal=sourceOrdinal;
        this.label=label(kind, sourceOrdinal);
    }
    public String id(){return id;}
    public String body(){return body;}
    public long savedAtMillis(){return savedAtMillis;}
    public String sourceSha256(){return sourceSha256;}
    public Kind kind(){return kind;}
    /** One-based position in the complete inspection entries, not a source entity identifier. */
    public int sourceOrdinal(){return sourceOrdinal;}
    public String label(){return label;}

    static NativeRecoveredText selection(String actionId, NativeBackupInspection inspection, int index, long time) throws IOException {
        if (inspection == null || index < 0 || index >= inspection.entries().size()) throw invalid("请明确选择一项完整正文");
        NativeBackupInspection.Entry entry=inspection.entries().get(index);
        Kind kind;
        switch(entry.kind()) {
            case "实体": kind=Kind.ENTITY; break;
            case "草稿": kind=Kind.DRAFT; break;
            case "冲突": kind=Kind.CONFLICT; break;
            case "模块正文": kind=Kind.MODULE; break;
            default: throw invalid("不支持的正文来源种类");
        }
        // Never copy entry.label/detail or any account, entity, operation or authorization metadata.
        return new NativeRecoveredText(actionId, entry.body(), time, inspection.sha256(), kind, index+1);
    }
    boolean sameSelection(NativeRecoveredText other) {
        return id.equals(other.id) && sourceSha256.equals(other.sourceSha256) && sourceOrdinal==other.sourceOrdinal
                && kind==other.kind && body.equals(other.body);
    }
    private static String label(Kind kind, int ordinal) {
        String name=kind==Kind.ENTITY?"实体正文":kind==Kind.DRAFT?"草稿槽正文":kind==Kind.MODULE?"模块正文":"冲突版本正文";
        return name+" · 检查项 "+ordinal;
    }
    private String payload() throws IOException {
        return "{\"format\":"+quote(FORMAT)+",\"version\":1,\"id\":"+quote(id)
                +",\"saved_at_ms\":"+savedAtMillis+",\"source_sha256\":"+quote(sourceSha256)
                +",\"source_kind\":"+quote(kind.name())+",\"source_ordinal\":"+sourceOrdinal
                +",\"label\":"+quote(label)+",\"body\":"+quote(body)+"}";
    }
    byte[] encode() throws IOException {
        interrupted(); String payload=payload();
        String sum=NativeBackupInspection.sha256(payload.getBytes(StandardCharsets.UTF_8));
        byte[] bytes=(payload.substring(0,payload.length()-1)+",\"checksum\":\""+sum+"\"}").getBytes(StandardCharsets.UTF_8);
        if (bytes.length>MAX_BYTES) throw invalid("独立正文副本超过 8 MiB");
        interrupted(); return bytes;
    }
    static NativeRecoveredText decode(byte[] bytes) throws IOException {
        if (bytes==null || bytes.length==0 || bytes.length>MAX_BYTES) throw invalid("副本为空或超过 8 MiB");
        interrupted(); Map<String,Object> values;
        // Inspection's strict parser is private and permits unrelated state, so use a narrower flat
        // schema parser here rather than reflection, JSONObject coercions, or changing its boundary.
        try (Reader input=new BufferedReader(new InputStreamReader(new ByteArrayInputStream(bytes),
                StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)),8192)) {
            values=new Parser(input).parse();
        } catch (java.nio.charset.CharacterCodingException invalidUtf8) { throw invalid("副本不是完整有效 UTF-8"); }
        if (!FORMAT.equals(values.get("format")) || !Long.valueOf(VERSION).equals(values.get("version"))) throw invalid("独立正文副本格式或版本不支持");
        Object ordinal=values.get("source_ordinal"), time=values.get("saved_at_ms");
        if (!(ordinal instanceof Long) || (Long)ordinal>Integer.MAX_VALUE || !(time instanceof Long)) throw invalid("副本数字字段类型无效");
        Kind kind;
        try {kind=Kind.valueOf(string(values,"source_kind"));} catch(IllegalArgumentException bad) {throw invalid("副本来源种类无效");}
        NativeRecoveredText result=new NativeRecoveredText(string(values,"id"),string(values,"body"),(Long)time,
                string(values,"source_sha256"),kind,((Long)ordinal).intValue());
        if (!result.label.equals(string(values,"label"))) throw invalid("副本显示标签无效");
        String sum=string(values,"checksum");
        if (!sum.matches("[a-f0-9]{64}") || !sum.equals(NativeBackupInspection.sha256(result.payload().getBytes(StandardCharsets.UTF_8)))) throw invalid("独立正文副本校验失败");
        interrupted(); return result;
    }
    private static String string(Map<String,Object> values,String key) throws IOException {
        if (!(values.get(key) instanceof String)) throw invalid("副本字符串字段类型无效");
        return (String)values.get(key);
    }
    static final class CopyException extends IOException {private CopyException(String message){super(message);}}
    static IOException invalid(String message) {return new CopyException(message+"；原文件与已保留副本未被删除，不进入主仓库或同步队列");}
    static void interrupted() throws IOException {if(Thread.currentThread().isInterrupted()) throw invalid("独立正文副本操作已中止，保存结果请按原标识只读核验");}
    private static void unicode(String text) throws IOException {
        for(int i=0;i<text.length();i++) {
            if((i&8191)==0)interrupted();char c=text.charAt(i);
            if(Character.isHighSurrogate(c)){if(++i==text.length() || !Character.isLowSurrogate(text.charAt(i))) throw invalid("正文 Unicode 代理对不完整");}
            else if(Character.isLowSurrogate(c))throw invalid("正文 Unicode 代理对不完整");
        }
    }
    private static String quote(String value) throws IOException {
        StringBuilder out=new StringBuilder(value.length()+2).append('"');
        for(int i=0;i<value.length();i++) {
            if((i&8191)==0)interrupted();char c=value.charAt(i);
            switch(c) {
                case '"':out.append("\\\"");break;case '\\':out.append("\\\\");break;
                case '\n':out.append("\\n");break;case '\r':out.append("\\r");break;case '\t':out.append("\\t");break;
                default:if(c<32){out.append("\\u00").append("0123456789abcdef".charAt(c>>4)).append("0123456789abcdef".charAt(c&15));}else out.append(c);
            }
        }
        return out.append('"').toString();
    }
    /** Exact known flat schema: ten fields, strict scalar types, no arbitrary nested state. */
    private static final class Parser {
        private static final Set<String> FIELDS=new HashSet<>(Arrays.asList("format","version","id","saved_at_ms","source_sha256","source_kind","source_ordinal","label","body","checksum"));
        final Reader in; int look=-2, steps, textChars;
        Parser(Reader in){this.in=in;}
        int peek()throws IOException{if(look==-2)look=in.read();return look;}
        int next()throws IOException{int c=peek();look=-2;if((++steps&8191)==0)interrupted();return c;}
        void white()throws IOException{while(peek()==' '||peek()=='\r'||peek()=='\n'||peek()=='\t')next();}
        boolean take(int c)throws IOException{if(peek()==c){next();return true;}return false;}
        void expect(int c)throws IOException{if(!take(c))throw invalid("副本 JSON 结构无效或已截断");}
        Map<String,Object> parse()throws IOException {
            Map<String,Object> out=new HashMap<>();white();expect('{');white();
            if(take('}'))throw invalid("副本字段缺失");
            while(true) {
                white();String key=text(64);
                if(!FIELDS.contains(key) || out.containsKey(key))throw invalid("副本含未知字段或重复字段");
                white();expect(':');white();
                boolean numeric=key.equals("version")||key.equals("saved_at_ms")||key.equals("source_ordinal");
                Object value=numeric?number():text(key.equals("body")?NativeBackupInspection.MAX_STRING_CHARS:256);
                out.put(key,value);white();if(take('}'))break;expect(',');
            }
            white();if(peek()!=-1)throw invalid("副本 JSON 后有多余内容");
            if(out.size()!=FIELDS.size())throw invalid("副本字段缺失");return out;
        }
        Long number()throws IOException {
            StringBuilder out=new StringBuilder();
            if(peek()<'0'||peek()>'9')throw invalid("副本必须使用非负十进制整数");
            if(take('0'))out.append('0');else while(peek()>='0'&&peek()<='9') {
                if(out.length()>=19)throw invalid("副本整数超过上限");out.append((char)next());
            }
            try{return Long.valueOf(out.toString());}catch(NumberFormatException bad){throw invalid("副本整数超过上限");}
        }
        String text(int max)throws IOException {
            expect('"');StringBuilder out=new StringBuilder();boolean closed=false;
            while(peek()!=-1){char c=(char)next();if(c=='"'){closed=true;break;}if(c<32)throw invalid("副本字符串含未转义控制字符");
                if(c=='\\'){int e=next();switch(e){case '"':case '\\':case '/':c=(char)e;break;case 'b':c='\b';break;case 'f':c='\f';break;case 'n':c='\n';break;case 'r':c='\r';break;case 't':c='\t';break;case 'u':int n=0;for(int k=0;k<4;k++){int h=next();int d=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;if(d<0)throw invalid("副本 Unicode 转义无效");n=n*16+d;}c=(char)n;break;default:throw invalid("副本字符串转义无效");}}
                if(out.length()>=max || ++textChars>NativeBackupInspection.MAX_STRING_CHARS+1024)throw invalid("副本文本超过安全上限");out.append(c);
            }
            if(!closed)throw invalid("副本字符串已截断");String value=out.toString();unicode(value);return value;
        }
    }
}

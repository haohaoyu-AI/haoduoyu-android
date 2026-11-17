package xyz.haoduoyu.personal.offline;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;

/** Streaming strict JSON grammar. Body text/numbers are never materialized, even unknown ones.
 * Field names and bounded base/scope metadata are retained within explicit memory budgets.
 * This intentionally does NOT validate repository semantics, wire requests or source authenticity. */
final class NativeBackupArchiveScanner {
    static final int MAX_DEPTH=64, MAX_NODES=1000000, MAX_ITEMS=100000;
    static final int MAX_KEY_CHARS=4096, MAX_ALL_KEY_CHARS=2*1024*1024;
    private static final int ANY=0, ROOT=1, STATE=2, ENTITIES=3, DRAFTS=4, CONFLICTS=5, OPERATIONS=6, COVERAGE=7, MODULE_COPY=8, MODULE_ENTRIES=9, MODULE_ENTRY=10, MODULE_OBJECT=11;
    private final Reader reader;
    private int look=-2,nodes,keyChars,steps,entities,drafts,conflicts,operations,unknown;
    private String exportedAt,format,module,identity,entryIdentity,selectedScope;
    private Boolean selectedScopeIncluded;
    private boolean selectedInvalid,selectionField,selectionIncludedField;
    private NativeBackupArchiveScanner(Reader reader){this.reader=reader;}
    static NativeBackupArchive.Statistics scan(InputStream input)throws IOException {
        Reader reader=new BufferedReader(new InputStreamReader(input,StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)),8192);
        try {
            NativeBackupArchiveScanner parser=new NativeBackupArchiveScanner(reader);
            parser.value(0,ROOT,'{',null);parser.white();if(parser.peek()!=-1)throw invalid("JSON 后存在多余内容");
            return new NativeBackupArchive.Statistics(parser.format,parser.exportedAt,parser.entities,parser.drafts,parser.conflicts,parser.operations,parser.unknown,parser.nodes,parser.module,parser.identity);
        }catch(java.nio.charset.CharacterCodingException bad){throw invalid("原文件不是完整有效 UTF-8");}
    }
    private int peek()throws IOException{if(look==-2)look=reader.read();return look;}
    private int next()throws IOException{int c=peek();look=-2;if((++steps&8191)==0)interrupted();return c;}
    private void white()throws IOException{int c;while((c=peek())==' '||c=='\n'||c=='\r'||c=='\t')next();}
    private boolean take(int c)throws IOException{if(peek()==c){next();return true;}return false;}
    private void expect(int c)throws IOException{if(!take(c))throw invalid("JSON 结构无效或已截断");}
    private void value(int depth,int scope,int expected,String scalar)throws IOException {
        interrupted();if(depth>MAX_DEPTH||++nodes>MAX_NODES)throw invalid("JSON 超过 64 层或 100 万节点上限");
        white();int c=peek();
        boolean selectedScalar=scalar!=null&&scalar.startsWith("@");
        if(scope>=COVERAGE){int shape=scope==MODULE_ENTRIES?'[':'{';if(c!=shape){selectedInvalid=true;scope=ANY;}}
        if(selectedScalar&&(c=='{'||c=='['))selectedInvalid=true;
        if(expected!=0&&c!=expected)throw invalid("基础字段缺失或类型无效");
        if(c=='{'){object(depth,scope);return;}
        if(c=='['){array(depth,scope);return;}
        if(c=='"'){
            String text=string(scalar!=null,selectedScalar?4096:64,false,selectedScalar);
            if(selectedScalar){selectedScalar(scalar,text,'"');return;}
            if("format".equals(scalar)){if(!"haoduoyu-native-backup".equals(text)&&!"haoduoyu-native-module-backup".equals(text))throw invalid("不是受支持的原生备份格式");format=text;}
            if("exported_at".equals(scalar)){try{Instant.parse(text);}catch(RuntimeException failure){throw invalid("导出时间格式无效");}exportedAt=text;}
            return;
        }
        if(c=='-'||digit()) {String token=number(scalar!=null,selectedScalar);if(selectedScalar){selectedScalar(scalar,token,'0');return;}if(scalar!=null&&!"1".equals(token))throw invalid("基础版本必须是整数 1");return;}
        if(selectedScalar){
            if(c=='t'||c=='f'){String word=c=='t'?"true":"false";literal(word);selectedScalar(scalar,word,'b');return;}
            selectedInvalid=true;scalar=null;
        }
        if(scalar!=null)throw invalid("基础版本或时间类型无效");
        if(c=='t'){literal("true");return;}if(c=='f'){literal("false");return;}if(c=='n'){literal("null");return;}
        throw invalid("JSON 值无效或已截断");
    }
    private void object(int depth,int scope)throws IOException {
        expect('{');white();Set<String> keys=new HashSet<>();if(take('}')){required(scope,keys);return;}
        while(true){
            white();if(peek()!='"')throw invalid("JSON 字段名无效");
            if(keys.size()>=MAX_ITEMS)throw invalid("JSON 单容器超过 10 万项");
            String key=string(true,MAX_KEY_CHARS,true);if(!keys.add(key))throw invalid("JSON 含重复字段");white();expect(':');
            int nextScope=ANY,expected=0;String scalar=null;
            if(scope==ROOT){
                if("format".equals(key)||"exported_at".equals(key)){expected='"';scalar=key;}
                else if("version".equals(key)){expected='1';scalar=key;}
                else if("state".equals(key)){nextScope=STATE;expected='{';}
                else if("coverage".equals(key))nextScope=COVERAGE;
                else if("module_copy".equals(key))nextScope=MODULE_COPY;
            }else if(scope==STATE){
                switch(key){
                    case "schema":expected='1';scalar=key;break;
                    case "account_id":case "scope_id":expected='"';break;
                    case "entities":nextScope=ENTITIES;expected='{';break;
                    case "drafts":nextScope=DRAFTS;expected='{';break;
                    case "conflicts":nextScope=CONFLICTS;expected='[';break;
                    case "operations":nextScope=OPERATIONS;expected='[';break;
                    case "ui":case "manifest":case "status":case "workspace":case "sync_stage":case "note_labels_v3":case "todo_features_v1":expected='{';break;
                    default:unknown++;
                }
            }else if(scope==ENTITIES)expected='{';else if(scope==DRAFTS)expected='"';
            else if(scope==COVERAGE){
                if(key.equals("kind")||key.equals("core")||key.equals("module")||key.equals("identity")||key.equals("other_units")||key.equals("other_modules"))scalar="@coverage-"+key;
            }else if(scope==MODULE_COPY){
                if(key.equals("status")||key.equals("captured_at")||key.equals("selected_scope")||key.equals("selected_scope_included"))scalar="@section-"+key;
                else if(key.equals("entries"))nextScope=MODULE_ENTRIES;
            }else if(scope==MODULE_ENTRY){
                if(key.equals("identity")||key.equals("saved_at"))scalar="@entry-"+key;
                else if(key.equals("data")||key.equals("provenance"))nextScope=MODULE_OBJECT;
            }
            value(depth+1,nextScope,expected,scalar);white();if(take('}'))break;expect(',');
        }
        required(scope,keys);
        if(scope==ENTITIES)entities=keys.size();if(scope==DRAFTS)drafts=keys.size();
    }
    private void required(int scope,Set<String> keys)throws IOException {
        String[] names=scope==ROOT?new String[]{"format","version","exported_at"}:scope==STATE?
                new String[]{"schema","account_id","scope_id","entities","drafts","conflicts","operations","ui","manifest","status"}:new String[0];
        for(String name:names)if(!keys.contains(name))throw invalid("基础必需字段缺失");
        if(scope==ROOT){
            if("haoduoyu-native-backup".equals(format)){if(!keys.contains("state"))throw invalid("基础必需字段缺失");return;}
            if(!keys.contains("coverage")||!keys.contains("module_copy")||keys.contains("state")||keys.contains("independent_modules"))selectedInvalid=true;
            for(String key:new String[]{"review","ai_reports","reminders","diagnosis"})if(keys.contains(key))selectedInvalid=true;
            if(!knownModule(module)||identity==null||identity.isEmpty()||!identity.equals(entryIdentity))selectedInvalid=true;
            if("ai_reports".equals(module)&&!"ai_reports".equals(identity))selectedInvalid=true;
            if("review".equals(module)&&identity!=null&&(identity.getBytes(StandardCharsets.UTF_8).length>120||!identity.equals(identity.trim())||identity.indexOf('\r')>=0||identity.indexOf('\n')>=0||identity.indexOf('\t')>=0))selectedInvalid=true;
            if("reminders".equals(module))try{if(identity==null||!identity.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")||!java.time.LocalDate.parse(identity).toString().equals(identity))selectedInvalid=true;}catch(RuntimeException bad){selectedInvalid=true;}
            if("diagnosis".equals(module)){
                if(identity==null||!identity.matches("[a-f0-9]{64}")||selectedScope==null||!selectedScope.matches("[a-f0-9]{64}")
                        ||selectedScopeIncluded==null||selectedScopeIncluded!=identity.equals(selectedScope))selectedInvalid=true;
            }else if(selectionField||selectionIncludedField)selectedInvalid=true;
            if(selectedInvalid)throw invalid("所选模块的完整单元与未包含范围无法核验");
        }else if(scope>=COVERAGE){
            String[] required=scope==COVERAGE?new String[]{"kind","core","module","identity","other_units","other_modules"}:
                    scope==MODULE_COPY?new String[]{"status","captured_at","entries"}:
                    scope==MODULE_ENTRY?new String[]{"identity","saved_at","provenance","data"}:new String[0];
            for(String key:required)if(!keys.contains(key))selectedInvalid=true;
            if(scope==COVERAGE&&keys.size()!=6)selectedInvalid=true;
            if(scope==MODULE_COPY)for(String key:new String[]{"state","independent_modules","review","ai_reports","reminders","diagnosis"})if(keys.contains(key))selectedInvalid=true;
        }
    }
    private static boolean knownModule(String name){return "review".equals(name)||"ai_reports".equals(name)||"reminders".equals(name)||"diagnosis".equals(name);}
    /** Soft metadata capture preserves old v1 treatment of arbitrary unknown coverage/module_copy fields.
     * Only the new root family makes these deferred constraints mandatory. */
    private void selectedScalar(String field,String text,char type){
        if(text==null){selectedInvalid=true;return;}
        if("@section-selected_scope_included".equals(field)){
            selectionIncludedField=true;if(type!='b'){selectedInvalid=true;return;}selectedScopeIncluded=Boolean.valueOf(text);return;
        }
        if("@entry-saved_at".equals(field)){
            try{if(type!='0'||!text.matches("0|[1-9][0-9]*")||Long.parseLong(text)<0)selectedInvalid=true;}
            catch(NumberFormatException bad){selectedInvalid=true;}return;
        }
        if(type!='"'){selectedInvalid=true;return;}
        switch(field){
            case "@coverage-kind":if(!"selected_unit".equals(text))selectedInvalid=true;break;
            case "@coverage-core":if(!"not_included".equals(text))selectedInvalid=true;break;
            case "@coverage-other_units":case "@coverage-other_modules":if(!"not_included_not_checked".equals(text))selectedInvalid=true;break;
            case "@coverage-module":module=text;break;
            case "@coverage-identity":identity=text;break;
            case "@entry-identity":entryIdentity=text;break;
            case "@section-status":if(!"present".equals(text))selectedInvalid=true;break;
            case "@section-captured_at":try{if(text.length()>64)selectedInvalid=true;Instant.parse(text);}catch(RuntimeException bad){selectedInvalid=true;}break;
            case "@section-selected_scope":selectionField=true;selectedScope=text;break;
            default:selectedInvalid=true;
        }
    }
    private void array(int depth,int scope)throws IOException {
        expect('[');white();int count=0;if(!take(']'))while(true){
            if(++count>MAX_ITEMS)throw invalid("JSON 单容器超过 10 万项");
            value(depth+1,scope==MODULE_ENTRIES?MODULE_ENTRY:ANY,scope==CONFLICTS||scope==OPERATIONS?'{':0,null);white();if(take(']'))break;expect(',');
        }
        if(scope==CONFLICTS)conflicts=count;if(scope==OPERATIONS)operations=count;if(scope==MODULE_ENTRIES&&count!=1)selectedInvalid=true;
    }
    private void literal(String word)throws IOException{for(int i=0;i<word.length();i++)if(next()!=word.charAt(i))throw invalid("JSON 字面值无效");}
    private boolean digit()throws IOException{return peek()>='0'&&peek()<='9';}
    private String number(boolean capture,boolean soft)throws IOException {
        StringBuilder out=capture?new StringBuilder():null;
        if(take('-'))append(out,'-',soft);
        if(take('0'))append(out,'0',soft);else{if(peek()<'1'||peek()>'9')throw invalid("JSON 数字无效");digits(out,soft);}
        if(take('.')){append(out,'.',soft);if(!digit())throw invalid("JSON 小数无效");digits(out,soft);}
        int c=peek();if(c=='e'||c=='E'){append(out,next(),soft);c=peek();if(c=='+'||c=='-')append(out,next(),soft);if(!digit())throw invalid("JSON 指数无效");digits(out,soft);}
        return out==null?null:out.toString();
    }
    private void digits(StringBuilder out,boolean soft)throws IOException{while(digit())append(out,next(),soft);}
    private void append(StringBuilder out,int c,boolean soft)throws IOException{if(out!=null){if(out.length()>=64){if(soft){selectedInvalid=true;return;}throw invalid("基础字段超长");}out.append((char)c);}}
    private String string(boolean capture,int limit,boolean key)throws IOException {return string(capture,limit,key,false);}
    private String string(boolean capture,int limit,boolean key,boolean soft)throws IOException {
        expect('"');StringBuilder out=capture?new StringBuilder():null;int length=0;boolean high=false;
        while(true){
            int raw=next();if(raw<0)throw invalid("JSON 字符串已截断");if(raw=='"'){if(high)throw invalid("Unicode 代理对不完整");break;}
            if(raw<32)throw invalid("JSON 字符串含未转义控制字符");char c=(char)raw;
            if(c=='\\'){
                int escaped=next();switch(escaped){
                    case '"':case '\\':case '/':c=(char)escaped;break;
                    case 'b':c='\b';break;case 'f':c='\f';break;case 'n':c='\n';break;case 'r':c='\r';break;case 't':c='\t';break;
                    case 'u':int hex=0;for(int i=0;i<4;i++){int h=next(),v=h>='0'&&h<='9'?h-'0':h>='a'&&h<='f'?h-'a'+10:h>='A'&&h<='F'?h-'A'+10:-1;if(v<0)throw invalid("Unicode 转义无效");hex=(hex<<4)|v;}c=(char)hex;break;
                    default:throw invalid("JSON 转义无效");
                }
            }
            if(high){if(!Character.isLowSurrogate(c))throw invalid("Unicode 代理对不完整");high=false;}
            else if(Character.isHighSurrogate(c))high=true;else if(Character.isLowSurrogate(c))throw invalid("Unicode 代理对不完整");
            if(capture){if(++length>limit){if(soft){selectedInvalid=true;capture=false;out=null;continue;}throw invalid("基础字段或字段名超过安全长度");}if(key&&++keyChars>MAX_ALL_KEY_CHARS)throw invalid("累计字段名超过 2 Mi 字符上限");out.append(c);}
        }
        return out==null?null:out.toString();
    }
    static IOException invalid(String message){return new IOException(message+"；未恢复、未执行队列或继承授权");}
    static void interrupted()throws IOException{if(Thread.currentThread().isInterrupted())throw invalid("操作已取消");}
}

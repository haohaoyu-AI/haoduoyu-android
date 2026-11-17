package xyz.haoduoyu.personal.offline;

import org.junit.Test;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import static org.junit.Assert.*;

/** Synthetic fixtures only. No Android runtime, network, repository, or user data. */
public class NativeBackupInspectionTest {
    static final String BASE="{\"format\":\"haoduoyu-native-backup\",\"version\":1,\"exported_at\":\"2026-11-08T00:00:00Z\",\"state\":{\"schema\":1,\"account_id\":\"synthetic-account\",\"scope_id\":\"synthetic-scope\",\"entities\":{},\"drafts\":{},\"conflicts\":[],\"operations\":[],\"ui\":{},\"manifest\":{},\"status\":{}}}";
    static byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    static String extra(String value){return BASE.substring(0,BASE.length()-2)+",\"unknown\":"+value+"}}";}
    static NativeBackupInspection inspect(String value)throws IOException{return NativeBackupInspection.inspect(bytes(value));}
    interface Checked { void run() throws Exception; }
    static IOException rejected(Checked action)throws Exception{try{action.run();fail("Expected IOException");return null;}catch(IOException expected){return expected;}}
    static String entity(String row){return BASE.replace("\"entities\":{}","\"entities\":{\"e\":{\"local\":"+row+",\"server\":null,\"dirty\":false}}");}
    static String row(String source,String body){return "{\"entity_id\":\"e\",\"source\":"+source+",\"text\":"+body+"}";}
    static String digest(byte[] value)throws Exception{StringBuilder out=new StringBuilder();for(byte b:MessageDigest.getInstance("SHA-256").digest(value))out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}

    @Test public void minimalFormatCountsAndImmutableProjection()throws Exception{
        byte[] input=bytes(BASE);NativeBackupInspection x=NativeBackupInspection.inspect(input);
        assertEquals(0,x.entityCount);assertEquals(0,x.draftCount);assertEquals(0,x.conflictCount);assertEquals(0,x.operationCount);
        assertEquals(digest(input),x.sha256());assertTrue(x.entries().isEmpty());
        for(String field:new String[]{"sync_stage","note_labels_v3","todo_features_v1"})assertTrue(x.summary().contains(field+"：未提供，不能视为 0 项"));
        assertTrue(x.summary().contains("未核实"));assertTrue(x.summary().contains("不能证明真实性"));
        try{x.entries().clear();fail();}catch(UnsupportedOperationException expected){}
        Arrays.fill(input,(byte)0);assertEquals(digest(bytes(BASE)),x.sha256());
    }
    @Test public void rejectsOtherFormatsVersionsAndWrongRequiredTypes()throws Exception{
        rejected(()->inspect("[]"));rejected(()->inspect(BASE.replace("haoduoyu-native-backup","legacy-backup")));
        for(String v:new String[]{"0","2","1.0","1e0","\"1\"","null","true"}){
            rejected(()->inspect(BASE.replace("\"version\":1","\"version\":"+v)));
            rejected(()->inspect(BASE.replace("\"schema\":1","\"schema\":"+v)));
        }
        for(String name:new String[]{"entities","drafts","ui","manifest","status"})for(String v:new String[]{"null","[]","0","\"x\""})rejected(()->inspect(BASE.replace("\""+name+"\":{}","\""+name+"\":"+v)));
        for(String name:new String[]{"conflicts","operations"})rejected(()->inspect(BASE.replace("\""+name+"\":[]","\""+name+"\":{}")));
    }
    @Test public void validatesTimeSourceAndOptionalDomains()throws Exception{
        rejected(()->inspect(BASE.replace("2026-11-08T00:00:00Z","not-a-date")));
        rejected(()->inspect(BASE.replace("\"account_id\":\"synthetic-account\"","\"account_id\":null")));
        for(String field:new String[]{"sync_stage","note_labels_v3","todo_features_v1"}){
            String with=BASE.substring(0,BASE.length()-2)+",\""+field+"\":null}}";rejected(()->inspect(with));
            assertTrue(inspect(with.replace(":null}}",":{}}}")).summary().contains("对象存在（0 个顶层字段）"));
        }
    }
    @Test public void strictJsonRejectsDuplicatesLeniencyAndTrailingInput()throws Exception{
        for(String bad:new String[]{"{\"x\":1,\"x\":2}","{\"x\":1,\"\\u0078\":2}","{'x':1}","{x:1}","{\"x\":1,}","[1,]","[1,,2]","/*comment*/null","NaN","Infinity","+1","01","-01","1.",".1","1e","1e+","TRUE","undefined","\"\\v\"","\"line\nfeed\""})rejected(()->inspect(extra(bad)));
        rejected(()->inspect(BASE+"{}"));rejected(()->inspect(BASE+" trailing"));rejected(()->inspect("\ufeff"+BASE));
        assertEquals(0,inspect(" \r\n\t"+BASE+" \n").entityCount);
        for(int i=0;i<BASE.length();i++){final String truncated=BASE.substring(0,i);rejected(()->inspect(truncated));}
    }
    @Test public void strictUnicodeAndUtf8()throws Exception{
        for(String bad:new String[]{"\"\\uD800\"","\"\\uDC00\"","\"\\uD800a\"","\"\\uDC00\\uD800\"","\"\\uZZZZ\"","\"\\u12\""})rejected(()->inspect(extra(bad)));
        String text="汉字😀\n\t\\\"";
        NativeBackupInspection x=inspect(BASE.replace("\"drafts\":{}","\"drafts\":{\"slot\":\"汉字\\uD83D\\uDE00\\n\\t\\\\\\\"\"}"));
        assertEquals(text,x.entries().get(0).body());
        for(byte[] bad:new byte[][]{{(byte)0xc0,(byte)0xaf},{(byte)0xed,(byte)0xa0,(byte)0x80},{(byte)0xf4,(byte)0x90,(byte)0x80,(byte)0x80},{(byte)0xe4,(byte)0xb8},{(byte)0x80}}){
            byte[] prefix=bytes(BASE.substring(0,BASE.length()-2)+",\"unknown\":\"");byte[] suffix=bytes("\"}}");ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(prefix);out.write(bad);out.write(suffix);rejected(()->NativeBackupInspection.inspect(out.toByteArray()));
        }
    }
    @Test public void distinguishesEmptyMissingNullUnknownAndSupportedBodies()throws Exception{
        assertEquals("",inspect(entity(row("\"todo\"","\"\""))).entries().get(0).body());
        for(String local:new String[]{row("\"todo\"","null"),"{\"entity_id\":\"e\",\"source\":\"todo\"}",row("\"future\"","\"hidden\""),row("null","\"hidden\""),"{\"entity_id\":\"e\"}"}){
            NativeBackupInspection x=inspect(entity(local));assertEquals(1,x.entityCount);assertEquals(1,x.entries().size());assertNull(x.entries().get(0).body());assertFalse(x.entries().get(0).detail().isEmpty());
        }
        for(String source:new String[]{"todo","unscheduled_todo","note_entry","legacy_daily_note"})assertEquals("text",inspect(entity(row("\""+source+"\"","\"text\""))).entries().get(0).body());
        for(String source:new String[]{"memo_note","memo_group"}){String field=source.equals("memo_note")?"body":"title";assertEquals("text",inspect(entity("{\"entity_id\":\"e\",\"source\":\""+source+"\",\""+field+"\":\"text\"}")).entries().get(0).body());}
        rejected(()->inspect(entity(row("\"todo\"","42"))));
        rejected(()->inspect(entity(row("\"todo\"","\"text\"")).replace("\"dirty\":false","\"dirty\":0")));
        rejected(()->inspect(entity(row("\"todo\"","\"text\"")).replace("\"entity_id\":\"e\"","\"entity_id\":\"other\"")));
        rejected(()->inspect(BASE.replace("\"drafts\":{}","\"drafts\":{\"slot\":null}")));
    }
    @Test public void highPrecisionUnknownNumbersAreAcceptedWithoutDoubleHashing()throws Exception{
        for(String number:new String[]{"9007199254740993","1234567890123456789012345678901234567890","1e999999","0.123456789012345678901234567890","-0"}){String data=extra(number);assertEquals(digest(bytes(data)),inspect(data).sha256());}
        assertNotEquals(inspect(extra("9007199254740992")).sha256(),inspect(extra("9007199254740993")).sha256());
        assertNotEquals(inspect(BASE).sha256(),inspect(BASE+" ").sha256());
    }
    @Test public void secretsInMetadataAndHistoricalRequestsAreNeverProjected()throws Exception{
        String secret="SYNTHETIC_SECRET_SENTINEL";String local=row("\"todo\"","\"safe text\"");
        String op="{\"op_id\":\"op\",\"entity_id\":\"e\",\"payload\":{\"password\":\""+secret+"\"},\"status\":\"frozen\",\"wire\":{\"headers\":{\"Authorization\":\""+secret+"\"}}}";
        String conflict="{\"entity_id\":\"e\",\"resolved\":false,\"local\":"+local+",\"baseline\":null,\"remote\":null,\"operation\":"+op+",\"reason\":\""+secret+"\"}";
        String json=entity(local).replace("\"operations\":[]","\"operations\":["+op+"]").replace("\"conflicts\":[]","\"conflicts\":["+conflict+"]").replace("\"drafts\":{}","\"drafts\":{\"access_token\":\""+secret+"\",\"normal\":\"\"}");
        NativeBackupInspection x=inspect(json);assertEquals(1,x.operationCount);assertEquals(1,x.conflictCount);assertEquals(2,x.draftCount);assertTrue(x.summary().contains("frozen 1"));
        assertFalse(x.summary().contains(secret));for(NativeBackupInspection.Entry e:x.entries()){assertFalse(e.label().contains(secret));assertFalse(e.detail().contains(secret));assertFalse(String.valueOf(e.body()).contains(secret));assertEquals(e.label(),e.toString());}
        assertNull(x.entries().get(1).body());assertEquals("",x.entries().get(2).body());
        String invalid=json.replace("\"dirty\":false","\"dirty\":\""+secret+"\"");IOException failure=rejected(()->inspect(invalid));assertTrue(failure instanceof NativeBackupInspection.InspectionException);assertFalse(failure.getMessage().contains(secret));
    }
    @Test public void depthArrayObjectAndNodeLimitsAreEnforcedAtBoundaries()throws Exception{
        String nested="null";for(int i=0;i<62;i++)nested="["+nested+"]";inspect(extra(nested));final String over="["+nested+"]";rejected(()->inspect(extra(over)));
        inspect(extra(array(10000)));rejected(()->inspect(extra(array(10001))));
        StringBuilder object=new StringBuilder("{");for(int i=0;i<10000;i++){if(i>0)object.append(',');object.append('"').append(i).append("\":null");}object.append('}');inspect(extra(object.toString()));final String tooMany=object.substring(0,object.length()-1)+",\"extra\":null}";rejected(()->inspect(extra(tooMany)));
        inspect(extra(nodes(199964)));rejected(()->inspect(extra(nodes(199965))));
    }
    static String array(int n){StringBuilder out=new StringBuilder("[");for(int i=0;i<n;i++){if(i>0)out.append(',');out.append("null");}return out.append(']').toString();}
    static String nodes(int n){StringBuilder out=new StringBuilder("[");for(int i=0;i<20;i++){if(i>0)out.append(',');int count=Math.min(10000,n);out.append(array(count));n-=count;}return out.append(']').toString();}
    @Test public void byteBoundsAndLargeBodyPreserveAllBytes()throws Exception{
        rejected(()->NativeBackupInspection.inspect(null));rejected(()->NativeBackupInspection.inspect(new byte[0]));rejected(()->NativeBackupInspection.inspect(new byte[NativeBackupInspection.MAX_BYTES+1]));
        byte[] exact=new byte[NativeBackupInspection.MAX_BYTES];Arrays.fill(exact,(byte)' ');byte[] base=bytes(BASE);System.arraycopy(base,0,exact,0,base.length);assertEquals(digest(exact),NativeBackupInspection.inspect(exact).sha256());
        String prefix=BASE.replace("\"drafts\":{}","\"drafts\":{\"slot\":\"%s\"}");char[] chars=new char[NativeBackupInspection.MAX_STRING_CHARS];Arrays.fill(chars,'x');String body=new String(chars);NativeBackupInspection large=inspect(String.format(prefix,body));assertEquals(body,large.entries().get(0).body());
    }
    @Test public void stringAndAggregateTextLimitsIncludeUnknownValuesAndKeys()throws Exception{
        char[] chars=new char[NativeBackupInspection.MAX_STRING_CHARS];Arrays.fill(chars,'x');String value=new String(chars);
        inspect(extra("\""+value+"\""));rejected(()->inspect(extra("\""+value+"x\"")));
        rejected(()->inspect(extra("{\""+value+"x\":null}")));
        inspect(extra("[\""+value+"\",\""+value+"\",\""+value+"\"]"));
        rejected(()->inspect(extra("[\""+value+"\",\""+value+"\",\""+value+"\",\""+value+"\"]")));
        char[] digits=new char[1024];Arrays.fill(digits,'9');String number=new String(digits);inspect(extra(number));rejected(()->inspect(extra(number+"9")));
        for(String invalid:new String[]{"\\u１２３４","\\uＡBCD","\\u٠٠٠١"})rejected(()->inspect(extra("\""+invalid+"\"")));
        byte[] sixteen=new byte[16*1024*1024];Arrays.fill(sixteen,(byte)' ');byte[] base=bytes(BASE);System.arraycopy(base,0,sixteen,0,base.length);assertEquals(digest(sixteen),NativeBackupInspection.inspect(sixteen).sha256());
    }
    @Test public void operationStatusAndReferencesAreValidatedWithoutExecuting()throws Exception{
        String template="{\"op_id\":\"id\",\"entity_id\":\"e\",\"payload\":{},\"status\":\"STATUS\"}";
        for(String status:new String[]{"queued","conflict","future"}){
            String json=entity(row("\"todo\"","\"ok\"")).replace("\"operations\":[]","\"operations\":["+template.replace("STATUS",status)+"]");NativeBackupInspection result=inspect(json);assertEquals(1,result.operationCount);assertTrue(result.summary().contains(status.equals("future")?"不支持的状态 1":status+" 1"));
        }
        for(String op:new String[]{template.replace("STATUS","frozen"),template.replace("\"id\"","\"\""),template.replace("\"entity_id\":\"e\"","\"entity_id\":\"missing\"")})rejected(()->inspect(entity(row("\"todo\"","\"ok\"")).replace("\"operations\":[]","\"operations\":["+op+"]")));
        rejected(()->inspect(entity(row("\"todo\"","\"ok\"")).replace("\"operations\":[]","\"operations\":["+template+","+template+"]")));
    }
    @Test public void workspaceCredentialsAndQueryAreNotShown()throws Exception{
        for(String origin:new String[]{"https://user:SECRET@example.test/","https://example.test/?token=SECRET","https://example.test/SECRET","https://example.test/#SECRET","http://SECRET.example.test"}){
            String workspace=",\"workspace\":{\"mode\":\"private\",\"account_id\":\"other\",\"scope_id\":\"other\",\"origin\":\""+origin+"\"}";
            String json=BASE.substring(0,BASE.length()-2)+workspace+"}}";NativeBackupInspection result=inspect(json);assertFalse(result.summary().contains("SECRET"));assertTrue(result.summary().contains("来源标识不一致"));assertTrue(result.summary().contains("来源地址不支持"));
        }
    }
    @Test public void boundedInputHandlesShortZeroReadsErrorsAndCancellation()throws Exception{
        byte[] content=bytes(BASE);InputStream shortReads=new ByteArrayInputStream(content){boolean zero=true;@Override public synchronized int read(byte[] b,int off,int len){if(zero){zero=false;return 0;}zero=true;return super.read(b,off,Math.min(len,3));}};assertArrayEquals(content,NativeBackupInspection.readBounded(shortReads));
        rejected(()->NativeBackupInspection.readBounded(null));
        rejected(()->NativeBackupInspection.readBounded(new InputStream(){public int read()throws IOException{throw new IOException("synthetic IO failure");}}));
        InputStream oversized=new InputStream(){long left=NativeBackupInspection.MAX_BYTES+1L;public int read(){return left-->0?0:-1;}public int read(byte[] b,int off,int len){if(left<=0)return -1;int n=(int)Math.min(left,len);Arrays.fill(b,off,off+n,(byte)0);left-=n;return n;}};rejected(()->NativeBackupInspection.readBounded(oversized));
        Thread.currentThread().interrupt();try{rejected(()->inspect(BASE));rejected(()->NativeBackupInspection.readBounded(new ByteArrayInputStream(content)));assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}
    }
}

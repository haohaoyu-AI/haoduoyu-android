package xyz.haoduoyu.personal.offline;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.Test;
import static org.junit.Assert.*;

/** All bytes are constructed synthetic fixtures; scanner never opens a repository or transport. */
public class NativeBackupArchiveScannerTest {
    static String source(String extra){return "{\n \"format\":\"haoduoyu-native-backup\",\"version\":1,\"exported_at\":\"2026-11-08T12:34:56Z\",\"state\":{\"schema\":1,\"account_id\":\"synthetic\",\"scope_id\":\"synthetic\",\"entities\":{},\"drafts\":{},\"conflicts\":[],\"operations\":[],\"ui\":{},\"manifest\":{},\"status\":{}"+extra+"}}\r\n";}
    static byte[] bytes(String s){return s.getBytes(StandardCharsets.UTF_8);}
    private static NativeBackupArchive.Statistics scan(String s)throws IOException{return NativeBackupArchiveScanner.scan(new ByteArrayInputStream(bytes(s)));}
    private static void rejected(String s)throws IOException{try{scan(s);fail("Expected rejection");}catch(IOException expected){assertFalse(expected.getMessage().contains("DO_NOT_LEAK"));}}
    @Test public void basicTypesCountsAndUnknownMetadataAreNonExecutable()throws Exception {
        String s=source(",\"future\":{\"wire\":{\"url\":\"https://DO_NOT_LEAK.invalid\"},\"upload_consented\":true}");
        NativeBackupArchive.Statistics result=scan(s);assertEquals(1,result.unknownStateFieldCount());assertEquals(0,result.operationCount());assertEquals("2026-11-08T12:34:56Z",result.exportedAt());
        s=s.replace("\"entities\":{}","\"entities\":{\"any\":{}}") .replace("\"drafts\":{}","\"drafts\":{\"empty\":\"\",\"unicode\":\"😀\\uD83D\\uDE00\"}")
                .replace("\"conflicts\":[]","\"conflicts\":[{}]").replace("\"operations\":[]","\"operations\":[{},{}]");
        result=scan(s);assertEquals(1,result.entityCount());assertEquals(2,result.draftCount());assertEquals(1,result.conflictCount());assertEquals(2,result.operationCount());
    }
    @Test public void everyRequiredFieldAndKnownContainerTypeIsChecked()throws Exception {
        String source=source("");
        for(String value:new String[]{source.replace("\"format\":\"haoduoyu-native-backup\"","\"format\":\"DO_NOT_LEAK\""),source.replace("\"version\":1","\"version\":1.0"),source.replace("\"schema\":1","\"schema\":2"),source.replace("2026-11-08T12:34:56Z","DO_NOT_LEAK"),source.replace("\"account_id\":\"synthetic\",",""),source.replace("\"state\":{","\"state\":[] ,\"x\":{ ")})rejected(value);
        for(String name:new String[]{"entities","drafts","ui","manifest","status"})rejected(source.replace("\""+name+"\":{}","\""+name+"\":[]"));
        for(String name:new String[]{"conflicts","operations"})rejected(source.replace("\""+name+"\":[]","\""+name+"\":{}"));
        for(String name:new String[]{"workspace","sync_stage","note_labels_v3","todo_features_v1"})rejected(source(",\""+name+"\":[]"));
        rejected(source.replace("\"drafts\":{}","\"drafts\":{\"slot\":null}"));
        rejected(source.replace("\"operations\":[]","\"operations\":[42]"));
        rejected(source.replace("\"entities\":{}","\"entities\":{\"slot\":[]}"));
    }
    @Test public void rejectsDuplicatesIncludingEscapedAndDeepUnknownKeys()throws Exception {
        rejected(source(",\"schema\":1"));rejected(source(",\"future\":{\"a\":1,\"\\u0061\":2}"));
        rejected(source("").replace("\"version\":1","\"version\":1,\"version\":1"));
    }
    @Test public void rejectsMalformedJsonUnicodeAndUtf8WithoutLeakingValues()throws Exception {
        for(String token:new String[]{"01","1.","1e","+1","NaN","Infinity","[1,]","{\"a\":1,}","\"\\uD800\"","\"\\uDC00\"","\"\\uD800x\"","\"\\x00\"","\"a\nq\""})rejected(source(",\"DO_NOT_LEAK\":"+token));
        rejected(source("")+"false");rejected(source("").substring(0,80));
        for(byte[] malformed:new byte[][]{{(byte)0xc0,(byte)0x80},{(byte)0xed,(byte)0xa0,(byte)0x80},{(byte)0xf4,(byte)0x90,(byte)0x80,(byte)0x80}}){
            byte[] prefix=bytes(source(",\"unknown\":\"PLACEHOLDER\""));int at=new String(prefix,StandardCharsets.UTF_8).indexOf("PLACEHOLDER");
            byte[] result=new byte[prefix.length-11+malformed.length];System.arraycopy(prefix,0,result,0,at);System.arraycopy(malformed,0,result,at,malformed.length);System.arraycopy(prefix,at+11,result,at+malformed.length,prefix.length-at-11);
            try{NativeBackupArchiveScanner.scan(new ByteArrayInputStream(result));fail();}catch(IOException expected){}
        }
    }
    @Test public void valuesAndHugeNumberLexemesHaveNoDisplayBudget()throws Exception {
        char[] chars=new char[5*1024*1024];java.util.Arrays.fill(chars,'a');String text=new String(chars);
        assertEquals(1,scan(source(",\"future\":\""+text+"\"")).unknownStateFieldCount());
        java.util.Arrays.fill(chars,'9');assertEquals(1,scan(source(",\"huge_integer\":"+new String(chars))).unknownStateFieldCount());
    }
    @Test public void refusesDepthItemsAndFieldNameBudgets()throws Exception {
        StringBuilder nested=new StringBuilder();for(int i=0;i<65;i++)nested.append('[');nested.append('0');for(int i=0;i<65;i++)nested.append(']');rejected(source(",\"future\":"+nested));
        char[] key=new char[4097];java.util.Arrays.fill(key,'k');rejected(source(",\""+new String(key)+"\":0"));
        StringBuilder list=new StringBuilder("[");for(int i=0;i<100001;i++){if(i>0)list.append(',');list.append('0');}list.append(']');rejected(source(",\"future\":"+list));
        StringBuilder keys=new StringBuilder(",\"future\":{");String suffix=new String(key,0,4000);
        for(int i=0;i<530;i++){if(i>0)keys.append(',');keys.append('"').append(i).append(suffix).append("\":0");}keys.append('}');rejected(source(keys.toString()));
    }
    @Test public void refusesMillionNodeBudgetAcrossContainers()throws Exception {
        StringBuilder nodes=new StringBuilder(",\"future\":[");for(int group=0;group<10;group++){if(group>0)nodes.append(',');nodes.append('[');for(int i=0;i<100000;i++){if(i>0)nodes.append(',');nodes.append('0');}nodes.append(']');}nodes.append(']');rejected(source(nodes.toString()));
    }
    @Test public void respectsCancellationBeforeAnyProjection()throws Exception {Thread.currentThread().interrupt();try{rejected(source(""));}finally{Thread.interrupted();}}

    private static String selected(){return "{\"coverage\":{\"kind\":\"selected_unit\",\"core\":\"not_included\",\"module\":\"ai_reports\",\"identity\":\"ai_reports\",\"other_units\":\"not_included_not_checked\",\"other_modules\":\"not_included_not_checked\"},\"module_copy\":{\"status\":\"present\",\"captured_at\":\"2026-11-08T12:34:56Z\",\"entries\":[{\"identity\":\"ai_reports\",\"saved_at\":0,\"provenance\":{},\"data\":{}}]},\"format\":\"haoduoyu-native-module-backup\",\"version\":1,\"exported_at\":\"2026-11-08T12:34:56Z\"}";}
    @Test public void selectedFormatAllowsFormatLastAndDeclaresNoCore()throws Exception{
        NativeBackupArchive.Statistics stats=scan(selected());assertFalse(stats.hasCore());assertEquals("haoduoyu-native-module-backup",stats.format());
        assertEquals("ai_reports",stats.module());assertEquals("ai_reports",stats.identity());assertTrue(stats.coverageSummary().contains("核心记录未包含"));assertFalse(stats.coverageSummary().contains("实体 0"));
        assertTrue(scan(source("")).hasCore());
    }
    @Test public void selectedCoverageMustBeExplicitAndEntryMustBePresentAndUnique()throws Exception{
        for(String value:new String[]{selected().replace("not_included_not_checked","absent"),selected().replace("selected_unit","complete"),
                selected().replace("\"status\":\"present\"","\"status\":\"absent\""),selected().replace("\"identity\":\"ai_reports\",\"saved_at\"","\"identity\":\"other\",\"saved_at\""),
                selected().replace("\"saved_at\":0","\"saved_at\":0.0"),selected().replace("\"provenance\":{}","\"provenance\":null"),
                selected().replace("\"data\":{}","\"data\":[]"),selected().replace("\"entries\":[{","\"entries\":[{}, {"),
                selected().replace("\"coverage\":{","\"coverage\":{\"extra_claim\":true,"),selected().replace("\"module_copy\":{","\"module_copy\":{\"review\":{},")})rejected(value);
        rejected(selected().replace("\"module_copy\":{","\"module_copy\":{\"selected_scope\":\""+new String(new char[64]).replace('\0','a')+"\","));
    }
    @Test public void selectedRootCannotMixFakeCoreOrOtherKnownModuleContainer()throws Exception{
        String state=source("").substring(source("").indexOf("\"state\":"));state=state.substring(0,state.lastIndexOf('}'));
        rejected(selected().replaceFirst("\\{","{"+java.util.regex.Matcher.quoteReplacement(state)+","));
        for(String key:new String[]{"review","ai_reports","reminders","diagnosis","independent_modules"})rejected(selected().replaceFirst("\\{","{\""+key+"\":{},"));
    }
    @Test public void selectedDuplicatesAndInvalidTypesStayStrictAtEveryDepth()throws Exception{
        rejected(selected().replace("\"core\":\"not_included\"","\"core\":\"not_included\",\"co\\u0072e\":\"not_included\""));
        rejected(selected().replace("\"data\":{}","\"data\":{\"future\":{\"x\":1,\"\\u0078\":2}}"));
        for(String key:new String[]{"coverage","module_copy"})rejected(selected().replace("\""+key+"\":{","\""+key+"\":null,\"unused\":{"));
    }
    @Test public void legacyUnknownCoverageAndModuleCopyNamesRemainUninterpreted()throws Exception{
        String base=source("");String head=base.substring(0,base.lastIndexOf('}')),tail=base.substring(base.lastIndexOf('}'));
        for(String value:new String[]{"null","[]","42","{\"kind\":false,\"module\":{},\"entries\":null,\"status\":[],\"selected_scope\":7}"}){
            assertTrue(scan(head+",\"coverage\":"+value+",\"module_copy\":"+value+tail).hasCore());
        }
        String large=new String(new char[10000]).replace('\0','x'),digits=new String(new char[10000]).replace('\0','9');
        assertTrue(scan(head+",\"coverage\":{\"identity\":\""+large+"\"},\"module_copy\":{\"entries\":[{\"saved_at\":"+digits+"}]}"+tail).hasCore());
    }
    @Test public void unknownSelectedRootNumbersRemainUnmaterialized()throws Exception{
        assertFalse(scan(selected().replaceFirst("\\{","{\"future\":1e99999999999999999999999999999999999999999,")).hasCore());
    }
}

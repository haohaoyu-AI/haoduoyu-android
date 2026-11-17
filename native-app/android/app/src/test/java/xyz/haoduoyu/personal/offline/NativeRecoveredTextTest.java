package xyz.haoduoyu.personal.offline;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.Test;
import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.offline.NativeBackupInspectionTest.*;

/** Pure synthetic formats; no Android, credentials, database, source files or network. */
public class NativeRecoveredTextTest {
    static NativeBackupInspection one(String jsonBody)throws IOException{return inspect(BASE.replace("\"drafts\":{}","\"drafts\":{\"synthetic-slot\":"+jsonBody+"}"));}
    static NativeRecoveredText value(String jsonBody)throws IOException{return NativeRecoveredText.selection(NativeRecoveredTextStore.newActionId(),one(jsonBody),0,1770000000000L);}
    static String encoded(NativeRecoveredText text)throws IOException{return new String(text.encode(),StandardCharsets.UTF_8);}
    static NativeRecoveredText decode(String text)throws IOException{return NativeRecoveredText.decode(bytes(text));}

    @Test public void emptyIsValidAndHasNewIndependentIdentity()throws Exception {
        NativeRecoveredText empty=value("\"\"");assertEquals("",empty.body());
        assertTrue(NativeRecoveredTextStore.validActionId(empty.id()));assertEquals(1,empty.sourceOrdinal());
        assertEquals(NativeRecoveredText.Kind.DRAFT,empty.kind());assertEquals("草稿槽正文 · 检查项 1",empty.label());
        assertEquals(empty.body(),NativeRecoveredText.decode(empty.encode()).body());assertNotEquals(value("\"\"").id(),empty.id());
        assertFalse(encoded(empty).contains("synthetic-slot"));assertFalse(encoded(empty).contains("synthetic-account"));
        assertFalse(encoded(empty).contains("LegacyRestoredDraft"));
    }
    @Test public void exactUnicodeWhitespaceControlsAndNormalizationAreUnchanged()throws Exception {
        NativeRecoveredText text=value("\" 空格\\n\\r\\t汉字😀e\\u0301é\\u0000\\u0001\\b\\f\\\\\\\"\\u202e结束 \"");
        String expected=" 空格\n\r\t汉字😀e\u0301é\u0000\u0001\b\f\\\"\u202e结束 ";
        assertEquals(expected,text.body());assertEquals(expected,NativeRecoveredText.decode(text.encode()).body());
        assertEquals(expected.length(),NativeRecoveredText.decode(text.encode()).body().length());
    }
    @Test public void projectionUsesWholeEntryIndexNotKindLocalIndex()throws Exception {
        String json=entity(row("\"todo\"","\"entity body\"")).replace("\"drafts\":{}","\"drafts\":{\"unsafe-looking-slot\":\"draft body\"}");
        NativeBackupInspection inspection=inspect(json);
        NativeRecoveredText first=NativeRecoveredText.selection(NativeRecoveredTextStore.newActionId(),inspection,0,0);
        NativeRecoveredText second=NativeRecoveredText.selection(NativeRecoveredTextStore.newActionId(),inspection,1,0);
        assertEquals(NativeRecoveredText.Kind.ENTITY,first.kind());assertEquals(2,second.sourceOrdinal());assertEquals("draft body",second.body());
        assertFalse(encoded(second).contains("unsafe-looking-slot"));
    }
    @Test public void nullUnsupportedAndInvalidSelectionAreRejected()throws Exception {
        String id=NativeRecoveredTextStore.newActionId();
        rejected(()->NativeRecoveredText.selection(id,null,0,0));rejected(()->NativeRecoveredText.selection(id,one("\"x\""),-1,0));
        rejected(()->NativeRecoveredText.selection(id,one("\"x\""),1,0));
        rejected(()->NativeRecoveredText.selection(id,inspect(entity(row("\"todo\"","null"))),0,0));
        rejected(()->NativeRecoveredText.selection(id,inspect(entity(row("\"unknown\"","\"x\""))),0,0));
        rejected(()->NativeRecoveredText.selection(id,inspect(BASE.replace("\"drafts\":{}","\"drafts\":{\"access_token\":\"SYNTHETIC\"}")),0,0));
    }
    @Test public void noPrivilegeOrOriginMetadataIsInherited()throws Exception {
        String data=entity(row("\"todo\"","\"body only\""));
        data=data.replace("\"operations\":[]","\"operations\":[{\"op_id\":\"synthetic-op\",\"entity_id\":\"e\",\"payload\":{},\"status\":\"frozen\",\"wire\":{\"headers\":{\"synthetic\":\"NOT_A_CREDENTIAL\"}}}]");
        NativeRecoveredText copy=NativeRecoveredText.selection(NativeRecoveredTextStore.newActionId(),inspect(data),0,0);
        String output=encoded(copy);
        for(String forbidden:new String[]{"account_id","scope_id","entity_id","operation","wire","upload","origin","synthetic-op","NOT_A_CREDENTIAL"})assertFalse(forbidden,output.contains(forbidden));
    }
    @Test public void duplicateUnknownNestedAndIncompleteJsonAreRejected()throws Exception {
        String source=encoded(value("\"whole body\""));
        rejected(()->decode(source.replace("\"version\":1","\"version\":1,\"version\":1")));
        rejected(()->decode(source.replace("\"version\":1","\"version\":1,\"\\u0076ersion\":1")));
        for(String added:new String[]{"\"account_id\":\"x\"","\"wire\":{}","\"state\":[]","\"upload_allowed\":true","\"extra\":null"})rejected(()->decode(source.substring(0,source.length()-1)+","+added+"}"));
        for(String bad:new String[]{source+"{}",source+" null","\ufeff"+source,source.substring(1),source.replace("\"version\":1,",""),source.substring(0,source.length()-1)+",}"})rejected(()->decode(bad));
        for(int i=0;i<source.length();i++){final String part=source.substring(0,i);rejected(()->decode(part));}
        assertEquals("whole body",decode(" \n"+source+" \r\t").body());
    }
    @Test public void exactIntegerTypesRequiredWithoutCoercion()throws Exception {
        String source=encoded(value("\"x\""));
        for(String key:new String[]{"version","source_ordinal"})for(String replacement:new String[]{"\"1\"","true","null","1.0","1e0","01","+1","-0","9223372036854775808","[]","{}"})rejected(()->decode(source.replace("\""+key+"\":1","\""+key+"\":"+replacement)));
        rejected(()->decode(source.replace("1770000000000","253402300800000")));
        for(String replacement:new String[]{"null","true","0","[]","{}"})rejected(()->decode(source.replace("\"body\":\"x\"","\"body\":"+replacement)));
    }
    @Test public void strictUtf8SurrogatesAndEscapes()throws Exception {
        String source=encoded(value("\"x\""));
        for(String invalid:new String[]{"\\uD800","\\uDC00","\\uD800x","\\u１２３４","\\uZZZZ","\\v","line\nfeed"})rejected(()->decode(source.replace("\"body\":\"x\"","\"body\":\""+invalid+"\"")));
        for(byte[] invalid:new byte[][]{{(byte)0xc0,(byte)0xaf},{(byte)0xed,(byte)0xa0,(byte)0x80},{(byte)0x80}}){byte[] data=bytes(source);data[0]=invalid[0];rejected(()->NativeRecoveredText.decode(data));}
    }
    @Test public void digestIdentityKindAndControlledLabelAreVerified()throws Exception {
        NativeRecoveredText text=value("\"original\"");String source=encoded(text);
        for(String modified:new String[]{source.replace("original","modified"),source.replace("\"source_kind\":\"DRAFT\"","\"source_kind\":\"wire\""),source.replace(text.label(),"arbitrary source label"),source.replace(text.sourceSha256(),"g"+text.sourceSha256().substring(1)),source.replace(NativeRecoveredText.FORMAT,"legacy-restored-draft"),source.replace("\"version\":1","\"version\":2")})rejected(()->decode(modified));
        assertTrue(NativeRecoveredText.NOTICE.contains("不证明真实性"));
    }
    @Test public void maximumBodyAndRecordByteBudgetsAreExact()throws Exception {
        char[] chars=new char[NativeBackupInspection.MAX_STRING_CHARS];Arrays.fill(chars,'x');String body=new String(chars);
        NativeRecoveredText text=value("\""+body+"\"");assertEquals(body,NativeRecoveredText.decode(text.encode()).body());
        byte[] padded=new byte[NativeRecoveredText.MAX_BYTES];Arrays.fill(padded,(byte)' ');byte[] source=value("\"small\"").encode();System.arraycopy(source,0,padded,0,source.length);
        assertEquals("small",NativeRecoveredText.decode(padded).body());rejected(()->NativeRecoveredText.decode(Arrays.copyOf(padded,padded.length+1)));
        String over=encoded(value("\"x\"")).replace("\"body\":\"x\"","\"body\":\""+body+"x\"");rejected(()->decode(over));
    }
    @Test public void sameSelectionIncludesFingerprintIndexKindAndExactText()throws Exception {
        String id=NativeRecoveredTextStore.newActionId();NativeBackupInspection a=one("\"a\"");
        NativeRecoveredText first=NativeRecoveredText.selection(id,a,0,0), same=NativeRecoveredText.selection(id,a,0,1);
        assertTrue(first.sameSelection(same));assertFalse(first.sameSelection(NativeRecoveredText.selection(id,one("\"b\""),0,0)));
        assertFalse(first.sameSelection(NativeRecoveredText.selection(NativeRecoveredTextStore.newActionId(),a,0,0)));
    }
    @Test public void interruptionNeverReturnsPartialTextAndPreservesInterrupt()throws Exception {
        NativeRecoveredText text=value("\"x\"");byte[] bytes=text.encode();Thread.currentThread().interrupt();
        try{rejected(()->NativeRecoveredText.decode(bytes));rejected(text::encode);assertTrue(Thread.currentThread().isInterrupted());}finally{Thread.interrupted();}
    }
}

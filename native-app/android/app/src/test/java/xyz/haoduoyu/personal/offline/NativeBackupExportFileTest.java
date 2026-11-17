package xyz.haoduoyu.personal.offline;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Synthetic, private-directory fixtures only. No repository mutation or network API. */
public class NativeBackupExportFileTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final String TIME = "2026-11-08T11:12:13Z";
    private JSONObject state(String body) throws Exception {
        return new JSONObject().put("schema",1).put("entities",new JSONObject()).put("operations",new JSONArray())
                .put("conflicts",new JSONArray()).put("drafts",new JSONObject().put("composer:test",body))
                .put("workspace",new JSONObject().put("upload_consented",true)).put("sync_stage",new JSONObject())
                .put("note_labels_v3",new JSONObject()).put("todo_features_v1",new JSONObject());
    }
    private String stage(File directory, JSONObject state) throws Exception { return NativeBackupExportFile.stage(directory,state,TIME); }
    @Test public void exactV1EnvelopeKeepsFullStateAndUnicodeWithoutAddingAuthentication() throws Exception {
        File directory=temporary.newFolder();JSONObject original=state("中文😀\n普通正文提到密码 password，不是凭据字段\u0000");
        String before=original.toString(),token=stage(directory,original);
        JSONObject backup=new JSONObject(new String(NativeBackupExportFile.read(directory,token),StandardCharsets.UTF_8));
        assertEquals(4,backup.length());assertEquals("haoduoyu-native-backup",backup.getString("format"));assertEquals(1,backup.getInt("version"));assertEquals(TIME,backup.getString("exported_at"));
        assertEquals(before,backup.getJSONObject("state").toString());assertEquals(before,original.toString());assertFalse(backup.has("sha256"));
        NativeBackupExportFile.discard(directory,token);assertEquals(0,directory.list().length);
    }
    @Test public void supportsMoreThanSixteenMiBWithoutOldDraftLimit() throws Exception {
        File directory=temporary.newFolder();char[] text=new char[16*1024*1024+17];Arrays.fill(text,'x');String token=stage(directory,state(new String(text)));
        byte[] content=NativeBackupExportFile.read(directory,token);assertTrue(content.length>16*1024*1024);assertTrue(content.length<NativeBackupExportFile.MAX_BYTES);
    }
    @Test public void byteLimitAllowsExactFortyMiBAndRejectsOneByteMoreWithoutTruncation() throws Exception {
        File directory=temporary.newFolder();String token=stage(directory,state(""));int overhead=NativeBackupExportFile.read(directory,token).length;NativeBackupExportFile.discard(directory,token);
        char[] text=new char[NativeBackupExportFile.MAX_BYTES-overhead];Arrays.fill(text,'x');
        token=stage(directory,state(new String(text)));assertEquals(NativeBackupExportFile.MAX_BYTES,NativeBackupExportFile.read(directory,token).length);NativeBackupExportFile.discard(directory,token);
        try{stage(directory,state(new String(text)+"x"));fail();}catch(NativeBackupExportFile.TooLarge expected){}
        assertEquals(0,directory.list().length);
    }
    @Test public void utf8AndEscapedControlsCountAsActualOutputBytes() throws Exception {
        File directory=temporary.newFolder();char[] text=new char[8*1024*1024];Arrays.fill(text,'\u0001');
        try{stage(directory,state(new String(text)));fail();}catch(NativeBackupExportFile.TooLarge expected){}
        assertEquals(0,directory.list().length);
    }
    @Test public void invalidSurrogatesFailWithoutSilentlyReplacingOriginal() throws Exception {
        for(String invalid:new String[]{"a\uD800","\uDC00b"}){
            File directory=temporary.newFolder();JSONObject original=state(invalid);
            try{stage(directory,original);fail();}catch(IOException expected){}
            assertEquals(invalid,original.getJSONObject("drafts").getString("composer:test"));assertEquals(0,directory.list().length);
        }
    }
    @Test public void rejectsExplicitCredentialsInStateAndWireButNeverSearchesProse() throws Exception {
        for(String key:new String[]{"password","access_token","Authorization","Cookie","X-CSRF-Token","api_key","session"}){
            File directory=temporary.newFolder();JSONObject original=state("ordinary password prose").put("unknown",new JSONObject().put(key,"SYNTHETIC_SECRET_VALUE"));
            try{stage(directory,original);fail(key);}catch(NativeBackupExportFile.Credentials expected){assertFalse(expected.getMessage().contains("SYNTHETIC_SECRET_VALUE"));}
            assertEquals("SYNTHETIC_SECRET_VALUE",original.getJSONObject("unknown").getString(key));assertEquals(0,directory.list().length);
        }
        File directory=temporary.newFolder();JSONObject allowed=state("密码和 cookie 是本文讨论的词").put("operations",new JSONArray().put(new JSONObject().put("wire",new JSONObject().put("headers",new JSONObject().put("X-Note-Labels-Version","3")))));
        assertNotNull(stage(directory,allowed));
        allowed.getJSONArray("operations").getJSONObject(0).getJSONObject("wire").put("headers",new JSONObject().put("X-Session-ID","SYNTHETIC_SECRET_VALUE"));
        try{stage(directory,allowed);fail();}catch(NativeBackupExportFile.Credentials expected){}
    }
    @Test public void missingTruncatedAndSameLengthAlteredFilesAreRejected() throws Exception {
        for(int mode=0;mode<3;mode++){
            File directory=temporary.newFolder();String token=stage(directory,state("immutable"));File file=new File(directory,token+".json");byte[] bytes=Files.readAllBytes(file.toPath());
            if(mode==0)assertTrue(file.delete());else{if(mode==1)bytes=Arrays.copyOf(bytes,bytes.length-1);else bytes[0]='[';Files.write(file.toPath(),bytes);}
            try{NativeBackupExportFile.read(directory,token);fail();}catch(IOException expected){}
        }
    }
    @Test public void rejectsMalformedTokensSymlinksAndInvalidMetadata() throws Exception {
        File directory=temporary.newFolder();for(String token:new String[]{"","../outside","00000000-0000-0000-0000-000000000000/../x","not-a-token"}){
            try{NativeBackupExportFile.read(directory,token);fail();}catch(IOException expected){}NativeBackupExportFile.discard(directory,token);
        }
        String token=stage(directory,state("safe"));Files.write(new File(directory,token+".meta").toPath(),new byte[300]);
        try{NativeBackupExportFile.read(directory,token);fail();}catch(IOException expected){}
        NativeBackupExportFile.discard(directory,token);
        File outside=temporary.newFile();Files.write(outside.toPath(),"must remain".getBytes(StandardCharsets.UTF_8));
        Files.createSymbolicLink(new File(directory,token+".json").toPath(),outside.toPath());NativeBackupExportFile.discard(directory,token);
        assertEquals("must remain",new String(Files.readAllBytes(outside.toPath()),StandardCharsets.UTF_8));
    }
    @Test public void depthCyclesAndUnsupportedTypesFailClosed() throws Exception {
        File directory=temporary.newFolder();JSONObject deep=state("body"),cursor=deep;
        for(int i=0;i<66;i++){JSONObject next=new JSONObject();cursor.put("next",next);cursor=next;}
        try{stage(directory,deep);fail();}catch(NativeBackupExportFile.TooLarge expected){}
        JSONObject cycle=state("body");cycle.put("cycle",cycle);
        try{stage(directory,cycle);fail();}catch(NativeBackupExportFile.TooLarge expected){}
        try{stage(directory,state("body").put("unknown",new Object()));fail();}catch(IOException expected){}
        assertEquals(0,directory.list().length);
    }
    @Test public void readRejectsInvalidUtf8EvenWhenCacheDigestMatches() throws Exception {
        File directory=temporary.newFolder();String token=stage(directory,state("body"));byte[] invalid=new byte[]{(byte)0xc0,(byte)0xaf};
        Files.write(new File(directory,token+".json").toPath(),invalid);byte[] digest=java.security.MessageDigest.getInstance("SHA-256").digest(invalid);StringBuilder hash=new StringBuilder();
        for(byte b:digest)hash.append(String.format(java.util.Locale.ROOT,"%02x",b&255));
        String meta="native-backup-cache-v1\n"+token+"\n2\n"+hash+"\n";Files.write(new File(directory,token+".meta").toPath(),meta.getBytes(StandardCharsets.US_ASCII));
        try{NativeBackupExportFile.read(directory,token);fail();}catch(java.nio.charset.CharacterCodingException expected){}
    }
    @Test public void staleDeletedSelectionCannotBeReadAgain() throws Exception {
        File directory=temporary.newFolder();String token=stage(directory,state("old copy"));byte[] frozen=NativeBackupExportFile.read(directory,token);NativeBackupExportFile.discard(directory,token);
        assertTrue(frozen.length>0);try{NativeBackupExportFile.read(directory,token);fail();}catch(IOException expected){}
    }
}

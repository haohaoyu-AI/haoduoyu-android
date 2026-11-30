package xyz.haoduoyu.personal.modules;

import android.app.Application;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
public final class ContentReviewLocalStoreTest {
    public static class SyntheticApplication extends Application {
        private File directory;
        @Override public File getNoBackupFilesDir(){if(directory==null)directory=new File(System.getProperty("java.io.tmpdir"),"content-review-local-"+UUID.randomUUID());if(!directory.isDirectory()&&!directory.mkdirs())throw new IllegalStateException();return directory;}
    }
    static ModuleData dataset() throws Exception {
        return ReviewReader.read(new ReviewReaderTest.Fake((path,call)->{
            for(String resource:ReviewReader.RESOURCES)if(path.startsWith("/api/v1/review/"+resource+"?"))return ReviewReaderTest.goldenPage(resource);
            throw new AssertionError(path);
        }),"V字");
    }
    @Test public void completeLocalRoundTripKeepsOriginalFieldsAndNeedsNoOnlineIdentity()throws Exception {
        ModuleData data=dataset();ContentReviewLocalStore store=new ContentReviewLocalStore(RuntimeEnvironment.getApplication());
        store.save("V字",data,12,"user_import");ContentReviewLocalStore.Entry copy=store.read("V字");
        assertEquals(data.payload.toString(),copy.data.payload.toString());assertEquals("user_import",copy.source);assertEquals("",copy.verifiedSourceScope);
        assertNull(store.read("另一个账号"));
    }
    @Test public void importAndExportHaveOneCompleteDocumentedFormat()throws Exception {
        ModuleData original=dataset();JSONObject envelope=ContentReviewLocalStore.exportData(original,"V字");
        ModuleData restored=ContentReviewLocalStore.importData(new ByteArrayInputStream(envelope.toString().getBytes(StandardCharsets.UTF_8)),"V字");
        assertEquals(original.payload.toString(),restored.payload.toString());
        try{ContentReviewLocalStore.importData(new ByteArrayInputStream(envelope.toString().getBytes(StandardCharsets.UTF_8)),"别的账号");fail();}catch(IOException expected){}
    }
    @Test public void partialAndDamagedNewDataNeverReplaceCompleteFile()throws Exception {
        ModuleData original=dataset();ContentReviewLocalStore store=new ContentReviewLocalStore(RuntimeEnvironment.getApplication());store.save("V字",original,12,"user_import");
        try{store.save("V字",new ModuleData(original.payload,false,"partial"),13,"user_import");fail();}catch(IOException expected){}
        JSONObject incomplete=new JSONObject(original.payload.toString());incomplete.remove("snapshots");
        try{store.save("V字",ModuleData.complete(incomplete),14,"user_import");fail();}catch(IOException expected){}
        assertEquals(12,store.read("V字").savedAt);
    }
    @Test public void remoteCopyRequiresFreshVerifiedScopeAndDoesNotCreateLoginState()throws Exception {
        ContentReviewLocalStore store=new ContentReviewLocalStore(RuntimeEnvironment.getApplication());
        try{store.save("V字",dataset(),12,"explicit_remote_read");fail();}catch(IOException expected){}
        assertEquals("synthetic-verified-scope",store.save("V字",dataset(),12,"explicit_remote_read","synthetic-verified-scope").verifiedSourceScope);
    }
    @Test @Config(sdk=35) public void updatedCopyAtomicallyReplacesOldV1AndKeepsBusinessFields() throws Exception {
        ContentReviewLocalStore store = new ContentReviewLocalStore(RuntimeEnvironment.getApplication());
        store.save("V字", dataset(), 10, "user_import");
        File dir = new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(), "native-content-review-v1");
        File original = dir.listFiles()[0];
        File backup = new File(original.getPath() + ".bak");
        Files.copy(original.toPath(), backup.toPath());
        JSONObject updated = dataset().payload;
        JSONObject article = updated.getJSONArray("articles").getJSONObject(0);
        article.put("title", "船队的第二次航行");
        JSONObject tags = new JSONObject().put(article.getString("id"), new JSONObject().put("标题套路", "悬念"));
        updated.put(NativeReviewPatterns.DATA_KEY, new JSONObject().put("account", "V字").put("tags", tags)
                .put("dimensions", new JSONArray().put("标题套路")));
        updated.put("prompts", new JSONArray().put(new JSONObject().put("version", 2).put("content_md", "保留换行\n原文")));
        store.save("V字", ModuleData.complete(updated), 20, "user_import");
        ContentReviewLocalStore.Entry reread = new ContentReviewLocalStore(RuntimeEnvironment.getApplication()).read("V字");
        assertEquals(20, reread.savedAt);
        assertTrue(xyz.haoduoyu.personal.offline.JsonUtil.equal(updated, reread.data.payload));
        assertFalse(backup.exists());
        assertFalse(new File(original.getPath() + ".new").exists());
    }
    @Test public void crossAccountOrOrphanSnapshotsAndDuplicateIdsAreRejected()throws Exception {
        JSONObject original=dataset().payload,p=new JSONObject(original.toString());p.getJSONArray("articles").getJSONObject(0).put("account","别的账号");reject(p);
        p=new JSONObject(original.toString());p.getJSONArray("snapshots").getJSONObject(0).put("article_id",ReviewReaderTest.id(999999));reject(p);
        p=new JSONObject(original.toString());p.getJSONArray("articles").put(p.getJSONArray("articles").getJSONObject(0));reject(p);
    }
    @Test public void budgetMalformedUtf8AndTrailingDataAreNotSilentlyAccepted()throws Exception {
        JSONObject p=dataset().payload;p.put("extra",new String(new char[ContentReviewLocalStore.MAX_BYTES]).replace('\0','x'));reject(p);
        for(byte[] bytes:new byte[][]{{(byte)0xc3,(byte)0x28},"{}{}".getBytes(StandardCharsets.UTF_8)})try{ContentReviewLocalStore.importData(new ByteArrayInputStream(bytes),"V字");fail();}catch(Exception expected){}
    }
    @Test public void checksumFailurePreservesCorruptFileForRecovery()throws Exception {
        ContentReviewLocalStore store=new ContentReviewLocalStore(RuntimeEnvironment.getApplication());store.save("V字",dataset(),12,"user_import");
        File dir=new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-content-review-v1"),file=dir.listFiles()[0];JSONObject record=new JSONObject(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));record.put("sha256",new String(new char[64]).replace('\0','0'));Files.write(file.toPath(),record.toString().getBytes(StandardCharsets.UTF_8));
        try{store.read("V字");fail();}catch(IOException expected){}assertTrue(file.isFile());
    }
    @Test public void invalidUnicodeAndExcessiveDepthDoNotBecomeLossyCopies()throws Exception {
        JSONObject data=dataset().payload;data.put("bad_text",String.valueOf((char)0xd800));reject(data);
        StringBuilder deep=new StringBuilder();for(int i=0;i<70;i++)deep.append('[');for(int i=0;i<70;i++)deep.append(']');
        try{ContentReviewLocalStore.importData(new ByteArrayInputStream(deep.toString().getBytes(StandardCharsets.UTF_8)),"V字");fail();}catch(IOException expected){}
    }
    @Test public void untrustedUrlsAndNumberFormattingUseCurrentReviewRules()throws Exception {
        assertTrue(ContentReviewPresentation.safeHttpURL("https://example.invalid/article?a=1"));
        for(String unsafe:new String[]{"javascript:alert(1)","intent://sample","file:///data/private","https://user:password@example.invalid/","https://example.invalid/\npath","https://example.invalid/\u00a0path"})assertFalse(ContentReviewPresentation.safeHttpURL(unsafe));
        assertEquals("2.5",ContentReviewPresentation.fixed(2.55));assertEquals("0",ContentReviewPresentation.number(0));assertEquals("—",ContentReviewPresentation.number(JSONObject.NULL));
    }
    private void reject(JSONObject value)throws Exception{try{ContentReviewLocalStore.validate(value,"V字");fail("Incomplete or cross-account dataset accepted");}catch(IOException expected){}}
}

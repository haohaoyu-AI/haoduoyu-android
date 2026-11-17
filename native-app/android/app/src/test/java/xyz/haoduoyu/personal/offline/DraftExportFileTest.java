package xyz.haoduoyu.personal.offline;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public final class DraftExportFileTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    @Test public void privateSnapshotPreservesExactTextAndSurvivesASecondReader() throws Exception {
        File root = temporary.newFolder(); String body = "  标题😀\r\n正文\n\t";
        String token = DraftExportFile.stage(root, "text/plain", "草稿.txt", body);
        JSONObject a = DraftExportFile.read(root, token); a.put("content", "mutated caller copy");
        assertEquals(body, DraftExportFile.read(root, token).getString("content"));
        assertEquals("text/plain", DraftExportFile.read(root, token).getString("mime"));
        assertEquals("草稿.txt", DraftExportFile.read(root, token).getString("filename"));
    }
    @Test public void cancellationDiscardsOnlyTheSelectedTemporaryCopy() throws Exception {
        File root=temporary.newFolder();String first=DraftExportFile.stage(root,"text/plain","a.txt","one");
        String second=DraftExportFile.stage(root,"text/plain","b.txt","two");
        DraftExportFile.discard(root,first);DraftExportFile.discard(root,first);
        assertFalse(new File(root,first+".json").exists());assertEquals("two",DraftExportFile.read(root,second).getString("content"));
    }
    @Test public void corruptedContentIsRejectedRatherThanExported() throws Exception {
        File root=temporary.newFolder();String token=DraftExportFile.stage(root,"application/json","a.json","original");
        File file=new File(root,token+".json");JSONObject record=new JSONObject(new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8));
        record.put("content","corrupted");Files.write(file.toPath(),record.toString().getBytes(StandardCharsets.UTF_8));
        try {DraftExportFile.read(root,token);fail("corruption accepted");} catch(java.io.IOException expected) { }
    }
    @Test public void invalidTokenCannotReadOrDeleteOutsideThePrivateDirectory() throws Exception {
        File root=temporary.newFolder(),outside=temporary.newFile("outside.json");
        Files.write(outside.toPath(),"keep".getBytes(StandardCharsets.UTF_8));
        try {DraftExportFile.read(root,"../outside");fail("path accepted");} catch(java.io.IOException expected) { }
        DraftExportFile.discard(root,"../outside");assertTrue(outside.exists());
    }
    @Test public void unsupportedFormatsAndUnsafeFilenamesAreRejected() throws Exception {
        File root=temporary.newFolder();
        for(String mime:new String[]{"text/html","application/octet-stream"})try{DraftExportFile.stage(root,mime,"a.txt","x");fail();}catch(java.io.IOException expected){ }
        for(String name:new String[]{"../a.txt","a/b.txt","a\\b.txt","a\nb.txt"})try{DraftExportFile.stage(root,"text/plain",name,"x");fail();}catch(java.io.IOException expected){ }
        assertEquals(0,root.list().length);
    }
    @Test public void malformedUnicodeAndOversizedCopiesFailWithoutWritingAFile() throws Exception {
        File root=temporary.newFolder();
        for(String text:new String[]{String.valueOf((char)0xd800),String.valueOf((char)0xdc00)})try{DraftExportFile.stage(root,"text/plain","a.txt",text);fail("Lossy Unicode was accepted");}catch(java.io.IOException expected){ }
        char[] large=new char[8*1024*1024+1];java.util.Arrays.fill(large,'x');
        try{DraftExportFile.stage(root,"text/plain","a.txt",new String(large));fail("Oversize accepted");}catch(java.io.IOException expected){ }
        assertEquals(0,root.list().length);
    }
    @Test public void missingSnapshotIsAnExplicitFailure() throws Exception {
        try{DraftExportFile.read(temporary.newFolder(),"00000000-0000-4000-8000-000000000001");fail();}catch(java.io.IOException expected){ }
    }
}

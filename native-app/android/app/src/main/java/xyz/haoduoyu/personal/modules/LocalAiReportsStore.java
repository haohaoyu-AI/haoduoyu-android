package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONObject;
import org.json.JSONTokener;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import xyz.haoduoyu.personal.offline.JsonUtil;

/** An independent complete, explicitly imported device-owned report collection, not a remote identity cache. */
public final class LocalAiReportsStore {
    public static final long MAX_BYTES=20L*1024*1024;
    private static final Object LOCK=new Object();
    private final File file;
    public static final class Entry {
        public final ModuleData data;public final long importedAt;public final LocalRemindersStore.Origin origin;public final String sourceScope;
        private Entry(ModuleData data,long at,LocalRemindersStore.Origin origin,String scope){this.data=data;importedAt=at;this.origin=origin;sourceScope=scope;}
    }
    public LocalAiReportsStore(Context context){file=new File(context.getApplicationContext().getNoBackupFilesDir(),"native-local-ai-reports-v1.json");}
    /** Missing, valid empty, damaged and incomplete are all distinct. No network or ModuleCache is consulted. */
    public Entry read()throws IOException{
        synchronized(LOCK){
            if(!file.exists()&&!new File(file.getPath()+".bak").exists())return null;
            byte[] bytes;
            try(FileInputStream input=new AtomicFile(file).openRead();ByteArrayOutputStream output=new ByteArrayOutputStream()){
                byte[] buffer=new byte[8192];int count;
                while((count=input.read(buffer))!=-1){if(output.size()+(long)count>MAX_BYTES)throw new IOException("本机汇报副本超过读取上限");output.write(buffer,0,count);}bytes=output.toByteArray();
            }
            try{
                String text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
                JSONTokener tokener=new JSONTokener(text);Object parsed=tokener.nextValue();if(!(parsed instanceof JSONObject)||tokener.nextClean()!=0)throw new IOException("Invalid envelope");
                JSONObject envelope=(JSONObject)parsed;
                if(!Integer.valueOf(1).equals(envelope.opt("format_version"))||!(envelope.opt("imported_at") instanceof Number)||!(envelope.opt("origin") instanceof String)
                        ||!(envelope.opt("data") instanceof JSONObject)||!(envelope.opt("sha256") instanceof String)||!(envelope.opt("source_scope") instanceof String))throw new IOException("Incomplete envelope");
                long at=envelope.getLong("imported_at");if(at<=0||((Number)envelope.opt("imported_at")).doubleValue()!=at)throw new IOException("Invalid import time");
                ModuleData data=ModuleData.complete(envelope.getJSONObject("data"));AiDailyPresentation.validateReports(data);
                if(!JsonUtil.sha256(data.payload).equals(envelope.getString("sha256")))throw new IOException("Checksum mismatch");
                LocalRemindersStore.Origin origin=LocalRemindersStore.Origin.valueOf(envelope.getString("origin"));String scope=envelope.getString("source_scope");validateScope(scope,origin);return new Entry(data,at,origin,scope);
            }catch(Exception invalid){throw new IOException("本机 AI 汇报副本无法验证；原文件保留",invalid);}
        }
    }
    boolean backupPresent() throws IOException {
        synchronized(LOCK){return ModuleBackupSnapshot.stableFile(file,file.getParentFile());}
    }
    JSONObject backupSnapshot(ModuleBackupSnapshot.Budget budget) throws Exception {
        synchronized (LOCK) {
            boolean present = ModuleBackupSnapshot.stableFile(file, file.getParentFile());
            org.json.JSONArray entries = new org.json.JSONArray();
            if (present) {
                Entry entry = read();
                if (entry == null) throw new IOException("AI 汇报资料在冻结期间改变");
                JSONObject row = ModuleBackupSnapshot.entry("ai_reports", entry.importedAt,
                        new JSONObject().put("origin", entry.origin.name()).put("source_scope", entry.sourceScope), entry.data.payload);
                budget.add(row); entries.put(row);
            }
            return ModuleBackupSnapshot.section(present, entries);
        }
    }
    private static void validateScope(String scope,LocalRemindersStore.Origin origin)throws IOException{if(scope==null||scope.length()>1024||origin==LocalRemindersStore.Origin.VERIFIED_ONLINE&&scope.isEmpty())throw new IOException("Verified source scope required for an online import");}
    public Entry importComplete(ModuleData data,long at,LocalRemindersStore.Origin origin,String sourceScope)throws IOException{
        if(at<=0||origin==null)throw new IllegalArgumentException("Explicit import provenance required");validateScope(sourceScope,origin);final byte[] bytes;
        try{
            JSONObject payload=AiDailyPresentation.validateReports(data);
            bytes=new JSONObject().put("format_version",1).put("imported_at",at).put("origin",origin.name()).put("source_scope",sourceScope).put("sha256",JsonUtil.sha256(payload)).put("data",payload).toString().getBytes(StandardCharsets.UTF_8);
        }catch(Exception invalid){throw new IOException("仅能导入完整的 AI 汇报集合",invalid);}
        if(bytes.length>MAX_BYTES)throw new IOException("AI 汇报集合超过本机保存上限");
        synchronized(LOCK){
            if(Thread.currentThread().isInterrupted())throw new IOException("本机导入已取消");
            AtomicFile atomic=new AtomicFile(file);FileOutputStream output=null;
            try{output=atomic.startWrite();output.write(bytes);if(Thread.currentThread().isInterrupted())throw new IOException("本机导入已取消");atomic.finishWrite(output);output=null;}
            catch(Exception failure){if(output!=null)atomic.failWrite(output);throw new IOException("本机 AI 汇报未保存；原副本保留",failure);}return read();
        }
    }
}

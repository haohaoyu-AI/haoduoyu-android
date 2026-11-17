package xyz.haoduoyu.personal.modules;

import android.content.ContentResolver;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import xyz.haoduoyu.personal.offline.NativeBackupArchive;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;

/** Durable action identities, separate from temporary source selections and export permissions.
 * Workers retain application context only. No URI, body, credentials or repository state is saved
 * in receipts. Interrupted outcomes are observations, never permission to replay an operation. */
final class IndependentBackupActions {
    static final String PREFERENCES="independent-backup-actions";
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    interface Storage {
        NativeBackupArchive save(File dir,String id,NativeBackupArchiveStore.Prepared prepared)throws IOException;
        NativeBackupArchive read(File dir,String id)throws IOException;
        byte[] original(File dir,String id)throws IOException;
    }
    static Storage storage=new Storage(){
        public NativeBackupArchive save(File dir,String id,NativeBackupArchiveStore.Prepared prepared)throws IOException{return NativeBackupArchiveStore.save(dir,id,prepared);}
        public NativeBackupArchive read(File dir,String id)throws IOException{return NativeBackupArchiveStore.read(dir,id);}
        public byte[] original(File dir,String id)throws IOException{return NativeBackupArchiveStore.readOriginal(dir,id);}
    };
    interface Destination { OutputStream open(ContentResolver resolver,Uri uri)throws IOException; }
    static Destination destination=(resolver,uri)->resolver.openOutputStream(uri,"wt");
    static final class Save {
        final String id,sha;volatile String archiveId,message;
        volatile boolean done,verified,reviewed;
        Save(String id,String sha){this.id=id;this.sha=sha;archiveId=id;message="正在保留整份独立副本；离开页面不会重放提交。";}
    }
    static volatile Save save;
    private static final java.util.Set<String> activeExports=new java.util.HashSet<>();
    static SharedPreferences prefs(Context context){return context.getSharedPreferences(PREFERENCES,Context.MODE_PRIVATE);}
    private static String string(SharedPreferences values,String key,String missing){Object value=values.getAll().get(key);return value==null?missing:value instanceof String?(String)value:"";}
    private static int integer(SharedPreferences values,String key,int missing){Object value=values.getAll().get(key);return value==null?missing:value instanceof Integer?(Integer)value:0;}
    private static long number(SharedPreferences values,String key,long missing){Object value=values.getAll().get(key);return value==null?missing:value instanceof Long?(Long)value:0;}
    static File directory(Context context)throws IOException{return new File(context.getFilesDir().getCanonicalFile(),NativeBackupArchiveStore.DIRECTORY_NAME);}
    static File temporary(Context context)throws IOException{return new File(context.getFilesDir().getCanonicalFile(),NativeBackupArchiveStore.PREPARATION_DIRECTORY_NAME);}
    static boolean valid(String id){return NativeBackupArchiveStore.validActionId(id);}
    static boolean sha(String value){return value!=null&&value.matches("[a-f0-9]{64}");}
    static synchronized List<String> history(Context context,String binding){
        TreeSet<String> ids=new TreeSet<>();
        for(Map.Entry<String,?> item:prefs(context).getAll().entrySet())if(item.getKey().startsWith("save:")&&valid(item.getKey().substring(5))&&item.getValue() instanceof String&&sha((String)item.getValue())&&(binding.isEmpty()||binding.equals(item.getValue())))ids.add(item.getKey().substring(5));
        if(save!=null&&(binding.isEmpty()||binding.equals(save.sha)))ids.add(save.id);
        return new ArrayList<>(ids);
    }
    /** Malformed receipts are retained and block a fresh identity, rather than being silently ignored. */
    static synchronized boolean receiptsValid(Context context){
        for(Map.Entry<String,?> item:prefs(context).getAll().entrySet())if(item.getKey().startsWith("save:")&&(!valid(item.getKey().substring(5))||!(item.getValue() instanceof String)||!sha((String)item.getValue())))return false;
        return true;
    }
    static synchronized boolean canStart(Context context,String binding){return sha(binding)&&receiptsValid(context)&&history(context,binding).isEmpty()&&(save==null||save.done);}
    static synchronized boolean canRetry(String binding){return save!=null&&save.done&&save.reviewed&&!save.verified&&save.sha.equals(binding);}
    static synchronized boolean start(Context context,NativeBackupArchiveStore.Prepared prepared){
        String binding=prepared.metadata().sourceSha256();if(!canStart(context,binding))return false;
        Save action=new Save(NativeBackupArchiveStore.newActionId(),binding);save=action;
        write(context.getApplicationContext(),prepared,action);return true;
    }
    static synchronized boolean retry(Context context,NativeBackupArchiveStore.Prepared prepared,Save expected){
        if(save!=expected||!canRetry(prepared.metadata().sourceSha256()))return false;
        expected.done=false;expected.reviewed=false;expected.message="按本次明确确认，沿用原编号保留相同完整文件；不覆盖任何已保存档案。";
        write(context.getApplicationContext(),prepared,expected);return true;
    }
    private static void write(Context app,NativeBackupArchiveStore.Prepared prepared,Save action){
        Storage selected=storage;
        worker.submit(()->{
            try{
                if(!prefs(app).edit().putString("save:"+action.id,action.sha).putString("save-last",action.id).commit())throw new IOException("receipt");
                try{NativeBackupArchive result=selected.save(directory(app),action.id,prepared);action.archiveId=result.id();
                    if(!prefs(app).edit().putString("archive:"+action.id,result.id()).commit())throw new IOException("receipt");
                }catch(Exception unknown){/* A write may have committed before a failure. Verify only. */}
                verify(app,action,selected);
            }catch(Exception unavailable){action.message="保留结果尚未核实；操作编号保留，不会自动重试。请先只读核验原编号，再明确确认重试。";}
            finally{try{prepared.close();}catch(Exception ignored){}action.done=true;}
        });
    }
    static synchronized void review(Context context,String id){
        if(!valid(id)||(save!=null&&!save.done))return;
        String binding=string(prefs(context),"save:"+id,"");if(!sha(binding))return;
        Save action=new Save(id,binding);action.reviewed=true;action.message="正在只读核验原保存编号；不会重新保存。";save=action;
        Context app=context.getApplicationContext();Storage selected=storage;worker.submit(()->{try{verify(app,action,selected);}finally{action.done=true;}});
    }
    static synchronized void restore(Context context){
        if(save!=null)return;List<String> ids=history(context,"");
        // Several histories require explicit selection. Never guess from a last-used entry.
        if(ids.size()==1)review(context,ids.get(0));
    }
    private static void verify(Context app,Save action,Storage selected){
        try{
            String mapped=string(prefs(app),"archive:"+action.id,action.archiveId);
            if(!valid(mapped))throw new IOException("receipt");
            NativeBackupArchive stored=selected.read(directory(app),mapped);
            if(!mapped.equals(stored.id())||!action.sha.equals(stored.sourceSha256()))throw new IOException("identity");
            action.archiveId=stored.id();action.verified=true;action.message="已核验并保留整份所选备份文件，原始字节完整。只在本机独立存放，未合并、未覆盖、未同步。";
        }catch(Exception unknown){action.verified=false;action.message="保留结果尚未核实：文件可能缺失、未完成、损坏或存储不可用。不会生成新编号或自动重试；先只读核验原编号，再明确确认沿用它重试。";}
    }
    static final class Picker {
        final String token;final int request;
        Picker(String token,int request){this.token=token;this.request=request;}
    }
    /** Codes never wrap, so a late result cannot acquire a newer selection's authority. */
    static synchronized Picker newPicker(Context context,String kind,String source)throws IOException{
        SharedPreferences values=prefs(context);int request=integer(values,"picker-next",15000);
        if(request<15000||request>=65000)throw new IOException("picker limit");
        String id=NativeBackupArchiveStore.newActionId();
        if(!values.edit().putInt("picker-next",request+1).putInt("request:"+id,request).putString("kind:"+id,kind).putString("source:"+id,source).putString("state:"+id,"picker").commit())throw new IOException("receipt");
        return new Picker(id,request);
    }
    static synchronized Picker newExportPicker(Context context,NativeBackupArchive source)throws IOException{
        Picker result=newPicker(context,"export",source.id());
        if(!prefs(context).edit().putString("export-sha:"+result.token,source.sourceSha256()).putLong("export-length:"+result.token,source.sourceLength()).commit()){
            cancelPicker(context,result.token,"export");throw new IOException("receipt");
        }return result;
    }
    static synchronized int request(Context context,String token,String kind){return valid(token)&&kind.equals(string(prefs(context),"kind:"+token,""))?integer(prefs(context),"request:"+token,0):0;}
    static synchronized boolean pending(Context context,String token,String kind){return request(context,token,kind)>0&&"picker".equals(string(prefs(context),"state:"+token,""));}
    static synchronized boolean consume(Context context,String token,String kind,String next){
        return pending(context,token,kind)&&prefs(context).edit().putString("state:"+token,next).commit();
    }
    static synchronized void cancelPicker(Context context,String token,String kind){if(pending(context,token,kind))prefs(context).edit().putString("state:"+token,"cancelled").commit();}
    static synchronized boolean export(Context context,String token,Uri target){
        if(!isContent(target)||!pending(context,token,"export"))return false;
        String source=string(prefs(context),"source:"+token,"");String expectedSha=string(prefs(context),"export-sha:"+token,"");long expectedLength=number(prefs(context),"export-length:"+token,0);if(!valid(source)||!sha(expectedSha)||expectedLength<=0)return false;
        if(!consume(context,token,"export","working"))return false;
        Context app=context.getApplicationContext();Storage selected=storage;Destination output=destination;
        activeExports.add(token);
        worker.submit(()->{
            String outcome="unknown",message="导出结果尚未确认，目标文件可能不完整。请自行检查目标文件；不会自动重放写入，独立档案未改变。";
            try{
                // Validate/freeze full source BEFORE touching the target; never export a display projection.
                NativeBackupArchive original=selected.read(directory(app),source);
                if(!expectedSha.equals(original.sourceSha256())||expectedLength!=original.sourceLength())throw new IOException("source changed");
                byte[] bytes=selected.original(directory(app),source);
                if(bytes.length!=original.sourceLength()||!fingerprint(bytes).equals(original.sourceSha256()))throw new IOException("identity");
                try(OutputStream stream=output.open(app.getContentResolver(),target)){
                    if(stream==null)throw new IOException("destination");stream.write(bytes);stream.flush();
                }
                outcome="complete";message="整份原始文件已写入所选位置并正常关闭："+bytes.length+" 字节；来源 SHA-256："+original.sourceSha256()+"。没有修改独立档案。";
            }catch(Exception unknown){/* Preserve unknown state; do not retry or delete partial target. */}
            synchronized(IndependentBackupActions.class){
                prefs(app).edit().putString("state:"+token,outcome).putString("export-result:"+token,message).commit();activeExports.remove(token);
            }
        });return true;
    }
    private static String fingerprint(byte[] bytes)throws Exception{byte[] hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes);StringBuilder value=new StringBuilder(64);for(byte part:hash)value.append(String.format(java.util.Locale.ROOT,"%02x",part&255));return value.toString();}
    static boolean isContent(Uri uri){return uri!=null&&"content".equalsIgnoreCase(uri.getScheme())&&uri.getAuthority()!=null&&!uri.getAuthority().isEmpty();}
    static synchronized List<String> exportReceipts(Context context){
        Map<String,?> values=prefs(context).getAll();List<String> tokens=new ArrayList<>();
        for(Map.Entry<String,?> item:values.entrySet())if(item.getKey().startsWith("kind:")&&"export".equals(item.getValue())&&valid(item.getKey().substring(5)))tokens.add(item.getKey().substring(5));
        tokens.sort((a,b)->Integer.compare(integer(prefs(context),"request:"+b,0),integer(prefs(context),"request:"+a,0)));List<String> result=new ArrayList<>();
        for(String token:tokens){String state=string(prefs(context),"state:"+token,"");
            if("picker".equals(state)||"cancelled".equals(state))continue;
            if("working".equals(state)){result.add("导出编号 "+token+"："+(activeExports.contains(token)?"正在后台写入已选目标；尚未确认完成。":"上次导出结果未知，目标文件可能不完整；不会自动重放，请自行检查目标文件。"));}
            else result.add("导出编号 "+token+"："+string(prefs(context),"export-result:"+token,"导出收据无法核验；不会自动重放。"));
        }return result;
    }
    static synchronized boolean busy(){return save!=null&&!save.done||!activeExports.isEmpty();}
}

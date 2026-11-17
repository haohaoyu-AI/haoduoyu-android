package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.content.ContentResolver;
import android.content.SharedPreferences;
import android.net.Uri;
import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;
import xyz.haoduoyu.personal.offline.NativeBackupExportFile;

/** Durable single-export receipts. A write is consumed before touching its destination.
 * Only opaque IDs/checksums are persisted. Never reopen a URI after process death. */
final class ModuleBackupExportActions {
    static final ExecutorService worker=Executors.newSingleThreadExecutor();
    private static final Set<String> active=new HashSet<>();
    private static final Set<String> acknowledging=new HashSet<>();
    interface Destination {OutputStream open(ContentResolver resolver,Uri uri)throws Exception;}
    static Destination destination=(resolver,uri)->resolver.openOutputStream(uri,"wt");
    static SharedPreferences prefs(Context app){return app.getSharedPreferences("native-selected-module-exports-v1",Context.MODE_PRIVATE);}
    static File directory(Context app)throws IOException{return new File(app.getCacheDir().getCanonicalFile(),"selected-module-exports-v1");}
    static final class Receipt {
        final String id,stage,state,message;final int request;
        Receipt(String id,String stage,int request,String state,String message){this.id=id;this.stage=stage;this.request=request;this.state=state;this.message=message;}
        boolean pending(){return "picker".equals(state);}
        boolean inProgress(){return "writing".equals(state)||"acknowledging".equals(state);}
    }
    private static String string(SharedPreferences p,String key){Object v=p.getAll().get(key);return v instanceof String?(String)v:"";}
    static synchronized Receipt current(Context app){
        SharedPreferences p=prefs(app);String id=string(p,"last");if(id.isEmpty())return null;
        String stage=string(p,id+":stage"),state=string(p,id+":state");Object request=p.getAll().get(id+":request");
        if(acknowledging.contains(id))return new Receipt(id,stage,request instanceof Integer?(Integer)request:0,"acknowledging","正在清理本次冻结缓存…");
        if(!NativeBackupArchiveStore.validActionId(id)||!NativeBackupArchiveStore.validActionId(stage)||!(request instanceof Integer))return new Receipt(id,stage,0,"invalid","上次导出记录无法核对；未写入或自动重放，请先核对原文件。");
        if("writing".equals(state)&&!active.contains(id))return new Receipt(id,stage,(Integer)request,"unknown","上次写入结果未知，目标文件可能不完整；不会自动重试。请先检查目标文件。");
        return new Receipt(id,stage,(Integer)request,state,string(p,id+":message"));
    }
    static synchronized Receipt begin(Context app,String stage)throws Exception {
        Receipt old=current(app);if(old!=null)throw new IOException("先结束当前导出记录");
        byte[] bytes=NativeBackupExportFile.read(directory(app),stage);SharedPreferences p=prefs(app);Object raw=p.getAll().get("next");int request=raw==null?22000:raw instanceof Integer?(Integer)raw:0;
        if(request<22000||request>=65000)throw new IOException("文件选择编号已达安全上限");String id=NativeBackupArchiveStore.newActionId();
        if(!p.edit().putInt("next",request+1).putString("last",id).putString(id+":stage",stage).putInt(id+":request",request).putString(id+":state","picker").putString(id+":sha",hash(bytes)).putLong(id+":length",bytes.length).putString(id+":message","范围已完整冻结，请在系统保存器中选择位置；页面变化不会换成新资料。").commit())throw new IOException("无法保存导出收据");return current(app);
    }
    static synchronized boolean cancel(Context app,String id){Receipt r=current(app);if(r==null||!r.id.equals(id)||!r.pending())return false;boolean saved=prefs(app).edit().putString(id+":state","cancelled").putString(id+":message","已取消文件选择；本机资料保持不变。").commit();if(saved)discardLater(app,r.stage);return saved;}
    static synchronized boolean acknowledge(Context context,String id){
        Context app=context.getApplicationContext();Receipt r=current(app);
        if(r==null||!r.id.equals(id)||r.pending()||busy(id))return false;
        acknowledging.add(id);
        try{
            worker.execute(()->{
                boolean cleaned=false;
                try{
                    // Malformed historical receipts may have no safely identifiable cache file.
                    if(NativeBackupArchiveStore.validActionId(r.stage))NativeBackupExportFile.discardChecked(directory(app),r.stage);
                    cleaned=true;
                }catch(Exception failure){/* Keep the receipt available for another explicit attempt. */}
                finally{finishAcknowledgment(app,r,cleaned);}
            });
            return true;
        }catch(RejectedExecutionException unavailable){acknowledging.remove(id);return false;}
    }
    private static synchronized void finishAcknowledgment(Context app,Receipt r,boolean cleaned){
        try{
            SharedPreferences p=prefs(app);
            if(!r.id.equals(string(p,"last")))return;
            if(cleaned&&p.edit().remove("last").commit())return;
            String message=cleaned?"冻结缓存已清理，但导出记录未能结束；请再次确认。":"未能清理本次冻结缓存，导出记录仍保留。请再次确认；不会重新写入目标文件。";
            p.edit().putString("last",r.id).putString(r.id+":state",r.state).putString(r.id+":message",message).commit();
        }finally{acknowledging.remove(r.id);}
    }
    static synchronized boolean write(Context context,String id,int request,Uri uri){
        Context app=context.getApplicationContext();Receipt r=current(app);if(r==null||!r.id.equals(id)||r.request!=request||!r.pending()||uri==null||!"content".equalsIgnoreCase(uri.getScheme()))return false;
        if(!prefs(app).edit().putString(id+":state","writing").putString(id+":message","正在写入已冻结的单范围副本；不会重新读取业务库。").commit())return false;
        active.add(id);Destination target=destination;
        worker.submit(()->{boolean attempted=false;String state="failed",message="冻结副本无法核验，未打开目标文件；本机资料保留。";
            try{
                byte[] bytes=NativeBackupExportFile.read(directory(app),r.stage);SharedPreferences p=prefs(app);Object length=p.getAll().get(id+":length");
                if(!(length instanceof Long)||((Long)length)!=bytes.length||!hash(bytes).equals(string(p,id+":sha")))throw new IOException("Frozen identity mismatch");
                attempted=true;try(OutputStream output=target.open(app.getContentResolver(),uri)){if(output==null)throw new IOException("No stream");output.write(bytes);output.flush();}
                state="success";message="所选完整范围已写入系统保存位置。核心记录及其他范围未包含、未检查；请核对保存的文件。";
            }catch(Exception failure){if(attempted){state="unknown";message="导出结果未知，目标文件可能不完整；未自动重试。冻结副本仍保留，请先核对目标。";}}
            catch(OutOfMemoryError memory){state=attempted?"unknown":"failed";message=attempted?"写入期间内存不足，目标结果未知；没有自动重试。":"内存不足，未打开目标文件；本机资料保留。";}
            finally{
                boolean saved=false;try{saved=prefs(app).edit().putString(id+":state",state).putString(id+":message",message).commit();}catch(RuntimeException unavailable){/* Keep durable writing receipt: outcome remains unknown. */}
                finally{synchronized(ModuleBackupExportActions.class){active.remove(id);}}
                if(saved&&"success".equals(state))discard(app,r.stage);
            }
        });return true;
    }
    static synchronized boolean busy(String id){return active.contains(id)||acknowledging.contains(id);}
    private static void discardLater(Context context,String stage){Context app=context.getApplicationContext();try{worker.execute(()->discard(app,stage));}catch(java.util.concurrent.RejectedExecutionException closed){/* Keep private frozen cache if cleanup cannot run. */}}
    static void discard(Context app,String stage){try{NativeBackupExportFile.discard(directory(app),stage);}catch(Exception ignored){}}
    private static String hash(byte[] bytes)throws Exception{StringBuilder result=new StringBuilder();for(byte value:MessageDigest.getInstance("SHA-256").digest(bytes))result.append(String.format(Locale.ROOT,"%02x",value&255));return result.toString();}
}

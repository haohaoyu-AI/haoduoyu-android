package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.PersistableBundle;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import xyz.haoduoyu.personal.offline.NativeBackupArchive;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;
import xyz.haoduoyu.personal.offline.NativeBackupInspection;

/** Explicit SAF selection -> bounded private preparation -> separately confirmed full archive.
 * No database/runtime/network/login dependencies. Saved state contains random private references
 * and page numbers only. Preparation, durable preservation and export have separate lifecycles. */
public final class IndependentBackupsActivity extends Activity {
    public static final String NOTICE="整份本机备份文件的独立副本，不等于完整 App 备份。\n不含模块缓存、通知设置、独立恢复草稿／正文副本／整份备份副本或登录会话。已有数据不替换、不合并，不自动同步。队列和上传同意只封存为原始文字／JSON，不执行，也不继承授权。\nSHA-256 是本次文件指纹，不是来源认证；基础格式检查不是完整回导证明。未知字段保持原样，不自动读取或执行。\n每份最多 40 MiB，最多 8 份，已保留副本合计最多 256 MiB；准备另需最多约 40 MiB 临时空间。不自动删除已保留档案。";
    static final int PAGE_CHARS=4096;
    private static final String STAGED="independent_stage",SELECTED="independent_selected",IMPORT="independent_import",EXPORT="independent_export",ENTRY="independent_entry",PAGE="independent_page";
    interface Source {
        InputStream open(ContentResolver resolver,Uri uri,CancellationSignal cancellation)throws Exception;
        NativeBackupArchiveStore.Prepared prepare(File dir,String token,InputStream input)throws IOException;
        NativeBackupArchiveStore.Prepared reopen(File dir,String token)throws IOException;
        NativeBackupArchiveStore.Listing list(File dir)throws IOException;
        NativeBackupArchive read(File dir,String id)throws IOException;
        byte[] original(File dir,String id,boolean temporary)throws IOException;
    }
    static Source source=new Source(){
        public InputStream open(ContentResolver resolver,Uri uri,CancellationSignal cancellation)throws Exception{ParcelFileDescriptor file=resolver.openFileDescriptor(uri,"r",cancellation);if(file==null)throw new IOException("unavailable");return new ParcelFileDescriptor.AutoCloseInputStream(file);}
        public NativeBackupArchiveStore.Prepared prepare(File dir,String token,InputStream input)throws IOException{return NativeBackupArchiveStore.prepare(dir,token,input);}
        public NativeBackupArchiveStore.Prepared reopen(File dir,String token)throws IOException{return NativeBackupArchiveStore.reopenPrepared(dir,token);}
        public NativeBackupArchiveStore.Listing list(File dir)throws IOException{return NativeBackupArchiveStore.list(dir);}
        public NativeBackupArchive read(File dir,String id)throws IOException{return NativeBackupArchiveStore.read(dir,id);}
        public byte[] original(File dir,String id,boolean temporary)throws IOException{return temporary?NativeBackupArchiveStore.readPreparedOriginal(dir,id):NativeBackupArchiveStore.readOriginal(dir,id);}
    };
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private Future<?> task;
    private CancellationSignal cancellation;
    private boolean alive,resumed,loading,preparing;
    private long generation;
    private String stageToken="",selectedId="",importToken="",exportToken="";
    private Uri returnedUri;
    private NativeBackupArchiveStore.Prepared prepared;
    private NativeBackupArchive selected;
    private List<NativeBackupArchive> archives=Collections.emptyList();
    private List<String> preparationIds=Collections.emptyList();
    private NativeBackupInspection projection;
    private NativeBackupInspection.Entry entry;
    private final List<Integer> pageStarts=new ArrayList<>();
    private int entryIndex=-1,pageIndex;
    private TextView status,listStatus,summary,detail,body,pageStatus,saveReceipt,exportReceipt;
    private Button choose,cancel,preserve,retry,verify,refresh,browse,viewBodies,copy,previous,next,export,resumePreparation,recoveredModules;
    private AlertDialog dialog;
    private final Runnable poll=this::showReceipts;

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);alive=true;
        if(state!=null){stageToken=validRef(state.getString(STAGED,""));selectedId=validRef(state.getString(SELECTED,""));importToken=validRef(state.getString(IMPORT,""));exportToken=validRef(state.getString(EXPORT,""));entryIndex=state.getInt(ENTRY,-1);pageIndex=Math.max(0,state.getInt(PAGE,0));}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(xyz.haoduoyu.personal.WorkbenchTheme.BACKGROUND);root.setSaveEnabled(false);setContentView(root);
        if(Build.VERSION.SDK_INT>=30){getWindow().setDecorFitsSystemWindows(false);root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsets.CONSUMED;});root.requestApplyInsets();}else root.setFitsSystemWindows(true);
        LinearLayout heading=new LinearLayout(this);Button back=button("返回");back.setOnClickListener(v->finish());heading.addView(back);heading.addView(text("整份独立备份",21));root.addView(heading);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(12),0,dp(12),dp(16));scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        content.addView(text(NOTICE+"\n打开本页不联网，也不自动读取外部文件。只有明确选择一个系统文件，才准备私有临时副本；确认后才永久保留整份原始字节。",15));
        status=text("尚未选择外部文件",14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);content.addView(status);
        choose=add(content,"选择本机备份文件",this::chooseSource);cancel=add(content,"取消临时检查",()->{discardStage();status.setText("已取消临时检查；原文件、已有数据及已保留整份副本均未改变。");updateControls();});
        resumePreparation=add(content,"选择上次临时准备",this::browsePreparations);
        summary=text("",14);summary.setTextIsSelectable(true);content.addView(summary);
        preserve=add(content,"保留整份独立副本",()->confirmSave(false));
        saveReceipt=text("保留收据：尚无本次保留操作。",14);content.addView(saveReceipt);
        verify=add(content,"选择原保留编号只读核验",this::reviewHistory);retry=add(content,"沿用原编号重试保留",()->confirmSave(true));
        listStatus=text("正在只读核验本机整份副本列表…",14);content.addView(listStatus);
        refresh=add(content,"刷新整份副本列表",this::loadState);browse=add(content,"打开已保留整份副本",this::browseArchives);
        export=add(content,"导出整份原始文件",this::chooseExport);exportReceipt=text("导出收据：尚未导出。",14);content.addView(exportReceipt);
        recoveredModules=add(content,"按模块浏览已保留资料",()->{
            if(ready()&&selected!=null&&prepared==null&&!IndependentBackupActions.busy())startActivity(new Intent(this,RecoveredModulesActivity.class).putExtra(RecoveredModulesActivity.EXTRA_ARCHIVE,selected.id()));
        });recoveredModules.setTag("independent_open_recovered_modules");
        viewBodies=add(content,"选择受支持正文",this::browseBodies);
        detail=text("正文查看是可选投影，不代表已检查全部内容。",14);detail.setTextIsSelectable(true);content.addView(detail);
        body=text("",16);body.setTextIsSelectable(true);content.addView(body);pageStatus=text("",14);content.addView(pageStatus);
        LinearLayout pages=new LinearLayout(this);previous=button("上一段");previous.setOnClickListener(v->{if(ready()&&entry!=null&&pageIndex>0){pageIndex--;showPage();}});next=button("下一段");next.setOnClickListener(v->{if(ready()&&entry!=null&&pageIndex+1<pageStarts.size()){pageIndex++;showPage();}});pages.addView(previous,new LinearLayout.LayoutParams(0,-2,1));pages.addView(next,new LinearLayout.LayoutParams(0,-2,1));content.addView(pages);
        copy=add(content,"复制当前段正文",this::copy);updateControls();
    }
    private String validRef(String value){return IndependentBackupActions.valid(value)?value:"";}
    private File permanent()throws IOException{return IndependentBackupActions.directory(getApplicationContext());}
    private File temporary()throws IOException{return IndependentBackupActions.temporary(getApplicationContext());}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size){TextView view=new TextView(this);view.setText(value);view.setTextSize(size);view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.INK);view.setPadding(dp(8),dp(8),dp(8),dp(8));view.setSaveEnabled(false);return view;}
    private Button button(String label){Button view=new Button(this);view.setText(label);view.setAllCaps(false);view.setMinHeight(dp(48));view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.ACCENT);view.setSaveEnabled(false);return view;}
    private Button add(LinearLayout parent,String label,Runnable action){Button view=button(label);view.setOnClickListener(v->action.run());parent.addView(view);return view;}
    private boolean awaiting(){return IndependentBackupActions.pending(getApplicationContext(),importToken,"import")||IndependentBackupActions.pending(getApplicationContext(),exportToken,"export");}
    private boolean ready(){return alive&&resumed&&!isFinishing()&&!loading&&!awaiting();}
    private boolean current(long request){return alive&&resumed&&!isFinishing()&&generation==request;}
    private String binding(){return prepared==null?"":prepared.metadata().sourceSha256();}
    private void updateControls(){
        if(choose==null)return;boolean ready=ready();choose.setEnabled(ready&&!IndependentBackupActions.busy());cancel.setEnabled(resumed&&(!stageToken.isEmpty()||!importToken.isEmpty())&&!isFinishing());
        preserve.setEnabled(ready&&prepared!=null&&IndependentBackupActions.canStart(getApplicationContext(),binding()));retry.setEnabled(ready&&prepared!=null&&IndependentBackupActions.canRetry(binding()));
        verify.setEnabled(ready&&!IndependentBackupActions.busy()&&!IndependentBackupActions.history(getApplicationContext(),"").isEmpty());refresh.setEnabled(ready);resumePreparation.setEnabled(ready&&!preparationIds.isEmpty()&&!IndependentBackupActions.busy());browse.setEnabled(ready&&!archives.isEmpty());export.setEnabled(ready&&selected!=null&&prepared==null&&!IndependentBackupActions.busy());
        recoveredModules.setEnabled(ready&&selected!=null&&prepared==null&&!IndependentBackupActions.busy());
        viewBodies.setEnabled(ready&&projection!=null&&!projection.entries().isEmpty());copy.setEnabled(ready&&entry!=null&&entry.body()!=null);previous.setEnabled(ready&&entry!=null&&pageIndex>0);next.setEnabled(ready&&entry!=null&&pageIndex+1<pageStarts.size());
    }
    private void clearProjection(){projection=null;entry=null;pageStarts.clear();if(body!=null)body.setText("");if(pageStatus!=null)pageStatus.setText("");}
    private void dismiss(){if(dialog!=null){dialog.dismiss();dialog=null;}}
    private void stopRead(){generation++;if(cancellation!=null)cancellation.cancel();cancellation=null;if(task!=null)task.cancel(true);task=null;loading=false;preparing=false;clearProjection();dismiss();}
    private void discardStage(){
        stopRead();returnedUri=null;IndependentBackupActions.cancelPicker(getApplicationContext(),importToken,"import");importToken="";
        final String token=stageToken;stageToken="";prepared=null;summary.setText("");entryIndex=-1;pageIndex=0;
        if(!token.isEmpty())reader.submit(()->{try{NativeBackupArchiveStore.discardPrepared(temporary(),token);}catch(Exception ignored){}});
    }
    private void chooseSource(){
        if(!ready()||IndependentBackupActions.busy())return;discardStage();selected=null;selectedId="";
        try{IndependentBackupActions.Picker pick=IndependentBackupActions.newPicker(getApplicationContext(),"import","");importToken=pick.token;
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,false);
            startActivityForResult(intent,pick.request);status.setText("等待明确选择一个系统 content 文件；尚未读取。");
        }catch(Exception failure){IndependentBackupActions.cancelPicker(getApplicationContext(),importToken,"import");importToken="";status.setText("系统文件选择器或私有选择记录不可用；没有读取文件。");}updateControls();
    }
    @SuppressWarnings("deprecation") @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(!alive||isFinishing())return;
        int importRequest=IndependentBackupActions.request(getApplicationContext(),importToken,"import"),exportRequest=IndependentBackupActions.request(getApplicationContext(),exportToken,"export");
        if(importRequest>0&&request==importRequest){
            String token=importToken;
            if(!IndependentBackupActions.consume(getApplicationContext(),token,"import","consumed"))return;
            importToken="";
            if(result!=RESULT_OK||data==null||!singleContent(data)){status.setText(result==RESULT_OK?"请选择单个有效的系统 content 文件；没有读取。":"已取消文件选择，没有读取。");updateControls();return;}
            stageToken=token;returnedUri=data.getData();if(resumed)prepareSelected();
        }else if(exportRequest>0&&request==exportRequest){
            String token=exportToken;exportToken="";
            if(result!=RESULT_OK||data==null||!singleContent(data)){IndependentBackupActions.cancelPicker(getApplicationContext(),token,"export");status.setText("已取消或拒绝无效保存位置；没有写入目标文件。");}
            else if(IndependentBackupActions.export(getApplicationContext(),token,data.getData()))status.setText("导出已开始；完整核验来源后才写入所选位置，离开不会重复提交。");
            else status.setText("该保存选择已失效或已被使用；没有再次写入。");showReceipts();updateControls();
        }
    }
    private boolean singleContent(Intent data){return IndependentBackupActions.isContent(data.getData())&&(data.getClipData()==null||data.getClipData().getItemCount()==1&&data.getData().equals(data.getClipData().getItemAt(0).getUri()));}
    private void prepareSelected(){
        if(returnedUri==null||stageToken.isEmpty()||!resumed||isFinishing())return;
        final Uri uri=returnedUri;returnedUri=null;final String token=stageToken;final long request=++generation;final Source selectedSource=source;
        final CancellationSignal signal=new CancellationSignal();cancellation=signal;loading=true;preparing=true;status.setText("正在后台有界读取并基础校验，尚未保留整份副本…");updateControls();
        final ContentResolver resolver=getApplicationContext().getContentResolver();
        task=reader.submit(()->{
            NativeBackupArchiveStore.Prepared result=null;
            try{try(InputStream stream=selectedSource.open(resolver,uri,signal)){result=selectedSource.prepare(temporary(),token,stream);}signal.throwIfCanceled();
                ViewData view=project(selectedSource,result.metadata(),token,true);signal.throwIfCanceled();final NativeBackupArchiveStore.Prepared completed=result;
                ui.post(()->{if(!current(request)||!token.equals(stageToken)){cleanupLater(completed);return;}loading=false;preparing=false;cancellation=null;prepared=completed;selected=null;show(view);status.setText("整份文件已准备，只有基础校验完成。请核对下方大小、指纹与范围，再确认保留。");showReceipts();updateControls();});
            }catch(Exception failure){if(result!=null)cleanup(result);else try{NativeBackupArchiveStore.discardPrepared(temporary(),token);}catch(Exception ignored){}
                ui.post(()->{if(!current(request)||!token.equals(stageToken))return;loading=false;preparing=false;cancellation=null;prepared=null;summary.setText("原临时编号："+token+"\n未保存为正式档案。临时清理可能未完成，可按此编号只读检查或取消。");clearProjection();status.setText("准备未完成：文件损坏、格式不支持、超过 40 MiB 或读取权限／私有存储不可用。未保存为正式档案，可能有临时残留；请按原临时编号检查或取消，没有自动重试。");updateControls();});}
        });
    }
    private static final class ViewData {final NativeBackupArchive archive;final NativeBackupInspection inspection;final String explanation;final boolean temporary;ViewData(NativeBackupArchive archive,NativeBackupInspection inspection,String explanation,boolean temporary){this.archive=archive;this.inspection=inspection;this.explanation=explanation;this.temporary=temporary;}}
    private ViewData project(Source selectedSource,NativeBackupArchive archive,String id,boolean isTemporary)throws IOException{
        byte[] bytes=selectedSource.original(isTemporary?temporary():permanent(),id,isTemporary);
        if(!archive.statistics().hasCore())return new ViewData(archive,null,"这是单范围模块备份，核心记录未包含。永久保留后可按模块浏览；整份原始字节仍可重导。",isTemporary);
        try{return new ViewData(archive,NativeBackupInspection.inspect(bytes),"受支持正文可选查看；这不是完整回导验证。",isTemporary);}
        catch(NativeBackupInspection.InspectionException unsupported){String reason=unsupported.getMessage();boolean budget=reason!=null&&(reason.contains("字符")||reason.contains("文本预算")||reason.contains("文本超过"));
            return new ViewData(archive,null,(isTemporary?"整份原始文件已准备，确认后可完整保留。":"整份原始文件完整保留。")+(budget?"本页正文超显示预算，未检查全部正文。":"本页正文投影不可用，可能超显示预算或超出旧查看器支持范围；未检查全部正文。")+"导出始终使用完整原始文件，不使用截断预览。",isTemporary);}
    }
    private static void cleanup(NativeBackupArchiveStore.Prepared value){try{value.close();}catch(Exception ignored){}}
    /** A late UI callback must never acquire the store monitor/file lock or perform force/delete.
     * Activity shutdown is normal: the application worker can finish this temporary-only cleanup.
     * If both executors reject, leave the original token on disk for explicit private-list review. */
    private void cleanupLater(NativeBackupArchiveStore.Prepared value){
        Runnable cleanup=()->cleanup(value);
        try{reader.execute(cleanup);}
        catch(java.util.concurrent.RejectedExecutionException closed){
            try{IndependentBackupActions.worker.execute(cleanup);}
            catch(java.util.concurrent.RejectedExecutionException unavailable){/* No UI-thread I/O fallback. */}
        }
    }
    private void loadState(){
        if(!resumed||isFinishing()||loading||awaiting())return;
        final long request=++generation;final Source selectedSource=source;final String token=stageToken,id=selectedId;loading=true;clearProjection();selected=null;prepared=null;updateControls();
        task=reader.submit(()->{
            try{
                NativeBackupArchiveStore.Listing listing=selectedSource.list(permanent());
                List<String> pendingIds=new ArrayList<>();String temporaryWarning="";
                try{NativeBackupArchiveStore.Listing temporaryListing=NativeBackupArchiveStore.listPrepared(temporary());for(NativeBackupArchive candidate:temporaryListing.entries())pendingIds.add(candidate.id());for(NativeBackupArchiveStore.Problem issue:temporaryListing.problems())if(IndependentBackupActions.valid(issue.id())&&!pendingIds.contains(issue.id()))pendingIds.add(issue.id());if(!temporaryListing.problems().isEmpty())temporaryWarning="\n临时准备另有 "+temporaryListing.problems().size()+" 项无法核验，未视为已保留；请手动选择原临时编号检查或取消。";}
                catch(Exception unavailable){temporaryWarning="\n临时准备目录无法核验；不影响完整档案列表，没有自动清理。";}
                final String preparationWarning=temporaryWarning;
                NativeBackupArchiveStore.Prepared stage=null;ViewData view=null;String warning="";
                try{if(!token.isEmpty()){stage=selectedSource.reopen(temporary(),token);view=project(selectedSource,stage.metadata(),token,true);}else if(!id.isEmpty())view=project(selectedSource,selectedSource.read(permanent(),id),id,false);}
                catch(Exception unavailable){warning="所选私有副本暂时无法核验，可能损坏、缺失、过期或存储不可用；没有重读外部文件、修改档案或重新保存。";}
                final NativeBackupArchiveStore.Prepared staged=stage;final ViewData result=view;final String problem=warning;
                ui.post(()->{if(!current(request))return;loading=false;archives=listing.entries();preparationIds=pendingIds;showList(listing);listStatus.append(preparationWarning);prepared=staged;
                    if(result!=null){if(!result.temporary)selected=result.archive;show(result);}else{summary.setText(problem);clearProjection();if(!problem.isEmpty()){selectedId="";prepared=null;}}
                    showReceipts();updateControls();});
            }catch(Exception failure){ui.post(()->{if(!current(request))return;loading=false;archives=Collections.emptyList();listStatus.setText("整份副本列表无法核验；没有自动修复、清理或重新保存。");updateControls();});}
        });
    }
    private void showList(NativeBackupArchiveStore.Listing listing){
        StringBuilder message=new StringBuilder("已核验 ").append(listing.entries().size()).append(" 份完整独立备份。");
        if(!listing.problems().isEmpty()){message.append("\n另有 ").append(listing.problems().size()).append(" 项无法核验；保留原状，不视为成功档案。");int count=Math.min(12,listing.problems().size());for(int i=0;i<count;i++)message.append("\n").append(listing.problems().get(i).message());if(count<listing.problems().size())message.append("\n仅显示前 12 条问题，另有 ").append(listing.problems().size()-count).append(" 条未逐项显示。");}
        listStatus.setText(message);
    }
    private void show(ViewData view){
        NativeBackupArchive.Statistics counts=view.archive.statistics();
        summary.setText((view.temporary?"待确认的整份文件（尚未永久保留）\n":"已保留整份独立副本\n")
            +"基础 JSON／容器检查通过，未进行完整回导验证。\n原始大小："+view.archive.sourceLength()+" 字节\nSHA-256："+view.archive.sourceSha256()
            +"\n文件记载原导出时间："+counts.exportedAt()+"（不证明真实或最新）"
            +"\n"+counts.coverageSummary()
            +"\n基础检查预算：64 层、100 万节点、单容器 10 万项；字段名 4096 字符、累计字段名 2 Mi 字符。正文显示另限单文本 1 Mi、累计 4 Mi UTF-16 字符。"
            +(view.temporary?"\n临时准备 24 小时后失效；需要你确认才永久保留。":"\n本机保留时间："+Instant.ofEpochMilli(view.archive.savedAtMillis())+"\n副本编号："+view.archive.id()));
        projection=view.inspection;detail.setText(view.explanation);entry=null;pageStarts.clear();body.setText("");pageStatus.setText("");
        if(projection!=null&&entryIndex>=0&&entryIndex<projection.entries().size()){entry=projection.entries().get(entryIndex);preparePages(false);showPage();}
    }
    private void browsePreparations(){
        if(!ready()||dialog!=null||IndependentBackupActions.busy()||preparationIds.isEmpty())return;
        final List<String> ids=preparationIds;
        dialog=new AlertDialog.Builder(this).setTitle("选择原临时编号，只读核验不重读来源").setItems(ids.toArray(new String[0]),(d,index)->{if(!ready())return;stopRead();stageToken=ids.get(index);selectedId="";selected=null;prepared=null;entryIndex=-1;pageIndex=0;loadState();}).setNegativeButton("关闭",null).create();dialog.setOnDismissListener(d->dialog=null);dialog.show();
    }
    private void browseArchives(){
        if(!ready()||archives.isEmpty()||dialog!=null)return;
        List<NativeBackupArchive> snapshot=archives;String[] labels=new String[snapshot.size()];for(int i=0;i<labels.length;i++){NativeBackupArchive value=snapshot.get(i);labels[i]=value.sourceLength()+" 字节 · "+value.sourceSha256().substring(0,12)+"…\n本机保留 "+Instant.ofEpochMilli(value.savedAtMillis());}
        dialog=new AlertDialog.Builder(this).setTitle("选择整份独立副本，重新核验原始字节").setItems(labels,(d,index)->{if(!ready()||archives!=snapshot)return;discardStage();selectedId=snapshot.get(index).id();entryIndex=-1;pageIndex=0;loadState();}).setNegativeButton("关闭",null).create();dialog.setOnDismissListener(d->dialog=null);dialog.show();
    }
    private void confirmSave(boolean retrying){
        if(!ready()||prepared==null||dialog!=null||!(retrying?IndependentBackupActions.canRetry(binding()):IndependentBackupActions.canStart(getApplicationContext(),binding())))return;
        final NativeBackupArchiveStore.Prepared snapshot=prepared;final String token=stageToken;final long request=generation;final IndependentBackupActions.Save original=retrying?IndependentBackupActions.save:null;final boolean[] consumed={false};
        dialog=new AlertDialog.Builder(this).setTitle("保留整份独立副本？").setMessage((retrying?"已按原编号只读核验但结果仍未确认。本次确认仅沿用原编号 "+original.id+" 重试相同文件。\n":"")+"保留原始完整文件，不是当前正文片段。\n大小："+snapshot.metadata().sourceLength()+" 字节\nSHA-256："+snapshot.metadata().sourceSha256()+"\n原导出时间："+snapshot.metadata().statistics().exportedAt()+"\n"+snapshot.metadata().statistics().coverageSummary()+"\n\n只存入 App 私有持久目录，不覆盖或合并已有数据，不修改来源文件，不联网或自动同步。未知字段、队列及上传同意仅原样封存，不执行也不继承授权。取消临时检查不会删除已保留档案。基础检查不是完整回导证明。")
            .setNegativeButton("取消",null).setPositiveButton(retrying?"确认同编号重试":"确认保留整份",(d,which)->{if(consumed[0])return;consumed[0]=true;if(!current(request)||prepared!=snapshot||!token.equals(stageToken))return;
                boolean started=retrying?IndependentBackupActions.retry(getApplicationContext(),snapshot,original):IndependentBackupActions.start(getApplicationContext(),snapshot);
                if(started){prepared=null;stageToken="";clearProjection();summary.setText("");status.setText("已确认后台保留整份文件，请查看独立的保留收据。取消或离开不会删除已保存档案。");}showReceipts();updateControls();}).create();
        dialog.setOnDismissListener(d->dialog=null);dialog.show();
    }
    private void reviewHistory(){
        if(!ready()||dialog!=null||IndependentBackupActions.busy())return;
        String binding=binding();List<String> ids=IndependentBackupActions.history(getApplicationContext(),binding);if(ids.isEmpty())ids=IndependentBackupActions.history(getApplicationContext(),"");
        final List<String> history=ids;if(history.isEmpty())return;
        dialog=new AlertDialog.Builder(this).setTitle("手动选择原编号，只读核验不重放").setItems(history.toArray(new String[0]),(d,index)->{if(ready()){IndependentBackupActions.review(getApplicationContext(),history.get(index));showReceipts();}}).setNegativeButton("关闭",null).create();dialog.setOnDismissListener(d->dialog=null);dialog.show();
    }
    private void chooseExport(){
        if(!ready()||selected==null||prepared!=null||IndependentBackupActions.busy())return;
        try{IndependentBackupActions.Picker pick=IndependentBackupActions.newExportPicker(getApplicationContext(),selected);exportToken=pick.token;
            Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE,"haoduoyu-independent-backup.json").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,false);
            startActivityForResult(intent,pick.request);status.setText("请选择整份原始文件的保存位置；尚未写入。导出可能含备份中的个人资料与未知字段，请选择合适位置。");
        }catch(Exception failure){IndependentBackupActions.cancelPicker(getApplicationContext(),exportToken,"export");exportToken="";status.setText("系统保存器或导出记录不可用，没有写入外部文件。");}updateControls();
    }
    private void showReceipts(){
        ui.removeCallbacks(poll);if(!alive||!resumed||isFinishing())return;
        boolean pendingBefore=IndependentBackupActions.busy();IndependentBackupActions.Save action=IndependentBackupActions.save;
        String message=action==null?"保留收据：请选择原编号核验已有记录；不会自动保存。":"保留收据："+action.message+"\n操作编号："+action.id;
        List<String> history=IndependentBackupActions.history(getApplicationContext(),binding());if(!binding().isEmpty()&&!history.isEmpty())message+="\n当前来源已有 "+history.size()+" 个历史编号，不会新建编号。请手动选择原编号只读核验。";
        if(!IndependentBackupActions.receiptsValid(getApplicationContext()))message+="\n历史记录存在无法识别内容；为避免重复，不允许创建新的保存编号。";
        saveReceipt.setText(message);List<String> exports=IndependentBackupActions.exportReceipts(getApplicationContext());StringBuilder result=new StringBuilder("导出收据（与保留收据独立）：");int count=Math.min(12,exports.size());for(int i=0;i<count;i++)result.append('\n').append(exports.get(i));if(exports.isEmpty())result.append("尚未导出。");if(count<exports.size())result.append("\n仅显示前 12 条，另有 ").append(exports.size()-count).append(" 条未显示，历史记录仍保留。");exportReceipt.setText(result);updateControls();if(pendingBefore||IndependentBackupActions.busy())ui.postDelayed(poll,100L);
    }
    private void browseBodies(){
        if(!ready()||projection==null||dialog!=null)return;final NativeBackupInspection snapshot=projection;String[] labels=new String[snapshot.entries().size()];for(int i=0;i<labels.length;i++)labels[i]=snapshot.entries().get(i).label();
        dialog=new AlertDialog.Builder(this).setTitle("可选正文投影，不执行封存队列").setItems(labels,(d,index)->{if(!ready()||projection!=snapshot)return;entryIndex=index;entry=snapshot.entries().get(index);preparePages(true);showPage();}).setNegativeButton("关闭",null).create();dialog.setOnDismissListener(d->dialog=null);dialog.show();
    }
    private void preparePages(boolean reset){pageStarts.clear();if(reset)pageIndex=0;if(entry==null||entry.body()==null)return;String value=entry.body();int start=0;pageStarts.add(0);while(start+PAGE_CHARS<value.length()){int end=start+PAGE_CHARS;if(Character.isHighSurrogate(value.charAt(end-1))&&Character.isLowSurrogate(value.charAt(end)))end--;pageStarts.add(end);start=end;}pageIndex=Math.min(pageIndex,pageStarts.size()-1);}
    private String segment(){String value=entry.body();return value.substring(pageStarts.get(pageIndex),pageIndex+1<pageStarts.size()?pageStarts.get(pageIndex+1):value.length());}
    private void showPage(){detail.setText(entry.label()+"\n"+entry.detail());if(entry.body()==null){body.setText("没有受支持的可复制正文；不等同于空字符串。整份文件状态见上方，不受正文投影影响。");pageStatus.setText("");}else{String value=segment();body.setText(value.isEmpty()?"（明确空文本；复制得到空字符串）":value);pageStatus.setText("第 "+(pageIndex+1)+" / "+pageStarts.size()+" 段 · 每段最多 4096 个 UTF-16 字符，不拆分 emoji 代理对。复制仅含当前段；导出另取完整原始文件。");}updateControls();}
    private void copy(){
        if(!ready()||entry==null||entry.body()==null)return;ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);if(clipboard==null)return;
        try{ClipData data=ClipData.newPlainText("独立备份正文当前段",segment());PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extras);clipboard.setPrimaryClip(data);Toast.makeText(this,"已复制当前段正文；未导出整份文件，未同步或上传",Toast.LENGTH_SHORT).show();}catch(RuntimeException unavailable){Toast.makeText(this,"复制未完成，独立档案未改变",Toast.LENGTH_SHORT).show();}
    }
    @Override protected void onResume(){super.onResume();resumed=true;IndependentBackupActions.restore(getApplicationContext());showReceipts();if(returnedUri!=null)prepareSelected();else loadState();updateControls();}
    @Override protected void onPause(){
        resumed=false;ui.removeCallbacks(poll);boolean cancelPreparation=preparing||returnedUri!=null;stopRead();
        if(cancelPreparation){final String token=stageToken;stageToken="";prepared=null;returnedUri=null;if(!token.isEmpty())reader.submit(()->{try{NativeBackupArchiveStore.discardPrepared(temporary(),token);}catch(Exception ignored){}});status.setText("临时准备已取消，晚到结果不会显示；没有自动重读外部文件。");}updateControls();super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString(STAGED,stageToken);out.putString(SELECTED,selectedId);out.putString(IMPORT,importToken);out.putString(EXPORT,exportToken);out.putInt(ENTRY,entryIndex);out.putInt(PAGE,pageIndex);}
    @Override protected void onDestroy(){alive=false;ui.removeCallbacks(poll);stopRead();if(isFinishing()){IndependentBackupActions.cancelPicker(getApplicationContext(),importToken,"import");IndependentBackupActions.cancelPicker(getApplicationContext(),exportToken,"export");}if(isFinishing()&&!stageToken.isEmpty()){final String token=stageToken;reader.submit(()->{try{NativeBackupArchiveStore.discardPrepared(temporary(),token);}catch(Exception ignored){}});}reader.shutdown();super.onDestroy();}
}

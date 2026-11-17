package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.Context;
import android.content.SharedPreferences;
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
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeSet;
import java.util.LinkedHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import xyz.haoduoyu.personal.offline.NativeBackupInspection;
import xyz.haoduoyu.personal.offline.NativeBackupInspectionFiles;
import xyz.haoduoyu.personal.offline.NativeRecoveredText;
import xyz.haoduoyu.personal.offline.NativeRecoveredTextStore;

/** Explicit SAF read into an isolated ephemeral copy. No network, WebView, runtime, database,
 * repository, login, restore, upload, queue dispatch, raw-header display or saved URI grants.
 * Rotation restores ONLY the random token, never source URI, body or imported state in Bundle.
 * Pending reads are cancelled on pause; late callbacks can only delete their own private copy.
 */
public final class NativeBackupInspectorActivity extends Activity {
    private int pickerRequest;
    private static final String TOKEN="backup_inspection_token";
    interface Source { InputStream open(ContentResolver resolver, Uri uri, CancellationSignal cancel)throws Exception; }
    static Source source=(resolver,uri,cancel)->{
        ParcelFileDescriptor descriptor=resolver.openFileDescriptor(uri,"r",cancel);
        if(descriptor==null)throw new IOException("无法打开所选文件");return new ParcelFileDescriptor.AutoCloseInputStream(descriptor);
    };
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private Future<?> current;
    private CancellationSignal cancellation;
    private boolean alive,resumed,reading,restoring,picker;
    private long generation;
    private String token="";
    private Uri returnedUri;
    private NativeBackupInspection inspection;
    private NativeBackupInspection.Entry selected;
    private TextView status,summary,detail,body,pageStatus;
    static final int PAGE_CHARS=4096;
    private final List<Integer> pageStarts=new ArrayList<>();
    private int pageIndex;
    private Button choose,clear,browse,copy,previousPage,nextPage,preserve,verify,retryPreserve;
    private TextView preservationStatus,preservationHistoryHint;
    private AlertDialog confirmationDialog,historyDialog;
    private final Runnable preservationPoll=this::showPreservation;
    private AlertDialog selectionDialog;
    private final Runnable expiry=this::expireIfNeeded;

    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);alive=true;String restored=saved==null?"":saved.getString(TOKEN,"");
        token=NativeBackupInspectionFiles.validToken(restored)?restored:"";
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(xyz.haoduoyu.personal.WorkbenchTheme.BACKGROUND);root.setSaveEnabled(false);setContentView(root);
        if(Build.VERSION.SDK_INT>=30){getWindow().setDecorFitsSystemWindows(false);root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsets.CONSUMED;});root.requestApplyInsets();}else root.setFitsSystemWindows(true);
        LinearLayout heading=new LinearLayout(this);Button back=button("返回");back.setOnClickListener(v->finish());heading.addView(back);heading.addView(text("本机备份只读检查",21));root.addView(heading);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(12),0,dp(12),dp(16));scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        content.addView(text(NativeBackupInspection.NOTICE+"\n打开页面不会自动读取文件。由你选择一个系统文件，仅在私有缓存保留检查副本，30 分钟后失效；取消或返回会清理检查副本。明确确认保留的正文副本独立存放，不随检查清理。不保存文件访问授权。",15));
        status=text("尚未选择备份文件",14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);content.addView(status);
        choose=button("选择本机备份文件");choose.setOnClickListener(v->chooseFile());content.addView(choose);
        clear=button("取消检查并清理副本");clear.setOnClickListener(v->{cancelAndClear();status.setText("已取消检查并清理私有副本；原文件与本机仓库未改变。");updateControls();});content.addView(clear);
        summary=text("",14);summary.setTextIsSelectable(true);summary.setSaveEnabled(false);content.addView(summary);
        browse=button("选择要查看的正文");browse.setOnClickListener(v->browse());content.addView(browse);
        detail=text("",14);detail.setTextIsSelectable(true);detail.setSaveEnabled(false);content.addView(detail);
        body=text("",16);body.setTextIsSelectable(true);body.setSaveEnabled(false);body.setHorizontallyScrolling(false);content.addView(body);
        pageStatus=text("",14);content.addView(pageStatus);
        LinearLayout pages=new LinearLayout(this);previousPage=button("上一段");previousPage.setOnClickListener(v->{if(selected!=null&&pageIndex>0&&expireIfNeeded()){pageIndex--;showPage();}});pages.addView(previousPage,new LinearLayout.LayoutParams(0,-2,1));nextPage=button("下一段");nextPage.setOnClickListener(v->{if(selected!=null&&pageIndex+1<pageStarts.size()&&expireIfNeeded()){pageIndex++;showPage();}});pages.addView(nextPage,new LinearLayout.LayoutParams(0,-2,1));content.addView(pages);
        copy=button("复制所选正文");copy.setOnClickListener(v->copySelected());content.addView(copy);
        preserve=button("保留完整正文副本");preserve.setOnClickListener(v->confirmPreservation(false));content.addView(preserve);
        preservationHistoryHint=text("",14);content.addView(preservationHistoryHint);
        preservationStatus=text("正文尚未保留。保留后也不会加入主工作台、同步或上传。",14);preservationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);content.addView(preservationStatus);
        verify=button("仅核验上次保留结果");verify.setOnClickListener(v->{Preservation.recheck(getApplicationContext());showPreservation();});content.addView(verify);
        retryPreserve=button("沿用原编号重新确认保留");retryPreserve.setOnClickListener(v->confirmPreservation(true));content.addView(retryPreserve);
        Button history=button("选择保留记录核验");history.setOnClickListener(v->reviewHistory());content.addView(history);
        Button retained=button("已保留正文副本");retained.setOnClickListener(v->{if(resumed&&!isFinishing())startActivity(new Intent(this,RecoveredTextActivity.class));});content.addView(retained);
        updateControls();
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size){TextView text=new TextView(this);text.setText(value);text.setTextSize(size);text.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.INK);text.setPadding(dp(8),dp(8),dp(8),dp(8));text.setSaveEnabled(false);return text;}
    private Button button(String label){Button button=new Button(this);button.setText(label);button.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.ACCENT);button.setAllCaps(false);button.setMinHeight(dp(48));button.setSaveEnabled(false);return button;}
    private File directory(){return new File(getCacheDir(),"native-backup-inspection");}
    private void updateControls(){if(choose==null)return;choose.setEnabled(resumed&&!reading&&!restoring&&!picker);clear.setEnabled(!token.isEmpty()||reading||restoring);browse.setEnabled(resumed&&inspection!=null&&!reading&&!restoring&&!inspection.entries().isEmpty());copy.setEnabled(resumed&&selected!=null&&selected.body()!=null&&!reading&&!restoring);previousPage.setEnabled(resumed&&selected!=null&&pageIndex>0);nextPage.setEnabled(resumed&&selected!=null&&pageIndex+1<pageStarts.size());if(preserve!=null)preserve.setEnabled(resumed&&selected!=null&&selected.body()!=null&&!reading&&!restoring&&Preservation.canStart(getApplicationContext(),binding()));if(verify!=null)verify.setEnabled(resumed&&Preservation.operation!=null&&Preservation.operation.done);if(retryPreserve!=null)retryPreserve.setEnabled(resumed&&selected!=null&&selected.body()!=null&&!reading&&!restoring&&Preservation.canRetry(binding()));
        if(preservationHistoryHint!=null){String binding=binding();List<String> ids=Preservation.historyIds(getApplicationContext(),binding);
            if(binding.isEmpty()||!Preservation.hasBinding(getApplicationContext(),binding))preservationHistoryHint.setText("");
            else preservationHistoryHint.setText(ids.isEmpty()?"当前选中正文已有保留记录，但历史编号无法核验；不会新建编号，请先检查已保留副本。":ids.size()==1?"当前选中正文已有保留记录，不会新建编号。请点“选择保留记录核验”，按原编号 "+ids.get(0)+" 只读核验；仍未核实后才能再次明确确认沿用该编号重试。":"当前选中正文对应 "+ids.size()+" 个历史编号，不会新建编号，也不自动选取某一个。请点“选择保留记录核验”，逐一选择原编号核对。");}
    }
    private boolean current(long request,String selectedToken){return alive&&resumed&&!isFinishing()&&request==generation&&selectedToken.equals(token);}
    private void chooseFile(){
        if(!resumed||isFinishing()||reading||restoring||picker)return;cancelAndClear();
        try{token=NativeBackupInspectionFiles.request(directory());pickerRequest=NativeBackupInspectionFiles.requestCode(directory(),token);picker=true;status.setText("等待系统文件选择；尚未读取。仅接受本机 native-backup v1 JSON。");updateControls();
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivityForResult(intent,pickerRequest);
        }catch(Exception failure){cancelAndClear();status.setText("系统文件选择器不可用或私有缓存无法建立；没有读取或恢复。");updateControls();}
    }
    @SuppressWarnings("deprecation") @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);if(pickerRequest==0&&!token.isEmpty())try{pickerRequest=NativeBackupInspectionFiles.requestCode(directory(),token);}catch(IOException ignored){}if(pickerRequest==0||request!=pickerRequest)return;
        try{if(token.isEmpty()||!NativeBackupInspectionFiles.pending(directory(),token))throw new IOException("失效");}
        catch(IOException invalid){if(inspection==null&&!reading&&!restoring)cancelAndClear();status.setText("文件选择结果已失效，请手动重新选择；没有自动读取。");picker=false;updateControls();return;}
        picker=false;
        if(result!=RESULT_OK||data==null||data.getData()==null){cancelAndClear();status.setText("已取消文件选择，私有副本已清理；没有读取或恢复。");updateControls();return;}
        Uri uri=data.getData();
        if(!"content".equalsIgnoreCase(uri.getScheme())||(uri.getAuthority()==null||uri.getAuthority().isEmpty())||data.getClipData()!=null&&data.getClipData().getItemCount()>1){cancelAndClear();status.setText("请选择一个系统 content 文件；没有读取或恢复。");updateControls();return;}
        returnedUri=uri;if(resumed)readSelected(); // Normal Android delivers the result immediately before onResume.
    }
    private void readSelected(){
        if(returnedUri==null||token.isEmpty()||!resumed||isFinishing())return;
        final Uri uri=returnedUri;returnedUri=null;final String selectedToken=token;final File directory=directory();final long request=++generation;
        final CancellationSignal cancel=new CancellationSignal();cancellation=cancel;reading=true;status.setText("正在离线读取与检查；尚未确认格式可读…");updateControls();
        final ContentResolver resolver=getApplicationContext().getContentResolver();final Source opener=source;
        current=reader.submit(()->{
            try{
                byte[] bytes;try(InputStream input=opener.open(resolver,uri,cancel)){bytes=NativeBackupInspection.readBounded(input);}
                cancel.throwIfCanceled();NativeBackupInspection result=NativeBackupInspection.inspect(bytes);cancel.throwIfCanceled();NativeBackupInspectionFiles.stage(directory,selectedToken,bytes);cancel.throwIfCanceled();
                ui.post(()->{if(!current(request,selectedToken)){NativeBackupInspectionFiles.discard(directory,selectedToken);return;}reading=false;cancellation=null;show(result);status.setText("所选文件格式／结构可读；仅查看独立副本，未恢复、未上传。");updateControls();});
            }catch(Exception failure){
                NativeBackupInspectionFiles.discard(directory,selectedToken);
                ui.post(()->{if(!current(request,selectedToken))return;reading=false;cancellation=null;token="";inspection=null;clearViews();status.setText(failure instanceof NativeBackupInspection.InspectionException?"检查未完成："+failure.getMessage()+"。没有显示部分数据或自动重试，请手动重选。":"检查未完成：文件无法读取或访问权限已失效。没有显示部分数据，也没有自动重试；请核对后手动重选。");updateControls();});
            }
        });
    }
    private void restorePrivateCopy(){
        if(token.isEmpty()||inspection!=null||reading||restoring||returnedUri!=null||!resumed)return;
        try{if(NativeBackupInspectionFiles.pending(directory(),token)){pickerRequest=NativeBackupInspectionFiles.requestCode(directory(),token);picker=true;status.setText("等待系统文件选择结果；没有自动读取所选文件。");updateControls();return;}}
        catch(IOException expired){cancelAndClear();status.setText("上次文件选择已失效，请手动重新选择；未自动读取。");updateControls();return;}
        final String selectedToken=token;final long request=++generation;final File directory=directory();restoring=true;status.setText("正在核对已保存的私有只读副本；没有重新读取系统文件…");updateControls();
        current=reader.submit(()->{try{NativeBackupInspection result=NativeBackupInspectionFiles.read(directory,selectedToken);ui.post(()->{if(!current(request,selectedToken)){NativeBackupInspectionFiles.discard(directory,selectedToken);return;}restoring=false;show(result);status.setText("已重新显示独立只读副本；没有重读原文件、恢复或上传。");updateControls();});}
            catch(Exception failure){NativeBackupInspectionFiles.discard(directory,selectedToken);ui.post(()->{if(!current(request,selectedToken))return;restoring=false;token="";clearViews();status.setText("私有只读副本损坏、过期或已清理，请手动重新选择文件；没有读取原文件或恢复。");updateControls();});}});
    }
    private void show(NativeBackupInspection result){inspection=result;selected=null;pageStarts.clear();pageIndex=0;pageStatus.setText("");copy.setText("复制所选正文");summary.setText(result.summary());detail.setText("请选择一个正文项目。缺失、null 或不支持的类型会明确显示，不能视为空文本。操作请求与凭据不会展示。");body.setText("");scheduleExpiry();}
    private void browse(){
        if(inspection==null||!resumed||isFinishing()||!expireIfNeeded())return;
        List<NativeBackupInspection.Entry> entries=inspection.entries();String[] labels=new String[entries.size()];for(int i=0;i<labels.length;i++)labels[i]=entries.get(i).label();
        final NativeBackupInspection snapshot=inspection;selectionDialog=new AlertDialog.Builder(this).setTitle("选择备份中的正文版本").setItems(labels,(dialog,index)->{
            if(inspection!=snapshot||!resumed||isFinishing()||!expireIfNeeded())return;selected=entries.get(index);detail.setText(selected.label()+"\n"+selected.detail());preparePages();showPage();
        }).setNegativeButton("关闭",null).show();
    }
    private void copySelected(){
        if(!resumed||isFinishing()||selected==null||selected.body()==null||!expireIfNeeded())return;
        ClipboardManager manager=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);if(manager==null){Toast.makeText(this,"剪贴板不可用；没有复制",Toast.LENGTH_SHORT).show();return;}
        try{ClipData data=ClipData.newPlainText("备份所选正文",selectedSegment());PersistableBundle extra=new PersistableBundle();extra.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extra);manager.setPrimaryClip(data);Toast.makeText(this,pageStarts.size()>1?"已复制当前段，不是完整正文；未恢复、未上传":"已复制所选正文；未恢复、未上传",Toast.LENGTH_SHORT).show();}
        catch(RuntimeException unavailable){Toast.makeText(this,"复制未完成，原文件未改变",Toast.LENGTH_SHORT).show();}
    }
    private void preparePages(){
        pageStarts.clear();pageIndex=0;if(selected==null||selected.body()==null)return;String value=selected.body();int start=0;
        pageStarts.add(0);while(start+PAGE_CHARS<value.length()){int end=start+PAGE_CHARS;if(Character.isHighSurrogate(value.charAt(end-1)))end--;pageStarts.add(end);start=end;}
    }
    private String selectedSegment(){String value=selected.body();int start=pageStarts.get(pageIndex),end=pageIndex+1<pageStarts.size()?pageStarts.get(pageIndex+1):value.length();return value.substring(start,end);}
    private void showPage(){
        if(selected==null||selected.body()==null){body.setText("（没有受支持的可复制正文，见上方说明）");pageStatus.setText("");copy.setText("复制所选正文");}
        else{String part=selectedSegment();body.setText(part.isEmpty()?"（明确空文本；复制得到空字符串）":part);boolean multiple=pageStarts.size()>1;
            pageStatus.setText(multiple?"第 "+(pageIndex+1)+" / "+pageStarts.size()+" 段 · 每段最多 4096 个 UTF-16 字符，不拆分 emoji 代理对。可逐段查看全部正文，复制仅含当前段；原文件保持完整。":"完整所选正文 · 1 段");copy.setText(multiple?"复制当前段正文":"复制所选正文");}
        updateControls();
    }
    private void scheduleExpiry(){ui.removeCallbacks(expiry);if(resumed&&inspection!=null)ui.postDelayed(expiry,30000L);}
    private boolean expireIfNeeded(){
        if(inspection!=null&&!NativeBackupInspectionFiles.fresh(directory(),token)){cancelAndClear();status.setText("私有只读副本已过期或失效并清理，请手动重新选择文件；没有自动读取。");updateControls();return false;}
        scheduleExpiry();return true;
    }
    private void clearViews(){if(confirmationDialog!=null){confirmationDialog.dismiss();confirmationDialog=null;}inspection=null;selected=null;pageStarts.clear();pageIndex=0;if(pageStatus!=null)pageStatus.setText("");if(copy!=null)copy.setText("复制所选正文");if(summary!=null)summary.setText("");if(detail!=null)detail.setText("");if(body!=null)body.setText("");if(selectionDialog!=null){selectionDialog.dismiss();selectionDialog=null;}}
    private void cancelAndClear(){
        generation++;if(cancellation!=null)cancellation.cancel();cancellation=null;if(current!=null)current.cancel(true);current=null;reading=false;restoring=false;picker=false;pickerRequest=0;returnedUri=null;ui.removeCallbacks(expiry);
        if(!token.isEmpty())NativeBackupInspectionFiles.discard(directory(),token);token="";clearViews();
    }
    @Override protected void onResume(){super.onResume();resumed=true;Preservation.restore(getApplicationContext());showPreservation();if(!expireIfNeeded()){updateControls();return;}if(returnedUri!=null)readSelected();else restorePrivateCopy();scheduleExpiry();updateControls();}
    @Override protected void onPause(){
        resumed=false;if(historyDialog!=null){historyDialog.dismiss();historyDialog=null;}ui.removeCallbacks(preservationPoll);if(confirmationDialog!=null){confirmationDialog.dismiss();confirmationDialog=null;}ui.removeCallbacks(expiry);if(selectionDialog!=null){selectionDialog.dismiss();selectionDialog=null;}
        if(reading||restoring||returnedUri!=null){cancelAndClear();status.setText("检查已暂停并取消，过期结果不会展示；请手动重新选择文件，没有自动重读。");}updateControls();super.onPause();
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString(TOKEN,token);}
    @Override protected void onDestroy(){alive=false;generation++;ui.removeCallbacks(preservationPoll);if(confirmationDialog!=null)confirmationDialog.dismiss();ui.removeCallbacks(expiry);if(selectionDialog!=null)selectionDialog.dismiss();if(cancellation!=null)cancellation.cancel();if(current!=null)current.cancel(true);reader.shutdownNow();if(isFinishing())cancelAndClear();super.onDestroy();}
    private String binding(){return inspection==null||selected==null?"":inspection.sha256()+":"+inspection.entries().indexOf(selected);}
    private void confirmPreservation(boolean retry){
        if(!resumed||isFinishing()||selected==null||selected.body()==null||!expireIfNeeded()||!(retry?Preservation.canRetry(binding()):Preservation.canStart(getApplicationContext(),binding()))||confirmationDialog!=null)return;
        final Preservation.Operation original=retry?Preservation.operation:null;
        final NativeBackupInspection snapshot=inspection;final NativeBackupInspection.Entry entry=selected;
        final int index=snapshot.entries().indexOf(entry);final String sourceToken=token;
        String value=entry.body();int limit=Math.min(120,value.length());if(limit>0&&limit<value.length()&&Character.isHighSurrogate(value.charAt(limit-1))&&Character.isLowSurrogate(value.charAt(limit)))limit--;
        String preview=value.isEmpty()?"（明确空字符串）":value.substring(0,limit)+(limit<value.length()?"…":"");
        final boolean[] consumed={false};
        confirmationDialog=new AlertDialog.Builder(this).setTitle("保留完整正文副本？")
            .setMessage((retry?"已按原编号只读核验，但结果仍未确认。只有本次明确确认才再次尝试保留相同完整正文；沿用原编号 "+original.id+"，不生成新编号，不覆盖已有或未完成记录。\n\n":"")+"将保留选中版本的完整正文，不是当前 4096 字符段。\n全文长度："+value.length()+" 个 UTF-16 字符。\n有限预览（最多 120 字符）：\n"+preview
                +"\n\n仅存入本机独立正文副本；不会加入主工作台，不同步、不上传、不恢复整库。检查过期、取消或返回不会删除已保留的正文。来源指纹不是来源认证，保存时间不是原文日期。")
            .setNegativeButton("取消",null).setPositiveButton(retry?"确认沿用原编号重试":"确认保留全文",(dialog,which)->{
                if(consumed[0])return;consumed[0]=true;
                if(!resumed||isFinishing()||inspection!=snapshot||selected!=entry||!sourceToken.equals(token)||!expireIfNeeded())return;
                if(retry)Preservation.retry(getApplicationContext(),directory(),sourceToken,snapshot,index,original);else Preservation.start(getApplicationContext(),directory(),sourceToken,snapshot,index);showPreservation();
            }).create();
        confirmationDialog.setOnDismissListener(dialog->confirmationDialog=null);confirmationDialog.show();
    }
    private void reviewHistory(){
        if(!resumed||isFinishing()||historyDialog!=null||(Preservation.operation!=null&&!Preservation.operation.done))return;
        final String filter=Preservation.hasBinding(getApplicationContext(),binding())?binding():"";
        final List<String> ids=Preservation.historyIds(getApplicationContext(),filter);final Map<String,String> bindings=new LinkedHashMap<>();
        for(String id:ids)bindings.put(id,Preservation.recordedBinding(getApplicationContext(),id));
        if(ids.isEmpty()){Toast.makeText(this,"没有可核验的保留编号记录",Toast.LENGTH_SHORT).show();return;}
        historyDialog=new AlertDialog.Builder(this).setTitle(filter.isEmpty()?"选择原保留编号（仅核验，不重放）":"选择当前正文的原编号（仅核验）").setItems(ids.toArray(new String[0]),(dialog,index)->{
            if(resumed&&!isFinishing()){String id=ids.get(index);Preservation.review(getApplicationContext(),id,filter.isEmpty()?bindings.get(id):filter);showPreservation();}
        }).setNegativeButton("关闭",null).create();historyDialog.setOnDismissListener(dialog->historyDialog=null);historyDialog.show();
    }
    private void showPreservation(){
        ui.removeCallbacks(preservationPoll);if(!alive||!resumed||isFinishing())return;
        Preservation.Operation operation=Preservation.operation;
        if(operation!=null){
            // Acquire completion BEFORE reading its message: reading message first can
            // display stale progress and then stop polling when the worker finishes.
            boolean done=operation.done;
            preservationStatus.setText(operation.message+"\n保留操作编号："+operation.id);
            if(!done)ui.postDelayed(preservationPoll,100L);
        }
        updateControls();
    }

    /** A separately owned write job: no Activity, URI, live repository or UI callback is retained.
     * Receipt is persisted before attempting a save. Process restart performs read-only verification;
     * a missing/corrupt result never authorizes replay. Inspection cancellation cannot delete copies. */
    static final class Preservation {
        static final String PREFERENCES="native-recovered-text-actions";
        static final ExecutorService worker=Executors.newSingleThreadExecutor();
        interface Store {
            NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException;
            NativeRecoveredText read(File directory,String id)throws IOException;
        }
        static Store store=new Store(){
            public NativeRecoveredText save(File directory,String id,NativeBackupInspection source,int index)throws IOException{return NativeRecoveredTextStore.save(directory,id,source,index);}
            public NativeRecoveredText read(File directory,String id)throws IOException{return NativeRecoveredTextStore.read(directory,id);}
        };
        static final class Operation {
            final String id,binding;volatile boolean done,verified,manualReview;
            volatile String message="正在后台保留完整正文；离开页面不会重新提交。";
            Operation(String id,String binding){this.id=id;this.binding=binding;}
        }
        static volatile Operation operation;
        static File directory(Context context)throws IOException{return new File(context.getFilesDir().getCanonicalFile(),"native-recovered-text");}
        static SharedPreferences receipts(Context context){return context.getSharedPreferences(PREFERENCES,Context.MODE_PRIVATE);}
        /** Match every durable receipt, not just whichever operation was viewed most recently. */
        static synchronized boolean hasBinding(Context context,String binding){
            if(binding.isEmpty())return false;
            if(operation!=null&&binding.equals(operation.binding))return true;
            Map<String,?> values=receipts(context).getAll();
            if(binding.equals(values.get("binding")))return true;
            for(Map.Entry<String,?> entry:values.entrySet())if(entry.getKey().startsWith("history:")&&binding.equals(entry.getValue()))return true;
            return false;
        }
        static synchronized List<String> historyIds(Context context,String binding){
            TreeSet<String> ids=new TreeSet<>();Map<String,?> values=receipts(context).getAll();
            for(Map.Entry<String,?> entry:values.entrySet())if(entry.getKey().startsWith("history:")&&NativeRecoveredTextStore.validActionId(entry.getKey().substring(8))&&entry.getValue() instanceof String&&((String)entry.getValue()).matches("[a-f0-9]{64}:[0-9]{1,5}")&&(binding.isEmpty()||binding.equals(entry.getValue())))ids.add(entry.getKey().substring(8));
            Object id=values.get("id"),recent=values.get("binding");if(id instanceof String&&NativeRecoveredTextStore.validActionId((String)id)&&recent instanceof String&&((String)recent).matches("[a-f0-9]{64}:[0-9]{1,5}")&&(binding.isEmpty()||binding.equals(recent)))ids.add((String)id);
            if(operation!=null&&NativeRecoveredTextStore.validActionId(operation.id)&&(binding.isEmpty()||binding.equals(operation.binding)))ids.add(operation.id);
            return new ArrayList<>(ids);
        }
        static synchronized String recordedBinding(Context context,String id){
            Map<String,?> values=receipts(context).getAll();Object historical=values.get("history:"+id);if(historical instanceof String)return(String)historical;
            if(id.equals(values.get("id"))&&values.get("binding") instanceof String)return(String)values.get("binding");
            return operation!=null&&id.equals(operation.id)?operation.binding:"";
        }
        static synchronized boolean canStart(Context context,String binding){return !binding.isEmpty()&&!hasBinding(context,binding)&&(operation==null||(operation.done&&NativeRecoveredTextStore.validActionId(operation.id)));}
        static synchronized boolean canRetry(String binding){return operation!=null&&operation.done&&!operation.verified&&operation.manualReview&&NativeRecoveredTextStore.validActionId(operation.id)&&binding.equals(operation.binding);}
        static synchronized void restore(Context context){
            if(operation!=null)return;
            Map<String,?> receipt=receipts(context).getAll();Object rawId=receipt.get("id"),rawBinding=receipt.get("binding");
            if(rawId==null&&rawBinding==null)return;
            if(!(rawId instanceof String)||!(rawBinding instanceof String)||!NativeRecoveredTextStore.validActionId((String)rawId)||!((String)rawBinding).matches("[a-f0-9]{64}:[0-9]{1,5}")){
                operation=new Operation("无有效编号","");operation.message="上次保留记录无法核验，请先检查已保留正文副本；不会生成新编号或自动重复保存。";operation.done=true;return;
            }
            String id=(String)rawId;
            if(NativeRecoveredTextStore.validActionId(id)){
                operation=new Operation(id,(String)rawBinding);operation.message="正在只读核验上次保留编号；不会再次保存。";
                final Operation original=operation;final Store storage=store;
                worker.submit(()->check(original,context,storage));
            }
        }
        static synchronized void start(Context context,File sourceDirectory,String token,NativeBackupInspection snapshot,int index){
            String binding=snapshot.sha256()+":"+index;if(!canStart(context,binding))return;
            final Operation action=new Operation(NativeRecoveredTextStore.newActionId(),binding);operation=action;
            write(context,sourceDirectory,token,snapshot,index,action);
        }
        static synchronized void retry(Context context,File sourceDirectory,String token,NativeBackupInspection snapshot,int index,Operation original){
            if(operation!=original||!canRetry(snapshot.sha256()+":"+index))return;
            original.done=false;original.manualReview=false;original.message="按本次明确确认，正在沿用原编号尝试保留相同完整正文；不会生成新编号。";
            write(context,sourceDirectory,token,snapshot,index,original);
        }
        private static void write(Context context,File sourceDirectory,String token,NativeBackupInspection snapshot,int index,Operation action){
            final SharedPreferences receipt=receipts(context);final Store storage=store;
            worker.submit(()->{
                // The ID is durable before any copy write. No large text is put in preferences or Bundle.
                try{if(!receipt.edit().putString("id",action.id).putString("binding",action.binding).putString("history:"+action.id,action.binding).commit())throw new IOException("编号未持久记录");}
                catch(Exception notStarted){action.message="无法记录保留操作编号，没有开始写入正文；请先检查本机存储。可先只读核验，再明确确认沿用原编号重试。不会自动重试。";action.done=true;return;}
                try{
                    NativeBackupInspection available=NativeBackupInspectionFiles.read(sourceDirectory,token);
                    if(!available.sha256().equals(snapshot.sha256())||!NativeBackupInspectionFiles.fresh(sourceDirectory,token))throw new IOException("来源失效");
                    storage.save(directory(context),action.id,snapshot,index);
                }catch(Exception unknown){/* A throw can follow a committed write; never call it a definitive failure. */}
                check(action,context,storage);
            });
        }
        static synchronized void recheck(Context context){
            if(operation==null||!operation.done)return;final Operation action=operation;
            action.done=false;action.manualReview=true;action.message="正在只读核验原保留编号；不会重新保存或生成新编号。";
            final Store storage=store;worker.submit(()->check(action,context,storage));
        }
        static synchronized void review(Context context,String id,String binding){
            if(!NativeRecoveredTextStore.validActionId(id)||binding==null||!binding.matches("[a-f0-9]{64}:[0-9]{1,5}")||(operation!=null&&!operation.done))return;
            final Operation action=new Operation(id,binding);operation=action;final Store storage=store;
            action.manualReview=true;action.message="正在只读核验所选历史编号，不会重新保存。";worker.submit(()->check(action,context,storage));
        }
        private static void check(Operation action,Context context,Store storage){
            try{
                NativeRecoveredText saved=storage.read(directory(context),action.id);
                if(!action.id.equals(saved.id())||!action.binding.equals(saved.sourceSha256()+":"+(saved.sourceOrdinal()-1)))throw new IOException("副本不匹配");
                action.verified=true;action.message="已核验并保留完整正文副本，仅在本机独立存放。未加入主工作台、未同步、未上传。可在“已保留正文副本”逐段查看和人工复制。";
            }catch(Exception unknown){action.verified=false;action.message="保留结果尚未核实：可能涉及容量不足、来源失效、存储损坏或写入中断。请到“已保留正文副本”查看，或先仅核验原编号，再明确确认沿用原编号重试相同正文；不会自动重复保存。";}
            finally{action.done=true;}
        }
    }
}

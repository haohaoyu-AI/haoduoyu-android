package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONObject;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.NativeBackupExportFile;

/** Explicit single-scope export. All reads and serialization happen off-main, before SAF. */
public final class ModuleBackupExportActivity extends Activity {
    interface Source {ModuleBackupSelection.Listing list(Activity activity)throws Exception;JSONObject capture(Activity activity,ModuleBackupSelection.Choice choice)throws Exception;}
    static Source source=new Source(){public ModuleBackupSelection.Listing list(Activity a)throws Exception{return ModuleBackupSelection.list(a.getApplicationContext());}public JSONObject capture(Activity a,ModuleBackupSelection.Choice c)throws Exception{return ModuleBackupSelection.capture(a.getApplicationContext(),c);}};
    private final ExecutorService reader=Executors.newSingleThreadExecutor();private final Handler ui=new Handler(Looper.getMainLooper());private Future<?> work;
    private boolean alive,resumed,loading,preparing,binding;private volatile long generation;private String selectedKey="";
    private ModuleBackupSelection.Listing listing;private ModuleBackupSelection.Choice selected;
    private TextView status,receipt;private Spinner choices;private Button refresh,prepare,cancel,acknowledge,archives;
    private final Runnable poll=()->{if(alive&&resumed){renderReceipt();if(listing==null)load();updateControls();}};
    @Override protected void onCreate(Bundle state){
        super.onCreate(state);alive=true;if(state!=null)selectedKey=state.getString("selected_unit_key","");
        LinearLayout root=column();root.setTag("module_export_host");root.setBackground(WorkbenchTheme.backdrop(this));
        if(Build.VERSION.SDK_INT>=30){getWindow().setDecorFitsSystemWindows(false);root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsets.CONSUMED;});}else root.setFitsSystemWindows(true);
        LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(8),dp(8),dp(8),dp(8));header.addView(button("返回",this::finish),new LinearLayout.LayoutParams(dp(64),dp(48)));TextView title=text("按范围导出",23);title.setTypeface(null,android.graphics.Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));root.addView(header);
        ScrollView scroll=new ScrollView(this);LinearLayout body=column();body.setPadding(dp(16),dp(8),dp(16),dp(20));scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView notice=text("只导出明确选中的完整范围，不联网、不覆盖当前资料。\n核心记录、其他模块及同模块其他范围均未包含、未检查。不是完整 App 备份，也不是任意容量分卷。\n每份最终 JSON 上限 40 MiB。单个来源历史过大或正文转义后超限时，整次停止，原数据保留。备份为明文，请存放在信任的位置。",14);notice.setTag("module_export_notice");body.addView(notice);
        status=text("",14);status.setTag("module_export_status");status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(status);
        refresh=button("重新读取范围清单",this::load);refresh.setTag("module_export_refresh");body.addView(refresh,new LinearLayout.LayoutParams(-1,dp(48)));
        choices=new Spinner(this);choices.setTag("module_export_choices");choices.setContentDescription("明确选择一个完整备份范围");body.addView(choices,new LinearLayout.LayoutParams(-1,dp(56)));
        prepare=button("冻结所选范围并另存",this::prepare);prepare.setTag("module_export_prepare");body.addView(prepare,new LinearLayout.LayoutParams(-1,dp(48)));
        receipt=text("",14);receipt.setTag("module_export_receipt");receipt.setTextIsSelectable(true);body.addView(receipt);
        cancel=button("取消本次文件选择",()->{ModuleBackupExportActions.Receipt r=ModuleBackupExportActions.current(this);if(r!=null)ModuleBackupExportActions.cancel(this,r.id);renderReceipt();updateControls();});cancel.setTag("module_export_cancel");body.addView(cancel,new LinearLayout.LayoutParams(-1,dp(48)));
        acknowledge=button("已核对，结束本次记录",this::acknowledge);acknowledge.setTag("module_export_acknowledge");body.addView(acknowledge,new LinearLayout.LayoutParams(-1,dp(48)));
        archives=button("查看整份独立备份",()->{if(resumed&&!preparing)startActivity(new Intent(this,IndependentBackupsActivity.class));});archives.setTag("module_export_archives");body.addView(archives,new LinearLayout.LayoutParams(-1,dp(48)));
        choices.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> p){}public void onItemSelected(AdapterView<?> p,View v,int position,long id){if(!binding&&listing!=null){selected=position>0&&position<=listing.choices.size()?listing.choices.get(position-1):null;selectedKey=selected==null?"":key(selected);updateControls();}}});
        setContentView(root);if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::finish);renderReceipt();updateControls();
    }
    private void load(){
        if(!alive||!resumed||isFinishing()||loading||preparing||ModuleBackupExportActions.current(this)!=null)return;
        loading=true;selected=null;listing=null;choices.setAdapter(null);status.setText("正在读取本机范围清单；不会聚合所有来源正文或访问网站…");long ticket=++generation;updateControls();Source chosen=source;
        work=reader.submit(()->{try{ModuleBackupSelection.Listing result=chosen.list(this);ui.post(()->{if(!current(ticket))return;loading=false;listing=result;status.setText(result.summary);List<String> names=new ArrayList<>();names.add("请选择一个完整范围");int position=0;for(ModuleBackupSelection.Choice c:result.choices){names.add(c.label);if(key(c).equals(selectedKey))position=names.size()-1;}binding=true;choices.setAdapter(adapter(names));choices.setSelection(position);selected=position==0?null:result.choices.get(position-1);binding=false;updateControls();});}
        catch(OutOfMemoryError memory){fail(ticket,"清单读取内存不足；原资料保留，可返回导出核心记录。");}
        catch(Exception failure){fail(ticket,"本机范围清单未完整读出；原资料保留，没有修复、替换或跳过异常后导出。");}});
    }
    private void prepare(){
        if(!alive||!resumed||isFinishing()||loading||preparing||selected==null||ModuleBackupExportActions.current(this)!=null)return;
        final ModuleBackupSelection.Choice choice=selected;final Source chosen=source;long ticket=++generation;preparing=true;status.setText("正在完整冻结："+choice.label+"。核验失败或超过最终字节上限时，不打开保存器。");updateControls();
        work=reader.submit(()->{String stage="";ModuleBackupExportActions.Receipt action=null;
            try{JSONObject document=chosen.capture(this,choice);if(Thread.currentThread().isInterrupted()||generation!=ticket)throw new InterruptedException();stage=NativeBackupExportFile.stageModule(ModuleBackupExportActions.directory(this),document);if(Thread.currentThread().isInterrupted()||generation!=ticket)throw new InterruptedException();action=ModuleBackupExportActions.begin(getApplicationContext(),stage);final ModuleBackupExportActions.Receipt ready=action;
                ui.post(()->{if(!current(ticket)){ModuleBackupExportActions.cancel(getApplicationContext(),ready.id);return;}preparing=false;ModuleBackupExportActions.Receipt now=ModuleBackupExportActions.current(this);if(now==null||!now.id.equals(ready.id)||!now.pending()){renderReceipt();updateControls();return;}
                    try{startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,false).putExtra(Intent.EXTRA_TITLE,"haoduoyu-module-"+choice.module+"-"+ready.id.substring(0,8)+".json"),ready.request);}
                    catch(Exception unavailable){ModuleBackupExportActions.cancel(this,ready.id);status.setText("系统文件保存器不可用或拒绝请求；原资料保留。");}renderReceipt();updateControls();});
            }catch(OutOfMemoryError memory){if(action!=null)ModuleBackupExportActions.cancel(getApplicationContext(),action.id);else ModuleBackupExportActions.discard(getApplicationContext(),stage);fail(ticket,"准备范围副本时内存不足；没有打开保存器，原资料保留。");}
            catch(Exception failure){if(action!=null)ModuleBackupExportActions.cancel(getApplicationContext(),action.id);else ModuleBackupExportActions.discard(getApplicationContext(),stage);fail(ticket,failure instanceof NativeBackupExportFile.TooLarge?"所选范围超过最终 40 MiB 或结构上限；未截断、未跳过历史，未打开保存器。":failure instanceof NativeBackupExportFile.Credentials?"所选范围含异常凭据字段；没有导出，请先核对本机资料。":"所选范围未完整冻结；可能已改变、损坏、超限或含未完成文件。没有打开保存器，原资料保留。");}
        });
    }
    @Override protected void onActivityResult(int request,int result,Intent data){super.onActivityResult(request,result,data);ModuleBackupExportActions.Receipt r=ModuleBackupExportActions.current(this);if(r==null||!r.pending()||r.request!=request)return;
        if(result!=RESULT_OK||data==null||data.getData()==null||data.getClipData()!=null&&data.getClipData().getItemCount()>1||!"content".equalsIgnoreCase(data.getData().getScheme()))ModuleBackupExportActions.cancel(this,r.id);
        else if(!ModuleBackupExportActions.write(this,r.id,request,data.getData()))status.setText("本次文件选择已失效或无法保存写入收据；未自动重试。");renderReceipt();updateControls();}
    private void acknowledge(){ModuleBackupExportActions.Receipt r=ModuleBackupExportActions.current(this);if(!resumed||r==null||r.pending()||ModuleBackupExportActions.busy(r.id))return;new AlertDialog.Builder(this).setTitle("结束本次导出记录？").setMessage("请先核对系统保存位置。目标可能未完成时，不会代你重写。结束只清理本次冻结缓存，本机业务资料不变；之后可明确准备另一份副本。").setNegativeButton("继续保留",null).setPositiveButton("已核对，结束",(dialog,which)->{if(ModuleBackupExportActions.acknowledge(this,r.id)){renderReceipt();if(listing==null)load();}updateControls();}).show();}
    private void renderReceipt(){if(receipt==null)return;ui.removeCallbacks(poll);ModuleBackupExportActions.Receipt r=ModuleBackupExportActions.current(this);receipt.setText(r==null?"尚无进行中的导出记录。":r.message+"\n操作编号："+r.id);if(alive&&resumed&&r!=null&&(r.inProgress()||ModuleBackupExportActions.busy(r.id)))ui.postDelayed(poll,250);}
    private void updateControls(){if(refresh==null)return;ModuleBackupExportActions.Receipt r=ModuleBackupExportActions.current(this);boolean ready=alive&&resumed&&!isFinishing()&&!loading&&!preparing&&r==null;refresh.setEnabled(ready);choices.setEnabled(ready&&listing!=null);prepare.setEnabled(ready&&selected!=null);cancel.setEnabled(resumed&&r!=null&&r.pending());acknowledge.setEnabled(resumed&&r!=null&&!r.pending()&&!ModuleBackupExportActions.busy(r.id));archives.setEnabled(resumed&&!preparing);}
    private void fail(long ticket,String message){ui.post(()->{if(!current(ticket))return;loading=preparing=false;status.setText(message);renderReceipt();updateControls();});}
    private boolean current(long ticket){return alive&&resumed&&!isFinishing()&&generation==ticket;}
    @Override protected void onResume(){super.onResume();resumed=true;renderReceipt();if(listing==null&&ModuleBackupExportActions.current(this)==null)load();else updateControls();}
    @Override protected void onPause(){resumed=false;generation++;if(work!=null&&(loading||preparing))work.cancel(true);loading=preparing=false;ui.removeCallbacks(poll);updateControls();super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString("selected_unit_key",selectedKey);}
    @Override protected void onDestroy(){alive=false;generation++;if(work!=null)work.cancel(true);reader.shutdownNow();ui.removeCallbacks(poll);super.onDestroy();}
    private static String key(ModuleBackupSelection.Choice c){try{StringBuilder out=new StringBuilder();for(byte b:java.security.MessageDigest.getInstance("SHA-256").digest((c.module+"\n"+c.identity).getBytes(java.nio.charset.StandardCharsets.UTF_8)))out.append(String.format(Locale.ROOT,"%02x",b&255));return out.toString();}catch(Exception unavailable){throw new IllegalStateException(unavailable);}}
    private ArrayAdapter<String> adapter(List<String> rows){return new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,rows);}
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);v.setSaveEnabled(false);return v;}
    private TextView text(String s,int size){TextView v=new TextView(this);v.setText(s);v.setTextSize(size);v.setTextColor(WorkbenchTheme.color(v.getContext(),WorkbenchTheme.INK));v.setPadding(0,dp(8),0,dp(8));v.setSaveEnabled(false);return v;}
    private Button button(String s,Runnable action){Button v=new Button(this);v.setText(s);WorkbenchTheme.button(v);v.setSaveEnabled(false);v.setOnClickListener(view->action.run());return v;}
    private int dp(int n){return WorkbenchTheme.dp(this,n);}
}

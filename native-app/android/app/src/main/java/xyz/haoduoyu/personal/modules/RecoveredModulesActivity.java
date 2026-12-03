package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.NativeBackupArchiveStore;

/** Explicit read-only navigation inside one retained archive. All displayed text is native,
 * non-HTML and non-linkified. Never opens an active store, runtime or remote URI. */
public final class RecoveredModulesActivity extends Activity {
    public static final String EXTRA_ARCHIVE="retained_module_archive";
    static final int PAGE_CHARS=4096;
    private static final String BASE_NOTICE="独立只读副本 · 不覆盖当前资料，不联网、不执行历史队列。\n来源和时间是文件记载，不代表已验证身份。未知字段仍在原归档中。";
    interface Source { RecoveredModulesCatalog read(Activity activity,String id)throws Exception; }
    static Source source=(activity,id)->RecoveredModulesCatalog.read(IndependentBackupActions.directory(activity.getApplicationContext()),id);
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private Future<?> work;
    private boolean alive,resumed,loading,binding,compactLayout;
    private long generation;
    private String archiveId="";
    private int groupIndex,recordIndex=-1,partIndex,pageIndex;
    private RecoveredModulesCatalog catalog;
    private RecoveredModulesCatalog.Record selected;
    private LinearLayout listPanel,detailPanel;
    private Spinner groups,parts;
    private TextView status,notice,detailTitle,body,page;
    private ListView records;
    private Button previous,next,copy,retry,back;
    private final List<Integer> starts=new ArrayList<>();

    @Override protected void onCreate(Bundle state){
        super.onCreate(state);alive=true;compactLayout=getResources().getConfiguration().screenHeightDp<480;
        String value=getIntent().getStringExtra(EXTRA_ARCHIVE);if(NativeBackupArchiveStore.validActionId(value))archiveId=value;
        if(state!=null){groupIndex=Math.max(0,state.getInt("recovery.group",0));recordIndex=state.getInt("recovery.record",-1);partIndex=Math.max(0,state.getInt("recovery.part",0));pageIndex=Math.max(0,state.getInt("recovery.page",0));}
        LinearLayout root=column();root.setTag("recovered_modules_host");root.setBackground(WorkbenchTheme.backdrop(this));root.setSaveEnabled(false);
        if(Build.VERSION.SDK_INT>=30){getWindow().setDecorFitsSystemWindows(false);root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsets.CONSUMED;});}else root.setFitsSystemWindows(true);
        LinearLayout header=row();header.setGravity(Gravity.CENTER_VERTICAL);header.setPadding(dp(8),dp(8),dp(8),dp(8));
        back=button("返回",this::goBack);back.setTag("recovery_back");header.addView(back,new LinearLayout.LayoutParams(dp(64),dp(48)));
        TextView title=text("备份资料",23);title.setTypeface(null,android.graphics.Typeface.BOLD);header.addView(title,new LinearLayout.LayoutParams(0,-2,1));Button info=button("说明",this::showInfo);info.setTag("recovery_info");header.addView(info,new LinearLayout.LayoutParams(dp(64),dp(48)));root.addView(header);
        notice=text(BASE_NOTICE,12);notice.setTag("recovery_notice");notice.setPadding(dp(16),dp(4),dp(16),dp(8));root.addView(notice);
        status=text("",12);status.setTag("recovery_status");status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);status.setPadding(dp(16),dp(4),dp(16),dp(8));root.addView(status);
        retry=button("重新核验这份备份",this::load);retry.setTag("recovery_retry");root.addView(retry,new LinearLayout.LayoutParams(-1,dp(48)));
        listPanel=column();groups=new Spinner(this);groups.setTag("recovery_groups");groups.setContentDescription("选择备份模块和来源");listPanel.addView(groups,new LinearLayout.LayoutParams(-1,dp(52)));
        records=new ListView(this);records.setTag("recovery_records");records.setDividerHeight(dp(1));listPanel.addView(records,new LinearLayout.LayoutParams(-1,0,1));root.addView(listPanel,new LinearLayout.LayoutParams(-1,0,1));
        detailPanel=column();detailPanel.setVisibility(View.GONE);detailTitle=text("",16);detailTitle.setTag("recovery_record_title");detailTitle.setMaxLines(2);detailTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);detailTitle.setPadding(dp(16),dp(8),dp(16),dp(8));detailPanel.addView(detailTitle);
        parts=new Spinner(this);parts.setTag("recovery_parts");parts.setContentDescription("选择原始记录字段");detailPanel.addView(parts,new LinearLayout.LayoutParams(-1,dp(52)));
        ScrollView scroll=new ScrollView(this);body=text("",15);body.setTag("recovery_body");body.setTextIsSelectable(true);body.setPadding(dp(16),dp(12),dp(16),dp(12));body.setLineSpacing(dp(3),1);body.setSaveEnabled(false);scroll.addView(body);detailPanel.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        page=text("",12);page.setTag("recovery_page");page.setGravity(Gravity.CENTER);detailPanel.addView(page);
        LinearLayout controls=row();previous=button("上一段",()->movePage(-1));next=button("下一段",()->movePage(1));previous.setTag("recovery_previous");next.setTag("recovery_next");controls.addView(previous,new LinearLayout.LayoutParams(0,dp(48),1));controls.addView(next,new LinearLayout.LayoutParams(0,dp(48),1));detailPanel.addView(controls);
        copy=button("复制当前段字段值",this::copy);copy.setTag("recovery_copy");detailPanel.addView(copy,new LinearLayout.LayoutParams(-1,dp(48)));root.addView(detailPanel,new LinearLayout.LayoutParams(-1,0,1));setContentView(root);
        groups.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> parent){}public void onItemSelected(AdapterView<?> parent,View view,int position,long id){if(!binding&&catalog!=null&&position!=groupIndex){groupIndex=position;recordIndex=-1;partIndex=pageIndex=0;showGroup();}}});
        records.setOnItemClickListener((parent,view,position,id)->{if(!loading&&catalog!=null){recordIndex=position;partIndex=pageIndex=0;showRecord();}});
        parts.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onNothingSelected(AdapterView<?> parent){}public void onItemSelected(AdapterView<?> parent,View view,int position,long id){if(!binding&&selected!=null&&position!=partIndex){partIndex=position;pageIndex=0;preparePages();}}});
        if(Build.VERSION.SDK_INT>=33)getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,this::goBack);
        updateControls();
    }
    private void load(){
        if(!alive||!resumed||isFinishing()||loading)return;
        if(archiveId.isEmpty()){status.setText("没有有效的已保留备份编号；没有读取其他文件。");retry.setEnabled(false);return;}
        notice.setText(compactLayout?"只读备份，不改当前库。完整覆盖与来源请点“说明”。":BASE_NOTICE);showMetadata(true);long ticket=++generation;loading=true;catalog=null;selected=null;starts.clear();body.setText("");page.setText("");detailTitle.setText("");records.setAdapter(null);groups.setAdapter(null);parts.setAdapter(null);listPanel.setVisibility(View.VISIBLE);detailPanel.setVisibility(View.GONE);status.setText("正在完整核验原始归档与模块关联…");updateControls();
        Source chosen=source;work=reader.submit(()->{
            try{RecoveredModulesCatalog result=chosen.read(this,archiveId);ui.post(()->{if(!current(ticket))return;loading=false;catalog=result;status.setText(result.summary+"共 "+result.groups.size()+" 个分组、"+result.recordCount+" 条记录（含历史版本）。\n原导出时间："+result.exportedAt);showCatalog();});}
            catch(OutOfMemoryError memory){fail(ticket,"此备份超出当前内存可浏览范围；原始归档保留，可返回导出整份文件。");}
            catch(Exception invalid){fail(ticket,"该备份模块未完整核验，未显示部分资料。可返回使用核心记录检查或重新导出原文件；原始归档保留。");}
        });
    }
    private void fail(long ticket,String message){ui.post(()->{if(!current(ticket))return;loading=false;catalog=null;selected=null;starts.clear();body.setText("");page.setText("");status.setText(message);updateControls();});}
    private boolean current(long ticket){return alive&&resumed&&!isFinishing()&&ticket==generation;}
    private void showCatalog(){
        if(catalog==null)return;notice.setText(compactLayout?"只读备份，不改当前库。完整覆盖与来源请点“说明”。":BASE_NOTICE+"\n备份覆盖："+catalog.summary);binding=true;List<String> labels=new ArrayList<>();for(RecoveredModulesCatalog.Group group:catalog.groups)labels.add(group.name+"（"+group.records.size()+"）");groups.setAdapter(adapter(labels));groupIndex=Math.min(groupIndex,Math.max(0,labels.size()-1));groups.setSelection(groupIndex);binding=false;
        if(labels.isEmpty()){status.append("\n这份备份明确没有可浏览的模块集合。");recordIndex=-1;}showGroup();if(recordIndex>=0)showRecord();
    }
    private void showGroup(){
        selected=null;starts.clear();showMetadata(true);listPanel.setVisibility(View.VISIBLE);detailPanel.setVisibility(View.GONE);body.setText("");page.setText("");detailTitle.setText("");parts.setAdapter(null);
        if(catalog!=null&&!catalog.groups.isEmpty()){
            RecoveredModulesCatalog.Group group=catalog.groups.get(groupIndex);List<String> labels=new ArrayList<>();for(RecoveredModulesCatalog.Record record:group.records)labels.add(record.title+(record.date.isEmpty()?"":"\n"+record.date));records.setAdapter(adapter(labels));
            if(group.records.isEmpty()){recordIndex=-1;status.setText("原导出："+catalog.exportedAt+"\n当前分组明确为空，不代表其他来源或当前资料库为空。");}
            else status.setText("原导出："+catalog.exportedAt+"\n"+catalog.groups.size()+" 个分组 / "+catalog.recordCount+" 条（含历史）；当前分组 "+group.records.size()+" 条。");
        }updateControls();
    }
    private void showRecord(){
        if(catalog==null||catalog.groups.isEmpty())return;List<RecoveredModulesCatalog.Record> rows=catalog.groups.get(groupIndex).records;
        if(recordIndex<0||recordIndex>=rows.size()){recordIndex=-1;return;}selected=rows.get(recordIndex);showMetadata(false);detailTitle.setText(selected.title);listPanel.setVisibility(View.GONE);detailPanel.setVisibility(View.VISIBLE);
        List<String> names=new ArrayList<>();for(RecoveredModulesCatalog.Part part:selected.parts)names.add(part.name);binding=true;parts.setAdapter(adapter(names));partIndex=Math.min(partIndex,Math.max(0,names.size()-1));parts.setSelection(partIndex);binding=false;preparePages();
    }
    private void preparePages(){
        starts.clear();if(selected!=null&&!selected.parts.isEmpty()){
            String text=selected.parts.get(partIndex).text;starts.add(0);int offset=0;while(offset+PAGE_CHARS<text.length()){int end=offset+PAGE_CHARS;if(Character.isHighSurrogate(text.charAt(end-1)))end--;starts.add(end);offset=end;}
        }pageIndex=Math.min(pageIndex,Math.max(0,starts.size()-1));showPage();
    }
    private String segment(){String text=selected.parts.get(partIndex).text;int start=starts.get(pageIndex),end=pageIndex+1<starts.size()?starts.get(pageIndex+1):text.length();return text.substring(start,end);}
    private void showPage(){
        if(starts.isEmpty()){body.setText("没有本页支持的字段。完整原始记录仍保留在归档中。");page.setText("");}
        else{String value=segment();body.setText(value.isEmpty()?"（该字段是明确空字符串）":value);page.setText("第 "+(pageIndex+1)+" / "+starts.size()+" 段 · 仅复制当前段字段值");}updateControls();
    }
    private void movePage(int direction){if(!resumed||loading||selected==null||starts.isEmpty())return;int nextPage=pageIndex+direction;if(nextPage>=0&&nextPage<starts.size()){pageIndex=nextPage;showPage();}}
    private void copy(){
        if(!resumed||isFinishing()||loading||selected==null||starts.isEmpty()||!selected.parts.get(partIndex).copyable)return;
        try { ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);if(clipboard==null)throw new IllegalStateException();
        ClipData data=ClipData.newPlainText("备份字段当前段",segment());PersistableBundle extra=new PersistableBundle();extra.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extra);clipboard.setPrimaryClip(data);
        Toast.makeText(this,"已复制当前段字段值；没有恢复、上传或执行链接",Toast.LENGTH_SHORT).show();
        }catch(RuntimeException unavailable){Toast.makeText(this,"系统剪贴板不可用；原始归档和当前记录没有改变",Toast.LENGTH_SHORT).show();}
    }
    private void showMetadata(boolean shown){notice.setVisibility(shown?View.VISIBLE:View.GONE);status.setVisibility(shown?View.VISIBLE:View.GONE);retry.setVisibility(shown?View.VISIBLE:View.GONE);}
    private void showInfo(){if(!resumed||isFinishing())return;String details=BASE_NOTICE+(catalog==null?"":"\n\n备份覆盖："+catalog.summary+"\n原导出："+catalog.exportedAt+"\n"+catalog.groups.size()+" 个分组 / "+catalog.recordCount+" 条（含历史）")+"\n\n文本字段保留原文；数字按等值格式显示。JSON null 不是文本，不提供复制。";new android.app.AlertDialog.Builder(this).setTitle("备份资料说明").setMessage(details).setPositiveButton("关闭",null).setNeutralButton("重新核验",(dialog,which)->load()).show();}
    private void goBack(){if(detailPanel!=null&&detailPanel.getVisibility()==View.VISIBLE){recordIndex=-1;partIndex=pageIndex=0;showGroup();}else finish();}
    @SuppressWarnings("deprecation") @Override public void onBackPressed(){goBack();}
    private void updateControls(){if(retry==null)return;retry.setEnabled(resumed&&!loading&&!archiveId.isEmpty());groups.setEnabled(resumed&&!loading&&catalog!=null);records.setEnabled(resumed&&!loading&&catalog!=null);parts.setEnabled(resumed&&!loading&&selected!=null);copy.setEnabled(resumed&&!loading&&selected!=null&&!starts.isEmpty()&&selected.parts.get(partIndex).copyable);previous.setEnabled(resumed&&!loading&&selected!=null&&pageIndex>0);next.setEnabled(resumed&&!loading&&selected!=null&&pageIndex+1<starts.size());}
    @Override protected void onResume(){super.onResume();resumed=true;if(catalog==null)load();else updateControls();}
    @Override protected void onPause(){resumed=false;if(loading){generation++;if(work!=null)work.cancel(true);loading=false;}updateControls();super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putInt("recovery.group",groupIndex);out.putInt("recovery.record",recordIndex);out.putInt("recovery.part",partIndex);out.putInt("recovery.page",pageIndex);}
    @Override protected void onDestroy(){alive=false;generation++;if(work!=null)work.cancel(true);reader.shutdownNow();super.onDestroy();}
    private ArrayAdapter<String> adapter(List<String> values){return new ArrayAdapter<>(this,android.R.layout.simple_list_item_1,values);}
    private LinearLayout column(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.VERTICAL);v.setSaveEnabled(false);return v;}
    private LinearLayout row(){LinearLayout v=new LinearLayout(this);v.setOrientation(LinearLayout.HORIZONTAL);v.setSaveEnabled(false);return v;}
    private TextView text(String value,int size){TextView v=new TextView(this);v.setText(value);v.setTextSize(size);v.setTextColor(WorkbenchTheme.color(v.getContext(),WorkbenchTheme.INK));v.setSaveEnabled(false);return v;}
    private Button button(String value,Runnable action){Button v=new Button(this);v.setText(value);WorkbenchTheme.button(v);v.setSaveEnabled(false);v.setOnClickListener(view->action.run());return v;}
    private int dp(int size){return WorkbenchTheme.dp(this,size);}
}

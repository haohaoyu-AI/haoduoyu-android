package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import xyz.haoduoyu.personal.offline.NativeRecoveredText;
import xyz.haoduoyu.personal.offline.NativeRecoveredTextStore;

/** App-private, read-only view of independently retained bodies. Never opens source backups,
 * repositories, network, queues or login. Only a random selected ID and segment index survive
 * rotation. File contents, original dates and permissions are never restored into the workbench. */
public final class RecoveredTextActivity extends Activity {
    private static final String SELECTED="recovered_text_id",PAGE="recovered_text_page";
    static final int PAGE_CHARS=4096;
    interface Source {
        NativeRecoveredTextStore.Listing list(File directory)throws IOException;
        NativeRecoveredText read(File directory,String id)throws IOException;
    }
    static Source source=new Source(){
        public NativeRecoveredTextStore.Listing list(File directory)throws IOException{return NativeRecoveredTextStore.list(directory);}
        public NativeRecoveredText read(File directory,String id)throws IOException{return NativeRecoveredTextStore.read(directory,id);}
    };
    private final ExecutorService reader=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private Future<?> current;
    private long generation;
    private boolean alive,resumed,loading;
    private String selectedId="";
    private int pageIndex;
    private NativeRecoveredText selected;
    private List<NativeRecoveredTextStore.Summary> entries=Collections.emptyList();
    private final List<Integer> pageStarts=new ArrayList<>();
    private TextView status,detail,body,pageStatus;
    private Button browse,refresh,copy,previous,next;
    private AlertDialog selectionDialog;

    @Override protected void onCreate(Bundle saved){
        super.onCreate(saved);alive=true;
        if(saved!=null){String id=saved.getString(SELECTED,"");selectedId=NativeRecoveredTextStore.validActionId(id)?id:"";pageIndex=Math.max(0,saved.getInt(PAGE,0));}
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(xyz.haoduoyu.personal.WorkbenchTheme.BACKGROUND);root.setSaveEnabled(false);setContentView(root);
        if(Build.VERSION.SDK_INT>=30){getWindow().setDecorFitsSystemWindows(false);root.setOnApplyWindowInsetsListener((v,insets)->{android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsets.CONSUMED;});root.requestApplyInsets();}else root.setFitsSystemWindows(true);
        LinearLayout heading=new LinearLayout(this);Button back=button("返回");back.setOnClickListener(v->finish());heading.addView(back);heading.addView(text("已保留正文副本",21));root.addView(heading);
        ScrollView scroll=new ScrollView(this);scroll.setFillViewport(true);LinearLayout content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(12),0,dp(12),dp(16));scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        content.addView(text("仅查看本机独立正文副本，可逐段人工复制。未加入主工作台，不同步、不上传、不执行队列、不恢复整库。\n本页不编辑或删除。检查副本过期、取消或返回不会删除这里的已保留正文。保存时间不是原文日期；来源指纹不证明真实、最新或未经篡改。",15));
        status=text("正在读取本机独立正文副本…",14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);content.addView(status);
        refresh=button("刷新本机副本列表");refresh.setOnClickListener(v->loadList());content.addView(refresh);
        browse=button("选择已保留正文");browse.setOnClickListener(v->browse());content.addView(browse);
        detail=text("请选择一个正文副本。",14);detail.setTextIsSelectable(true);content.addView(detail);
        body=text("",16);body.setTextIsSelectable(true);body.setHorizontallyScrolling(false);content.addView(body);
        pageStatus=text("",14);content.addView(pageStatus);
        LinearLayout pages=new LinearLayout(this);previous=button("上一段");previous.setOnClickListener(v->{if(resumed&&!isFinishing()&&selected!=null&&pageIndex>0){pageIndex--;showPage();}});next=button("下一段");next.setOnClickListener(v->{if(resumed&&!isFinishing()&&selected!=null&&pageIndex+1<pageStarts.size()){pageIndex++;showPage();}});pages.addView(previous,new LinearLayout.LayoutParams(0,-2,1));pages.addView(next,new LinearLayout.LayoutParams(0,-2,1));content.addView(pages);
        copy=button("复制当前段正文");copy.setOnClickListener(v->copy());content.addView(copy);updateControls();
    }
    private File directory()throws IOException{return new File(getFilesDir().getCanonicalFile(),"native-recovered-text");}
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size){TextView result=new TextView(this);result.setText(value);result.setTextSize(size);result.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.INK);result.setPadding(dp(8),dp(8),dp(8),dp(8));result.setSaveEnabled(false);return result;}
    private Button button(String value){Button result=new Button(this);result.setText(value);result.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.ACCENT);result.setAllCaps(false);result.setMinHeight(dp(48));result.setSaveEnabled(false);return result;}
    private void updateControls(){if(browse==null)return;browse.setEnabled(resumed&&!loading&&!entries.isEmpty());refresh.setEnabled(resumed&&!loading);copy.setEnabled(resumed&&!loading&&selected!=null);previous.setEnabled(resumed&&!loading&&selected!=null&&pageIndex>0);next.setEnabled(resumed&&!loading&&selected!=null&&pageIndex+1<pageStarts.size());}
    private boolean current(long request){return alive&&resumed&&!isFinishing()&&request==generation;}
    private void clearBody(){selected=null;pageStarts.clear();body.setText("");detail.setText("请选择一个正文副本。");pageStatus.setText("");}
    private void loadList(){
        if(!resumed||isFinishing()||loading)return;final long request=++generation;final Source readerSource=source;
        loading=true;entries=Collections.emptyList();clearBody();status.setText("正在只读核验本机副本列表…");updateControls();
        current=reader.submit(()->{
            try{NativeRecoveredTextStore.Listing listing=readerSource.list(directory());ui.post(()->{
                if(!current(request))return;loading=false;entries=listing.entries();
                StringBuilder message=new StringBuilder("已核验 ").append(entries.size()).append(" 个本机独立正文副本。");
                if(!listing.problems().isEmpty()){message.append("\n另有 ").append(listing.problems().size()).append(" 项损坏或未完成，未展示为成功副本。请保留现状核对，不会自动删除、修复或重新保存。");int shown=Math.min(12,listing.problems().size());for(int i=0;i<shown;i++){NativeRecoveredTextStore.Problem problem=listing.problems().get(i);message.append("\n").append(problem.id()==null?"未识别项目":problem.id()).append("：").append(problem.message());}if(shown<listing.problems().size())message.append("\n仅显示前 ").append(shown).append(" 条问题，另有 ").append(listing.problems().size()-shown).append(" 条未逐项显示；文件均保留，不能视为无问题。");}
                if(entries.isEmpty())message.append("\n没有可查看的完整正文。可返回备份检查页明确选择并确认保留。");
                status.setText(message);updateControls();
                if(!selectedId.isEmpty()){boolean found=false;for(NativeRecoveredTextStore.Summary summary:entries)if(selectedId.equals(summary.id())){found=true;break;}if(found)loadBody(selectedId,false);else{selectedId="";pageIndex=0;}}
            });}catch(Exception failure){ui.post(()->{if(!current(request))return;loading=false;status.setText("本机副本列表无法核验，可能损坏或存储不可用。没有读取原备份、修改正文或自动重试。");updateControls();});}
        });
    }
    private void browse(){
        if(!resumed||isFinishing()||loading||entries.isEmpty()||selectionDialog!=null)return;
        final List<NativeRecoveredTextStore.Summary> snapshot=entries;String[] labels=new String[snapshot.size()];
        for(int i=0;i<labels.length;i++){NativeRecoveredTextStore.Summary value=snapshot.get(i);labels[i]=value.label()+" · "+value.characterCount()+" 字符\n本机保存："+Instant.ofEpochMilli(value.savedAtMillis());}
        selectionDialog=new AlertDialog.Builder(this).setTitle("选择已保留的独立正文副本").setItems(labels,(dialog,index)->{if(resumed&&!isFinishing()&&!loading&&entries==snapshot)loadBody(snapshot.get(index).id(),true);}).setNegativeButton("关闭",null).create();
        selectionDialog.setOnDismissListener(dialog->selectionDialog=null);selectionDialog.show();
    }
    private void loadBody(String id,boolean resetPage){
        if(!resumed||isFinishing()||loading||!NativeRecoveredTextStore.validActionId(id))return;
        final long request=++generation;final Source readerSource=source;
        selectedId=id;if(resetPage)pageIndex=0;loading=true;clearBody();detail.setText("正在只读核验所选正文…");updateControls();
        current=reader.submit(()->{try{NativeRecoveredText result=readerSource.read(directory(),id);ui.post(()->{
            if(!current(request)||!id.equals(selectedId))return;loading=false;selected=result;
            detail.setText(result.label()+"\n本机保存时间："+Instant.ofEpochMilli(result.savedAtMillis())+"（不是原文日期）\n来源文件 SHA-256："+result.sourceSha256()+"\n仅用于区分所选来源，不是认证，也不证明最新或未篡改。\n副本编号："+result.id()+"\n完整正文长度："+result.body().length()+" 个 UTF-16 字符");
            preparePages();showPage();
        });}catch(Exception failure){ui.post(()->{if(!current(request))return;loading=false;clearBody();detail.setText("所选正文无法核验，可能损坏、缺失或写入尚未完成。未展示部分正文，没有修改或重新保存。请刷新列表核对。");updateControls();});}});
    }
    private void preparePages(){
        pageStarts.clear();String value=selected.body();int start=0;pageStarts.add(0);
        while(start+PAGE_CHARS<value.length()){int end=start+PAGE_CHARS;if(Character.isHighSurrogate(value.charAt(end-1))&&Character.isLowSurrogate(value.charAt(end)))end--;pageStarts.add(end);start=end;}
        pageIndex=Math.min(pageIndex,pageStarts.size()-1);
    }
    private String segment(){String value=selected.body();int start=pageStarts.get(pageIndex),end=pageIndex+1<pageStarts.size()?pageStarts.get(pageIndex+1):value.length();return value.substring(start,end);}
    private void showPage(){String part=segment();body.setText(part.isEmpty()?"（明确空文本；复制得到空字符串）":part);pageStatus.setText("第 "+(pageIndex+1)+" / "+pageStarts.size()+" 段 · 每段最多 4096 个 UTF-16 字符，不拆分 emoji 代理对。可逐段查看全部正文；复制仅含当前段。"+(pageStarts.size()==1?"本段即完整正文。":""));updateControls();}
    private void copy(){
        if(!resumed||isFinishing()||loading||selected==null)return;ClipboardManager manager=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
        if(manager==null){Toast.makeText(this,"剪贴板不可用；没有复制",Toast.LENGTH_SHORT).show();return;}
        try{ClipData data=ClipData.newPlainText("独立正文副本当前段",segment());PersistableBundle extras=new PersistableBundle();extras.putBoolean("android.content.extra.IS_SENSITIVE",true);data.getDescription().setExtras(extras);manager.setPrimaryClip(data);Toast.makeText(this,pageStarts.size()>1?"已复制当前段，不是完整正文；未同步、未上传":"已复制完整所选正文；未同步、未上传",Toast.LENGTH_SHORT).show();}
        catch(RuntimeException unavailable){Toast.makeText(this,"复制未完成，正文副本未改变",Toast.LENGTH_SHORT).show();}
    }
    @Override protected void onResume(){super.onResume();resumed=true;loadList();}
    @Override protected void onPause(){resumed=false;generation++;if(current!=null)current.cancel(true);current=null;loading=false;if(selectionDialog!=null){selectionDialog.dismiss();selectionDialog=null;}clearBody();updateControls();super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putString(SELECTED,selectedId);out.putInt(PAGE,pageIndex);}
    @Override protected void onDestroy(){alive=false;generation++;if(current!=null)current.cancel(true);reader.shutdownNow();if(selectionDialog!=null)selectionDialog.dismiss();super.onDestroy();}
}

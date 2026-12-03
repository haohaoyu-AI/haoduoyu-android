package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.json.JSONObject;
import xyz.haoduoyu.personal.MainActivity;
import xyz.haoduoyu.personal.offline.AndroidApiTransport;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.DraftExportFile;

/** Explicit, read-only CSV download followed by a separate user-selected document save. */
public final class PublicationExportActivity extends Activity {
    public static final String NOTICE = "当前身份可见的全部已发布记录；不含存稿；不按网站筛选；不是完整备份。";
    private static final String PREFS = "publication-export-state", BUNDLE_TOKEN = "publication_export_token";
    private static final int SAVE_CSV = 4101;
    private static final Set<String> ACTIVE_WRITES = new HashSet<>();
    interface Downloader { Download read() throws Exception; }
    interface Provider { Downloader open(PublicationExportActivity activity) throws Exception; }
    static Provider provider = activity -> PublicationExportActivity::download;
    static final class Download {
        final byte[] bytes;final String scope;
        Download(byte[] bytes, String scope) {this.bytes = bytes == null ? null : bytes.clone();this.scope = scope;}
    }
    private static final class Frozen {
        final byte[] bytes;final JSONObject metadata;final String scope;
        Frozen(byte[] bytes, JSONObject metadata, String scope) {this.bytes = bytes;this.metadata = metadata;this.scope = scope;}
    }
    private final Handler callbacks = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private Future<?> readingTask;
    private boolean alive, resumed, reading, restoring;
    private long generation;
    private String token = "";
    private JSONObject metadata;
    private String scope = "";
    private Button readButton, saveButton, loginButton;
    private TextView status, preview;
    private final Runnable cooldownTick = this::updateControls;
    private final SharedPreferences.OnSharedPreferenceChangeListener changes = (prefs, key) -> {if (resumed) {displayResults();updateControls();}};

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);alive = true;token = saved == null ? "" : saved.getString(BUNDLE_TOKEN, "");
        LinearLayout root = new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackgroundColor(xyz.haoduoyu.personal.WorkbenchTheme.BACKGROUND);setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {getWindow().setDecorFitsSystemWindows(false);root.setOnApplyWindowInsetsListener((v,insets) -> {android.graphics.Insets bars=insets.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());v.setPadding(bars.left,bars.top,bars.right,bars.bottom);return WindowInsets.CONSUMED;});root.requestApplyInsets();} else root.setFitsSystemWindows(true);
        LinearLayout heading = new LinearLayout(this);Button back = button("返回");back.setOnClickListener(v -> finish());heading.addView(back);heading.addView(text("导出发布记录 CSV",21));root.addView(heading);
        android.widget.ScrollView scroll=new android.widget.ScrollView(this);scroll.setFillViewport(true);LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);scroll.addView(body);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        TextView notice = text(NOTICE + "\n先读取并检查文件，再由你选择保存位置。打开此页不会自动联网。",15);body.addView(notice);
        status = text("尚未读取发布记录",14);status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);body.addView(status);
        preview = text("",15);body.addView(preview);
        readButton = button("读取发布记录 CSV");readButton.setOnClickListener(v -> beginRead());body.addView(readButton);
        saveButton = button("选择文件并保存");saveButton.setOnClickListener(v -> chooseDestination());body.addView(saveButton);
        loginButton = button("查看现有登录入口");loginButton.setVisibility(View.GONE);loginButton.setOnClickListener(v -> startActivity(new Intent(this,MainActivity.class).putExtra(MainActivity.EXPLICIT_WEB_EXTRA,true)));body.addView(loginButton);
        updateControls();
    }
    private int dp(int value) {return Math.round(value*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size) {TextView view=new TextView(this);view.setText(value);view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.INK);view.setTextSize(size);view.setPadding(dp(16),dp(10),dp(16),dp(10));return view;}
    private Button button(String value) {Button view=new Button(this);view.setText(value);view.setAllCaps(false);view.setMinHeight(dp(48));return view;}
    private SharedPreferences prefs() {return getApplicationContext().getSharedPreferences(PREFS,MODE_PRIVATE);}
    private File directory() {return new File(getCacheDir(),"publication-export-copies");}
    private String state(String value) {return prefs().getString("state:"+value,"");}
    private boolean writing() {synchronized(ACTIVE_WRITES){return !ACTIVE_WRITES.isEmpty();}}
    private void updateControls() {
        callbacks.removeCallbacks(cooldownTick);if(!alive||readButton==null)return;
        long remaining=prefs().getLong("retry_until",0)-System.currentTimeMillis();boolean awaiting=!token.isEmpty()&&"picker".equals(state(token));
        readButton.setEnabled(!reading&&!restoring&&!awaiting&&!writing()&&remaining<=0);
        saveButton.setEnabled(!token.isEmpty()&&metadata!=null&&!reading&&!restoring&&!awaiting&&!writing());
        if(remaining>0&&resumed)callbacks.postDelayed(cooldownTick,remaining);
    }
    private static Download download() throws Exception {
        AndroidApiTransport transport=new AndroidApiTransport();ApiClient client=new ApiClient(transport);JSONObject me=client.me();
        if(me==null||!(me.opt("id") instanceof String)||me.optString("id").isEmpty())throw new IOException("当前身份未完整核实");
        String identity=ApiClient.isPublicBusiness(me)?"公开工作台 · 当前公开账号范围":"已核实的网站管理员会话 · 当前身份可见范围";
        return new Download(transport.readPublicationCsv(PublicationCsv.MAX_BYTES),identity);
    }
    private void beginRead() {
        if(!resumed||reading||restoring||writing()||!token.isEmpty()&&"picker".equals(state(token))||System.currentTimeMillis()<prefs().getLong("retry_until",0))return;
        discardCurrent();final long request=++generation;final Context app=getApplicationContext();final File dir=directory();reading=true;loginButton.setVisibility(View.GONE);status.setText("正在核实身份并读取 CSV，未保存到外部文件…");updateControls();
        readingTask=reader.submit(() -> {
            String staged="";
            try {
                Downloader downloader=provider.open(this);Download result=downloader.read();checkInterrupted();
                if(result==null||result.scope==null||result.scope.trim().isEmpty()||result.scope.length()>256)throw new IOException("导出身份范围无法核对");
                byte[] bytes=result.bytes==null?null:result.bytes.clone();JSONObject info=PublicationCsv.inspect(bytes);
                JSONObject frozen=new JSONObject().put("format","haoduoyu-publication-export-copy-v1").put("scope",result.scope).put("metadata",info).put("base64",Base64.encodeToString(bytes,Base64.NO_WRAP));
                checkInterrupted();staged=DraftExportFile.stage(dir,"application/json","publication-copy.json",frozen.toString());
                final String completed=staged;final Frozen data=new Frozen(bytes,info,result.scope);
                callbacks.post(() -> {if(!alive||!resumed||request!=generation){discard(app,dir,completed);return;}reading=false;token=completed;prefs().edit().putString("state:"+token,"ready").commit();showFrozen(data);status.setText("完整 CSV 已核验并冻结在本机；尚未保存到所选位置");updateControls();});
            } catch(Exception failure) {
                if(!staged.isEmpty())discard(app,dir,staged);
                callbacks.post(() -> {if(!alive||!resumed||request!=generation)return;reading=false;metadata=null;preview.setText("");
                    boolean denied=failure instanceof ApiClient.ApiException&&(((ApiClient.ApiException)failure).status==401||((ApiClient.ApiException)failure).status==403);
                    if(denied){loginButton.setVisibility(View.VISIBLE);status.setText("登录或访问权限需要核对，请使用现有登录入口；未自动重试。");}
                    else if(failure instanceof ApiClient.ApiException&&((ApiClient.ApiException)failure).status==429){long delay=((ApiClient.ApiException)failure).retryAfterMillis;delay=delay>0?Math.min(delay,86400000L):60000L;prefs().edit().putLong("retry_until",System.currentTimeMillis()+delay).commit();status.setText("读取过于频繁，请稍后手动重试；没有自动重试。");}
                    else status.setText("CSV 未完整读取或校验失败，没有导出部分数据；请稍后手动重试。");updateControls();});
            }
        });
    }
    private static void checkInterrupted() throws InterruptedException {if(Thread.currentThread().isInterrupted())throw new InterruptedException("CSV 读取已取消");}
    private void showFrozen(Frozen frozen) {
        metadata=frozen.metadata;scope=frozen.scope;
        preview.setText("读取时身份范围："+scope+"\n已发布记录 "+metadata.optLong("row_count")+" 条 · "+metadata.optLong("byte_length")+" 字节\n保持原始 CSV 字节、BOM、换行和表格公式保护。此副本不会自动更新。");
    }
    private static Frozen readFrozen(File directory,String token) throws Exception {
        JSONObject stage=DraftExportFile.read(directory,token);JSONObject raw=new JSONObject(stage.getString("content"));
        if(!"haoduoyu-publication-export-copy-v1".equals(raw.optString("format")))throw new IOException("冻结副本格式无效");
        Object encoded=raw.opt("base64"),scope=raw.opt("scope");
        if(!(encoded instanceof String)||((String)encoded).length()>((PublicationCsv.MAX_BYTES+2)/3)*4||!(scope instanceof String)||((String)scope).trim().isEmpty()||((String)scope).length()>256)throw new IOException("冻结副本无法核对");
        byte[] bytes=Base64.decode((String)encoded,Base64.NO_WRAP);JSONObject info=PublicationCsv.inspect(bytes),expected=raw.getJSONObject("metadata");
        for(String key:new String[]{"format","sha256","column_count","byte_length","row_count"})if(!info.get(key).toString().equals(expected.get(key).toString()))throw new IOException("CSV 冻结副本校验不匹配");
        return new Frozen(bytes,info,(String)scope);
    }
    private void restoreFrozen() {
        if(token.isEmpty()||metadata!=null||restoring||reading)return;final String selected=token;final long request=++generation;final File dir=directory();restoring=true;status.setText("正在核对已读取的本机冻结副本…");updateControls();
        readingTask=reader.submit(() -> {try {Frozen data=readFrozen(dir,selected);callbacks.post(() -> {if(!alive||!resumed||request!=generation||!selected.equals(token))return;restoring=false;showFrozen(data);status.setText("picker".equals(state(token))?"等待系统文件选择结果…":"已恢复读取时的冻结副本；尚未保存到所选位置");updateControls();});}
            catch(Exception failure){callbacks.post(() -> {if(!alive||!resumed||request!=generation||!selected.equals(token))return;restoring=false;discardCurrent();status.setText("冻结副本已失效，请手动重新读取；没有写入外部文件。");updateControls();});}});
    }
    private void chooseDestination() {
        if(token.isEmpty()||metadata==null||reading||restoring||writing()||"picker".equals(state(token)))return;
        prefs().edit().putString("state:"+token,"picker").commit();updateControls();
        Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("text/csv").putExtra(Intent.EXTRA_TITLE,"haoduoyu-articles.csv");
        try {startActivityForResult(intent,SAVE_CSV);status.setText("请选择 CSV 保存位置；尚未完成保存。");}
        catch(android.content.ActivityNotFoundException missing){discardCurrent();status.setText("没有系统文件保存器，冻结副本已取消；网站记录未改变。");updateControls();}
    }
    @SuppressWarnings("deprecation") @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);if(request!=SAVE_CSV)return;
        final String selected=token;
        if(selected.isEmpty()||!"picker".equals(state(selected))){status.setText("文件选择结果已失效，请重新读取后保存；没有重放保存。");return;}
        generation++;if(readingTask!=null)readingTask.cancel(true);reading=false;restoring=false;token="";metadata=null;scope="";preview.setText("");
        final Context app=getApplicationContext();final File dir=directory();
        if(result!=RESULT_OK||data==null||data.getData()==null){discard(app,dir,selected);status.setText("已取消文件保存，私有冻结副本已清理；网站记录未改变。");updateControls();return;}
        final Uri destination=data.getData();
        if(!"content".equalsIgnoreCase(destination.getScheme())){discard(app,dir,selected);status.setText("保存位置无效，请使用系统文件保存器；没有写入。");updateControls();return;}
        boolean recorded=false;
        synchronized(ACTIVE_WRITES){
            if(!"picker".equals(state(selected))||!ACTIVE_WRITES.add(selected)){
                status.setText("文件选择结果已失效，请重新读取后保存；没有重放保存。");updateControls();return;
            }
            // A commit can notify the listener inline. Register the active write before it sees working.
            try{recorded=prefs().edit().putString("state:"+selected,"working").commit();}
            catch(RuntimeException unavailable){/* No durable receipt was confirmed. */}
            finally{if(!recorded)ACTIVE_WRITES.remove(selected);}
        }
        if(!recorded){
            try{discard(app,dir,selected);}catch(RuntimeException unavailable){/* Still do not open the target. */}
            status.setText("无法保存导出收据，未打开目标文件。请重新读取后选择保存位置。");updateControls();return;
        }
        final ContentResolver resolver=app.getContentResolver();final ExecutorService job=Executors.newSingleThreadExecutor();
        status.setText("正在写入所选文件，尚未确认完成…");updateControls();
        job.execute(() -> {
            String outcome;
            try {Frozen frozen=readFrozen(dir,selected);try(OutputStream output=resolver.openOutputStream(destination,"wt")){if(output==null)throw new IOException("无法打开目标文件");output.write(frozen.bytes);output.flush();}outcome="发布记录 CSV 已保存，原始字节保持不变；网站记录未改变。";}
            catch(Exception failure){outcome="CSV 保存未完成，目标文件可能不完整；请检查文件并重新读取、另选位置保存。网站记录未改变。";}
            DraftExportFile.discard(dir,selected);
            synchronized(ACTIVE_WRITES){app.getSharedPreferences(PREFS,MODE_PRIVATE).edit().remove("state:"+selected).putString("result:"+selected,outcome).commit();ACTIVE_WRITES.remove(selected);}
            callbacks.post(() -> {displayResults();if(alive){status.setText("文件保存任务已结束，请查看结果提示。");updateControls();}});job.shutdown();
        });
    }
    private static void discard(Context app,File directory,String token) {DraftExportFile.discard(directory,token);app.getSharedPreferences(PREFS,MODE_PRIVATE).edit().remove("state:"+token).commit();}
    private void discardCurrent() {if(!token.isEmpty())discard(getApplicationContext(),directory(),token);token="";metadata=null;scope="";if(preview!=null)preview.setText("");}
    private void displayResults() {
        // A completed writer may post after rotation. The active page owns receipt delivery.
        if (!alive || !resumed) return;
        List<String> messages=new ArrayList<>();
        synchronized(ACTIVE_WRITES){SharedPreferences prefs=prefs();SharedPreferences.Editor edit=prefs.edit();
            for(Map.Entry<String,?> entry:prefs.getAll().entrySet()){if(!(entry.getValue() instanceof String))continue;String key=entry.getKey(),value=(String)entry.getValue();
                if(key.startsWith("result:")){messages.add(value);edit.remove(key);}
                else if(key.startsWith("state:")&&"working".equals(value)&&!ACTIVE_WRITES.contains(key.substring(6))){messages.add("上次 CSV 保存结果未确认，请检查目标文件；没有自动重试。");DraftExportFile.discard(directory(),key.substring(6));edit.remove(key);}}
            if(!messages.isEmpty())edit.commit();}
        for(String message:messages)Toast.makeText(getApplicationContext(),message,Toast.LENGTH_LONG).show();
    }
    @Override protected void onResume() {super.onResume();resumed=true;prefs().registerOnSharedPreferenceChangeListener(changes);displayResults();restoreFrozen();updateControls();}
    @Override protected void onPause() {resumed=false;prefs().unregisterOnSharedPreferenceChangeListener(changes);callbacks.removeCallbacks(cooldownTick);generation++;if(readingTask!=null)readingTask.cancel(true);if(reading)status.setText("读取已暂停，没有自动重试；请手动重新读取。");reading=false;restoring=false;super.onPause();}
    @Override protected void onSaveInstanceState(Bundle out) {out.putString(BUNDLE_TOKEN,token);super.onSaveInstanceState(out);}
    @Override protected void onDestroy() {alive=false;generation++;reader.shutdownNow();callbacks.removeCallbacks(cooldownTick);if(isFinishing()&&!token.isEmpty())discardCurrent();super.onDestroy();}
}

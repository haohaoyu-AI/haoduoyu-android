package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.Future;
import xyz.haoduoyu.personal.MainActivity;
import xyz.haoduoyu.personal.offline.ApiClient;

/** Native controls and truthful cached/loading/error states shared by the three read modules. */
public abstract class NativeReadActivity extends Activity {
    protected static final int PAPER = xyz.haoduoyu.personal.WorkbenchTheme.BACKGROUND, INK = xyz.haoduoyu.personal.WorkbenchTheme.INK;
    protected static final int MUTED = xyz.haoduoyu.personal.WorkbenchTheme.MUTED, ACCENT = xyz.haoduoyu.personal.WorkbenchTheme.ACCENT;
    protected LinearLayout content;
    protected LinearLayout localControls;
    protected TextView state;
    protected Button refresh;
    private LinearLayout denied;
    private Button offlineCopy;
    private AlertDialog offlinePrompt;
    private final Runnable unlockRefresh = () -> updateRefreshCooldown();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Future<?> current;
    private long generation, retryAt;
    private boolean alive, resumed;
    protected interface Fetcher extends ModuleRuntime.Fetcher { }
    protected interface Renderer { void render(ModuleData data, boolean cached, long fetchedAt); }

    protected abstract void reload();
    protected void onReadAccessChanged() { }
    @Override protected void onCreate(Bundle saved) { super.onCreate(saved); alive = true;if(saved!=null)retryAt=saved.getLong("module.retryAt",0); }
    protected int dp(int value) { return Math.round(value*getResources().getDisplayMetrics().density); }
    protected TextView text(String value,int size,int color) {
        TextView v = new TextView(this); v.setText(value); v.setTextSize(size); v.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(this,color)); return v;
    }
    protected Button button(String value) {
        Button v = new Button(this); v.setText(value); v.setAllCaps(false); v.setTextSize(14); v.setTextColor(ACCENT);
        v.setMinHeight(dp(48)); v.setMinimumHeight(dp(48)); v.setPadding(dp(8),dp(4),dp(8),dp(4));xyz.haoduoyu.personal.WorkbenchTheme.button(v);return v;
    }
    protected void createPage(String title) {
        LinearLayout root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setBackground(xyz.haoduoyu.personal.WorkbenchTheme.backdrop(this));
        setContentView(root);
        xyz.haoduoyu.personal.NativeWindowInsets.install(this,root,(bars,keyboard,visible) ->
                root.setPadding(bars.left,bars.top,bars.right,Math.max(bars.bottom,keyboard)));
        LinearLayout top=new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);top.setPadding(dp(16),0,dp(8),0);
        Button back=button("返回");back.setContentDescription("返回原生工作台");
        back.setOnClickListener(v->finish());top.addView(back,new LinearLayout.LayoutParams(-2,-2));
        refresh=button("刷新");
        refresh.setOnClickListener(v->{if(android.os.SystemClock.elapsedRealtime()>=retryAt)reload();});
        top.addView(refresh,new LinearLayout.LayoutParams(-2,-2));root.addView(top);
        TextView heading=text(title,22,INK);heading.setTypeface(null,Typeface.BOLD);
        heading.setGravity(Gravity.CENTER_VERTICAL);heading.setMinimumHeight(dp(48));
        heading.setPadding(dp(24),0,dp(16),0);
        if(android.os.Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        boolean landscape=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        if(landscape)top.addView(heading,1,new LinearLayout.LayoutParams(0,-2,1));
        else{
            top.addView(new View(this),1,new LinearLayout.LayoutParams(0,1,1));
            root.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        }
        state=text("正在读取…",14,MUTED);state.setPadding(dp(24),0,dp(16),dp(8));
        state.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);root.addView(state);
        offlineCopy=button("查看上次离线副本");offlineCopy.setVisibility(View.GONE);root.addView(offlineCopy);
        localControls=new LinearLayout(this);localControls.setOrientation(LinearLayout.VERTICAL);localControls.setPadding(dp(12),0,dp(12),0);root.addView(localControls);
        FrameLayout body=new FrameLayout(this);root.addView(body,new LinearLayout.LayoutParams(-1,0,1));
        content=new LinearLayout(this);content.setOrientation(LinearLayout.VERTICAL);content.setPadding(dp(12),0,dp(12),dp(8));body.addView(content,new FrameLayout.LayoutParams(-1,-1));
        denied=new LinearLayout(this);denied.setOrientation(LinearLayout.VERTICAL);denied.setGravity(Gravity.CENTER);denied.setPadding(dp(24),dp(24),dp(24),dp(24));
        TextView reason=text("当前工作台需要有效登录或访问权限。旧离线副本仍保留，未显示为当前数据。",16,INK);denied.addView(reason);
        Button login=button("查看现有登录入口");login.setOnClickListener(v->startActivity(new Intent(this,MainActivity.class).putExtra(MainActivity.EXPLICIT_WEB_EXTRA,true)));denied.addView(login);denied.setVisibility(View.GONE);body.addView(denied,new FrameLayout.LayoutParams(-1,-1));
    }

    protected void request(String key,boolean authenticated,Fetcher fetcher,Renderer renderer) {
        if(offlinePrompt!=null){offlinePrompt.dismiss();offlinePrompt=null;}
        if (current!=null) current.cancel(true);
        final long target=++generation;
        if(android.os.SystemClock.elapsedRealtime()<retryAt){state.setText("服务暂时限制读取，请稍后再刷新；已有副本仍保留");updateRefreshCooldown();return;}
        retryAt=0;offlineCopy.setVisibility(View.GONE);content.setVisibility(View.INVISIBLE);
        refresh.setEnabled(false);state.setText("正在核对连接并读取…");
        current=ModuleRuntime.get(this).load(key,authenticated,fetcher,new ModuleRuntime.Callback(){
            private boolean valid(){return alive&&target==generation;}
            private void show(){content.setVisibility(View.VISIBLE);denied.setVisibility(View.GONE);}
            private boolean render(ModuleData data,boolean cached,long at){try{renderer.render(data,cached,at);show();return true;}catch(RuntimeException invalid){onReadAccessChanged();content.setVisibility(View.INVISIBLE);state.setText("副本格式无法验证，请刷新重新读取");return false;}}
            @Override public void cached(ModuleCache.Entry entry){if(!valid())return;if(render(entry.data,true,entry.fetchedAt))state.setText("上次完整副本 · "+time(entry.fetchedAt)+" · 正在刷新");}
            @Override public void scopeChanged(){if(!valid())return;onReadAccessChanged();content.setVisibility(View.INVISIBLE);state.setText("工作台身份已变化，正在读取当前范围；旧副本单独保留");}
            @Override public void offlineAvailable(ModuleCache.Entry entry,Exception failure){
                if(!valid())return;offlineCopy.setVisibility(View.VISIBLE);
                offlineCopy.setOnClickListener(view -> offlinePrompt = new AlertDialog.Builder(NativeReadActivity.this)
                    .setTitle("查看保存的离线副本？")
                    .setMessage("当前无法在线核实工作台身份。这是上次工作台保存于 "+time(entry.fetchedAt)+" 的完整副本，可能不属于当前登录身份。仅在你确认需要时查看。")
                    .setPositiveButton("查看离线副本",(dialog,which)->{if(valid()&&render(entry.data,true,entry.fetchedAt))state.setText("离线副本 · "+time(entry.fetchedAt)+" · 当前工作台身份未在线核实");})
                    .setNegativeButton("取消",null).show());
            }
            @Override public void loaded(ModuleData data,long fetchedAt,boolean saved){
                if(!valid())return;refresh.setEnabled(true);if(!render(data,false,fetchedAt))return;
                if(!data.complete)state.setText("部分数据 · "+(data.note.isEmpty()?"读取尚未完成":data.note)+" · 未替换完整副本");
                else state.setText((saved?"已更新并保存离线副本 · ":"已读取，离线副本未保存 · ")+time(fetchedAt)+(data.note.isEmpty()?"":" · "+data.note));
            }
            @Override public void failed(Exception failure,boolean hasCachedCopy){
                if(!valid())return;boolean access=failure instanceof ApiClient.ApiException&&(((ApiClient.ApiException)failure).status==401||((ApiClient.ApiException)failure).status==403);
                if(access){offlineCopy.setVisibility(View.GONE);onReadAccessChanged();content.setVisibility(View.GONE);denied.setVisibility(View.VISIBLE);}
                String message=access?"登录或访问权限需要核对":safeMessage(failure);
                state.setText((hasCachedCopy&&!access?"刷新未完成，保留上次完整副本 · ":"读取未完成 · ")+message);
                long delay=failure instanceof ApiClient.ApiException?((ApiClient.ApiException)failure).retryAfterMillis:0;
                if(delay>0){retryAt=android.os.SystemClock.elapsedRealtime()+Math.min(delay,86400000L);state.append(" · 请稍后再试");updateRefreshCooldown();}
                else refresh.setEnabled(true);
            }
        });
    }
    /** Read the active device database in the background, with no network or old-identity fallback. */
    protected void requestLocal(ModuleRuntime.LocalFetcher fetcher,Renderer renderer){
        if(offlinePrompt!=null){offlinePrompt.dismiss();offlinePrompt=null;}
        if(current!=null)current.cancel(true);
        final long target=++generation;retryAt=0;offlineCopy.setVisibility(View.GONE);
        refresh.setEnabled(false);content.setVisibility(View.INVISIBLE);state.setText("正在读取本机记录…");
        current=ModuleRuntime.get(this).loadLocal(fetcher,new ModuleRuntime.Callback(){
            private boolean valid(){return alive&&target==generation;}
            @Override public void cached(ModuleCache.Entry entry){}
            @Override public void scopeChanged(){}
            @Override public void loaded(ModuleData data,long at,boolean saved){
                if(!valid())return;refresh.setEnabled(true);
                try{renderer.render(data,false,at);denied.setVisibility(View.GONE);content.setVisibility(View.VISIBLE);state.setText("本机记录 · 已包含未同步内容 · 无需联网");}
                catch(RuntimeException invalid){content.setVisibility(View.INVISIBLE);state.setText("本机记录暂时无法完整显示；原资料保留");}
            }
            @Override public void failed(Exception failure,boolean old){
                if(!valid())return;refresh.setEnabled(true);content.setVisibility(View.INVISIBLE);
                state.setText("本机记录尚未完整读取；原资料保留，可稍后重试");
            }
        });
    }

    private void updateRefreshCooldown(){
        ui.removeCallbacks(unlockRefresh);
        if(!alive||refresh==null)return;
        long remaining=retryAt-android.os.SystemClock.elapsedRealtime();
        refresh.setEnabled(remaining<=0);
        if(remaining>0)ui.postDelayed(unlockRefresh,remaining);
    }
    @Override protected void onSaveInstanceState(Bundle out){super.onSaveInstanceState(out);out.putLong("module.retryAt",retryAt);}
    private static String time(long value){return DateTimeFormatter.ofPattern("MM-dd HH:mm").withZone(ZoneId.of("Asia/Shanghai")).format(Instant.ofEpochMilli(value));}
    private static String safeMessage(Exception error){if(error instanceof ApiClient.TransportException)return "当前无法连接网络";String m=error.getMessage();return m==null||m.isEmpty()?"请稍后重试":m.substring(0,Math.min(220,m.length()));}
    protected void copy(String value){ClipboardManager c=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);if(c!=null)c.setPrimaryClip(ClipData.newPlainText("好多鱼",value));Toast.makeText(this,"已复制",Toast.LENGTH_SHORT).show();}
    protected void showTextDialog(String title,String value){TextView body=text(value,16,INK);body.setTextIsSelectable(true);body.setPadding(dp(20),dp(12),dp(20),dp(12));ScrollView scroll=new ScrollView(this);scroll.addView(body);new AlertDialog.Builder(this).setTitle(title).setView(scroll).setPositiveButton("关闭",null).setNeutralButton("复制",(d,w)->copy(value)).show();}
    @Override protected void onResume(){super.onResume();alive=true;if(resumed&&content!=null)reload();resumed=true;if(retryAt>0)updateRefreshCooldown();}
    @Override protected void onPause(){alive=false;ui.removeCallbacks(unlockRefresh);if(current!=null)current.cancel(true);generation++;super.onPause();}
    @Override protected void onDestroy(){if(offlinePrompt!=null)offlinePrompt.dismiss();alive=false;generation++;if(current!=null)current.cancel(true);ui.removeCallbacksAndMessages(null);super.onDestroy();}
}

package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.memos.NativeMemoEditor;

/** Native b242 memo phone frontend. No WebView, login, network writes or upload-consent changes. */
public final class NativeMemosActivity extends Activity {
    private final Handler main=new Handler(Looper.getMainLooper());
    private final ExecutorService startup=Executors.newSingleThreadExecutor();
    private NativePageShell shell;
    private OfflineRuntime runtime;
    private NativeMemoEditor editor;
    private NativeMemoEditor.Session session;
    private LinearLayout toolbar,document,library,bodyContainer,draftStrip;
    private FrameLayout surface;
    private TextView status,error,detail,noteError;
    private Button back,add,zoom,menu;
    private MemoInput title,body;
    private boolean alive,settingText,opening,navigating;
    private Dialog sheet;
    private PopupWindow popup;
    private int desiredSelectionStart=-1,desiredSelectionEnd=-1,desiredScroll;
    private boolean desiredFullscreen;
    private android.window.OnBackInvokedCallback backCallback;
    private final Runnable autosave=()->{if(alive&&editor!=null&&session!=null&&!isComposing()){session.composing=false;editor.save(session,null);}};
    private final Runnable refresh=()->{if(alive&&editor!=null&&session==null)renderList();};

    @Override public void onCreate(Bundle saved){
        // Also required by manifest-free native View.draw/Skia verification.
        int appTheme=getResources().getIdentifier("AppTheme","style",getPackageName());setTheme(appTheme==0?android.R.style.Theme_Material_Light_NoActionBar:appTheme);super.onCreate(saved);alive=true;
        shell=new NativePageShell(this,"memo",new NativePageShell.Callbacks(){public void onSettings(View anchor){showGear(anchor);}public void onNavigate(String tab){navigate(tab);}});shell.setHeading("备忘录");setContentView(shell.host);
        buildPage();if(Build.VERSION.SDK_INT>=33){backCallback=this::handleBack;getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,backCallback);}
        String savedKey=saved==null?"":saved.getString("memo_key","");String savedPane=saved==null?"":saved.getString("memo_pane","");
        if(saved!=null){desiredSelectionStart=saved.getInt("selection_start",-1);desiredSelectionEnd=saved.getInt("selection_end",-1);desiredScroll=saved.getInt("body_scroll",0);desiredFullscreen=saved.getBoolean("fullscreen",false);}
        startup.execute(()->{try{OfflineRuntime ready=OfflineRuntime.get(getApplicationContext());ready.local.execute(()->main.post(()->{
            if(!alive)return;runtime=ready;editor=new NativeMemoEditor(ready.repository,ready.local,command->main.post(command),new File(getFilesDir(),"native-memo-recovery-v1"),new NativeMemoEditor.Listener(){public void changed(NativeMemoEditor.Session changed){if(alive&&changed==session){renderState();if(changed.dirty&&!changed.saving&&!changed.recovered&&changed.error.isEmpty())scheduleSave();}}public void failed(String message){if(alive)showError(message);}});
            ready.listen(refresh);add.setEnabled(true);status.setText("自动保存");
            String key=!savedKey.isEmpty()?savedKey:ready.repository.uiState("native_memo_key","");String pane=!savedPane.isEmpty()?savedPane:ready.repository.uiState("native_memo_pane","notes");
            if("editor".equals(pane)&&!key.isEmpty())open(key,false);else renderList();
        }));}catch(Exception failure){main.post(()->{if(alive){status.setText("读取失败");showError("本机资料暂时无法读取，原数据库与恢复副本均未清空。"+NativeMemoEditor.message(failure));}});}});
    }
    private int dp(int value){return shell.dp(value);}
    private LinearLayout vertical(){LinearLayout value=new LinearLayout(this);value.setOrientation(LinearLayout.VERTICAL);return value;}
    private LinearLayout row(){LinearLayout value=new LinearLayout(this);value.setGravity(Gravity.CENTER_VERTICAL);return value;}
    private void buildPage(){
        toolbar=row();back=plainButton("‹ 返回笔记");back.setTag("memo_back");back.setVisibility(View.GONE);back.setOnClickListener(v->returnToList());toolbar.addView(back,new LinearLayout.LayoutParams(-2,dp(44)));
        status=shell.text("正在读取…",13,WorkbenchTheme.MUTED);status.setTag("memo_status");LinearLayout.LayoutParams statusParams=new LinearLayout.LayoutParams(-2,-2);statusParams.leftMargin=dp(8);toolbar.addView(status,statusParams);
        LinearLayout.LayoutParams toolParams=new LinearLayout.LayoutParams(-1,dp(44));toolParams.bottomMargin=dp(14);shell.content.addView(toolbar,toolParams);
        draftStrip=vertical();draftStrip.setVisibility(View.GONE);shell.content.addView(draftStrip,new LinearLayout.LayoutParams(-1,-2));
        error=shell.text("",13,WorkbenchTheme.ACCENT);error.setTag("memo_error");error.setPadding(dp(12),dp(12),dp(12),dp(12));error.setBackground(WorkbenchTheme.surface(this,0xd9ffffff,12,true));error.setVisibility(View.GONE);error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);LinearLayout.LayoutParams errParams=new LinearLayout.LayoutParams(-1,-2);errParams.bottomMargin=dp(12);shell.content.addView(error,errParams);
        surface=new FrameLayout(this);surface.setTag("memo_surface");surface.setBackground(WorkbenchTheme.surface(this,0x91ffffff,20,true));surface.setMinimumHeight(dp(Math.round(getResources().getDisplayMetrics().heightPixels/getResources().getDisplayMetrics().density*.55f)));shell.content.addView(surface,new LinearLayout.LayoutParams(-1,-2));
        library=vertical();library.setMinimumHeight(surface.getMinimumHeight());library.setBackground(WorkbenchTheme.surface(this,0x59f1e2d7,20,false));surface.addView(library,new FrameLayout.LayoutParams(-1,-2));
        document=vertical();document.setTag("memo_document");document.setPadding(dp(16),dp(16),dp(16),dp(16));document.setVisibility(View.GONE);surface.addView(document,new FrameLayout.LayoutParams(-1,-2));
        LinearLayout documentHead=new LinearLayout(this);documentHead.setGravity(Gravity.TOP);document.addView(documentHead,new LinearLayout.LayoutParams(-1,-2));
        title=new MemoInput();title.setTag("memo_title");title.setHint("笔记标题");title.setSingleLine(true);title.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);title.setTextSize(16);title.setTypeface(null,Typeface.BOLD);title.setPadding(0,dp(6),0,dp(16));title.setBackground(divider());title.setMinimumHeight(dp(44));documentHead.addView(title,new LinearLayout.LayoutParams(0,-2,1));
        zoom=plainButton("");zoom.setTag("memo_fullscreen");zoom.setContentDescription("放大正文");zoom.setPadding(dp(10),dp(10),dp(10),dp(10));zoom.setCompoundDrawables(null,fullscreenIcon(false),null,null);zoom.setOnClickListener(v->toggleFullscreen(!shell.isFullscreen()));LinearLayout.LayoutParams zoomParams=new LinearLayout.LayoutParams(dp(44),dp(44));zoomParams.leftMargin=dp(12);documentHead.addView(zoom,zoomParams);
        bodyContainer=vertical();document.addView(bodyContainer,new LinearLayout.LayoutParams(-1,-2));
        body=new MemoInput();body.setTag("memo_body");body.setHint("写下需要长期记住的信息…");body.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);body.setTextSize(16);body.setGravity(Gravity.TOP|Gravity.START);body.setLineSpacing(30.4f*getResources().getDisplayMetrics().scaledDensity-body.getPaint().getFontSpacing(),1);body.setPadding(0,dp(20),0,dp(20));body.setBackgroundColor(0x00000000);body.setMinHeight(dp(Math.round(getResources().getDisplayMetrics().heightPixels/getResources().getDisplayMetrics().density*.45f)));body.setHorizontallyScrolling(false);bodyContainer.addView(body,new LinearLayout.LayoutParams(-1,-2));
        noteError=shell.text("",13,WorkbenchTheme.ACCENT);noteError.setTag("memo_note_error");noteError.setVisibility(View.GONE);noteError.setPadding(0,dp(12),0,dp(12));noteError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);document.addView(noteError,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout footer=row();footer.setMinimumHeight(dp(54));footer.setPadding(0,dp(12),0,0);footer.setBackground(topDivider());document.addView(footer,new LinearLayout.LayoutParams(-1,-2));detail=shell.text("0 / 65536 字节 · 自动保存",11,WorkbenchTheme.MUTED);detail.setTag("memo_detail");footer.addView(detail,new LinearLayout.LayoutParams(0,-2,1));menu=plainButton("⋯");menu.setTag("memo_actions");menu.setTextSize(21);menu.setContentDescription("笔记操作");menu.setOnClickListener(v->showActions());footer.addView(menu,new LinearLayout.LayoutParams(dp(44),dp(44)));
        TextWatcher watcher=new TextWatcher(){public void beforeTextChanged(CharSequence text,int start,int count,int after){}public void onTextChanged(CharSequence text,int start,int before,int count){}public void afterTextChanged(Editable text){if(!settingText&&editor!=null&&session!=null){editor.update(session,title.getText().toString(),body.getText().toString(),isComposing());renderState();scheduleSave();}}};title.addTextChangedListener(watcher);body.addTextChangedListener(watcher);
        add=plainButton("＋");add.setTag("memo_add");add.setTextSize(21);add.setContentDescription("新建笔记");add.setEnabled(false);add.setOnClickListener(v->{if(editor!=null&&!editor.isCreating()){add.setEnabled(false);editor.create(created->{if(alive){add.setEnabled(true);showSession(created,true);}});}});
    }
    private Button plainButton(String text){Button view=shell.button(text);view.setBackground(WorkbenchTheme.surface(this,0xa8ffffff,12,true));view.setPadding(dp(9),dp(9),dp(9),dp(9));return view;}
    private Drawable divider(){return lineDrawable(false);}private Drawable topDivider(){return lineDrawable(true);}
    private Drawable lineDrawable(boolean top){return new Drawable(){final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);public void draw(Canvas canvas){Rect bounds=getBounds();paint.setColor(0x1f514944);paint.setStrokeWidth(dp(1));canvas.drawLine(bounds.left,top?bounds.top+.5f:bounds.bottom-.5f,bounds.right,top?bounds.top+.5f:bounds.bottom-.5f,paint);}public void setAlpha(int alpha){}public void setColorFilter(ColorFilter filter){}public int getOpacity(){return PixelFormat.TRANSLUCENT;}};}
    private Drawable fullscreenIcon(boolean expanded){Drawable result=new Drawable(){final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);public void draw(Canvas canvas){Rect bounds=getBounds();canvas.save();canvas.translate(bounds.left,bounds.top);canvas.scale(bounds.width()/24f,bounds.height()/24f);paint.setColor(WorkbenchTheme.color(NativeMemosActivity.this,WorkbenchTheme.INK));paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.7f);for(int x:new int[]{4,20})for(int y:new int[]{4,20}){float directionX=x==4?1:-1,directionY=y==4?1:-1;float originX=expanded?x+directionX*5:x,originY=expanded?y+directionY*5:y;float sign=expanded?-1:1;canvas.drawLine(originX,originY,originX+directionX*sign*6,originY,paint);canvas.drawLine(originX,originY,originX,originY+directionY*sign*6,paint);}canvas.restore();}public void setAlpha(int alpha){}public void setColorFilter(ColorFilter filter){}public int getOpacity(){return PixelFormat.TRANSLUCENT;}};result.setBounds(0,0,dp(18),dp(18));return result;}
    private void renderList(){if(editor==null)return;session=null;document.setVisibility(View.GONE);library.setVisibility(View.VISIBLE);back.setVisibility(View.GONE);library.removeAllViews();error.setVisibility(View.GONE);status.setText("自动保存");((LinearLayout.LayoutParams)status.getLayoutParams()).leftMargin=0;
        renderDraftStrip();LinearLayout head=row();head.setPadding(dp(16),dp(16),dp(16),dp(16));TextView label=shell.text("笔记",14,WorkbenchTheme.MUTED);head.addView(label,new LinearLayout.LayoutParams(0,-2,1));if(add.getParent()!=null)((ViewGroup)add.getParent()).removeView(add);head.addView(add,new LinearLayout.LayoutParams(dp(44),dp(44)));library.addView(head,new LinearLayout.LayoutParams(-1,-2));
        LinearLayout list=vertical();list.setPadding(dp(10),0,dp(10),dp(16));library.addView(list,new LinearLayout.LayoutParams(-1,-2));List<JSONObject> rows=editor.rows(false);
        if(rows.isEmpty()){TextView empty=shell.text("点 ＋ 开始记录。",13,WorkbenchTheme.MUTED);empty.setPadding(dp(12),dp(12),dp(12),dp(12));list.addView(empty);}
        for(JSONObject memo:rows){String key=memo.optString("entity_id");LinearLayout item=new LinearLayout(this);item.setGravity(Gravity.TOP);Button select=shell.button(memo.optString("title","未命名笔记"));select.setTextSize(14);select.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);select.setPadding(dp(12),dp(10),dp(12),dp(10));select.setMinimumHeight(dp(44));select.setMinHeight(dp(44));select.setTag("memo_open:"+key);select.setOnClickListener(v->open(key,false));item.addView(select,new LinearLayout.LayoutParams(0,-2,1));Button remove=shell.button("×");remove.setTextSize(22);remove.setContentDescription("移至回收站："+memo.optString("title"));remove.setTag("memo_delete:"+key);remove.setOnClickListener(v->{remove.setEnabled(false);editor.remove(key,()->{if(alive)renderList();});});LinearLayout.LayoutParams removeParams=new LinearLayout.LayoutParams(dp(44),dp(44));removeParams.leftMargin=dp(4);item.addView(remove,removeParams);LinearLayout.LayoutParams itemParams=new LinearLayout.LayoutParams(-1,-2);itemParams.topMargin=dp(3);list.addView(item,itemParams);}
    }
    private void renderDraftStrip(){draftStrip.removeAllViews();List<JSONObject> drafts=editor.retainedDrafts();draftStrip.setVisibility(drafts.isEmpty()?View.GONE:View.VISIBLE);if(drafts.isEmpty())return;draftStrip.setPadding(dp(12),dp(10),dp(12),dp(12));draftStrip.setBackground(WorkbenchTheme.surface(this,0xd9ffffff,12,true));draftStrip.addView(shell.text("本机保留的草稿：",12,WorkbenchTheme.MUTED));for(JSONObject draft:drafts){Button recover=shell.button(draft.optString("title").isEmpty()?"未命名笔记":draft.optString("title"));recover.setTextSize(12);recover.setOnClickListener(v->open(draft.optString("key"),false));draftStrip.addView(recover,new LinearLayout.LayoutParams(-1,dp(44)));}}
    private void open(String key,boolean selectTitle){if(opening||editor==null)return;opening=true;editor.open(key,loaded->{opening=false;if(alive)showSession(loaded,selectTitle);});}
    private void showSession(NativeMemoEditor.Session value,boolean selectTitle){session=value;draftStrip.setVisibility(View.GONE);error.setVisibility(View.GONE);opening=false;library.setVisibility(View.GONE);document.setVisibility(View.VISIBLE);back.setVisibility(View.VISIBLE);((LinearLayout.LayoutParams)status.getLayoutParams()).leftMargin=dp(8);settingText=true;title.setText(value.title);body.setText(value.body);settingText=false;renderState();
        if(selectTitle){title.requestFocus();title.selectAll();}else if(desiredSelectionStart>=0){body.requestFocus();body.setSelection(Math.min(body.length(),desiredSelectionStart),Math.min(body.length(),Math.max(desiredSelectionStart,desiredSelectionEnd)));body.scrollTo(0,desiredScroll);desiredSelectionStart=-1;}
        if(desiredFullscreen){desiredFullscreen=false;toggleFullscreen(true);}shell.scroll.scrollTo(0,0);
    }
    private void renderState(){if(session==null)return;detail.setText(session.body.getBytes(StandardCharsets.UTF_8).length+" / 65536 字节 · 自动保存");status.setText(session.error.isEmpty()?"自动保存":session.durable?"草稿已保留":"尚未落盘");noteError.setText(session.error);noteError.setVisibility(session.error.isEmpty()?View.GONE:View.VISIBLE);status.setContentDescription(session.saving?"本机保存处理中":session.dirty?"有草稿待保存":"本机内容已保存");}
    private void showError(String message){opening=false;if(session!=null){session.error=message;renderState();return;}enableListActions(library);add.setEnabled(editor!=null&&!editor.isCreating());error.setText(message);error.setVisibility(View.VISIBLE);}
    private void enableListActions(View view){if(view instanceof Button)view.setEnabled(true);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)enableListActions(((ViewGroup)view).getChildAt(i));}
    private boolean isComposing(){return composing(title)||composing(body);}private boolean composing(EditText field){return BaseInputConnection.getComposingSpanStart(field.getText())>=0||BaseInputConnection.getComposingSpanEnd(field.getText())>=0;}
    private void scheduleSave(){main.removeCallbacks(autosave);if(session!=null&&!isComposing()&&!session.recovered)main.postDelayed(autosave,700);}
    private void compositionChanged(){if(editor!=null&&session!=null){session.composing=isComposing();if(!session.composing)scheduleSave();}}
    private void returnToList(){if(editor==null)return;if(shell.isFullscreen()){toggleFullscreen(false);return;}main.removeCallbacks(autosave);if(session!=null)session.composing=isComposing();editor.checkpoint(session,()->{hideKeyboard();editor.rememberList();renderList();});}
    private void toggleFullscreen(boolean expanded){if(session==null)return;View focused=getCurrentFocus();int start=body.getSelectionStart(),end=body.getSelectionEnd(),scroll=body.getScrollY();shell.setFullscreen(document,expanded);zoom.setContentDescription(expanded?"退出全屏":"放大正文");zoom.setCompoundDrawables(null,fullscreenIcon(expanded),null,null);
        LinearLayout.LayoutParams bodyParams=(LinearLayout.LayoutParams)bodyContainer.getLayoutParams();bodyParams.height=expanded?0:-2;bodyParams.weight=expanded?1:0;bodyContainer.setLayoutParams(bodyParams);body.setMinHeight(expanded?dp(120):dp(Math.round(getResources().getDisplayMetrics().heightPixels/getResources().getDisplayMetrics().density*.45f)));body.getLayoutParams().height=expanded?-1:-2;body.requestLayout();if(focused!=null)focused.requestFocus();if(start>=0&&end>=0)body.setSelection(start,end);body.scrollTo(0,scroll);
    }
    private void showActions(){if(session==null)return;LinearLayout options=vertical();options.setPadding(dp(6),dp(6),dp(6),dp(6));options.setBackground(WorkbenchTheme.surface(this,0xfffaf6f1,14,true));Button save=plainButton("立即保存");save.setTag("memo_save_now");save.setBackgroundColor(0x00000000);save.setEnabled(session.dirty&&!session.saving);options.addView(save,new LinearLayout.LayoutParams(dp(150),dp(44)));popup=new PopupWindow(options,-2,-2,true);popup.setBackgroundDrawable(new ColorDrawable(0x00000000));popup.setElevation(dp(5));save.setOnClickListener(v->{popup.dismiss();session.composing=isComposing();editor.save(session,null);});options.measure(View.MeasureSpec.UNSPECIFIED,View.MeasureSpec.UNSPECIFIED);popup.showAsDropDown(menu,dp(-106),-menu.getHeight()-options.getMeasuredHeight());}
    private void showGear(View anchor){LinearLayout options=vertical();options.setPadding(dp(8),dp(8),dp(8),dp(8));options.setBackground(WorkbenchTheme.surface(this,0xfffaf6f1,20,true));Button settings=plainButton("设置");options.addView(settings,new LinearLayout.LayoutParams(dp(180),dp(44)));popup=new PopupWindow(options,-2,-2,true);popup.setBackgroundDrawable(new ColorDrawable(0x00000000));settings.setOnClickListener(v->{popup.dismiss();showSettings();});popup.showAsDropDown(anchor,dp(-136),0);}
    private void showSettings(){LinearLayout contents=vertical();TextView section=shell.text("工作台",14,WorkbenchTheme.MUTED);contents.addView(section);Button recycle=plainButton("回收站");recycle.setTag("memo_trash");contents.addView(recycle,new LinearLayout.LayoutParams(-1,dp(44)));recycle.setOnClickListener(v->{sheet.dismiss();showTrash();});showSheet("设置",contents);}
    private void showTrash(){if(editor==null)return;LinearLayout contents=vertical();TextView policy=shell.text("删除后30天内可恢复；超过30天归档保留，仍可恢复。",13,WorkbenchTheme.MUTED);policy.setPadding(0,dp(8),0,dp(20));contents.addView(policy);List<JSONObject> rows=editor.rows(true);if(rows.isEmpty())contents.addView(shell.text("回收站暂无笔记。",13,WorkbenchTheme.MUTED));for(JSONObject memo:rows){LinearLayout item=vertical();TextView label=shell.text(memo.optString("title","未命名笔记"),14,WorkbenchTheme.INK);item.addView(label);long days=0;try{days=Math.max(0,ChronoUnit.DAYS.between(Instant.parse(memo.optString("deleted_at")),Instant.now()));}catch(Exception ignored){}item.addView(shell.text(days<30?"30天恢复期 · 剩余"+(30-days)+"天":"已归档 · 可恢复",12,WorkbenchTheme.MUTED));Button restore=plainButton("恢复");restore.setTag("memo_restore:"+memo.optString("entity_id"));item.addView(restore,new LinearLayout.LayoutParams(-1,dp(44)));restore.setOnClickListener(v->{restore.setEnabled(false);editor.restore(memo.optString("entity_id"),()->{if(alive){sheet.dismiss();showTrash();if(session==null)renderList();}});});LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(-1,-2);params.bottomMargin=dp(16);contents.addView(item,params);}showSheet("回收站",contents);}
    private void showSheet(String heading,View contents){sheet=new Dialog(this);sheet.requestWindowFeature(Window.FEATURE_NO_TITLE);LinearLayout frame=vertical();frame.setPadding(dp(16),dp(16),dp(16),dp(24));frame.setBackground(WorkbenchTheme.surface(this,0xfffaf6f1,24,true));LinearLayout head=row();TextView title=shell.text(heading,18,WorkbenchTheme.INK);title.setTypeface(null,Typeface.BOLD);head.addView(title,new LinearLayout.LayoutParams(0,-2,1));Button close=plainButton("×");close.setContentDescription("关闭");head.addView(close,new LinearLayout.LayoutParams(dp(44),dp(44)));close.setOnClickListener(v->sheet.dismiss());frame.addView(head);ScrollView scroll=new ScrollView(this);scroll.addView(contents);frame.addView(scroll,new LinearLayout.LayoutParams(-1,-2));sheet.setContentView(frame);Window window=sheet.getWindow();if(window!=null){window.setBackgroundDrawable(new ColorDrawable(0x00000000));window.setDimAmount(.2f);window.setGravity(Gravity.BOTTOM);window.setLayout(-1,-2);}sheet.show();if(window!=null)window.setLayout(-1,-2);}
    private void navigate(String tab){if("memo".equals(tab)||navigating)return;if("media".equals(tab)){showError("图文原生页面尚未接入；不会以复盘数据替代。现有笔记与草稿保留。");return;}if(editor==null)return;main.removeCallbacks(autosave);if(session!=null)session.composing=isComposing();editor.checkpoint(session,()->{navigating=true;Intent intent=new Intent(this,NativeWorkbenchActivity.class).putExtra("open_native_tab",tab);intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP|Intent.FLAG_ACTIVITY_SINGLE_TOP);startActivity(intent);finish();});}
    private void hideKeyboard(){InputMethodManager keyboard=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);if(keyboard!=null)keyboard.hideSoftInputFromWindow(shell.host.getWindowToken(),0);title.clearFocus();body.clearFocus();}
    private void handleBack(){if(popup!=null&&popup.isShowing()){popup.dismiss();return;}if(sheet!=null&&sheet.isShowing()){sheet.dismiss();return;}if(session!=null){returnToList();return;}navigate("todo");}
    @Override public void onBackPressed(){handleBack();}
    @Override protected void onSaveInstanceState(Bundle out){if(session!=null){session.composing=isComposing();out.putString("memo_key",session.key);out.putString("memo_pane","editor");out.putInt("selection_start",Math.max(0,body.getSelectionStart()));out.putInt("selection_end",Math.max(0,body.getSelectionEnd()));out.putInt("body_scroll",body.getScrollY());out.putBoolean("fullscreen",shell.isFullscreen());}else out.putString("memo_pane","notes");super.onSaveInstanceState(out);}
    @Override protected void onStop(){main.removeCallbacks(autosave);super.onStop();}
    @Override protected void onDestroy(){alive=false;main.removeCallbacksAndMessages(null);if(runtime!=null)runtime.unlisten(refresh);if(sheet!=null)sheet.dismiss();if(popup!=null)popup.dismiss();if(Build.VERSION.SDK_INT>=33&&backCallback!=null)getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);startup.shutdown();super.onDestroy();}
    private final class MemoInput extends EditText {
        MemoInput(){super(NativeMemosActivity.this);setTextColor(WorkbenchTheme.color(getContext(),WorkbenchTheme.INK));setHintTextColor(WorkbenchTheme.color(getContext(),WorkbenchTheme.MUTED));setSaveEnabled(false);setFreezesText(false);setSaveFromParentEnabled(false);setSelectAllOnFocus(false);setFilters(new InputFilter[]{(source,start,end,destination,replaceStart,replaceEnd)->{long length=(long)destination.length()-(replaceEnd-replaceStart)+(end-start);if(length>1024*1024){showError("本次输入超过编辑器安全容量，未截断或覆盖已有文字，请分段保留。" );return destination.subSequence(replaceStart,replaceEnd);}return null;}});}
        @Override public InputConnection onCreateInputConnection(EditorInfo info){InputConnection original=super.onCreateInputConnection(info);if(original==null)return null;return new InputConnectionWrapper(original,false){@Override public boolean finishComposingText(){boolean result=super.finishComposingText();main.post(()->compositionChanged());return result;}@Override public boolean commitText(CharSequence text,int cursor){boolean result=super.commitText(text,cursor);main.post(()->compositionChanged());return result;}@Override public boolean setComposingText(CharSequence text,int cursor){boolean result=super.setComposingText(text,cursor);main.post(()->compositionChanged());return result;}};}
    }
}

package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.BaseAdapter;
import android.widget.ListView;
import android.text.TextUtils;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.DraftExportFile;
import xyz.haoduoyu.personal.offline.FutureTodoSchedule;
import xyz.haoduoyu.personal.offline.FutureTodoTimes;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

/** Native, local-first high-frequency workspace. The original WebView remains a separate entry. */
public final class NativeWorkbenchActivity extends Activity {
    private static final int PAPER = WorkbenchTheme.BACKGROUND, INK = WorkbenchTheme.INK;
    private static final int MUTED = WorkbenchTheme.MUTED, ACCENT = WorkbenchTheme.ACCENT;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Handler exportCallbacks = new Handler(Looper.getMainLooper());
    private final ExecutorService startupAndLogin = Executors.newSingleThreadExecutor();
    private OfflineRuntime runtime;
    private TextView status, heading, empty, count, todoHelp;
    private LinearLayout tabs, noteTabs, todoPanels, composeBar, noteActions, noteComposerControls;
    private LinearLayout pageHeader, pageControls, quickChips, headingRow;
    private com.google.android.material.appbar.AppBarLayout appBar;
    private View headingSpace;
    private DailyPanelFrame pageSurface;
    private Button captureButton, completedToggle;
    private boolean compact,chromeBound,searching,completedExpanded,canChangeDate;
    private float downX,downY;
    private com.google.android.material.bottomsheet.BottomSheetDialog conflictSheet,dateSheet,statusSheet;
    private NativeNotesPanel nativeNotes;
    private NativeTodoRemarkEditor todoRemarkEditor;
    private Button settingsButton;
    private NativeVoiceInput voiceInput;
    private QuickCaptureSheet quickCapture;
    private boolean startQuickVoiceWhenGranted;
    private void openSystemCapture() {
        Intent launch=getIntent();String action=launch.getAction();
        if(runtime==null || !(TodayWidget.QUICK_NOTE.equals(action)||TodayWidget.QUICK_TODO.equals(action)))return;
        launch.setAction(null);
        if(quickCapture!=null && quickCapture.dialog.isShowing())return;
        date=today();todoPanel="daily";tab=TodayWidget.QUICK_NOTE.equals(action)?"life":"todo";
        restoreComposer();render();openQuickCapture(false,null);
    }
    private void openQuickCapture(boolean record, Bundle saved) {
        if (runtime == null) { error("正在读取本机记录"); return; }
        try {
            if (quickCapture == null || !quickCapture.dialog.isShowing()) {
                final String composerSlot=slot;
                quickCapture = new QuickCaptureSheet(this,runtime,voiceInput,
                        saved == null ? notesTab() : saved.getBoolean("quick_note"),
                        saved == null ? date : saved.getString("quick_day"),saved==null?composeCategory():saved.getString("quick_category",composeCategory()),
                        saved==null?futurePanel():saved.getBoolean("quick_future",futurePanel()),composerSlot,
                        "todo".equals(tab)?composer.getText().toString():"",!record,value->{
                            latestDrafts.put(composerSlot,value);
                            if(composerSlot.equals(slot))setComposer(value);
                        },saved);
                QuickCaptureSheet opened=quickCapture;
                opened.dialog.setOnDismissListener(ignored->{
                    if(opened.submitted)latestDrafts.remove(opened.slot);
                    if(opened.submitted && opened.slot.equals(slot)){
                        setComposer("");
                        if(slot.contains(":copy-") || slot.contains(":launch-"))restoreComposer();
                    }
                });
                quickCapture.dialog.show();
            }
            if (record) {
                startQuickVoiceWhenGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED;
                quickCapture.record(true);
            }
        } catch(Exception failure) { error("快记未打开：" + safeMessage(failure)); }
    }
    private xyz.haoduoyu.personal.offline.LocalFeatureRepository localFeatures;
    private final java.util.Set<String> pendingTemplateUses = new java.util.HashSet<>();
    private String localCompletedMode = "strike", quickChipSignature = "";
    private EditText composer, search;
    private WorkbenchList list;
    private Button selectionMenu;
    private final java.util.LinkedHashMap<String,JSONObject> selection = new java.util.LinkedHashMap<>();
    private String selectionScope = "";
    private androidx.swiperefreshlayout.widget.SwipeRefreshLayout pull,notePull;
    private String todoOrderSlot(JSONObject state) {
        JSONObject workspace = state.optJSONObject("workspace");
        return "todo-order:" + (workspace == null ? "" : workspace.optString("scope_id")) + ":" + date;
    }
    private void toggleSelection(JSONObject row) {
        String key = row.optString("entity_id");
        if (selection.remove(key) == null) selection.put(key,row);
        refreshSelection();
    }
    private void refreshSelection() {
        selectionMenu.setVisibility(selection.isEmpty() ? View.GONE : View.VISIBLE);
        selectionMenu.setText("已选 "+selection.size()+" 项 · 批量操作 ▾\n手柄排序仅本机");
        selectionMenu.setContentDescription("已选 "+selection.size()+" 项，批量操作；手柄拖动排序，仅在本机生效");
        adapter.notifyDataSetChanged();
    }
    private void selectionActions() {
        String[] choices = {"完成所选","推迟一天","移到回收站","取消多选"};
        new AlertDialog.Builder(this).setTitle("已选 "+selection.size()+" 项").setItems(choices,(d,i)->{
            if (i==3) { selection.clear(); refreshSelection(); return; }
            java.util.List<JSONObject> shown = new ArrayList<>(selection.values());
            String action = new String[]{"complete","postpone","delete"}[i];
            new AlertDialog.Builder(this).setMessage(choices[i]+"（"+shown.size()+" 项）？")
                    .setNegativeButton("取消",null).setPositiveButton("确认",(confirm,which)->{
                        selection.clear(); refreshSelection(); local(()->runtime.repository.applyTodoBatch(shown,action));
                    }).show();
        }).show();
    }
    private void persistOrder() {
        if (displayedState==null) return;
        String key=todoOrderSlot(displayedState);
        JSONArray order=new JSONArray();
        java.util.Set<String> seen=new java.util.HashSet<>();
        for(JSONObject row:adapter.data){String id=row.optString("entity_id");order.put(id);seen.add(id);}
        try{JSONArray previous=new JSONArray(runtime.repository.uiState(key,"[]"));
            for(int i=0;i<previous.length();i++){String id=previous.getString(i);if(seen.add(id))order.put(id);}
        }catch(org.json.JSONException ignored){/* Creation time also orders older rows. */}
        local(()->runtime.repository.setUiState(key,order.toString()));
    }
    private RecordAdapter adapter;
    private JSONObject displayedState;
    private Button save, dateButton, memoGroupButton;
    private Button noteLabelFilterButton, composerLabelsButton, composerCategoryButton, todoFeaturesButton;
    private xyz.haoduoyu.personal.offline.LabelRepository labelRepository;
    private JSONObject labelRegistryView=new JSONObject();
    private final Map<String,JSONObject> noteLabelViews=new HashMap<>();
    private String selectedNoteLabel="";
    private String noteComposeCategory="life";
    private String requestedNoteSourceId="";
    private boolean navigationRequested, nativeSettingsRequested;
    private JSONArray composerLabels;
    private boolean composerLabelsInvalid;
    private Runnable activeLabelRefresh;
    private volatile String selectedGroup="";
    private String tab = "todo", date = today(), slot = "";
    private String todoPanel = "daily";
    private String attemptedFutureDetails = "";
    private boolean refreshingFutureDetails;
    private final Map<String, FutureTodoTimes.Group> repeatRows = new HashMap<>();
    private LinearLayout repeatNudges;
    private boolean settingText, saving, alive;
    private int renderGeneration;
    private Button firstRunRead;
    private boolean reportedFullyDrawn;
    /** Fresh install: nothing local yet, nothing bound, nothing read from the website. */
    static final String FIRST_RUN_TEXT="这台手机还没有好多鱼记录\n现在就能记，断网也先存在手机上\n网站上的记录，点下方按钮读取一次\n允许同步后，才会在后台同步";
    private final Map<String,String> latestDrafts = new HashMap<>();
    private long lastBack;
    private String animateCompletedKey="";
    private final java.util.Set<String> pendingRecordWrites=new java.util.HashSet<>();
    private android.window.OnBackInvokedCallback backCallback;
    private static final int EXPORT_DOCUMENT = 4001, EXPORT_DRAFT_DOCUMENT = 4002;
    private String pendingDraftExport = "";
    private String pendingBackupExport = "";
    private boolean preparingBackupExport;
    // Per-screen provider keeps the freeze operation independently testable; it never authorizes writes.
    private java.util.concurrent.Callable<JSONObject> moduleBackupSnapshot = () -> xyz.haoduoyu.personal.modules.ModuleBackupSnapshot.capture(getApplicationContext());
    private boolean preparingDraftExport;
    private boolean resumed;
    private int exportPreparationGeneration;
    private static final java.util.Set<String> activeExportJobs = new java.util.HashSet<>();
    private NativeSettingsSheet settingsSheet;
    private Bundle restoredSettings;
    private AlertDialog activeEditor;
    private AlertDialog websiteReadDialog;
    private String editingKey="";
    private boolean editorSaving;
    private final Runnable refresh = () -> { if (alive && runtime != null) { render(); refreshWebsiteReadDialog(); } };

    private static String today() { return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(); }
    private int navHeight() { return dp(68) + Math.round(dp(40)*Math.max(0f,getResources().getConfiguration().fontScale-1f)); }
    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
    private TextView text(String value, int size, int color) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),color)); return view;
    }
    private Button button(String value) {
        Button view = new Button(this); view.setText(value); view.setAllCaps(false); view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),INK));view.setTextSize(14);view.setMinHeight(dp(48));view.setMinimumHeight(dp(48));view.setStateListAnimator(null);view.setPadding(dp(12),dp(6),dp(12),dp(6));
        WorkbenchTheme.button(view);return view;
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        voiceInput = new NativeVoiceInput(this);
        alive = true;
        restoredSettings = saved;
        pendingDraftExport = saved == null ? "" : saved.getString("draft_export_token", "");
        pendingBackupExport = saved == null ? "" : saved.getString("backup_export_token", "");
        tab = saved == null ? "todo" : saved.getString("tab", "todo");
        date = saved == null ? today() : saved.getString("date", today());
        todoPanel = saved == null ? "daily" : saved.getString("todo_panel", "daily");
        if (!"future".equals(todoPanel)) todoPanel = "daily";
        selectedNoteLabel=saved==null?"":saved.getString("note_label_filter","");
        noteComposeCategory=saved==null?"life":saved.getString("note_compose_category","life");if(!"work".equals(noteComposeCategory))noteComposeCategory="life";
        if(saved!=null)requestedNoteSourceId=saved.getString("requested_note_source_id","");
        if(saved==null)readNoteNavigation(getIntent());
        try { LocalDate.parse(date); } catch (Exception badDate) { date = today(); }
        if (!NativeModuleCatalog.isCoreTab(tab)) tab = "todo";
        buildLayout(saved);
        if(saved!=null){searching=!saved.getString("query","").isEmpty();search.setText(saved.getString("query",""));}
        save.setEnabled(false); dateButton.setEnabled(false);
        for(int i=0;i<tabs.getChildCount();i++)tabs.getChildAt(i).setEnabled(false);
        for(int i=0;i<todoPanels.getChildCount();i++)todoPanels.getChildAt(i).setEnabled(false);
        status.setContentDescription("正在读取本机资料");composeBar.setVisibility("memo".equals(tab)?View.VISIBLE:View.GONE);
        if (!notesTab() && saved != null && NativeModuleCatalog.isCoreTab(saved.getString("tab","todo")) && saved.containsKey("draft")) setComposer(saved.getString("draft", ""));
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
        startupAndLogin.execute(() -> {
            try {
                OfflineRuntime ready = OfflineRuntime.get(getApplicationContext());
                // Wait behind any previous Activity's queued save before restoring its draft.
                ready.local.execute(() -> main.post(() -> {
                    if(!alive)return;
                    runtime=ready;
                    labelRepository=new xyz.haoduoyu.personal.offline.LabelRepository(runtime.repository);
                    localFeatures=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository);
                    todoRemarkEditor=new NativeTodoRemarkEditor(this,runtime,localFeatures,()->{if(alive)render();},this::copy);
                    // A hidden historical tab must not move its saved-state text into a todo.
                    // Retain any last unsaved text in an isolated recovery slot without opening it.
                    if(saved!=null&&"memo".equals(saved.getString("tab"))&&!saved.getString("draft","").isEmpty()){
                        String retained="retained-hidden-memo:"+UUID.randomUUID();
                        runtime.queueDraft(retained,saved.getString("draft",""),()->error("旧输入尚未完成保留，请先勿关闭"));
                    }
                    selectedGroup=runtime.repository.uiState("memo_group","");
                    String typed=composer.getText().toString();
                    if(saved==null&&!navigationRequested&&typed.isEmpty()){
                        tab=runtime.repository.uiState("tab","todo");date=runtime.repository.uiState("date",today());
                        noteComposeCategory=runtime.repository.uiState("note_compose_category","life");if(!"work".equals(noteComposeCategory))noteComposeCategory="life";
                        todoPanel=runtime.repository.uiState("todo_panel","daily");if(!"future".equals(todoPanel))todoPanel="daily";
                        if(!NativeModuleCatalog.isCoreTab(tab))tab="todo";
                        try{LocalDate.parse(date);}catch(Exception invalid){date=today();}
                    }
                    if("life".equals(tab)||"work".equals(tab))noteComposeCategory=tab;
                    restoreComposer();
                    // A copied todo owns a separate draft. Recreation must not move it
                    // into the ordinary composer slot and replace the user's input.
                    String savedSlot=saved==null?"":saved.getString("draft_slot","");
                    if("todo".equals(tab)&&savedSlot.startsWith(slot+":copy-")){
                        slot=savedSlot;
                        setComposer(runtime.repository.draft(slot));
                    }
                    if(!notesTab()&&!typed.isEmpty()){
                        String recovered=composer.getText().toString(),target=slot;
                        if(!recovered.isEmpty()&&!typed.equals(recovered)){slot=target+":launch-"+UUID.randomUUID();composerLabels=null;composerLabelsInvalid=false;updateComposerLabelButton();}
                        setComposer(typed);
                        latestDrafts.put(slot,typed);runtime.queueDraft(slot,typed,()->error("输入草稿尚未完成落盘"));
                    }
                    save.setEnabled(true);dateButton.setEnabled(true);for(int i=0;i<tabs.getChildCount();i++)tabs.getChildAt(i).setEnabled(true);for(int i=0;i<todoPanels.getChildCount();i++)todoPanels.getChildAt(i).setEnabled(true);
                    runtime.listen(refresh);render();runtime.requestSync();openRequestedNativeSettings();openSystemCapture();
                    if(restoredSettings!=null){ensureSettingsSheet();settingsSheet.restore(restoredSettings);restoredSettings=null;}
                    todoRemarkEditor.restore(saved);
                    if (saved != null && saved.containsKey("quick_day")) openQuickCapture(false,saved);
                    int y=0;try{y=saved==null?Integer.parseInt(runtime.repository.uiState(scrollKey(),"0")):saved.getInt("scroll",0);}catch(NumberFormatException ignored){}
                    final int position=y;list.post(()->list.setSelection(position));
                    if(saved!=null&&!saved.getString("editor_key","").isEmpty()){
                        JSONObject entry=runtime.repository.snapshot().optJSONObject("entities").optJSONObject(saved.getString("editor_key"));
                        if(entry!=null&&entry.optJSONObject("local")!=null&&!deleted(entry.optJSONObject("local")))editRecord(entry.optJSONObject("local"));
                    }
                }));
            }catch(Exception failure){main.post(()->{if(alive){WorkbenchChrome.iconButton((Button)status,"conflict","本机资料暂时无法读取",getColor(R.color.color_danger));status.setOnClickListener(v->error("本机资料暂时无法读取，原记录仍保留"));status.setVisibility(View.VISIBLE);save.setEnabled(false);}});}
        });
    }

    private void buildLayout(Bundle saved) {
        LinearLayout root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setBackground(WorkbenchTheme.backdrop(this));
        root.setFocusableInTouchMode(true);root.requestFocus();
        setContentView(root);
        NativeWindowInsets.install(this,root,(bars,keyboard,visible) -> {
            root.setPadding(bars.left,bars.top,bars.right,Math.max(bars.bottom,keyboard));
            if(tabs!=null)tabs.setVisibility(visible?View.GONE:View.VISIBLE);
        });
        appBar=new com.google.android.material.appbar.AppBarLayout(this);
        appBar.setBackgroundColor(getColor(R.color.color_background));appBar.setStateListAnimator(null);appBar.setElevation(0);
        root.addView(appBar,new LinearLayout.LayoutParams(-1,-2));
        headingRow=new LinearLayout(this);headingRow.setGravity(Gravity.CENTER_VERTICAL);headingRow.setPadding(dp(24),0,dp(8),0);
        appBar.addView(headingRow,new LinearLayout.LayoutParams(-1,-2));
        heading=text("每日待办",22,INK);heading.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,getResources().getDimension(R.dimen.type_heading));heading.setTypeface(Typeface.create("sans-serif",Typeface.BOLD));heading.setIncludeFontPadding(false);
        if(Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true);
        heading.setMinHeight(dp(48));
        headingSpace=new View(this);headingRow.addView(headingSpace,new LinearLayout.LayoutParams(0,1,1));
        heading.setPadding(dp(24),0,dp(16),0);heading.setGravity(Gravity.CENTER_VERTICAL);appBar.addView(heading,new LinearLayout.LayoutParams(-1,-2));
        Button searchAction=button(""); WorkbenchChrome.iconButton(searchAction,"search","搜索",MUTED);
        searchAction.setOnClickListener(v->{searching=!searching;if(!searching)search.setText("");search.setVisibility(searching?View.VISIBLE:View.GONE);if(searching){search.requestFocus();getSystemService(InputMethodManager.class).showSoftInput(search,InputMethodManager.SHOW_IMPLICIT);}});
        headingRow.addView(searchAction,new LinearLayout.LayoutParams(dp(48),dp(48)));
        status=button(""); WorkbenchChrome.iconButton((Button)status,"sync","正在读取本机资料",MUTED);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);headingRow.addView(status,new LinearLayout.LayoutParams(dp(48),dp(48)));
        settingsButton=button("");WorkbenchChrome.iconButton(settingsButton,"settings","设置",MUTED);
        settingsButton.setOnClickListener(v->showMenu(settingsButton));headingRow.addView(settingsButton,new LinearLayout.LayoutParams(dp(48),dp(48)));
        if(getIntent()!=null&&getIntent().getBooleanExtra("legacyRecoveryPending",false)){
            TextView recovery=text("旧版恢复内容已保留 · 查看旧版资料",13,ACCENT);recovery.setPadding(dp(16),dp(6),dp(16),dp(6));recovery.setMinHeight(dp(48));
            recovery.setOnClickListener(v->showLegacyData());root.addView(recovery);
        }
        pageSurface=new DailyPanelFrame();root.addView(pageSurface,new LinearLayout.LayoutParams(-1,0,1));
        list=new WorkbenchList(this);
        list.setPadding(0,0,0,dp(80));
        list.setClipToPadding(false);
        pageHeader=new LinearLayout(this);pageHeader.setOrientation(LinearLayout.VERTICAL);pageHeader.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
        pageControls=new LinearLayout(this);pageControls.setOrientation(LinearLayout.VERTICAL);pageControls.setPadding(dp(16),dp(16),dp(16),0);pageHeader.addView(pageControls);
        todoPanels = new LinearLayout(this);
        todoPanels.setPadding(dp(4), dp(4), dp(4), dp(4));
        todoPanels.setBackgroundColor(Color.TRANSPARENT);
        addTodoTab("今日", "daily", this::openToday);
        addTodoTab("未来", "future", () -> changeTodoPanel("future"));
        addTodoTab("日历", "calendar", () -> {
            if (runtime == null || saving) return;
            persistPosition();
            startActivity(new Intent(this, xyz.haoduoyu.personal.modules.TodoMonthActivity.class)
                    .putExtra("date", date).putExtra("local_native_month", true));
        });
        todoFeaturesButton = addTodoTab("常用", "features", this::showLocalTemplates);
        todoFeaturesButton.setContentDescription("管理常用");
        pageControls.addView(todoPanels, new LinearLayout.LayoutParams(-1, -2));
        repeatNudges = new LinearLayout(this);
        repeatNudges.setOrientation(LinearLayout.VERTICAL);
        repeatNudges.setVisibility(View.GONE);
        pageControls.addView(repeatNudges);
        LinearLayout dateToolbar = new LinearLayout(this);
        dateToolbar.setGravity(Gravity.CENTER_VERTICAL);
        dateButton=button(date);dateButton.setTextSize(14);dateButton.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);dateButton.setPadding(0,0,0,0);
        dateButton.setTypeface(null,Typeface.NORMAL);dateButton.setSingleLine(true);dateButton.setBackgroundColor(Color.TRANSPARENT);dateButton.setOnClickListener(v -> { if (futurePanel()) refreshFutureDetails(true); else chooseDate(); });
        dateButton.setTextColor(getColor(R.color.color_text_secondary));dateButton.setMinHeight(dp(48));
        dateButton.setPadding(dp(24),0,dp(16),0);dateButton.setCompoundDrawablePadding(dp(8));
        appBar.addView(dateButton,new LinearLayout.LayoutParams(-2,-2));
        memoGroupButton=button("全部分组");memoGroupButton.setTextSize(13);memoGroupButton.setMaxLines(1);memoGroupButton.setEllipsize(TextUtils.TruncateAt.END);
        memoGroupButton.setVisibility(View.GONE);memoGroupButton.setOnClickListener(v->chooseMemoGroup());dateToolbar.addView(memoGroupButton,new LinearLayout.LayoutParams(dp(132),dp(48)));
        pageControls.addView(dateToolbar,new LinearLayout.LayoutParams(-1,-2));dateToolbar.setVisibility(View.GONE);
        noteTabs=new LinearLayout(this);noteTabs.setVisibility(View.GONE);
        for(String[] item:new String[][]{{"notes","全部"},{"life","生活"},{"work","工作"}}){Button select=button(item[1]);select.setTextSize(14);select.setTag(item[0]);select.setOnClickListener(v->changeTab(item[0]));noteTabs.addView(select,new LinearLayout.LayoutParams(0,dp(48),1));}
        pageControls.addView(noteTabs);
        todoHelp=text("",12,MUTED);todoHelp.setPadding(0,dp(4),0,dp(12));todoHelp.setVisibility(View.GONE);pageControls.addView(todoHelp);
        noteActions=new LinearLayout(this);noteActions.setVisibility(View.GONE);
        noteLabelFilterButton=button("标签：全部 ▾");noteLabelFilterButton.setOnClickListener(v->showNoteLabelFilter());noteActions.addView(noteLabelFilterButton,new LinearLayout.LayoutParams(0,dp(48),1));
        Button history=button("历史日历");history.setOnClickListener(v->{if(runtime!=null)nativeNotes.showHistoryForSelectedDate();});noteActions.addView(history,new LinearLayout.LayoutParams(dp(100),dp(48)));pageControls.addView(noteActions);
        search=new EditText(this);search.setSingleLine(true);search.setMinHeight(dp(48));search.setTextSize(16);search.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(search.getContext(),INK));search.setHintTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(search.getContext(),MUTED));search.setHint("搜索当前记录");search.setContentDescription("搜索当前模块的本机记录");
        search.setPadding(dp(12),dp(8),dp(12),dp(8));search.setBackground(WorkbenchTheme.input(this,0xaaffffff));
        LinearLayout.LayoutParams searchLayout=new LinearLayout.LayoutParams(-1,-2);searchLayout.setMargins(0,dp(8),0,dp(8));root.addView(search,root.indexOfChild(pageSurface),searchLayout);search.setVisibility(View.GONE);
        noteComposerControls=new LinearLayout(this);noteComposerControls.setVisibility(View.GONE);
        composerCategoryButton=button("新建：生活 ▾");composerCategoryButton.setTextSize(13);composerCategoryButton.setOnClickListener(v->chooseComposerCategory());noteComposerControls.addView(composerCategoryButton,new LinearLayout.LayoutParams(dp(132),dp(48)));
        composerLabelsButton=button("添加标签");composerLabelsButton.setOnClickListener(v->chooseComposerLabels());noteComposerControls.addView(composerLabelsButton,new LinearLayout.LayoutParams(0,dp(48),1));pageControls.addView(noteComposerControls);
        composeBar=new LinearLayout(this);composeBar.setGravity(Gravity.CENTER_VERTICAL);
        composer=new EditText(this);composer.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(composer.getContext(),INK));composer.setHintTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(composer.getContext(),MUTED));composer.setTextSize(16);composer.setSingleLine(false);composer.setMaxLines(5);composer.setMinLines(1);
        composer.setPadding(dp(12),dp(9),dp(12),dp(9));composer.setBackground(WorkbenchTheme.input(this,0xd1ffffff));composer.setMinHeight(dp(50));
        composer.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        composer.setContentDescription("本机输入，草稿自动保存；上传需要同步授权");
        composeBar.addView(composer,new LinearLayout.LayoutParams(0,-2,1));
        save=button("添加");save.setTextSize(13);save.setTextColor(getColor(R.color.color_on_primary));save.setBackground(WorkbenchTheme.surface(this,ACCENT,12,false));save.setOnClickListener(v->saveComposer());
        LinearLayout.LayoutParams saveLayout=new LinearLayout.LayoutParams(dp(66),dp(50));saveLayout.leftMargin=dp(8);composeBar.addView(save,saveLayout);pageControls.addView(composeBar,new LinearLayout.LayoutParams(-1,-2));
        quickChips=new LinearLayout(this);quickChips.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams chipsLayout=new LinearLayout.LayoutParams(-1,-2);chipsLayout.topMargin=dp(10);chipsLayout.bottomMargin=dp(18);pageControls.addView(quickChips,chipsLayout);

        count=text("",14,INK);count.setTypeface(null,Typeface.BOLD);count.setPadding(0,dp(8),0,dp(8));pageControls.addView(count);

        LinearLayout footer=new LinearLayout(this);footer.setOrientation(LinearLayout.VERTICAL);footer.setPadding(dp(32),0,dp(32),dp(20));
        empty=text("",15,MUTED);empty.setGravity(Gravity.CENTER);empty.setPadding(0,dp(16),0,dp(16));completedToggle=button("");completedToggle.setTextSize(14);completedToggle.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        completedToggle.setOnClickListener(v->{completedExpanded=!completedExpanded;if(displayedState!=null)renderState(displayedState);});
        completedToggle.setPadding(dp(24),0,dp(16),0);footer.addView(empty,new LinearLayout.LayoutParams(-1,-2));
        // Stays hidden until local records are read, so the first frame never flashes an empty state.
        empty.setVisibility(View.GONE);
        firstRunRead=button("从网页版读取已有记录");firstRunRead.setTextColor(WorkbenchTheme.color(this,ACCENT));firstRunRead.setVisibility(View.GONE);
        firstRunRead.setContentDescription("从网页版读取已有记录，只读取，不上传本机内容");firstRunRead.setOnClickListener(v->showWebsiteRead());
        LinearLayout.LayoutParams firstRunLayout=new LinearLayout.LayoutParams(-1,-2);firstRunLayout.topMargin=dp(4);footer.addView(firstRunRead,firstRunLayout);
        empty.setCompoundDrawables(null,WorkbenchTheme.icon(this,"todo",MUTED),null,null);empty.setCompoundDrawablePadding(dp(12));
        adapter=new RecordAdapter();list.bind(pageHeader,footer,completedToggle,adapter,this::swipeTodo);pull=new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this);
        pull.addView(list);pageSurface.addView(pull,new FrameLayout.LayoutParams(-1,-1));
        pull.setOnRefreshListener(()->{
            if(runtime!=null){runtime.requestWebsiteRead(date);render();}
            pull.setRefreshing(runtime!=null && runtime.websiteReadRunning());
        });
        selectionMenu=button("");selectionMenu.setOnClickListener(v->selectionActions());selectionMenu.setVisibility(View.GONE);
        root.addView(selectionMenu,root.indexOfChild(pageSurface),new LinearLayout.LayoutParams(-1,-2));
        list.reorder=new WorkbenchList.Reorder(){
            public boolean active(){return !selection.isEmpty();}
            public boolean move(int a,int b){
                if(a<0||b<0||a==b||a>=adapter.getCount()||b>=adapter.getCount()||!search.getText().toString().isEmpty())return false;
                JSONObject from=adapter.getItem(a),to=adapter.getItem(b);
                if(from.optBoolean("completed",from.optInt("completed")==1)!=to.optBoolean("completed",to.optInt("completed")==1))return false;
                adapter.data.add(b,adapter.data.remove(a));return true;
            }
            public void save(){persistOrder();}
        };
        nativeNotes=new NativeNotesPanel(this,new NativeNotesPanel.Host(){
            public void navigate(String category,String selectedDate){changeNotePage(category,selectedDate);}
            public void changed(){render();if(runtime!=null)runtime.requestSync();}
            public void capture(){openQuickCapture(false,null);} public void message(String value){error(value);}
            public void resolveConflicts(){showConflicts();}
            public void exportDraft(String slot){exportNoteDraft(slot);}
        },saved);nativeNotes.setVisibility(View.GONE);
        notePull=new androidx.swiperefreshlayout.widget.SwipeRefreshLayout(this);notePull.addView(nativeNotes);
        notePull.setVisibility(View.GONE);pageSurface.addView(notePull,new FrameLayout.LayoutParams(-1,-1));
        notePull.setOnRefreshListener(()->{if(runtime!=null){runtime.requestWebsiteRead(date);render();}notePull.setRefreshing(runtime!=null&&runtime.websiteReadRunning());});
        captureButton=button("");captureButton.setTag("quick_capture");
        captureButton.setContentDescription("快速记录，长按开始录音");captureButton.setElevation(dp(4));
        FrameLayout.LayoutParams quickPosition=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.END);
        quickPosition.setMargins(dp(16),dp(16),dp(16),dp(16));pageSurface.addView(captureButton,quickPosition);
        captureButton.setOnClickListener(v->openQuickCapture(false,null));
        captureButton.setOnLongClickListener(v->{openQuickCapture(true,null);return true;});
        applyCompact(false);
        list.addOnScrollListener(new androidx.recyclerview.widget.RecyclerView.OnScrollListener(){
            @Override public void onScrolled(androidx.recyclerview.widget.RecyclerView v,int dx,int dy){if(!notesTab() && v.isShown() && v.getHeight()>0){
                    int first=list.layout.findFirstVisibleItemPosition();
                    View top=list.layout.findViewByPosition(0);
                    applyCompact(first>0 || first==0 && top!=null && top.getTop()<-dp(16));
                }}
        });
        nativeNotes.setOnScrollChangeListener((View v,int x,int y,int oldX,int oldY)->{if(notesTab() && v.isShown())applyCompact(y>dp(24));});
        search.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void afterTextChanged(Editable e){}public void onTextChanged(CharSequence s,int start,int before,int count){if(displayedState!=null)renderState(displayedState);}});
        tabs=new LinearLayout(this);tabs.setPadding(dp(4),dp(4),dp(4),dp(4));
        tabs.setBackgroundColor(getColor(R.color.color_surface));
        for(NativeModuleCatalog.Entry item:NativeModuleCatalog.mobile()){
            Button select=button(item.label);select.setTextSize(12);select.setPadding(dp(4),dp(4),dp(4),dp(4));select.setGravity(Gravity.CENTER);
            select.setCompoundDrawables(null,WorkbenchTheme.icon(this,item.icon,MUTED),null,null);select.setCompoundDrawablePadding(dp(4));select.setTag(item.id);select.setContentDescription(item.label);
            select.setOnClickListener(v->selectNavigation(item.id));tabs.addView(select,new LinearLayout.LayoutParams(0,navHeight(),1));
        }root.addView(tabs,new LinearLayout.LayoutParams(-1,navHeight()+dp(8)));
        composer.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){if(settingText||runtime==null)return;String draft=s.toString(),target=slot;latestDrafts.put(target,draft);runtime.queueDraft(target,draft,()->error("草稿尚未成功落盘，请保留输入内容"));}
            public void afterTextChanged(Editable editable){}
        });
    }

    private Button addTodoTab(String label, String panel, Runnable action) {
        Button item = button(label);
        item.setTag(panel);
        item.setTextSize(13);
        item.setMinWidth(0);
        item.setMinimumWidth(0);
        item.setPadding(dp(3), dp(4), dp(3), dp(4));
        item.setOnClickListener(v -> action.run());
        todoPanels.addView(item, new LinearLayout.LayoutParams(0, -2, 1));
        return item;
    }

    private void openToday() {
        if (runtime == null || saving || !"todo".equals(tab)) return;
        if (!today().equals(date)) {
            persistPosition();
            date = today();
            restoreComposer();
        }
        if (futurePanel()) changeTodoPanel("daily");
        else {
            render();
            list.setSelection(0);
        }
    }

    /** Shared surface behind the scrolling workbench and the quick capture action. */
    private final class DailyPanelFrame extends FrameLayout {
        DailyPanelFrame() {
            super(NativeWorkbenchActivity.this);
            setBackground(WorkbenchTheme.backdrop(getContext()));
        }
    }

    private void selectNavigation(String requested){
        if(runtime==null||saving||editorSaving){error("正在保存，请稍候");return;}
        String page=NativeModuleCatalog.normalize(requested);
        if(page.isEmpty())return;
        if("todo".equals(page)||"notes".equals(page)){
            if((page.equals(tab)||"notes".equals(page)&&notesTab())&&!slot.contains(":copy-")&&!slot.contains(":launch-"))return;
            changeTab(page);return;
        }
        persistPosition();
        try{NativeNavigation.open(this,page);}catch(android.content.ActivityNotFoundException missing){error("此原生模块正在接入，当前输入已保留");}
    }

    /** These catalogs and preferences are independent of the remote v1 sidecars. */
    private void refreshLocalTodoControls(boolean daily){
        if(localFeatures==null)return;
        try{
            localCompletedMode=localFeatures.hasExplicitCompletedMode()?localFeatures.completedMode():xyz.haoduoyu.personal.offline.TodoFeatures.completedMode(displayedState==null?runtime.repository.snapshot():displayedState);
            if(settingsSheet!=null)settingsSheet.setCompletedMode(localCompletedMode);
            if(!daily)return;
            JSONArray templates=localFeatures.templates(false),uses=localFeatures.associationsForDate(date);
            java.util.Set<String> used=new java.util.HashSet<>();for(int i=0;i<uses.length();i++)used.add(uses.getJSONObject(i).getString("template_id"));
            List<JSONObject> ordered=new ArrayList<>();for(int i=0;i<templates.length();i++)ordered.add(templates.getJSONObject(i));
            ordered.sort(Comparator.comparing((JSONObject row)->row.optString("created_at")).thenComparing(row->row.optString("id")));
            String signature=date+templates.toString()+uses.toString()+pendingTemplateUses.toString();if(signature.equals(quickChipSignature))return;
            quickChipSignature=signature;quickChips.removeAllViews();LinearLayout row=null;
            for(int i=0;i<ordered.size();i++){
                JSONObject template=ordered.get(i);String id=template.getString("id"),value=template.getString("text");boolean added=used.contains(id);
                if(i%2==0){row=new LinearLayout(this);row.setGravity(Gravity.TOP);LinearLayout.LayoutParams rowLayout=new LinearLayout.LayoutParams(-1,-2);if(i>0)rowLayout.topMargin=dp(8);quickChips.addView(row,rowLayout);}
                Button chip=button("");chip.setTextSize(14);chip.setGravity(Gravity.CENTER_VERTICAL|Gravity.LEFT);chip.setIncludeFontPadding(false);chip.setMinHeight(dp(48));chip.setMinimumHeight(dp(48));chip.setMaxLines(3);
                chip.setPadding(dp(12),dp(8),dp(12),dp(8));chip.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(chip.getContext(),added?MUTED:INK));chip.setBackground(WorkbenchTheme.surface(this,added?0x4dffffff:0x8affffff,14,true));
                SpannableStringBuilder label=new SpannableStringBuilder(value);if(added){label.append("  ");int start=label.length();label.append("今日已添加");label.setSpan(new android.text.style.AbsoluteSizeSpan(11,true),start,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);label.setSpan(new android.text.style.ForegroundColorSpan(MUTED),start,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);label.setSpan(new ChipStatusSpan(),start,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}
                chip.setText(label);chip.setTag("template:"+id);chip.setContentDescription("常用事项："+value+(added?"；今日已添加":"；加入当前日期"));
                final String chipDate=date;chip.setEnabled(!added&&!pendingTemplateUses.contains(id+":"+chipDate));chip.setAlpha(1);chip.setOnClickListener(v->useLocalTemplate(id,chipDate));
                LinearLayout.LayoutParams chipLayout=new LinearLayout.LayoutParams(0,-2,1);if(i%2==1)chipLayout.leftMargin=dp(8);row.addView(chip,chipLayout);
            }
            if(ordered.size()%2==1){View spacer=new View(this);LinearLayout.LayoutParams space=new LinearLayout.LayoutParams(0,1,1);space.leftMargin=dp(8);row.addView(spacer,space);}
            quickChips.setVisibility(ordered.isEmpty()?View.GONE:View.VISIBLE);
        }catch(Exception failure){quickChips.setVisibility(View.GONE);quickChipSignature="";}
    }

    /** The status is one unbroken unit, matching the old flex:none status span. */
    private final class ChipStatusSpan extends android.text.style.ReplacementSpan {
        private android.graphics.Paint statusPaint(android.graphics.Paint source){android.graphics.Paint paint=new android.graphics.Paint(source);paint.setTextSize(11*getResources().getDisplayMetrics().scaledDensity);paint.setColor(getColor(R.color.color_text_secondary));return paint;}
        @Override public int getSize(android.graphics.Paint paint,CharSequence text,int start,int end,android.graphics.Paint.FontMetricsInt metrics){return (int)Math.ceil(statusPaint(paint).measureText(text,start,end));}
        @Override public void draw(android.graphics.Canvas canvas,CharSequence text,int start,int end,float x,int top,int y,int bottom,android.graphics.Paint paint){canvas.drawText(text,start,end,x,y,statusPaint(paint));}
    }

    private void useLocalTemplate(String id,String selectedDate){
        if(runtime==null||localFeatures==null||saving||!pendingTemplateUses.add(id+":"+selectedDate))return;
        refreshLocalTodoControls("todo".equals(tab)&&!futurePanel());
        runtime.local.execute(()->{
            try{localFeatures.useTemplate(id,selectedDate);main.post(()->{if(alive){pendingTemplateUses.remove(id+":"+selectedDate);render();runtime.requestSync();}});}
            catch(Exception failure){main.post(()->{pendingTemplateUses.remove(id+":"+selectedDate);quickChipSignature="";if(alive){refreshLocalTodoControls("todo".equals(tab)&&!futurePanel());error("常用事项未加入："+safeMessage(failure));}});}
        });
    }

    private void chooseCompletedMode(){
        if(runtime==null||localFeatures==null)return;
        refreshLocalTodoControls(false);
        new AlertDialog.Builder(this).setTitle("完成后显示方式").setSingleChoiceItems(new String[]{"划线显示","隐藏已完成"},"hide".equals(localCompletedMode)?1:0,(dialog,index)->{
            dialog.dismiss();
            runtime.local.execute(()->{
                try{localFeatures.setCompletedMode(index==0?"strike":"hide");main.post(()->{if(alive){completedExpanded=index==0;refreshLocalTodoControls(false);render();}});}
                catch(Exception failure){error("未完成保存："+safeMessage(failure));}
            });
        }).setNegativeButton("取消",null).show();
    }

    private void showLocalTemplates(){
        if(runtime==null||localFeatures==null||saving)return;persistPosition();
        try{
            JSONArray catalog=localFeatures.templates(false);String[] names=new String[catalog.length()];
            for(int i=0;i<catalog.length();i++)names[i]=catalog.getJSONObject(i).getString("text");
            new AlertDialog.Builder(this).setTitle("管理常用").setItems(names,(dialog,index)->{
                JSONObject template=catalog.optJSONObject(index);if(template!=null)showLocalTemplateActions(template);
            }).setPositiveButton("添加常用",(dialog,which)->editLocalTemplate(null)).setNeutralButton("已归档 / 已删除",(dialog,which)->showInactiveLocalTemplates()).setNegativeButton("关闭",null).show();
        }catch(Exception failure){error("本机常用目录无法读取，原资料未更改");}
    }

    private void showLocalTemplateActions(JSONObject template){
        String id=template.optString("id");long version=template.optLong("version");
        new AlertDialog.Builder(this).setTitle(template.optString("text")).setItems(new String[]{"加入当前日期","修改","归档","删除（可恢复）"},(dialog,index)->{
            if(index==0)useLocalTemplate(id,date);else if(index==1)editLocalTemplate(template);else if(index==2)local(()->localFeatures.archiveTemplate(id,version));else local(()->localFeatures.deleteTemplate(id,version));
        }).setNegativeButton("取消",null).show();
    }

    private void editLocalTemplate(JSONObject template){
        EditText input=new EditText(this);input.setTextSize(16);input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);input.setText(template==null?"":template.optString("text"));input.setHint("常用事项");
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(template==null?"添加常用":"修改常用").setView(input).setPositiveButton("保存",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=input.getText().toString().trim();if(value.isEmpty()||value.length()>500){input.setError("请输入 1–500 个字符");return;}
            local(()->{if(template==null)localFeatures.createTemplate(value);else localFeatures.renameTemplate(template.getString("id"),value,template.getLong("version"));});dialog.dismiss();}));dialog.show();
    }

    private void showInactiveLocalTemplates(){
        try{
            JSONObject rows=localFeatures.snapshot().getJSONObject("templates");List<JSONObject> inactive=new ArrayList<>();List<String> names=new ArrayList<>();
            for(Iterator<String> it=rows.keys();it.hasNext();){JSONObject row=rows.getJSONObject(it.next());if(row.optBoolean("archived")||row.optBoolean("deleted")){inactive.add(row);names.add(row.getString("text")+(row.optBoolean("deleted")?" · 已删除":" · 已归档"));}}
            new AlertDialog.Builder(this).setTitle("恢复常用").setItems(names.toArray(new String[0]),(dialog,index)->{JSONObject chosen=inactive.get(index);local(()->localFeatures.restoreTemplate(chosen.getString("id"),chosen.getLong("version")));}).setNegativeButton("关闭",null).show();
        }catch(Exception failure){error("本机常用目录无法读取，原资料未更改");}
    }

    private void setComposer(String value) { settingText = true; composer.setText(value); composer.setSelection(composer.length()); settingText = false; }
    private boolean futurePanel(){return "todo".equals(tab)&&"future".equals(todoPanel);}
    private String scrollKey(){return futurePanel()?"scroll:todo:future":"scroll:"+tab;}
    private String composeCategory(){return "work".equals(tab)?"work":"life".equals(tab)?"life":noteComposeCategory;}
    private void restoreComposer() { if(notesTab()){if(date.compareTo(today())>0)date=today();slot="composer:"+composeCategory()+":"+date;setComposer("");return;} slot = futurePanel()?"composer:unscheduled_todo":"composer:" + (notesTab()?composeCategory():tab) + ":" + date;setComposer(latestDrafts.containsKey(slot)?latestDrafts.get(slot):runtime.repository.draft(slot));composerLabelsInvalid=false;composerLabels=readLabelDraft(slot+":labels");updateComposerLabelButton(); }
    private boolean notesTab(){return "notes".equals(tab)||"life".equals(tab)||"work".equals(tab);}
    private void chooseComposerCategory(){if(runtime==null||saving||!"notes".equals(tab))return;new AlertDialog.Builder(this).setTitle("新记录保存到哪个分类？").setSingleChoiceItems(new String[]{"生活","工作"},"work".equals(noteComposeCategory)?1:0,(dialog,index)->{persistPosition();noteComposeCategory=index==0?"life":"work";restoreComposer();render();final String category=noteComposeCategory;runtime.local.execute(()->{try{runtime.repository.setUiState("note_compose_category",category);}catch(Exception failure){error("新建分类选择尚未保存");}});dialog.dismiss();}).setNegativeButton("取消",null).show();}
    private void readNoteNavigation(Intent intent) {
        if (intent == null) return;
        if (intent.getBooleanExtra(NativeNavigation.OPEN_SETTINGS, false)) {
            nativeSettingsRequested = true; navigationRequested = true;
        }
        intent.removeExtra(NativeNavigation.OPEN_SETTINGS);
        String requested = NativeModuleCatalog.normalize(intent.getStringExtra(NativeNavigation.OPEN_TAB));
        intent.removeExtra(NativeNavigation.OPEN_TAB);
        if ("todo".equals(requested) || "notes".equals(requested)) {
            tab = "todo".equals(requested) ? "todo" : noteComposeCategory;
            requestedNoteSourceId = ""; navigationRequested = true;
        }
        if ("todo".equals(requested) && intent.getBooleanExtra("open_future_todos", false)) {
            todoPanel = "future";
            intent.removeExtra("open_future_todos");
        }
        String todoDate = intent.getStringExtra("open_todo_date");
        if (validDate(todoDate)) {
            date = todoDate; tab = "todo"; todoPanel = "daily"; requestedNoteSourceId = "";
            navigationRequested = true;
            return;
        }
        String chosenDate = intent.getStringExtra("open_note_date");
        String category = intent.getStringExtra("open_note_category");
        if (validDate(chosenDate) && ("life".equals(category) || "work".equals(category))) {
            date = chosenDate; tab = category; noteComposeCategory = category; selectedNoteLabel = "";
            requestedNoteSourceId = intent.getStringExtra("open_note_source_id");
            if (requestedNoteSourceId == null) requestedNoteSourceId = "";
            if (nativeNotes != null) nativeNotes.showTodayIfBrowsing();
            navigationRequested = true;
        }
    }
    private boolean hasLabelDraft(String key){return latestDrafts.containsKey(key)||runtime.repository.containsDraft(key);}
    private JSONArray labelDraft(String key) throws Exception {
        if(!hasLabelDraft(key))return null;
        String raw=latestDrafts.containsKey(key)?latestDrafts.get(key):runtime.repository.draft(key);
        return xyz.haoduoyu.personal.offline.NoteLabelsProtocol.normalizeLabels(new JSONArray(raw));
    }
    private JSONArray readLabelDraft(String key){try{return labelDraft(key);}catch(Exception invalid){composerLabelsInvalid=true;return null;}}
    private void saveLabelDraft(String key,JSONArray labels){String value=labels.toString();latestDrafts.put(key,value);runtime.queueDraft(key,value,()->error("标签草稿尚未成功落盘；正文和选择仍在当前页面保留"));}
    private static JSONArray copyLabels(JSONArray labels){return labels==null?null:xyz.haoduoyu.personal.offline.NoteLabelsProtocol.normalizeLabels(labels);}
    private static String labelText(JSONArray labels){if(labels==null)return "未选择";if(labels.length()==0)return "无标签";StringBuilder result=new StringBuilder();for(int i=0;i<labels.length();i++){if(i>0)result.append("、");result.append(labels.optString(i));}return result.toString();}
    private void updateComposerLabelButton(){if(composerLabelsButton==null)return;composerLabelsButton.setText(composerLabelsInvalid?"标签草稿待核对 ▾":composerLabels==null?"添加标签 ▾":"标签："+labelText(composerLabels)+" ▾");composerLabelsButton.setMaxLines(2);composerLabelsButton.setEllipsize(TextUtils.TruncateAt.END);}
    private JSONObject labelsFor(String key){JSONObject value=noteLabelViews.get(key);return value==null?new JSONObject():value;}
    /** The v3 server's legacy projection explicitly maps its immutable category to this builtin. */
    private static JSONObject legacyLabelInfo(JSONObject row){try{return new JSONObject().put("known",true).put("stale",false).put("version",row.optLong("version")).put("labels",new JSONArray().put("work".equals(row.optString("category"))?"工作":"生活"));}catch(org.json.JSONException impossible){throw new IllegalStateException(impossible);}}
    private void openLabelManager(){persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.NoteLabelsActivity.class));}
    private void refreshLabels(String noteDate,String key){xyz.haoduoyu.personal.offline.NoteLabelsRuntime.requestRefresh(runtime,noteDate,key);error("已请求读取完整标签；未核实的标签不会被空数组覆盖");}
    private interface LabelChoice{void selected(JSONArray values);}
    /** The complete current associations remain options even after a label is hidden in the registry. */
    private void pickLabels(String title,JSONArray selected,LabelChoice result){
        if(!labelRegistryView.optBoolean("known")||labelRegistryView.optBoolean("stale",true)){
            new AlertDialog.Builder(this).setTitle("标签目录待核实").setMessage("请先联网读取完整标签目录。正文草稿与已有标签选择会继续保留；未选择标签时保存正文，不会清除原关联。")
                    .setPositiveButton("刷新标签",(dialog,which)->refreshLabels(date,null)).setNeutralButton("管理标签",(dialog,which)->openLabelManager()).setNegativeButton("稍后",null).show();return;
        }
        try{
            TreeSet<String> names=new TreeSet<>();JSONArray active=xyz.haoduoyu.personal.offline.NoteLabelsProtocol.availableNames(labelRegistryView);
            for(int i=0;i<active.length();i++)names.add(active.getString(i));
            for(int i=0;selected!=null&&i<selected.length();i++)names.add(selected.getString(i));
            String[] choices=names.toArray(new String[0]);boolean[] checked=new boolean[choices.length];
            for(int i=0;i<choices.length;i++)for(int j=0;selected!=null&&j<selected.length();j++)if(choices[i].equals(selected.optString(j)))checked[i]=true;
            new AlertDialog.Builder(this).setTitle(title).setMultiChoiceItems(choices,checked,(dialog,index,value)->checked[index]=value)
                    .setPositiveButton("采用选择",(dialog,which)->{try{JSONArray chosen=new JSONArray();for(int i=0;i<choices.length;i++)if(checked[i])chosen.put(choices[i]);result.selected(copyLabels(chosen));}catch(IllegalArgumentException invalid){error("标签最多 202 项，请重新核对；原标签选择继续保留");}})
                    .setNeutralButton("管理标签",(dialog,which)->openLabelManager()).setNegativeButton("取消",null).show();
        }catch(Exception invalid){error("标签目录暂不可用，原选择保留；请刷新标签");}
    }
    private void chooseComposerLabels(){
        if(runtime==null||saving||!notesTab())return;
        final String target=slot;
        pickLabels("新碎碎念 · 多选标签",composerLabels,chosen->{if(!target.equals(slot))return;composerLabels=chosen;composerLabelsInvalid=false;saveLabelDraft(target+":labels",chosen);updateComposerLabelButton();});
    }
    private void showNoteLabelFilter(){
        if(runtime==null||!notesTab())return;TreeSet<String> names=new TreeSet<>();
        try{if(labelRegistryView.optBoolean("known")){JSONArray active=xyz.haoduoyu.personal.offline.NoteLabelsProtocol.availableNames(labelRegistryView);for(int i=0;i<active.length();i++)names.add(active.getString(i));}}catch(Exception ignored){}
        for(JSONObject info:noteLabelViews.values())if(info.optBoolean("known")){JSONArray values=info.optJSONArray("labels");for(int i=0;values!=null&&i<values.length();i++)names.add(values.optString(i));}
        if(!selectedNoteLabel.isEmpty())names.add(selectedNoteLabel);
        List<String> options=new ArrayList<>();options.add("全部标签");options.addAll(names);int checked=selectedNoteLabel.isEmpty()?0:options.indexOf(selectedNoteLabel);
        new AlertDialog.Builder(this).setTitle("筛选 · 当前日期与分类").setSingleChoiceItems(options.toArray(new String[0]),checked,(dialog,index)->{selectedNoteLabel=index==0?"":options.get(index);dialog.dismiss();if(displayedState!=null)renderState(displayedState);list.setSelection(0);})
                .setPositiveButton("刷新完整标签",(dialog,which)->refreshLabels(date,null)).setNeutralButton("管理标签",(dialog,which)->openLabelManager()).setNegativeButton("关闭",null).show();
    }
    private void persistPosition() {
        if (runtime == null || composer == null) return;
        String target = slot, value = composer.getText().toString(), currentTab = tab, currentDate = date, panel=todoPanel, notesCategory=noteComposeCategory, positionKey=scrollKey(), y = String.valueOf(list.getFirstVisiblePosition());
        if(notesTab())nativeNotes.persist();
        else if(!saving){latestDrafts.put(target,value);runtime.queueDraft(target,value,()->error("草稿尚未保存，请保留当前输入"));}
        runtime.local.execute(() -> { try { runtime.repository.setUiState("tab", currentTab); runtime.repository.setUiState("date", currentDate);runtime.repository.setUiState("todo_panel",panel);runtime.repository.setUiState("note_compose_category",notesCategory); runtime.repository.setUiState(positionKey, y); } catch (Exception failure) { error("位置尚未保存"); } });
    }
    private void changeTab(String value) {
        if (saving || runtime == null) return;
        if(!NativeModuleCatalog.isCoreTab(value))return;
        applyCompact(false);searching=false;completedExpanded=false;
        persistPosition(); if("notes".equals(value))value=noteComposeCategory; if("life".equals(value)||"work".equals(value))noteComposeCategory=value; tab = value;requestedNoteSourceId="";if("life".equals(tab)||"work".equals(tab)){final String category=tab;runtime.local.execute(()->{try{runtime.repository.setUiState("note_category",category);}catch(Exception failure){error("分类位置暂未保存");}});}restoreComposer();search.setText("");render();
        int position = 0; try { position = Integer.parseInt(runtime.repository.uiState(scrollKey(), "0")); } catch (NumberFormatException ignored) {}
        final int y = position; list.post(() -> list.setSelection(y));
    }
    private void changeNotePage(String category,String selectedDate){
        if(runtime==null||saving||!("life".equals(category)||"work".equals(category))||!validDate(selectedDate)||selectedDate.compareTo(today())>0)return;
        if(category.equals(composeCategory())&&selectedDate.equals(date)&&notesTab())return;
        persistPosition();tab=category;noteComposeCategory=category;date=selectedDate;requestedNoteSourceId="";restoreComposer();search.setText("");render();
        runtime.local.execute(()->{try{runtime.repository.setUiState("note_compose_category",category);}catch(Exception failure){error("分类位置尚未保存，原草稿保留");}});
    }
    private void changeTodoPanel(String value){
        if(runtime==null||saving||!"todo".equals(tab)||!("daily".equals(value)||"future".equals(value))||value.equals(todoPanel))return;
        persistPosition();todoPanel=value;restoreComposer();search.setText("");render();
        final String selected=value;runtime.local.execute(()->{try{runtime.repository.setUiState("todo_panel",selected);}catch(Exception failure){error("待办视图尚未保存");}});
        int position=0;try{position=Integer.parseInt(runtime.repository.uiState(scrollKey(),"0"));}catch(NumberFormatException ignored){}final int y=position;list.post(()->list.setSelection(y));
    }
    private void selectDay(LocalDate selected) {
        String target = selected.toString();
        if (runtime == null || saving || !validDate(target) || target.equals(date)) return;
        persistPosition();
        date = target;completedExpanded=false;applyCompact(false);
        restoreComposer();
        render();
        list.setSelection(0);
    }

    private void chooseDate() {
        if (saving || runtime == null) return;
        LinearLayout panel=WorkbenchChrome.panel(this,"选择日期");
        android.widget.CalendarView calendar=new android.widget.CalendarView(this);
        ZoneId zone=ZoneId.systemDefault();
        if(notesTab())calendar.setMaxDate(LocalDate.parse(today()).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()-1);
        calendar.setDate(LocalDate.parse(date).atStartOfDay(zone).toInstant().toEpochMilli());
        panel.addView(calendar);
        calendar.setOnDateChangeListener((v,y,m,d)->{dateSheet.dismiss();navigateDay(LocalDate.of(y,m+1,d));});
        LinearLayout steps=new LinearLayout(this);panel.addView(steps);
        for(int delta:new int[]{-1,0,1}){
            Button step=button(delta==0?"回到今天":delta<0?"前一天":"后一天");
            LocalDate target=delta==0?LocalDate.parse(today()):LocalDate.parse(date).plusDays(delta);
            step.setEnabled(!notesTab()||!target.isAfter(LocalDate.parse(today())));
            step.setOnClickListener(v->{dateSheet.dismiss();navigateDay(target);});steps.addView(step,new LinearLayout.LayoutParams(0,-2,1));
        }
        dateSheet=WorkbenchChrome.sheet(this,panel,"选择日期");dateSheet.show();
    }

    private void navigateDay(LocalDate target) {
        if(notesTab())nativeNotes.navigateDate(target.toString());else selectDay(target);
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if(pageSurface!=null && (notesTab() || "todo".equals(tab)&&!futurePanel())) {
            float x=event.getRawX(),y=event.getRawY();
            if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN){
                downX=x;downY=y;
                android.graphics.Rect bounds=new android.graphics.Rect();pageSurface.getGlobalVisibleRect(bounds);
                android.graphics.Rect headerBounds=new android.graphics.Rect();appBar.getGlobalVisibleRect(headerBounds);
                boolean inHeader=headerBounds.contains((int)x,(int)y);
                canChangeDate=inHeader||bounds.contains((int)x,(int)y);
                if(canChangeDate && !inHeader && !notesTab()){
                    int[] origin=new int[2];list.getLocationOnScreen(origin);View child=list.findChildViewUnder(x-origin[0],y-origin[1]);
                    int pos=child==null?-1:list.getChildAdapterPosition(child);
                    canChangeDate=list.recordIndex(pos)<0;
                } else if(!inHeader && notesTab())canChangeDate=canChangeDate && nativeNotes.canSwipeDay();
            } else if(event.getActionMasked()==android.view.MotionEvent.ACTION_UP && canChangeDate && Math.abs(x-downX)>dp(72)&&Math.abs(x-downX)>1.6*Math.abs(y-downY)){
                android.view.MotionEvent cancel=android.view.MotionEvent.obtain(event);cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);super.dispatchTouchEvent(cancel);cancel.recycle();
                navigateDay(LocalDate.parse(date).plusDays(x<downX?1:-1));return true;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private void applyCompact(boolean value) {
        if(chromeBound&&compact==value)return;
        chromeBound=true;
        if(value!=compact){
            ((ViewGroup)heading.getParent()).removeView(heading);headingSpace.setVisibility(value?View.GONE:View.VISIBLE);
            if(value)headingRow.addView(heading,0,new LinearLayout.LayoutParams(0,-2,1));
            else appBar.addView(heading,1,new LinearLayout.LayoutParams(-1,-2));
            heading.setPadding(value?0:dp(24),0,dp(8),0);
        }
        compact=value;heading.setTextSize(value?18:22);
        dateButton.setVisibility(value||"memo".equals(tab)?View.GONE:View.VISIBLE);
        captureButton.setText(value?"":"记一条");WorkbenchChrome.primary(captureButton);
        captureButton.setBackground(WorkbenchTheme.surface(this,ACCENT,value?28:20,false));
        captureButton.setMinimumHeight(dp(56));captureButton.setMinimumWidth(dp(56));
        captureButton.setPadding(dp(16),0,dp(16),0);
        captureButton.setCompoundDrawablePadding(value?0:dp(8));
        captureButton.setCompoundDrawables(WorkbenchTheme.icon(this,"add",getColor(R.color.color_on_primary)),null,null,null);
    }

    private JSONObject content(String key, Object value) throws Exception { return new JSONObject().put(key, value); }
    private interface Work { void run() throws Exception; }
    private void local(Work action) {
        runtime.local.execute(() -> {
            try { action.run(); TodayWidget.refresh(this); main.post(() -> { if (alive) { render(); runtime.requestSync(); } }); }
            catch (Exception failure) { error("未完成保存：" + safeMessage(failure)); }
        });
    }
    private static String safeMessage(Exception failure) {
        String message = failure.getMessage();
        return message == null || message.length() > 200 ? "本机内容保留，请重试" : message;
    }
    private void error(String value) { main.post(() -> { if (alive) Toast.makeText(this, value, Toast.LENGTH_LONG).show(); }); }

    private void saveComposer() {
        if(runtime==null)return;
        String value = composer.getText().toString();
        if (value.trim().isEmpty() || saving) return;
        if (value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 65536) { error("内容超过 64 KiB，请拆分保存"); return; }
        if ("todo".equals(tab) && value.trim().length() > 500) { error("待办最多 500 个字符"); return; }
        if(notesTab()&&composerLabelsInvalid){error("标签草稿待核对，请重新选择标签；正文草稿继续保留");return;}
        final String targetTab = tab, targetDate = date, targetSlot = slot;
        final String targetCategory=notesTab()?composeCategory():"";
        final boolean targetFuture=futurePanel();
        final FutureTodoTimes.Counted repeat = targetFuture ? FutureTodoTimes.read(value.trim()) : null;
        final JSONArray chosenLabels=notesTab()?copyLabels(composerLabels):null;
        saving = true; save.setText("保存中");save.setEnabled(false); composer.setEnabled(false);
        runtime.local.execute(() -> {
            try {
                JSONObject body = new JSONObject();
                String source;
                if (targetFuture) {source="unscheduled_todo";body.put("text",value.trim());}
                else if ("todo".equals(targetTab)) { source = "todo"; body.put("text", value.trim()).put("completed", false); }
                else if ("memo".equals(targetTab)) {
                    source = "memo_note"; body.put("title", titleFor(value)).put("body", value).put("position", 0).put("group_id", activeMemoGroup());
                } else { source = "note_entry"; body.put("text", value);if(chosenLabels!=null)body.put("labels",chosenLabels); }
                if (repeat != null) runtime.repository.createCountedFutureTodos(repeat.text, repeat.repeat, repeat.times, targetSlot);
                else runtime.repository.createFromDraft(source, targetFuture?null:targetCategory, targetFuture||"memo".equals(targetTab) ? null : targetDate, body, targetSlot);
                main.post(() -> { if (alive) { latestDrafts.put(targetSlot,"");if(chosenLabels!=null){latestDrafts.remove(targetSlot+":labels");composerLabels=null;composerLabelsInvalid=false;updateComposerLabelButton();}setComposer(""); error("已存本机"); render(); runtime.requestSync(); } });
            } catch (Exception failure) { error("未完成保存：" + safeMessage(failure)); }
            finally { main.post(() -> { saving = false; if (alive) { save.setText("todo".equals(tab)?"添加":"保存");save.setEnabled(true); composer.setEnabled(true); } }); }
        });
    }
    private static String titleFor(String value) {
        String title = value.trim().split("\\R", 2)[0];
        int count = title.codePointCount(0, title.length());
        return count > 120 ? title.substring(0, title.offsetByCodePoints(0, 120)) : title;
    }
    private String activeMemoGroup() throws Exception {
        JSONObject entities = runtime.repository.snapshot().getJSONObject("entities");
        JSONObject selected=entities.optJSONObject("memo-group:"+selectedGroup);
        if(selected!=null&&!deleted(selected.getJSONObject("local")))return selectedGroup;
        List<JSONObject> groups=new ArrayList<>();
        for (Iterator<String> iterator = entities.keys(); iterator.hasNext();) {
            JSONObject row = entities.getJSONObject(iterator.next()).getJSONObject("local");
            if ("memo_group".equals(row.optString("source")) && !deleted(row))groups.add(row);
        }
        groups.sort(Comparator.comparingInt((JSONObject row)->row.optInt("position")).thenComparing(row->row.optString("source_id")));
        if(!groups.isEmpty())return groups.get(0).getString("source_id");
        String key = runtime.repository.create("memo_group", "", null, new JSONObject().put("title", "我的备忘录").put("position", 0));
        return key.substring(key.indexOf(':') + 1);
    }
    private void chooseMemoGroup(){
        if(runtime==null||saving)return;JSONObject entities=runtime.repository.snapshot().optJSONObject("entities");List<JSONObject> groups=new ArrayList<>();
        for(Iterator<String> iterator=entities.keys();iterator.hasNext();){JSONObject row=entities.optJSONObject(iterator.next()).optJSONObject("local");if(row!=null&&"memo_group".equals(row.optString("source"))&&!deleted(row))groups.add(row);}
        groups.sort(Comparator.comparingInt((JSONObject row)->row.optInt("position")).thenComparing(row->row.optString("source_id")));
        List<String> names=new ArrayList<>();names.add("全部分组");for(JSONObject group:groups)names.add(group.optString("title"));names.add("＋ 新建分组");if(!selectedGroup.isEmpty())names.add("重命名当前分组");
        new AlertDialog.Builder(this).setTitle("备忘录分组").setItems(names.toArray(new String[0]),(dialog,index)->{
            if(index==0){selectedGroup="";local(()->runtime.repository.setUiState("memo_group",""));}
            else if(index<=groups.size()){selectedGroup=groups.get(index-1).optString("source_id");local(()->runtime.repository.setUiState("memo_group",selectedGroup));}
            else if(index==groups.size()+1)editGroup(null);
            else{JSONObject group=entities.optJSONObject("memo-group:"+selectedGroup);if(group!=null)editGroup(group.optJSONObject("local"));}
        }).show();
    }

    private void editGroup(JSONObject existing){
        EditText name=new EditText(this);name.setTextSize(16);name.setSingleLine(true);name.setHint("分组名称");name.setPadding(dp(20),dp(12),dp(20),dp(12));name.setText(existing==null?"":existing.optString("title"));
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle(existing==null?"新建分组":"重命名分组").setView(name).setPositiveButton("保存",null).setNegativeButton("取消",null).create();
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{String value=name.getText().toString().trim();if(value.isEmpty()||value.codePointCount(0,value.length())>120){name.setError("请输入 1–120 个字符");return;}dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);runtime.local.execute(()->{try{if(existing==null){String key=runtime.repository.create("memo_group","",null,new JSONObject().put("title",value).put("position",0));selectedGroup=key.substring(key.indexOf(':')+1);runtime.repository.setUiState("memo_group",selectedGroup);}else runtime.repository.edit(existing.getString("entity_id"),new JSONObject().put("title",value));main.post(()->{if(alive){dialog.dismiss();render();runtime.requestSync();}});}catch(Exception failure){main.post(()->{if(alive){dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);error("分组尚未保存："+safeMessage(failure));}});}});}));dialog.show();
    }

    private static boolean deleted(JSONObject row) { return !row.isNull("deleted_at") && !row.optString("deleted_at").isEmpty() || row.optBoolean("remote_missing", false); }
    private void render() {
        if (!alive || runtime == null || adapter == null) return;
        int generation=++renderGeneration;
        runtime.local.execute(()->{JSONObject state=runtime.repository.snapshot();main.post(()->{if(alive&&generation==renderGeneration)renderState(state);});});
    }
    private void renderState(JSONObject state){
        if(!runtime.websiteReadRunning()){if(pull.isRefreshing())pull.setRefreshing(false);if(notePull.isRefreshing())notePull.setRefreshing(false);}
        if(displayedState!=state&&labelRepository!=null){
            labelRegistryView=labelRepository.registry(state);noteLabelViews.clear();JSONObject rows=state.optJSONObject("entities");
            if(rows!=null)for(Iterator<String> it=rows.keys();it.hasNext();){String key=it.next();JSONObject entry=rows.optJSONObject(key),row=entry==null?null:entry.optJSONObject("local");if(row!=null){if("note_entry".equals(row.optString("source")))noteLabelViews.put(key,labelRepository.labelsForNote(state,key));else if("legacy_daily_note".equals(row.optString("source")))noteLabelViews.put(key,legacyLabelInfo(row));}}
        }
        displayedState=state;
        JSONObject sync = state.optJSONObject("status");
        JSONArray operations = state.optJSONArray("operations");
        int pending = operations == null ? 0 : operations.length();
        String label = sync == null ? "" : sync.optString("message");
        JSONObject target = runtime.repository.workspace();
        boolean publicTarget = "public".equals(target.optString("mode"));
        boolean uploadAllowed = publicTarget && target.optBoolean("upload_consented");
        status.setOnClickListener(view -> showWebsiteRead());
        int conflicts=0;if(operations!=null)for(int i=0;i<operations.length();i++){JSONObject op=operations.optJSONObject(i);if(op!=null&&"conflict".equals(op.optString("status")))conflicts++;}
        syncDetailText=(uploadAllowed ? "本机工作台 · 同步已开启" : target.has("paused_at")?"本机工作台 · 上传已暂停":"本机工作台 · 上传尚未授权")
                +(pending==0?"":" · "+pending+" 项待处理")+(conflicts==0?"":" · "+conflicts+" 项冲突")+(label.isEmpty()?"":"\n"+label);
        JSONObject websiteRead = runtime.repository.websiteReadState();
        if (!websiteRead.optString("message").isEmpty()) syncDetailText+="\n" + websiteRead.optString("message");
        for (int i=0; i<tabs.getChildCount(); i++) {
            Button item = (Button) tabs.getChildAt(i); boolean active = tab.equals(item.getTag())||"notes".equals(item.getTag())&&notesTab(); item.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(item.getContext(),active ? ACCENT : MUTED)); item.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);item.setSelected(active);item.setBackgroundColor(Color.TRANSPARENT);item.setCompoundDrawables(null,WorkbenchChrome.navIcon(this,NativeModuleCatalog.iconName(String.valueOf(item.getTag())),active),null,null);
        }
        String dateLabel=LocalDate.parse(date).format(java.time.format.DateTimeFormatter.ofPattern("M月d日 E",java.util.Locale.CHINA));
        dateButton.setText(dateLabel);dateButton.setCompoundDrawables(null,null,WorkbenchTheme.icon(this,"down",MUTED),null);dateButton.setContentDescription("选择日期，"+dateLabel);
        dateButton.setVisibility(compact||"memo".equals(tab)?View.GONE:View.VISIBLE);
        if(notesTab()){
            nativeNotes.query=search.getText().toString().trim();
            selection.clear();refreshSelection();pull.setVisibility(View.GONE);list.setVisibility(View.GONE);notePull.setVisibility(View.VISIBLE);nativeNotes.setVisibility(View.VISIBLE);
            heading.setText("碎碎念");
            if(resumed)nativeNotes.resume();nativeNotes.bind(runtime,state,composeCategory(),date);updateWebsiteConnectionEntry();pageSurface.invalidate();reportLocalScreenDrawn();return;
        }
        nativeNotes.pause();notePull.setVisibility(View.GONE);nativeNotes.setVisibility(View.GONE);pull.setVisibility(View.VISIBLE);list.setVisibility(View.VISIBLE);
        boolean daily="todo".equals(tab)&&!futurePanel();
        todoPanels.setVisibility("todo".equals(tab)?View.VISIBLE:View.GONE);
        int inset = getResources().getDimensionPixelSize(R.dimen.space_page);
        pageControls.setPadding(inset,0,inset,0);
        search.setVisibility(searching?View.VISIBLE:View.GONE);composeBar.setVisibility("memo".equals(tab)?View.VISIBLE:View.GONE);
        ((View)memoGroupButton.getParent()).setVisibility("memo".equals(tab)?View.VISIBLE:View.GONE);
        count.setVisibility(View.VISIBLE);
        quickChips.setVisibility(daily&&quickChips.getChildCount()>0?View.VISIBLE:View.GONE);
        updateWebsiteConnectionEntry();pageSurface.invalidate();
        refreshLocalTodoControls(daily);
        for (int i = 0; i < todoPanels.getChildCount(); i++) {
            Button item = (Button) todoPanels.getChildAt(i);
            boolean active = todoPanel.equals(item.getTag());
            item.setSelected(active);
            item.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(item.getContext(),active ? ACCENT : MUTED));
            item.setBackground(WorkbenchChrome.tab(this,active));
        }
        noteTabs.setVisibility(notesTab()?View.VISIBLE:View.GONE);
        noteActions.setVisibility(notesTab()?View.VISIBLE:View.GONE);noteComposerControls.setVisibility(notesTab()?View.VISIBLE:View.GONE);
        composerCategoryButton.setText("新建："+("work".equals(composeCategory())?"工作":"生活")+("notes".equals(tab)?" ▾":""));composerCategoryButton.setEnabled("notes".equals(tab)&&!saving);
        noteLabelFilterButton.setText("标签："+(selectedNoteLabel.isEmpty()?"全部":selectedNoteLabel)+" ▾");noteLabelFilterButton.setMaxLines(1);noteLabelFilterButton.setEllipsize(TextUtils.TruncateAt.END);updateComposerLabelButton();
        for(int i=0;i<noteTabs.getChildCount();i++){Button item=(Button)noteTabs.getChildAt(i);boolean active=tab.equals(item.getTag());item.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(item.getContext(),active?ACCENT:MUTED));item.setSelected(active);}
        if(!saving)save.setText("todo".equals(tab)?"添加":"保存");
        composer.setHint(futurePanel()?"还没确定日期的事…":"todo".equals(tab) ? "今天想完成什么？" : "memo".equals(tab) ? "写一条长期备忘…" : "此刻想记下什么？");
        heading.setVisibility(View.VISIBLE);
        heading.setText(futurePanel()?"未来待办":"todo".equals(tab) ? "每日待办" : "memo".equals(tab) ? "长期备忘录" : "notes".equals(tab)?"碎碎念":"life".equals(tab) ? "生活碎碎念" : "工作碎碎念");
        todoHelp.setVisibility(futurePanel() ? View.VISIBLE : View.GONE);
        todoHelp.setText("输入「每周两次总结数据」或「每月三次练习」可创建重复待办。");
        if(futurePanel()) {dateButton.setText(refreshingFutureDetails?"正在核对排期…":"核对网站排期");dateButton.setContentDescription("核对网站排期");}
        dateButton.setEnabled(!futurePanel() || !refreshingFutureDetails);
        LocalDate beijing = LocalDate.parse(today());
        Map<String, FutureTodoTimes.Group> groups = "todo".equals(tab)
                ? FutureTodoTimes.groups(state, beijing) : java.util.Collections.emptyMap();
        if ("todo".equals(tab) && (futurePanel() || today().equals(date))) refreshFutureDetails(false);
        renderRepeatNudges(daily && today().equals(date), groups, beijing);
        memoGroupButton.setVisibility("memo".equals(tab)?View.VISIBLE:View.GONE);
        JSONObject allEntities=state.optJSONObject("entities");JSONObject group=allEntities==null?null:allEntities.optJSONObject("memo-group:"+selectedGroup);
        if(!selectedGroup.isEmpty()&&(group==null||group.optJSONObject("local")==null||deleted(group.optJSONObject("local")))){selectedGroup="";group=null;runtime.local.execute(()->{try{runtime.repository.setUiState("memo_group","");}catch(Exception failure){error("分组选择尚未保存");}});}
        memoGroupButton.setText((group==null?"全部分组":group.optJSONObject("local").optString("title","全部分组"))+" ▾");
        List<JSONObject> visible = new ArrayList<>(); JSONObject entities = state.optJSONObject("entities");
        String query=search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);int completed=0,hiddenCompleted=0,futurePending=0,futureActive=0,unknownLabels=0;
        boolean hideCompleted="hide".equals(localCompletedMode);
        if (entities != null) for (Iterator<String> iterator = entities.keys(); iterator.hasNext();) {
            JSONObject entry = entities.optJSONObject(iterator.next()), row = entry == null ? null : entry.optJSONObject("local");
            if (row == null||entry.has("transition_archive_source")) continue;
            String source = row.optString("source"), category = row.optString("category");
            boolean pendingFuture=futurePanel()&&"unscheduled_todo".equals(source)&&entry.optJSONObject("pending_transition")!=null;
            if(deleted(row)&&!pendingFuture)continue;
            boolean match = "todo".equals(tab) && (futurePanel()?"unscheduled_todo".equals(source):"todo".equals(source)) || "memo".equals(tab) && "memo_note".equals(source)
                    || notesTab() && ("note_entry".equals(source) || "legacy_daily_note".equals(source)) && ("notes".equals(tab)||tab.equals(category));
            if(match&&(futurePanel()||"memo".equals(tab)||date.equals(row.optString("date")))&&(!"memo".equals(tab)||selectedGroup.isEmpty()||selectedGroup.equals(row.optString("group_id")))){
                if(notesTab()){
                    JSONObject info=labelsFor(row.optString("entity_id"));JSONArray labels=info.optJSONArray("labels");
                    boolean known=info.optBoolean("known");if(!known&&"note_entry".equals(source))unknownLabels++;
                    if(!selectedNoteLabel.isEmpty()){boolean has=false;for(int i=0;known&&labels!=null&&i<labels.length();i++)if(selectedNoteLabel.equals(labels.optString(i)))has=true;if(!has)continue;}
                }
                String searchable=row.optString("title")+"\n"+row.optString("text")+"\n"+row.optString("body");
                if(query.isEmpty()||searchable.toLowerCase(java.util.Locale.ROOT).contains(query)){if("todo".equals(source)&&hideCompleted&&row.optBoolean("completed",row.optInt("completed")==1)){hiddenCompleted++;continue;}visible.add(row);if(row.optBoolean("completed",row.optInt("completed")==1))completed++;if(pendingFuture)futurePending++;else if(futurePanel())futureActive++;}
            }
        }
        visible.sort(Comparator.comparing((JSONObject row) -> row.optString("created_at")).thenComparing(row -> row.optString("entity_id")));
        String nextScope=tab+":"+todoPanel+":"+todoOrderSlot(state);
        if(!nextScope.equals(selectionScope)) {selection.clear();selectionScope=nextScope;refreshSelection();}
        if(daily){
            try {
                JSONArray order=new JSONArray(state.getJSONObject("ui").optString(todoOrderSlot(state),"[]"));
                java.util.HashMap<String,Integer> places=new java.util.HashMap<>();
                for(int i=0;i<order.length();i++)places.put(order.getString(i),i);
                visible.sort(Comparator.comparingInt(row->places.getOrDefault(row.optString("entity_id"),Integer.MAX_VALUE)));
            } catch(org.json.JSONException invalidOrder) { /* Creation order remains the fallback. */ }
        }
        repeatRows.clear();
        if (futurePanel()) {
            java.util.Set<String> folded = new java.util.HashSet<>();
            for (FutureTodoTimes.Group repeatGroup : groups.values()) {
                String lead = repeatGroup.lead().optString("entity_id");
                repeatRows.put(lead, repeatGroup);
                for (JSONObject copy : repeatGroup.copies) {
                    String key = copy.optString("entity_id");
                    if (!lead.equals(key)) folded.add(key);
                }
                for (JSONObject extra : repeatGroup.extras) folded.add(extra.optString("entity_id"));
            }
            visible.removeIf(row -> folded.contains(row.optString("entity_id")));
            visible.sort(Comparator.comparingInt((JSONObject row) -> FutureTodoSchedule.group(
                    FutureTodoSchedule.forDisplay(state,row.optString("entity_id")),beijing)).thenComparing(row -> {
                JSONObject detail = FutureTodoSchedule.forDisplay(state, row.optString("entity_id"));
                return detail == null || detail.optString("due_date").isEmpty() ? "9999" : detail.optString("due_date");
            }));
            futureActive = visible.size() - futurePending;
        }

        count.setText(futurePanel()?futureActive+" 项未来待办 · "+futurePending+" 项排期待确认":"todo".equals(tab)?(visible.size()-completed)+" 项未完成 · "+(completed+hiddenCompleted)+" 项已完成"+(hideCompleted?"（已隐藏）":""):notesTab()&&!today().equals(date)?visible.size()+" 条记录 · 新增保留原日期，跨日上传需另行选择":visible.size()+" 条记录 · 本机可离线查看和编辑");
        if(notesTab())count.append("\n当前日期 · "+("notes".equals(tab)?"全部分类":"life".equals(tab)?"生活分类":"工作分类")+(selectedNoteLabel.isEmpty()?"":" · 标签筛选中")+(unknownLabels==0?"":" · "+unknownLabels+" 条标签待核实")+(requestedNoteSourceId.isEmpty()?"":" · 已定位历史日期，按已核版本打开"));
        empty.setText(!query.isEmpty()?"没有找到匹配记录\n试试其他关键词":futurePanel()?"先把想到的事记下来\n确定日期后，再安排到每日待办":"todo".equals(tab)?"今天，从一件小事开始\n在下方记录你的待办":"memo".equals(tab)?"把重要的事留在这里\n分组整理，随时找回":"留一点此刻的想法\n保存后，断网也能继续记录");
        if(notesTab()&&!selectedNoteLabel.isEmpty()&&query.isEmpty())empty.setText("当前日期与分类下暂无已核实的匹配记录"+(unknownLabels==0?"":"\n仍有标签待核实，可从标签筛选中刷新"));
        if("todo".equals(tab)&&!futurePanel()&&hideCompleted&&hiddenCompleted>0&&visible.isEmpty())empty.setText("已完成的待办已隐藏\n可在设置 → 待办切换中切回划线显示");
        int completedStart=-1;boolean firstRun=false;
        if(daily) {
            if(!hideCompleted)count.setText("待处理  "+(visible.size()-completed));
            if(!hideCompleted && completed>0) {
                completedStart=visible.size()-completed;
                completedToggle.setText((completedExpanded?"⌃  ":"⌄  ")+"已完成 ("+completed+")");
                if(!completedExpanded)visible.removeIf(row->!row.optString("entity_id").equals(animateCompletedKey)&&row.optBoolean("completed",row.optInt("completed")==1));
                else visible.sort(Comparator.comparing(row->row.optBoolean("completed",row.optInt("completed")==1)));
            }
            completedToggle.setVisibility(!hideCompleted&&completed>0?View.VISIBLE:View.GONE);
            if(visible.isEmpty()&&completed+hiddenCompleted==0)count.setVisibility(View.GONE);
            if(query.isEmpty()&&hiddenCompleted==0)empty.setText(completed==0?(today().equals(date)?"今天":"这一天")+"还没有待办 · 点 + 添加":"");
            firstRun=visible.isEmpty()&&completed+hiddenCompleted==0&&query.isEmpty()&&pending==0&&freshInstall(state);
            if(firstRun)empty.setText(firstRunText());
        } else completedToggle.setVisibility(View.GONE);
        firstRunRead.setVisibility(firstRun?View.VISIBLE:View.GONE);firstRunRead.setEnabled(!runtime.websiteReadRunning());
        empty.setVisibility(visible.isEmpty()&&!empty.getText().toString().isEmpty()?View.VISIBLE:View.GONE);
        adapter.submit(visible,state);list.setCompletedStart(completedStart);
        if(activeLabelRefresh!=null)activeLabelRefresh.run();
        reportLocalScreenDrawn();
    }

    /** No local row (even a deleted one), no bound workspace and no website read receipt. */
    private boolean freshInstall(JSONObject state){
        JSONObject rows=state.optJSONObject("entities");
        return (rows==null||rows.length()==0)&&runtime.repository.workspace().length()==0&&!hasWebsiteReadReceipt();
    }

    private CharSequence firstRunText(){
        SpannableStringBuilder value=new SpannableStringBuilder(FIRST_RUN_TEXT);int headline=FIRST_RUN_TEXT.indexOf('\n');
        value.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),0,headline,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        value.setSpan(new android.text.style.ForegroundColorSpan(WorkbenchTheme.color(this,INK)),0,headline,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return value;
    }

    /** Cold-start timing: local records are bound to the first screen; no network step precedes it. */
    private void reportLocalScreenDrawn(){
        if(reportedFullyDrawn)return;reportedFullyDrawn=true;
        try{reportFullyDrawn();}catch(RuntimeException unsupported){/* Timing evidence only; never blocks the screen. */}
    }

    private boolean futureScheduleReadPaused() {
        try {
            return Long.parseLong(runtime.repository.uiState("server_retry_until", "0")) > System.currentTimeMillis();
        } catch (NumberFormatException noRetryTime) {
            return false;
        }
    }

    private void refreshFutureDetails(boolean explicit) {
        if (runtime == null || refreshingFutureDetails || displayedState == null) return;
        String missing = FutureTodoSchedule.missingDetails(displayedState);
        if (!explicit && (missing.isEmpty() || missing.equals(attemptedFutureDetails))) return;
        if (!"public".equals(runtime.repository.workspace().optString("mode"))) {
            if (explicit) runtime.requestWebsiteRead();
            return;
        }
        if (futureScheduleReadPaused()) {
            if (explicit) error("服务端要求稍后重试，原排期已保留");
            return;
        }
        attemptedFutureDetails = missing;
        refreshingFutureDetails = true;
        if (futurePanel()) {
            dateButton.setText("正在核对排期…");
            dateButton.setEnabled(false);
        }
        runtime.runOwnedNetworkTask(client -> FutureTodoSchedule.refreshAll(runtime.repository, client), () -> {
            refreshingFutureDetails = false;
            if (!alive) return;
            if (explicit && !FutureTodoSchedule.missingDetails(runtime.repository.snapshot()).isEmpty())
                error("有待办版本尚未同步，请更新网站数据后再核对排期");
            render();
        }, failure -> {
            refreshingFutureDetails = false;
            if (!alive) return;
            if (explicit) error("排期暂未核对：" + safeMessage(failure));
            render();
        });
    }

    private String nudgeSignature = "";

    private void renderRepeatNudges(boolean todayPanel, Map<String, FutureTodoTimes.Group> groups, LocalDate day) {
        List<FutureTodoTimes.Group> nudges = new ArrayList<>();
        List<JSONObject> dueSoon = new ArrayList<>();
        StringBuilder signature = new StringBuilder();
        if (todayPanel) for (FutureTodoTimes.Group group : groups.values()) {
            if (!group.nudge(day)) continue;
            nudges.add(group);
            signature.append(group.key).append(group.signature());
        }
        if (todayPanel) {
            JSONObject entities=displayedState.optJSONObject("entities");
            Iterator<String> keys=entities.keys();
            while (keys.hasNext()) {
                String key=keys.next();
                if (!key.startsWith("unscheduled_todo:")) continue;
                JSONObject detail=FutureTodoSchedule.forDisplay(displayedState,key);
                if (detail==null || detail.optString("due_date").isEmpty()) continue;
                JSONObject row=entities.optJSONObject(key).optJSONObject("local");
                if (row==null || deleted(row) || FutureTodoTimes.completed(row)) continue;
                if (!LocalDate.parse(detail.optString("due_date")).isAfter(day.plusDays(3))) {
                    dueSoon.add(row);
                    signature.append(key).append(detail.optString("due_date")).append(row.optString("text"));
                }
            }
            dueSoon.sort(Comparator.comparing(row -> FutureTodoSchedule.forDisplay(displayedState,
                    row.optString("entity_id")).optString("due_date")));
        }
        String next = signature.toString();
        if (next.equals(nudgeSignature)) return;
        nudgeSignature = next;
        repeatNudges.removeAllViews();
        repeatNudges.setVisibility(nudges.isEmpty() && dueSoon.isEmpty() ? View.GONE : View.VISIBLE);
        for (JSONObject row:dueSoon) {
            String due=FutureTodoSchedule.forDisplay(displayedState,row.optString("entity_id")).optString("due_date");
            Button reminder=button("截止 "+due+" · "+row.optString("text"));
            reminder.setOnClickListener(v->futureActions(row));
            repeatNudges.addView(reminder,new LinearLayout.LayoutParams(-1,-2));
        }
        for (FutureTodoTimes.Group group : nudges) {
            LinearLayout line=new LinearLayout(this);line.setGravity(Gravity.CENTER_VERTICAL);
            Button reminder = button(group.text + " · " + group.span() + "还差 " + group.open.size() + " 次");
            reminder.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            reminder.setOnClickListener(view -> countRepeat(group, day));
            line.addView(reminder,new LinearLayout.LayoutParams(0,-2,1));
            Button plus=button("+1");plus.setContentDescription("完成一次："+group.text);
            plus.setBackground(WorkbenchChrome.capsule(this));plus.setOnClickListener(v->countRepeat(group,day));
            line.addView(plus,new LinearLayout.LayoutParams(dp(56),dp(48)));repeatNudges.addView(line);
        }
    }

    private void countRepeat(FutureTodoTimes.Group group, LocalDate day) {
        String signature = group.signature();
        local(() -> runtime.repository.countFutureTodo(group.key, signature, day));
    }

    private void repeatActions(FutureTodoTimes.Group group) {
        for (JSONObject copy : group.copies) if (copy.optBoolean("pending")) {
            if (copy.optBoolean("conflict")) showConflicts();
            else futureActions(copy);
            return;
        }
        if (group.incomplete) {
            refreshFutureDetails(true);
            return;
        }
        JSONObject lead = group.lead();
        List<String> labels = new ArrayList<>();
        java.util.Collections.addAll(labels, group.interval() + "做几次", "排期详情", "复制内容");
        if (!group.open.isEmpty()) labels.add("移至指定日期");
        if (group.copies.size() == 1) labels.add("设置重复规则");
        new AlertDialog.Builder(this).setTitle(group.text).setItems(labels.toArray(new String[0]), (dialog, index) -> {
            if (index == 0) {
                String[] times = new String[FutureTodoTimes.MAX_TIMES];
                for (int n = 0; n < times.length; n++) times[n] = (n + 1) + " 次";
                LocalDate shownDay = LocalDate.parse(today());
                String signature = group.signature();
                int initial = group.copies.size() <= times.length ? group.copies.size() - 1 : -1;
                new AlertDialog.Builder(this).setTitle(group.interval() + "做几次")
                        .setSingleChoiceItems(times, initial, (choose, selected) -> {
                            choose.dismiss();
                            local(() -> runtime.repository.resizeFutureTodo(group.key, signature, shownDay, selected + 1));
                        }).setNegativeButton("取消", null).show();
            } else if (index == 1) showFutureSchedule(lead);
            else if (index == 2) copy(group.text);
            else if ("移至指定日期".equals(labels.get(index))) chooseFutureDate(lead);
            else chooseFutureRecurrence(lead);
        }).setNegativeButton("关闭", null).show();
    }

    private final class RecordAdapter extends BaseAdapter {
        private List<JSONObject> data=new ArrayList<>();private JSONObject state;private String signature="";
        void submit(List<JSONObject> records,JSONObject snapshot){StringBuilder stamp=new StringBuilder(tab).append(todoPanel).append(date).append(selectedGroup).append(selectedNoteLabel).append(search.getText());for(JSONObject row:records){FutureTodoTimes.Group group=repeatRows.get(row.optString("entity_id"));if(group!=null)stamp.append(group.signature());else if("unscheduled_todo".equals(row.optString("source")))stamp.append(FutureTodoSchedule.forDisplay(snapshot,row.optString("entity_id")));stamp.append('|').append(row.optString("entity_id")).append(':').append(row.optString("updated_at")).append(':').append(row.optLong("version")).append(':').append(row.optBoolean("completed",row.optInt("completed")==1)).append(':').append(row.optString("title").hashCode()).append(':').append(row.optString("text").hashCode()).append(':').append(row.optString("body").hashCode());JSONObject entry=snapshot.optJSONObject("entities").optJSONObject(row.optString("entity_id"));if(entry!=null)stamp.append(entry.optBoolean("dirty")).append(entry.optBoolean("local_only_retained")).append(transitionLabel(entry,snapshot)).append(entry.optString("transition_source"));stamp.append(labelsFor(row.optString("entity_id")));if("todo".equals(row.optString("source")))stamp.append("\u0000").append(TodoRemarkPresentation.display(snapshot,row.optString("entity_id"),row.optString("date")));}String next=stamp.toString();state=snapshot;if(next.equals(signature))return;signature=next;data=records;notifyDataSetChanged();}
        public int getCount(){return data.size();}public JSONObject getItem(int position){return data.get(position);}public long getItemId(int position){return position;}
        public View getView(int position, View recycled, ViewGroup parent) {
            JSONObject item=getItem(position);
            View row=rowView(item,state,recycled);
            if (Build.VERSION.SDK_INT>=28) ((RowHolder)row.getTag()).title.setAccessibilityHeading(false);
            if (futurePanel()) {
                LocalDate now=LocalDate.parse(today());
                int group=FutureTodoSchedule.group(FutureTodoSchedule.forDisplay(state,item.optString("entity_id")),now);
                boolean first=position==0 || group!=FutureTodoSchedule.group(FutureTodoSchedule.forDisplay(state,
                        getItem(position-1).optString("entity_id")),now);
                RowHolder holder=(RowHolder)row.getTag();
                holder.title.setVisibility(first ? View.VISIBLE : View.GONE);
                holder.title.setText(FutureTodoSchedule.GROUP_NAMES[group]);
                if (Build.VERSION.SDK_INT>=28) holder.title.setAccessibilityHeading(first);
            }
            return row;
        }
    }
    private static final class RowHolder {LinearLayout card;Button circle,actions;TextView title,value,detail,labels,remark;}
    private View rowView(JSONObject row, JSONObject state,View recycled) {
        String key = row.optString("entity_id"), source = row.optString("source");
        RowHolder holder;
        if(recycled==null){
            holder=new RowHolder();holder.card=new LinearLayout(this);holder.card.setGravity(Gravity.CENTER_VERTICAL);holder.card.setPadding(dp(19),dp(7),dp(20),dp(7));holder.card.setMinimumHeight(dp(56));holder.card.setBackground(WorkbenchTheme.surface(this,0x99ffffff,16,true));
            holder.circle=button("");holder.circle.setMinWidth(0);holder.circle.setMinimumWidth(0);holder.circle.setPadding(0,0,0,0);LinearLayout.LayoutParams mark=new LinearLayout.LayoutParams(dp(48),dp(48));mark.setMargins(0,0,0,0);holder.card.addView(holder.circle,mark);
            LinearLayout body=new LinearLayout(this);body.setOrientation(LinearLayout.VERTICAL);holder.title=text("",16,INK);holder.title.setTypeface(null,Typeface.BOLD);holder.title.setMaxLines(2);holder.title.setEllipsize(TextUtils.TruncateAt.END);body.addView(holder.title);holder.value=text("",16,INK);holder.value.setMaxLines(5);holder.value.setEllipsize(TextUtils.TruncateAt.END);holder.value.setLineSpacing(dp(3),1);body.addView(holder.value);holder.remark=text("",13,MUTED);holder.remark.setPadding(0,dp(6),0,0);holder.remark.setLineSpacing(dp(3),1);body.addView(holder.remark);holder.labels=text("",12,ACCENT);holder.labels.setPadding(0,dp(6),0,0);holder.labels.setMaxLines(2);holder.labels.setEllipsize(TextUtils.TruncateAt.END);body.addView(holder.labels);holder.detail=text("",12,MUTED);holder.detail.setPadding(0,dp(7),0,0);body.addView(holder.detail);holder.card.addView(body,new LinearLayout.LayoutParams(0,-2,1));holder.actions=button("⋯");holder.actions.setTextSize(24);holder.actions.setBackgroundColor(Color.TRANSPARENT);holder.card.addView(holder.actions,new LinearLayout.LayoutParams(dp(48),dp(48)));holder.card.setTag(holder);recycled=holder.card;
        }else holder=(RowHolder)recycled.getTag();
        boolean future="unscheduled_todo".equals(source);
        FutureTodoTimes.Group group = repeatRows.get(key);
        JSONObject entry = state.optJSONObject("entities").optJSONObject(key);
        boolean pendingFuture=future&&entry!=null&&entry.optJSONObject("pending_transition")!=null;
        LinearLayout card=holder.card;
        boolean dailyRow="todo".equals(source)&&!futurePanel();
        card.setBackground(dailyRow?WorkbenchTheme.todoDivider(this):future?new ColorDrawable(Color.TRANSPARENT):WorkbenchTheme.surface(this,0x99ffffff,16,true));
        card.setPadding(dp(dailyRow?8:16),dp(dailyRow?4:16),dp(16),dp(dailyRow?4:16));holder.circle.setVisibility("todo".equals(source)||future?View.VISIBLE:View.GONE);
        if ("todo".equals(source)||future) {
            boolean complete = row.optBoolean("completed", row.optInt("completed") == 1);
            Button circle=holder.circle;circle.setText("");
            boolean disabled = pendingFuture || pendingRecordWrites.contains(key) || group != null && (group.pending || group.incomplete);
            if (group != null && group.open.isEmpty()) {
                circle.setText("＋");
                circle.setTextSize(20);
                circle.setBackgroundColor(Color.TRANSPARENT);
                circle.setContentDescription("额外完成一次：" + group.text);
            } else {
                circle.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22a44e38),WorkbenchTheme.checkbox(this,complete),null));
                circle.setContentDescription((group != null ? "完成一次：" : future ? "完成并移入今天：" : complete ? "标记未完成：" : "标记完成：") + row.optString("text"));
            }
            circle.setEnabled(!disabled);
            circle.setAlpha(disabled ? 0.45f : 1f);
            LocalDate shownDay = LocalDate.parse(today());
            circle.setOnClickListener(v -> {
                if (group != null) countRepeat(group, shownDay);
                else if (future) submitFutureTransition(row,today(),true);
                else setTodoCompletion(key,!complete);
            });
        }
        String value = group == null ? row.optString("text", row.optString("body", row.optString("summary", row.optString("title")))) : group.text;
        holder.title.setVisibility("memo_note".equals(source)?View.VISIBLE:View.GONE);holder.title.setText(row.optString("title"));
        TextView valueView=holder.value;valueView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,getResources().getDimension(R.dimen.type_body));valueView.setMaxLines(dailyRow?Integer.MAX_VALUE:5);valueView.setIncludeFontPadding(!dailyRow);valueView.setLineSpacing(dp(dailyRow?7:3),1);valueView.setText(value);valueView.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(valueView.getContext(),INK));valueView.setPaintFlags(valueView.getPaintFlags()&~Paint.STRIKE_THRU_TEXT_FLAG);
        holder.actions.setVisibility(dailyRow?View.GONE:View.VISIBLE);
        if(group!=null){holder.circle.setText("+1");holder.circle.setTextSize(14);holder.circle.setBackground(WorkbenchChrome.capsule(this));}
        if (group == null && ("todo".equals(source)||future) && row.optBoolean("completed",row.optInt("completed")==1)) { valueView.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(valueView.getContext(),MUTED)); valueView.setPaintFlags(valueView.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG); }
        if (!key.equals(animateCompletedKey)){valueView.animate().cancel();holder.circle.animate().cancel();valueView.setAlpha(1f);holder.circle.setScaleX(1f);holder.circle.setScaleY(1f);}
        if (key.equals(animateCompletedKey)) {
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                valueView.setAlpha(.55f);
                valueView.animate().alpha(1f).setDuration(180).start();
                holder.circle.setScaleX(.84f); holder.circle.setScaleY(.84f);
                holder.circle.animate().scaleX(1f).scaleY(1f).setDuration(180).start();
            }
        }
        String remark=dailyRow?TodoRemarkPresentation.display(state,key,row.optString("date")):"";
        holder.remark.setText(remark);holder.remark.setVisibility(remark.isEmpty()?View.GONE:View.VISIBLE);
        String detail = pendingFuture?transitionLabel(entry,state):entry!=null&&!entry.optString("transition_source").isEmpty()?"由未来待办安排 · 同步结果待确认":entry!=null&&entry.optBoolean("local_only_retained")?"仅本机 · 原日期保留":entry != null && entry.optBoolean("dirty") ? "已存本机 · 待同步" : "legacy_daily_note".equals(source) ? "历史记录" : "已与工作台同步";
        if (group != null) {
            detail = group.interval() + " " + group.copies.size() + " 次 · " + group.label();
            if (group.pending) detail += " · 排期待确认";
            else if (group.incomplete) detail += " · 排期待核对";
        } else if(future&&!pendingFuture){
            JSONObject schedule=FutureTodoSchedule.forDisplay(state,key);
            // Written on this phone and never sent: it has nothing to read yet, only its own choices (if any).
            if(schedule==null&&entry!=null&&entry.isNull("server"))schedule=new JSONObject();
            String badges=schedule==null?"排期待读取":FutureTodoSchedule.badges(schedule,LocalDate.parse(today()));
            if(!badges.isEmpty())detail+=" · "+badges;
        }
        if("note_entry".equals(source)||"legacy_daily_note".equals(source))detail+=" · "+("work".equals(row.optString("category"))?"工作":"生活");
        holder.detail.setVisibility(dailyRow&&!entry.optBoolean("local_only_retained")&&entry.optString("transition_source").isEmpty()?View.GONE:View.VISIBLE);holder.detail.setText(detail);holder.actions.setContentDescription("记录操作："+value);holder.actions.setOnClickListener(v -> { if (group != null) repeatActions(group); else rowActions(row); });
        holder.labels.setVisibility("note_entry".equals(source)||"legacy_daily_note".equals(source)?View.VISIBLE:View.GONE);
        if("note_entry".equals(source)||"legacy_daily_note".equals(source)){JSONObject info=labelsFor(key);JSONArray values=info.optJSONArray("labels");SpannableStringBuilder chips=new SpannableStringBuilder();if(!info.optBoolean("known"))chips.append("标签待核实");else if(values==null||values.length()==0)chips.append("无标签");else{for(int i=0;i<Math.min(3,values.length());i++){if(i>0)chips.append("  ");int start=chips.length();chips.append(" ").append(values.optString(i)).append(" ");chips.setSpan(new BackgroundColorSpan(WorkbenchTheme.ACCENT_MUTED),start,chips.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);}if(values.length()>3)chips.append(" +").append(String.valueOf(values.length()-3));}if(info.optBoolean("stale"))chips.append(" · 待刷新");holder.labels.setText(chips);holder.labels.setContentDescription(info.optBoolean("known")?"标签："+labelText(values):"标签待核实，未清除原关联");}
        card.setAccessibilityDelegate(dailyRow?new View.AccessibilityDelegate(){
            @Override public void onInitializeAccessibilityNodeInfo(View host,android.view.accessibility.AccessibilityNodeInfo info){
                super.onInitializeAccessibilityNodeInfo(host,info);
                if(!row.optBoolean("completed",row.optInt("completed")==1)) info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(R.id.todo_complete,"完成"));
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(R.id.todo_postpone,"推迟一天"));
                info.addAction(new android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(R.id.todo_delete,"移到回收站"));
            }
            @Override public boolean performAccessibilityAction(View host,int action,Bundle args){
                if(action==R.id.todo_complete){swipeTodo(row,WorkbenchList.Action.COMPLETE);return true;}
                if(action==R.id.todo_postpone || action==R.id.todo_delete){stageTodoAction(row,action==R.id.todo_postpone);return true;}
                return super.performAccessibilityAction(host,action,args);
            }
        }:null);
        holder.actions.setOnTouchListener(null);
        if(dailyRow && !selection.isEmpty()){
            boolean chosen=selection.containsKey(key);
            card.setSelected(chosen);if(chosen)card.setBackgroundColor(getColor(R.color.color_primary_muted));
            holder.circle.setBackground(WorkbenchTheme.checkbox(this,chosen));
            holder.circle.setOnClickListener(v->toggleSelection(row));
            holder.circle.setContentDescription(chosen?"取消选择":"选择");
            holder.actions.setVisibility(View.VISIBLE); holder.actions.setText("☰");
            holder.actions.setContentDescription("拖动排序，仅本机；点按可上下移");
            holder.actions.setOnTouchListener((v,event)->{if(event.getActionMasked()==android.view.MotionEvent.ACTION_DOWN)list.startMoving(v);return false;});
            holder.actions.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("仅本机排序").setItems(new String[]{"上移","下移"},(dialog,i)->{
                int pos=adapter.data.indexOf(row);if(list.reorder.move(pos,pos+(i==0?-1:1))){adapter.notifyDataSetChanged();persistOrder();}
            }).show());
        } else {card.setSelected(false);holder.actions.setText("⋯");}
        card.setOnClickListener(v -> { if(dailyRow && !selection.isEmpty())toggleSelection(row); else if (group != null) repeatActions(group); else if ("todo".equals(source)||future) rowActions(row); else if ("work_reminder".equals(source) || "article".equals(source)) showReadOnly(row); else editRecord(row); });
        card.setOnLongClickListener(v -> { if(dailyRow)toggleSelection(row); else if (group != null) repeatActions(group); else rowActions(row); return true; });return card;
    }

    private static String localRemarkText(JSONObject state,String key,String date) {
        return TodoRemarkPresentation.local(state,key,date);
    }

    /** A repeated tap cannot enqueue the same stale completion state twice. */
    private void setTodoCompletion(String key,boolean complete){setTodoCompletion(key,complete,null);}
    private void setTodoCompletion(String key,boolean complete,Runnable durable){
        if(runtime==null||!pendingRecordWrites.add(key))return;
        if (complete) list.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY);
        adapter.notifyDataSetChanged();
        runtime.local.execute(()->{
            try{runtime.repository.setComplete(key,complete);TodayWidget.refresh(this);main.post(()->{if(alive){pendingRecordWrites.remove(key);if(complete){
                    animateCompletedKey=key;
                    main.postDelayed(()->{if(alive && key.equals(animateCompletedKey)){animateCompletedKey="";render();}},220);
                }
                render();if(durable!=null)durable.run();runtime.requestSync();}});}
            catch(Exception failure){main.post(()->{if(alive){pendingRecordWrites.remove(key);adapter.notifyDataSetChanged();error("未完成保存："+safeMessage(failure));}});}
        });
    }

    private void swipeTodo(JSONObject row,WorkbenchList.Action action) {
        if(action==WorkbenchList.Action.COMPLETE) {
            String key=row.optString("entity_id");
            setTodoCompletion(key,true,()->com.google.android.material.snackbar.Snackbar.make(pageSurface,"已完成",com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                    .setAction("撤销",v->setTodoCompletion(key,false)).show());
        } else if(action!=WorkbenchList.Action.NONE)stageTodoAction(row,action==WorkbenchList.Action.POSTPONE);
    }

    private void stageTodoAction(JSONObject row, boolean postpone) {
        com.google.android.material.snackbar.Snackbar notice = com.google.android.material.snackbar.Snackbar.make(
                pageSurface, postpone ? "即将推迟一天" : "即将移到回收站", com.google.android.material.snackbar.Snackbar.LENGTH_LONG);
        notice.setAction("撤销", ignored -> {});
        notice.addCallback(new com.google.android.material.snackbar.Snackbar.Callback() {
            @Override public void onDismissed(com.google.android.material.snackbar.Snackbar bar, int event) {
                if (event == DISMISS_EVENT_TIMEOUT || event == DISMISS_EVENT_SWIPE || event == DISMISS_EVENT_CONSECUTIVE) {
                    if (alive && !isFinishing()) local(() -> runtime.repository.applyTodoAction(row, postpone));
                }
            }
        });
        notice.show();
    }

    private void rowActions(JSONObject row) {
        String source = row.optString("source"), key = row.optString("entity_id");
        if("unscheduled_todo".equals(source)){futureActions(row);return;}
        boolean todo="todo".equals(source),canEdit=!todo||unsentTodo(key);
        String remarkAction=todo?(localRemarkText(runtime.repository.snapshot(),key,row.optString("date")).isEmpty()?"添加备注":"编辑备注"):"";
        List<String> options=new ArrayList<>();options.add(canEdit?"编辑":"复制并编辑为新待办");if(todo)options.add(remarkAction);if("memo_note".equals(source))options.add("复制到其他分组");options.add("复制内容");if(todo){options.add(row.optBoolean("completed",row.optInt("completed")==1)?"标为未完成":"标为完成");options.add("推迟一天");}options.add("移到回收站");
        new AlertDialog.Builder(this).setTitle("记录操作").setItems(options.toArray(new String[0]),(dialog,index)->{
            String action=options.get(index);
            if(todo&&remarkAction.equals(action)){if(todoRemarkEditor!=null)todoRemarkEditor.open(row);}
            else if("编辑".equals(action))editRecord(row);
            else if("复制并编辑为新待办".equals(action))copyTodoForEditing(row);
            else if("复制到其他分组".equals(action))copyMemoToGroup(row);
            else if("标为完成".equals(action) || "标为未完成".equals(action))setTodoCompletion(key,"标为完成".equals(action));
            else if("推迟一天".equals(action))stageTodoAction(row,true);
            else if(todo && "移到回收站".equals(action))stageTodoAction(row,false);
            else if("复制内容".equals(action))copy(row.optString("text",row.optString("body",row.optString("title"))));
            else new AlertDialog.Builder(this).setTitle("移到回收站？").setMessage("可从“设置 → 回收站”恢复。已开启同步时，删除也会同步到工作台；版本冲突会保留双方内容。").setPositiveButton("移到回收站",(confirm,which)->local(()->runtime.repository.remove(key))).setNegativeButton("取消",null).show();
        }).show();
    }

    private void copyTodoForEditing(JSONObject row) {
        if(runtime==null||saving){error("请等待当前内容保存完成");return;}
        // changeTab persists the current input before restoring the target slot.
        // Never queue the copy over that slot, even if its disk write is pending.
        changeTab("todo");
        slot=slot+":copy-"+UUID.randomUUID();
        String value=row.optString("text");
        setComposer(value);latestDrafts.put(slot,value);
        runtime.queueDraft(slot,value,()->error("复制的草稿尚未保存；原输入草稿仍保留"));
        openQuickCapture(false,null);
        error("原待办和输入草稿均保留，编辑后另存为新待办");
    }

    private static String transitionStatus(JSONObject entry,JSONObject state){
        JSONObject transition=entry==null?null:entry.optJSONObject("pending_transition");if(transition==null)return "";
        JSONArray operations=state.optJSONArray("operations");for(int i=0;operations!=null&&i<operations.length();i++){JSONObject operation=operations.optJSONObject(i);if(operation!=null&&transition.optString("op_id").equals(operation.optString("op_id")))return operation.optString("status");}
        return "unknown";
    }
    private static String transitionLabel(JSONObject entry,JSONObject state){
        JSONObject transition=entry==null?null:entry.optJSONObject("pending_transition");if(transition==null)return "";
        String prefix=("complete_today".equals(transition.optString("action"))?"完成并安排到 ":"安排到 ")+transition.optString("date");
        String status=transitionStatus(entry,state);return prefix+("queued".equals(status)?" · 排期待同步":"conflict".equals(status)?" · 有冲突，本机内容保留":" · 结果待核实");
    }
    private void futureActions(JSONObject row){
        JSONObject state=runtime.repository.snapshot(),entry=state.optJSONObject("entities").optJSONObject(row.optString("entity_id"));
        JSONObject transition=entry==null?null:entry.optJSONObject("pending_transition");
        String[] actions=transition==null?new String[]{"移至指定日期","完成并移入今天","复制内容","移到回收站","排期详情","设置重复规则","设置截止日","清除截止日","设置大概时间"}:new String[]{"查看目标日期","核对排期结果","冲突与保留副本","复制内容"};
        new AlertDialog.Builder(this).setTitle(transition==null?"未来待办操作":transitionLabel(entry,state)).setItems(actions,(dialog,index)->{
            if(transition!=null){
                if(index==0){String targetDate=transition.optString("date");if(validDate(targetDate)){persistPosition();todoPanel="daily";date=targetDate;restoreComposer();search.setText("");render();list.setSelection(0);}}
                else if(index==1){runtime.requestSyncExplicit();error("已请求核对原排期；本机内容和原请求继续保留");}
                else if(index==2)showConflicts();else copy(row.optString("text"));
            }else if(index==0)chooseFutureDate(row);
            else if(index==1)submitFutureTransition(row,today(),true);
            else if(index==4)showFutureSchedule(row);
            else if(index==5)chooseFutureRecurrence(row);
            else if(index==6 || index==7)editDeadline(row, index==7);
            else if(index==8)chooseFuturePeriod(row);
            else if(index==2)copy(row.optString("text"));
            else new AlertDialog.Builder(this).setTitle("移到回收站？").setMessage("未来待办会先在本机保留为软删除，可在回收站恢复；已有同步操作不会被静默丢弃。").setPositiveButton("移到回收站",(selected,which)->local(()->runtime.repository.remove(row.getString("entity_id")))).setNegativeButton("取消",null).show();
        }).show();
    }

    private void editDeadline(JSONObject row, boolean clear) {
        String key = row.optString("entity_id");
        JSONObject state = runtime.repository.snapshot();
        JSONObject detail = FutureTodoSchedule.forDisplay(state, key);
        if (detail == null && runtime.repository.confirmed(key) == null) detail = new JSONObject();
        if (detail == null) { refreshFutureDetails(true); error("请刷新排期后重试"); return; }
        java.util.function.Consumer<String> update = due -> local(() -> runtime.repository.setFutureDueDate(
                key, row.getLong("version"), state.optString("scope_id"), due));
        if (clear) { update.accept(""); return; }
        LocalDate initial = LocalDate.parse(detail.optString("due_date").isEmpty() ? today() : detail.optString("due_date"));
        new android.app.DatePickerDialog(this, (picker, year, month, day) ->
                update.accept(LocalDate.of(year, month + 1, day).toString()), initial.getYear(),
                initial.getMonthValue() - 1, initial.getDayOfMonth()).show();
    }

    /** 本周 / 下周 / 本月 / 下个月 / 不定, as on the website's ▾ panel; the row moves to that group at once. */
    private void chooseFuturePeriod(JSONObject row) {
        String key = row.optString("entity_id");
        JSONObject state = runtime.repository.snapshot();
        JSONObject detail = FutureTodoSchedule.forDisplay(state, key);
        if (detail == null && runtime.repository.confirmed(key) == null) detail = new JSONObject();
        if (detail == null) { refreshFutureDetails(true); error("请刷新排期后重试"); return; }
        String[][] choices = FutureTodoSchedule.periodChoices(detail.optString("recurrence"), LocalDate.parse(today()));
        String[] names = new String[choices.length];
        int current = -1;
        for (int i = 0; i < choices.length; i++) {
            names[i] = choices[i][0];
            if (choices[i][1].equals(detail.optString("period"))) current = i;
        }
        long version = row.optLong("version");
        String scope = state.optString("scope_id");
        new AlertDialog.Builder(this).setTitle("大概什么时候").setSingleChoiceItems(names, current, (dialog, which) -> {
            dialog.dismiss();
            String period = choices[which][1];
            local(() -> runtime.repository.setFuturePeriod(key, version, scope, period));
        }).setNegativeButton("取消", null).show();
    }

    private void chooseFutureRecurrence(JSONObject row) {
        LocalDate day = LocalDate.parse(today());
        String scope = runtime.repository.snapshot().optString("scope_id");
        String[] values = {"week", "month", ""};
        new AlertDialog.Builder(this).setTitle("设置重复规则")
                .setItems(new String[]{"每周重复", "每月重复", "不重复"}, (dialog, which) ->
                        local(() -> runtime.repository.setFutureRecurrence(row.getString("entity_id"),
                                row.optLong("version"), row.optString("text"), scope, values[which], day)))
                .setNegativeButton("取消", null).show();
    }

    private static String futureScheduleSummary(JSONObject schedule) {
        List<String> values = new ArrayList<>();
        String period = schedule.optString("period"), repeat = schedule.optString("recurrence"), due = schedule.optString("due_date");
        if (!period.isEmpty()) values.add(period);
        if ("week".equals(repeat)) values.add("每周重复");
        else if ("month".equals(repeat)) values.add("每月重复");
        if (!due.isEmpty()) values.add("截止 " + due);
        return values.isEmpty() ? "未设排期" : TextUtils.join(" · ", values);
    }

    private static String futureScheduleDetail(JSONObject schedule) {
        if (schedule == null) return "可读取网页版的时间段、重复规则和截止日。";
        String summary = FutureTodoSchedule.describe(schedule, LocalDate.parse(today()));
        String note = schedule.optString("note");
        return note.isEmpty() ? summary : summary + "\n\n" + note;
    }

    private void showFutureSchedule(JSONObject row) {
        String key = row.optString("entity_id");
        JSONObject cached = xyz.haoduoyu.personal.offline.FutureTodoSchedule.cached(runtime.repository.snapshot(), key);
        boolean confirmed = runtime.repository.confirmed(key) != null;
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("排期详情")
                .setMessage(confirmed ? futureScheduleDetail(cached) : "此事项待同步，可先安排具体日期。")
                .setNegativeButton("关闭", null);
        if (confirmed) builder.setPositiveButton("从网页版读取", null);
        AlertDialog dialog = builder.create();
        if (confirmed) dialog.setOnShowListener(ignored -> {
            Button refreshSchedule = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            refreshSchedule.setOnClickListener(view -> {
                if (futureScheduleReadPaused()) {
                    error("服务端要求稍后重试，原排期已保留");
                    return;
                }
                refreshSchedule.setEnabled(false);
                runtime.runOwnedNetworkTask(client -> FutureTodoSchedule.refresh(runtime.repository, client, key), () -> {
                    if (!alive || !dialog.isShowing()) return;
                    dialog.setMessage(futureScheduleDetail(FutureTodoSchedule.cached(runtime.repository.snapshot(), key)));
                    refreshSchedule.setEnabled(true);
                    render();
                }, failure -> {
                    if (!alive || !dialog.isShowing()) return;
                    dialog.setMessage(futureScheduleDetail(FutureTodoSchedule.cached(runtime.repository.snapshot(), key))
                            + "\n\n" + safeMessage(failure));
                    refreshSchedule.setEnabled(true);
                });
            });
        });
        dialog.show();
    }
    private static boolean validDate(String value){try{return value!=null&&value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")&&value.equals(LocalDate.parse(value).toString());}catch(Exception invalid){return false;}}
    private void chooseFutureDate(JSONObject row){
        LocalDate initial=LocalDate.parse(today());new DatePickerDialog(this,(picker,year,month,day)->submitFutureTransition(row,LocalDate.of(year,month+1,day).toString(),false),initial.getYear(),initial.getMonthValue()-1,initial.getDayOfMonth()).show();
    }
    private void submitFutureTransition(JSONObject shown,String targetDate,boolean complete){
        if(runtime==null||!validDate(targetDate))return;
        local(()->{
            synchronized(runtime.repository){
                JSONObject state=runtime.repository.snapshot(),entry=state.optJSONObject("entities").optJSONObject(shown.getString("entity_id"));
                JSONObject current=entry==null?null:entry.optJSONObject("local");
                if(current==null||deleted(current)||entry.optJSONObject("pending_transition")!=null||current.optLong("version")!=shown.optLong("version")||!current.optString("text").equals(shown.optString("text"))||current.optBoolean("completed")!=shown.optBoolean("completed"))
                    throw new IllegalStateException("此项已变化或已有排期，请核对当前记录后再操作；原内容保留");
                if(complete){if(!targetDate.equals(today()))throw new IllegalStateException("北京时间日期已变化，请重新确认完成到今天");runtime.repository.completeFutureTodoToday(shown.getString("entity_id"));}
                else runtime.repository.moveFutureTodo(shown.getString("entity_id"),targetDate);
            }
            error("排期操作已存本机，目标 "+targetDate+"；同步结果确认前会保留待核对状态");
        });
    }

    private boolean unsentTodo(String key){JSONObject state=displayedState==null?runtime.repository.snapshot():displayedState;JSONObject entry=state.optJSONObject("entities").optJSONObject(key);if(entry==null||!entry.isNull("server")||entry.has("transition_source")||entry.has("transition_archive_source"))return false;JSONArray operations=state.optJSONArray("operations");for(int i=0;operations!=null&&i<operations.length();i++){JSONObject op=operations.optJSONObject(i);if(op!=null&&key.equals(op.optString("entity_id"))&&(!op.isNull("wire")||!"queued".equals(op.optString("status"))||"complete".equals(op.optString("action"))))return false;}return true;}

    private void copyMemoToGroup(JSONObject row){
        JSONObject entities=runtime.repository.snapshot().optJSONObject("entities");List<JSONObject> groups=new ArrayList<>();for(Iterator<String> it=entities.keys();it.hasNext();){JSONObject entry=entities.optJSONObject(it.next());JSONObject group=entry==null?null:entry.optJSONObject("local");if(group!=null&&"memo_group".equals(group.optString("source"))&&!deleted(group))groups.add(group);}groups.sort(Comparator.comparing(g->g.optString("title")));if(groups.isEmpty()){error("请先新建一个分组");return;}String[] labels=new String[groups.size()];for(int i=0;i<labels.length;i++)labels[i]=groups.get(i).optString("title");new AlertDialog.Builder(this).setTitle("复制到分组 · 原笔记会保留").setItems(labels,(dialog,index)->local(()->runtime.repository.copyMemoToGroup(row.getString("entity_id"),groups.get(index).getString("source_id")))).setNegativeButton("取消",null).show();
    }

    private final class EditorLabels {
        final String key,draftKey,noteDate;
        final Button control;
        final TextView explanation;
        JSONArray chosen,baseLabels;
        long baseVersion=-1;
        boolean invalid;
        EditorLabels(JSONObject row,String bodySlot,LinearLayout fields){
            key=row.optString("entity_id");draftKey=bodySlot+":labels";noteDate=row.optString("date");
            control=button("标签");control.setContentDescription("编辑标签，保留完整历史关联");control.setMaxLines(2);control.setEllipsize(TextUtils.TruncateAt.END);fields.addView(control,new LinearLayout.LayoutParams(-1,-2));
            explanation=text("",12,MUTED);explanation.setPadding(dp(4),dp(4),dp(4),dp(8));fields.addView(explanation);
            if(hasLabelDraft(draftKey)){
                try{String raw=latestDrafts.containsKey(draftKey)?latestDrafts.get(draftKey):runtime.repository.draft(draftKey);JSONObject envelope=new JSONObject(raw);chosen=copyLabels(envelope.getJSONArray("labels"));baseLabels=copyLabels(envelope.getJSONArray("base_labels"));baseVersion=envelope.getLong("base_version");if(baseVersion<0)throw new IllegalArgumentException("Invalid label draft version");}
                catch(Exception bad){invalid=true;}
            }
            control.setOnClickListener(view->choose());update();
        }
        boolean sameBase(JSONObject info){JSONArray current=info.optJSONArray("labels");return !invalid&&baseLabels!=null&&current!=null&&info.optBoolean("known")&&baseVersion==info.optLong("version",-2)&&baseLabels.toString().equals(copyLabels(current).toString());}
        void update(){
            JSONObject info=labelsFor(key);JSONArray labels=info.optJSONArray("labels");
            control.setText(invalid?"标签草稿待核对 · 重新选择 ▾":chosen!=null?"草稿标签："+labelText(chosen)+" ▾":info.optBoolean("known")?"标签："+labelText(labels)+" ▾":"标签待核实 · 读取完整关联 ▾");
            if(invalid||chosen!=null&&!sameBase(info))explanation.setText("标签草稿与当前完整版本尚未核对。重新选择会从当前关联开始；旧正文和标签草稿继续保留。");
            else if(!info.optBoolean("known")||info.optBoolean("stale"))explanation.setText("可直接保存正文，保留原标签；修改标签前需联网核实完整关联。");
            else explanation.setText("可多选。隐藏的历史标签仍可保留；未确认新的选择时，仅保存正文。");
        }
        void choose(){
            if(editorSaving)return;JSONObject info=labelsFor(key);
            if(!info.optBoolean("known")||info.optBoolean("stale")){
                new AlertDialog.Builder(NativeWorkbenchActivity.this).setTitle("完整标签待核实").setMessage("旧快照不能证明完整多标签。刷新后再修改标签，正文草稿保留；直接保存正文会保留原关联。")
                        .setPositiveButton("读取完整标签",(dialog,which)->refreshLabels(noteDate,key)).setNegativeButton("稍后",null).show();return;
            }
            JSONArray current=copyLabels(info.optJSONArray("labels"));long version=info.optLong("version",-1);
            JSONArray initial=chosen!=null&&sameBase(info)?chosen:current;
            pickLabels("编辑碎碎念 · 多选标签",initial,selection->{
                try{JSONObject envelope=new JSONObject().put("labels",selection).put("base_version",version).put("base_labels",current);chosen=selection;baseLabels=current;baseVersion=version;invalid=false;String raw=envelope.toString();latestDrafts.put(draftKey,raw);runtime.queueDraft(draftKey,raw,()->error("标签草稿未完成落盘，请保留当前页面"));update();}
                catch(Exception bad){error("未完成标签选择，原草稿保留");}
            });
        }
        void putChanges(JSONObject changes,JSONObject current) throws Exception {
            if(invalid)throw new IllegalStateException("标签草稿需先核对并重新选择，原草稿仍保留");
            if(chosen==null)return;
            JSONObject verified=labelRepository.labelsForNote(current,key);
            if(!sameBase(verified))throw new IllegalStateException("标签版本已变化，请核对当前完整关联后重新选择；原草稿保留");
            changes.put("labels",copyLabels(chosen));
        }
    }

    private void editRecord(JSONObject row) {
        if("note_entry".equals(row.optString("source"))||"legacy_daily_note".equals(row.optString("source"))){nativeNotes.open(row);return;}
        String key = row.optString("entity_id"), source = row.optString("source"), draftKey = "edit:"+key;
        boolean memo = "memo_note".equals(source),todo="todo".equals(source);
        LinearLayout fields = new LinearLayout(this); fields.setOrientation(LinearLayout.VERTICAL); fields.setPadding(dp(20),dp(6),dp(20),0);
        EditText title = new EditText(this); title.setSingleLine(true); title.setHint("标题"); title.setText(row.optString("title")); if(memo) fields.addView(title);
        EditText editor = new EditText(this); editor.setMinLines(7); editor.setMaxLines(14); editor.setGravity(Gravity.TOP); editor.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        boolean hasDraft=latestDrafts.containsKey(draftKey)||runtime.repository.containsDraft(draftKey);
        String stored = latestDrafts.containsKey(draftKey)?latestDrafts.get(draftKey):runtime.repository.draft(draftKey);editor.setText(hasDraft?stored:row.optString(memo?"body":"text")); fields.addView(editor);
        editor.addTextChangedListener(new TextWatcher(){
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count){String value=s.toString();latestDrafts.put(draftKey,value);runtime.queueDraft(draftKey,value,()->error("编辑草稿尚未成功落盘"));}
            @Override public void afterTextChanged(Editable editable){}
        });
        if(memo){
            String titleSlot="edit-title:"+key;boolean hasTitleDraft=latestDrafts.containsKey(titleSlot)||runtime.repository.containsDraft(titleSlot);String titleDraft=latestDrafts.containsKey(titleSlot)?latestDrafts.get(titleSlot):runtime.repository.draft(titleSlot);if(hasTitleDraft)title.setText(titleDraft);
            title.addTextChangedListener(new TextWatcher(){
                @Override public void beforeTextChanged(CharSequence s,int start,int count,int after){}
                @Override public void onTextChanged(CharSequence s,int start,int before,int count){String value=s.toString();latestDrafts.put("edit-title:"+key,value);runtime.queueDraft("edit-title:"+key,value,()->error("标题草稿尚未成功落盘"));}
                @Override public void afterTextChanged(Editable editable){}
            });
        }
        title.setTextSize(16);editor.setTextSize(16);
        final EditorLabels labels="note_entry".equals(source)?new EditorLabels(row,draftKey,fields):null;
        if("legacy_daily_note".equals(source)){TextView legacy=text("旧版每日记录保留原分类；多标签用于独立碎碎念，正文仍可编辑。",12,MUTED);fields.addView(legacy);}
        ScrollView editorScroll=new ScrollView(this);editorScroll.addView(fields);editorScroll.setFillViewport(false);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(memo?"编辑备忘录":todo?"编辑本机待办":"编辑碎碎念").setView(editorScroll).setPositiveButton("存本机",null).setNegativeButton("保留草稿",null).create();
        activeEditor=dialog;editingKey=key;editorSaving=false;
        activeLabelRefresh=labels==null?null:labels::update;
        dialog.setOnDismissListener(ignored->{if(activeEditor==dialog){activeEditor=null;editingKey="";editorSaving=false;activeLabelRefresh=null;}});
        dialog.setOnShowListener(ignored->dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String value=editor.getText().toString(),name=title.getText().toString();
            if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65536||todo&&(value.trim().isEmpty()||value.trim().length()>500)||memo&&(name.trim().isEmpty()||name.codePointCount(0,name.length())>120)){error("请核对内容长度：待办 500 字，备忘标题 120 字，正文 64 KiB");return;}
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);dialog.setCancelable(false);editor.setEnabled(false);title.setEnabled(false);
            editorSaving=true;
            runtime.local.execute(()->{try{JSONObject changes=new JSONObject().put(memo?"body":"text",todo?value.trim():value);if(memo)changes.put("title",name.trim());synchronized(runtime.repository){if(labels!=null)labels.putChanges(changes,runtime.repository.snapshot());runtime.repository.editFromDraft(key,changes,draftKey,memo?"edit-title:"+key:null);}main.post(()->{latestDrafts.remove(draftKey);if(changes.has("labels"))latestDrafts.remove(draftKey+":labels");if(memo)latestDrafts.remove("edit-title:"+key);if(alive){dialog.dismiss();render();runtime.requestSync();}});}catch(Exception failure){main.post(()->{if(alive){editorSaving=false;dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);dialog.setCancelable(true);editor.setEnabled(true);title.setEnabled(true);if(labels!=null)labels.update();error("尚未存盘，请保留输入或复制后重试："+safeMessage(failure));}});}});
        }));dialog.show();
    }

    private void showReadOnly(JSONObject row) {
        String value = "article".equals(row.optString("source")) ? row.optString("title")+"\n\n"+row.optString("summary")+"\n\n"+row.optString("notes")+"\n\n"+row.optString("url") : row.optString("summary");
        TextView body = text(value,16,INK); body.setTextIsSelectable(true); body.setPadding(dp(20),dp(14),dp(20),dp(14)); ScrollView scroller=new ScrollView(this);scroller.addView(body);
        new AlertDialog.Builder(this).setTitle("已获取的离线副本").setView(scroller).setPositiveButton("知道了",null).setNeutralButton("复制",(dialog,which)->copy(value)).show();
    }
    private void copy(String value) { ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);if(clipboard!=null)clipboard.setPrimaryClip(ClipData.newPlainText("好多鱼",value));error("已复制"); }

    private void openRequestedNativeSettings(){if(nativeSettingsRequested&&runtime!=null&&alive){nativeSettingsRequested=false;settingsButton.post(()->{if(alive)showMenu(settingsButton);});}}

    private void showMenu(View anchor) {
        if(runtime==null){error("正在读取本机资料，请保留当前输入");return;}
        ensureSettingsSheet();settingsSheet.show();
    }

    private void ensureSettingsSheet(){
        refreshLocalTodoControls(false);
        if(settingsSheet==null||!settingsSheet.isShowing())settingsSheet=new NativeSettingsSheet(this,notesTab(),this::settingsAction);
        settingsSheet.setCompletedMode(localCompletedMode);
    }
    private void settingsAction(int action){
        if(runtime==null)return;
        if(action==NativeSettingsSheet.COMPLETED_MODE){chooseCompletedMode();return;}
        switch(action){
            case 0:runtime.requestSyncExplicit();error("已请求同步；没有网络时仍可继续记录");break;
            case 1:showPublicWorkspace();break;
            case 2:showConflicts();break;
            case 3:showTrash();break;
            case 4:exportBackup();break;
            case NativeSettingsSheet.EXPORT_MODULES:exportBackup(true);break;
            case NativeSettingsSheet.EXPORT_SELECTED_MODULE:startActivity(new Intent(this,xyz.haoduoyu.personal.modules.ModuleBackupExportActivity.class));break;
            case 5:showDrafts();break;
            case 6:showNativeModules();break;
            case 7:showLegacyData();break;
            case 8:new AlertDialog.Builder(this).setTitle("好多鱼 · 个人工作台").setMessage("版本 "+BuildConfig.VERSION_NAME+"\n\n待办和生活／工作碎碎念在本机运行，保存后可断网使用。工作台同步需明确授权。\n\n后台执行时间由 Android 和手机电池策略决定；重新打开会继续处理。内容复盘、AI日报和AI诊断按当前网站模块接入；明确存入本机的完整资料可离线查看，本地定时提醒需主动开启。\n\n卸载或清除数据会删除未同步内容，请先导出本机备份。设置中可选择核心记录备份，或记录与模块资料合并备份；后者包含复盘、AI日报、提醒副本与诊断历史。旧网页、通知设置和已保留的独立副本仍需另行保留，不是整机恢复。"+(BuildConfig.DEBUG?"\n\n这是调试版本。":"")).setPositiveButton("知道了",null).show();break;
            case 9:persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.PublicationExportActivity.class));break;
            case 10:persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.NativeBackupInspectorActivity.class));break;
            case 11:persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.RecoveredTextActivity.class));break;
            case 12:persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.IndependentBackupsActivity.class));break;
            case 13:break; // Hidden compatibility module; no normal entry.
            case 14:if(!"todo".equals(tab))changeTab("todo");changeTodoPanel("future");break;
            case 15:if(!"todo".equals(tab))changeTab("todo");changeTodoPanel("daily");break;
            case 16:showSyncDetails();break;
            case 17:nativeNotes.showHistoryForSelectedDate();break;
            case 18:nativeNotes.showLabels();break;
            case 19:nativeNotes.chooseLabels();break;
            case NativeSettingsSheet.WEBSITE_TODO_FEATURES:persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.TodoFeaturesActivity.class).putExtra(xyz.haoduoyu.personal.modules.TodoFeaturesActivity.EXTRA_DATE,date));break;
            case NativeSettingsSheet.READ_WEBSITE:showWebsiteRead();break;
            default:break;
        }
        // The next open reflects the active core module, including notes-only tools.
        settingsSheet=null;
    }

    private void showNativeModules(){
        String[] labels={"内容复盘","AI 日报","AI诊断","操作日志 · 最近只读摘要"};
        String[] pages={"review","ai-reports","ai-diagnosis"};
        new AlertDialog.Builder(this).setTitle("工作台").setItems(labels,(dialog,which)->{if(which<pages.length)selectNavigation(pages[which]);else{persistPosition();startActivity(new Intent(this,xyz.haoduoyu.personal.modules.AuditActivity.class));}}).setNegativeButton("关闭",null).show();
    }

    private void showLegacyData(){new AlertDialog.Builder(this).setTitle("旧版资料").setMessage("旧版网页和本机恢复入口继续保留。尚未确认同步的旧网页草稿、队列及冲突不会在这里自动清除。\n\n可打开旧入口查看和处理原有内容。").setPositiveButton("打开旧入口",(dialog,which)->{persistPosition();startActivity(new Intent(this,MainActivity.class).putExtra(MainActivity.EXPLICIT_WEB_EXTRA,true));}).setNeutralButton("旧本机恢复",(dialog,which)->startActivity(new Intent(this,LegacyRecoveryActivity.class))).setNegativeButton("关闭",null).show();}

    private void openWebsite(){persistPosition();try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://haoduoyu.xyz/")));}catch(android.content.ActivityNotFoundException missing){error("没有找到可打开网页的浏览器");}}

    private void showTrash(){
        JSONObject state=runtime.repository.snapshot(),entities=state.optJSONObject("entities");List<JSONObject> deletedRows=new ArrayList<>();for(Iterator<String> it=entities.keys();it.hasNext();){JSONObject entry=entities.optJSONObject(it.next()),row=entry==null?null:entry.optJSONObject("local");if(row!=null&&!entry.has("transition_archive_source")&&deleted(row)&&NativeModuleCatalog.visibleTrashSource(row.optString("source"))&&!("unscheduled_todo".equals(row.optString("source"))&&(entry.optJSONObject("pending_transition")!=null||entry.optJSONObject("transition_completed")!=null)))deletedRows.add(row);}if(deletedRows.isEmpty()){new AlertDialog.Builder(this).setTitle("回收站").setMessage("没有已删除记录。").setPositiveButton("关闭",null).show();return;}String[] labels=new String[deletedRows.size()];for(int i=0;i<labels.length;i++)labels[i]=recordLabel(deletedRows.get(i));new AlertDialog.Builder(this).setTitle("回收站 · "+labels.length+" 条").setItems(labels,(dialog,index)->{JSONObject row=deletedRows.get(index);new AlertDialog.Builder(this).setTitle("恢复记录").setMessage(readableRecord(row)+"\n\n恢复会保留原版本检查；未确认的删除或冲突需先处理。").setPositiveButton("恢复",(selected,which)->local(()->runtime.repository.restore(row.getString("entity_id")))).setNeutralButton("复制内容",(selected,which)->copy(readableRecord(row))).setNegativeButton("关闭",null).show();}).setNegativeButton("关闭",null).show();
    }

    private static String recordLabel(JSONObject row){if(row==null)return "保留记录（可从本机备份查看）";String value=row.optString("title",row.optString("text",row.optString("body","无标题记录")));value=value.replace('\n',' ').trim();if(value.isEmpty())value="已删除记录（正文待联网核实）";return value.codePointCount(0,value.length())>50?value.substring(0,value.offsetByCodePoints(0,50))+"…":value;}
    private static String readableRecord(JSONObject row){if(row==null)return "尚未获取该版本的正文";String title=row.optString("title"),body=row.optString("text",row.optString("body",row.optString("summary")));String value=(title.isEmpty()?"":title+"\n\n")+body;return value.isEmpty()?"该副本没有正文，内容仍保留原位置":value;}

    private java.io.File backupExportDirectory(){return new java.io.File(getCacheDir(),"native-backup-copies");}
    private boolean exportSelectionBusy(){return preparingDraftExport||preparingBackupExport||!pendingDraftExport.isEmpty()||!pendingBackupExport.isEmpty();}

    private void exportBackup(){exportBackup(false);}
    private void exportBackup(final boolean includeModules){
        if(runtime==null||exportSelectionBusy()){error("正在准备或保存另一份本机副本，请先完成文件选择");return;}
        if(saving||editorSaving){error("当前内容正在保存，请完成后再冻结主仓库备份");return;}
        persistPosition();
        // Capture visible, not-yet-drained input now. The repository itself is read
        // off-main before SAF; exported_at describes that later freeze, not a global
        // transaction at the button click. This avoids a 32 MiB deep copy on main.
        final Map<String,String> selectedDrafts=new HashMap<>(latestDrafts);
        final String selectedTab=tab,selectedDate=date,selectedPanel=todoPanel,positionKey=scrollKey(),position=String.valueOf(list.getFirstVisiblePosition());
        final java.io.File directory=backupExportDirectory();
        final int preparationGeneration=exportPreparationGeneration;
        preparingBackupExport=true;
        runtime.local.execute(()->{
            try{
                JSONObject frozen=runtime.repository.snapshot();
                JSONObject drafts=frozen.getJSONObject("drafts");
                for(Map.Entry<String,String> item:selectedDrafts.entrySet())drafts.put(item.getKey(),item.getValue());
                frozen.getJSONObject("ui").put("tab",selectedTab).put("date",selectedDate).put("todo_panel",selectedPanel).put(positionKey,position);
                String exportedAt=java.time.Instant.now().toString();
                JSONObject modules=includeModules?moduleBackupSnapshot.call():null;
                String token=xyz.haoduoyu.personal.offline.NativeBackupExportFile.stage(directory,frozen,exportedAt,modules);
                exportCallbacks.post(()->{
                    preparingBackupExport=false;
                    if(!alive||!resumed||isFinishing()||preparationGeneration!=exportPreparationGeneration){
                        xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);
                        exportMessage("页面已变化，主仓库备份导出准备已取消；原数据仍保留，可重新选择导出");return;
                    }
                    pendingBackupExport=token;
                    Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json")
                            .putExtra(Intent.EXTRA_TITLE,(includeModules?"好多鱼-记录与模块资料-":"好多鱼-本机备份-")+today()+".json");
                    try{startActivityForResult(picker,EXPORT_DOCUMENT);}
                    catch(android.content.ActivityNotFoundException missing){pendingBackupExport="";xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);error("没有找到系统文件保存器；原数据仍保留");}
                });
            }catch(Exception failure){
                final String message=failure instanceof xyz.haoduoyu.personal.offline.NativeBackupExportFile.Credentials
                        ?"主仓库备份含异常凭据字段，已拒绝导出；原数据保留，请先核对"
                        :failure instanceof xyz.haoduoyu.personal.offline.NativeBackupExportFile.TooLarge
                        ?"主仓库备份超过 40 MiB 或结构安全上限，未截断或导出；原数据保留"
                        :includeModules?"记录与模块备份未生成：独立资料无法完整核验或超过容量；没有导出部分资料。原数据保留，仍可单独导出核心记录":"主仓库备份未生成或校验未通过；原数据仍保留，未打开目标文件";
                exportCallbacks.post(()->{preparingBackupExport=false;exportMessage(message);});
            }catch(OutOfMemoryError exhausted){
                // No destination has been selected. Release the busy state so core-only backup remains available.
                exportCallbacks.post(()->{preparingBackupExport=false;exportMessage("本机备份准备内存不足，未打开目标文件、未导出部分资料；原数据保留，可单独导出核心记录");});
            }
        });
    }
    @SuppressWarnings("deprecation") @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request==EXPORT_DRAFT_DOCUMENT)completeDraftExport(result,data);
        else if(request==EXPORT_DOCUMENT)completeBackupExport(result,data);
    }
    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == NativeVoiceInput.PERMISSION) {
            if (startQuickVoiceWhenGranted) {
                startQuickVoiceWhenGranted=false;
                if (grants.length>0 && grants[0]==android.content.pm.PackageManager.PERMISSION_GRANTED
                        && quickCapture!=null && quickCapture.dialog.isShowing()) {
                    quickCapture.record(true);
                    return;
                }
            }
            error(grants.length > 0 && grants[0] == android.content.pm.PackageManager.PERMISSION_GRANTED
                    ? "麦克风权限已开启，点语音即可开始" : "未获得麦克风权限，可以继续打字");
        }
    }

    private void completeBackupExport(int result,Intent data){
        final String token=pendingBackupExport;pendingBackupExport="";
        final java.io.File directory=backupExportDirectory();
        if(token.isEmpty()){if(result==RESULT_OK)error("备份请求已失效，未写入目标；请重新冻结主仓库副本");return;}
        if(result!=RESULT_OK||data==null||data.getData()==null){xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);error("主仓库备份导出已取消；原数据仍保留");return;}
        final Uri destination=data.getData();
        if(!"content".equalsIgnoreCase(destination.getScheme())||destination.getAuthority()==null||destination.getAuthority().isEmpty()){
            xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);error("请使用系统文件保存器选择位置；原数据仍保留");return;
        }
        final android.content.ContentResolver resolver=getApplicationContext().getContentResolver();
        final ExecutorService job=Executors.newSingleThreadExecutor();
        synchronized(activeExportJobs){
            // A recreated stale callback must not start a second write or retry an unknown one.
            if(activeExportJobs.contains(token)||exportResults().contains(token)){job.shutdown();error("该备份导出已处理或结果未确认，未重复写入；请核对目标文件");return;}
            if(!exportResults().edit().putString(token,"working-backup").commit()){
                job.shutdown();xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);error("无法保存导出状态，未写入目标；原数据仍保留");return;
            }
            activeExportJobs.add(token);
        }
        job.execute(()->{
            String message;
            try{
                byte[] bytes=xyz.haoduoyu.personal.offline.NativeBackupExportFile.read(directory,token);
                // Consume the temporary selection before target I/O. A stale saved Bundle
                // cannot replay this write, including after an uncertain process outcome.
                xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);
                try(java.io.OutputStream output=resolver.openOutputStream(destination,"wt")){
                    if(output==null)throw new java.io.IOException("目标无法打开");output.write(bytes);output.flush();
                }
                message="选定本机备份已导出；是否含独立模块请查看文件检查摘要。不是全 App 备份，未恢复或上传，原数据保留";
            }catch(Exception failure){message="备份导出未完成，目标文件可能不完整；原数据仍保留，请核对后重新选择导出";}
            finally{xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(directory,token);job.shutdown();}
            finishExport(token,message);
        });
    }
    private String syncDetailText="";
    private void updateWebsiteConnectionEntry() {
        boolean reading=runtime.websiteReadRunning(), visible=reading||!hasWebsiteReadReceipt();
        status.setMaxLines(getResources().getConfiguration().fontScale>=1.5f?2:1);status.setEllipsize(TextUtils.TruncateAt.END);status.setVisibility(View.VISIBLE);
        status.setMinHeight(dp(48));
        JSONObject state = displayedState;
        JSONArray operations = state == null ? null : state.optJSONArray("operations");
        boolean conflict = false;
        for (int i=0; operations!=null && i<operations.length(); i++)
            if ("conflict".equals(operations.optJSONObject(i).optString("status"))) conflict=true;
        JSONObject sync = state == null ? null : state.optJSONObject("status");
        String code = sync == null ? "" : sync.optString("code");
        android.net.ConnectivityManager connectivity=getSystemService(android.net.ConnectivityManager.class);
        boolean connected=connectivity!=null && connectivity.getActiveNetwork()!=null;
        int pending = operations == null ? 0 : operations.length();
        JSONObject workspace = runtime.repository.workspace();
        boolean uploadAllowed = workspace.optBoolean("upload_consented");
        String summary = conflict ? "同步冲突" : reading || runtime.isSyncRunning() ? "同步中" :
                !connected ? "离线" : !uploadAllowed ? "本机已保存" : pending > 0 ? "等待同步" : code.startsWith("synced") ? "已同步" : "本机记录";
        String pendingText = pending == 0 ? "" : " · " + pending + " 项待处理";
        String paused = workspace.has("paused_at") && !uploadAllowed ? " · 上传已暂停" : "";
        String detail=summary+paused+pendingText;
        int tint=conflict?getColor(R.color.color_danger):!connected||pending>0?getColor(R.color.color_warning):MUTED;
        WorkbenchChrome.iconButton((Button)status,conflict?"conflict":!connected?"offline":pending>0?"clock":"sync",detail,tint);
        final boolean needsResolution=conflict;
        status.setOnClickListener(v->{
            LinearLayout panel=WorkbenchChrome.panel(this,"同步状态");
            panel.addView(text(detail,16,INK));
            TextView explanation=text(syncDetailText,14,MUTED);explanation.setPadding(0,dp(8),0,dp(16));panel.addView(explanation);
            Button action=button(needsResolution?"处理冲突":"从网页版读取数据");action.setTag("sync_status_action");
            action.setOnClickListener(click->{statusSheet.dismiss();if(needsResolution)showConflicts();else showWebsiteRead();});panel.addView(action);
            Button details=button("同步详情");details.setOnClickListener(click->{statusSheet.dismiss();showSyncDetails();});panel.addView(details);
            statusSheet=WorkbenchChrome.sheet(this,panel,"同步状态");statusSheet.show();
        });
    }

    private void showWebsiteRead() {
        if(runtime==null){error("正在读取本机资料，请稍后再试");return;}
        if(websiteReadDialog!=null&&websiteReadDialog.isShowing()){refreshWebsiteReadDialog();return;}
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("从网页版读取数据")
                .setMessage(websiteReadMessage()).setPositiveButton("开始读取",null)
                .setNeutralButton("取消读取",null).setNegativeButton("关闭",null).create();
        websiteReadDialog=dialog;
        dialog.setOnShowListener(selected->{
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->{if(runtime.repository.workspace().length()==0&&nativeNotes!=null&&!nativeNotes.prepareInitialWebsiteRead())return;runtime.requestWebsiteRead(date);refreshWebsiteReadDialog();});
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view->{runtime.cancelWebsiteRead();dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);});
            refreshWebsiteReadDialog();
        });
        dialog.setOnDismissListener(selected->{if(websiteReadDialog==dialog)websiteReadDialog=null;});dialog.show();
    }

    private String websiteReadMessage() {
        JSONObject state=runtime.repository.websiteReadState(),receipt=state.optJSONObject("last_success");
        JSONObject window=state.optJSONObject("last_window");
        if(window!=null)receipt=window;
        String message="来源：https://haoduoyu.xyz\n网站现有公开工作台。只读核验近期 60 天和全局资料，在历史日期可读取所选当天。读取不会上传本机内容或改变上传授权。\n"
                +state.optString("message","尚未读取网页版资料。")
                +"\n\n会保留当前日期、本机修改、草稿和冲突。";
        if(receipt!=null){
            boolean covered=window==null||date.compareTo(window.optString("from"))>=0&&date.compareTo(window.optString("to"))<=0;
            JSONObject counts=receipt.optJSONObject("date_counts");
            message+="\n\n当前日期 "+date+"："+(covered&&counts!=null?counts.optInt(date,0)+" 条有效记录":"未在本次核验范围内")
                +"\n上次核验："+receipt.optInt("record_count")+" 条"
                +(window==null?"，覆盖 "+receipt.optInt("date_count")+" 个日期":"，"+window.optString("from")+" 至 "+window.optString("to"))
                +"\n读取时间："+receipt.optString("read_at")
                +"\n范围："+receipt.optString("scope_id")+"\n清单："+receipt.optString("manifest_hash");
        }
        return message;
    }

    private boolean hasWebsiteReadReceipt() {
        return runtime.repository.hasVerifiedWebsiteRead() || runtime.repository.websiteReadState().has("last_window");
    }

    private void refreshWebsiteReadDialog() {
        if(websiteReadDialog==null||!websiteReadDialog.isShowing()||runtime==null)return;
        websiteReadDialog.setMessage(websiteReadMessage());boolean reading=runtime.websiteReadRunning();
        Button read=websiteReadDialog.getButton(AlertDialog.BUTTON_POSITIVE);
        read.setText(reading?"正在读取…":hasWebsiteReadReceipt()?"更新网页版资料":"开始／重试读取");read.setEnabled(!reading);
        websiteReadDialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(reading);
    }

    private void showSyncDetails() { if(runtime==null)return;new AlertDialog.Builder(this).setTitle("本机与同步状态").setMessage(syncDetailText+"\n\n主仓库备份包括记录、草稿、冲突、操作队列、工作台授权元数据、同步暂存、标签与模板；不含独立模块缓存、通知、独立恢复草稿／正文副本／整份备份副本文件及登录会话。不是全 App 可恢复备份，v1 无来源认证，不能据此认定可安全回导。\n\n未发送操作和冲突副本会保留到重启后。网站无需账号。同步使用网站现有公开接口；上传需先允许当前公开目标。权限、身份或目标变化时暂停，保留本机内容，不切换工作台重放。").setPositiveButton("请求同步",(dialog,which)->runtime.requestSyncExplicit()).setNegativeButton("关闭",null).show(); }

    private void showPublicWorkspace() {
        if (runtime == null) return;
        JSONObject target = runtime.repository.workspace();
        if (!"public".equals(target.optString("mode"))) {
            new AlertDialog.Builder(this).setTitle("核实公开工作台")
                    .setMessage("网站无需注册或登录。联网后会核实 https://haoduoyu.xyz 当前公开工作台，并先下载已有记录。\n\n本机记录和草稿已保留；未核实目标或尚未同意公开上传时，不会发送本机队列。若检测到旧的其他身份或目标变更，会暂停以保护数据。")
                    .setPositiveButton("联网核实", (dialog, which) -> runtime.requestSyncExplicit())
                    .setNegativeButton("关闭", null).show();
            return;
        }
        String origin = target.optString("origin"), scope = target.optString("scope_id");
        boolean allowed = target.optBoolean("upload_consented");
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("连接公开工作台")
                .setMessage("同步目标：" + origin + "\n\n这是原网站现有的公开工作台，无需账号。允许后，本机待办、备忘录、生活和工作碎碎念及后续修改、删除会同步到该网站，可被拥有网站公开访问权限的人看到。\n\n授权只对当前核实的工作台有效；目标或身份变更会暂停，不会自动改投另一工作台。" +
                        (allowed ? "\n\n已允许公开同步。可以暂停后续上传；已发送的请求仍会核对结果，本机内容、原队列和冲突都会保留。" : "\n\n暂不上传时仍可下载已有记录，本机内容继续保留。"));
        if (allowed) dialog.setPositiveButton("立即同步", (selected, which) -> runtime.requestSyncExplicit());
        else dialog.setPositiveButton("允许公开同步", (selected, which) ->
                local(() -> runtime.repository.consentPublicUpload(origin, scope)));
        if(allowed)dialog.setNeutralButton("暂停上传",(selected,which)->local(()->runtime.repository.pausePublicUpload()));
        dialog.setNegativeButton(allowed ? "关闭" : "暂不上传", null).show();
    }

    private void showConflicts() {
        JSONObject state=runtime.repository.snapshot();JSONArray operations=state.optJSONArray("operations"),archive=state.optJSONArray("conflicts");
        List<JSONObject> active=new ArrayList<>();if(operations!=null)for(int i=0;i<operations.length();i++){JSONObject op=operations.optJSONObject(i);if(op!=null&&"conflict".equals(op.optString("status")))active.add(op);}
        if(!active.isEmpty()){
            String[] labels=new String[active.size()];for(int i=0;i<labels.length;i++){JSONObject entry=state.optJSONObject("entities").optJSONObject(active.get(i).optString("entity_id"));labels[i]=recordLabel(entry==null?active.get(i).optJSONObject("payload"):entry.optJSONObject("local"));}
            new AlertDialog.Builder(this).setTitle(active.size()+" 项需要处理").setItems(labels,(dialog,index)->showConflict(active.get(index),state)).setNeutralButton("查看保留副本",(dialog,which)->showConflictArchive(archive)).setNegativeButton("稍后处理",null).show();return;
        }
        showConflictArchive(archive);
    }

    private void showConflict(JSONObject op,JSONObject state){
        String id=op.optString("op_id"),key=op.optString("entity_id");JSONObject entry=state.optJSONObject("entities").optJSONObject(key);JSONObject payload=entry==null?op.optJSONObject("payload"):entry.optJSONObject("local");JSONArray archive=state.optJSONArray("conflicts");JSONObject conflict=null;if(archive!=null)for(int i=archive.length()-1;i>=0;i--){JSONObject candidate=archive.optJSONObject(i);if(candidate!=null&&key.equals(candidate.optString("entity_id"))&&!candidate.optBoolean("resolved")){conflict=candidate;break;}}
        JSONObject remote=conflict==null?null:conflict.optJSONObject("remote");String reason=conflict==null?"版本已变化":conflict.optString("reason","版本已变化");boolean oldDateNote=reason.contains("NOTES_TODAY_ONLY")&&remote==null&&payload!=null&&"note_entry".equals(payload.optString("source"))&&!today().equals(payload.optString("date"))&&(entry==null||entry.isNull("server"));
        JSONObject transition=entry==null?null:entry.optJSONObject("pending_transition");boolean futureTransition=transition!=null&&payload!=null&&"unscheduled_todo".equals(payload.optString("source"));
        String message=conflictLabels(conflict,payload);
        if(oldDateNote)message+="\n工作台仅接收当天新增，原日期记录会保留。";
        JSONObject schedule=entry==null?null:entry.optJSONObject("future_schedule_pending");
        if (schedule != null) message += "\n\n本机排期：" + futureScheduleSummary(schedule);
        if(futureTransition){JSONObject target=state.optJSONObject("entities").optJSONObject(transition.optString("target_key"));message+="\n\n本机目标日期："+transition.optString("date")+"\n"+readableRecord(target==null?null:target.optJSONObject("local"));JSONObject serverTarget=conflict==null?null:conflict.optJSONObject("transition_remote_target");if(serverTarget!=null)message+="\n\n工作台目标日期内容\n"+readableRecord(serverTarget);message+="\n\n处理将一并保留源记录、目标记录及目标后续本机操作的副本，不会把未知排期当作成功。";}
        LinearLayout choices=WorkbenchChrome.panel(this,"处理同步冲突");
        TextView why=text(reason,14,MUTED);why.setPadding(0,0,0,dp(8));choices.addView(why);
        Button phone=versionCard(choices,"这台手机","phone",payload,readableRecord(payload));
        Button web=versionCard(choices,"网站","web",remote,remote!=null&&deleted(remote)?"工作台已删除该记录":readableRecord(remote));
        if(!message.trim().isEmpty())choices.addView(text(message.trim(),14,MUTED));
        Button confirm=button("确认选择");WorkbenchChrome.primary(confirm);confirm.setEnabled(false);confirm.setAlpha(.5f);choices.addView(confirm);
        Button later=button("稍后处理");choices.addView(later);
        conflictSheet=WorkbenchChrome.sheet(this,choices,"处理同步冲突");
        com.google.android.material.bottomsheet.BottomSheetDialog dialog=conflictSheet;
        View.OnClickListener choose=view->{
            for(Button card:new Button[]{phone,web}){
                boolean active=card==view;card.setSelected(active);
                GradientDrawable surface=WorkbenchTheme.surface(this,active?WorkbenchTheme.ACCENT_MUTED:WorkbenchTheme.SURFACE,16,true);
                if(active)surface.setStroke(dp(2),getColor(R.color.color_primary));card.setBackground(surface);
            }
            confirm.setEnabled(true);confirm.setAlpha(1f);
            confirm.setText(view==web?"采用网站内容并保留本机副本":oldDateNote?"复制为今天":futureTransition?"另建未来事项并留副本":"保留本机内容为新记录");
        };
        phone.setOnClickListener(choose);web.setOnClickListener(choose);
        confirm.setOnClickListener(v->{dialog.dismiss();local(()->{if(web.isSelected())runtime.repository.resolveUsingServer(id);else if(oldDateNote)runtime.repository.copyNoteToToday(id);else runtime.repository.resolveWithCopy(id);});});
        later.setOnClickListener(v->dialog.dismiss());dialog.show();
    }

    private Button versionCard(LinearLayout panel,String label,String icon,JSONObject data,String content){
        String stamp=data==null?"":data.optString("updated_at",data.optString("created_at"));
        try{stamp=java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm").withZone(ZoneId.of("Asia/Shanghai")).format(java.time.Instant.parse(stamp));}catch(Exception ignored){}
        android.text.SpannableStringBuilder words=new android.text.SpannableStringBuilder(label).append("  ").append(stamp.isEmpty()?"时间未知":stamp).append("\n").append(content);
        words.setSpan(new android.text.style.StyleSpan(Typeface.BOLD),0,label.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        Button card=button("");card.setTag(icon);card.setText(words);card.setTextSize(16);card.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        card.setCompoundDrawables(WorkbenchTheme.icon(this,icon,MUTED),null,null,null);card.setCompoundDrawablePadding(dp(16));card.setPadding(dp(16),dp(16),dp(16),dp(16));
        card.setBackground(WorkbenchTheme.surface(this,WorkbenchTheme.SURFACE,16,true));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.bottomMargin=dp(8);panel.addView(card,lp);
        return card;
    }

    private static String conflictLabels(JSONObject conflict,JSONObject local){
        if(local==null||!"note_entry".equals(local.optString("source")))return "";
        JSONObject operation=conflict==null?null:conflict.optJSONObject("operation"),pending=operation==null?null:operation.optJSONObject("payload");
        JSONArray selected=pending==null?null:pending.optJSONArray("labels");
        String result="\n\n"+(selected==null?"本机未提交标签替换；原关联保留":"本机标签选择："+labelText(selected));
        JSONObject raw=conflict==null?null:conflict.optJSONObject("labels_remote");JSONArray remote=raw==null?null:raw.optJSONArray("labels");
        return result+"\n"+(conflict!=null&&conflict.optBoolean("labels_remote_verified")&&remote!=null?"线上标签："+labelText(remote):"线上标签尚未核实；未按空标签处理");
    }

    private void showConflictArchive(JSONArray archive){
        if(archive==null||archive.length()==0){new AlertDialog.Builder(this).setTitle("保留副本").setMessage("暂时没有冲突保留副本。").setPositiveButton("关闭",null).show();return;}
        String[] labels=new String[archive.length()];
        for(int i=0;i<labels.length;i++){JSONObject item=archive.optJSONObject(i);labels[i]="第 "+(i+1)+" 份 · "+(item!=null&&item.optBoolean("resolved")?"已处理 · ":"待处理 · ")+(item==null?"保留记录":recordLabel(item.optJSONObject("local")));}
        new AlertDialog.Builder(this).setTitle("保留副本 · "+labels.length+" 项").setItems(labels,(dialog,index)->{
            JSONObject item=archive.optJSONObject(index);
            String body=item==null?"原副本仍保留在备份中":item.optString("reason","保留的原版本")+"\n\n本机内容\n"+readableRecord(item.optJSONObject("local"))+"\n\n工作台内容\n"+readableRecord(item.optJSONObject("remote"));
            if(item!=null)body+=conflictLabels(item,item.optJSONObject("local"));
            if (item != null && item.optJSONObject("local_schedule") != null)
                body += "\n\n保留的本机排期：" + futureScheduleSummary(item.optJSONObject("local_schedule"));
            if(item!=null&&item.optJSONObject("transition_target_local")!=null){body+="\n\n排期目标本机副本\n"+readableRecord(item.optJSONObject("transition_target_local"));JSONArray kept=item.optJSONArray("transition_target_operations");if(kept!=null)body+="\n后续本机操作已保留 "+kept.length()+" 项。";}
            final String retained=body;TextView value=text(retained,16,INK);value.setTextIsSelectable(true);value.setPadding(dp(20),dp(12),dp(20),dp(12));ScrollView holder=new ScrollView(this);holder.addView(value);
            new AlertDialog.Builder(this).setTitle("第 "+(index+1)+" 份 · 保留的原文").setView(holder)
                    .setPositiveButton("复制原文",(selected,which)->copy(retained))
                    .setNeutralButton("导出这份",(selected,which)->chooseRetainedCopyExport(archive,index))
                    .setNegativeButton("关闭",null).show();
        }).setNegativeButton("关闭",null).show();
    }

    private void chooseRetainedCopyExport(JSONArray archive,int index){
        new AlertDialog.Builder(this).setTitle("导出第 "+(index+1)+" 份保留副本")
                .setItems(new String[]{"JSON · 完整单份原值与保留历史","TXT · 可读摘要与完整 JSON 原值"},(dialog,format)->beginRetainedCopyExport(archive,index,format==0))
                .setNegativeButton("取消",null).show();
    }

    private void beginRetainedCopyExport(JSONArray archive,int index,boolean json){
        // This is the detached archive the user saw, not a new repository snapshot.
        // at() freezes only its chosen slot; validation/4 MiB serialization stays off main.
        stageLocalCopyExport(json,"好多鱼-单份保留副本-"+today(),"保留副本",()->{
            xyz.haoduoyu.personal.offline.RetainedCopyExport.Copy copy=xyz.haoduoyu.personal.offline.RetainedCopyExport.at(new JSONObject().put("conflicts",archive),index);
            String timestamp=java.time.Instant.now().toString();
            return json?xyz.haoduoyu.personal.offline.RetainedCopyExport.json(copy,timestamp):xyz.haoduoyu.personal.offline.RetainedCopyExport.text(copy,timestamp);
        });
    }

    private void exportNoteDraft(String slot){
        if(runtime==null)return;persistPosition();
        try{JSONArray drafts=xyz.haoduoyu.personal.offline.LocalDraftExport.list(runtime.repository.snapshot());for(int i=0;i<drafts.length();i++){JSONObject draft=drafts.getJSONObject(i);if(slot.equals(draft.optString("id"))){chooseDraftExport(draft);return;}}error("原有草稿暂未打开，原文仍保留");}
        catch(Exception failure){error("原有草稿暂未打开，原文仍保留");}
    }
    private void showDrafts(){
        if(runtime==null)return;
        persistPosition();
        try {
            JSONObject snapshot=runtime.repository.snapshot(),drafts=snapshot.getJSONObject("drafts");
            // Include the latest visible input even if its queued disk write is still pending.
            for(Map.Entry<String,String> item:latestDrafts.entrySet())drafts.put(item.getKey(),item.getValue());
            if(nativeNotes!=null)nativeNotes.overlayDrafts(snapshot);
            JSONArray choices=xyz.haoduoyu.personal.offline.LocalDraftExport.list(snapshot);
            if(choices.length()==0){new AlertDialog.Builder(this).setTitle("本机草稿").setMessage("没有尚未提交的草稿。已保存的记录、待同步操作与冲突不属于此列表。").setPositiveButton("关闭",null).show();return;}
            String[] labels=new String[choices.length()];for(int i=0;i<labels.length;i++)labels[i]=choices.getJSONObject(i).getString("label");
            new AlertDialog.Builder(this).setTitle("本机草稿 · "+labels.length+" 份").setItems(labels,(dialog,index)->{
                try{showDraftCopy(choices.getJSONObject(index));}catch(Exception failure){error("草稿暂未打开，原内容仍保留");}
            }).setNegativeButton("关闭",null).show();
        }catch(Exception failure){error("草稿暂未读取，原内容仍保留");}
    }

    private void showDraftCopy(JSONObject draft) throws Exception {
        String value=xyz.haoduoyu.personal.offline.LocalDraftExport.text(draft);
        TextView view=text(value,16,INK);view.setTextIsSelectable(true);view.setPadding(dp(20),dp(12),dp(20),dp(12));
        ScrollView holder=new ScrollView(this);holder.addView(view);
        new AlertDialog.Builder(this).setTitle("草稿副本 · 仅本机").setView(holder)
                .setPositiveButton("复制",(selected,which)->copy(value))
                .setNeutralButton("导出",(selected,which)->chooseDraftExport(draft))
                .setNegativeButton("关闭",null).show();
    }

    private void chooseDraftExport(JSONObject draft){
        new AlertDialog.Builder(this).setTitle("导出这份草稿副本")
                .setItems(new String[]{"JSON · 保留正文、标题与标签原始槽","TXT · 可读原文与草稿信息"},(dialog,index)->beginDraftExport(draft,index==0))
                .setNegativeButton("取消",null).show();
    }

    private java.io.File draftExportDirectory(){return new java.io.File(getCacheDir(),"draft-export-copies");}

    private void beginDraftExport(JSONObject draft,boolean json){
        stageLocalCopyExport(json,"好多鱼-单份草稿-"+today(),"草稿",()->json?xyz.haoduoyu.personal.offline.LocalDraftExport.json(draft,java.time.Instant.now().toString()):xyz.haoduoyu.personal.offline.LocalDraftExport.text(draft));
    }

    private void stageLocalCopyExport(boolean json,String baseName,String kind,java.util.concurrent.Callable<String> content){
        if(runtime==null||exportSelectionBusy()){error("正在准备或保存另一份本机副本，请先完成文件选择");return;}
        final String mime=json?"application/json":"text/plain",filename=baseName+(json?".json":".txt");
        final java.io.File directory=draftExportDirectory();final int preparationGeneration=exportPreparationGeneration;preparingDraftExport=true;
        runtime.local.execute(()->{
            try{
                String payload=content.call();
                String token=xyz.haoduoyu.personal.offline.DraftExportFile.stage(directory,mime,filename,payload);
                exportCallbacks.post(()->{
                    preparingDraftExport=false;
                    // A pause invalidates preparation even if the user resumes before it finishes.
                    if(!alive||!resumed||isFinishing()||preparationGeneration!=exportPreparationGeneration){xyz.haoduoyu.personal.offline.DraftExportFile.discard(directory,token);exportMessage("页面已变化，"+kind+"导出准备已取消；原内容仍保留，可重新选择导出");return;}
                    pendingDraftExport=token;
                    Intent picker=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE,filename);
                    try{startActivityForResult(picker,EXPORT_DRAFT_DOCUMENT);}
                    catch(android.content.ActivityNotFoundException missing){pendingDraftExport="";xyz.haoduoyu.personal.offline.DraftExportFile.discard(directory,token);error("没有找到系统文件保存器，原"+kind+"仍保留");}
                });
            }catch(Exception failure){
                // Do not display exception values: a malformed archive may contain credentials.
                exportCallbacks.post(()->{preparingDraftExport=false;exportMessage("导出副本暂未生成或保存，请核对所选内容的格式与大小；原"+kind+"仍保留");});
            }
        });
    }

    private void completeDraftExport(int result,Intent data){
        final String token=pendingDraftExport;pendingDraftExport="";
        final java.io.File directory=draftExportDirectory();
        if(token.isEmpty()){if(result==RESULT_OK)error("导出请求已失效，请重新选择本机副本；原内容仍保留");return;}
        final Uri destination=result==RESULT_OK&&data!=null?data.getData():null;
        synchronized(activeExportJobs){
            SharedPreferences receipts=exportResults();
            if(activeExportJobs.contains(token)||receipts.contains(token)){
                error("该导出已处理或结果未确认，未重复写入；请核对目标文件");
                return;
            }
            if(destination==null){DraftExportFile.discard(directory,token);return;}
            if(!"content".equalsIgnoreCase(destination.getScheme())){
                DraftExportFile.discard(directory,token);
                error("请使用系统文件保存器选择位置；原本机内容仍保留");
                return;
            }
            if(!receipts.edit().putString(token,"working-copy").commit()){
                DraftExportFile.discard(directory,token);
                error("无法保存导出状态，未写入目标；原本机内容仍保留，请重新选择导出");
                return;
            }
            activeExportJobs.add(token);
        }
        final android.content.ContentResolver resolver=getApplicationContext().getContentResolver();
        // This short-lived file job survives Activity recreation and never opens the repository.
        final ExecutorService job=Executors.newSingleThreadExecutor();
        job.execute(()->{
            boolean consumed=false;
            String message;
            try{
                JSONObject staged;
                try{
                    staged=DraftExportFile.read(directory,token);
                }finally{
                    // A previously saved picker token must be unable to reopen the destination.
                    DraftExportFile.discardChecked(directory,token);
                    consumed=true;
                }
                byte[] bytes=staged.getString("content").getBytes(java.nio.charset.StandardCharsets.UTF_8);
                boolean retained=staged.getString("filename").startsWith("好多鱼-单份保留副本-");
                try(java.io.OutputStream output=resolver.openOutputStream(destination,"wt")){
                    if(output==null)throw new java.io.IOException("无法打开选中的文件");output.write(bytes);output.flush();
                }
                message=retained?"选定保留副本已导出；原副本和操作状态未改变":"选定草稿副本已导出；本机原稿未改变";
            }catch(Exception failure){message="导出未完成，目标文件可能不完整；原本机内容仍保留，请重新选择文件导出";}
            finally{job.shutdown();}
            if(consumed){finishExport(token,message);}
            else{
                // Keep the receipt until the staged file can be removed.
                synchronized(activeExportJobs){activeExportJobs.remove(token);}
                exportMessage("无法清理临时副本，未写入目标；原本机内容仍保留，请重新选择导出");
            }
        });
    }

    private android.content.SharedPreferences exportResults(){return getApplicationContext().getSharedPreferences("draft-export-results",MODE_PRIVATE);}
    private void exportMessage(String message){finishExport(UUID.randomUUID().toString(),message);}
    private void finishExport(String token,String message){
        synchronized(activeExportJobs){exportResults().edit().putString(token,message).commit();activeExportJobs.remove(token);}
        exportCallbacks.post(this::displayExportResults);
    }
    private void displayExportResults(){
        List<String> messages=new ArrayList<>();
        synchronized(activeExportJobs){
            android.content.SharedPreferences prefs=exportResults();android.content.SharedPreferences.Editor edit=prefs.edit();
            for(Map.Entry<String,?> result:prefs.getAll().entrySet()){
                if(!(result.getValue() instanceof String))continue;
                String token=result.getKey(),message=(String)result.getValue();
                if(("working".equals(message)||"working-copy".equals(message)||"working-backup".equals(message))&&activeExportJobs.contains(token))continue;
                if("working-backup".equals(message)){
                    xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(backupExportDirectory(),token);
                    if(token.equals(pendingBackupExport))pendingBackupExport="";
                    message="上次主仓库备份导出结果未确认，请检查目标文件是否完整；原数据仍保留，未自动重试";
                }
                else{
                    boolean unconfirmedDraft="working".equals(message)||"working-copy".equals(message);
                    if(unconfirmedDraft){
                        message="working".equals(message)?"上次草稿导出结果未确认，请检查目标文件是否完整；本机原稿仍保留"
                                :"上次本机副本导出结果未确认，请检查目标文件是否完整；原内容与操作状态仍保留";
                    }
                    // Older builds could save the final receipt before removing its staged copy.
                    if(token.equals(pendingDraftExport))pendingDraftExport="";
                    try{DraftExportFile.discardChecked(draftExportDirectory(),token);}
                    catch(IOException cleanupFailed){
                        if(unconfirmedDraft)messages.add(message);
                        continue;
                    }
                }
                messages.add(message);edit.remove(token);
            }
            if(!messages.isEmpty())edit.commit();
        }
        for(String message:messages)Toast.makeText(getApplicationContext(),message,Toast.LENGTH_LONG).show();
    }

    private void handleBack() {
        if(notesTab()&&nativeNotes!=null&&nativeNotes.cancelSelection())return;
        if(!selection.isEmpty()){selection.clear();refreshSelection();return;}
        if(settingsSheet!=null&&settingsSheet.handleBack())return;
        if(todoRemarkEditor!=null&&todoRemarkEditor.requestClose())return;
        if(composer==null){moveTaskToBack(true);return;}
        View focus=getCurrentFocus();InputMethodManager input=(InputMethodManager)getSystemService(INPUT_METHOD_SERVICE);
        if(focus!=null&&input!=null&&input.isActive(focus)){focus.clearFocus();input.hideSoftInputFromWindow(focus.getWindowToken(),0);persistPosition();return;}
        persistPosition();if(notesTab()&&(nativeNotes.showTodayIfBrowsing()||nativeNotes.requestCollapse()))return;if(!"todo".equals(tab)){changeTab("todo");return;}
        long now=android.os.SystemClock.elapsedRealtime();if(now-lastBack<2200){moveTaskToBack(true);lastBack=0;}else{lastBack=now;error("再按返回收起好多鱼；本机内容会保留");}
    }
    @SuppressWarnings("deprecation") @Override public void onBackPressed(){handleBack();}
    @Override protected void onResume(){super.onResume();displayExportResults();alive=true;resumed=true;if(runtime!=null){runtime.listen(refresh);render();runtime.requestSync();}}
    @Override protected void onPause(){if(voiceInput!=null)voiceInput.dismiss();if(todoRemarkEditor!=null)todoRemarkEditor.pause();if(nativeNotes!=null)nativeNotes.pause();resumed=false;exportPreparationGeneration++;persistPosition();if(runtime!=null)runtime.unlisten(refresh);super.onPause();}
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);if(saving||editorSaving||todoRemarkEditor!=null&&todoRemarkEditor.isSaving()){error("正在保存当前内容，请完成后再从历史日历定位");return;}persistPosition();setIntent(intent);openSystemCapture();navigationRequested=false;readNoteNavigation(intent);if(navigationRequested&&runtime!=null){if(activeEditor!=null)activeEditor.dismiss();if(todoRemarkEditor!=null)todoRemarkEditor.dismiss();restoreComposer();search.setText("");render();runtime.requestSync();list.setSelection(0);openRequestedNativeSettings();}}
    @Override protected void onSaveInstanceState(Bundle out){if(quickCapture!=null)quickCapture.saveState(out);if(settingsSheet!=null)settingsSheet.saveState(out);if(todoRemarkEditor!=null)todoRemarkEditor.saveState(out);out.putString("draft_export_token",pendingDraftExport);out.putString("backup_export_token",pendingBackupExport);if(composer!=null){out.putString("tab",tab);out.putString("date",date);out.putString("todo_panel",todoPanel);out.putString("note_label_filter",selectedNoteLabel);out.putString("note_compose_category",noteComposeCategory);out.putString("requested_note_source_id",requestedNoteSourceId);if(!saving&&!notesTab())out.putString("draft",composer.getText().toString());if(nativeNotes!=null)nativeNotes.saveState(out);out.putString("draft_slot",slot);out.putString("query",search.getText().toString());if(activeEditor!=null&&activeEditor.isShowing()&&!editorSaving)out.putString("editor_key",editingKey);out.putInt("scroll",list.getFirstVisiblePosition());}super.onSaveInstanceState(out);}
    @Override protected void onDestroy(){if(quickCapture!=null)quickCapture.dialog.dismiss();if(dateSheet!=null)dateSheet.dismiss();if(statusSheet!=null)statusSheet.dismiss();if(conflictSheet!=null)conflictSheet.dismiss();if(settingsSheet!=null)settingsSheet.dismiss();if(todoRemarkEditor!=null)todoRemarkEditor.dispose();if(nativeNotes!=null)nativeNotes.dispose();alive=false;exportPreparationGeneration++;if(isFinishing()){
        xyz.haoduoyu.personal.offline.NativeBackupExportFile.discard(backupExportDirectory(),pendingBackupExport);pendingBackupExport="";
    }if(websiteReadDialog!=null)websiteReadDialog.dismiss();if(activeEditor!=null)activeEditor.dismiss();main.removeCallbacksAndMessages(null);startupAndLogin.shutdownNow();if(runtime!=null)runtime.unlisten(refresh);if(Build.VERSION.SDK_INT>=33&&backCallback!=null)getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);super.onDestroy();}
}

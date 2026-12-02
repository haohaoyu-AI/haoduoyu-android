package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.BaseInputConnection;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.view.inputmethod.InputConnectionWrapper;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.PopupMenu;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.IdeaPool;
import xyz.haoduoyu.personal.offline.LabelRepository;
import xyz.haoduoyu.personal.offline.LabelSyncEngine;
import xyz.haoduoyu.personal.offline.NoteLabelsRuntime;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.NoteLabelsProtocol;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

/** Native notes originally reconstructed from b242. Historical 3.0.2 webpage layout remains unverified. */
final class NativeNotesPanel extends ScrollView {
    interface Host {
        void navigate(String category, String date);
        void changed();
        void capture();
        void message(String value);
        void resolveConflicts();
        void exportDraft(String slot);
    }
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(BEIJING);
    private final Activity activity;
    private final Host host;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LinearLayout content, views, todayPane, labelsPane, labelRows, editorBox, editorBody, savedList, retained;
    private final NativeNotesHistoryPanel history;
    private final NativeIdeasPanel ideas;
    private final EditText newLabel;
    private final NativeVoiceInput voiceInput;
    private final Button voiceButton;
    private final Button editorLabels;
    private String selectedView = "today";
    private final java.util.LinkedHashMap<String,JSONObject> selection=new java.util.LinkedHashMap<>();
    private final List<String> noteOrder=new ArrayList<>();
    private Button selectionBar;
    private String noteOrderKey(){return "note-order:"+state.optString("scope_id")+":"+date;}
    boolean cancelSelection(){
        if(selection.isEmpty())return false;selection.clear();paintCards();return true;
    }
    private void toggleNote(JSONObject note){
        String key=note.optString("entity_id");if(selection.remove(key)==null)selection.put(key,note);
        paintCards();
    }
    private void noteSelectionMenu(){
        List<JSONObject> chosen=new ArrayList<>(selection.values());
        List<String> choices=new ArrayList<>();choices.add("复制所选正文");choices.add("移到回收站");
        if(chosen.size()==1)choices.add("这条碎碎念的更多操作");choices.add("取消多选");
        new AlertDialog.Builder(activity).setTitle("已选 "+chosen.size()+" 条碎碎念").setItems(choices.toArray(new String[0]),(d,index)->{
            if(index==0){List<String> texts=new ArrayList<>();for(JSONObject n:chosen)texts.add(n.optString("text"));
                android.content.ClipboardManager cb=activity.getSystemService(android.content.ClipboardManager.class);
                if(cb!=null)cb.setPrimaryClip(android.content.ClipData.newPlainText("碎碎念",String.join("\n\n",texts)));cancelSelection();}
            else if(index==1)new AlertDialog.Builder(activity).setTitle("把 "+chosen.size()+" 条移到回收站？").setNegativeButton("取消",null)
                .setPositiveButton("移到回收站",(confirm,which)->runtime.local.execute(()->{try{
                    synchronized(runtime.repository){JSONObject now=runtime.repository.snapshot();
                        for(JSONObject n:chosen)if(blockedIn(now,n.getString("entity_id")))throw new IllegalStateException("有记录仍待核对，请稍后再试");
                        runtime.repository.removeSelectedNotes(chosen);}
                    main.post(()->{if(!destroyed){cancelSelection();host.changed();}});
                }catch(Exception failure){main.post(()->host.message(failure.getMessage()));}})).show();
            else if(index==2&&chosen.size()==1)showNoteActions(selectionBar,chosen.get(0));
            else cancelSelection();
        }).show();
    }
    private void moveNote(String key,String before){
        int a=noteOrder.indexOf(key),b=noteOrder.indexOf(before);if(a<0||b<0||a==b)return;
        noteOrder.remove(a);noteOrder.add(b,key);JSONArray order=new JSONArray(noteOrder);String slot=noteOrderKey();
        runtime.local.execute(()->{try{runtime.repository.setUiState(slot,order.toString());main.post(()->{if(!destroyed)host.changed();});}
            catch(Exception problem){main.post(()->host.message("本机顺序未保存，请重试"));}});
    }
    final TextView pageStatus, empty;
    final Button add, collapse;
    final NoteEditText editor;
    private final TextView editorTime, editorStatus, editorMessage;
    private final LinearLayout confirmation, resolution;
    private final Button delete, retry, check, conflict, exportLegacy;
    private OfflineRuntime runtime;
    private JSONObject state;
    private String category = "life", date = today();
    private final Map<String, Session> sessions = new HashMap<>();
    private final Map<String, String> latestDrafts = new HashMap<>();
    private final java.util.Set<String> collapsedPages=new java.util.HashSet<>();
    private Bundle restore;
    private Session active, bound;
    private boolean binding, destroyed, paused, suppressBlur, autosaveScheduled;
    String query="";
    private String cardsSignature = "";
    private LabelSyncEngine.ReadCancellation labelReadCancellation;
    private java.util.concurrent.Future<?> labelRead;
    private AlertDialog labelReadDialog;
    private final Runnable autosave = () -> {
        autosaveScheduled = false;
        if (active != null && !paused && isShown() && "today".equals(selectedView)) save(active);
    };

    private static final class Session {
        volatile String key = "";
        String slot, category, date, text = "", error = "", actionToken="", account="", scope="";
        JSONArray labels, baseLabels;
        long baseVersion = -1;
        int revision, savingRevision=-1, selectionStart, selectionEnd;
        boolean dirty, saving, unknownCreate, invalidLabels, collapseRequested, deleteRequested, deleting, legacy, labelReadHold;
    }

    NativeNotesPanel(Activity activity, Host host, Bundle saved) {
        super(activity);
        voiceInput = new NativeVoiceInput(activity); this.activity = activity; this.host = host; restore = saved;
        setFillViewport(false); setVerticalScrollBarEnabled(false); setClipToPadding(false);
        content = column(); content.setPadding(dp(16), 0, dp(16), dp(24)); addView(content, new ScrollView.LayoutParams(-1, -2));
        views = new LinearLayout(activity);
        views.setPadding(dp(4), dp(4), dp(4), dp(4));
        views.setBackgroundColor(Color.TRANSPARENT);
        views.setContentDescription("碎碎念视图");
        addViewChoice("today", "今日碎碎念");
        addViewChoice("history", "历史");
        addViewChoice("labels", "标签");
        addViewChoice("ideas", "想法池");
        LinearLayout.LayoutParams viewLayout = new LinearLayout.LayoutParams(-1, -2);
        viewLayout.bottomMargin = dp(16);
        content.addView(views, viewLayout);
        todayPane = column();
        content.addView(todayPane, new LinearLayout.LayoutParams(-1, -2));
        history = new NativeNotesHistoryPanel(activity, saved, day -> {
            showView("today");
            navigateDate(day);
        });
        content.addView(history, new LinearLayout.LayoutParams(-1, -2));
        ideas = new NativeIdeasPanel(activity, item -> {
            showView("today");
            host.navigate(item.category, item.date);
        });
        content.addView(ideas, new LinearLayout.LayoutParams(-1, -2));
        labelsPane = column();
        LinearLayout labelForm = new LinearLayout(activity);
        newLabel = new EditText(activity);
        newLabel.setSingleLine(true);
        newLabel.setTextSize(16);
        newLabel.setHint("新标签");
        newLabel.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        labelForm.addView(newLabel, new LinearLayout.LayoutParams(0, -2, 1));
        Button addLabel = button("添加标签", false);
        addLabel.setOnClickListener(v -> addLocalLabel());
        labelForm.addView(addLabel);
        labelsPane.addView(labelForm);
        labelRows = column();
        labelsPane.addView(labelRows);
        content.addView(labelsPane, new LinearLayout.LayoutParams(-1, -2));
        pageStatus = label("", 12, WorkbenchTheme.MUTED); pageStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); pageStatus.setVisibility(GONE); LinearLayout.LayoutParams statusLayout=new LinearLayout.LayoutParams(-1,-2);statusLayout.topMargin=dp(12);todayPane.addView(pageStatus,statusLayout);
        retained = column(); retained.setVisibility(GONE); todayPane.addView(retained);
        LinearLayout addToolbar = new LinearLayout(activity); addToolbar.setGravity(Gravity.CENTER_VERTICAL); add = button("写下一点想说的话…", false);
        add.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);add.setTextSize(16);
        add.setTextColor(activity.getColor(R.color.color_text_secondary));
        add.setCompoundDrawables(WorkbenchTheme.icon(activity,"edit",WorkbenchTheme.MUTED),null,null,null);
        add.setCompoundDrawablePadding(dp(12));add.setPadding(dp(16),dp(12),dp(16),dp(12));
        add.setOnClickListener(v -> host.capture()); addToolbar.addView(add, new LinearLayout.LayoutParams(-1,-2));
        Button diaryTitle = button("日记小标题", true);
        diaryTitle.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);
        diaryTitle.setPadding(dp(16),dp(12),dp(16),dp(12));diaryTitle.setTextSize(16);
        diaryTitle.setBackground(WorkbenchTheme.surface(activity,WorkbenchTheme.SURFACE,16,true));
        diaryTitle.setCompoundDrawablesWithIntrinsicBounds(WorkbenchTheme.icon(activity,"edit",activity.getColor(R.color.color_text_secondary)),null,null,null);
        diaryTitle.setCompoundDrawablePadding(dp(12));diaryTitle.setOnClickListener(v -> activity.startActivity(new android.content.Intent(activity, NativeDiaryTitleActivity.class)
                .putExtra(NativeDiaryTitleActivity.DATE, date)));

        LinearLayout.LayoutParams addLayout = new LinearLayout.LayoutParams(-1, -2); addLayout.topMargin = dp(16); addLayout.bottomMargin = dp(16); todayPane.addView(addToolbar, addLayout);
        editorBox = column(); editorBox.setPadding(dp(14), dp(14), dp(14), dp(14)); editorBox.setBackground(WorkbenchTheme.surface(activity, 0x7affffff, 20, true)); editorBox.setVisibility(GONE); editorBox.setContentDescription("当前编辑的碎碎念");
        LinearLayout editorHeading = new LinearLayout(activity); editorHeading.setGravity(Gravity.CENTER_VERTICAL); editorHeading.addView(label("正在编辑", 13, WorkbenchTheme.MUTED), new LinearLayout.LayoutParams(0, -2, 1));
        voiceButton = button("语音", true);
        voiceButton.setContentDescription("碎碎念语音转文字");
        editorHeading.addView(voiceButton, new LinearLayout.LayoutParams(dp(64), dp(48)));
        collapse = button("收起", true); collapse.setOnClickListener(v -> requestCollapse()); editorHeading.addView(collapse, new LinearLayout.LayoutParams(dp(56), dp(48)));
        LinearLayout.LayoutParams editorHeadingLayout = new LinearLayout.LayoutParams(-1, -2); editorHeadingLayout.bottomMargin = dp(8); editorBox.addView(editorHeading, editorHeadingLayout);
        editorBody = column(); editorBox.addView(editorBody, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout timestamp = new LinearLayout(activity); timestamp.setGravity(Gravity.CENTER_VERTICAL); editorTime = label("", 13, WorkbenchTheme.MUTED); editorTime.setTypeface(null, Typeface.BOLD); timestamp.addView(editorTime, new LinearLayout.LayoutParams(0, -2, 1)); editorStatus = label("", 12, WorkbenchTheme.MUTED); timestamp.addView(editorStatus); LinearLayout.LayoutParams timestampLayout = new LinearLayout.LayoutParams(-1, -2); timestampLayout.bottomMargin = dp(8); editorBody.addView(timestamp, timestampLayout);
        editor = new NoteEditText(activity); editor.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(editor.getContext(),WorkbenchTheme.INK)); editor.setHintTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(editor.getContext(),WorkbenchTheme.MUTED)); editor.setTextSize(16); editor.setGravity(Gravity.TOP | Gravity.LEFT); editor.setHint("写下一点想说的话…"); editor.setContentDescription("碎碎念内容"); editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES); editor.setSingleLine(false); editor.setMinHeight(dp(96)); editor.setPadding(0, dp(8), 0, dp(8)); editor.setBackgroundColor(Color.TRANSPARENT); editor.setLineSpacing(Math.max(0,dp(29)-editor.getLineHeight()),1f); editor.setHorizontallyScrolling(false); editor.setVerticalScrollBarEnabled(false); editorBody.addView(editor, new LinearLayout.LayoutParams(-1, -2));
        voiceButton.setOnClickListener(v -> {
            Session selected = active;
            voiceInput.open(editor, false, () -> selected != null && selected == active
                    && !selected.legacy && !selected.deleting && !selected.unknownCreate
                    && blocked(selected).isEmpty() && editorBox.isShown());
        });
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (binding || active == null || active.legacy) return;
                active.text = s.toString(); active.labelReadHold = false; active.revision++; active.dirty = true; active.error = "";
                queueDraft(active); paintEditor(); schedule();
            }
            public void afterTextChanged(Editable e) { }
        });
        editor.setOnFocusChangeListener((v, focused) -> { if (!focused && !binding && !suppressBlur && !voiceInput.isOpen() && active != null && isShown()) { Session selected = active; main.post(() -> { if (active == selected && !editor.hasFocus() && !suppressBlur && !voiceInput.isOpen()) { selected.collapseRequested = true; maybeCollapse(selected); } }); } });
        editorMessage = label("", 13, WorkbenchTheme.MUTED); editorMessage.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE); editorMessage.setVisibility(GONE); editorBody.addView(editorMessage);
        LinearLayout actions = new LinearLayout(activity); delete = button("删除", true); delete.setOnClickListener(v -> { if (active != null && !active.legacy) showDeleteConfirmation(); }); actions.addView(delete, new LinearLayout.LayoutParams(dp(56), dp(48))); retry = button("重试保存", true); retry.setVisibility(GONE); retry.setOnClickListener(v -> { if (active != null) { active.error = ""; active.labelReadHold = false; save(active); } }); actions.addView(retry); LinearLayout.LayoutParams actionsLayout = new LinearLayout.LayoutParams(-1, -2); actionsLayout.topMargin = dp(8); editorBody.addView(actions, actionsLayout);
        confirmation = column(); confirmation.addView(label("删除这条记录？", 14, WorkbenchTheme.INK)); LinearLayout confirmButtons = new LinearLayout(activity); Button cancel = button("取消", false); cancel.setOnClickListener(v -> confirmation.setVisibility(GONE)); confirmButtons.addView(cancel); Button confirm = button("确认删除", false); confirm.setOnClickListener(v -> { confirmation.setVisibility(GONE); if (active != null) { active.deleteRequested = true; if (active.dirty) save(active); else remove(active); } }); confirmButtons.addView(confirm); confirmation.addView(confirmButtons); confirmation.setVisibility(GONE); editorBody.addView(confirmation);
        resolution = column(); check = button("核对保存结果", true); check.setOnClickListener(v -> { if(active!=null&&active.unknownCreate){reconcileLocalCreate(active);return;} runtime.requestSync(); host.message("已请求核对原保存，未重复提交；本机草稿保留"); }); resolution.addView(check); conflict = button("查看冲突与保留副本", true); conflict.setOnClickListener(v -> host.resolveConflicts()); resolution.addView(conflict); resolution.setVisibility(GONE); editorBody.addView(resolution);
        exportLegacy=button("导出保留的原有草稿",true);exportLegacy.setVisibility(GONE);exportLegacy.setOnClickListener(v->{if(active!=null&&active.legacy)host.exportDraft(active.slot);});editorBody.addView(exportLegacy);
        editorLabels = button("选择标签", true);
        editorLabels.setOnClickListener(v -> chooseLabels());
        actions.addView(editorLabels);
        LinearLayout.LayoutParams editorLayout = new LinearLayout.LayoutParams(-1, -2); editorLayout.topMargin = 0; editorLayout.bottomMargin = dp(16); todayPane.addView(editorBox, editorLayout);
        empty = label("这一天还没有记录。", 14, WorkbenchTheme.MUTED); empty.setGravity(Gravity.CENTER); empty.setPadding(0, dp(80), 0, dp(80)); empty.setCompoundDrawables(null,WorkbenchTheme.icon(activity,"notes",WorkbenchTheme.MUTED),null,null);
        empty.setCompoundDrawablePadding(dp(12));todayPane.addView(empty, new LinearLayout.LayoutParams(-1, -2));
        selectionBar=button("",true);selectionBar.setOnClickListener(v->noteSelectionMenu());selectionBar.setVisibility(GONE);todayPane.addView(selectionBar,new LinearLayout.LayoutParams(-1,-2));
        savedList = column(); todayPane.addView(savedList, new LinearLayout.LayoutParams(-1, -2));
        // Same gap as between saved cards, so 日记小标题 never sits glued to the last card.
        LinearLayout.LayoutParams diaryTitleLayout=new LinearLayout.LayoutParams(-1,-2);diaryTitleLayout.topMargin=dp(12);
        todayPane.addView(diaryTitle,diaryTitleLayout);
        if (saved != null) {
            String previous = saved.getString("notes.view", "today");
            if ("history".equals(previous) || "labels".equals(previous) || "ideas".equals(previous)) selectedView = previous;
            newLabel.setText(saved.getString("notes.newLabel", ""));
        }
        paintViewSelection();
    }

    private void addViewChoice(String value, String title) {
        Button choice = button(title, true);
        choice.setTag("notes-view:" + value);
        choice.setPadding(dp(4), dp(8), dp(4), dp(8));
        choice.setOnClickListener(v -> showView(value));
        choice.setMinWidth(0);
        choice.setMinimumWidth(0);
        views.addView(choice, new LinearLayout.LayoutParams(0, -2, "today".equals(value) ? 1.65f : 1));
    }

    private void showView(String value) {
        if (value.equals(selectedView)) return;
        if ("today".equals(selectedView)) {
            persist();
            cancelAutosave();
            cancelLabelRead();
            suppressBlur = true;
            editor.clearFocus();
            suppressBlur = false;
        }
        selection.clear();selectedView = value;
        paintViewSelection();
        scrollTo(0, 0);
        if (runtime == null) return;
        if ("history".equals(value)) history.load(runtime);
        else if ("labels".equals(value)) paintLabelRows();
        else if ("today".equals(value)) schedule();
    }

    boolean showTodayIfBrowsing() {
        if ("today".equals(selectedView)) return false;
        showView("today");
        return true;
    }

    void showHistoryForSelectedDate() {
        history.selectDay(date);
        if ("history".equals(selectedView)) history.load(runtime);
        else showView("history");
    }

    void showLabels() { showView("labels"); }

    private void paintViewSelection() {
        todayPane.setVisibility("today".equals(selectedView) ? VISIBLE : GONE);
        ideas.setPageShown("ideas".equals(selectedView));
        history.setVisibility("history".equals(selectedView) ? VISIBLE : GONE);
        labelsPane.setVisibility("labels".equals(selectedView) ? VISIBLE : GONE);
        for (int i = 0; i < views.getChildCount(); i++) {
            Button choice = (Button) views.getChildAt(i);
            boolean selected = ("notes-view:" + selectedView).equals(choice.getTag());
            choice.setSelected(selected);
            choice.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(choice.getContext(),selected ? WorkbenchTheme.ACCENT : WorkbenchTheme.MUTED));
            choice.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            choice.setBackground(WorkbenchChrome.tab(activity,selected));
        }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private static String today() { return LocalDate.now(BEIJING).toString(); }
    private String page() { return category + ":" + date; }
    private LinearLayout column() { LinearLayout v = new LinearLayout(activity); v.setOrientation(LinearLayout.VERTICAL); return v; }
    private TextView label(String value, int size, int color) { TextView v = new TextView(activity); v.setText(value); v.setTextSize(size); v.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(v.getContext(),color)); return v; }
    private Button button(String value, boolean plain) {
        Button v = new Button(activity); v.setText(value); v.setAllCaps(false); v.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(v.getContext(),WorkbenchTheme.INK)); v.setTextSize(13); v.setMinHeight(dp(48)); v.setMinimumHeight(dp(48)); v.setMinWidth(dp(48)); v.setMinimumWidth(dp(48)); v.setPadding(dp(10), dp(9), dp(10), dp(9)); v.setStateListAnimator(null); v.setTypeface(null, Typeface.NORMAL); v.setBackground(plain ? new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT) : WorkbenchTheme.surface(activity, 0xa8ffffff, 12, true)); return v;
    }
    private static boolean deleted(JSONObject row) { return row == null || !row.isNull("deleted_at") && !row.optString("deleted_at").isEmpty() || row.optBoolean("remote_missing"); }
    private JSONObject entry(String key) { JSONObject rows = state == null ? null : state.optJSONObject("entities"); return rows == null ? null : rows.optJSONObject(key); }
    private JSONObject row(String key) { JSONObject e = entry(key); return e == null ? null : e.optJSONObject("local"); }
    private static String stamp(String value) { try { return TIME.format(Instant.parse(value)); } catch (Exception invalid) { return ""; } }
    private boolean hasDraft(String slot) { JSONObject drafts=state==null?null:state.optJSONObject("drafts");return latestDrafts.containsKey(slot)||drafts!=null&&drafts.has(slot); }
    private String draft(String slot) { JSONObject drafts=state==null?null:state.optJSONObject("drafts");return latestDrafts.containsKey(slot)?latestDrafts.get(slot):drafts==null?"":drafts.optString(slot); }

    void bind(OfflineRuntime ready, JSONObject snapshot, String selectedCategory, String selectedDate) {
        boolean firstBind = runtime != ready;
        runtime = ready;
        boolean moved = !category.equals(selectedCategory) || !date.equals(selectedDate);
        // Navigation can reuse a cached Activity render. Recovery must read journal,
        // entities and drafts from one atomic snapshot, never a mixture of ages.
        state = moved || active == null ? ready.repository.snapshot() : snapshot;
        if (moved) { selection.clear();cancelLabelRead(); persist(); cancelAutosave(); category = selectedCategory; date = selectedDate; active = sessions.get(page()); cardsSignature = ""; }
        if (active == null) {
            String restoredOwner = restore != null && date.equals(restore.getString("notes_date"))
                    ? restore.getString("notes_category", category) : category;
            recover(restoredOwner);
            if (active == null && !category.equals(restoredOwner)) recover(category);
        }
        if(active!=null&&!active.dirty&&!active.saving&&!active.legacy&&row(active.key)!=null){active.text=row(active.key).optString("text");active.selectionStart=Math.min(active.selectionStart,active.text.length());active.selectionEnd=Math.min(active.selectionEnd,active.text.length());}
        bindEditor(); paintCards(); paintRetained();
        ideas.bind(ready, state);
        if (firstBind && "history".equals(selectedView)) history.load(ready);
        if ("labels".equals(selectedView)) paintLabelRows();
        if (active != null && active.dirty && active.error.isEmpty()&&!autosaveScheduled) schedule();
    }

    private Session session(String key, String slot, String owner) {
        Session s = new Session(); s.key = key; s.slot = slot; s.category = owner; s.date = date;s.account=state.optString("account_id");s.scope=state.optString("scope_id");s.actionToken=key.isEmpty()?UUID.randomUUID().toString():"";if(!key.isEmpty()){JSONObject origin=entry(key),receipt=origin==null?null:origin.optJSONObject("native_note_create_receipt");if(receipt!=null&&slot.equals(receipt.optString("slot")))s.actionToken=origin.optString("native_note_create_token");}
        JSONObject row = row(key); s.legacy = row != null && "legacy_daily_note".equals(row.optString("source"));
        s.text = row == null ? "" : row.optString("text");
        if (hasDraft(slot)) { s.text = draft(slot); s.dirty = !s.legacy && (row == null || !s.text.equals(row.optString("text"))); }
        if (!s.legacy&&hasDraft(slot + ":labels")) {
            try { String raw = draft(slot + ":labels"); if (raw.startsWith("[")) { if (!key.isEmpty()) {JSONObject info=new LabelRepository(runtime.repository).labelsForNote(state,key);JSONObject receipt=entry(key)==null?null:entry(key).optJSONObject("native_note_create_receipt");if(receipt==null||!slot.equals(receipt.optString("slot"))||!info.optBoolean("known")||info.optBoolean("stale"))throw new IllegalArgumentException();s.baseLabels=NoteLabelsProtocol.normalizeLabels(info.getJSONArray("labels"));s.baseVersion=info.getLong("version");} s.labels = NoteLabelsProtocol.normalizeLabels(new JSONArray(raw)); } else { JSONObject envelope = new JSONObject(raw); s.labels = NoteLabelsProtocol.normalizeLabels(envelope.getJSONArray("labels")); s.baseLabels = NoteLabelsProtocol.normalizeLabels(envelope.getJSONArray("base_labels")); s.baseVersion = envelope.getLong("base_version"); if (s.baseVersion < 0) throw new IllegalArgumentException(); } s.dirty = !s.legacy; }
            catch (Exception invalid) { s.invalidLabels = true; s.dirty = !s.legacy; }
        }
        s.selectionStart = s.selectionEnd = s.text.length(); return s;
    }

    /** Legacy journals without an exact action receipt remain unknown, regardless of text. */
    private String identifyCreated(JSONObject marker,JSONObject snapshot,String owner){
        try{
            if(marker.optInt("schema")!=1||!marker.has("action_token")||!marker.has("account")||!marker.has("scope"))return null;
            String key=xyz.haoduoyu.personal.offline.LocalRepository.nativeNoteCreateResult(snapshot,owner,date,marker.getString("slot"),marker.getString("action_token"),marker.getString("account"),marker.getString("scope"));
            return key.isEmpty()&&!marker.optString("key").isEmpty()?null:key;
        }catch(Exception unknown){return null;}
    }
    private void freezeMarkerContext(Session session,JSONObject marker){
        if(marker.optInt("schema")==1){session.actionToken=marker.optString("action_token");session.account=marker.optString("account");session.scope=marker.optString("scope");}else if(marker.optBoolean("creating")){session.actionToken="";}
    }

    private void reconcileLocalCreate(Session session){
        try{String key=runtime.repository.nativeNoteCreateResult(session.category,session.date,session.slot,session.actionToken,session.account,session.scope);JSONObject latest=runtime.repository.snapshot();
            if(!key.isEmpty()&&deleted(latest.getJSONObject("entities").getJSONObject(key).getJSONObject("local"))){host.message("上次新建记录已删除，原 key 和草稿保留，不会自动恢复或重建");return;}
            state=latest;session.key=key;session.unknownCreate=false;session.error="";JSONObject saved=key.isEmpty()?null:latest.getJSONObject("entities").getJSONObject(key).getJSONObject("local");session.dirty=saved==null||!session.text.equals(saved.optString("text"));paintEditor();if(session.dirty)schedule();
        }catch(Exception unavailable){host.message("本机核对暂未完成，没有重复新建；原文保留");}
    }

    private void recover(String owner) {
        if (!"life".equals(owner) && !"work".equals(owner)) return;
        String ownerPage = owner + ":" + date;
        if(collapsedPages.contains(ownerPage))return;
        String slot = "composer:" + ownerPage, key = "";
        try { String raw = state.getJSONObject("ui").optString("notes_active:" + ownerPage, ""); if (!raw.isEmpty()) { JSONObject marker = new JSONObject(raw); String candidate = marker.optString("key"), storedSlot = marker.optString("slot");
                boolean ownedSlot=storedSlot.equals("composer:"+ownerPage)||!candidate.isEmpty()&&storedSlot.equals("edit:"+candidate);
                JSONObject savedRow=row(candidate);boolean ownedRow=savedRow!=null&&owner.equals(savedRow.optString("category"))&&date.equals(savedRow.optString("date"))&&("note_entry".equals(savedRow.optString("source"))||"legacy_daily_note".equals(savedRow.optString("source")));
                if(ownedSlot&&(candidate.isEmpty()||ownedRow)){
                    slot=storedSlot;key=candidate;
                    if(marker.optBoolean("creating")||marker.optInt("schema")==1&&!marker.optString("action_token").isEmpty())key=identifyCreated(marker,state,owner);
                    active=session(key==null?"":key,slot,owner);freezeMarkerContext(active,marker);
                    if(!active.key.isEmpty()&&deleted(row(active.key))){active.unknownCreate=true;active.error="上次新建记录已删除，草稿保留，未自动恢复或重建。";}
                    if(key==null){active.unknownCreate=true;active.dirty=true;active.text=hasDraft(slot)?draft(slot):marker.optString("text");active.error="上次本机保存结果待核对，未重复新建；原文保留。";}
                } } } catch (Exception ignored) { /* Unknown marker never clears a draft. */ }
        if (restore != null && owner.equals(restore.getString("notes_category")) && date.equals(restore.getString("notes_date")) && restore.getBoolean("notes_open")) {
            String savedSlot = restore.getString("notes_slot", slot), savedKey = restore.getString("notes_key", "");
            if (active == null || !active.slot.equals(savedSlot)) {active = session(savedKey, savedSlot, owner);if(restore.containsKey("notes_action_token")){active.actionToken=restore.getString("notes_action_token","");active.account=restore.getString("notes_account","");active.scope=restore.getString("notes_scope","");}}
            boolean sameAction=!restore.containsKey("notes_action_token")||restore.getString("notes_action_token","").equals(active.actionToken);
            // A preceding save may already have consumed the bundle's stale body. Prefer disk and its marker.
            String savedText = restore.getString("notes_text", ""); JSONObject current = row(active.key);
            if (sameAction&&!hasDraft(savedSlot) && restore.getBoolean("notes_dirty") && (current == null || !savedText.equals(current.optString("text")))) { active.text = savedText; active.dirty = true; queueDraft(active); }
            active.selectionStart = Math.min(restore.getInt("notes_selection_start", active.text.length()), active.text.length()); active.selectionEnd = Math.min(restore.getInt("notes_selection_end", active.text.length()), active.text.length()); restore = null;
        }
        if (active == null && (hasDraft(slot) && !draft(slot).trim().isEmpty() || hasDraft(slot + ":labels"))) active = session(key, slot, owner);
        if (active == null && state != null) {
            JSONObject rows = state.optJSONObject("entities"); for (Iterator<String> it = rows.keys(); it.hasNext();) { String candidate = it.next(); JSONObject item = row(candidate); String savedSlot = "edit:" + candidate; if (item != null && !deleted(item) && "note_entry".equals(item.optString("source")) && owner.equals(item.optString("category")) && date.equals(item.optString("date")) && (hasDraft(savedSlot) || hasDraft(savedSlot + ":labels"))) { active = session(candidate, savedSlot, owner); break; } }
        }
        if (active != null) sessions.put(ownerPage, active);
    }

    private void showDeleteConfirmation() { confirmation.setVisibility(VISIBLE); }

    void start() {
        if (runtime == null) return;
        // Repeated taps reuse the same new item, including while its first local commit runs.
        if (active != null && active.key.isEmpty()) { editor.requestFocus(); return; }
        if (active != null && (active.dirty || active.saving || active.invalidLabels || !blocked(active).isEmpty())) { host.message("当前草稿保留，请先完成本机保存或核对结果"); return; }
        cancelLabelRead();
        persist();
        state = runtime.repository.snapshot();
        if (active != null && !category.equals(active.category) && pendingWriter(category, "")) {
            openRetainedDraft(category, date);
            return;
        }
        collapsedPages.remove(page());
        active = session("", "composer:" + page(), category);
        sessions.put(page(), active);
        mark(active);
        cardsSignature = "";
        bindEditor();
        paintCards();
        editor.requestFocus();
    }

    void open(JSONObject item) {
        if (runtime == null || item == null) return;
        String key = item.optString("entity_id");
        if (active != null && !active.key.equals(key)
                && (active.dirty || active.saving || active.invalidLabels || !blocked(active).isEmpty())) {
            host.message("当前草稿保留，请先完成本机保存或核对结果");
            return;
        }
        cancelLabelRead();
        persist();
        state = runtime.repository.snapshot();
        JSONObject current = row(key);
        if (deleted(current) || !date.equals(current.optString("date"))) return;
        String owner = current.optString("category");
        if (!"life".equals(owner) && !"work".equals(owner)) return;
        if (pendingWriter(owner, key)) {
            host.message("此日期还有待处理的草稿，请先从保留的草稿打开");
            return;
        }
        String ownerPage = owner + ":" + date;
        collapsedPages.remove(ownerPage);
        active = session(key, "edit:" + key, owner);
        sessions.put(ownerPage, active);
        mark(active);
        cardsSignature = "";
        bindEditor();
        paintCards();
        paintRetained();
        if (!active.legacy) editor.requestFocus();
    }

    private boolean pendingWriter(String owner, String openingKey) {
        String ownerPage = owner + ":" + date;
        Session pending = sessions.get(ownerPage);
        if (pending != null && pending != active && !pending.key.equals(openingKey)
                && (pending.dirty || pending.saving || pending.unknownCreate || pending.invalidLabels)) return true;
        return hasPendingMarker(owner, date, openingKey);
    }

    private boolean hasPendingMarker(String owner, String day, String openingKey) {
        String ownerPage = owner + ":" + day;
        if (collapsedPages.contains(ownerPage)) return false;
        JSONObject ui = state.optJSONObject("ui");
        String raw = ui == null ? "" : ui.optString("notes_active:" + ownerPage);
        if (raw.isEmpty()) return false;
        try {
            JSONObject marker = new JSONObject(raw);
            String key = marker.optString("key");
            if (!openingKey.isEmpty() && openingKey.equals(key)) return false;
            String slot = marker.optString("slot");
            if (!draft(slot).isEmpty() || !draft(slot + ":labels").isEmpty()) return true;
            if (marker.optBoolean("creating")) return true;
            return day.equals(date) && !marker.optString("action_token").isEmpty()
                    && identifyCreated(marker, state, owner) == null;
        } catch (Exception invalid) {
            return true;
        }
    }

    private void mark(Session s) {
        final String page = s.category + ":" + s.date, key = s.key, slot = s.slot, token=s.actionToken, account=s.account, scope=s.scope;
        runtime.local.execute(() -> { try { runtime.repository.setUiState("notes_active:" + page, new JSONObject().put("schema",1).put("key", key).put("slot", slot).put("action_token",token).put("account",account).put("scope",scope).toString()); } catch (Exception failure) { host.message("编辑位置尚未保存，正文草稿继续保留"); } });
    }

    private void bindEditor() {
        editorBox.setVisibility(active == null ? GONE : VISIBLE); if (active == null) { bound = null; paintEditor(); return; }
        if(bound==active&&editor.getText().toString().equals(active.text)){paintEditor();return;}
        binding = true; if (!editor.getText().toString().equals(active.text)) editor.setText(active.text); editor.setSelection(Math.max(0, active.selectionStart), Math.max(0, active.selectionEnd)); editor.setFocusableInTouchMode(!active.legacy); editor.setFocusable(!active.legacy); editor.setTextIsSelectable(active.legacy); editor.setKeyListener(active.legacy?null:android.text.method.TextKeyListener.getInstance()); editor.setCursorVisible(!active.legacy); editor.setContentDescription(active.legacy ? "原有记录或保留草稿，只读" : "碎碎念内容"); binding = false; bound=active;
        confirmation.setVisibility(GONE); paintEditor();
    }

    private String blocked(Session s) {
        if (s == null || s.key.isEmpty() || state == null) return "";
        JSONArray operations = state.optJSONArray("operations"); for (int i = 0; operations != null && i < operations.length(); i++) { JSONObject op = operations.optJSONObject(i); if (op == null || !s.key.equals(op.optString("entity_id"))) continue; String status = op.optString("status"); if ("conflict".equals(status)) return "conflict"; if ("unknown".equals(status) || "sending".equals(status) || "frozen".equals(status)) return "unknown"; } return "";
    }
    private boolean canCollapse(Session s) { return s != null && !s.unknownCreate && (!s.dirty || s.key.isEmpty()&&s.text.trim().isEmpty()) && !s.saving && !s.deleting && !s.invalidLabels && blocked(s).isEmpty() && (!s.key.isEmpty() || s.text.trim().isEmpty()) && !(s == active && editor.composing()); }
    private void paintEditor() {
        boolean dirty = active != null && (active.dirty || active.invalidLabels || !blocked(active).isEmpty());
        pageStatus.setText(dirty ? "有草稿待保存" : ""); pageStatus.setVisibility(dirty ? VISIBLE : GONE);
        if (active == null) return;
        JSONObject row = row(active.key); editorTime.setText(stamp(row == null ? "" : row.optString("updated_at"))); editorTime.setVisibility(editorTime.length() == 0 ? GONE : VISIBLE);
        String blocked = active.unknownCreate?"unknown":blocked(active);
        editorStatus.setText(active.legacy ? "原有记录 · 只读" : "conflict".equals(blocked) ? "草稿有冲突" : "unknown".equals(blocked) ? "保存结果待核对" : active.saving ? "正在保存…" : active.dirty ? "等待保存" : active.key.isEmpty() ? "写下后自动保存" : "");
        exportLegacy.setVisibility(active.legacy&&hasDraft(active.slot)?VISIBLE:GONE);
        String error = active.invalidLabels ? "标签草稿待核对，正文和原关联均保留。请从设置重新选择当前碎碎念标签。" : active.legacy ? "原有逐日记录，只读保留。保留草稿仅供查看与导出，不会自动上传。" : active.error;
        editorMessage.setText(error); editorMessage.setVisibility(error.isEmpty() ? GONE : VISIBLE); collapse.setEnabled(canCollapse(active)); delete.setVisibility(active.legacy ? GONE : VISIBLE); delete.setEnabled(!active.saving && !active.deleting && blocked.isEmpty());
        voiceButton.setVisibility(active.legacy ? GONE : VISIBLE);
        voiceButton.setEnabled(!active.deleting && blocked.isEmpty());
        editorLabels.setVisibility(active.legacy ? GONE : VISIBLE);
        editorLabels.setEnabled(!active.saving && !active.deleting);
        retry.setVisibility(!active.error.isEmpty() && blocked.isEmpty() && !active.legacy ? VISIBLE : GONE); retry.setEnabled(!active.saving && !active.invalidLabels&&!active.unknownCreate); resolution.setVisibility(blocked.isEmpty() ? GONE : VISIBLE); conflict.setVisibility("conflict".equals(blocked) ? VISIBLE : GONE);
    }

    private void queueDraft(Session s) { latestDrafts.put(s.slot, s.text); runtime.queueDraft(s.slot, s.text, () -> { s.error = "草稿尚未成功落盘，请保留输入或复制。"; if (!destroyed && active == s) paintEditor(); }); }
    private void cancelAutosave(){main.removeCallbacks(autosave);autosaveScheduled=false;}
    private void schedule() {
        cancelAutosave();
        if (!paused && "today".equals(selectedView) && active != null && active.dirty && !active.legacy && !active.labelReadHold) {
            autosaveScheduled = true;
            main.postDelayed(autosave, 400);
        }
    }

    /** Every commit consumes exactly its own draft. Later keystrokes retain a later revision. */
    private void save(Session s) {
        if (runtime == null || !s.dirty || s.saving || s.legacy || s.invalidLabels || s.unknownCreate) { if (active == s) paintEditor(); return; }
        if (s == active && editor.composing()) { schedule(); return; }
        if (!blocked(s).isEmpty()) { if (active == s) paintEditor(); return; }
        if (s.key.isEmpty() && s.text.trim().isEmpty()) { if (s.deleteRequested) close(s); return; }
        if (s.text.getBytes(StandardCharsets.UTF_8).length > 65536) { s.error = "文字超过 64 KiB，请拆分保存；原草稿保留。"; if (active == s) paintEditor(); return; }
        final String text = s.text, key = s.key, slot = s.slot; final int revision = s.revision;
        // The compatibility category belongs to the writer, not to the note's tag selection.
        final JSONArray chosen = s.labels == null ? (key.isEmpty() ? new JSONArray() : null)
                : NoteLabelsProtocol.normalizeLabels(s.labels);
        final JSONArray baseLabels = s.baseLabels == null ? null : NoteLabelsProtocol.normalizeLabels(s.baseLabels);
        final long baseVersion = s.baseVersion;
        s.saving = true; s.savingRevision=revision; if (active == s) paintEditor();
        runtime.local.execute(() -> {
            String savedKey = key; Exception failed = null;boolean contentsCommitted=true;
            try {
                synchronized (runtime.repository) {
                    JSONObject current = runtime.repository.snapshot();
                    if(!s.account.equals(current.optString("account_id"))||!s.scope.equals(current.optString("scope_id")))throw new IllegalStateException("工作台身份或范围已变化，原草稿保留，未改写其他记录");
                    if (!key.isEmpty() && blockedIn(current, key)) throw new IllegalStateException("原保存结果尚待核对，未重放保存；草稿保留。");
                    JSONObject body = new JSONObject().put("text", text);
                    if (chosen != null) {
                        if (!key.isEmpty()) { JSONObject info = new LabelRepository(runtime.repository).labelsForNote(current, key); if (!info.optBoolean("known") || info.optBoolean("stale") || info.optLong("version", -2) != baseVersion || baseLabels == null || !baseLabels.toString().equals(info.optJSONArray("labels").toString())) throw new IllegalStateException("标签版本已变化，请核对完整关联后重新选择；草稿保留。"); }
                        body.put("labels", chosen);
                    }
                    if (key.isEmpty()) {
                        savedKey=runtime.repository.createNativeNoteFromDraft(s.category,s.date,body,slot,s.actionToken,s.account,s.scope);
                        s.key=savedKey;
                        JSONObject committed=runtime.repository.snapshot().getJSONObject("entities").getJSONObject(savedKey).getJSONObject("local");
                        contentsCommitted=!deleted(committed)&&text.replace("\r\n","\n").replace('\r','\n').equals(committed.optString("text"))
                                &&(chosen==null||chosen.toString().equals(committed.optJSONArray("labels")==null?"":committed.optJSONArray("labels").toString()));
                    } else runtime.repository.editFromDraft(key, body, slot, null);
                }
                s.key=savedKey;
            } catch (Exception failure) { failed = failure; }
            final String result = savedKey; final Exception failure = failed;final boolean acknowledgedContents=contentsCommitted;
            main.post(() -> {
                s.saving = false;
                if (failure == null) {
                    s.key = result;
                    if(!acknowledgedContents){s.dirty=true;s.error="已核对上次新建，当前新内容仍为草稿，请核对后保存。";if(!destroyed){if(active==s)paintEditor();host.changed();}return;} if(chosen!=null&&s.labels!=null&&chosen.toString().equals(s.labels.toString())){latestDrafts.remove(slot+":labels");s.labels=null;s.baseLabels=null;s.invalidLabels=false;} if (s.revision == revision) { s.dirty = false; s.error = ""; latestDrafts.remove(slot); if (chosen != null) { latestDrafts.remove(slot + ":labels"); s.labels = null; s.baseLabels = null; s.invalidLabels = false; } }
                    if (s.deleteRequested && !s.dirty) remove(s);
                    if (!destroyed) { if (active == s) paintEditor(); host.changed(); maybeCollapse(s); if (s.dirty && active == s) schedule(); }
                } else { s.error = failure.getMessage() == null ? "本机保存未完成，正文和标签草稿继续保留。" : failure.getMessage(); if (!destroyed && active == s) paintEditor(); }
            });
        });
    }
    private static boolean blockedIn(JSONObject snapshot, String key) { JSONArray ops = snapshot.optJSONArray("operations"); for (int i = 0; ops != null && i < ops.length(); i++) { JSONObject op = ops.optJSONObject(i); if (op != null && key.equals(op.optString("entity_id")) && ("unknown".equals(op.optString("status")) || "sending".equals(op.optString("status")) || "frozen".equals(op.optString("status")) || "conflict".equals(op.optString("status")))) return true; } return false; }

    boolean requestCollapse() {
        if (active == null) return false; persist(); active.collapseRequested = true; if (active.dirty) save(active); maybeCollapse(active); return true;
    }
    private void maybeCollapse(Session s) { if (s.collapseRequested && canCollapse(s)) close(s); }
    private void close(Session s) {
        if (active != s) return; cancelLabelRead(); collapsedPages.add(s.category+":"+s.date);cancelAutosave(); binding = true; editor.clearFocus(); binding = false; sessions.remove(s.category + ":" + s.date); active = null; runtime.local.execute(() -> { try { runtime.repository.setUiState("notes_active:" + s.category + ":" + s.date, ""); } catch (Exception failure) { host.message("已保存正文，编辑位置尚未更新"); } }); cardsSignature = ""; bindEditor(); paintCards(); paintRetained();
    }
    private void remove(Session s) {
        if (s.deleting || s.saving || s.dirty || !blocked(s).isEmpty()) return;
        if (s.key.isEmpty()) { close(s); return; } s.deleting = true; if (active == s) paintEditor();
        runtime.local.execute(() -> { try { synchronized (runtime.repository) { if (blockedIn(runtime.repository.snapshot(), s.key)) throw new IllegalStateException("原保存结果待核对，未删除；正文保留。"); runtime.repository.remove(s.key); } main.post(() -> { s.deleting = false; if (!destroyed) { close(s); host.changed(); } }); } catch (Exception failure) { main.post(() -> { s.deleting = false; s.deleteRequested = false; s.error = "删除未完成，原文和草稿继续保留。"; if (!destroyed && active == s) paintEditor(); }); } });
    }

    private void paintCards() {
        if (state == null) return; List<JSONObject> notes = new ArrayList<>(), legacy = new ArrayList<>(); JSONObject rows = state.optJSONObject("entities");
        for (Iterator<String> it = rows.keys(); it.hasNext();) {
            JSONObject entry = rows.optJSONObject(it.next());
            JSONObject item = entry == null ? null : entry.optJSONObject("local");
            if (deleted(item) || entry.has("transition_archive_source") || !date.equals(item.optString("date"))
                    || active != null && active.key.equals(item.optString("entity_id"))) continue;
            if(!query.isEmpty()&&!item.optString("text").toLowerCase(java.util.Locale.ROOT).contains(query.toLowerCase(java.util.Locale.ROOT)))continue;
            if ("note_entry".equals(item.optString("source"))) notes.add(item);
            else if ("legacy_daily_note".equals(item.optString("source"))) legacy.add(item);
        }
        notes.sort(Comparator.comparing((JSONObject item) -> item.optString("created_at")).thenComparing(item -> item.optString("entity_id"))); legacy.sort(Comparator.comparing(item -> item.optString("entity_id")));
        try{JSONArray order=new JSONArray(state.getJSONObject("ui").optString(noteOrderKey(),"[]"));
            java.util.Map<String,Integer> positions=new java.util.HashMap<>();for(int i=0;i<order.length();i++)positions.put(order.getString(i),i);
            notes.sort(Comparator.comparingInt(item->positions.getOrDefault(item.optString("entity_id"),Integer.MAX_VALUE)));
        }catch(org.json.JSONException ignored){/* Fall back to chronological order. */}
        noteOrder.clear();for(JSONObject n:notes)noteOrder.add(n.optString("entity_id"));
        selection.keySet().retainAll(noteOrder);
        selectionBar.setText("已选 "+selection.size()+" 条 · 批量操作 ▾\n手柄排序仅本机");
        selectionBar.setVisibility(selection.isEmpty()?GONE:VISIBLE);
        notes.addAll(legacy);
        List<String> tags = new ArrayList<>();
        LabelRepository labels = new LabelRepository(runtime.repository);
        for (JSONObject item : notes) tags.add(cardLabels(item, labels));
        List<String> saved = new ArrayList<>();
        for (JSONObject item : notes) saved.add(savedState(item));
        String signature = page() + selection.keySet()+notes + state.optJSONObject("drafts") + tags + saved;
        if (!signature.equals(cardsSignature)) {
            cardsSignature = signature;
            savedList.removeAllViews();
            for (int i = 0; i < notes.size(); i++) {
                LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) layout.topMargin = dp(10);
                savedList.addView(savedCard(notes.get(i), tags.get(i), saved.get(i)), layout);
            }
        }
        empty.setVisibility(notes.isEmpty() && active == null ? VISIBLE : GONE);
    }
    private String cardLabels(JSONObject item, LabelRepository labels) {
        if ("legacy_daily_note".equals(item.optString("source"))) {
            return "work".equals(item.optString("category")) ? "工作" : "生活";
        }
        JSONObject info = labels.labelsForNote(state, item.optString("entity_id"));
        List<String> names = new ArrayList<>();
        JSONArray values = info.optJSONArray("labels");
        for (int i = 0; i < values.length(); i++) names.add(values.optString(i));
        if (!info.optBoolean("known") || info.optBoolean("stale")) names.add("标签待核实");
        return String.join(" · ", names);
    }

    /** Like a todo row and the website's note status: a card says when it is only on this phone or needs a decision. */
    private String savedState(JSONObject item) {
        if ("legacy_daily_note".equals(item.optString("source"))) return "";
        String key = item.optString("entity_id");
        JSONArray operations = state.optJSONArray("operations");
        for (int i = 0; operations != null && i < operations.length(); i++) {
            JSONObject op = operations.optJSONObject(i);
            if (op == null || !key.equals(op.optString("entity_id"))) continue;
            String status = op.optString("status");
            if ("conflict".equals(status)) return "有冲突 · 本机内容保留";
            if ("unknown".equals(status) || "sending".equals(status) || "frozen".equals(status)) return "保存结果待核对";
        }
        JSONObject saved = entry(key);
        return saved != null && saved.optBoolean("dirty") ? "已存本机 · 待同步" : "";
    }

    private View savedCard(JSONObject item, String tags, String savedState) {
        boolean legacy="legacy_daily_note".equals(item.optString("source"));
        LinearLayout rail=new LinearLayout(activity);rail.setGravity(Gravity.TOP);rail.setTag(item.optString("entity_id"));
        TextView time=label(stamp(item.optString("created_at",item.optString("updated_at"))),14,WorkbenchTheme.MUTED);
        time.setPadding(0,dp(16),dp(8),0);time.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        rail.addView(time,new LinearLayout.LayoutParams(-2,-2));
        LinearLayout card=column();card.setPadding(dp(16),dp(8),dp(16),dp(8));
        card.setBackground(WorkbenchTheme.surface(activity,WorkbenchTheme.SURFACE,16,false));
        rail.addView(card,new LinearLayout.LayoutParams(0,-2,1));
        String value=legacy&&hasDraft("edit:"+item.optString("entity_id"))?draft("edit:"+item.optString("entity_id")):item.optString("text");
        Button body=button(value,true);body.setSingleLine(false);body.setEllipsize(null);body.setMaxLines(Integer.MAX_VALUE);body.setTextSize(16);
        body.setGravity(Gravity.START|Gravity.CENTER_VERTICAL);body.setPadding(0,dp(4),0,dp(4));
        body.setContentDescription((legacy?"查看原有记录：":"编辑碎碎念：")+value);
        View.OnClickListener edit=v->{if(!legacy&&!selection.isEmpty())toggleNote(item);else open(item);};body.setOnClickListener(edit);card.setOnClickListener(edit);
        if(!legacy){View.OnLongClickListener menu=v->{toggleNote(item);return true;};card.setOnLongClickListener(menu);body.setOnLongClickListener(menu);}
        card.addView(body,new LinearLayout.LayoutParams(-1,-2));
        String detail=(legacy?"原有记录 · 只读  ":"")+tags;
        if(!savedState.isEmpty())detail=detail.isEmpty()?savedState:detail+" · "+savedState;
        if(!detail.isEmpty()){TextView labels=label(detail,14,WorkbenchTheme.MUTED);card.addView(labels);}
        if(!legacy&&!selection.isEmpty()){
            String id=item.optString("entity_id");boolean selected=selection.containsKey(id);
            card.setSelected(selected);if(selected)card.setBackground(WorkbenchTheme.surface(activity,WorkbenchTheme.ACCENT_MUTED,16,false));
            Button grip=button("☰",true);grip.setContentDescription("拖动排序，仅本机；点按可上移或下移");
            if(query.isEmpty()){
                grip.setOnLongClickListener(v->v.startDragAndDrop(android.content.ClipData.newPlainText("note",id),new View.DragShadowBuilder(v),id,0));
                grip.setOnClickListener(v->new AlertDialog.Builder(activity).setTitle("仅本机排序").setItems(new String[]{"上移","下移"},(d,i)->{
                    int pos=noteOrder.indexOf(id)+(i==0?-1:1);if(pos>=0&&pos<noteOrder.size())moveNote(id,noteOrder.get(pos));}).show());
                rail.setOnDragListener((v,event)->{
                    Object dragged=event.getLocalState();if(!(dragged instanceof String)||!noteOrder.contains(dragged))return false;
                    if(event.getAction()==android.view.DragEvent.ACTION_DROP)moveNote((String)dragged,id);return true;
                });rail.addView(grip,new LinearLayout.LayoutParams(dp(48),-2));
            }
        }
        return rail;
    }

    private void showNoteActions(View anchor, JSONObject note) {
        String key = note.optString("entity_id");
        JSONObject info = new LabelRepository(runtime.repository).labelsForNote(state, key);
        boolean known = info.optBoolean("known") && !info.optBoolean("stale");
        boolean inPool = IdeaPool.tagged(info);
        PopupMenu menu = new PopupMenu(activity, anchor);
        menu.getMenu().add(0, 9, 3,"碎碎念建议").setOnMenuItemClickListener(item->{new HistoryAssist(activity,runtime).noteSuggestions(note);return true;});
        menu.getMenu().add(0, 1, 0, !known ? "核对想法池标签" : inPool ? "移出想法池" : "放进想法池");
        menu.getMenu().add(0, 2, 1, "转成待办").setEnabled(known);
        menu.setOnMenuItemClickListener(action -> {
            if (action.getItemId() == 2) {
                ideas.openConversion(inPool ? key : null, note.optString("text"));
            } else if (!known) {
                open(note);
                chooseLabels();
            } else {
                runtime.local.execute(() -> {
                    try {
                        new IdeaPool(runtime.repository).setMembership(key, note, !inPool);
                        runtime.changed();
                        runtime.requestSync();
                        main.post(() -> {
                            if (!destroyed) host.message(inPool ? "已移出想法池" : "已放进想法池");
                        });
                    } catch (Exception failure) {
                        main.post(() -> {
                            if (!destroyed) host.message(failure.getMessage() == null ? "标签未更新" : failure.getMessage());
                        });
                    }
                });
            }
            return true;
        });
        menu.show();
    }
    private void paintRetained() {
        retained.removeAllViews();
        TreeSet<String> pages = new TreeSet<>();
        TreeSet<String> keys = new TreeSet<>(latestDrafts.keySet());
        JSONObject drafts = state.optJSONObject("drafts");
        if (drafts != null) keys.addAll(xyz.haoduoyu.personal.offline.JsonUtil.keys(drafts));
        for (String key : keys) {
            if (draft(key).isEmpty()) continue;
            String[] parts = key.split(":");
            if (key.startsWith("composer:life:") || key.startsWith("composer:work:")) {
                if (parts.length == 3 || parts.length == 4 && "labels".equals(parts[3])) {
                    pages.add(parts[1] + ":" + parts[2]);
                }
            } else if (key.startsWith("edit:")) {
                String entity = key.substring(5);
                if (entity.endsWith(":labels")) entity = entity.substring(0, entity.length() - 7);
                JSONObject item = row(entity);
                if (item != null && !deleted(item) && "note_entry".equals(item.optString("source"))) {
                    pages.add(item.optString("category") + ":" + item.optString("date"));
                }
            }
        }
        for (Session session : sessions.values()) {
            if (session.dirty || session.unknownCreate) pages.add(session.category + ":" + session.date);
        }
        for (String owner : new String[]{"life", "work"}) {
            if (hasPendingMarker(owner, date, "")) pages.add(owner + ":" + date);
        }
        if (active != null) pages.remove(active.category + ":" + active.date);
        retained.setVisibility(pages.isEmpty() ? GONE : VISIBLE);
        if (!pages.isEmpty()) retained.addView(label("保留的草稿", 13, WorkbenchTheme.MUTED));
        for (String page : pages) {
            String[] parts = page.split(":");
            Button restore = button(("work".equals(parts[0]) ? "工作草稿 · " : "生活草稿 · ") + parts[1], true);
            restore.setTag("notes-draft:" + page);
            restore.setOnClickListener(v -> openRetainedDraft(parts[0], parts[1]));
            retained.addView(restore);
        }
    }

    private void openRetainedDraft(String owner, String day) {
        if (!category.equals(owner) || !date.equals(day)) {
            host.navigate(owner, day);
            return;
        }
        persist();
        cancelAutosave();
        cancelLabelRead();
        state = runtime.repository.snapshot();
        active = sessions.get(page());
        if (active == null) {
            collapsedPages.remove(page());
            recover(owner);
        }
        cardsSignature = "";
        bindEditor();
        paintCards();
        paintRetained();
        schedule();
    }

    boolean canSwipeDay(){return "today".equals(selectedView)&&active==null;}
    void navigateDate(String value) { if (value.compareTo(today()) <= 0) host.navigate(category, value); }
    void persist() { if (active == null || runtime == null) return; active.selectionStart = Math.max(0, editor.getSelectionStart()); active.selectionEnd = Math.max(0, editor.getSelectionEnd()); if (active.dirty && !active.legacy && !active.unknownCreate && (!active.saving||active.revision!=active.savingRevision)) queueDraft(active); }
    void resume(){paused=false;}
    void pause() { ideas.pause(); voiceInput.dismiss(); persist(); paused = true; cancelAutosave(); cancelLabelRead(); }
    void dispose() { pause(); destroyed = true; main.removeCallbacksAndMessages(null); }
    void overlayDrafts(JSONObject snapshot)throws Exception{JSONObject drafts=snapshot.getJSONObject("drafts");for(Map.Entry<String,String> item:latestDrafts.entrySet())drafts.put(item.getKey(),item.getValue());}
    void saveState(Bundle out) {
        persist();
        out.putString("notes.view", selectedView);
        out.putString("notes.newLabel", newLabel.getText().toString());
        history.saveState(out);
        if (active == null) return;
        out.putBoolean("notes_open", true);
        out.putString("notes_category", active.category);
        out.putString("notes_date", active.date);
        out.putString("notes_slot", active.slot);
        out.putString("notes_key", active.key);
        out.putString("notes_action_token", active.actionToken);
        out.putString("notes_account", active.account);
        out.putString("notes_scope", active.scope);
        out.putString("notes_text", active.text);
        out.putBoolean("notes_dirty", active.dirty || active.saving);
        out.putInt("notes_selection_start", active.selectionStart);
        out.putInt("notes_selection_end", active.selectionEnd);
    }
    boolean hasOpenEditor() { return active != null; }
    /** A first website binding must not strand the currently open new writer's frozen identity. */
    boolean prepareInitialWebsiteRead() {
        if(active==null||!active.key.isEmpty())return true;
        Session current=active;
        if(current.dirty||current.saving||current.unknownCreate||current.invalidLabels||!current.text.isEmpty()||current.labels!=null){
            persist();if(current.dirty&&!current.saving)save(current);
            host.message("请先等当前新笔记存入本机，再读取网页；原输入和草稿保留。");return false;
        }
        requestCollapse();return active==null;
    }
    String activeDraftSlot() { return active == null ? "" : active.slot; }
    boolean isSaving() { return active != null && active.saving; }

    /** Local catalog only. Opening this never invents a remote scope or writes a v3 registry. */
    void chooseLabels() {
        if (runtime == null || active == null || active.legacy || active.saving) { host.message("先打开一条碎碎念，再选择本机标签"); return; }
        final Session s = active; final JSONObject info = s.key.isEmpty() ? null : new LabelRepository(runtime.repository).labelsForNote(runtime.repository.snapshot(), s.key);
        if (labelReadCancellation != null) { host.message("正在读取完整标签，可取消后继续编辑"); return; }
        if (info != null && (!info.optBoolean("known") || info.optBoolean("stale"))) {
            suppressBlur = true;
            AlertDialog prompt = new AlertDialog.Builder(activity).setTitle("完整标签待核实")
                    .setMessage("当前完整关联未知，不能把它当成空标签。读取只核对这条记录，不提交正文或标签待处理操作；现有草稿保留。")
                    .setPositiveButton("读取完整标签", (dialog, which) -> readFullLabels(s))
                    .setNegativeButton("取消", null).create();
            prompt.setOnDismissListener(dialog -> { if (labelReadCancellation == null) suppressBlur = false; }); prompt.show(); return;
        }
        try {
            JSONArray base = info == null ? null : NoteLabelsProtocol.normalizeLabels(info.getJSONArray("labels")); long version = info == null ? -1 : info.optLong("version", -1); boolean same = info == null || s.baseLabels != null && version == s.baseVersion && base.toString().equals(s.baseLabels.toString()); JSONArray initial = s.labels != null && same ? s.labels : base;
            TreeSet<String> names = new TreeSet<>(); JSONArray available = new LocalFeatureRepository(runtime.repository).availableLabelNames(); for (int i = 0; i < available.length(); i++) names.add(available.getString(i)); for (int i = 0; initial != null && i < initial.length(); i++) names.add(initial.getString(i)); names.add(IdeaPool.LABEL); String[] choices = names.toArray(new String[0]); boolean[] checked = new boolean[choices.length]; for (int i = 0; i < choices.length; i++) for (int j = 0; initial != null && j < initial.length(); j++) if (choices[i].equals(initial.optString(j))) checked[i] = true;
            suppressBlur = true; AlertDialog picker = new AlertDialog.Builder(activity).setTitle("当前碎碎念 · 本机标签").setMultiChoiceItems(choices, checked, (dialog, index, selected) -> checked[index] = selected).setPositiveButton("采用选择", (dialog, which) -> {
                try { JSONArray selected = new JSONArray(); for (int i = 0; i < choices.length; i++) if (checked[i]) selected.put(choices[i]); s.labelReadHold = false; s.labels = NoteLabelsProtocol.normalizeLabels(selected); s.baseLabels = base; s.baseVersion = version; s.invalidLabels = false; s.dirty = true; s.revision++; s.error = ""; String raw = info == null ? s.labels.toString() : new JSONObject().put("labels", s.labels).put("base_labels", base).put("base_version", version).toString(); latestDrafts.put(s.slot + ":labels", raw); runtime.queueDraft(s.slot + ":labels", raw, () -> host.message("标签草稿尚未落盘，原选择仍保留")); queueDraft(s); if (!destroyed && active == s) { paintEditor(); schedule(); } } catch (Exception invalid) { host.message("标签选择未完成，原正文和标签草稿保留"); }
            }).setNegativeButton("取消", null).create(); picker.setOnDismissListener(d -> suppressBlur = false); picker.show();
        } catch (Exception unavailable) { suppressBlur = false; host.message("本机标签目录无法读取，原资料没有重置"); }
    }
    private void readFullLabels(Session s) {
        if (destroyed || paused || active != s || s.saving || s.key.isEmpty()) return;
        cancelLabelRead(); persist(); cancelAutosave(); s.labelReadHold = true;
        final LabelSyncEngine.ReadCancellation token = new LabelSyncEngine.ReadCancellation();
        labelReadCancellation = token; suppressBlur = true;
        AlertDialog progress = new AlertDialog.Builder(activity).setTitle("读取完整标签")
                .setMessage("正在只读核对网站身份和这条记录。正文、标签草稿及待处理操作均保留。")
                .setNegativeButton("取消读取", (dialog, which) -> cancelLabelRead()).create();
        labelReadDialog = progress;
        progress.setOnDismissListener(dialog -> { if (labelReadDialog == progress) cancelLabelRead(); });
        progress.show();
        labelRead = NoteLabelsRuntime.readOnly(runtime, s.key, s.account, s.scope, token,
                () -> finishLabelRead(s, token, null), failure -> finishLabelRead(s, token, failure));
    }
    private void finishLabelRead(Session s, LabelSyncEngine.ReadCancellation token, Exception failure) {
        if (labelReadCancellation != token || token.isCancelled()) return;
        boolean current = !destroyed && !paused && active == s;
        JSONObject latest = runtime.repository.snapshot();
        current = current && s.account.equals(latest.optString("account_id")) && s.scope.equals(latest.optString("scope_id"));
        // A completion never applies a pending label draft, reopens a picker, or requests sync.
        labelRead = null; labelReadCancellation = null;
        AlertDialog progress = labelReadDialog; labelReadDialog = null;
        if (progress != null) progress.dismiss(); suppressBlur = false;
        if (!current) return;
        state = latest; paintEditor();
        if (failure == null) {
            JSONObject info = new LabelRepository(runtime.repository).labelsForNote(latest, s.key);
            host.message(info.optBoolean("known") && !info.optBoolean("stale")
                    ? "完整标签已读取，请再次选择当前碎碎念标签；原草稿保留"
                    : "网页标签已读取，但本机记录版本仍待核对；请先处理记录冲突或在设置中重新读取网页资料，原草稿保留");
        } else host.message("完整标签未读取：" + LabelSyncEngine.safe(failure) + "。可稍后重试；如记录已变化，请先在设置中重新读取网页资料。");
    }
    private void cancelLabelRead() {
        LabelSyncEngine.ReadCancellation token = labelReadCancellation; labelReadCancellation = null;
        if (token != null) token.cancel();
        java.util.concurrent.Future<?> pending = labelRead; labelRead = null; if (pending != null) pending.cancel(true);
        AlertDialog progress = labelReadDialog; labelReadDialog = null; if (progress != null) progress.dismiss();
        if (token != null || progress != null) suppressBlur = false;
    }
    void showLabelManager() {
        if (runtime == null) return;
        try { JSONArray labels = new LocalFeatureRepository(runtime.repository).labels(); String[] choices = new String[labels.length()]; for (int i = 0; i < labels.length(); i++) { JSONObject label = labels.getJSONObject(i); choices[i] = label.getString("name") + (label.getBoolean("archived") ? " · 已归档" : ""); }
            new AlertDialog.Builder(activity).setTitle("本机碎碎念标签").setItems(choices, (dialog, index) -> { JSONObject selected = labels.optJSONObject(index); if (selected == null) return; String name = selected.optString("name"); boolean archived = selected.optBoolean("archived"); new AlertDialog.Builder(activity).setTitle(name).setMessage("仅管理本机选择目录，不更改已有记录的标签关联。").setPositiveButton(archived ? "恢复标签" : "归档标签", (d, which) -> labelMutation(() -> { LocalFeatureRepository features = new LocalFeatureRepository(runtime.repository); if (archived) features.restoreLabel(name); else features.archiveLabel(name); })).setNegativeButton("取消", null).show(); }).setPositiveButton("添加标签", (dialog, which) -> { EditText name = new EditText(activity); name.setSingleLine(true); name.setTextSize(16); name.setHint("标签名称"); new AlertDialog.Builder(activity).setTitle("添加本机标签").setView(name).setPositiveButton("添加", (d, w) -> labelMutation(() -> new LocalFeatureRepository(runtime.repository).createLabel(name.getText().toString()))).setNegativeButton("取消", null).show(); }).setNegativeButton("关闭", null).show();
        } catch (Exception unavailable) { host.message("本机标签目录无法读取，原资料没有重置"); }
    }

    private void paintLabelRows() {
        labelRows.removeAllViews();
        try {
            JSONArray catalog = new LocalFeatureRepository(runtime.repository).labels();
            for (int i = 0; i < catalog.length(); i++) {
                JSONObject item = catalog.getJSONObject(i);
                String name = item.getString("name");
                boolean archived = item.getBoolean("archived");
                LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(dp(12), 0, dp(6), 0);
                row.setBackground(WorkbenchTheme.surface(activity, 0x91ffffff, 12, true));
                row.addView(label(name + (archived ? " · 已归档" : ""), 15, WorkbenchTheme.INK),
                        new LinearLayout.LayoutParams(0, -2, 1));
                Button action = button(archived ? "恢复" : "删除", true);
                action.setContentDescription((archived ? "恢复标签 " : "删除标签 ") + name);
                action.setOnClickListener(v -> confirmCatalogChange(name, archived));
                row.addView(action);
                LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-1, -2);
                layout.topMargin = dp(8);
                labelRows.addView(row, layout);
            }
        } catch (Exception unavailable) {
            labelRows.addView(label("本机标签暂时无法读取", 14, WorkbenchTheme.MUTED));
        }
    }

    private void addLocalLabel() {
        if (runtime == null) return;
        String name = newLabel.getText().toString();
        changeCatalog(features -> features.createLabel(name), () -> {
            if (name.contentEquals(newLabel.getText())) newLabel.setText("");
        });
    }

    private void confirmCatalogChange(String name, boolean archived) {
        new AlertDialog.Builder(activity).setTitle((archived ? "恢复标签 " : "删除标签 ") + name)
                .setMessage(archived ? "恢复后可在新记录中选择。" : "从可选标签中移除。已有记录的标签关联仍可查看。")
                .setPositiveButton(archived ? "恢复" : "删除", (dialog, which) -> changeCatalog(features -> {
                    if (archived) features.restoreLabel(name);
                    else features.archiveLabel(name);
                }, () -> {}))
                .setNegativeButton("取消", null).show();
    }

    private interface CatalogChange { void run(LocalFeatureRepository features) throws Exception; }

    private void changeCatalog(CatalogChange change, Runnable complete) {
        if (runtime == null) return;
        runtime.local.execute(() -> {
            try {
                change.run(new LocalFeatureRepository(runtime.repository));
                main.post(() -> {
                    if (destroyed) return;
                    complete.run();
                    if ("labels".equals(selectedView)) paintLabelRows();
                });
            } catch (Exception failure) {
                main.post(() -> { if (!destroyed) host.message("本机标签未更改，请核对标签名称后重试"); });
            }
        });
    }
    private interface Mutation { void run() throws Exception; }
    private void labelMutation(Mutation action) { runtime.local.execute(() -> { try { action.run(); if (!destroyed) main.post(host::changed); } catch (Exception failure) { host.message("本机标签未更改，原目录保留"); } }); }

    final class NoteEditText extends EditText {
        NoteEditText(Context context) { super(context); }
        boolean composing() { return BaseInputConnection.getComposingSpanStart(getText()) >= 0 || BaseInputConnection.getComposingSpanEnd(getText()) >= 0; }
        @Override public InputConnection onCreateInputConnection(EditorInfo attributes) { InputConnection original = super.onCreateInputConnection(attributes); if (original == null) return null; return new InputConnectionWrapper(original, false) {
            @Override public boolean finishComposingText() { boolean result = super.finishComposingText(); main.post(() -> { paintEditor(); schedule(); }); return result; }
            @Override public boolean commitText(CharSequence text, int cursor) { boolean result = super.commitText(text, cursor); main.post(() -> { paintEditor(); schedule(); }); return result; }
        }; }
    }

}

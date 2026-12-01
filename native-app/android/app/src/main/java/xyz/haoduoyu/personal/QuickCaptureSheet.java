package xyz.haoduoyu.personal;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.*;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.FutureTodoTimes;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

/** One editor keeps its text when switching destinations. A save consumes its own draft slot. */
final class QuickCaptureSheet {
    final BottomSheetDialog dialog;
    final EditText editor;
    final com.google.android.material.button.MaterialButton note;
    final LinearLayout labels;
    private final String day, scope, account, category;
    final String slot;
    boolean submitted;
    private final boolean future;
    private final Activity activity;
    private final OfflineRuntime runtime;
    private final NativeVoiceInput voice;
    private final Button save;
    private boolean busy;

    QuickCaptureSheet(Activity activity, OfflineRuntime runtime, NativeVoiceInput voice, boolean notes,
                      String day, String category, boolean future, String legacySlot, String legacyText, boolean keyboard, java.util.function.Consumer<String> mirror, Bundle restored) throws Exception {
        this.activity = activity;
        this.runtime = runtime;
        this.voice = voice;
        this.day = day; this.category=category; this.future=future;
        JSONObject state = runtime.repository.snapshot();
        scope = state.optString("scope_id");
        account = state.optString("account_id");
        String quickSlot="quick:" + account + ":" + scope + ":" + day + (future ? ":future" : "");
        slot=restored!=null ? restored.getString("quick_slot",quickSlot) :
                !legacyText.isEmpty() ? legacySlot : quickSlot;
        LinearLayout panel=WorkbenchChrome.panel(activity,"快速记录");
        int space=WorkbenchTheme.dp(activity,16);
        com.google.android.material.button.MaterialButtonToggleGroup types=new com.google.android.material.button.MaterialButtonToggleGroup(activity);
        types.setSingleSelection(true);
        types.setSelectionRequired(true);
        com.google.android.material.button.MaterialButton todo=type(types,"待办");
        note=type(types,"碎碎念");
        types.check((notes ? note : todo).getId());
        panel.addView(types);
        editor = new EditText(activity);
        editor.setHint("记下此刻的事");
        editor.setTextColor(activity.getColor(R.color.color_text));
        editor.setHintTextColor(activity.getColor(R.color.color_text_secondary));editor.setTextSize(16);
        editor.setMinLines(3);
        editor.setText(slot.equals(legacySlot) ? legacyText : runtime.repository.draft(slot));
        int end = editor.length();
        int start = restored == null ? end : restored.getInt("quick_selection_start",end);
        int finish = restored == null ? end : restored.getInt("quick_selection_end",end);
        editor.setSelection(Math.max(0,Math.min(end,start)),Math.max(0,Math.min(end,finish)));
        editor.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        editor.setPadding(space,space,WorkbenchTheme.dp(activity,56),space);
        editor.setBackground(WorkbenchTheme.input(activity,WorkbenchTheme.SURFACE));
        editor.setContentDescription("快记正文");
        FrameLayout input=new FrameLayout(activity);
        input.addView(editor,new FrameLayout.LayoutParams(-1,-2));
        Button mic=new Button(activity);
        WorkbenchChrome.iconButton(mic,"mic","语音输入",WorkbenchTheme.MUTED);
        mic.setOnClickListener(v->record(false));
        int touch=WorkbenchTheme.dp(activity,48);
        input.addView(mic,new FrameLayout.LayoutParams(touch,touch,android.view.Gravity.END|android.view.Gravity.BOTTOM));
        LinearLayout.LayoutParams inputLayout=new LinearLayout.LayoutParams(-1,-2);
        inputLayout.setMargins(0,space,0,space);panel.addView(input,inputLayout);
        labels = new LinearLayout(activity);
        HorizontalScrollView strip = new HorizontalScrollView(activity);
        strip.setHorizontalScrollBarEnabled(false);
        strip.addView(labels);
        panel.addView(strip);
        JSONArray names = new LocalFeatureRepository(runtime.repository).availableLabelNames();
        for (int i=0; i<names.length(); i++) {
            com.google.android.material.chip.Chip choice = new com.google.android.material.chip.Chip(activity);
            choice.setCheckable(true);choice.setEnsureMinTouchTargetSize(true);
            choice.setCheckedIconVisible(true);choice.setCheckedIconTint(android.content.res.ColorStateList.valueOf(activity.getColor(R.color.color_primary)));choice.setTextColor(activity.getColor(R.color.color_text));
            choice.setChipBackgroundColor(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked},{}},new int[]{activity.getColor(R.color.color_primary_muted),activity.getColor(R.color.color_background)}));
            String name = names.getString(i);
            choice.setText(name);
            choice.setMinimumHeight(WorkbenchTheme.dp(activity,48));
            choice.setChecked(restored != null && restored.getBoolean("quick_label:" + name));
            LinearLayout.LayoutParams chipLayout=new LinearLayout.LayoutParams(-2,-2);
            chipLayout.setMarginEnd(WorkbenchTheme.dp(activity,8));labels.addView(choice,chipLayout);
        }
        strip.setVisibility(notes ? View.VISIBLE : View.GONE);
        types.addOnButtonCheckedListener((group,id,checked)->strip.setVisibility(note.isChecked()?View.VISIBLE:View.GONE));
        save=new Button(activity);save.setText("保存");WorkbenchChrome.primary(save);
        save.setOnClickListener(v->submit());panel.addView(save);
        dialog=WorkbenchChrome.sheet(activity,panel,"快速记录");
        if(keyboard)dialog.setOnShowListener(shown->{
            editor.requestFocus();
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    |android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
            editor.post(()->activity.getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(editor,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT));
        });
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
            public void onTextChanged(CharSequence text,int start,int before,int count) {
                if(slot.equals(legacySlot))mirror.accept(text.toString());
                runtime.queueDraft(slot,text.toString(),()->activity.runOnUiThread(()->editor.setError("草稿未保存，请保留原文")));
            }
            public void afterTextChanged(Editable value) {}
        });
    }

    private com.google.android.material.button.MaterialButton type(com.google.android.material.button.MaterialButtonToggleGroup group,String label) {
        com.google.android.material.button.MaterialButton b=new com.google.android.material.button.MaterialButton(activity,null,com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setId(View.generateViewId());b.setCheckable(true);b.setText(label);b.setAllCaps(false);b.setTextSize(16);
        b.setTextColor(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked},{}},
                new int[]{activity.getColor(R.color.color_primary),activity.getColor(R.color.color_text_secondary)}));
        b.setBackgroundTintList(new android.content.res.ColorStateList(new int[][]{{android.R.attr.state_checked},{}},
                new int[]{activity.getColor(R.color.color_primary_muted),activity.getColor(R.color.color_surface)}));
        b.setStrokeColor(android.content.res.ColorStateList.valueOf(activity.getColor(R.color.color_outline)));
        b.setMinWidth(0);b.setMinimumHeight(WorkbenchTheme.dp(activity,48));
        group.addView(b,new LinearLayout.LayoutParams(0,-2,1));return b;
    }

    void record(boolean start) {
        boolean todo = !note.isChecked();
        voice.open(editor,todo,()->dialog.isShowing() && !busy && todo != note.isChecked(),start);
    }

    void saveState(Bundle out) {
        if (!dialog.isShowing()) return;
        out.putString("quick_day",day);out.putString("quick_slot",slot);
        out.putString("quick_category",category);out.putBoolean("quick_future",future);
        out.putBoolean("quick_note",note.isChecked());
        out.putInt("quick_selection_start", editor.getSelectionStart());
        out.putInt("quick_selection_end", editor.getSelectionEnd());
        for (int i=0;i<labels.getChildCount();i++) {
            CheckBox box=(CheckBox)labels.getChildAt(i);
            out.putBoolean("quick_label:"+box.getText(),box.isChecked());
        }
    }

    private void submit() {
        String value=editor.getText().toString();
        boolean isNote=note.isChecked();
        if(value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65536){editor.setError("内容超过 64 KiB，请拆分保存");return;}
        if (busy || value.trim().isEmpty()) { editor.setError("请先输入内容"); return; }
        JSONArray tags=new JSONArray();
        for (int i=0;isNote && i<labels.getChildCount();i++) {
            CheckBox box=(CheckBox)labels.getChildAt(i);
            if (box.isChecked()) tags.put(box.getText().toString());
        }
        busy=true;
        save.setEnabled(false);
        editor.setEnabled(false);
        dialog.setCancelable(false);
        runtime.local.execute(()->{
            try {
                synchronized(runtime.repository) {
                    JSONObject state=runtime.repository.snapshot();
                    if (!scope.equals(state.optString("scope_id")) || !account.equals(state.optString("account_id")))
                        throw new IllegalStateException("工作台已切换，请核对草稿");
                    JSONObject body=new JSONObject().put("text",isNote ? value : value.trim());
                    if (isNote && tags.length()>0) body.put("labels",tags);
                    if(!isNote && value.trim().length()>500)throw new IllegalArgumentException("待办最多 500 个字符");
                    FutureTodoTimes.Counted repeat=future && !isNote ? FutureTodoTimes.read(value.trim()) : null;
                    if(repeat!=null)runtime.repository.createCountedFutureTodos(repeat.text,repeat.repeat,repeat.times,slot);
                    else runtime.repository.createFromDraft(isNote?"note_entry":future?"unscheduled_todo":"todo",isNote?category:null,!isNote&&future?null:day,body,slot);
                }
                runtime.changed();
                runtime.requestSync();
                activity.runOnUiThread(()->{submitted=true;dialog.dismiss();});
            } catch(Exception failed) {
                activity.runOnUiThread(()->{
                    busy=false;
                    editor.setEnabled(true);
                    save.setEnabled(true);
                    dialog.setCancelable(true);
                    editor.setError(failed.getMessage());
                });
            }
        });
    }
}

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
import xyz.haoduoyu.personal.offline.OfflineRuntime;

/** One editor keeps its text when switching destinations. A save consumes its own draft slot. */
final class QuickCaptureSheet {
    final BottomSheetDialog dialog;
    final EditText editor;
    final RadioButton note;
    final LinearLayout labels;
    private final String day, slot, scope, account;
    private final Activity activity;
    private final OfflineRuntime runtime;
    private final NativeVoiceInput voice;
    private final Button save;
    private boolean busy;

    QuickCaptureSheet(Activity activity, OfflineRuntime runtime, NativeVoiceInput voice, boolean notes,
                      String day, Bundle restored) throws Exception {
        this.activity = activity;
        this.runtime = runtime;
        this.voice = voice;
        this.day = day;
        JSONObject state = runtime.repository.snapshot();
        scope = state.optString("scope_id");
        account = state.optString("account_id");
        slot = "quick:" + account + ":" + scope + ":" + day;
        dialog = new BottomSheetDialog(activity);
        LinearLayout panel = new LinearLayout(activity);
        panel.setOrientation(LinearLayout.VERTICAL);
        int space = activity.getResources().getDimensionPixelSize(R.dimen.space_page);
        int section = activity.getResources().getDimensionPixelSize(R.dimen.space_section);
        panel.setPadding(section,space,section,section);
        panel.setBackground(WorkbenchTheme.surface(activity,WorkbenchTheme.SURFACE,24,false));
        TextView title = new TextView(activity);
        title.setText("快速记录");
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, activity.getResources().getDimension(R.dimen.type_heading));
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setTextColor(activity.getColor(R.color.color_text));
        if (android.os.Build.VERSION.SDK_INT >= 28) title.setAccessibilityHeading(true);
        panel.addView(title);
        RadioGroup types = new RadioGroup(activity);
        types.setOrientation(LinearLayout.HORIZONTAL);
        RadioButton todo = type(types,"待办");
        note = type(types,"碎碎念");
        (notes ? note : todo).setChecked(true);
        panel.addView(types);
        editor = new EditText(activity);
        editor.setHint("记下此刻的事");
        editor.setMinLines(3);
        editor.setText(runtime.repository.draft(slot));
        int end = editor.length();
        int start = restored == null ? end : restored.getInt("quick_selection_start",end);
        int finish = restored == null ? end : restored.getInt("quick_selection_end",end);
        editor.setSelection(Math.max(0,Math.min(end,start)),Math.max(0,Math.min(end,finish)));
        editor.setGravity(android.view.Gravity.TOP | android.view.Gravity.START);
        editor.setPadding(space,space,space,space);
        editor.setBackground(WorkbenchTheme.input(activity,WorkbenchTheme.SURFACE));
        editor.setContentDescription("快记正文");
        panel.addView(editor);
        labels = new LinearLayout(activity);
        HorizontalScrollView strip = new HorizontalScrollView(activity);
        strip.addView(labels);
        panel.addView(strip);
        JSONArray names = new LocalFeatureRepository(runtime.repository).availableLabelNames();
        for (int i=0; i<names.length(); i++) {
            CheckBox choice = new CheckBox(activity);
            String name = names.getString(i);
            choice.setText(name);
            choice.setMinimumHeight(WorkbenchTheme.dp(activity,48));
            choice.setChecked(restored != null && restored.getBoolean("quick_label:" + name));
            labels.addView(choice);
        }
        strip.setVisibility(notes ? View.VISIBLE : View.GONE);
        types.setOnCheckedChangeListener((group,id) -> strip.setVisibility(note.isChecked() ? View.VISIBLE : View.GONE));
        Button mic = new Button(activity);
        mic.setText("语音输入");
        WorkbenchTheme.button(mic);
        mic.setOnClickListener(v -> record(false));
        panel.addView(mic);
        save = new Button(activity);
        save.setText("保存记录");
        WorkbenchTheme.button(save);
        save.setBackground(WorkbenchTheme.surface(activity,WorkbenchTheme.ACCENT_MUTED,16,false));
        save.setOnClickListener(v -> submit());
        panel.addView(save);
        ScrollView scroll = new ScrollView(activity);
        scroll.addView(panel);
        dialog.setContentView(scroll);
        dialog.setTitle("快速记录");
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence text,int start,int count,int after) {}
            public void onTextChanged(CharSequence text,int start,int before,int count) {
                runtime.queueDraft(slot,text.toString(),()->activity.runOnUiThread(()->editor.setError("草稿未保存，请保留原文")));
            }
            public void afterTextChanged(Editable value) {}
        });
    }

    private RadioButton type(RadioGroup group,String label) {
        RadioButton button = new RadioButton(activity);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setMinimumHeight(WorkbenchTheme.dp(activity,48));
        group.addView(button);
        return button;
    }

    void record(boolean start) {
        boolean todo = !note.isChecked();
        voice.open(editor,todo,()->dialog.isShowing() && !busy && todo != note.isChecked(),start);
    }

    void saveState(Bundle out) {
        if (!dialog.isShowing()) return;
        out.putString("quick_day",day);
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
                    runtime.repository.createFromDraft(isNote?"note_entry":"todo",isNote?"life":null,day,body,slot);
                }
                runtime.changed();
                runtime.requestSync();
                activity.runOnUiThread(dialog::dismiss);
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

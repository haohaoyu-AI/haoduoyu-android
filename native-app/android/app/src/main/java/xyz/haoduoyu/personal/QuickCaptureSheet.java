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
        Button assist=new Button(activity);assist.setText(notes?"碎碎念建议":"智能解析与指令");
        WorkbenchTheme.button(assist);assist.setOnClickListener(v->analyze());
        types.addOnButtonCheckedListener((group,id,checked)->assist.setText(note.isChecked()?"碎碎念建议":"智能解析与指令"));
        panel.addView(assist);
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

    private boolean analyzing;
    private void analyze(){
        String input=editor.getText().toString().trim();boolean isNote=note.isChecked();
        if(busy||analyzing||input.isEmpty()){editor.setError("请先输入内容，或等待上一次分析");return;}
        JSONObject state=runtime.repository.snapshot();
        java.util.List<JSONObject> rows=WebsiteAssist.candidates(state,day);
        new android.app.AlertDialog.Builder(activity).setTitle(isNote?"向网站请求碎碎念建议":"向网站请求待办建议")
                .setMessage(isNote?"发送当前文字和标签供分析。建议会先显示给你选择。":"发送当前文字及最多 "+rows.size()+" 项候选待办供网站匹配。你确认后才执行。")
                .setNegativeButton("取消",null).setPositiveButton("分析",(d,w)->{
                    analyzing=true;
                    JSONArray all=new JSONArray(),current=new JSONArray();
                    for(int i=0;i<labels.getChildCount();i++){CheckBox b=(CheckBox)labels.getChildAt(i);all.put(b.getText().toString());if(b.isChecked())current.put(b.getText().toString());}
                    WebsiteAssist.query(activity,runtime,state,api->isNote?WebsiteAssist.post(api,"/note-suggest",
                            new JSONObject().put("text",input).put("labels",all).put("current",current)):
                            WebsiteAssist.readTodo(api,input,future,rows),p->{
                        analyzing=false;if(!dialog.isShowing()||busy||isNote!=note.isChecked()||!input.equals(editor.getText().toString().trim()))return;
                        if(isNote)reviewNoteSuggestions(p,input,state);else confirmSuggestion(p,rows,input,false);
                    },reason->{analyzing=false;editor.setError(reason);});
                }).show();
    }
    private void reviewNoteSuggestions(JSONObject p,String input,JSONObject state){
        java.util.List<String> choices=new java.util.ArrayList<>();
        java.util.List<Runnable> use=new java.util.ArrayList<>();
        JSONArray tags=p.optJSONArray("labels"),todos=p.optJSONArray("todos");
        if(todos==null){todos=new JSONArray();if(p.optJSONObject("todo")!=null)todos.put(p.optJSONObject("todo"));}
        for(int i=0;i<todos.length();i++){JSONObject item=todos.optJSONObject(i);if(item==null||item.optString("text").trim().isEmpty())continue;
            choices.add("转成待办 · "+item.optString("text"));use.add(()->confirmSuggestion(item,java.util.Collections.emptyList(),input,true));}
        for(int i=0;tags!=null&&i<tags.length();i++){String tag=tags.optString(i);
            for(int j=0;j<labels.getChildCount();j++){CheckBox b=(CheckBox)labels.getChildAt(j);
                if(tag.contentEquals(b.getText())&&!b.isChecked()){choices.add("选用标签 · "+tag);use.add(()->b.setChecked(true));break;}}}
        if(choices.isEmpty()){editor.setError("网站没有建议，可以直接保存原文");return;}
        new android.app.AlertDialog.Builder(activity).setTitle("选择一条建议").setItems(choices.toArray(new String[0]),(d,i)->use.get(i).run()).setNegativeButton("保留原文",null).show();
    }
    private final java.util.Set<String> acceptedNotes=new java.util.HashSet<>();
    private void confirmSuggestion(JSONObject p,java.util.List<JSONObject> rows,String input,boolean keepNote){
        String action=p.optString("action","");JSONObject target=null;
        for(JSONObject row:rows)if(row.optString("source_id").equals(p.optString("id")))target=row;
        if(!action.isEmpty()&&(target==null||!("delete".equals(action)||"complete".equals(action)||"reschedule".equals(action)))){editor.setError("网站未匹配到当前待办");return;}
        JSONObject shown=target;
        String title="delete".equals(action)?"删除待办":"complete".equals(action)?"标记完成":"reschedule".equals(action)?"调整日期或周期":"新建待办";
        String dest=WebsiteAssist.destination(p,day,future&&!keepNote);
        String desc=(shown==null?p.optString("text"):shown.optString("text"))+("\n"+(action.isEmpty()||"reschedule".equals(action)?dest:shown.isNull("date")?"未来待办":shown.optString("date")));
        if(!p.isNull("count"))desc+=" · "+p.optString("count")+" 次";
        String token=input+"\n"+p.toString();
        if(keepNote&&acceptedNotes.contains(token)){editor.setError("这条建议已转成待办");return;}
        new android.app.AlertDialog.Builder(activity).setTitle(title).setMessage(desc).setNegativeButton("取消",null)
                .setPositiveButton("确认"+title,(d,w)->{
                    if(busy||!dialog.isShowing()||!input.equals(editor.getText().toString().trim()))return;
                    busy=true;editor.setEnabled(false);save.setEnabled(false);dialog.setCancelable(false);
                    runtime.local.execute(()->{try{
                        runtime.repository.applySuggestion(p,shown,day,future&&!keepNote,account,scope,keepNote?null:slot);
                        runtime.changed();runtime.requestSync();
                        activity.runOnUiThread(()->{if(keepNote){acceptedNotes.add(token);unlockAssist();WebsiteAssist.message(activity,"待办已保存，碎碎念原文仍在");}
                            else{submitted=true;dialog.dismiss();}});
                    }catch(Exception failure){activity.runOnUiThread(()->{unlockAssist();editor.setError(failure.getMessage());});}});
                }).show();
    }
    private void unlockAssist(){busy=false;editor.setEnabled(true);save.setEnabled(true);dialog.setCancelable(true);}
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

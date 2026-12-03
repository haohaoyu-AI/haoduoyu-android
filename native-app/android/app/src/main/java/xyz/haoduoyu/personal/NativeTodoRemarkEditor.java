package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.View;
import android.view.KeyEvent;
import android.widget.EditText;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.LocalFeatureRepository;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import xyz.haoduoyu.personal.offline.TodoRemarks;
import java.util.function.Consumer;

/** One daily-todo target per editor. UI callbacks cannot dismiss newer typing or a replacement Activity. */
final class NativeTodoRemarkEditor {
    private static final String STATE="native_todo_remark_editor", PENDING="native_todo_remark_pending";
    private final Activity activity;
    private final OfflineRuntime runtime;
    private final LocalFeatureRepository features;
    private final Runnable changed;
    private final Consumer<String> copy;
    private AlertDialog dialog, reviewDialog;
    private Button review;
    private EditText input;
    private TextView message, counter;
    private TodoRemarks.Draft draft, pending;
    private boolean saving, disposed;

    NativeTodoRemarkEditor(Activity owner, OfflineRuntime runtime, LocalFeatureRepository features,
                           Runnable changed, Consumer<String> copy) {
        this.activity=owner;this.runtime=runtime;this.features=features;this.changed=changed;this.copy=copy;
    }
    boolean isSaving(){return saving;}
    void open(JSONObject row) {
        if(disposed || isShowing())return;
        try{
            String key=row.getString("entity_id"),date=row.getString("date");
            JSONObject state=runtime.repository.snapshot(),note=features.todoRemark(key,date);
            TodoRemarks.Draft current=new TodoRemarks.Draft(key,date,state.getString("account_id"),state.getString("scope_id"),note.getLong("version"),note.getString("text"));
            if(runtime.repository.containsDraft(current.slot())){
                current=TodoRemarks.Draft.decode(runtime.repository.draft(current.slot()));
                requireSameTarget(current,key,date,state);
            }
            show(current);
        }catch(Exception failure){showFailure(failure);}
    }
    void restore(Bundle state) {
        if(state==null || !state.containsKey(STATE) || disposed)return;
        try{
            TodoRemarks.Draft restored=TodoRemarks.Draft.decode(state.getString(STATE));
            JSONObject currentState=runtime.repository.snapshot();requireSameTarget(restored,restored.key,restored.date,currentState);
            TodoRemarks.Draft submitted=state.containsKey(PENDING)?TodoRemarks.Draft.decode(state.getString(PENDING)):null;
            JSONObject note=features.todoRemark(restored.key,restored.date);
            if(submitted!=null){
                requireSameTarget(submitted,restored.key,restored.date,currentState);
                boolean committed=submitted.token.equals(note.optString("last_token"))
                        || !runtime.repository.containsDraft(submitted.slot()) && submitted.version==note.getLong("version") && submitted.text.equals(note.getString("text"));
                if(committed){
                    if(restored.token.equals(submitted.token))return;
                    restored=restored.rebase(note.getLong("version"));
                }
            }
            show(restored);persist();
        }catch(Exception failure){showFailure(failure);}
    }
    private static void requireSameTarget(TodoRemarks.Draft value,String key,String date,JSONObject state) throws Exception {
        if(!key.equals(value.key) || !date.equals(value.date) || !value.account.equals(state.getString("account_id")) || !value.scope.equals(state.getString("scope_id")))
            throw new IllegalStateException("备注草稿的待办、日期或工作台身份不一致；原草稿保留，未移入其他记录");
    }
    private boolean isShowing(){return dialog!=null && dialog.isShowing();}
    private int dp(int size){return Math.round(size*activity.getResources().getDisplayMetrics().density);}
    private TextView text(String value,int color){TextView view=new TextView(activity);view.setText(value);view.setTextColor(color);view.setTextSize(13);return view;}
    private void show(TodoRemarks.Draft value) {
        draft=value;pending=null;saving=false;
        LinearLayout body=new LinearLayout(activity);body.setOrientation(LinearLayout.VERTICAL);body.setPadding(dp(20),dp(8),dp(20),dp(12));
        TextView notice=text("本机备注，仅保存在此设备及本机备份，不同步到网页版。",WorkbenchTheme.MUTED);notice.setPadding(0,0,0,dp(12));body.addView(notice);
        input=new EditText(activity);input.setTag("todo-remark-input");input.setHint("备注或未完成原因");input.setContentDescription("备注或未完成原因");input.setTextColor(WorkbenchTheme.color(input.getContext(),WorkbenchTheme.INK));input.setHintTextColor(WorkbenchTheme.color(input.getContext(),WorkbenchTheme.MUTED));input.setTextSize(16);
        input.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);input.setMinLines(5);input.setMaxLines(12);input.setGravity(android.view.Gravity.TOP);
        // No LengthFilter: rejected paste/Unicode must remain visible and recoverable, not silently truncated.
        input.setText(value.text);body.addView(input,new LinearLayout.LayoutParams(-1,-2));
        counter=text("",WorkbenchTheme.MUTED);counter.setTag("todo-remark-count");body.addView(counter);
        message=text("",WorkbenchTheme.ACCENT);message.setTag("todo-remark-message");message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);message.setPadding(0,dp(8),0,0);body.addView(message);
        review=new Button(activity);review.setText("核对当前备注");review.setAllCaps(false);review.setTag("todo-remark-review");review.setVisibility(View.GONE);body.addView(review);
        ScrollView scroll=new ScrollView(activity);scroll.setFillViewport(true);scroll.addView(body);
        dialog=new AlertDialog.Builder(activity).setTitle("待办备注").setView(scroll).setPositiveButton("保存",null)
                .setNegativeButton("保留草稿",null).setNeutralButton("复制内容",null).create();
        AlertDialog opening=dialog;
        dialog.setCancelable(false);dialog.setCanceledOnTouchOutside(false);
        dialog.setOnKeyListener((ignored,key,event)->{if(key!=KeyEvent.KEYCODE_BACK)return false;if(event.getAction()==KeyEvent.ACTION_UP)requestClose();return true;});
        input.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence s,int start,int count,int after){}public void onTextChanged(CharSequence s,int start,int before,int count){
            if(disposed || dialog!=opening)return;draft=draft.withText(s.toString());updateCount();persist();
        }public void afterTextChanged(Editable value){}});
        dialog.setOnDismissListener(ignored->{if(dialog==opening){pause();dialog=null;input=null;draft=null;pending=null;saving=false;}});
        dialog.setOnShowListener(ignored->{opening.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->save());opening.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->copy.accept(input.getText().toString()));opening.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener(v->requestClose());});
        dialog.show();updateCount();input.setSelection(input.length());
        if(runtime.repository.containsDraft(value.slot()))message.setText("已恢复这项待办的本机备注草稿。");
        offerConflictReview();
    }
    private void updateCount(){if(counter!=null && draft!=null)counter.setText(draft.text.length()+" / 4000");}
    private void persist(){
        if(draft==null || disposed)return;
        final TodoRemarks.Draft frozen=draft;final AlertDialog target=dialog;
        try{runtime.queueDraft(frozen.slot(),frozen.encode(),()->{
            if(!disposed && dialog==target && draft!=null && frozen.token.equals(draft.token))message.setText("备注草稿尚未落盘，请保留当前输入或复制后重试。");
        });}catch(Exception failure){if(message!=null)message.setText("草稿尚未落盘，请复制保留："+safe(failure));}
    }
    private void save(){
        if(saving || draft==null || disposed)return;
        try{TodoRemarks.requireText(draft.text);}catch(Exception failure){persist();message.setText(safe(failure));return;}
        final TodoRemarks.Draft frozen=draft;final AlertDialog target=dialog;
        pending=frozen;saving=true;target.setCancelable(false);target.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);target.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);message.setText("正在保存本机备注…");
        // A barrier in the same process-wide serial owner flushes this revision before its save.
        persist();
        runtime.local.execute(()->{
            try{
                TodoRemarks.Saved saved=features.saveTodoRemark(frozen);
                activity.runOnUiThread(()->{
                    if(disposed || dialog!=target)return;
                    saving=false;pending=null;target.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);changed.run();
                    if(draft.token.equals(frozen.token)){
                        // Dismiss must not re-enqueue a consumed editor revision.
                        draft=null;target.dismiss();
                    }else{
                        draft=draft.rebase(saved.version);review.setVisibility(View.GONE);persist();target.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                        message.setText("上一份备注已存本机；新输入已保留，点击保存可继续更新。");
                    }
                });
            }catch(Exception failure){activity.runOnUiThread(()->{
                if(disposed || dialog!=target)return;saving=false;target.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);target.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);message.setText("保存未完成，输入已保留："+safe(failure));offerConflictReview();
            });}
        });
    }
    /** An explicit review is required before rebasing an old window's draft over newer local text. */
    private void offerConflictReview(){
        if(draft==null || review==null)return;
        try{
            JSONObject current=features.todoRemark(draft.key,draft.date);
            if(current.getLong("version")==draft.version){review.setVisibility(View.GONE);return;}
            review.setVisibility(View.VISIBLE);review.setOnClickListener(v->{
                try{
                    JSONObject latest=features.todoRemark(draft.key,draft.date);final long version=latest.getLong("version");final AlertDialog target=dialog;
                    reviewDialog=new AlertDialog.Builder(activity).setTitle("核对本机备注")
                            .setMessage("当前已保存的备注：\n"+latest.getString("text")+"\n\n这份草稿：\n"+draft.text+"\n\n确认后会用这份草稿更新当前备注。")
                            .setPositiveButton("用这份草稿更新",(ignored,which)->{
                                if(disposed || dialog!=target || draft==null)return;
                                draft=draft.rebase(version);persist();review.setVisibility(View.GONE);save();
                            }).setNegativeButton("返回草稿",null).show();
                }catch(Exception failure){message.setText("核对未完成，草稿保留："+safe(failure));}
            });
        }catch(Exception ignored){/* Unknown sidecar formats remain unchanged and copyable. */}
    }

    void pause(){if(draft!=null && (pending==null || !draft.token.equals(pending.token)))persist();}
    void saveState(Bundle out){
        if(!isShowing() || draft==null)return;
        try{out.putString(STATE,draft.encode());if(pending!=null)out.putString(PENDING,pending.encode());}
        catch(Exception failure){if(message!=null)message.setText("恢复信息尚未保存，请先复制保留："+safe(failure));}
    }
    /** Close/Back acknowledges a durable draft, rather than hiding an input after a failed write. */
    boolean requestClose(){
        if(!isShowing())return false;
        if(saving || draft==null)return true;
        final TodoRemarks.Draft frozen=draft;final AlertDialog target=dialog;
        saving=true;target.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);target.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
        persist();
        runtime.local.execute(()->{
            Exception failed=null;
            try{if(!frozen.encode().equals(runtime.repository.draft(frozen.slot())))throw new IllegalStateException("备注草稿尚未落盘，请保留输入或复制后重试");}
            catch(Exception failure){failed=failure;}
            final Exception outcome=failed;
            activity.runOnUiThread(()->{
                if(disposed || dialog!=target)return;saving=false;
                target.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);target.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                if(outcome!=null){message.setText(safe(outcome));return;}
                if(draft.token.equals(frozen.token)){draft=null;target.dismiss();}
                else message.setText("新输入已保留，请再次点击保留草稿。");
            });
        });
        return true;
    }
    void dismiss(){requestClose();}
    void dispose(){pause();disposed=true;if(reviewDialog!=null)reviewDialog.dismiss();if(dialog!=null)dialog.dismiss();}
    private void showFailure(Exception failure){if(!disposed)new AlertDialog.Builder(activity).setTitle("备注草稿已保留").setMessage(safe(failure)).setPositiveButton("关闭",null).show();}
    private static String safe(Exception failure){String message=failure.getMessage();return message==null?"本机存储暂时不可用":message;}
}

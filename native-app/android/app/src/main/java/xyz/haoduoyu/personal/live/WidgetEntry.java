package xyz.haoduoyu.personal.live;

import android.app.*;
import android.content.*;
import android.os.Bundle;
import android.widget.*;
import java.util.*;
import org.json.JSONObject;

/** Short launcher dialogs for actions that need a keyboard or a larger list. */
public final class WidgetEntry extends Activity {
    private long epoch;
    private AlertDialog shown;
    private final SharedPreferences.OnSharedPreferenceChangeListener listener = (prefs,key) -> {
        if (!valid()) closeEntry();
    };

    static Intent intent(Context c, String action) {
        long epoch = TodayData.epoch(c);
        return new Intent(c,WidgetEntry.class).setAction(action).putExtra(TodayData.EPOCH,epoch)
                .setData(android.net.Uri.parse("today://entry/"+epoch));
    }

    private boolean valid() { return TodayData.allowed(this,epoch); }
    private void closeEntry() {
        if (shown != null) shown.dismiss();
        finish();
    }

    @Override protected void onResume() {
        super.onResume();
        if (!valid()) closeEntry();
    }

    @Override protected void onDestroy() {
        TodayData.prefs(this).unregisterOnSharedPreferenceChangeListener(listener);
        if (shown != null) shown.dismiss();
        super.onDestroy();
    }

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        epoch = getIntent().getLongExtra(TodayData.EPOCH,-1);
        TodayData.prefs(this).registerOnSharedPreferenceChangeListener(listener);
        if (!valid()) { finish(); return; }
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this);
        if ("row".equals(getIntent().getAction())) {
            Intent item = getIntent();
            org.json.JSONArray rows = TodayData.rows(this);
            JSONObject found = null;
            for (int i=0; i<rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && row.optString("id").equals(item.getStringExtra("id"))) found = row;
            }
            if (found == null) { finish(); return; }
            if (item.getBooleanExtra("complete",false)) {
                if (saved == null && valid()) TodayWorker.complete(this,item.getStringExtra("id"),
                        item.getStringExtra("date"),item.getLongExtra("version",-1));
                finish();
                return;
            }
            dialog.setTitle("查看待办").setMessage(found.optString("text"))
                    .setPositiveButton("打开今日",(d,b) -> {
                        try { if (valid()) TodaySurfaces.open(this).send(); }
                        catch (PendingIntent.CanceledException ignored) { }
                    });
        } else if ("more".equals(getIntent().getAction())) {
            String[] tags = WidgetTags.names(this).toArray(new String[0]);
            dialog.setTitle("选择标签").setSingleChoiceItems(tags,Arrays.asList(tags).indexOf(WidgetTags.selected(this)),(d,i) -> {
                if (!valid()) return;
                WidgetTags.select(this,tags[i]);
                d.dismiss();
            });
        } else if ("failures".equals(getIntent().getAction())) {
            List<String> keys = failures();
            String[] labels = new String[keys.size()];
            for (int i=0; i<labels.length; i++) labels[i] = Focus.read(this,keys.get(i)).optString("text");
            dialog.setTitle("选择失败记录").setItems(labels,(d,i) -> {
                if (valid()) startActivity(intent(this,"retry").putExtra("failed",keys.get(i)));
            });
        } else if ("focus".equals(getIntent().getAction())) {
            dialog.setTitle("今日专注 " + Focus.today(this));
            JSONObject local = Focus.read(this,"local-focus");
            JSONObject remote = Focus.read(this,"focus").optJSONObject("session");
            String message;
            if (local.has("id")) {
                boolean running = "running".equals(local.optString("status"));
                message = "本机已专注 " + Focus.duration(Focus.seconds(this,local,local));
                dialog.setPositiveButton("结束",(d,b) -> localAction(local,"finish"))
                        .setNeutralButton(running ? "暂停" : "继续",(d,b) -> localAction(local,running ? "pause" : "resume"));
            } else if (remote != null) {
                boolean running = "running".equals(remote.optString("status"));
                message = running ? "跨设备专注中" : "跨设备专注已暂停";
                dialog.setPositiveButton("结束",(d,b) -> localAction(remote,"finish"))
                        .setNeutralButton(running ? "暂停" : "继续",(d,b) -> localAction(remote,running ? "pause" : "resume"));
            } else {
                message = "断网时可在本机计时，可回到这里暂停或结束，联网后自动补交。";
                dialog.setPositiveButton("开始离线专注",(d,b) -> TodaySurfaces.offlineFocus(this));
            }
            dialog.setMessage(message);
            AlertDialog focusDialog = dialog.setNegativeButton("关闭",null).setOnDismissListener(d -> finish()).create();
            focusDialog.setOnShowListener(d -> {
                String feedback = Focus.takeFeedback(this);
                if (!feedback.isEmpty()) focusDialog.setMessage(message + "\n" + feedback);
            });
            shown = focusDialog;
            if (valid()) shown.show(); else finish();
            return;
        } else {
            List<String> failures = failures();
            String key = getIntent().getStringExtra("failed");
            if (key != null && !failures.contains(key)) { finish(); return; }
            JSONObject draft = key == null ? new JSONObject() : Focus.read(this,key);
            String tag = WidgetTags.selected(this);
            EditText input = new EditText(this);
            input.setSingleLine();
            input.setHint("待办内容");
            input.setText(draft.optString("text"));
            boolean created = draft.optBoolean("created");
            input.setEnabled(!created);
            if (draft.has("create")) dialog.setMessage((created ? "待办已保存，标签未保存。" : "待办未保存。")
                    + "网站返回 " + draft.optString("reason") + "。本次使用当前标签「" + tag + "」。");
            dialog.setTitle((created ? "补存标签 · " : "添加待办 · ")+tag).setView(input)
                    .setPositiveButton(created ? "确认" : "添加",(d,b) -> {
                String text = input.getText().toString().trim();
                if (text.isEmpty() || !valid()) return;
                String id = draft.optString("create",UUID.randomUUID().toString());
                String date = draft.optString("date",TodayData.day(java.time.Instant.now()));
                WidgetTodoWorker.enqueue(this,id,date,text,tag);
            });
            if (draft.has("create")) {
                dialog.setNeutralButton("放弃此条",(d,b) -> { if (valid()) WidgetTodoWorker.clearDraft(this,draft.optString("create")); });
            } else if (key == null && !failures.isEmpty()) {
                dialog.setNeutralButton("处理失败记录 (" + failures.size() + ")",(d,b) -> {
                    if (valid()) startActivity(intent(this,"failures"));
                });
            }
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(500)});
        }
        shown = dialog.setNegativeButton("取消",null).setOnDismissListener(d -> finish()).create();
        if (valid()) shown.show(); else finish();
    }

    private List<String> failures() {
        List<String> keys = new ArrayList<>();
        for (String key : TodayData.prefs(this).getAll().keySet())
            if (key.startsWith(WidgetTodoWorker.FAILED)) keys.add(key);
        return keys;
    }

    private void localAction(JSONObject session,String op) {
        if (!valid()) return;
        try {
            Focus.command(this,new android.content.Intent().putExtra("operation",op).putExtra("id",session.getString("id"))
                    .putExtra("version",session.getLong("version")));
        } catch (org.json.JSONException invalid) { throw new IllegalStateException(invalid); }
    }
}

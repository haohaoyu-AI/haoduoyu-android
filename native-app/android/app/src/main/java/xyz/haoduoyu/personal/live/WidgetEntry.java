package xyz.haoduoyu.personal.live;

import android.app.*;
import android.os.Bundle;
import android.widget.*;
import java.util.*;
import org.json.JSONObject;

/** Short launcher dialogs for actions that need a keyboard or a larger list. */
public final class WidgetEntry extends Activity {
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        AlertDialog.Builder dialog = new AlertDialog.Builder(this);
        if ("more".equals(getIntent().getAction())) {
            String[] tags = WidgetTags.names(this).toArray(new String[0]);
            dialog.setTitle("选择标签").setSingleChoiceItems(tags,Arrays.asList(tags).indexOf(WidgetTags.selected(this)),(d,i) -> {
                WidgetTags.select(this,tags[i]);
                d.dismiss();
            });
        } else if ("failures".equals(getIntent().getAction())) {
            String[] keys = getIntent().getStringArrayExtra("keys");
            dialog.setTitle("选择失败记录").setItems(getIntent().getStringArrayExtra("labels"),(d,i) ->
                    startActivity(new android.content.Intent(this,WidgetEntry.class).setAction("retry")
                            .putExtra("failed",keys[i])));
        } else if ("focus".equals(getIntent().getAction())) {
            dialog.setTitle("今日专注 " + Focus.today(this));
            boolean active = Focus.read(this,"focus").optJSONObject("session") != null;
            String message = active ? "已有跨设备专注，请在通知栏继续或结束。" : "断网时可在本机计时，通过通知暂停或结束，联网后自动补交。";
            String feedback = TodayData.prefs(this).getString("focus-feedback","");
            dialog.setMessage(feedback.isEmpty() ? message : message + "\n" + feedback);
            if (!active) dialog.setPositiveButton("开始离线专注",(d,b) -> TodaySurfaces.offlineFocus(this));
        } else {
            List<String> failures = new ArrayList<>();
            for (String key : TodayData.prefs(this).getAll().keySet())
                if (key.startsWith(WidgetTodoWorker.FAILED)) failures.add(key);
            String key = getIntent().getStringExtra("failed");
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
                if (text.isEmpty()) return;
                String id = draft.optString("create",UUID.randomUUID().toString());
                String date = draft.optString("date",TodayData.day(java.time.Instant.now()));
                WidgetTodoWorker.enqueue(this,id,date,text,tag);
            });
            if (key == null && !failures.isEmpty()) {
                dialog.setNeutralButton("处理失败记录 (" + failures.size() + ")",(d,b) -> {
                    String[] labels = new String[failures.size()];
                    for (int i=0; i<labels.length; i++) labels[i] = Focus.read(this,failures.get(i)).optString("text");
                    android.content.Intent list = new android.content.Intent(this,WidgetEntry.class).setAction("failures")
                            .putExtra("keys",failures.toArray(new String[0])).putExtra("labels",labels);
                    startActivity(list);
                });
            }
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(500)});
        }
        dialog.setNegativeButton("取消",null).setOnDismissListener(d -> finish()).show();
    }
}

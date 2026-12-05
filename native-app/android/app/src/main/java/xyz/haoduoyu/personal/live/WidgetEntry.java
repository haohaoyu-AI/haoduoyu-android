package xyz.haoduoyu.personal.live;

import android.app.*;
import android.os.Bundle;
import android.widget.*;
import java.util.*;
import androidx.work.*;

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
        } else if ("focus".equals(getIntent().getAction())) {
            dialog.setTitle("今日专注 " + Focus.today(this))
                    .setMessage("断网时可在本机计时，通过通知暂停或结束，联网后自动补交。")
                    .setPositiveButton("开始离线专注",(d,b) -> TodaySurfaces.offlineFocus(this));
        } else {
            String tag = WidgetTags.selected(this);
            EditText input = new EditText(this);
            input.setSingleLine();
            input.setHint("待办内容");
            dialog.setTitle("添加待办 · "+tag).setView(input).setPositiveButton("添加",(d,b) -> {
                String text = input.getText().toString().trim();
                if (!text.isEmpty()) {
                    Data data = new Data.Builder().putString("create",UUID.randomUUID().toString())
                            .putString("text",text).putString("tag",tag)
                            .putString("date",TodayData.day(java.time.Instant.now())).build();
                    WorkManager.getInstance(this).enqueue(new OneTimeWorkRequest.Builder(TodayWorker.class)
                            .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                            .setInputData(data).build());
                }
            });
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(500)});
        }
        dialog.setNegativeButton("取消",null).setOnDismissListener(d -> finish()).show();
    }
}

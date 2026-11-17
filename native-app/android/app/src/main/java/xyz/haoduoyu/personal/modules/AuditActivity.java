package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONObject;

/** Read-only administrator summaries. No credentials, key lookup, arbitrary detail, or write API. */
public final class AuditActivity extends NativeReadActivity {
    private JSONObject payload;
    private String query = "", actionFilter = "";
    private EditText search;
    private Button filterButton;
    private TextView count;
    private ListView list;
    private final List<JSONObject> rows = new ArrayList<>();
    private final List<AlertDialog> dialogs = new ArrayList<>();
    private final Rows adapter = new Rows();
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {query = saved.getString("audit.query", "");actionFilter = saved.getString("audit.action", "");}
        createPage("最近操作日志");
        TextView notice = text(AuditReader.NOTICE + "\n仅查看，不能修改或删除日志。", 13, MUTED);localControls.addView(notice);
        search = new EditText(this);search.setSingleLine(true);search.setHint("搜索本次副本中的操作、来源或对象");search.setContentDescription("仅在最近操作副本内搜索");search.setText(query);localControls.addView(search);
        filterButton = button("操作筛选 · 全部");filterButton.setOnClickListener(v -> chooseAction());localControls.addView(filterButton);
        count = text("尚未读取最近操作", 14, MUTED);content.addView(count);
        list = new ListView(this);list.setAdapter(adapter);list.setOnItemClickListener((parent, view, position, id) -> detail(rows.get(position)));content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            public void onTextChanged(CharSequence s, int start, int before, int count) {query = s.toString();render();}
            public void afterTextChanged(Editable e) { }
        });
        render();reload();
    }
    @Override protected void reload() {
        dismissDialogs();
        request("audit-summary-latest-200", true, AuditReader::read, (data, cached, at) -> {
            try {payload = AuditReader.validate(data.payload);} catch (Exception invalid) {throw new IllegalStateException("审计副本无法完整核对", invalid);}
            render();
        });
    }
    @Override protected void onReadAccessChanged() {dismissDialogs();payload = null;actionFilter = "";render();}
    @Override protected void onSaveInstanceState(Bundle out) {super.onSaveInstanceState(out);out.putString("audit.query", query);out.putString("audit.action", actionFilter);}
    @Override protected void onDestroy() {dismissDialogs();super.onDestroy();}
    private void dismissDialogs() {for (AlertDialog d : new ArrayList<>(dialogs)) d.dismiss();dialogs.clear();}
    private AlertDialog track(AlertDialog dialog) {dialogs.add(dialog);dialog.setOnDismissListener(d -> dialogs.remove(dialog));return dialog;}
    private void chooseAction() {
        if (payload == null) return;
        TreeSet<String> actions = new TreeSet<>();JSONArray all = payload.optJSONArray("rows");for (int i = 0; i < all.length(); i++) actions.add(all.optJSONObject(i).optString("action"));
        List<String> values = new ArrayList<>();values.add("");values.addAll(actions);String[] names = values.toArray(new String[0]);names[0] = "全部操作";
        track(new AlertDialog.Builder(this).setTitle("筛选本次副本中的操作").setSingleChoiceItems(names, values.indexOf(actionFilter), (dialog, index) -> {actionFilter = values.get(index);dialog.dismiss();render();list.setSelection(0);}).setNegativeButton("关闭", null).show());
    }
    private void render() {
        if (count == null) return;rows.clear();filterButton.setEnabled(payload != null);filterButton.setText(actionFilter.isEmpty() ? "操作筛选 · 全部" : "操作筛选 · " + actionFilter);
        JSONArray all = payload == null ? null : payload.optJSONArray("rows");String needle = query.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; all != null && i < all.length(); i++) {
            JSONObject row = all.optJSONObject(i);
            if (!actionFilter.isEmpty() && !actionFilter.equals(row.optString("action"))) continue;
            if (needle.isEmpty() || summary(row).toLowerCase(Locale.ROOT).contains(needle)) rows.add(row);
        }
        count.setText(all == null ? "尚未读取最近操作" : "本次副本 " + all.length() + " 条 · 筛选后 " + rows.size() + " 条" + (all.length() == 0 ? "\n最近操作列表为空，不代表没有更早历史" : rows.isEmpty() ? "\n本次副本没有匹配项" : ""));
        adapter.notifyDataSetChanged();
    }
    private static String shown(JSONObject row, String key) {return row.isNull(key) ? "未提供" : row.optString(key);}
    private static String localTime(String raw) {return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai")).format(OffsetDateTime.parse(raw).toInstant());}
    private static String summary(JSONObject row) {
        return "操作：" + row.optString("action") + "\n来源标识：" + row.optString("actor") + "\n时间（北京时间）：" + localTime(row.optString("created_at"))
                + "\n原始时间：" + row.optString("created_at") + "\n对象标题：" + shown(row, "entity_label") + "\n对象标识：" + shown(row, "entity_id") + "\n日志标识：" + row.optString("id");
    }
    private void detail(JSONObject row) {
        final String value = summary(row) + "\n\n仅允许字段摘要；未展示原始 detail。不是全部审计历史。";
        TextView body = text(value, 16, INK);body.setTextIsSelectable(true);body.setPadding(dp(16), dp(12), dp(16), dp(12));ScrollView scroll = new ScrollView(this);scroll.addView(body);
        track(new AlertDialog.Builder(this).setTitle("操作摘要 · 只读").setView(scroll).setPositiveButton("关闭", null).setNeutralButton("复制摘要", (dialog, which) -> copy(value)).show());
    }
    private final class Rows extends BaseAdapter {
        public int getCount() {return rows.size();}public Object getItem(int p) {return rows.get(p);}public long getItemId(int p) {return p;}
        public View getView(int p, View reuse, ViewGroup parent) {
            TextView view = reuse instanceof TextView ? (TextView) reuse : text("", 15, INK);JSONObject row = rows.get(p);
            view.setText(row.optString("action") + "\n" + localTime(row.optString("created_at")) + "（北京） · " + row.optString("actor") + (row.isNull("entity_label") ? "" : "\n" + row.optString("entity_label")));
            view.setPadding(dp(12), dp(12), dp(12), dp(12));view.setMinHeight(dp(64));view.setMaxLines(4);view.setEllipsize(android.text.TextUtils.TruncateAt.END);return view;
        }
    }
}

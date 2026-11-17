package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;

/** Explicit device projection or legacy server-copy calendar. Navigation passes only a date. */
public final class TodoMonthActivity extends NativeReadActivity {
    private String month, selectedDate, filter = "all";
    private JSONObject payload;
    private boolean localNativeMonth;
    private Button monthButton, previous, next, openDay;
    private TextView summary, dayHeading;
    private LinearLayout grid;
    private ListView list;
    private final List<JSONObject> rows = new ArrayList<>();
    private final Rows adapter = new Rows();
    private final List<AlertDialog> dialogs = new ArrayList<>();
    private static String today() { return LocalDate.now(ZoneId.of("Asia/Shanghai")).toString(); }
    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);selectedDate = today();
        localNativeMonth = saved == null ? getIntent().getBooleanExtra("local_native_month", false) : saved.getBoolean("todo.month.local", false);
        String wanted = saved == null ? getIntent().getStringExtra("date") : saved.getString("todo.month.date");
        if (validDate(wanted)) selectedDate = wanted;
        month = selectedDate.substring(0, 7);
        if (saved != null) { String mode = saved.getString("todo.month.filter", "all");if ("open".equals(mode) || "done".equals(mode)) filter = mode; }
        createPage("待办月历");
        LinearLayout nav = line();previous = button("上月");previous.setOnClickListener(v -> shift(-1));nav.addView(previous, weight());
        monthButton = button(month);monthButton.setOnClickListener(v -> chooseMonth());nav.addView(monthButton, new LinearLayout.LayoutParams(0, -2, 2));
        next = button("下月");next.setOnClickListener(v -> shift(1));nav.addView(next, weight());Button now = button("今天");now.setOnClickListener(v -> selectDate(today()));nav.addView(now, weight());localControls.addView(nav);
        TextView notice = text(localNativeMonth ? LocalTodoMonthReader.NOTICE : TodoMonthReader.NOTICE, 12, MUTED);localControls.addView(notice);
        LinearLayout modes = line();
        for (String[] choice : new String[][]{{"all","全部"},{"open","未完成"},{"done","已完成"}}) { Button b = button(choice[1]);b.setOnClickListener(v -> {filter = choice[0];render();});modes.addView(b, weight()); }
        localControls.addView(modes);
        list = new ListView(this);LinearLayout header = new LinearLayout(this);header.setOrientation(LinearLayout.VERTICAL);
        summary = text("月份未读取", 14, MUTED);header.addView(summary);grid = new LinearLayout(this);grid.setOrientation(LinearLayout.VERTICAL);header.addView(grid);
        dayHeading = text("", 16, INK);dayHeading.setPadding(dp(4), dp(12), dp(4), dp(8));header.addView(dayHeading);
        openDay = button("在主待办打开该日");openDay.setOnClickListener(v -> openSelectedDay());header.addView(openDay);
        list.addHeaderView(header, null, false);list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {int index = position - list.getHeaderViewsCount();if (index >= 0 && index < rows.size()) detail(rows.get(index));});
        content.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));render();reload();
    }
    @Override protected void reload() {
        final String requested = month;
        if (localNativeMonth) {
            android.content.Context context = getApplicationContext();
            requestLocal(() -> LocalTodoMonthReader.read(xyz.haoduoyu.personal.offline.OfflineRuntime.get(context).repository, requested), (data, cached, at) -> {
                if (!requested.equals(month)) return;
                try { payload = LocalTodoMonthReader.validate(data.payload, requested); } catch (Exception invalid) { throw new IllegalStateException("本机月历无法完整核对", invalid); }
                render();
            });
        } else request("todos-month:" + requested, true, api -> TodoMonthReader.read(api, requested), (data, cached, at) -> {
            if (!requested.equals(month)) return;
            try { payload = TodoMonthReader.validate(data.payload, requested); } catch (Exception invalid) { throw new IllegalStateException("月历副本无法完整核对", invalid); }
            render();
        });
    }
    @Override protected void onReadAccessChanged() { dismissDialogs();payload = null;render(); }
    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out);out.putBoolean("todo.month.local", localNativeMonth);out.putString("todo.month.date", selectedDate);out.putString("todo.month.filter", filter); }
    @Override protected void onDestroy() { dismissDialogs();super.onDestroy(); }
    private void dismissDialogs() { for (AlertDialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();dialogs.clear(); }
    private AlertDialog track(AlertDialog dialog) { dialogs.add(dialog);dialog.setOnDismissListener(ignored -> dialogs.remove(dialog));return dialog; }
    private void shift(int amount) {
        YearMonth nextMonth = YearMonth.parse(month).plusMonths(amount);if (nextMonth.getYear() < 1 || nextMonth.getYear() > 9999) return;
        selectDate(nextMonth.atDay(1).toString());
    }
    private void selectDate(String value) {
        if (!validDate(value)) return;String nextMonth = value.substring(0, 7);selectedDate = value;
        if (!nextMonth.equals(month)) {dismissDialogs();month = nextMonth;payload = null;render();reload();} else render();
        list.setSelection(0);
    }
    private void chooseMonth() {
        EditText input = new EditText(this);input.setSingleLine(true);input.setHint("YYYY-MM");input.setText(month);
        AlertDialog dialog = track(new AlertDialog.Builder(this).setTitle("选择待办月份").setView(input).setPositiveButton("读取", null).setNegativeButton("取消", null).create());
        dialog.setOnShowListener(ignored -> dialog.getButton(-1).setOnClickListener(v -> {try {String value = TodoMonthReader.month(input.getText().toString().trim());dialog.dismiss();selectDate(value + "-01");} catch (IllegalArgumentException bad) {input.setError(bad.getMessage());}}));dialog.show();
    }
    private JSONArray items(String date) {
        if (payload == null) return null;
        JSONArray days = payload.optJSONArray("days");for (int i = 0; i < days.length(); i++) {JSONObject day = days.optJSONObject(i);if (date.equals(day.optString("date"))) return day.optJSONArray("items");}return null;
    }
    private void render() {
        if (grid == null) return;monthButton.setText(month);YearMonth ym = YearMonth.parse(month);
        previous.setEnabled(!"0001-01".equals(month));next.setEnabled(!"9999-12".equals(month));
        int total = 0, complete = 0;
        if (payload != null) for (int d = 1; d <= ym.lengthOfMonth(); d++) {JSONArray day = items(ym.atDay(d).toString());total += day.length();for (int i = 0; i < day.length(); i++) if (day.optJSONObject(i).optBoolean("completed")) complete++;}
        summary.setText(payload == null ? "本月未完整读取，不能计算整月统计" : (localNativeMonth ? "本机快照完整 · " : "逐日读取完整 · ") + total + " 项 · 已完成 " + complete + " 项 · 未完成 " + (total - complete) + " 项");
        grid.removeAllViews();LinearLayout weekdays = line();for (String name : new String[]{"一","二","三","四","五","六","日"}) {TextView t = text(name, 13, MUTED);t.setGravity(Gravity.CENTER);weekdays.addView(t, weight());}grid.addView(weekdays);
        int offset = ym.atDay(1).getDayOfWeek().getValue() - 1, cells = ((offset + ym.lengthOfMonth() + 6) / 7) * 7;
        for (int start = 0; start < cells; start += 7) {
            LinearLayout week = line();
            for (int c = start; c < start + 7; c++) {
                int dayNumber = c - offset + 1;if (dayNumber < 1 || dayNumber > ym.lengthOfMonth()) {week.addView(text("", 12, INK), weight());continue;}
                String date = ym.atDay(dayNumber).toString();JSONArray day = items(date);int done = 0;for (int i = 0; day != null && i < day.length(); i++) if (day.optJSONObject(i).optBoolean("completed")) done++;
                Button b = button(dayNumber + "\n" + (day == null ? "未读取" : done + "/" + day.length()));b.setTextSize(11);b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(0, dp(4), 0, dp(4));
                b.setSelected(date.equals(selectedDate));b.setContentDescription(date + (day == null ? "，未读取" : "，" + day.length() + "项，已完成" + done + "项") + (date.equals(selectedDate) ? "，已选中" : ""));b.setOnClickListener(v -> selectDate(date));week.addView(b, new LinearLayout.LayoutParams(0, dp(58), 1));
            }grid.addView(week);
        }
        rows.clear();JSONArray selected = items(selectedDate);
        for (int i = 0; selected != null && i < selected.length(); i++) {JSONObject row = selected.optJSONObject(i);boolean done = row.optBoolean("completed");if ("all".equals(filter) || "done".equals(filter) == done) rows.add(row);}
        dayHeading.setText(selectedDate + " · " + (selected == null ? "未读取" : rows.size() + " 项" + (rows.isEmpty() ? "，当前筛选下无待办" : "")));
        adapter.notifyDataSetChanged();
    }
    private void openSelectedDay() { startActivity(new Intent(this, NativeWorkbenchActivity.class).putExtra("open_todo_date", selectedDate).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP)); }
    private void detail(JSONObject row) {
        final String value = row.optString("text") + (row.has("note") ? "\n\n备注：\n" + row.optString("note") : "");
        String display = value;
        if (localNativeMonth) {
            display += "\n\n" + (row.optBoolean("local_unsynced") ? "已存本机 · 待同步" : "本机记录");
            JSONObject transition = row.optJSONObject("local_transition");
            if (transition != null) {
                String status = transition.optString("status");
                display += "\n由未来待办安排 · " + ("queued".equals(status) ? "排期待同步" : "conflict".equals(status) ? "有冲突，本机内容保留" : "结果待核实");
            }
        }
        TextView body = text(display, 16, INK);body.setTextIsSelectable(true);body.setPadding(dp(16), dp(12), dp(16), dp(12));android.widget.ScrollView scroll = new android.widget.ScrollView(this);scroll.addView(body);
        track(new AlertDialog.Builder(this).setTitle((row.optBoolean("completed") ? "已完成" : "未完成") + (localNativeMonth ? " · 本机只读记录" : " · 只读副本")).setView(scroll).setPositiveButton("关闭", null).setNeutralButton("复制原文", (dialog, which) -> copy(value)).show());
    }
    private static boolean validDate(String value) { try {return value != null && value.matches("(?!0000)[0-9]{4}-[0-9]{2}-[0-9]{2}") && LocalDate.parse(value).toString().equals(value);} catch (RuntimeException bad) {return false;} }
    private LinearLayout line() { LinearLayout row = new LinearLayout(this);row.setOrientation(LinearLayout.HORIZONTAL);return row; }
    private LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private final class Rows extends BaseAdapter {
        public int getCount() {return rows.size();}public Object getItem(int p) {return rows.get(p);}public long getItemId(int p) {return p;}
        public View getView(int p, View reuse, ViewGroup parent) {TextView row = reuse instanceof TextView ? (TextView) reuse : text("", 16, INK);JSONObject data = rows.get(p);row.setText((data.optBoolean("completed") ? "✓ " : "○ ") + data.optString("text"));row.setMaxLines(4);row.setEllipsize(android.text.TextUtils.TruncateAt.END);row.setPadding(dp(12), dp(14), dp(12), dp(14));row.setMinHeight(dp(48));return row;}
    }
}

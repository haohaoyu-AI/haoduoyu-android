package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.modules.LocalNotesHistoryReader;
import xyz.haoduoyu.personal.offline.OfflineRuntime;
import java.time.LocalDate;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.TreeSet;
import java.util.function.Consumer;

/** Local history for the Notes tab. Each record retains its original source identity. */
final class NativeNotesHistoryPanel extends LinearLayout {
    private final Activity activity;
    private final Consumer<String> openDay;
    private final Button monthButton, labelButton, calendarButton, timelineButton, orderButton;
    private final LinearLayout calendar, records;
    private final TextView status;
    private YearMonth month;
    private String day, filter;
    private boolean timeline, oldestFirst;
    private int limit = 30;
    private int generation;
    private JSONArray days = new JSONArray();
    private OfflineRuntime runtime;

    NativeNotesHistoryPanel(Activity activity, Bundle saved, Consumer<String> openDay) {
        super(activity);
        this.activity = activity;
        this.openDay = openDay;
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        month = saved == null ? YearMonth.from(today) : YearMonth.parse(saved.getString("notes.history.month", YearMonth.from(today).toString()));
        day = saved == null ? today.toString() : saved.getString("notes.history.day", "");
        filter = saved == null ? "" : saved.getString("notes.history.label", "");
        timeline = saved != null && saved.getBoolean("notes.history.timeline");
        oldestFirst = saved != null && saved.getBoolean("notes.history.oldestFirst");
        setOrientation(VERTICAL);
        LinearLayout months = new LinearLayout(activity);
        months.addView(button("‹", () -> shift(-1)), new LayoutParams(dp(44), -2));
        monthButton = button(month.toString(), this::pickMonth);
        months.addView(monthButton, weight());
        months.addView(button("›", () -> shift(1)), new LayoutParams(dp(44), -2));
        addView(months);
        labelButton = button("全部标签", this::pickLabel);
        addView(labelButton, new LayoutParams(-1, -2));
        LinearLayout views = new LinearLayout(activity);
        calendarButton = button("日历", () -> display(false));
        timelineButton = button("时间轴", () -> display(true));
        views.addView(calendarButton, weight());
        views.addView(timelineButton, weight());
        addView(views);
        orderButton = button("时间：从新到旧", () -> {
            oldestFirst = !oldestFirst;
            limit = 30;
            render();
        });
        orderButton.setVisibility(GONE);
        addView(orderButton, new LayoutParams(-1, -2));
        status = text("");
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        addView(status);
        calendar = column();
        addView(calendar);
        records = column();
        addView(records);
    }

    void saveState(Bundle out) {
        out.putString("notes.history.month", month.toString());
        out.putString("notes.history.day", day);
        out.putString("notes.history.label", filter);
        out.putBoolean("notes.history.timeline", timeline);
        out.putBoolean("notes.history.oldestFirst", oldestFirst);
    }

    void selectDay(String selected) {
        YearMonth target = YearMonth.from(LocalDate.parse(selected));
        day = selected;
        limit = 30;
        if (!month.equals(target)) {
            month = target;
            days = new JSONArray();
        }
        render();
    }

    void load(OfflineRuntime ready) {
        runtime = ready;
        int requested = ++generation;
        String selected = month.toString();
        status.setText("正在读取本机记录…");
        ready.local.execute(() -> {
            try {
                JSONArray result = LocalNotesHistoryReader.read(ready.repository, selected).payload.getJSONArray("days");
                post(() -> {
                    if (requested != generation) return;
                    days = result;
                    status.setText("");
                    render();
                });
            } catch (Exception failure) {
                post(() -> {
                    if (requested == generation) status.setText("本机月份记录暂时无法读取");
                });
            }
        });
    }

    private void shift(int step) { selectMonth(month.plusMonths(step)); }

    private void selectMonth(YearMonth selected) {
        if (selected.getYear() < 1 || selected.getYear() > 9999 || selected.equals(month)) return;
        month = selected;
        day = "";
        limit = 30;
        days = new JSONArray();
        render();
        if (runtime != null) load(runtime);
    }

    private void pickMonth() {
        new DatePickerDialog(activity, (picker, year, number, ignored) -> selectMonth(YearMonth.of(year, number + 1)),
                month.getYear(), month.getMonthValue() - 1, 1).show();
    }

    private void display(boolean showTimeline) {
        timeline = showTimeline;
        limit = 30;
        render();
    }

    private void pickLabel() {
        TreeSet<String> available = new TreeSet<>();
        for (int index = 0; index < days.length(); index++) {
            JSONArray items = days.optJSONObject(index).optJSONArray("items");
            for (int item = 0; item < items.length(); item++) {
                JSONArray names = items.optJSONObject(item).optJSONArray("labels");
                for (int tag = 0; tag < names.length(); tag++) available.add(names.optString(tag));
            }
        }
        if(runtime!=null){
            try{
                JSONArray local=new xyz.haoduoyu.personal.offline.LocalFeatureRepository(runtime.repository).availableLabelNames();
                for(int i=0;i<local.length();i++)available.add(local.getString(i));
                JSONObject registry=new xyz.haoduoyu.personal.offline.LabelRepository(runtime.repository).registry();
                if(registry.optBoolean("known")){JSONArray names=xyz.haoduoyu.personal.offline.NoteLabelsProtocol.availableNames(registry);
                    for(int i=0;i<names.length();i++)available.add(names.getString(i));}
            }catch(Exception ignored){/* The history still exposes labels from the displayed records. */}
            available.add("大小便记录");
        }
        if (!filter.isEmpty()) available.add(filter);
        List<String> values = new ArrayList<>(available);
        values.add(0, "");
        String[] choices = values.toArray(new String[0]);
        choices[0] = "全部标签";
        new AlertDialog.Builder(activity).setTitle("标签").setSingleChoiceItems(choices, values.indexOf(filter),
                (dialog, index) -> { filter = values.get(index); limit = 30; dialog.dismiss(); render(); })
                .setNegativeButton("取消", null).show();
    }

    private void render() {
        monthButton.setText(month.toString());
        labelButton.setText(filter.isEmpty() ? "全部标签" : "标签 · " + filter);
        calendarButton.setSelected(!timeline);
        timelineButton.setSelected(timeline);
        calendarButton.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(calendarButton.getContext(),timeline ? WorkbenchTheme.INK : WorkbenchTheme.ACCENT));
        timelineButton.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(timelineButton.getContext(),timeline ? WorkbenchTheme.ACCENT : WorkbenchTheme.INK));
        orderButton.setVisibility(timeline ? VISIBLE : GONE);
        orderButton.setText(oldestFirst ? "时间：从旧到新" : "时间：从新到旧");
        calendar.setVisibility(timeline ? GONE : VISIBLE);
        if (!timeline) drawCalendar();
        records.removeAllViews();
        if(runtime!=null&&!filter.isEmpty()){
            String selectedLabel=filter;
            if("大小便记录".equals(filter))records.addView(button("身体周小结",()->new HistoryAssist(activity,runtime).body()),spaced());
            records.addView(button("给历史碎碎念补「"+selectedLabel+"」标签",()->new HistoryAssist(activity,runtime).backfill(selectedLabel)),spaced());
        }
        List<JSONObject> visible = new ArrayList<>();
        for (int i = 0; i < days.length(); i++) {
            JSONObject group = days.optJSONObject(i);
            if (timeline || day.equals(group.optString("date"))) visible.add(group);
        }
        if (timeline && !oldestFirst) Collections.reverse(visible);
        int matched = 0;
        for (JSONObject group : visible) {
            String date = group.optString("date");
            List<JSONObject> items = matching(group.optJSONArray("items"));
            if (items.isEmpty()) continue;
            Comparator<JSONObject> chronological = Comparator.comparing(NativeNotesHistoryPanel::recordTime);
            items.sort(timeline && !oldestFirst ? chronological.reversed() : chronological);
            if (matched < limit) records.addView(button(date, () -> openDay.accept(date)));
            for (JSONObject item : items) {
                if (matched++ >= limit) continue;
                TextView body = text(item.optString("text"));
                body.setTextIsSelectable(true);
                body.setPadding(dp(12), dp(10), dp(12), dp(10));
                body.setBackground(WorkbenchTheme.surface(activity, WorkbenchTheme.SURFACE, 12, true));
                records.addView(body, spaced());
                JSONArray tags = item.optJSONArray("labels");
                List<String> names = new ArrayList<>();
                for (int i = 0; i < tags.length(); i++) names.add(tags.optString(i));
                if (!item.optBoolean("labels_known") || item.optBoolean("labels_stale")) names.add("标签待核实");
                if (!names.isEmpty()) records.addView(text(String.join(" · ", names)));
            }
        }
        if (matched == 0) records.addView(text(timeline || !day.isEmpty() ? "没有符合条件的记录" : "选择日期查看记录"));
        if (matched > limit) records.addView(button("显示更多", () -> { limit += 30; render(); }));
    }

    private static Instant recordTime(JSONObject item) {
        String timestamp = item.isNull("created_at") ? item.optString("updated_at") : item.optString("created_at");
        try { return Instant.parse(timestamp); }
        catch (java.time.format.DateTimeParseException invalid) { return Instant.MIN; }
    }

    private List<JSONObject> matching(JSONArray items) {
        List<JSONObject> result = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (filter.isEmpty()) { result.add(item); continue; }
            if (!item.optBoolean("labels_known") || item.optBoolean("labels_stale")) continue;
            JSONArray labels = item.optJSONArray("labels");
            for (int j = 0; j < labels.length(); j++) {
                if (filter.equals(labels.optString(j))) { result.add(item); break; }
            }
        }
        return result;
    }

    private void drawCalendar() {
        calendar.removeAllViews();
        LinearLayout weekdays = new LinearLayout(activity);
        for (String weekday : new String[]{"一", "二", "三", "四", "五", "六", "日"}) {
            TextView heading = text(weekday);
            heading.setGravity(android.view.Gravity.CENTER);
            weekdays.addView(heading, weight());
        }
        calendar.addView(weekdays);
        int offset = month.atDay(1).getDayOfWeek().getValue() - 1;
        int count = month.lengthOfMonth();
        for (int position = 0; position < offset + count; position += 7) {
            LinearLayout week = new LinearLayout(activity);
            for (int column = 0; column < 7; column++) {
                int number = position + column - offset + 1;
                if (number < 1 || number > count) { week.addView(new View(activity), weight()); continue; }
                String date = month.atDay(number).toString();
                Button button = button(Integer.toString(number), () -> { day = date; limit = 30; render(); });
                button.setContentDescription(date);
                button.setSelected(date.equals(day));
                if (date.equals(day)) button.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(button.getContext(),WorkbenchTheme.ACCENT));
                week.addView(button, weight());
            }
            calendar.addView(week);
        }
    }

    private int dp(int value) { return WorkbenchTheme.dp(activity, value); }
    private LayoutParams weight() { return new LayoutParams(0, -2, 1); }
    private LayoutParams spaced() { LayoutParams lp = new LayoutParams(-1, -2); lp.bottomMargin = dp(8); return lp; }
    private LinearLayout column() { LinearLayout layout = new LinearLayout(activity); layout.setOrientation(VERTICAL); return layout; }
    private TextView text(String value) {
        TextView view = new TextView(activity);
        view.setText(value);
        view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),WorkbenchTheme.INK));
        view.setTextSize(14);
        return view;
    }
    private Button button(String value, Runnable action) {
        Button view = new Button(activity);
        view.setText(value);
        view.setAllCaps(false);
        view.setMinHeight(dp(44));
        view.setMinimumHeight(dp(44));
        view.setMinWidth(0);
        view.setMinimumWidth(0);
        view.setPadding(0, dp(4), 0, dp(4));
        view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),WorkbenchTheme.INK));
        WorkbenchTheme.button(view);
        view.setOnClickListener(v -> action.run());
        return view;
    }
}

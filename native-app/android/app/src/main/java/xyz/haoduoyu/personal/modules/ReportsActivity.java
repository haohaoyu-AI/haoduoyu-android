package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Native, read-only AI report library. No generation or report mutation endpoint is used. */
public final class ReportsActivity extends NativeReadActivity {
    private static final int INK = xyz.haoduoyu.personal.WorkbenchTheme.INK, MUTED = xyz.haoduoyu.personal.WorkbenchTheme.MUTED, ACCENT = xyz.haoduoyu.personal.WorkbenchTheme.ACCENT;
    private static final Pattern HEADING = Pattern.compile("^(#{1,6})[ \\t]+(.*)$");
    private String selectedDate = AIReportsReader.yesterday(), selectedAuthor = "", query = "", detailId = "";
    private int restorePosition, restoreTop;
    private boolean restoreScroll = true, settingAuthors, complete, haveData;
    private Button date, previous, next, all;
    private EditText search;
    private Spinner authors;
    private TextView summary, empty;
    private ListView list;
    private ReportAdapter adapter;
    private AlertDialog detailDialog;
    private final List<ReportRow> records = new ArrayList<>();
    private final List<String> authorValues = new ArrayList<>();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        if (saved != null) {
            selectedDate = saved.getString("report_date", selectedDate);
            selectedAuthor = saved.getString("report_author", "");
            query = saved.getString("report_query", "");
            detailId = saved.getString("report_detail", "");
            restorePosition = saved.getInt("report_position", 0);
            restoreTop = saved.getInt("report_top", 0);
        }
        if (!selectedDate.isEmpty() && (!AIReportsReader.validDay(selectedDate) || selectedDate.compareTo(AIReportsReader.today()) > 0))
            selectedDate = AIReportsReader.yesterday();
        createPage("AI 汇报");
        buildControls();
        reload();
    }
    @Override protected void reload() {
        request("ai-reports-all", true, AIReportsReader::read, this::renderData);
    }
    private TextView label(String value, int size, int color) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size); view.setTextColor(color); return view;
    }
    private Button action(String value) {
        Button view = new Button(this); view.setText(value); view.setAllCaps(false); view.setTextSize(14); view.setTextColor(ACCENT);
        view.setMinHeight(dp(48)); view.setMinimumHeight(dp(48)); view.setMinWidth(0); view.setMinimumWidth(0); return view;
    }
    private void buildControls() {
        LinearLayout dates = new LinearLayout(this); dates.setGravity(Gravity.CENTER_VERTICAL);
        previous = action("‹"); previous.setContentDescription("前一天"); previous.setOnClickListener(v -> moveDate(-1));
        date = action(""); date.setContentDescription("选择汇报工作日期"); date.setOnClickListener(v -> chooseDate());
        next = action("›"); next.setContentDescription("后一天"); next.setOnClickListener(v -> moveDate(1));
        dates.addView(previous, new LinearLayout.LayoutParams(dp(48), dp(48)));
        dates.addView(date, new LinearLayout.LayoutParams(0, dp(48), 1));
        dates.addView(next, new LinearLayout.LayoutParams(dp(48), dp(48))); content.addView(dates);
        LinearLayout filters = new LinearLayout(this); filters.setGravity(Gravity.CENTER_VERTICAL);
        Button today = action("今天"); today.setOnClickListener(v -> selectDate(AIReportsReader.today()));
        all = action("全部"); all.setContentDescription("查看全部工作日期"); all.setOnClickListener(v -> selectDate(""));
        authors = new Spinner(this); authors.setContentDescription("按汇报作者筛选");
        filters.addView(today, new LinearLayout.LayoutParams(dp(72), dp(48)));
        filters.addView(all, new LinearLayout.LayoutParams(dp(72), dp(48)));
        filters.addView(authors, new LinearLayout.LayoutParams(0, dp(48), 1)); content.addView(filters);
        authors.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (settingAuthors || position < 0 || position >= authorValues.size()) return;
                String chosen = authorValues.get(position);
                if (!chosen.equals(selectedAuthor)) { selectedAuthor = chosen; applyFilters(true); }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        search = new EditText(this); search.setSingleLine(true); search.setTextSize(16); search.setMinHeight(dp(48));
        search.setHint("搜索作者或原文"); search.setContentDescription("搜索已读取的汇报原文"); search.setText(query);
        content.addView(search, new LinearLayout.LayoutParams(-1, dp(48)));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void afterTextChanged(Editable editable) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { query = s.toString(); applyFilters(true); }
        });
        summary = label("尚未读取汇报", 13, MUTED); summary.setPadding(dp(4), dp(8), dp(4), dp(8)); content.addView(summary);
        FrameLayout frame = new FrameLayout(this);
        list = new ListView(this); list.setDivider(new ColorDrawable(Color.rgb(223, 226, 216))); list.setDividerHeight(dp(1));
        adapter = new ReportAdapter(); list.setAdapter(adapter); frame.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty = label("尚未读取汇报，读取失败时请使用顶部刷新重试。", 16, MUTED); empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(24), dp(24), dp(24)); frame.addView(empty, new FrameLayout.LayoutParams(-1, -1)); list.setEmptyView(empty);
        content.addView(frame, new LinearLayout.LayoutParams(-1, 0, 1));
        updateDateControls();
    }
    private void renderData(ModuleData data, boolean cached, long fetchedAt) {
        JSONArray raw = data.payload.optJSONArray("items");
        if (raw == null) { summary.setText("汇报副本格式无法读取；此前列表保留，请刷新重试。"); return; }
        records.clear(); for (JSONObject row : AIReportsReader.sorted(raw)) records.add(new ReportRow(row));
        complete = data.complete; haveData = true;
        rebuildAuthors(); applyFilters(false);
        String mode = complete ? cached ? "已保存的完整副本" : "本轮读取完成" : "部分内容 · 尚未完整读取";
        summary.setText(adapter.getCount() + " 份匹配 · 已读取 " + records.size() + " 份 · " + mode + (data.note.isEmpty() ? "" : "\n" + data.note));
        if (restoreScroll) {
            restoreScroll = false; final int position = restorePosition, top = restoreTop;
            list.post(() -> list.setSelectionFromTop(position, top));
        }
        if (!detailId.isEmpty() && detailDialog == null) for (ReportRow row : records) if (detailId.equals(row.raw.optString("id"))) { showReport(row); break; }
    }
    private void rebuildAuthors() {
        TreeSet<String> unique = new TreeSet<>((a, b) -> { int compared = a.toLowerCase(Locale.ROOT).compareTo(b.toLowerCase(Locale.ROOT)); return compared == 0 ? a.compareTo(b) : compared; });
        for (ReportRow row : records) unique.add(row.author);
        if (!selectedAuthor.isEmpty()) unique.add(selectedAuthor);
        authorValues.clear(); authorValues.add(""); authorValues.addAll(unique);
        List<String> labels = new ArrayList<>(); labels.add("全部作者"); labels.addAll(unique);
        settingAuthors = true;
        ArrayAdapter<String> choices = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        choices.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item); authors.setAdapter(choices);
        authors.setSelection(Math.max(0, authorValues.indexOf(selectedAuthor))); settingAuthors = false;
    }
    private void applyFilters(boolean changed) {
        if (adapter == null) return;
        String needle = query.toLowerCase(Locale.ROOT);
        List<ReportRow> visible = new ArrayList<>();
        for (ReportRow row : records) if ((selectedDate.isEmpty() || selectedDate.equals(row.workDate))
                && (selectedAuthor.isEmpty() || selectedAuthor.equals(row.author)) && (needle.isEmpty() || row.searchable.contains(needle))) visible.add(row);
        adapter.submit(visible);
        updateDateControls();
        empty.setText(!haveData ? "尚未读取汇报，读取失败时请使用顶部刷新重试。" : !complete ? "本轮尚未读取完整，暂不能判断此条件下是否有汇报。"
                : query.isEmpty() && selectedAuthor.isEmpty() ? selectedDate.isEmpty() ? "暂无已记录的 AI 汇报。" : "该工作日期暂无汇报。" : "当前日期、作者和关键词下没有匹配汇报。");
        if (haveData) summary.setText(visible.size() + " 份匹配 · 已读取 " + records.size() + " 份" + (complete ? "" : " · 部分内容，读取未完成"));
        if (changed) list.setSelection(0);
    }
    private void updateDateControls() {
        if (date == null) return;
        date.setText(selectedDate.isEmpty() ? "全部工作日期 ▾" : selectedDate + " ▾");
        previous.setEnabled(!selectedDate.isEmpty()); next.setEnabled(!selectedDate.isEmpty() && selectedDate.compareTo(AIReportsReader.today()) < 0);
        all.setSelected(selectedDate.isEmpty());
    }
    private void moveDate(int amount) { if (!selectedDate.isEmpty()) selectDate(AIReportsReader.moveDay(selectedDate, amount, AIReportsReader.today())); }
    private void selectDate(String value) {
        if (!value.isEmpty() && (!AIReportsReader.validDay(value) || value.compareTo(AIReportsReader.today()) > 0)) return;
        selectedDate = value; applyFilters(true);
    }
    private void chooseDate() {
        LocalDate current = LocalDate.parse(selectedDate.isEmpty() ? AIReportsReader.yesterday() : selectedDate);
        if (current.getYear() < 1900) { typeDate(); return; }
        DatePickerDialog picker = new DatePickerDialog(this, (view, year, month, day) -> selectDate(LocalDate.of(year, month + 1, day).toString()), current.getYear(), current.getMonthValue() - 1, current.getDayOfMonth());
        picker.getDatePicker().setMaxDate(LocalDate.parse(AIReportsReader.today()).atTime(23, 59).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        picker.setButton(AlertDialog.BUTTON_NEUTRAL, "输入日期", (dialog, which) -> typeDate()); picker.show();
    }
    private void typeDate() {
        EditText input = new EditText(this); input.setSingleLine(true); input.setTextSize(16); input.setHint("YYYY-MM-DD"); input.setText(selectedDate);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("选择工作日期（北京时间）").setView(input).setPositiveButton("确定", null).setNegativeButton("取消", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = input.getText().toString();
            if (!AIReportsReader.validDay(value) || value.compareTo(AIReportsReader.today()) > 0) { input.setError("请输入不晚于北京时间今天的有效 ISO 日期"); return; }
            selectDate(value); dialog.dismiss();
        })); dialog.show();
    }
    private void showReport(ReportRow row) {
        String raw = row.raw.optString("content"); detailId = row.raw.optString("id");
        LinearLayout body = new LinearLayout(this); body.setOrientation(LinearLayout.VERTICAL); body.setPadding(dp(20), dp(8), dp(20), dp(12));
        TextView stamp = label(submissionLabel(row.raw), 13, MUTED); body.addView(stamp);
        CheckBox original = new CheckBox(this); original.setText("显示完整原文"); original.setMinHeight(dp(48)); body.addView(original);
        TextView text = label("", 16, INK); text.setTextIsSelectable(true); text.setLineSpacing(dp(4), 1); text.setPadding(0, dp(8), 0, dp(12));
        String display = AIReportsReader.content(raw).displayBody;
        text.setText(display.isEmpty() ? "这份汇报只有工作日期，未包含正文。" : markdown(display)); body.addView(text);
        original.setOnCheckedChangeListener((button, checked) -> text.setText(checked ? raw : display.isEmpty() ? "这份汇报只有工作日期，未包含正文。" : markdown(display)));
        ScrollView scroll = new ScrollView(this); scroll.addView(body);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(row.author + (row.workDate.isEmpty() ? "" : " · " + row.workDate)).setView(scroll)
                .setPositiveButton("复制原文", (selected, which) -> copy(raw))
                .setNeutralButton("分享原文", (selected, which) -> share(row))
                .setNegativeButton("关闭", null).create();
        detailDialog = dialog;
        dialog.setOnDismissListener(ignored -> { if (detailDialog == dialog) { detailDialog = null; detailId = ""; } }); dialog.show();
    }
    private void share(ReportRow row) {
        Intent intent = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, row.raw.optString("content"))
                .putExtra(Intent.EXTRA_SUBJECT, "AI 汇报 · " + row.author);
        try { startActivity(Intent.createChooser(intent, "分享汇报原文")); }
        catch (android.content.ActivityNotFoundException missing) { Toast.makeText(this, "没有找到可接收文本的应用", Toast.LENGTH_LONG).show(); }
    }
    private static String submissionLabel(JSONObject row) {
        java.time.Instant value = AIReportsReader.submissionInstant(row.optString("created_at"));
        return value == null ? "提交时间未知：" + row.optString("created_at") : "提交于 " + DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT).withZone(AIReportsReader.BEIJING).format(value) + "（北京时间）";
    }
    /** A small native span renderer: no HTML, scripts, automatic links or network resources. */
    static CharSequence markdown(String source) {
        SpannableStringBuilder result = new SpannableStringBuilder(); boolean code = false;
        String[] lines = source.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i]; if (line.trim().startsWith("```")) { code = !code; if (i + 1 < lines.length) result.append('\n'); continue; }
            int start = result.length(); Matcher heading = HEADING.matcher(line);
            if (code) result.append(line);
            else if (heading.matches()) inline(result, heading.group(2));
            else if (line.matches("^[ \\t]*[-*+][ \\t]+.*")) inline(result, line.replaceFirst("^[ \\t]*[-*+][ \\t]+", "• "));
            else inline(result, line.startsWith("> ") ? line.substring(2) : line);
            int end = result.length();
            if (end > start) {
                if (code) { result.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); result.setSpan(new BackgroundColorSpan(0xffeeeee8), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); }
                else if (heading.matches()) { result.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); result.setSpan(new RelativeSizeSpan(heading.group(1).length() <= 2 ? 1.25f : 1.1f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); }
                else if (line.startsWith("> ")) result.setSpan(new ForegroundColorSpan(MUTED), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            if (i + 1 < lines.length) result.append('\n');
        }
        return result;
    }
    private static void inline(SpannableStringBuilder result, String text) {
        for (int at = 0; at < text.length();) {
            String marker = text.startsWith("**", at) ? "**" : text.startsWith("__", at) ? "__" : text.charAt(at) == '`' ? "`" : null;
            int closing = marker == null ? -1 : text.indexOf(marker, at + marker.length());
            if (closing > at + (marker == null ? 0 : marker.length())) {
                int start = result.length(); result.append(text.substring(at + marker.length(), closing));
                result.setSpan(marker.equals("`") ? new TypefaceSpan("monospace") : new StyleSpan(Typeface.BOLD), start, result.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                at = closing + marker.length();
            } else result.append(text.charAt(at++));
        }
    }
    private static final class ReportRow {
        final JSONObject raw; final String author, workDate, searchable, preview;
        ReportRow(JSONObject raw) {
            this.raw = raw; author = raw.optString("author"); workDate = AIReportsReader.workDate(raw);
            String content = raw.optString("content"); searchable = (author + "\n" + content + "\n" + workDate).toLowerCase(Locale.ROOT);
            String body = AIReportsReader.content(content).displayBody;
            preview = body.codePointCount(0, body.length()) > 240 ? body.substring(0, body.offsetByCodePoints(0, 240)) + "…" : body;
        }
    }
    private final class ReportAdapter extends BaseAdapter {
        private List<ReportRow> rows = new ArrayList<>();
        void submit(List<ReportRow> nextRows) { rows = nextRows; notifyDataSetChanged(); }
        @Override public int getCount() { return rows.size(); }
        @Override public ReportRow getItem(int position) { return rows.get(position); }
        @Override public long getItemId(int position) { return position; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            RowHolder holder;
            if (recycled == null) {
                holder = new RowHolder(); holder.root = new LinearLayout(ReportsActivity.this); holder.root.setOrientation(LinearLayout.VERTICAL); holder.root.setPadding(dp(8), dp(16), dp(8), dp(16)); holder.root.setMinimumHeight(dp(72));
                holder.title = label("", 16, INK); holder.title.setTypeface(null, Typeface.BOLD); holder.root.addView(holder.title);
                holder.body = label("", 15, INK); holder.body.setMaxLines(4); holder.body.setEllipsize(android.text.TextUtils.TruncateAt.END); holder.body.setPadding(0, dp(8), 0, dp(6)); holder.root.addView(holder.body);
                holder.stamp = label("", 12, MUTED); holder.root.addView(holder.stamp); holder.root.setTag(holder); recycled = holder.root;
            } else holder = (RowHolder) recycled.getTag();
            ReportRow row = getItem(position); holder.title.setText(row.author + " · " + (row.workDate.isEmpty() ? "工作日期未知" : row.workDate)); holder.body.setText(row.preview.isEmpty() ? "未包含正文" : row.preview); holder.stamp.setText(submissionLabel(row.raw)); holder.root.setOnClickListener(v -> showReport(row)); return recycled;
        }
    }
    private static final class RowHolder { LinearLayout root; TextView title, body, stamp; }
    @Override protected void onReadAccessChanged() {
        if (detailDialog != null) detailDialog.dismiss();
        detailId = ""; records.clear(); haveData = false; complete = false;
        if (adapter != null) adapter.submit(new ArrayList<>());
        if (summary != null) summary.setText("正在核对当前工作台访问范围，旧副本单独保留。");
    }
    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putString("report_date", selectedDate); saved.putString("report_author", selectedAuthor); saved.putString("report_query", query);
        saved.putString("report_detail", detailDialog != null && detailDialog.isShowing() ? detailId : "");
        if (list != null) { saved.putInt("report_position", list.getFirstVisiblePosition()); View first = list.getChildAt(0); saved.putInt("report_top", first == null ? 0 : first.getTop()); }
        super.onSaveInstanceState(saved);
    }
    @Override protected void onDestroy() { if (detailDialog != null) detailDialog.dismiss(); super.onDestroy(); }
}

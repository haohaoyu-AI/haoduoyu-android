package xyz.haoduoyu.personal;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.graphics.Typeface;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import xyz.haoduoyu.personal.offline.IdeaPool;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

final class NativeIdeasPanel extends LinearLayout {
    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static final String[] FILTERS = {"open", "landed", "dropped"};
    private static final String[] FILTER_NAMES = {"进行中", "已落地", "不做了"};
    private final Activity activity;
    private final Consumer<IdeaPool.Item> showNote;
    private final LinearLayout filters, cards;
    private final TextView header;
    private final TextView[] filterTitles = new TextView[FILTERS.length];
    private final TextView[] filterCounts = new TextView[FILTERS.length];
    private final Button source;
    private final Set<String> expanded = new HashSet<>();
    private OfflineRuntime runtime;
    private JSONObject snapshot;
    private boolean shown, readPublic;
    private int filter, requestNumber;
    private Future<?> read;
    private AlertDialog conversion;
    private com.google.android.material.bottomsheet.BottomSheetDialog linkedSheet;
    private IdeaPool.PublicItems published;
    private String publicError = "";

    NativeIdeasPanel(Activity activity, Consumer<IdeaPool.Item> showNote) {
        super(activity);
        this.activity = activity;
        this.showNote = showNote;
        setOrientation(VERTICAL);
        setTag("native-ideas");
        header = label("想法池", 21, WorkbenchTheme.INK);
        header.setTypeface(null, Typeface.BOLD);
        addView(header);
        source = button("");
        source.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        source.setTag("ideas-source");
        source.setOnClickListener(v -> {
            PopupMenu menu = new PopupMenu(activity, source);
            menu.getMenu().add(0, 1, 0, "本机碎碎念");
            menu.getMenu().add(0, 2, 1, "网站公开（只读）");
            menu.setOnMenuItemClickListener(choice -> { selectSource(choice.getItemId() == 2); return true; });
            menu.show();
        });
        addView(source, new LayoutParams(-2, -2));
        filters = new LinearLayout(activity);
        addView(filters);
        for (int i = 0; i < FILTERS.length; i++) addFilter(i);
        cards = new LinearLayout(activity);
        cards.setOrientation(VERTICAL);
        addView(cards, verticalSpace(10));
    }

    void bind(OfflineRuntime runtime, JSONObject snapshot) {
        this.runtime = runtime;
        this.snapshot = snapshot;
        if (shown && !readPublic) paint();
    }

    void useShellHeading() { header.setVisibility(GONE); }

    void setPageShown(boolean shown) {
        this.shown = shown;
        setVisibility(shown ? VISIBLE : GONE);
        if (shown) paint();
        else clearRead();
    }

    void pause() {
        if (conversion != null) conversion.dismiss();
        if (linkedSheet != null) linkedSheet.dismiss();
        clearRead();
    }

    private void clearRead() {
        if (read != null) read.cancel(true);
        read = null;
        requestNumber++;
        readPublic = false;
        published = null;
        publicError = "";
    }

    private void selectSource(boolean website) {
        if (website == readPublic) return;
        if (!website) clearRead();
        readPublic = website;
        expanded.clear();
        filter = 0;
        if (website) fetchPublic();
        else paint();
    }

    private void fetchPublic() {
        if (runtime == null || read != null || !shown) return;
        final int request = ++requestNumber;
        publicError = "";
        AtomicReference<IdeaPool.PublicItems> result = new AtomicReference<>();
        read = runtime.runOwnedNetworkTask(api -> {
            long retryAt = Long.parseLong(runtime.repository.uiState("server_retry_until", "0"));
            if (retryAt > System.currentTimeMillis())
                throw new IllegalStateException("网站要求稍后再试");
            result.set(IdeaPool.PublicItems.read(api));
        }, () -> {
            if (request != requestNumber) return;
            read = null;
            published = result.get();
            paint();
        }, failure -> {
            if (request != requestNumber) return;
            read = null;
            publicError = "暂时无法读取网站公开想法池";
            paint();
        });
        paint();
    }

    private void paint() {
        source.setText(readPublic ? "来源 · 网站公开（只读）" : "来源 · 本机碎碎念");
        source.setContentDescription(source.getText() + "，切换来源");
        source.setTextColor(WorkbenchTheme.color(activity, WorkbenchTheme.MUTED));
        source.setCompoundDrawables(null, null, WorkbenchTheme.icon(activity, "down", WorkbenchTheme.MUTED), null);
        source.setEnabled(runtime != null);
        cards.removeAllViews();
        filters.setVisibility(runtime != null && snapshot != null && (!readPublic || published != null) ? VISIBLE : GONE);
        if (runtime == null || snapshot == null) {
            cards.addView(label("正在读取本机资料…", 14, WorkbenchTheme.MUTED));
            return;
        }
        if (readPublic && published == null) {
            boolean failed = !publicError.isEmpty();
            cards.addView(label(failed ? publicError : "正在读取网站公开想法…", 14, WorkbenchTheme.MUTED));
            if (failed) {
                Button retry = button("重新读取");
                retry.setOnClickListener(v -> fetchPublic());
                cards.addView(retry, new LayoutParams(-2, -2));
            }
            return;
        }
        List<IdeaPool.Item> items;
        try {
            items = readPublic ? new ArrayList<>(published.items) : new IdeaPool(runtime.repository).localItems(snapshot);
        } catch (RuntimeException invalid) {
            filters.setVisibility(GONE);
            cards.addView(label("本机想法暂时无法读取", 14, WorkbenchTheme.MUTED));
            return;
        }
        for (int i = 0; i < FILTERS.length; i++) {
            int count = 0;
            for (IdeaPool.Item item : items) if (matches(i, item)) count++;
            boolean active = filter == i;
            android.view.View cell = filters.getChildAt(i);
            cell.setSelected(active);
            cell.setBackground(WorkbenchChrome.tab(activity, active));
            cell.setContentDescription(FILTER_NAMES[i] + "，" + count + " 项");
            int textColor = WorkbenchTheme.color(activity, active ? WorkbenchTheme.ACCENT : WorkbenchTheme.MUTED);
            filterTitles[i].setTextColor(textColor);
            TextView badge = filterCounts[i];
            badge.setText(String.valueOf(count));
            badge.setTextColor(textColor);
            badge.setBackground(WorkbenchTheme.surface(activity, active ? WorkbenchTheme.ACCENT_MUTED : WorkbenchTheme.SURFACE, 12, false));
        }
        if (readPublic && published.total > items.size()) {
            cards.addView(label("最近 " + items.size() + " 条 · 共 " + published.total + " 条", 12, WorkbenchTheme.MUTED),
                    verticalSpace(0));
        }
        if ("landed".equals(FILTERS[filter])) items.sort(Comparator.comparing((IdeaPool.Item item) -> item.landedAt).reversed());
        int count = 0;
        for (IdeaPool.Item item : items) {
            if (!matches(filter, item)) continue;
            cards.addView(card(item), verticalSpace(count++ == 0 ? 0 : 10));
        }
        if (count == 0) cards.addView(label(items.isEmpty() ? "想法池还是空的" : "这一栏还没有想法", 14, WorkbenchTheme.MUTED));
    }

    private void addFilter(int index) {
        LinearLayout cell = new LinearLayout(activity);
        cell.setGravity(Gravity.CENTER);
        cell.setBaselineAligned(false);
        cell.setMinimumHeight(dp(48));
        cell.setFocusable(true);
        cell.setTag("ideas-filter:" + FILTERS[index]);
        cell.setOnClickListener(v -> { filter = index; paint(); });
        TextView title = label(FILTER_NAMES[index], 14, WorkbenchTheme.MUTED);
        title.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        cell.addView(title);
        TextView badge = label("0", 12, WorkbenchTheme.MUTED);
        badge.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        badge.setGravity(Gravity.CENTER);
        badge.setMinWidth(dp(20));
        badge.setPadding(dp(4), 0, dp(4), 0);
        LayoutParams space = new LayoutParams(-2, -2);
        space.leftMargin = dp(4);
        cell.addView(badge, space);
        filters.addView(cell, new LayoutParams(0, -2, 1));
        filterTitles[index] = title;
        filterCounts[index] = badge;
    }

    private boolean matches(int index, IdeaPool.Item item) {
        return index == 0 ? "idea".equals(item.status) || "todo".equals(item.status) : FILTERS[index].equals(item.status);
    }

    private LinearLayout card(IdeaPool.Item item) {
        LinearLayout card = new LinearLayout(activity);
        card.setOrientation(VERTICAL);
        card.setPadding(dp(16), dp(4), dp(12), dp(8));
        card.setBackground(WorkbenchTheme.surface(activity, WorkbenchTheme.SURFACE, 16, true));
        LinearLayout meta = new LinearLayout(activity);
        meta.setBaselineAligned(false);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        TextView status = label(item.label, 12, WorkbenchTheme.MUTED);
        status.setMaxLines(1);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setPadding(dp(8), dp(4), dp(8), dp(4));
        status.setBackground(WorkbenchTheme.surface(activity, WorkbenchTheme.BACKGROUND, 8, false));
        status.setMaxWidth(dp(135));
        meta.addView(status, new LayoutParams(-2, -2));
        if (item.priority > 0) {
            String stars = String.join("", Collections.nCopies(Math.min(item.priority, 5), "★"));
            TextView priority = label(stars, 14, WorkbenchTheme.MUTED);
            priority.setPadding(dp(6), 0, 0, 0);
            priority.setContentDescription("优先级 " + item.priority + " 星");
            meta.addView(priority, new LayoutParams(-2, -2));
        }
        TextView day = label(prettyDate(item.date), 12, WorkbenchTheme.MUTED);
        day.setGravity(Gravity.END);
        meta.addView(day, new LayoutParams(0, -2, 1));
        if (!readPublic) {
            Button more = button("");
            WorkbenchChrome.iconButton(more, "more", "更多操作 · " + IdeaPool.title(item.text), WorkbenchTheme.MUTED);
            more.setTag("idea-more");
            more.setOnClickListener(v -> showMore(more, item));
            meta.addView(more, new LayoutParams(dp(48), dp(48)));
        }
        card.addView(meta, new LayoutParams(-1, -2));
        boolean landed = "landed".equals(item.status);
        TextView title = label(IdeaPool.title(item.text), 17, WorkbenchTheme.INK);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title, verticalSpace(8));
        if (landed && !item.landedAt.isEmpty()) {
            try {
                String date = Instant.parse(item.landedAt).atZone(BEIJING).toLocalDate().toString();
                card.addView(label(prettyDate(date) + "落地", 12, WorkbenchTheme.MUTED), verticalSpace(3));
            } catch (RuntimeException invalid) { /* The reported landing status still applies. */ }
        }
        String body = IdeaPool.body(item.text);
        if (!body.isEmpty()) {
            TextView details = label(body, 14, WorkbenchTheme.MUTED);
            details.setLineSpacing(dp(2), 1f);
            boolean open = expanded.contains(item.key);
            boolean longBody = body.length() > 120 || body.split("\n", -1).length > 3;
            if (longBody && !open) {
                details.setEllipsize(TextUtils.TruncateAt.END);
                details.setMaxLines(3);
            }
            card.addView(details, verticalSpace(6));
            if (longBody) {
                Button expand = button(open ? "收起" : "展开");
                expand.setOnClickListener(v -> {
                    if (!expanded.add(item.key)) expanded.remove(item.key);
                    paint();
                });
                card.addView(expand, new LayoutParams(-2, -2));
            }
        }
        if (readPublic) return card;
        if(item.todos.isEmpty())card.addView(label("保存于本机想法池 · 尚未关联待办",14,WorkbenchTheme.MUTED),verticalSpace(8));
        if (!item.todos.isEmpty()) {
            card.addView(label("关联待办", 12, WorkbenchTheme.MUTED), verticalSpace(8));
            for (JSONObject todo : item.todos) {
                String link = IdeaPool.linkStatus(snapshot, item.key, todo.optString("source_id"));
                card.addView(todo(todo,link), verticalSpace(3));
                if(link.contains("网站要求登录")){
                    Button retry=button("已登录，重新核对关联");
                    retry.setOnClickListener(v->{retry.setEnabled(false);runtime.local.execute(()->{
                        try{new IdeaPool(runtime.repository).requestLinkRetry(item.key,todo.optString("source_id"));runtime.changed();runtime.requestSyncExplicit();}
                        catch(Exception failure){activity.runOnUiThread(()->retry.setEnabled(true));}
                    });});card.addView(retry);
                }
            }
        }
        LinearLayout actions = new LinearLayout(activity);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (!item.todos.isEmpty()) {
            Button view = button("查看待办");
            view.setTextColor(WorkbenchTheme.color(activity, WorkbenchTheme.ACCENT));
            view.setOnClickListener(v -> viewLinked(item));
            actions.addView(view);
        } else if (matches(0, item)) {
            Button convert = button("转成待办");
            WorkbenchChrome.primary(convert);
            convert.setOnClickListener(v -> openConversion(item.key, item.text));
            actions.addView(convert);
        }
        card.addView(actions, verticalSpace(4));
        return card;
    }

    private void viewLinked(IdeaPool.Item item) {
        if (linkedSheet != null) linkedSheet.dismiss();
        LinearLayout panel = WorkbenchChrome.panel(activity, "关联待办");
        for (JSONObject row : item.todos) {
            TextView title = label(row.optString("text"), 16, WorkbenchTheme.INK);
            panel.addView(title, verticalSpace(8));
            String location = row.isNull("date") ? "未来待办" : prettyDate(row.optString("date"));
            String state = !IdeaPool.live(row) ? "已删除" : IdeaPool.completed(row) ? "已完成" : "待完成";
            panel.addView(label(location + " · " + state + " · " +
                    IdeaPool.linkStatus(snapshot, item.key, row.optString("source_id")), 14, WorkbenchTheme.MUTED));
            if (IdeaPool.live(row)) {
                Button open = button("打开" + (row.isNull("date") ? "未来待办" : "当天待办"));
                open.setOnClickListener(v -> {
                    android.content.Intent intent = NativeNavigation.intent(activity, "todo");
                    if (row.isNull("date")) intent.putExtra("open_future_todos", true);
                    else intent.putExtra("open_todo_date", row.optString("date"));
                    if (linkedSheet != null) linkedSheet.dismiss();
                    activity.startActivity(intent);
                });
                panel.addView(open, new LayoutParams(-2, -2));
            }
        }
        linkedSheet = WorkbenchChrome.sheet(activity, panel, "关联待办");
        linkedSheet.setOnDismissListener(dialog -> { if (dialog == linkedSheet) linkedSheet = null; });
        linkedSheet.show();
    }

    private void showMore(Button anchor, IdeaPool.Item item) {
        PopupMenu menu = new PopupMenu(activity, anchor);
        menu.getMenu().add(0, 1, 0, "在碎碎念里看").setOnMenuItemClickListener(choice -> { showNote.accept(item); return true; });
        if (!"landed".equals(item.status) || item.todos.stream().noneMatch(IdeaPool::live)) {
            menu.getMenu().add(0, 2, 1, "更改状态").setOnMenuItemClickListener(choice -> { changeStatus(item); return true; });
        }
        menu.show();
    }

    private void changeStatus(IdeaPool.Item item) {
        boolean closed = !matches(0, item);
        String[] choices = closed ? new String[]{"撤回"} : new String[]{"已落地", "不做了"};
        new AlertDialog.Builder(activity).setTitle("更改想法状态").setItems(choices, (dialog, which) -> {
            String next = closed ? "idea" : which == 0 ? "landed" : "dropped";
            runtime.local.execute(() -> {
                try {
                    new IdeaPool(runtime.repository).mark(item, next);
                    runtime.changed();
                    runtime.requestSync();
                } catch (Exception failed) {
                    activity.runOnUiThread(() -> Toast.makeText(activity, "状态未更新，请重新查看这条想法", Toast.LENGTH_SHORT).show());
                }
            });
        }).show();
    }

    private TextView todo(JSONObject row, String link) {
        boolean live = IdeaPool.live(row);
        String when = !live ? "已删除" : row.isNull("date") ? "未来待办" : prettyDate(row.optString("date"));
        String marker = !live ? "×" : IdeaPool.completed(row) ? "✓" : "○";
        TextView view = label(marker + "  " + row.optString("text") + " · " + "本机 / " + when + " · " + link, 13, WorkbenchTheme.INK);
        view.setPadding(dp(8), dp(5), dp(8), dp(5));
        view.setBackground(WorkbenchTheme.surface(activity, 0x82efe6e1, 8, false));
        return view;
    }

    void openConversion(String ideaKey, String original) {
        if (runtime == null || conversion != null) return;
        LocalDate today = LocalDate.now(BEIJING);
        String token = UUID.randomUUID().toString();
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(VERTICAL);
        form.setPadding(dp(20), dp(6), dp(20), dp(8));
        TextView caption = label((ideaKey == null ? "来自碎碎念 · " : "来自想法 · ") + IdeaPool.title(original),
                13, WorkbenchTheme.MUTED);
        caption.setMaxLines(2);
        caption.setEllipsize(TextUtils.TruncateAt.END);
        form.addView(caption);
        EditText text = new EditText(activity);
        text.setHint("待办内容");
        text.setSingleLine(true);
        text.setTextSize(16);
        text.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
        text.setText(IdeaPool.todoText(original));
        form.addView(text, verticalSpace(4));

        RadioGroup dates = new RadioGroup(activity);
        RadioButton future = addChoice(dates, "未来待办");
        RadioButton currentDay = addChoice(dates, "今天");
        RadioButton tomorrow = addChoice(dates, "明天");
        RadioButton other = addChoice(dates, "自选日期");
        if (ideaKey == null) dates.check(currentDay.getId());
        else dates.check(future.getId());
        form.addView(dates, verticalSpace(4));
        LocalDate[] custom = new LocalDate[1];
        Button calendar = button("选择日期");
        calendar.setVisibility(GONE);
        calendar.setOnClickListener(v -> {
            LocalDate initial = custom[0] == null ? today : custom[0];
            DatePickerDialog picker = new DatePickerDialog(activity, (view, y, m, d) -> {
                custom[0] = LocalDate.of(y, m + 1, d);
                calendar.setText(custom[0].toString());
            }, initial.getYear(), initial.getMonthValue() - 1, initial.getDayOfMonth());
            Calendar first = Calendar.getInstance();
            first.clear();
            first.set(today.getYear(), today.getMonthValue() - 1, today.getDayOfMonth());
            picker.getDatePicker().setMinDate(first.getTimeInMillis());
            picker.show();
        });
        dates.setOnCheckedChangeListener((group, id) -> {
            calendar.setVisibility(id == other.getId() ? VISIBLE : GONE);
            if (id == other.getId() && custom[0] == null) calendar.performClick();
        });
        form.addView(calendar, new LayoutParams(-2, -2));
        if (ideaKey != null) form.addView(label("先保存到本机，开启同步后关联网站待办。", 13, WorkbenchTheme.MUTED), verticalSpace(6));
        TextView error = label("", 13, WorkbenchTheme.ACCENT);
        error.setVisibility(GONE);
        form.addView(error, verticalSpace(6));
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.addView(form);
        AlertDialog dialog = new AlertDialog.Builder(activity).setTitle("转成待办").setView(scroll)
                .setPositiveButton("转成待办", null).setNegativeButton("取消", null).create();
        conversion = dialog;
        dialog.setOnDismissListener(d -> { if (conversion == dialog) conversion = null; });
        dialog.show();
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        Button submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        submit.setOnClickListener(v -> {
            int selected = dates.getCheckedRadioButtonId();
            LocalDate day = selected == currentDay.getId() ? today
                    : selected == tomorrow.getId() ? today.plusDays(1) : selected == other.getId() ? custom[0] : null;
            if (selected == other.getId() && day == null) {
                error.setText("请选一个日子");
                error.setVisibility(VISIBLE);
                return;
            }
            String value = text.getText().toString();
            if (value.trim().isEmpty()) {
                error.setText("请输入待办内容");
                error.setVisibility(VISIBLE);
                return;
            }
            submit.setEnabled(false);
            dialog.setCancelable(false);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(false);
            String date = day == null ? null : day.toString();
            runtime.local.execute(() -> {
                try {
                    new IdeaPool(runtime.repository).convert(ideaKey, value, date, token);
                    runtime.changed();
                    runtime.requestSync();
                    activity.runOnUiThread(() -> {
                        if (conversion == dialog) {
                            dialog.dismiss();
                            Toast.makeText(activity, date == null ? "已保存未来待办" : "已保存 " + date + " 待办", Toast.LENGTH_SHORT).show();
                        }
                    });
                } catch (Exception failure) {
                    activity.runOnUiThread(() -> {
                        if (conversion != dialog) return;
                        error.setText(failure.getMessage() == null ? "待办未保存" : failure.getMessage());
                        error.setVisibility(VISIBLE);
                        submit.setEnabled(true);
                        dialog.setCancelable(true);
                        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setEnabled(true);
                    });
                }
            });
        });
    }

    private RadioButton addChoice(RadioGroup group, String value) {
        RadioButton button = new RadioButton(activity);
        button.setId(generateViewId());
        button.setText(value);
        button.setMinimumHeight(dp(44));
        group.addView(button, new RadioGroup.LayoutParams(-1, -2));
        return button;
    }

    private static String prettyDate(String raw) {
        try {
            LocalDate date = LocalDate.parse(raw);
            return date.getMonthValue() + "月" + date.getDayOfMonth() + "日";
        } catch (RuntimeException invalid) { return raw; }
    }

    private LayoutParams verticalSpace(int margin) {
        LayoutParams params = new LayoutParams(-1, -2);
        params.topMargin = dp(margin);
        return params;
    }

    private int dp(int value) { return WorkbenchTheme.dp(activity, value); }

    private TextView label(String text, int size, int color) {
        TextView view = new TextView(activity);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(xyz.haoduoyu.personal.WorkbenchTheme.color(view.getContext(),color));
        return view;
    }

    private Button button(String value) {
        Button button = new Button(activity);
        WorkbenchTheme.button(button);
        button.setText(value);
        button.setTextSize(13);
        button.setPadding(dp(6), dp(7), dp(6), dp(7));
        return button;
    }
}

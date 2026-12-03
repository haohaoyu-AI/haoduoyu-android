package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.YearMonth;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import xyz.haoduoyu.personal.WorkbenchTheme;

/** The shared month calendar used by the historical AI reports and diagnosis pages. */
final class NativeReportCalendar extends LinearLayout {
    static final int SELECTED = 0xffa45042;
    private final LinearLayout controls, grid;
    private final TextView title;
    private final Button previous, next;
    private final String dayTag;
    private final Consumer<String> select;
    private boolean arrowsBeside;

    NativeReportCalendar(Context context, String dayTag, IntConsumer move, Consumer<String> select) {
        super(context);
        this.dayTag = dayTag;
        this.select = select;
        controls = new LinearLayout(context);
        controls.setGravity(Gravity.CENTER_VERTICAL);
        grid = new LinearLayout(context);
        grid.setOrientation(VERTICAL);
        title = label("");
        title.setTextSize(18);
        title.setTypeface(null, Typeface.BOLD);
        title.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        previous = arrow("‹", "上个月", () -> move.accept(-1));
        next = arrow("›", "下个月", () -> move.accept(1));
        layoutControls(false);
    }

    void setControlTags(String previousTag, String titleTag, String nextTag) {
        previous.setTag(previousTag);
        title.setTag(titleTag);
        next.setTag(nextTag);
    }

    @Override protected void onMeasure(int width, int height) {
        // Keep seven readable day columns on narrow screens and at large font sizes.
        boolean beside = MeasureSpec.getSize(width) >= dp(320) && getResources().getConfiguration().fontScale <= 1.3f;
        if (beside != arrowsBeside) layoutControls(beside);
        super.onMeasure(width, height);
    }

    private void layoutControls(boolean beside) {
        arrowsBeside = beside;
        controls.removeAllViews();
        removeAllViews();
        setOrientation(beside ? HORIZONTAL : VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        if (beside) {
            controls.setOrientation(VERTICAL);
            controls.addView(title, new LayoutParams(-1, -2));
            controls.addView(grid, new LayoutParams(-1, -2));
            addView(previous, new LayoutParams(dp(44), dp(44)));
            LayoutParams middle = new LayoutParams(0, -2, 1);
            middle.setMargins(dp(4), 0, dp(4), 0);
            addView(controls, middle);
            addView(next, new LayoutParams(dp(44), dp(44)));
        } else {
            controls.setOrientation(HORIZONTAL);
            controls.addView(previous, new LayoutParams(dp(44), dp(44)));
            controls.addView(title, new LayoutParams(0, -2, 1));
            controls.addView(next, new LayoutParams(dp(44), dp(44)));
            addView(controls, new LayoutParams(-1, -2));
            addView(grid, new LayoutParams(-1, -2));
        }
    }

    void display(YearMonth month, String selected, Set<String> daysWithRecords) {
        title.setText(month.getYear() + "年" + month.getMonthValue() + "月");
        grid.removeAllViews();
        LinearLayout weekdays = new LinearLayout(getContext());
        for (String name : new String[]{"日", "一", "二", "三", "四", "五", "六"}) {
            TextView day = label(name);
            day.setTextColor(WorkbenchTheme.color(day.getContext(),WorkbenchTheme.MUTED));
            weekdays.addView(day, new LayoutParams(0, dp(32), 1));
        }
        grid.addView(weekdays);
        int first = month.atDay(1).getDayOfWeek().getValue() % 7;
        int slots = ((first + month.lengthOfMonth() + 6) / 7) * 7;
        for (int offset = 0; offset < slots; offset += 7) {
            LinearLayout week = new LinearLayout(getContext());
            for (int column = 0; column < 7; column++) {
                int number = offset + column - first + 1;
                View cell = number < 1 || number > month.lengthOfMonth() ? new View(getContext())
                        : day(number, month.atDay(number).toString(), selected, daysWithRecords);
                week.addView(cell, new LayoutParams(0, dp(44), 1));
            }
            grid.addView(week, new LayoutParams(-1, dp(44)));
        }
    }

    private Button day(int number, String value, String selected, Set<String> daysWithRecords) {
        Button button = button(Integer.toString(number), () -> select.accept(value));
        button.setTag(dayTag + value);
        boolean current = value.equals(selected);
        boolean saved = daysWithRecords.contains(value);
        button.setContentDescription(value + (saved ? "，有本机已保存诊断" : "") + (current ? "，已选择" : ""));
        button.setSelected(current);
        if (saved) button.setTypeface(null, Typeface.BOLD);
        if (current) {
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(SELECTED);
            LayerDrawable highlight = new LayerDrawable(new android.graphics.drawable.Drawable[]{circle});
            highlight.setLayerSize(0, dp(28), dp(28));
            highlight.setLayerGravity(0, Gravity.CENTER);
            button.setBackground(highlight);
            button.setTextColor(Color.WHITE);
        }
        return button;
    }

    private Button arrow(String glyph, String description, Runnable action) {
        Button button = button(glyph, action);
        button.setTextSize(24);
        button.setContentDescription(description);
        return button;
    }

    private Button button(String label, Runnable action) {
        Button button = new Button(getContext());
        button.setText(label);
        button.setTextSize(13);
        button.setTextColor(WorkbenchTheme.color(button.getContext(),WorkbenchTheme.INK));
        button.setAllCaps(false);
        button.setMinWidth(0);
        button.setMinimumWidth(0);
        button.setPadding(0, 0, 0, 0);
        button.setGravity(Gravity.CENTER);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setStateListAnimator(null);
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView label(String value) {
        TextView label = new TextView(getContext());
        label.setText(value);
        label.setTextColor(WorkbenchTheme.color(label.getContext(),WorkbenchTheme.INK));
        label.setTextSize(12);
        label.setGravity(Gravity.CENTER);
        return label;
    }

    private int dp(int value) { return WorkbenchTheme.dp(getContext(), value); }
}

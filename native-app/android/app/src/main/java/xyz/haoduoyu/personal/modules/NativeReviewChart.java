package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.MotionEvent;
import android.view.View;
import java.util.function.Consumer;
import xyz.haoduoyu.personal.WorkbenchTheme;

/** Draws the recorded article points and only joins consecutive known rolling medians. */
final class NativeReviewChart extends View {
    enum Mode { QUADRANT, READS, CTR }
    private final ReviewTrends series;
    private final Mode mode;
    private final Consumer<String> openArticle;
    private final Paint ink = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private double maxY = 1, maxCtr;
    private boolean hasValues;
    private ReviewTrends.Point pressed;

    NativeReviewChart(Context context, ReviewTrends series, Mode mode, Consumer<String> openArticle) {
        super(context);
        this.series = series;
        this.mode = mode;
        this.openArticle = openArticle;
        this.density = getResources().getDisplayMetrics().density;
        setClickable(true);
        int count = 0;
        for (ReviewTrends.Point point : series.points) {
            Double value = value(point);
            if (value == null) continue;
            count++;
            maxY = Math.max(maxY, value);
            if (mode == Mode.QUADRANT) maxCtr = Math.max(maxCtr, point.ctr);
        }
        hasValues = count > 0;
        if (mode != Mode.QUADRANT) for (ReviewTrends.Day day : series.days) {
            Double median = mode == Mode.CTR ? day.ctr : day.reads;
            if (median != null) {
                hasValues = true;
                maxY = Math.max(maxY, median);
            }
        }
        if (mode != Mode.CTR && series.hit != null) maxY = Math.max(maxY, series.hit);
        if (mode == Mode.QUADRANT) {
            if (series.ctrGuide != null) maxCtr = Math.max(maxCtr, series.ctrGuide);
            maxCtr = Math.max(20, Math.ceil((maxCtr + 2) / 5) * 5);
        }
        setContentDescription((mode == Mode.QUADRANT ? "点击率与阅读" : mode == Mode.CTR ? "点击率走势" : "阅读走势")
                + "，" + count + " 篇有效观测，" + series.plotStart + " 至 " + series.end);
    }

    private Double value(ReviewTrends.Point point) {
        if (mode == Mode.QUADRANT && point.ctr == null) return null;
        return mode == Mode.CTR ? point.ctr : point.reads;
    }
    private float left() { return 45 * density; }
    private float right() { return getWidth() - 12 * density; }
    private float top() { return 15 * density; }
    private float bottom() { return getHeight() - 29 * density; }
    private float x(double ratio) { return (float) (left() + ratio * (right() - left())); }
    private float y(double value) {
        double ratio = mode == Mode.CTR ? value / maxY : Math.log1p(value) / Math.log1p(maxY);
        return (float) (bottom() - ratio * (bottom() - top()));
    }
    private double position(java.time.LocalDate date, double fraction) {
        return (date.toEpochDay() - series.plotStart.toEpochDay() + fraction) / series.days.size();
    }
    private float pointX(ReviewTrends.Point p) {
        return x(mode == Mode.QUADRANT ? p.ctr / maxCtr : position(p.date, p.dayFraction));
    }
    private void pen(int color, Paint.Style style, float width) {
        ink.setColor(color); ink.setStyle(style); ink.setStrokeWidth(width * density);
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        pen(WorkbenchTheme.MUTED, Paint.Style.FILL, 1);
        ink.setTextSize(11 * density);
        if (!hasValues) {
            ink.setTextAlign(Paint.Align.LEFT);
            canvas.drawText("当前范围没有可绘制的有效数据", 4 * density, 26 * density, ink);
            return;
        }
        canvas.drawLine(left(), top(), left(), bottom(), ink);
        canvas.drawLine(left(), bottom(), right(), bottom(), ink);
        ink.setTextAlign(Paint.Align.RIGHT);
        canvas.drawText("0", left() - 4 * density, bottom(), ink);
        String maximum = ContentReviewPresentation.number(maxY) + (mode == Mode.CTR ? "%" : "");
        canvas.drawText(maximum, left() - 4 * density, top() + 4 * density, ink);
        float baseline = bottom() + 18 * density;
        canvas.drawText(mode == Mode.QUADRANT ? ContentReviewPresentation.number(maxCtr) + "%" : series.end.toString().substring(5),
                right(), baseline, ink);
        ink.setTextAlign(Paint.Align.LEFT);
        canvas.drawText(mode == Mode.QUADRANT ? "0%" : series.plotStart.toString().substring(5), left(), baseline, ink);
        if (mode != Mode.CTR && series.hit != null) {
            pen(WorkbenchTheme.MUTED, Paint.Style.STROKE, 1);
            canvas.drawLine(left(), y(series.hit), right(), y(series.hit), ink);
        }
        pen(WorkbenchTheme.INK, Paint.Style.STROKE, 1.5f);
        if (mode == Mode.QUADRANT) {
            if (series.ctrGuide != null) canvas.drawLine(x(series.ctrGuide / maxCtr), top(), x(series.ctrGuide / maxCtr), bottom(), ink);
        } else {
            Float previousX = null, previousY = null;
            for (ReviewTrends.Day day : series.days) {
                Double median = mode == Mode.CTR ? day.ctr : day.reads;
                if (median == null) { previousX = null; continue; }
                float nextX = x(position(day.date, .5)), nextY = y(median);
                if (previousX != null) canvas.drawLine(previousX, previousY, nextX, nextY, ink);
                canvas.drawCircle(nextX, nextY, 1.3f * density, ink);
                previousX = nextX; previousY = nextY;
            }
        }
        for (ReviewTrends.Point p : series.points) {
            Double value = value(p);
            if (value == null) continue;
            pen(WorkbenchTheme.ACCENT, p.provisional ? Paint.Style.STROKE : Paint.Style.FILL, 1.5f);
            canvas.drawCircle(pointX(p), y(value), 3.2f * density, ink);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            pressed = null;
            double nearest = 22 * density;
            for (ReviewTrends.Point p : series.points) {
                Double value = value(p);
                if (value == null) continue;
                double distance = Math.hypot(event.getX() - pointX(p), event.getY() - y(value));
                if (distance < nearest) { nearest = distance; pressed = p; }
            }
            return pressed != null;
        }
        if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) pressed = null;
        if (event.getActionMasked() == MotionEvent.ACTION_UP && pressed != null) return performClick();
        return pressed != null;
    }
    @Override public boolean performClick() {
        super.performClick();
        if (pressed == null) return false;
        openArticle.accept(pressed.id);
        pressed = null;
        return true;
    }
}

package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;
import java.util.UUID;

/**
 * The page the package carries for a launch when the website cannot be opened and the website's
 * service worker has nothing cached yet, typically the very first launch without a network.
 *
 * <p>It says the app needs the network once, retries by itself when a network appears, and keeps
 * one to-do draft on the phone. Every change is committed to disk before the next keystroke, so a
 * force stop keeps the text. Once the website is open the shell puts the draft into the website's
 * own "今天想完成什么？" field; the owner submits it there, through the website's own write path.
 */
final class FirstOfflinePage {
    /** One to-do typed while the website could not be opened. */
    static final class DraftStore {
        static final String PREFS = "first-offline-draft";
        private final SharedPreferences prefs;

        DraftStore(Context context) { prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

        String text() { return prefs.getString("text", ""); }

        boolean pending() { return !text().trim().isEmpty(); }

        /** Synchronous: the value is on disk when this returns. Returns false if storage failed. */
        boolean save(String text) {
            SharedPreferences.Editor edit = prefs.edit();
            if (text == null || text.isEmpty()) edit.clear();
            else {
                if (!prefs.contains("id")) edit.putString("id", UUID.randomUUID().toString()).putString("date", beijingDate());
                edit.putString("text", text).putLong("updated", System.currentTimeMillis());
            }
            return edit.commit();
        }

        boolean clear() { return prefs.edit().clear().commit(); }

        static String beijingDate() {
            SimpleDateFormat format = new SimpleDateFormat("yyyy-MM-dd", Locale.ROOT);
            format.setTimeZone(TimeZone.getTimeZone("Asia/Shanghai"));
            return format.format(new Date());
        }
    }

    /** Colours of the last skin the website reported, so this page looks like the site the owner chose. */
    static final class Palette {
        final int page, card, ink, muted, accent, line;

        Palette(int page, int card, int ink, int muted, int accent) {
            this.page = page; this.card = card; this.ink = ink; this.muted = muted; this.accent = accent;
            this.line = blend(ink, card, 0.18f);
        }

        static Palette fallback() { return new Palette(LiveSite.PAGE_COLOR, LiveSite.NAV_COLOR, 0xFF1D201E, 0xFF5C605B, 0xFFC8562A); }

        private static int blend(int a, int b, float amount) {
            int r = Math.round(((a >> 16) & 0xFF) * amount + ((b >> 16) & 0xFF) * (1 - amount));
            int g = Math.round(((a >> 8) & 0xFF) * amount + ((b >> 8) & 0xFF) * (1 - amount));
            int bl = Math.round((a & 0xFF) * amount + (b & 0xFF) * (1 - amount));
            return 0xFF000000 | (r << 16) | (g << 8) | bl;
        }
    }

    interface Host {
        void retryWebsite();
    }

    private final Context context;
    private final DraftStore drafts;
    private final Host host;
    private final ScrollView view;
    private final TextView brand, title, body, status, label, saved;
    private final EditText draft;
    private final Button retry;
    private Palette palette;
    private boolean showing;

    FirstOfflinePage(Context context, DraftStore drafts, Palette palette, Host host) {
        this.context = context;
        this.drafts = drafts;
        this.host = host;
        this.palette = palette;
        view = new ScrollView(context);
        view.setFillViewport(true);
        view.setContentDescription("首次联网提示");
        view.setClickable(true); // The page underneath must not receive touches.
        LinearLayout column = new LinearLayout(context);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(dp(24), dp(40), dp(24), dp(32));
        view.addView(column, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        brand = text(15, true);
        brand.setText("好多鱼");
        column.addView(brand);
        title = text(26, true);
        title.setPadding(0, dp(20), 0, dp(10));
        column.addView(title);
        body = text(16, false);
        body.setLineSpacing(0, 1.25f);
        column.addView(body);
        status = text(14, false);
        status.setPadding(0, dp(12), 0, 0);
        column.addView(status);
        retry = new Button(context);
        retry.setText("重试");
        retry.setAllCaps(false);
        retry.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        retry.setMinHeight(dp(44));
        retry.setOnClickListener(v -> host.retryWebsite());
        LinearLayout.LayoutParams retryParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        retryParams.topMargin = dp(16);
        column.addView(retry, retryParams);

        label = text(16, true);
        label.setText("先记一条待办");
        label.setPadding(0, dp(36), 0, dp(8));
        column.addView(label);
        draft = new EditText(context);
        draft.setContentDescription("断网待办草稿");
        draft.setHint("今天想完成什么？");
        draft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        draft.setMinLines(3);
        draft.setGravity(Gravity.TOP | Gravity.START);
        draft.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        draft.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)}); // The website's to-do limit.
        draft.setPadding(dp(14), dp(12), dp(14), dp(12));
        draft.setText(drafts.text());
        column.addView(draft, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        saved = text(14, false);
        saved.setPadding(0, dp(8), 0, 0);
        column.addView(saved);
        draft.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable s) {
                boolean ok = drafts.save(s.toString());
                showSaved(ok);
            }
        });
        showSaved(true);
        paint();
    }

    View view() { return view; }

    boolean showing() { return showing; }

    void setPalette(Palette next) {
        palette = next;
        paint();
    }

    /** Shows the page over the WebView. {@code online} picks the wording. */
    void show(FrameLayout parent, boolean online) {
        if (online) {
            title.setText("网站暂时打不开");
            body.setText("已经连上网络，但还没打开网站。稍后会自动重试，也可以点「重试」。");
            status.setText("正在等网站响应…");
        } else {
            title.setText("需要联网一次");
            body.setText("第一次打开要先连上网络，读取一次网站。之后断网也能打开，用上次读到的网页和记录。");
            status.setText("连上网络后会自动进入。");
        }
        String stored = drafts.text();
        if (!stored.equals(draft.getText().toString())) draft.setText(stored);
        if (view.getParent() == null) parent.addView(view, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        showing = true;
    }

    void connecting() { status.setText("网络已连接，正在打开网站…"); }

    void hide() {
        if (view.getParent() instanceof ViewGroup) ((ViewGroup) view.getParent()).removeView(view);
        showing = false;
    }

    /** The draft the owner may be typing right now, saved before the page leaves the screen. */
    void flush() {
        if (showing) drafts.save(draft.getText().toString());
    }

    private void showSaved(boolean ok) {
        String text = draft.getText().toString();
        if (!ok) saved.setText("这台手机暂时存不下草稿，请先复制原文。");
        else if (text.trim().isEmpty()) saved.setText("写下的内容只存在这台手机上。");
        else saved.setText("已存在这台手机上。进入网站后会放进今日输入框，由你点「添加」提交。");
    }

    private void paint() {
        view.setBackgroundColor(palette.page);
        for (TextView text : new TextView[]{brand, title, body, label, draft}) text.setTextColor(palette.ink);
        for (TextView text : new TextView[]{status, saved}) text.setTextColor(palette.muted);
        draft.setHintTextColor(palette.muted);
        draft.setBackground(rounded(palette.card, palette.line, 12));
        retry.setBackground(rounded(palette.accent, palette.accent, 10));
        retry.setTextColor(LiveSite.isLight(palette.accent) ? 0xFF1D201E : 0xFFFFFFFF);
        retry.setPadding(dp(20), 0, dp(20), 0);
    }

    private GradientDrawable rounded(int fill, int stroke, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setStroke(dp(1), stroke);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private TextView text(float size, boolean bold) {
        TextView view = new TextView(context);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, size);
        if (bold) view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    private int dp(int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }
}

package xyz.haoduoyu.personal;

import android.app.Activity;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.AndroidApiTransport;
import xyz.haoduoyu.personal.offline.ApiClient;

/** Explicit website diary editor. Drafts are scoped to the verified identity and Beijing day. */
public final class NativeDiaryTitleActivity extends Activity {
    static final String DATE = "diary_date";
    private static final long MAX_VERSION = 9007199254740991L;
    interface Session {
        String identity() throws Exception;
        JSONObject request(String date, JSONObject save) throws Exception;
    }
    interface Factory { Session open(); }
    static Factory factory = () -> new Session() {
        final AndroidApiTransport transport = new AndroidApiTransport();
        final ApiClient client = new ApiClient(transport);
        public String identity() throws Exception { return transport.diaryIdentity(); }
        public JSONObject request(String day, JSONObject save) throws Exception {
            return client.object(save == null ? "GET" : "PUT", ApiClient.PREFIX + "/diary-titles/" + day, save);
        }
    };
    static Executor worker = Executors.newSingleThreadExecutor();
    // Only unsaved edits or an unconfirmed request live here. All access is on the main thread.
    static final Map<String, Bundle> drafts = new HashMap<>();
    private static String activeOwner;
    private EditText field;
    private Button save, reload;
    private TextView message;
    private String date, owner, base = "", input = "", saveId, attempted;
    private long version, attemptedVersion;
    private int generation;
    private boolean loaded, busy, painting, reconfirm;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        date = getIntent().getStringExtra(DATE);
        try {
            LocalDate day = LocalDate.parse(date);
            if (!day.toString().equals(date) || date.length() != 10 || day.isAfter(LocalDate.now(ZoneId.of("Asia/Shanghai"))))
                throw new IllegalArgumentException();
        } catch (RuntimeException invalid) { finish(); return; }
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackground(WorkbenchTheme.backdrop(this));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int pad = WorkbenchTheme.dp(this, 16);
        body.setPadding(pad, pad, pad, pad);
        scroll.addView(body);
        Button back = button(body, "返回碎碎念");
        back.setOnClickListener(v -> finish());
        TextView heading = new TextView(this);
        heading.setText("日记小标题"); heading.setTextSize(22);heading.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);heading.setMinimumHeight(WorkbenchTheme.dp(this,48));heading.setGravity(android.view.Gravity.CENTER_VERTICAL);
        if(android.os.Build.VERSION.SDK_INT>=28)heading.setAccessibilityHeading(true); heading.setTextColor(WorkbenchTheme.color(heading.getContext(),WorkbenchTheme.INK));
        body.addView(heading);
        TextView day = new TextView(this);
        day.setText(date); day.setTextColor(WorkbenchTheme.color(day.getContext(),WorkbenchTheme.MUTED)); body.addView(day);
        field = new EditText(this);
        field.setContentDescription("日记小标题"); field.setHint("写四五个字，可留空");
        field.setSingleLine(true); field.setSaveEnabled(false); field.setTextSize(18); body.addView(field);
        field.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        message = new TextView(this);
        message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        message.setTextColor(WorkbenchTheme.color(message.getContext(),WorkbenchTheme.MUTED)); body.addView(message);
        save = button(body, "保存到网站"); save.setOnClickListener(v -> begin(true));
        reload = button(body, "重新读取"); reload.setOnClickListener(v -> begin(false));
        field.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!painting && loaded && !busy) {
                    input = s.toString();
                    remember(); render("");
                }
            }
            public void afterTextChanged(Editable value) {}
        });
        setContentView(scroll);
    }

    private Button button(LinearLayout parent, String text) {
        Button button = new Button(this);
        button.setText(text); button.setAllCaps(false); parent.addView(button);
        return button;
    }

    @Override protected void onStart() {
        super.onStart();
        if (field != null) begin(false);
    }
    @Override protected void onStop() {
        generation++; remember(); loaded = false; busy = false;
        if (field != null) render("");
        super.onStop();
    }
    private String key() { return owner + "\n" + date; }
    private void remember() {
        if (owner == null || !owner.equals(activeOwner)) return;
        if (input.equals(base) && saveId == null) { drafts.remove(key()); return; }
        Bundle draft = new Bundle();
        draft.putString("owner", owner); draft.putString("date", date);
        draft.putString("base", base); draft.putString("input", input); draft.putLong("version", version);
        draft.putString("saveId", saveId); draft.putString("attempted", attempted);
        draft.putBoolean("reconfirm", reconfirm);
        draft.putLong("attemptedVersion", attemptedVersion); drafts.put(key(), draft);
    }

    private void bind(String verified) {
        if (!verified.equals(activeOwner)) drafts.clear();
        activeOwner = verified;
        owner = verified;
        Bundle draft = drafts.get(key());
        base = draft == null ? "" : draft.getString("base", "");
        input = draft == null ? "" : draft.getString("input", "");
        version = draft == null ? 0 : draft.getLong("version");
        saveId = draft == null ? null : draft.getString("saveId");
        attempted = draft == null ? null : draft.getString("attempted");
        attemptedVersion = draft == null ? 0 : draft.getLong("attemptedVersion");
        reconfirm = draft != null && draft.getBoolean("reconfirm");
    }

    private void begin(boolean writing) {
        if (busy || writing && !loaded) return;
        String desired = clean(input);
        if (writing && desired == null) { render("最多 40 个字，请移除换行或文件名不支持的符号"); return; }
        int token = ++generation;
        String expectedOwner = owner;
        long expectedVersion = version;
        busy = true;
        if (!writing) loaded = false;
        render(writing ? "正在核对并保存…" : "正在读取…");
        worker.execute(() -> {
            try {
                Session session = factory.open();
                String verified = session.identity();
                if (verified == null || verified.isEmpty()) throw new IOException("无法核对身份");
                JSONObject current = checked(session.request(date, null));
                runOnUiThread(() -> {
                    if (token != generation) return;
                    bind(verified);
                    boolean conflict = adopt(current);
                    loaded = true;
                    if (!writing || !verified.equals(expectedOwner) || expectedVersion != version || desired.equals(base)) {
                        busy = false;
                        if (writing && !verified.equals(expectedOwner)) render("网站身份已变化，请重新核对");
                        else if (conflict || writing && expectedVersion != version && !desired.equals(base)) render("");
                        else if (saveId != null && !attempted.equals(clean(input)))
                            render("网站仍未确认上次保存，可稍后重新读取");
                        else render(writing ? "已保存" : "");
                        return;
                    }
                    if (saveId == null || attemptedVersion != version || !desired.equals(attempted)) {
                        saveId = UUID.randomUUID().toString(); attempted = desired; attemptedVersion = version;
                    }
                    remember();
                    submit(token, session, desired, version, saveId);
                });
            } catch (Exception failure) { failed(token, failure, false); }
        });
    }

    private void submit(int token, Session session, String title, long prior, String id) {
        worker.execute(() -> {
            try {
                JSONObject body = new JSONObject().put("title", title).put("version", prior).put("save_id", id);
                JSONObject result = checked(session.request(date, body));
                if (!title.equals(result.getString("title")) || result.getLong("version") != prior + 1)
                    throw new IOException("返回的小标题或版本未核实");
                runOnUiThread(() -> {
                    if (token != generation) return;
                    adopt(result); busy = false; render("已保存");
                });
            } catch (Exception failure) { failed(token, failure, true); }
        });
    }

    private void failed(int token, Exception failure, boolean sent) {
        runOnUiThread(() -> {
            if (token != generation) return;
            busy = false;
            int status = failure instanceof ApiClient.ApiException ? ((ApiClient.ApiException) failure).status : 0;
            if (status == 401 || status == 403) {
                drafts.clear(); activeOwner = null;
                loaded = false; owner = null; render("当前网站身份无权读写这一天的小标题");
            } else if (sent && status == 409) {
                saveId = null; attempted = null; remember();
                begin(false);
            } else {
                if (!sent) loaded = false;
                render(sent ? "保存结果待核对，输入已保留，可重新读取或重试" : "暂时无法核对小标题，可重新读取");
            }
        });
    }

    /** Incorporate confirmed server state without discarding changed local input. */
    private boolean adopt(JSONObject current) {
        String title = current.optString("title");
        long latest = current.optLong("version");
        // After an uncertain save, typing the original title back is still a deliberate edit.
        boolean dirty = !base.equals(input) || saveId != null && !attempted.equals(clean(input));
        boolean confirmed = saveId != null && latest > attemptedVersion && title.equals(attempted);
        boolean conflict = dirty && latest != version && !title.equals(clean(input));
        if (!dirty || confirmed && title.equals(clean(input))) input = title;
        reconfirm = !title.equals(clean(input)) && (conflict || reconfirm);
        if (latest != attemptedVersion) { saveId = null; attempted = null; }
        base = title; version = latest; remember();
        return conflict;
    }

    private JSONObject checked(JSONObject value) throws Exception {
        Object n = value.opt("version"), title = value.opt("title");
        if (!date.equals(value.opt("date")) || !(title instanceof String) || !title.equals(clean((String) title))
                || !(n instanceof Integer || n instanceof Long) || ((Number)n).longValue() < 0
                || ((Number)n).longValue() > MAX_VERSION) throw new IOException("小标题读取结果不完整");
        return value;
    }

    static String clean(String raw) {
        for (int i = 0; i < raw.length();) {
            int cp = raw.codePointAt(i), type = Character.getType(cp);
            if (type == Character.CONTROL || type == Character.FORMAT || type == Character.SURROGATE
                    || cp == 0x2028 || cp == 0x2029 || "<>:\"/\\|?*".indexOf(cp) >= 0) return null;
            i += Character.charCount(cp);
        }
        int start = 0, end = raw.length();
        while (start < end && Character.isSpaceChar(raw.codePointAt(start))) start += Character.charCount(raw.codePointAt(start));
        while (start < end && Character.isSpaceChar(raw.codePointBefore(end))) end -= Character.charCount(raw.codePointBefore(end));
        return raw.codePointCount(start, end) <= 40 ? raw.substring(start, end) : null;
    }

    private void render(String status) {
        String shown = loaded ? input : "";
        if (!shown.contentEquals(field.getText())) {
            painting = true; field.setText(shown); field.setSelection(shown.length()); painting = false;
        }
        field.setEnabled(loaded && !busy);
        save.setEnabled(loaded && !busy && (!base.equals(clean(input)) || saveId != null));
        reload.setEnabled(!busy);
        String change = "另一处已更新，输入已保留，请核对后再保存。网站当前小标题为「" + (base.isEmpty() ? "空" : base) + "」。";
        message.setText(loaded && reconfirm ? (status.isEmpty() ? change : status + "\n" + change) : status);
    }
}

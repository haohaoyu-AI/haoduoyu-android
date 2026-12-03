package xyz.haoduoyu.personal;

import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE, sdk = 35, qualifiers = "w320dp-h640dp-port-mdpi")
public final class NativeDiaryTitleActivityTest {
    private final String day = "2025-11-28";
    private String owner = "a";
    private boolean deny, loseResult, loseReceiptAfterWrite, rejectConflict;
    private final Map<String, JSONObject> rows = new HashMap<>();
    private final List<String> ids = new ArrayList<>();
    private NativeDiaryTitleActivity.Factory previousFactory;
    private Executor previousWorker;
    private ActivityController<NativeDiaryTitleActivity> screen;

    @Before public void fakeWebsite() {
        previousFactory = NativeDiaryTitleActivity.factory;
        previousWorker = NativeDiaryTitleActivity.worker;
        NativeDiaryTitleActivity.drafts.clear();
        NativeDiaryTitleActivity.worker = Runnable::run;
        NativeDiaryTitleActivity.factory = () -> new NativeDiaryTitleActivity.Session() {
            final String identity = owner;
            public String identity() { return identity; }
            public JSONObject request(String date, JSONObject save) throws Exception {
                if (deny) throw new ApiClient.ApiException(403, "DENIED", "");
                String key = identity + date;
                JSONObject current = rows.get(key);
                if (current == null) current = row(date, "", 0);
                if (save != null) {
                    ids.add(save.getString("save_id"));
                    assertEquals(current.getLong("version"), save.getLong("version"));
                    if (rejectConflict) {
                        rejectConflict = false;
                        rows.put(key, row(date, "别处的标题", current.getLong("version") + 1));
                        throw new ApiClient.ApiException(409, "VERSION_CONFLICT", "");
                    }
                    if (loseResult) { loseResult = false; throw new IOException("simulated network"); }
                    current = row(date, save.getString("title"), current.getLong("version") + 1);
                    rows.put(key, current);
                    if (loseReceiptAfterWrite) {
                        loseReceiptAfterWrite = false;
                        throw new IOException("simulated lost receipt after commit");
                    }
                }
                return current;
            }
        };
    }
    @After public void restore() {
        close();
        NativeDiaryTitleActivity.drafts.clear();
        NativeDiaryTitleActivity.factory = previousFactory;
        NativeDiaryTitleActivity.worker = previousWorker;
    }
    private static JSONObject row(String date, String title, long version) throws Exception {
        return new JSONObject().put("date", date).put("version", version).put("title", title);
    }
    private void open(String date) {
        close();
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), NativeDiaryTitleActivity.class)
                .putExtra(NativeDiaryTitleActivity.DATE, date);
        screen = Robolectric.buildActivity(NativeDiaryTitleActivity.class, intent).setup();
    }
    private void close() {
        if (screen != null) { screen.pause().stop().destroy(); screen = null; }
    }
    private <T extends View> T view(Class<T> type, String text) {
        T found = find(screen.get().findViewById(android.R.id.content), type, text);
        assertNotNull(found);
        return found;
    }
    private static <T extends View> T find(View node, Class<T> type, String text) {
        if (type.isInstance(node) && (text == null || node instanceof TextView && text.contentEquals(((TextView)node).getText())))
            return type.cast(node);
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)node;
            for (int i = 0; i < group.getChildCount(); i++) {
                T match = find(group.getChildAt(i), type, text);
                if (match != null) return match;
            }
        }
        return null;
    }
    private EditText field() { return view(EditText.class, null); }
    private void save() { assertTrue(view(Button.class, "保存到网站").isEnabled()); view(Button.class, "保存到网站").performClick(); }

    @Test public void savesClearsAndRetriesOnlyWithTheOriginalSaveId() throws Exception {
        open(day);
        field().setText("  天晴🐟  "); loseResult = true; save();
        assertEquals("  天晴🐟  ", field().getText().toString());
        save(); assertEquals(ids.get(0), ids.get(1));
        assertEquals("天晴🐟", rows.get("a" + day).getString("title"));
        assertFalse(view(Button.class, "保存到网站").isEnabled());
        field().setText(""); save();
        assertEquals("", rows.get("a" + day).getString("title"));
        assertEquals(2, rows.get("a" + day).getLong("version"));
    }
    @Test public void conflictRequiresFreshUserSaveAndDraftsBelongToDateAndOwner() throws Exception {
        open(day); field().setText("我的标题"); rejectConflict = true; save();
        assertEquals("我的标题", field().getText().toString());
        assertNotNull(view(TextView.class, "另一处已更新，输入已保留，请核对后再保存。网站当前小标题为「别处的标题」。"));
        open("2025-11-27"); assertEquals("", field().getText().toString());
        open(day); assertEquals("我的标题", field().getText().toString());
        owner = "b"; save();
        assertEquals(1, ids.size()); assertEquals("", field().getText().toString());
        owner = "a"; open(day);
        assertEquals("别处的标题", field().getText().toString());
        field().setText("我的标题"); save();
        assertEquals("我的标题", rows.get("a" + day).getString("title"));
    }
    @Test public void revertingToOriginalAfterLostReceiptKeepsInputAndRequiresConfirmation() throws Exception {
        rows.put("a" + day, row(day, "原题", 8));
        open(day); field().setText("初次更改"); loseReceiptAfterWrite = true; save();
        field().setText("原题"); save();
        assertEquals("原题", field().getText().toString());
        assertEquals(1, ids.size());
        assertNotNull(view(TextView.class, "另一处已更新，输入已保留，请核对后再保存。网站当前小标题为「初次更改」。"));
        open(day); assertEquals("原题", field().getText().toString());
        save(); assertEquals("原题", rows.get("a" + day).getString("title"));
        assertNotEquals(ids.get(0), ids.get(1));
    }
    @Test public void deniedReadAndInvalidTextCannotWrite() {
        deny = true; open(day); assertFalse(field().isEnabled());
        deny = false; view(Button.class, "重新读取").performClick();
        field().setText("地址/目录"); save();
        assertTrue(ids.isEmpty()); assertEquals("地址/目录", field().getText().toString());
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 40; i++) emoji.append("🐟");
        assertEquals(emoji.toString(), NativeDiaryTitleActivity.clean("　" + emoji + " "));
        assertNull(NativeDiaryTitleActivity.clean(emoji + "a"));
        assertNull(NativeDiaryTitleActivity.clean("a\nb"));
        assertNull(NativeDiaryTitleActivity.clean("a\u200db"));
        assertNull(NativeDiaryTitleActivity.clean("a" + (char)0xd800));
    }
}

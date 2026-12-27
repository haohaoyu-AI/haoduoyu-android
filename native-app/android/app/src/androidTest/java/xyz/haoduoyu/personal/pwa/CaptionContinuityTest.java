package xyz.haoduoyu.personal.pwa;

import android.app.Instrumentation;
import android.content.ComponentName;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.DataInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Instrumented test of the production offline recognizer. Only synthesized PCM enters it.
 * The sole injected fault is a ServiceConnection disconnect callback. No actual process is killed.
 * The test host never records, starts a WebView, or makes a cloud request. */
@RunWith(AndroidJUnit4.class)
public class CaptionContinuityTest {
    private static final int HZ = 16000;
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LectureCaptions captions = new LectureCaptions();
    private final String id = UUID.randomUUID().toString();
    private final JSONArray benches = new JSONArray();
    private LectureCapture take;
    private BindingContext owner;
    private long at;
    private int newTexts;
    private long firstWordMs;
    private long since;
    private String previous = "";

    static final class BindingContext extends ContextWrapper {
        ServiceConnection last;
        volatile int starts;
        volatile long lastAt;
        BindingContext(Context delegate) { super(delegate); }
        @Override public Context getApplicationContext() { return this; }
        @Override public boolean bindService(Intent intent, ServiceConnection connection, int flags) {
            boolean bound = super.bindService(intent, connection, flags);
            if (bound && intent.getComponent().getClassName().equals(OfflineCaptionService.class.getName())) {
                last = connection;
                lastAt = SystemClock.elapsedRealtime();
                starts++;
            }
            return bound;
        }
        void disconnected() {
            ServiceConnection connection = last;
            assertNotNull(connection);
            last = null;
            connection.onServiceDisconnected(new ComponentName(this, OfflineCaptionService.class));
        }
    }

    private static String clean(String text) {
        return text.replaceAll("[^\\u4e00-\\u9fff]", "");
    }
    private void changed() {
        String next = clean(captions.text());
        if (!next.isEmpty() && !next.equals(previous) && !previous.startsWith(next)) {
            if (newTexts == 0) firstWordMs = SystemClock.elapsedRealtime() - since;
            ++newTexts;
        }
        previous = next;
    }
    private void show() {
        test.runOnMainSync(() -> {
            captions.attach(take, main);
            captions.watch(this::changed);
        });
    }
    private byte[] clip(String filename, int seconds) throws Exception {
        ParcelFileDescriptor fd = test.getUiAutomation().executeShellCommand("cat /data/local/tmp/" + filename + ".pcm");
        byte[] result = new byte[seconds * HZ * 2];
        try (DataInputStream in = new DataInputStream(new ParcelFileDescriptor.AutoCloseInputStream(fd))) {
            in.readFully(result);
            assertEquals(-1, in.read());
        }
        return result;
    }

    private JSONObject play(String name, byte[] speech, boolean disconnect, boolean cutPage) throws Exception {
        JSONObject row = new JSONObject().put("name", name);
        final String[] start = new String[1], end = new String[1];
        int bindsBefore = owner.starts;
        test.runOnMainSync(() -> {
            if (cutPage) captions.watch(null);
            if (disconnect) owner.disconnected();
            previous = clean(captions.text());
            start[0] = clean(captions.draftText());
            since = SystemClock.elapsedRealtime();
            firstWordMs = -1;
            newTexts = 0;
        });
        long drops = 0;
        for (int i=0; i<speech.length; i+=3200) {
            byte[] block = Arrays.copyOfRange(speech, i, i+3200);
            LectureCapture.Preview sink = take.preview;
            if (sink != null) sink.offer(id, block, block.length, at);
            else drops += 100;
            at += block.length / 2;
            take.elapsed = at / 16;
            long due = since + (i+block.length) / 32;
            long wait = due - SystemClock.elapsedRealtime();
            if (wait > 0) SystemClock.sleep(wait);
        }
        test.runOnMainSync(() -> {
            end[0] = clean(captions.draftText());
            assertNull(take.cloud);
            assertFalse(take.stop);
        });
        String delta = end[0].startsWith(start[0]) ? end[0].substring(start[0].length()) : "";
        row.put("seconds", speech.length/(HZ*2)).put("disconnected", disconnect).put("hidden", cutPage)
           .put("elapsed", SystemClock.elapsedRealtime()-since).put("new_binds", owner.starts-bindsBefore)
           .put("bind_ms", owner.starts==bindsBefore ? -1 : owner.lastAt-since).put("no_sink_ms",drops)
           .put("first_word_ms", firstWordMs).put("updates", newTexts).put("hanzi",delta.length())
           .put("kept_prefix", end[0].startsWith(start[0])).put("sample",delta);
        benches.put(row);
        return row;
    }

    @Test public void losingTheServiceWithNoPagePolls() throws Exception {
        Context app = test.getTargetContext();
        String version = app.getPackageManager().getPackageInfo(app.getPackageName(),0).versionName;
        boolean candidate = version.startsWith("5.4.3");
        assertTrue(candidate || version.startsWith("5.4.2"));
        owner = new BindingContext(app);
        LectureStore store = new LectureStore(owner);
        assertTrue(store.bind("synthetic", id, false));
        store.create(id, "合成语音回归");
        take = new LectureCapture(store,id);
        AudioManager audio = app.getSystemService(AudioManager.class);
        assertTrue(audio.getActiveRecordingConfigurations().isEmpty());
        byte[] digits = clip("digits",12), quiet = new byte[34 * HZ * 2];
        byte[][] clear = new byte[4][], noisy = new byte[4][];
        for (int i=0; i<4; i++) {
            clear[i] = clip("reading"+(i+1),16);
            noisy[i] = clip("room"+(i+1),16);
        }
        JSONObject report = new JSONObject().put("version",version).put("stages",benches);
        try {
            show();
            JSONObject pre = play("start",digits,false,false);
            assertTrue("no initial Chinese",pre.getInt("hanzi")>0);
            // No attach(), retry(), or polling of snapshot during these sixteen seconds.
            JSONObject gap = play("foreground_gap",clear[0],true,false);
            show();
            int beforeQuiet = owner.starts;
            play("quiet",quiet,false,true);
            assertEquals("unexpected restart during silence",beforeQuiet,owner.starts);
            show();
            JSONObject resume = play("return",digits,false,false);
            assertTrue("silent after 34 seconds",resume.getInt("updates")>0);
            for (int i=1; i<=4; i++) {
                play("clear_"+i,clear[i-1],false,false);
                play("room_"+i,noisy[i-1],false,false);
            }
            // Same disconnect while nobody is watching. Wait for return.
            JSONObject away = play("screen_away",digits,true,true);
            assertEquals("must wait for foreground",0,away.getInt("new_binds"));
            show();
            JSONObject back = play("after_away",digits,false,false);
            assertTrue("missing after return",back.getInt("updates")>0);
            assertTrue(audio.getActiveRecordingConfigurations().isEmpty());
            // Exercise each original clean sample with an idle disconnect, in both builds.
            // The first one's disconnected counterpart was captured in foreground_gap.
            for (int i=2; i<=4; i++) {
                play("drop_"+i,clear[i-1],true,false);
            }
            // The on-screen tail rolls over. Compare only additions to the complete local draft.
            if (candidate) {
                for (int i=1; i<=44; i++) {
                    int k = (i - 1) % 4;
                    play("long_"+i, (i-1)/4%2 == 0 ? clear[k] : noisy[k], false, false);
                }
            }
            assertTrue(audio.getActiveRecordingConfigurations().isEmpty());
            report.put("duration_ms",at/16).put("bindings",owner.starts);
            if (candidate) {
                assertEquals("one reconnect",1,gap.getInt("new_binds"));
                assertTrue("still waiting for new words",gap.getInt("updates")>0);
                assertTrue("lost pre-gap words",gap.getBoolean("kept_prefix"));
                for (int i=0; i<benches.length(); i++) {
                    JSONObject stage = benches.getJSONObject(i);
                    if (stage.getBoolean("disconnected") && !stage.getBoolean("hidden")) {
                        assertTrue(stage.getBoolean("kept_prefix"));
                        assertEquals(stage.getString("name"),1,stage.getInt("new_binds"));
                        assertEquals(stage.getString("name"),0,stage.getInt("no_sink_ms"));
                        assertTrue(stage.getString("name"),stage.getInt("updates")>0);
                    }
                }
            }
        } finally {
            test.runOnMainSync(captions::detach);
            report.put("draft_hanzi",clean(captions.draftText()).length());
            try (FileOutputStream out = app.openFileOutput("continuity.json",Context.MODE_PRIVATE)) {
                out.write(report.toString().getBytes(StandardCharsets.UTF_8));
            }
        }
    }
}

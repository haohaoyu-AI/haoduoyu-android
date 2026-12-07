package xyz.haoduoyu.personal.pwa;

import android.os.Handler;
import android.os.Looper;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class NativeRecordingTest {
    @Rule public TemporaryFolder cache = new TemporaryFolder();
    private final List<JSONObject> events = new ArrayList<>();
    private NativeRecording voice;
    private int prompts;

    @Before public void setup() {
        voice = new NativeRecording(new Handler(Looper.getMainLooper()), cache.getRoot(), events::add);
    }
    @After public void close() { voice.leaveDocument(); }

    private void command(String id, String action, boolean allowed) throws Exception {
        voice.command(new JSONObject().put("action", action).put("id", id).put("maxMs", 900000),
                true, allowed, () -> prompts++);
    }

    private void started() throws Exception {
        voice.warm();
        command("a", "start", true);
        assertEquals("started", events.get(0).getString("event"));
        // Robolectric does not encode sound. Supply bytes to exercise the real file handoff.
        Files.write(cache.getRoot().listFiles()[0].toPath(), new byte[]{1,2,3});
    }

    private void finished(String reason) throws Exception {
        for (int retry = 0; events.size() < 2 && retry < 200; retry++) {
            Thread.sleep(5);
            Shadows.shadowOf(Looper.getMainLooper()).idle();
        }
        JSONObject reply = events.get(1);
        assertEquals("finished", reply.getString("event"));
        assertEquals(reason, reply.getString("reason"));
        assertEquals("AQID", reply.getString("base64"));
        assertEquals("m4a", reply.getString("ext"));
        assertEquals("audio/mp4", reply.getString("mime"));
        assertEquals(0, cache.getRoot().list().length);
    }

    @Test public void stopReturnsRecording() throws Exception {
        started();
        command("other", "stop", true);
        command("a", "stop", true);
        finished("stop");
    }

    @Test public void backgroundReturnsRecording() throws Exception {
        started();
        voice.background();
        finished("background");
    }

    @Test public void capsDurationAtTenMinutes() throws Exception {
        started();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(599999));
        assertEquals(1, events.size());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1));
        finished("max");
        assertEquals(600000, events.get(1).getLong("durationMs"));
    }

    @Test public void cancelDiscardsAndBusyPreservesFirstSession() throws Exception {
        started();
        command("b", "start", true);
        assertEquals("busy", events.get(1).getString("code"));
        assertEquals("b", events.get(1).getString("id"));
        command("a", "cancel", true);
        assertEquals("canceled", events.get(2).getString("event"));
        assertEquals(0, cache.getRoot().list().length);
    }

    @Test public void permissionPromptReservesSessionUntilDenied() throws Exception {
        command("a", "start", false);
        command("b", "start", false);
        assertEquals(1, prompts);
        assertEquals("busy", events.get(0).getString("code"));
        voice.permission(false);
        assertEquals("permission", events.get(1).getString("code"));
        assertEquals(0, cache.getRoot().list().length);
    }
}

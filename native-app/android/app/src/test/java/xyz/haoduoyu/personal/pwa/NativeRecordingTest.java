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
import java.io.File;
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

    private NativeRecording.ChunkSink capturedChunk;

    private Runnable onStop = () -> {};

    private NativeRecording.Capture fakeCapture() {
        return new NativeRecording.Capture() {
            @Override public void start(File file, NativeRecording.ChunkSink chunk, Runnable failed) { capturedChunk = chunk; }
            @Override public void stop() { onStop.run(); }
            @Override public void release() {}
        };
    }

    @Before public void setup() {
        voice = new NativeRecording(new Handler(Looper.getMainLooper()), cache.getRoot(), events::add, this::fakeCapture);
        voice.resumeDelivery();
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
        assertTrue(voice.hasPending());
    }

    @Test public void optInChunksAreSequentialAndStopWhenPaused() throws Exception {
        voice.command(new JSONObject().put("action", "start").put("id", "stream").put("stream", true),
                true, true, () -> fail("unexpected permission prompt"));
        capturedChunk.accept(new byte[]{1, 2}, 2);
        capturedChunk.accept(new byte[]{3, 4}, 2);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertEquals("started", events.get(0).getString("event"));
        for (int i = 0; i < 2; i++) {
            JSONObject chunk = events.get(i + 1);
            assertEquals("stream", chunk.getString("id"));
            assertEquals("chunk", chunk.getString("event"));
            assertEquals(i, chunk.getInt("seq"));
            assertEquals(16000, chunk.getInt("sampleRate"));
            assertEquals(i == 0 ? "AQI=" : "AwQ=", chunk.getString("pcm16"));
        }
        capturedChunk.accept(new byte[]{5, 6}, 2);
        voice.pauseDelivery();
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        voice.resumeDelivery(); // onPause without onStop: capture stays alive.
        capturedChunk.accept(new byte[]{7, 8}, 2);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600));
        assertEquals(3, events.size());
        command("stream", "stop", true);
        JSONObject finished = awaitFinished();
        assertEquals(3, events.indexOf(finished));
        assertEquals(2, finished.getInt("chunks"));
        assertEquals(2, finished.getLong("totalSamples"));
        assertTrue(finished.getBoolean("streamInterrupted"));
    }

    private JSONObject awaitFinished() throws Exception {
        for (int retry = 0; retry < 200; retry++) {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            for (JSONObject event : events) {
                if ("finished".equals(event.getString("event"))) return event;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("missing finished");
    }

    @Test public void stopFlushesFinalPartialBlockBeforeCommittingStreamCounts() throws Exception {
        voice.command(new JSONObject().put("action", "start").put("id", "tail").put("stream", true),
                true, true, () -> fail("unexpected permission prompt"));
        capturedChunk.accept(new byte[3200], 3200);
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600));
        onStop = () -> capturedChunk.accept(new byte[3200], 64);
        command("tail", "stop", true);
        JSONObject finished = awaitFinished();
        assertEquals(3, events.indexOf(finished));
        assertEquals(1, events.get(2).getInt("seq"));
        assertEquals(2, finished.getInt("chunks"));
        assertEquals(1632, finished.getLong("totalSamples"));
        assertFalse(finished.getBoolean("streamInterrupted"));
    }

    @Test public void stopReturnsRecording() throws Exception {
        started();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(600));
        assertNull(capturedChunk);
        command("other", "stop", true);
        command("a", "stop", true);
        finished("stop");
        assertFalse(events.get(1).has("totalSamples"));
        assertFalse(events.get(1).has("chunks"));
        command("other", "ack", true);
        assertTrue(voice.hasPending());
        command("a", "ack", true);
        command("a", "ack", true);
        assertFalse(voice.hasPending());
        assertEquals(0, cache.getRoot().list().length);
    }

    @Test public void backgroundReturnsRecording() throws Exception {
        started();
        voice.pauseDelivery();
        voice.background();
        assertTrue(voice.hasPending());
        assertEquals(1, events.size());
        voice.resumeDelivery();
        finished("background");
    }

    @Test public void unacknowledgedBackgroundClipSurvivesProcessRestart() throws Exception {
        started();
        voice.pauseDelivery();
        voice.background();
        voice.leaveDocument();
        voice = new NativeRecording(new Handler(Looper.getMainLooper()), cache.getRoot(), events::add, this::fakeCapture);
        voice.resumeDelivery();
        voice.resumeDelivery();
        finished("background");
        assertEquals(2, events.size());
        command("a", "ack", true);
        assertFalse(voice.hasPending());
    }

    @Test public void unacknowledgedClipExpiresAfterOneDay() throws Exception {
        started();
        voice.pauseDelivery();
        voice.background();
        for (java.io.File entry : cache.getRoot().listFiles())
            assertTrue(entry.setLastModified(System.currentTimeMillis() - PendingRecordings.RETENTION_MS - 1));
        voice.resumeDelivery();
        assertFalse(voice.hasPending());
        assertEquals(0, cache.getRoot().list().length);
    }

    @Test public void stopBeforeSixHundredMillisecondsReportsShort() throws Exception {
        started();
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(599));
        command("a", "stop", true);
        assertEquals("short", events.get(1).getString("code"));
        assertFalse(voice.hasPending());
        assertEquals(0, cache.getRoot().list().length);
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

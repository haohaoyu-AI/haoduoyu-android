package xyz.haoduoyu.personal.pwa;

import android.media.MediaRecorder;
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
import org.robolectric.shadows.ShadowMediaRecorder;
import java.nio.file.Files;
import java.io.File;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class NativeRecordingTest {
    @Rule public TemporaryFolder cache = new TemporaryFolder();
    private final List<JSONObject> events = new ArrayList<>();
    private final List<String> calls = new ArrayList<>();
    private NativeRecording voice;
    private int prompts;
    private boolean recorderSilenced;
    private Runnable recorderFailed;
    private FakeTap tap;

    private final class FakeRecorder implements NativeRecording.Recorder {
        @Override public void start() { calls.add("recorder.start"); }
        @Override public void stop() { calls.add("recorder.stop"); }
        @Override public void release() { calls.add("recorder.release"); }
        @Override public boolean silenced() { return recorderSilenced; }
    }

    private final class FakeTap implements NativeRecording.Tap {
        NativeRecording.ChunkSink sink;
        Consumer<String> failed;
        boolean silenced, joined = true;
        Runnable onStop = () -> {};
        @Override public void start(NativeRecording.ChunkSink sink, Consumer<String> failed) {
            calls.add("tap.start");
            this.sink = sink;
            this.failed = failed;
        }
        @Override public boolean stop() {
            calls.add("tap.stop");
            onStop.run();
            return joined;
        }
        @Override public void release() { calls.add("tap.release"); }
        @Override public boolean silenced() { return silenced; }
    }

    private NativeRecording.Recorder recorder(File file, Runnable failed) {
        calls.add("recorder.prepare");
        recorderFailed = failed;
        return new FakeRecorder();
    }

    private NativeRecording.Tap openTap() {
        tap = new FakeTap();
        return tap;
    }

    private static Handler main() { return new Handler(Looper.getMainLooper()); }
    private static void idle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private static void idleFor(long ms) { Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); }

    @Before public void setup() {
        voice = new NativeRecording(main(), cache.getRoot(), events::add, this::recorder, this::openTap);
        voice.resumeDelivery();
    }
    @After public void close() { voice.leaveDocument(); }

    private void command(String id, String action, boolean allowed) throws Exception {
        voice.command(new JSONObject().put("action", action).put("id", id).put("maxMs", 900000),
                true, allowed, () -> prompts++);
    }

    @Test public void postponeUpdateThroughPermissionAndRecording() throws Exception {
        assertFalse(voice.busyForUpdate());
        command("update", "start", false);
        assertTrue(voice.busyForUpdate());
        voice.permission(true);
        assertTrue(voice.busyForUpdate());
        command("update", "cancel", true);
        assertFalse(voice.busyForUpdate());
    }

    private void startStream(String id) throws Exception {
        voice.command(new JSONObject().put("action", "start").put("id", id).put("stream", true),
                true, true, () -> fail("unexpected permission prompt"));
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
            idle();
        }
        JSONObject reply = events.get(1);
        assertEquals("finished", reply.getString("event"));
        assertEquals(reason, reply.getString("reason"));
        assertEquals("AQID", reply.getString("base64"));
        assertEquals("m4a", reply.getString("ext"));
        assertEquals("audio/mp4", reply.getString("mime"));
        assertTrue(voice.hasPending());
    }

    private JSONObject awaitFinished() throws Exception {
        for (int retry = 0; retry < 200; retry++) {
            idle();
            for (JSONObject event : events) {
                if ("finished".equals(event.getString("event"))) return event;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("missing finished");
    }

    private JSONObject only(String name) throws Exception {
        JSONObject found = null;
        for (JSONObject event : events) {
            if (!name.equals(event.getString("event"))) continue;
            assertNull("more than one " + name, found);
            found = event;
        }
        assertNotNull("missing " + name, found);
        return found;
    }

    @Test public void wholeRecordingIsThe525MediaRecorderPreparedBeforeThePress() throws Exception {
        FileRecorder[] made = new FileRecorder[1];
        voice.leaveDocument();
        voice = new NativeRecording(main(), cache.getRoot(), events::add,
                (file, failed) -> made[0] = new FileRecorder(file, failed), this::openTap);
        voice.resumeDelivery();
        voice.warm();
        ShadowMediaRecorder recorder = Shadows.shadowOf(made[0].recorder);
        assertEquals(ShadowMediaRecorder.STATE_PREPARED, recorder.getState());
        assertEquals(MediaRecorder.AudioSource.MIC, recorder.getAudioSource());
        assertEquals(MediaRecorder.OutputFormat.MPEG_4, recorder.getOutputFormat());
        assertEquals(MediaRecorder.AudioEncoder.AAC, recorder.getAudioEncoder());
        assertEquals(1, recorder.getAudioChannels());
        assertEquals(16000, recorder.getAudioSamplingRate());
        assertEquals(32000, recorder.getAudioEncodingBitRate());
        assertEquals(cache.getRoot().listFiles()[0].getAbsolutePath(), recorder.getOutputPath());
        command("a", "start", true);
        assertEquals(ShadowMediaRecorder.STATE_RECORDING, recorder.getState());
        assertEquals("started", events.get(0).getString("event"));
        assertNull("no caption microphone without a stream request", tap);
        idleFor(600);
        Files.write(cache.getRoot().listFiles()[0].toPath(), new byte[]{1,2,3});
        command("a", "stop", true);
        finished("stop");
        assertEquals(ShadowMediaRecorder.STATE_RELEASED, recorder.getState());
    }

    @Test public void captionsUseASecondMicrophoneOnlyAfterTheWholeRecordingStarted() throws Exception {
        voice.warm();
        startStream("s");
        assertEquals(Arrays.asList("recorder.prepare", "recorder.start", "tap.start"), calls);
        assertEquals("started", events.get(0).getString("event"));
        tap.sink.accept(new byte[]{1, 2}, 2);
        tap.sink.accept(new byte[]{3, 4}, 2);
        idle();
        for (int i = 0; i < 2; i++) {
            JSONObject chunk = events.get(i + 1);
            assertEquals("s", chunk.getString("id"));
            assertEquals("chunk", chunk.getString("event"));
            assertEquals(i, chunk.getInt("seq"));
            assertEquals(16000, chunk.getInt("sampleRate"));
            assertEquals(i == 0 ? "AQI=" : "AwQ=", chunk.getString("pcm16"));
        }
        // stop() joins the reader; its final partial block is counted before the clip is committed.
        tap.onStop = () -> tap.sink.accept(new byte[]{5, 6, 7, 8}, 2);
        idleFor(600);
        command("s", "stop", true);
        JSONObject finished = awaitFinished();
        assertEquals(4, events.indexOf(finished));
        assertEquals("BQY=", events.get(3).getString("pcm16"));
        assertEquals(3, finished.getInt("chunks"));
        assertEquals(3, finished.getLong("totalSamples"));
        assertFalse(finished.getBoolean("streamInterrupted"));
        assertTrue(calls.indexOf("tap.stop") < calls.indexOf("recorder.stop"));
    }

    @Test public void captionFailureKeepsTheWholeRecording() throws Exception {
        startStream("f");
        tap.sink.accept(new byte[]{1, 2}, 2);
        idle();
        tap.failed.accept("M5");
        idle();
        JSONObject failure = only("stream-error");
        assertEquals("f", failure.getString("id"));
        assertEquals("M5", failure.getString("code"));
        assertTrue(calls.contains("tap.release"));
        assertFalse(calls.contains("recorder.release"));
        tap.sink.accept(new byte[]{3, 4}, 2); // A late block from the closing reader is dropped.
        idleFor(600);
        Files.write(cache.getRoot().listFiles()[0].toPath(), new byte[]{1,2,3});
        command("f", "stop", true);
        JSONObject finished = awaitFinished();
        assertEquals("AQID", finished.getString("base64"));
        assertEquals(1, finished.getInt("chunks"));
        assertTrue(finished.getBoolean("streamInterrupted"));
        assertFalse(calls.contains("tap.stop"));
    }

    @Test public void pageCanTurnCaptionsOffWithoutAnError() throws Exception {
        startStream("o");
        voice.command(new JSONObject().put("action", "stream-off").put("id", "other"), true, true, () -> {});
        assertFalse(calls.contains("tap.release"));
        voice.command(new JSONObject().put("action", "stream-off").put("id", "o"), true, true, () -> {});
        assertTrue(calls.contains("tap.release"));
        tap.sink.accept(new byte[]{1, 2}, 2);
        idleFor(600);
        command("o", "stop", true);
        JSONObject finished = awaitFinished();
        assertEquals(0, finished.getInt("chunks"));
        assertTrue(finished.getBoolean("streamInterrupted"));
        for (JSONObject event : events) assertNotEquals("stream-error", event.getString("event"));
    }

    @Test public void mutedWholeRecordingEndsCaptionsAtOnce() throws Exception {
        startStream("m");
        recorderSilenced = true;
        idleFor(NativeRecording.SILENCE_CHECK_MS);
        assertEquals("M3", only("stream-error").getString("code"));
        assertTrue(calls.contains("tap.release"));
        assertEquals(1, Arrays.stream(cache.getRoot().list()).filter(name -> name.endsWith(".m4a")).count());
    }

    @Test public void mutedCaptionMicrophoneEndsCaptionsAfterTwoChecks() throws Exception {
        startStream("q");
        tap.silenced = true;
        idleFor(NativeRecording.SILENCE_CHECK_MS);
        for (JSONObject event : events) assertNotEquals("stream-error", event.getString("event"));
        idleFor(NativeRecording.SILENCE_CHECK_MS);
        assertEquals("M4", only("stream-error").getString("code"));
    }

    @Test public void captionsWithoutASecondMicrophoneReportUnsupported() throws Exception {
        voice.leaveDocument();
        voice = new NativeRecording(main(), cache.getRoot(), events::add, this::recorder, null);
        voice.resumeDelivery();
        startStream("u");
        assertEquals("started", events.get(0).getString("event"));
        assertEquals("M0", events.get(1).getString("code"));
        assertEquals("stream-error", events.get(1).getString("event"));
    }

    @Test public void pausedPageStopsCaptionsButNotTheRecording() throws Exception {
        startStream("p");
        tap.sink.accept(new byte[]{1, 2}, 2);
        idle();
        tap.sink.accept(new byte[]{3, 4}, 2);
        voice.pauseDelivery();
        idle();
        assertTrue(calls.contains("tap.release"));
        voice.resumeDelivery(); // onPause without onStop: the whole recording keeps going.
        tap.sink.accept(new byte[]{5, 6}, 2);
        idleFor(600);
        assertEquals(2, events.size());
        command("p", "stop", true);
        JSONObject finished = awaitFinished();
        assertEquals(1, finished.getInt("chunks"));
        assertEquals(1, finished.getLong("totalSamples"));
        assertTrue(finished.getBoolean("streamInterrupted"));
    }

    @Test public void slowCaptionReaderMarksTheStreamInterrupted() throws Exception {
        startStream("w");
        tap.joined = false;
        idleFor(600);
        command("w", "stop", true);
        assertTrue(awaitFinished().getBoolean("streamInterrupted"));
    }

    @Test public void recorderErrorEndsTheSessionWithoutCaptions() throws Exception {
        startStream("e");
        recorderFailed.run();
        idle();
        assertEquals("io", only("error").getString("code"));
        assertTrue(calls.contains("tap.release"));
        assertTrue(calls.contains("recorder.release"));
        assertFalse(voice.hasPending());
    }

    @Test public void stopReturnsRecording() throws Exception {
        started();
        idleFor(600);
        assertNull(tap);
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
        voice = new NativeRecording(main(), cache.getRoot(), events::add, this::recorder, this::openTap);
        voice.resumeDelivery();
        voice.resumeDelivery();
        finished("background");
        assertEquals(2, events.size());
        command("a", "ack", true);
        assertFalse(voice.hasPending());
    }

    @Test public void textOnlyWaitsForOriginalOwnerAndMatchingSaveEvenAfterRestart() throws Exception {
        voice.owner("alice");
        voice.command(new JSONObject().put("id","a").put("action","start").put("textOnly",true),
                true,true,() -> fail());
        Files.write(cache.getRoot().listFiles()[0].toPath(), new byte[]{1,2,3});
        idleFor(1000);
        command("a","stop",true);
        for (File f : cache.getRoot().listFiles()) assertTrue(f.setLastModified(1));
        voice = new NativeRecording(main(),cache.getRoot(),events::add,this::recorder,this::openTap);
        voice.owner("bob");
        assertEquals(0,voice.pendingTextIds().length());
        command("a","retry",true);
        command("a","ack",true);
        assertTrue(voice.hasPending());
        voice.owner("alice");
        assertEquals("a",voice.pendingTextIds().getString(0));
        voice.resumeDelivery();
        assertFalse(voice.busyForUpdate());
        assertEquals(1,events.size());
        command("a","retry",true);
        finished("stop");
        command("b","ack",true);
        assertTrue(voice.hasPending());
        command("a","ack",true);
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
        idleFor(599);
        command("a", "stop", true);
        assertEquals("short", events.get(1).getString("code"));
        assertFalse(voice.hasPending());
        assertEquals(0, cache.getRoot().list().length);
    }

    @Test public void capsDurationAtTenMinutes() throws Exception {
        started();
        idleFor(599999);
        assertEquals(1, events.size());
        idleFor(1);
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

    @Test public void captionsTurnedOffDuringThePermissionPromptNeverStart() throws Exception {
        voice.command(new JSONObject().put("action", "start").put("id", "x").put("stream", true),
                true, false, () -> prompts++);
        voice.command(new JSONObject().put("action", "stream-off").put("id", "x"), true, true, () -> {});
        voice.permission(true);
        assertEquals("started", events.get(0).getString("event"));
        assertNull(tap);
        idleFor(600);
        command("x", "stop", true);
        assertFalse(awaitFinished().has("chunks"));
    }

    @Test public void captionsStartAfterThePermissionPrompt() throws Exception {
        voice.command(new JSONObject().put("action", "start").put("id", "g").put("stream", true),
                true, false, () -> prompts++);
        assertEquals(1, prompts);
        assertNull(tap);
        voice.permission(true);
        assertEquals("started", events.get(0).getString("event"));
        assertNotNull(tap);
        tap.sink.accept(new byte[]{1, 2}, 2);
        idle();
        assertEquals("chunk", events.get(1).getString("event"));
    }
}

package xyz.haoduoyu.personal.pwa;

import android.content.*;
import android.os.Handler;
import android.os.Message;
import android.os.Messenger;
import java.io.*;
import java.nio.file.Files;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import java.util.concurrent.atomic.AtomicReference;
import static org.robolectric.Shadows.shadowOf;
import android.os.Looper;
import java.util.concurrent.atomic.AtomicInteger;
import org.robolectric.RuntimeEnvironment;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LectureCaptionsTest {
    private static byte[] audible() {
        byte[] pcm = new byte[2048];
        for (int i = 1; i < pcm.length; i += 2) pcm[i] = (byte) ((i & 2) == 0 ? 3 : -3);
        return pcm;
    }

    @Test public void silenceAndNewWordsDoNotTriggerRestarts() {
        CaptionSignal signal = new CaptionSignal();
        byte[] sound = audible(), quiet = new byte[2048];
        assertTrue(CaptionSignal.level(sound, sound.length) > 100);
        java.util.Arrays.fill(quiet, (byte) 7); // constant bias
        assertEquals(0, CaptionSignal.level(quiet, quiet.length));
        for (int i = 0; i < 50; i++) assertFalse(signal.stalled(sound, "", false));
        for (int i = 0; i < 500; i++) assertFalse(signal.stalled(quiet, "", false));
        for (int i = 0; i < 500; i++) assertFalse(signal.stalled(sound, "字" + (i / 25), false));
    }

    static final class FakeService extends ContextWrapper {
        int starts, resets, frames;
        ServiceConnection connection;
        // Opt in only in short tests. Long-recording cases should retain no PCM.
        java.util.List<byte[]> packets;
        void assertPackets(int... indices) {
            assertEquals(indices.length, packets.size());
            for (int i = 0; i < indices.length; i++) {
                assertArrayEquals("packet " + i, CaptionSignalTest.speech(indices[i]), packets.get(i));
            }
        }
        boolean hang, complete, neverConnect;
        String words = "";
        // A busy decoder: keep one answer back until release().
        boolean hold;
        private Messenger waiting;
        private int request;
        void release() throws android.os.RemoteException {
            hold = false;
            answer(waiting, request);
        }
        private void answer(Messenger client, int number) throws android.os.RemoteException {
            Message ack = Message.obtain();
            ack.arg1 = number;
            ack.getData().putString("text", words);
            ack.getData().putBoolean("complete", complete);
            client.send(ack);
        }
        FakeService() { super(RuntimeEnvironment.getApplication()); }
        @Override public Context getApplicationContext() { return this; }
        @Override public boolean bindService(Intent intent, ServiceConnection conn, int flags) {
            starts++;
            connection = conn;
            if (neverConnect) return true;
            Handler service = new Handler(Looper.getMainLooper(), msg -> {
                assertTrue(msg.getData().getBoolean("lecture"));
                if (msg.getData().getBoolean("restart")) resets++;
                assertEquals(2048, msg.getData().getByteArray("pcm").length);
                if (packets != null) packets.add(msg.getData().getByteArray("pcm").clone());
                frames++;
                waiting = msg.replyTo;
                request = msg.arg1;
                if (!hang && !hold) {
                    try { answer(msg.replyTo, msg.arg1); }
                    catch (android.os.RemoteException e) { throw new AssertionError(e); }
                }
                return true;
            });
            conn.onServiceConnected(intent.getComponent(), new Messenger(service).getBinder());
            return true;
        }
        @Override public void unbindService(ServiceConnection conn) {}
        LectureCapture capture() throws IOException {
            LectureStore store = new LectureStore(this);
            String id = java.util.UUID.randomUUID().toString();
            store.bind("fixture", id, false);
            store.create(id, "");
            return new LectureCapture(store, id);
        }
    }

    private int next;

    /** Deliver in uneven pieces, as the microphone does. Stops where the preview was let go. */
    private void feed(LectureCapture capture, CaptionSignalTest.Sound sound, int frames) {
        for (int i = 0; i < frames && capture.preview != null; i++) {
            long at = (long) next * CaptionSignalTest.BLOCK;
            byte[] pcm = sound.block(next++);
            capture.preview.offer(capture.id, pcm, 512, at);
            capture.preview.offer(capture.id, java.util.Arrays.copyOfRange(pcm, 512, pcm.length), pcm.length - 512, at + 256);
            // The real queue holds 16 s. Let the decoder answer as it goes.
            if (i % 16 == 15) shadowOf(Looper.getMainLooper()).idle();
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void speak(LectureCapture capture, int frames) { feed(capture, CaptionSignalTest::speech, frames); }

    private void speakUntilReset(FakeService service, LectureCapture capture, int resets) {
        for (int i = 0; i < 4 * CaptionSignalTest.MINUTE && service.resets < resets; i++) speak(capture, 1);
        assertEquals(resets, service.resets);
    }

    private static void pass(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    @Test public void emptyFinalPreservesLastRevisionAndTheNextSentenceCanRepeatIt() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        captions.attach(capture, new Handler(Looper.getMainLooper()));
        service.words = "先说";
        speak(capture, 1);
        service.words = "先说，好好。";
        speak(capture, 3);
        service.words = "";
        service.complete = true;
        speak(capture, 2);
        assertEquals("先说，好好。", captions.draftText());
        service.words = "先说，好好。";
        service.complete = false;
        speak(capture, 1);
        assertEquals("先说，好好。\n先说，好好。", captions.text());
        service.words = "先说，好好。 Yes, yes!";
        service.complete = true;
        speak(capture, 1);
        captions.detach();
        assertEquals("先说，好好。\n先说，好好。 Yes, yes!", captions.draftText());
        assertFalse(capture.stop);
    }

    @Test public void tokenSpacingPreservesRealWordsPunctuationAndSentenceBreaks() {
        assertEquals("好好，很好！Yes, yes!\nGo go.", OfflineCaptionService.captionText(
                "  好 好 ， 很 好 ！ Yes , yes !\nGo go .  "));
        assertEquals("今天 OK OK？", OfflineCaptionService.captionText("今 天 OK OK ？"));
        assertEquals("A B 3.14", OfflineCaptionService.captionText("A  B 3.14"));
    }

    @Test public void lostCallbackRecoversWithoutSnapshotsAndOldOrDuplicateRepliesAreIgnored() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        AtomicInteger changes = new AtomicInteger();
        captions.attach(capture, main);
        captions.watch(changes::incrementAndGet);
        service.words = "开场";
        speak(capture, 1);
        pass(20000); // No outstanding frame. Wall time alone must not unbind it.
        assertEquals(1, service.starts);
        service.hold = true;
        speak(capture, 1);
        Messenger old = service.waiting;
        int late = service.request;
        pass(6100);
        assertTrue(captions.snapshot().optBoolean("recovering"));
        assertEquals("开场", captions.draftText());
        assertTrue(changes.get() > 1);
        pass(1000);
        assertEquals(2, service.starts);
        assertEquals("Only the unanswered packet is resubmitted", 3, service.frames);
        service.words = "迟到";
        service.complete = true;
        service.answer(old, late);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("开场", captions.text());
        service.words = "重来";
        int answered = service.request;
        service.release();
        shadowOf(Looper.getMainLooper()).idle();
        service.hold = true;
        speak(capture, 1);
        service.answer(service.waiting, answered); // Not the frame that is currently in flight.
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("开场\n重来", captions.draftText());
        service.release(); // Same words, a real second utterance at another position.
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("开场\n重来\n重来", captions.draftText());
        assertFalse(captions.snapshot().optBoolean("recovering"));
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void leavingCancelsRebindAndPauseAndNewTakeFenceOffOldCallbacks() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        captions.watch(() -> {});
        service.hold = true;
        speak(capture, 1);
        pass(15100);
        captions.watch(null);
        pass(60000);
        assertEquals(1, service.starts);
        captions.attach(capture, main);
        captions.watch(() -> {});
        speak(capture, 1);
        Messenger beforePause = service.waiting;
        int late = service.request;
        pass(15100);
        capture.stop = true;
        captions.detach();
        LectureCapture resumed = new LectureCapture(capture.store, capture.id);
        captions.retry();
        captions.attach(resumed, main);
        captions.watch(() -> {});
        pass(60000);
        assertEquals(3, service.starts);
        service.hold = false;
        service.words = "继续";
        speak(resumed, 1);
        captions.detach();
        LectureCapture nextTake = service.capture();
        LectureCaptions other = new LectureCaptions();
        other.attach(nextTake, main);
        service.words = "下一条";
        speak(nextTake, 1);
        service.words = "上一条的旧结果";
        service.answer(beforePause, late);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals("继续", captions.draftText());
        assertEquals("下一条", other.text());
        assertFalse(resumed.stop);
        assertFalse(nextTake.stop);
        other.detach();
    }

    @Test public void losingThePageDoesNotLoseLocalSpeechOrDeliverItToTheOldPage() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        AtomicInteger old = new AtomicInteger(), current = new AtomicInteger();
        captions.watch(old::incrementAndGet);
        service.words = "前台";
        service.complete = true;
        speak(capture, 1);
        captions.watch(null);
        service.words = "锁屏时";
        speak(capture, 1);
        assertEquals(1, old.get());
        assertEquals("前台\n锁屏时", captions.draftText());
        captions.attach(capture, main);
        captions.watch(() -> { throw new IllegalStateException("synthetic renderer lost"); });
        service.words = "网页切换";
        speak(capture, 1);
        captions.watch(current::incrementAndGet);
        service.words = "回来";
        speak(capture, 1);
        assertEquals("前台\n锁屏时\n网页切换\n回来", captions.draftText());
        assertEquals(1, old.get());
        assertEquals(1, current.get());
        assertEquals(1, service.starts);
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void missingBindCallbackHasOneBoundedTimerEvenWithoutPageSnapshots() throws Exception {
        FakeService service = new FakeService();
        service.neverConnect = true;
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        captions.attach(capture, new Handler(Looper.getMainLooper()));
        captions.watch(() -> {});
        for (int i = 0; i < LectureCaptions.REOPEN.length; i++) {
            pass(15000);
            assertTrue(captions.snapshot().optBoolean("recovering"));
            pass(LectureCaptions.REOPEN[i] - 100);
            assertEquals(i + 1, service.starts);
            pass(100);
            assertEquals(i + 2, service.starts);
        }
        pass(15100);
        assertTrue(captions.snapshot().optBoolean("unavailable"));
        pass(3600000);
        assertEquals(LectureCaptions.REOPEN.length + 1, service.starts);
        assertNull(capture.preview);
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void disconnectBetweenPacketsKeepsOnlyNewSpeechWithoutAnotherSnapshot() throws Exception {
        FakeService service = new FakeService();
        service.packets = new java.util.ArrayList<>();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        captions.attach(capture, new Handler(Looper.getMainLooper()));
        captions.watch(() -> {});
        service.complete = true;
        service.words = "刚说完";
        speak(capture, 1);
        assertEquals("刚说完", captions.draftText());
        ServiceConnection first = service.connection;
        first.onServiceDisconnected(new ComponentName(service, OfflineCaptionService.class));
        assertNotNull(capture.preview);
        service.complete = false;
        service.words = "下一句";
        speak(capture, 15);
        assertEquals(1, service.frames);
        assertEquals(1, service.starts);
        pass(1100);
        assertEquals(2, service.starts);
        assertEquals("Do not replay the acknowledged packet", 16, service.frames);
        assertEquals("刚说完\n下一句", captions.text());
        first.onBindingDied(new ComponentName(service, OfflineCaptionService.class));
        service.words = "下一句也说完";
        service.complete = true;
        speak(capture, 1);
        assertEquals(17, service.frames);
        service.assertPackets(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16);
        assertEquals("刚说完\n下一句也说完", captions.draftText());
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void leavingDuringIdleDisconnectDropsBridgeAndDoesNotBindInBackground() throws Exception {
        FakeService service = new FakeService();
        service.packets = new java.util.ArrayList<>();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        captions.attach(capture, new Handler(Looper.getMainLooper()));
        captions.watch(() -> {});
        service.words = "记录";
        service.complete = true;
        speak(capture, 1);
        service.connection.onServiceDisconnected(new ComponentName(service, OfflineCaptionService.class));
        assertNotNull(capture.preview);
        speak(capture, 3);
        captions.watch(null);
        assertNull(capture.preview);
        pass(10000);
        assertEquals(1, service.starts);
        service.words = "回来";
        captions.watch(() -> {});
        pass(100);
        assertEquals(2, service.starts);
        assertEquals(1, service.frames);
        speak(capture, 1);
        assertEquals("记录\n回来", captions.draftText());
        service.assertPackets(0, 4);
        assertEquals(2, service.frames);
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void firstReconnectKeepsQueuedSpeechButManualRetryDropsAnOldQueue() throws Exception {
        FakeService service = new FakeService();
        service.packets = new java.util.ArrayList<>();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        captions.watch(() -> {});
        service.words = "前一句";
        speak(capture, 1);
        service.hold = true;
        speak(capture, 5);
        pass(6100);
        speak(capture, 3);
        assertEquals(2, service.frames);
        service.hold = false;
        service.words = "接上了";
        pass(1000);
        assertEquals(2 + 5 + 3, service.frames);
        assertEquals("前一句\n接上了", captions.text());
        service.hold = true;
        speak(capture, 4);
        pass(6100);
        speak(capture, 2);
        captions.retry();
        captions.attach(capture, main);
        service.hold = false;
        service.words = "手动重试";
        speak(capture, 1);
        pass(60000);
        assertEquals(3, service.starts);
        assertEquals(2 + 5 + 3 + 1 + 1, service.frames);
        // The unanswered block 1 is replayed once. Manual retry skips 9 through 14.
        service.assertPackets(0, 1, 1, 2, 3, 4, 5, 6, 7, 8, 9, 15);
        captions.detach();
        assertEquals("前一句\n接上了\n手动重试", captions.draftText());
        assertFalse(capture.stop);
    }

    @Test public void restoredDraftKeepsItsTailAndTruncationNeverSplitsASurrogatePair() {
        LectureCaptions captions = new LectureCaptions();
        String prefix = new String(new char[39990]).replace('\0', '字');
        captions.update(prefix, true);
        captions.update("12345678🐟还有文字", true);
        String saved = prefix + "\n12345678\n（初稿已截断）";
        assertEquals(saved, captions.draftText());
        LectureCaptions resumed = new LectureCaptions();
        resumed.restoreDraft(saved);
        assertTrue(resumed.text().endsWith("\n12345678"));
        resumed.update("新的一句", true);
        assertTrue(resumed.text().endsWith("\n新的一句"));
        assertEquals(saved, resumed.draftText());
        LectureCaptions window = new LectureCaptions();
        window.update("🐟" + prefix.substring(0, 1199), true);
        assertFalse(Character.isLowSurrogate(window.text().charAt(0)));
    }

    @Test public void emptyAndFrozenRepliesRecoverWithoutReplacingCapture() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        speakUntilReset(service, capture, 1);
        assertTrue(captions.snapshot().optBoolean("recovering"));
        service.words = "第一句";
        speak(capture, 1);
        assertEquals("第一句", captions.text());
        speakUntilReset(service, capture, 2);
        assertEquals("A reset keeps what was shown", "第一句", captions.text());
        service.words = "第二句";
        speak(capture, 1);
        assertEquals("第一句\n第二句", captions.text());
        assertEquals("第一句", captions.draftText());
        assertFalse(captions.snapshot().optBoolean("recovering"));
        assertEquals(1, service.starts);
        assertFalse(capture.stop);
        captions.detach();
        assertEquals("第一句\n第二句", captions.draftText());
    }

    @Test public void noiseAndMusicNeverEndCaptions() throws Exception {
        for (CaptionSignalTest.Sound sound : new CaptionSignalTest.Sound[]{CaptionSignalTest::noise, CaptionSignalTest::music}) {
            FakeService service = new FakeService();
            LectureCapture capture = service.capture();
            LectureCaptions captions = new LectureCaptions();
            captions.attach(capture, new Handler(Looper.getMainLooper()));
            feed(capture, sound, 3 * CaptionSignalTest.MINUTE);
            assertEquals(1, service.starts);
            assertEquals(0, service.resets);
            assertNotNull(capture.preview);
            assertFalse(captions.snapshot().optBoolean("unavailable"));
            assertFalse(captions.snapshot().optBoolean("unheard"));
            service.words = "安静了再说";
            speak(capture, 1);
            assertEquals("安静了再说", captions.text());
            captions.detach();
            capture.store.clear(capture.id);
        }
    }

    @Test public void answeringDecoderIsKeptWithTheScreenOffAndOffersARetry() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        captions.watch(null);
        speak(capture, 8 * CaptionSignalTest.MINUTE);
        assertEquals(CaptionSignal.MAX_RESETS, service.resets);
        assertEquals(1, service.starts);
        assertNotNull(capture.preview);
        assertFalse(captions.snapshot().optBoolean("unavailable"));
        assertTrue(captions.snapshot().optBoolean("unheard"));
        service.words = "终于听清";
        speak(capture, 1);
        assertEquals("终于听清", captions.text());
        assertFalse(captions.snapshot().optBoolean("unheard"));
        captions.attach(capture, main);
        captions.watch(() -> {});
        pass(1100);
        assertEquals("Words in the background cancel the deferred reload", 1, service.starts);
        captions.detach();
    }

    @Test public void lastReloadDeferredByScreenLockRunsOnlyOnceOnReturn() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        captions.watch(null);
        speak(capture, 8 * CaptionSignalTest.MINUTE);
        assertEquals(CaptionSignal.MAX_RESETS, service.resets);
        pass(1100);
        assertEquals(1, service.starts);
        for (int i = 0; i < 3; i++) {
            // Same order as LectureService.captions on return to the page.
            captions.attach(capture, main);
            captions.watch(() -> {});
            pass(1100);
            assertEquals(2, service.starts);
            assertNotNull(capture.preview);
            assertTrue(captions.snapshot().optBoolean("unheard"));
            captions.watch(null);
            speak(capture, 15);
        }
        service.words = "接上了";
        speak(capture, 1);
        assertEquals("接上了", captions.text());
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void answeringDecoderIsReloadedAtMostOnceWhileWatched() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        service.words = "之前的话";
        captions.attach(capture, main);
        speak(capture, 1);
        service.words = "";
        for (int i = 0; i < 12; i++) {
            captions.attach(capture, main);
            captions.watch(() -> {});
            speak(capture, CaptionSignalTest.MINUTE);
            pass(1100);
        }
        assertEquals(2, service.starts);
        assertEquals(CaptionSignal.MAX_RESETS - 1, service.resets);
        assertTrue(captions.snapshot().optBoolean("unheard"));
        assertEquals("之前的话", captions.text());
        assertFalse(captions.snapshot().optBoolean("unavailable"));
        assertFalse(capture.stop);
        captions.detach();
    }

    /** One attempt with a decoder that never answers. */
    private void fail(LectureCaptions captions, LectureCapture capture, Handler main) {
        captions.attach(capture, main);
        assertNotNull(capture.preview);
        speak(capture, 3);
        pass(15100);
        assertNull(capture.preview);
    }

    @Test public void deadDecoderBacksOffThenWaitsForTheButton() throws Exception {
        FakeService service = new FakeService();
        service.hang = true;
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        for (int i = 0; i < LectureCaptions.REOPEN.length; i++) {
            fail(captions, capture, main);
            assertEquals(i + 1, service.starts);
            assertFalse(captions.snapshot().optBoolean("unavailable"));
            assertTrue(captions.snapshot().optBoolean("recovering"));
            assertEquals(i >= 2, captions.snapshot().optBoolean("unheard"));
            long gap = LectureCaptions.REOPEN[i];
            if (i > 0) assertTrue(gap > LectureCaptions.REOPEN[i - 1]);
            // 100 ms already passed after the failure.
            pass(gap - 500);
            captions.attach(capture, main);
            assertEquals("Too early for attempt " + (i + 2), i + 1, service.starts);
            pass(500);
        }
        fail(captions, capture, main);
        assertTrue(captions.snapshot().optBoolean("unavailable"));
        assertFalse(captions.snapshot().optBoolean("recovering"));
        for (int i = 0; i < 5; i++) {
            pass(300000);
            captions.attach(capture, main);
            captions.watch(() -> {});
        }
        assertEquals(LectureCaptions.REOPEN.length + 1, service.starts);
        assertFalse(capture.stop);
        captions.retry();
        assertFalse(captions.snapshot().optBoolean("unavailable"));
        service.hang = false;
        service.words = "重新出字";
        captions.attach(capture, main);
        assertEquals(LectureCaptions.REOPEN.length + 2, service.starts);
        speak(capture, 1);
        assertEquals("重新出字", captions.text());
        captions.detach();
    }

    @Test public void batterySaverLeavesFurtherAttemptsToTheButton() throws Exception {
        FakeService service = new FakeService();
        service.hang = true;
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        for (int i = 0; i < 3; i++) { fail(captions, capture, main); pass(LectureCaptions.REOPEN[i]); }
        android.os.PowerManager power = service.getSystemService(android.os.PowerManager.class);
        shadowOf(power).setIsPowerSaveMode(true);
        captions.attach(capture, main);
        assertEquals(3, service.starts);
        captions.retry();
        captions.attach(capture, main);
        assertEquals(4, service.starts);
        shadowOf(power).setIsPowerSaveMode(false);
        captions.detach();
    }

    @Test public void failedDecoderRecoversOnVisibleSnapshotAndOnlyNewWordsNotify() throws Exception {
        FakeService service = new FakeService();
        service.hang = true;
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        for (int i = 0; i < 3; i++) { fail(captions, capture, main); pass(LectureCaptions.REOPEN[i]); }
        assertTrue(captions.snapshot().optBoolean("unheard"));
        assertEquals("Only a visible snapshot may reopen it", 3, service.starts);
        service.hang = false;
        captions.attach(capture, main);
        assertEquals(4, service.starts);
        speak(capture, 1);
        assertFalse("An answer without words is enough", captions.snapshot().optBoolean("recovering"));
        AtomicInteger changed = new AtomicInteger();
        captions.watch(changed::incrementAndGet);
        service.words = "恢复";
        speak(capture, 3);
        assertEquals(1, changed.get());
        assertEquals("恢复", captions.text());
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void lostReplyWaitsForForegroundAndKeepsEarlierText() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        service.words = "之前";
        speak(capture, 1);
        service.hang = true;
        speak(capture, 1);
        shadowOf(Looper.getMainLooper()).idleFor(6100, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertNull(capture.preview);
        captions.attach(capture, main);
        assertNull(capture.preview);
        shadowOf(Looper.getMainLooper()).idleFor(3, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(1, service.starts);
        service.hang = false;
        captions.attach(capture, main);
        service.words = "之后";
        speak(capture, 1);
        assertEquals(2, service.starts);
        assertEquals("之前\n之后", captions.text());
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void unavailableDecoderStopsOnlyPreviewAndNeverBindsASystemProvider() {
        AtomicInteger stopped = new AtomicInteger();
        Context noDecoder = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override public Context getApplicationContext() { return this; }
            @Override public boolean bindService(Intent intent, ServiceConnection conn, int flags) {
                assertEquals(OfflineCaptionService.class.getName(), intent.getComponent().getClassName());
                return false;
            }
        };
        PhonePreview preview = new PhonePreview(noDecoder, new Handler(Looper.getMainLooper()), event -> {
            assertTrue(event.optBoolean("end"));
            stopped.incrementAndGet();
        });
        preview.start("synthetic");
        preview.offer("synthetic", new byte[16], 16);
        preview.stop();
        assertEquals(1, stopped.get());
    }

    @Test public void queuedAcknowledgementCannotUndoOverflowOrDeliverStaleWords() throws Exception {
        AtomicInteger stopped = new AtomicInteger();
        AtomicReference<Messenger> callback = new AtomicReference<>();
        Handler decoder = new Handler(Looper.getMainLooper(), msg -> {
            callback.set(msg.replyTo);
            return true;
        });
        Context app = new ContextWrapper(RuntimeEnvironment.getApplication()) {
            @Override public Context getApplicationContext() { return this; }
            @Override public boolean bindService(Intent intent, ServiceConnection conn, int flags) {
                conn.onServiceConnected(intent.getComponent(), new Messenger(decoder).getBinder());
                return true;
            }
            @Override public void unbindService(ServiceConnection conn) {}
        };
        PhonePreview preview = new PhonePreview(app, new Handler(Looper.getMainLooper()), event -> {
            assertTrue(event.optBoolean("end"));
            stopped.incrementAndGet();
        });
        preview.start("synthetic");
        byte[] block = new byte[3200];
        preview.offer("synthetic", block, block.length);
        shadowOf(Looper.getMainLooper()).idle();
        assertNotNull(callback.get());
        // The acknowledgement runs before the overload shutdown on the main queue.
        Message reply = Message.obtain();
        reply.arg1 = 1;
        reply.getData().putString("text", "不应显示");
        callback.get().send(reply);
        for (int i = 0; i < 256; i++) preview.offer("synthetic", block, block.length);
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, stopped.get());
        callback.get().send(Message.obtain());
        shadowOf(Looper.getMainLooper()).idle();
        assertEquals(1, stopped.get());
    }

    @Test public void partialInstallLeavesOtherStagingAndDraftsUntouched() throws Exception {
        File root = Files.createTempDirectory("model-test").toFile();
        File draft = new File(root, "lectures");
        assertTrue(draft.mkdir());
        Files.write(new File(draft, "1.m4a").toPath(), new byte[]{1, 2, 3});
        File other = new File(root, "vosk-model-small-cn-0.22.partial-other");
        assertTrue(other.mkdir());
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(data)) {
            out.putNextEntry(new ZipEntry("vosk-model-small-cn-0.22/graph/one"));
            out.write(7);
            out.putNextEntry(new ZipEntry("unexpected"));
            out.write(8);
        }
        OfflineCaptionService service = new OfflineCaptionService();
        assertThrows(IOException.class, () -> service.unpack(new ByteArrayInputStream(data.toByteArray()),
                new File(root, "final")));
        assertEquals(2, root.list().length);
        assertTrue(other.isDirectory());
        assertArrayEquals(new byte[]{1, 2, 3}, Files.readAllBytes(new File(draft, "1.m4a").toPath()));
    }

    @Test public void partialReplacesPartialAndSegmentsAppendOnlyWithinThisTake() {
        LectureCaptions captions = new LectureCaptions();
        captions.update("一", false);
        captions.update("一二", false);
        assertEquals("一二", captions.text());
        captions.update("一二三", true);
        captions.update("四五", false);
        assertEquals("一二三\n四五", captions.snapshot().optString("text"));
        for (int i = 0; i < 500; i++) captions.update("合成语音", true);
        assertTrue(captions.text().length() <= 1200);
        assertTrue(captions.draftText().startsWith("一二三\n合成语音"));
        assertTrue(captions.draftText().length() > 1200);
        LectureCaptions resumed = new LectureCaptions();
        resumed.restoreDraft(captions.draftText());
        resumed.update("后一段", true);
        assertEquals(captions.draftText() + "\n后一段", resumed.draftText());
        assertEquals("", new LectureCaptions().draftText());
        assertEquals("", new LectureCaptions().text());
    }

    @Test public void draftOnlyTravelsWithConfirmedLongOnCapableServer() throws Exception {
        LectureCapture take = new FakeService().capture();
        LectureStore store = take.store;
        String id = take.id;
        store.update(id, "ended", true, "saved", 7000L, "captionDraft", "合成课堂");
        org.json.JSONObject create = new org.json.JSONObject();
        LectureUpload.attachDraft(create, store.read(id), true);
        assertFalse(create.has("caption_draft"));
        assertTrue(store.choose(id, "long"));
        LectureUpload.attachDraft(create, store.read(id), false);
        assertFalse(create.has("caption_draft"));
        LectureUpload.attachDraft(create, store.read(id), true);
        assertEquals("合成课堂", create.getString("caption_draft"));
        store.clear(id);
        store.create(id, "");
        store.update(id, "ended", true, "saved", 7000L, "captionDraft", "合成日记");
        assertTrue(store.choose(id, "diary"));
        assertFalse(store.read(id).has("captionDraft"));
        store.clear(id);
    }
}

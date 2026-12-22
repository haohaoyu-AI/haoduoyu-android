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
        boolean hang;
        String words = "";
        FakeService() { super(RuntimeEnvironment.getApplication()); }
        @Override public Context getApplicationContext() { return this; }
        @Override public boolean bindService(Intent intent, ServiceConnection conn, int flags) {
            starts++;
            Handler service = new Handler(Looper.getMainLooper(), msg -> {
                if (msg.getData().getBoolean("restart")) resets++;
                assertEquals(2048, msg.getData().getByteArray("pcm").length);
                frames++;
                if (!hang) {
                    Message ack = Message.obtain();
                    ack.getData().putString("text", words);
                    try { msg.replyTo.send(ack); }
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

    private static void feed(LectureCapture capture, int frames) {
        byte[] sound = audible();
        for (int i = 0; i < frames; i++) {
            capture.preview.offer(capture.id, sound, 512);
            capture.preview.offer(capture.id, sound, 1536);
        }
        shadowOf(Looper.getMainLooper()).idle();
    }

    @Test public void emptyAndFrozenRepliesRecoverWithoutReplacingCapture() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        feed(capture, 64);
        assertEquals(64, service.frames);
        assertEquals(1, service.resets);
        assertTrue(captions.snapshot().optBoolean("recovering"));
        service.words = "第一句";
        feed(capture, 65);
        assertEquals(2, service.resets);
        service.words = "第二句";
        feed(capture, 1);
        assertEquals("第一句\n第二句", captions.text());
        assertFalse(captions.snapshot().optBoolean("recovering"));
        assertEquals(1, service.starts);
        assertFalse(capture.stop);
        captions.detach();
    }

    @Test public void repeatedStallsStopOnlyPreviewAndManualRetryStillWorks() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        feed(capture, 195);
        assertEquals(2, service.resets);
        assertTrue(captions.snapshot().optBoolean("unavailable"));
        assertNull(capture.preview);
        assertFalse(capture.stop);
        captions.attach(capture, main);
        assertEquals(1, service.starts);
        captions.retry();
        captions.attach(capture, main);
        service.words = "重新出字";
        feed(capture, 1);
        assertEquals("重新出字", captions.text());
        captions.detach();
    }

    @Test public void temporaryStallRecoversOnVisibleSnapshotAndOnlyNewWordsNotify() throws Exception {
        FakeService service = new FakeService();
        LectureCapture capture = service.capture();
        LectureCaptions captions = new LectureCaptions();
        Handler main = new Handler(Looper.getMainLooper());
        captions.attach(capture, main);
        feed(capture, 195);
        assertNull(capture.preview);
        shadowOf(Looper.getMainLooper()).idleFor(9, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(1, service.starts);
        captions.attach(capture, main);
        assertEquals(2, service.starts);
        AtomicInteger changed = new AtomicInteger();
        captions.watch(changed::incrementAndGet);
        service.words = "恢复";
        feed(capture, 3);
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
        feed(capture, 1);
        service.hang = true;
        feed(capture, 1);
        shadowOf(Looper.getMainLooper()).idleFor(6100, java.util.concurrent.TimeUnit.MILLISECONDS);
        assertNull(capture.preview);
        captions.attach(capture, main);
        assertNull(capture.preview);
        shadowOf(Looper.getMainLooper()).idleFor(3, java.util.concurrent.TimeUnit.SECONDS);
        assertEquals(1, service.starts);
        service.hang = false;
        captions.attach(capture, main);
        service.words = "之后";
        feed(capture, 1);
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

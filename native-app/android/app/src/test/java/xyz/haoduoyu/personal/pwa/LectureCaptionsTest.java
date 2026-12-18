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
        assertEquals("", new LectureCaptions().text());
    }
}

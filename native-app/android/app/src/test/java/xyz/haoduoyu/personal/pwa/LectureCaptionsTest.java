package xyz.haoduoyu.personal.pwa;

import android.content.*;
import android.os.Handler;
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

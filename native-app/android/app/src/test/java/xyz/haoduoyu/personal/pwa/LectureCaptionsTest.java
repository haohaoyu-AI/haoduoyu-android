package xyz.haoduoyu.personal.pwa;

import java.util.Arrays;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class LectureCaptionsTest {
    @Test public void installedMandarinIsRequired() {
        assertFalse(PhonePreview.supportsChinese(Arrays.asList("en-US", "zh-TW", "yue")));
        for (String tag : Arrays.asList("zh", "zh_CN", "zh-Hans", "zh-Hans-CN"))
            assertTrue(PhonePreview.supportsChinese(Arrays.asList("en", tag)));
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

package xyz.haoduoyu.personal.pwa;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class AppUpdateTest {
    @Test public void onlyAStrictlyNewerFormalVersionCounts() {
        assertTrue(AppUpdate.newer("5.2.5", "5.2.4"));
        assertTrue(AppUpdate.newer("5.2.10", "5.2.9"));
        assertTrue(AppUpdate.newer("5.3", "5.2.9"));
        assertFalse(AppUpdate.newer("5.2.4", "5.2.4"));
        assertFalse(AppUpdate.newer("5.2.3", "5.2.4"));
        assertFalse(AppUpdate.newer("", "5.2.4"));
        assertFalse(AppUpdate.newer("5.2.4-preview", "5.2.4"));
    }

    @Test public void releaseNotesBecomeAFewPlainLines() {
        assertEquals("修好左上角\n通知栏能勾待办",
                AppUpdate.notes("## 5.2.4\n\n- **修好**左上角\n- 通知栏能勾待办").replace("5.2.4\n", ""));
        assertTrue(AppUpdate.notes("a\nb\nc\nd\ne\nf").endsWith("……"));
        assertEquals("", AppUpdate.notes(null));
    }

    @Test public void testBuildsNeverUpdateThemselves() {
        assertFalse(AppUpdate.eligible());
    }
}

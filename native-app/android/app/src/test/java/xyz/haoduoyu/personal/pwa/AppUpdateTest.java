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

    @Test public void signedReleaseMetadataOffersTheInAppUpdateFrom533() throws Exception {
        android.app.Activity activity = org.robolectric.Robolectric.buildActivity(android.app.Activity.class).setup().get();
        org.json.JSONArray assets = new org.json.JSONArray();
        for (String name : new String[]{"haoduoyu-android-5.3.4.apk", "SHA256SUMS.txt"}) {
            assets.put(new org.json.JSONObject().put("name", name).put("browser_download_url", AppUpdate.base("5.3.4") + name));
        }
        org.json.JSONObject metadata = new org.json.JSONObject().put("assets", assets).put("tag_name", "v5.3.4");
        androidx.work.testing.WorkManagerTestInitHelper.initializeTestWorkManager(activity.getApplicationContext());
        AppUpdate.evaluateRelease(activity, metadata, "5.3.3", false);
        android.content.SharedPreferences prefs = AppUpdate.prefs(activity);
        assertEquals("5.3.4", prefs.getString("version", ""));
        String task = prefs.getString("task", "");
        assertFalse(task.isEmpty());
        AppUpdate.evaluateRelease(activity, metadata, "5.3.3", false);
        assertEquals(task, prefs.getString("task", ""));
        android.app.AlertDialog dialog = AppUpdate.show(activity);
        assertSame(dialog, AppUpdate.show(activity));
        assertTrue(dialog.isShowing());
        dialog.dismiss();
        assets.getJSONObject(0).put("browser_download_url", "https://example.invalid/app.apk");
        assertThrows(java.io.IOException.class, () -> AppUpdate.evaluateRelease(activity, metadata, "5.3.3", false));
    }

    @Test public void progressNeverGuessesUnknownLength() {
        assertEquals("已下载 2.0 KiB", AppUpdate.detail(2048, -1, 10));
        assertEquals("25%   1.0 KiB / 4.0 KiB   512 B/s", AppUpdate.detail(1024, 4096, 512));
    }

    @Test public void rangesMustCoverExactlyTheMissingTail() {
        assertEquals(100, UpdateTransfer.rangeTotal("bytes 40-99/100", 40, 60, 100));
        for (String bad : new String[]{null, "bytes 0-99/100", "bytes 40-98/100", "bytes 40-100/101", "bytes 40-99/*"})
            assertEquals(-1, UpdateTransfer.rangeTotal(bad, 40, 60, 100));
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

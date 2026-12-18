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
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        org.json.JSONArray assets = new org.json.JSONArray();
        for (String name : new String[]{"haoduoyu-android-5.3.4.apk", "SHA256SUMS.txt"}) {
            assets.put(new org.json.JSONObject().put("name", name).put("browser_download_url", "https://example.invalid/" + name));
        }
        org.json.JSONObject metadata = new org.json.JSONObject().put("assets", assets).put("tag_name", "v5.3.4");
        AppUpdate.evaluateRelease(activity, main, metadata, "5.3.3", false);
        org.robolectric.Shadows.shadowOf(main.getLooper()).idle();
        android.app.AlertDialog dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(dialog.isShowing());
        assertEquals("有新版本 5.3.4", org.robolectric.Shadows.shadowOf(dialog).getTitle().toString());
        assertEquals("现在更新", dialog.getButton(android.app.AlertDialog.BUTTON_POSITIVE).getText().toString());
        dialog.dismiss();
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

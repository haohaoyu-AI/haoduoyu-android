package xyz.haoduoyu.personal.pwa;

import android.net.NetworkCapabilities;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import org.junit.Test;
import org.robolectric.Shadows;
import org.robolectric.shadows.ShadowNetworkCapabilities;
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

    @Test public void unmeteredCellularAndUnknownVpnNeverAuthorizeAutomaticDownloads() {
        NetworkCapabilities caps = ShadowNetworkCapabilities.newInstance();
        ShadowNetworkCapabilities network = Shadows.shadowOf(caps);
        network.addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        network.addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        network.addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        network.addTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertFalse(UpdateWorker.wifi(caps));
        network.addTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        assertTrue(UpdateWorker.wifi(caps));
        network.addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR);
        assertFalse(UpdateWorker.wifi(caps));
        network.removeTransportType(NetworkCapabilities.TRANSPORT_WIFI);
        network.removeTransportType(NetworkCapabilities.TRANSPORT_VPN);
        assertFalse(UpdateWorker.wifi(caps));
        assertFalse(UpdateWorker.wifi((NetworkCapabilities) null));
    }

    @Test public void ignoredRangeTruncatesOldDataAndBadDigestCannotBePublished() throws Exception {
        android.content.Context app = org.robolectric.RuntimeEnvironment.getApplication();
        File dir = new File(app.getNoBackupFilesDir(), "updates");
        Files.createDirectories(dir.toPath());
        String sha = "0000000000000000000000000000000000000000000000000000000000000000";
        File part = new File(dir, sha + ".part.apk"), tag = new File(dir, sha + ".etag");
        Files.write(part.toPath(), new byte[]{8,9});
        Files.write(tag.toPath(), "\"first\"".getBytes("UTF-8"));
        String url = AppUpdate.base("5.3.6") + "file.apk";
        UpdateTransfer transfer = new UpdateTransfer(address -> new HttpURLConnection(address) {
            public void connect() {}
            public boolean usingProxy() { return false; }
            public void disconnect() {}
            public int getResponseCode() {
                assertEquals("bytes=2-", getRequestProperty("Range"));
                assertEquals("\"first\"", getRequestProperty("If-Range"));
                return 200;
            }
            public String getHeaderField(String name) { return "ETag".equals(name) ? "\"second\"" : null; }
            public InputStream getInputStream() { return new ByteArrayInputStream(new byte[]{1,2,3,4}); }
        }, new UpdateTransfer.Observer() {
            public void progress(long bytes, long total, long speed) {}
            public void guard() {}
            public void verifying() {}
        });
        assertEquals(4, transfer.download(url, part, tag, 4));
        assertArrayEquals(new byte[]{1,2,3,4}, Files.readAllBytes(part.toPath()));
        assertThrows(UpdateTransfer.Invalid.class, () -> transfer.fetch(app, url, "5.3.6", 4, sha));
        assertFalse(part.exists());
        assertFalse(new File(dir, sha + ".apk").exists());
        assertFalse(UpdateTransfer.trusted(new URL("https://github.com.example.invalid/file")));
        assertFalse(UpdateTransfer.trusted(new URL("http://github.com/file")));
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

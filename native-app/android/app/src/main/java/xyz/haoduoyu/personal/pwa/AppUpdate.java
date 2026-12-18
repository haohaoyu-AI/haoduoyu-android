package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Toast;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.BuildConfig;

/**
 * 5.2.4: the App looks for a newer formal release on GitHub, downloads the APK, checks its SHA-256
 * against the release's SHA256SUMS.txt and hands it to the system installer. Android still shows
 * one "安装" confirmation for apps that do not come from a store; data and drafts stay in place
 * because the package name and signing key are the same.
 */
public final class AppUpdate {
    static final String LATEST = "https://api.github.com/repos/haohaoyu-AI/haoduoyu-android/releases/latest";
    private static final long INTERVAL = 6L * 60 * 60 * 1000;
    private static final String PREFS = "app-update";
    private static boolean busy;

    private AppUpdate() { }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE); }

    /** Only the signed formal package (好多鱼·新版) updates itself; debug, test and other builds never do. */
    static boolean eligible() {
        return "cloudPreview".equals(BuildConfig.BUILD_TYPE) && !"robolectric".equals(Build.FINGERPRINT);
    }

    /** Called when the shell comes to the front: at most one network check every six hours. */
    static void checkQuietly(Activity activity) {
        if (!eligible()) return;
        long last = prefs(activity).getLong("checked", 0);
        if (System.currentTimeMillis() - last < INTERVAL) return;
        check(activity, false);
    }

    /** From the settings button: always checks and always says what it found. */
    static void checkNow(Activity activity) {
        if (!eligible()) { Toast.makeText(activity, "这个版本不支持自动更新", Toast.LENGTH_LONG).show(); return; }
        check(activity, true);
    }

    private static synchronized boolean claim() {
        if (busy) return false;
        busy = true;
        return true;
    }

    private static synchronized void release() { busy = false; }

    private static void check(Activity activity, boolean loud) {
        if (!claim()) return;
        Context app = activity.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                JSONObject release = new JSONObject(text(LATEST));
                prefs(app).edit().putLong("checked", System.currentTimeMillis()).apply();
                evaluateRelease(activity, main, release, BuildConfig.VERSION_NAME, loud);
            } catch (Exception failed) {
                release();
                if (loud) main.post(() -> toast(app, "暂时查不到新版本，请稍后再试"));
            }
        }, "app-update-check").start();
    }

    static void evaluateRelease(Activity activity, Handler main, JSONObject release, String installed, boolean loud)
            throws IOException, org.json.JSONException {
        String version = release.optString("tag_name").replaceFirst("^v", "");
        if (release.optBoolean("prerelease") || release.optBoolean("draft") || !newer(version, installed)) {
            release();
            if (loud) main.post(() -> toast(activity.getApplicationContext(), "已经是最新版 " + installed));
            return;
        }
        String apk = null, sums = null, name = null;
        JSONArray assets = release.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            String n = asset.optString("name");
            if (n.endsWith(".apk")) { apk = asset.optString("browser_download_url"); name = n; }
            if (n.equals("SHA256SUMS.txt")) sums = asset.optString("browser_download_url");
        }
        if (apk == null || sums == null) throw new IOException("release has no apk or checksum");
        String notes = notes(release.optString("body"));
        String apkUrl = apk, sumsUrl = sums, apkName = name;
        release();
        main.post(() -> offer(activity, version, notes, apkUrl, sumsUrl, apkName));
    }

    private static void offer(Activity activity, String version, String notes, String apk, String sums, String name) {
        if (activity.isFinishing() || activity.isDestroyed()) return;
        new AlertDialog.Builder(activity)
                .setTitle("有新版本 " + version)
                .setMessage((notes.isEmpty() ? "" : notes + "\n\n") + "更新后，本机待办、碎碎念和草稿都会保留。")
                .setPositiveButton("现在更新", (d, b) -> download(activity, version, apk, sums, name))
                .setNegativeButton("稍后", null)
                .show();
    }

    private static void download(Activity activity, String version, String apk, String sums, String name) {
        if (!claim()) return;
        Context app = activity.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        toast(app, "正在下载 " + version + "，下好后会弹出安装");
        new Thread(() -> {
            File file = new File(new File(app.getCacheDir(), "update"), "haoduoyu-" + version + ".apk");
            try {
                String expected = null;
                for (String line : text(sums).split("\n")) {
                    String[] parts = line.trim().split("\\s+\\*?");
                    if (parts.length == 2 && parts[1].equals(name)) expected = parts[0].toLowerCase(java.util.Locale.ROOT);
                }
                if (expected == null) throw new IOException("checksum missing for " + name);
                file.getParentFile().mkdirs();
                String actual = save(apk, file);
                if (!expected.equals(actual)) { file.delete(); throw new IOException("checksum mismatch"); }
                prefs(app).edit().putString("pending", file.getAbsolutePath()).apply();
                release();
                main.post(() -> install(activity));
            } catch (Exception failed) {
                release();
                file.delete();
                main.post(() -> toast(app, "下载没成功，下次打开 App 会再提示"));
                prefs(app).edit().remove("checked").apply();
            }
        }, "app-update-download").start();
    }

    /** Also called on resume, so the install continues after the user allows "安装未知应用". */
    static void install(Activity activity) {
        if (LectureService.running()) return;
        String path = prefs(activity).getString("pending", null);
        if (path == null) return;
        File file = new File(path);
        if (!file.isFile()) { prefs(activity).edit().remove("pending").apply(); return; }
        if (!activity.getPackageManager().canRequestPackageInstalls()) {
            if (prefs(activity).getBoolean("asked-unknown", false)) {
                // Came back from settings without allowing it: drop this download and ask again next time.
                prefs(activity).edit().remove("pending").remove("asked-unknown").remove("checked").apply();
                file.delete();
                toast(activity, "没有打开安装权限，这次先不更新");
                return;
            }
            prefs(activity).edit().putBoolean("asked-unknown", true).apply();
            new AlertDialog.Builder(activity)
                    .setTitle("还差一步")
                    .setMessage("第一次自动更新，需要允许「好多鱼」安装应用。打开后返回这里，就会继续安装。")
                    .setPositiveButton("去打开", (d, b) -> activity.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                            Uri.parse("package:" + activity.getPackageName()))))
                    .setNegativeButton("以后再说", (d, b) -> {
                        prefs(activity).edit().remove("pending").apply();
                        file.delete();
                    })
                    .show();
            return;
        }
        prefs(activity).edit().remove("pending").remove("asked-unknown").apply();
        try {
            PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(activity.getPackageName());
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED);
            int id = installer.createSession(params);
            try (PackageInstaller.Session session = installer.openSession(id)) {
                try (InputStream in = new FileInputStream(file); OutputStream out = session.openWrite("base.apk", 0, file.length())) {
                    copy(in, out, null);
                    session.fsync(out);
                }
                int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                PendingIntent done = PendingIntent.getBroadcast(activity, 31, new Intent(activity, Result.class), flags);
                session.commit(done.getIntentSender());
            }
        } catch (IOException | RuntimeException failed) {
            toast(activity, "安装没能开始，下次打开 App 会再提示");
            prefs(activity).edit().remove("checked").apply();
        } finally {
            file.delete();
        }
    }

    /** Receives the installer's answer; shows the system confirmation when Android asks for one. */
    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } else if (status != PackageInstaller.STATUS_SUCCESS) {
                toast(c, status == PackageInstaller.STATUS_FAILURE_ABORTED ? "已取消更新，下次打开 App 会再提示" : "更新没装上，下次打开 App 会再提示");
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("checked").apply();
            }
        }
    }

    /** "5.2.10" is newer than "5.2.9"; suffixes such as "-preview" are ignored. */
    static boolean newer(String candidate, String current) {
        int[] a = parts(candidate), b = parts(current);
        if (a.length == 0) return false;
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? a[i] : 0, y = i < b.length ? b[i] : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int[] parts(String version) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\d+(?:\\.\\d+)*").matcher(version == null ? "" : version.trim());
        if (!m.find()) return new int[0];
        String[] bits = m.group().split("\\.");
        int[] out = new int[bits.length];
        for (int i = 0; i < bits.length; i++) out[i] = Integer.parseInt(bits[i]);
        return out;
    }

    /** First few lines of the release notes, without Markdown marks. */
    static String notes(String body) {
        StringBuilder out = new StringBuilder();
        int lines = 0;
        for (String raw : (body == null ? "" : body).split("\r?\n")) {
            String line = raw.replaceFirst("^\\s*(#+|[-*])\\s*", "").replace("**", "").trim();
            if (line.isEmpty()) continue;
            if (lines == 4) { out.append("\n……"); break; }
            if (lines++ > 0) out.append('\n');
            out.append(line.length() > 80 ? line.substring(0, 80) + "…" : line);
        }
        return out.toString();
    }

    private static HttpURLConnection open(String url) throws IOException {
        HttpURLConnection http = (HttpURLConnection) new URL(url).openConnection();
        http.setConnectTimeout(15000);
        http.setReadTimeout(30000);
        http.setInstanceFollowRedirects(true);
        http.setRequestProperty("Accept", url.equals(LATEST) ? "application/vnd.github+json" : "*/*");
        http.setRequestProperty("User-Agent", "haoduoyu-android/" + BuildConfig.VERSION_NAME);
        if (http.getResponseCode() / 100 != 2) throw new IOException("HTTP " + http.getResponseCode());
        return http;
    }

    private static String text(String url) throws IOException {
        HttpURLConnection http = open(url);
        try (InputStream in = http.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out, null);
            return out.toString("UTF-8");
        } finally { http.disconnect(); }
    }

    private static String save(String url, File file) throws Exception {
        HttpURLConnection http = open(url);
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream in = http.getInputStream(); OutputStream out = new FileOutputStream(file)) {
            copy(in, out, digest);
        } finally { http.disconnect(); }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(java.util.Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    private static void copy(InputStream in, OutputStream out, MessageDigest digest) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        for (int n; (n = in.read(buffer)) > 0; ) {
            out.write(buffer, 0, n);
            if (digest != null) digest.update(buffer, 0, n);
        }
    }

    private static void toast(Context c, String text) { Toast.makeText(c, text, Toast.LENGTH_LONG).show(); }
}

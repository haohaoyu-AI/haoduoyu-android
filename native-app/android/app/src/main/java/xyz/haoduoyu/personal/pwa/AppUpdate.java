package xyz.haoduoyu.personal.pwa;

import android.app.*;
import android.content.*;
import android.content.pm.PackageInstaller;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.widget.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.net.HttpURLConnection;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import org.json.JSONArray;
import org.json.JSONObject;
import xyz.haoduoyu.personal.BuildConfig;
import xyz.haoduoyu.personal.R;
import static xyz.haoduoyu.personal.pwa.UpdateWorker.*;

public final class AppUpdate {
    static final String LATEST = "https://api.github.com/repos/haohaoyu-AI/haoduoyu-android/releases/latest";
    private static final long INTERVAL = 6L * 60 * 60 * 1000;
    private static final AtomicBoolean checking = new AtomicBoolean(), installing = new AtomicBoolean();
    private static WeakReference<Activity> foreground = new WeakReference<>(null);
    private static WeakReference<AlertDialog> dialog = new WeakReference<>(null);
    private static boolean loud;
    private static final SharedPreferences.OnSharedPreferenceChangeListener listener = (p, key) -> {
        Activity a = foreground.get();
        if (a != null && "state".equals(key)) remind(a);
    };

    private AppUpdate() { }

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("app-update", Context.MODE_PRIVATE); }

    static boolean eligible() {
        return "cloudPreview".equals(BuildConfig.BUILD_TYPE) && !"robolectric".equals(Build.FINGERPRINT);
    }

    static boolean recording(Activity a) {
        return LectureService.running() || (a instanceof PwaShellActivity && ((PwaShellActivity) a).recordingForUpdate());
    }

    private static boolean visible(Activity a) {
        return a != null && a == foreground.get() && !a.isFinishing() && !a.isDestroyed();
    }

    static void leaving(Activity a) {
        if (a != foreground.get()) return;
        prefs(a).unregisterOnSharedPreferenceChangeListener(listener);
        foreground.clear();
    }

    static void checkQuietly(Activity a) {
        if (!eligible()) return;
        foreground = new WeakReference<>(a);
        SharedPreferences p = prefs(a);
        p.registerOnSharedPreferenceChangeListener(listener);
        if (newer(p.getString("version", ""), BuildConfig.VERSION_NAME)) {
            String state = p.getString("state", "");
            if (READY.equals(state)) {
                if (p.getBoolean("permission", false)) {
                    p.edit().remove("permission").apply();
                    if (a.getPackageManager().canRequestPackageInstalls()) install(a);
                    else show(a);
                } else remind(a);
            } else if (!FAILED.equals(state)) {
                schedule(a, false, WAIT.equals(state) && wifi(a));
            }
        } else if (p.contains("version")) {
            String file = p.getString("file", "");
            p.edit().clear().apply();
            if (!file.isEmpty()) new Thread(() -> new File(file).delete(), "update-clean").start();
        }
        if (System.currentTimeMillis() - p.getLong("checked", 0) >= INTERVAL) check(a, false);
    }

    static void checkNow(Activity a) {
        if (!eligible() || !visible(a)) return;
        if (newer(prefs(a).getString("version", ""), BuildConfig.VERSION_NAME)) show(a);
        else check(a, true);
    }

    private static void check(Activity a, boolean manual) {
        loud |= manual;
        if (manual) toast(a, "正在检查更新…");
        if (!checking.compareAndSet(false, true)) return;
        Context app = a.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            try {
                UpdateTransfer client = new UpdateTransfer(url -> (HttpURLConnection) url.openConnection(),
                        new UpdateTransfer.Observer() {
                            public void guard() {}
                            public void progress(long bytes, long total, long speed) {}
                            public void verifying() {}
                        });
                JSONObject release = new JSONObject(client.text(LATEST));
                main.post(() -> {
                    boolean manualResult = loud;
                    loud = false;
                    checking.set(false);
                    try {
                        evaluateRelease(app, release, BuildConfig.VERSION_NAME, manualResult);
                        prefs(app).edit().putLong("checked", System.currentTimeMillis()).apply();
                    } catch (IOException bad) {
                        if (manualResult) toast(app, "新版信息不完整，请稍后再试");
                    }
                });
            } catch (Exception failed) {
                main.post(() -> {
                    checking.set(false);
                    if (loud) toast(app, "暂时查不到新版本，请稍后再试");
                    loud = false;
                });
            }
        }, "app-update-check").start();
    }

    static String base(String version) {
        return "https://github.com/haohaoyu-AI/haoduoyu-android/releases/download/v" + version + "/";
    }

    static void evaluateRelease(Context c, JSONObject release, String installed, boolean manual) throws IOException {
        String version = release.optString("tag_name").replaceFirst("^v", "");
        if (release.optBoolean("prerelease") || release.optBoolean("draft")
                || !version.matches("[0-9]{1,8}(\\.[0-9]{1,8}){2}") || !newer(version, installed)) {
            if (manual) toast(c, "已经是最新版 " + installed);
            return;
        }
        String name = "haoduoyu-android-" + version + ".apk";
        boolean apk = false, sums = false;
        long size = -1;
        JSONArray assets = release.optJSONArray("assets");
        for (int i = 0; assets != null && i < assets.length(); i++) {
            JSONObject asset = assets.optJSONObject(i);
            if (asset == null) continue;
            String n = asset.optString("name");
            if (!(base(version) + n).equals(asset.optString("browser_download_url"))) continue;
            if (name.equals(n)) { apk = true; size = asset.optLong("size", -1); }
            if ("SHA256SUMS.txt".equals(n)) sums = true;
        }
        if (!apk || !sums) throw new IOException("release");
        SharedPreferences p = prefs(c);
        synchronized (UpdateWorker.class) {
            if (newer(version, p.getString("version", ""))) {
                p.edit().clear().putString("version", version).putString("name", name)
                        .putString("notes", notes(release.optString("body"))).putLong("size", size)
                        .putLong("total", size).apply();
                schedule(c, false, true);
            }
        }
        Activity a = foreground.get();
        if (manual && visible(a)) show(a);
    }

    private static void remind(Activity a) {
        SharedPreferences p = prefs(a);
        if (!visible(a) || !READY.equals(p.getString("state", "")) || p.getBoolean("reminded", false)) return;
        if (recording(a)) {
            a.getWindow().getDecorView().postDelayed(() -> remind(a), 5000);
            return;
        }
        p.edit().putBoolean("reminded", true).apply();
        show(a);
    }

    static String amount(long bytes) {
        if (bytes < 1024) return bytes + " B";
        return String.format(Locale.ROOT, "%.1f %s", bytes < 1048576 ? bytes / 1024d : bytes / 1048576d,
                bytes < 1048576 ? "KiB" : "MiB");
    }

    static String detail(long bytes, long total, long speed) {
        if (total <= 0) return "已下载 " + amount(bytes);
        return (long) (100d * bytes / total) + "%   " + amount(bytes) + " / " + amount(total)
                + (speed < 0 ? "" : "   " + amount(speed) + "/s");
    }

    static AlertDialog show(Activity a) {
        AlertDialog existing = dialog.get();
        if (existing != null && existing.isShowing() && existing.getOwnerActivity() == a) return existing;
        SharedPreferences p = prefs(a);
        int pad = Math.round(22 * a.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        TextView state = new TextView(a), info = new TextView(a), notes = new TextView(a);
        state.setTextSize(17);
        state.setTextColor(0xff422f26);
        info.setTextColor(0xff604b40);
        notes.setTextColor(0xff604b40);
        notes.setPadding(0, pad / 2, 0, 0);
        ProgressBar bar = new ProgressBar(a, null, android.R.attr.progressBarStyleHorizontal);
        bar.setProgressTintList(ColorStateList.valueOf(a.getColor(R.color.pwa_accent)));
        box.addView(state);
        box.addView(bar, -1, pad);
        box.addView(info);
        box.addView(notes);
        AlertDialog d = new AlertDialog.Builder(a, android.R.style.Theme_Material_Light_Dialog_Alert)
                .setTitle("应用更新").setView(box).setNegativeButton("关闭", null)
                .setNeutralButton("再查新版", (ignored, which) -> check(a, true))
                .setPositiveButton("安装", null).create();
        d.setOwnerActivity(a);
        dialog = new WeakReference<>(d);
        d.show();
        GradientDrawable paper = new GradientDrawable();
        paper.setColor(a.getColor(R.color.pwa_nav));
        paper.setStroke(2, 0xff604b40);
        paper.setCornerRadius(pad);
        d.getWindow().setBackgroundDrawable(paper);
        Button action = d.getButton(AlertDialog.BUTTON_POSITIVE);
        action.setTextColor(a.getColor(R.color.pwa_accent));
        Runnable render = new Runnable() {
            @Override public void run() {
                if (!d.isShowing()) return;
                String status = p.getString("state", WAIT);
                boolean ready = READY.equals(status), failed = FAILED.equals(status);
                boolean manual = p.getBoolean("mobile", false);
                long total = p.getLong("total", -1), bytes = p.getLong("bytes", 0);
                long age = SystemClock.elapsedRealtime() - p.getLong("tick", 0);
                d.setTitle("有新版本 " + p.getString("version", ""));
                state.setText(ready && recording(a) ? "录音结束后可安装" : status);
                bar.setIndeterminate(total <= 0);
                if (total > 0) bar.setProgress((int) (100d * bytes / total));
                info.setText(detail(bytes, total, DOWN.equals(status) ? (age >= 0 && age < 2000 ? p.getLong("speed", 0) : 0) : -1));
                notes.setText(p.getString("notes", ""));
                action.setText(ready ? "安装" : failed || RETRY.equals(status) ? "重试" : "使用流量下载");
                action.setVisibility(ready || failed || RETRY.equals(status) || (!manual && WAIT.equals(status))
                        ? android.view.View.VISIBLE : android.view.View.GONE);
                action.setEnabled(!ready || (!recording(a) && !installing.get()));
                box.postDelayed(this, 400);
            }
        };
        d.setOnDismissListener(ignored -> box.removeCallbacks(render));
        action.setOnClickListener(v -> {
            String status = p.getString("state", "");
            if (READY.equals(status)) { d.dismiss(); install(a); }
            else if (WAIT.equals(status)) {
                String task = p.getString("task", "");
                new AlertDialog.Builder(a).setTitle("本次允许使用移动数据？")
                        .setMessage("仅用于下载这次更新，断线后也可能使用流量续传。")
                        .setPositiveButton("允许下载", (ignored, which) -> {
                            if (task.equals(p.getString("task", "")) && WAIT.equals(p.getString("state", "")))
                                schedule(a, true, true);
                        }).setNegativeButton("等 Wi-Fi", null).show();
            } else if (FAILED.equals(status) || RETRY.equals(status)) {
                p.edit().remove("failures").apply();
                schedule(a, false, true);
            }
        });
        render.run();
        return d;
    }

    private static void install(Activity a) {
        if (!visible(a) || recording(a)) return;
        SharedPreferences p = prefs(a);
        if (!a.getPackageManager().canRequestPackageInstalls()) {
            new AlertDialog.Builder(a).setTitle("还差一步")
                    .setMessage("允许「好多鱼」安装应用后，返回这里继续。")
                    .setPositiveButton("去打开", (d, b) -> {
                        p.edit().putBoolean("permission", true).apply();
                        a.startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + a.getPackageName())));
                    }).setNegativeButton("以后再说", null).show();
            return;
        }
        if (!installing.compareAndSet(false, true)) return;
        String task = p.getString("task", ""), sha = p.getString("sha", ""), version = p.getString("version", "");
        File file = new File(p.getString("file", ""));
        long size = p.getLong("total", 0);
        toast(a, "正在校验安装包…");
        new Thread(() -> {
            PackageInstaller installer = a.getPackageManager().getPackageInstaller();
            int id = -1;
            try {
                UpdateTransfer.verify(a, file, version, size, sha);
                PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
                params.setAppPackageName(a.getPackageName());
                if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
                id = installer.createSession(params);
                try (PackageInstaller.Session session = installer.openSession(id);
                     InputStream in = new FileInputStream(file);
                     OutputStream out = session.openWrite("base.apk", 0, size)) {
                    if (!sha.equals(UpdateTransfer.digest(in, out)) || file.length() != size)
                        throw new UpdateTransfer.Invalid("changed");
                    session.fsync(out);
                }
                int sessionId = id;
                a.runOnUiThread(() -> {
                    try (PackageInstaller.Session session = installer.openSession(sessionId)) {
                        if (!visible(a) || recording(a) || !task.equals(p.getString("task", ""))) {
                            session.abandon();
                            p.edit().remove("reminded").apply();
                            remind(a);
                            return;
                        }
                        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
                        PendingIntent done = PendingIntent.getBroadcast(a, sessionId, new Intent(a, Result.class), flags);
                        session.commit(done.getIntentSender());
                    } catch (Exception failed) {
                        abandon(installer, sessionId);
                        toast(a, "安装没能开始，请重试");
                    } finally { installing.set(false); }
                });
            } catch (Exception failed) {
                if (id >= 0) abandon(installer, id);
                a.runOnUiThread(() -> {
                    installing.set(false);
                    if (failed instanceof UpdateTransfer.Invalid && task.equals(p.getString("task", ""))) {
                        file.delete();
                        p.edit().putString("state", FAILED).apply();
                    }
                    if (visible(a)) { toast(a, "安装没能开始，请重试"); show(a); }
                });
            }
        }, "update-verify").start();
    }

    private static void abandon(PackageInstaller installer, int id) {
        try { installer.abandonSession(id); } catch (RuntimeException ignored) {}
    }

    public static final class Result extends BroadcastReceiver {
        @Override public void onReceive(Context c, Intent intent) {
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                Activity a = foreground.get();
                if (confirm != null && visible(a) && !recording(a)) a.startActivity(confirm);
                else {
                    abandon(c.getPackageManager().getPackageInstaller(), intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1));
                    prefs(c).edit().remove("reminded").apply();
                    if (a != null) remind(a);
                }
            } else if (status != PackageInstaller.STATUS_SUCCESS) toast(c, "未安装，可在检查更新里重试");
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

    private static void toast(Context c, String text) { Toast.makeText(c, text, Toast.LENGTH_LONG).show(); }
}

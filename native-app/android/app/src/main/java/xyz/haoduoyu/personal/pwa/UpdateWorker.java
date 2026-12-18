package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.*;
import android.os.SystemClock;
import androidx.work.*;
import java.io.*;
import java.net.HttpURLConnection;
import java.util.concurrent.TimeUnit;
import xyz.haoduoyu.personal.BuildConfig;

public final class UpdateWorker extends Worker implements UpdateTransfer.Observer {
    static final String WAIT = "等待 Wi-Fi", QUEUED = "等待网络", DOWN = "正在下载", VERIFY = "正在校验",
            READY = "校验通过，可以安装", FAILED = "下载或校验失败", RETRY = "下载中断，稍后自动重试";
    // Wake promptly while the process lives. WorkManager remains the durable fallback
    // after process death or reboot. Never bind a socket to a physical network.
    private static ConnectivityManager.NetworkCallback waiting;
    private static final Object FILE_LOCK = new Object();
    private final SharedPreferences p;
    private final ConnectivityManager cm;
    private final String task;
    private final boolean mobile;
    private final UpdateTransfer transfer = new UpdateTransfer(url -> (HttpURLConnection) url.openConnection(), this);
    private volatile boolean interrupted;
    private long nextCheck;

    public UpdateWorker(Context context, WorkerParameters parameters) {
        super(context, parameters);
        p = AppUpdate.prefs(context);
        cm = context.getSystemService(ConnectivityManager.class);
        task = getInputData().getString("task");
        mobile = getInputData().getBoolean("mobile", false);
    }

    static boolean wifi(NetworkCapabilities caps) {
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR);
    }

    static boolean wifi(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        return cm != null && wifi(cm.getNetworkCapabilities(cm.getActiveNetwork()));
    }

    private static synchronized void watchWifi(Context context) {
        if (waiting != null) return;
        Context app = context.getApplicationContext();
        ConnectivityManager manager = app.getSystemService(ConnectivityManager.class);
        if (manager == null) return;
        waiting = new ConnectivityManager.NetworkCallback() {
            @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
                if (!wifi(caps)) return;
                synchronized (UpdateWorker.class) {
                    if (waiting != this) return;
                    waiting = null;
                    manager.unregisterNetworkCallback(this);
                    SharedPreferences prefs = AppUpdate.prefs(app);
                    if (WAIT.equals(prefs.getString("state", "")) && wifi(app)) {
                        prefs.edit().putString("state", QUEUED).apply();
                        enqueue(app, prefs, true);
                    }
                }
            }
        };
        try { manager.registerDefaultNetworkCallback(waiting); }
        catch (RuntimeException unavailable) { waiting = null; }
    }

    static synchronized void schedule(Context c, boolean mobile, boolean replace) {
        SharedPreferences p = AppUpdate.prefs(c);
        if (replace) {
            p.edit().putString("task", java.util.UUID.randomUUID().toString())
                    .putBoolean("mobile", mobile).putLong("speed", 0)
                    .putString("state", mobile || wifi(c) ? QUEUED : WAIT).apply();
        }
        if (WAIT.equals(p.getString("state", ""))) watchWifi(c);
        enqueue(c, p, replace);
    }

    private static void enqueue(Context c, SharedPreferences p, boolean replace) {
        Data input = new Data.Builder().putString("task", p.getString("task", ""))
                .putBoolean("mobile", p.getBoolean("mobile", false)).build();
        OneTimeWorkRequest work = new OneTimeWorkRequest.Builder(UpdateWorker.class)
                .setInputData(input)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS).build();
        WorkManager.getInstance(c).enqueueUniqueWork("apk-update",
                replace ? ExistingWorkPolicy.REPLACE : ExistingWorkPolicy.KEEP, work);
    }

    private boolean current() { return task != null && task.equals(p.getString("task", "")); }

    private void publish(SharedPreferences.Editor edit, String state) {
        synchronized (UpdateWorker.class) {
            if (current() && !isStopped()) edit.putString("state", state).apply();
        }
    }

    @Override public void progress(long bytes, long total, long speed) {
        publish(p.edit().putLong("bytes", bytes).putLong("total", total).putLong("speed", speed)
                .putLong("tick", SystemClock.elapsedRealtime()), DOWN);
    }
    @Override public void verifying() { publish(p.edit(), VERIFY); }

    @Override public void guard() throws IOException {
        if (interrupted || isStopped() || !current()) throw new InterruptedIOException();
        long now = SystemClock.elapsedRealtime();
        if (!mobile && now >= nextCheck) {
            if (!wifi(getApplicationContext())) throw new InterruptedIOException();
            nextCheck = now + 200;
        }
    }

    private final ConnectivityManager.NetworkCallback callback = new ConnectivityManager.NetworkCallback() {
        @Override public void onCapabilitiesChanged(Network n, NetworkCapabilities caps) {
            if (!mobile && !wifi(caps)) stopReading();
        }
        @Override public void onLost(Network n) { stopReading(); }
    };

    private void stopReading() {
        interrupted = true;
        transfer.cancel();
    }

    @Override public void onStopped() {
        interrupted = true;
        new Thread(transfer::cancel, "update-disconnect").start();
        synchronized (UpdateWorker.class) {
            if (current() && (DOWN.equals(p.getString("state", "")) || VERIFY.equals(p.getString("state", "")))) {
                p.edit().putString("state", mobile ? QUEUED : WAIT).putLong("speed", 0)
                        .putLong("bytes", transfer.savedBytes(p.getLong("bytes", 0))).apply();
                if (!mobile) watchWifi(getApplicationContext());
            }
        }
    }

    @Override public Result doWork() {
        synchronized (FILE_LOCK) {
            Context c = getApplicationContext();
            String version = p.getString("version", "");
            if (!current() || !AppUpdate.newer(version, BuildConfig.VERSION_NAME)
                    || READY.equals(p.getString("state", ""))) return Result.success();
            boolean watching = false;
            try {
                guard();
                cm.registerDefaultNetworkCallback(callback);
                watching = true;
                String name = p.getString("name", "");
                String base = AppUpdate.base(version);
                String sha = UpdateTransfer.checksum(transfer.text(base + "SHA256SUMS.txt"), name);
                long size = p.getLong("size", -1);
                File file = transfer.fetch(c, base + name, version, size, sha);
                publish(p.edit().putString("sha", sha).putString("file", file.getPath())
                        .putLong("bytes", file.length()).putLong("total", file.length()), READY);
                return Result.success();
            } catch (Exception error) {
                if (!current()) return Result.success();
                if (!mobile && (interrupted || !wifi(c))) {
                    publish(p.edit().putLong("bytes", transfer.savedBytes(p.getLong("bytes", 0))), WAIT);
                    watchWifi(c);
                    return Result.retry();
                }
                int failures = p.getInt("failures", 0) + 1;
                boolean retry = failures <= 3 && !(error instanceof UpdateTransfer.Invalid);
                publish(p.edit().putInt("failures", failures), retry ? RETRY : FAILED);
                return retry ? Result.retry() : Result.failure();
            } finally {
                if (watching) cm.unregisterNetworkCallback(callback);
            }
        }
    }
}

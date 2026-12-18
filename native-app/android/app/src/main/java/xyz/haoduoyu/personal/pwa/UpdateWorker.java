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

    static synchronized void schedule(Context c, boolean mobile, boolean replace) {
        SharedPreferences p = AppUpdate.prefs(c);
        if (replace) {
            p.edit().putString("task", java.util.UUID.randomUUID().toString())
                    .putBoolean("mobile", mobile).putLong("speed", 0)
                    .putString("state", mobile || wifi(c) ? QUEUED : WAIT).apply();
        }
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
        stopReading();
        synchronized (UpdateWorker.class) {
            if (current() && DOWN.equals(p.getString("state", "")))
                p.edit().putString("state", mobile ? QUEUED : WAIT).putLong("speed", 0).apply();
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
                    publish(p.edit(), WAIT);
                    return Result.retry();
                }
                int failures = p.getInt("failures", 0) + 1;
                boolean retry = failures <= 3;
                publish(p.edit().putInt("failures", failures), retry ? RETRY : FAILED);
                return retry ? Result.retry() : Result.failure();
            } finally {
                if (watching) cm.unregisterNetworkCallback(callback);
            }
        }
    }
}

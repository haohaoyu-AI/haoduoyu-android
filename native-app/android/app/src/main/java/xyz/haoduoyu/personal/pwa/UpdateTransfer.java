package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A partial file belongs to one digest. Only a verified, closed file becomes installable. */
final class UpdateTransfer {
    interface Source { HttpURLConnection connect(URL url) throws IOException; }
    interface Observer {
        void guard() throws IOException;
        void progress(long bytes, long total, long speed);
        void verifying();
    }
    static final class Invalid extends IOException {
        Invalid(String reason) { super(reason); }
    }

    private final Source source;
    private final Observer observer;
    private volatile HttpURLConnection active;
    private volatile File partial;

    long savedBytes(long previous) {
        File file = partial;
        return file == null ? previous : file.length();
    }

    UpdateTransfer(Source source, Observer observer) {
        this.source = source;
        this.observer = observer;
    }

    void cancel() {
        HttpURLConnection h = active;
        if (h != null) h.disconnect();
    }

    static boolean trusted(URL url) {
        String host = url.getHost();
        return "https".equals(url.getProtocol()) && url.getUserInfo() == null && url.getPort() == -1
                && ("github.com".equals(host) || "api.github.com".equals(host)
                || "release-assets.githubusercontent.com".equals(host) || "objects.githubusercontent.com".equals(host));
    }

    private HttpURLConnection open(String address, long offset, String tag) throws IOException {
        URL url = new URL(address);
        for (int i = 0; i < 5 && trusted(url); i++) {
            observer.guard();
            HttpURLConnection h = source.connect(url);
            active = h;
            h.setConnectTimeout(15000);
            h.setReadTimeout(30000);
            h.setInstanceFollowRedirects(false);
            h.setRequestProperty("Accept-Encoding", "identity");
            h.setRequestProperty("User-Agent", "haoduoyu-android/" + xyz.haoduoyu.personal.BuildConfig.VERSION_NAME);
            if (offset > 0) {
                h.setRequestProperty("Range", "bytes=" + offset + "-");
                h.setRequestProperty("If-Range", tag);
            }
            try {
                observer.guard();
                int code = h.getResponseCode();
                if (code == 200 || code == 206 || code == 416) return h;
                String location = h.getHeaderField("Location");
                if (code / 100 != 3 || location == null) throw new IOException("HTTP " + code);
                url = new URL(url, location);
            } catch (IOException error) {
                h.disconnect();
                throw error;
            }
            h.disconnect();
        }
        throw new Invalid("redirect");
    }

    String text(String url) throws IOException {
        HttpURLConnection h = open(url, 0, "");
        try (InputStream in = h.getInputStream()) {
            if (h.getResponseCode() != 200) throw new IOException("metadata");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            for (int n; (n = in.read(buf)) != -1;) {
                observer.guard();
                if (out.size() + n > 1024 * 1024) throw new IOException("metadata size");
                out.write(buf, 0, n);
            }
            return out.toString("UTF-8");
        } finally { h.disconnect(); }
    }

    static String checksum(String sums, String name) throws IOException {
        for (String line : sums.split("\n")) {
            String[] pair = line.trim().split("\\s+\\*?");
            if (pair.length == 2 && pair[1].equals(name) && pair[0].matches("[0-9a-fA-F]{64}"))
                return pair[0].toLowerCase(Locale.ROOT);
        }
        throw new Invalid("checksum");
    }

    static long rangeTotal(String range, long start, long length, long expected) {
        Matcher m = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)").matcher(range == null ? "" : range);
        if (!m.matches()) return -1;
        try {
            long total = Long.parseLong(m.group(3));
            return Long.parseLong(m.group(1)) == start && Long.parseLong(m.group(2)) == total - 1
                    && total > start && (expected <= 0 || total == expected)
                    && (length < 0 || length == total - start) ? total : -1;
        } catch (NumberFormatException bad) { return -1; }
    }

    long download(String url, File part, File validator, long size) throws IOException {
        String tag = validator.isFile() ? new String(Files.readAllBytes(validator.toPath()), "UTF-8") : "";
        long count = tag.matches("\"[^\"]+\"") ? part.length() : 0;
        if (size > 0 && count >= size) count = 0;
        for (;;) {
            HttpURLConnection h = open(url, count, tag);
            try {
                String etag = h.getHeaderField("ETag");
                long length = h.getContentLengthLong();
                long total = size;
                if (h.getResponseCode() == 200) {
                    count = 0;
                    if (size > 0 && length >= 0 && size != length) throw new Invalid("size");
                    if (size <= 0) total = length;
                } else {
                    total = rangeTotal(h.getHeaderField("Content-Range"), count, length, size);
                    if (count == 0) throw new Invalid("unexpected partial");
                    if (h.getResponseCode() != 206 || total < 0 || !tag.equals(etag)) {
                        count = 0;
                        Files.deleteIfExists(validator.toPath());
                        continue;
                    }
                }
                try (FileOutputStream out = new FileOutputStream(part, count > 0);
                     InputStream in = h.getInputStream()) {
                    Files.write(validator.toPath(), (etag == null ? "" : etag).getBytes("UTF-8"));
                    observer.progress(count, total, 0);
                    byte[] buf = new byte[65536];
                    long tick = SystemClock.elapsedRealtime(), prior = count;
                    for (;;) {
                        observer.guard();
                        int n = in.read(buf);
                        if (n == -1) break;
                        observer.guard();
                        count += n;
                        if (total > 0 && count > total) throw new Invalid("overflow");
                        out.write(buf, 0, n);
                        long now = SystemClock.elapsedRealtime();
                        if (now - tick >= 500) {
                            observer.progress(count, total, (count - prior) * 1000 / (now - tick));
                            tick = now;
                            prior = count;
                        }
                    }
                    if (total > 0 && count != total) throw new EOFException();
                    out.getFD().sync();
                    observer.progress(count, total, 0);
                    return count;
                }
            } finally { h.disconnect(); }
        }
    }

    File fetch(Context context, String url, String version, long size, String sha) throws Exception {
        File dir = new File(context.getNoBackupFilesDir(), "updates");
        Files.createDirectories(dir.toPath());
        File part = new File(dir, sha + ".part.apk"), validator = new File(dir, sha + ".etag");
        partial = part;
        File ready = new File(dir, sha + ".apk");
        File[] old = dir.listFiles();
        if (old != null) for (File file : old) if (!file.getName().startsWith(sha + ".")) file.delete();
        try {
            if (ready.isFile()) {
                observer.verifying();
                verify(context, ready, version, size, sha);
                return ready;
            }
            long actual = size > 0 && part.length() == size ? size : download(url, part, validator, size);
            observer.verifying();
            verify(context, part, version, actual, sha);
            Files.move(part.toPath(), ready.toPath(), StandardCopyOption.ATOMIC_MOVE);
            validator.delete();
            return ready;
        } catch (Invalid bad) {
            part.delete();
            validator.delete();
            ready.delete();
            throw bad;
        }
    }

    static String digest(InputStream in, OutputStream copy) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        for (int n; (n = in.read(buffer)) != -1;) {
            digest.update(buffer, 0, n);
            if (copy != null) copy.write(buffer, 0, n);
        }
        StringBuilder hex = new StringBuilder();
        for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b));
        return hex.toString();
    }

    @SuppressWarnings("deprecation")
    static void verify(Context c, File file, String version, long size, String sha) throws Exception {
        if (!file.isFile() || file.length() == 0 || (size > 0 && file.length() != size)) throw new Invalid("length");
        try (InputStream in = new FileInputStream(file)) {
            if (!sha.equals(digest(in, null))) throw new Invalid("digest");
        }
        PackageManager pm = c.getPackageManager();
        PackageInfo current = pm.getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNATURES);
        PackageInfo apk = pm.getPackageArchiveInfo(file.getPath(), PackageManager.GET_SIGNATURES);
        if (apk == null || !current.packageName.equals(apk.packageName) || !version.equals(apk.versionName)
                || !AppUpdate.newer(version, current.versionName) || apk.versionCode <= current.versionCode
                || current.signatures == null || current.signatures.length == 0
                || !Arrays.equals(current.signatures, apk.signatures)) throw new Invalid("identity");
    }
}

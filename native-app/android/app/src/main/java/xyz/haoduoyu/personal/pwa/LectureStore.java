package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.util.AtomicFile;
import java.io.*;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.*;
import org.json.*;

/** Private, non-expiring journal. All writers re-read under one process lock. No credentials on disk. */
final class LectureStore {
    static final long LIMIT = 10800000L, MIN_SPACE = 100L * 1024 * 1024;
    static final int FILES = 64;
    private static final Object LOCK = new Object();
    final Context app;
    final File root;
    final SharedPreferences session;

    LectureStore(Context context) {
        app = context.getApplicationContext();
        root = new File(app.getNoBackupFilesDir(), "lectures");
        session = app.getSharedPreferences("lecture-identity", Context.MODE_PRIVATE);
    }

    String origin() { return SyntheticBackend.from(app, null) == null ? LiveSite.ORIGIN : SyntheticBackend.LOOPBACK; }

    String owner() { return session.getString("owner", ""); }

    boolean bind(String account, String scope, boolean offline) {
        if (account.isEmpty() || !valid(scope)) return false;
        String owner = origin() + "/" + account + "/" + scope;
        if (offline) return owner.equals(owner());
        return session.edit().putString("owner", owner).commit();
    }

    boolean owns(JSONObject row) {
        return row != null && owner().equals(row.optString("owner")) && owner().startsWith(origin() + "/");
    }

    static boolean valid(String id) {
        return id.matches("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}");
    }

    private File dir(String id) {
        if (!valid(id)) throw new IllegalArgumentException();
        return new File(root, id);
    }
    File audio(String id, int seq) { return new File(dir(id), seq + ".m4a"); }
    File packets(String id, int seq) { return new File(dir(id), seq + ".aac-packets"); }
    File tail(String id) { return new File(dir(id), "current.tmp"); }
    private AtomicFile journal(String id) { return new AtomicFile(new File(dir(id), "state.json")); }

    static JSONObject obj(Object... fields) {
        JSONObject row = new JSONObject();
        try {
            for (int i = 0; i < fields.length; i += 2) row.put((String) fields[i], fields[i + 1]);
        } catch (JSONException bad) { throw new IllegalArgumentException(bad); }
        return row;
    }

    JSONObject read(String id) {
        synchronized (LOCK) {
            try { return new JSONObject(new String(journal(id).readFully(), java.nio.charset.StandardCharsets.UTF_8)); }
            catch (IOException | JSONException missing) { return null; }
        }
    }

    private void write(JSONObject row) throws IOException {
        AtomicFile f = journal(row.optString("id"));
        FileOutputStream stream = f.startWrite();
        try {
            stream.write(row.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            stream.getFD().sync();
            f.finishWrite(stream);
        } catch (IOException e) { f.failWrite(stream); throw e; }
    }

    JSONObject update(String id, Object... fields) throws IOException {
        synchronized (LOCK) {
            JSONObject row = read(id);
            if (row == null) throw new IOException("录音记录无法读取");
            try {
                for (int i = 0; i < fields.length; i += 2) row.put((String) fields[i], fields[i + 1]);
            } catch (JSONException bad) { throw new IOException(bad); }
            write(row);
            return row;
        }
    }

    List<JSONObject> mine() {
        synchronized (LOCK) {
            List<JSONObject> rows = new ArrayList<>();
            String[] ids = root.list();
            if (ids != null) for (String id : ids) {
                if (!valid(id)) continue;
                JSONObject row = read(id);
                if (owns(row)) rows.add(row);
            }
            return rows;
        }
    }

    JSONObject current() {
        for (JSONObject row : mine()) if (!row.optBoolean("ended")) return row;
        return null;
    }

    void create(String id, String title) throws IOException {
        synchronized (LOCK) {
            if (current() != null || owner().isEmpty() || !dir(id).mkdirs()) throw new IOException("请先结束正在录的课");
            long now = System.currentTimeMillis();
            write(obj("id", id, "mode", "pick", "title", title, "owner", owner(), "started_at", now,
                    "business_day", Instant.ofEpochMilli(now).atOffset(ZoneOffset.ofHours(8)).toLocalDate().toString(),
                    "files", new JSONArray(), "saved", 0));
        }
    }

    // Only a completed take can be classified. Persist the choice before any network work.
    boolean choose(String id, String mode) throws IOException {
        synchronized (LOCK) {
            JSONObject row = read(id);
            if (!owns(row) || !row.optBoolean("ended") || !pending(row) || row.optLong("saved") <= 0) return false;
            int count = row.optJSONArray("files").length();
            if (!("long".equals(mode) || ("diary".equals(mode) && count <= 24)
                    || ("note".equals(mode) && count == 1 && row.optLong("saved") <= 600000))) return false;
            update(id, "mode", mode);
            return true;
        }
    }

    static boolean pending(JSONObject row) {
        return "pick".equals(row.optString("mode"));
    }

    static String sha(File file) throws IOException {
        try (FileInputStream in = new FileInputStream(file)) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[32768];
            int n;
            while ((n = in.read(buffer)) != -1) digest.update(buffer, 0, n);
            StringBuilder result = new StringBuilder();
            for (byte b : digest.digest()) result.append(String.format(Locale.ROOT, "%02x", b & 255));
            return result.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    static long playable(File file) {
        MediaExtractor ex = new MediaExtractor();
        try {
            ex.setDataSource(file.getPath());
            if (ex.getTrackCount() != 1) return 0;
            MediaFormat format = ex.getTrackFormat(0);
            ex.selectTrack(0);
            if (!"audio/mp4a-latm".equals(format.getString(MediaFormat.KEY_MIME)) || ex.getSampleTime() < 0) return 0;
            return format.getLong(MediaFormat.KEY_DURATION) / 1000;
        } catch (RuntimeException | IOException damaged) { return 0; }
        finally { ex.release(); }
    }

    // Rename before publishing. Recovery accepts either side of a crash between rename and journal commit.
    void seal(String id, long duration) throws IOException {
        JSONObject row = read(id);
        JSONArray files = row.optJSONArray("files");
        int seq = files.length() + 1;
        long saved = row.optLong("saved");
        File target = audio(id, seq), source = target.exists() ? target : tail(id);
        long playable = playable(source);
        if (playable <= 0 || seq > FILES) throw new IOException("最后几秒没有录好，请继续录音");
        duration = Math.min(Math.min(300000L, LIMIT - saved), duration > 0 ? duration : playable);
        if (duration <= 0) throw new IOException("已到录音上限");
        try (RandomAccessFile fd = new RandomAccessFile(source, "rw")) { fd.getFD().sync(); }
        String hash = sha(source);
        if (!source.equals(target) && !source.renameTo(target)) throw new IOException("未能保存录音，请检查空间");
        files.put(obj("start", saved, "duration", duration, "sha", hash, "size", target.length()));
        update(id, "files", files, "saved", saved + duration);
        packets(id, seq).delete();
        if (!pending(read(id))) LectureUpload.enqueue(app, id, 0);
    }

    void recover(String id) throws IOException {
        JSONObject row = read(id);
        if (row == null || row.optBoolean("ended")) return;
        int next = row.optJSONArray("files").length() + 1;
        if (!audio(id, next).exists() && packets(id, next).exists() && playable(tail(id)) <= 0)
            LectureTail.rebuild(packets(id, next), tail(id));
        if (audio(id, next).exists() || tail(id).exists()) {
            if (!audio(id, next).exists() && playable(tail(id)) <= 0) {
                // Preserve the damaged tail until deletion or a verified archive.
                if (!tail(id).renameTo(new File(dir(id), "interrupted-" + System.nanoTime())))
                    throw new IOException("无法保存中断的录音");
                update(id, "tip", "录音曾中断，末尾可能缺几分钟。可继续或结束。");
            } else seal(id, 0);
        }
        row = read(id);
        if (row.optBoolean("finishing") || full(row)) end(id);
        else if (row.optString("tip").isEmpty()) update(id, "tip", "上次中断，已保留录音。请点继续或结束。");
    }

    static boolean full(JSONObject row) {
        return row.optLong("saved") >= LIMIT || row.optJSONArray("files").length() >= FILES;
    }

    void end(String id) throws IOException {
        JSONObject row = update(id, "ended", true, "finishing", false, "tip", "");
        if (row.optLong("saved") == 0) update(id, "error", "未能录到声音，可删除后重新录");
        if (!pending(read(id))) LectureUpload.enqueue(app, id, 0);
    }

    boolean requestRetry(String id) throws IOException {
        synchronized (LOCK) {
            JSONObject row = read(id);
            if (!owns(row) || !row.optBoolean("ended") || pending(row) || row.optBoolean("retry")
                    || (!row.optBoolean("site") && row.optString("error").isEmpty())) return false;
            update(id, "retry", true, "blocked", false, "error", "", "next", 0);
            return true;
        }
    }

    void requestDelete(String id, int version) throws IOException {
        synchronized (LOCK) {
            JSONObject row = read(id);
            if (!owns(row) || !row.optBoolean("ended")) return;
            if (!row.optBoolean("attempted")) { clear(id); return; }
            update(id, "deleting", true, "blocked", false, "deleteVersion", version, "error", "", "next", 0, "retry", false);
        }
        LectureUpload.enqueue(app, id, 0);
    }

    void clear(String id) throws IOException {
        synchronized (LOCK) {
            File[] files = dir(id).listFiles();
            if (files != null) for (File f : files)
                if (!f.getName().startsWith("state.json") && !f.delete()) throw new IOException("清理未完成");
            journal(id).delete();
            dir(id).delete();
        }
    }
}

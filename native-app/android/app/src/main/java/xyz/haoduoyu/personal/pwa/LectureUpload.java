package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.webkit.CookieManager;
import androidx.work.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import org.json.*;
import static xyz.haoduoyu.personal.pwa.LectureStore.obj;

/** A single sender across all lectures. Jobs are replayable; no cookie, CSRF token or audio in WorkData. */
public final class LectureUpload extends Worker {
    private static final Object SENDER = new Object();
    // A delayed retry and a foreground send may share an id. Never let them race.
    private static final java.util.Set<String> ACTIVE = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static final int PART = 65536;
    private final LectureStore store;
    private final String id, path;
    private boolean acceptsDraft;
    private String cookie, csrf, origin, recordingScope;
    private boolean deleting;
    private long retrySeconds;
    private static final class Rejected extends IOException {
        final String code;
        final int status;
        Rejected(String code, int status) { this.code = code; this.status = status; }
    }

    public LectureUpload(Context context, WorkerParameters params) {
        super(context, params);
        store = new LectureStore(context);
        id = params.getInputData().getString("id");
        path = "/recordings/" + id;
    }

    static void enqueue(Context context, String id, long delay) {
        OneTimeWorkRequest task = new OneTimeWorkRequest.Builder(LectureUpload.class)
                .setInputData(new Data.Builder().putString("id", id).build())
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delay, TimeUnit.SECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork((delay > 0 ? "lecture-later-" : "lecture-") + id,
                delay > 0 ? ExistingWorkPolicy.REPLACE : ExistingWorkPolicy.APPEND_OR_REPLACE, task);
    }

    @Override public Result doWork() {
        if (id == null || !LectureStore.valid(id)) return Result.failure();
        if (!ACTIVE.add(id)) return Result.retry();
        try {
            try {
                JSONObject row = store.read(id);
                if (!store.owns(row) || LectureStore.pending(row) || row.optBoolean("blocked") || isStopped()) return Result.success();
                deleting = row.optBoolean("deleting");
                if (!deleting && row.optLong("saved") == 0) return Result.success();
                long due = row.optLong("next") - System.currentTimeMillis();
                if (due > 1000 && !row.optBoolean("retry")) {
                    // A reconnect, page bind or a second seal can enqueue another sender.
                    // Keep the original retry date even if the process died before scheduling it.
                    enqueue(store.app, id, (due + 999) / 1000);
                    return Result.success();
                }
                // Register the draft before waiting for another take's audio transfer.
                // Do not hold a worker thread waiting for audio after the text is accepted.
                if (!deleting && !row.optBoolean("created") && "long".equals(row.optString("mode"))
                        && row.optBoolean("ended") && !row.optString("captionDraft").isEmpty()) {
                    authorize();
                    register();
                    enqueue(store.app, id, 0);
                    return Result.success();
                }
                synchronized (SENDER) {
                    current();
                    authorize();
                    sync();
                }
            } catch (Rejected e) {
                if ("CANCELED".equals(e.code)) return Result.success();
                if (e.status == 401 || e.status == 403 || e.status == 404)
                    return problem("请用原账号打开录音库后再试", false, e.status == 401);
                if ("VERSION_CONFLICT".equals(e.code)) {
                    try { store.update(id, "deleting", false); }
                    catch (IOException ignored) { return Result.retry(); }
                    return problem("网站录音已更新，请核对后重新删除", false);
                }
                if ("AUDIO_INCOMPLETE".equals(e.code)) {
                    try { store.update(id, "part", 0); } catch (IOException ignored) { return Result.retry(); }
                }
                if ("AUDIO_CACHE_FULL".equals(e.code)) return problem("网站空间不足，稍后自动补传", true);
                if (e.status == 408 || e.status == 429 || e.status >= 500 || "SEGMENT_BUSY".equals(e.code) || "AUDIO_INCOMPLETE".equals(e.code))
                    return problem("网站暂时忙，稍后自动补传", true);
                return problem("网站未接收，请保留手机原声并重试", false);
            } catch (IOException | JSONException | RuntimeException error) {
                return problem("上传未完成，稍后自动重试", true);
            }
            return Result.success();
        } finally { ACTIVE.remove(id); }
    }

    private Result problem(String message, boolean again) {
        return problem(message, again, false);
    }

    private Result problem(String message, boolean again, boolean needsLogin) {
        try {
            JSONObject row = store.read(id);
            if (row == null || deleting != row.optBoolean("deleting")) return Result.success();
            int attempt = Math.min(7, row.optInt("attempt") + 1);
            long seconds = Math.max(retrySeconds, 15L << attempt);
            store.update(id, "error", message, "attempt", attempt, "retry", false, "blocked", !again && !needsLogin,
                    "next", again ? System.currentTimeMillis() + seconds * 1000 : 0);
            if (again) enqueue(store.app, id, seconds);
            return Result.success();
        } catch (IOException failure) { return Result.retry(); }
    }

    private JSONObject current() throws Rejected {
        JSONObject row = store.read(id);
        if (isStopped() || !store.owns(row) || row.optBoolean("deleting") != deleting)
            throw new Rejected("CANCELED", 0);
        return row;
    }

    private void authorize() throws IOException, JSONException {
        origin = store.origin();
        cookie = CookieManager.getInstance().getCookie(origin + "/api/v1/recordings");
        JSONObject me = call("GET", "/auth/me", null);
        recordingScope = me.optString("recordingScope");
        if (!me.optBoolean("login") || !recordingScope.matches("[0-9a-f]{64}"))
            throw new Rejected("ACCOUNT", 403);
        JSONObject cap = call("GET", "/recordings/enabled", null).optJSONObject("lecture");
        if (cap == null || cap.optLong("max_ms") != LectureStore.LIMIT ||
                cap.optBoolean("public") != me.optBoolean("publicBusiness") ||
                !(origin + "/" + me.optString("id") + "/" + recordingScope + "/" + cap.optString("scope")).equals(current().optString("owner")))
            throw new Rejected("ACCOUNT", 403);
        acceptsDraft = !me.optBoolean("publicBusiness") && cap.optBoolean("caption_draft");
        csrf = me.optBoolean("publicBusiness") ? "" : me.getString("csrfToken");
    }

    static void attachDraft(JSONObject create, JSONObject row, boolean accepted) throws JSONException {
        String draft = row.optString("captionDraft");
        if (accepted && "long".equals(row.optString("mode")) && row.optBoolean("ended") && !draft.isEmpty())
            create.put("caption_draft", draft);
    }

    private void register() throws IOException, JSONException {
        JSONObject row = current();
        String mode = row.optString("mode", "long");
        if (!row.optBoolean("created")) {
            // A committed create may have lost its reply. Reconcile the same UUID
            // before sending again, and never append to an unrelated or deleted row.
            JSONObject created = null;
            if (row.optBoolean("attempted")) {
                try { created = call("GET", path, null); }
                catch (Rejected missing) {
                    if (missing.status != 404 || !"NOT_FOUND".equals(missing.code)) throw missing;
                }
            }
            if (created == null) {
                if (!deleting) store.update(id, "attempted", true);
                JSONObject create = obj("id", id, "source", "app", "mode", mode,
                        "native_lecture", "long".equals(mode), "title", row.optString("title"), "duration_ms", 0,
                        "started_at", row.getLong("started_at"));
                attachDraft(create, row, acceptsDraft && !deleting);
                created = call("POST", "/recordings", create);
            }
            if (!id.equals(created.optString("id")) || created.getLong("started_at") != row.getLong("started_at"))
                throw new Rejected("CONFLICT", 409);
            // A deleted Android recording has a minimal receipt without source or mode.
            if (deleting && created.optLong("deleted_at") > 0) { store.clear(id); return; }
            if (!"app".equals(created.optString("source")) || !mode.equals(created.optString("mode"))
                    || !created.isNull("deleted_at")) throw new Rejected("CONFLICT", 409);
            row = store.update(id, "created", true, "version", created.optInt("version", 1));
        }
    }

    private void sync() throws IOException, JSONException {
        register();
        JSONObject row = store.read(id);
        if (row == null && deleting) return;
        row = current();
        String mode = row.optString("mode", "long");
        if (deleting) {
            JSONObject remote = call("GET", path, null);
            if (remote.isNull("deleted_at")) {
                int version = row.optInt("deleteVersion");
                if (version == 0) version = row.optInt("version", 1);
                if (version != remote.getInt("version")) {
                    store.update(id, "version", remote.getInt("version"), "title", remote.optString("title"));
                    throw new Rejected("VERSION_CONFLICT", 409);
                }
                remote = call("DELETE", path, obj("version", version));
            }
            if (id.equals(remote.optString("id")) && remote.optLong("deleted_at") > 0) store.clear(id);
            else throw new IOException();
            return;
        }
        row = current();
        while (row.optInt("sent") < row.getJSONArray("files").length()) {
            int seq = row.optInt("sent") + 1;
            JSONObject meta = row.getJSONArray("files").getJSONObject(seq - 1);
            send(seq, meta, row.optInt("part"));
            row = store.update(id, "sent", seq, "part", 0, "attempt", 0, "next", 0, "error", "",
                    "uploaded", meta.getLong("start") + meta.getLong("duration"));
        }
        if (!row.optBoolean("ended")) return;
        JSONObject remote;
        if (row.optBoolean("site")) {
            remote = call("GET", path, null);
            if (!id.equals(remote.optString("id")) || remote.optLong("started_at") != row.optLong("started_at"))
                throw new Rejected("CONFLICT", 409);
            if (!remote.isNull("deleted_at")) {
                store.update(id, "site", false, "error", "网站已删除，请在最近删除找回或确认删除手机原声");
                return;
            }
            // Notes stay in the site's short-lived buffer and never move to Drive.
            if ("note".equals(mode) && "buffer".equals(remote.optString("audio_store"))
                    && remote.optInt("segment_count") == 1 && remote.optLong("duration_ms") == row.optLong("saved")
                    && remote.optLong("audio_bytes") == store.audio(id, 1).length()) {
                if (!current().optBoolean("deleting")) store.clear(id);
                return;
            }
            if ("done".equals(remote.optString("drive_state")) && "drive".equals(remote.optString("audio_store"))
                    && !remote.optString("drive_path").isEmpty() && id.equals(remote.optString("id"))
                    && remote.optInt("segment_count") == row.optInt("sent")
                    && remote.optLong("duration_ms") == row.optLong("saved")) {
                if (!current().optBoolean("deleting")) store.clear(id);
                return;
            }
            store.update(id, "version", remote.optInt("version", 1), "title", remote.optString("title"));
            if ("failed".equals(remote.optString("status")) && remote.isNull("confirmation") &&
                    (row.optBoolean("retry") || remote.optString("error").contains("免费"))) {
                JSONArray files = remote.getJSONArray("segments");
                boolean retried = false;
                for (int i = 0; i < files.length(); i++) {
                    JSONObject item = files.getJSONObject(i);
                    if (!"failed".equals(item.optString("status"))) continue;
                    int seq = item.getInt("seq");
                    remote = call("POST", path + "/retry/" + seq, null);
                    retried = true;
                    if ("failed".equals(remote.getJSONArray("segments").getJSONObject(i).optString("status"))) break;
                }
                if (!retried) remote = call("POST", path + "/retry", null);
            }
        } else {
            remote = request("POST", path + "/finish", null, null, 0, 0, null, "respond-async");
        }
        if ("organizing".equals(remote.optString("status")))
            remote = request("POST", path + "/finish", null, null, 0, 0, null, "return=minimal");
        String status = remote.getString("status");
        if (!id.equals(remote.getString("id")) || !("failed".equals(status) || "done".equals(status))) throw new IOException();
        // Persist the hourly archive/allowance check. Opening the app must not keep retrying AI.
        store.update(id, "site", true, "status", status, "error", "", "retry", false, "attempt", 0,
                "next", System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1),
                "label", remote.optString("status_label"));
        enqueue(store.app, id, 3600);
    }

    private void send(int seq, JSONObject meta, int part) throws IOException, JSONException {
        File file = store.audio(id, seq);
        int size = meta.getInt("size");
        if (file.length() != size || !LectureStore.sha(file).equals(meta.getString("sha")))
            throw new Rejected("LOCAL_FILE", 409);
        String url = path + "/segments/" + seq;
        if (size > PART) for (int i = part; i * PART < size; i++) {
            JSONObject ack = request("PUT", url + "/parts/" + i, null, file, i * PART,
                    Math.min(PART, size - i * PART), meta, null);
            if (!ack.optBoolean("stored")) throw new IOException();
            store.update(id, "part", i + 1);
        }
        JSONObject receipt = request("PUT", url, null, file, 0, size, meta, null);
        if (!id.equals(receipt.optString("id"))) throw new IOException();
        JSONArray all = receipt.getJSONArray("segments");
        for (int i = 0; i < all.length(); ++i) {
            JSONObject received = all.getJSONObject(i);
            String status = received.optString("status");
            if (seq == received.optInt("seq") && ("done".equals(status) || "failed".equals(status)) &&
                    received.optLong("duration_ms") == meta.getLong("duration") &&
                    received.optLong("start_ms") == meta.getLong("start")) return;
        }
        throw new IOException();
    }

    private JSONObject call(String method, String path, JSONObject body) throws IOException, JSONException {
        return request(method, path, body, null, 0, 0, null, null);
    }

    private JSONObject request(String method, String endpoint, JSONObject body, File file, int offset, int count,
                               JSONObject meta, String prefer) throws IOException, JSONException {
        JSONObject row = current();
        HttpURLConnection c = (HttpURLConnection)new URL(origin + "/api/v1" + endpoint).openConnection();
        try {
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(15000);
            c.setReadTimeout(95000);
            c.setRequestMethod(method);
            c.setRequestProperty("Origin", origin);
            c.setRequestProperty("X-Recording-Client", "android-v1");
            if (recordingScope != null) c.setRequestProperty("X-Recording-Owner", recordingScope);
            if (cookie != null) c.setRequestProperty("Cookie", cookie);
            if (!"GET".equals(method)) {
                if (csrf == null) throw new Rejected("ACCOUNT", 403);
                if (csrf.isEmpty()) c.setRequestProperty("X-Public-Business", "1");
                else c.setRequestProperty("X-CSRF-Token", csrf);
            }
            if (prefer != null) {
                c.setRequestProperty("Prefer", prefer);
                c.setRequestProperty("X-Recording-Files", Integer.toString(row.getInt("sent")));
            }
            if (file != null) {
                c.setRequestProperty("Content-Type", "audio/mp4");
                c.setRequestProperty("X-Audio-Sha256", meta.getString("sha"));
                c.setRequestProperty("X-Audio-Bytes", Long.toString(meta.getLong("size")));
                c.setRequestProperty("X-Segment-Start-Ms", Long.toString(meta.getLong("start")));
                c.setRequestProperty("X-Segment-Duration-Ms", Long.toString(meta.getLong("duration")));
                c.setRequestProperty("X-Recording-Continues", "1");
                if (count > PART) c.setRequestProperty("X-Audio-Staged", "1");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(count);
                try (RandomAccessFile in = new RandomAccessFile(file, "r"); OutputStream out = c.getOutputStream()) {
                    in.seek(offset);
                    byte[] buf = new byte[16384];
                    while (count > 0) {
                        int n = Math.min(buf.length, count);
                        in.readFully(buf, 0, n);
                        out.write(buf, 0, n);
                        count -= n;
                    }
                }
            } else if (body != null) {
                byte[] data = body.toString().getBytes(StandardCharsets.UTF_8);
                c.setRequestProperty("Content-Type", "application/json");
                c.setDoOutput(true);
                c.setFixedLengthStreamingMode(data.length);
                try (OutputStream out = c.getOutputStream()) { out.write(data); }
            }
            int status = c.getResponseCode();
            if (status < 0) throw new IOException("未收到上传回执");
            retrySeconds = Math.max(0, c.getHeaderFieldInt("Retry-After", 0));
            long date = c.getHeaderFieldDate("Retry-After", 0);
            if (date > 0) retrySeconds = Math.max(retrySeconds, (date - System.currentTimeMillis()) / 1000);
            boolean ok = status >= 200 && status < 300;
            try (InputStream in = ok ? c.getInputStream() : c.getErrorStream()) {
                if (in == null) throw new Rejected("", status);
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) != -1;) {
                    if (bytes.size() + n > 4 * 1024 * 1024) throw new IOException();
                    bytes.write(buffer, 0, n);
                }
                JSONObject response;
                try { response = new JSONObject(bytes.toString("UTF-8")); }
                catch (JSONException malformed) {
                    if (!ok) throw new Rejected("", status);
                    throw malformed;
                }
                if (!ok) {
                    JSONObject error = response.optJSONObject("error");
                    throw new Rejected(error == null ? "" : error.optString("code"), status);
                }
                return response.getJSONObject("data");
            }
        } finally { c.disconnect(); }
    }
}

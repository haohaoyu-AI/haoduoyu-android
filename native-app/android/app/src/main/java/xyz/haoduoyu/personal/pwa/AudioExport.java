package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.DocumentsContract;
import android.webkit.WebView;

import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebMessageCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Shared by the launcher shell and the explicit legacy browser. State transitions run on UI. */
public final class AudioExport {
    private static final String PORT = "HaoduoyuAudioPort";
    private static final int CREATE_AUDIO = 73;
    private static final Executor IO = Executors.newSingleThreadExecutor();
    private final Activity activity;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private WebView installed;
    private String origin, script = "{}";
    private Transfer current;
    private boolean pickerOpen;

    public AudioExport(Activity activity) {
        this.activity = activity;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                activity.getAssets().open("audio-export.js"), StandardCharsets.UTF_8))) {
            StringBuilder source = new StringBuilder();
            for (String line; (line = reader.readLine()) != null; ) source.append(line).append('\n');
            script = source.toString();
        } catch (IOException unavailable) { /* Keep recording usable without the optional export. */ }
    }

    public String script() { return script; }

    public void install(WebView web, String site) {
        if (!LiveSite.ORIGIN.equals(site) && !SyntheticBackend.LOOPBACK.equals(site))
            throw new IllegalArgumentException("Unexpected audio origin");
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) return;
        if (installed == web) WebViewCompat.removeWebMessageListener(web, PORT);
        installed = web;
        origin = site;
        WebViewCompat.addWebMessageListener(web, PORT, Collections.singleton(site),
                (view, message, source, mainFrame, reply) -> {
                    if (!mainFrame || view != installed || !site.equals(origin)
                            || !site.equals(source.getScheme() + "://" + source.getEncodedAuthority())
                            || !trusted() || message.getType() != WebMessageCompat.TYPE_STRING) return;
                    String raw = message.getData();
                    if (raw == null || raw.length() > AudioStaging.CHUNK * 4 / 3 + 1024) return;
                    try {
                        JSONObject packet = new JSONObject(raw);
                        String id = packet.getString("id");
                        if (!id.matches("[0-9a-f]{32}")) return;
                        String op = packet.getString("op");
                        if ("begin".equals(op) && current == null && !pickerOpen && web.hasWindowFocus()) {
                            current = new Transfer(id, reply);
                        }
                        if (current == null || !current.id.equals(id)) {
                            reply.postMessage(id + ":error");
                        } else current.receive(op, packet);
                    } catch (JSONException ignored) { /* No valid request. */ }
                });
    }

    private boolean trusted() {
        String url = installed == null ? null : installed.getUrl();
        return url != null && url.startsWith(origin + "/") && !activity.isDestroyed() && !activity.isFinishing();
    }

    public void leaveDocument() {
        if (current != null) current.stop(null);
    }

    public boolean result(int request, int result, Intent data) {
        if (request != CREATE_AUDIO) return false;
        if (!pickerOpen) return true;
        pickerOpen = false;
        Transfer transfer = current;
        Uri uri = data == null ? null : data.getData();
        if (result == Activity.RESULT_CANCELED) {
            if (transfer != null) transfer.stop("cancel");
        } else if (result != Activity.RESULT_OK || uri == null || !"content".equals(uri.getScheme())
                || !DocumentsContract.isDocumentUri(activity, uri)) {
            if (transfer != null) transfer.stop("error");
        } else if (transfer == null || !trusted()) {
            leaveDocument();
        } else {
            IO.execute(() -> {
                String outcome = writeDocument(activity.getContentResolver(), uri, transfer.audio);
                ui.post(() -> transfer.stop(outcome));
            });
        }
        return true;
    }

    private static String writeDocument(ContentResolver resolver, Uri uri, AudioStaging audio) {
        // CREATE_DOCUMENT can return an existing URI after a replacement prompt.
        // Never delete that URI, even on cancellation, a stale result or an I/O error.
        try (ParcelFileDescriptor probe = resolver.openFileDescriptor(uri, "r")) {
            long size = probe == null ? -1 : probe.getStatSize();
            if (size < 0) return "unverified";
            if (size > 0) return "occupied";
        } catch (IOException | RuntimeException unknown) {
            return "unverified";
        }

        // "rw" does not request truncation. Recheck the actual destination descriptor
        // before writing. Providers that cannot establish an empty regular file fail closed.
        try (ParcelFileDescriptor target = resolver.openFileDescriptor(uri, "rw")) {
            long size = target == null ? -1 : target.getStatSize();
            if (size < 0) return "unverified";
            if (size > 0) return "occupied";
            try (ParcelFileDescriptor.AutoCloseOutputStream out =
                         new ParcelFileDescriptor.AutoCloseOutputStream(target)) {
                return audio.writeIfEmpty(out.getChannel()) ? "saved" : "unverified";
            }
        } catch (IOException | RuntimeException failed) {
            return "error";
        }
    }

    private final class Transfer {
        final String id;
        final JavaScriptReplyProxy reply;
        final Runnable timeout = () -> stop("error");
        AudioStaging audio;
        boolean busy;

        Transfer(String id, JavaScriptReplyProxy reply) {
            this.id = id;
            this.reply = reply;
        }

        void receive(String op, JSONObject packet) {
            if ("abort".equals(op) || busy) { stop("error"); return; }
            busy = true;
            ui.removeCallbacks(timeout);
            IO.execute(() -> {
                try {
                    if ("begin".equals(op) && audio == null) {
                        audio = new AudioStaging(activity.getCacheDir(), packet.getString("mime"),
                                packet.getString("filename"), packet.getLong("size"));
                        ui.post(() -> acknowledge(0));
                    } else if ("write".equals(op) && audio != null) {
                        long offset = audio.append(packet.getLong("offset"), packet.getString("bytes"));
                        ui.post(() -> acknowledge(offset));
                    } else if ("finish".equals(op) && audio != null) {
                        audio.verify();
                        ui.post(this::choose);
                    } else throw new IOException();
                } catch (AudioStaging.UnsupportedFormat invalid) {
                    ui.post(() -> stop("format"));
                } catch (IOException | JSONException | RuntimeException failure) {
                    ui.post(() -> stop("error"));
                }
            });
        }

        void acknowledge(long offset) {
            if (current != this) return;
            busy = false;
            ui.postDelayed(timeout, 60000);
            reply.postMessage(id + ":" + offset);
        }

        void choose() {
            if (current != this) return;
            if (!trusted() || !installed.hasWindowFocus()) { stop("error"); return; }
            Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(audio.mime).putExtra(Intent.EXTRA_TITLE, audio.name);
            try {
                activity.startActivityForResult(intent, CREATE_AUDIO);
                pickerOpen = true;
            } catch (RuntimeException unavailable) { stop("error"); }
        }

        void stop(String result) {
            if (current != this) return;
            current = null;
            ui.removeCallbacks(timeout);
            IO.execute(() -> {
                if (audio != null) try { audio.close(); } catch (IOException ignored) { }
            });
            if (result != null && trusted()) reply.postMessage(id + ":" + result);
        }
    }
}

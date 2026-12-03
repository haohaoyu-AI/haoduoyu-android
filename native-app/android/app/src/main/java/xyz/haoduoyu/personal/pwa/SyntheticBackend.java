package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.webkit.WebResourceResponse;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;

/**
 * CI-only website for side-by-side screenshots and cold starts.
 *
 * <p>On an Android emulator only, {@code adb shell am start ... --es EXTRA http://127.0.0.1:8797}
 * makes the app open that loopback address instead of https://haoduoyu.xyz. The CI runs the
 * website's own build and Worker there on synthetic records and maps the port with adb reverse, so
 * the page, its service worker and every API request are the website's own. Every request to any
 * other address is refused, so a test run can never reach the production website. On a phone
 * (non-emulator hardware) the extra is ignored and the stored value is never read.
 */
public final class SyntheticBackend {
    public static final String EXTRA = "xyz.haoduoyu.personal.SYNTHETIC_BACKEND";
    private static final String PREFS = "synthetic-backend";
    /** adb reverse binds this exact emulator loopback endpoint to the isolated CI website. */
    static final String LOOPBACK = "http://127.0.0.1:8797";
    private final String base;

    private SyntheticBackend(String base) { this.base = base; }

    public static boolean emulator() {
        return "ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE);
    }

    static boolean acceptable(String value) { return LOOPBACK.equals(value); }

    /** Returns the configured test website, or null for the real one. */
    public static SyntheticBackend from(Context context, Intent intent) {
        if (!emulator()) return null;
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String requested = intent == null ? null : intent.getStringExtra(EXTRA);
        if ("off".equals(requested)) prefs.edit().remove("base").commit();
        else if (acceptable(requested)) prefs.edit().putString("base", requested).commit();
        String base = prefs.getString("base", null);
        return acceptable(base) ? new SyntheticBackend(base) : null;
    }

    public String base() { return base; }

    boolean owns(Uri url) {
        return url != null && "http".equals(url.getScheme()) && "127.0.0.1".equals(url.getHost()) && url.getPort() == 8797;
    }

    static WebResourceResponse blocked() {
        return new WebResourceResponse("text/plain", "utf-8", 403, "Blocked", new HashMap<>(),
                new ByteArrayInputStream("Synthetic test run: request blocked.".getBytes(StandardCharsets.UTF_8)));
    }
}

package xyz.haoduoyu.personal.pwa;

import android.content.Intent;
import android.net.Uri;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.Iterator;
import java.util.Map;

import static org.junit.Assert.*;

/** The launcher shows the PWA's own files from the package; only API reads and writes reach the website. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class PwaShellActivityTest {
    private ActivityController<PwaShellActivity> controller;

    @After public void close() { if (controller != null) controller.pause().stop().destroy(); }

    private static WebResourceRequest get(String url, String method, boolean main) {
        Uri uri = Uri.parse(url);
        return new WebResourceRequest() {
            @Override public Uri getUrl() { return uri; }
            @Override public boolean isForMainFrame() { return main; }
            @Override public boolean isRedirect() { return false; }
            @Override public boolean hasGesture() { return false; }
            @Override public String getMethod() { return method; }
            @Override public Map<String, String> getRequestHeaders() { return Collections.emptyMap(); }
        };
    }

    private static byte[] bytes(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    private static String sha256(byte[] value) throws Exception {
        StringBuilder hex = new StringBuilder();
        for (byte b : MessageDigest.getInstance("SHA-256").digest(value)) hex.append(String.format("%02x", b));
        return hex.toString();
    }

    private WebView web() throws Exception {
        Field field = PwaShellActivity.class.getDeclaredField("web");
        field.setAccessible(true);
        return (WebView) field.get(controller.get());
    }

    @Test public void launcherLoadsThePackagedStartPageWithoutABrowser() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        WebView web = web();
        assertEquals("https://haoduoyu.xyz/?page=todos", Shadows.shadowOf(web).getLastLoadedUrl());
        assertNull("Opening the app never starts a browser", Shadows.shadowOf(controller.get()).getNextStartedActivity());
        WebSettings settings = web.getSettings();
        assertTrue(settings.getJavaScriptEnabled());
        assertTrue(settings.getDomStorageEnabled());
        assertFalse(settings.getAllowFileAccess());
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, settings.getMixedContentMode());
        assertFalse(settings.supportMultipleWindows());

        WebViewClient client = Shadows.shadowOf(web).getWebViewClient();
        WebResourceResponse page = client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/?page=todos", "GET", true));
        assertNotNull("The document comes from the APK", page);
        assertEquals(200, page.getStatusCode());
        assertEquals("text/html", page.getMimeType());
        String html = new String(bytes(page.getData()), StandardCharsets.UTF_8);
        assertTrue(html.contains("name=\"haoduoyu-shell-version\" content=\"21234ec9246aa7c816c11d1bcc311be8f9daf39bcdc5936361365b50ccd69b23\""));
        assertTrue("Standalone media queries hold before the module runs", html.indexOf("display-mode") < html.indexOf("app.js"));

        WebResourceResponse script = client.shouldInterceptRequest(web,
                get("https://haoduoyu.xyz/app.js?__shell=21234ec9246aa7c816c11d1bcc311be8f9daf39bcdc5936361365b50ccd69b23", "GET", false));
        assertEquals("text/javascript", script.getMimeType());
        assertEquals("600aaf5ee5330ef726002f8a4da32f0053c4ff339e3487ebc7fbded2e41d41e1", sha256(bytes(script.getData())));

        String mobile = new String(bytes(client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/mobile.css?__shell=x", "GET", false)).getData()),
                StandardCharsets.UTF_8);
        assertFalse(mobile.contains("display-mode"));
        assertTrue(mobile.contains("@media (pointer: coarse) {\n  html { touch-action: pan-x pan-y; }"));

        assertEquals(404, client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/sw.js", "GET", false)).getStatusCode());
        assertNull("API reads go to the website", client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/api/v1/auth/me", "GET", false)));
        assertNull("API writes go to the website", client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/api/v1/todos", "POST", false)));
        assertNull(client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/privacy", "GET", true)));
        assertFalse(client.shouldOverrideUrlLoading(web, get("https://haoduoyu.xyz/?page=notes", "GET", true)));
        assertTrue("Other sites never open inside the app", client.shouldOverrideUrlLoading(web, get("https://example.invalid/", "GET", true)));
    }

    @Test public void syntheticBackendIsIgnoredOutsideTheEmulator() {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), PwaShellActivity.class)
                .putExtra(SyntheticBackend.EXTRA, "http://10.0.2.2:8797");
        assertFalse(SyntheticBackend.emulator());
        assertNull(SyntheticBackend.from(RuntimeEnvironment.getApplication(), intent));
        assertTrue(SyntheticBackend.acceptable("http://10.0.2.2:8797"));
        assertFalse(SyntheticBackend.acceptable("https://haoduoyu.xyz"));
        assertFalse(SyntheticBackend.acceptable("http://10.0.2.2:8797/api"));
    }

    @Test public void packagedFilesAreTheProductionBuild() throws Exception {
        File assets = new File("src/main/assets");
        JSONObject source = new JSONObject(new String(Files.readAllBytes(new File(assets, "pwa-source.json").toPath()), StandardCharsets.UTF_8));
        assertEquals("b8cfca78af0d5fc25a55df301bb8a93b466877da", source.getString("source_commit"));
        JSONObject files = source.getJSONObject("files");
        assertEquals(LocalShell.FILES.size(), files.length());
        for (Iterator<String> names = files.keys(); names.hasNext(); ) {
            String name = names.next();
            assertTrue(name, LocalShell.FILES.contains(name));
            assertEquals(name, files.getString(name), sha256(Files.readAllBytes(new File(assets, "pwa/" + name).toPath())));
        }
        assertEquals("index.html", LocalShell.assetFor("/"));
        assertEquals("index.html", LocalShell.assetFor(""));
        assertEquals("app.js", LocalShell.assetFor("/app.js"));
        assertNull(LocalShell.assetFor("/api/v1/auth/me"));
        assertNull(LocalShell.assetFor("/sw.js"));
        assertNull(LocalShell.assetFor("/pwa/app.js"));
    }
}

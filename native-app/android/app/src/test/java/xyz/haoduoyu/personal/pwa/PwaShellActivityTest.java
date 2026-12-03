package xyz.haoduoyu.personal.pwa;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Map;

import static org.junit.Assert.*;

/** The launcher leaves document, asset, API and service worker requests to the website. */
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

    private WebView web() throws Exception {
        Field field = PwaShellActivity.class.getDeclaredField("web");
        field.setAccessible(true);
        return (WebView) field.get(controller.get());
    }

    @Test public void launcherLoadsTheLiveStartPageWithoutABrowser() throws Exception {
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
        for (String path : new String[]{"/", "/app.js", "/skin-init.js", "/mobile.css", "/sw.js"}) {
            assertNull(path, client.shouldInterceptRequest(web, get("https://haoduoyu.xyz" + path, "GET", path.equals("/"))));
        }
        assertNull("API reads go to the website", client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/api/v1/auth/me", "GET", false)));
        assertNull("API writes go to the website", client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/api/v1/todos", "POST", false)));
        assertNull(client.shouldInterceptRequest(web, get("https://haoduoyu.xyz/privacy", "GET", true)));
        assertFalse(client.shouldOverrideUrlLoading(web, get("https://haoduoyu.xyz/?page=notes", "GET", true)));
        assertTrue("Other sites never open inside the app", client.shouldOverrideUrlLoading(web, get("https://example.invalid/", "GET", true)));
    }

    @Test public void syntheticBackendIsIgnoredOutsideTheEmulator() {
        Intent intent = new Intent(RuntimeEnvironment.getApplication(), PwaShellActivity.class)
                .putExtra(SyntheticBackend.EXTRA, "http://127.0.0.1:8797");
        assertFalse(SyntheticBackend.emulator());
        assertNull(SyntheticBackend.from(RuntimeEnvironment.getApplication(), intent));
        assertTrue(SyntheticBackend.acceptable("http://127.0.0.1:8797"));
        assertFalse(SyntheticBackend.acceptable("https://haoduoyu.xyz"));
        assertFalse(SyntheticBackend.acceptable("http://127.0.0.1:8797/api"));
    }

    @Test public void firstOfflineDraftIsDurableBeforeAnyPageLoads() {
        FirstOfflinePage.DraftStore drafts = new FirstOfflinePage.DraftStore(RuntimeEnvironment.getApplication());
        assertTrue(drafts.save("首装断网的合成待办"));
        assertEquals("首装断网的合成待办", new FirstOfflinePage.DraftStore(RuntimeEnvironment.getApplication()).text());
        assertTrue(drafts.save(""));
        assertFalse(drafts.pending());
    }

    @Test public void pastedOfflineDraftFitsTheWebsiteInputAndPreservesOuterSpaces() {
        Context context = RuntimeEnvironment.getApplication();
        FirstOfflinePage.DraftStore drafts = new FirstOfflinePage.DraftStore(context);
        FirstOfflinePage page = new FirstOfflinePage(context, drafts, FirstOfflinePage.Palette.fallback(), () -> {});
        ArrayList<View> matches = new ArrayList<>();
        page.view().findViewsWithText(matches, "断网待办草稿", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        EditText input = (EditText) matches.get(0);
        assertEquals(0, input.getInputType() & InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setText(" 买\r\n牛奶 ");
        assertEquals(" 买 牛奶 ", input.getText().toString());
        assertEquals(" 买 牛奶 ", drafts.text());
    }
}

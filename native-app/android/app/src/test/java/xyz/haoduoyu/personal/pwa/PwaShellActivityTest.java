package xyz.haoduoyu.personal.pwa;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.Intent;
import android.net.Uri;
import android.text.InputType;
import android.view.View;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;

import androidx.work.Configuration;
import androidx.work.ListenableWorker;
import androidx.work.Worker;
import androidx.work.WorkerFactory;
import androidx.work.WorkerParameters;
import androidx.work.testing.WorkManagerTestInitHelper;
import org.junit.Before;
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

    @Before public void isolateBackgroundSync() {
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        // Robolectric does not start AndroidX Startup. Keep these shell tests offline.
        Configuration config = new Configuration.Builder().setWorkerFactory(new WorkerFactory() {
            @Override public ListenableWorker createWorker(Context context, String name, WorkerParameters parameters) {
                return new Worker(context, parameters) {
                    @Override public Result doWork() { return Result.success(); }
                };
            }
        }).build();
        WorkManagerTestInitHelper.initializeTestWorkManager(RuntimeEnvironment.getApplication(), config);
    }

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

    @Test public void deniedNotificationPermissionIsOnlyRequestedOnce() {
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.POST_NOTIFICATIONS);
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        PwaShellActivity activity = controller.get();
        assertArrayEquals(new String[]{Manifest.permission.POST_NOTIFICATIONS},
                Shadows.shadowOf(activity).getLastRequestedPermission().requestedPermissions);
        assertNotNull(Shadows.shadowOf(activity).getNextStartedActivity());
        activity.onRequestPermissionsResult(xyz.haoduoyu.personal.live.TodaySurfaces.PERMISSION,
                new String[]{Manifest.permission.POST_NOTIFICATIONS}, new int[]{PackageManager.PERMISSION_DENIED});
        controller.pause().resume();
        assertNull(Shadows.shadowOf(activity).getNextStartedActivity());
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
        assertFalse(settings.getMediaPlaybackRequiresUserGesture());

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

    @Test public void speechAudioContextMayStartOnlyOnShellOrigin() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        WebView web = web();
        WebViewClient client = Shadows.shadowOf(web).getWebViewClient();
        client.onPageStarted(web, "https://example.invalid/", null);
        assertTrue(web.getSettings().getMediaPlaybackRequiresUserGesture());
        client.onPageStarted(web, LiveSite.ORIGIN, null);
        assertFalse(web.getSettings().getMediaPlaybackRequiresUserGesture());
    }

    @Test public void foreignPageCannotRequestNativeRecording() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        web().loadUrl("https://example.invalid/");
        controller.get().handleNativeRecord(new org.json.JSONObject().put("action", "start").put("id", "foreign"));
        assertNull(Shadows.shadowOf(controller.get()).getLastRequestedPermission());
    }

    private static final class AudioRequest extends PermissionRequest {
        final String origin;
        int grants, denials;
        AudioRequest(String origin) { this.origin = origin; }
        @Override public Uri getOrigin() { return Uri.parse(origin); }
        @Override public String[] getResources() { return new String[]{RESOURCE_AUDIO_CAPTURE}; }
        @Override public void grant(String[] resources) {
            assertArrayEquals(getResources(), resources);
            grants++;
        }
        @Override public void deny() { denials++; }
    }

    @Test public void onePermissionDialogGrantsOnlyTheLiveWebsiteRequest() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        PwaShellActivity activity = controller.get();
        WebChromeClient chrome = web().getWebChromeClient();
        Shadows.shadowOf(activity.getApplication()).denyPermissions(Manifest.permission.RECORD_AUDIO);
        AudioRequest first = new AudioRequest(LiveSite.ORIGIN), second = new AudioRequest(LiveSite.ORIGIN);
        chrome.onPermissionRequest(first);
        int code = Shadows.shadowOf(activity).getLastRequestedPermission().requestCode;
        chrome.onPermissionRequest(second);
        assertEquals(1, second.denials);
        assertEquals(0, first.denials);
        String[] microphone = {Manifest.permission.RECORD_AUDIO};
        int[] granted = {PackageManager.PERMISSION_GRANTED};
        activity.onRequestPermissionsResult(code, microphone, granted);
        activity.onRequestPermissionsResult(code, microphone, granted);
        assertEquals(1, first.grants);
        assertEquals(0, second.grants);

        AudioRequest foreign = new AudioRequest("https://example.invalid");
        chrome.onPermissionRequest(foreign);
        assertEquals(1, foreign.denials);
        AudioRequest background = new AudioRequest(LiveSite.ORIGIN);
        chrome.onPermissionRequest(background);
        controller.pause().stop();
        activity.onRequestPermissionsResult(code, microphone, granted);
        assertEquals(1, background.denials);
        assertEquals(0, background.grants);
        controller.restart().start().resume();
    }

    private android.webkit.ValueCallback<String> pressBack() throws Exception {
        controller.get().onBackPressed();
        return Shadows.shadowOf(web()).getLastEvaluatedJavascriptCallback();
    }

    private Object shell(String name) throws Exception {
        Field field = PwaShellActivity.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(controller.get());
    }

    private static int hints() { return org.robolectric.shadows.ShadowToast.shownToastCount(); }

    private static void pass(long ms) {
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    @Test public void rootNeedsASecondBackWithinTwoSeconds() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        pressBack().onReceiveValue("false");
        assertEquals("再按一次退出", org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
        assertNotNull(shell("exitHint"));
        pass(2100);
        pressBack().onReceiveValue("false");
        assertEquals("Too late counts as a first press again", 2, hints());
        assertNotNull(shell("exitHint"));
        pass(500);
        pressBack().onReceiveValue("false");
        assertEquals(2, hints());
        assertNull("The second press leaves", shell("exitHint"));
        assertEquals(0L, shell("exitUntil"));
    }

    @Test public void quickBackPressesAreEachHandledExactlyOnce() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        android.webkit.ValueCallback<String> first = pressBack(), second = pressBack(), third = pressBack();
        assertNotSame(first, second);
        first.onReceiveValue("true"); // The page closed something of its own.
        assertEquals(0, hints());
        second.onReceiveValue("false");
        assertEquals(1, hints());
        assertNotNull(shell("exitHint"));
        third.onReceiveValue("false");
        assertEquals(1, hints());
        assertNull(shell("exitHint"));
    }

    @Test public void frozenPageCanBeLeftAndItsLateAnswerIsNotHandledAgain() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        org.robolectric.shadows.ShadowWebView page = Shadows.shadowOf(web());
        page.pushEntryToHistory("https://haoduoyu.xyz/?page=todos");
        page.pushEntryToHistory("https://haoduoyu.xyz/?page=settings");
        android.webkit.ValueCallback<String> slow = pressBack();
        pass(1300);
        assertEquals(1, hints());
        slow.onReceiveValue("false");
        assertEquals("Only the page may act on a late press", 0, page.getGoBackInvocations());
        assertNotNull(shell("exitHint"));
        slow = pressBack();
        pass(1300);
        assertEquals(2, hints());
        assertSame("Asks a frozen page only once", slow, pressBack());
        assertNull(shell("exitHint"));
    }

    @Test public void browserHistoryIsFollowedButARedirectCannotTrapBack() throws Exception {
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        WebView web = web();
        org.robolectric.shadows.ShadowWebView page = Shadows.shadowOf(web);
        for (String name : new String[]{"todos", "notes", "settings"})
            page.pushEntryToHistory("https://haoduoyu.xyz/?page=" + name);
        // Two presses before the first step is committed are still two steps.
        android.webkit.ValueCallback<String> first = pressBack(), second = pressBack();
        first.onReceiveValue("false");
        second.onReceiveValue("false");
        assertEquals(2, page.getGoBackInvocations());
        assertEquals(0, hints());
        page.pushEntryToHistory("https://haoduoyu.xyz/?page=settings");
        controller.get().dispatchTouchEvent(android.view.MotionEvent.obtain(0, 0, android.view.MotionEvent.ACTION_UP, 1, 1, 0));
        pressBack().onReceiveValue("false");
        assertEquals("A page the owner opened again", 3, page.getGoBackInvocations());
        page.pushEntryToHistory("https://haoduoyu.xyz/?page=settings");
        page.getWebViewClient().doUpdateVisitedHistory(web, "https://haoduoyu.xyz/?page=settings", false);
        pressBack().onReceiveValue("false");
        assertEquals("The page came straight back", 3, page.getGoBackInvocations());
        assertEquals(1, hints());
        pressBack().onReceiveValue("false");
        assertNull(shell("exitHint"));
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

package xyz.haoduoyu.personal;

import android.app.job.JobScheduler;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.ServiceWorkerController;
import android.webkit.ServiceWorkerClient;
import android.webkit.ServiceWorkerWebSettings;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.annotation.Implements;
import org.robolectric.annotation.Implementation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import xyz.haoduoyu.personal.offline.LegacyRecoveryRuntime;
import xyz.haoduoyu.personal.offline.SqliteStateStore;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, shadows = UnifiedShellTest.ServiceWorkers.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class UnifiedShellTest {
    /** Robolectric's WebView provider has no ServiceWorkerController; retain the actual app configuration calls. */
    @Implements(ServiceWorkerController.class)
    public static final class ServiceWorkers {
        private static final WorkerController CONTROLLER = new WorkerController();
        @Implementation protected static ServiceWorkerController getInstance() { return CONTROLLER; }
    }
    private static final class WorkerController extends ServiceWorkerController {
        private final ServiceWorkerWebSettings settings = new ServiceWorkerWebSettings() {
            private int cache; private boolean content, files, blocked;
            public void setCacheMode(int value) { cache = value; } public int getCacheMode() { return cache; }
            public void setAllowContentAccess(boolean value) { content = value; } public boolean getAllowContentAccess() { return content; }
            public void setAllowFileAccess(boolean value) { files = value; } public boolean getAllowFileAccess() { return files; }
            public void setBlockNetworkLoads(boolean value) { blocked = value; } public boolean getBlockNetworkLoads() { return blocked; }
        };
        @Override public ServiceWorkerWebSettings getServiceWorkerWebSettings() { return settings; }
        @Override public void setServiceWorkerClient(ServiceWorkerClient client) { fail("No native service worker interceptor is allowed"); }
    }
    private ActivityController<MainActivity> controller;
    @Before public void isolate() throws Exception { resetRuntime(); }
    @After public void close() throws Exception {
        if (controller != null) controller.pause().stop().destroy();
        resetRuntime(); Shadows.shadowOf(Looper.getMainLooper()).idle();
    }
    private static Field field(Class<?> type, String name) throws Exception { Field value=type.getDeclaredField(name);value.setAccessible(true);return value; }
    private static void resetRuntime() throws Exception {
        Field singleton=field(LegacyRecoveryRuntime.class,"instance"); Object runtime=singleton.get(null);
        if(runtime!=null){
            android.os.Handler main=(android.os.Handler)field(LegacyRecoveryRuntime.class,"main").get(runtime);main.removeCallbacksAndMessages(null);
            ExecutorService worker=(ExecutorService)field(LegacyRecoveryRuntime.class,"worker").get(runtime);worker.shutdownNow();worker.awaitTermination(10,TimeUnit.SECONDS);
            SqliteStateStore source=(SqliteStateStore)field(LegacyRecoveryRuntime.class,"source").get(runtime);if(source!=null)source.close();
        }
        singleton.set(null,null);
    }
    @Test public void nativeLauncherKeepsTheWebsiteOnlyAsAnExplicitStorageRecoveryEntry() throws Exception {
        Context context=RuntimeEnvironment.getApplication();
        Intent launcher=context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        assertNotNull(launcher);assertEquals(xyz.haoduoyu.personal.pwa.PwaShellActivity.class.getName(),launcher.getComponent().getClassName());
        controller=Robolectric.buildActivity(MainActivity.class, new Intent(context, MainActivity.class)
                .putExtra(MainActivity.EXPLICIT_WEB_EXTRA, true)).setup(); MainActivity activity=controller.get();
        WebView web=(WebView)field(MainActivity.class,"web").get(activity);
        assertEquals(UrlPolicy.HOME,Shadows.shadowOf(web).getLastLoadedUrl());
        assertTrue(web.getSettings().getJavaScriptEnabled());assertTrue(web.getSettings().getDomStorageEnabled());
        assertFalse(web.getSettings().getAllowFileAccess());assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW,web.getSettings().getMixedContentMode());
        ServiceWorkerWebSettings workers=ServiceWorkerController.getInstance().getServiceWorkerWebSettings();
        assertEquals(WebSettings.LOAD_DEFAULT,workers.getCacheMode());assertFalse(workers.getAllowFileAccess());
        assertFalse(workers.getAllowContentAccess());assertFalse(workers.getBlockNetworkLoads());
        assertFalse(context.getDatabasePath("haoduoyu-offline.db").exists());
        JobScheduler jobs=(JobScheduler)context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        assertNull(jobs.getPendingJob(27260));assertNull(jobs.getPendingJob(27261));
        assertEquals("5.4.1", BuildConfig.VERSION_NAME);
        assertEquals(50401, BuildConfig.VERSION_CODE);
        if ("cloudPreview".equals(BuildConfig.BUILD_TYPE)) {
            assertEquals("xyz.haoduoyu.personal.livepwa.preview2", BuildConfig.APPLICATION_ID);
        }
    }
    @Test public void fixedNativeEventsAreNotEvaluatedWhenTheCurrentTopLevelDocumentIsForeign() throws Exception {
        controller=Robolectric.buildActivity(MainActivity.class, new Intent(RuntimeEnvironment.getApplication(), MainActivity.class)
                .putExtra(MainActivity.EXPLICIT_WEB_EXTRA, true)).setup();MainActivity activity=controller.get();
        WebView web=(WebView)field(MainActivity.class,"web").get(activity);
        Method emit=MainActivity.class.getDeclaredMethod("emitNative",String.class);emit.setAccessible(true);
        web.loadUrl(UrlPolicy.HOME);emit.invoke(activity,NativeBridgeScripts.online());
        assertEquals(NativeBridgeScripts.online(),Shadows.shadowOf(web).getLastEvaluatedJavascript());
        web.loadUrl("https://foreign.invalid/");String previous=Shadows.shadowOf(web).getLastEvaluatedJavascript();
        emit.invoke(activity,NativeBridgeScripts.legacy(17,2,true));
        assertEquals(previous,Shadows.shadowOf(web).getLastEvaluatedJavascript());
    }

    /** Synthetic files for the picker result: empty temporary files, nothing real is opened. */
    public static final class SyntheticFiles extends android.content.ContentProvider {
        @Override public boolean onCreate() { return true; }
        @Override public android.os.ParcelFileDescriptor openFile(android.net.Uri uri, String mode) throws java.io.FileNotFoundException {
            String name = uri.getLastPathSegment();
            if (!"r".equals(mode) || name == null || name.startsWith("missing")) throw new java.io.FileNotFoundException(String.valueOf(uri));
            try {
                java.io.File file = java.io.File.createTempFile("synthetic", ".wav", getContext().getCacheDir());
                return android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY);
            } catch (java.io.IOException error) { throw new java.io.FileNotFoundException(error.getMessage()); }
        }
        @Override public android.database.Cursor query(android.net.Uri uri, String[] projection, String selection, String[] args, String order) { return null; }
        @Override public String getType(android.net.Uri uri) { return "audio/wav"; }
        @Override public android.net.Uri insert(android.net.Uri uri, android.content.ContentValues values) { return null; }
        @Override public int delete(android.net.Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(android.net.Uri uri, android.content.ContentValues values, String selection, String[] args) { return 0; }
    }
    private static final class SeveralFiles extends android.webkit.WebChromeClient.FileChooserParams {
        @Override public int getMode() { return MODE_OPEN_MULTIPLE; }
        @Override public String[] getAcceptTypes() { return new String[]{"audio/*"}; }
        @Override public boolean isCaptureEnabled() { return false; }
        @Override public CharSequence getTitle() { return null; }
        @Override public String getFilenameHint() { return null; }
        @Override public Intent createIntent() { return new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*"); }
    }
    private static Intent chosen(String... names) {
        android.content.ClipData clip = android.content.ClipData.newRawUri(null, android.net.Uri.parse("content://synthetic.files/" + names[0]));
        for (int i = 1; i < names.length; i++) clip.addItem(new android.content.ClipData.Item(android.net.Uri.parse("content://synthetic.files/" + names[i])));
        Intent result = new Intent(); result.setClipData(clip); return result;
    }
    /** Chooses files in the explicit web entry and returns everything the page input was told. */
    private java.util.List<android.net.Uri[]> chooseInWebEntry(Intent result) throws Exception {
        controller=Robolectric.buildActivity(MainActivity.class, new Intent(RuntimeEnvironment.getApplication(), MainActivity.class)
                .putExtra(MainActivity.EXPLICIT_WEB_EXTRA, true)).setup();MainActivity activity=controller.get();
        WebView web=(WebView)field(MainActivity.class,"web").get(activity);web.loadUrl(UrlPolicy.HOME);
        java.util.List<android.net.Uri[]> told=new java.util.ArrayList<>();
        assertTrue(Shadows.shadowOf(web).getWebChromeClient().onShowFileChooser(web, told::add, new SeveralFiles()));
        Intent picker=null;
        for(org.robolectric.shadows.ShadowActivity.IntentForResult next;(next=Shadows.shadowOf(activity).getNextStartedActivityForResult())!=null;)picker=next.intent;
        assertNotNull(picker);
        assertEquals(Intent.ACTION_GET_CONTENT,picker.getAction());assertTrue(picker.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE,false));assertEquals(0,picker.getFlags());
        int request=field(MainActivity.class,"activeFileRequest").getInt(activity);
        activity.onActivityResult(request, android.app.Activity.RESULT_OK, result);
        // The files are checked off the main thread; let that finish, then deliver the answer.
        ((ExecutorService)field(MainActivity.class,"fileChecks").get(activity)).submit(() -> { }).get(10,TimeUnit.SECONDS);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        activity.onActivityResult(request, android.app.Activity.RESULT_OK, result);
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        return told;
    }
    @Test public void explicitWebEntryHandsEverySelectedFileToThePageOnce() throws Exception {
        Robolectric.buildContentProvider(SyntheticFiles.class).create("synthetic.files");
        java.util.List<android.net.Uri[]> told=chooseInWebEntry(chosen("a.wav","b.wav"));
        assertEquals(1,told.size());
        assertArrayEquals(new android.net.Uri[]{android.net.Uri.parse("content://synthetic.files/a.wav"),android.net.Uri.parse("content://synthetic.files/b.wav")},told.get(0));
    }
    @Test public void explicitWebEntryStillRefusesAChoiceItCannotRead() throws Exception {
        Robolectric.buildContentProvider(SyntheticFiles.class).create("synthetic.files");
        java.util.List<android.net.Uri[]> told=chooseInWebEntry(chosen("a.wav","missing.wav"));
        assertEquals(1,told.size());assertNull(told.get(0));
        assertEquals("无法读取所选文件，请重新选择。",org.robolectric.shadows.ShadowToast.getTextOfLatestToast());
    }

    @Test public void oldLauncherIntentRedirectsToNativeWithoutCreatingAWebView() throws Exception {
        controller=Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity=controller.get();
        assertNull(field(MainActivity.class,"web").get(activity));
        Intent target=Shadows.shadowOf(activity).getNextStartedActivity();
        assertNotNull(target);
        assertEquals(NativeWorkbenchActivity.class.getName(), target.getComponent().getClassName());
        assertTrue(activity.isFinishing());
    }
}

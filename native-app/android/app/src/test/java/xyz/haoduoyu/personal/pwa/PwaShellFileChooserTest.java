package xyz.haoduoyu.personal.pwa;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebView;

import androidx.work.Configuration;
import androidx.work.ListenableWorker;
import androidx.work.Worker;
import androidx.work.WorkerFactory;
import androidx.work.WorkerParameters;
import androidx.work.testing.WorkManagerTestInitHelper;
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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowToast;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;
import static xyz.haoduoyu.personal.pwa.FileChoiceTest.clip;
import static xyz.haoduoyu.personal.pwa.FileChoiceTest.file;

/** The launcher shell between a page's file input and the system picker. Synthetic addresses only. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public final class PwaShellFileChooserTest {
    private ActivityController<PwaShellActivity> controller;
    private PwaShellActivity activity;
    private WebView web;
    private WebChromeClient chrome;

    /** What the page's input is told. Every call is kept, so a second answer would show. */
    private static final class Answer implements ValueCallback<Uri[]> {
        final List<Uri[]> values = new ArrayList<>();
        @Override public void onReceiveValue(Uri[] value) { values.add(value); }
    }

    /** A page input as the system WebView describes it; older WebViews do not ask for several here. */
    private static final class Input extends WebChromeClient.FileChooserParams {
        private final int mode;
        Input(int mode) { this.mode = mode; }
        @Override public int getMode() { return mode; }
        @Override public String[] getAcceptTypes() { return new String[]{"audio/*"}; }
        @Override public boolean isCaptureEnabled() { return false; }
        @Override public CharSequence getTitle() { return null; }
        @Override public String getFilenameHint() { return null; }
        @Override public Intent createIntent() {
            return new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("audio/*");
        }
    }

    @Before public void open() throws Exception {
        Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.POST_NOTIFICATIONS);
        Configuration config = new Configuration.Builder().setWorkerFactory(new WorkerFactory() {
            @Override public ListenableWorker createWorker(Context context, String name, WorkerParameters parameters) {
                return new Worker(context, parameters) {
                    @Override public Result doWork() { return Result.success(); }
                };
            }
        }).build();
        WorkManagerTestInitHelper.initializeTestWorkManager(RuntimeEnvironment.getApplication(), config);
        controller = Robolectric.buildActivity(PwaShellActivity.class).setup();
        activity = controller.get();
        Field field = PwaShellActivity.class.getDeclaredField("web");
        field.setAccessible(true);
        web = (WebView) field.get(activity);
        chrome = web.getWebChromeClient();
        assertNull("opening the app starts no picker", Shadows.shadowOf(activity).getNextStartedActivityForResult());
    }

    @After public void close() { if (controller != null) controller.pause().stop().destroy(); }

    private ShadowActivity.IntentForResult ask(Answer answer, int mode) {
        assertTrue(chrome.onShowFileChooser(web, answer, new Input(mode)));
        ShadowActivity.IntentForResult picker = Shadows.shadowOf(activity).getNextStartedActivityForResult();
        assertNotNull(picker);
        assertEquals(Intent.ACTION_GET_CONTENT, picker.intent.getAction());
        assertEquals("audio/*", picker.intent.getType());
        assertTrue(picker.intent.hasCategory(Intent.CATEGORY_OPENABLE));
        assertEquals("no write or lasting access is asked for", 0, picker.intent.getFlags());
        return picker;
    }

    @Test public void severalChosenFilesAllReachThePageInOneAnswer() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        assertTrue(picker.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false));
        int toasts = ShadowToast.shownToastCount();

        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, clip(file("a.wav"), file("b.wav")));
        assertEquals(1, answer.values.size());
        assertArrayEquals(new Uri[]{file("a.wav"), file("b.wav")}, answer.values.get(0));

        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, clip(file("c.wav"), file("d.wav")));
        assertEquals("a late or repeated result is not handed to the page again", 1, answer.values.size());
        assertEquals(toasts, ShadowToast.shownToastCount());
    }

    @Test public void singleFileInputStillGetsItsOneFile() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN);
        assertFalse(picker.intent.hasExtra(Intent.EXTRA_ALLOW_MULTIPLE));
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, new Intent().setData(file("a.wav")));
        assertEquals(1, answer.values.size());
        assertArrayEquals(new Uri[]{file("a.wav")}, answer.values.get(0));
    }

    @Test public void oneFileFromAnInputThatAllowsSeveral() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, new Intent().setData(file("a.wav")));
        assertEquals(1, answer.values.size());
        assertArrayEquals(new Uri[]{file("a.wav")}, answer.values.get(0));
    }

    @Test public void cancelAnswersOnceWithNothingAndShowsNoError() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        int toasts = ShadowToast.shownToastCount();
        activity.onActivityResult(picker.requestCode, Activity.RESULT_CANCELED, null);
        activity.onActivityResult(picker.requestCode, Activity.RESULT_CANCELED, null);
        assertEquals(1, answer.values.size());
        assertNull(answer.values.get(0));
        assertEquals(toasts, ShadowToast.shownToastCount());

        Answer next = new Answer();
        picker = ask(next, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, clip(file("a.wav"), file("b.wav")));
        assertEquals(1, next.values.size());
        assertEquals(2, next.values.get(0).length);
        assertEquals(1, answer.values.size());
    }

    @Test public void unusableSourceIsRefusedAsAWholeAndSaidSo() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK,
                clip(file("a.wav"), Uri.parse("file:///sdcard/Download/b.wav")));
        assertEquals(1, answer.values.size());
        assertNull("no part of an unusable choice is handed over", answer.values.get(0));
        assertEquals("无法读取所选文件，请重新选择。", ShadowToast.getTextOfLatestToast());
    }

    @Test public void resultOfAnotherRequestIsNotTakenForFiles() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        activity.onActivityResult(picker.requestCode + 1, Activity.RESULT_OK, clip(file("a.wav"), file("b.wav")));
        assertTrue(answer.values.isEmpty());
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, clip(file("a.wav"), file("b.wav")));
        assertEquals(1, answer.values.size());
    }

    @Test public void aSecondRequestClosesTheFirstAndFilesGoOnlyToTheSecond() {
        Answer first = new Answer(), second = new Answer();
        ask(first, WebChromeClient.FileChooserParams.MODE_OPEN);
        ShadowActivity.IntentForResult picker = ask(second, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        assertEquals(1, first.values.size());
        assertNull(first.values.get(0));
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, clip(file("a.wav"), file("b.wav")));
        assertEquals("files chosen for one input never reach another", 1, first.values.size());
        assertEquals(1, second.values.size());
        assertEquals(2, second.values.get(0).length);
    }

    @Test public void closingTheAppAnswersAnOpenRequestOnce() {
        Answer answer = new Answer();
        ShadowActivity.IntentForResult picker = ask(answer, WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE);
        controller.pause().stop().destroy();
        controller = null;
        assertEquals(1, answer.values.size());
        assertNull(answer.values.get(0));
        activity.onActivityResult(picker.requestCode, Activity.RESULT_OK, clip(file("a.wav"), file("b.wav")));
        assertEquals(1, answer.values.size());
    }
}

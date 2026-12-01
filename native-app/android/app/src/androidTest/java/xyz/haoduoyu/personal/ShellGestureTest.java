package xyz.haoduoyu.personal;

import android.app.Instrumentation;
import android.content.Intent;
import android.os.SystemClock;
import android.os.ParcelFileDescriptor;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.Scanner;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class ShellGestureTest {
    private final Instrumentation device = InstrumentationRegistry.getInstrumentation();
    private WebView web;

    private WebView findWeb(View root) {
        if (root instanceof WebView) return (WebView) root;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = 0; i < group.getChildCount(); i++) {
                WebView result = findWeb(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }

    private String js(String script) throws Exception {
        ArrayBlockingQueue<String> result = new ArrayBlockingQueue<>(1);
        device.runOnMainSync(() -> web.evaluateJavascript(script, result::offer));
        return result.poll(3, TimeUnit.SECONDS);
    }

    private void expect(String condition) throws Exception {
        long until = SystemClock.elapsedRealtime() + 10000;
        do {
            if ("true".equals(js(condition))) return;
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        fail(condition + " viewport and last pointer " + js("[innerWidth,innerHeight,devicePixelRatio,visualViewport.scale,window.lastTouch]"));
    }

    private void gesture(String selector, float distance) throws Exception {
        String box = js("(()=>{const b=document.querySelector('" + selector
                + "').getBoundingClientRect();return [(b.x+b.width/2)*devicePixelRatio,(b.y+b.height/2)*devicePixelRatio]})()");
        org.json.JSONArray point = new org.json.JSONArray(box);
        int[] origin = new int[2];
        device.runOnMainSync(() -> web.getLocationOnScreen(origin));
        float x = (float)point.getDouble(0) + origin[0], y = (float)point.getDouble(1) + origin[1];
        String coordinates = Math.round(x) + " " + Math.round(y);
        String command = distance == 0 ? "input tap " + coordinates
                : "input swipe " + coordinates + " " + Math.round(x) + " " + Math.round(y + distance) + " 240";
        // Generate event timing on the device. Host-synchronized MOVE calls can turn a tap into a long press.
        try (ParcelFileDescriptor.AutoCloseInputStream output = new ParcelFileDescriptor.AutoCloseInputStream(
                device.getUiAutomation().executeShellCommand(command))) {
            while (output.read() != -1) { /* Wait for the input command to finish. */ }
        }
        SystemClock.sleep(550);
    }

    @Test public void checkboxNavigationAndTopPull() throws Exception {
        String fixture;
        try (Scanner reader = new Scanner(device.getContext().getAssets().open("workspace.html"), "UTF-8")) {
            fixture = reader.useDelimiter("\\A").next();
        }
        Intent entry = new Intent(device.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        MainActivity activity = (MainActivity) device.startActivitySync(entry);
        try {
            device.runOnMainSync(() -> {
                web = findWeb(activity.getWindow().getDecorView());
                web.stopLoading();
                web.loadDataWithBaseURL(UrlPolicy.HOME, fixture, "text/html", "UTF-8", UrlPolicy.HOME);
            });
            expect("typeof window.hdyRefreshPage === 'function'");
            ArrayBlockingQueue<Boolean> painted = new ArrayBlockingQueue<>(1);
            device.runOnMainSync(() -> web.postVisualStateCallback(1, new WebView.VisualStateCallback() {
                @Override public void onComplete(long requestId) { painted.offer(true); }
            }));
            assertNotNull(painted.poll(10, TimeUnit.SECONDS));
            js("document.addEventListener('pointerdown',e=>window.lastTouch=[e.target.tagName,e.clientX,e.clientY],true)");
            SystemClock.sleep(1000);
            gesture("label", 0);
            expect("document.querySelector('input').checked");
            gesture("[data-nav=notes]", 0);
            expect("location.search === '?page=notes'");
            gesture("h2", web.getResources().getDisplayMetrics().density * 130);
            expect("document.querySelector('#result').textContent === '已刷新'");
        } finally { device.runOnMainSync(activity::finish); }
    }
}

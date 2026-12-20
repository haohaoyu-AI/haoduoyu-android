package xyz.haoduoyu.personal.live;

import android.graphics.Rect;
import android.os.Bundle;
import android.util.Base64;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.assertNotNull;

/** Capture the live shade without waiting for idle: the system chronometer updates every second. */
@RunWith(AndroidJUnit4.class)
public class NotificationShadeProbe {
    @Test public void snapshot() throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        android.app.UiAutomation automation = test.getUiAutomation();
        android.accessibilityservice.AccessibilityServiceInfo info = automation.getServiceInfo();
        info.flags |= android.accessibilityservice.AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                | android.accessibilityservice.AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        automation.setServiceInfo(info);
        AccessibilityNodeInfo root = automation.getRootInActiveWindow();
        assertNotNull(root);
        Bundle status = new Bundle();
        status.putString("shade", Base64.encodeToString(tree(root).toString().getBytes("UTF-8"), Base64.NO_WRAP));
        test.sendStatus(2,status);
    }

    private JSONObject tree(AccessibilityNodeInfo node) throws Exception {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        JSONArray children = new JSONArray();
        for (int i=0; i<node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) children.put(tree(child));
        }
        return new JSONObject().put("text",String.valueOf(node.getText()))
                .put("resource-id",String.valueOf(node.getViewIdResourceName()))
                .put("package",String.valueOf(node.getPackageName()))
                .put("class",String.valueOf(node.getClassName()))
                .put("clickable",String.valueOf(node.isClickable()))
                .put("visible",String.valueOf(node.isVisibleToUser()))
                .put("content-desc",String.valueOf(node.getContentDescription()))
                .put("bounds",bounds.toShortString()).put("children",children);
    }
}

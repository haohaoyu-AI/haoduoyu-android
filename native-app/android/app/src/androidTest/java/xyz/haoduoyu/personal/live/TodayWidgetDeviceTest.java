package xyz.haoduoyu.personal.live;

import android.appwidget.*;
import android.content.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class TodayWidgetDeviceTest {
    @Test public void launcherCanDiscoverResizableDailyList() {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ComponentName component = new ComponentName(context, TodayWidget.class);
        AppWidgetProviderInfo widget = AppWidgetManager.getInstance(context).getInstalledProviders().stream()
                .filter(provider -> provider.provider.equals(component)).findFirst().get();
        assertEquals(2, widget.targetCellWidth);
        assertEquals(2, widget.targetCellHeight);
        assertEquals(AppWidgetProviderInfo.RESIZE_BOTH, widget.resizeMode);
        assertTrue(TodaySurfaces.enabled(context));
    }
}

package xyz.haoduoyu.personal.live;

import android.appwidget.AppWidgetManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.FileOutputStream;
import java.time.Instant;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import xyz.haoduoyu.personal.R;
import static org.junit.Assert.*;

/** Render the same RemoteViews and item templates at fixed launcher sizes on the debug AVD.
 * Signed launcher clicks and actual collection binding are checked separately by widget_device.py. */
@RunWith(AndroidJUnit4.class)
public class WidgetRenderTest {
    @Test public void dailyRunningAndCompact() throws Exception {
        android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
        Context c = test.getTargetContext();
        String date = TodayData.day(Instant.now());
        JSONArray rows = new JSONArray();
        for (String title : new String[]{"整理下周选题","给相机充电","去取快递"}) {
            rows.put(new JSONObject().put("id","t"+rows.length()).put("version",1).put("text",title)
                    .put("tag",rows.length()==0 ? "工作" : "生活"));
        }
        JSONObject snapshot = new JSONObject().put("today",new JSONObject().put("date",date).put("total_seconds",2760));
        try {
            TodayData.prefs(c).edit().clear().putString("date",date).putString("rows",rows.toString())
                    .putLong("updated",System.currentTimeMillis()).putString("focus",snapshot.toString()).commit();
            test.runOnMainSync(() -> {
                draw(c,"daily",352,246,"开始专注");
                draw(c,"compact",176,182,"专注");
            });
            snapshot.put("session",new JSONObject().put("status","running").put("id","synthetic")
                    .put("version",1).put("focused_seconds",1122));
            TodayData.prefs(c).edit().putString("focus",snapshot.toString()).commit();
            test.runOnMainSync(() -> draw(c,"running",352,246,"暂停"));
        } finally {
            TodayData.prefs(c).edit().clear().commit();
        }
    }

    private void draw(Context c,String name,int width,int height,String action) {
        Bundle options = new Bundle();
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH,width);
        options.putInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT,height);
        View root = TodayWidget.content(c,options).apply(c,new FrameLayout(c));
        ListView list = root.findViewById(R.id.live_list);
        JSONArray rows = WidgetTags.filtered(c);
        list.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return rows.length(); }
            @Override public JSONObject getItem(int position) { return rows.optJSONObject(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position,View recycled,ViewGroup parent) {
                return TodayList.itemView(c,getItem(position),TodayData.day(Instant.now()),TodayData.epoch(c)).apply(c,parent);
            }
        });
        float density = c.getResources().getDisplayMetrics().density;
        int w = Math.round(width*density), h = Math.round(height*density);
        root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));
        root.layout(0,0,w,h);
        TextView control = root.findViewById(R.id.live_control);
        assertEquals(action,control.getText().toString());
        assertTrue(list.getChildCount() >= 2);
        assertTrue(root.findViewById(R.id.live_add).getRight() <= w);
        assertEquals("暂停".equals(action),root.findViewById(R.id.live_timer).getVisibility()==View.VISIBLE);
        Bitmap bitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        root.draw(new Canvas(bitmap));
        try (FileOutputStream out = c.openFileOutput("widget-"+name+".png",Context.MODE_PRIVATE)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,out));
        } catch (java.io.IOException failure) { throw new AssertionError(failure); }
        finally { bitmap.recycle(); }
    }
}

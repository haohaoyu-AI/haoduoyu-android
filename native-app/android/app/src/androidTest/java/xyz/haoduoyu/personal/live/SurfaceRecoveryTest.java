package xyz.haoduoyu.personal.live;

import android.content.*;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.work.Data;
import androidx.work.ListenableWorker.Result;
import java.time.Instant;
import java.util.UUID;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import xyz.haoduoyu.personal.pwa.SyntheticBackend;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SurfaceRecoveryTest {
    @Test public void remoteActionsRecordsAndWidgetDraftsRecoverIndependently() throws Exception {
        Context c = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertNotNull(SyntheticBackend.from(c,new Intent().putExtra(SyntheticBackend.EXTRA,"http://127.0.0.1:8797")));
        SharedPreferences prefs = TodayData.prefs(c);
        prefs.edit().clear().commit();
        String id = UUID.randomUUID().toString();
        TodayData.api(c,"/focus/sessions","POST",new JSONObject().put("id",id).put("planned_minutes",1));
        Focus.refresh(c);
        InstrumentationRegistry.getInstrumentation().getUiAutomation().grantRuntimePermission(c.getPackageName(),
                android.Manifest.permission.POST_NOTIFICATIONS);
        Focus.notify(c);
        long deadline = SystemClock.elapsedRealtime()+5000;
        while (!Focus.remoteNoticeVisible(c) && SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(50);
        assertTrue(Focus.remoteNoticeVisible(c));
        Focus.offline(c);
        assertFalse(Focus.read(c,"local-focus").has("id"));
        String snapshot = prefs.getString("focus","");
        JSONObject expired = new JSONObject(snapshot);
        expired.getJSONObject("session").put("focused_seconds",60);
        prefs.edit().putString("focus",expired.toString()).commit();
        Focus.offline(c);
        assertTrue(Focus.read(c,"local-focus").has("id"));
        prefs.edit().remove("local-focus").putString("focus",snapshot).putBoolean("enabled",false).commit();
        Focus.notify(c);
        Focus.offline(c);
        assertTrue(Focus.read(c,"local-focus").has("id"));
        prefs.edit().remove("local-focus").putBoolean("enabled",true).commit();
        Intent action = new Intent().putExtra("id",id).putExtra("version",1L);
        assertTrue(Focus.recordCommand(c,action.putExtra("operation","pause")));
        assertTrue(Focus.recordCommand(c,action.putExtra("operation","finish")));
        Focus.refresh(c);
        JSONObject pending = Focus.read(c,"focus-command");
        assertTrue(pending.has("finish"));
        assertFalse(pending.getJSONObject("finish").getJSONObject("body").has("end_at"));

        String good = UUID.randomUUID().toString();
        JSONObject record = new JSONObject().put("id",good).put("started_at",Instant.now().minusSeconds(3600).toString())
                .put("ended_at",Instant.now().minusSeconds(3540).toString()).put("focused_seconds",60);
        prefs.edit().putString("record-bad","{}").putString("record-"+good,record.toString()).commit();
        assertFalse(Focus.sync(c));
        assertFalse(prefs.contains("record-bad"));
        assertTrue(prefs.contains("rejected-record-bad"));
        assertFalse(Focus.takeFeedback(c).isEmpty());
        assertTrue(Focus.takeFeedback(c).isEmpty());
        assertFalse(prefs.contains("record-"+good));
        assertFalse(prefs.contains("focus-command"));
        assertEquals("finished",TodayData.api(c,"/focus/sessions/"+id,"GET",null).getString("status"));
        assertEquals(60,TodayData.api(c,"/focus/sessions/"+good,"GET",null).getInt("focused_seconds"));
        assertNull(Focus.read(c,"focus").optJSONObject("session"));

        String rejected = UUID.randomUUID().toString();
        Data badInput = new Data.Builder().putString("create",rejected).putString("date","invalid-date")
                .putString("text","保留这段原文").putString("tag","全部").build();
        assertEquals(Result.failure(),WidgetTodoWorker.submit(c,badInput));
        JSONObject draft = Focus.read(c,WidgetTodoWorker.FAILED+rejected);
        assertFalse(draft.getBoolean("created"));
        assertEquals("保留这段原文",draft.getString("text"));
        prefs.edit().putBoolean("widget-todo-created-"+rejected,true).commit();
        WidgetTodoWorker.clearDraft(c,rejected);
        assertFalse(prefs.contains(WidgetTodoWorker.FAILED+rejected));
        assertFalse(prefs.contains("widget-todo-created-"+rejected));

        String todo = UUID.randomUUID().toString();
        Data.Builder input = new Data.Builder().putString("create",todo).putString("date",TodayData.day(Instant.now()))
                .putString("text","widget-recovery-test").putString("tag","不存在的标签");
        assertEquals(Result.failure(),WidgetTodoWorker.submit(c,input.build()));
        assertTrue(Focus.read(c,WidgetTodoWorker.FAILED+todo).getBoolean("created"));
        assertEquals(Result.success(),WidgetTodoWorker.submit(c,input.putString("tag","工作").build()));
        assertFalse(prefs.contains(WidgetTodoWorker.FAILED+todo));
        TodayData.request(c,"/"+todo,new JSONObject().put("version",1).put("completed",true));
        // A wall-clock jump must not change time already spent in this boot.
        JSONObject timer = new JSONObject().put("status","running").put("received",System.currentTimeMillis()+3600000)
                .put("boot",android.provider.Settings.Global.getInt(c.getContentResolver(),"boot_count",-1))
                .put("elapsed",SystemClock.elapsedRealtime()-12000);
        assertTrue(Focus.seconds(c,timer,timer)>=12);
        timer.put("planned_seconds",10);
        assertEquals(10,Focus.seconds(c,timer,timer));
        prefs.edit().putBoolean("enabled",false).commit();
        assertFalse(TodaySurfaces.visible(c));
    }
}

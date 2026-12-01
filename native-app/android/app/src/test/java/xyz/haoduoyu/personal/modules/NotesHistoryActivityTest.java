package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.LooperMode;
import org.robolectric.shadows.ShadowAlertDialog;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

/** Real widgets and local cache; controlled synthetic monthly responses, never production requests. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class NotesHistoryActivityTest {
    private static final String ORIGINAL="SYNTHETIC literal <b>原文</b>\n保留  空格 😀";
    private static final String SCOPE="SYNTHETIC-history-ui";
    private ActivityController<NotesHistoryActivity> controller;
    private NotesHistoryActivity activity;
    private final List<String> paths=new CopyOnWriteArrayList<>();
    private volatile boolean partial,denied;
    @Before public void isolate()throws Exception{
        ModuleRuntime.resetForTests();ModuleRuntime.factory=authenticated->{assertTrue(authenticated);return new ModuleRuntime.Session(new ModuleApi(){
            public JSONObject object(String path){throw new AssertionError("History requires explicit label protocol headers");}
            public JSONArray array(String path){throw new AssertionError("History is one complete month, not daily/page fetching");}
            public JSONObject object(String path,JSONObject headers)throws Exception{assertEquals("3",headers.getString("X-Note-Labels-Version"));assertEquals("1",headers.getString("X-Note-Labels-Archive"));assertTrue(path.matches("/api/v1/note-entries/month\\?month=[0-9]{4}-[0-9]{2}"));paths.add(path);if(denied)throw new ApiClient.ApiException(401,"FORBIDDEN","SYNTHETIC denied");JSONObject value=month(path.substring(path.lastIndexOf('=')+1));if(partial)value.put("complete",false);return value;}
        },SCOPE);};
    }
    @After public void close(){if(controller!=null)controller.pause().stop().destroy();ModuleRuntime.resetForTests();}
    private void start()throws Exception{controller=Robolectric.buildActivity(NotesHistoryActivity.class,new Intent().putExtra("month","2026-11")).setup();activity=controller.get();waitFor(()->activity.refresh.isEnabled()&&paths.size()>0);}
    private static JSONObject month(String selected)throws Exception{
        JSONObject value=NotesHistoryReaderTest.golden();value.put("month",selected);JSONObject day=value.getJSONArray("days").getJSONObject(0);day.put("date",selected+"-04");day.getJSONArray("items").getJSONObject(0).put("text",ORIGINAL);
        JSONObject legacy=new JSONObject().put("entity_id","legacy-life:"+selected+"-03").put("source","legacy_daily_note").put("category","life").put("labels",new JSONArray().put("生活")).put("text","SYNTHETIC legacy body\n保留  空格").put("created_at",JSONObject.NULL).put("updated_at","2026-11-04T08:00:00Z");value.getJSONArray("days").put(new JSONObject().put("date",selected+"-03").put("items",new JSONArray().put(legacy)));return value;
    }
    @Test public void nativeCalendarMonthNavigationCategoryTagAndFullTextFiltersWork()throws Exception{
        start();assertNull(first(activity.getWindow().getDecorView(),WebView.class));assertNotNull(first(activity.getWindow().getDecorView(),ListView.class));assertTrue(all().contains("SYNTHETIC legacy body"));click("工作");assertFalse(all().contains("SYNTHETIC legacy body"));assertFalse(all().contains(ORIGINAL));click("全部");EditText input=first(activity.getWindow().getDecorView(),EditText.class);input.setText("literal");click("搜索");assertTrue(all().contains("SYNTHETIC literal"));assertFalse(all().contains("SYNTHETIC legacy body"));input=first(activity.getWindow().getDecorView(),EditText.class);input.setText("");click("搜索");
        click("标签 · 全部");choose("工作");assertFalse(all().contains("SYNTHETIC literal"));click("上月");waitFor(()->activity.refresh.isEnabled()&&paths.stream().anyMatch(p->p.endsWith("2026-10")));click("2026-10");AlertDialog picker=ShadowAlertDialog.getLatestAlertDialog();first(picker.getWindow().getDecorView(),EditText.class).setText("2026-11");picker.getButton(-1).performClick();waitFor(()->activity.refresh.isEnabled()&&button(activity.getWindow().getDecorView(),"2026-11")!=null);click("月历");AlertDialog calendar=ShadowAlertDialog.getLatestAlertDialog();Button day=byDescription(calendar.getWindow().getDecorView(),"2026-11-04，");assertNotNull(day);day.performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();assertNotNull(button(activity.getWindow().getDecorView(),"2026-11-04 · 查看整月 ×"));assertFalse(calendar.isShowing());
    }
    @Test public void originalCopyIsExactAndDayNavigationContainsOnlyIdentityHints()throws Exception{
        start();clickRow("SYNTHETIC literal");AlertDialog detail=ShadowAlertDialog.getLatestAlertDialog();assertTrue(text(detail.getWindow().getDecorView()).contains(ORIGINAL));detail.getButton(AlertDialog.BUTTON_NEUTRAL).performClick();ClipboardManager clipboard=(ClipboardManager)activity.getSystemService(Context.CLIPBOARD_SERVICE);waitFor(()->clipboard.getPrimaryClip()!=null&&ORIGINAL.contentEquals(clipboard.getPrimaryClip().getItemAt(0).getText()));
        clickRow("SYNTHETIC literal");detail=ShadowAlertDialog.getLatestAlertDialog();detail.getButton(AlertDialog.BUTTON_POSITIVE).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();Intent opened=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(opened);assertEquals(NativeWorkbenchActivity.class.getName(),opened.getComponent().getClassName());assertEquals("2026-11-04",opened.getStringExtra("open_note_date"));assertEquals("life",opened.getStringExtra("open_note_category"));assertEquals("00000000-0000-4000-8000-000000000020",opened.getStringExtra("open_note_source_id"));assertEquals(3,opened.getExtras().size());assertFalse(opened.hasExtra("version"));assertFalse(opened.hasExtra("text"));
        clickRow("SYNTHETIC legacy body");detail=ShadowAlertDialog.getLatestAlertDialog();assertTrue(text(detail.getWindow().getDecorView()).contains("未记录创建时刻"));detail.getButton(AlertDialog.BUTTON_POSITIVE).performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();opened=Shadows.shadowOf(activity).getNextStartedActivity();assertEquals("2026-11-03",opened.getStringExtra("open_note_source_id"));assertEquals("2026-11-03",opened.getStringExtra("open_note_date"));
    }
    @Test public void incompleteRefreshRetainsCompleteCacheAndAuthDenialClosesOriginalDialog()throws Exception{
        start();partial=true;activity.reload();waitFor(()->activity.refresh.isEnabled()&&activity.state.getText().toString().contains("刷新未完成"));assertTrue(all().contains("SYNTHETIC literal"));ModuleCache.Entry saved=new ModuleCache(activity).read(SCOPE,"notes-month:2026-11");assertNotNull(saved);assertTrue(saved.data.complete);assertTrue(saved.data.payload.getBoolean("complete"));clickRow("SYNTHETIC literal");AlertDialog detail=ShadowAlertDialog.getLatestAlertDialog();assertTrue(detail.isShowing());denied=true;activity.reload();waitFor(()->activity.refresh.isEnabled()&&activity.content.getVisibility()!=View.VISIBLE);assertFalse(detail.isShowing());assertFalse(all().contains("SYNTHETIC literal"));assertNotNull(new ModuleCache(activity).read(SCOPE,"notes-month:2026-11"));
    }
    private void choose(String name){AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();ListView choices=d.getListView();for(int i=0;i<choices.getAdapter().getCount();i++)if(name.equals(choices.getAdapter().getItem(i).toString())){choices.performItemClick(choices.getAdapter().getView(i,null,choices),i,i);Shadows.shadowOf(Looper.getMainLooper()).idle();return;}fail("Missing choice "+name);}
    private void click(String title){Button found=button(activity.getWindow().getDecorView(),title);assertNotNull("Missing button "+title,found);found.performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private void clickRow(String phrase){ListView list=first(activity.getWindow().getDecorView(),ListView.class);for(int i=0;i<list.getAdapter().getCount();i++){View row=list.getAdapter().getView(i,null,list);if(list.getAdapter().isEnabled(i)&&text(row).contains(phrase)){list.performItemClick(row,i,i);Shadows.shadowOf(Looper.getMainLooper()).idle();return;}}fail("Missing row "+phrase+" in "+all());}
    private String all(){StringBuilder result=new StringBuilder(text(activity.getWindow().getDecorView()));ListView list=first(activity.getWindow().getDecorView(),ListView.class);if(list!=null)for(int i=0;i<list.getAdapter().getCount();i++)result.append(text(list.getAdapter().getView(i,null,list)));return result.toString();}
    private static String text(View view){StringBuilder text=new StringBuilder();if(view instanceof TextView)text.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)text.append(text(((ViewGroup)view).getChildAt(i)));return text.toString();}
    private static Button button(View view,String title){if(view instanceof Button&&title.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),title);if(found!=null)return found;}return null;}
    private static Button byDescription(View view,String prefix){if(view instanceof Button&&view.getContentDescription()!=null&&view.getContentDescription().toString().startsWith(prefix))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=byDescription(((ViewGroup)view).getChildAt(i),prefix);if(found!=null)return found;}return null;}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private static void waitFor(BooleanSupplier condition)throws Exception{long end=java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime())+8000;do{Shadows.shadowOf(Looper.getMainLooper()).idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime())<end);fail("Synthetic history request did not finish within 8 seconds");}
}

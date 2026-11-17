package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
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
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import static org.junit.Assert.*;

/** Exercises the actual native controls, full bundle cache and failure state with isolated records. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class ReviewActivityTest {
    private ActivityController<ReviewActivity> controller;
    private ReviewActivity activity;
    private final List<String> paths=new CopyOnWriteArrayList<>();
    private final AtomicBoolean offline=new AtomicBoolean();
    @Before public void isolate()throws Exception{
        ModuleRuntime.resetForTests();
        ModuleRuntime.factory=authenticated->{assertTrue(authenticated);return new ModuleRuntime.Session(new ModuleApi(){
            public JSONObject object(String path)throws Exception{paths.add(path);if(offline.get())throw new IOException("SYNTHETIC offline");return response(path);}
            public JSONArray array(String path){throw new AssertionError(path);}
        },"SYNTHETIC-review-ui");};
    }
    @After public void close(){if(controller!=null)controller.pause().stop().destroy();ModuleRuntime.resetForTests();}
    private void start()throws Exception{controller=Robolectric.buildActivity(ReviewActivity.class).setup();activity=controller.get();waitFor(()->activity.refresh.isEnabled()&&paths.size()>=8);}
    @Test public void screenUsesNativeWidgetsAndEightScopedGetCollections()throws Exception{
        start();assertNotNull(first(activity.getWindow().getDecorView(),ListView.class));assertNull(first(activity.getWindow().getDecorView(),WebView.class));assertTrue(all().contains("账号 · V字"));assertTrue(all().contains("发布量"));assertTrue(all().contains("以当前网页算法计算"));assertTrue(paths.stream().anyMatch(p->p.contains("/account-health?account=V%E5%AD%97")));assertFalse(paths.stream().anyMatch(p->p.contains("/overview")));
    }
    @Test public void articleDetailsContainSnapshotsAppliedRulesAndReportWithPercentUnits()throws Exception{
        start();click("文章库");clickRow("SYNTHETIC article");String detail=dialogText();assertTrue(detail.contains("全部快照"));assertTrue(detail.contains("应用规则"));assertTrue(detail.contains("SYNTHETIC rule"));assertTrue(detail.contains("复盘报告"));assertTrue(detail.contains("5.0%"));assertFalse(detail.contains("500.0%"));assertTrue(detail.contains("暂无"));
    }
    @Test public void articleSearchAndVerdictAreInteractiveWithoutLosingDataset()throws Exception{
        start();click("文章库");EditText input=first(activity.getWindow().getDecorView(),EditText.class);input.setText("no matching article");click("搜索");assertTrue(all().contains("没有符合筛选的文章"));input=first(activity.getWindow().getDecorView(),EditText.class);input.setText("SYNTHETIC");click("搜索");assertTrue(all().contains("SYNTHETIC article"));click("全部判断");AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();d.getListView().performItemClick(d.getListView().getAdapter().getView(3,null,d.getListView()),3,3);Shadows.shadowOf(Looper.getMainLooper()).idle();assertTrue(all().contains("没有符合筛选的文章"));
    }
    @Test public void activeHandbookIsDefaultAndHistoricalVersionRemainsReadable()throws Exception{
        start();click("手册");assertTrue(all().contains("SYNTHETIC active handbook"));assertFalse(all().contains("SYNTHETIC draft handbook"));click("版本列表 · 2 版");AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();d.getListView().performItemClick(d.getListView().getAdapter().getView(0,null,d.getListView()),0,0);Shadows.shadowOf(Looper.getMainLooper()).idle();assertTrue(all().contains("SYNTHETIC draft handbook"));assertTrue(all().contains("草稿"));
    }
    @Test public void extrasPresentReadableNoteAndHealthFields()throws Exception{
        start();click("资料");choose(2);clickRow("SYNTHETIC note");assertTrue(dialogText().contains("SYNTHETIC note body"));assertFalse(dialogText().contains("content_hash"));ShadowAlertDialog.getLatestAlertDialog().dismiss();click("资料");choose(3);clickRow("2026-11-04");assertTrue(dialogText().contains("SYNTHETIC platform notice"));assertTrue(dialogText().contains("5.0%"));
    }
    @Test public void failedRefreshPreservesCompleteCachedBundleAndSwitchingAccountClearsOldRows()throws Exception{
        start();offline.set(true);activity.reload();waitFor(()->activity.refresh.isEnabled()&&activity.state.getText().toString().contains("SYNTHETIC offline"));assertTrue(all().contains("发布量"));assertTrue(activity.state.getText().toString().contains("上次完整副本"));offline.set(false);click("账号 · V字");AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();first(d.getWindow().getDecorView(),EditText.class).setText("SYNTHETIC other");d.getButton(AlertDialog.BUTTON_POSITIVE).performClick();waitFor(()->activity.refresh.isEnabled()&&paths.stream().anyMatch(p->p.contains("account=SYNTHETIC+other")));click("文章库");assertFalse(all().contains("SYNTHETIC article"));assertTrue(all().contains("没有符合筛选的文章"));
    }
    private JSONObject response(String path)throws Exception{
        JSONArray rows=new JSONArray();boolean selected=path.contains("account=V%E5%AD%97");
        if(selected&&path.contains("/articles?"))rows.put(record(1).put("title","SYNTHETIC article").put("published_at",Instant.now().minusSeconds(25*3600).toString()).put("applied_rule_ids",new JSONArray().put("rule-one")).put("playbook_version_used",2).put("url","https://example.invalid/article"));
        if(selected&&path.contains("/snapshots?"))rows.put(record(2).put("article_id",id(1)).put("snapshot_date",Instant.now().toString().substring(0,10)).put("age_hours",24).put("reads",1200).put("ctr",5).put("completion_rate",JSONObject.NULL).put("avg_read_seconds",94).put("traffic_sources",new JSONObject().put("recommendation",80)));
        if(selected&&path.contains("/playbooks?")){rows.put(record(3).put("version",2).put("status","active").put("published_on","2026-11-02").put("content_md","# SYNTHETIC active handbook").put("rules",new JSONArray().put(new JSONObject().put("rule_id","rule-one").put("text","SYNTHETIC rule").put("status","kept").put("section","title"))));rows.put(record(4).put("version",3).put("status","draft").put("content_md","SYNTHETIC draft handbook").put("rules",new JSONArray()));}
        if(selected&&path.contains("/reports?"))rows.put(record(5).put("period_type","weekly").put("period_start","2020-01-01").put("period_end","2030-01-01").put("summary_md","SYNTHETIC report summary").put("verdicts",new JSONObject().put(id(1),new JSONObject().put("verdict","爆").put("reason","SYNTHETIC report reason"))));
        if(selected&&path.contains("/notes?"))rows.put(record(6).put("title","SYNTHETIC note").put("kind","insight").put("body_md","SYNTHETIC note body").put("note_date","2026-11-04"));
        if(selected&&path.contains("/account-health?"))rows.put(record(7).put("observed_on","2026-11-04").put("ctr",5).put("judgement","normal").put("platform_notice",new JSONObject().put("text","SYNTHETIC platform notice")));
        return new JSONObject().put("items",rows).put("has_more",false).put("read_revision",42);
    }
    private static JSONObject record(int n)throws Exception{return new JSONObject().put("id",id(n)).put("account","V字").put("content_hash",String.join("",java.util.Collections.nCopies(64,"a")));}
    private static String id(int n){return String.format("00000000-0000-4000-8000-%012d",n);}
    private void choose(int index){AlertDialog d=ShadowAlertDialog.getLatestAlertDialog();d.getListView().performItemClick(d.getListView().getAdapter().getView(index,null,d.getListView()),index,index);Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private void click(String caption){Button b=findButton(activity.getWindow().getDecorView(),caption);assertNotNull("Missing button "+caption,b);b.performClick();Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private void clickRow(String contains){ListView list=first(activity.getWindow().getDecorView(),ListView.class);for(int i=0;i<list.getAdapter().getCount();i++){View row=list.getAdapter().getView(i,null,list);if(list.getAdapter().isEnabled(i)&&text(row).contains(contains)){list.performItemClick(row,i,i);Shadows.shadowOf(Looper.getMainLooper()).idle();return;}}fail("Missing native row "+contains+" in "+all());}
    private String all(){View root=activity.getWindow().getDecorView();StringBuilder result=new StringBuilder(text(root));ListView list=first(root,ListView.class);if(list!=null)for(int i=0;i<list.getAdapter().getCount();i++)result.append(text(list.getAdapter().getView(i,null,list)));return result.toString();}
    private static String dialogText(){return text(ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView());}
    private static String text(View view){StringBuilder value=new StringBuilder();if(view instanceof TextView)value.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)value.append(text(((ViewGroup)view).getChildAt(i)));return value.toString();}
    private static Button findButton(View root,String caption){if(root instanceof Button&&caption.contentEquals(((Button)root).getText()))return(Button)root;if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){Button found=findButton(((ViewGroup)root).getChildAt(i),caption);if(found!=null)return found;}return null;}
    private static <T extends View>T first(View root,Class<T> kind){if(kind.isInstance(root))return kind.cast(root);if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){T found=first(((ViewGroup)root).getChildAt(i),kind);if(found!=null)return found;}return null;}
    private static void waitFor(BooleanSupplier condition)throws Exception{long end=java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime()+8000;do{Shadows.shadowOf(Looper.getMainLooper()).idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime()<end);fail("Synthetic module request did not finish within 8 seconds");}
}

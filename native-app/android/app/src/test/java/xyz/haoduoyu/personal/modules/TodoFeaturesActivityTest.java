package xyz.haoduoyu.personal.modules;

import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.content.Intent;
import android.graphics.Rect;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.os.Handler;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.Consumer;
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
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.JsonUtil;
import static org.junit.Assert.*;

/** UI-only native bridge tests. Business persistence/transport is covered by TodoFeaturesTest. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class TodoFeaturesActivityTest {
    private static final String DATE="2026-11-04",TEMPLATE="00000000-0000-4000-8000-000000000001",TODO="00000000-0000-4000-8000-000000000002";
    private TodoFeaturesActivity.Provider previous;
    private ActivityController<TodoFeaturesActivity> controller;
    private Fake bridge;
    @Before public void prepare()throws Exception{bridge=new Fake();previous=TodoFeaturesActivity.provider;TodoFeaturesActivity.provider=activity->bridge;}
    @After public void stop(){if(controller!=null)controller.pause().stop().destroy();TodoFeaturesActivity.provider=previous;Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private TodoFeaturesActivity launch(){Intent intent=new Intent().putExtra(TodoFeaturesActivity.EXTRA_DATE,DATE);controller=Robolectric.buildActivity(TodoFeaturesActivity.class,intent).create().start().resume().visible();idle();return controller.get();}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void choose(AlertDialog dialog,int position){ListView list=dialog.getListView();list.performItemClick(list.getAdapter().getView(position,null,list),position,position);idle();}
    private static <T> T field(Object object,String name,Class<T> type)throws Exception{for(Class<?> c=object.getClass();c!=null;c=c.getSuperclass())try{java.lang.reflect.Field f=c.getDeclaredField(name);f.setAccessible(true);return type.cast(f.get(object));}catch(NoSuchFieldException next){}throw new NoSuchFieldException(name);}
    private static int webViews(View view){int n=view instanceof WebView?1:0;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)n+=webViews(((ViewGroup)view).getChildAt(i));return n;}
    private static EditText editor(View root){if(root instanceof EditText)return (EditText)root;if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){EditText found=editor(((ViewGroup)root).getChildAt(i));if(found!=null)return found;}return null;}
    @Test public void nativePageShowsCompleteTemplatesAndDateWithoutConstructingAWebView()throws Exception{
        TodoFeaturesActivity page=launch();assertEquals(0,webViews(page.getWindow().getDecorView()));
        assertTrue(field(page,"dateButton",Button.class).getText().toString().contains(DATE));
        assertEquals(1,bridge.calls.size());assertEquals("refresh",bridge.calls.get(0).getString("action"));
        ListView list=field(page,"list",ListView.class);assertEquals(2,list.getAdapter().getCount());
        View row=list.getAdapter().getView(list.getHeaderViewsCount(),null,list);assertTrue(((TextView)((ViewGroup)row).getChildAt(0)).getText().toString().contains("原常用正文"));
        assertTrue(((TextView)((ViewGroup)row).getChildAt(1)).getText().toString().contains("近30天已完成 3 天"));
    }
    @Test public void selectingHideRecordsLocalChoiceAndExplicitModeCommandWithoutRemovingRows()throws Exception{
        TodoFeaturesActivity page=launch();field(page,"modeButton",Button.class).performClick();choose(ShadowAlertDialog.getLatestAlertDialog(),1);
        assertEquals("hide",bridge.model.getString("local_mode"));assertEquals("mode",bridge.last().getString("action"));assertEquals("hide",bridge.last().getJSONObject("args").getString("mode"));
        assertTrue(field(page,"modeButton",Button.class).getText().toString().contains("本机选择待确认"));assertEquals(1,bridge.model.getJSONArray("templates").length());assertEquals(1,bridge.model.getJSONObject("day").getJSONArray("items").length());
    }
    @Test public void templateUseKeepsSelectedDateAndRenameKeepsTheCapturedVersion()throws Exception{
        TodoFeaturesActivity page=launch();ListView list=field(page,"list",ListView.class);
        list.performItemClick(list.getAdapter().getView(list.getHeaderViewsCount(),null,list),list.getHeaderViewsCount(),0);idle();choose(ShadowAlertDialog.getLatestAlertDialog(),0);
        assertEquals("use",bridge.last().getString("action"));assertEquals(TEMPLATE,bridge.last().getJSONObject("args").getString("id"));assertEquals(DATE,bridge.last().getJSONObject("args").getString("date"));
        list.performItemClick(list.getAdapter().getView(list.getHeaderViewsCount(),null,list),list.getHeaderViewsCount(),0);idle();choose(ShadowAlertDialog.getLatestAlertDialog(),1);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();EditText input=editor(dialog.getWindow().getDecorView());assertNotNull(input);input.setText("修改后的原文");dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
        assertEquals("rename",bridge.last().getString("action"));assertEquals(7,bridge.last().getJSONObject("args").getLong("version"));assertEquals("修改后的原文",bridge.last().getJSONObject("args").getString("text"));
    }
    @Test public void alreadyAddedTemplateCannotDispatchAnotherUseCommand()throws Exception{
        bridge.model.getJSONObject("day").getJSONArray("items").getJSONObject(0).put("template_id",TEMPLATE).put("template_version",7).put("template_active",true);
        TodoFeaturesActivity page=launch();ListView list=field(page,"list",ListView.class);list.performItemClick(list.getAdapter().getView(list.getHeaderViewsCount(),null,list),list.getHeaderViewsCount(),0);idle();
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertTrue(dialog.getListView().getAdapter().getItem(0).toString().contains("已添加"));choose(dialog,0);assertEquals(1,bridge.calls.size());
    }
    @Test public void accessDenialHidesRemoteCopyAndCannotOfferItThroughAnotherRender()throws Exception{
        bridge.failure=new ApiClient.ApiException(403,"DENIED","synthetic denied");TodoFeaturesActivity page=launch();assertEquals(View.INVISIBLE,field(page,"content",android.widget.LinearLayout.class).getVisibility());
        assertEquals(View.GONE,field(page,"offlineButton",Button.class).getVisibility());
        java.lang.reflect.Method render=TodoFeaturesActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(page);
        assertEquals(View.GONE,field(page,"offlineButton",Button.class).getVisibility());assertEquals(View.INVISIBLE,field(page,"content",android.widget.LinearLayout.class).getVisibility());
    }
    private static void selectDate(TodoFeaturesActivity page,int day)throws Exception{
        field(page,"dateButton",Button.class).performClick();
        DatePickerDialog picker=(DatePickerDialog)ShadowAlertDialog.getLatestAlertDialog();
        picker.updateDate(2026,10,day);picker.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
    }
    @Test public void changingDateDuringRefreshWaitsForTheSelectedDateBeforeVerifying()throws Exception{
        bridge.delayed=true;TodoFeaturesActivity page=launch();selectDate(page,5);
        assertEquals(1,bridge.calls.size());assertFalse(field(page,"verified",Boolean.class));
        assertFalse(bridge.futures.get(0).isCancelled());bridge.completeNext();idle();
        assertEquals(2,bridge.calls.size());assertEquals("2026-11-05",bridge.last().getJSONObject("args").getString("date"));
        assertFalse("A response must not verify B",field(page,"verified",Boolean.class));
        assertFalse(field(page,"showCopy",Boolean.class));assertTrue(field(page,"busy",Boolean.class));
        bridge.completeNext();idle();assertTrue(field(page,"verified",Boolean.class));assertFalse(field(page,"busy",Boolean.class));
        assertEquals(2,bridge.calls.size());
    }
    @Test public void unauthorizedRefreshClearsPendingDateWithoutAutomaticallyRetrying()throws Exception{
        assertDeniedRefreshClearsPendingDate(401);
    }
    @Test public void forbiddenRefreshClearsPendingDateWithoutAutomaticallyRetrying()throws Exception{
        assertDeniedRefreshClearsPendingDate(403);
    }
    private void assertDeniedRefreshClearsPendingDate(int status)throws Exception{
        bridge.delayed=true;TodoFeaturesActivity page=launch();selectDate(page,5);
        assertEquals(1,bridge.calls.size());assertEquals(DATE,bridge.last().getJSONObject("args").getString("date"));
        assertTrue(field(page,"refreshPending",Boolean.class));assertTrue(field(page,"busy",Boolean.class));
        bridge.failure=new ApiClient.ApiException(status,"DENIED","synthetic denied");bridge.completeNext();idle();
        assertEquals("Access denial must not automatically refresh B",1,bridge.calls.size());
        assertTrue(bridge.pending.isEmpty());assertFalse(bridge.futures.get(0).isCancelled());
        assertEquals("2026-11-05",field(page,"date",String.class));
        assertFalse(field(page,"refreshPending",Boolean.class));assertFalse(field(page,"busy",Boolean.class));
        assertFalse(field(page,"verified",Boolean.class));assertFalse(field(page,"showCopy",Boolean.class));
        assertTrue(field(page,"accessDenied",Boolean.class));
        assertEquals(View.GONE,field(page,"offlineButton",Button.class).getVisibility());
        assertEquals(View.INVISIBLE,field(page,"content",android.widget.LinearLayout.class).getVisibility());
        // A later render must not expose the retained copy or dispatch the abandoned refresh.
        java.lang.reflect.Method render=TodoFeaturesActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(page);idle();
        assertEquals(1,bridge.calls.size());assertFalse(field(page,"verified",Boolean.class));
        assertEquals(View.GONE,field(page,"offlineButton",Button.class).getVisibility());
        assertEquals(View.INVISIBLE,field(page,"content",android.widget.LinearLayout.class).getVisibility());
    }
    @Test public void rapidDateChangesCoalesceIntoOnlyTheLatestRefresh()throws Exception{
        bridge.delayed=true;TodoFeaturesActivity page=launch();selectDate(page,5);selectDate(page,6);
        assertEquals(1,bridge.calls.size());bridge.completeNext();idle();
        assertEquals(2,bridge.calls.size());assertEquals("2026-11-06",bridge.last().getJSONObject("args").getString("date"));
        assertFalse(field(page,"verified",Boolean.class));assertFalse(field(page,"showCopy",Boolean.class));
        bridge.completeNext();idle();assertTrue(field(page,"verified",Boolean.class));
        assertTrue(field(page,"dateButton",Button.class).getText().toString().contains("2026-11-06"));
        assertEquals(2,bridge.calls.size());for(Future<?> task:bridge.futures)assertFalse(task.isCancelled());
    }
    @Test public void changingDateDuringWriteDoesNotCancelOrReplayTheWrite()throws Exception{
        TodoFeaturesActivity page=launch();bridge.delayed=true;
        field(page,"modeButton",Button.class).performClick();choose(ShadowAlertDialog.getLatestAlertDialog(),1);
        assertEquals("mode",bridge.last().getString("action"));selectDate(page,5);
        assertEquals(2,bridge.calls.size());assertFalse(bridge.futures.get(1).isCancelled());
        bridge.completeNext();idle();assertEquals(3,bridge.calls.size());
        assertEquals("refresh",bridge.last().getString("action"));assertEquals("2026-11-05",bridge.last().getJSONObject("args").getString("date"));
        assertFalse(field(page,"verified",Boolean.class));bridge.completeNext();idle();
        assertTrue(field(page,"verified",Boolean.class));assertEquals(3,bridge.calls.size());
        assertEquals("mode",bridge.calls.get(1).getString("action"));assertFalse(bridge.futures.get(1).isCancelled());
    }
    private static Button namedButton(View root,String name){
        if(root instanceof Button&&name.contentEquals(((Button)root).getText()))return (Button)root;
        if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){Button b=namedButton(((ViewGroup)root).getChildAt(i),name);if(b!=null)return b;}return null;
    }
    private static String pageText(View root){StringBuilder result=new StringBuilder();if(root instanceof TextView)result.append(((TextView)root).getText());if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++)result.append("\n").append(pageText(((ViewGroup)root).getChildAt(i)));return result.toString();}
    private static void tapRow(TodoFeaturesActivity page,int position)throws Exception{ListView list=field(page,"list",ListView.class);int actual=position+list.getHeaderViewsCount();list.performItemClick(list.getAdapter().getView(actual,null,list),actual,position);idle();}

    @Test public void archiveIsTheDefaultReversibleActionAndCancelDoesNotSubmit()throws Exception{
        TodoFeaturesActivity page=launch();tapRow(page,0);AlertDialog menu=ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(menu.getListView().getAdapter().getItem(2).toString().contains("归档"));assertFalse(menu.getListView().getAdapter().getItem(2).toString().contains("删除"));choose(menu,2);
        AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();assertTrue(pageText(confirm.getWindow().getDecorView()).contains("之后可恢复"));confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();assertEquals(1,bridge.calls.size());
        tapRow(page,0);choose(ShadowAlertDialog.getLatestAlertDialog(),2);confirm=ShadowAlertDialog.getLatestAlertDialog();confirm.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
        assertEquals("archive",bridge.last().getString("action"));assertEquals(TEMPLATE,bridge.last().getJSONObject("args").getString("id"));assertEquals(7,bridge.last().getJSONObject("args").getLong("version"));
    }

    @Test public void archivedListOffersRestoreOnlyAndTogglingNeverWrites()throws Exception{
        JSONObject archived=JsonUtil.copy(bridge.model.getJSONArray("templates").getJSONObject(0));archived.put("version",8).put("archived_at","2026-11-04T08:00:00Z");bridge.model.put("templates",new JSONArray()).put("archived_templates",new JSONArray().put(archived));
        TodoFeaturesActivity page=launch();field(page,"archiveButton",Button.class).performClick();idle();assertEquals(1,bridge.calls.size());tapRow(page,0);
        AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();assertNull(dialog.getListView());assertEquals("恢复",dialog.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();assertEquals("restore",bridge.last().getString("action"));assertEquals(8,bridge.last().getJSONObject("args").getLong("version"));
        field(page,"archiveButton",Button.class).performClick();idle();assertEquals(2,bridge.calls.size());
    }

    @Test public void websitePreferenceExplainsHomepageLocalPriorityAndIndependentCatalog()throws Exception{
        TodoFeaturesActivity page=launch();String content=pageText(page.getWindow().getDecorView());assertTrue(content.contains("网站常用与显示"));assertTrue(content.contains("不自动合并或迁移"));assertTrue(content.contains("本机显示方式优先"));assertTrue(content.contains("不自动双向同步"));
    }

    @Test public void archiveConfirmationRetainsItsOriginalSourceAndVersionAcrossRenders()throws Exception{
        TodoFeaturesActivity page=launch();JSONObject original=JsonUtil.copy(bridge.model.getJSONObject("target"));tapRow(page,0);choose(ShadowAlertDialog.getLatestAlertDialog(),2);AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        bridge.model.put("target",new JSONObject().put("scope_id","different synthetic source"));bridge.model.getJSONArray("templates").getJSONObject(0).put("version",99);
        java.lang.reflect.Method render=TodoFeaturesActivity.class.getDeclaredMethod("render");render.setAccessible(true);render.invoke(page);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();assertEquals(7,bridge.last().getJSONObject("args").getLong("version"));assertTrue(JsonUtil.equal(original,bridge.last().getJSONObject("args").getJSONObject("source_target")));
    }

    @Test public void longEditorRotationRetainsTextVersionAndSourceWithoutSubmitting()throws Exception{
        TodoFeaturesActivity page=launch();tapRow(page,0);choose(ShadowAlertDialog.getLatestAlertDialog(),1);AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();
        String longText=String.join("",java.util.Collections.nCopies(498,"字"))+"尾末";editor(dialog.getWindow().getDecorView()).setText(longText);JSONObject original=JsonUtil.copy(bridge.model.getJSONObject("target"));
        Bundle saved=new Bundle();controller.saveInstanceState(saved).pause().stop().destroy();controller=null;assertEquals(1,bridge.calls.size());
        bridge.model.put("target",new JSONObject().put("scope_id","new synthetic source"));bridge.model.getJSONArray("templates").getJSONObject(0).put("version",99);
        controller=Robolectric.buildActivity(TodoFeaturesActivity.class,new Intent().putExtra(TodoFeaturesActivity.EXTRA_DATE,DATE)).create(saved).start().resume().visible();idle();
        dialog=ShadowAlertDialog.getLatestAlertDialog();assertEquals(longText,editor(dialog.getWindow().getDecorView()).getText().toString());assertEquals(2,bridge.calls.size());for(JSONObject call:bridge.calls)assertEquals("refresh",call.getString("action"));
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();assertEquals("rename",bridge.last().getString("action"));assertEquals(longText,bridge.last().getJSONObject("args").getString("text"));assertEquals(7,bridge.last().getJSONObject("args").getLong("version"));assertTrue(JsonUtil.equal(original,bridge.last().getJSONObject("args").getJSONObject("source_target")));
    }

    @Test public void doubleSaveAndLeavingDuringRequestDoNotRepeatOrReplayIt()throws Exception{
        TodoFeaturesActivity page=launch();Button create=namedButton(page.getWindow().getDecorView(),"新增网站常用");assertNotNull(create);create.performClick();idle();AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();editor(dialog.getWindow().getDecorView()).setText("只提交一次");bridge.delayed=true;
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();assertEquals(2,bridge.calls.size());assertEquals("create",bridge.last().getString("action"));
        controller.pause();bridge.completeNext();idle();controller.resume();idle();assertEquals(3,bridge.calls.size());assertEquals("refresh",bridge.last().getString("action"));assertEquals("create",bridge.calls.get(1).getString("action"));assertFalse(field(page,"verified",Boolean.class));
    }

    @Test public void cancelledAndBackDismissedEditorsNeverSave()throws Exception{
        TodoFeaturesActivity page=launch();namedButton(page.getWindow().getDecorView(),"新增网站常用").performClick();idle();AlertDialog dialog=ShadowAlertDialog.getLatestAlertDialog();editor(dialog.getWindow().getDecorView()).setText("取消不上传");dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();assertEquals(1,bridge.calls.size());assertFalse(field(page,"editorOpen",Boolean.class));
        namedButton(page.getWindow().getDecorView(),"新增网站常用").performClick();idle();dialog=ShadowAlertDialog.getLatestAlertDialog();editor(dialog.getWindow().getDecorView()).setText("返回不上传");dialog.onBackPressed();idle();assertEquals(1,bridge.calls.size());assertFalse(field(page,"editorOpen",Boolean.class));
    }

    @Test public void oldOfflineActiveOnlyCopyNeverClaimsThereAreNoArchivedTemplates()throws Exception{
        bridge.model.remove("catalog_checked");bridge.model.remove("archived_templates");bridge.failure=new java.io.IOException("SYNTHETIC offline");
        TodoFeaturesActivity page=launch();field(page,"offlineButton",Button.class).performClick();idle();ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick();idle();
        field(page,"archiveButton",Button.class).performClick();idle();ListView list=field(page,"list",ListView.class);View row=list.getAdapter().getView(list.getHeaderViewsCount(),null,list);
        assertTrue(pageText(row).contains("尚未完整读取网站归档目录"));assertFalse(pageText(row).contains("还没有网站已归档"));assertEquals(1,bridge.calls.size());
    }

    @Test @Config(qualifiers="w320dp-h640dp-mdpi")
    public void narrowLargeTextCatalogAndArchivedActionsRemainScrollableAndReachable()throws Exception{assertCatalogGeometry(320,640,1.3f);}

    @Test @Config(qualifiers="w640dp-h360dp-land-mdpi")
    public void landscapeCatalogAndArchivedActionsRemainScrollableAndReachable()throws Exception{assertCatalogGeometry(640,360,1.3f);}

    private void assertCatalogGeometry(int width,int height,float scale)throws Exception{
        TodoFeaturesActivity page=launch();Configuration config=new Configuration(page.getResources().getConfiguration());config.fontScale=scale;
        DisplayMetrics metrics=page.getResources().getDisplayMetrics();metrics.scaledDensity=metrics.density*scale;page.getResources().updateConfiguration(config,metrics);
        // Recreate after applying fontScale so every programmatic TextView receives the larger sp size.
        Bundle saved=new Bundle();controller.saveInstanceState(saved).pause().stop().destroy();controller=null;
        controller=Robolectric.buildActivity(TodoFeaturesActivity.class,new Intent().putExtra(TodoFeaturesActivity.EXTRA_DATE,DATE)).create(saved).start().resume().visible();idle();page=controller.get();
        ListView list=field(page,"list",ListView.class);View root=page.getWindow().getDecorView();layoutPage(root,width,height);assertEquals(14f*scale,field(page,"state",TextView.class).getTextSize(),0.2f);
        assertTrue("Catalog must retain a usable scrolling viewport: "+list.getHeight(),list.getHeight()>=96);
        list.setSelectionFromTop(list.getHeaderViewsCount(),0);idle();layoutPage(root,width,height);
        View active=list.getChildAt(list.getHeaderViewsCount()-list.getFirstVisiblePosition());assertNotNull(active);Rect visible=new Rect();assertTrue("Active item must be visibly reachable",active.getGlobalVisibleRect(visible));assertTrue(visible.height()>=48);
        tapRow(page,0);choose(ShadowAlertDialog.getLatestAlertDialog(),2);AlertDialog confirm=ShadowAlertDialog.getLatestAlertDialog();assertEquals("归档",confirm.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();
        Button archive=field(page,"archiveButton",Button.class);
        // Scroll real list content rather than selecting the disabled header (which skips to row 1).
        for(int n=0;n<20;n++){list.scrollListBy(-Math.max(1,list.getHeight()/2));layoutPage(root,width,height);}
        for(int n=0;n<20&&(!archive.getGlobalVisibleRect(visible)||visible.height()<48);n++){list.scrollListBy(Math.max(1,list.getHeight()/2));layoutPage(root,width,height);}
        assertTrue("Archived toggle must be visibly reachable",archive.getGlobalVisibleRect(visible));assertTrue(visible.height()>=48);
        JSONObject archived=JsonUtil.copy(bridge.model.getJSONArray("templates").getJSONObject(0));archived.put("archived_at","2026-11-04T08:00:00Z");bridge.model.put("archived_templates",new JSONArray().put(archived));archive.performClick();idle();layoutPage(root,width,height);
        list.setSelectionFromTop(list.getHeaderViewsCount(),0);idle();layoutPage(root,width,height);View archivedView=list.getChildAt(list.getHeaderViewsCount()-list.getFirstVisiblePosition());assertNotNull(archivedView);assertTrue("Archived item must be visibly reachable",archivedView.getGlobalVisibleRect(visible));assertTrue(visible.height()>=48);
        tapRow(page,0);confirm=ShadowAlertDialog.getLatestAlertDialog();assertEquals("恢复",confirm.getButton(AlertDialog.BUTTON_POSITIVE).getText().toString());confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick();idle();
        for(JSONObject call:bridge.calls)assertEquals("Geometry/cancel checks must never dispatch a mutation","refresh",call.getString("action"));
    }
    private static void layoutPage(View root,int width,int height){root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height);idle();}

    private static final class Fake implements TodoFeaturesActivity.Bridge {
        final JSONObject model=new JSONObject();final List<JSONObject> calls=new ArrayList<>();Exception failure;
        boolean delayed;final List<Runnable> pending=new ArrayList<>();final List<CompletableFuture<Void>> futures=new ArrayList<>();
        void completeNext(){assertFalse("No delayed bridge call",pending.isEmpty());pending.remove(0).run();}
        Fake()throws Exception{
            model.put("target",new JSONObject().put("scope_id","original synthetic source")).put("archived_templates",new JSONArray());
            model.put("catalog_checked",true).put("templates_known",true).put("effective_mode","strike").put("message","合成完整副本").put("operations",new JSONArray());
            model.put("templates",new JSONArray().put(new JSONObject().put("id",TEMPLATE).put("text","原常用正文").put("version",7).put("completed_days",3).put("habit_status","todo")));
            model.put("day",new JSONObject().put("date",DATE).put("items",new JSONArray().put(new JSONObject().put("id",TODO).put("date",DATE).put("text","已有事项").put("version",2).put("completed",false).put("deleted_at",JSONObject.NULL))));
        }
        public JSONObject view(String date){return JsonUtil.copy(model);}
        public void localMode(String mode)throws Exception{model.put("local_mode",mode).put("effective_mode",mode);}
        public Future<?> run(String action,JSONObject args,Runnable success,Consumer<Exception> fail){
            try{calls.add(new JSONObject().put("action",action).put("args",JsonUtil.copy(args)));}catch(Exception impossible){throw new AssertionError(impossible);}
            CompletableFuture<Void> future=new CompletableFuture<>();futures.add(future);
            Runnable complete=()->{future.complete(null);if(failure!=null)fail.accept(failure);else success.run();};
            if(delayed)pending.add(complete);else new Handler(Looper.getMainLooper()).post(complete);return future;
        }
        JSONObject last(){return calls.get(calls.size()-1);}
    }
}

package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ListView;
import android.widget.PopupMenu;
import android.widget.Spinner;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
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
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowPopupMenu;
import xyz.haoduoyu.personal.NativeNavigation;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

/** Native local-first controls and SAF / optional GETs. No real network, identity or production data. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativeContentReviewActivityTest {
    private ActivityController<NativeContentReviewActivity> controller;
    private ModuleData fixture;
    private ProxySelector priorProxy;
    private final AtomicInteger identityCalls=new AtomicInteger();
    private final List<String> paths=new CopyOnWriteArrayList<>();
    private final AtomicReference<Exception> readFailure=new AtomicReference<>();
    private final AtomicReference<CountDownLatch> gate=new AtomicReference<>();
    @Before public void syntheticOnly()throws Exception {
        ModuleRuntime.resetForTests();NativeContentReviewActivity.clock=()->"2026-11-04T08:00:00Z";
        NativeContentReviewActivity.remoteLoader=(owner,key,fetcher,callback)->ModuleRuntime.get(owner).load(key,true,fetcher,callback);
        fixture=ContentReviewLocalStoreTest.dataset();new ContentReviewLocalStore(RuntimeEnvironment.getApplication()).save("V字",fixture,12,"user_import");
        priorProxy=ProxySelector.getDefault();ProxySelector.setDefault(new ProxySelector(){public List<Proxy> select(URI uri){throw new AssertionError("No production network: "+uri.getHost());}public void connectFailed(URI uri,SocketAddress target,IOException error){}});
        ModuleRuntime.factory=authenticated->{identityCalls.incrementAndGet();assertTrue(authenticated);return new ModuleRuntime.Session(new ModuleApi(){public JSONArray array(String path){throw new AssertionError("Review uses object GET pages only");}public JSONObject object(String path)throws Exception{paths.add(path);CountDownLatch wait=gate.get();if(wait!=null&&!wait.await(10,TimeUnit.SECONDS))throw new IOException("Synthetic timeout");if(readFailure.get()!=null)throw readFailure.get();if(path.startsWith("/api/v1/review/ai/tags?"))return new JSONObject().put("account","V字").put("dimensions",new JSONArray()).put("tags",new JSONObject());if(path.startsWith("/api/v1/review/prompts/current?"))return new JSONObject().put("items",new JSONArray()).put("has_more",false).put("read_revision",42);for(String resource:ReviewReader.RESOURCES)if(path.startsWith("/api/v1/review/"+resource+"?"))return ReviewReaderTest.goldenPage(resource);throw new AssertionError(path);}},"synthetic-current-review-owner");};
    }
    @After public void cleanup(){CountDownLatch wait=gate.get();if(wait!=null)wait.countDown();if(controller!=null)controller.pause().stop().destroy();ModuleRuntime.resetForTests();NativeContentReviewActivity.clock=()->java.time.Instant.now().toString();NativeContentReviewActivity.remoteLoader=(owner,key,fetcher,callback)->ModuleRuntime.get(owner).load(key,true,fetcher,callback);ProxySelector.setDefault(priorProxy);}

    @Test public void opensCompleteDeviceDataWithoutNetworkOrIdentityAndUsesCurrentCatalog()throws Exception {
        launch(null);loaded();assertEquals(0,identityCalls.get());assertTrue(paths.isEmpty());assertFalse(NativeContentReviewRenderTest.hasWebView(root()));
        assertTrue(byTag("native_tab_review").isSelected());assertNull(byTag("native_tab_memo"));assertNull(byTag("native_tab_media"));
        assertNotNull(byTag("review_stat_5"));assertNull(byTag("review_article_list"));assertFalse(text().contains("近 24 小时"));assertFalse(text().contains("文章库"));
    }
    @Test public void noDatasetIsUnknownInsteadOfFakeZeroAndOffersExplicitLocalImport()throws Exception {
        File dir=new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-content-review-v1");for(File file:dir.listFiles())assertTrue(file.delete());
        launch(null);NativeContentReviewRenderTest.waitFor(()->text().contains("本机尚无“V字”"));assertNull(byTag("review_stats"));assertTrue(text().contains("不能计算发文数"));assertNotNull(button("导入本机复盘 JSON"));assertEquals(0,identityCalls.get());
    }
    @Test public void thisAndLastWeekMatchCurrentPureMetricsWithoutHttp()throws Exception {
        launch(null);loaded();((Spinner)byTag("review_week")).setSelection(1);idle();assertEquals("last",field("range"));
        JSONObject expected=ReviewMetrics.overview(fixture.payload,"V字","last",NativeContentReviewActivity.clock.now());
        assertTrue(NativeContentReviewRenderTest.text(byTag("review_stat_0")).contains(expected.optInt("count")+" 篇"));assertTrue(paths.isEmpty());
    }
    @Test public void cockpitSwitchesFromRankedArticlesToThirtyDayTrendsAndRestoresThePeriod() throws Exception {
        launch(null);
        loaded();
        assertNotNull(byTag("review_chart_QUADRANT"));
        assertTrue(NativeContentReviewRenderTest.text(byTag("review_stat_0")).contains("较上周"));
        ListView ranking = (ListView) byTag("review_trend_ranking");
        assertNotNull(ranking);
        ranking.getAdapter().getView(0, null, ranking).performClick();
        assertNotNull(byTag("review_traffic_card"));
        controller.get().onBackPressed();
        ((Spinner) byTag("review_week")).setSelection(2);
        idle();
        assertNull(byTag("review_chart_QUADRANT"));
        assertNotNull(byTag("review_chart_READS"));
        assertNotNull(byTag("review_chart_CTR"));
        assertTrue(NativeContentReviewRenderTest.text(byTag("review_stat_0")).contains("较前30天"));
        recreate();
        loaded();
        assertEquals("30d", field("range"));
        assertNotNull(byTag("review_chart_CTR"));
        assertTrue(paths.isEmpty());
    }

    @Test public void articleFiltersAreLocalAfterSelectingArticleDetails()throws Exception {
        launch(null);loaded();byTag("review_secondary_articles").performClick();measure();ListView list=(ListView)byTag("review_article_list");assertEquals(4,list.getAdapter().getCount());
        ((Spinner)byTag("review_verdict_filter")).setSelection(1);idle();measure();list=(ListView)byTag("review_article_list");assertEquals(1,list.getAdapter().getCount());
        ((Spinner)byTag("review_article_range")).setSelection(2);idle();assertEquals("all",field("articleRange"));assertEquals(0,identityCalls.get());
    }
    @Test public void metricColumnsPersistWithCompactCardsAfterRecreation() throws Exception {
        launch(null);
        loaded();
        byTag("review_secondary_articles").performClick();
        button("显示指标").performClick();
        ((CheckBox) byTag("review_column_ctr")).setChecked(true);
        idle();
        controller.get().onBackPressed();
        Bundle saved = recreate();
        loaded();
        assertNull(byTag("review_wide_metrics"));
        button("显示指标").performClick();
        assertTrue(((CheckBox) byTag("review_column_ctr")).isChecked());
        assertFalse(saved.toString().contains("SYNTHETIC"));
        assertEquals(0, identityCalls.get());
    }

    @Test public void multipleMetricsUseTwoColumnsWithFullWidthClickableTitles() throws Exception {
        launch(null);
        loaded();
        assertNull(byTag("review_fullscreen"));
        byTag("review_secondary_articles").performClick();
        byTag("review_fullscreen").performClick();
        button("显示指标").performClick();
        ((CheckBox) byTag("review_column_ctr")).setChecked(true);
        idle();
        controller.get().onBackPressed();
        measure();
        assertNull(byTag("review_wide_metrics"));
        ListView rows = (ListView) byTag("review_article_list");
        View article = rows.getChildAt(0);
        assertNotNull(article);
        Button title = article.findViewWithTag("review_article_title");
        assertEquals(android.view.ViewGroup.LayoutParams.MATCH_PARENT, title.getLayoutParams().width);
        assertNull(title.getEllipsize());
        assertTrue(title.getMeasuredHeight() >= 44);
        ViewGroup pair = article.findViewWithTag("review_metric_pair");
        assertEquals(2, pair.getChildCount());
        assertTrue(NativeContentReviewRenderTest.text(pair).contains("阅读"));
        assertTrue(NativeContentReviewRenderTest.text(pair).contains("CTR"));
        assertNotNull(byTag("review_collapse_dock"));
        assertTrue(title.performClick());
        assertNotNull(byTag("review_sheet"));
        assertEquals(0, identityCalls.get());
    }
    @Test public void fullscreenBackThenCollapseRetainsFiltersAndCurrentBottomNav()throws Exception {
        launch(null);loaded();byTag("review_secondary_articles").performClick();byTag("review_fullscreen").performClick();measure();assertTrue(shell().isFullscreen());assertNotNull(byTag("review_article_list"));
        controller.get().onBackPressed();assertFalse(shell().isFullscreen());assertNotNull(byTag("review_article_list"));button("收起文章列表 ↑").performClick();assertNull(byTag("review_article_list"));assertTrue(byTag("native_tab_review").isSelected());
    }
    @Test public void articleDetailUsesLatestRecordedTrafficNot24hAggregateAndNeedsNoGet()throws Exception {
        launch(null);loaded();openObserved();assertNotNull(byTag("review_sheet"));assertTrue(text().contains("SYNTHETIC observed article"));assertTrue(text().contains("1,800"));
        assertTrue(text().contains("数据日期 2026-11-04"));assertTrue(text().contains("平均阅读完成率"));assertFalse(text().contains("保存修改"));assertEquals(0,identityCalls.get());
        controller.get().onBackPressed();assertNull(byTag("review_sheet"));assertNotNull(byTag("review_article_list"));assertTrue(byTag("native_tab_review").isSelected());
    }
    @Test public void imitationLinkReturnsToMatchingBenchmarkAndRulesShowRecordedContent()throws Exception {
        launch(null);loaded();openObserved();button("SYNTHETIC reference article").performClick();assertNull(byTag("review_sheet"));assertTrue(byTag("review_secondary_library").isSelected());assertNotNull(byTag("review_benchmark_"+ReviewReaderTest.id(7)));
        byTag("review_secondary_rules").performClick();assertTrue(text().contains("SYNTHETIC handbook"));assertTrue(text().contains("SYNTHETIC current content."));assertNotNull(byTag("review_rules_title"));assertEquals(0,identityCalls.get());
    }
    @Test public void benchmarkLibraryPagesAllSamplesAndArticleDetailJumpsToMatchingPage() throws Exception {
        JSONObject payload = ContentReviewLocalStoreTest.dataset().payload;
        JSONArray references = payload.getJSONArray("benchmarkArticles");
        JSONObject first = references.getJSONObject(0);
        for (int i = 0; i < 20; i++) {
            references.put(new JSONObject(first.toString()).put("id", ReviewReaderTest.id(1000 + i))
                    .put("published_at", "2026-11-05T00:00:00Z").put("title", "样本 " + i));
        }
        new ContentReviewLocalStore(RuntimeEnvironment.getApplication())
                .save("V字", ModuleData.complete(payload), 1793779200000L, "user_import");
        launch(null);
        loaded();
        byTag("review_secondary_library").performClick();
        assertTrue(text().contains("共 21 篇 · 1 / 2 页"));
        assertNull(byTag("review_benchmark_" + ReviewReaderTest.id(7)));
        byTag("review_benchmark_next").performClick();
        assertTrue(text().contains("共 21 篇 · 2 / 2 页"));
        assertNotNull(byTag("review_benchmark_" + ReviewReaderTest.id(7)));
        byTag("review_benchmark_previous").performClick();
        assertNull(byTag("review_benchmark_" + ReviewReaderTest.id(7)));

        openObserved();
        button("SYNTHETIC reference article").performClick();
        assertTrue(text().contains("共 21 篇 · 2 / 2 页"));
        assertNotNull(byTag("review_benchmark_" + ReviewReaderTest.id(7)));
    }

    @Test public void detailAndExpandedUiRecoverFromDeviceDataAcrossRecreation()throws Exception {
        launch(null);loaded();openObserved();Bundle saved=recreate();NativeContentReviewRenderTest.waitFor(()->byTag("review_sheet")!=null&&text().contains("1,800"));assertFalse(saved.toString().contains("SYNTHETIC"));assertEquals(0,identityCalls.get());controller.get().onBackPressed();assertNotNull(byTag("review_article_list"));
    }
    @Test public void explicitRemoteReadBindsSavedDatasetToFreshScopeOnly()throws Exception {
        launch(null);loaded();byTag("review_remote_refresh").performClick();NativeContentReviewRenderTest.waitFor(()->text().contains("完整数据已保存至本机"));assertEquals(1,identityCalls.get());assertEquals(10,paths.size());
        ContentReviewLocalStore.Entry local=new ContentReviewLocalStore(controller.get()).read("V字");assertEquals("synthetic-current-review-owner",local.verifiedSourceScope);assertEquals("explicit_remote_read",local.source);
        controller.pause().resume();loaded();assertEquals(1,identityCalls.get());
    }
    @Test public void remoteFailureKeepsLocalDataAndForbiddenDoesNotShowOtherIdentityCache()throws Exception {
        launch(null);loaded();readFailure.set(new IOException("synthetic offline"));byTag("review_remote_refresh").performClick();NativeContentReviewRenderTest.waitFor(()->text().contains("保留上次完整数据"));assertNotNull(byTag("review_stats"));
        readFailure.set(new ApiClient.ApiException(403,"FORBIDDEN","synthetic denied"));byTag("review_remote_refresh").performClick();NativeContentReviewRenderTest.waitFor(()->text().contains("网站访问权限需要核对"));assertNull(byTag("review_stats"));assertNotNull(new ContentReviewLocalStore(controller.get()).read("V字"));
        controller.pause().resume();loaded();assertNotNull(byTag("review_stats"));
    }
    @Test public void canceledManualReadCannotPaintOrCreateLocalScopeAfterPause()throws Exception {
        launch(null);loaded();CountDownLatch wait=new CountDownLatch(1);gate.set(wait);byTag("review_remote_refresh").performClick();NativeContentReviewRenderTest.waitFor(()->!paths.isEmpty());controller.pause();wait.countDown();Thread.sleep(30);idle();
        assertEquals("user_import",new ContentReviewLocalStore(controller.get()).read("V字").source);controller.resume();loaded();assertEquals(1,identityCalls.get());
    }
    @Test public void rateLimitCooldownSurvivesResumeAndNeverAutomaticallyRetries()throws Exception {
        launch(null);loaded();readFailure.set(new ApiClient.ApiException(429,"RATE_LIMITED","synthetic rate",1500));byTag("review_remote_refresh").performClick();NativeContentReviewRenderTest.waitFor(()->text().contains("读取过于频繁"));assertFalse(byTag("review_remote_refresh").isEnabled());int before=identityCalls.get();controller.pause().resume();loaded();assertFalse(byTag("review_remote_refresh").isEnabled());
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(2));idle();assertTrue(byTag("review_remote_refresh").isEnabled());assertEquals(before,identityCalls.get());
    }
    @Test public void importNeedsRequestedSafPickerAndPreservesDatasetOnCancelOrBadFile()throws Exception {
        launch(null);loaded();controller.get().onActivityResult(7311,Activity.RESULT_OK,new Intent().setData(Uri.parse("content://synthetic/unrequested")));assertTrue(text().contains("结果已失效"));
        ShadowActivity.IntentForResult picker=menuPick(1);assertEquals(Intent.ACTION_OPEN_DOCUMENT,picker.intent.getAction());controller.get().onActivityResult(picker.requestCode,Activity.RESULT_CANCELED,null);assertTrue(text().contains("已取消导入"));assertEquals(12,new ContentReviewLocalStore(controller.get()).read("V字").savedAt);
        picker=menuPick(1);Uri bad=Uri.parse("content://synthetic/bad.json");Shadows.shadowOf(controller.get().getContentResolver()).registerInputStream(bad,new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));controller.get().onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(bad));NativeContentReviewRenderTest.waitFor(()->text().contains("导入未完成"));assertEquals(12,new ContentReviewLocalStore(controller.get()).read("V字").savedAt);assertEquals(0,identityCalls.get());
    }
    @Test public void explicitImportLoadsFullLocalJsonWithoutUploadingOrSigningIn()throws Exception {
        launch(null);loaded();ShadowActivity.IntentForResult picker=menuPick(1);JSONObject envelope=ContentReviewLocalStore.exportData(fixture,"V字");Uri uri=Uri.parse("content://synthetic/review.json");Shadows.shadowOf(controller.get().getContentResolver()).registerInputStream(uri,new ByteArrayInputStream(envelope.toString().getBytes(StandardCharsets.UTF_8)));
        controller.get().onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));NativeContentReviewRenderTest.waitFor(()->text().contains("完整复盘文件已导入本机"));assertNotNull(byTag("review_stats"));assertEquals(0,identityCalls.get());
    }
    @Test public void stalePickerResultCannotConsumeOrOverwriteANewerImportChoice()throws Exception {
        launch(null);loaded();ShadowActivity.IntentForResult old=menuPick(1);controller.get().onActivityResult(old.requestCode,Activity.RESULT_CANCELED,null);ShadowActivity.IntentForResult current=menuPick(1);assertNotEquals(old.requestCode,current.requestCode);
        Uri uri=Uri.parse("content://synthetic/new-choice.json");byte[] bytes=ContentReviewLocalStore.exportData(fixture,"V字").toString().getBytes(StandardCharsets.UTF_8);Shadows.shadowOf(controller.get().getContentResolver()).registerInputStream(uri,new ByteArrayInputStream(bytes));
        controller.get().onActivityResult(old.requestCode,Activity.RESULT_OK,new Intent().setData(uri));assertEquals(12,new ContentReviewLocalStore(controller.get()).read("V字").savedAt);
        controller.get().onActivityResult(current.requestCode,Activity.RESULT_OK,new Intent().setData(uri));NativeContentReviewRenderTest.waitFor(()->text().contains("完整复盘文件已导入本机"));assertEquals(0,identityCalls.get());
    }
    @Test public void exportFreezeSurvivesRotationAndWritesExactlyOneFullDocument()throws Exception {
        launch(null);loaded();ShadowActivity.IntentForResult picker=menuPick(2);assertEquals(Intent.ACTION_CREATE_DOCUMENT,picker.intent.getAction());Bundle saved=recreate();loaded();assertFalse(saved.toString().contains("SYNTHETIC"));ByteArrayOutputStream bytes=new ByteArrayOutputStream();Uri uri=Uri.parse("content://synthetic/export.json");Shadows.shadowOf(controller.get().getContentResolver()).registerOutputStream(uri,bytes);
        controller.get().onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));NativeContentReviewRenderTest.waitFor(()->text().contains("完整本机复盘 JSON 已保存"));JSONObject envelope=new JSONObject(new String(bytes.toByteArray(),StandardCharsets.UTF_8));assertEquals(ContentReviewLocalStore.FORMAT,envelope.getString("format"));assertEquals(fixture.payload.toString(),envelope.getJSONObject("data").toString());int length=bytes.size();controller.get().onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));idle();assertEquals(length,bytes.size());assertEquals(0,identityCalls.get());
    }
    @Test public void repeatedExportPreparationOpensOnlyOnePickerAndCancelCleansIt()throws Exception {
        launch(null);loaded();byDescription(root(),"内容复盘操作").performClick();PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();assertTrue(menu.getMenu().performIdentifierAction(2,0));assertTrue(menu.getMenu().performIdentifierAction(2,0));
        AtomicReference<ShadowActivity.IntentForResult> chosen=new AtomicReference<>();NativeContentReviewRenderTest.waitFor(()->{if(chosen.get()==null)chosen.set(Shadows.shadowOf(controller.get()).getNextStartedActivityForResult());return chosen.get()!=null;});Thread.sleep(30);idle();assertNull(Shadows.shadowOf(controller.get()).getNextStartedActivityForResult());
        controller.get().onActivityResult(chosen.get().requestCode,Activity.RESULT_CANCELED,null);assertEquals("",field("exportToken"));assertEquals(0,identityCalls.get());
    }
    @Test public void currentNavAndSettingsUseOnlyClosedNativeRoutes()throws Exception {
        launch(null);loaded();shell().settingsButton.performClick();Intent settings=Shadows.shadowOf(controller.get()).getNextStartedActivity();assertTrue(settings.getBooleanExtra(NativeNavigation.OPEN_SETTINGS,false));assertTrue(settings.getComponent().getClassName().endsWith("NativeWorkbenchActivity"));
        byTag("native_tab_ai-reports").performClick();Intent reports=Shadows.shadowOf(controller.get()).getNextStartedActivity();assertTrue(reports.getComponent().getClassName().endsWith("NativeAiDailyActivity"));assertEquals("ai-reports",reports.getStringExtra(NativeNavigation.OPEN_TAB));
    }
    @Test public void missingSamplesAndRealZeroAreNotMerged()throws Exception {
        JSONObject changed=new JSONObject(fixture.payload.toString());for(int i=0;i<changed.getJSONArray("snapshots").length();i++){JSONObject snapshot=changed.getJSONArray("snapshots").getJSONObject(i);if(ReviewReaderTest.id(1).equals(snapshot.optString("article_id")))snapshot.put("reads",0).put("ctr",JSONObject.NULL);}
        new ContentReviewLocalStore(RuntimeEnvironment.getApplication()).save("V字",ModuleData.complete(changed),13,"user_import");launch(null);loaded();assertTrue(NativeContentReviewRenderTest.text(byTag("review_stat_2")).contains("0"));assertTrue(NativeContentReviewRenderTest.text(byTag("review_stat_3")).contains("—"));assertFalse(NativeContentReviewRenderTest.text(byTag("review_stat_3")).contains("0.0%"));assertEquals(0,identityCalls.get());
    }
    @Test public void immatureThisWeekUsesCurrentWebsiteLabelRatherThanMadeUpNumbers()throws Exception {
        JSONObject changed=new JSONObject(fixture.payload.toString());JSONObject young=null;for(int i=0;i<changed.getJSONArray("articles").length();i++)if(ReviewReaderTest.id(2).equals(changed.getJSONArray("articles").getJSONObject(i).getString("id")))young=changed.getJSONArray("articles").getJSONObject(i);changed.put("articles",new JSONArray().put(young)).put("snapshots",new JSONArray());
        new ContentReviewLocalStore(RuntimeEnvironment.getApplication()).save("V字",ModuleData.complete(changed),13,"user_import");launch(null);loaded();for(int i=2;i<6;i++)assertTrue(NativeContentReviewRenderTest.text(byTag("review_stat_"+i)).contains("数据未满24h"));assertEquals(0,identityCalls.get());
    }

    private void launch(Bundle saved){controller=Robolectric.buildActivity(NativeContentReviewActivity.class);controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);if(saved==null)controller.create().start().resume().visible();else controller.create(saved).start().restoreInstanceState(saved).resume().visible();}
    private void loaded()throws Exception{NativeContentReviewRenderTest.waitFor(()->text().contains("本机复盘数据")&&text().contains("未联网更新"));measure();}
    private void openObserved()throws Exception{if(byTag("review_article_list")==null)byTag("review_secondary_articles").performClick();measure();ListView list=(ListView)byTag("review_article_list");for(int i=0;i<list.getAdapter().getCount();i++){JSONObject row=(JSONObject)list.getAdapter().getItem(i);if(ReviewReaderTest.id(1).equals(row.getString("id"))){list.performItemClick(list.getChildAt(i),i,list.getAdapter().getItemId(i));return;}}fail("Observed fixture article absent");}
    private ShadowActivity.IntentForResult menuPick(int id)throws Exception{byDescription(root(),"内容复盘操作").performClick();PopupMenu menu=ShadowPopupMenu.getLatestPopupMenu();assertNotNull(menu);assertTrue(menu.getMenu().performIdentifierAction(id,0));AtomicReference<ShadowActivity.IntentForResult> chosen=new AtomicReference<>();NativeContentReviewRenderTest.waitFor(()->{if(chosen.get()==null)chosen.set(Shadows.shadowOf(controller.get()).getNextStartedActivityForResult());return chosen.get()!=null;});return chosen.get();}
    private Bundle recreate(){Bundle saved=new Bundle();controller.pause().saveInstanceState(saved).stop().destroy();controller=null;launch(saved);return saved;}
    private View root(){return controller.get().findViewById(android.R.id.content).findViewWithTag("content_review_host");}
    private View byTag(String key){return root().findViewWithTag(key);}
    private String text(){return NativeContentReviewRenderTest.text(root());}
    private NativePageShell shell()throws Exception{return (NativePageShell)field("shell");}
    private Object field(String key)throws Exception{java.lang.reflect.Field field=NativeContentReviewActivity.class.getDeclaredField(key);field.setAccessible(true);return field.get(controller.get());}
    private Button button(String title){View scope=byTag("review_sheet");Button button=findButton(scope==null?root():scope,title);assertNotNull("Missing native button: "+title,button);return button;}
    private static Button findButton(View view,String title){if(view instanceof Button&&title.equals(((Button)view).getText().toString()))return (Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=findButton(((ViewGroup)view).getChildAt(i),title);if(found!=null)return found;}return null;}
    private static View byDescription(View view,String text){if(text.equals(String.valueOf(view.getContentDescription())))return view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){View found=byDescription(((ViewGroup)view).getChildAt(i),text);if(found!=null)return found;}return null;}
    private void measure(){for(int i=0;i<2;i++){root().measure(View.MeasureSpec.makeMeasureSpec(360,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(800,View.MeasureSpec.EXACTLY));root().layout(0,0,360,800);idle();}}
    private void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
}

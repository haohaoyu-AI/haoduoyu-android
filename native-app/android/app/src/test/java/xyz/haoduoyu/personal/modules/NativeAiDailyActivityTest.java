package xyz.haoduoyu.personal.modules;

import android.app.Application;
import android.app.Dialog;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Proxy;
import java.net.ProxySelector;
import java.net.SocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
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
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import xyz.haoduoyu.personal.NativeNavigation;
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE,sdk=35,qualifiers="w360dp-h800dp-port-mdpi",application=NativeAiDailyActivityTest.TestApplication.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativeAiDailyActivityTest {
    public static final class TestApplication extends Application{
        private File directory;
        @Override public File getNoBackupFilesDir(){if(directory==null)directory=new File(System.getProperty("java.io.tmpdir"),"native-ai-daily-"+UUID.randomUUID());if(!directory.isDirectory()&&!directory.mkdirs())throw new IllegalStateException("Synthetic storage unavailable");return directory;}
    }
    private ActivityController<NativeAiDailyActivity> controller;
    private ProxySelector oldProxy;
    private final List<URI> escaped=new CopyOnWriteArrayList<>();
    private final List<String> paths=new CopyOnWriteArrayList<>();
    private final AtomicReference<Exception> factoryError=new AtomicReference<>(),apiError=new AtomicReference<>();
    private final AtomicReference<CountDownLatch> gate=new AtomicReference<>();
    private volatile int identityOpens;
    private volatile boolean partialReports;
    private final String longBody="合成 AI 汇报，不是真实工作资料。\n"+new String(new char[500]).replace('\0','长')+"\n完整汇报尾部😀  \n";
    @Before public void syntheticOnly()throws Exception{
        stopRuntime();RuntimeEnvironment.getApplication().getSharedPreferences(ReminderNotifications.PREFERENCES,Context.MODE_PRIVATE).edit().clear().commit();
        oldProxy=ProxySelector.getDefault();ProxySelector.setDefault(new ProxySelector(){public List<Proxy> select(URI uri){escaped.add(uri);throw new SecurityException("No HTTP in synthetic UI tests");}public void connectFailed(URI uri,SocketAddress address,IOException failure){}});
        ModuleRuntime.factory=authenticated->{
            identityOpens++;if(factoryError.get()!=null)throw factoryError.get();
            return new ModuleRuntime.Session(new ModuleApi(){
                public JSONObject object(String path)throws Exception{
                    paths.add(path);assertTrue(path,path.matches("/api/v1/(work-reminders\\?date=[0-9]{4}-[0-9]{2}-[0-9]{2}|ai-reports\\?offset=[0-9]+)"));
                    CountDownLatch wait=gate.get();if(wait!=null&&!wait.await(30,TimeUnit.SECONDS))throw new IOException("Synthetic gate timed out");if(apiError.get()!=null)throw apiError.get();
                    if(path.contains("work-reminders")){assertFalse(authenticated);String day=path.substring(path.indexOf('=')+1);return ReminderPresentationTest.day(day,"在线合成提醒 · "+day);}
                    assertTrue(authenticated);
                    if(partialReports){if(path.endsWith("offset=0")){JSONArray rows=new JSONArray();for(int i=0;i<100;i++)rows.put(AiDailyPresentationTest.row("partial-"+i,"GPT",LocalDate.parse(AIReportsReader.today()).minusDays(1)+"\n不得替换的半批汇报","2026-10-28T01:00:00Z"));return new JSONObject().put("items",rows).put("has_more",true);}throw new IOException("Synthetic second page failed");}
                    return new JSONObject().put("items",reportData(AIReportsReader.today()).payload.getJSONArray("items")).put("has_more",false);
                }
                public JSONArray array(String path){throw new AssertionError("No mutation or unrelated endpoint allowed");}
            },"synthetic-ai-daily-owner");
        };
    }
    @After public void finishSyntheticOnly()throws Exception{
        CountDownLatch wait=gate.get();if(wait!=null)wait.countDown();close();stopRuntime();ProxySelector.setDefault(oldProxy);assertTrue("Real network escaped: "+escaped,escaped.isEmpty());
    }
    @Test public void firstNativeAiDailyRendersAt360()throws Exception{
        seed("2026-10-28");NativeAiDailyActivity activity=launch(null);select(activity,"2026-10-28");ready(activity);
        render(activity,"ai-daily-reminders-360.png",360,800,0);
        render(activity,"light-daily.png",360,800,0);
        button(root(),"日报").performClick();render(activity,"ai-daily-reports-calendar-360.png",360,800,0);
        render(activity,"ai-daily-reports-360.png",360,800,260);
        select(activity,"2026-10-29");ready(activity);button(root(),"每日提醒").performClick();render(activity,"ai-daily-local-empty-360.png",360,800,0);
        assertEquals(0,identityOpens);assertTrue(paths.isEmpty());
    }
    @Test @Config(qualifiers="w320dp-h700dp-port-mdpi")
    public void narrowNativeAiDailyShowsBothMonthControlsAndAllDayColumns()throws Exception{
        seed("2026-10-28");NativeAiDailyActivity activity=launch(null);select(activity,"2026-10-28");ready(activity);
        assertTrue(byTag(root(),"ai_calendar_toggle").performClick());
        render(activity,"ai-daily-reminders-320.png",320,700,0);
        assertTrue(byTag(root(),"ai_day_2026-10-28").getWidth()>=40);
        assertTrue(shell(activity).navigation.getBottom()<=700);
        button(root(),"日报").performClick();
        render(activity,"ai-daily-reports-320.png",320,700,300);
        assertEquals(0,identityOpens);assertTrue(paths.isEmpty());
    }
    @Test public void firstRunAndAllCalendarTabNavigationAreLocalOnlyWithHonestEmptyStates()throws Exception{
        new ModuleCache(RuntimeEnvironment.getApplication()).write("foreign-owner","ai-reports-all",reportData(AIReportsReader.today()),100);
        factoryError.set(new IOException("Identity unavailable"));NativeAiDailyActivity activity=launch(null);ready(activity);
        assertEquals(AIReportsReader.today(),field(activity,"selectedDate",String.class));assertEquals("reminders",field(activity,"selectedTab",String.class));assertTrue(text(root()).contains("本机暂无工作提醒"));
        assertEquals("AI 日报",shell(activity).heading.getText().toString());button(root(),"日报").performClick();assertTrue(text(root()).contains("本机暂无汇报"));
        invoke(activity,"moveMonth",new Class<?>[]{int.class},-1);select(activity,"2024-02-29");ready(activity);assertTrue(text(root()).contains("本机暂无汇报"));
        assertEquals(0,identityOpens);assertTrue(paths.isEmpty());assertFalse(hasType(root(),WebView.class));assertFalse(new ReminderNotifications(activity).state().requested);assertNoChannel(activity);
    }
    @Test public void onePageReadsLatestLocalCopyWithoutCalendarOrNetwork() throws Exception {
        ModuleData sample = AiDailyPresentationTest.collection(
                AiDailyPresentationTest.row("old", "一页纸", "较早合成摘要", "2026-11-27T08:00:00Z"),
                AiDailyPresentationTest.row("new", "一页纸·测试", "最新合成摘要", "2026-11-30T08:00:00Z"));
        new LocalAiReportsStore(RuntimeEnvironment.getApplication()).importComplete(sample, 100,
                LocalRemindersStore.Origin.VERIFIED_ONLINE, "synthetic-scope");
        NativeAiDailyActivity activity = launch(null);
        ready(activity);
        button(root(), "一页纸").performClick();
        assertTrue(text(root()).contains("最新合成摘要"));
        assertFalse(text(root()).contains("较早合成摘要"));
        assertEquals(View.GONE, field(activity,"calendar",View.class).getVisibility());
        Bundle saved = new Bundle();
        controller.saveInstanceState(saved);
        close();
        activity = launch(saved);
        ready(activity);
        assertTrue(text(root()).contains("最新合成摘要"));
        assertEquals(0, identityOpens);
        assertTrue(paths.isEmpty());
    }

    @Test public void todayUsesTodaysReminderAndYesterdaysReportsInExactAuthorGroups()throws Exception{
        NativeAiDailyActivity activity=withLocal();String today=AIReportsReader.today();
        assertTrue(text(root()).contains("本机提醒 · "+today));assertFalse(text(root()).contains("今日工作不能混入"));button(root(),"日报").performClick();
        String all=text(field(activity,"body",View.class));assertTrue(all.contains("Grok bot："));assertTrue(all.contains("Gemini："));assertTrue(all.contains("GPT："));assertTrue(all.contains("其他作者"));assertTrue(all.contains("Other model："));
        String[] authors={"grok","gemini","gpt","other"};
        int[] colors={0xff9a4b16,0xff5b4ab2,0xff146c54,0xff315f8c};
        for(int i=0;i<authors.length;i++){
            View card=byTag(root(),"ai_report_"+authors[i]);
            assertEquals(colors[i],((TextView)byTag(card,"ai_report_author")).getCurrentTextColor());
        }
        assertTrue(all.indexOf("Grok bot：")<all.indexOf("Gemini："));assertTrue(all.indexOf("Gemini：")<all.indexOf("GPT："));assertTrue(all.contains("完整汇报尾部😀"));assertFalse(all.contains("今日工作不能混入"));
        assertFalse(all.contains(LocalDate.parse(today).minusDays(1).toString()+"\n"));assertTrue(status(activity).contains("工作日期未知"));assertEquals(0,identityOpens);
    }
    @Test @Config(qualifiers="w360dp-h800dp-port-night-mdpi")
    public void decisionsAreReadOnlyAndWeekCanCrossMonthWithNoNetwork() throws Exception {
        seed("2026-10-28");
        NativeAiDailyActivity activity=launch(null);
        select(activity,"2026-10-28");
        ready(activity);
        assertFalse(byTag(root(),"ai_day_2026-10-28").isShown());
        assertTrue(byTag(root(),"ai_week_2026-11-01").isShown());
        assertFalse(exact(root(),"确认下周访谈的日期").isClickable());
        assertTrue(text(root()).contains("在 Grok 对话里回复"));
        render(activity,"dark-daily.png",360,800,0);
        TextView prose = (TextView) byTag(root(),"ai_reminder_summary");
        assertFalse(prose.getText().toString().contains("确认下周访谈的日期"));
        button(root(),"查看提醒原文").performClick();
        assertTrue(prose.getText().toString().contains("确认下周访谈的日期"));
        button(root(),"收起提醒原文").performClick();
        assertTrue(prose.getText().toString().contains("先核对访谈提纲"));
        byTag(root(),"ai_week_2026-11-01").performClick();
        ready(activity);
        assertEquals("2026-11-01",field(activity,"selectedDate",String.class));
        byTag(root(),"ai_calendar_toggle").performClick();
        Bundle saved = new Bundle();
        controller.saveInstanceState(saved); close(); activity=launch(saved); ready(activity);
        assertTrue(byTag(root(),"ai_day_2026-11-01").isShown());
        assertFalse(byTag(root(),"ai_week_2026-11-01").isShown());
        assertTrue(paths.isEmpty()); assertEquals(0,identityOpens);
    }
    @Test public void monthMovementKeepsTheSelectedDayAndLeapCalendarHasCorrectCells()throws Exception{
        NativeAiDailyActivity activity=withLocal();String selected=field(activity,"selectedDate",String.class);invoke(activity,"moveMonth",new Class<?>[]{int.class},-1);
        assertEquals(selected,field(activity,"selectedDate",String.class));select(activity,"2024-02-29");ready(activity);
        assertNotNull(byTag(root(),"ai_day_2024-02-29"));assertTrue(byTag(root(),"ai_day_2024-02-29").isSelected());assertNull(byTag(root(),"ai_day_2024-02-30"));assertEquals(0,identityOpens);
    }
    @Test public void recreationRetainsDateMonthAndSubpageWithoutRestoringRemoteIdentityConsent()throws Exception{
        seed("2026-10-28");NativeAiDailyActivity activity=launch(null);select(activity,"2026-10-28");ready(activity);button(root(),"日报").performClick();invoke(activity,"moveMonth",new Class<?>[]{int.class},-1);
        Bundle saved=new Bundle();controller.saveInstanceState(saved);close();activity=launch(saved);ready(activity);
        assertEquals("2026-10-28",field(activity,"selectedDate",String.class));assertEquals("2026-09",field(activity,"visibleMonth",String.class));assertEquals("reports",field(activity,"selectedTab",String.class));assertTrue(text(root()).contains("完整汇报尾部"));assertEquals(0,identityOpens);
    }
    @Test public void corruptedReportsDoNotHideValidLocalRemindersOrBecomeEmptyReports()throws Exception{
        String today=AIReportsReader.today();seed(today);File file=new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-local-ai-reports-v1.json");byte[] broken="broken report bytes".getBytes(StandardCharsets.UTF_8);Files.write(file.toPath(),broken);
        NativeAiDailyActivity activity=launch(null);ready(activity);assertTrue(text(root()).contains("本机提醒 · "+today));button(root(),"日报").performClick();
        assertTrue(status(activity).contains("本机 AI 汇报副本无法读取"));assertFalse(text(root()).contains("本机暂无汇报"));assertArrayEquals(broken,Files.readAllBytes(file.toPath()));assertEquals(0,identityOpens);
    }
    @Test public void onlyExplicitImportsSaveFreshCompleteVerifiedScopes()throws Exception{
        NativeAiDailyActivity activity=launch(null);ready(activity);assertEquals(0,identityOpens);
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"导入当日在线提醒").performClick();waitFor(()->new LocalRemindersStore(activity).readDay(AIReportsReader.today())!=null);ready(activity);
        assertEquals("synthetic-ai-daily-owner",new LocalRemindersStore(activity).readDay(AIReportsReader.today()).sourceScope);assertTrue(text(root()).contains("在线合成提醒"));
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"导入在线 AI 汇报").performClick();waitFor(()->new LocalAiReportsStore(activity).read()!=null);ready(activity);
        assertEquals("synthetic-ai-daily-owner",new LocalAiReportsStore(activity).read().sourceScope);assertEquals(LocalRemindersStore.Origin.VERIFIED_ONLINE,new LocalAiReportsStore(activity).read().origin);assertTrue(text(root()).contains("完整汇报尾部"));assertEquals(2,identityOpens);
        close();factoryError.set(new IOException("Offline"));NativeAiDailyActivity restarted=launch(null);ready(restarted);button(root(),"日报").performClick();assertTrue(text(root()).contains("完整汇报尾部"));assertEquals(2,identityOpens);
    }
    @Test public void emptyPagesExposeExplicitWebsiteReadsWithoutAutomaticRequests()throws Exception{
        NativeAiDailyActivity activity=launch(null);ready(activity);assertEquals(0,identityOpens);
        button(root(),"从网页版读取当天提醒").performClick();waitFor(()->new LocalRemindersStore(activity).readDay(AIReportsReader.today())!=null);ready(activity);
        assertEquals("synthetic-ai-daily-owner",new LocalRemindersStore(activity).readDay(AIReportsReader.today()).sourceScope);
        button(root(),"日报").performClick();button(root(),"从网页版读取已有汇报").performClick();waitFor(()->new LocalAiReportsStore(activity).read()!=null);ready(activity);
        assertTrue(text(root()).contains("完整汇报尾部"));assertEquals(2,identityOpens);
    }
    @Test public void partialReportPaginationNeverReplacesACompleteLocalCollection()throws Exception{
        NativeAiDailyActivity activity=withLocal();partialReports=true;invoke(activity,"importOnline",new Class<?>[]{String.class},"reports");waitFor(()->status(activity).contains("未完整验证"));
        assertFalse(text(root()).contains("不得替换的半批汇报"));assertEquals(6,new LocalAiReportsStore(activity).read().data.payload.getJSONArray("items").length());invoke(activity,"loadLocal");ready(activity);assertTrue(text(root()).contains("完整汇报尾部"));
    }
    @Test public void oldUnverifiedReportCacheRequiresViewThenSeparateAdoptionAndCancelShowsNothing()throws Exception{
        String today=AIReportsReader.today();new ModuleCache(RuntimeEnvironment.getApplication()).write("foreign-prior-identity","ai-reports-all",reportData(today),100);
        factoryError.set(new IOException("No verified identity"));NativeAiDailyActivity activity=launch(null);ready(activity);invoke(activity,"importOnline",new Class<?>[]{String.class},"reports");waitFor(()->field(activity,"offlineButton",Button.class).getVisibility()==View.VISIBLE);
        assertFalse(text(root()).contains("完整汇报尾部"));button(root(),"查看上次离线副本").performClick();assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("以前的登录身份"));button(sheet(activity).getWindow().getDecorView(),"取消").performClick();assertNull(new LocalAiReportsStore(activity).read());assertFalse(text(root()).contains("完整汇报尾部"));
        button(root(),"查看上次离线副本").performClick();button(sheet(activity).getWindow().getDecorView(),"查看离线副本").performClick();assertTrue(status(activity).contains("身份未在线核实"));assertTrue(text(root()).contains("完整汇报尾部"));assertNull(new LocalAiReportsStore(activity).read());
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"将当前离线副本存入本机").performClick();waitFor(()->new LocalAiReportsStore(activity).read()!=null);ready(activity);assertEquals(LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,new LocalAiReportsStore(activity).read().origin);assertEquals("foreign-prior-identity",new LocalAiReportsStore(activity).read().sourceScope);
    }
    @Test public void dateChangeAndPauseCancelOnlineImportsWithoutAutomaticResumeRequests()throws Exception{
        NativeAiDailyActivity activity=withLocal();gate.set(new CountDownLatch(1));invoke(activity,"importOnline",new Class<?>[]{String.class},"reminders");waitFor(()->paths.size()==1);
        select(activity,"2026-10-20");ready(activity);gate.get().countDown();idle();assertTrue(text(root()).contains("本机暂无工作提醒"));assertNull(new LocalRemindersStore(activity).readDay("2026-10-20"));
        gate.set(new CountDownLatch(1));invoke(activity,"importOnline",new Class<?>[]{String.class},"reports");waitFor(()->paths.size()==2);controller.pause();gate.get().countDown();idle();controller.resume();ready(activity);assertEquals(2,paths.size());assertEquals(2,identityOpens);
    }
    @Test public void deniedImportsRetainLocalCollectionsAndDoNotOpenOldCaches()throws Exception{
        NativeAiDailyActivity activity=withLocal();apiError.set(new ApiClient.ApiException(403,"DENIED","Synthetic denial"));invoke(activity,"importOnline",new Class<?>[]{String.class},"reports");waitFor(()->status(activity).contains("权限需要核对"));assertFalse(text(root()).contains("完整汇报尾部"));
        assertEquals(View.GONE,field(activity,"offlineButton",Button.class).getVisibility());assertNotNull(new LocalAiReportsStore(activity).read());invoke(activity,"loadLocal");ready(activity);assertTrue(text(root()).contains("完整汇报尾部"));
    }
    @Test public void settingsBackAndNotificationEntryNeverRequestPermissionOrPerformNetwork()throws Exception{
        NativeAiDailyActivity activity=withLocal();shell(activity).settingsButton.performClick();Dialog settings=sheet(activity);settings.onBackPressed();assertFalse(settings.isShowing());
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"本机每日通知").performClick();Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertEquals(NativeRemindersActivity.class.getName(),intent.getComponent().getClassName());assertTrue(intent.getBooleanExtra(NativeRemindersActivity.EXTRA_NOTIFICATION_SETTINGS,false));
        assertNull(Shadows.shadowOf(activity).getLastRequestedPermission());assertFalse(new ReminderNotifications(activity).state().requested);assertNoChannel(activity);assertEquals(0,identityOpens);
    }
    @Test public void notificationIntentOpensTodaysLocalRemindersAndClosedNavigationRejectsHiddenMemo()throws Exception{
        NativeAiDailyActivity activity=withLocal();select(activity,"2026-10-20");ready(activity);button(root(),"日报").performClick();
        activity.onNewIntent(new Intent(activity,NativeAiDailyActivity.class).putExtra(ReminderNotifications.EXTRA_OPEN_TODAY,true));ready(activity);assertEquals(AIReportsReader.today(),field(activity,"selectedDate",String.class));assertEquals("reminders",field(activity,"selectedTab",String.class));assertFalse(activity.getIntent().getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY,false));
        try{NativeNavigation.intent(activity,"memo");fail();}catch(IllegalArgumentException expected){}
        activity.onNavigate("todo");Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertEquals("todo",intent.getStringExtra(NativeNavigation.OPEN_TAB));assertTrue(activity.isFinishing());assertEquals(0,identityOpens);
    }
    @Test public void rateLimitOnlyBlocksOnlineActionsAndSurvivesRecreationWithoutAutomaticRetry()throws Exception{
        NativeAiDailyActivity activity=withLocal();apiError.set(new ApiClient.ApiException(429,"LIMITED","稍后再试",30000));invoke(activity,"importOnline",new Class<?>[]{String.class},"reports");waitFor(()->status(controller.get()).contains("在线导入未完成"));int reads=paths.size();
        shell(activity).settingsButton.performClick();assertFalse(button(sheet(activity).getWindow().getDecorView(),"导入在线 AI 汇报").isEnabled());
        Bundle saved=new Bundle();controller.saveInstanceState(saved);close();activity=launch(saved);ready(activity);assertEquals(reads,paths.size());
        assertFalse(button(sheet(activity).getWindow().getDecorView(),"导入在线 AI 汇报").isEnabled());assertTrue(button(sheet(activity).getWindow().getDecorView(),"重新读取本机记录").isEnabled());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(35000));assertTrue(button(sheet(activity).getWindow().getDecorView(),"导入在线 AI 汇报").isEnabled());assertEquals(reads,paths.size());
        apiError.set(null);button(sheet(activity).getWindow().getDecorView(),"导入在线 AI 汇报").performClick();waitFor(()->paths.size()>reads);ready(activity);assertTrue(text(root()).contains("完整汇报尾部"));
    }
    @Test public void globalSettingsUsesTheParentsClosedNativeSettingsRoute()throws Exception{
        NativeAiDailyActivity activity=withLocal();shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"工作台设置").performClick();
        Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertEquals("xyz.haoduoyu.personal.NativeWorkbenchActivity",intent.getComponent().getClassName());assertTrue(intent.getBooleanExtra(NativeNavigation.OPEN_SETTINGS,false));assertEquals(0,identityOpens);
    }
    private ModuleData reportData(String day)throws Exception{
        String yesterday=LocalDate.parse(day).minusDays(1).toString();
        return AiDailyPresentationTest.collection(AiDailyPresentationTest.row("grok","Grok bot",yesterday+"\n合成 Grok 汇报。","2026-10-28T00:00:00Z"),AiDailyPresentationTest.row("gemini","Gemini",yesterday+"\n合成 Gemini 汇报。","2026-10-28T00:01:00Z"),AiDailyPresentationTest.row("gpt","GPT",yesterday+"\n"+longBody,"2026-10-28T00:02:00Z"),AiDailyPresentationTest.row("other","Other model",yesterday+"\n其他作者原文保留。","2026-10-28T00:03:00Z"),AiDailyPresentationTest.row("today","GPT",day+"\n今日工作不能混入","2026-10-28T00:04:00Z"),AiDailyPresentationTest.row("unknown","Other model","工作日期未知原文保留","invalid timestamp"));
    }
    private void seed(String day)throws Exception{
        new LocalRemindersStore(RuntimeEnvironment.getApplication()).importCompleteDay(day,ModuleData.complete(ReminderPresentationTest.day(day,"本机提醒 · "+day+"\n先核对访谈提纲，再发出日程邀请。\n## 待你拍板\n1. 确认下周访谈的日期\n2. 选定下一期的主题")),java.time.Instant.parse("2026-10-28T01:23:00Z").toEpochMilli(),LocalRemindersStore.Origin.VERIFIED_ONLINE,"seeded-synthetic-scope");
        new LocalAiReportsStore(RuntimeEnvironment.getApplication()).importComplete(reportData(day),java.time.Instant.parse("2026-10-28T01:23:00Z").toEpochMilli(),LocalRemindersStore.Origin.VERIFIED_ONLINE,"seeded-synthetic-scope");
    }
    private NativeAiDailyActivity withLocal()throws Exception{seed(AIReportsReader.today());NativeAiDailyActivity activity=launch(null);ready(activity);return activity;}
    private NativeAiDailyActivity launch(Bundle saved){controller=Robolectric.buildActivity(NativeAiDailyActivity.class);controller.get().setTheme(xyz.haoduoyu.personal.R.style.AppTheme);controller.create(saved).start().resume().visible();return controller.get();}
    private void close()throws Exception{if(controller!=null){NativeAiDailyActivity old=controller.get();controller.pause().stop().destroy();controller=null;assertTrue(field(old,"localReader",ExecutorService.class).awaitTermination(10,TimeUnit.SECONDS));}}
    private static void stopRuntime()throws Exception{Field f=ModuleRuntime.class.getDeclaredField("instance");f.setAccessible(true);Object runtime=f.get(null);ExecutorService worker=runtime==null?null:field(runtime,"worker",ExecutorService.class);ModuleRuntime.resetForTests();if(worker!=null)assertTrue(worker.awaitTermination(10,TimeUnit.SECONDS));}
    private static void ready(NativeAiDailyActivity activity)throws Exception{waitFor(()->field(activity,"ready",Boolean.class));}
    private static void waitFor(Callable<Boolean> condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(12);do{idle();if(condition.call())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic AI daily condition timed out");}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private View root(){return controller.get().getWindow().getDecorView();}
    private static NativePageShell shell(NativeAiDailyActivity activity)throws Exception{return field(activity,"shell",NativePageShell.class);}
    private static Dialog sheet(NativeAiDailyActivity activity)throws Exception{return field(activity,"sheet",Dialog.class);}
    private static String status(NativeAiDailyActivity activity)throws Exception{return field(activity,"status",TextView.class).getText().toString();}
    private static <T>T field(Object object,String name,Class<T> type)throws Exception{Field f=object.getClass().getDeclaredField(name);f.setAccessible(true);return type.cast(f.get(object));}
    private static void select(NativeAiDailyActivity activity,String day)throws Exception{invoke(activity,"selectDate",new Class<?>[]{String.class},day);}
    private static void invoke(Object object,String name,Class<?>[] types,Object...args)throws Exception{Method m=object.getClass().getDeclaredMethod(name,types);m.setAccessible(true);m.invoke(object,args);}
    private static void invoke(Object object,String name)throws Exception{invoke(object,name,new Class<?>[]{});}
    private static Button button(View root,String value){TextView found=exact(root,value);assertTrue("Missing button: "+value,found instanceof Button);return (Button)found;}
    private static TextView exact(View root,String value){if(root instanceof TextView&&value.contentEquals(((TextView)root).getText()))return (TextView)root;if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){TextView found=exact(((ViewGroup)root).getChildAt(i),value);if(found!=null)return found;}return null;}
    private static View byTag(View root,String tag){if(tag.equals(root.getTag()))return root;if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++){View found=byTag(((ViewGroup)root).getChildAt(i),tag);if(found!=null)return found;}return null;}
    private static String text(View root){if(root.getVisibility()!=View.VISIBLE)return "";StringBuilder out=new StringBuilder();if(root instanceof TextView)out.append(((TextView)root).getText()).append('\n');if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++)out.append(text(((ViewGroup)root).getChildAt(i)));return out.toString();}
    private static boolean hasType(View root,Class<?> type){if(type.isInstance(root))return true;if(root instanceof ViewGroup)for(int i=0;i<((ViewGroup)root).getChildCount();i++)if(hasType(((ViewGroup)root).getChildAt(i),type))return true;return false;}
    private static void assertNoChannel(NativeAiDailyActivity activity){assertNull(((NotificationManager)activity.getSystemService(Context.NOTIFICATION_SERVICE)).getNotificationChannel(ReminderNotifications.CHANNEL_ID));}
    private static void noOverflow(View root){if(!(root instanceof ViewGroup))return;ViewGroup group=(ViewGroup)root;for(int i=0;i<group.getChildCount();i++){View child=group.getChildAt(i);if(child.getVisibility()==View.GONE)continue;assertTrue(child.getClass().getName()+" left overflow",child.getLeft()>=0);assertTrue(child.getClass().getName()+" right overflow",child.getRight()<=group.getWidth());noOverflow(child);}}
    private static void render(NativeAiDailyActivity activity,String name,int width,int height,int scroll)throws Exception{
        NativePageShell shell=shell(activity);View root=shell.host;root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.ime(),false).build());
        idle();
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height);shell.scroll.scrollTo(0,scroll);
        assertEquals(width,root.getWidth());assertEquals(height,root.getHeight());
        noOverflow(root);assertNull(activity.getActionBar());assertFalse(hasType(root,WebView.class));
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File directory=new File(name.endsWith("-daily.png") ? "../../../validation/polish" : "../../../validation/native-ai-daily-renders");assertTrue(directory.isDirectory()||directory.mkdirs());File image=new File(directory,name);try(FileOutputStream output=new FileOutputStream(image)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,output));}bitmap.recycle();assertTrue(image.length()>1024);
        JSONObject receipt=new JSONObject().put("image",name).put("width",width).put("height",height).put("api",35).put("scroll_y",shell.scroll.getScrollY()).put("renderer","Robolectric 4.14.1 native Android View.draw/Skia").put("historical_source","5044ed66af80f9593879453d23c88c3851a06f12:web/pages/ai-reports.mjs, public/style.css").put("actual_device_acceptance",false).put("synthetic_data_only",true).put("automatic_http_requests",0).put("webview_count",0).put("action_bar_present",activity.getActionBar()!=null)
                .put("viewport","App content only; system-bar/cutout/IME insets explicitly zero. No crop. Report views may be natively scrolled as recorded.")
                .put("limits","Historical device pixels, physical device acceptance and notification delivery unverified.");
        Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }
}

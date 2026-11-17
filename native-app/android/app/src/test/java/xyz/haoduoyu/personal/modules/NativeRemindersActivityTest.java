package xyz.haoduoyu.personal.modules;

import android.app.Application;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.NotificationManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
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
import xyz.haoduoyu.personal.NativePageShell;
import xyz.haoduoyu.personal.NativeWorkbenchActivity;
import xyz.haoduoyu.personal.WorkbenchTheme;
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

/** Native View/cache/session regressions. All reads are synthetic and network access is trapped. */
@RunWith(RobolectricTestRunner.class)
@Config(manifest=Config.NONE, sdk=35, qualifiers="w360dp-h800dp-port-mdpi", application=NativeRemindersActivityTest.TestApplication.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativeRemindersActivityTest {
    public static final class TestApplication extends Application {
        private File directory;
        @Override public File getNoBackupFilesDir() {
            if (directory == null) directory = new File(System.getProperty("java.io.tmpdir"), "native-reminders-" + UUID.randomUUID());
            if (!directory.isDirectory() && !directory.mkdirs()) throw new IllegalStateException("Synthetic cache unavailable");
            return directory;
        }
    }
    private ActivityController<NativeRemindersActivity> controller;
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private final List<URI> escapedNetwork = new CopyOnWriteArrayList<>();
    private final AtomicReference<Exception> factoryError = new AtomicReference<>(), apiError = new AtomicReference<>();
    private final AtomicReference<String> scope = new AtomicReference<>("synthetic-native-reminders");
    private final AtomicReference<JSONObject> responseOverride = new AtomicReference<>();
    private final AtomicReference<CountDownLatch> gate = new AtomicReference<>();
    private final AtomicReference<String> gatedDay = new AtomicReference<>();
    private ProxySelector oldProxy;
    private volatile int identityOpens;
    private final String longText = "  合成摘要，不是真实工作资料。\n" + new String(new char[650]).replace('\0', '长') + "\n完整尾部 <b>原文</b> 😀  \n";

    @Before public void syntheticOnly() throws Exception {
        stopRuntime();
        RuntimeEnvironment.getApplication().getSharedPreferences(ReminderNotifications.PREFERENCES, Context.MODE_PRIVATE).edit().clear().commit();
        oldProxy = ProxySelector.getDefault();
        ProxySelector.setDefault(new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { escapedNetwork.add(uri); throw new SecurityException("No real HTTP permitted"); }
            @Override public void connectFailed(URI uri, SocketAddress address, IOException failure) { }
        });
        installFactory();
    }
    private void installFactory() {
        ModuleRuntime.factory = authenticated -> {
            identityOpens++;
            assertFalse("The old reminders endpoint is public-readable", authenticated);
            if (factoryError.get() != null) throw factoryError.get();
            return new ModuleRuntime.Session(new ModuleApi() {
                @Override public JSONObject object(String path) throws Exception {
                    assertTrue(path, path.matches("/api/v1/work-reminders\\?date=[0-9]{4}-[0-9]{2}-[0-9]{2}")); paths.add(path);
                    String day = path.substring(path.indexOf('=') + 1);
                    CountDownLatch latch = gate.get();
                    if (latch != null && day.equals(gatedDay.get()) && !latch.await(30, TimeUnit.SECONDS)) throw new IOException("Synthetic gate timeout");
                    if (apiError.get() != null) throw apiError.get();
                    JSONObject override = responseOverride.get(); if (override != null) return new JSONObject(override.toString());
                    return syntheticResponse(day);
                }
                @Override public JSONArray array(String path) { throw new AssertionError("No mutation or unrelated endpoint allowed"); }
            }, scope.get());
        };
    }
    @After public void finishSyntheticOnly() throws Exception {
        CountDownLatch latch = gate.get(); if (latch != null) latch.countDown();
        closePage(); stopRuntime(); ProxySelector.setDefault(oldProxy);
        assertTrue("A real network request escaped: " + escapedNetwork, escapedNetwork.isEmpty());
    }

    /** Run this focused method and inspect its actual pixels before the complete regression suite. */
    @Test public void firstNativeSkiaRendersAt360And320() throws Exception {
        seed(ReminderPresentationTest.DAY); NativeRemindersActivity activity=launch(null);
        select(activity,ReminderPresentationTest.DAY); loaded(activity);
        render(activity,"reminders-b242-source-reconstruction-360.png",360,800);
        render(activity,"reminders-b242-source-reconstruction-320.png",320,700);
        select(activity,"2026-10-29"); localEmpty(activity);
        render(activity,"reminders-b242-source-reconstruction-empty-360.png",360,800);
        assertEquals(0,identityOpens); assertTrue(paths.isEmpty());
    }
    @Test public void initialLocalEmptyNeverChecksIdentityOrExposesAPreviousRemoteCache() throws Exception {
        String day=RemindersReader.today(System.currentTimeMillis());
        new ModuleCache(RuntimeEnvironment.getApplication()).write("foreign-remote-user","work-reminders:"+day,
                ModuleData.complete(ReminderPresentationTest.day(day,"外来身份副本不得自动显示")),100);
        factoryError.set(new IOException("No network or identity is available"));
        NativeRemindersActivity activity=launch(null); localEmpty(activity);
        assertEquals(0,identityOpens);assertTrue(paths.isEmpty());assertFalse(text(root()).contains("外来身份"));
        assertEquals(View.GONE,field(activity,"offlineCopy",Button.class).getVisibility());
        assertFalse(new ReminderNotifications(activity).state().requested);assertNoNotificationChannel(activity);
    }
    @Test public void localSourceHierarchyHasWholeSummaryTimeAndNoNewDashboardControls() throws Exception {
        NativeRemindersActivity activity=withLocal();NativePageShell shell=shell(activity);
        assertEquals("每日工作提醒",shell.heading.getText().toString());assertNotNull(shell.navigation);
        assertTrue(status(activity).startsWith("本机保存的提醒"));assertTrue(status(activity).contains("导入"));
        assertFalse(hasType(shell.host,WebView.class));assertFalse(hasType(shell.host,EditText.class));
        for(String forbidden:new String[]{"前一天","后一天","共 2 条","来源：","阅读完整摘要","复制原文","本机每日通知","同步中","已同步"})
            assertFalse(forbidden,text(shell.host).contains(forbidden));
        TextView full=exact(root(),longText);assertNotNull(full);assertEquals(Integer.MAX_VALUE,full.getMaxLines());
        assertEquals(14f,full.getTextSize(),.01f);assertEquals(25,full.getLineHeight());
        assertNotNull(exact(root(),"09:23"));assertNotNull(exact(root(),"14:05"));
        LinearLayout cards=field(activity,"cards",LinearLayout.class);assertEquals(2,cards.getChildCount());assertEquals(24,cards.getChildAt(0).getPaddingLeft());
        assertEquals(16,((LinearLayout.LayoutParams)cards.getChildAt(0).getLayoutParams()).bottomMargin);
        assertEquals(0,identityOpens);assertTrue(paths.isEmpty());
    }
    @Test public void corruptLocalCopyIsAnErrorNotAnEmptyOrCurrentSummaryAndRemainsUntouched() throws Exception {
        String day=RemindersReader.today(System.currentTimeMillis());seed(day);
        File file=new File(RuntimeEnvironment.getApplication().getNoBackupFilesDir(),"native-local-reminders-v1/"+day+".json");
        byte[] broken="{broken local copy".getBytes(StandardCharsets.UTF_8);Files.write(file.toPath(),broken);
        NativeRemindersActivity activity=launch(null);waitFor(()->status(activity).contains("本机提醒读取失败"));
        assertFalse(text(root()).contains("暂无工作提醒"));assertFalse(text(root()).contains("完整尾部"));
        assertArrayEquals(broken,Files.readAllBytes(file.toPath()));assertEquals(0,identityOpens);
    }
    @Test public void localDateSwitchPickerCancelAndRecreationWorkWithoutAnyRemoteSession() throws Exception {
        seed("2026-10-27");seed("2026-10-26");NativeRemindersActivity activity=launch(null);
        select(activity,"2026-10-27");select(activity,"2026-10-26");loaded(activity);
        assertTrue(text(root()).contains("合成提醒 · 2026-10-26"));assertFalse(text(root()).contains("合成提醒 · 2026-10-27"));
        field(activity,"dateButton",Button.class).performClick();DatePickerDialog date=field(activity,"datePicker",DatePickerDialog.class);assertTrue(date.isShowing());date.cancel();
        assertEquals("2026-10-26",field(activity,"dateButton",Button.class).getText().toString());
        Bundle saved=new Bundle();controller.saveInstanceState(saved);closePage();activity=launch(saved);loaded(activity);
        assertEquals("2026-10-26",field(activity,"dateButton",Button.class).getText().toString());assertEquals(0,identityOpens);assertTrue(paths.isEmpty());
    }
    @Test public void onlineImportIsAnExplicitSecondaryActionAndCreatesAnIndependentLocalCopy() throws Exception {
        NativeRemindersActivity activity=launch(null);localEmpty(activity);assertEquals(0,identityOpens);
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"导入在线提醒").performClick();loaded(activity);
        assertEquals(1,identityOpens);assertEquals(1,paths.size());
        LocalRemindersStore.Entry entry=new LocalRemindersStore(activity).readDay(RemindersReader.today(System.currentTimeMillis()));
        assertNotNull(entry);assertEquals(LocalRemindersStore.Origin.VERIFIED_ONLINE,entry.origin);assertTrue(status(activity).startsWith("本机保存的提醒"));
        closePage();stopRuntime();factoryError.set(new IOException("Offline after import"));installFactory();activity=launch(null);loaded(activity);
        assertEquals(1,identityOpens);assertEquals(1,paths.size());assertTrue(text(root()).contains("完整尾部"));
    }
    @Test public void failedOnlineRefreshKeepsItsScopedCacheExplicitAndNeverReplacesTheLocalDataset() throws Exception {
        NativeRemindersActivity activity=withLocal();String day=RemindersReader.today(System.currentTimeMillis());
        new ModuleCache(activity).write(scope.get(),"work-reminders:"+day,ModuleData.complete(ReminderPresentationTest.day(day,"在线旧副本，仅供明确查看")),100);
        apiError.set(new IOException("Synthetic import failure"));invoke(activity,"importOnline");waitFor(()->status(activity).contains("刷新未完成"));
        assertTrue(text(root()).contains("在线旧副本"));assertTrue(status(activity).contains("保留上次完整副本"));
        assertEquals(2,new LocalRemindersStore(activity).readDay(day).data.payload.getJSONArray("items").length());
        invoke(activity,"reload");loaded(activity);assertFalse(text(root()).contains("在线旧副本"));assertEquals(1,paths.size());
    }
    @Test public void previousRemoteIdentityNeedsAChoiceToViewAndAnotherActionToAdoptLocally() throws Exception {
        String day=RemindersReader.today(System.currentTimeMillis());
        new ModuleCache(RuntimeEnvironment.getApplication()).write("unverified-previous-owner","work-reminders:"+day,
                ModuleData.complete(ReminderPresentationTest.day(day,"旧身份待确认摘要")),100);
        factoryError.set(new IOException("Synthetic identity unavailable"));NativeRemindersActivity activity=launch(null);localEmpty(activity);
        assertEquals(0,identityOpens);invoke(activity,"importOnline");waitFor(()->field(activity,"offlineCopy",Button.class).getVisibility()==View.VISIBLE);
        assertFalse(text(root()).contains("旧身份待确认"));button(root(),"查看上次离线副本").performClick();Dialog choice=sheet(activity);
        assertTrue(choice.isShowing());assertEquals(Gravity.BOTTOM,choice.getWindow().getAttributes().gravity);assertTrue(text(choice.getWindow().getDecorView()).contains("可能不属于当前登录身份"));
        button(choice.getWindow().getDecorView(),"取消").performClick();assertFalse(text(root()).contains("旧身份待确认"));
        button(root(),"查看上次离线副本").performClick();button(sheet(activity).getWindow().getDecorView(),"查看离线副本").performClick();
        assertTrue(text(root()).contains("旧身份待确认"));assertTrue(status(activity).contains("身份未在线核实"));assertNull(new LocalRemindersStore(activity).readDay(day));
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"将当前离线副本存入本机").performClick();
        waitFor(()->status(activity).startsWith("本机保存的提醒"));LocalRemindersStore.Entry adopted=new LocalRemindersStore(activity).readDay(day);
        assertEquals(LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,adopted.origin);assertTrue(text(root()).contains("旧身份待确认摘要"));
        int opens=identityOpens;invoke(activity,"reload");waitFor(()->status(activity).startsWith("本机保存的提醒"));assertEquals(opens,identityOpens);
    }
    @Test public void verifiedScopeChangeAndDenialCannotExposeOtherRemoteCachesOrDeleteLocalCopies() throws Exception {
        NativeRemindersActivity activity=withLocal();String day=RemindersReader.today(System.currentTimeMillis());
        new ModuleCache(activity).write("foreign-scope","work-reminders:"+day,ModuleData.complete(ReminderPresentationTest.day(day,"不得显示的其他范围")),100);
        scope.set("new-current-scope");apiError.set(new ApiClient.ApiException(403,"DENIED","Synthetic denied"));invoke(activity,"importOnline");
        waitFor(()->status(activity).contains("权限需要核对"));assertFalse(text(root()).contains("不得显示的其他范围"));assertFalse(text(root()).contains("完整尾部"));
        assertNotNull(new LocalRemindersStore(activity).readDay(day));invoke(activity,"reload");loaded(activity);
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"本机每日通知").performClick();
        assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("本地每日提醒未开启"));assertFalse(new ReminderNotifications(activity).state().requested);
    }
    @Test public void malformedOnlineTimeDoesNotReplaceACompleteLocalCopyOrShowPartialCards() throws Exception {
        NativeRemindersActivity activity=withLocal();String day=RemindersReader.today(System.currentTimeMillis());JSONObject bad=ReminderPresentationTest.day(day,"不得显示的半条摘要");
        bad.getJSONArray("items").getJSONObject(0).put("updated_at","invalid");responseOverride.set(bad);invoke(activity,"importOnline");
        waitFor(()->status(activity).contains("格式无法验证"));assertFalse(text(root()).contains("不得显示的半条摘要"));assertFalse(text(root()).contains("暂无工作提醒"));
        assertEquals(2,new LocalRemindersStore(activity).readDay(day).data.payload.getJSONArray("items").length());invoke(activity,"reload");loaded(activity);
    }
    @Test public void onlineDateChangeCancelsOldImportAndReturnsToTheSelectedLocalDay() throws Exception {
        String old="2026-10-27",latest="2026-10-26";seed(latest);NativeRemindersActivity activity=launch(null);select(activity,old);localEmpty(activity);
        gate.set(new CountDownLatch(1));gatedDay.set(old);invoke(activity,"importOnline");waitFor(()->paths.contains("/api/v1/work-reminders?date="+old));
        select(activity,latest);loaded(activity);gate.get().countDown();idle();assertTrue(text(root()).contains("合成提醒 · "+latest));
        assertFalse(text(root()).contains("合成提醒 · "+old));assertNull(new LocalRemindersStore(activity).readDay(old));
    }
    @Test public void pauseCancelsOnlineImportAndResumeOnlyReadsLocalWithoutAutomaticRetry() throws Exception {
        NativeRemindersActivity activity=withLocal();String day=RemindersReader.today(System.currentTimeMillis());gate.set(new CountDownLatch(1));gatedDay.set(day);
        invoke(activity,"importOnline");waitFor(()->paths.size()==1);controller.pause();gate.get().countDown();idle();controller.resume();loaded(activity);
        assertEquals(1,paths.size());assertEquals(1,identityOpens);assertTrue(status(activity).startsWith("本机保存的提醒"));
    }
    @Test public void retryAfterLimitsOnlyExplicitOnlineImportAndSurvivesRecreationWithoutAutoRetry() throws Exception {
        NativeRemindersActivity activity=withLocal();apiError.set(new ApiClient.ApiException(429,"LIMITED","稍后再试",30000));invoke(activity,"importOnline");
        waitFor(()->status(controller.get()).contains("读取未完成"));int reads=paths.size();shell(activity).settingsButton.performClick();
        assertFalse(button(sheet(activity).getWindow().getDecorView(),"导入在线提醒").isEnabled());
        Bundle saved=new Bundle();controller.saveInstanceState(saved);closePage();activity=launch(saved);loaded(activity);assertEquals(reads,paths.size());
        assertFalse(button(sheet(activity).getWindow().getDecorView(),"导入在线提醒").isEnabled());
        assertTrue(button(sheet(activity).getWindow().getDecorView(),"重新读取本机提醒").isEnabled());
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(35000));assertTrue(button(sheet(activity).getWindow().getDecorView(),"导入在线提醒").isEnabled());assertEquals(reads,paths.size());
        apiError.set(null);button(sheet(activity).getWindow().getDecorView(),"导入在线提醒").performClick();loaded(activity);assertTrue(paths.size()>reads);
    }
    @Test public void settingsSheetBackCancelAndRecreationNeverScheduleOrAskPermission() throws Exception {
        NativeRemindersActivity activity=withLocal();assertNull(Shadows.shadowOf(activity).getLastRequestedPermission());
        shell(activity).settingsButton.performClick();Dialog settings=sheet(activity);settings.onBackPressed();assertFalse(settings.isShowing());
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"本机每日通知").performClick();
        assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("系统可能延迟，不保证准点"));
        Bundle saved=new Bundle();controller.saveInstanceState(saved);closePage();activity=launch(saved);loaded(activity);
        assertTrue(sheet(activity).isShowing());assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("选择时间：09:00"));
        assertNull(Shadows.shadowOf(activity).getLastRequestedPermission());assertFalse(new ReminderNotifications(activity).state().requested);assertNoNotificationChannel(activity);
        button(sheet(activity).getWindow().getDecorView(),"×").performClick();assertNull(sheet(activity));assertTrue(text(root()).contains("完整尾部"));assertEquals(0,identityOpens);
    }
    @Test public void notificationPermissionIsOnlyRequestedByEnableAndDenialDoesNotSchedule() throws Exception {
        NativeRemindersActivity activity=withLocal();shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"本机每日通知").performClick();
        assertNull(Shadows.shadowOf(activity).getLastRequestedPermission());button(sheet(activity).getWindow().getDecorView(),"启用本机每日通知").performClick();
        assertNotNull(Shadows.shadowOf(activity).getLastRequestedPermission());assertFalse(new ReminderNotifications(activity).state().requested);assertNoNotificationChannel(activity);
        activity.onRequestPermissionsResult(5352,new String[]{"android.permission.POST_NOTIFICATIONS"},new int[]{-1});
        assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("通知权限未允许"));assertFalse(new ReminderNotifications(activity).state().requested);
    }
    @Test public void cancellingAPendingPermissionCannotEnableFromALateGrant() throws Exception {
        NativeRemindersActivity activity=withLocal();shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"本机每日通知").performClick();
        button(sheet(activity).getWindow().getDecorView(),"启用本机每日通知").performClick();assertNotNull(Shadows.shadowOf(activity).getLastRequestedPermission());
        button(sheet(activity).getWindow().getDecorView(),"×").performClick();Shadows.shadowOf(RuntimeEnvironment.getApplication()).grantPermissions("android.permission.POST_NOTIFICATIONS");
        activity.onRequestPermissionsResult(5352,new String[]{"android.permission.POST_NOTIFICATIONS"},new int[]{0});assertFalse(new ReminderNotifications(activity).state().requested);assertNoNotificationChannel(activity);
    }
    @Test @Config(sdk=28) public void secondaryEnableDisableAndFailureUseRealNotificationStateWithAFakePlatform() throws Exception {
        NativeRemindersActivity activity=withLocal();FakeNotificationPlatform platform=new FakeNotificationPlatform();long now=java.time.Instant.parse("2026-10-28T00:00:00Z").toEpochMilli();
        ReminderNotifications local=new ReminderNotifications(activity,platform,()->now);Field target=NativeRemindersActivity.class.getDeclaredField("notifications");target.setAccessible(true);target.set(activity,local);
        shell(activity).settingsButton.performClick();button(sheet(activity).getWindow().getDecorView(),"本机每日通知").performClick();assertEquals(0,platform.schedules);assertEquals(0,platform.channelCreations);
        button(sheet(activity).getWindow().getDecorView(),"启用本机每日通知").performClick();assertTrue(local.state().enabled);assertEquals(1,platform.schedules);assertEquals(1,platform.channelCreations);
        assertEquals(ReminderNotifications.nextTriggerMillis(now,9,0),platform.at);assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("可能延迟"));assertEquals(0,platform.posts);
        button(sheet(activity).getWindow().getDecorView(),"关闭本机每日通知").performClick();assertFalse(local.state().requested);assertFalse(local.state().enabled);assertTrue(platform.cancellations>0);
        platform.failSchedule=true;button(sheet(activity).getWindow().getDecorView(),"启用本机每日通知").performClick();assertFalse(local.state().enabled);assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("未能安排"));assertEquals(0,platform.posts);
    }
    @Test public void notificationTodayIntentOverridesRestoredDateUsingOnlyLocalData() throws Exception {
        String today=RemindersReader.today(System.currentTimeMillis());seed(today);Bundle saved=new Bundle();saved.putString("reminders.date","2026-10-20");
        Intent intent=new Intent(RuntimeEnvironment.getApplication(),NativeRemindersActivity.class).putExtra(ReminderNotifications.EXTRA_OPEN_TODAY,true);
        NativeRemindersActivity activity=launch(saved,intent);loaded(activity);assertEquals(today,field(activity,"dateButton",Button.class).getText().toString());
        assertFalse(activity.getIntent().getBooleanExtra(ReminderNotifications.EXTRA_OPEN_TODAY,false));assertFalse(new ReminderNotifications(activity).state().requested);assertEquals(0,identityOpens);
    }
    @Test public void navigationHandsTheSharedKeyToTheParentWithoutDefiningAnObsoleteModuleCatalog() throws Exception {
        NativeRemindersActivity activity=withLocal();activity.onNavigate("todo");Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertNotNull(intent);
        assertEquals(NativeWorkbenchActivity.class.getName(),intent.getComponent().getClassName());assertEquals("todo",intent.getStringExtra(NativeRemindersActivity.EXTRA_NATIVE_TAB));assertTrue(activity.isFinishing());assertEquals(0,identityOpens);
    }
    @Test public void notificationSettingsSecondaryIntentIsLocalAndDoesNotPromptOnEntry()throws Exception{
        Intent intent=new Intent(RuntimeEnvironment.getApplication(),NativeRemindersActivity.class).putExtra(NativeRemindersActivity.EXTRA_NOTIFICATION_SETTINGS,true);
        NativeRemindersActivity activity=launch(null,intent);localEmpty(activity);assertNotNull(sheet(activity));assertTrue(text(sheet(activity).getWindow().getDecorView()).contains("本地每日提醒未开启"));
        assertNull(Shadows.shadowOf(activity).getLastRequestedPermission());assertFalse(new ReminderNotifications(activity).state().requested);assertEquals(0,identityOpens);assertTrue(paths.isEmpty());
    }
    private static final class FakeNotificationPlatform implements ReminderNotifications.Platform {
        int schedules,channelCreations,cancellations,posts;long at;boolean created,failSchedule;
        public boolean permissionGranted(){return true;}public boolean appNotificationsEnabled(){return true;}public boolean channelCreated(){return created;}public boolean channelBlocked(){return false;}
        public void ensureChannel(){created=true;channelCreations++;}public void schedule(long when){schedules++;if(failSchedule)throw new IllegalStateException("Synthetic failure");at=when;}
        public void cancelAlarm(){cancellations++;}public void cancelNotification(){}public void postNotification(){posts++;}
    }
    private void seed(String day)throws Exception{new LocalRemindersStore(RuntimeEnvironment.getApplication()).importCompleteDay(day,ModuleData.complete(syntheticResponse(day)),java.time.Instant.parse("2026-10-28T01:23:00Z").toEpochMilli(),LocalRemindersStore.Origin.VERIFIED_ONLINE);}
    private NativeRemindersActivity withLocal()throws Exception{seed(RemindersReader.today(System.currentTimeMillis()));NativeRemindersActivity activity=launch(null);loaded(activity);return activity;}
    private JSONObject syntheticResponse(String day)throws Exception{
        JSONObject data=ReminderPresentationTest.day(day,"合成提醒 · "+day+"\n请核对当日安排。\n仅为布局样例。");
        JSONObject second=new JSONObject(data.getJSONArray("items").getJSONObject(0).toString()).put("id","00000000-0000-4000-8000-000000000032").put("summary",longText).put("updated_at","2026-10-28T06:05:00Z");
        return data.put("items",data.getJSONArray("items").put(second));
    }
    private static void localEmpty(NativeRemindersActivity activity)throws Exception{waitFor(()->exact(activity.getWindow().getDecorView(),"本机暂无工作提醒")!=null);}

    private NativeRemindersActivity launch(Bundle saved) { return launch(saved, null); }
    private NativeRemindersActivity launch(Bundle saved, Intent intent) {
        controller = intent == null ? Robolectric.buildActivity(NativeRemindersActivity.class) : Robolectric.buildActivity(NativeRemindersActivity.class, intent);
        controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);
        controller.create(saved).start().resume().visible(); return controller.get();
    }
    private void closePage() { if (controller != null) { NativeRemindersActivity old=controller.get(); controller.pause().stop().destroy(); controller=null; try { assertTrue(field(old,"localReader",ExecutorService.class).awaitTermination(10,TimeUnit.SECONDS)); } catch(Exception failure) { throw new AssertionError(failure); } } }
    private static void loaded(NativeRemindersActivity activity) throws Exception { waitFor(() -> status(activity).startsWith("本机保存的提醒") && exact(activity.getWindow().getDecorView(), "14:05") != null); }
    private static void waitFor(Callable<Boolean> condition) throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
        do { idle(); if (condition.call()) return; Thread.sleep(10); } while (System.nanoTime() < end);
        fail("Synthetic native reminder condition timed out");
    }
    private static void idle() { Shadows.shadowOf(Looper.getMainLooper()).idle(); }
    private View root() { return controller.get().getWindow().getDecorView(); }
    private static String status(NativeRemindersActivity activity) throws Exception { return field(activity, "status", TextView.class).getText().toString(); }
    private static NativePageShell shell(NativeRemindersActivity activity) throws Exception { return field(activity, "shell", NativePageShell.class); }
    private static Dialog sheet(NativeRemindersActivity activity) throws Exception { return field(activity, "sheet", Dialog.class); }
    private static void select(NativeRemindersActivity activity, String date) throws Exception { Method method = NativeRemindersActivity.class.getDeclaredMethod("selectDate", String.class); method.setAccessible(true); method.invoke(activity, date); }
    private static void invoke(NativeRemindersActivity activity, String name) throws Exception { Method method = NativeRemindersActivity.class.getDeclaredMethod(name); method.setAccessible(true); method.invoke(activity); }
    private static <T> T field(Object object, String name, Class<T> type) throws Exception { Field field = object.getClass().getDeclaredField(name); field.setAccessible(true); return type.cast(field.get(object)); }
    private static void stopRuntime() throws Exception {
        Field instance = ModuleRuntime.class.getDeclaredField("instance"); instance.setAccessible(true); Object runtime = instance.get(null); ExecutorService worker = null;
        if (runtime != null) worker = field(runtime, "worker", ExecutorService.class); ModuleRuntime.resetForTests();
        if (worker != null) assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
    }
    private static Button button(View root, String value) { TextView text = exact(root, value); assertTrue("Missing button " + value, text instanceof Button); return (Button) text; }
    private static TextView exact(View view, String value) {
        if (view instanceof TextView && value.contentEquals(((TextView) view).getText())) return (TextView) view;
        if (view instanceof ViewGroup) for (int i=0; i<((ViewGroup) view).getChildCount(); i++) { TextView found = exact(((ViewGroup) view).getChildAt(i), value); if (found != null) return found; }
        return null;
    }
    private static String text(View view) {
        if (view.getVisibility() != View.VISIBLE) return "";
        StringBuilder value = new StringBuilder(); if (view instanceof TextView) value.append(((TextView) view).getText()).append('\n');
        if (view instanceof ViewGroup) for (int i=0; i<((ViewGroup) view).getChildCount(); i++) value.append(text(((ViewGroup) view).getChildAt(i))); return value.toString();
    }
    private static boolean hasType(View view, Class<?> type) {
        if (type.isInstance(view)) return true; if (view instanceof ViewGroup) for (int i=0;i<((ViewGroup)view).getChildCount();i++) if (hasType(((ViewGroup)view).getChildAt(i),type))return true;return false;
    }
    private static void assertNoNotificationChannel(NativeRemindersActivity activity) { assertNull(((NotificationManager)activity.getSystemService(Context.NOTIFICATION_SERVICE)).getNotificationChannel(ReminderNotifications.CHANNEL_ID)); }
    private static void noHorizontalOverflow(View view) {
        if (!(view instanceof ViewGroup)) return;
        ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){View child=group.getChildAt(i);if(child.getVisibility()==View.GONE)continue;
            assertTrue(child.getClass().getName()+" overflows left", child.getLeft()>=0);assertTrue(child.getClass().getName()+" overflows right",child.getRight()<=group.getMeasuredWidth());noHorizontalOverflow(child);}
    }
    private static void assertProseLineHeight(View view) {
        if (view instanceof TextView && "reminder_summary".equals(view.getTag())) {
            TextView prose=(TextView)view; assertNotNull(prose.getLayout());
            if (prose.getLineCount()>1) assertEquals("CSS 14px × 1.8 line advance",25,prose.getLayout().getLineBaseline(1)-prose.getLayout().getLineBaseline(0));
        }
        if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)assertProseLineHeight(((ViewGroup)view).getChildAt(i));
    }
    private static void render(NativeRemindersActivity activity,String name,int width,int height)throws Exception {
        NativePageShell shell = shell(activity); View root=shell.host;
        WindowInsets zero=new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.ime(),false).build();
        root.dispatchApplyWindowInsets(zero);
        root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height);idle();
        noHorizontalOverflow(root);assertProseLineHeight(root);assertNull(activity.getActionBar());assertEquals(0,shell.root.getPaddingTop());assertEquals(width,root.getMeasuredWidth());assertEquals(height,root.getMeasuredHeight());
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));
        File directory=new File("../../../validation/native-301-reminders-renders");assertTrue(directory.isDirectory()||directory.mkdirs());File image=new File(directory,name);
        try(FileOutputStream output=new FileOutputStream(image)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,output));}bitmap.recycle();assertTrue(image.length()>1024);
        JSONObject receipt=new JSONObject().put("image",name).put("renderer","Robolectric 4.14.1 GraphicsMode.NATIVE / Android View.draw and Skia")
                .put("width",width).put("height",height).put("api",35).put("synthetic_data_only",true).put("actual_device_acceptance",false)
                .put("basis","Exact verified deployed-b242 reminder DOM and final CSS; no authentic 3.0.1 reminder phone photo exists")
                .put("theme","Theme.Material.Light.NoActionBar applied before onCreate; manifest=--none")
                .put("viewport","App content only; system-bar, cutout and IME insets explicitly zero. No image cropping.")
                .put("root_padding_top",shell.root.getPaddingTop()).put("action_bar_present",activity.getActionBar()!=null).put("webview_count",0).put("local_first",true).put("automatic_network_requests",0).put("navigation_catalog","Shared shell supplied by parent; final catalog follows current website, not frozen old five tabs")
                .put("limitations","Cloud native framework rendering only. No physical phone, emulator, real IME, notification delivery or OPPO acceptance.");
        Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }
}

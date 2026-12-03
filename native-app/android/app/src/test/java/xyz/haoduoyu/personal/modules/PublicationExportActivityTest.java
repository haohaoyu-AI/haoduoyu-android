package xyz.haoduoyu.personal.modules;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebView;
import android.widget.Button;
import android.widget.TextView;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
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
import org.robolectric.shadows.ShadowToast;
import xyz.haoduoyu.personal.MainActivity;
import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.DraftExportFile;
import static org.junit.Assert.*;

/** Explicit synthetic downloads and SAF streams only. Never reads cookies or a production endpoint. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=28)
@LooperMode(LooperMode.Mode.PAUSED)
public final class PublicationExportActivityTest {
    private static final String PREFS="publication-export-state",TOKEN="publication_export_token";
    private static final String HEADER="id,account_name,platform,title,url,published_at,started_at,duration_seconds,production_mode,summary,notes";
    private ActivityController<PublicationExportActivity> controller;
    private PublicationExportActivity activity;
    private PublicationExportActivity.Provider previous;
    private Fake fake;
    private final CountDownLatch writingEntered=new CountDownLatch(1),writingRelease=new CountDownLatch(1);
    private static byte[] csv(){return ("\ufeff"+HEADER+"\r\n\"synthetic-id\",\"公开账号\",\"知乎\",\"'=1+1\",\"https://example.invalid/a\",\"2026-11-09\",\"\",\"60\",\"native\",\"首行\r\n次行\",\"备注🐟\"").getBytes(StandardCharsets.UTF_8);}
    private static final class Fake implements PublicationExportActivity.Downloader {
        final AtomicInteger calls=new AtomicInteger();final CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        volatile Exception failure;volatile boolean blocked;byte[] bytes=csv();
        public PublicationExportActivity.Download read() throws Exception {
            calls.incrementAndGet();if(blocked){entered.countDown();boolean done=false;while(!done)try{done=release.await(5,TimeUnit.SECONDS);if(!done)throw new IOException("Synthetic timeout");}catch(InterruptedException ignored){ }}
            if(failure!=null)throw failure;return new PublicationExportActivity.Download(bytes,"合成公开工作台 · 已核实范围");
        }
    }
    public static class ReceiptFailureApplication extends Application {
        int rejectedCommits;
        @Override public SharedPreferences getSharedPreferences(String name,int mode){
            SharedPreferences actual=super.getSharedPreferences(name,mode);
            if(!PREFS.equals(name))return actual;
            return (SharedPreferences)Proxy.newProxyInstance(SharedPreferences.class.getClassLoader(),new Class<?>[]{SharedPreferences.class},
                    (proxy,method,args)->"edit".equals(method.getName())?receiptEditor(actual.edit()):method.invoke(actual,args));
        }
        private SharedPreferences.Editor receiptEditor(SharedPreferences.Editor actual){
            AtomicBoolean writing=new AtomicBoolean();
            return (SharedPreferences.Editor)Proxy.newProxyInstance(SharedPreferences.Editor.class.getClassLoader(),new Class<?>[]{SharedPreferences.Editor.class},(proxy,method,args)->{
                if("putString".equals(method.getName())&&((String)args[0]).startsWith("state:")&&"working".equals(args[1]))writing.set(true);
                if("commit".equals(method.getName())&&writing.get()){rejectedCommits++;return false;}
                Object result=method.invoke(actual,args);
                return result==actual?proxy:result;
            });
        }
    }
    @Before public void setup(){
        previous=PublicationExportActivity.provider;fake=new Fake();PublicationExportActivity.provider=page->fake;
        RuntimeEnvironment.getApplication().getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit().clear().commit();ShadowToast.reset();
        File directory=new File(RuntimeEnvironment.getApplication().getCacheDir(),"publication-export-copies");File[] prior=directory.listFiles();if(prior!=null)for(File file:prior)assertTrue(file.delete());
    }
    @After public void cleanup()throws Exception{
        fake.release.countDown();writingRelease.countDown();if(controller!=null)controller.pause().stop().destroy();PublicationExportActivity.provider=previous;idle();
    }
    private void launch(){controller=Robolectric.buildActivity(PublicationExportActivity.class).setup();activity=controller.get();idle();}
    private void read()throws Exception{click("读取发布记录 CSV");await(()->button("选择文件并保存").isEnabled());}
    private ShadowActivity.IntentForResult choose()throws Exception{click("选择文件并保存");ShadowActivity.IntentForResult result=Shadows.shadowOf(activity).getNextStartedActivityForResult();assertNotNull(result);return result;}
    private Bundle recreate()throws Exception{
        Bundle saved=new Bundle();controller.pause().saveInstanceState(saved).stop().destroy();
        controller=Robolectric.buildActivity(PublicationExportActivity.class).create(saved).start().restoreInstanceState(saved).resume().visible();activity=controller.get();idle();return saved;
    }
    @Test public void openingNeverDownloadsOrOpensWebViewAndSavingNeedsSeparateChoice()throws Exception{
        launch();assertEquals(0,fake.calls.get());assertNull(first(activity.getWindow().getDecorView(),WebView.class));assertFalse(button("选择文件并保存").isEnabled());
        for(String notice:new String[]{"全部已发布记录","不含存稿","不按网站筛选","不是完整备份"})assertTrue(all().contains(notice));
        read();assertEquals(1,fake.calls.get());assertTrue(all().contains("已发布记录 1 条"));assertTrue(all().contains("合成公开工作台"));assertFalse(all().contains("首行"));
        assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());ShadowActivity.IntentForResult picker=choose();assertEquals(Intent.ACTION_CREATE_DOCUMENT,picker.intent.getAction());assertEquals("text/csv",picker.intent.getType());assertEquals("haoduoyu-articles.csv",picker.intent.getStringExtra(Intent.EXTRA_TITLE));assertNull(picker.intent.getData());assertNull(picker.intent.getStringExtra(Intent.EXTRA_TEXT));
    }
    @Test public void pickerRotationRestoresOnlyTokenAndWritesExactFrozenBytes()throws Exception{
        launch();read();byte[] expected=fake.bytes.clone();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);Bundle saved=recreate();
        assertEquals(token,saved.getString(TOKEN));assertFalse(saved.toString().contains("首行"));assertFalse(saved.toString().contains("base64"));assertFalse(saved.toString().contains("合成公开工作台"));
        await(()->all().contains("已发布记录 1 条"));assertFalse(button("选择文件并保存").isEnabled());
        fake.bytes=("\ufeff"+HEADER).getBytes(StandardCharsets.UTF_8);ByteArrayOutputStream bytes=new ByteArrayOutputStream();AtomicBoolean closed=new AtomicBoolean();Uri uri=Uri.parse("content://synthetic-publications/frozen.csv");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(uri,new FilterOutputStream(bytes){@Override public void close()throws IOException{super.close();closed.set(true);}});
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));await(closed::get);await(()->!file(token).exists());assertArrayEquals(expected,bytes.toByteArray());assertEquals(1,fake.calls.get());
    }
    @Test public void cancellingPickerDeletesFrozenCopyWithoutAnotherDownload()throws Exception{
        launch();read();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);assertTrue(file(token).isFile());
        activity.onActivityResult(picker.requestCode,Activity.RESULT_CANCELED,null);assertFalse(file(token).exists());assertEquals("",field("token",String.class));assertFalse(button("选择文件并保存").isEnabled());assertTrue(button("读取发布记录 CSV").isEnabled());assertEquals(1,fake.calls.get());
    }
    @Test public void corruptedFrozenCsvFailsHashCheckBeforeOpeningDestination()throws Exception{
        launch();read();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);File directory=file(token).getParentFile();
        JSONObject staged=DraftExportFile.read(directory,token),content=new JSONObject(staged.getString("content"));content.getJSONObject("metadata").put("sha256","not-the-original-hash");
        String replacement=DraftExportFile.stage(directory,"application/json","synthetic.json",content.toString());Files.write(file(token).toPath(),Files.readAllBytes(file(replacement).toPath()));DraftExportFile.discard(directory,replacement);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();Uri uri=Uri.parse("content://synthetic-publications/corrupt.csv");Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(uri,bytes);
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));await(()->!file(token).exists()&&lastToast().contains("保存未完成"));assertEquals(0,bytes.size());assertEquals(1,fake.calls.get());
    }
    @Test public void partialTargetFailureWarnsAndNeverRetriesOrChangesSourceBytes()throws Exception{
        launch();read();byte[] expected=fake.bytes.clone();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);AtomicInteger written=new AtomicInteger();Uri uri=Uri.parse("content://synthetic-publications/failing.csv");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(uri,new OutputStream(){public void write(int value)throws IOException{if(written.incrementAndGet()>12)throw new IOException("Synthetic partial write");}});
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));await(()->lastToast().contains("目标文件可能不完整"));assertTrue(written.get()>0);await(()->!file(token).exists());assertArrayEquals(expected,fake.bytes);assertEquals(1,fake.calls.get());
    }
    @Test @Config(application=ReceiptFailureApplication.class)
    public void failedWorkingReceiptNeverOpensOrTruncatesSelectedDocument()throws Exception{
        launch();read();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);
        assertTrue(file(token).isFile());
        byte[] original="existing synthetic destination".getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream target=new ByteArrayOutputStream();target.write(original);
        AtomicInteger opens=new AtomicInteger();Uri uri=Uri.parse("content://synthetic-publications/receipt-failure.csv");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStreamSupplier(uri,()->{
            opens.incrementAndGet();target.reset();return target;
        });
        Intent result=new Intent().setData(uri);
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,result);
        await(()->!file(token).exists());
        assertEquals(1,((ReceiptFailureApplication)RuntimeEnvironment.getApplication()).rejectedCommits);
        assertEquals(0,opens.get());assertArrayEquals(original,target.toByteArray());
        assertTrue(all().contains("无法保存导出收据，未打开目标文件"));
        assertTrue(button("读取发布记录 CSV").isEnabled());assertEquals(1,fake.calls.get());
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,result);idle();
        assertEquals(0,opens.get());assertArrayEquals(original,target.toByteArray());
        assertTrue(all().contains("文件选择结果已失效"));
    }
    @Test public void writingSurvivesRotationAndCompletionIsShownOnlyOnce()throws Exception{
        launch();read();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);ByteArrayOutputStream bytes=new ByteArrayOutputStream();AtomicBoolean closed=new AtomicBoolean();Uri uri=Uri.parse("content://synthetic-publications/slow.csv");
        Shadows.shadowOf(activity.getContentResolver()).registerOutputStream(uri,new OutputStream(){
            public void write(int value){bytes.write(value);}
            @Override public void write(byte[] value)throws IOException{writingEntered.countDown();try{if(!writingRelease.await(5,TimeUnit.SECONDS))throw new IOException("Synthetic write timeout");}catch(InterruptedException failure){throw new IOException(failure);}bytes.write(value);}
            @Override public void close(){closed.set(true);}
        });
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(uri));assertTrue(writingEntered.await(3,TimeUnit.SECONDS));recreate();assertFalse(button("读取发布记录 CSV").isEnabled());writingRelease.countDown();
        await(()->closed.get()&&button("读取发布记录 CSV").isEnabled()&&lastToast().contains("CSV 已保存"));assertArrayEquals(csv(),bytes.toByteArray());assertFalse(file(token).exists());
        ShadowToast.reset();controller.pause().resume();idle();assertEquals("",lastToast());
    }
    @Test public void staleBackgroundReadIsDiscardedAndNeverStartsPicker()throws Exception{
        fake.blocked=true;launch();click("读取发布记录 CSV");assertTrue(fake.entered.await(3,TimeUnit.SECONDS));ExecutorService executor=field("reader",ExecutorService.class);
        controller.pause().stop().destroy();controller=null;fake.release.countDown();await(executor::isTerminated);idle();
        assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());assertEquals("",field("token",String.class));File directory=new File(activity.getCacheDir(),"publication-export-copies");File[] files=directory.listFiles();assertTrue(files==null||files.length==0);
    }
    @Test public void pausedReadIsCancelledAndResumeDoesNotAutomaticallyRetry()throws Exception{
        fake.blocked=true;launch();click("读取发布记录 CSV");assertTrue(fake.entered.await(3,TimeUnit.SECONDS));controller.pause();fake.release.countDown();
        field("reader",ExecutorService.class).submit(()->{}).get(5,TimeUnit.SECONDS);idle();assertEquals("",field("token",String.class));assertNull(Shadows.shadowOf(activity).getNextStartedActivityForResult());
        controller.resume();idle();assertEquals(1,fake.calls.get());assertTrue(button("读取发布记录 CSV").isEnabled());assertFalse(button("选择文件并保存").isEnabled());
        File[] copies=new File(activity.getCacheDir(),"publication-export-copies").listFiles();assertTrue(copies==null||copies.length==0);
    }
    @Test public void readyCopySurvivesRotationWithoutReadingAgainAndControlsAreScrollable()throws Exception{
        launch();assertNotNull(first(activity.getWindow().getDecorView(),android.widget.ScrollView.class));read();String token=field("token",String.class);Bundle saved=recreate();
        assertEquals(token,saved.getString(TOKEN));await(()->button("选择文件并保存").isEnabled());assertTrue(all().contains("已发布记录 1 条"));assertEquals(1,fake.calls.get());
        ShadowActivity.IntentForResult picker=choose();activity.onActivityResult(picker.requestCode,Activity.RESULT_CANCELED,null);assertFalse(file(token).exists());
    }
    @Test public void authorizationFailureOnlyOffersManualExistingLogin()throws Exception{
        fake.failure=new ApiClient.ApiException(401,"UNAUTHORIZED","synthetic");launch();click("读取发布记录 CSV");await(()->all().contains("登录或访问权限需要核对"));
        assertEquals(View.VISIBLE,button("查看现有登录入口").getVisibility());assertFalse(button("选择文件并保存").isEnabled());assertNull(Shadows.shadowOf(activity).getNextStartedActivity());assertEquals(1,fake.calls.get());
        click("查看现有登录入口");Intent intent=Shadows.shadowOf(activity).getNextStartedActivity();assertEquals(MainActivity.class.getName(),intent.getComponent().getClassName());assertTrue(intent.getBooleanExtra(MainActivity.EXPLICIT_WEB_EXTRA,false));
    }
    @Test public void forbiddenDoesNotRetainAnEarlierIdentitysFrozenCopy()throws Exception{
        launch();read();String old=field("token",String.class);fake.failure=new ApiClient.ApiException(403,"FORBIDDEN","synthetic");click("读取发布记录 CSV");
        await(()->all().contains("登录或访问权限需要核对"));assertFalse(file(old).exists());assertEquals("",field("token",String.class));assertFalse(all().contains("合成公开工作台"));assertEquals(2,fake.calls.get());
    }
    @Test public void rateLimitCooldownSurvivesRotationWithoutAutomaticRetry()throws Exception{
        fake.failure=new ApiClient.ApiException(429,"RATE_LIMITED","synthetic",60000);launch();click("读取发布记录 CSV");await(()->all().contains("读取过于频繁"));
        assertFalse(button("读取发布记录 CSV").isEnabled());button("读取发布记录 CSV").performClick();idle();assertEquals(1,fake.calls.get());recreate();assertFalse(button("读取发布记录 CSV").isEnabled());assertEquals(1,fake.calls.get());
    }
    @Test public void unknownProcessResultIsNotReportedAsSuccessOrRetried()throws Exception{
        controller = Robolectric.buildActivity(PublicationExportActivity.class).create().start();
        activity = controller.get();
        SharedPreferences prefs = activity.getApplicationContext().getSharedPreferences(PREFS,Context.MODE_PRIVATE);
        String key = "state:" + UUID.randomUUID();
        assertTrue("The synthetic prior-process receipt must exist before resume",
                prefs.edit().putString(key,"working").commit());
        assertEquals("working",prefs.getString(key,""));
        controller.resume().visible();
        await(() -> !prefs.contains(key) && lastToast().contains("结果未确认"));
        assertFalse(lastToast().contains("已保存"));
        assertEquals(0,fake.calls.get());
        ShadowToast.reset();
        controller.pause().resume();
        idle();
        assertEquals("",lastToast());
    }
    @Test public void malformedCsvAndUnexpectedDestinationCannotBeExported()throws Exception{
        fake.bytes="not a csv".getBytes(StandardCharsets.UTF_8);launch();click("读取发布记录 CSV");await(()->all().contains("校验失败"));assertEquals("",field("token",String.class));assertFalse(button("选择文件并保存").isEnabled());
        fake.bytes=csv();read();ShadowActivity.IntentForResult picker=choose();String token=field("token",String.class);activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(Uri.parse("file:///not-allowed.csv")));assertFalse(file(token).exists());assertTrue(all().contains("保存位置无效"));
        activity.onActivityResult(picker.requestCode,Activity.RESULT_OK,new Intent().setData(Uri.parse("content://synthetic-publications/stale.csv")));assertTrue(all().contains("文件选择结果已失效"));
    }
    private File file(String token){return new File(new File(activity.getCacheDir(),"publication-export-copies"),token+".json");}
    private static String lastToast(){CharSequence value=ShadowToast.getTextOfLatestToast();return value==null?"":value.toString();}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private void click(String label){Button b=button(label);assertNotNull(label,b);b.performClick();idle();}
    private Button button(String label){return button(activity.getWindow().getDecorView(),label);}
    private static Button button(View view,String label){if(view instanceof Button&&label.contentEquals(((Button)view).getText()))return(Button)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){Button found=button(((ViewGroup)view).getChildAt(i),label);if(found!=null)return found;}return null;}
    private String all(){return text(activity.getWindow().getDecorView());}
    private static String text(View view){StringBuilder value=new StringBuilder();if(view instanceof TextView)value.append(((TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)value.append(text(((ViewGroup)view).getChildAt(i)));return value.toString();}
    private static <T extends View>T first(View view,Class<T> type){if(type.isInstance(view))return type.cast(view);if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){T found=first(((ViewGroup)view).getChildAt(i),type);if(found!=null)return found;}return null;}
    private <T>T field(String name,Class<T> type)throws Exception{java.lang.reflect.Field field=PublicationExportActivity.class.getDeclaredField(name);field.setAccessible(true);return type.cast(field.get(activity));}
    private static void await(BooleanSupplier condition)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);do{idle();if(condition.getAsBoolean())return;Thread.sleep(10);}while(System.nanoTime()<end);fail("Synthetic CSV flow did not finish");}
}

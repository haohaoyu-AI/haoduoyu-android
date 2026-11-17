package xyz.haoduoyu.personal.modules;

import android.app.Application;
import android.os.Bundle;
import android.os.Looper;
import android.view.View;
import java.io.File;
import java.util.UUID;
import java.util.concurrent.Callable;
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
import xyz.haoduoyu.personal.offline.ApiClient;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=28,application=NativeReadActivityTest.TestApplication.class)
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativeReadActivityTest {
    public static final class TestApplication extends Application {
        private File directory;
        @Override public File getNoBackupFilesDir(){if(directory==null)directory=new File(System.getProperty("java.io.tmpdir"),"nr-"+UUID.randomUUID());directory.mkdirs();return directory;}
    }
    public static final class Page extends NativeReadActivity {
        static Exception failure;
        static boolean badRender;
        int rendered,cleared;
        @Override public void onCreate(Bundle saved){super.onCreate(saved);createPage("Synthetic read page");reload();}
        @Override protected void reload(){request("base-contract",true,api->{if(failure!=null)throw failure;return ModuleData.complete(new JSONObject().put("value",1));},(data,cached,at)->{if(badRender)throw new IllegalArgumentException("invalid cached payload");rendered++;});}
        @Override protected void onReadAccessChanged(){cleared++;}
    }
    private ActivityController<Page> controller;
    @Before public void prepare(){ModuleRuntime.resetForTests();Page.failure=null;Page.badRender=false;ModuleRuntime.factory=auth->new ModuleRuntime.Session(new ModuleApi(){public JSONObject object(String path){throw new AssertionError("No network");}public JSONArray array(String path){throw new AssertionError("No network");}},"synthetic-page");}
    @After public void stop(){if(controller!=null)controller.pause().stop().destroy();ModuleRuntime.resetForTests();Page.failure=null;Page.badRender=false;}
    private Page launch(){controller=Robolectric.buildActivity(Page.class).create().start().resume().visible();return controller.get();}
    private static void waitFor(Callable<Boolean> condition)throws Exception{long end=java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime()+10000L;do{Shadows.shadowOf(Looper.getMainLooper()).idle();if(condition.call())return;Thread.sleep(10);}while(java.lang.management.ManagementFactory.getRuntimeMXBean().getUptime()<end);fail("Synthetic page timed out");}
    @Test public void invalidRendererNeverCrashesOrClaimsSuccess()throws Exception{Page.badRender=true;Page page=launch();waitFor(()->page.refresh.isEnabled());assertEquals(0,page.rendered);assertTrue(page.state.getText().toString().contains("无法验证"));assertEquals(View.INVISIBLE,page.content.getVisibility());assertTrue(page.cleared>0);}
    @Test public void accessLossClearsRemoteViewsButLeavesLocalControlsUsable()throws Exception{Page page=launch();waitFor(()->page.rendered>0);Page.failure=new ApiClient.ApiException(403,"DENIED","synthetic denied");page.reload();waitFor(()->page.state.getText().toString().contains("权限需要核对"));assertEquals(View.GONE,page.content.getVisibility());assertEquals(View.VISIBLE,page.localControls.getVisibility());assertTrue(page.cleared>0);assertFalse(page.state.getText().toString().contains("上次完整副本"));}
    @Test public void retryAfterDoesNotAutomaticallyRefetch()throws Exception{Page.failure=new ApiClient.ApiException(429,"RATE_LIMITED","synthetic wait",60000);Page page=launch();waitFor(()->page.state.getText().toString().contains("稍后再试"));assertFalse(page.refresh.isEnabled());page.reload();assertFalse(page.refresh.isEnabled());assertTrue(page.state.getText().toString().contains("限制读取"));assertEquals(0,page.rendered);}
    @Test public void retryAfterUnlocksAfterBackgroundAndReturn()throws Exception{Page.failure=new ApiClient.ApiException(429,"RATE_LIMITED","synthetic wait",2000);Page page=launch();waitFor(()->page.state.getText().toString().contains("稍后再试"));controller.pause().stop();controller.start().resume();assertFalse(page.refresh.isEnabled());org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(3));Shadows.shadowOf(Looper.getMainLooper()).idle();assertTrue("Cooldown must unlock after lifecycle changes",page.refresh.isEnabled());}

}

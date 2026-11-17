package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Looper;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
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
import static org.junit.Assert.*;

/** Cloud native Android renders, not device screenshots or claims of a phone match. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class RecoveredModulesRenderTest {
    private ActivityController<RecoveredModulesActivity> controller;
    private RecoveredModulesActivity.Source source;
    private Context app;
    private final AtomicInteger onlineIdentityCalls=new AtomicInteger();

    @Before public void before() {
        app=RuntimeEnvironment.getApplication();source=RecoveredModulesActivity.source;ModuleRuntime.resetForTests();
        ModuleRuntime.factory=authenticated->{onlineIdentityCalls.incrementAndGet();throw new AssertionError("Synthetic retained archive render must not open network identity");};
    }
    @After public void after()throws Exception {
        if(controller!=null){java.lang.reflect.Field readerField=RecoveredModulesActivity.class.getDeclaredField("reader");readerField.setAccessible(true);ExecutorService reader=(ExecutorService)readerField.get(controller.get());controller.pause().stop().destroy();assertTrue(reader.awaitTermination(10,TimeUnit.SECONDS));}
        RecoveredModulesActivity.source=source;ModuleRuntime.resetForTests();RuntimeEnvironment.setFontScale(1f);Shadows.shadowOf(Looper.getMainLooper()).idle();assertEquals(0,onlineIdentityCalls.get());
    }
    @Test @Config(qualifiers="w360dp-h800dp-port-mdpi") public void renderArchiveListAndField360()throws Exception{capture(360,800,1f);}
    @Test @Config(qualifiers="w320dp-h800dp-port-mdpi") public void renderArchiveListAndField320()throws Exception{capture(320,800,1f);}
    @Test @Config(qualifiers="w320dp-h800dp-port-mdpi") public void renderArchiveListAndField320EnlargedFont()throws Exception{capture(320,800,1.3f);}
    @Test @Config(qualifiers="w640dp-h360dp-land-mdpi") public void renderArchiveListAndFieldShortLandscapeEnlargedFont()throws Exception{capture(640,360,1.3f);}

    private void capture(int width,int height,float fontScale)throws Exception {
        RuntimeEnvironment.setFontScale(fontScale);
        JSONObject fixture=RecoveredModulesCatalogTest.fixture();
        JSONObject article=fixture.getJSONObject("independent_modules").getJSONObject("review").getJSONArray("entries").getJSONObject(0).getJSONObject("data").getJSONArray("articles").getJSONObject(0);
        article.put("title","合成示例：把旧资料完整留下");
        String paragraph="这是用于云端原生界面检查的合成正文，不来自真实账号。\n\n这份归档可以按模块、记录和字段逐层查看。只读浏览不会覆盖当前资料，不连接网络，也不会执行历史队列。\n\n原始空格与换行保留。HTML 与网址仅作为文字显示：<b>合成示例</b> https://example.invalid/\n\n";
        String syntheticContent=String.join("",java.util.Collections.nCopies(40,paragraph));
        assertTrue("Synthetic field must exercise paging",syntheticContent.length()>RecoveredModulesActivity.PAGE_CHARS);
        article.put("content",syntheticContent);
        String id=RecoveredModulesCatalogTest.saveArchive(IndependentBackupActions.directory(app),fixture);
        Intent intent=new Intent(app,RecoveredModulesActivity.class).putExtra(RecoveredModulesActivity.EXTRA_ARCHIVE,id);
        controller=Robolectric.buildActivity(RecoveredModulesActivity.class,intent);controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);controller.create().start().resume().visible();
        View root=controller.get().findViewById(android.R.id.content).findViewWithTag("recovered_modules_host");assertNotNull(root);
        NativeContentReviewRenderTest.waitFor(()->((Button)root.findViewWithTag("recovery_retry")).isEnabled());
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.ime(),false).build());
        assertNull(controller.get().getActionBar());assertFalse(NativeContentReviewRenderTest.hasWebView(root));
        assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());assertFalse(app.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());
        assertEquals(0,onlineIdentityCalls.get());assertNull(Shadows.shadowOf(controller.get()).getNextStartedActivity());
        layout(root,width,height);ListView records=root.findViewWithTag("recovery_records");assertEquals(2,records.getCount());
        save(root,width,height,fontScale,"list");
        records.performItemClick(null,0,0);Shadows.shadowOf(Looper.getMainLooper()).idle();Spinner parts=root.findViewWithTag("recovery_parts");
        int selected=-1;for(int i=0;i<parts.getCount();i++)if("content".equals(parts.getItemAtPosition(i).toString()))selected=i;
        assertTrue(selected>=0);parts.setSelection(selected);Shadows.shadowOf(Looper.getMainLooper()).idle();layout(root,width,height);
        assertEquals("合成示例：把旧资料完整留下",((TextView)root.findViewWithTag("recovery_record_title")).getText().toString());
        assertTrue(((TextView)root.findViewWithTag("recovery_body")).getText().toString().startsWith("这是用于云端原生界面检查的合成正文"));
        View body=root.findViewWithTag("recovery_body");assertTrue("Field text needs a nonzero measured height",body.getHeight()>0);
        assertTrue("Scrolling field viewport must not collapse",((View)body.getParent()).getHeight()>0);
        android.graphics.Rect visible=new android.graphics.Rect();assertTrue("Field body must be visible",body.getGlobalVisibleRect(visible));assertTrue("Field body must have visible height",visible.height()>0);
        assertTrue(root.findViewWithTag("recovery_copy").isEnabled());assertTrue(root.findViewWithTag("recovery_next").isEnabled());
        for(String tag:new String[]{"recovery_previous","recovery_next","recovery_copy"}){
            View control=root.findViewWithTag(tag);assertTrue(tag+" must remain visible",control.isShown());assertTrue(tag+" needs an accessible touch target",control.getHeight()>=48);
            int[] location=new int[2];control.getLocationInWindow(location);int[] origin=new int[2];root.getLocationInWindow(origin);
            assertTrue(tag+" must not fall below captured app content",location[1]-origin[1]+control.getHeight()<=height);
        }
        save(root,width,height,fontScale,"field");
    }
    private static void layout(View root,int width,int height) {
        for(int i=0;i<3;i++){root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height);Shadows.shadowOf(Looper.getMainLooper()).idle();}
        NativeContentReviewRenderTest.assertNoOverflow(root);
    }
    private void save(View root,int width,int height,float fontScale,String screen)throws Exception {
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));
        File directory=new File("../../../validation/native-recovered-modules");assertTrue(directory.isDirectory()||directory.mkdirs());
        String name="recovered-modules-"+width+"-font"+Math.round(fontScale*100)+"-"+screen+".png";File image=new File(directory,name);
        try(FileOutputStream stream=new FileOutputStream(image)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}finally{bitmap.recycle();}assertTrue(image.length()>4096);
        JSONObject receipt=new JSONObject().put("image",name).put("screen",screen).put("renderer","Cloud native Android View.draw / Skia, Robolectric GraphicsMode.NATIVE")
                .put("sdk",35).put("width",width).put("height",height).put("font_scale",fontScale).put("app_content_only",true)
                .put("insets","System bars, cutout and IME explicitly zero; no cropping").put("theme","Theme.Material.Light.NoActionBar before onCreate; manifest=--none")
                .put("synthetic_data_only",true).put("source","Synthetic complete retained archive passed through real archive store and RecoveredModulesCatalog")
                .put("online_identity_calls",onlineIdentityCalls.get()).put("webview_count",0).put("phone_match_claim",false).put("phone_screenshot",false)
                .put("limitation","Cloud native render only. Not an emulator or physical phone screenshot; no real account, production archive or phone acceptance was tested.");
        Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }
}

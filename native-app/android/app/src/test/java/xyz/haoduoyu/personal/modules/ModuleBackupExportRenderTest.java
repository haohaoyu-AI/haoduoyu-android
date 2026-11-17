package xyz.haoduoyu.personal.modules;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.graphics.Rect;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ScrollView;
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
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import xyz.haoduoyu.personal.offline.NativeBackupExportFile;
import static org.junit.Assert.*;

/** API 35 cloud-native synthetic renders. These are not emulator/phone screenshots. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) @LooperMode(LooperMode.Mode.PAUSED)
public final class ModuleBackupExportRenderTest {
    private Context app;
    private ActivityController<ModuleBackupExportActivity> controller;
    private ModuleBackupExportActivity.Source original;
    private final AtomicInteger onlineCalls=new AtomicInteger();
    @Before public void before()throws Exception {
        app=RuntimeEnvironment.getApplication();original=ModuleBackupExportActivity.source;ModuleBackupExportActions.worker.submit(()->{}).get(10,TimeUnit.SECONDS);ModuleBackupExportActions.prefs(app).edit().clear().commit();
        ModuleRuntime.resetForTests();ModuleRuntime.factory=authenticated->{onlineCalls.incrementAndGet();throw new AssertionError("Synthetic export rendering must not resolve online identity");};
        new LocalAiReportsStore(app).importComplete(AiDailyPresentationTest.collection(AiDailyPresentationTest.row("synthetic-render","GPT","这是一份云端合成日报，用于检查范围选择界面。\n正文不会在范围清单或导出收据中泄露。🐟","2026-11-09T01:00:00Z")),10,LocalRemindersStore.Origin.EXPLICIT_OFFLINE_CHOICE,"");
    }
    @After public void after()throws Exception {
        if(controller!=null){java.lang.reflect.Field field=ModuleBackupExportActivity.class.getDeclaredField("reader");field.setAccessible(true);ExecutorService reader=(ExecutorService)field.get(controller.get());controller.pause().stop().destroy();assertTrue(reader.awaitTermination(15,TimeUnit.SECONDS));}
        ModuleBackupExportActivity.source=original;ModuleBackupExportActions.Receipt r=ModuleBackupExportActions.current(app);if(r!=null)ModuleBackupExportActions.acknowledge(app,r.id);
        ModuleBackupExportActions.worker.submit(()->{}).get(10,TimeUnit.SECONDS);
        ModuleRuntime.resetForTests();RuntimeEnvironment.setFontScale(1f);idle();assertEquals(0,onlineCalls.get());
    }
    @Test @Config(qualifiers="w360dp-h800dp-port-mdpi") public void renderSelectionAndUnknownReceipt360()throws Exception {capture(360,800,1f);}
    @Test @Config(qualifiers="w320dp-h800dp-port-mdpi") public void renderSelectionAndUnknownReceipt320Enlarged()throws Exception {capture(320,800,1.3f);}
    @Test @Config(qualifiers="w640dp-h360dp-land-mdpi") public void renderSelectionAndUnknownReceiptLandscapeEnlarged()throws Exception {capture(640,360,1.3f);}
    private void capture(int width,int height,float font)throws Exception {
        RuntimeEnvironment.setFontScale(font);controller=Robolectric.buildActivity(ModuleBackupExportActivity.class);controller.get().setTheme(android.R.style.Theme_Material_Light_NoActionBar);controller.create().start().resume().visible();
        View root=controller.get().findViewById(android.R.id.content).findViewWithTag("module_export_host");assertNotNull(root);
        NativeContentReviewRenderTest.waitFor(()->((Button)root.findViewWithTag("module_export_refresh")).isEnabled());
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.ime(),false).build());
        layout(root,width,height);Spinner choices=root.findViewWithTag("module_export_choices");assertEquals(2,choices.getCount());assertEquals(0,choices.getSelectedItemPosition());assertFalse(root.findViewWithTag("module_export_prepare").isEnabled());
        assertNull(controller.get().getActionBar());assertFalse(NativeContentReviewRenderTest.hasWebView(root));assertFalse(app.getDatabasePath("haoduoyu-offline.db").exists());assertFalse(app.getDatabasePath(LocalDiagnosisStore.DATABASE).exists());assertNull(Shadows.shadowOf(controller.get()).getNextStartedActivity());
        assertTrue(((TextView)root.findViewWithTag("module_export_notice")).getText().toString().contains("明文"));save(root,width,height,font,"unselected");
        choices.setSelection(1);idle();layout(root,width,height);assertTrue(root.findViewWithTag("module_export_prepare").isEnabled());scrollTo(root,"module_export_prepare");layout(root,width,height);assertVisibleControl(root,"module_export_prepare");save(root,width,height,font,"selected");
        ModuleBackupSelection.Choice choice=ModuleBackupSelection.list(app).choices.get(0);String stage=NativeBackupExportFile.stageModule(ModuleBackupExportActions.directory(app),ModuleBackupSelection.capture(app,choice));ModuleBackupExportActions.Receipt receipt=ModuleBackupExportActions.begin(app,stage);
        // Synthetic persisted writing receipt with no active worker models process loss.
        ModuleBackupExportActions.prefs(app).edit().putString(receipt.id+":state","writing").commit();controller.pause().resume();idle();layout(root,width,height);
        assertEquals("unknown",ModuleBackupExportActions.current(app).state);assertTrue(((TextView)root.findViewWithTag("module_export_receipt")).getText().toString().contains("不会自动重试"));assertFalse(root.findViewWithTag("module_export_prepare").isEnabled());assertFalse(root.findViewWithTag("module_export_cancel").isEnabled());assertTrue(root.findViewWithTag("module_export_acknowledge").isEnabled());
        scrollTo(root,"module_export_acknowledge");layout(root,width,height);assertVisibleControl(root,"module_export_acknowledge");save(root,width,height,font,"unknown-receipt");assertNull(Shadows.shadowOf(controller.get()).getNextStartedActivity());assertEquals(0,onlineCalls.get());
    }
    private static void scrollTo(View root,String tag){ScrollView scroll=findScroll(root);assertNotNull(scroll);View target=root.findViewWithTag(tag);Rect area=new Rect(0,0,target.getWidth(),target.getHeight());scroll.offsetDescendantRectToMyCoords(target,area);scroll.scrollTo(0,Math.max(0,area.bottom-scroll.getHeight()));idle();}
    private static ScrollView findScroll(View view){if(view instanceof ScrollView)return (ScrollView)view;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++){ScrollView found=findScroll(((ViewGroup)view).getChildAt(i));if(found!=null)return found;}return null;}
    private static void assertVisibleControl(View root,String tag){View target=root.findViewWithTag(tag);assertTrue(tag+" touch target",target.getHeight()>=48);Rect visible=new Rect();assertTrue(tag+" should be scrollable into view",target.getGlobalVisibleRect(visible));assertTrue(tag+" must be fully visible",visible.height()>=target.getHeight());}
    private static void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    private static void layout(View root,int width,int height){for(int i=0;i<3;i++){root.measure(View.MeasureSpec.makeMeasureSpec(width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(height,View.MeasureSpec.EXACTLY));root.layout(0,0,width,height);idle();}NativeContentReviewRenderTest.assertNoOverflow(root);}
    private void save(View root,int width,int height,float font,String screen)throws Exception {
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File directory=new File("../../../validation/native-selected-module-export");assertTrue(directory.isDirectory()||directory.mkdirs());String name="selected-module-export-"+width+"x"+height+"-font"+Math.round(font*100)+"-"+screen+".png";File image=new File(directory,name);
        try(FileOutputStream stream=new FileOutputStream(image)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}finally{bitmap.recycle();}assertTrue(image.length()>4096);
        JSONObject receipt=new JSONObject().put("image",name).put("screen",screen).put("renderer","Cloud native Android View.draw / Skia, Robolectric GraphicsMode.NATIVE").put("sdk",35).put("width",width).put("height",height).put("font_scale",font)
                .put("app_content_only",true).put("insets","System bars, cutout and IME explicitly zero; no cropping").put("theme","Theme.Material.Light.NoActionBar before onCreate; manifest=--none")
                .put("synthetic_data_only",true).put("source","Synthetic LocalAiReportsStore collection; real ModuleBackupSelection and frozen cache; simulated process-loss receipt")
                .put("online_identity_calls",onlineCalls.get()).put("webview_count",0).put("phone_screenshot",false).put("phone_match_claim",false)
                .put("limitation","Cloud-native synthetic render only. No emulator, physical phone, real SAF provider, real account or production data acceptance was performed.");
        Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }
}

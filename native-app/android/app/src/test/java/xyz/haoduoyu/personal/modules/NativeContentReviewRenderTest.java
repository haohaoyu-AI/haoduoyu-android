package xyz.haoduoyu.personal.modules;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.LooperMode;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE,application=ContentReviewLocalStoreTest.SyntheticApplication.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
public final class NativeContentReviewRenderTest {
    private ActivityController<NativeContentReviewActivity> controller;
    @Before public void syntheticOnly()throws Exception {
        ModuleRuntime.resetForTests();NativeContentReviewActivity.clock=()->"2026-11-04T08:00:00Z";
        new ContentReviewLocalStore(RuntimeEnvironment.getApplication()).save("V字",ContentReviewLocalStoreTest.dataset(),1793779200000L,"user_import");
        ModuleRuntime.factory=authenticated->{throw new AssertionError("Local native render must never open a network identity");};
    }
    @After public void close(){if(controller!=null)controller.pause().stop().destroy();ModuleRuntime.resetForTests();NativeContentReviewActivity.clock=()->java.time.Instant.now().toString();}
    @Test @Config(qualifiers="w360dp-h800dp-port-mdpi") public void renderCurrentReview360()throws Exception{capture(360,800);}
    @Test @Config(qualifiers="w320dp-h800dp-port-mdpi") public void renderCurrentReview320()throws Exception{capture(320,800);}
    @Test @Config(qualifiers="w360dp-h800dp-port-mdpi")
    public void renderUpdatedPatternsAndPromptExcerpts360() throws Exception {
        JSONObject payload = ContentReviewLocalStoreTest.dataset().payload;
        JSONArray articles = payload.getJSONArray("articles");
        JSONObject article = articles.getJSONObject(0);
        JSONObject second = new JSONObject(article.toString()).put("id", ReviewReaderTest.id(812))
                .put("title", "港口争端的第二个样本");
        article.put("title", "两支船队争夺港口的六天");
        articles.put(second);
        String dimension = "标题套路";
        payload.put(NativeReviewPatterns.DATA_KEY, new JSONObject().put("account", "V字")
                .put("dimensions", new JSONArray().put(dimension))
                .put("tags", new JSONObject()
                        .put(article.getString("id"), new JSONObject().put(dimension, "中外交锋"))
                        .put(second.getString("id"), new JSONObject().put(dimension, "谁跟谁较劲"))));
        JSONArray books = payload.getJSONArray("playbooks");
        books.getJSONObject(0).put("status", "active").put("updated_at", "2026-11-04T06:30:00Z")
                .put("content_md", "# 样本规则手册\n## 配图提示词\n从正文选出一个场景，写明时间、地点和人物动作。");
        payload.put("prompts", new JSONArray().put(new JSONObject().put("scope", "vzi").put("status", "active")
                .put("prompt_key", "longform_write").put("created_at", "2026-11-04T03:00:00Z")
                .put("title", "历史纪实写作").put("version", 2)
                .put("content_md", "先交代人物与争议，再按时间梳理经过。引用已核实的资料。")));
        new ContentReviewLocalStore(RuntimeEnvironment.getApplication()).save("V字", ModuleData.complete(payload),
                1793779200000L, "user_import");
        controller = Robolectric.buildActivity(NativeContentReviewActivity.class);
        controller.get().setTheme(xyz.haoduoyu.personal.R.style.AppTheme);
        controller.create().start().resume().visible();
        View root = controller.get().findViewById(android.R.id.content).findViewWithTag("content_review_host");
        waitFor(() -> root.findViewWithTag("review_stats") != null);
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()
                | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime(), Insets.NONE)
                .setVisible(WindowInsets.Type.ime(), false).build());

        root.findViewWithTag("review_secondary_articles").performClick();
        root.findViewWithTag("review_fullscreen").performClick();
        measure(root, 360, 800);
        assertTrue(root.findViewWithTag("review_article_pattern_0").performClick());
        measure(root, 360, 800);
        assertTrue(text(root.findViewWithTag("review_pattern_annotation")).contains("含旧名：中外交锋"));
        assertEquals(2, ((android.widget.ListView) root.findViewWithTag("review_article_list")).getCount());
        assertNoOverflow(root);
        write(root, 360, 800, "content-review-patterns-360.png");

        root.findViewWithTag("review_fullscreen").performClick();
        root.findViewWithTag("review_secondary_prompts").performClick();
        measure(root, 360, 800);
        assertTrue(text(root.findViewWithTag("review_updated_at")).contains("本页最近更新 2026-11-04 14:30"));
        assertTrue(text(root).contains("规则手册中的提示词"));
        assertTrue(text(root).contains("共 2 份提示词"));
        assertNoOverflow(root);
        write(root, 360, 800, "content-review-prompts-360.png");
    }

    @Test @Config(qualifiers="w360dp-h800dp-port-night-mdpi") public void captureDarkReview() throws Exception {
        capture(360,800);
    }

    private void capture(int width,int height)throws Exception {
        controller=Robolectric.buildActivity(NativeContentReviewActivity.class);controller.get().setTheme(xyz.haoduoyu.personal.R.style.AppTheme);controller.create().start().resume().visible();
        View root=controller.get().findViewById(android.R.id.content).findViewWithTag("content_review_host");NativeContentReviewRenderTest.waitFor(()->root.findViewWithTag("review_stats")!=null);
        root.dispatchApplyWindowInsets(new WindowInsets.Builder().setInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime(),Insets.NONE).setVisible(WindowInsets.Type.ime(),false).build());
        measure(root, width, height);
        assertNull(controller.get().getActionBar());assertFalse(NativeContentReviewRenderTest.hasWebView(root));NativeContentReviewRenderTest.assertNoOverflow(root);assertTrue(root.findViewWithTag("native_tab_review").isSelected());assertNull(root.findViewWithTag("native_tab_memo"));assertNull(root.findViewWithTag("review_article_list"));
        assertNull(root.findViewWithTag("review_fullscreen"));
        boolean dark=(root.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
                ==android.content.res.Configuration.UI_MODE_NIGHT_YES;
        write(root, width, height, (dark?"dark":"light")+"-review-" + width + ".png");
        root.findViewWithTag("review_secondary_articles").performClick();
        root.findViewWithTag("review_fullscreen").performClick();
        View filters = root.findViewWithTag("review_article_filters");
        filters.findViewWithTag("review_choose_metrics").performClick();
        ((android.widget.CheckBox) root.findViewWithTag("review_column_ctr")).setChecked(true);
        controller.get().onBackPressed();
        measure(root, width, height);
        assertNoOverflow(root);
        assertNotNull(root.findViewWithTag("review_collapse_dock"));
        String articles = text(root.findViewWithTag("review_article_list"));
        assertTrue(articles.contains("仿：SYNTHETIC reference article"));
        assertFalse(articles.contains("null"));
        write(root, width, height, (dark?"dark":"light")+"-articles-" + width + ".png");
    }
    private static void measure(View root, int width, int height) {
        for (int i = 0; i < 2; i++) {
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
            root.layout(0, 0, width, height);
            org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        }
    }
    private static void write(View root, int width, int height, String name) throws Exception {
        Bitmap bitmap=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);root.draw(new Canvas(bitmap));File directory=new File(System.getProperty("native.workbench.screenshotDir", "../../../validation/native-current-review"));assertTrue(directory.isDirectory()||directory.mkdirs());File image=new File(directory,name);try(FileOutputStream stream=new FileOutputStream(image)){assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG,100,stream));}bitmap.recycle();assertTrue(image.length()>4096);
        JSONObject receipt=new JSONObject().put("image",name).put("renderer","Android View.draw / Skia, Robolectric GraphicsMode.NATIVE").put("width",width).put("height",height).put("app_content_only",true).put("insets","System bars, cutout, IME explicitly zero; no cropping").put("synthetic_data_only",true).put("online_identity_calls",0).put("webview_count",0).put("phone_match_claim",false).put("visual_source","8d8a023 review pages, rebuilt with native views").put("limitation","Source-based layout and behavior comparison; historic device pixels unverified.");Files.write(new File(directory,name+".json").toPath(),(receipt.toString(2)+"\n").getBytes(StandardCharsets.UTF_8));
    }
    static void waitFor(java.util.concurrent.Callable<Boolean> test)throws Exception {
        long until=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(15);
        while(!test.call()&&System.nanoTime()<until){org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();Thread.sleep(10);}
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();assertTrue("Synthetic module did not settle",test.call());
    }
    static String text(View view){StringBuilder value=new StringBuilder();if(view instanceof android.widget.TextView)value.append(((android.widget.TextView)view).getText()).append('\n');if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)value.append(text(((ViewGroup)view).getChildAt(i)));return value.toString();}
    static boolean hasWebView(View view){if(view instanceof android.webkit.WebView)return true;if(view instanceof ViewGroup)for(int i=0;i<((ViewGroup)view).getChildCount();i++)if(hasWebView(((ViewGroup)view).getChildAt(i)))return true;return false;}
    static void assertNoOverflow(View view){if(!(view instanceof ViewGroup))return;ViewGroup group=(ViewGroup)view;for(int i=0;i<group.getChildCount();i++){View child=group.getChildAt(i);if(child.getVisibility()==View.GONE)continue;assertTrue(child.getClass().getSimpleName()+" extends left",child.getLeft()>=0);if(!(group instanceof android.widget.HorizontalScrollView))assertTrue(child.getClass().getSimpleName()+" extends right "+child.getRight()+" > "+group.getWidth(),child.getRight()<=group.getWidth());assertNoOverflow(child);}}
}

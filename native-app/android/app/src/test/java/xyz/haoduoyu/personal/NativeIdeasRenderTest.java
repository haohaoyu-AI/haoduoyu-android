package xyz.haoduoyu.personal;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Insets;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.SQLiteMode;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import xyz.haoduoyu.personal.offline.IdeaPool;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w360dp-h800dp-port-mdpi")
public final class NativeIdeasRenderTest {
    @Test public void rendersLocalIdeasAndConversionDialogWithoutWebsiteRequests() throws Exception {
        renderIdeas("light");
    }

    @Test @Config(qualifiers="w360dp-h800dp-port-night-mdpi")
    public void nightIdeasCardsAreReadableAndLinkedActionsWork() throws Exception {
        renderIdeas("dark");
    }

    private void renderIdeas(String mode) throws Exception {
        NativeWorkbenchActivityTest workbench = new NativeWorkbenchActivityTest();
        workbench.isolateLocalRuntime();
        try {
            NativeWorkbenchActivity activity = workbench.launch(null, null);
            OfflineRuntime runtime = NativeWorkbenchActivityTest.ready(activity);
            View root = ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
            String today = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
            runtime.local.submit(() -> {
                String current = note(runtime, today, "想法：做一个周末选题索引\n优先级：⭐⭐⭐\n给每条素材记下来源和下一步，周末只需从索引里挑出三条。");
                new IdeaPool(runtime.repository).convert(current, "整理第一批待选素材", null, UUID.randomUUID().toString());
                note(runtime, today, "✅ 已落地\n把例会记录改成行动清单\n状态：已落地\n记录负责人和截止日。");
                note(runtime, today, "想法：留一页读书摘录\n优先级：⭐\n按主题留三条摘录。");
                return null;
            }).get(5, TimeUnit.SECONDS);
            runtime.changed();
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            activity.onNewIntent(new Intent(activity, NativeWorkbenchActivity.class)
                    .putExtra(NativeNavigation.OPEN_TAB, "notes"));
            await(() -> {
                View choice = root.findViewWithTag("notes-view:ideas");
                return choice != null && choice.isShown() && choice.isEnabled();
            });
            View tab = root.findViewWithTag("notes-view:ideas");
            assertNotNull(tab);
            assertTrue(tab.performClick());
            View ideas = root.findViewWithTag("native-ideas");
            assertNotNull(ideas);
            assertEquals(View.VISIBLE, ideas.getVisibility());
            assertEquals("进行中，2 项", ideas.findViewWithTag("ideas-filter:open").getContentDescription());
            assertEquals("已落地，1 项", ideas.findViewWithTag("ideas-filter:landed").getContentDescription());
            root.dispatchApplyWindowInsets(new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime(),
                            Insets.NONE).build());
            org.robolectric.android.controller.ActivityController<NativeIdeasActivity> top=Robolectric.buildActivity(NativeIdeasActivity.class).setup();
            try{
                View standalone=top.get().findViewById(android.R.id.content);
                await(()->text(standalone,IdeaPool.title("想法：留一页读书摘录"))!=null);
                write(standalone,mode + "-ideas.png",360,800,View.MeasureSpec.EXACTLY);
                if (mode.equals("light")) write(standalone,"native-ideas-360x800.png",360,800,View.MeasureSpec.EXACTLY);
            }finally{top.pause().stop().destroy();}
            Button source = ideas.findViewWithTag("ideas-source");
            assertTrue(source.performClick());
            android.widget.PopupMenu sources = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals("网站公开（只读）", sources.getMenu().findItem(2).getTitle());
            sources.dismiss();
            assertTrue(ideas.findViewWithTag("ideas-filter:landed").performClick());
            assertTrue(ideas.findViewWithTag("ideas-filter:landed").isSelected());
            assertNotNull(text(ideas, IdeaPool.title("✅ 已落地\n把例会记录改成行动清单\n状态：已落地\n记录负责人和截止日。")));
            assertTrue(ideas.findViewWithTag("ideas-filter:open").performClick());
            View linkedCard = (View) text(ideas, IdeaPool.title("想法：做一个周末选题索引")).getParent();
            assertNull(button(linkedCard, "转成待办"));
            assertNull(button(linkedCard, "在碎碎念里看"));
            assertNull(button(linkedCard, "更改状态"));
            assertTrue(linkedCard.findViewWithTag("idea-more").performClick());
            android.widget.PopupMenu more = org.robolectric.shadows.ShadowPopupMenu.getLatestPopupMenu();
            assertEquals("在碎碎念里看", more.getMenu().findItem(1).getTitle());
            assertTrue(more.getMenu().performIdentifierAction(2, 0));
            AlertDialog statusDialog = ShadowAlertDialog.getLatestAlertDialog();
            assertEquals("更改想法状态", Shadows.shadowOf(statusDialog).getTitle());
            statusDialog.dismiss();
            assertTrue(button(linkedCard, "查看待办").performClick());
            android.app.Dialog linkedSheet = org.robolectric.shadows.ShadowDialog.getLatestDialog();
            assertTrue(containsText(linkedSheet.getWindow().getDecorView(), "整理第一批待选素材"));
            assertTrue(button(linkedSheet.getWindow().getDecorView(), "打开未来待办").performClick());
            assertTrue(Shadows.shadowOf(activity).getNextStartedActivity().getBooleanExtra("open_future_todos", false));
            assertFalse(linkedSheet.isShowing());
            TextView ideaTitle = text(ideas, IdeaPool.title("想法：留一页读书摘录"));
            assertNotNull("The unconverted idea has a native card", ideaTitle);
            View card = (View) ideaTitle.getParent();
            assertTrue(button(card, "转成待办").performClick());
            AlertDialog dialog = ShadowAlertDialog.getLatestAlertDialog();
            assertNotNull(dialog);
            assertTrue(dialog.isShowing());
            View decor = dialog.getWindow().getDecorView();
            assertNotNull(find(decor, EditText.class));
            assertNotNull(button(decor, "未来待办"));
            assertNotNull(button(decor, "今天"));
            assertNotNull(button(decor, "明天"));
            assertNotNull(button(decor, "自选日期"));
            dialog.getWindow().setLayout(340, ViewGroup.LayoutParams.WRAP_CONTENT);
            write(decor, "native-ideas-conversion-340dp.png", 340, 760, View.MeasureSpec.AT_MOST);

            find(decor, EditText.class).setText("自拟待办 · 标注来源");
            android.widget.RadioButton todayChoice = (android.widget.RadioButton) button(decor, "今天");
            todayChoice.performClick();
            assertTrue(todayChoice.isChecked());
            assertTrue(dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
            await(() -> !dialog.isShowing());
            JSONObject state = runtime.repository.snapshot();
            assertEquals(5, state.getJSONArray("operations").length());
            IdeaPool.Item converted = new IdeaPool(runtime.repository).localItems(state).stream()
                    .filter(item -> item.text.startsWith("想法：留一页读书摘录")).findFirst().get();
            assertEquals("todo", converted.status);
            assertEquals(1, converted.todos.size());
            assertEquals("自拟待办 · 标注来源", converted.todos.get(0).getString("text"));
            assertEquals(today, converted.todos.get(0).getString("date"));
            assertEquals("进行中，2 项", ideas.findViewWithTag("ideas-filter:open").getContentDescription());
            assertEquals("已落地，1 项", ideas.findViewWithTag("ideas-filter:landed").getContentDescription());
            assertEquals("不做了，0 项", ideas.findViewWithTag("ideas-filter:dropped").getContentDescription());
            await(() -> containsText(ideas, "自拟待办 · 标注来源"));
            workbench.assertNoWebsiteRequests();
        } finally {
            workbench.stopWorkersAndRestoreEnvironment();
        }
    }

    private static String note(OfflineRuntime runtime, String date, String value) throws Exception {
        return runtime.repository.create("note_entry", "life", date,
                new JSONObject().put("text", value).put("labels", new JSONArray().put("生活").put(IdeaPool.LABEL)));
    }

    private static Button button(View view, String text) {
        if (view instanceof Button && text.contentEquals(((TextView) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                Button found = button(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static <T extends View> T find(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                T found = find(group.getChildAt(i), type);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static TextView text(View view, String value) {
        if (view instanceof TextView && value.contentEquals(((TextView) view).getText())) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = text(group.getChildAt(i), value);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean containsText(View view, String value) {
        if (view instanceof TextView && ((TextView) view).getText().toString().contains(value)) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++)
                if (containsText(group.getChildAt(i), value)) return true;
        }
        return false;
    }

    private static void await(BooleanSupplier ready) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        do {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            if (ready.getAsBoolean()) return;
            Thread.sleep(10);
        } while (System.nanoTime() < deadline);
        fail("Native ideas screen did not settle");
    }

    private static void write(View view, String name, int width, int maxHeight, int heightMode) throws IOException {
        view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(maxHeight, heightMode));
        view.layout(0, 0, view.getMeasuredWidth(), view.getMeasuredHeight());
        Bitmap bitmap = Bitmap.createBitmap(width, view.getMeasuredHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        File folder = new File(System.getProperty("native.workbench.screenshotDir",
                "build/idea-renders"));
        if(name.equals("native-ideas-360x800.png"))folder=new File("../../../validation/p0");
        if (name.endsWith("-ideas.png")) folder=new File("../../../validation/polish");
        assertTrue(folder.isDirectory() || folder.mkdirs());
        File file = new File(folder, name);
        try (FileOutputStream stream = new FileOutputStream(file)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream));
        } finally {
            bitmap.recycle();
        }
        assertTrue(file.length() > 1024);
    }
}

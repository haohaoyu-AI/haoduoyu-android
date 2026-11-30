package xyz.haoduoyu.personal;

import android.app.AlertDialog;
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
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadows.ShadowAlertDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.reflect.Field;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import xyz.haoduoyu.personal.offline.ApiClient;
import xyz.haoduoyu.personal.offline.IdeaPool;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 35, qualifiers = "w360dp-h800dp-port-mdpi")
public final class NativeIdeasRenderTest {
    @Test public void rendersLocalIdeasAndConversionDialogWithoutWebsiteRequests() throws Exception {
        Field factory = field(OfflineRuntime.class, "transportFactory");
        Field singleton = field(OfflineRuntime.class, "instance");
        Object previous = singleton.get(null), defaultTransport = factory.get(null);
        singleton.set(null, null);
        factory.set(null, (Supplier<ApiClient.Transport>) () -> (method, path, body) -> {
            throw new AssertionError("Unexpected network request in local render: " + path);
        });
        try (ActivityController<NativeWorkbenchActivity> controller = Robolectric
                .buildActivity(NativeWorkbenchActivity.class).setup()) {
            NativeWorkbenchActivity activity = controller.get();
            View root = ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
            Field runtimeField = field(NativeWorkbenchActivity.class, "runtime");
            await(() -> button(root, "碎碎念") != null && button(root, "碎碎念").isEnabled());
            OfflineRuntime runtime = (OfflineRuntime) runtimeField.get(activity);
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
            assertTrue(button(root, "碎碎念").performClick());
            View tab = root.findViewWithTag("notes-view:ideas");
            assertNotNull(tab);
            assertTrue(tab.performClick());
            View ideas = root.findViewWithTag("native-ideas");
            assertNotNull(ideas);
            assertEquals(View.VISIBLE, ideas.getVisibility());
            assertNotNull(button(ideas, "进行中\n2"));
            assertNotNull(button(ideas, "已落地\n1"));
            root.dispatchApplyWindowInsets(new WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout() | WindowInsets.Type.ime(),
                            Insets.NONE).build());
            write(root, "native-ideas-360x800.png", 360, 800, View.MeasureSpec.EXACTLY);
            assertTrue(button(ideas, "转成待办").performClick());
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
            assertEquals(2, runtime.repository.snapshot().getJSONArray("operations").length() - 3);
            assertNotNull(button(ideas, "已转待办\n2"));
        } finally {
            OfflineRuntime current = (OfflineRuntime) singleton.get(null);
            if (current != null) current.local.shutdownNow();
            singleton.set(null, previous);
            factory.set(null, defaultTransport);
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

    private static Field field(Class<?> type, String name) throws Exception {
        Field field = type.getDeclaredField(name);
        field.setAccessible(true);
        return field;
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

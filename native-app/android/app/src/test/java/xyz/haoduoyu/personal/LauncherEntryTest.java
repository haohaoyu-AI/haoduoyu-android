package xyz.haoduoyu.personal;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.Drawable;
import java.io.File;
import java.io.FileOutputStream;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import static org.junit.Assert.*;

/** A launcher tap opens the packaged phone website (PWA interface), shown under the app's own adaptive icon. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public final class LauncherEntryTest {
    @Test public void launcherOpensThePackagedPwaUnderItsOwnAdaptiveIcon() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        PackageManager packages = context.getPackageManager();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.getPackageName());
        List<ResolveInfo> entries = packages.queryIntentActivities(launcher, 0);
        assertEquals("Exactly one launcher entry", 1, entries.size());
        assertEquals(xyz.haoduoyu.personal.pwa.PwaShellActivity.class.getName(), entries.get(0).activityInfo.name);

        ApplicationInfo app = packages.getApplicationInfo(context.getPackageName(), 0);
        assertEquals(R.mipmap.ic_launcher, app.icon);
        Drawable icon = context.getDrawable(app.icon);
        assertTrue("Launchers mask an adaptive icon instead of shrinking a square tile", icon instanceof AdaptiveIconDrawable);
        AdaptiveIconDrawable adaptive = (AdaptiveIconDrawable) icon;
        assertNotNull(adaptive.getBackground());
        assertNotNull(adaptive.getForeground());
        assertNotNull("Android 13 themed icons need a monochrome layer", adaptive.getMonochrome());
        assertTrue(context.getDrawable(R.mipmap.ic_launcher_round) instanceof AdaptiveIconDrawable);

        File dir = new File("../../../validation/launcher");
        assertTrue(dir.isDirectory() || dir.mkdirs());
        Drawable splash = context.getDrawable(R.drawable.fish_splash);
        assertTrue(splash instanceof AnimatedVectorDrawable);
        for (int width : new int[]{24, 48, 96}) {
            Drawable shortcut = context.getDrawable(R.drawable.ic_fish);
            Bitmap small = Bitmap.createBitmap(width, width, Bitmap.Config.ARGB_8888);
            shortcut.setBounds(0, 0, width, width);
            shortcut.draw(new Canvas(small));
            assertEquals(Color.rgb(0xed, 0x75, 0x43), small.getPixel(width * 29 / 48, width * 28 / 48));
            save(small, new File(dir, "fish-" + width + ".png"));
        }
        int size = 432;
        Bitmap masked = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        adaptive.setBounds(0, 0, size, size);
        adaptive.draw(new Canvas(masked));
        save(masked, new File(dir, "ic_launcher-masked.png"));

        // Full 108dp canvas with the 66dp safe-zone circle outlined, for review.
        Bitmap layers = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(layers);
        for (Drawable layer : new Drawable[]{adaptive.getBackground(), adaptive.getForeground()}) {
            layer.setBounds(0, 0, size, size);
            layer.draw(canvas);
        }
        Paint guide = new Paint(Paint.ANTI_ALIAS_FLAG);
        guide.setStyle(Paint.Style.STROKE);
        guide.setStrokeWidth(2);
        guide.setColor(Color.argb(160, 0, 120, 200));
        canvas.drawCircle(size / 2f, size / 2f, size * 33f / 108f, guide);
        save(layers, new File(dir, "ic_launcher-layers-safe-zone.png"));

        Bitmap themed = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas mono = new Canvas(themed);
        mono.drawColor(Color.rgb(0xE8, 0xE6, 0xF0));
        Drawable monochrome = adaptive.getMonochrome().mutate();
        monochrome.setTint(Color.rgb(0x3A, 0x36, 0x4A));
        monochrome.setBounds(0, 0, size, size);
        monochrome.draw(mono);
        save(themed, new File(dir, "ic_launcher-monochrome.png"));
    }

    private static void save(Bitmap bitmap, File target) throws Exception {
        try (FileOutputStream out = new FileOutputStream(target)) {
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out));
        }
        bitmap.recycle();
    }
}

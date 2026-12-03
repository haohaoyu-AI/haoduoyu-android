package xyz.haoduoyu.personal;

import android.app.Activity;
import android.view.View;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

public final class NativeWindowInsets {
    private NativeWindowInsets() {}

    public interface Listener {
        void apply(Insets bars, int keyboardBottom, boolean keyboardVisible);
    }

    public static void install(Activity activity, View root, Listener listener) {
        WindowCompat.setDecorFitsSystemWindows(activity.getWindow(),false);
        ViewCompat.setOnApplyWindowInsetsListener(root,(view,insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            listener.apply(bars,insets.getInsets(WindowInsetsCompat.Type.ime()).bottom,
                    insets.isVisible(WindowInsetsCompat.Type.ime()));
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(root);
    }
}

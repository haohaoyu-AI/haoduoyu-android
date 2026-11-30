package xyz.haoduoyu.personal;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.Button;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import xyz.haoduoyu.personal.offline.OfflineRuntime;

/** Top-level Ideas tab, using the same local projection as the shortcut in Notes. */
public final class NativeIdeasActivity extends Activity implements NativePageShell.Callbacks {
    private final ExecutorService storage = Executors.newSingleThreadExecutor();
    private final Runnable changed = this::load;
    private NativeIdeasPanel panel;
    private Button retry;
    private OfflineRuntime observed;
    private boolean started;
    private int generation;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        NativePageShell shell = new NativePageShell(this, "ideas", this);
        shell.setHeading("想法池");
        panel = new NativeIdeasPanel(this, item -> startActivity(NativeNavigation.intent(this, "notes")
                .putExtra("open_note_date", item.date).putExtra("open_note_category", item.category)));
        panel.useShellHeading();
        shell.content.addView(panel);
        retry = new Button(this);
        retry.setText("重新读取本机想法池");
        retry.setOnClickListener(v -> load());
        retry.setVisibility(View.GONE);
        shell.content.addView(retry);
        setContentView(shell.host);
    }
    @Override protected void onStart() {
        super.onStart();
        started = true;
        panel.setPageShown(true);
        load();
    }
    private void load() {
        if (!started) return;
        int token = ++generation;
        storage.execute(() -> {
            try {
                OfflineRuntime runtime = OfflineRuntime.get(getApplicationContext());
                JSONObject snapshot = runtime.repository.snapshot();
                runOnUiThread(() -> {
                    if (!started || token != generation) return;
                    panel.bind(runtime, snapshot);
                    panel.setVisibility(View.VISIBLE); retry.setVisibility(View.GONE);
                    if (observed == null) {
                        observed = runtime; observed.listen(changed);
                        load(); // Cover commits between the first snapshot and subscribing.
                    }
                });
            } catch (Exception unavailable) {
                runOnUiThread(() -> {
                    if (!started || token != generation) return;
                    panel.setVisibility(View.GONE); retry.setVisibility(View.VISIBLE);
                });
            }
        });
    }
    @Override protected void onStop() {
        started = false; generation++;
        if (observed != null) { observed.unlisten(changed); observed = null; }
        panel.pause(); panel.setPageShown(false);
        super.onStop();
    }
    @Override protected void onDestroy() { storage.shutdownNow(); super.onDestroy(); }
    @Override public void onSettings(View anchor) { NativeNavigation.openSettings(this); }
    @Override public void onNavigate(String tab) {
        if (!"ideas".equals(tab)) NativeNavigation.open(this, tab);
    }
}

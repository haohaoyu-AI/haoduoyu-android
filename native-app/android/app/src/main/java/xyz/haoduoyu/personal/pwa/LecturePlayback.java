package xyz.haoduoyu.personal.pwa;

import android.app.Activity;
import android.app.AlertDialog;
import android.media.MediaPlayer;
import android.widget.Button;
import java.io.IOException;
import org.json.JSONObject;

/** Plays only the owner's sealed, unclassified segments. No WebView file access. */
final class LecturePlayback {
    private AlertDialog dialog;
    private MediaPlayer player;
    private int part;
    private final java.util.function.IntConsumer started;

    LecturePlayback(java.util.function.IntConsumer started) { this.started = started; }

    void stop() {
        release();
        if (dialog != null) dialog.dismiss();
        dialog = null;
    }

    private void release() {
        MediaPlayer old = player;
        player = null;
        if (old != null) old.release();
    }

    void open(Activity activity, LectureStore store, String id) {
        stop();
        AlertDialog view = new AlertDialog.Builder(activity)
                .setTitle("回听本机原声").setMessage("正在读取原声…")
                .setPositiveButton("暂停", null).setNeutralButton("下一段", null)
                .setNegativeButton("关闭", null).create();
        dialog = view;
        view.setOnDismissListener(ignored -> { if (dialog == view) stop(); });
        view.show();
        Button toggle = view.getButton(AlertDialog.BUTTON_POSITIVE);
        toggle.setOnClickListener(v -> {
            if (player == null) play(store, id, 1);
            else if (player.isPlaying()) {
                player.pause();
                toggle.setText("继续");
            } else {
                player.start();
                toggle.setText("暂停");
            }
        });
        view.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> play(store, id, part + 1));
        play(store, id, 1);
    }

    private void play(LectureStore store, String id, int index) {
        release();
        JSONObject row = store.read(id);
        if (!store.owns(row) || !LectureStore.pending(row) || !row.optBoolean("ended")
                || row.optBoolean("deleting") || row.optJSONArray("files") == null) {
            stop();
            return;
        }
        int count = row.optJSONArray("files").length();
        Button toggle = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button next = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        next.setEnabled(index < count);
        if (index > count) {
            dialog.setMessage("回听结束");
            toggle.setText("重新播放");
            return;
        }
        part = index;
        toggle.setEnabled(false);
        dialog.setMessage("正在读取原声…");
        MediaPlayer audio = new MediaPlayer();
        player = audio;
        audio.setOnPreparedListener(p -> {
            if (p != player) return;
            if (!store.owns(row)) { stop(); return; }
            p.start();
            started.accept(index);
            dialog.setMessage("正在回听第 " + index + " 段，共 " + count + " 段");
            toggle.setText("暂停");
            toggle.setEnabled(true);
        });
        audio.setOnCompletionListener(p -> { if (p == player) play(store, id, index + 1); });
        audio.setOnErrorListener((p, what, extra) -> { failed(p); return true; });
        try {
            audio.setDataSource(store.audio(id, index).getAbsolutePath());
            audio.prepareAsync();
        } catch (IOException | RuntimeException error) {
            failed(audio);
        }
    }

    private void failed(MediaPlayer audio) {
        if (player != audio) return;
        release();
        dialog.setMessage("这段原声暂时无法播放，文件仍在手机。");
        Button toggle = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        toggle.setText("重新播放");
        toggle.setEnabled(true);
    }
}

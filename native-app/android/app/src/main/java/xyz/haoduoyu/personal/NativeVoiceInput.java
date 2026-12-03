package xyz.haoduoyu.personal;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.EditText;
import java.util.function.BooleanSupplier;
import xyz.haoduoyu.personal.offline.AndroidApiTransport;

/** One foreground recording. Audio stays in memory and is sent only on an explicit tap. */
final class NativeVoiceInput {
    interface Transcriber {
        String transcribe(byte[] wav, BooleanSupplier cancelled) throws Exception;
    }

    static final int PERMISSION = 4071;
    private final Activity activity;
    private final Transcriber transcriber;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private Session current;

    NativeVoiceInput(Activity activity) {
        this(activity, (wav, cancelled) -> new AndroidApiTransport().transcribeSpeech(wav, cancelled));
    }

    NativeVoiceInput(Activity activity, Transcriber transcriber) {
        this.activity = activity;
        this.transcriber = transcriber;
    }

    void open(EditText editor, boolean todo, BooleanSupplier sameEditor) {
        open(editor,todo,sameEditor,false);
    }

    void open(EditText editor, boolean todo, BooleanSupplier sameEditor, boolean start) {
        if (current != null || !sameEditor.getAsBoolean()) return;
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, PERMISSION);
            return;
        }
        current = new Session(editor, todo, sameEditor);
        current.show();
        if (start) current.start();
    }

    boolean isOpen() { return current != null; }

    void dismiss() { if (current != null) current.dialog.dismiss(); }

    private final class Session {
        final EditText editor;
        final SpeechDraft target;
        final BooleanSupplier sameEditor;
        final AlertDialog dialog;
        volatile boolean stop, closed;
        private AudioRecord recorder;
        private boolean recording, sendOnStop;
        private byte[] audio;

        Session(EditText editor, boolean todo, BooleanSupplier sameEditor) {
            this.editor = editor;
            this.sameEditor = sameEditor;
            this.target = new SpeechDraft(editor.getText().toString(), editor.getSelectionStart(), editor.getSelectionEnd(), todo);
            dialog = new AlertDialog.Builder(activity).setTitle("语音转文字")
                .setMessage("最多录 55 秒。点「识别」后，本段录音会发给好多鱼网站的语音识别服务，文字会填入当前输入框。")
                .setNegativeButton("取消", null).setPositiveButton("开始录音", null).create();
        }

        Button action() { return dialog.getButton(AlertDialog.BUTTON_POSITIVE); }

        void show() {
            dialog.setOnDismissListener(ignored -> {
                closed = true;
                stopRecording();
                audio = null;
                if (current == this) current = null;
            });
            dialog.show();
            action().setOnClickListener(v -> {
                if (recording) {
                    sendOnStop = true;
                    action().setEnabled(false);
                    stopRecording();
                } else if (audio != null) send();
                else start();
            });
        }

        private void start() {
            recording = true;
            stop = false;
            sendOnStop = false;
            dialog.setMessage("正在录音，最长 55 秒。取消会丢弃本段录音。");
            action().setText("停止并识别");
            new Thread(this::capture, "voice-capture").start();
        }

        private synchronized void stopRecording() {
            stop = true;
            if (recorder != null) {
                try { recorder.stop(); } catch (IllegalStateException ignored) { }
            }
        }

        private void capture() {
            AudioRecord input = null;
            byte[] result = null;
            try {
                int min = AudioRecord.getMinBufferSize(VoicePcm.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
                if (min < 1) throw new IllegalStateException();
                synchronized (this) {
                    if (stop || closed) throw new IllegalStateException();
                    input = new AudioRecord(MediaRecorder.AudioSource.MIC, VoicePcm.RATE, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
                    recorder = input;
                    input.startRecording();
                    if (input.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException();
                }
                short[] samples = new short[VoicePcm.MAX_SAMPLES];
                int count = 0;
                while (!stop && count < samples.length) {
                    int n = input.read(samples, count, Math.min(2048, samples.length - count));
                    if (n <= 0) {
                        if (stop) break;
                        throw new IllegalStateException();
                    }
                    count += n;
                }
                if (!closed && count > 0) result = VoicePcm.wav(samples, count);
            } catch (RuntimeException unavailable) {
                // User-visible recovery is handled on the UI thread.
            } finally {
                synchronized (this) {
                    if (input != null) input.release();
                    recorder = null;
                }
            }
            byte[] captured = result;
            ui.post(() -> {
                if (closed) return;
                recording = false;
                audio = captured;
                action().setEnabled(true);
                if (audio == null) {
                    dialog.setMessage("没有录到声音，请检查麦克风后重试。");
                    action().setText("重新录音");
                } else if (sendOnStop) send();
                else { dialog.setMessage("已到 55 秒。点「识别」发送，或取消以丢弃。"); action().setText("识别"); }
            });
        }

        private void send() {
            final byte[] wav = audio;
            action().setEnabled(false);
            dialog.setMessage("正在识别…");
            new Thread(() -> {
                try {
                    String value = transcriber.transcribe(wav, () -> closed);
                    ui.post(() -> { if (!closed) insert(value); });
                } catch (Exception failure) {
                    ui.post(() -> {
                        if (closed) return;
                        dialog.setMessage("未能取得识别结果。请检查网络、网站语音服务和访问权限。");
                        action().setText("重新识别"); action().setEnabled(true);
                    });
                }
            }, "voice-transcription").start();
        }

        private void insert(String transcript) {
            audio = null;
            String insertion = target.insertion(editor.getText().toString(), transcript);
            if (insertion != null && sameEditor.getAsBoolean() && editor.isEnabled()) {
                editor.getText().replace(target.start, target.end, insertion);
                editor.setSelection(Math.min(editor.length(), target.start + insertion.length()));
                dialog.dismiss();
            } else {
                dialog.setMessage("草稿已变化或文字超出长度，请复制后自行放入合适位置。\n\n" + transcript);
                action().setText("复制文字");
                action().setEnabled(true);
                action().setOnClickListener(v -> {
                    ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText("语音文字", transcript));
                    dialog.dismiss();
                });
            }
        }
    }
}

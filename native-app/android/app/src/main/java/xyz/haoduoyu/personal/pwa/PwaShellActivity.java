package xyz.haoduoyu.personal.pwa;

import xyz.haoduoyu.personal.live.TodayWorker;
import xyz.haoduoyu.personal.live.TodaySurfaces;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Insets;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.webkit.ConsoleMessage;
import android.webkit.CookieManager;
import android.webkit.PermissionRequest;
import android.webkit.RenderProcessGoneDetail;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.File;
import java.util.ArrayDeque;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import androidx.webkit.ScriptHandler;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import xyz.haoduoyu.personal.BuildConfig;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebResourceError;
import org.json.JSONObject;
import org.json.JSONException;

/** Independent launcher for the live website and its service worker. */
public final class PwaShellActivity extends Activity {
    static final String TAG = "HaoduoyuPwa";
    /** Launcher shortcut: the site's sign-in page, which the PWA reaches only by its address. */
    public static final String OPEN_LOGIN = "xyz.haoduoyu.personal.pwa.OPEN_LOGIN";
    private static final int AUDIO_REQUEST = 41;
    private static final int FILE_REQUEST = 42;
    private String readyProbe;
    private ScriptHandler metadataRegistration;
    private boolean voicePortInstalled;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private FirstOfflinePage fallback;
    private FirstOfflinePage.DraftStore drafts;
    private String keyboardScript, hostScript, recorderScript;
    private WebMessagePort hostPort;
    private int generation;
    private boolean imeVisible;
    private WebView web;
    private AudioExport audioExport;
    private final Runnable retry = () -> {
        if (fallback.showing() && online() && web != null) {
            fallback.connecting();
            web.loadUrl(pageUrl("todos"));
        }
    };
    private FrameLayout root;
    private View navStrip;
    private SyntheticBackend synthetic;
    private NativeRecording voice;
    private boolean resumed;
    private Runnable slowProbe;
    private final ArrayDeque<JSONObject> pausedVoiceEvents = new ArrayDeque<>();
    private final Runnable retryVoiceDelivery = this::resumeVoiceDelivery;
    private PermissionRequest pendingAudio;
    private boolean audioPromptOpen, started;
    private WebMessagePort audioPermissionPort;
    private ValueCallback<Uri[]> fileCallback;
    private boolean fileMultiple;
    private ConnectivityManager connectivity;
    private ConnectivityManager.NetworkCallback networkCallback;
    private boolean networkLost;
    private boolean reportedDrawn;
    private long createdAt;

    @Override protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        audioExport = new AudioExport(this);
        showLecture = getIntent() != null && LectureService.OPEN.equals(getIntent().getAction());
        createdAt = SystemClock.uptimeMillis();
        synthetic = SyntheticBackend.from(this, getIntent());
        if (synthetic != null) Log.i(TAG, "synthetic backend " + synthetic.base());
        try {
            recorderScript = new String(read("shell-recorder.js"), StandardCharsets.UTF_8);
            readyProbe = new String(read("shell-ready.js"), StandardCharsets.UTF_8);
            keyboardScript = new String(read("shell-keyboard.js"), StandardCharsets.UTF_8);
            hostScript = "(() => { const installToday = " + new String(read("live-today.js"), StandardCharsets.UTF_8) + ";\n"
                    + new String(read("shell-audio.js"), StandardCharsets.UTF_8) + "\n"
                    + new String(read("shell-host.js"), StandardCharsets.UTF_8) + "\n})()";
        } catch (IOException missing) {
            throw new IllegalStateException("Missing packaged readiness check", missing);
        }
        openVoiceStore();
        LectureService.connect(cloud);
        buildLayout();
        drafts = new FirstOfflinePage.DraftStore(this);
        fallback = new FirstOfflinePage(this, drafts, FirstOfflinePage.Palette.fallback(), retry::run);
        createWebView();
        registerNetwork();
        Bundle state = savedState == null ? null : savedState.getBundle("web");
        if (getIntent() != null && OPEN_LOGIN.equals(getIntent().getAction())) web.loadUrl(pageUrl("login"));
        else if (state == null || web.restoreState(state) == null) web.loadUrl(pageUrl("todos"));
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent != null && LectureService.OPEN.equals(intent.getAction())) {
            showLecture = true;
            if (resumed) resumeLecture();
            return;
        }
        if (intent != null && TodaySurfaces.OPEN.equals(intent.getAction())) {
            web.loadUrl(pageUrl("todos"));
            return;
        }
        if (intent != null && OPEN_LOGIN.equals(intent.getAction())) {
            web.loadUrl(pageUrl("login"));
            return;
        }
        if (intent != null && intent.hasExtra(SyntheticBackend.EXTRA)) {
            boolean wasLoopback = loopbackTest();
            synthetic = SyntheticBackend.from(this, intent);
            if (wasLoopback != loopbackTest()) {
                leaveVoiceDocument();
                openVoiceStore();
                installAppMetadata();
            }
            web.loadUrl(pageUrl("todos"));
        }
    }

    private void openVoiceStore() {
        File clips = new File(getCacheDir(), loopbackTest() ? "voice-fixture" : "voice-site");
        voice = new NativeRecording(handler, new File(getNoBackupFilesDir(), clips.getName()), this::recordEvent);
        voice.loadLegacy(clips);
    }

    private void buildLayout() {
        root = new FrameLayout(this);
        root.setBackgroundColor(LiveSite.PAGE_COLOR);
        navStrip = new View(this);
        navStrip.setBackgroundColor(LiveSite.NAV_COLOR);
        root.addView(navStrip, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, Gravity.BOTTOM));
        setContentView(root);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            WindowInsetsController bars = getWindow().getInsetsController();
            if (bars != null) {
                int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                bars.setSystemBarsAppearance(light, light);
            }
            root.setOnApplyWindowInsetsListener((view, insets) -> {
                // Keyguard temporarily hides navigation. Reserve its normal height so
                // the pause target stays in place through the first unlocked touch.
                Insets system = insets.getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets ime = insets.getInsets(WindowInsets.Type.ime());
                setKeyboard(insets.isVisible(WindowInsets.Type.ime()));
                placeWeb(system.left, system.top, system.right, Math.max(system.bottom, ime.bottom), system.bottom);
                return WindowInsets.CONSUMED;
            });
        } else {
            root.setFitsSystemWindows(true);
            root.getViewTreeObserver().addOnGlobalLayoutListener(() -> {
                android.graphics.Rect visible = new android.graphics.Rect();
                root.getWindowVisibleDisplayFrame(visible);
                setKeyboard(root.getRootView().getHeight() - visible.bottom > 120 * getResources().getDisplayMetrics().density);
            });
        }
    }

    private void setKeyboard(boolean open) {
        if (open == imeVisible) return;
        imeVisible = open;
        if (trustedPage()) web.evaluateJavascript(keyboardScript + "(" + open + ")", null);
    }

    private boolean trustedPage() {
        return web != null && web.getUrl() != null && shellOrigin(Uri.parse(web.getUrl()));
    }

    private void placeWeb(int left, int top, int right, int bottom, int navigation) {
        if (web != null) {
            FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) web.getLayoutParams();
            params.setMargins(left, top, right, bottom);
            web.setLayoutParams(params);
        }
        if (fallback != null) fallback.view().setPadding(left, top, right, bottom);
        FrameLayout.LayoutParams strip = (FrameLayout.LayoutParams) navStrip.getLayoutParams();
        strip.height = navigation;
        navStrip.setLayoutParams(strip);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void createWebView() {
        web = new WebView(this);
        web.setBackgroundColor(LiveSite.PAGE_COLOR);
        root.addView(web, 0, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true); // The site is an ES module application.
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(true); // Only files the owner picks through the system picker.
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(false);
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        // ShellClient keeps external destinations outside this WebView. The live
        // transcript must be able to start its AudioContext before touch release.
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(false);
        // The standalone PWA disables pinch zoom (touch-action in mobile.css); so does the app.
        settings.setSupportZoom(false);
        settings.setBuiltInZoomControls(false);
        settings.setDisplayZoomControls(false);
        // Edge follows the system font size; so does the app.
        settings.setTextZoom(Math.round(getResources().getConfiguration().fontScale * 100));
        settings.setCacheMode(WebSettings.LOAD_DEFAULT);
        settings.setSafeBrowsingEnabled(false); // First-party pages only; other links open outside the app.
        WebView.setWebContentsDebuggingEnabled(loopbackTest());
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, false);
        installAppMetadata();
        web.setWebViewClient(new ShellClient());
        web.setWebChromeClient(new ShellChrome());
        web.setDownloadListener((url, agent, disposition, mime, length) ->
                Toast.makeText(this, "此文件请在网页版下载。", Toast.LENGTH_LONG).show());
        if (Build.VERSION.SDK_INT >= 30) root.requestApplyInsets();
    }

    private String appMetadataScript() {
        String origin = loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN;
        return "(() => { if (window !== top || location.origin !== " + JSONObject.quote(origin)
                + " || Object.prototype.hasOwnProperty.call(window,'HaoduoyuApp')) return;"
                + "const port = window.HaoduoyuVoicePort;"
                + "const connected = typeof port?.postMessage === 'function';"
                + "if (connected) window.__haoduoyuTextPending = [];"
                + "if (connected) window.addEventListener('haoduoyu:native-record', ({detail}) => {"
                + "if (detail?.type !== 'native-record') return;"
                + "const {type, action, id, maxMs, stream, textOnly} = detail;"
                + "const pageOwner = window.__recordingOwner?.() || '';"
                + "port.postMessage(JSON.stringify({type, action, id, maxMs, stream, textOnly, pageOwner})); });"
                + "Object.defineProperty(window,'HaoduoyuApp',{value:Object.freeze({...(" + audioExport.script() + "),nativeLecture:connected,nativeTextOnly:connected,localPreview:"
                + (PhonePreview.available(this) ? "connected" : "false") + ",nativeRecord:connected,nativeRecordStream:"
                + (NativeRecording.LIVE_SUPPORTED ? "connected" : "false") + ",version:"
                + JSONObject.quote(BuildConfig.VERSION_NAME) + ",buildTime:" + JSONObject.quote(BuildConfig.BUILD_TIME)
                + ",releaseTime:" + JSONObject.quote(BuildConfig.RELEASE_TIME)
                + ",...(connected ? {cloudCaptions:" + CloudCaptions.VERSION + "} : {})"
                + "}),writable:false,configurable:false});"
                + recorderScript + "\n"
                + "window.dispatchEvent(new Event('haoduoyu-app-ready')); })()";
    }

    private void installAppMetadata() {
        if (metadataRegistration != null) { metadataRegistration.remove(); metadataRegistration = null; }
        try {
            String origin = loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN;
            if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
                if (voicePortInstalled) WebViewCompat.removeWebMessageListener(web, "HaoduoyuVoicePort");
                WebViewCompat.addWebMessageListener(web, "HaoduoyuVoicePort", Collections.singleton(origin),
                        (view, message, source, mainFrame, reply) -> {
                            if (view != web || !mainFrame || !shellOrigin(source) || !trustedPage()) return;
                            try {
                                JSONObject data = new JSONObject(message.getData());
                                if ("native-record".equals(data.optString("type"))) handleNativeRecord(data);
                                else if ("lecture".equals(data.optString("type"))) {
                                    if ("bind".equals(data.optString("action"))) bindRecorder(data);
                                    else lectureCommand(data);
                                }
                                else if ("cloud-captions".equals(data.optString("type"))) cloud.command(data);
                                else if ("preview".equals(data.optString("type"))
                                        && resumed && hasMicrophone() && !LectureService.running()) {
                                    if ("start".equals(data.optString("action"))) {
                                        if (preview != null) preview.stop();
                                        preview = new PhonePreview(this, handler, result -> {
                                            if (trustedPage() && resumed) web.evaluateJavascript(
                                                    "location.origin===" + JSONObject.quote(origin) +
                                                    " && window.__haoduoyuPreview && window.__haoduoyuPreview(" + result + ")", null);
                                        });
                                    }
                                    if (preview != null) preview.command(data);
                                }
                            } catch (JSONException ignored) { }
                        });
                voicePortInstalled = true;
            }
            audioExport.install(web, origin);
            if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                metadataRegistration = WebViewCompat.addDocumentStartJavaScript(web, appMetadataScript(),
                        Collections.singleton(origin));
            }
        } catch (RuntimeException unavailable) {
            // Older or partially updated WebView providers use the ready event after navigation.
            Log.i(TAG, "document-start injection unavailable");
        }
    }

    private boolean loopbackTest() { return synthetic != null; }

    private String pageUrl(String page) {
        return (loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN) + "/?page=" + page;
    }

    private boolean shellOrigin(Uri url) {
        if (loopbackTest())
            return "http".equals(url.getScheme()) && "127.0.0.1".equals(url.getHost()) && url.getPort() == 8797;
        return LiveSite.isFirstParty(url.getScheme(), url.getHost(), url.getPort());
    }

    WebResourceResponse respond(WebResourceRequest request) {
        return synthetic != null && !synthetic.owns(request.getUrl()) ? SyntheticBackend.blocked() : null;
    }

    private byte[] read(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    private void openExternal(Uri url) {
        String scheme = url.getScheme() == null ? "" : url.getScheme().toLowerCase(java.util.Locale.ROOT);
        if (!scheme.equals("https") && !scheme.equals("http") && !scheme.equals("mailto") && !scheme.equals("tel")) return;
        Intent intent = new Intent(scheme.equals("tel") ? Intent.ACTION_DIAL : scheme.equals("mailto") ? Intent.ACTION_SENDTO : Intent.ACTION_VIEW, url);
        if (Intent.ACTION_VIEW.equals(intent.getAction())) intent.addCategory(Intent.CATEGORY_BROWSABLE);
        try { startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException none) { Toast.makeText(this, "没有可打开此链接的应用。", Toast.LENGTH_LONG).show(); }
    }

    private void probeReady(int attempt, int load) {
        if (generation != load || !trustedPage() || isDestroyed()) return;
        web.evaluateJavascript(readyProbe, value -> {
            if (load != generation || !trustedPage()) return;
            String text = value == null ? "" : value.replace("\"", "");
            if (!text.isEmpty() && !"null".equals(text)) {
                handler.removeCallbacks(retry);
                fallback.hide();
                web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                connectPage();
                markDrawn(text);
            } else if (attempt < 150) {
                handler.postDelayed(() -> probeReady(attempt + 1, load), 100);
            } else {
                if (attempt == 150) Log.i(TAG, "today not ready");
                // 2026-12-17 网站要登录：停在登录页时，登录好了网页原地换成工作台、不重新打开页面。
                // 之后在前台每秒再看一次，登录好了就接上（挂件刷新、草稿、键盘这些）；退到后台就停，回来再接着看。只留一条。
                if (slowProbe != null) handler.removeCallbacks(slowProbe);
                slowProbe = resumed ? () -> probeReady(attempt + 1, load) : null;
                if (slowProbe != null) handler.postDelayed(slowProbe, 1000);
            }
        });
    }

    private void connectPage() {
        if (hostPort != null) return;
        WebMessagePort[] ports = web.createWebMessageChannel();
        int load = generation;
        hostPort = ports[0];
        hostPort.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort port, WebMessage message) {
                if (load != generation || !trustedPage()) return;
                try {
                    JSONObject data = new JSONObject(message.getData());
                    if (data.optBoolean("requestAudio")) requestPageAudio(port);
                    if (data.optBoolean("todayRefresh")) TodayWorker.refresh(PwaShellActivity.this);
                    if (data.optBoolean("siteLoginLost")) {
                        TodaySurfaces.signedOut(PwaShellActivity.this);
                        lectureCommand(LectureStore.obj("action", "logout"));
                    }
                    if (data.optBoolean("siteLoginCheck")) TodaySurfaces.recheck(PwaShellActivity.this);
                    if (data.optBoolean("siteLoginSeen")) TodaySurfaces.loginSeen(PwaShellActivity.this);
                    if (data.has("todayEnabled")) TodaySurfaces.enable(PwaShellActivity.this, data.getBoolean("todayEnabled"));
                    if (data.optBoolean("offlineFocus")) TodaySurfaces.openFocus(PwaShellActivity.this);
                    if (data.optBoolean("todayPin")) TodaySurfaces.pin(PwaShellActivity.this);
                    if (data.optBoolean("checkUpdate")) AppUpdate.checkNow(PwaShellActivity.this);
                    if (data.has("draft") && !drafts.text().isEmpty() && drafts.id().equals(data.optString("draftId"))) {
                        if (drafts.save(data.getString("draft")) && data.getString("draft").isEmpty())
                            port.postMessage(new WebMessage("cleared"));
                    }
                    if (data.has("status")) {
                        Integer status = LiveSite.parseColor(data.optString("status"));
                        Integer nav = LiveSite.parseColor(data.optString("nav"));
                        if (status == null || nav == null) return;
                        getWindow().setStatusBarColor(status);
                        getWindow().setNavigationBarColor(nav);
                        navStrip.setBackgroundColor(nav);
                        View decor = getWindow().getDecorView();
                        int mask = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                        int flags = (LiveSite.isLight(status) ? View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR : 0)
                                | (LiveSite.isLight(nav) ? View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0);
                        decor.setSystemUiVisibility((decor.getSystemUiVisibility() & ~mask) | flags);
                        root.setBackgroundColor(status);
                    }
                } catch (JSONException ignored) { }
            }
        });
        web.evaluateJavascript(hostScript, ignored -> {
            if (generation != load || !trustedPage()) return;
            web.postWebMessage(new WebMessage("[" + JSONObject.quote(drafts.id()) + "," + JSONObject.quote(drafts.text()) + "," + TodaySurfaces.enabled(this) + "]", new WebMessagePort[]{ports[1]}),
                    Uri.parse(loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN));
        });
        web.evaluateJavascript(keyboardScript + "(" + imeVisible + ")", null);
    }

    private void showFallback() {
        generation++;
        leaveVoiceDocument();
        web.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        fallback.show(root, online());
        handler.removeCallbacks(retry);
        if (online()) handler.postDelayed(retry, 5000);
        markDrawn("fallback");
    }

    private void markDrawn(String detail) {
        if (reportedDrawn) return;
        reportedDrawn = true;
        Log.i(TAG, "page ready " + (SystemClock.uptimeMillis() - createdAt) + "ms viewport " + detail);
        try { reportFullyDrawn(); } catch (SecurityException ignored) { }
    }

    private boolean online() {
        ConnectivityManager manager = connectivity;
        return manager != null && manager.getActiveNetwork() != null;
    }

    private void registerNetwork() {
        connectivity = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (connectivity == null) return;
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) {
                handler.post(() -> {
                    if (web != null && fallback.showing()) {
                        handler.removeCallbacks(retry);
                        retry.run();
                        return;
                    }
                    if (!networkLost || web == null || isDestroyed()) return;
                    networkLost = false;
                    // The page's own listener: sync now that the network is back.
                    web.evaluateJavascript("window.dispatchEvent(new CustomEvent('haoduoyu:native-online',"
                            + "{detail:{protocol:1,reason:'network-restored'}}))", null);
                });
            }
            @Override public void onLost(Network network) { handler.post(() -> networkLost = true); }
        };
        try { connectivity.registerDefaultNetworkCallback(networkCallback); }
        catch (RuntimeException unavailable) { networkCallback = null; }
    }

    // This activity relies on onBackPressed. The manifest therefore keeps it out of the
    // OnBackInvokedCallback opt-in, where Android 13 and later would stop calling it.
    private static final int BACK_ANSWER_MS = 1200, EXIT_MS = 2000;
    private long exitUntil;
    private boolean pageSilent, historyMoved;
    private int leftIndex = -1;
    private Toast exitHint;

    // Every press asks the page separately and answers arrive in order, so quick presses are
    // neither dropped nor merged. One press is handled either by the page or here, never both.
    @Override public void onBackPressed() {
        if (!resumed || web == null || !trustedPage()) { goBackOrExit(); return; }
        if (pageSilent && SystemClock.elapsedRealtime() < exitUntil) { leave(); return; }
        WebView current = web;
        // A frozen page may still act on this press later. Do not also go back for it here.
        // Only offer the way out, so that the app can always be left.
        boolean[] late = {false};
        Runnable silent = () -> {
            late[0] = true;
            if (!resumed || current != web) return;
            pageSilent = true;
            offerExit();
        };
        handler.postDelayed(silent, BACK_ANSWER_MS);
        current.evaluateJavascript("(() => { if (window.__phoneRecorderBack?.()) return true;" +
                " return window.__haoduoyuBack?.() === true; })()", result -> {
            handler.removeCallbacks(silent);
            pageSilent = false;
            if (late[0] || !resumed || current != web || isFinishing()) return;
            if ("true".equals(result)) exitUntil = 0;
            else goBackOrExit();
        });
    }

    private void goBackOrExit() {
        if (web != null && web.canGoBack()) {
            int index = web.copyBackForwardList().getCurrentIndex();
            // An older page that only forwards to the one we just left would swallow every press.
            if (leftIndex < 0 || !historyMoved || index < leftIndex) {
                leftIndex = index;
                historyMoved = false;
                exitUntil = 0;
                web.goBack();
                return;
            }
        }
        if (SystemClock.elapsedRealtime() < exitUntil) leave();
        else offerExit();
    }

    private void offerExit() {
        exitUntil = SystemClock.elapsedRealtime() + EXIT_MS;
        if (exitHint != null) exitHint.cancel();
        exitHint = Toast.makeText(this, "再按一次退出", Toast.LENGTH_SHORT);
        exitHint.show();
    }

    private void leave() {
        exitUntil = 0;
        if (exitHint != null) exitHint.cancel();
        exitHint = null;
        super.onBackPressed();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_UP) leftIndex = -1; // The owner moved on.
        return super.dispatchTouchEvent(event);
    }

    private static final int LECTURE_PERMISSION = 528;
    private LectureStore lectures;
    private PhonePreview preview;
    private final LecturePlayback playback = new LecturePlayback(part -> traceAudio("pending playback " + part));
    private String lectureAccount = "", lectureScope = "";
    private JSONObject waitingLecture;
    private boolean showLecture, requestingLecture, interruptionShown;
    private android.app.AlertDialog lectureFallback;

    private void hideLectureFallback() {
        if (lectureFallback != null) lectureFallback.dismiss();
        lectureFallback = null;
    }

    // The website's own switch, off by default. A page that never asks costs nothing here.
    private final CloudCaptions cloud = new CloudCaptions(handler, new CloudCaptions.Page() {
        @Override public String owner() {
            return resumed && trustedPage() && !lectureScope.isEmpty() ? recordingOwner : "";
        }
        @Override public void send(JSONObject event, java.util.function.Consumer<String> answer) {
            if (!trustedPage()) return;
            String value = event.toString();
            // Only the page knows whether its recorder is open with the words showing.
            if ("take".equals(event.optString("event"))) value = "Object.assign(" + value
                    + ",{showing:window.__phoneShowing?.(" + JSONObject.quote(event.optString("id")) + ")===true})";
            web.evaluateJavascript("location.origin===" + JSONObject.quote(loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN)
                    + " && window.__recordingOwner?.()===" + JSONObject.quote(recordingOwner)
                    + " && window.__phoneCloudCaptions?.(" + value + ")", answer == null ? null : answer::accept);
        }
    }, LectureService.CLOUD);

    // Website 177 exposes the same public-business account ID across logins.
    // Pair the lecture grant with the current signed-in recording owner.
    private int binding;
    private String recordingOwner = "";

    private void clearRecorderPage() {
        playback.stop();
        if (trustedPage()) web.evaluateJavascript("window.__phoneRecorder?.(null)", null);
    }

    private void bindRecorder(JSONObject command) {
        int ticket = ++binding, page = generation;
        web.evaluateJavascript("window.__recordingOwner?.()", value -> {
            if (page != generation || ticket != binding || !trustedPage()) return;
            if (value == null || !value.matches("\"[0-9a-f]{64}\"")) {
                lectureCommand(LectureStore.obj("action", "logout"));
                return;
            }
            String next = value.substring(1, 65);
            if (!next.equals(recordingOwner)) cloud.end("owner");
            recordingOwner = next;
            voice.owner(recordingOwner);
            publishTextPending();
            resumeVoiceDelivery();
            lectureCommand(command);
        });
    }

    private void lectureCommand(JSONObject command) {
        if (lectures == null) lectures = new LectureStore(this);
        String action = command.optString("action"), id = command.optString("id");
        try {
            if ("logout".equals(action)) {
                // An explicit cross-tab sign-out must invalidate pending intents and
                // redraw the launcher even when the next request cannot reach the site.
                if (command.optBoolean("siteLoginLost")) TodaySurfaces.signedOut(this);
                binding++;
                cloud.end("owner");
                recordingOwner = "";
                voice.owner("");
                publishTextPending();
                clearRecorderPage();
                hideLectureFallback();
                lectureScope = lectureAccount = "";
                waitingLecture = null;
                lectures.session.edit().remove("owner").commit();
                LectureService.freeze();
                return;
            }
            if ("bind".equals(action)) {
                String old = lectures.owner();
                lectureAccount = command.optString("account");
                lectureScope = command.optString("scope");
                String identity = lectureAccount + "/" + recordingOwner;
                if (!lectures.bind(identity, lectureScope, command.optBoolean("offline"))) {
                    cloud.end("owner");
                    lectureScope = "";
                    clearRecorderPage();
                    if (!command.optBoolean("offline") || !old.startsWith(lectures.origin() + "/" + identity + "/")) {
                        lectures.session.edit().remove("owner").commit();
                        LectureService.freeze();
                    }
                    return;
                }
                if (!old.equals(lectures.owner())) {
                    cloud.end("owner");
                    playback.stop();
                    waitingLecture = null;
                    LectureService.freeze();
                }
                for (JSONObject item : lectures.mine()) {
                    String key = item.optString("id");
                    if (!LectureService.owns(key)) lectures.recover(key);
                    if (!LectureStore.pending(item) && !item.optBoolean("blocked") && item.optLong("saved") > 0)
                        LectureUpload.enqueue(this, key, 0);
                }
            }
            if (lectureScope.isEmpty() || !lectures.owner().equals(lectures.origin() + "/" + lectureAccount
                    + "/" + recordingOwner + "/" + lectureScope)) return;
            if ("bind".equals(action)) cloud.changed();
            if ("snapshot".equals(action)) levelWanted = command.optBoolean("level");
            if ("snapshot".equals(action) || "bind".equals(action)) { sendLectures(); return; }
            if (!resumed || !LectureStore.valid(id)) return;
            JSONObject row = lectures.read(id);
            if ("listen".equals(action)) {
                if (lectures.owns(row) && LectureStore.pending(row) && row.optBoolean("ended")
                        && !LectureService.running()) playback.open(this, lectures, id);
                return;
            }
            playback.stop();
            if ("start".equals(action) || "resume".equals(action)) {
                if (waitingLecture != null || requestingLecture) return;
                if (!hasMicrophone() || (Build.VERSION.SDK_INT >= 33 && !noticesAllowed()
                        && !lectures.session.getBoolean("asked", false))) {
                    waitingLecture = command;
                    requestingLecture = true;
                    lectures.session.edit().putBoolean("asked", true).apply();
                    requestPermissions(Build.VERSION.SDK_INT >= 33 ?
                            new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS} :
                            new String[]{Manifest.permission.RECORD_AUDIO}, LECTURE_PERMISSION);
                    return;
                }
                if ("start".equals(action)) {
                    if (lectures.current() != null || LectureService.running()) { sendLectures(); return; }
                    if (getNoBackupFilesDir().getUsableSpace() < LectureStore.MIN_SPACE)
                        throw new IOException("请先腾出 100 MB 空间再录");
                    String title = command.optString("title").trim();
                    if (title.codePointCount(0, title.length()) > 40) throw new IOException("课名请控制在 40 字以内");
                    lectures.create(id, title);
                } else if (!lectures.owns(row) || row.optBoolean("ended") || row.optBoolean("finishing")) return;
                if (preview != null) preview.stop();
                voice.background();
                LectureService.start(this, id);
                showLecture = true;
                handler.postDelayed(this::sendLectures, 100);
                return;
            }
            if (!lectures.owns(row)) return;
            if ("retry-captions".equals(action)) {
                LectureService.retryCaptions(id);
            } else if ("defer".equals(action) || "classify".equals(action)) {
                if (row.optBoolean("ended") && LectureStore.pending(row) && row.optLong("saved") > 0)
                    lectures.update(id, "deferred", "defer".equals(action));
            } else if ("choose".equals(action)) {
                if (lectures.choose(id, command.optString("mode"))) {
                    LectureUpload.enqueue(this, id, 0);
                    if ("long".equals(command.optString("mode"))) { sendLectures(id); return; }
                }
            } else if ("read-draft".equals(action)) {
                sendLectures(id);
                return;
            } else if (!row.optBoolean("ended") && ("pause".equals(action) || "finish".equals(action))) {
                LectureService.control(lectures, id, "finish".equals(action));
                if (loopbackTest()) traceAudio("lecture " + action + " " + System.currentTimeMillis());
                handler.postDelayed(this::sendLectures, 300);
            } else if ("retry".equals(action) && lectures.requestRetry(id)) {
                LectureUpload.enqueue(this, id, 0);
            } else if ("delete".equals(action)) lectures.requestDelete(id, command.optInt("version"));
            sendLectures();
        } catch (IOException | RuntimeException failure) {
            Toast.makeText(this, failure instanceof IOException ? failure.getMessage() : "无法开始，请检查录音权限和空间", Toast.LENGTH_LONG).show();
            sendLectures();
        }
    }

    private boolean noticesAllowed() {
        android.app.NotificationManager manager = getSystemService(android.app.NotificationManager.class);
        android.app.NotificationChannel channel = manager.getNotificationChannel(LectureService.CHANNEL);
        return manager.areNotificationsEnabled() && (channel == null || channel.getImportance() > 0);
    }

    // Push the text alone, without reading the file queue or updating recording controls per word.
    private Runnable pendingText;
    private void queueText(String id, String owner, String scope) {
        if (pendingText != null || !resumed) return;
        pendingText = () -> {
            pendingText = null;
            if (!resumed || !scope.equals(lectureScope) || scope.isEmpty() ||
                    !owner.equals(recordingOwner) || !trustedPage() || lectures == null) return;
            JSONObject data = LectureService.currentText(id);
            if (data == null) return;
            web.evaluateJavascript("location.origin===" + JSONObject.quote(lectures.origin()) +
                    " && window.__recordingOwner?.()===" + JSONObject.quote(owner) +
                    " && window.__phoneCaption?.(" + JSONObject.quote(id) + "," + data + ")", null);
        };
        handler.postDelayed(pendingText, 80);
    }

    // The microphone level and the clock alone, about ten times a second while the page asks for
    // them. The page answers false once it is collapsed, paused or hidden, which ends the loop.
    private static final int LEVEL_MS = 100;
    private boolean levelWanted;
    private Runnable pendingLevel;
    private void queueLevel(String id, String owner, String scope) {
        if (pendingLevel != null || !resumed || !levelWanted || !LectureService.recording(id)) return;
        pendingLevel = () -> {
            pendingLevel = null;
            if (!resumed || !levelWanted || !scope.equals(lectureScope) || scope.isEmpty() ||
                    !owner.equals(recordingOwner) || !trustedPage() || lectures == null ||
                    !LectureService.recording(id)) return;
            web.evaluateJavascript("location.origin===" + JSONObject.quote(lectures.origin()) +
                    " && window.__recordingOwner?.()===" + JSONObject.quote(owner) +
                    " && window.__phoneLevel?.(" + JSONObject.quote(id) + "," + LectureService.level(id) +
                    "," + LectureService.elapsed(id, 0) + ")===true", drawn -> {
                if ("true".equals(drawn)) queueLevel(id, owner, scope);
            });
        };
        handler.postDelayed(pendingLevel, LEVEL_MS);
    }

    private void stopLevel() {
        if (pendingLevel != null) handler.removeCallbacks(pendingLevel);
        pendingLevel = null;
    }

    private void sendLectures() { sendLectures(""); }

    private void sendLectures(String draftId) {
        if (!resumed || lectures == null || lectureScope.isEmpty() || !trustedPage()) return;
        // Reveal the reason even if the user collapsed the recorder before leaving the app.
        // Let them collapse it again without reopening it on each timer tick.
        boolean interrupted = LectureService.interrupted();
        if (interrupted && !interruptionShown) showLecture = true;
        interruptionShown = interrupted;
        org.json.JSONArray rows = new org.json.JSONArray();
        for (JSONObject row : lectures.mine()) {
            String id = row.optString("id");
            boolean active = !row.optBoolean("ended"), paused = !LectureService.recording(id);
            boolean deleting = row.optBoolean("deleting");
            String owner = recordingOwner, scope = lectureScope;
            if (active && !paused) queueLevel(id, owner, scope);
            long saved = row.optLong("saved");
            String tip = LectureService.warning(id), error = row.optString("error");
            if (tip.isEmpty()) tip = row.optString("tip");
            if (tip.isEmpty() && !noticesAllowed()) tip = "通知已关闭，请直接回到好多鱼控制录音。";
            if (tip.isEmpty() && !error.isEmpty()) tip = error;
            if (tip.isEmpty() && !online()) tip = LectureStore.pending(row)
                    ? "原声先存手机，选好类别并联网后才上传。" : "没网也能录，联网后自动上传。";
            String label = active ? (paused ? "已暂停" : "正在录音") : !error.isEmpty() ? error :
                    deleting ? "等待删除" : row.optBoolean("site") ? row.optString("label") :
                    row.optLong("uploaded") < saved ? "已存手机，等待上传" : "已上传，等待整理";
            boolean ready = !active && !deleting && "long".equals(row.optString("mode")) && !row.optString("captionDraft").isEmpty();
            rows.put(LectureStore.obj("id", id, "mode", row.optString("mode", "long"),
                    "has_caption_draft", ready, "caption_draft", ready && id.equals(draftId) ? row.optString("captionDraft") : null,
                    "deferred", row.optBoolean("deferred"),
                    "parts", row.optJSONArray("files").length(), "finishing", row.optBoolean("finishing"), "active", active, "paused", paused, "title", row.optString("title"),
                    "version", row.optInt("version"), "problem", !error.isEmpty(), "blocked", row.optBoolean("blocked"),
                    "tip", tip, "started_at", row.optLong("started_at"), "business_day", row.optString("business_day"),
                    "captions", active ? LectureService.captions(id, () -> queueText(id, owner, scope)) : null,
                    "level", active ? LectureService.level(id) : 0,
                    "duration_ms", LectureService.elapsed(id, saved), "saved", saved, "uploaded", row.optLong("uploaded"),
                    "status_label", label, "created", row.optBoolean("attempted"), "deleting", deleting,
                    "site", row.optBoolean("site"), "status", active ? "recording" : !error.isEmpty() ? "failed" :
                            row.optString("status", "organizing")));
        }
        JSONObject data = LectureStore.obj("owner", recordingOwner, "scope", lectureScope, "account", lectureAccount, "rows", rows, "open", showLecture);
        web.evaluateJavascript("location.origin===" + JSONObject.quote(lectures.origin()) +
                " && !!window.__phoneRecorder && (window.__phoneRecorder(" + data + "),true)", result -> {
            if ("true".equals(result)) {
                showLecture = false;
                hideLectureFallback();
            }
        });
    }

    private void resumeLecture() {
        if (waitingLecture != null && !requestingLecture) {
            JSONObject command = waitingLecture;
            waitingLecture = null;
            if (hasMicrophone() && trustedPage()) lectureCommand(command);
            else Toast.makeText(this, "请允许麦克风权限后再录", Toast.LENGTH_LONG).show();
        }
        sendLectures();
        if (showLecture || lectureScope.isEmpty()) handler.postDelayed(() -> {
            if (!resumed || (!showLecture && !lectureScope.isEmpty()) ||
                    (lectureFallback != null && lectureFallback.isShowing())) return;
            LectureStore store = new LectureStore(this);
            JSONObject row = store.current();
            if (row == null) return;
            String id = row.optString("id");
            lectureFallback = new android.app.AlertDialog.Builder(this)
                    .setTitle(LectureService.interrupted() ? "录音已暂停" : "长录音")
                    .setMessage("页面还没准备好，你可以在这里结束录音。")
                    .setNegativeButton("返回", null).setPositiveButton("结束录音", (dialog, which) -> {
                        if (!store.owns(store.read(id))) return;
                        try { LectureService.control(store, id, true); }
                        catch (IOException e) { Toast.makeText(this, "请检查手机空间后重试", Toast.LENGTH_LONG).show(); }
                    }).show();
        }, 2500);
    }

    private boolean hasMicrophone() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void warmVoice() {
        if (started && trustedPage() && hasMicrophone() && !LectureService.running()) voice.warm();
    }

    private void publishTextPending() {
        if (!trustedPage()) return;
        String origin = loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN;
        web.evaluateJavascript("(() => { if(location.origin!==" + JSONObject.quote(origin) + ") return;"
                + "window.__haoduoyuTextPending = window.__recordingOwner?.()===" + JSONObject.quote(recordingOwner)
                + " ? " + voice.pendingTextIds() + " : [];"
                + "window.dispatchEvent(new Event('haoduoyu:text-pending')); })()",null);
    }

    private void recordEvent(JSONObject event) {
        if (!trustedPage() || (event.optBoolean("textOnly") && !recordingOwner.equals(event.optString("owner")))) return;
        if (!resumed) {
            pausedVoiceEvents.add(event);
            return;
        }
        String origin = loopbackTest() ? SyntheticBackend.LOOPBACK : LiveSite.ORIGIN;
        String guard = event.optBoolean("textOnly") ? " && window.__recordingOwner?.()===" + JSONObject.quote(recordingOwner) : "";
        web.evaluateJavascript("location.origin === " + JSONObject.quote(origin) + guard
                + " && window.__haoduoyuNativeRecord && window.__haoduoyuNativeRecord(" + event + ")", null);
        if (event.optBoolean("textOnly")) publishTextPending();
        String type = event.optString("event");
        if ("finished".equals(type) || "canceled".equals(type)) handler.post(this::warmVoice);
    }

    private void resumeVoiceDelivery() {
        handler.removeCallbacks(retryVoiceDelivery);
        if (!resumed || !trustedPage()) return;
        if (!voice.hasPending()) {
            voice.resumeDelivery();
            return;
        }
        int load = generation;
        web.evaluateJavascript("typeof window.__haoduoyuNativeRecord === 'function'", ready -> {
            if (!resumed || load != generation || !trustedPage()) return;
            if ("true".equals(ready)) voice.resumeDelivery();
            else handler.postDelayed(retryVoiceDelivery, 1000);
        });
    }

    private void leaveCaptionPage() {
        if (pendingText != null) handler.removeCallbacks(pendingText);
        pendingText = null;
        LectureService.leaveScreen(cloud);
    }

    private void leaveVoiceDocument() {
        audioExport.leaveDocument();
        playback.stop();
        cloud.forget();
        // A page reload, renderer loss or Activity recreation can outlast a
        // network outage. The owner's local decoder belongs to the recording.
        // Losing the owner still calls LectureService.freeze().
        leaveCaptionPage();
        if (preview != null) preview.stop();
        lectureScope = lectureAccount = "";
        waitingLecture = null;
        levelWanted = false;
        stopLevel();
        handler.removeCallbacks(retryVoiceDelivery);
        pausedVoiceEvents.clear();
        voice.leaveDocument();
        recordingOwner = "";
        voice.owner("");
    }

    void handleNativeRecord(JSONObject data) {
        if (!trustedPage()) return;
        String action = data.optString("action");
        boolean textDraft = voice.isTextDraft(data.optString("id"));
        if (data.has("pageOwner") && (data.optBoolean("textOnly") || textDraft)
                && !data.optString("pageOwner").equals(recordingOwner)) return;
        if (LectureService.running() && "start".equals(action)) {
            recordEvent(LectureStore.obj("id",data.optString("id"),"event","error","code","busy",
                    "message","请先结束底栏录音","textOnly",data.optBoolean("textOnly"),"owner",recordingOwner));
            return;
        }
        if (resumed && "start".equals(data.optString("action"))) voice.resumeDelivery();
        voice.command(data, resumed, hasMicrophone(), this::requestMicrophonePermission);
        if (textDraft && "ack".equals(action)) publishTextPending();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        warmVoice();
    }

    @Override protected void onStop() {
        started = false;
        voice.background();
        denyPendingAudio();

        super.onStop();
    }

    private void traceAudio(String step) {
        if (synthetic != null) Log.i(TAG, "audio " + step);
    }

    private void requestPageAudio(WebMessagePort port) {
        traceAudio("page request started=" + started + " focused=" + (web != null && web.hasFocus()) + " granted="
                + (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED));
        if (!started) { port.postMessage(new WebMessage("audio-denied")); return; }
        // WebView holds getUserMedia until its document has focus. A tap on the page
        // normally focuses the view; a key or script-driven start may not.
        if (web != null && !web.hasFocus()) web.requestFocus();
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            port.postMessage(new WebMessage("audio-allowed"));
            return;
        }
        audioPermissionPort = port;
        requestMicrophonePermission();
    }

    private void requestMicrophonePermission() {
        if (audioPromptOpen) return;
        audioPromptOpen = true;
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, AUDIO_REQUEST);
    }

    private void replyPageAudio(boolean allowed) {
        WebMessagePort port = audioPermissionPort;
        audioPermissionPort = null;
        traceAudio("page reply allowed=" + allowed + " port=" + (port != null) + " current=" + (port == hostPort));
        if (port != null && port == hostPort)
            port.postMessage(new WebMessage(allowed ? "audio-allowed" : "audio-denied"));
    }

    private void denyPendingAudio() {
        replyPageAudio(false);
        PermissionRequest request = pendingAudio;
        pendingAudio = null;
        if (request != null) request.deny();
    }

    private final Runnable refreshSurfaces = new Runnable() {
        @Override public void run() {
            voice.pruneExpired();
            xyz.haoduoyu.personal.live.FocusWorker.discover(PwaShellActivity.this);
            handler.postDelayed(this, 60000);
        }
    };

    boolean recordingForUpdate() { return voice != null && voice.busyForUpdate(); }

    @Override protected void onResume() {
        super.onResume();
        traceAudio("resume");
        TodaySurfaces.entered();
        TodaySurfaces.foreground(this);
        if (web != null && hostPort == null && trustedPage()) probeReady(151, generation); // 停在登录页时退到后台又回来
        if (!loopbackTest()) {
            AppUpdate.checkQuietly(this);
        }
        handler.postDelayed(refreshSurfaces, 60000);
        if (web != null) web.onResume();
        resumed = true;
        resumeLecture();
        cloud.returned();
        while (!pausedVoiceEvents.isEmpty()) recordEvent(pausedVoiceEvents.removeFirst());
        resumeVoiceDelivery();
    }

    @Override protected void onPause() {
        playback.stop();
        AppUpdate.leaving(this);
        handler.removeCallbacks(refreshSurfaces);
        if (slowProbe != null) handler.removeCallbacks(slowProbe);
        TodaySurfaces.leaving(this);
        cloud.end("background"); // While the page can still hear it. The recording goes on.
        resumed = false;
        leaveCaptionPage();
        stopLevel();
        exitUntil = 0;
        interruptionShown = false;
        if (preview != null) preview.stop();
        voice.pauseDelivery();
        handler.removeCallbacks(retryVoiceDelivery);
        if (!audioPromptOpen && trustedPage())
            web.evaluateJavascript("window.dispatchEvent(new Event('haoduoyu:audio-background'))", null);
        if (web != null) web.onPause();
        CookieManager.getInstance().flush();
        super.onPause();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (web != null) {
            Bundle state = new Bundle();
            web.saveState(state);
            out.putBundle("web", state);
        }
    }

    @Override protected void onDestroy() {
        playback.stop();
        hideLectureFallback();
        leaveVoiceDocument();
        LectureService.disconnect(cloud);
        handler.removeCallbacksAndMessages(null);
        if (connectivity != null && networkCallback != null) {
            try { connectivity.unregisterNetworkCallback(networkCallback); } catch (RuntimeException ignored) { }
        }
        denyPendingAudio();
        if (fileCallback != null) { fileCallback.onReceiveValue(null); fileCallback = null; }
        if (web != null) { root.removeView(web); web.destroy(); web = null; }
        super.onDestroy();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code == TodaySurfaces.PERMISSION) TodayWorker.schedule(this);
        if (code == LECTURE_PERMISSION) {
            requestingLecture = false;
            if (resumed) resumeLecture();
            return;
        }
        if (code != AUDIO_REQUEST) return;
        audioPromptOpen = false;
        boolean allowed = started && trustedPage() && results.length > 0
                && results[0] == PackageManager.PERMISSION_GRANTED;
        traceAudio("runtime result allowed=" + allowed + " started=" + started + " webview=" + (pendingAudio != null));
        voice.permission(allowed);
        replyPageAudio(allowed);
        if (pendingAudio == null) return;
        PermissionRequest request = pendingAudio;
        pendingAudio = null;
        if (allowed && shellOrigin(request.getOrigin()))
            request.grant(new String[]{PermissionRequest.RESOURCE_AUDIO_CAPTURE});
        else request.deny();
    }

    @Override protected void onActivityResult(int code, int result, Intent data) {
        super.onActivityResult(code, result, data);
        if (audioExport.result(code, result, data)) return;
        if (code != FILE_REQUEST || fileCallback == null) return;
        // Answer the page exactly once, also when it asks again from inside the answer.
        ValueCallback<Uri[]> pending = fileCallback;
        fileCallback = null;
        // Several files arrive in the result's clip data; the system helper would drop them (see FileChoice).
        FileChoice choice = FileChoice.read(result, data, fileMultiple);
        if (synthetic != null) Log.i(TAG, "file choice " + FileChoice.shape(result, data)
                + " files=" + (choice.uris == null ? 0 : choice.uris.length) + " refused=" + choice.refused);
        pending.onReceiveValue(choice.uris);
        if (choice.refused) Toast.makeText(this, "无法读取所选文件，请重新选择。", Toast.LENGTH_LONG).show();
    }

    private final class ShellClient extends WebViewClient {
        @Override public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            return respond(request);
        }

        @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri url = request.getUrl();
            if (shellOrigin(url)) return false;
            if (request.isForMainFrame() && request.hasGesture() && synthetic == null) openExternal(url);
            return true;
        }

        @Override public void onPageStarted(WebView view, String url, android.graphics.Bitmap icon) {
            boolean trusted = url != null && shellOrigin(Uri.parse(url));
            view.getSettings().setMediaPlaybackRequiresUserGesture(!trusted);
            generation++;
            leaveVoiceDocument();
            denyPendingAudio();
            if (metadataRegistration == null && trusted)
                view.evaluateJavascript(appMetadataScript(), null);
            if (hostPort != null) { hostPort.close(); hostPort = null; }
        }

        @Override public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
            if (view == web && request.isForMainFrame() && shellOrigin(request.getUrl())) showFallback();
        }

        @Override public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse response) {
            if (view == web && request.isForMainFrame() && shellOrigin(request.getUrl()) && response.getStatusCode() >= 500)
                showFallback();
        }

        @Override public void doUpdateVisitedHistory(WebView view, String url, boolean reload) {
            if (view == web) historyMoved = true;
        }

        @Override public void onPageFinished(WebView view, String url) {
            if (trustedPage()) {
                if (metadataRegistration == null) view.evaluateJavascript(appMetadataScript(), null);
                warmVoice();
                resumeVoiceDelivery();
                probeReady(0, generation);
            }
        }

        @Override public boolean onRenderProcessGone(WebView view, RenderProcessGoneDetail detail) {
            // Records already saved in IndexedDB survive; reopen the page in a fresh renderer.
            if (view == web) {
                generation++;
                leaveVoiceDocument();
                if (hostPort != null) { hostPort.close(); hostPort = null; }
                root.removeView(web);
                web.destroy();
                metadataRegistration = null;
                voicePortInstalled = false;
                web = null;
                createWebView();
                web.loadUrl(pageUrl("todos"));
            }
            return true;
        }
    }

    private final class ShellChrome extends WebChromeClient {
        @Override public void onPermissionRequest(PermissionRequest request) {
            Uri origin = request.getOrigin();
            String[] resources = request.getResources();
            boolean audioOnly = resources.length == 1 && PermissionRequest.RESOURCE_AUDIO_CAPTURE.equals(resources[0]);
            traceAudio("webview request " + String.join(",", resources) + " started=" + started);
            if (LectureService.running() || !audioOnly || !started || !trustedPage() || origin == null || !shellOrigin(origin)) {
                request.deny();
                return;
            }
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                request.grant(resources);
                return;
            }
            if (pendingAudio != null) {
                if (pendingAudio != request) request.deny();
                return;
            }
            pendingAudio = request;
            requestMicrophonePermission();
        }

        @Override public void onPermissionRequestCanceled(PermissionRequest request) {
            traceAudio("webview request cancelled");
            if (request == pendingAudio) pendingAudio = null;
        }

        @Override public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback, FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            fileMultiple = params.getMode() == FileChooserParams.MODE_OPEN_MULTIPLE;
            try {
                startActivityForResult(FileChoice.picker(params.createIntent(), fileMultiple), FILE_REQUEST);
                return true;
            } catch (ActivityNotFoundException none) {
                fileCallback = null;
                return false;
            }
        }

        @Override public boolean onConsoleMessage(ConsoleMessage message) {
            if (synthetic != null) Log.i(TAG, "console " + message.messageLevel() + " " + message.message());
            return true;
        }
    }
}

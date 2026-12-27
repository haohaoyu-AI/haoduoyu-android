"""Update checks. Only the disposable debug pair uses an adapted transport.
The published mode uses the official release APKs and the real GitHub updater."""
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import hashlib
import json
import re
import subprocess
import sys
import threading
import time
import xml.etree.ElementTree as ET

PKG = "xyz.haoduoyu.personal.nativepreview"
OUT = Path("validation/updater")
PORT = 8797
ROOT = "http://127.0.0.1:8797"
BASE = "https://github.com/haohaoyu-AI/haoduoyu-android/releases/download/v5.4.3/"
NAME = "haoduoyu-android-5.4.3.apk"
requests = []


def prepare():
    # This runs only inside a separate unsigned-source checkout on the CI runner.
    root = Path("app/src/main/java/xyz/haoduoyu/personal/pwa")
    def change(file, old, new):
        path = root / (file + ".java")
        code = path.read_text()
        assert code.count(old) == 1, old
        path.write_text(code.replace(old, new))
    change("AppUpdate", '"cloudPreview".equals', '"debug".equals')
    change("PwaShellActivity", 'if (!loopbackTest()) {\n            AppUpdate.checkQuietly(this);',
           '''if (loopbackTest()) {
            AppUpdate.checkQuietly(this);
            handler.postDelayed(() -> {
                if (AppUpdate.prefs(this).contains("task")) AppUpdate.checkNow(this);
            }, 2200);''')
    change("UpdateTransfer", 'source.connect(url)', 'source.connect(new URL("' + ROOT + '" + url.getPath()))')
    # Observe rendered Views in the disposable pair. Never log screen contents.
    change("AppUpdate", "box.postDelayed(this, 400);", '''
                android.graphics.Rect bounds = new android.graphics.Rect();
                if (total > 0 && bar.isShown() && bar.getGlobalVisibleRect(bounds)
                        && info.getGlobalVisibleRect(bounds) && state.getGlobalVisibleRect(bounds)
                        && !bar.isIndeterminate() && bar.getProgress() == bytes * 100 / total
                        && info.getText().toString().startsWith(bar.getProgress() + "%")
                        && info.getText().toString().contains(amount(bytes) + " / " + amount(total))
                        && state.getText().toString().equals(status)
                        && (!DOWN.equals(status) || info.getText().toString().contains("/s"))) {
                    android.util.Log.i("UpdateViews", status + "|" + bytes + "|" + bar.getProgress());
                }
                box.postDelayed(this, 400);''')
    # Hold the verification label long enough for a screenshot on a fast emulator.
    change("UpdateWorker", "publish(p.edit(), VERIFY);", "publish(p.edit(), VERIFY); SystemClock.sleep(3000);")


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.endswith("/latest"):
            assets = [{"name": n, "browser_download_url": BASE + n, "size": len(apk)}
                      for n in (NAME, "SHA256SUMS.txt")]
            data = json.dumps({"tag_name": "v5.4.3", "assets": assets,
                               "body": "合成更新走查 · 仅限模拟器"}).encode()
        elif self.path.endswith("/SHA256SUMS.txt"):
            data = f"{sha}  {NAME}\n".encode()
        elif self.path.endswith("/" + NAME):
            offset = int(self.headers.get("Range", "bytes=0-")[6:-1])
            requests.append(offset)
            print("APK requested from byte", offset, flush=True)
            self.send_response(206 if offset else 200)
            self.send_header("ETag", '"fixture"')
            if offset:
                assert self.headers.get("If-Range") == '"fixture"'
                self.send_header("Content-Range", f"bytes {offset}-{len(apk)-1}/{len(apk)}")
            self.send_header("Content-Length", str(len(apk) - offset))
            self.end_headers()
            try:
                for start in range(offset, len(apk), 65536):
                    self.wfile.write(apk[start:start+65536])
                    time.sleep(0.014 if not offset else 0.004)
            except (BrokenPipeError, ConnectionResetError):
                pass
            return
        else:
            data = b"<html><body></body></html>"
        self.send_response(200)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


# Only the walkthrough thread drives adb. Nested operations share the earliest
# absolute cutoff, including screenshots, command execution and the final poll.
limits = []


def remaining():
    if not limits:
        return float("inf")
    end, label = min(limits)
    left = end - time.monotonic()
    if left <= 0:
        raise AssertionError("timeout awaiting " + label)
    return left


@contextmanager
def within(seconds, label, start=None):
    limits.append(((time.monotonic() if start is None else start) + seconds, label))
    try:
        remaining()
        yield
        remaining()
    finally:
        limits.pop()


def adb(*args):
    output = subprocess.check_output(["adb", *args], timeout=min(120, remaining()))
    remaining()
    return output.decode().strip()


def shell(command):
    return adb("shell", command)


def launch():
    shell(f"am start -W -n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity "
          f"--es xyz.haoduoyu.personal.SYNTHETIC_BACKEND {ROOT}")


def wait(test, timeout=90):
    with within(timeout, test.__name__):
        while True:
            remaining()
            result = test()
            if result:
                return result
            time.sleep(min(0.35, remaining()))


def prefs():
    xml = shell(f"run-as {PKG} cat shared_prefs/app-update.xml 2>/dev/null || true")
    return {i.attrib["name"]: i.get("value", i.text) for i in ET.fromstring(xml)} if xml else {}


def state(label):
    def read():
        p = prefs()
        return p if p.get("state") == label else None
    p = wait(read)
    print(label, p.get("bytes"), p.get("total"), flush=True)
    return p


def shot(name):
    time.sleep(min(0.65, remaining()))
    image = subprocess.check_output(["adb", "exec-out", "screencap", "-p"], timeout=min(120, remaining()))
    (OUT / (name + ".png")).write_bytes(image)
    remaining()


def tap(labels, timeout=35, package=None, required=(), evidence=None, observe=None):
    def find():
        xml = shell("uiautomator dump /sdcard/view.xml >/dev/null && cat /sdcard/view.xml || true")
        if not xml.startswith("<"):
            if observe:
                print("Manual offer UI: dump unavailable", flush=True)
                observe()
            return False
        nodes = [e for e in ET.fromstring(xml).iter() if not package or e.get("package") == package]
        if observe:
            observe(nodes)
        if not set(required).issubset({e.get("text") for e in nodes}):
            return False
        for e in nodes:
            # Settings exposes the label inside a clickable preference row.
            target = e.get("clickable") == "true" or (package == "com.android.settings" and e.get("enabled") == "true")
            if e.get("text", "").lower() in labels and target:
                if evidence:
                    shot(evidence)
                x, y, u, v = map(int, re.findall(r"\d+", e.get("bounds")))
                remaining()
                pressed = time.monotonic()
                shell(f"input tap {(x+u)//2} {(y+v)//2}")
                return (pressed,)
        return False
    return wait(find, timeout)[0]


def exercise():
    OUT.mkdir(parents=True, exist_ok=True)
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever, daemon=True).start()
    adb("reverse", "tcp:8797", "tcp:8797")
    adb("install", sys.argv[1])
    shell(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    shell("settings put global captive_portal_mode 0; svc data enable; svc wifi disable")
    time.sleep(4)
    launch()
    task = state("等待 Wi-Fi")["task"]
    time.sleep(3)
    assert not requests
    shot("waiting")
    shell("svc wifi enable")
    state("正在下载")
    wait(lambda: int(prefs().get("bytes", 0)) > 3000000)
    shot("progress")
    shell("svc wifi disable")
    state("等待 Wi-Fi")
    time.sleep(2)
    def length():
        return int(shell(f"run-as {PKG} stat -c %s no_backup/updates/{sha}.part.apk"))
    paused = length()
    time.sleep(3)
    assert length() == paused and 0 < paused < len(apk)
    shell(f"am force-stop {PKG}")
    launch()
    time.sleep(3)
    assert prefs()["task"] == task and length() == paused
    shot("reopened")
    shell("svc wifi enable")
    state("正在下载")
    assert prefs()["task"] == task
    state("正在校验")
    shot("verifying")
    ready = state("校验通过，可以安装")
    assert ready["sha"] == sha and int(ready["bytes"]) == len(apk)
    assert requests == [0, paused], requests
    shot("ready")
    views = shell("logcat -d -v raw -s UpdateViews:I")
    def samples(label):
        return [(int(b), int(percent)) for b, percent in re.findall(label + r"\|(\d+)\|(\d+)", views)]
    points = samples("正在下载")
    assert len({percent for b, percent in points if 0 < percent < 100}) >= 2, points
    assert all(b * 100 // len(apk) == percent for b, percent in points)
    assert any(b == paused for b, _ in samples("等待 Wi-Fi")), samples("等待 Wi-Fi")
    assert (len(apk), 100) in samples("正在校验")
    assert (len(apk), 100) in samples("校验通过，可以安装")
    print("Visible ProgressBar, percent, amounts, speed, pause, verifying and ready passed", points)

    tap({"安装"})
    tap({"update", "install", "更新", "安装"})
    wait(lambda: "versionName=5.4.3" in shell(f"dumpsys package {PKG}"))
    print("Real system installer completed", sha, requests, flush=True)



def installed(version, code, digest):
    info = shell(f"dumpsys package {PKG}")
    assert re.search(rf"versionName={re.escape(version)}\s", info)
    assert re.search(rf"versionCode={code}\s", info)
    path = shell(f"pm path {PKG}").removeprefix("package:")
    assert re.fullmatch(r"/data/app/[a-zA-Z0-9_.~=/+-]+/base.apk", path)
    assert shell("sha256sum " + path).split()[0] == digest
    uid = re.search(r"uid:(\d+)", shell(f"pm list packages -U {PKG}"))[1]
    first = re.search(r"firstInstallTime=([0-9-]+ [0-9:]+)", info)[1]
    print("Verified installed", version, code, digest, flush=True)
    return uid, first


def replacement_complete():
    # VersionName changes before Android unfreezes the package. The installer
    # approval intent alone does not establish that replacement finished.
    broadcasts = shell(f"dumpsys activity broadcasts | grep -F '{PKG}' | grep PACKAGE_REPLACED || true")
    return any(f"dat=package:{PKG} " in line or f"pkg={PKG} " in line for line in broadcasts.splitlines())


# API 34 prints the resumed records, focused app and focused window together.
# Ignore task history, reject conflicting records and never print window titles.
HOME = "com.android.launcher3"
CONTROLLER = "com.android.permissioncontroller"
RESUMED = {"topResumedActivity", "ResumedActivity", "mResumedActivity"}


def focus_snapshot():
    dump = shell("dumpsys activity activities | grep -E "
                 "'^ *(topResumedActivity|ResumedActivity|mResumedActivity|mFocusedApp|mCurrentFocus)[:=]' || true")
    fields = {}
    for line in dump.splitlines():
        field = re.match(r"^\s*(\w+)[:=]\s*(.*)$", line)
        if not field or field[1] not in RESUMED | {"mFocusedApp", "mCurrentFocus"}:
            continue
        kind = "Window" if field[1] == "mCurrentFocus" else "ActivityRecord"
        record = re.fullmatch(kind + r"\{[0-9a-f]+ u0 ([\w.]+)/([\w.$]+)(?: t\d+)?\}", field[2])
        owner = "unknown"
        if record:
            package, activity = record.groups()
            if activity.startswith("."):
                activity = package + activity
            if package == PKG and activity == "xyz.haoduoyu.personal.pwa.PwaShellActivity":
                owner = "shell"
            elif package == CONTROLLER and activity == CONTROLLER + ".permission.ui.GrantPermissionsActivity":
                owner = "permission"
            elif package in {HOME, "com.android.settings", "com.android.packageinstaller", "com.android.systemui"}:
                owner = package
        fields.setdefault(field[1], set()).add(owner)
    return fields


def in_front(fields, owner):
    return (bool(fields.keys() & RESUMED) and "mCurrentFocus" in fields and "mFocusedApp" in fields
            and all(owners == {owner} for owners in fields.values()))


def decline_notifications():
    # Only the English API 34 test image, the signed app's label, and the
    # notification question. Never grant a permission or dismiss another UI.
    xml = shell("uiautomator dump /sdcard/view.xml >/dev/null && cat /sdcard/view.xml || true")
    if not xml.startswith("<"):
        return False
    nodes = [e for e in ET.fromstring(xml).iter() if e.get("package") == CONTROLLER]
    messages = [" ".join(e.get("text", "").split()) for e in nodes
                if e.get("resource-id") == CONTROLLER + ":id/permission_message"]
    deny = [e for e in nodes if e.get("resource-id") == CONTROLLER + ":id/permission_deny_button"
            and e.get("enabled") == e.get("clickable") == "true"]
    if messages != ["Allow 好多鱼·新版 to send you notifications?"] or len(deny) != 1:
        return False
    bounds = re.fullmatch(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", deny[0].get("bounds", ""))
    if not bounds:
        return False
    x, y, u, v = map(int, bounds.groups())
    if not (x < u and y < v and in_front(focus_snapshot(), "permission")):
        return False
    shell(f"input tap {(x+u)//2} {(y+v)//2}")
    print("First launch: tapped Deny on the app notification prompt in PermissionController", flush=True)
    return True


# 5.3.3 reports manual lookup failures via short-lived Android toasts. Inspect
# the app's records during the original wait, never log their text or tokens.
def observe_manual_offer(nodes=None):
    if nodes is not None:
        title = any(e.get("text") == "有新版本 5.4.3" for e in nodes)
        buttons = [e for e in nodes if e.get("text") == "现在更新"]
        clickable = any(e.get("clickable") == "true" for e in buttons)
        print("Manual offer UI: app nodes", bool(nodes), "target title", title,
              "button", bool(buttons), "clickable", clickable, flush=True)
        if title and clickable:
            return  # No extra device command between a match and the original tap.
    outcomes = {"暂时查不到新版本，请稍后再试": "lookup-failed",
                "已经是最新版 5.3.3": "already-current",
                "这个版本不支持自动更新": "unsupported"}
    try:
        with within(1, "manual toast sample"):
            command = f"dumpsys notification | grep -F 'TextToastRecord{{' | grep -F ':{PKG}/' || true"
            rows = subprocess.check_output(["adb", "shell", command], stderr=subprocess.DEVNULL,
                                           timeout=min(1, remaining())).decode().strip()
    except (AssertionError, subprocess.SubprocessError, OSError, UnicodeError):
        rows = None
    if rows is None:
        # Check outside the handler so an outer timeout cannot chain the raw sample error.
        remaining()
        print("Manual device toast: sample unavailable", flush=True)
        return
    seen = set()
    for row in rows.splitlines():
        match = re.fullmatch(r"\s*TextToastRecord\{[0-9a-f]+ \d+:" + re.escape(PKG)
                             + r"/\S+ isSystemToast=false token=\S+ text=(.*) duration=\d+\}", row)
        if match and match[1] in outcomes:
            seen.add(outcomes[match[1]])
    print("Manual device toast:", sorted(seen) or "none observed", flush=True)


def wait_for_shell(first_launch, observe=None):
    def foreground():
        nonlocal first_launch
        if observe:
            observe()
        fields = focus_snapshot()
        if first_launch and in_front(fields, "permission") and decline_notifications():
            first_launch = False
        return in_front(fields, "shell")
    wait(foreground, 35)
    print("Confirmed resumed shell, focused app and window", flush=True)


def publish_diagnostics():
    # No page text, accounts, tokens, download redirect URLs or full logs.
    # The API probe observes the runner, not the emulator or its earlier response.
    print("Failure snapshot: replacement broadcast", replacement_complete(), flush=True)
    print("Foreground fields", {k: sorted(v) for k, v in focus_snapshot().items()}, flush=True)
    print("App process present", bool(shell(f"pidof {PKG} || true")), flush=True)
    focus = shell("dumpsys window | grep mCurrentFocus || true")
    print("Focused package", next((p for p in [PKG, CONTROLLER, "com.android.systemui", "com.android.settings",
          "com.android.packageinstaller", HOME] if " u0 " + p + "/" in focus), "other"), flush=True)
    import file_chooser_walkthrough as fixture
    events = fixture.since(0)
    for name in ("ready", "button-found", "button-clicked", "page-error"):
        print("Isolated", name, sum(e.get("event") == name for e in events), flush=True)
    headers = subprocess.run(["curl", "-sS", "--max-time", "12", "-D", "-", "-o", "/dev/null",
                              "https://api.github.com/repos/haohaoyu-AI/haoduoyu-android/releases/latest"],
                             capture_output=True, text=True)
    for line in headers.stdout.splitlines():
        if line.lower().startswith(("http/", "x-ratelimit-remaining:", "x-ratelimit-reset:", "retry-after:")):
            print("Runner public lookup", line)


# Same settings anchor and click as the original 5.3.3 test. The button and
# its handler must come from the APK. A native offer is still required.
MANUAL_PAGE = """<!doctype html><meta charset="utf-8">
<meta name="haoduoyu-shell-version" content="fixture">
<meta name="viewport" content="width=device-width">
<body class="shell" data-user="fixture"><main id="main">
<section><div id="offline-settings-entry"></div></section></main>
<script>
const report = (event, kept, focused) => fetch('/report', {method:'POST',
    headers:{'content-type':'application/json'}, body:JSON.stringify({event, kept, focused})});
window.addEventListener('error', () => report('page-error'));
const kept = localStorage.getItem('installed-by');
localStorage.setItem('installed-by', kept || 'first');
report('ready', kept);
if (kept === null) {
  const timer = setInterval(() => {
    const button = document.querySelector('#android-today-settings [data-update]');
    if (!button || typeof button.onclick !== 'function') return;
    clearInterval(timer);
    report('button-found', undefined, document.hasFocus());
    button.click();
    report('button-clicked');
  }, 250);
}
</script>"""


def allow_source():
    tap({"allow from this source"}, 35, "com.android.settings")
    wait(lambda: "REQUEST_INSTALL_PACKAGES: allow" in shell(f"appops get {PKG} REQUEST_INSTALL_PACKAGES"))
    shell("input keyevent BACK")
    print("Source permission confirmed in Android Settings", flush=True)


def published(path, checksum, mode="auto"):
    global PKG
    PKG = "xyz.haoduoyu.personal.livepwa.preview2"
    OUT.mkdir(parents=True, exist_ok=True)
    source = Path(path).stem.removeprefix("haoduoyu-android-")
    code = {"5.3.3": 50303, "5.3.5": 50305, "5.4.1": 50401, "5.4.2": 50402}[source]
    assert mode == "auto" or (source == "5.3.3" and mode == "manual")
    manual = mode == "manual"
    print("Published upgrade", source, mode, flush=True)
    target = Path(checksum).read_text().strip()
    assert re.fullmatch("[0-9a-f]{64}", target)
    # 5.3.5, 5.4.1 and 5.4.2 register the update UI only during normal foreground startup.
    # Prove the emulator's private resolver is in effect BEFORE installing.
    assert shell("getprop ro.hardware") in {"ranchu", "goldfish"}
    shell("svc wifi enable")
    wait(lambda: re.search(r"Transports: WIFI[^\n]*VALIDATED", shell("dumpsys connectivity")))
    for host in ("hdy-update.test", "haoduoyu.xyz"):
        assert "(127.0.0.1)" in shell("ping -c 1 -W 2 " + host).splitlines()[0]
    print("Verified emulator, validated Wi-Fi and both loopback DNS checks", flush=True)
    assert "Success" in adb("install", path)
    original = installed(source, code, hashlib.sha256(Path(path).read_bytes()).hexdigest())
    # Reuse the isolated page from the picker test to check WebView storage.
    import file_chooser_walkthrough as fixture
    if manual:
        # One fresh emulator per job. In loopback mode 5.3.3 does not resume
        # installation after leaving Settings. Set up the same precondition as
        # the original manual job, through Android's UI before first launch.
        assert "REQUEST_INSTALL_PACKAGES: allow" not in shell(f"appops get {PKG} REQUEST_INSTALL_PACKAGES")
        opened = shell(f"am start -W -a android.settings.MANAGE_UNKNOWN_APP_SOURCES -d package:{PKG}")
        assert "Status: ok" in opened
        allow_source()
        storage_page = fixture.PAGE
        fixture.PAGE = MANUAL_PAGE
    server = ThreadingHTTPServer(("127.0.0.1", PORT), fixture.Page)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("reverse", "tcp:8797", "tcp:8797")

    def start(backend):
        result = shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "
                       f"-n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity "
                       f"--es xyz.haoduoyu.personal.SYNTHETIC_BACKEND {backend}")
        assert "Status: ok" in result, "launcher did not report success"
        print("Launcher accepted", "isolated page" if backend == ROOT else "normal foreground", flush=True)

    def page_storage(first_launch=False):
        with within(90, "launch, foreground and isolated ready"):
            mark = fixture.mark()
            start(ROOT)
            wait_for_shell(first_launch, observe_manual_offer if manual and first_launch else None)
            return wait(lambda: [e for e in fixture.since(mark) if e["event"] == "ready"])[0]["kept"]

    assert not replacement_complete(), "unexpected prior replacement"
    if not manual:
        assert page_storage(first_launch=True) is None
        shot("published-source")
        shell(f"am force-stop {PKG}")

    # The source launch and all evidence collection count against the offer.
    offer_seconds = 35 if source == "5.3.3" else 300
    with within(offer_seconds, "first update offer"):
        if manual:
            assert page_storage(first_launch=True) is None
            for event in ("button-found", "button-clicked"):
                wait(lambda: any(e["event"] == event for e in fixture.since(0)))
                print("5.3.3 manual settings", event, flush=True)
            focused = next((e.get("focused") for e in fixture.since(0) if e["event"] == "button-found"), None)
            print("Manual page focused before click", focused if type(focused) is bool else "unknown", flush=True)
            # Never inject the update button test again on the target launch.
            fixture.PAGE = storage_page
        else:
            start("off")
        if source == "5.3.3":
            accepted = tap({"现在更新"}, 35, PKG, ("有新版本 5.4.3",), "official-offer",
                           observe=observe_manual_offer if manual else None)
        else:
            accepted = tap({"安装"}, 300, PKG, ("有新版本 5.4.3", "校验通过，可以安装"), "verified-offer")

    def confirm_installer(timeout):
        return tap({"update", "install", "更新", "安装"}, timeout, "com.android.packageinstaller",
                   evidence="system-installer")

    if source == "5.3.3":
        # Charge the offer tap itself, download, screenshots, permission flow
        # and system confirmation to the same original 150 seconds.
        with within(150, "5.3.3 download through installer", accepted):
            print("5.3.3 native offer accepted", mode, flush=True)
            shot("legacy-download")
            if not manual:
                tap({"去打开"}, 150, PKG)
                allow_source()
            confirmed = confirm_installer(150 if manual else 90)
    else:
        with within(35, f"{source} source prompt", accepted):
            print(f"{source} offered verified 5.4.3 for installation", flush=True)
            tap({"去打开"}, 35, PKG)
        allow_source()
        confirmed = confirm_installer(90)

    with within(90, "installed version", confirmed):
        print("Confirmed in Android system installer", flush=True)
        wait(lambda: "versionName=5.4.3" in shell(f"dumpsys package {PKG}"))

    # 5.3.3 had only the version budget after confirmation. 5.4.1 and 5.4.2 also
    # had a page budget. No separate extension for replacement or Home.
    reopen_start = confirmed if source == "5.3.3" else time.monotonic()
    with within(90, "verification, replacement and first reopen", reopen_start):
        assert installed("5.4.3", 50403, target) == original
        print("UID and first install time unchanged, waiting for replacement broadcast", flush=True)
        wait(replacement_complete, 30)
        shell("input keyevent KEYCODE_HOME")
        wait(lambda: in_front(focus_snapshot(), HOME))
        shell("am wait-for-broadcast-idle")
        shell(f"am force-stop {PKG}")
        print("Replacement complete, relaunching once from Home", flush=True)
        assert page_storage() == "first"
    shot("published-543-target")
    print(f"Official {source} {mode} to 5.4.3 via in-app download and Android installer, same uid, first install and page storage passed")


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
    elif sys.argv[1] == "published":
        try:
            published(sys.argv[2], sys.argv[3], sys.argv[4])
        except Exception:
            for observe in (lambda: shot("published-failure"), publish_diagnostics):
                try:
                    observe()
                except Exception as error:
                    print("Observation unavailable", type(error).__name__)
            raise
    else:
        apk = Path(sys.argv[2]).read_bytes()
        sha = hashlib.sha256(apk).hexdigest()
        try:
            exercise()
        except Exception:
            print(prefs(), requests)
            print(shell("dumpsys connectivity | grep -E 'Active default|Transports:' | head -15"))
            print(shell("logcat -d -s AndroidRuntime:E WM-WorkerWrapper:E PackageInstaller:E | tail -60"))
            shot("failure")
            raise

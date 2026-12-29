"""Real updater in a disposable debug build. Only the transport destination and
build eligibility are adapted. No change to the release APK or signing inputs."""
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
BASE = "https://github.com/haohaoyu-AI/haoduoyu-android/releases/download/v5.4.4/"
NAME = "haoduoyu-android-5.4.4.apk"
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
            data = json.dumps({"tag_name": "v5.4.4", "assets": assets,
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


def adb(*args):
    return subprocess.check_output(["adb", *args], timeout=120).decode().strip()


def shell(command):
    return adb("shell", command)


def launch():
    shell(f"am start -W -n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity "
          f"--es xyz.haoduoyu.personal.SYNTHETIC_BACKEND {ROOT}")


def wait(test, timeout=90):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        result = test()
        if result:
            return result
        time.sleep(0.35)
    raise AssertionError("timeout awaiting " + str(test))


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
    time.sleep(0.65)
    (OUT / (name + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))


def tap(labels, timeout=35, package=None, required=()):
    def find():
        xml = shell("uiautomator dump /sdcard/view.xml >/dev/null && cat /sdcard/view.xml || true")
        if not xml.startswith("<"):
            return False
        nodes = [e for e in ET.fromstring(xml).iter() if not package or e.get("package") == package]
        if not set(required).issubset({e.get("text") for e in nodes}):
            return False
        for e in nodes:
            # Settings exposes the label inside a clickable preference row.
            target = e.get("clickable") == "true" or (package == "com.android.settings" and e.get("enabled") == "true")
            if e.get("text", "").lower() in labels and target:
                x, y, u, v = map(int, re.findall(r"\d+", e.get("bounds")))
                shell(f"input tap {(x+u)//2} {(y+v)//2}")
                return True
        return False
    wait(find, timeout)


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
    wait(lambda: "versionName=5.4.4" in shell(f"dumpsys package {PKG}"))
    print("Real system installer completed", sha, requests, flush=True)



def phase(label):
    # Only boolean observations of the disposable emulator, never raw UI or logs.
    xml = shell("uiautomator dump /sdcard/view.xml >/dev/null && cat /sdcard/view.xml || true")
    errors = shell("logcat -b crash -d -t 80")
    print(label, "app foreground", PKG in xml, "crash", PKG in errors,
          "WebView", "android.webkit.WebView" in xml,
          "upgrade offer", "现在更新" in xml, "installer", "packageinstaller" in xml,
          "settings", "检查 App 更新" in xml, "notification", "permissioncontroller" in xml,
          "loopback", "tcp:8797" in adb("reverse", "--list"), flush=True)


def legacy(path):
    # Published APK, original update code and real public GitHub assets.
    # Only the website is an isolated empty shell with a settings anchor.
    global PKG
    PKG = "xyz.haoduoyu.personal.livepwa.preview2"
    class Settings(BaseHTTPRequestHandler):
        def do_GET(self):
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=UTF-8")
            self.end_headers()
            self.wfile.write(b"""<meta name="haoduoyu-shell-version" content="fixture">
                <meta name="viewport" content="width=device-width">
                <body class="shell" data-user="fixture"><main id="main">
                <section><div id="offline-settings-entry"></div></section></main>
                <script>let timer = setInterval(() => {
                    let button = document.querySelector('[data-update]');
                    if (button) {
                        clearInterval(timer);
                        setTimeout(() => { fetch('/settings-clicked'); button.click(); }, 1500);
                    }
                }, 250)</script>""")
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", PORT), Settings).serve_forever, daemon=True).start()
    OUT.mkdir(parents=True, exist_ok=True)
    adb("reverse", "tcp:8797", "tcp:8797")
    shell("svc wifi enable")
    wait(lambda: re.search(r"Transports: WIFI[^\n]*VALIDATED", shell("dumpsys connectivity")))
    assert "Success" in adb("install", path)
    # Match the cold-start and picker fixtures. On the fresh Android 14
    # emulator the OS notification prompt can cover the old update dialog.
    assert shell("getprop ro.hardware") in {"ranchu", "goldfish"}
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    shell(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    launch()
    try:
        tap({"现在更新"}, 55)
    except AssertionError:
        phase("legacy: no prompt after page request")
        # Retry once by tapping the installed app's visible settings control.
        tap({"检查 app 更新"}, 20, PKG)
        tap({"现在更新"}, 60)
    shot("legacy-download")
    tap({"update", "install", "更新", "安装"}, 150)
    wait(lambda: "versionName=5.4.4" in shell(f"dumpsys package {PKG}"))
    print("Official 5.3.3 to 5.4.4 via legacy in-app download and Android installer passed")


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


def published_543(path, checksum):
    global PKG
    PKG = "xyz.haoduoyu.personal.livepwa.preview2"
    OUT.mkdir(parents=True, exist_ok=True)
    target = Path(checksum).read_text().strip()
    assert re.fullmatch("[0-9a-f]{64}", target)
    # 5.4.3 registers the update UI only during normal foreground startup.
    # Prove the emulator's private resolver is in effect BEFORE installing.
    assert shell("getprop ro.hardware") in {"ranchu", "goldfish"}
    shell("svc wifi enable")
    wait(lambda: re.search(r"Transports: WIFI[^\n]*VALIDATED", shell("dumpsys connectivity")))
    for host in ("hdy-update.test", "haoduoyu.xyz"):
        assert "(127.0.0.1)" in shell("ping -c 1 -W 2 " + host).splitlines()[0]
    assert "Success" in adb("install", path)
    original = installed("5.4.3", 50403, hashlib.sha256(Path(path).read_bytes()).hexdigest())
    # Reuse the isolated page from the picker test to check WebView storage.
    import file_chooser_walkthrough as fixture
    class Probe(fixture.Page):
        def do_GET(self):
            print("isolated settings page requested", not self.path.startswith("/favicon"), flush=True)
            super().do_GET()

        def do_POST(self):
            print("isolated page report", self.path == "/report", flush=True)
            super().do_POST()
    server = ThreadingHTTPServer(("127.0.0.1", PORT), Probe)
    threading.Thread(target=server.serve_forever, daemon=True).start()
    adb("reverse", "tcp:8797", "tcp:8797")

    def page_storage():
        mark = fixture.mark()
        launch()
        return wait(lambda: [e for e in fixture.since(mark) if e["event"] == "ready"])[0]["kept"]

    assert page_storage() is None
    shot("published-543-source")
    shell(f"am force-stop {PKG}")
    shell(f"am start -W -n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity "
          "--es xyz.haoduoyu.personal.SYNTHETIC_BACKEND off")
    # Only GitHub serves the update. The target APK on the runner is never installed by adb.
    tap({"安装"}, 300, PKG, ("有新版本 5.4.4", "校验通过，可以安装"))
    tap({"去打开"}, package=PKG)
    tap({"allow from this source"}, package="com.android.settings")
    wait(lambda: "REQUEST_INSTALL_PACKAGES: allow" in shell(f"appops get {PKG} REQUEST_INSTALL_PACKAGES"))
    shell("input keyevent BACK")
    tap({"update", "install", "更新", "安装"}, 90, "com.android.packageinstaller")
    wait(lambda: "versionName=5.4.4" in shell(f"dumpsys package {PKG}"))
    assert installed("5.4.4", 50404, target) == original
    # Wait for the installer and replacement broadcasts before a cold launch.
    time.sleep(4)
    shell(f"am force-stop {PKG}")
    adb("reverse", "tcp:8797", "tcp:8797")
    try:
        assert page_storage() == "first"
    except AssertionError:
        phase("updated: local page did not confirm storage")
        raise
    shot("published-544-target")
    print("Official 5.4.3 to 5.4.4 via in-app download and Android installer, same uid, first install and page storage")


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
    elif sys.argv[1] == "published-543":
        try:
            published_543(sys.argv[2], sys.argv[3])
        except Exception:
            shot("published-543-failure")
            raise
    elif sys.argv[1] == "legacy":
        legacy(sys.argv[2])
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

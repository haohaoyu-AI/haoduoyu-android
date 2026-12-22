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
BASE = "https://github.com/haohaoyu-AI/haoduoyu-android/releases/download/v5.3.8/"
NAME = "haoduoyu-android-5.3.8.apk"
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
            data = json.dumps({"tag_name": "v5.3.8", "assets": assets,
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


def tap(labels, timeout=35):
    def find():
        xml = shell("uiautomator dump /sdcard/view.xml >/dev/null && cat /sdcard/view.xml || true")
        if not xml.startswith("<"):
            return False
        for e in ET.fromstring(xml).iter():
            if e.get("text", "").lower() in labels and e.get("clickable") == "true":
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
    wait(lambda: "versionName=5.3.8" in shell(f"dumpsys package {PKG}"))
    print("Real system installer completed", sha, requests, flush=True)



def legacy(path):
    # Published APK, original update code and real public GitHub assets.
    # Only the website is an isolated empty shell with a settings anchor.
    global PKG
    PKG = "xyz.haoduoyu.personal.livepwa.preview2"
    source = Path(path).stem.removeprefix("haoduoyu-android-")
    assert source in ("5.3.3", "5.3.6")
    centers = []
    class Settings(BaseHTTPRequestHandler):
        def do_GET(self):
            match = re.fullmatch(r"/settings-ready/(\d+)/(\d+)", self.path)
            if match:
                centers.append(tuple(map(int,match.groups())))
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=UTF-8")
            self.end_headers()
            self.wfile.write(b"""<meta name="haoduoyu-shell-version" content="fixture">
                <meta name="viewport" content="width=device-width">
                <body class="shell" data-user="fixture"><main id="main">
                <section><div id="offline-settings-entry"></div></section></main>
                <script>new MutationObserver(() => {
                    if (document.querySelector('[data-update]') && !window.found) {
                      window.found = true;
                      requestAnimationFrame(() => {
                        const b = document.querySelector('[data-update]').getBoundingClientRect();
                        fetch('/settings-ready/'+Math.round((b.left+b.width/2)*devicePixelRatio)+'/'+Math.round((b.top+b.height/2)*devicePixelRatio));
                      });
                    }
                }).observe(document.body,{childList:true,subtree:true});</script>""")
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", PORT), Settings).serve_forever, daemon=True).start()
    OUT.mkdir(parents=True, exist_ok=True)
    adb("reverse", "tcp:8797", "tcp:8797")
    adb("install", path)
    shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    shell("svc power stayon true; wm dismiss-keyguard")
    identity = shell(f"pm list packages -U {PKG}")
    assert "uid:" in identity and "versionName=" + source in shell(f"dumpsys package {PKG}")
    shell(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
    # Test the real foreground path on an empty emulator. Keep the site
    # offline, and leave the official GitHub distribution endpoints intact.
    adb("root")
    adb("wait-for-device")
    shell("cat /system/etc/hosts > /data/local/tmp/test-hosts; "
          "echo >> /data/local/tmp/test-hosts; "
          "echo '127.0.0.1 haoduoyu.xyz' >> /data/local/tmp/test-hosts; "
          "chmod 644 /data/local/tmp/test-hosts; "
          "chcon u:object_r:system_file:s0 /data/local/tmp/test-hosts; "
          "mount -o bind /data/local/tmp/test-hosts /system/etc/hosts")
    assert "127.0.0.1 haoduoyu.xyz" in shell("cat /proc/1/root/system/etc/hosts")
    assert "127.0.0.1" in shell("ping -c 1 -W 2 haoduoyu.xyz | head -1")
    adb("reverse", "tcp:8797", "tcp:8797")
    shell("svc wifi enable")
    shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER "
          f"-n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity")
    print("Normal launcher with isolated website, waiting for foreground update", flush=True)
    try:
        if source == "5.3.3":
            tap({"现在更新"}, 50)
        else:
            tap({"安装"}, 150)
    except AssertionError:
        print(shell("dumpsys jobscheduler | grep -F " + PKG + " | tail -8"))
        print(subprocess.getoutput("curl -sD - -o /dev/null https://api.github.com/repos/haohaoyu-AI/haoduoyu-android/releases/latest | grep -iE '^HTTP/|^x-ratelimit-(remaining|reset|limit)|^retry-after'"))
        print(shell("logcat -d -s HaoduoyuPwa:I AndroidRuntime:E | tail -12"))
        print(shell("dumpsys activity activities | grep topResumedActivity | head -2"))
        print(shell("uiautomator dump /sdcard/settings.xml >/dev/null && grep -o 'text=\"[^\"]*\"' /sdcard/settings.xml | head -24"))
        raise
    shot("legacy-download")
    tap({"update", "install", "更新", "安装"}, 150)
    wait(lambda: "versionName=5.3.8" in shell(f"dumpsys package {PKG}"))
    assert identity == shell(f"pm list packages -U {PKG}")
    installed = shell(f"pm path {PKG}").removeprefix("package:")
    assert shell("sha256sum " + installed).split()[0] == "62693a00b2b57620d8501d9f65c3b71bbe9a0c989c8ed46499826c1692a95b40"
    print("Official 5.3.8 SHA-256 and UID verified after installation", flush=True)
    # The package manager can expose the new version before replacement
    # broadcasts finish. Wait for a completed installation before cold launch.
    # Android publishes versionName while the package can still be frozen.
    # Require the system to deliver this installation's completion callback.
    def replaced():
        # AppUpdate$Result also handles the earlier request for user approval.
        # Only a replacement broadcast or a bound process after installPackageLI
        # proves the replacement can launch. Do not use the approval broadcast.
        events = shell("logcat -d -b events | grep -F " + PKG + " | grep -E 'am_kill|am_proc_bound' || true")
        _, stopped, after = events.rpartition("installPackageLI")
        if stopped and "am_proc_bound" in after:
            return True
        return "PACKAGE_REPLACED" in shell("dumpsys activity broadcasts | grep -F " + PKG + " | grep PACKAGE_REPLACED || true")
    try:
        wait(replaced, 30)
    finally:
        print(shell("logcat -d -b events | grep am_proc_start | grep livepwa | tail -4"))
        print(shell("dumpsys activity broadcasts | grep livepwa | grep -E 'AppUpdate|PACKAGE_REPLACED' | head -6"))
    print("System replacement broadcast observed", flush=True)
    # Relaunch from Home, not from the still-closing system installation task.
    shell("input keyevent KEYCODE_HOME")
    wait(lambda: "com.android.launcher3" in shell("dumpsys activity activities | grep topResumedActivity || true"))
    shell("am wait-for-broadcast-idle")
    shell(f"am force-stop {PKG}")
    adb("logcat", "-c")
    started = shell(f"am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity "
                    f"--es xyz.haoduoyu.personal.SYNTHETIC_BACKEND {ROOT}")
    print("Relaunch", started, flush=True)
    assert "Status: ok" in started
    def resumed():
        activity = shell("dumpsys activity activities")
        return any(PKG + "/xyz.haoduoyu.personal.pwa.PwaShellActivity" in line and
                   ("topResumedActivity" in line or "mResumedActivity" in line or "ResumedActivity:" in line)
                   for line in activity.splitlines())
    try:
        wait(resumed, 35)
        wait(lambda: "page ready" in shell("logcat -d -s HaoduoyuPwa:I"))
    finally:
        print(shell("dumpsys activity activities | grep -E 'Resumed|topResumed|mFocusedApp|PwaShellActivity' | head -12"))
        print(shell("logcat -d -s HaoduoyuPwa:I AndroidRuntime:E | tail -12"))
        print(shell("logcat -d -b events | grep -E 'am_proc|am_kill|wm_finish|wm_destroy|wm_create|wm_resume' | grep -E 'livepwa|PwaShellActivity' | tail -20"))
        print(shell("logcat -d -s ActivityTaskManager:I ActivityManager:I | grep livepwa | tail -20"))
    print("Same UID, installed SHA-256 and relaunch verified")
    print(f"Official {source} to 5.3.8 via legacy in-app download and Android installer passed")


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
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

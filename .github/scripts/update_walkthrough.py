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
BASE = "https://github.com/haohaoyu-AI/haoduoyu-android/releases/download/v5.3.6/"
NAME = "haoduoyu-android-5.3.6.apk"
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
    # Hold the verification label long enough for a screenshot on a fast emulator.
    change("UpdateWorker", "publish(p.edit(), VERIFY);", "publish(p.edit(), VERIFY); SystemClock.sleep(3000);")


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path.endswith("/latest"):
            assets = [{"name": n, "browser_download_url": BASE + n, "size": len(apk)}
                      for n in (NAME, "SHA256SUMS.txt")]
            data = json.dumps({"tag_name": "v5.3.6", "assets": assets,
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


def tap(labels):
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
    wait(find, 35)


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
    progress = state("正在下载")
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
    tap({"安装"})
    tap({"update", "install", "更新", "安装"})
    wait(lambda: "versionName=5.3.6" in shell(f"dumpsys package {PKG}"))
    print("Real system installer completed", sha, requests, flush=True)


if __name__ == "__main__":
    if sys.argv[1] == "prepare":
        prepare()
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

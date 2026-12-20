"""Stock signed APK on a disposable AVD, HTTPS tunnels without TLS termination."""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import hashlib
import os
from pathlib import Path
import re
import select
import socket
import threading
import time
import xml.etree.ElementTree as ET
from update_walkthrough import adb, shell, tap, wait

PKG = "xyz.haoduoyu.personal.livepwa.preview2"
PORT = 8798
ALLOWED = {"api.github.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com"}
seen = set()
denied = set()
phase = os.environ["TEST_PHASE"]
assert phase in ("preflight", "v5.3.6")


class Tunnel(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_CONNECT(self):
        host, _, port = self.path.rpartition(":")
        if port != "443" or host not in ALLOWED:
            denied.add(host)
            self.send_error(403)
            return
        if phase == "preflight" and host != "api.github.com":
            self.send_error(403)
            return
        with socket.create_connection((host, 443), timeout=25) as remote:
            seen.add(host)
            self.send_response_only(200)
            self.end_headers()
            peers = [self.connection, remote]
            while True:
                ready, _, _ = select.select(peers, [], [], 60)
                if not ready:
                    return
                for source in ready:
                    data = source.recv(65536)
                    if not data:
                        return
                    (remote if source is self.connection else self.connection).sendall(data)


def package_id():
    return re.search(r"uid:(\d+)", shell("pm list packages -U " + PKG))[1]


def installed(version):
    path = shell("pm path " + PKG).removeprefix("package:")
    digest = hashlib.sha256(Path(f"{version}/haoduoyu-android-{version}.apk").read_bytes()).hexdigest()
    assert shell("sha256sum " + path).split()[0] == digest
    assert f"versionName={version}" in shell("dumpsys package " + PKG)
    print("Verified installed", version, digest, flush=True)


def launch():
    shell(f"am start -W -n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity")


def pref(name):
    xml = shell(f"cat /data/user/0/{PKG}/shared_prefs/{name}.xml 2>/dev/null || true")
    return {e.get("name"): e.get("value", e.text) for e in ET.fromstring(xml)} if xml else {}


def draft_field():
    xml = shell("uiautomator dump /sdcard/update-view.xml >/dev/null && cat /sdcard/update-view.xml || true")
    if xml.startswith("<"):
        for e in ET.fromstring(xml).iter():
            if e.get("content-desc") == "断网待办草稿":
                return e.attrib


adb("root")
adb("wait-for-device")
assert shell("id -u") == "0"
server = ThreadingHTTPServer(("127.0.0.1", PORT), Tunnel)
threading.Thread(target=server.serve_forever, daemon=True).start()
adb("reverse", f"tcp:{PORT}", f"tcp:{PORT}")
# All application UIDs, including isolated WebView renderers, are limited to
# loopback before installing the APK. Only the allowlisted tunnel forwards TLS.
for tool in ("iptables", "ip6tables"):
    rule = "! -o lo -m owner --uid-owner 10000-199999 -j REJECT"
    shell(f"{tool} -I OUTPUT 1 {rule} && {tool} -C OUTPUT {rule}")
shell(f"settings put global http_proxy 127.0.0.1:{PORT}")
assert shell("settings get global http_proxy") == f"127.0.0.1:{PORT}"
# Android toybox nc can exit at stdin EOF before the proxy response.
probe = shell(f"(printf 'CONNECT haoduoyu.xyz:443 HTTP/1.0\\r\\n\\r\\n'; sleep 2) | nc -w 5 127.0.0.1 {PORT} || true")
assert probe.startswith("HTTP/1.0 403") and "haoduoyu.xyz" in denied, (probe[:16], "haoduoyu.xyz" in denied)
denied.clear()
print("IPv4/IPv6 app egress blocked, production CONNECT rejected, no TLS interception", flush=True)
shell("settings put global captive_portal_mode 0; svc data disable; svc wifi disable")
adb("install", "5.3.5/haoduoyu-android-5.3.5.apk")
uid = package_id()
assert 10000 <= int(uid) <= 199999
installed("5.3.5")
shell(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
shell(f"appops set {PKG} REQUEST_INSTALL_PACKAGES allow")
launch()
field = wait(draft_field, 45)
x,y,u,v = map(int,re.findall(r"\d+",field["bounds"]))
shell(f"input tap {(x+u)//2} {(y+v)//2}; input text synthetic535")
draft = wait(lambda: pref("first-offline-draft").get("text") == "synthetic535" and pref("first-offline-draft"))
assert draft["id"]
shell(f"am force-stop {PKG}")
shell("svc wifi enable")
wait(lambda: "TRANSPORT_WIFI" in shell("dumpsys connectivity") or "Transports: WIFI" in shell("dumpsys connectivity"))
started = time.monotonic()
launch()
try:
    wait(lambda: "api.github.com" in seen and int(pref("app-update").get("checked",0)) > 0, 80)
finally:
    print("GitHub TLS destinations", sorted(seen), "site refused", "haoduoyu.xyz" in denied, flush=True)
assert pref("first-offline-draft") == draft
print("Official foreground check completed, UID and offline draft retained", flush=True)
if phase == "v5.3.6":
    wait(lambda: pref("app-update").get("version") == "5.3.6")
    wait(lambda: pref("app-update").get("state") == "校验通过，可以安装", 240)
    expected = hashlib.sha256(Path("5.3.6/haoduoyu-android-5.3.6.apk").read_bytes()).hexdigest()
    assert pref("app-update")["sha"] == expected
    print("Verified download ready after foreground seconds", round(time.monotonic()-started,2), flush=True)
    assert "github.com" in seen
    tap({"安装"})
    print("Tapped app installation prompt after foreground seconds", round(time.monotonic()-started,2), flush=True)
    tap({"update", "install", "更新", "安装"}, 150)
    wait(lambda: "versionName=5.3.6" in shell("dumpsys package " + PKG))
    installed("5.3.6")
    assert package_id() == uid
    assert pref("first-offline-draft") == draft
    print("Installed APK has same UID and original offline draft on disk", flush=True)
    # Recreate the same offline launch as the baseline. A connected network
    # with a refused proxy request is not Android's offline state.
    shell(f"am force-stop {PKG}")
    shell("cmd connectivity airplane-mode enable; svc wifi disable; svc data disable")
    wait(lambda: "Active default network: none" in shell("dumpsys connectivity") or
         "Active default network: null" in shell("dumpsys connectivity"), 30)
    launch()
    assert wait(draft_field,45)["text"] == "synthetic535"
    assert pref("first-offline-draft") == draft
    print("Official in-app update, Android installer, restart, UID and draft verified")

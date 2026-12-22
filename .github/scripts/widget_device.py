"""Tap the actual launcher RemoteViews and check the fixture and notification shade."""
import base64
import hashlib
import json
import os
import xml.etree.ElementTree as ET
import re
import subprocess
import sys
import time
from pathlib import Path
from datetime import datetime
from zoneinfo import ZoneInfo
from urllib.request import Request, urlopen
from uuid import uuid4

import pwa_parity as phone


OUT = Path("validation/live-widget")
phone.OUT = OUT


probe_runner = None


def live_nodes(save_as=None):
    # Chronometer invalidates the launcher every second. uiautomator dump
    # requires a full idle interval and times out without returning any tree.
    if not probe_runner:
        return phone.ui_nodes(save_as=save_as)
    nodes = shade_nodes(probe_runner)
    if save_as:
        # Rebinding the instrumentation during a notification replacement can
        # transiently yield no active root. Never accept an empty capture.
        deadline = time.monotonic() + 25
        while not nodes and time.monotonic() < deadline:
            nodes = shade_nodes(probe_runner)
        assert nodes, f"no accessibility root for {save_as}"
        ET.ElementTree(nodes[0]).write(OUT / (save_as + ".xml"), encoding="utf-8")
    return [node for node in nodes if node.get("visible") == "true"]


def screenshot(name):
    # The live waveform changes faster than UIAutomator's idle interval.
    image = subprocess.check_output(["adb", "exec-out", "screencap", "-p"])
    assert image.startswith(b"\x89PNG")
    (OUT / (name + ".png")).write_bytes(image)


def snap(name):
    screenshot(name)
    return live_nodes(save_as=name)


def wait_node(matches):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        for node in live_nodes():
            if matches(node):
                return node
    raise AssertionError("Expected control missing on emulator")


def click(node):
    l, t, r, b = phone.bounds(node)
    phone.tap((l + r) // 2, (t + b) // 2)


def launcher(locked=False):
    # The launcher and the shade can show identical text during HOME/collapse.
    view = "live_locked" if locked else "live_heading"
    text = "请回 App 登录后查看" if locked else "今日待办 · 4"
    return wait_node(lambda n: n.get("package") == phone.PKG and n.get("clickable") == "true"
                     and n.get("resource-id") == phone.PKG + ":id/" + view
                     and (text in n.get("text", "") if locked else text == n.get("text")))


def open_daily(node, label):
    click(node)
    # The WebView keeps its DOM when the activity is stopped.
    phone.wait_value(lambda: phone.dom("document.visibilityState === 'visible' && !!document.querySelector('#todo-form')"),
                     True, label)


def has_notice(number):
    return f"|{phone.PKG}|{number}|" in phone.sh("cmd notification list")


def surface_prefs():
    # Never save the preferences or log account identifiers.
    path = f"/data/user/0/{phone.PKG}/shared_prefs/today-surfaces.xml"
    for _ in range(3):
        try:
            return ET.fromstring(phone.sh("cat " + path, check=False))
        except ET.ParseError:
            # SharedPreferences can be replacing the file as the worker writes.
            continue
    raise AssertionError("Cannot read launcher preferences")


def verify_focus(owner, expected):
    with urlopen(phone.HOST + "/api/v1/focus/current") as response:
        session = json.load(response)["data"]["session"]
    assert session and expected.items() <= session.items(), "fixture focus is not running for this todo"

    def synced():
        prefs = surface_prefs()
        if (prefs.findtext("./string[@name='site-owner']") != owner
                or prefs.find("./boolean[@name='site-signed-out']").get("value") != "false"):
            return "wrong owner or locked"
        current = json.loads(prefs.findtext("./string[@name='focus']", "{}")).get("session")
        if not current or not expected.items() <= current.items():
            return "missing or stale native focus"
        return "posted" if has_notice(7914) else "native focus not posted"

    phone.wait_value(synced, "posted", "protected focus sync")


def shade_nodes(runner):
    probe = "xyz.haoduoyu.personal.live.NotificationShadeProbe"
    raw = phone.sh(f"am instrument -w -e class {probe} {runner}")
    match = re.search(r"INSTRUMENTATION_STATUS: shade=(\S+)", raw)
    if not match:
        return []

    def node(item):
        children = item.pop("children")
        element = ET.Element("node", item)
        element.extend(node(child) for child in children)
        return element

    return list(node(json.loads(base64.b64decode(match[1]))).iter("node"))


def notification_action(runner, title, action, screenshot=None, before_click=None):
    row_id = "com.android.systemui:id/expandableNotificationRow"

    def contents(row):
        # A group summary must never pair one child's title with another child's action.
        for child in row:
            if child.get("resource-id") != row_id:
                if child.get("visible") == "true":
                    yield child
                yield from contents(child)

    deadline = time.monotonic() + 45
    rows = []
    while time.monotonic() < deadline:
        nodes = shade_nodes(runner)
        rows = [n for n in nodes if n.get("resource-id") == row_id]
        if not rows:
            # HOME can win the transition and close the shade after the first request.
            phone.sh("cmd statusbar expand-notifications")
            continue
        # Android can collapse both the app's notification group and its individual child.
        # Search inside the smallest row containing this title before considering its parent.
        for row in reversed(rows):
            children = list(contents(row))
            matched = any(n.get("resource-id") == "android:id/title" and n.get("text") == title for n in children)
            control = next((n for n in children if n.get("resource-id") == "android:id/action0"
                            and n.get("text") == action), None)
            if matched and control is not None:
                if screenshot:
                    (OUT / (screenshot + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
                    ET.ElementTree(nodes[0]).write(OUT / (screenshot + ".xml"), encoding="utf-8")
                if before_click:
                    before_click()
                click(control)
                return
            if not matched and not any(n.get("resource-id") == "android:id/app_name_text"
                                       and n.get("text") == "好多鱼·新版" for n in children):
                continue
            expand = next((n for n in children if n.get("resource-id") == "android:id/expand_button"
                           and n.get("content-desc") == "展开"), None)
            if expand is not None:
                click(expand)
                break
    raise AssertionError(f"Notification action missing: {title}, {action}, SystemUI rows={len(rows)}, "
                         f"focus posted={has_notice(7914)}")


def assert_locked_shade(name):
    phone.wait_value(lambda: has_notice(7914), False, "focus notification removed")
    assert has_notice(7913), "locked today notification missing"
    phone.sh("cmd statusbar expand-notifications")
    def locked(n):
        return n.get("package") == "com.android.systemui" and "请回 App 登录后查看" in n.get("text","")
    wait_node(locked)
    nodes = snap(name)
    assert any(locked(n) for n in nodes), "lost locked SystemUI notification"
    visible = " ".join(phone.node_labels(nodes))
    for stale in ("widget-tag-test", "合成过期专注", "模拟器新增待办", "回复编辑", "＋待办", "＋", "开始专注"):
        assert stale not in visible, (name, stale)
    phone.sh("cmd statusbar collapse")
    launcher(locked=True)


def disconnect_device():
    # adb reverse --remove prevents new connections but a pooled HTTP socket
    # can still complete fresh requests on the runner after airplane mode.
    phone.set_network(False)
    with urlopen(Request(phone.HOST + "/__disconnect", method="POST")) as response:
        assert response.status == 204


WEB_215 = "1c56bd469fc9cb5c9d23e379ca1773ea492e1de8b47e00988d82e72b32181f6d"
APP_215 = "0c65ac39fdd35396b8aca769cd0c89a95fe21df6bf6d88ca3490616ccadfefa8"


def verify_215_assets(stage):
    assert phone.dom("document.querySelector('meta[name=haoduoyu-web-build]').content") == "215"
    assert phone.dom("document.querySelector('meta[name=haoduoyu-shell-version]').content") == WEB_215
    with urlopen(phone.HOST + "/sw.js") as response:
        config = json.loads(response.read().decode().split("HAODUOYU_SHELL_START */")[1].split("/* HAODUOYU_SHELL_END")[0])
    expected = {item["url"]:item["sha256"] for item in config["assets"]}
    assert config["version"] == WEB_215 and expected["/app.js"] == APP_215 and len(expected) == 15
    actual = phone.dom("""(async config => {
        const cache = await caches.open('haoduoyu-shell-v1-' + config.version);
        return Object.fromEntries(await Promise.all(config.assets.map(async ({url}) => {
            const response = await cache.match(location.origin + url);
            const hash = await crypto.subtle.digest('SHA-256', await response.arrayBuffer());
            return [url,Array.from(new Uint8Array(hash),b=>b.toString(16).padStart(2,'0')).join('')];
        })));
    })(""" + json.dumps(config) + ")")
    assert actual == expected
    phone.report.setdefault("verified_215_assets", {})[stage] = actual
    phone.save_report()


def upgrade_shell(previous_apk, apk):
    def version():
        with urlopen(phone.HOST + "/sw.js") as response:
            return re.search(r'"version":"([a-f0-9]{64})"', response.read().decode()).group(1)
    def active():
        return phone.dom("""caches.match('/__haoduoyu_sw_internal__/active')
            .then(r=>r?.json()).then(data=>data?.version)""")
    phone.set_network(True)
    def installed_digest(apk_path):
        remote = phone.sh(f"pm path {phone.PKG}").strip().removeprefix("package:")
        assert re.fullmatch(r"/data/app/[a-zA-Z0-9_.~=/+-]+/base.apk",remote)
        with open(apk_path,"rb") as apk:
            digest = hashlib.file_digest(apk, "sha256").hexdigest()
        assert phone.sh("sha256sum " + remote).split()[0] == digest
        return digest
    phone.adb("install", previous_apk, timeout=240)
    source_hash = installed_digest(previous_apk)
    with urlopen(Request(phone.HOST + "/__widget_login", method="POST")) as response:
        assert response.status == 204
    build = "document.querySelector('meta[name=haoduoyu-web-build]')?.content"
    old = version()
    phone.launch("prior web shell", extra=phone.HOST)
    phone.wait_for_worker()
    phone.wait_value(active, old, "previous web shell ready")
    assert phone.dom(build) == "211" and phone.dom("HaoduoyuApp.version") == "5.3.5"
    assert phone.dom("!HaoduoyuApp.nativeTextOnly")
    phone.wait_value(lambda: phone.dom("!!document.querySelector('.mobile-nav-item[data-nav=diary]')"), True, "211 signed in")
    phone.wait_value(lambda: phone.dom("""(() => {
      const saved = JSON.parse(localStorage.getItem('haoduoyu.session.v1'));
      return !!(saved?.me?.login && saved.diaryPage && Array.isArray(saved.accounts) &&
        document.querySelector('#todo-items')?.innerText.includes('整理本周选题清单'));
    })()"""), True, "211 account and todo data synchronized")
    owner = phone.dom("window.__recordingOwner()")
    assert re.fullmatch("[0-9a-f]{64}", owner)
    uid = phone.sh("cmd package list packages -U " + phone.PKG).strip()
    assert "uid:" in uid
    phone.sh(f"pm grant {phone.PKG} android.permission.RECORD_AUDIO")
    phone.adb("emu","avd","hostmicon",check=False)
    # The released 5.3.5 stops on the second tap of the central button.
    assert phone.tap_web(".nav-record")
    phone.wait_value(lambda: phone.dom("document.querySelector('.nav-record.is-recording .nav-label')?.textContent >= '00:03'"),
                     True, "released APK recorded an original")
    assert phone.tap_web(".nav-record")
    phone.wait_value(lambda: bool(phone.visible_box("#phone-choice [data-phone=kind][data-mode=long]")), True, "211 recording awaits classification")
    folder = f"/data/user/0/{phone.PKG}/no_backup/lectures"
    original = json.loads(phone.sh(f"cat {folder}/*/state.json"))
    assert original["ended"] and original["mode"] == "pick" and len(original["files"]) == 1
    original_id = original["id"]
    assert re.fullmatch("[0-9a-f-]{36}",original_id)
    audio = f"{folder}/{original_id}/1.m4a"
    assert phone.sh("sha256sum " + audio).split()[0] == original["files"][0]["sha"]
    screenshot("211-before-upgrade")
    phone.sh(f"am force-stop {phone.PKG}")
    disconnect_device()
    assert "Success" in phone.adb("install", "-r", apk, timeout=240)
    target_hash = installed_digest(apk)
    assert source_hash != target_hash
    assert phone.sh("cmd package list packages -U " + phone.PKG).strip() == uid
    phone.launch("upgraded APK offline with website 211", extra=phone.HOST)
    assert not phone.report["failures"]
    assert phone.dom(build) == "211" and phone.dom("HaoduoyuApp.version") == "5.3.9"
    assert phone.dom("HaoduoyuApp.nativeTextOnly && Array.isArray(window.__haoduoyuTextPending)")
    todo = "Array.from(document.querySelectorAll('#todo-items .daily-todo-text'), n=>n.textContent).includes('整理本周选题清单')"
    phone.wait_value(lambda: phone.dom(todo), True, "211 persisted todo offline after replacement")
    # The cached DOM can be visible before WebView reports the offline network
    # state. Still require all three conditions together after package replacement.
    phone.wait_value(lambda: active() == old and phone.dom("!navigator.onLine && !!navigator.serviceWorker.controller"),
                     True, "211 service worker still controls the offline upgrade")
    assert phone.dom("window.__recordingOwner()") == owner
    screenshot("211-after-apk-offline")
    phone.set_network(True)
    phone.wait_value(lambda: phone.dom("navigator.onLine && !!document.querySelector('.mobile-nav-item[data-nav=diary]')"),
                     True, "211 session verified after reconnect")
    with urlopen(Request(phone.HOST + "/__upgrade_shell", method="POST")) as response:
        assert response.status == 204
    new = version()
    assert old != new
    phone.dom("navigator.serviceWorker.getRegistration().then(r=>r.update()).then(()=>true)")
    phone.wait_value(active, new, "candidate shell activated")
    phone.sh(f"am force-stop {phone.PKG}")
    disconnect_device()
    phone.launch("candidate shell offline restart")
    assert not phone.report["failures"]
    assert active() == new and phone.dom(build) == "215" and phone.dom("window.__recordingOwner()") == owner
    phone.wait_value(lambda: phone.dom("!!navigator.serviceWorker.controller && !navigator.onLine && !!document.querySelector('.nav-record')"),
                     True, "upgraded cached page opened offline")
    with urlopen(phone.HOST + "/app.js") as response:
        digest = hashlib.sha256(response.read()).hexdigest()
    assert phone.dom("""fetch('/app.js').then(r=>r.arrayBuffer()).then(b=>crypto.subtle.digest('SHA-256',b))
        .then(b=>Array.from(new Uint8Array(b),x=>x.toString(16).padStart(2,'0')).join(''))""") == digest
    phone.wait_value(lambda: phone.dom(todo), True, "211 todo retained immediately after 215 activation")
    verify_215_assets("immediate_offline")
    screenshot("upgraded-offline")
    phone.report["upgrade_immediate"] = {"from":old, "to":new, "installed_sha256":[source_hash,target_hash],
        "same_uid":True, "offline_app_sha256":digest, "offline_todo":True}
    phone.save_report()
    cutoff = len(phone.fixture_calls())
    phone.set_network(True)
    phone.wait_value(lambda: phone.dom("navigator.onLine && !!document.querySelector('.mobile-nav-item[data-nav=diary]')"),
                     True, "215 session verified after reconnect")
    assert phone.dom("window.__recordingOwner()") == owner
    screenshot("215-reconnected")
    def synced():
        calls = phone.fixture_calls()[cutoff:]
        return all(any(c["method"] == "GET" and c["status"] == 200 and c["path"].split("?")[0] == path
                       for c in calls) for path in ("/api/v1/auth/me","/api/v1/todos"))
    phone.wait_value(synced, True, "215 authenticated and synchronized after reconnect")
    phone.wait_value(lambda: phone.dom(todo), True, "215 online todo")
    phone.sh(f"am force-stop {phone.PKG}")
    disconnect_device()
    phone.launch("215 cached restart after full synchronization", extra=phone.HOST)
    assert not phone.report["failures"]
    assert active() == new and phone.dom(build) == "215" and phone.dom("window.__recordingOwner()") == owner
    assert phone.dom("!navigator.onLine && !!navigator.serviceWorker.controller")
    phone.wait_value(lambda: phone.dom(todo), True, "215 synchronized todo available offline")
    verify_215_assets("synced_offline")
    screenshot("215-synced-offline")
    phone.wait_value(lambda: bool(phone.visible_box("[data-phone=listen]")), True, "211 recording restored on 215")
    assert phone.tap_web("[data-phone=listen]")
    phone.wait_value(lambda: "audio pending playback 1" in phone.adb("logcat","-d","-s","HaoduoyuPwa:I"),
                     True, "released original played offline")
    screenshot("215-upgraded-original")
    phone.sh("input keyevent KEYCODE_BACK")
    assert phone.tap_web("[data-phone=later]")
    after = json.loads(phone.sh(f"cat {folder}/{original_id}/state.json"))
    assert after["mode"] == "pick" and after["files"] == original["files"]
    assert phone.sh("sha256sum " + audio).split()[0] == original["files"][0]["sha"]
    assert not any(c["method"] != "GET" and "/recordings" in c["path"] for c in phone.fixture_calls())
    phone.set_network(True)
    # A synthetic 211 browser draft with the actual old IndexedDB shape.
    # The Android original remains separate in no_backup; never expose it to the page.
    legacy = str(uuid4())
    assert phone.dom("""(id => new Promise((resolve,reject) => {
      const open = indexedDB.open('haoduoyu-recording-outbox',1);
      open.onupgradeneeded = () => open.result.createObjectStore('pending',{keyPath:'id'});
      open.onerror = () => reject(open.error);
      open.onsuccess = () => {
        const db = open.result, tx = db.transaction('pending','readwrite');
        tx.objectStore('pending').put({id:id+':1', recordingId:id, seq:1, mode:'pick', pick:'ask',
          owner:JSON.stringify(['login',window.__recordingOwner()]), localOnly:true,
          title:'合成旧网页待归类',startMs:0,durationMs:3000,startedAt:Date.now(),blob:new Blob(['synthetic'])});
        tx.objectStore('pending').put({id:id+':finish',recordingId:id,finish:true,localOnly:false,
          owner:JSON.stringify(['login',window.__recordingOwner()])});
        tx.oncomplete = () => {
          db.close();
          window.refusedGuards = [];
          const original = IDBObjectStore.prototype.put;
          IDBObjectStore.prototype.put = function(row,...args) {
            if (this.name === 'pending' && row.recordingId === id) {
              refusedGuards.push(!!row.guard212);
              this.transaction.abort();
              return;
            }
            return original.call(this,row,...args);
          };
          window.restoreGuards = () => { IDBObjectStore.prototype.put = original; };
          resolve(true);
        };
        tx.onabort = () => reject(tx.error);
      };
    }))(""" + json.dumps(legacy) + ")")
    phone.dom("window.dispatchEvent(new Event('online'))")
    phone.wait_value(lambda: phone.dom("document.querySelector('#rl-held-notice')?.innerText.includes('自动上传')"),
                     True, "211 unsafe close alert")
    assert phone.dom("refusedGuards.includes(true) && refusedGuards.includes(false)")
    assert phone.tap_web(".nav-record")
    phone.wait_value(lambda: phone.dom("""(() => {
      const notice = document.querySelector('#rl-held-notice'), collapse = document.querySelector('[data-phone=collapse]');
      if (!notice || !collapse) return false;
      const box = notice.getBoundingClientRect();
      return box.height > 0 && box.bottom < collapse.getBoundingClientRect().top &&
        notice.contains(document.elementFromPoint(box.left+box.width/2, box.top+box.height/2));
    })()"""), True, "warning visible above full-screen recorder")
    screenshot("215-legacy-warning")
    assert phone.tap_web("[data-phone=collapse]")
    phone.dom("restoreGuards(); window.dispatchEvent(new Event('online'))")
    phone.wait_value(lambda: phone.dom("!document.querySelector('#rl-held-notice')"),True,"guard saved after space returned")
    assert phone.tap_web(".mobile-nav-item.library-link")
    phone.wait_value(lambda: phone.dom(f"""!!document.querySelector('.rl-item[data-id="{legacy}"]')"""),
                     True, "215 library shows old web queue")
    phone.wait_value(lambda: phone.dom(f"""!!document.querySelector('#phone-uploads [data-id="{original_id}"]')"""),
                     True, "215 library also shows the native unclassified recording")
    screenshot("215-both-queues")
    assert phone.dom("""(id => Promise.all(['haoduoyu-recording-outbox','haoduoyu-recording-outbox-212'].map(
      name=>new Promise((resolve,reject)=>{
        const open=indexedDB.open(name);
        open.onsuccess=()=>{
          const db=open.result, req=db.transaction('pending').objectStore('pending').get(id+':1');
          req.onsuccess=()=>{ db.close();resolve(req.result?.blob?.size || 0); };
          req.onerror=()=>reject(req.error);
        };
        open.onerror=()=>reject(open.error);
      }))))(""" + json.dumps(legacy) + ")") == [9,0]
    assert not any(c["method"] != "GET" and "/recordings" in c["path"] for c in phone.fixture_calls())
    assert phone.tap_web(".nav-record")
    assert phone.tap_web("[data-phone=finish]")
    assert phone.tap_web("[data-phone=later]")
    phone.wait_value(lambda: has_notice(528), False, "new recording stopped without upload")
    assert not any(c["method"] != "GET" and "/recordings" in c["path"] for c in phone.fixture_calls())
    phone.report["legacy_browser_queue"] = {"synthetic_211_row":True, "visible":True,"copied":False,
        "full_and_compact_guard_refused":True, "alert_above_recorder":True, "recovered_after_space":True}
    phone.report["released_pending"] = {"unchanged":True,"played_offline":True,"uploaded":False}
    phone.report["web_cache"] = {"from":old, "to":new, "offline_app_sha256":digest,
        "web":[os.environ["OLD_WEB_COMMIT"],os.environ["WEB_COMMIT"]], "apk":["5.3.5 release","5.3.9 candidate"],
        "same_uid":True, "same_owner":True, "offline_versions":[211,215]}
    phone.save_report()



def fresh_install(apk, debug_apk, tests):
    phone.set_network(True)
    # Restore the candidate fixture even if the upgrade assertions failed
    # before switching versions. The upgrade failure is still fatal.
    with urlopen(Request(phone.HOST + "/__upgrade_shell", method="POST")) as response:
        assert response.status == 204
    phone.sh(f"am force-stop {phone.PKG}")
    # Only this throwaway emulator's synthetic upgrade sequence is complete.
    # Run the original fresh-install assertions with no previous APK data.
    if phone.sh(f"pm path {phone.PKG}", check=False).strip().startswith("package:"):
        assert "Success" in phone.adb("uninstall", phone.PKG)
    with urlopen(Request(phone.HOST + "/__widget_public", method="POST")) as response:
        assert response.status == 204
    widget_checks(apk, debug_apk, tests)


def trial_focus(reopen, expired_id):
    # No substitutions for page controls, handlers, native replies or Android storage.
    reopen()
    def tap(selector):
        # Opening the panel fetches summary and current in parallel. Both
        # replace the controls. Wait for one stable target, then tap once.
        target = json.dumps(selector)
        def stable():
            return phone.dom("""(selector => {
              const node = document.querySelector(selector);
              if (!node || node.disabled || !node.getClientRects().length) return false;
              const box = node.getBoundingClientRect(), now = performance.now();
              const last = window.focusTarget;
              if (last?.node !== node || last.x !== box.x || last.y !== box.y) {
                window.focusTarget = {node, x:box.x, y:box.y, at:now};
                return false;
              }
              return now - last.at >= 500;
            })(""" + target + ")")
        phone.wait_value(stable, True, "stable focus control " + selector)
        assert phone.tap_web(selector), selector
    def session():
        with urlopen(phone.HOST + "/api/v1/focus/current") as response:
            return json.load(response)["data"]["session"]
    def local_status():
        current = json.loads(surface_prefs().findtext("./string[@name='focus']", "{}")).get("session")
        return (current["id"], current["status"], current["version"]) if current else None
    # Expiry deliberately left a queued pause. The same account must have
    # applied it once to that exact session. Finish it before testing a new one.
    restored = session()
    assert restored["id"] == expired_id and restored["status"] == "paused"
    assert sum(c["path"] == f"/api/v1/focus/sessions/{expired_id}/pause" and c["status"] == 200
               for c in phone.fixture_calls()) == 1
    phone.wait_value(lambda: phone.dom("!!document.querySelector('.mobile-bar .focus-chip.is-paused')"),
                     True, "same owner recovered queued pause")
    tap(".mobile-bar [data-action=focus-open]")
    tap("#focus-panel [data-action=focus-finish]")
    phone.wait_value(session, None, "finished previous expiry scenario")
    phone.wait_value(lambda: has_notice(7914), False, "previous session cleared")
    phone.report["recovered_pause"] = {"same_id":True,"applied_once":True}
    phone.save_report()
    tap("#focus-panel [data-action=focus-start]")
    phone.wait_value(lambda: bool(session()), True, "page started focus")
    active = session()
    assert active["id"] != expired_id and active["status"] == "running"
    phone.wait_value(local_status, (active["id"], "running", active["version"]), "page to native")
    phone.wait_value(lambda: has_notice(7914), True, "page focus in notification")
    screenshot("trial-focus")
    phone.dom("window.beforeWidgetNavigation = true")
    phone.sh("input keyevent KEYCODE_HOME")
    click(wait_node(lambda n: n.get("resource-id","").endswith(":id/live_control") and n.get("text") == "暂停"))
    phone.wait_value(lambda: (session() or {}).get("status"), "paused", "widget paused web session")
    paused = session()
    assert paused["id"] == active["id"] and paused["version"] > active["version"]
    click(launcher())
    # OPEN loads the todos URL. A still-visible old document is not evidence
    # that the new page has adopted the pause from the launcher.
    def returned():
        try:
            return phone.dom("!window.beforeWidgetNavigation && document.visibilityState === 'visible' && !!document.querySelector('#todo-form')")
        except RuntimeError as error:
            if "context" not in str(error).lower(): raise
            return False
    phone.wait_value(returned, True, "return to refreshed web focus")
    phone.wait_value(lambda: phone.dom("!!document.querySelector('.mobile-bar .focus-chip.is-paused')"), True,
                     "page refreshed widget pause")
    def gate(action):
        with urlopen(Request(phone.HOST + "/__focus_summary?" + action, method="POST")) as response:
            return json.load(response)["count"]
    # Hold only the response from the real Worker. Read current as normal.
    # Force the stats redraw between touch down and up on the same control.
    gate("hold")
    touching = False
    try:
        tap(".mobile-bar [data-action=focus-open]")
        phone.wait_value(lambda: gate("count") > 0, True, "real focus summary pending")
        selector = "#focus-panel [data-action=focus-resume]"
        # Keep the stats request blocked while the independent current-session
        # response settles. The statistics must still be missing at pointerdown.
        phone.wait_value(lambda: bool(phone.visible_box(selector)), True, "resume available")
        phone.wait_value(lambda: phone.dom("""(async () => {
          const selector = '#focus-panel [data-action=focus-resume]';
          const node = document.querySelector(selector);
          await new Promise(done=>setTimeout(done,300));
          return !!node && node === document.querySelector(selector);
        })()"""), True, "current session applied while stats still pending")
        phone.dom("""(() => {
          window.focusEvents = [];
          window.resumeButton = document.querySelector('#focus-panel [data-action=focus-resume]');
          for (const type of ['pointerdown','pointerup','click']) document.addEventListener(type, e => {
            if (e.target.closest?.('[data-action=focus-resume]')) focusEvents.push([type,e.isTrusted]);
          },true);
        })()""")
        x,y = phone.visible_box(selector)
        phone.web_command("Input.dispatchTouchEvent", {"type":"touchStart","touchPoints":[{"x":x,"y":y}]})
        touching = True
        phone.wait_value(lambda: phone.dom("focusEvents"), [["pointerdown", True]], "one finger down")
        assert phone.dom("!document.querySelector('#focus-panel .focus-stats-sum b')")
        assert gate("release") >= 1
        phone.wait_value(lambda: phone.dom("!!document.querySelector('#focus-panel .focus-stats-sum b')"),
                         True, "statistics updated during single touch")
        assert phone.dom(f"resumeButton.isConnected && resumeButton.contains(document.elementFromPoint({x},{y}))")
        assert phone.visible_box(selector) == [x,y], "resume button moved while pressed"
    finally:
        if touching:
            phone.web_command("Input.dispatchTouchEvent", {"type":"touchEnd","touchPoints":[]})
        gate("release")
    phone.wait_value(lambda: phone.dom("focusEvents"), [["pointerdown",True],["pointerup",True],["click",True]],
                     "one trusted click through stats refresh")
    phone.wait_value(lambda: (session() or {}).get("status"), "running", "web resumed same session")
    resumed = session()
    assert resumed["id"] == active["id"] and resumed["version"] > paused["version"]
    phone.wait_value(local_status, (active["id"], "running", resumed["version"]), "resume in native snapshot")
    tap("#focus-panel [data-action=focus-finish]")
    phone.wait_value(session, None, "web ended focus")
    phone.wait_value(lambda: has_notice(7914), False, "web finish removed notification")
    resume_path = "/api/v1/focus/sessions/" + active["id"] + "/resume"
    assert [c["status"] for c in phone.fixture_calls() if c["path"] == resume_path and c["method"] == "POST"] == [200]
    phone.report["trial_focus"] = {"stats_during_single_touch":True,"resume_posts":1,"versions":[active["version"],paused["version"],resumed["version"]],
                                     "same_session":True, "web_commit":os.environ["WEB_COMMIT"]}
    phone.save_report()

    phone.wait_value(lambda: bool(phone.visible_box("#focus-panel [data-action=focus-start]")), True, "idle panel")
    cutoff = len(phone.fixture_calls())
    disconnect_device()
    phone.wait_value(lambda: phone.dom("!navigator.onLine"), True, "page is offline")
    tap("#focus-panel [data-action=focus-start]")
    local = "document.querySelector('#focus-panel')?.textContent.includes('仅本机')"
    phone.wait_value(lambda: phone.dom(local), True, "local focus marked")
    tap("#focus-panel [data-action=focus-pause]")
    screenshot("trial-local-paused")
    phone.set_network(True)
    phone.wait_value(lambda: phone.dom("navigator.onLine"), True, "page reconnected")
    assert phone.dom(local) and session() is None
    tap("#focus-panel [data-action=focus-resume]")
    assert phone.dom(local)
    tap("#focus-panel [data-action=focus-finish]")
    phone.wait_value(lambda: bool(phone.visible_box("#focus-panel [data-action=focus-start]")), True, "local focus closed")
    assert session() is None
    assert not [c for c in phone.fixture_calls()[cutoff:] if c["path"].startswith("/api/v1/focus/") and c["method"] != "GET"]
    phone.report["trial_local_focus"] = {"reconnected":True, "shared_writes":0}
    phone.save_report()



def trial_voice(reopen):
    def tap(selector):
        assert phone.tap_web(selector), selector
    def scope_gate(action):
        with urlopen(Request(phone.HOST + "/__notes_scope?" + action, method="POST")) as response:
            return json.load(response)["count"]
    def notes(during_scope=False):
        folder = f"/data/user/0/{phone.PKG}/no_backup/lectures"
        def recordings():
            return set(phone.sh(f"ls {folder}").split())
        before = recordings()
        phone.adb("logcat", "-b", "events", "-c")
        if during_scope:
            scope_gate("hold")
        try:
            reopen()
            if during_scope:
                phone.wait_value(lambda: scope_gate("count") > 0, True, "real scope response blocked")
            first_touch(during_scope)
        finally:
            if during_scope:
                scope_gate("release")
        assert phone.dom("new URL(location.href).searchParams.get('page')") == "notes"
        assert phone.dom("!document.querySelector('#phone-pause, .nav-record.is-recording')")
        assert not has_notice(528) and recordings() == before
        assert "LectureService" not in phone.sh("dumpsys activity services " + phone.PKG)
        assert "LectureService" not in phone.adb("logcat","-b","events","-d","-s","am_create_service:I")
        assert "pcm " not in phone.adb("logcat","-d","-s","RecordingProbe:I")
        phone.report.setdefault("notes_no_recording", []).append({"scope_during_press":during_scope,
            "route":"notes","new_files":0,"service_started":False})
        phone.save_report()
    def first_touch(during_scope):
        # Observe the very first touch, including a possible navigation
        # replacement during login restoration. Never replay that gesture.
        phone.dom("""(() => {
          const selector = '.mobile-nav-item[data-nav=notes]';
          const link = document.querySelector(selector);
          const events = window.notesTouch = [];
          const center = el => {
            if (!el) return null;
            const box = el.getBoundingClientRect();
            return {x:box.left+box.width/2, y:box.top+box.height/2};
          };
          const describe = el => el?.closest('[data-nav]')?.dataset.nav || el?.id || el?.tagName;
          const hit = p => p && describe(document.elementFromPoint(p.x,p.y));
          const read = (type,e) => {
            const target = document.querySelector(selector);
            const voice = document.querySelector('#app-voice-button');
            const p = center(target), button = center(voice);
            return {type, at:Date.now(), original:link===target, connected:link?.isConnected, p, hit:hit(p),
              page:new URL(location.href).searchParams.get('page'),
              touch:e && [e.clientX,e.clientY], under:e && describe(document.elementFromPoint(e.clientX,e.clientY)),
              active:document.querySelector('.mobile-nav-item.active')?.dataset.nav,
              target:describe(e?.target), trusted:e?.isTrusted, focus:document.activeElement?.tagName,
              notes:!!document.querySelector('#daily-notes'), voice:!!voice, disabled:voice?.disabled,
              button, buttonHit:hit(button), viewport:[innerHeight,visualViewport.height],
              nav:[...document.querySelectorAll('.mobile-nav-item')].map(describe)};
          };
          const observe = e => events.push(read(e.type,e));
          for (const type of ['pointerdown','pointerup','pointercancel','click'])
            window.addEventListener(type,observe,{capture:true,once:true});
          const observer = new MutationObserver(() => {
            const next = read('render'), prev = events.at(-1);
            if (events.length < 24 && ['original','active','notes','voice'].some(k=>prev[k]!==next[k]))
              events.push(next);
          });
          observer.observe(document.body,{subtree:true,childList:true});
          window.finishNotesTouch = () => {
            observer.disconnect();
            events.push(read('end'));
            return events;
          };
          events.push(read('start'));
        })()""")
        try:
            selector = ".mobile-nav-item[data-nav=notes]"
            if during_scope:
                x,y = phone.visible_box(selector)
                phone.web_command("Input.dispatchTouchEvent", {"type":"touchStart","touchPoints":[{"x":x,"y":y}]})
                try:
                    assert phone.dom("notesTouch.some(e=>e.type==='pointerdown' && e.trusted && e.target==='notes')")
                    assert scope_gate("release") > 0
                    # Use the WebView resource clock to prove the real HTTP
                    # response arrived while the finger was down.
                    response_at = phone.dom("""(async () => {
                      const down = notesTouch.find(e => e.type==='pointerdown').at;
                      const until = performance.now()+3000;
                      while (performance.now()<until) {
                        const r = performance.getEntriesByType('resource').find(e =>
                          new URL(e.name).pathname==='/api/v1/workbench-snapshot/scope' &&
                          performance.timeOrigin+e.responseEnd >= down);
                        if (r) return performance.timeOrigin+r.responseEnd;
                        await new Promise(requestAnimationFrame);
                      }
                    })()""")
                    assert response_at
                finally:
                    phone.web_command("Input.dispatchTouchEvent", {"type":"touchEnd","touchPoints":[]})
            else:
                tap(selector)
            phone.wait_value(lambda: bool(phone.visible_box("#app-voice-button")),True,"notes button available")
        finally:
            trace = phone.dom("window.finishNotesTouch?.() || []")
            phone.report.setdefault("notes_first_touches", []).append(trace)
            phone.save_report()
        if during_scope:
            times = {e["type"]:e["at"] for e in trace}
            assert times["pointerdown"] <= response_at <= times["pointerup"] + 1
            phone.report["scope_response_at"] = response_at
        assert [e["target"] for e in trace if e["type"] in ("pointerdown","pointerup","click") and e["trusted"]] == ["notes"] * 3, trace
        phone.dom("""(() => {
          window.bridgeLog = [];
          window.addEventListener('haoduoyu:native-record', ({detail}) =>
            bridgeLog.push({id:detail.id,action:detail.action,textOnly:detail.textOnly === true}));
        })()""")
    notes()
    assert phone.dom("window.__haoduoyuTextPending") == []
    tap("#app-voice-button")
    phone.wait_value(lambda: bool(phone.visible_box("#notes-active-entry textarea")), True, "tap opened editor")
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#notes-active-entry input[data-note-label]:enabled')"),
                     True, "editor kept tags")
    assert phone.dom("bridgeLog") == []
    screenshot("trial-typed-tags")
    for cross_day in (False, True):
        prefix = "prior-date-" if cross_day else ""
        notes(during_scope=not cross_day)
        if cross_day:
            # Fail only the dated request receipt. Let the web bundle and Android
            # write their normal audio copies and perform their real retry logic.
            phone.dom("""(() => {
              const put = IDBObjectStore.prototype.put;
              window.receiptFault = 0;
              IDBObjectStore.prototype.put = function(row, ...args) {
                if (this.transaction.db.name === 'haoduoyu-native-recordings-212' && row?.date && row?.text) {
                  receiptFault++;
                  throw new DOMException('fixture', 'QuotaExceededError');
                }
                return put.call(this,row,...args);
              };
              window.restoreReceipt = () => { IDBObjectStore.prototype.put = put; };
            })()""")
        with urlopen(Request(phone.HOST + "/__fail_voice_note", method="POST")) as response:
            assert response.status == 204
        since = len(phone.fixture_calls())
        x, y = phone.visible_box("#app-voice-button")
        phone.web_command("Input.dispatchTouchEvent", {"type":"touchStart", "touchPoints":[{"x":x,"y":y}]})
        try:
            phone.wait_value(lambda: phone.dom("bridgeLog.filter(e=>e.action==='start' && e.textOnly).length"),
                             1, "hold requested textOnly")
            time.sleep(2.5)
            screenshot(prefix + "trial-holding")
        finally:
            phone.web_command("Input.dispatchTouchEvent", {"type":"touchEnd", "touchPoints":[]})
        key = phone.dom("bridgeLog.find(e=>e.action==='start').id")
        path = "/api/v1/note-entries/" + key
        def writes():
            return [c["status"] for c in phone.fixture_calls()[since:] if c["path"] == path and c["method"] == "PUT"]
        if cross_day:
            phone.wait_value(lambda: phone.dom("receiptFault > 0 && document.body.innerText.includes('重试信息没存好')"),
                             True, "receipt persistence rejected")
            assert writes() == [] and not phone.dom("bridgeLog.some(e=>e.action==='ack')")
            assert phone.dom("window.__haoduoyuTextPending") == [key]
            folder = f"/data/user/0/{phone.PKG}/no_backup/voice-fixture"
            # A pre-warmed recorder can already own an unrelated temporary
            # .m4a. Only a durable receipt identifies the failed note.
            failed_receipt = phone.sh(f"cd {folder} && ls *.m4a.json").strip()
            assert re.fullmatch(r"voice-[a-zA-Z0-9_-]+[.]m4a[.]json", failed_receipt)
            meta = json.loads(phone.sh(f"cat {folder}/{failed_receipt}"))
            assert meta["id"] == key and meta["textOnly"] is True
            clip_hash = phone.sh(f"cd {folder} && sha256sum {failed_receipt[:-5]}").split()[0]
            screenshot("trial-receipt-storage-failed")
            phone.dom("restoreReceipt()")
            tap(".app-voice-retry")
        phone.wait_value(writes,[503],"first real save failed")
        phone.wait_value(lambda: bool(phone.visible_box(".app-voice-retry")),True,"real retry offered")
        assert phone.dom("window.__haoduoyuTextPending") == [key]
        assert not phone.dom("bridgeLog.some(e=>e.action==='ack')")
        screenshot(prefix + "trial-save-failed")
        folder = f"/data/user/0/{phone.PKG}/no_backup/voice-fixture"
        receipt = phone.sh(f"cd {folder} && ls *.m4a.json").strip()
        assert re.fullmatch(r"voice-[a-zA-Z0-9_-]+[.]m4a[.]json", receipt)
        audio = receipt[:-5]
        digest = phone.sh(f"cd {folder} && sha256sum {audio}").split()[0]
        if cross_day:
            assert receipt == failed_receipt and digest == clip_hash
            phone.report["receipt_storage_failure"] = {"puts":0,"ack":False,"same_audio":True}
            phone.save_report()
            # Only move the failed synthetic draft back one Beijing date. Neither
            # the device clock nor the Worker's validation rules are changed.
            assert phone.dom("""(async id => {
                const names = (await indexedDB.databases()).map(x=>x.name);
                const name = names.includes('haoduoyu-native-recordings-212') ?
                  'haoduoyu-native-recordings-212' : 'haoduoyu-native-recordings';
                const db = await new Promise((resolve,reject) => {
                  const open = indexedDB.open(name);
                  open.onsuccess = () => resolve(open.result);
                  open.onerror = () => reject(open.error);
                });
                try {
                  return await new Promise((resolve,reject) => {
                    const tx = db.transaction('recordings','readwrite');
                    const store = tx.objectStore('recordings'), get = store.get(id);
                    let changed = false;
                    get.onsuccess = () => {
                      const row = get.result;
                      if (!row?.blob?.size || !row.date || row.saved || !row.text) return;
                      row.date = new Date(Date.parse(row.date+'T00:00:00Z')-86400000).toISOString().slice(0,10);
                      store.put(row);
                      changed = true;
                    };
                    tx.oncomplete = () => resolve(changed);
                    tx.onabort = () => reject(tx.error);
                  });
                } finally { db.close(); }
            })(""" + json.dumps(key) + ")")
        # Preserve the same server session. No test login or new grant between failure and retry.
        owner = phone.dom("window.__recordingOwner()")
        assert re.fullmatch("[0-9a-f]{64}", owner)
        phone.sh(f"am force-stop {phone.PKG}")
        disconnect_device()
        phone.launch("signed-in cold start offline")
        assert not phone.report["failures"]
        phone.wait_value(lambda: phone.dom("!navigator.onLine && !!navigator.serviceWorker.controller"), True, "cached signed-in shell")
        phone.wait_value(lambda: phone.dom("window.__recordingOwner()"), owner, "offline identity preserved")
        assert phone.sh(f"cd {folder} && sha256sum {audio}").split()[0] == digest and writes() == [503]
        screenshot(prefix + "trial-offline-restart")
        phone.set_network(True)
        phone.wait_value(lambda: phone.dom("navigator.onLine && window.__recordingOwner()"), owner, "same owner after reconnect")
        phone.wait_value(lambda: phone.dom("window.__haoduoyuTextPending"), [key], "reopened id restored")
        phone.wait_value(lambda: bool(phone.visible_box(".app-voice-retry")), True, "real retry after restart")
        assert phone.sh(f"cd {folder} && sha256sum {audio}").split()[0] == digest and writes() == [503]
        phone.dom("""window.trialActions = []; window.addEventListener('haoduoyu:native-record', ({detail}) =>
          trialActions.push([detail.id,detail.action]))""")
        tap(".app-voice-retry")
        if cross_day:
            phone.wait_value(writes,[503,400],"prior day rejected by real Worker")
            phone.wait_value(lambda: bool(phone.visible_box(".app-voice-retry")), True, "prior date can be retried")
            assert phone.dom("window.__haoduoyuTextPending") == [key]
            assert phone.sh(f"cd {folder} && sha256sum {audio}").split()[0] == digest
            assert not phone.dom("trialActions.some(e=>e[1]==='ack')")
            tap(".app-voice-retry")
        phone.wait_value(writes,[503,400,200] if cross_day else [503,200],"same id successfully saved")
        phone.wait_value(lambda: phone.dom("window.__haoduoyuTextPending"), [], "saved note acknowledged")
        assert phone.dom("trialActions.filter(e=>['retry','ack'].includes(e[1]))") == [[key,"retry"]] * (2 if cross_day else 1) + [[key,"ack"]]
        assert phone.sh(f"cd {folder} && test ! -e {audio} && test ! -e {receipt} && echo cleared").strip() == "cleared"
        calls = phone.fixture_calls()[since:]
        assert any(c["path"] == "/api/v1/speech/transcribe" and c["sameOwner"] and c["audioBytes"] > 128 for c in calls)
        assert not any(c["path"].startswith("/api/v1/recordings") and c["method"] != "GET" for c in calls)
        assert [c["path"] for c in calls if c["path"].startswith("/api/v1/note-entries/") and
                c["method"] == "PUT" and 200 <= c["status"] < 300] == [path]
        if cross_day:
            dates = [c["date"] for c in calls if c["path"] == path and c["method"] == "PUT"]
            assert dates[1] < dates[0] <= dates[2]
        screenshot(prefix + "trial-save-retried")
        phone.report["trial_voice_prior_date" if cross_day else "trial_voice"] = {"web_commit":os.environ["WEB_COMMIT"],"tap_opened_editor_with_tags":True,
            "text_only":True,"cold_offline_owner_restored":True,"same_audio_after_restart":True,"save_status":writes(),"retry_then_ack":True,"audio_removed":True}
        phone.save_report()


def text_only_recovery(reopen):
    # Simulate two pending clips for the selective cleanup test. The bridge, recorder,
    # receipts, app restart and final note PUT all run against the signed APK / local Worker.
    folder = f"/data/user/0/{phone.PKG}/no_backup/voice-fixture"
    def receipts():
        return sorted(phone.sh(f"cd {folder} && ls *.m4a.json 2>/dev/null", check=False).split())
    def bind():
        phone.wait_value(lambda: phone.dom("HaoduoyuApp.nativeTextOnly && Array.isArray(window.__haoduoyuTextPending)"),
                         True, "text-only native owner ready")
        phone.dom("""(() => {
          const previous = window.__haoduoyuNativeRecord;
          window.probe = {started:[], finished:[], lists:[]};
          window.addEventListener('haoduoyu:text-pending', () => probe.lists.push([...window.__haoduoyuTextPending]));
          window.__haoduoyuNativeRecord = e => {
            if (!e.id.startsWith('test-')) return previous?.(e);
            if (e.event === 'started') probe.started.push(e.id);
            if (e.event === 'finished' && e.textOnly && e.base64.length > 128) probe.finished.push(e.id);
          };
          window.sendTest = (id, action) => window.dispatchEvent(new CustomEvent('haoduoyu:native-record',
            {detail:{type:'native-record', action, id, textOnly:action === 'start'}}));
        })()""")
    def send(key, action):
        phone.dom(f"sendTest('test-{key}', '{action}')")
    bind()
    assert not receipts()
    for number, key in enumerate(("first", "second"), 1):
        send(key, "start")
        phone.wait_value(lambda: phone.dom("probe.started.length"), number, "text-only mic started")
        time.sleep(1.5)
        send(key, "stop")
        phone.wait_value(lambda: phone.dom("probe.finished.length"), number, "text-only audio received")
        phone.wait_value(lambda: phone.dom("probe.lists.at(-1)?.length"), number, "pending array before event")
    files = receipts()
    assert len(files) == 2
    with urlopen(phone.HOST + "/__fixture") as fixture:
        date = json.load(fixture)["day"]
    path = "/api/v1/note-entries/" + str(uuid4())
    body = dict(category="life", text="合成短语音重试", date=date, version=0, save_id=str(uuid4()))
    def save(fault):
        headers = {"Content-Type":"application/json", "X-Public-Business":"1", "X-Fixture-Save":fault}
        return phone.dom("fetch(" + json.dumps(path) + ", " + json.dumps(dict(method="PUT", headers=headers,
                         body=json.dumps(body, ensure_ascii=False))) + ").then(r=>r.status)")
    assert save("fail") == 503 and receipts() == files
    reopen()
    bind()
    phone.wait_value(lambda: sorted(phone.dom("window.__haoduoyuTextPending")), ["test-first", "test-second"],
                     "restored owner lists both pending ids")
    assert receipts() == files
    send("first", "retry")
    phone.wait_value(lambda: phone.dom("probe.finished"), ["test-first"], "only requested clip replayed")
    assert receipts() == files and 200 <= save("ok") < 300
    send("first", "ack")
    phone.wait_value(lambda: phone.dom("probe.lists.at(-1)"), ["test-second"], "successful save clears only its own id")
    remaining = receipts()
    assert len(remaining) == 1 and remaining[0] in files
    assert phone.sh(f"cd {folder} && test -s {remaining[0][:-5]} && echo kept").strip() == "kept"
    removed = next(f for f in files if f not in remaining)
    assert phone.sh(f"cd {folder} && test ! -e {removed[:-5]} && echo cleared").strip() == "cleared"
    assert [c["status"] for c in phone.fixture_calls() if c["path"] == path] == [503,200]
    phone.report["text_only_bridge"] = {"simulated_page":True, "save_status":[503,200],
        "survived_restart":2, "retried":1, "ack_cleared":1, "remaining":1}
    phone.save_report()


def candidate_recording(login, expired_id):
    # Sign out mid-take and compare the sealed AAC file with the server copy.
    phone.set_network(True)
    phone.sh(f"pm grant {phone.PKG} android.permission.RECORD_AUDIO")
    phone.adb("emu", "avd", "hostmicon", check=False)

    def reopen():
        phone.sh(f"am force-stop {phone.PKG}")
        login()
        phone.launch("candidate recording", extra=phone.HOST)
        assert not phone.report["failures"], phone.report["failures"]

    reopen()
    owner = phone.dom("fetch('/api/v1/auth/me').then(r=>r.json()).then(x=>x.data.recordingScope)")
    assert re.fullmatch("[0-9a-f]{64}", owner)
    phone.wait_value(lambda: phone.dom("""Array.from(document.querySelectorAll('#todo-items .daily-todo-text'))
        .filter(n => n.textContent === '模拟器新增待办').length"""), 1, "website todo restored after login")
    phone.report["public_todo_restored_after_login"] = True
    phone.wait_value(lambda: bool(phone.visible_box('.mobile-nav-item[data-nav=diary]')), True, "diary available")
    phone.wait_value(lambda: bool(phone.visible_box('.mobile-nav-item.library-link')), True, "library available")
    nav = phone.dom("""(() => {
      const items = [...document.querySelectorAll('.mobile-nav .mobile-nav-item')];
      const boxes = items.map(el => el.getBoundingClientRect());
      const mic = items.findIndex(el => el.matches('.nav-record[data-rl-action=nav-record]'));
      return {
        labels: items.map(el => el.querySelector('.nav-label').innerText),
        menu: [...document.querySelectorAll('.mobile-bar .module-menu [data-nav]')].map(el => el.dataset.nav),
        nativeLaunch: document.documentElement.dataset.nativeLaunch === 'true',
        gaps: [boxes[mic].left - boxes[mic-1].right, boxes[mic+1].left - boxes[mic].right],
        centered: Math.abs(boxes[mic].left + boxes[mic].width/2 - innerWidth/2) < 1
      };
    })()""")
    assert nav["labels"] == ["待办", "碎碎念", "录音", "日记", "录音库"], nav
    assert nav["menu"] == ["review", "ai-reports"] and nav["nativeLaunch"], nav
    assert min(nav["gaps"]) > 0 and nav["centered"], nav
    phone.report["candidate_navigation"] = nav
    phone.save_report()
    assert phone.tap_web('.mobile-nav-item[data-nav=diary]')
    phone.wait_value(lambda: bool(phone.visible_box('.mobile-nav-item.active[data-nav=diary]')), True, "diary entered")
    assert phone.tap_web('.mobile-nav-item.library-link')
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#notes-recordings .rl-list')"), True, "library")
    assert phone.tap_web('.nav-record')
    phone.wait_value(lambda: bool(phone.visible_box('#phone-pause')), True, "native capture running")
    timer = "document.querySelector('.nav-record .nav-label').textContent"
    phone.wait_value(lambda: phone.dom(timer) > "00:00", True, "fresh install timer")
    screenshot("fresh-full")
    assert phone.tap_web("[data-phone=collapse]")
    before = phone.dom(timer)
    phone.wait_value(lambda: phone.dom(timer) > before, True, "fresh install collapsed timer")
    assert not phone.visible_box("#phone-pause")
    screenshot("fresh-collapsed")
    assert phone.tap_web(".mobile-nav-item[data-nav=notes]")
    phone.wait_value(lambda: bool(phone.visible_box("#app-voice-button")),True,"hold while central recorder is collapsed")
    phone.dom("""(() => {
      window.busyEvents = [];
      // voiceStart installs its receiver immediately before dispatching start.
      window.addEventListener('haoduoyu:native-record', function observe({detail}) {
        if (detail.action !== 'start' || !detail.textOnly) return;
        window.removeEventListener('haoduoyu:native-record',observe,true);
        const receive = window.__haoduoyuNativeRecord;
        window.__haoduoyuNativeRecord = e => {
          if (e.id === detail.id) busyEvents.push([e.event,e.code]);
          return receive(e);
        };
      },true);
    })()""")
    x, y = phone.visible_box("#app-voice-button")
    phone.web_command("Input.dispatchTouchEvent", {"type":"touchStart","touchPoints":[{"x":x,"y":y}]})
    try:
        phone.wait_value(lambda: phone.dom("busyEvents"), [["error","busy"]], "short voice rejected before mic access")
    finally:
        phone.web_command("Input.dispatchTouchEvent", {"type":"touchEnd","touchPoints":[]})
    assert phone.dom("window.__haoduoyuTextPending") == [] and has_notice(528)
    assert phone.dom(timer) > before
    phone.report["collapsed_mic"] = {"short_start":"busy","central_timer_advanced":True}
    assert phone.tap_web(".nav-record")
    assert phone.visible_box("#phone-words")
    words = "document.querySelector('#phone-words').innerText"
    native_text = """(() => {
      const value = document.querySelector('#phone-words').innerText.split('\\n')[0];
      return /[一二三四五六七八九十]/.test(value) ? value : '';
    })()"""
    prior = phone.dom(native_text)
    before = phone.dom(timer)
    phone.sh("input keyevent KEYCODE_SLEEP")
    time.sleep(3)
    assert has_notice(528)
    phone.sh("input keyevent KEYCODE_WAKEUP")
    phone.sh("wm dismiss-keyguard")
    phone.wait_value(lambda: bool(phone.visible_box("#phone-words")) and phone.dom(timer) > before,
                     True, "fresh install unlocked without losing timer")
    screenshot("fresh-unlocked")
    phone.report["fresh_lock"] = {"before":before, "after":phone.dom(timer), "foreground_notice":True}
    # Never count replayed captions as microphone output. Probe the unmodified
    # signed UI first, then exercise rendering across a separate lock cycle.
    after_unlock = phone.dom(words)
    time.sleep(4)
    later = phone.dom(words)
    phone.report["fresh_lock"].update(synthetic_mandarin_source=True,
        before_digits=bool(prior), retained=bool(prior and prior in later),
        new_digits_after_unlock=bool(re.search("[一二三四五六七八九十]", later[len(after_unlock):])
                                     and later.startswith(after_unlock)))
    screenshot("fresh-after-speech")
    phone.dom("""(() => {
      const original = window.__phoneRecorder;
      window.replayText = '合成字幕第一句';
      window.__phoneRecorder = snap => original({...snap, rows:snap.rows.map(row => row.active
        ? {...row,captions:{text:replayText}} : row)});
      window.restoreRecorder = () => {window.__phoneRecorder = original;};
    })()""")
    phone.wait_value(lambda: phone.dom(words), "合成字幕第一句", "mock caption before lock")
    phone.sh("input keyevent KEYCODE_SLEEP")
    time.sleep(2)
    phone.sh("input keyevent KEYCODE_WAKEUP")
    phone.sh("wm dismiss-keyguard")
    phone.wait_value(lambda: phone.dom(words), "合成字幕第一句", "mock caption restored")
    phone.dom("window.replayText += '\\n合成字幕第二句'")
    phone.wait_value(lambda: phone.dom(words), "合成字幕第一句\n合成字幕第二句", "mock caption appended")
    screenshot("fresh-replayed-captions")
    phone.dom("restoreRecorder()")
    phone.report["fresh_lock"]["separate_mock_append"] = True
    phone.save_report()
    def locked():
        xml = surface_prefs()
        return (xml.find("./boolean[@name='site-signed-out']").get("value") == "true",
                int(xml.find("./long[@name='site-epoch']").get("value")))
    phone.wait_value(lambda: locked()[0], False, "launcher restored before cross-tab logout")
    epoch = locked()[1]
    since = len(phone.fixture_calls())
    time.sleep(3.2)
    (OUT / "candidate-recording.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
    # Only the other tab knows about the logout. Cut every path to this fixture
    # before issuing the broadcast, including existing reverse-tunnel connections.
    disconnect_device()
    phone.wait_value(lambda: phone.dom("document.querySelector('#phone-pause span')?.textContent.includes('选好类别并联网后才上传')"),
                     True, "offline unclassified audio remains local")
    screenshot("fresh-offline-tip")
    with urlopen(Request(phone.HOST + "/api/v1/auth/sign-out", method="POST",
                         headers={"Origin":phone.HOST, "X-Public-Business":"1"})) as response:
        assert response.status == 200
    cutoff = len(phone.fixture_calls())
    assert locked() == (False, epoch)
    phone.dom("new BroadcastChannel('haoduoyu-site-login').postMessage('signed-out')")
    phone.wait_value(lambda: locked()[0] and locked()[1] > epoch, True, "broadcast invalidated stale actions")
    phone.sh("input keyevent KEYCODE_HOME")
    launcher(locked=True)
    assert not any(n.get("text") in ("widget-tag-test", "工作", "＋待办", "＋") for n in live_nodes())
    snap("broadcast-offline-locked")
    assert_locked_shade("broadcast-offline-shade")
    assert not phone.fixture_calls()[cutoff:], "new network traffic before launcher lock"
    phone.report["broadcast_logout"] = {"offline": True, "stale_actions_invalidated":True, "requests":0}
    folder = "/data/user/0/" + phone.PKG + "/no_backup/lectures"
    phone.wait_value(lambda: bool(phone.sh(f"ls {folder}/*/1.m4a", check=False).strip().endswith("1.m4a")),
                     True, "logout sealed the last segment")
    manifest = json.loads(phone.sh("cat " + folder + "/*/state.json"))
    assert "/" + owner + "/" in manifest["owner"] and manifest["mode"] == "pick"
    assert len(manifest["files"]) == 1 and manifest["saved"] >= 3000
    clip = {"id":manifest["id"], "sha256":manifest["files"][0]["sha"], "ms":manifest["saved"]}
    assert "|" + phone.PKG + "|528|" not in phone.sh("cmd notification list")
    assert not any(c["method"] != "GET" and "/recordings" in c["path"] for c in phone.fixture_calls()[since:])
    phone.set_network(True)
    phone.sh(f"am start-activity -W -n {phone.PKG}/{phone.LAUNCHER} -a android.intent.action.MAIN "
             f"-c android.intent.category.LAUNCHER --es {phone.EXTRA} {phone.HOST}")

    wait_node(lambda n: "用户名" in n.get("text", "") or "没传完的录音" in n.get("text", ""))
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#login-form')"), True, "signed out")
    snap("candidate-recording-locked")
    phone.report["candidate_recording"] = {"saved_on_logout":clip}
    phone.save_report()
    reopen()
    phone.wait_value(lambda: phone.dom("document.querySelector('.nav-record-status')?.textContent"), "已暂停", "owner recovery")
    # Finish on the very first tap. Do not sleep through the double-tap guard:
    # there was no start gesture when restoring this paused, sealed recording.
    assert phone.tap_web('[data-phone=finish]')
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#phone-choice [data-phone=kind][data-mode=long]:enabled')"),
                     True, "one tap finishes recovered draft")
    sealed = json.loads(phone.sh(f"cat {folder}/{clip['id']}/state.json"))
    assert sealed["ended"] and sealed["mode"] == "pick" and sealed["files"] == manifest["files"]
    assert not any(c["method"] != "GET" and "/recordings" in c["path"] for c in phone.fixture_calls()[since:])
    assert phone.tap_web('[data-phone=later]')
    phone.wait_value(lambda: json.loads(phone.sh(f"cat {folder}/{clip['id']}/state.json")).get("deferred"),
                     True, "later persisted before process death")
    reopen()
    phone.wait_value(lambda: bool(phone.visible_box(".mobile-nav-item.library-link")), True, "library after restart")
    assert phone.tap_web(".mobile-nav-item.library-link")
    classify = f"""#phone-uploads [data-id="{clip['id']}"] [data-phone=classify]"""
    phone.wait_value(lambda: bool(phone.visible_box(classify)), True, "deferred recording still reachable")
    assert phone.dom("!document.querySelector('#phone-choice')")
    screenshot("pending-restart-library")
    assert phone.tap_web(classify)
    phone.wait_value(lambda: bool(phone.visible_box('[data-phone=listen]')), True, "cold restart preserves unclassified audio")
    assert phone.tap_web('[data-phone=listen]')
    wait_node(lambda n: "正在回听第 1 段" in n.get("text","") or n.get("text") == "回听结束")
    screenshot("pending-recording-reopened")
    results = []
    for turn in range(6):
        began = time.monotonic()
        phone.dom("""(() => {
            const key = 'haoduoyu.session.v1';
            window.originalSession = localStorage.getItem(key);
            const next = JSON.parse(originalSession);
            next.me.recordingScope = 'f'.repeat(64);
            localStorage.setItem(key, JSON.stringify(next));
            window.dispatchEvent(new StorageEvent('storage', {key}));
        })()""")
        phone.wait_value(lambda: phone.dom("!document.querySelector('#phone-choice')"), True, "switch hides original audio")
        phone.wait_value(lambda: any(n.get("class") == "android.webkit.WebView" for n in live_nodes()), True, "switch closes private player")
        held = time.monotonic() - began
        phone.dom("localStorage.setItem('haoduoyu.session.v1',originalSession)")
        reopen()
        opened = time.monotonic()
        probe = """JSON.stringify({scope:(JSON.parse(localStorage.getItem('haoduoyu.session.v1')||'{}').me||{}).recordingScope?.slice(0,6),
            owner:window.__recordingOwner?.()?.slice(0,6), choice:!!document.querySelector('#phone-choice'),
            listen:!!document.querySelector('[data-phone=listen]'), login:!!document.querySelector('#login-form'),
            visible:document.visibilityState, library:!!document.querySelector('.mobile-nav-item.library-link')})"""
        first = phone.dom(probe)
        ok = False
        while time.monotonic() - opened < 25 and not ok:
            ok = bool(phone.visible_box('[data-phone=listen]'))
            time.sleep(0.2)
        row = json.loads(phone.sh(f"cat {folder}/{clip['id']}/state.json"))
        line = {"turn":turn, "ok":ok, "seconds":round(time.monotonic()-opened,1), "held":round(held,1), "first":first, "last":phone.dom(probe),
                "row":{k:row.get(k) for k in ("mode","deferred","ended","deleting","blocked")}, "owner":owner[:6]}
        print("DIAG", json.dumps(line, ensure_ascii=False), flush=True)
        results.append(ok)
        if not ok:
            reopen()
            time.sleep(12)
            print("DIAG again", bool(phone.visible_box('[data-phone=listen]')), phone.dom(probe), flush=True)
            if not phone.visible_box('[data-phone=listen]'): break
    print("DIAG total", results, flush=True)
    raise SystemExit("DIAG finished")
    pending = json.loads(phone.sh(f"cat {folder}/{clip['id']}/state.json"))
    assert pending["mode"] == "pick" and pending["files"] == sealed["files"]
    assert not any(c["method"] != "GET" and "/recordings" in c["path"] for c in phone.fixture_calls()[since:])
    phone.report["pending_playback"] = {"cold_restart":True,"deferred_without_prompt":True,"simulated_owner_switch":True,"uploads":0}
    assert phone.tap_web('[data-phone=kind][data-mode=long]')
    phone.wait_value(lambda: phone.dom("document.querySelector('#phone-choice [aria-pressed=true]')?.dataset.mode"),
                     "long", "long selected before confirmation")
    assert phone.tap_web('[data-phone=done]')
    path = "/api/v1/recordings/" + clip["id"]
    def sent(endpoint):
        return [c for c in phone.fixture_calls()[since:] if c["path"] == path + endpoint and c["method"] in ("PUT", "POST")]
    phone.wait_value(lambda: bool(sent("/finish")), True, "same owner finished the pending recording")
    uploaded, finished = sent("/segments/1"), sent("/finish")
    # Long recordings may require a second, return=minimal request to the same
    # endpoint after an asynchronous receipt. Never accept a duplicate segment.
    assert len(uploaded) == 1 and len(finished) in (1, 2), (uploaded, finished)
    assert [c["prefer"] for c in finished] == ["respond-async", "return=minimal"][:len(finished)]
    assert all(200 <= c["status"] < 300 and c["sameOwner"] for c in uploaded + finished), (uploaded, finished)
    assert uploaded[0]["sha256"] == clip["sha256"], uploaded
    # Compare the stored segment with the sealed segment. Keep only its digest.
    headers = {"Origin":phone.HOST, "X-Public-Business":"1", "X-Recording-Owner":owner}
    with urlopen(Request(phone.HOST + path, headers=headers)) as response:
        stored = json.load(response)["data"]
    assert stored["id"] == clip["id"] and stored["mode"] == "long" and [s["seq"] for s in stored["segments"]] == [1]
    with urlopen(Request(phone.HOST + path + "/segments/1/audio", headers=headers)) as response:
        digest = hashlib.sha256(response.read()).hexdigest()
    assert digest == clip["sha256"]
    phone.report["candidate_recording"].update(segment=uploaded[0], finish=finished,
                                               server_sha256=digest, segment_count=len(stored["segments"]))
    phone.save_report()
    failures = []
    for check in (lambda: trial_focus(reopen, expired_id), lambda: trial_voice(reopen)):
        try:
            check()
        except Exception as error:
            failures.append(error)
            screenshot(f"trial-failure-{len(failures)}")
            phone.set_network(True)
    if failures:
        raise ExceptionGroup("Shared focus and short voice checks", failures)
    text_only_recovery(reopen)


def main(previous_apk, apk, debug_apk, tests):
    OUT.mkdir(parents=True, exist_ok=True)
    badging = (OUT / "apk-badging.txt").read_text()
    phone.PKG = re.search(r"^package: name='([^']+)'", badging, re.M)[1]
    phone.prepare_phone()
    phone.root_adb()
    phone.sh("wm size 1080x1920")
    phone.sh("wm density 360")
    errors = []
    try:
        upgrade_shell(previous_apk, apk)
    except Exception as error:
        errors.append(error)
        screenshot("upgrade-failure")
        phone.report["upgrade_failure"] = {"type":type(error).__name__, "launches":phone.report["failures"]}
        phone.report["failures"] = []
        phone.save_report()
    try:
        fresh_install(apk, debug_apk, tests)
    except Exception as error:
        errors.append(error)
    if "upgrade_failure" in phone.report:
        phone.report["failures"][:0] = phone.report["upgrade_failure"]["launches"]
    if errors:
        phone.report["failed_checks"] = [type(error).__name__ for error in errors]
        phone.save_report()
        raise ExceptionGroup("Upgrade and fresh install checks", errors)


def widget_checks(apk, debug_apk, tests):
    phone.adb("install", "-r", apk)
    phone.adb("install", "-r", debug_apk)
    phone.adb("install", "-r", "-t", tests)
    runner = re.search(r"instrumentation:(\S+/androidx.test.runner.AndroidJUnitRunner)",
                       phone.sh("pm list instrumentation"))[1]
    result = phone.sh(f"am instrument -w -e class xyz.haoduoyu.personal.live.TodayWidgetDeviceTest {runner}")
    (OUT / "instrumentation.txt").write_text(result)
    assert "OK (1 test)" in result, result
    render = phone.sh(f"am instrument -w -e class xyz.haoduoyu.personal.live.WidgetRenderTest {runner}")
    (OUT / "widget-render.txt").write_text(render)
    assert "OK (1 test)" in render, render
    for state in ("daily", "running", "compact"):
        name = f"widget-{state}.png"
        image = subprocess.check_output(["adb", "exec-out", "cat", f"/data/user/0/{runner.split('/')[0].removesuffix('.test')}/files/{name}"])
        assert image.startswith(b"\x89PNG")
        (OUT / ("render-" + name)).write_bytes(image)
    phone.set_network(True)
    recovery = phone.sh(f"am instrument -w -e class xyz.haoduoyu.personal.live.SurfaceRecoveryTest {runner}")
    (OUT / "surface-recovery.txt").write_text(recovery)
    assert "OK (1 test)" in recovery, recovery
    # SurfaceRecoveryTest posts under a different application ID. Stop it before
    # measuring the signed candidate, otherwise its independent notification remains.
    target = runner.split("/")[0].removesuffix(".test")
    assert target == "xyz.haoduoyu.personal.nativepreview" and target != phone.PKG
    phone.sh(f"am force-stop {target}")
    calls = phone.fixture_calls()
    created = [c for c in calls if c["method"] == "POST" and c.get("text") == "widget-recovery-test"]
    assert len(created) == 1, created
    with urlopen(phone.HOST + "/__fixture") as fixture:
        todo_id = json.load(fixture)["todos"][0]["id"]
    focus_id = str(uuid4())
    with urlopen(Request(phone.HOST + "/api/v1/focus/sessions",
                         data=json.dumps({"id":focus_id, "todo_id":todo_id, "todo_text":"跨设备合成专注", "planned_minutes":25}).encode(),
                         headers={"Origin":phone.HOST, "X-Public-Business":"1", "Content-Type":"application/json"})):
        pass
    public_start = len(phone.fixture_calls())
    phone.launch("widget", extra=phone.HOST)
    phone.wait_for_worker()
    verify_215_assets("fresh_install")
    assert not phone.report["failures"]
    timestamp = (Path(apk).parent / "build-time.txt").read_text().strip()
    local = datetime.fromisoformat(timestamp.replace("Z","+00:00")).astimezone(ZoneInfo("Asia/Shanghai"))
    # Since 5.2.4: the App no longer appends "发布于 …（北京时间）"; the website alone writes the label.
    assert local.year >= 2026
    def version_label():
        status = phone.dom("""(() => {
          const label = document.querySelector('.mobile-build-info');
          const text = label?.textContent || '';
          return {text, app:window.HaoduoyuApp?.version, ready:document.readyState,
            visible:!!label?.getClientRects().length, today:!!document.querySelector('#todo-form'),
            loginForm:!!document.querySelector('#login-form'), bodyHeight:document.body.offsetHeight,
            valid:text.includes('5.3.9') && !text.includes('发布于') && !text.includes('构建于')};
        })()""")
        phone.report["fresh_version"] = status
        return status["valid"] and status["visible"]
    try:
        phone.wait_value(version_label, True, "visible version label without release time")
    finally:
        phone.save_report()
    snap("app-version-time")
    # A failed owner-only recording grant must not invalidate public todos.
    def public_denial():
        return any(c["agent"] == "apk" and c["method"] == "GET" and c["path"] == "/api/v1/recordings/enabled"
                   and c["status"] == 401 and c["androidGrant"] and c["publicWorkspace"] and c["unauthorized"]
                   for c in phone.fixture_calls()[public_start:])
    phone.wait_value(public_denial, True, "real android-v1 UNAUTHORIZED in public workspace")
    assert phone.dom("!window.__recordingOwner()")
    phone.report["public_grant"] = {"android_v1":True, "status":401, "code":"UNAUTHORIZED", "owner":False}
    phone.save_report()
    phone.dom("document.querySelector('[data-nav=settings]').click()")
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#android-today-settings')"), True, "settings")
    phone.dom("document.querySelector('#android-today-settings button').click()")
    click(wait_node(lambda n: n.get("clickable") == "true" and (
        any(word in n.get("text", "").lower() for word in ("自动添加", "添加到", "add automatically"))
        or n.get("resource-id", "").endswith((":id/add_button", ":id/place_automatically")))))
    global probe_runner
    probe_runner = runner
    phone.sh("input keyevent KEYCODE_HOME")
    first = "整理本周选题清单"
    row = wait_node(lambda n: n.get("text") == first)
    snap("desktop-before")
    phone.sh("cmd statusbar expand-notifications")
    notification_action(runner, "跨设备合成专注 · 剩余时间", "暂停", "focus-notification")
    notification_action(runner, "跨设备合成专注 · 已暂停", "结束", "focus-paused")
    def finished():
        with urlopen(phone.HOST + "/api/v1/focus/current") as response:
            return json.load(response)["data"]["session"] is None
    phone.wait_value(finished, True, "remote focus ended")

    # SystemUI can replace an expanded focus card with expanded todo rows.
    # Collapse that card before checking the summary title.
    summary = wait_node(lambda n: "今日待办 · 3" in n.get("text", "") or
                        (n.get("resource-id") == phone.PKG + ":id/live_notice_text" and n.get("text") == first))
    if summary.get("text") == first:
        buttons = [n for n in live_nodes() if n.get("resource-id") == "android:id/expand_button"
                   and n.get("content-desc") == "收起" and phone.bounds(n)[1] < phone.bounds(summary)[1]]
        if buttons:
            click(max(buttons, key=lambda n: phone.bounds(n)[1]))
    wait_node(lambda n: "今日待办 · 3" in n.get("text", ""))
    if not any(first in n.get("text", "") and "回复编辑" in n.get("text", "") for n in live_nodes()):
        buttons = [n for n in live_nodes() if "expand_button" in n.get("resource-id", "")]
        if buttons:
            click(buttons[-1])
    wait_node(lambda n: first in n.get("text", ""))
    snap("notification")
    phone.sh("cmd statusbar collapse")
    row = wait_node(lambda n: n.get("text") == first)
    click(row)
    wait_node(lambda n: n.get("text") == "查看待办")
    wait_node(lambda n: n.get("text") == first)
    with urlopen(phone.HOST + "/api/v1/todos") as response:
        assert next(i for i in json.load(response)["data"]["items"] if i["text"] == first)["completed"] is False
    phone.sh("input keyevent KEYCODE_BACK")
    row = wait_node(lambda n: n.get("text") == first and n.get("resource-id", "").endswith(":id/live_text"))
    _, top, _, bottom = phone.bounds(row)
    click(wait_node(lambda n: n.get("resource-id", "").endswith(":id/live_check")
                    and top <= sum(phone.bounds(n)[1::2]) / 2 <= bottom))
    wait_node(lambda n: n.get("text") == "今日待办 · 2")
    snap("desktop-after")
    with urlopen(phone.HOST + "/api/v1/todos") as response:
        items = json.load(response)["data"]["items"]
    assert next(i for i in items if i["text"] == first)["completed"] is True
    assert not any(n.get("text") == first for n in live_nodes())

    # The title must also navigate away from the already-open settings page.
    click(wait_node(lambda n: n.get("text") == "今日待办 · 2"))
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#todo-form')"), True, "daily page")
    # The form also exists in the identity-checking shell. Let the actual
    # public workspace list mount before focusing the input that belongs to it.
    phone.wait_value(lambda: phone.dom("""Array.from(document.querySelectorAll('#todo-items .daily-todo-text'))
        .some(n => n.textContent === '回复编辑的排期邮件')"""), True, "public todo list restored")
    assert phone.fill_web("#todo-text", "模拟器新增待办")
    phone.hide_keyboard()
    assert phone.tap_web("#todo-form button[type=submit]")
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text") == "今日待办 · 3")
    def added_once():
        with urlopen(phone.HOST + "/api/v1/todos") as response:
            return sum(item["text"] == "模拟器新增待办" for item in json.load(response)["data"]["items"])
    phone.wait_value(added_once, 1, "one new website todo on server")
    assert sum(c["method"] == "POST" and c["path"] == "/api/v1/todos" and c.get("text") == "模拟器新增待办"
               and 200 <= c["status"] < 300 for c in phone.fixture_calls()[public_start:]) == 1
    phone.report["public_grant"]["todo_created_once"] = True
    phone.save_report()
    # Select a configured tag, add from the widget, and verify the server-side association.
    tag = wait_node(lambda n: n.get("text") in ("工作", "更多"))
    if tag.get("text") == "更多":
        click(tag)
    click(wait_node(lambda n: n.get("text") == "工作"))
    wait_node(lambda n: n.get("text") == "今日待办 · 0")
    click(wait_node(lambda n: n.get("content-desc") == "新增待办"))
    field = wait_node(lambda n: n.get("class") == "android.widget.EditText")
    click(field)
    phone.sh("input text widget-tag-test")
    wait_node(lambda n: n.get("class") == "android.widget.EditText" and n.get("text") == "widget-tag-test")
    click(wait_node(lambda n: n.get("text") == "添加"))
    wait_node(lambda n: n.get("text") == "widget-tag-test")
    snap("widget-tagged-todo")
    with urlopen(phone.HOST + "/api/v1/todos") as response:
        added = next(i for i in json.load(response)["data"]["items"] if i["text"] == "widget-tag-test")
    with urlopen(phone.HOST + "/api/v1/todo-tags?ids=" + added["id"]) as response:
        assert json.load(response)["data"]["tags"][added["id"]] == "工作"
    def widget_control(*labels):
        return wait_node(lambda n: n.get("resource-id", "").endswith(":id/live_control") and n.get("text") in labels)
    def session():
        with urlopen(phone.HOST + "/api/v1/focus/current") as response:
            return json.load(response)["data"]["session"]
    click(widget_control("专注", "开始专注"))
    pause = widget_control("暂停")
    shared = session()
    assert shared["status"] == "running" and shared["id"] != focus_id
    snap("widget-running")
    click(pause)
    resume = widget_control("继续")
    paused = session()
    assert paused["id"] == shared["id"] and paused["status"] == "paused" and paused["version"] > shared["version"]
    snap("widget-paused")
    click(resume)
    widget_control("暂停")
    resumed = session()
    assert resumed["id"] == shared["id"] and resumed["status"] == "running" and resumed["version"] > paused["version"]
    phone.sh("cmd statusbar expand-notifications")
    notification_action(runner, "专注 · 已专注", "结束", "widget-focus-finish")
    phone.wait_value(finished, True, "widget session ended by notification")
    phone.sh("cmd statusbar collapse")
    widget_control("专注", "开始专注")
    phone.report["online_focus"] = {"one_session":True, "versions":[shared["version"], paused["version"], resumed["version"]],
                                     "ended_from_notification":True}
    phone.save_report()
    # Keep the fixture on loopback; cutting the tunnel emulates loss of connectivity.
    disconnect_device()
    cutoff = len(phone.fixture_calls())
    open_daily(wait_node(lambda n: n.get("text") == "今日待办 · 1"), "offline workspace opened")
    phone.wait_value(lambda: surface_prefs().find("./boolean[@name='stale']").get("value"), "true",
                     "refresh marked cached data offline")
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text", "").startswith("上次更新 "))
    offline_rows = snap("desktop-offline")
    assert any(n.get("text") == "今日待办 · 1" for n in offline_rows)
    assert any(n.get("text", "").startswith("上次更新 ") for n in offline_rows)
    assert any(n.get("text") == "widget-tag-test" for n in offline_rows)
    assert not phone.fixture_calls()[cutoff:], "device reached fixture while offline"
    click(wait_node(lambda n: n.get("text", "").startswith("今日专注")))
    click(wait_node(lambda n: n.get("text") == "开始离线专注"))
    wait_node(lambda n: n.get("text") == "仅本机")
    assert finished()
    snap("widget-local-only")
    phone.sh("cmd statusbar expand-notifications")
    notification_action(runner, "专注 · 已专注", "结束", "offline-focus")
    phone.sh("cmd statusbar collapse")
    phone.set_network(True)
    phone.wait_value(lambda: sum(c["path"] == "/api/v1/focus/records" and c["status"] == 200
                                 for c in phone.fixture_calls()) == 2, True, "offline focus submitted")

    assert finished()
    # The compact footer has its own one-tap offline path, separate from the legacy dialog.
    disconnect_device()
    click(widget_control("专注", "开始专注"))
    wait_node(lambda n: n.get("text") == "仅本机")
    click(widget_control("暂停"))
    widget_control("继续")
    assert finished()
    click(wait_node(lambda n: n.get("text") == "仅本机"))
    click(wait_node(lambda n: n.get("text") == "结束"))
    widget_control("专注", "开始专注")
    phone.set_network(True)
    def posted_records():
        return [c["id"] for c in phone.fixture_calls() if c["path"] == "/api/v1/focus/records" and c["status"] == 200]
    phone.wait_value(lambda: len(posted_records()), 3, "direct offline session reconciled once")
    assert len(set(posted_records())) == 3 and finished()
    phone.report["offline_focus"] = {"remote_idle":True, "new_records":2, "entry_points":["dialog","footer"]}
    phone.save_report()
    # Switch this same isolated Worker to authenticated mode. Its server-side fixture supplies
    # the synthetic session. The actual WebView fetch bridge must lock the launcher.
    open_daily(wait_node(lambda n: n.get("text") == "今日待办 · 1"), "daily before logout")
    def login():
        with urlopen(Request(phone.HOST + "/__widget_login", method="POST")) as response:
            assert response.status == 204
    login()
    owner = phone.dom("fetch('/api/v1/auth/me').then(r=>r.json()).then(x=>x.data.login && x.data.recordingScope)")
    assert re.fullmatch("[0-9a-f]{64}", owner)
    phone.sh("input keyevent KEYCODE_HOME")
    open_daily(launcher(), "signed in before logout")
    assert phone.dom("fetch('/api/v1/auth/sign-out',{method:'POST',headers:{'X-Public-Business':'1'}}).then(r=>r.status)") == 200
    phone.sh("input keyevent KEYCODE_HOME")
    launcher(locked=True)
    assert not any(n.get("text") in ("widget-tag-test", "工作", "＋待办", "＋", first) for n in live_nodes())
    snap("desktop-locked")
    assert_locked_shade("notification-locked")
    login()
    open_daily(launcher(locked=True), "same owner")
    phone.sh("input keyevent KEYCODE_HOME")
    launcher()
    snap("desktop-restored")
    # Expire the actual synthetic session while the pause button is visible.
    # No WebView logout signal: the native focus worker must hide both surfaces.
    focus = {"id":str(uuid4()), "todo_id":added["id"], "todo_text":"合成过期专注"}
    expected = dict(focus, status="running", planned_seconds=1500)
    with urlopen(Request(phone.HOST + "/api/v1/focus/sessions",
                         data=json.dumps(dict(focus, planned_minutes=25)).encode(),
                         headers={"Origin":phone.HOST, "X-Public-Business":"1", "Content-Type":"application/json"})) as response:
        assert expected.items() <= json.load(response)["data"].items(), "protected focus creation failed"
    open_daily(launcher(), "daily before expiry")
    verify_focus(owner, expected)
    # The planned end is watched by an alarm that also runs in Doze. It never needs to fire here.
    phone.wait_value(lambda: "FOCUS_DUE" in phone.sh("dumpsys alarm"), True, "end of the timed focus is scheduled")
    phone.report["protected_focus"] = {"running":True, "native_owner_and_session_match":True, "notification":7914}
    phone.save_report()
    phone.sh("input keyevent KEYCODE_HOME")
    launcher()
    phone.sh("cmd statusbar expand-notifications")
    # Prove the full title and pause action in the same SystemUI row before expiring.
    # A separate text-only probe misses collapsed groups and can read the launcher.
    def expire():
        assert has_notice(7914), "protected focus disappeared before expiry"
        with urlopen(Request(phone.HOST + "/__widget_expire", method="POST")) as response:
            assert response.status == 204
    since = len(phone.fixture_calls())
    notification_action(runner, "合成过期专注 · 剩余时间", "暂停", "expiry-before", before_click=expire)
    phone.wait_value(lambda: any(c["path"] == "/api/v1/auth/me" and c["status"] == 401
                                 for c in phone.fixture_calls()[since:]), True, "expired session rejected")
    assert_locked_shade("notification-expired")
    snap("desktop-expired")
    phone.report["widget_login"] = {"web_commit": os.environ["WEB_COMMIT"], "synthetic_session": "loopback",
                                    "logout_hidden": True, "same_owner_restored": True, "expired_focus_hidden": True}
    phone.save_report()
    candidate_recording(login, focus["id"])


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    finally:
        (OUT / "synthetic-requests.json").write_text(json.dumps(phone.fixture_calls(), ensure_ascii=False))
        snap("last-screen")
        (OUT / "logcat.txt").write_text(phone.adb("logcat", "-d", "-t", "2000"))

"""Tap the actual launcher RemoteViews and check the fixture and notification shade."""
import base64
import json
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


def snap(name):
    (OUT / (name + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
    phone.ui_nodes(save_as=name)


def wait_node(matches):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        for node in phone.ui_nodes():
            if matches(node):
                return node
    raise AssertionError("Expected control missing on emulator")


def click(node):
    l, t, r, b = phone.bounds(node)
    phone.tap((l + r) // 2, (t + b) // 2)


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


def notification_action(runner, title_prefix, action, screenshot=None):
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        nodes = shade_nodes(runner)
        # Android can collapse both the app's notification group and its individual child.
        # Search inside the smallest row containing this title before considering its parent.
        for row in reversed(nodes):
            if not row.get("resource-id", "").endswith("/expandableNotificationRow"):
                continue
            children = list(row.iter("node"))
            if not any(n.get("text", "").startswith(title_prefix) for n in children):
                continue
            control = next((n for n in children if n.get("text") == action), None)
            if control is not None:
                if screenshot:
                    (OUT / (screenshot + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
                    ET.ElementTree(nodes[0]).write(OUT / (screenshot + ".xml"), encoding="utf-8")
                click(control)
                return
            expand = next((n for n in children if n.get("resource-id") == "android:id/expand_button"
                           and n.get("content-desc") == "展开"), None)
            if expand is not None:
                click(expand)
                break
    raise AssertionError(f"Notification action missing: {title_prefix}, {action}")


def assert_locked_shade(name):
    phone.sh("cmd statusbar expand-notifications")
    wait_node(lambda n: "请回 App 登录后查看" in n.get("text",""))
    visible = " ".join(n.get("text","") + " " + n.get("content-desc","") for n in phone.ui_nodes())
    for stale in ("widget-tag-test", "合成过期专注", "模拟器新增待办", "回复编辑", "＋待办", "开始专注"):
        assert stale not in visible, (name, stale)
    snap(name)
    phone.sh("cmd statusbar collapse")


def main(apk, debug_apk, tests):
    OUT.mkdir(parents=True, exist_ok=True)
    badging = (OUT / "apk-badging.txt").read_text()
    phone.PKG = re.search(r"^package: name='([^']+)'", badging, re.M)[1]
    phone.prepare_phone()
    phone.sh("wm size 1080x1920")
    phone.sh("wm density 360")
    phone.adb("install", "-r", apk)
    phone.adb("install", "-r", debug_apk)
    phone.adb("install", "-r", "-t", tests)
    runner = re.search(r"instrumentation:(\S+/androidx.test.runner.AndroidJUnitRunner)",
                       phone.sh("pm list instrumentation"))[1]
    result = phone.sh(f"am instrument -w -e class xyz.haoduoyu.personal.live.TodayWidgetDeviceTest {runner}")
    (OUT / "instrumentation.txt").write_text(result)
    assert "OK (1 test)" in result, result
    phone.set_network(True)
    recovery = phone.sh(f"am instrument -w -e class xyz.haoduoyu.personal.live.SurfaceRecoveryTest {runner}")
    (OUT / "surface-recovery.txt").write_text(recovery)
    assert "OK (1 test)" in recovery, recovery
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
    phone.launch("widget", extra=phone.HOST)
    assert not phone.report["failures"]
    timestamp = (Path(apk).parent / "build-time.txt").read_text().strip()
    local = datetime.fromisoformat(timestamp.replace("Z","+00:00")).astimezone(ZoneInfo("Asia/Shanghai"))
    # Since 5.2.4: the App no longer appends "发布于 …（北京时间）"; the website alone writes the label.
    assert local.year >= 2026
    phone.wait_value(lambda: phone.dom("(t => t.includes('5.3.2') && !t.includes('发布于') && !t.includes('构建于'))"
                                      "(document.querySelector('.mobile-build-info')?.textContent || '')"),
                     True, "version label without release time")
    snap("app-version-time")
    phone.dom("document.querySelector('[data-nav=settings]').click()")
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#android-today-settings')"), True, "settings")
    phone.dom("document.querySelector('#android-today-settings button').click()")
    click(wait_node(lambda n: n.get("clickable") == "true" and (
        any(word in n.get("text", "").lower() for word in ("自动添加", "添加到", "add automatically"))
        or n.get("resource-id", "").endswith((":id/add_button", ":id/place_automatically")))))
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

    wait_node(lambda n: "今日待办 · 3" in n.get("text", ""))
    if not any(first in n.get("text", "") and "回复编辑" in n.get("text", "") for n in phone.ui_nodes()):
        buttons = [n for n in phone.ui_nodes() if "expand_button" in n.get("resource-id", "")]
        if buttons:
            click(buttons[-1])
    wait_node(lambda n: first in n.get("text", ""))
    snap("notification")
    phone.sh("cmd statusbar collapse")
    row = wait_node(lambda n: n.get("text") == first)
    click(row)
    wait_node(lambda n: n.get("text") == "今日待办 · 2")
    snap("desktop-after")
    with urlopen(phone.HOST + "/api/v1/todos") as response:
        items = json.load(response)["data"]["items"]
    assert next(i for i in items if i["text"] == first)["completed"] is True
    assert not any(n.get("text") == first for n in phone.ui_nodes())

    # The title must also navigate away from the already-open settings page.
    click(wait_node(lambda n: n.get("text") == "今日待办 · 2"))
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#todo-form')"), True, "daily page")
    assert phone.fill_web("#todo-text", "模拟器新增待办")
    phone.hide_keyboard()
    assert phone.tap_web("#todo-form button[type=submit]")
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text") == "今日待办 · 3")
    # Select a configured tag, add from the widget, and verify the server-side association.
    nodes = phone.ui_nodes()
    if not any(n.get("text") == "工作" for n in nodes):
        click(wait_node(lambda n: n.get("text") == "更多"))
    click(wait_node(lambda n: n.get("text") == "工作"))
    wait_node(lambda n: n.get("text") == "今日待办 · 0")
    click(wait_node(lambda n: n.get("text") == "＋待办"))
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
    # Keep the fixture on loopback; cutting the tunnel emulates loss of connectivity.
    phone.set_network(False)
    click(wait_node(lambda n: n.get("text") == "今日待办 · 1"))
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text", "").startswith("上次更新 "))
    assert any(n.get("text") == "今日待办 · 1" for n in phone.ui_nodes())
    snap("desktop-offline")
    click(wait_node(lambda n: n.get("text", "").startswith("今日专注")))
    click(wait_node(lambda n: n.get("text") == "开始离线专注"))
    phone.sh("cmd statusbar expand-notifications")
    notification_action(runner, "专注 · 已专注", "结束", "offline-focus")
    phone.sh("cmd statusbar collapse")
    phone.set_network(True)
    phone.wait_value(lambda: sum(c["path"] == "/api/v1/focus/records" and c["status"] == 200
                                 for c in phone.fixture_calls()) == 2, True, "offline focus submitted")

    # Switch this same isolated Worker to #422 login. Its server-side fixture supplies
    # the synthetic session. The actual WebView fetch bridge must lock the launcher.
    click(wait_node(lambda n: n.get("text") == "今日待办 · 1"))
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#todo-form')"), True, "daily before logout")
    def login():
        with urlopen(Request(phone.HOST + "/__widget_login", method="POST")) as response:
            assert response.status == 204
    login()
    assert phone.dom("fetch('/api/v1/auth/me').then(r=>r.json()).then(x=>x.data.login && x.data.recordingScope.length===64)")
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text") == "今日待办 · 4")
    click(wait_node(lambda n: n.get("text") == "今日待办 · 4"))
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#todo-form')"), True, "signed in before logout")
    assert phone.dom("fetch('/api/v1/auth/sign-out',{method:'POST',headers:{'X-Public-Business':'1'}}).then(r=>r.status)") == 200
    phone.sh("input keyevent KEYCODE_HOME")
    locked = wait_node(lambda n: "请回 App 登录后查看" in n.get("text",""))
    assert not any(n.get("text") in ("widget-tag-test", "工作", "＋待办", first) for n in phone.ui_nodes())
    snap("desktop-locked")
    assert_locked_shade("notification-locked")
    login()
    click(locked)
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#todo-form')"), True, "same owner")
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text") == "今日待办 · 4")
    snap("desktop-restored")
    # Expire the actual synthetic session while the pause button is visible.
    # No WebView logout signal: the native focus worker must hide both surfaces.
    with urlopen(Request(phone.HOST + "/api/v1/focus/sessions",
                         data=json.dumps({"id":str(uuid4()), "todo_id":added["id"], "todo_text":"合成过期专注",
                                          "planned_minutes":25}).encode(),
                         headers={"Origin":phone.HOST, "X-Public-Business":"1", "Content-Type":"application/json"})):
        pass
    click(wait_node(lambda n: n.get("text") == "今日待办 · 4"))
    phone.wait_value(lambda: phone.dom("!!document.querySelector('#todo-form')"), True, "daily before expiry")
    phone.sh("input keyevent KEYCODE_HOME")
    phone.sh("cmd statusbar expand-notifications")
    phone.wait_value(lambda: any("合成过期专注" in n.get("text","") for n in shade_nodes(runner)),
                     True, "protected focus shown")
    with urlopen(Request(phone.HOST + "/__widget_expire", method="POST")) as response:
        assert response.status == 204
    since = len(phone.fixture_calls())
    notification_action(runner, "合成过期专注 · 剩余时间", "暂停", "expiry-before")
    phone.wait_value(lambda: any(c["path"] == "/api/v1/auth/me" and c["status"] == 401
                                 for c in phone.fixture_calls()[since:]), True, "expired session rejected")
    assert_locked_shade("notification-expired")
    wait_node(lambda n: "请回 App 登录后查看" in n.get("text",""))
    snap("desktop-expired")
    phone.report["widget_login"] = {"web_commit": "3a976d38", "synthetic_session": "loopback",
                                    "logout_hidden": True, "same_owner_restored": True, "expired_focus_hidden": True}
    phone.save_report()


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    finally:
        (OUT / "synthetic-requests.json").write_text(json.dumps(phone.fixture_calls(), ensure_ascii=False))
        snap("last-screen")
        (OUT / "logcat.txt").write_text(phone.adb("logcat", "-d", "-t", "2000"))

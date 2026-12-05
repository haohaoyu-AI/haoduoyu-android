"""Tap the actual launcher RemoteViews and check the fixture and notification shade."""
import json
import re
import subprocess
import sys
import time
from pathlib import Path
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
    result = phone.sh(f"am instrument -w {runner}")
    (OUT / "instrumentation.txt").write_text(result)
    assert "OK (1 test)" in result, result
    phone.set_network(True)
    focus_id = str(uuid4())
    with urlopen(Request(phone.HOST + "/api/v1/focus/sessions",
                         data=json.dumps({"id":focus_id, "todo_text":"跨设备合成专注", "planned_minutes":25}).encode(),
                         headers={"Origin":phone.HOST, "X-Public-Business":"1", "Content-Type":"application/json"})):
        pass
    phone.launch("widget", extra=phone.HOST)
    assert not phone.report["failures"]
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
    wait_node(lambda n: "跨设备合成专注" in n.get("text", ""))
    snap("focus-notification")
    # Capture both persistent notifications.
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
    # Keep the fixture on loopback; cutting the tunnel emulates loss of connectivity.
    phone.set_network(False)
    click(wait_node(lambda n: n.get("text") == "今日待办 · 3"))
    phone.sh("input keyevent KEYCODE_HOME")
    wait_node(lambda n: n.get("text", "").startswith("上次更新 "))
    assert any(n.get("text") == "今日待办 · 3" for n in phone.ui_nodes())
    snap("desktop-offline")


if __name__ == "__main__":
    try:
        main(*sys.argv[1:])
    finally:
        snap("last-screen")
        (OUT / "logcat.txt").write_text(phone.adb("logcat", "-d", "-t", "2000"))

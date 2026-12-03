"""Compare PR base and head with separate app identities on the same emulator and isolated website."""
from contextlib import contextmanager
import argparse
import json
import re
import subprocess
import time
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen

import cold_start as metrics
import pwa_parity as phone

OUT = Path("validation/cold-start")
BASE_PACKAGE = "xyz.haoduoyu.personal.pwashell"
HEAD_PACKAGE = phone.PKG


def capture(label, online, fallback=False, expected=()):
    phone.sh(f"am force-stop {phone.PKG}")
    phone.set_network(online)
    # The PR base intercepts requests when Android has no network. Keep its original
    # adb tunnel configuration. The live candidate must also lose the website socket.
    if not online and label.startswith("base-"):
        phone.adb("reverse", "tcp:8797", "tcp:8797")
    result = phone.launch(label, phone.HOST, fallback=fallback, first_frame=True, observe_today=label.startswith("base-"))
    if phone.report["failures"]:
        raise RuntimeError(phone.report["failures"])
    if label.endswith("-first-online"):
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            with urlopen(phone.HOST + "/__calls", timeout=3) as response:
                calls = json.load(response)
            if any(c["method"] == "GET" and c["path"].startswith("/api/v1/todos?") and c["status"] == 200 for c in calls):
                break
            time.sleep(0.3)
        else:
            raise RuntimeError(f"{label}: website did not read today's empty list: {calls}")
    if expected:
        wait_for_records(expected)
    events = phone.adb("logcat", "-d", "-s", "ActivityTaskManager:I")
    drawn = re.search(r"Fully drawn .*?PwaShellActivity: \+(?:(\d+)s)?(\d+)ms", events)
    result.update(fully_drawn_ms=metrics.millis(drawn), sockets=metrics.sockets(metrics.app_uid()),
                  webview_mappings=metrics.webview_mappings(phone.PKG))
    phone.ui_nodes(save_as=label)
    (OUT / (label + "-settled.png")).write_bytes(subprocess.check_output(["adb","exec-out","screencap","-p"]))
    phone.save_report()


def wait_for_records(expected):
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        rows = phone.dom("Array.from(document.querySelectorAll('#todo-items .daily-todo-text'), n=>n.textContent)")
        if all(item in rows for item in expected):
            return
        time.sleep(0.3)
    raise RuntimeError(f"expected {expected}, saw {rows}")


def seed(label):
    for i in range(3):
        value = f"cold-{label}-{i}"
        assert phone.fill_web("#todo-text", value)
        phone.hide_keyboard()
        assert phone.tap_web("#todo-form button[type=submit]")
        wait_for_records([value])


@contextmanager
def empty_workspace(label):
    dataset = OUT / "empty.json"
    dataset.write_text(json.dumps({key: [] for key in ("todos_today", "notes_today", "notes_yesterday", "future")}))
    command = ["node", ".github/scripts/pwa_fixture_server.mjs", "web", "web/public", str(dataset), "8797"]
    with (OUT / (label + "-fixture.log")).open("w") as log:
        worker = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(60):
                if worker.poll() is not None:
                    raise RuntimeError("fixture exited before becoming ready")
                try:
                    with urlopen(phone.HOST + "/__fixture", timeout=2) as response:
                        assert json.load(response)["todos"] == []
                    break
                except URLError:
                    time.sleep(1)
            else:
                raise RuntimeError("fixture did not start")
            yield
        finally:
            if worker.poll() is None:
                with urlopen(phone.HOST + "/__calls", timeout=5) as response:
                    (OUT / (label + "-requests.json")).write_bytes(response.read())
            worker.terminate()
            worker.wait(timeout=15)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    phone.OUT = OUT
    phone.prepare_phone()
    # Reading process mappings and sockets needs root again after the locale reboot.
    phone.adb("root")
    phone.adb("wait-for-device")
    phone.sh("wm size 720x1600")
    phone.sh("wm density 320")
    old_drafts = {"#todo-text": "cold-old-today-draft", "#todo-future-text": "cold-old-future-draft"}
    for label, apk, package in (("base", args.before, BASE_PACKAGE), ("head", args.after, HEAD_PACKAGE)):
        phone.PKG = metrics.PKG = package
        with empty_workspace(label):
            phone.adb("install", apk, timeout=240)
            capture(label+"-first-offline", False, fallback=label=="head")
            capture(label+"-first-online", True)
            if label == "head":
                phone.wait_for_worker()
            seed(label)
            records = [f"cold-{label}-{i}" for i in range(3)]
            capture(label+"-cached-offline", False, expected=records)
            capture(label+"-cached-online", True, expected=records)
            if label == "base":
                assert phone.fill_web("#todo-text", old_drafts["#todo-text"])
                phone.hide_keyboard()
                assert phone.tap_web(".todo-page-tab[data-panel=future]")
                assert phone.fill_web("#todo-future-text", old_drafts["#todo-future-text"])
                phone.hide_keyboard()
                phone.sh(f"am force-stop {BASE_PACKAGE}")
            else:
                for installed in (BASE_PACKAGE, HEAD_PACKAGE):
                    component = phone.sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN "
                                         f"-c android.intent.category.LAUNCHER {installed}").strip().splitlines()[-1]
                    assert component == f"{installed}/{phone.LAUNCHER}", component
                assert phone.dom("document.querySelector('#todo-text').value") == ""
                assert phone.tap_web(".todo-page-tab[data-panel=future]")
                assert phone.dom("document.querySelector('#todo-future-text').value") == ""
                phone.sh(f"am force-stop {HEAD_PACKAGE}")
                phone.PKG = metrics.PKG = BASE_PACKAGE
                capture("base-coinstalled-offline", False, expected=[f"cold-base-{i}" for i in range(3)])
                assert phone.dom("document.querySelector('#todo-text').value") == old_drafts["#todo-text"]
                assert phone.tap_web(".todo-page-tab[data-panel=future]")
                assert phone.dom("document.querySelector('#todo-future-text').value") == old_drafts["#todo-future-text"]
                phone.ui_nodes(save_as="base-coinstalled-future")
                phone.report["coexistence"] = {"launchers": [BASE_PACKAGE, HEAD_PACKAGE],
                                               "old_unsent_drafts": old_drafts, "head_drafts_empty": True}
                phone.save_report()
            with urlopen(phone.HOST + "/__calls", timeout=5) as response:
                assert all(c.get("text") not in old_drafts.values() for c in json.load(response))


if __name__ == "__main__":
    try:
        main()
    finally:
        (OUT / "process-exits.txt").write_text(phone.sh("dumpsys activity exit-info " + phone.PKG))
        (OUT / "last-logcat.txt").write_text(phone.adb("logcat","-d"))
        phone.ui_nodes(save_as="last-screen")
        phone.save_report()

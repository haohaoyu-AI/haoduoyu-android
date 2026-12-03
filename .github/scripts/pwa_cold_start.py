"""Compare PR base and head with the same emulator, signing key and isolated website."""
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
    metrics.PKG = phone.PKG
    phone.prepare_phone()
    # Reading process mappings and sockets needs root again after the locale reboot.
    phone.adb("root")
    phone.adb("wait-for-device")
    phone.sh("wm size 720x1600")
    phone.sh("wm density 320")
    for label, apk in (("base", args.before), ("head", args.after)):
        with empty_workspace(label):
            phone.adb("uninstall", phone.PKG, check=False)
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
                # A real unsent note proves the local website profile survives the update.
                draft = "cold-upgrade-local-draft"
                assert phone.tap_web(".mobile-nav-item[data-nav=notes]")
                assert phone.tap_web("[data-notes-action=new]")
                assert phone.type_note(draft)
                phone.hide_keyboard()
                assert phone.tap_web(".mobile-nav-item[data-nav=todos]")
                assert phone.tap_web(".mobile-nav-item[data-nav=notes]")
                assert phone.recover_note(draft)
                # Wait for the website's normal durable draft flush before replacing the process.
                phone.dom("""(async () => {
                    const writes = [];
                    window.dispatchEvent(new CustomEvent('haoduoyu:before-refresh', {detail:{
                        waitUntil:p=>writes.push(p), onFailure:()=>{}
                    }}));
                    await Promise.all(writes);
                    return true;
                })()""")
                phone.adb("install", "-r", args.after)
                capture("upgrade-online", True, expected=records)
                phone.wait_for_worker()
                capture("upgrade-cached-offline", False, expected=records)
                assert phone.tap_web(".mobile-nav-item[data-nav=notes]")
                assert phone.recover_note(draft), "local note draft missing after same-signature upgrade"
                with urlopen(phone.HOST + "/__calls", timeout=3) as response:
                    assert all(call.get("text") != draft for call in json.load(response)), "unsubmitted note reached fixture"
                phone.report["upgrade_local_draft"] = "recovered offline; no server write"
                phone.save_report()


if __name__ == "__main__":
    try:
        main()
    finally:
        (OUT / "process-exits.txt").write_text(phone.sh("dumpsys activity exit-info " + phone.PKG))
        (OUT / "last-logcat.txt").write_text(phone.adb("logcat","-d"))
        phone.ui_nodes(save_as="last-screen")
        phone.save_report()

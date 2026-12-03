"""Compare PR base and head with the same emulator, signing key and isolated website."""
import argparse
import json
import re
import subprocess
import time
from pathlib import Path

import cold_start as metrics
import pwa_parity as phone

OUT = Path("validation/cold-start")


def capture(label, online, fallback=False, expected=()):
    phone.sh(f"am force-stop {phone.PKG}")
    phone.set_network(online)
    result = phone.launch(label, phone.HOST, fallback=fallback, first_frame=True)
    # Record the unchanged PR base as observed. A failure on the candidate or upgrade blocks the PR.
    if result["page_ready_ms"] is None:
        if label == "base-cached-offline":
            phone.report.setdefault("base_observations", []).append(phone.report["failures"].pop())
            phone.ui_nodes(save_as=label)
            (OUT / (label + "-settled.png")).write_bytes(subprocess.check_output(["adb","exec-out","screencap","-p"]))
            phone.save_report()
            return
        raise RuntimeError(phone.report["failures"])
    if expected:
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            rows = phone.dom("Array.from(document.querySelectorAll('#todo-items .daily-todo-text'), n=>n.textContent)")
            if all(item in rows for item in expected):
                break
            time.sleep(0.3)
        else:
            raise RuntimeError(f"{label}: expected {expected}, saw {rows}")
    events = phone.adb("logcat", "-d", "-s", "ActivityTaskManager:I")
    drawn = re.search(r"Fully drawn .*?PwaShellActivity: \+(?:(\d+)s)?(\d+)ms", events)
    result.update(fully_drawn_ms=metrics.millis(drawn), sockets=metrics.sockets(metrics.app_uid()),
                  webview_mappings=metrics.webview_mappings(phone.PKG))
    phone.ui_nodes(save_as=label)
    (OUT / (label + "-settled.png")).write_bytes(subprocess.check_output(["adb","exec-out","screencap","-p"]))
    phone.save_report()


def seed(label):
    for i in range(3):
        value = f"cold-{label}-{i}"
        assert phone.fill_web("#todo-text", value)
        phone.hide_keyboard()
        assert phone.tap_web("#todo-form button[type=submit]")
        assert phone.wait_for_labels([value])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    phone.OUT = OUT
    metrics.PKG = phone.PKG
    phone.adb("root")
    phone.adb("wait-for-device")
    phone.sh("wm size 1080x2500")
    phone.sh("wm density 480")
    phone.sh("cmd alarm set-timezone Asia/Shanghai")
    for label, apk in (("base", args.before), ("head", args.after)):
        phone.adb("uninstall", phone.PKG, check=False)
        phone.adb("install", apk, timeout=240)
        capture(label+"-first-offline", False, fallback=label=="head")
        capture(label+"-first-online", True)
        if label == "head":
            assert phone.dom("navigator.serviceWorker.ready.then(r=>r.active.scriptURL)") == phone.HOST+"/sw.js"
        seed(label)
        records = [f"cold-{label}-{i}" for i in range(3)]
        capture(label+"-cached-offline", False, expected=records)
        capture(label+"-cached-online", True, expected=records)
        if label == "base":
            # A browser-profile marker can never come back from the fixture server.
            phone.dom("localStorage.setItem('synthetic-upgrade','base-profile')")
            phone.adb("install", "-r", args.after)
            capture("upgrade-online", True, expected=records)
            assert phone.dom("localStorage.getItem('synthetic-upgrade')") == "base-profile"
            assert phone.dom("navigator.serviceWorker.ready.then(r=>r.active.scriptURL)") == phone.HOST+"/sw.js"
            capture("upgrade-cached-offline", False, expected=records)


if __name__ == "__main__":
    try:
        main()
    finally:
        (OUT / "last-logcat.txt").write_text(phone.adb("logcat","-d","-t","1000"))
        phone.ui_nodes(save_as="last-screen")
        phone.save_report()

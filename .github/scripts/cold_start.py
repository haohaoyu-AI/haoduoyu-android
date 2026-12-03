#!/usr/bin/env python3
"""Cold-start evidence for the launcher entry on a real Android emulator.

The PR base build ("before") and this head ("after") are built on the same runner with
the same debug key. Each one is installed fresh, then cold-started offline and online,
first without local records and then with three synthetic todos typed through quick
capture. The base install is also upgraded in place to the head build to check that
local records survive. No build is ever authorized to sync, so nothing is sent to the
production website.

Output: screenshots, UI dumps, launch timings and a summary (JSON and Markdown).
"""
import argparse
import json
import os
import re
import statistics
import subprocess
import sys
import time
import xml.etree.ElementTree as ET
from pathlib import Path

PKG = "xyz.haoduoyu.personal.paritypreview"
ACT = PKG + "/xyz.haoduoyu.personal.NativeWorkbenchActivity"
QUICK_TODO = "xyz.haoduoyu.personal.QUICK_TODO"
SEEDS = ["Synthetic todo A", "Synthetic todo B", "Synthetic todo C"]
# The head build explains a fresh install; the base build is only recorded as found.
FIRST_RUN = ["这台手机还没有好多鱼记录", "从网页版读取已有记录"]
OUT = Path("validation/cold-start")
SCREEN = [1080, 2400]
failures = []
results = []


def adb(*args, check=True, timeout=90):
    run = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and run.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed ({run.returncode}): {run.stdout}{run.stderr}")
    return run.stdout


def sh(command, check=True, timeout=90):
    return adb("shell", command, check=check, timeout=timeout)


def log(message):
    print(f"[cold-start] {message}", flush=True)


def default_network():
    found = re.search(r"Active default network:\s*(\S+)", sh("dumpsys connectivity", check=False))
    return found.group(1) if found else "unknown"


def set_network(online):
    if online:
        sh("cmd connectivity airplane-mode disable", check=False)
        sh("svc wifi enable", check=False)
        sh("svc data enable", check=False)
    else:
        sh("cmd connectivity airplane-mode enable", check=False)
        sh("svc wifi disable", check=False)
        sh("svc data disable", check=False)
    deadline = time.time() + 60
    network = default_network()
    while time.time() < deadline:
        network = default_network()
        if network != "unknown" and (network != "none") == online:
            break
        time.sleep(1)
    else:
        failures.append(f"network did not become {'online' if online else 'offline'} (default network {network})")
    time.sleep(2)
    log(f"network {'online' if online else 'offline'}: default network {network}")
    return network


def screencap(name):
    path = OUT / f"{name}.png"
    path.write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)
    return str(path)


def ui_nodes(save_as=None):
    for _ in range(5):
        dumped = subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"],
                                capture_output=True, text=True, timeout=60)
        if "dumped" in dumped.stdout:
            raw = adb("exec-out", "cat", "/sdcard/ui.xml")
            if save_as:
                (OUT / f"{save_as}.xml").write_text(raw, encoding="utf-8")
            try:
                return list(ET.fromstring(raw).iter("node"))
            except ET.ParseError:
                pass
        time.sleep(1)
    return []


def labels(nodes):
    seen = []
    for node in nodes:
        for value in (node.get("text") or "", node.get("content-desc") or ""):
            value = value.strip()
            if value and value not in seen:
                seen.append(value)
    return seen


def find(nodes, text=None, desc=None, cls=None, contains=False):
    """Return the first matching node or None. Compare the result with None: an
    ElementTree leaf (an EditText, a text row) has no children and is falsy."""
    for node in nodes:
        if text is not None:
            value = node.get("text") or ""
            if (text in value) if contains else (value == text):
                return node
        if desc is not None and (node.get("content-desc") or "") == desc:
            return node
        if cls is not None and node.get("class") == cls:
            return node
    return None


def tap(node):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    sh(f"input tap {(x1 + x2) // 2} {(y1 + y2) // 2}")


def wait_for(predicate, seconds=20):
    deadline = time.time() + seconds
    nodes = []
    while time.time() < deadline:
        nodes = ui_nodes()
        if predicate(nodes):
            return nodes
        time.sleep(0.5)
    return None


def app_uid():
    # "package:<name> uid:<uid>"; Android 12+ dumpsys prints appId= where older releases printed userId=.
    for line in sh(f"pm list packages -U {PKG}", check=False).splitlines():
        found = re.match(rf"package:{re.escape(PKG)}\s+uid:(\d+)", line.strip())
        if found:
            return int(found.group(1))
    found = re.search(r"\b(?:appId|userId)=(\d+)", sh(f"dumpsys package {PKG}", check=False))
    if found:
        return int(found.group(1))
    raise RuntimeError(f"could not read the uid of {PKG}")


def attempt(label, action, *args, **kwargs):
    """Run one step; on error record it and keep collecting evidence for the other steps."""
    try:
        return action(*args, **kwargs)
    except Exception as error:  # noqa: BLE001 - every step failure is reported, none is swallowed
        failures.append(f"{label}: {type(error).__name__}: {error}")
        log(f"{label} failed: {error!r}")
        try:
            screencap(f"error-{len(failures)}")
        except Exception:  # noqa: BLE001
            pass
        return None


def sockets(uid):
    count = 0
    for line in sh("cat /proc/net/tcp /proc/net/tcp6 /proc/net/udp /proc/net/udp6", check=False).splitlines():
        parts = line.split()
        if len(parts) > 7 and parts[0].endswith(":") and parts[7].isdigit() and int(parts[7]) == uid:
            count += 1
    return count


WEBVIEW_MAPS = "libwebviewchromium[.]so|libmonochrome|webview[^ ]*[.]apk|trichromelibrary"
CONTROL_PKG = "com.android.settings"
control_webview = []


def webview_mappings(package=PKG):
    """WebView implementation files mapped in a process, as unique "perms path" pairs.
    Every app inherits zygote's libwebviewchromium_loader.so and address reservation,
    so those are not matched. Returns None when the process is not running."""
    pid = sh(f"pidof {package}", check=False).strip().split()
    if not pid:
        return None
    found = set()
    for line in sh(f"grep -iE '{WEBVIEW_MAPS}' /proc/{pid[0]}/maps", check=False).splitlines():
        parts = line.split(None, 5)
        if len(parts) == 6:
            found.add(f"{parts[1]} {parts[5].strip()}")
    return sorted(found)


def measure_control():
    """The same WebView maps in a system app that shows no web page at start (Settings)."""
    sh(f"am force-stop {CONTROL_PKG}", check=False)
    sh(f"am start-activity -W -n {CONTROL_PKG}/.Settings", check=False)
    time.sleep(3)
    control_webview[:] = webview_mappings(CONTROL_PKG) or []
    sh(f"am force-stop {CONTROL_PKG}", check=False)
    log(f"control {CONTROL_PKG} WebView maps: {control_webview}")


def millis(match):
    if not match:
        return None
    seconds, ms = match.group(1), match.group(2)
    return int(seconds or 0) * 1000 + int(ms)


def cold_start(apk, scenario, runs, expect=(), forbid=()):
    """Force-stop, drop caches and launch from the launcher intent; return a summary row."""
    uid = app_uid()
    totals, drawn, states = [], [], []
    peak_sockets, webview, visible, first_shot, settled_shot = 0, None, [], None, None
    for run in range(runs):
        sh(f"am force-stop {PKG}")
        sh("sync; echo 3 > /proc/sys/vm/drop_caches", check=False)
        adb("logcat", "-c", check=False)
        time.sleep(1.5)
        started = sh(f"am start-activity -W -n {ACT} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
        if run == 0:
            first_shot = screencap(f"{apk}-{scenario}-first-frame")
        total = re.search(r"TotalTime:\s*(\d+)", started)
        state = re.search(r"LaunchState:\s*(\w+)", started)
        totals.append(int(total.group(1)) if total else None)
        states.append(state.group(1) if state else "?")
        watch_until = time.time() + (6 if run == 0 else 3)
        while time.time() < watch_until:
            peak_sockets = max(peak_sockets, sockets(uid))
            time.sleep(0.25)
        events = adb("logcat", "-d", "-v", "brief", "ActivityTaskManager:I", "*:S", check=False)
        drawn.append(millis(re.search(r"Fully drawn \S*NativeWorkbenchActivity: \+(?:(\d+)s)?(\d+)ms", events)))
        if run == 0:
            webview = webview_mappings()
            settled_shot = screencap(f"{apk}-{scenario}-settled")
            visible = labels(ui_nodes(save_as=f"{apk}-{scenario}-settled"))
    missing = [text for text in expect if not any(text in label for label in visible)]
    present = [text for text in forbid if any(text in label for label in visible)]
    clean = [t for t in totals if t is not None]
    full = [t for t in drawn if t is not None]
    row = {
        "apk": apk, "scenario": scenario, "launch_states": states,
        "total_time_ms": totals, "total_time_median_ms": statistics.median(clean) if clean else None,
        "fully_drawn_ms": drawn, "fully_drawn_median_ms": statistics.median(full) if full else None,
        "peak_app_sockets": peak_sockets, "webview_mappings": webview,
        "webview_beyond_control": sorted(set(webview or []) - set(control_webview)),
        "visible": visible[:60], "missing": missing, "unexpected": present,
        "first_frame": first_shot, "settled": settled_shot,
    }
    if missing:
        failures.append(f"{apk}/{scenario}: expected on screen but missing {missing}")
    if present:
        failures.append(f"{apk}/{scenario}: should not be on screen {present}")
    results.append(row)
    log(json.dumps({k: row[k] for k in ("apk", "scenario", "launch_states", "total_time_ms", "fully_drawn_ms",
                                        "peak_app_sockets", "webview_beyond_control", "missing")}, ensure_ascii=False))
    return row


def seed_todo(text):
    """Type a synthetic todo through the quick-capture shortcut, the same path a user takes."""
    sh(f"am force-stop {PKG}")
    sh(f"am start-activity -W -n {ACT} -a {QUICK_TODO}")
    def editor(n):
        found = find(n, desc="快记正文")
        return found if found is not None else find(n, cls="android.widget.EditText")
    nodes = wait_for(lambda n: editor(n) is not None, 25)
    if not nodes:
        failures.append(f"quick capture did not open for {text!r}")
        screencap(f"seed-failed-{len(failures)}")
        return
    tap(editor(nodes))
    time.sleep(0.5)
    sh("input text " + text.replace(" ", "%s"))
    time.sleep(1)
    if "mInputShown=true" in sh("dumpsys input_method", check=False):
        sh("input keyevent 4")
        time.sleep(1)
    saved = lambda n: find(n, text=text, contains=True) is not None and find(n, desc="快记正文") is None
    for attempt in range(2):
        save = find(ui_nodes(), text="保存")
        if save is not None:
            tap(save)
            if wait_for(saved, 15):
                log(f"seeded {text!r}")
                return
        # The keyboard may still cover the button: hide it and try once more.
        sh("input keyevent 4")
        time.sleep(1)
    failures.append(f"saved todo {text!r} did not appear in today's list")
    screencap(f"seed-failed-{len(failures)}")


def launcher_evidence(apk):
    entry = sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN "
               f"-c android.intent.category.LAUNCHER {PKG}", check=False).strip().splitlines()
    component = entry[-1].strip() if entry else ""
    if component != ACT:
        failures.append(f"{apk}: launcher entry resolves to {component!r}, expected {ACT}")
    sh(f"am force-stop {PKG}")
    sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    home = screencap(f"{apk}-launcher-home")
    width, height = SCREEN
    sh(f"input swipe {width // 2} {int(height * 0.85)} {width // 2} {int(height * 0.2)} 250")
    time.sleep(2.5)
    drawer = screencap(f"{apk}-launcher-apps")
    nodes = ui_nodes(save_as=f"{apk}-launcher-apps")
    icon = find(nodes, text="好多鱼原生·体验版")
    sh("input keyevent KEYCODE_HOME")
    return {"apk": apk, "launcher_component": component, "home": home, "drawer": drawer,
            "label_bounds": icon.get("bounds") if icon is not None else None}


def exercise(apk, path, runs):
    entries = []
    head = apk == "after"
    fresh = ["每日待办", *(FIRST_RUN if head else [])]
    cached_forbid = FIRST_RUN[:1] if head else []
    adb("uninstall", PKG, check=False)
    set_network(False)
    log(f"install {apk}: {adb('install', path, timeout=240).strip()}")
    attempt(f"{apk}/fresh-offline", cold_start, apk, "fresh-offline", runs, expect=fresh)
    set_network(True)
    attempt(f"{apk}/fresh-online", cold_start, apk, "fresh-online", runs, expect=fresh)
    set_network(False)
    for text in SEEDS:
        attempt(f"{apk}/seed {text}", seed_todo, text)
    attempt(f"{apk}/cached-offline", cold_start, apk, "cached-offline", runs,
            expect=["每日待办", *SEEDS], forbid=cached_forbid)
    set_network(True)
    attempt(f"{apk}/cached-online", cold_start, apk, "cached-online", runs,
            expect=["每日待办", *SEEDS], forbid=cached_forbid)
    set_network(False)
    entry = attempt(f"{apk}/launcher", launcher_evidence, apk)
    if entry:
        entries.append(entry)
    return entries


def summary_markdown(device, launchers):
    lines = ["## Cold start on an Android emulator", "",
             f"Device: {device}. Synthetic data only; sync was never authorized.", "",
             f"WebView maps in the control app {CONTROL_PKG}: {len(control_webview)}. The table counts the app's own maps and those beyond the control.", "",
             "| APK | Scenario | Launch | TotalTime ms (median, all) | Fully drawn ms (median) | App sockets | WebView maps (beyond control) | Missing |",
             "| --- | --- | --- | --- | --- | --- | --- | --- |"]
    for row in results:
        lines.append("| {apk} | {scenario} | {state} | {median} ({all}) | {drawn} | {sockets} | {webview} | {missing} |".format(
            apk=row["apk"], scenario=row["scenario"], state="/".join(sorted(set(row["launch_states"]))),
            median=row["total_time_median_ms"], all=", ".join(str(v) for v in row["total_time_ms"]),
            drawn=row["fully_drawn_median_ms"] if row["fully_drawn_median_ms"] is not None else "—",
            sockets=row["peak_app_sockets"],
            webview="—" if row["webview_mappings"] is None else f"{len(row['webview_mappings'])} ({len(row['webview_beyond_control'])})",
            missing=", ".join(row["missing"]) or "none"))
    lines += ["", "| APK | Launcher entry | App label bounds in drawer |", "| --- | --- | --- |"]
    for entry in launchers:
        lines.append(f"| {entry['apk']} | {entry['launcher_component']} | {entry['label_bounds']} |")
    lines += ["", "Failures: " + ("; ".join(failures) if failures else "none")]
    return "\n".join(lines) + "\n"


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    parser.add_argument("--runs", type=int, default=5)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    adb("root", check=False)
    time.sleep(3)
    adb("wait-for-device")
    # Keep "isn't responding" dialogs of a cold CI emulator out of the screenshots.
    sh("settings put global hide_error_dialogs 1", check=False)
    props = {key: sh(f"getprop {key}").strip() for key in
             ("ro.product.model", "ro.build.version.release", "ro.build.version.sdk", "ro.product.cpu.abi")}
    size = sh("wm size").strip()
    found = re.search(r"(\d+)x(\d+)", size)
    if found:
        SCREEN[:] = [int(found.group(1)), int(found.group(2))]
    density = sh("wm density").strip()
    device = (f"{props['ro.product.model']} emulator, Android {props['ro.build.version.release']} "
              f"(API {props['ro.build.version.sdk']}, {props['ro.product.cpu.abi']}), {size}, {density}, "
              f"GitHub-hosted ubuntu-latest runner with KVM and SwiftShader")
    log(device)

    attempt("control", measure_control)
    launchers = []
    launchers += attempt("before", exercise, "before", args.before, args.runs) or []

    # In-place upgrade from the base build keeps the records typed above.
    set_network(False)
    upgraded = attempt("upgrade install", adb, "install", "-r", args.after, timeout=240)
    if upgraded is not None:
        log(f"upgrade before -> after: {upgraded.strip()}")
        attempt("upgrade/cached-offline", cold_start, "upgrade", "cached-offline", max(3, args.runs // 2),
                expect=["每日待办", *SEEDS], forbid=FIRST_RUN[:1])

    launchers += attempt("after", exercise, "after", args.after, args.runs) or []
    set_network(True)
    if not any(row["apk"] == "after" for row in results):
        failures.append("the head build produced no cold-start results")

    # The base build is reported as found; only the head build is held to these rules.
    for row in results:
        if row["apk"] == "before":
            continue
        if row["webview_beyond_control"]:
            failures.append(f"{row['apk']}/{row['scenario']}: WebView files mapped beyond the control app: {row['webview_beyond_control']}")
        if row["peak_app_sockets"]:
            failures.append(f"{row['apk']}/{row['scenario']}: app opened {row['peak_app_sockets']} socket(s) without sync authorization")

    report = {"device": device, "seeds": SEEDS, "control_package": CONTROL_PKG, "control_webview_maps": control_webview,
              "results": results, "launchers": launchers, "failures": failures}
    (OUT / "summary.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    markdown = summary_markdown(device, launchers)
    (OUT / "summary.md").write_text(markdown, encoding="utf-8")
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write(markdown)
    print(markdown)
    if failures:
        sys.exit(1)


if __name__ == "__main__":
    main()

"""Signed 5.2.7 -> candidate, real mic service + loopback Worker. Only model replies are synthetic."""
import argparse
import hashlib
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
import voice_walkthrough as V
import pwa_parity as P

OUT = V.OUT = P.OUT = Path("validation/lecture-walkthrough")
P.report["lecture"] = {}
info = P.report["lecture"]
clock = "document.querySelector('.rl-clock-num')?.textContent"
status = "document.querySelector('.rl-clock small')?.textContent"
library = "document.querySelector('.rl-list')?.innerText || ''"


def screen(name):
    time.sleep(1)
    (OUT / (name + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))


def see(expression, value):
    return V.wait_for(lambda: P.dom(expression), lambda text: value in (text or ""), value, 90, .4)


def tap(selector):
    assert P.tap_web(selector), selector
    time.sleep(.5)


def click(action):
    tap('button[data-rl-action="' + action + '"]')


def version(expected, name):
    assert expected in P.sh("dumpsys package " + P.PKG + " | grep versionName")
    P.sh("am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:" + P.PKG)
    time.sleep(2)
    for _ in range(3):
        P.sh("input swipe 520 2100 520 340 250")
        time.sleep(.6)
    P.ui_nodes(save_as=name)
    screen(name)
    P.sh("input keyevent BACK")
    time.sleep(1)
    return P.sh("stat -c %u /data/user/0/" + P.PKG).strip()


def installer_preview(apk):
    # Capture the system update prompt on images with DocumentsUI. The repeatable,
    # verified install below is always install -r and requires no user interaction.
    name = "haoduoyu-android-5.2.8.apk"
    P.adb("push", apk, "/sdcard/Download/" + name)
    P.sh("cmd appops set com.android.documentsui REQUEST_INSTALL_PACKAGES allow", check=False)
    P.sh("am start -W -a android.intent.action.VIEW_DOWNLOADS", check=False)
    time.sleep(2)
    node = P.find_node(P.ui_nodes(save_as="downloads"), name)
    if node is not None:
        left, top, right, bottom = P.bounds(node)
        P.tap((left + right) // 2, (top + bottom) // 2)
        time.sleep(3)
        labels = P.node_labels(P.ui_nodes(save_as="installer"))
        if any("更新" in label or "Update" in label for label in labels):
            screen("01-update")
        P.sh("input keyevent BACK")
    P.sh("input keyevent BACK")


def exercise(args):
    P.prepare_phone()
    P.root_adb()
    P.set_network(True)
    P.adb("install", args.old, timeout=240)
    P.fit_viewport()  # completes before creating any data
    P.sh(f"pm grant {P.PKG} android.permission.RECORD_AUDIO")
    P.adb("emu", "avd", "hostmicon", check=False)
    P.launch("before", extra=P.EMULATOR_HOST)
    P.wait_for_worker()
    P.dom("localStorage.setItem('upgrade-draft','课后整理笔记'); document.cookie='fixture=lecture; path=/; Max-Age=3600'")
    screen("01-before")
    info["uid"] = version("5.2.7", "01-installed")
    # Hold an unacknowledged short recording in the old cache across the actual replacement.
    P.dom("""window.__haoduoyuNativeRecord=e=>window.oldVoice=e.event;
      window.clip=action=>HaoduoyuVoicePort.postMessage(JSON.stringify({type:'native-record',id:'lecture-upgrade',action}));
      clip('start')""")
    see("window.oldVoice", "started")
    time.sleep(2)
    P.dom("clip('stop')")
    see("window.oldVoice", "finished")
    installer_preview(args.apk)
    assert "Success" in P.adb("install", "-r", args.apk, timeout=240)
    info["install"] = "adb install -r"
    P.launch("after", extra=P.EMULATOR_HOST)
    screen("02-after")
    assert info["uid"] == version("5.2.8", "02-upgraded")
    assert P.dom("localStorage.getItem('upgrade-draft')") == "课后整理笔记"
    assert "fixture=lecture" in P.dom("document.cookie")
    cache = "/data/user/0/" + P.PKG + "/cache/voice-fixture"
    assert ".m4a.json" in P.sh("ls " + cache)
    P.dom("HaoduoyuVoicePort.postMessage(JSON.stringify({type:'native-record',id:'lecture-upgrade',action:'ack'}))")
    V.wait_for(lambda: P.sh("ls " + cache), lambda text: ".m4a.json" not in text, "old receipt acknowledged")
    info["preview"] = P.dom("!!HaoduoyuApp.localPreview")
    tap(".mobile-nav-item[data-nav=notes]")
    tap('[data-notes-view="recordings"]')
    V.capture("03-library", "碎碎念里的录音")
    click("record")
    tap('.rl-mode-card[data-mode="long"]')
    see("document.querySelector('#rl-sheet-layer')?.innerText", "3 小时")
    assert P.fill_web("#rl-title", "宏观经济学 第 7 讲")
    P.dom("document.activeElement.blur()")
    V.capture("04-name", "给这堂课起名字")
    click("start")
    see(status, "正在录音")
    time.sleep(5)
    V.capture("05-record", "正在录音")
    before = P.dom(clock)
    P.sh("input keyevent KEYCODE_SLEEP")
    time.sleep(16)
    P.sh("input keyevent KEYCODE_WAKEUP")
    P.sh("wm dismiss-keyguard")
    P.sh("cmd statusbar expand-notifications")
    tree = P.sh("uiautomator dump /sdcard/lecture.xml >/dev/null; cat /sdcard/lecture.xml")
    screen("06-notification")
    (OUT / "notification.xml").write_text(tree)
    node = next(n for n in ET.fromstring(tree).iter() if "长录音进行中" in n.get("text", ""))
    assert "宏观经济学" not in tree
    x, y, right, bottom = map(int, re.findall(r'\d+', node.get("bounds")))
    P.tap((x + right) // 2, (y + bottom) // 2)
    time.sleep(2)
    see(status, "正在录音")
    after = P.dom(clock)
    assert after > before and before > "00:00:00", (before, after)
    info["sleep"] = [before, after]
    V.capture("07-return", "点通知回到原来的课")
    click("pause")
    see(status, "已暂停")
    saved = P.dom(clock)
    assert saved >= after
    see("document.querySelector('.rl-segs p')?.innerText", "已上传")
    V.capture("08-pause", "课间暂停，已存手机并上传")
    assert saved == P.dom(clock)
    P.set_network(False)
    click("pause")
    see(status, "正在录音")
    time.sleep(4)
    assert P.dom(clock) > saved
    V.capture("09-offline", "断网后继续")
    click("stop")
    see(library, "等待上传")
    V.capture("10-local", "结束，等网络回来")
    P.set_network(True)
    see(library, "免费")
    V.capture("11-retry", "暂时没有免费额度")
    click("delete")
    V.capture("12-confirm", "确认删除前还可以取消")
    click("cancel")
    V.fixture("/__lecture", "POST")
    click("retry")
    see(library, "AI 整理好了")
    assert P.dom("document.querySelectorAll('.rl-list .rl-item').length") == 1
    V.capture("13-done", "补传后仍是一堂课")
    tap(".rl-item")
    see("document.querySelector('.rl-detail')?.innerText", "咖啡")
    V.capture("14-summary", "整理好的要点与提纲")
    tap('[data-rl-action="tab"][data-tab="text"]')
    V.capture("15-text", "完整原文")
    info["calls"] = [c for c in P.fixture_calls() if "/recordings" in c["path"]]
    assert len(set(c.get("id") for c in info["calls"] if c["path"] == "/api/v1/recordings" and c["method"] == "POST")) == 1
    assert any(c["path"].endswith("/parts/0") for c in info["calls"])
    assert not P.report["failures"]

def exercise_recovery():
    # Second take, using the existing large button. Cross a real five-minute file boundary,
    # then simulate the OS killing the process while a later file is still open.
    click("back")
    V.quick_tap(V.button_point())
    see("document.querySelector('#rl-sheet-layer')?.innerText", "长录音")
    tap('.rl-mode-card[data-mode="long"]')
    assert P.fill_web("#rl-title", "课堂练习")
    P.dom("document.activeElement.blur()")
    time.sleep(1)
    click("start")
    see(status, "正在录音")
    time.sleep(3)
    original = {c.get("id") for c in info["calls"]}
    P.sh("input keyevent KEYCODE_HOME")
    P.sh("input keyevent KEYCODE_SLEEP")
    try:
        def first_file():
            calls = P.fixture_calls()
            created = next((c.get("id") for c in calls if c.get("id") and c["path"] == "/api/v1/recordings"
                            and c["method"] == "POST" and c["id"] not in original), None)
            return created if created and any(c["path"].endswith(created + "/segments/1") and c["status"] == 200 for c in calls) else None
        key = V.wait_for(first_file, bool, "automatic upload during screen-off recording", 480, 4)
        time.sleep(5)
    finally:
        P.sh("input keyevent KEYCODE_WAKEUP")
        P.sh("wm dismiss-keyguard")
        P.sh("am start-activity -W -n " + P.PKG + "/" + P.LAUNCHER + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    see("document.querySelector('.rl-segs p')?.innerText", "已上传")
    V.capture("16-auto", "锁屏五分钟后自动保存并上传，仍在录音")
    assert P.dom(clock) >= "00:05:00"
    click("pause")
    see(status, "已暂停")
    saved = P.dom(clock)
    folder = "/data/user/0/" + P.PKG + "/no_backup/lectures/" + key
    manifest = json.loads(P.sh("cat " + folder + "/state.json"))
    assert len(manifest["files"]) == 2 and manifest["files"][1]["start"] == 300000
    info["rotation"] = []
    for i, meta in enumerate(manifest["files"], 1):
        data = subprocess.check_output(["adb", "exec-out", "cat", folder + "/" + str(i) + ".m4a"])
        assert hashlib.sha256(data).hexdigest() == meta["sha"]
        import tempfile
        with tempfile.NamedTemporaryFile(suffix=".m4a") as audio:
            audio.write(data)
            audio.flush()
            decoded = subprocess.check_output(["ffmpeg", "-v", "error", "-i", audio.name, "-f", "s16le", "-"])
        assert abs(len(decoded) / 32 - meta["duration"]) < 500
        info["rotation"].append(dict(ms=meta["duration"], bytes=len(data), decoded_samples=len(decoded)//2,
                                     nonzero=any(decoded), sha256=meta["sha"]))
    click("pause")
    see(status, "正在录音")
    time.sleep(4)
    P.sh("am force-stop " + P.PKG)
    P.launch("interrupted", extra=P.EMULATOR_HOST)
    see(status, "已暂停")
    assert P.dom(clock) >= saved
    V.capture("17-interrupted", "重新打开时保持暂停，由本人决定继续或结束")
    click("pause")
    see(status, "正在录音")
    time.sleep(4)
    click("stop")
    see(library, "课堂练习")
    V.wait_for(lambda: [c for c in P.fixture_calls() if c["path"].endswith(key + "/finish") and c["status"] == 200],
               bool, "same id finished after recovery", 120, 1)
    assert P.dom("document.querySelectorAll('.rl-list .rl-item').length") == 2
    assert not P.report["failures"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    for name in ("apk", "old", "web-commit"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    info["apk"] = hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()
    info["web"] = args.web_commit
    try:
        exercise(args)
        exercise_recovery()
    except Exception:
        screen("error")
        (OUT / "logcat.txt").write_text(P.adb("logcat", "-d", "-t", "2500", check=False))
        (OUT / "states.txt").write_text(P.sh("cat /data/user/0/" + P.PKG + "/no_backup/lectures/*/state.json", check=False))
        (OUT / "calls.json").write_text(json.dumps(P.fixture_calls(), ensure_ascii=False))
        raise
    finally:
        P.save_report()

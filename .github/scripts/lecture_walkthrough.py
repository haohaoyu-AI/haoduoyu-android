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
    tap('[data-rl-action="' + action + '"]')


def version(expected, name):
    assert expected in P.sh("dumpsys package " + P.PKG + " | grep versionName")
    P.sh("am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:" + P.PKG)
    time.sleep(1)
    P.sh("input swipe 520 2100 520 200 360")
    screen(name)
    P.sh("input keyevent BACK")
    time.sleep(1)
    return P.sh("stat -c %u /data/user/0/" + P.PKG).strip()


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
    info["uid"] = version("5.2.7", "01-installed")
    # Hold an unacknowledged short recording in the old cache across the actual replacement.
    P.dom("""window.__haoduoyuNativeRecord=e=>window.oldVoice=e.event;
      window.clip=action=>HaoduoyuVoicePort.postMessage(JSON.stringify({type:'native-record',id:'lecture-upgrade',action}));
      clip('start')""")
    see("window.oldVoice", "started")
    time.sleep(2)
    P.dom("clip('stop')")
    see("window.oldVoice", "finished")
    assert "Success" in P.adb("install", "-r", args.apk, timeout=240)
    info["install"] = "adb install -r"
    P.launch("after", extra=P.EMULATOR_HOST)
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
    screen("06-notification")
    tree = P.sh("uiautomator dump /sdcard/lecture.xml >/dev/null; cat /sdcard/lecture.xml")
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
    except Exception:
        screen("error")
        (OUT / "logcat.txt").write_text(P.adb("logcat", "-d", "-t", "2500", check=False))
        (OUT / "calls.json").write_text(json.dumps(P.fixture_calls(), ensure_ascii=False))
        raise
    finally:
        P.save_report()

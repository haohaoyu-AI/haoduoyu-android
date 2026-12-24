#!/usr/bin/env python3
"""The large microphone on the website the phone loads today, on the CI-built APK (Android 14 emulator, 360x800 CSS px).

voice_walkthrough.py stays on an older website commit, where the App recorded with two microphones of its own.
The live website records in the page instead (getUserMedia + live captions), and since haoduoyu-web #358 a tap on
the large microphone records a short note straight away. This run uses its own Worker and database, so nothing it
saves reaches the lesson counts in lecture_walkthrough.py.

1. The App next to the same website in Chromium, before anything is written: 今日 and 碎碎念.
2. Tap the large microphone: no chooser sheet, recording with a clock, words appear while speaking, tap again
   → saved to 碎碎念, and the original sound is listed under 录音.
3. Hold to speak: words appear while holding, release → saved.

The website's /speech/realtime handler runs. Only OpenAI's replies and the WebRTC peer are simulated, the same
way as in voice_walkthrough.py. Nothing reaches the production website.
"""
import argparse
import hashlib
import json
import re
import time
from pathlib import Path
from urllib.parse import quote

import pwa_parity as P
import voice_walkthrough as V

OUT = V.OUT = P.OUT = Path("validation/quick-note-walkthrough")
report = P.report
TAPPED = ["今天下午", "去公园", "散步，", "风很舒服。"]
HELD = ["明早八点", "去取快递"]
EXIT_HINT, EXIT_SECONDS = "再按一次退出", 2  # PwaShellActivity.offerExit() and EXIT_MS

# The peer the page talks to. Unlike the one in voice_walkthrough.py it keeps its senders, so the connection the
# page prepares before a press (预连) can be adopted by that press, as on a phone.
PAGE_PROBE = r"""(() => {
  if (window.__fakeSpeech) return 'installed';
  const log = window.__fakeSpeech = {peers:0, prepared:0, attached:0, channels:[], sent:[], said:[], presses:[], hints:[], opens:0};
  class FakeChannel extends EventTarget {
    constructor(label) { super(); this.label = label; this.readyState = 'connecting'; log.channels.push(this); }
    send(text) {
      log.sent.push(text);
      let message; try { message = JSON.parse(text); } catch { return; }
      if (message.type !== 'input_audio_buffer.commit') return;
      setTimeout(() => this.emit({type:'input_audio_buffer.committed', item_id:'item_ci_1'}), 50);
      setTimeout(() => this.emit({type:'conversation.item.input_audio_transcription.completed', item_id:'item_ci_1',
        transcript:log.said.join('')}), 300);
    }
    emit(event) { if (this.readyState === 'open') this.dispatchEvent(new MessageEvent('message', {data:JSON.stringify(event)})); }
    close() {
      if (this.readyState === 'closed') return;
      this.readyState = 'closed';
      setTimeout(() => this.dispatchEvent(new Event('close')), 0);
    }
  }
  class FakeSender {
    constructor(track) { this.track = track; }
    async replaceTrack(track) {
      this.track = track;
      if (track) log.attached++; else log.prepared++;
    }
  }
  class FakePeer extends EventTarget {
    constructor() { super(); this.connectionState = 'new'; this.senders = []; log.peers++; }
    addTrack(track) { const sender = new FakeSender(track); this.senders.push(sender); return sender; }
    getSenders() { return this.senders; }
    createDataChannel(label) { this.channel = new FakeChannel(label); return this.channel; }
    async createOffer() { return {type:'offer', sdp:'v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n'}; }
    async setLocalDescription() {}
    async setRemoteDescription() {
      this.connectionState = 'connected';
      setTimeout(() => { this.channel.readyState = 'open'; this.channel.dispatchEvent(new Event('open')); }, 50);
    }
    close() { this.connectionState = 'closed'; this.channel?.close(); }
  }
  window.RTCPeerConnection = FakePeer;
  log.say = text => {
    log.said.push(text);
    for (const channel of log.channels)
      channel.emit({type:'conversation.item.input_audio_transcription.delta', item_id:'item_ci_1', delta:text});
  };
  const devices = navigator.mediaDevices, open = devices.getUserMedia.bind(devices);
  devices.getUserMedia = async (...args) => { log.opens++; return open(...args); };
  document.addEventListener('pointerdown', event => {
    if (event.target.closest?.('#app-voice-button')) log.presses.push({down:Math.round(performance.now())});
  }, true);
  let last = '';
  setInterval(() => {
    const box = document.getElementById('app-voice-overlay');
    const press = log.presses.at(-1);
    const now = box && !box.hidden ? box.querySelector('.app-voice-state').textContent + ' | ' + box.querySelector('.app-voice-text').textContent : '';
    if (now !== last) {
      last = now;
      log.hints.push({ms:press ? Math.round(performance.now() - press.down) : null, shown:now});
    }
  }, 20);
  return 'installed';
})()"""
LIVE = "window.__haoduoyuVoiceLive?.outcome"


def transcribed():
    return [c for c in P.fixture_calls() if c["path"] == "/api/v1/speech/transcribe"]


def archived():
    calls = P.fixture_calls()
    return {"created": [c for c in calls if c["path"] == "/api/v1/recordings" and c["method"] == "POST"],
            "sound": [c for c in calls if c["method"] == "PUT" and "/segments/1" in c["path"]
                      and c["path"].startswith("/api/v1/recordings/")]}


def side_by_side(viewport):
    """The same website commit and the same synthetic records in Chromium, at the App's own viewport."""
    width, height, ratio = viewport
    with P.sync_playwright() as playwright:
        browser = playwright.chromium.launch(args=["--lang=zh-CN"])
        report["pwa_browser"] = "Chromium " + browser.version
        context, blocked = P.phone_context(browser, viewport)
        page = context.new_page()
        page.goto(P.HOST + "/?page=todos")
        page.locator(".mobile-nav").wait_for()
        for name, selector in (("today", None), ("notes", ".mobile-nav-item[data-nav=notes]")):
            if selector:
                page.locator(selector).first.tap()
                page.locator(".mobile-nav-item.active[data-nav=notes]").first.wait_for(timeout=20000)
            page.wait_for_function(P.records_for_page(name), timeout=30000)
            page.wait_for_load_state("networkidle")
            page.wait_for_timeout(1500)
            page.screenshot(path=str(OUT / f"pwa-{name}.png"))
            report.setdefault("pwa_date_boxes", {})[name] = page.evaluate(P.DATE_BOX)
            report.setdefault("pwa_navigation", {})[name] = page.evaluate(NAVIGATION)
        report["pwa_blocked_requests"] = blocked
        browser.close()
    P.save_report()


NAVIGATION = """Array.from(document.querySelectorAll('.mobile-nav-item'), node => node.textContent.trim())"""


def compare_with_app():
    # Measured while the screen is still: the pulsing button of a running take keeps uiautomator waiting,
    # and a take over 55 seconds is saved from the whole recording instead of its captions.
    box = V.WEBVIEW["box"] = P.webview_box()
    titles = {"today": "今日：同一版网站，网页与 App", "notes": "碎碎念：同一版网站，网页与 App"}
    for name in ("today", "notes"):
        if name == "notes":
            assert P.tap_web(".mobile-nav-item[data-nav=notes]")
            V.wait_for(lambda: P.dom("!!document.querySelector('.mobile-nav-item.active[data-nav=notes]')"), bool, "碎碎念 open")
        P.wait_for_apk_records(name)
        P.dom("document.activeElement?.blur()")  # the touch leaves the tapped tab highlighted for a moment
        V.settle()
        time.sleep(1.5)
        P.screencap(name, box)
        P.compare(name, titles[name])
        navigation = P.dom(NAVIGATION)
        assert navigation and navigation == report["pwa_navigation"][name], (navigation, report["pwa_navigation"][name])
    report["app_only"] = P.dom("Boolean(document.getElementById('app-voice-button'))")
    P.save_report()


def prepare_captions():
    """Leave and come back, as a person reopening the App: the page then prepares its caption connection."""
    P.dom(PAGE_PROBE)
    P.sh("input keyevent KEYCODE_HOME")
    time.sleep(2)
    P.sh("am start-activity -W -n " + P.PKG + "/" + P.LAUNCHER + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    V.wait_for(lambda: P.dom("document.visibilityState"), lambda state: state == "visible", "App is back")
    try:
        V.wait_for(lambda: P.dom("__fakeSpeech.prepared"), bool, "caption connection prepared before the press", 25, 0.25)
    except AssertionError:
        V.log("no prepared connection, the press connects by itself")
    report["prepared_before_first_press"] = P.dom("__fakeSpeech.prepared")


def speak(words, hint):
    """Words arrive in two halves. Returns once the box shows all of them under the one hint line."""
    half = len(words) // 2
    for part in (words[:half], words[half:]):
        P.dom(";".join(f"__fakeSpeech.say({json.dumps(word)})" for word in part))
    shown = V.wait_for(lambda: P.dom(V.OVERLAY), lambda o: bool(o and o["text"] == "".join(words)), "all words on screen", 8, 0.05)
    assert shown["state"] == hint and not shown["hintVisible"], shown
    return shown


def begin(spoken):
    V.fixture("/__speech?mode=ok&transcript=" + quote(spoken), "POST")
    P.dom("__fakeSpeech.said = []; window.__haoduoyuVoiceLive = null")
    return {"transcribed": len(transcribed()), "created": len(archived()["created"]), "sound": len(archived()["sound"]),
            "opens": P.dom("__fakeSpeech.opens"), "attached": P.dom("__fakeSpeech.attached"), "peers": P.dom("__fakeSpeech.peers")}


def finish(name, spoken, before, shot, title):
    V.wait_for(lambda: V.notes_saved(spoken), bool, "the sentence saved as a note", 30, 0.25)
    V.wait_for(lambda: V.toast_shown("已存进碎碎念"), bool, "saved confirmation", 15, 0.05)
    V.wait_for(lambda: V.show_note(spoken), bool, "saved note in the list", 15, 0.2)
    V.capture(shot, title)
    assert not V.toast_shown("没有听清")
    # The original sound follows the note into the recording library, as on the live website.
    sound = V.wait_for(archived, lambda a: len(a["created"]) > before["created"] and len(a["sound"]) > before["sound"],
                       "original sound archived", 40, 0.5)
    assert sound["created"][-1]["status"] < 300 and sound["sound"][-1]["status"] < 300, sound
    again = transcribed()[before["transcribed"]:]
    result = {"spoken": spoken, "microphone_opens": P.dom("__fakeSpeech.opens") - before["opens"],
              "used_prepared_connection": P.dom("__fakeSpeech.attached") > before["attached"],
              "new_connections": P.dom("__fakeSpeech.peers") - before["peers"],
              "saved_from": "whole recording" if again else "live captions", "transcribe_calls": len(again),
              "sound_archived": {"status": sound["sound"][-1]["status"], "agent": sound["sound"][-1]["agent"]},
              "hint_timeline": P.dom("__fakeSpeech.hints")[-14:], "live": P.dom("window.__haoduoyuVoiceLive")}
    assert result["microphone_opens"] == 1, result
    assert all(c["status"] == 200 for c in again), again
    report[name] = result
    P.save_report()
    return result


def tap_with_captions():
    spoken = "".join(TAPPED)
    before = begin(spoken)
    V.quick_tap(V.button_point())
    hint = "可以说了，再点一下保存"
    V.wait_for(lambda: P.dom(V.OVERLAY), lambda o: bool(o and o["state"] == hint and o["clock"]), "recording after one tap", 15, 0.05)
    V.wait_for(lambda: P.dom(LIVE), lambda outcome: outcome == "connected", "captions connected", 15, 0.05)
    # 网站 92 起点一下不再弹「录一段」面板。
    assert not P.dom("!!document.querySelector('#rl-sheet-layer, #rl-rec-layer')"), "the tap opened the recording sheet"
    microphones = P.active_recordings()["clients"]
    V.wait_for(lambda: P.dom(V.OVERLAY)["clock"], lambda c: c >= "● 00:02", "two seconds recorded", 10, 0.2)
    assert P.dom(V.OVERLAY)["cancel"], "取消 is offered while the clock runs"
    V.capture("03-tap-recording", "点一下大麦克风：马上开始录随手记，没有弹出选择面板")
    speak(TAPPED, hint)
    V.capture("04-tap-words", "边说边出字：字跟着出现在提示下面")
    V.quick_tap(V.button_point())
    result = finish("tap_with_captions", spoken, before, "05-tap-saved", "再点一下：这句话存进碎碎念")
    result["microphones_while_recording"] = microphones
    assert P.tap_web('[data-notes-view="recordings"]')
    library = "document.querySelector('.rl-list')?.innerText || ''"
    V.wait_for(lambda: P.dom(library), lambda text: spoken[:8] in text, "the take listed under 录音", 30, 0.5)
    V.capture("06-tap-sound-kept", "原声也在「录音」里，可以回听")
    assert P.tap_web('[data-notes-view="today"]')
    time.sleep(1)
    P.save_report()


def hold_with_captions():
    spoken = "".join(HELD)
    before = begin(spoken)
    point = V.button_point()
    V.touch("touchStart", point)
    try:
        hint = "可以说了"
        V.wait_for(lambda: P.dom(V.OVERLAY), lambda o: bool(o and o["state"] == hint), "recording while holding", 15, 0.05)
        V.wait_for(lambda: P.dom(LIVE), lambda outcome: outcome == "connected", "captions connected", 15, 0.05)
        speak(HELD, hint)
        V.capture("07-hold-words", "按住说话：还按着，字已经出来")
        time.sleep(0.5)
    finally:
        V.touch("touchEnd")
    finish("hold_with_captions", spoken, before, "08-hold-saved", "松手后：这句话存进碎碎念")


def exit_hints():
    """The App's exit hints Android holds right now, by token. Every hint is a new Toast with a token of its own."""
    rows = P.sh("dumpsys notification | grep -F 'ToastRecord{'", check=False).splitlines()
    mine = [row for row in rows if f":{P.PKG}/" in row and f" text={EXIT_HINT} " in row]
    return {re.search(r" token=(\S+)", row)[1] for row in mine}


def back_leaves_on_second_press():
    """At the first page one system back only shows a hint. Two quick ones leave, and neither is lost.

    A busy emulator can handle a press seconds after it was sent, and the App counts its two seconds from the hint.
    So each single press waits for its own hint and lets that window pass before the next press.
    """
    def in_front():
        return P.PKG + "/" in P.sh("dumpsys activity activities | grep -E 'topResumedActivity=|^ *ResumedActivity:'", check=False)
    P.sh("am force-stop " + P.PKG)
    P.launch("back at the first page", extra=P.EMULATOR_HOST)
    assert in_front()
    waited = []
    for _ in range(2):
        earlier = exit_hints()
        pressed = time.monotonic()
        P.sh("input keyevent KEYCODE_BACK")
        def own_hint():
            assert in_front(), "a single back must not leave the app"
            return exit_hints() - earlier
        V.wait_for(own_hint, bool, "the exit hint of this press", 15, .1)
        waited.append(round(time.monotonic() - pressed, 2))
        time.sleep(EXIT_SECONDS + .5)
        assert in_front(), "a single back must not leave the app"
    P.sh("input keyevent KEYCODE_BACK KEYCODE_BACK")
    V.wait_for(in_front, lambda front: not front, "two quick backs leave the app", 10, .3)
    report["back"] = {"single_press_stays":True, "double_press_leaves":True, "hint_after_seconds":waited}
    P.save_report()


def summary():
    lines = ["# 大麦克风走查（5.4.1，CI 模拟器，线上同一版网站）", "",
             f"- APK SHA-256：`{report.get('apk_sha256')}`",
             f"- 网页版本：haoduoyu-web `{report.get('web_commit')}`（网站 {report.get('web_build')}）",
             f"- 屏幕：{report.get('display')}", ""]
    for name, page in report["pages"].items():
        lines.append(f"- `{name}.png`：{page['title']}，日期栏以外不同的像素 {page['outside_date_changed_pixels']:.2%}")
    for step in report["walkthrough"]:
        lines.append(f"- `{step['file']}`：{step['title']}")
    for name, label in (("tap_with_captions", "点一下"), ("hold_with_captions", "按住")):
        result = report.get(name)
        if result:
            lines += ["", f"{label}：开麦 {result['microphone_opens']} 次；用上了提前备好的字幕连接：{result['used_prepared_connection']}；"
                          f"存进碎碎念的文字来自：{result['saved_from']}；原声归档回复 {result['sound_archived']['status']}"]
    if report.get("back"):
        lines += ["", f"返回键：单按两次都没退出，提示分别在按下后 {report['back']['hint_after_seconds']} 秒内看到；连按两下退出"]
    if report["failures"]:
        lines += ["", "## 失败", *[f"- {failure}" for failure in report["failures"]]]
    (OUT / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True)
    parser.add_argument("--web-commit", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    report["walkthrough"] = []
    report["apk_sha256"] = hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()
    report["web_commit"] = args.web_commit
    report["fixture"] = V.fixture("/__fixture")
    P.save_report()
    P.prepare_phone()
    P.root_adb()
    P.adb("reverse", "tcp:8797", "tcp:8797")
    P.adb("install", "-r", args.apk, timeout=240)
    P.set_network(True)
    P.fit_viewport()
    P.sh(f"pm grant {P.PKG} android.permission.RECORD_AUDIO")
    P.adb("emu", "avd", "hostmicon", check=False)
    side_by_side(tuple(report["display"]["viewport"]))
    P.launch("quick note walkthrough", extra=P.EMULATOR_HOST)
    V.wait_for(lambda: P.dom("Boolean(document.getElementById('app-voice-button'))"), bool, "large microphone", 30, 0.25)
    P.wait_for_worker()
    report["web_build"] = P.dom("document.querySelector('meta[name=haoduoyu-web-build]')?.content")
    scenarios = (compare_with_app, prepare_captions, tap_with_captions, hold_with_captions, back_leaves_on_second_press)
    for scenario in scenarios:
        try:
            scenario()
        except Exception as error:
            (OUT / f"{scenario.__name__}-logcat.txt").write_text(P.adb("logcat", "-d", "-t", "1500", check=False))
            try:
                report[scenario.__name__ + "_page"] = P.dom("({overlay:" + V.OVERLAY + ", live:window.__haoduoyuVoiceLive, "
                    "toasts:Array.from(document.querySelectorAll('#toasts > *'), n => n.textContent.trim()), "
                    "probe:window.__fakeSpeech && {hints:__fakeSpeech.hints, presses:__fakeSpeech.presses, sent:__fakeSpeech.sent, "
                    "peers:__fakeSpeech.peers, prepared:__fakeSpeech.prepared, attached:__fakeSpeech.attached, opens:__fakeSpeech.opens}})")
                report[scenario.__name__ + "_calls"] = P.fixture_calls()[-40:]
                V.capture(scenario.__name__ + "-failed", "失败时的画面")
            except Exception as probe:
                report[scenario.__name__ + "_page"] = {"unreadable": str(probe)}
            P.fail(f"{scenario.__name__}: {error!r}")
            break
    summary()
    if report["failures"]:
        raise SystemExit("quick note walkthrough failed: " + "; ".join(report["failures"]))


if __name__ == "__main__":
    main()

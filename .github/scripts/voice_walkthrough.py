#!/usr/bin/env python3
"""The App voice button, used the way a person would, on the CI-built APK (Android 14 emulator, 360x800 CSS px).

The website front end and its Worker come from the haoduoyu-web commit under review (pwa_fixture_server.mjs with
VOICE_WALKTHROUGH=1): the real /speech/realtime handler runs the two-step handshake, and only OpenAI's two
replies are simulated by the fixture. In the WebView, RTCPeerConnection is replaced by a stand-in that hands back
words when the test "speaks", because the emulator has no route to OpenAI and its microphone is silent. Everything
else is the product: the App records with MediaRecorder, opens the second (caption) microphone, sends PCM blocks,
and the page saves the note through the Worker's isolated database. Nothing reaches the production website.

1. Hold to speak, captions connected: press → recording at once, words appear while holding, release → saved.
2. Tap to record, captions refused (S400): one hint line with the reason code, tap again → whole recording is
   transcribed and saved.

Output (validation/voice-walkthrough): NN-*.png (WebView, 1080x2400 = 360x800 CSS px at 3x),
NN-*-360x800.png, NN-*-full.png (whole phone screen), report.json, summary.md.
"""
import argparse
import hashlib
import json
import subprocess
import time
from pathlib import Path
from urllib.parse import quote

from PIL import Image

import pwa_parity as P

P.OUT = Path("validation/voice-walkthrough")
OUT = P.OUT
report = P.report
report["walkthrough"] = []
WEBVIEW = {}
SPOKEN = ["今天下午", "去公园", "散步，", "风很舒服。"]
WHOLE_TEXT = "明早八点去取快递"

PAGE_PROBE = r"""(() => {
  if (window.__fakeSpeech) return 'installed';
  const log = window.__fakeSpeech = {peers:0, offers:0, sent:[], tracks:[], said:[], events:[], chunks:0, hints:[], presses:[]};
  class FakeChannel extends EventTarget {
    constructor(label) { super(); this.label = label; this.readyState = 'connecting'; }
    send(text) {
      log.sent.push(text);
      let message; try { message = JSON.parse(text); } catch { return; }
      if (message.type === 'input_audio_buffer.commit') setTimeout(() => this.emit({
        type:'conversation.item.input_audio_transcription.completed', item_id:'item_ci_1', transcript:log.said.join('')}), 300);
    }
    emit(event) { if (this.readyState === 'open') this.dispatchEvent(new MessageEvent('message', {data:JSON.stringify(event)})); }
    close() {
      if (this.readyState === 'closed') return;
      this.readyState = 'closed';
      setTimeout(() => this.dispatchEvent(new Event('close')), 0);
    }
  }
  class FakePeer extends EventTarget {
    constructor() { super(); this.connectionState = 'new'; log.peers++; log.channel = null; }
    addTrack(track) { log.tracks.push({kind:track.kind, state:track.readyState}); }
    createDataChannel(label) { this.channel = new FakeChannel(label); log.channel = this.channel; return this.channel; }
    async createOffer() {
      log.offers++;
      return {type:'offer', sdp:'v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\n'};
    }
    async setLocalDescription() {}
    async setRemoteDescription(answer) {
      log.answer = String(answer.sdp).slice(0, 24);
      this.connectionState = 'connected';
      setTimeout(() => { this.channel.readyState = 'open'; this.channel.dispatchEvent(new Event('open')); }, 50);
    }
    close() { this.connectionState = 'closed'; this.channel?.close(); }
  }
  window.RTCPeerConnection = FakePeer;
  log.say = text => {
    log.said.push(text);
    log.channel?.emit({type:'conversation.item.input_audio_transcription.delta', item_id:'item_ci_1', delta:text});
  };
  // What Android hands the page, without the audio itself.
  let inner = window.__haoduoyuNativeRecord;
  const wrapped = event => {
    if (event?.event === 'chunk') log.chunks++;
    else log.events.push({event:event?.event, reason:event?.reason, code:event?.code, durationMs:event?.durationMs,
      totalSamples:event?.totalSamples, chunks:event?.chunks, streamInterrupted:event?.streamInterrupted,
      mime:event?.mime, bytes:event?.base64 ? atob(event.base64).length : undefined, t:Math.round(performance.now())});
    return inner?.(event);
  };
  Object.defineProperty(window, '__haoduoyuNativeRecord', {configurable:true, get:() => inner && wrapped, set:fn => { inner = fn; }});
  window.addEventListener('haoduoyu:native-record', ({detail}) =>
    log.events.push({sent:detail?.action, stream:detail?.stream, t:Math.round(performance.now())}));
  document.addEventListener('pointerdown', event => {
    if (event.target.closest?.('#app-voice-button')) log.presses.push({down:Math.round(performance.now())});
  }, true);
  document.addEventListener('pointerup', event => {
    const press = log.presses.at(-1);
    if (press && press.up === undefined && event.target.closest?.('#app-voice-button')) press.up = Math.round(performance.now());
  }, true);
  // Every change of the hint line and of the words, with the time since the latest press.
  let last = '';
  setInterval(() => {
    const box = document.getElementById('app-voice-overlay');
    const press = log.presses.at(-1);
    if (press && !press.ready && box?.classList.contains('is-ready') && !box.hidden) press.ready = Math.round(performance.now());
    const now = box && !box.hidden ? box.querySelector('.app-voice-state').textContent + ' | ' + box.querySelector('.app-voice-text').textContent : '';
    if (now !== last) {
      last = now;
      log.hints.push({ms:press ? Math.round(performance.now() - press.down) : null, shown:now});
    }
  }, 20);
  return 'installed';
})()"""

OVERLAY = r"""(() => {
  const box = document.getElementById('app-voice-overlay');
  if (!box || box.hidden) return null;
  const visible = node => Boolean(node && node.getClientRects().length && getComputedStyle(node).visibility !== 'hidden');
  const part = name => box.querySelector('.app-voice-' + name);
  return {state:part('state').textContent, text:part('text').textContent, hintVisible:visible(part('hint')),
    clock:visible(part('clock')) ? part('clock').textContent : null, cancel:visible(part('cancel')),
    stateLines:Math.round(part('state').getBoundingClientRect().height / parseFloat(getComputedStyle(part('state')).lineHeight || 18)),
    visibleText:[...box.children].filter(visible).map(node => node.className + ': ' + node.textContent),
    ready:box.classList.contains('is-ready'), button:document.getElementById('app-voice-button')?.className};
})()"""


def log(message):
    print(f"[voice-walkthrough] {message}", flush=True)


def fixture(path, method="GET"):
    run = subprocess.run(["curl", "-sf", "-X", method, P.HOST + path], capture_output=True, text=True, timeout=30)
    return json.loads(run.stdout or "null")


def wait_for(read, check, label, seconds=20, step=0.1):
    deadline = time.monotonic() + seconds
    value = read()
    while not check(value):
        if time.monotonic() > deadline:
            raise AssertionError(f"{label}: {value!r}")
        time.sleep(step)
        value = read()
    return value


def settle():
    # The emulator's software renderer puts a DOM change on screen a few hundred milliseconds later.
    P.dom("new Promise(done => requestAnimationFrame(() => requestAnimationFrame(() => setTimeout(done, 100))))")
    time.sleep(0.7)


def capture(name, title):
    """Screenshot as the phone shows it: WebView area (1080x2400), its 360x800 copy and the whole screen."""
    settle()
    overlay = P.dom(OVERLAY)
    full = OUT / f"{name}-full.png"
    full.write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)
    # Measured once: uiautomator waits for an idle screen, and the tap-mode button keeps pulsing.
    if "box" not in WEBVIEW:
        WEBVIEW["box"] = P.webview_box()
    box = WEBVIEW["box"]
    image = Image.open(full).convert("RGB")
    crop = image.crop(box) if box else image
    crop.save(OUT / f"{name}.png")
    crop.resize((360, round(crop.height * 360 / crop.width)), Image.LANCZOS).save(OUT / f"{name}-360x800.png")
    step = {"file": f"{name}.png", "title": title, "overlay": overlay, "webview_box": box}
    report["walkthrough"].append(step)
    P.save_report()
    log(f"{name}: {title} {step['overlay']}")
    return step


def one_hint(overlay, expected_state, words=""):
    """The box shows one hint sentence; the line under it holds only the words heard."""
    assert overlay and overlay["state"] == expected_state, overlay
    assert overlay["text"] == words and not overlay["hintVisible"], overlay
    hints = [line for line in overlay["visibleText"] if not line.startswith(("app-voice-clock", "btn text app-voice-cancel"))
             and not line.startswith("app-voice-text")]
    assert hints == ["app-voice-state: " + expected_state], overlay


def touch(kind, point=None):
    points = [{"x": point[0], "y": point[1]}] if point else []
    P.web_command("Input.dispatchTouchEvent", {"type": kind, "touchPoints": points})


def quick_tap(point):
    """Finger down and up straight away, as a person taps: both events go out without an adb round trip between them."""
    view = P.test_webview
    view.connect()
    pending = set()
    for kind, points in (("touchStart", [{"x": point[0], "y": point[1]}]), ("touchEnd", [])):
        view.sequence += 1
        pending.add(view.sequence)
        view.socket.send(json.dumps({"id": view.sequence, "method": "Input.dispatchTouchEvent",
                                     "params": {"type": kind, "touchPoints": points}}))
    while pending:
        reply = json.loads(view.socket.recv())
        if reply.get("id") in pending:
            if "error" in reply:
                raise RuntimeError(str(reply["error"]))
            pending.discard(reply["id"])


def button_point():
    return wait_for(lambda: P.visible_box("#app-voice-button"), bool, "voice button on screen", 15)


def notes_saved(text):
    return [c for c in P.fixture_calls() if c["method"] == "PUT" and c["path"].startswith("/api/v1/note-entries/")
            and c.get("text") == text and c["status"] < 300]


def show_note(text):
    """Scroll the saved note into view, as a person would look for it after the confirmation."""
    return P.dom("""(() => {
      const walker = document.createTreeWalker(document.querySelector('main') || document.body, NodeFilter.SHOW_TEXT);
      for (let node = walker.nextNode(); node; node = walker.nextNode()) {
        if (node.data.includes(""" + json.dumps(text) + """) && node.parentElement.getClientRects().length) {
          node.parentElement.scrollIntoView({block:'center', behavior:'instant'});
          return true;
        }
      }
      return false;
    })()""")


def toast_shown(text):
    return P.dom("Array.from(document.querySelectorAll('#toasts > *'), n => n.textContent.trim()).join('|')").find(text) >= 0


def hold_with_captions():
    spoken = "".join(SPOKEN)
    # The whole recording holds the same sentence the captions heard.
    fixture("/__speech?mode=ok&transcript=" + quote(spoken), "POST")
    transcribed_before = len([c for c in P.fixture_calls() if c["path"] == "/api/v1/speech/transcribe"])
    point = button_point()
    before = len(P.dom("__fakeSpeech.events"))
    touch("touchStart", point)
    try:
        overlay = wait_for(lambda: P.dom(OVERLAY), lambda o: bool(o and o["state"].startswith("正在听")),
                           "captions connected while holding", 12, 0.05)
        sharing = P.active_recordings()
        one_hint(overlay, "正在听，松手保存 · 上滑取消")
        shot = capture("01-press-recording", "按下即录：一按下就开始录音，框里只有一句提示")
        P.dom(f"__fakeSpeech.say({json.dumps(SPOKEN[0])}); __fakeSpeech.say({json.dumps(SPOKEN[1])})")
        wait_for(lambda: P.dom(OVERLAY)["text"], lambda t: t == "".join(SPOKEN[:2]), "words while speaking", 5, 0.05)
        capture("02-words-while-speaking", "边说边出字：还按着，听到的字已经出现在提示下面")
        one_hint(P.dom(OVERLAY), "正在听，松手保存 · 上滑取消", "".join(SPOKEN[:2]))
        P.dom(f"__fakeSpeech.say({json.dumps(SPOKEN[2])}); __fakeSpeech.say({json.dumps(SPOKEN[3])})")
        wait_for(lambda: P.dom(OVERLAY)["text"], lambda t: t == "".join(SPOKEN), "all words", 5, 0.05)
        time.sleep(1)
    finally:
        touch("touchEnd")
    wait_for(lambda: notes_saved(spoken), bool, "the sentence saved as a note", 25, 0.25)
    wait_for(lambda: toast_shown("已存进碎碎念"), bool, "saved confirmation", 10, 0.05)
    wait_for(lambda: show_note(spoken), bool, "saved note in the list", 10, 0.2)
    capture("03-saved-after-release", "松手后：这句话存进碎碎念")
    probe = P.dom("({presses:__fakeSpeech.presses, events:__fakeSpeech.events, chunks:__fakeSpeech.chunks, "
                  "hints:__fakeSpeech.hints, tracks:__fakeSpeech.tracks, sent:__fakeSpeech.sent, answer:__fakeSpeech.answer})")
    events = probe["events"][before:]
    started = next(e for e in events if e.get("event") == "started")
    finished = next(e for e in events if e.get("event") == "finished")
    press = probe["presses"][-1]
    transcribed = [c for c in P.fixture_calls() if c["path"] == "/api/v1/speech/transcribe"][transcribed_before:]
    calls = fixture("/__speech")["calls"]
    live_at = next((h["ms"] for h in probe["hints"] if h["shown"].startswith("正在听")), None)
    result = {"press_to_started_ms": started["t"] - press["down"], "press_to_box_ready_ms": press.get("ready", 0) - press["down"],
              "app_messages": events, "pcm_blocks": probe["chunks"], "hint_timeline": probe["hints"],
              "microphones_while_holding": sharing["clients"], "openai_requests": calls, "peer_answer": probe["answer"],
              "sent_to_openai": probe["sent"], "transcribe_calls": len(transcribed),
              # Audio recorded before the captions connected is played to them in real time, so it stays queued.
              # Over 1.5 s at release, the page saves the whole recording's transcription instead (by design).
              "audio_queued_before_captions_ms": live_at - (started["t"] - press["down"]) if live_at is not None else None,
              "saved_from": "whole recording" if transcribed else "live captions",
              "caption_start_gap_ms": finished["durationMs"] - finished["totalSamples"] / 16}
    report["hold_with_captions"] = result
    P.save_report()
    assert result["press_to_started_ms"] < 600, result
    assert len(sharing["clients"]) == 2 and not any(c["silenced"] for c in sharing["clients"]), sharing
    assert [c["step"] for c in calls] == ["secret", "call"], calls
    assert calls[0]["session"]["type"] == "transcription" and calls[1]["bearer"] == "temporary key", calls
    assert calls[1]["contentType"] == "application/sdp", calls
    assert finished["streamInterrupted"] is False and finished["chunks"] == probe["chunks"], finished
    assert all(c["mime"] == "audio/mp4" and c["status"] == 200 for c in transcribed), transcribed
    assert not toast_shown("没有听清")
    if transcribed:
        # The page let go of the captions at release because more than 1.5 s of audio was still queued for them.
        assert result["audio_queued_before_captions_ms"] > 1000 and probe["sent"] == [], result
    else:
        assert '{"type":"input_audio_buffer.commit"}' in probe["sent"], probe["sent"]
    assert shot["overlay"]["ready"], shot


def tap_with_refused_captions():
    fixture("/__speech?mode=fail&transcript=" + quote(WHOLE_TEXT), "POST")
    refused_before = len(fixture("/__speech")["calls"])
    transcribed_before = len([c for c in P.fixture_calls() if c["path"] == "/api/v1/speech/transcribe"])
    before = len(P.dom("__fakeSpeech.events"))
    quick_tap(button_point())
    expected = "字幕没连上（S400），再点一下保存并转成文字"
    wait_for(lambda: P.dom(OVERLAY), lambda o: bool(o and o["state"] == expected), "reason code in the hint", 12, 0.05)
    # The App stops the caption microphone; the whole recording carries on.
    sharing = wait_for(P.active_recordings, lambda r: len(r["clients"]) == 1, "caption microphone stopped", 10, 0.25)
    wait_for(lambda: P.dom(OVERLAY)["clock"], lambda c: c and c >= "● 00:03", "three seconds recorded", 10, 0.2)
    overlay = P.dom(OVERLAY)
    one_hint(overlay, expected)
    assert overlay["cancel"] and overlay["clock"], overlay
    capture("04-captions-refused-one-hint", "字幕没连上：只一句提示，带原因码 S400，录音照常进行")
    diagnostics = P.dom("JSON.parse(localStorage.getItem('haoduoyu:voice-live'))")
    quick_tap(button_point())
    wait_for(lambda: notes_saved(WHOLE_TEXT), bool, "whole recording transcribed and saved", 30, 0.25)
    wait_for(lambda: toast_shown("已存进碎碎念"), bool, "saved confirmation", 10, 0.05)
    wait_for(lambda: show_note(WHOLE_TEXT), bool, "saved note in the list", 10, 0.2)
    capture("05-whole-recording-saved", "再点一下：整段录音转成文字存进碎碎念，没有出现「没有听清」")
    events = P.dom("__fakeSpeech.events")[before:]
    finished = next(e for e in events if e.get("event") == "finished")
    transcribed = [c for c in P.fixture_calls() if c["path"] == "/api/v1/speech/transcribe"][transcribed_before:]
    realtime = [c for c in P.fixture_calls() if c["path"] == "/api/v1/speech/realtime"]
    calls = fixture("/__speech")["calls"][refused_before:]
    result = {"app_messages": events, "microphones_after_refusal": sharing["clients"], "diagnostics": diagnostics,
              "openai_requests": calls, "site_realtime_replies": [c["status"] for c in realtime],
              "transcribe": transcribed[-1] if transcribed else None,
              "hint_timeline": P.dom("__fakeSpeech.hints")[-12:], "taps": P.dom("__fakeSpeech.presses")[-2:]}
    report["tap_with_refused_captions"] = result
    P.save_report()
    # The full description is refused, the documented minimum is tried once, and the reason names the key step.
    assert [c["step"] for c in calls] == ["secret", "secret"], calls
    assert "languages" in json.dumps(calls[0]["session"]) and "languages" not in json.dumps(calls[1]["session"]), calls
    assert realtime[-1]["status"] == 502, realtime
    assert diagnostics["outcome"] == "failed" and diagnostics["reason"] == "S400", diagnostics
    assert diagnostics["detail"]["stage"] == "secret" and diagnostics["detail"]["upstream"]["code"] == "synthetic_refusal", diagnostics
    assert any(e.get("sent") == "stream-off" for e in events), events
    assert finished["mime"] == "audio/mp4" and finished["durationMs"] > 2500 and finished["bytes"] > 128, finished
    assert len(transcribed) == 1 and transcribed[0]["mime"] == "audio/mp4" and transcribed[0]["status"] == 200, transcribed
    assert not toast_shown("没有听清")


def summary():
    lines = ["# App 录音按钮走查（5.2.8，CI 模拟器）", "",
             f"- APK SHA-256：`{report.get('apk_sha256')}`",
             f"- 网页版本：haoduoyu-web `{report.get('web_commit')}`",
             f"- 屏幕：{report.get('display')}", ""]
    for step in report["walkthrough"]:
        lines.append(f"- `{step['file']}`：{step['title']}")
    hold = report.get("hold_with_captions", {})
    if hold:
        lines += ["", f"按下到 App 开始录音：{hold['press_to_started_ms']} ms；按住时两路麦克风："
                      f"{len(hold['microphones_while_holding'])}；PCM 块：{hold['pcm_blocks']}；"
                      f"字幕麦克风比整段录音晚：{hold['caption_start_gap_ms']:.0f} ms；"
                      f"字幕连上前积压的音频：{hold['audio_queued_before_captions_ms']} ms；松手后保存的是：{hold['saved_from']}"]
    refused = report.get("tap_with_refused_captions", {})
    if refused:
        lines += [f"字幕被拒后：站点回 {refused['site_realtime_replies'][-1:]}，本机记录 {refused['diagnostics']}"]
    if report["failures"]:
        lines += ["", "## 失败", *[f"- {f}" for f in report["failures"]]]
    (OUT / "summary.md").write_text("\n".join(lines) + "\n", encoding="utf-8")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True)
    parser.add_argument("--web-commit", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    report["apk_sha256"] = hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()
    report["web_commit"] = args.web_commit
    P.save_report()
    P.prepare_phone()
    P.root_adb()
    P.adb("reverse", "tcp:8797", "tcp:8797")
    P.adb("install", "-r", args.apk, timeout=240)
    P.set_network(True)
    P.fit_viewport()
    P.sh(f"pm grant {P.PKG} android.permission.RECORD_AUDIO")
    P.adb("emu", "avd", "hostmicon", check=False)
    P.launch("voice walkthrough", extra=P.EMULATOR_HOST)
    wait_for(lambda: P.dom("window.HaoduoyuApp?.nativeRecordStream === true && Boolean(document.getElementById('app-voice-button'))"),
             bool, "App voice button with captions", 30, 0.25)
    P.wait_for_worker()
    P.dom(PAGE_PROBE)
    for scenario in (hold_with_captions, tap_with_refused_captions):
        try:
            scenario()
        except Exception as error:
            (OUT / f"{scenario.__name__}-logcat.txt").write_text(P.adb("logcat", "-d", "-t", "1500", check=False))
            try:
                report[scenario.__name__ + "_page"] = P.dom("({overlay:" + OVERLAY + ", probe:window.__fakeSpeech && "
                                                            "{events:__fakeSpeech.events, hints:__fakeSpeech.hints, "
                                                            "presses:__fakeSpeech.presses, sent:__fakeSpeech.sent}})")
                capture(scenario.__name__ + "-failed", "失败时的画面")
            except Exception as probe:
                report[scenario.__name__ + "_page"] = {"unreadable": str(probe)}
            P.fail(f"{scenario.__name__}: {error!r}")
    summary()
    if report["failures"]:
        raise SystemExit("voice walkthrough failed: " + "; ".join(report["failures"]))


if __name__ == "__main__":
    main()

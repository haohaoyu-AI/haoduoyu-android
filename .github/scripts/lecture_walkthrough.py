"""Signed 5.3.1 -> 5.3.3 -> candidate, real mic service + loopback Worker. Only model replies are synthetic."""
import argparse
import base64
import hashlib
import json
import math
import os
import re
import subprocess
import tempfile
import threading
import time
import wave
import xml.etree.ElementTree as ET
from array import array
from pathlib import Path
import voice_walkthrough as V
import pwa_parity as P
import widget_device as W

OUT = V.OUT = P.OUT = Path("validation/lecture-walkthrough")
P.report["lecture"] = {}
info = P.report["lecture"]
clock = "document.querySelector('.nav-record .nav-label')?.textContent"
status = "document.querySelector('.nav-record-status')?.textContent"
library = "document.querySelector('.rl-list')?.innerText || ''"
sheet = "document.querySelector('#rl-sheet-layer')?.innerText"
lessons = "/data/user/0/" + P.PKG + "/no_backup/lectures"


def wav(name, pcm, rate):
    with wave.open(str(OUT / name), "wb") as file:
        file.setnchannels(1)
        file.setsampwidth(2)
        file.setframerate(rate)
        file.writeframes(pcm)


def count_aloud():
    # Eight seconds of speech with a distinct rhythm, repeated to check the
    # shape of the decoded signal even when recording starts mid-cycle.
    reference = bytearray()
    durations = [700, 900, 800, 700, 900, 800, 900, 700, 700, 900]
    for digit, ms in zip("一二三四五六七八九十", durations):
        speech = subprocess.check_output(["espeak-ng", "--stdout", "-v", "cmn", "-s", "140", "-z", digit])
        pcm = subprocess.check_output(["ffmpeg", "-v", "error", "-i", "pipe:0", "-ar", "48000", "-ac", "1",
                                       "-f", "s16le", "-"], input=speech)
        reference.extend(pcm[:96 * ms].ljust(96 * ms, b"\0"))
    wav("source.wav", reference, 48000)
    return reference


def speech_match(source, decoded):
    # Correlate the volume pattern against the input at all offsets within one
    # cycle. A silent file or a few non-zero samples alone are not proof of speech.
    def envelope(raw, rate):
        size = rate // 25  # 20 ms of mono signed 16-bit samples
        peaks = [max(map(abs, array("h", raw[b:b + size]))) for b in range(0, len(raw) - size + 1, size)]
        mean = sum(peaks) / len(peaks)
        norm = math.sqrt(sum((p - mean) ** 2 for p in peaks)) or 1
        return [(p - mean) / norm for p in peaks]
    reference = envelope(source, 48000)
    signal = envelope(decoded[:8 * 32000], 16000)
    repeat = reference * 2
    return round(max(sum(a * b for a, b in zip(signal, repeat[i:])) for i in range(len(reference))), 3)


def microphone():
    """Feed the virtual device's microphone before the app opens AudioRecord.

    The runner has no physical input. Feed the same counting to the AVD's
    injection RPC and the isolated null-sink monitor used by its audio driver.
    """
    import grpc
    from lecture_tone_pb2 import AudioFormat, AudioPacket
    from lecture_tone_pb2_grpc import EmulatorControllerStub
    data = bytes(count_aloud())
    player = subprocess.Popen(["pacat", "--playback", "--raw", "--device=ci_lecture", "--channels=1",
                               "--rate=48000", "--format=s16le"], stdin=subprocess.PIPE)

    def play():
        try:
            while player.poll() is None:
                player.stdin.write(data)
        except BrokenPipeError:
            pass
    threading.Thread(target=play, daemon=True).start()
    user = os.environ.get("USER", "runner")
    roots = [Path(os.environ["XDG_RUNTIME_DIR"]), Path("/run/user") / str(os.getuid()),
             Path("/tmp/android-" + user), Path.home() / ".android", Path.home() / ".cache" / "android"]
    # Only the just-started emulator's local session. Never print or persist the discovery fields.
    for root in roots:
        for path in (root / "avd/running").glob("pid_*.ini"):
            fields = {k.strip(): v.strip() for k, v in
                      (line.split("=", 1) for line in path.read_text().splitlines() if "=" in line)}
            if fields.get("grpc.port") != "8556" or not fields.get("grpc.token"):
                continue
            channel = grpc.insecure_channel("127.0.0.1:8556")
            fmt = AudioFormat(sampling_rate=48000, format=AudioFormat.SIGNED_16)
            cycle = [AudioPacket(format=fmt, audio=data[i:i + 9600]) for i in range(0, len(data), 9600)]

            def packets():
                for _ in range(150):
                    yield from cycle
            call = EmulatorControllerStub(channel).injectAudio.future(packets(), timeout=1300,
                metadata=(("authorization", "Bearer " + fields["grpc.token"]),))
            time.sleep(1)
            if not call.done():
                P.adb("emu", "avd", "hostmicon", check=False)
                info["input"] = "Android emulator injectAudio + ci_mic, synthetic Mandarin counting, 48 kHz"
                return channel, call, data, player
            print("Audio injection unavailable:", call.code().name, flush=True)
            channel.close()
    info["input"] = "PulseAudio ci_mic, synthetic Mandarin counting, 48 kHz"
    return None, None, data, player


def screen(name):
    time.sleep(1)
    (OUT / (name + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))


def see(expression, value):
    return V.wait_for(lambda: P.dom(expression), lambda text: value in (text or ""), value, 90, .4)


def tap(selector):
    assert P.tap_web(selector), selector
    time.sleep(.5)


def click(action):
    tap('[data-phone="' + action + '"]')


def start_take():
    tap('.nav-record')
    see(status, "录音中")
    assert not P.dom("!!document.querySelector('#phone-choice,#rl-rec-layer')")
    assert "|" + P.PKG + "|528|" in P.sh("cmd notification list")
    return V.wait_for(lambda: P.dom(clock), lambda c: c and c > "00:00", "nav timer")


def choose(mode, listen_key=None):
    click('finish')
    see("document.querySelector('#phone-choice')?.innerText", "长录音")
    assert P.dom("Array.from(document.querySelectorAll('#phone-choice b'),n=>n.textContent)") == ["日记","长录音"]
    assert P.dom("!document.querySelector('#phone-choice .is-on') && document.querySelector('[data-phone=done]').disabled")
    if listen_key:
        original = read_row(listen_key)
        assert original["mode"] == "pick" and len(original["files"]) >= 2
        click("listen")
        def started(part):
            V.wait_for(lambda: P.adb("logcat", "-d", "-s", "HaoduoyuPwa:I"),
                       lambda log: f"audio pending playback {part}" in log, "unclassified playback " + str(part))
        started(1)
        nodes = P.ui_nodes(save_as="pending-player")
        control = P.find_node(nodes, "下一段")
        assert control is not None and control.get("enabled") == "true"
        screen("pending-player")
        l,t,r,b = P.bounds(control)
        P.tap((l+r)//2, (t+b)//2)
        started(2)
        P.sh("input keyevent KEYCODE_BACK")
        see("document.querySelector('#phone-choice')?.innerText", "长录音")
        after = read_row(listen_key)
        assert after["mode"] == "pick" and after["files"] == original["files"]
        info["pending_playback"] = {"parts_started":[1,2], "offline":True, "manifest_unchanged":True}
    tap('[data-phone=kind][data-mode="' + mode + '"]')
    click("done")
    V.wait_for(lambda: P.dom("!document.querySelector('#phone-choice')"), bool, "classification persisted")


def read_row(key):
    return json.loads(P.sh("cat " + lessons + "/" + key + "/state.json"))


def verify_first_segment(key, stage):
    meta = read_row(key)["files"][0]
    raw = subprocess.check_output(["adb", "exec-out", "cat", f"{lessons}/{key}/1.m4a"])
    assert hashlib.sha256(raw).hexdigest() == meta["sha"]
    with tempfile.NamedTemporaryFile(suffix=".m4a") as audio:
        audio.write(raw)
        audio.flush()
        decoded = subprocess.check_output(["ffmpeg", "-v", "error", "-xerror", "-i", audio.name, "-f", "s16le", "-"])
    assert abs(len(decoded) / 32 - meta["duration"]) < 500
    start = array("h", decoded[:2 * 32000])
    onset = next((round(i / 16) for i, sample in enumerate(start) if abs(sample) > 200), None)
    info["signed_latency"][stage].update(first_segment_ms=meta["duration"], decoded_ms=len(decoded) / 32,
                                        first_2s_peak=max(map(abs, start)), first_2s_signal_ms=onset,
                                        sha256=meta["sha"])
    P.save_report()


def verify_upload(key, rejected=0):
    row = read_row(key)
    path = "/api/v1/recordings/" + key
    V.wait_for(lambda: [c for c in P.fixture_calls() if c["path"] == path + "/finish" and c["status"] == 200],
               bool, "original id finished", 180, 1)
    calls = P.fixture_calls()
    creates = [c for c in calls if c.get("id") == key and c["method"] == "POST"]
    assert [c["status"] for c in creates] == [422] * rejected + [200], creates
    for seq, meta in enumerate(row["files"], 1):
        writes = [c for c in calls if c["path"] == path + "/segments/" + str(seq) and c["method"] == "PUT"]
        assert len(writes) == 1 and writes[0]["sameOwner"] and writes[0]["sha256"] == meta["sha"], writes
        raw = subprocess.check_output(["curl","-fsS",P.HOST + path + "/segments/" + str(seq) + "/audio"])
        assert hashlib.sha256(raw).hexdigest() == meta["sha"]
    info.setdefault("verified_uploads", {})[key] = row["files"]
    P.save_report()


def touch_node(node):
    left, top, right, bottom = P.bounds(node)
    P.tap((left + right) // 2, (top + bottom) // 2)


def tap_notification(runner, title="长录音进行中", name="06-notification"):
    # The system chronometer never goes idle. Use the same read-only instrumentation
    # probe as the widget test, in a separate package from the upgraded signed APK.
    def find_title(nodes):
        return next((n for n in nodes if title in n.get("text", "")), None)
    def capture():
        return V.wait_for(lambda: W.shade_nodes(runner), lambda tree: find_title(tree) is not None,
                          "visible microphone notification", 40, .5)
    nodes = capture()
    group = next((n for n in nodes if n.get("resource-id") == "android:id/expand_button_number"), None)
    if group is not None:
        touch_node(group)
        time.sleep(1)
        nodes = capture()
    screen(name)
    ET.ElementTree(nodes[0]).write(OUT / (name + ".xml"), encoding="utf-8")
    assert all("宏观经济学" not in label for label in P.node_labels(nodes))
    touch_node(find_title(nodes))


def audio_state():
    return P.sh("dumpsys audio | grep -Ei 'Actual mode =|Requested mode =|mode .(external|internal). ='",
                check=False).strip()


def vibrations():
    # Restrict the evidence to this APK's own alarm requests, not the dialer's ringing.
    dump = P.sh("dumpsys vibrator_manager", check=False)
    rows = [line.strip() for line in dump.splitlines() if P.PKG in line]
    (OUT / "vibration-history.txt").write_text("\n".join(rows))
    alarms = [line for line in rows if re.search(r"usage\s*[:=]\s*(?:USAGE_)?ALARM\b", line, re.I)]
    # Just after a pattern ends, the service can list that one request twice: once as the
    # current vibration and once in the alarm history. Count each request once.
    return list(dict.fromkeys(alarms))


def verify_motor(name, previous):
    # Capture the framework result after the complete 350 + 180 + 550 ms pattern.
    rows = V.wait_for(vibrations, lambda items: len(items) > len(previous)
                      and not any("running" in item.lower() for item in items),
                      "vibration from signed app " + name, 15, .4)
    new = [row for row in rows if row not in previous]
    (OUT / (name + "-vibration.txt")).write_text("\n".join(new))
    assert len(new) == 1, new
    assert re.search(r"status\s*[:=]\s*finished\b", new[0], re.I), new
    return len(new)


def alert_evidence(name):
    notices = P.sh("dumpsys notification --noredact")
    details = "\n".join(line.strip() for line in notices.splitlines()
                        if "lecture-interrupted" in line or "长录音已暂停" in line)
    (OUT / (name + "-channel.txt")).write_text(details)
    assert "长录音已暂停" in details and "mVibrationEnabled=false" in details, details
    assert re.search(r"id=529 .*importance=4 .*flags=0x2\b", details), details
    assert "|" + P.PKG + "|529|" in P.sh("cmd notification list")


def verify_pause(before, name, caption):
    V.wait_for(lambda: P.dom("document.visibilityState"), lambda s: s == "visible", "app is back")
    see(status, "已暂停")
    reason = see("document.querySelector('#phone-pause span')?.innerText", "录音已暂停")
    see("document.querySelector('button[data-phone=pause]')?.innerText", "继续")
    assert not P.dom("!!document.querySelector('.rl-rec.is-collapsed')")
    assert "|" + P.PKG + "|529|" in P.sh("cmd notification list"), "notice must persist after open"
    paused = P.dom(clock)
    V.capture(name + "-paused", caption)
    assert before <= paused == P.dom(clock)
    click("pause")
    see(status, "录音中")
    V.wait_for(lambda: P.dom(clock), lambda t: t > paused, "same clock resumes")
    assert "|" + P.PKG + "|529|" not in P.sh("cmd notification list")
    V.capture(name + "-resumed", "点继续后接着原来的时间录")
    return dict(before=before, paused=paused, resumed=P.dom(clock), reason=reason)


def exercise_interruption():
    # The debug probe changes the disposable AVD's ringer. No special access for the signed app.
    pkg = "xyz.haoduoyu.personal.nativepreview"
    P.sh("pm grant " + pkg + " android.permission.RECORD_AUDIO")
    P.sh("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS")
    before = P.dom(clock)
    P.sh("input keyevent KEYCODE_HOME")
    previous = vibrations()
    probe = "xyz.haoduoyu.personal.pwa.CompetingMicrophoneTest"
    P.sh("cmd notification allow_dnd " + pkg)
    try:
        job = subprocess.Popen(["adb", "shell", f"am instrument -w -e silent true -e class {probe} {runner}"],
                               stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            state = V.wait_for(audio_state, lambda s: "(external) = SILENT" in s, "silent ringer", 20, .3)
            (OUT / "silent-ringer.txt").write_text(state)
        finally:
            output = job.communicate(timeout=90)[0]
            (OUT / "competing-microphone.txt").write_text(output)
        assert "OK (1 test)" in output, output
    finally:
        P.sh("cmd notification disallow_dnd " + pkg)
    count = verify_motor("silent", previous)
    alert_evidence("interrupt")
    P.sh("cmd statusbar expand-notifications")
    time.sleep(1)
    tap_notification(runner, "长录音已暂停", "07a-alert")
    info["interruption"] = verify_pause(before, "07b", "静音时麦克风被占用，点通知后清楚显示已暂停")
    info["interruption"].update(silent=True, vibrations=count)
    assert "麦克风" in info["interruption"]["reason"]


def exercise_call():
    # No external calls. Only the emulated modem's synthetic incoming number is used.
    number = "5550123"
    before = P.dom(clock)
    P.sh("input keyevent KEYCODE_HOME")
    previous = vibrations()
    try:
        P.adb("emu", "gsm", "call", number)
        # New modem emulators return just OK to "gsm list", even when Android is ringing.
        # Check Android's own telephony state and answer through the phone's call button.
        ringing = V.wait_for(lambda: P.sh("dumpsys telephony.registry | grep mCallState", check=False),
                             lambda s: re.search(r"mCallState\s*=\s*1\b", s),
                             "incoming emulator call", 20, .5)
        (OUT / "call-ringing.txt").write_text(ringing)
        time.sleep(2)
        P.sh("input keyevent KEYCODE_CALL")
        state = V.wait_for(audio_state, lambda s: "IN_CALL" in s, "answered voice call", 35, .5)
        start = time.monotonic()
        (OUT / "call-start.txt").write_text(state)
        V.wait_for(lambda: P.sh("cmd notification list"), lambda s: "|" + P.PKG + "|529|" in s,
                   "ongoing alert already present during the call", 20, .5)
        alert_evidence("call")
        P.sh("cmd statusbar expand-notifications")
        screen("07d-in-call")
        P.sh("cmd statusbar collapse")
        time.sleep(max(0, 180 - (time.monotonic() - start)))
        state = audio_state()
        (OUT / "call-end.txt").write_text(state)
        assert "IN_CALL" in state, state
        assert vibrations() == previous, "must not consume any reminders while on the phone"
        alert_evidence("call-end")
        seconds = round(time.monotonic() - start, 1)
    finally:
        P.adb("emu", "gsm", "cancel", number, check=False)
    ended = time.monotonic()
    V.wait_for(audio_state, lambda s: "NORMAL" in s and "IN_CALL" not in s, "call ended", 25, .4)
    count = verify_motor("after-call", previous)
    latency = round(time.monotonic() - ended, 2)
    P.sh("input keyevent KEYCODE_WAKEUP")
    P.sh("wm dismiss-keyguard")
    P.sh("cmd statusbar expand-notifications")
    screen("07e-hung-up")
    P.sh("cmd statusbar collapse")
    # Launch normally, without tapping the notification: the collapsed recorder must reopen.
    P.sh("am start-activity -W -n " + P.PKG + "/" + P.LAUNCHER
         + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    info["call"] = verify_pause(before, "07f", "通话后从应用图标回来，原位显示暂停")
    info["call"].update(seconds=seconds, vibrations=count, observed_after_hangup_seconds=latency)
    P.save_report()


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


def delayed_grant(draft):
    # The restored chooser legitimately covers the nav key. Test a cold grant
    # in a separate document after checking and classifying the upgrade draft.
    V.fixture("/__lecture-signal?slow=1", "POST")
    P.dom("""Object.keys(localStorage).filter(k => k.startsWith('haoduoyu:lecture:'))
      .forEach(k => localStorage.removeItem(k)); setTimeout(() => location.reload(), 50)""")
    V.wait_for(lambda: V.fixture("/__lecture-signal")["elapsed"], bool, "delayed probe in new document")
    V.wait_for(lambda: P.visible_box(".nav-record"), bool, "cached recorder button")
    P.dom("""window.micOpens = 0;
      const originalMic = navigator.mediaDevices.getUserMedia.bind(navigator.mediaDevices);
      navigator.mediaDevices.getUserMedia = (...args) => { window.micOpens++; return originalMic(...args); };
      void 0""")
    tap(".nav-record")
    assert "稍后再点" in (P.dom("document.querySelector('#phone-record-hint')?.innerText") or "")
    screen("02-not-ready")
    V.fixture("/__lecture-signal?slow=0", "POST")
    V.wait_for(lambda: P.dom("Object.keys(localStorage).some(k => k.startsWith('haoduoyu:lecture:'))"),
               bool, "delayed grant", 45)
    time.sleep(1)
    assert P.dom("window.micOpens") == 0
    assert not P.dom("!!document.querySelector('.nav-record.is-recording,#phone-pause')")
    assert "|" + P.PKG + "|528|" not in P.sh("cmd notification list")
    assert P.sh("ls " + lessons).split() == [draft]
    info["delayed_grant"] = {"web_opens":0, "automatic_start":False}
    P.save_report()


def storage(stage):
    # Only these isolated AVD paths. du reports allocated KiB, not uncompressed ZIP lengths.
    apk = P.sh("pm path " + P.PKG).strip().splitlines()[0].split(":", 1)[1]
    data = "/data/user/0/" + P.PKG
    model = data + "/no_backup/vosk-model-small-cn-0.22"

    def kib(path):
        value = P.sh(f"if [ -d '{path}' ]; then du -sk '{path}'; else echo 0; fi")
        return int(value.split()[0])

    info.setdefault("storage", {})[stage] = {
        "apk_bytes": int(P.sh(f"stat -c %s '{apk}'").strip()),
        "code_kib": kib(apk.rsplit("/", 1)[0]), "data_kib": kib(data),
        "model_in_data_kib": kib(model), "lectures_in_data_kib": kib(lessons),
    }
    P.save_report()


def arm_latency_probe():
    P.adb("logcat", "-c")
    P.dom(r"""(() => {
      const times = window.captionTimes = {};
      const receive = window.__phoneRecorder;
      window.addEventListener('pointerup', () => { times.up = Date.now(); }, {once:true,capture:true});
      window.__phoneRecorder = snapshot => {
        receive(snapshot);
        const row = snapshot?.rows?.find(r => r.active);
        if (!row) return;
        times.unavailable = !!row.captions?.unavailable;
        if (times.shown || !/[一-龥]/.test(row.captions?.text || '')) return;
        requestAnimationFrame(() => {
          const words = document.querySelector('#phone-words');
          if (document.visibilityState === 'visible' && words?.getClientRects().length &&
              words.innerText.includes(row.captions.text)) {
            times.shown = Date.now();
            window.__phoneRecorder = receive;
          }
        });
      };
      window.unhookTimes = () => { window.__phoneRecorder = receive; };
    })()""")


def collect_latency(stage):
    until = time.monotonic() + 12
    while True:
        ui = P.dom("window.captionTimes")
        if ui.get("shown") or ui.get("unavailable") or time.monotonic() >= until:
            break
        time.sleep(.4)
    P.dom("window.unhookTimes()")
    log = P.adb("logcat", "-d", "-s", "RecordingProbe:I")
    timing = {k:int(v) for k,v in re.findall(r"RecordingProbe\s*:\s+(pcm|signal|install|load) (\d+)", log)}
    result = dict(tap_to_pcm_ms=timing["pcm"] - ui["up"], install_ms=timing.get("install"),
                  decoder_load_ms=timing.get("load"), unavailable=ui.get("unavailable"),
                  tap_to_chinese_ms=ui["shown"] - ui["up"] if ui.get("shown") else None,
                  signal_to_chinese_ms=ui["shown"] - timing["signal"]
                  if "signal" in timing and ui.get("shown") else None)
    info.setdefault("signed_latency", {})[stage] = result
    storage(stage)
    print("Signed AVD", stage, result, info["storage"][stage], flush=True)
    assert result["tap_to_pcm_ms"] >= 0 and P.dom(status) == "录音中"
    if info["preview"]:
        assert timing.get("load") is not None and not result["unavailable"]
    screen(stage + "-captions")


def signed_pcm_fallback(pcm):
    # Even if the AVD did not route its virtual microphone, exercise the
    # installed signed decoder via the existing page PCM port. No fake words,
    # no fake recorder snapshot. Report separately from visible mic captions.
    blocks = [base64.b64encode(pcm[i:i + 3200]).decode() for i in range(0, len(pcm), 3200)]
    P.dom("""((blocks) => {
      const id = crypto.randomUUID(), previous = window.__haoduoyuPreview;
      const send = (action, pcm) => HaoduoyuVoicePort.postMessage(JSON.stringify({type:'preview', id, action, pcm}));
      window.__haoduoyuPreview = event => {
        if (event.id !== id) return previous?.(event);
        if (!window.bridgeMs && /[一-龥]/.test(event.text || '')) window.bridgeMs = performance.now() - began;
      };
      send('start');
      const began = performance.now();
      send('audio', blocks.shift());
      const timer = setInterval(() => {
        if (blocks.length) send('audio', blocks.shift());
        else clearInterval(timer);
      }, 100);
      window.endBridgeProbe = () => {
        clearInterval(timer);
        window.__haoduoyuPreview = previous;
        send('stop');
      };
    })(""" + json.dumps(blocks) + ")")
    try:
        info["signed_pcm_port_to_chinese_ms"] = round(V.wait_for(
            lambda: P.dom("window.bridgeMs"), bool, "signed decoder response to direct PCM", 18, .25))
        P.save_report()
    finally:
        P.dom("window.endBridgeProbe()")


# What the website opens for cloud captions: a 16 kHz AudioContext and a WebRTC connection that sends its
# track. Both ends are in this page, so there is no provider, no key and no request.
RTC_PROBE = """(() => {
  const probe = window.rtcProbe = {state:'opening', sent:0};
  probe.run = async () => {
    const context = new AudioContext({sampleRate:16000}), tone = context.createOscillator(), out = context.createMediaStreamDestination();
    const here = new RTCPeerConnection(), there = new RTCPeerConnection();
    probe.close = async () => { here.close(); there.close(); tone.stop(); await context.close(); probe.state = 'closed'; };
    // Either end may name its address before the other one knows about it.
    let known;
    const both = new Promise(done => { known = done; });
    for (const [from, to] of [[here, there], [there, here]])
      from.addEventListener('icecandidate', ({candidate}) => { if (candidate) both.then(() => to.addIceCandidate(candidate)).catch(() => {}); });
    tone.connect(out);
    tone.start();
    await context.resume();
    here.addTrack(out.stream.getAudioTracks()[0], out.stream);
    here.createDataChannel('oai-events');
    await here.setLocalDescription(await here.createOffer());
    await there.setRemoteDescription(here.localDescription);
    await there.setLocalDescription(await there.createAnswer());
    await here.setRemoteDescription(there.localDescription);
    known();
    probe.look = async () => {
      let sent = 0;
      for (const one of (await here.getStats()).values()) if (one.type === 'outbound-rtp') sent += one.bytesSent;
      Object.assign(probe, {state:here.connectionState, audio:context.state, rate:context.sampleRate, sent});
      return {state:probe.state, audio:probe.audio, rate:probe.rate, sent};
    };
  };
  probe.run().catch(error => { probe.state = 'failed: ' + error; });
})()"""


def webrtc_beside_the_recording():
    """The recorder pauses itself in communication mode, as for a call. The website's connection must not cause that."""
    def recording(stage):
        mode = audio_state()
        assert "NORMAL" in mode and "IN_COMMUNICATION" not in mode and "IN_CALL" not in mode, (stage, mode)
        assert P.dom(status) == "录音中", stage
        assert "|" + P.PKG + "|529|" not in P.sh("cmd notification list"), stage
        return P.dom(clock)

    began = recording("before")
    P.dom(RTC_PROBE)
    look = "rtcProbe.look ? rtcProbe.look() : {state:rtcProbe.state}"
    def connected(seen):
        assert not seen["state"].startswith("failed"), seen
        recording("while connecting")
        return seen["state"] == "connected" and seen["audio"] == "running"
    first = V.wait_for(lambda: P.dom(look), connected, "in-page WebRTC connection", 40, .3)
    opened, start = recording("connected"), time.monotonic()
    while time.monotonic() - start < 8:
        recording("while sending")
        time.sleep(.3)
    last = P.dom(look)
    assert last["state"] == "connected" and last["rate"] == 16000 and last["sent"] > first["sent"], (first, last)
    held = recording("still sending")
    assert held > opened, (opened, held)
    P.dom("rtcProbe.close()")
    for _ in range(6):
        recording("after closing")
        time.sleep(.5)
    ended = recording("afterwards")
    assert ended > held, (held, ended)
    assert not any(t["state"] == "paused" for t in P.dom("fakeCloud.takes"))
    info["webrtc_beside_recording"] = {"clock":[began, opened, held, ended], "bytes":last["sent"], "mode":audio_state()}
    P.save_report()


def cloud_captions(key):
    """The app's half of cloud captions, with a synthetic page. No provider, no key and no request."""
    words = "document.querySelector('#phone-words').textContent"
    # This website is older than the feature: it never asks, so nothing may have run so far.
    assert P.dom("HaoduoyuApp.cloudCaptions === 1 && window.__phoneCloudCaptions === undefined")
    requests = len(P.fixture_calls())
    P.dom("""(() => {
      const fake = window.fakeCloud = {takes:[], stopped:[], chunks:[], stream:null, id:null};
      fake.tell = (action, more = {}) => HaoduoyuVoicePort.postMessage(JSON.stringify(
        {type:'cloud-captions', v:1, action, pageOwner:window.__recordingOwner(), ...more}));
      fake.start = id => {
        fake.id = id;
        fake.chunks = [];
        fake.stream = crypto.randomUUID();
        fake.tell('start', {id, stream:fake.stream, sampleRate:16000});
      };
      fake.text = (from, final, partial) => fake.tell('text',
        {id:fake.id, stream:fake.stream, from, final, partial, covered:3200 * fake.chunks.length});
      window.__phoneCloudCaptions = event => {
        if (event.event === 'chunk') {
          if (event.stream !== fake.stream) return false;
          fake.chunks.push([event.seq, event.at, atob(event.pcm16).length, event.sampleRate, event.id]);
        } else fake[event.event === 'take' ? 'takes' : 'stopped'].push(event);
        return true;
      };
      fake.tell('watch');
    })()""")

    def take(state, showing=True):
        return V.wait_for(lambda: P.dom("fakeCloud.takes.at(-1)"),
                          lambda t: t and t["id"] == key and t["state"] == state and t["showing"] is showing,
                          "take " + state, 15, .2)

    def lend():
        P.dom("fakeCloud.start(" + json.dumps(key) + ")")
        chunks = V.wait_for(lambda: P.dom("fakeCloud.chunks"), lambda c: len(c) >= 5, "recorded sound for the page", 15, .2)
        # A slow emulator may drop a piece, which leaves a gap in the numbers and nothing else.
        assert all(at == seq * 3200 and size == 6400 and rate == 16000 and owner == key
                   for seq, at, size, rate, owner in chunks), chunks
        assert all(a[0] < b[0] for a, b in zip(chunks, chunks[1:])), chunks
        return len(chunks)

    def stopped(reason):
        V.wait_for(lambda: P.dom("fakeCloud.stopped.map(s => s.reason)"), lambda r: r and r[-1] == reason, "stream ended: " + reason, 15, .2)

    seen = take("recording")
    assert seen["owner"] == P.dom("window.__recordingOwner()") and seen["v"] == 1
    time.sleep(1)
    assert P.dom("fakeCloud.chunks.length") == 0, "no sound before the page asks"
    webrtc_beside_the_recording()
    pieces = [lend()]
    P.dom("fakeCloud.text(0, ['云端第一句。'], '云端还没说完')")
    see(words, "云端第一句。\n云端还没说完")
    P.dom("fakeCloud.text(0, ['云端第一句。', '云端第二句。'], '')")
    shown = see(words, "云端第一句。\n云端第二句。")
    assert shown.count("云端第一句。") == 1 and "云端还没说完" not in shown, shown
    screen("cloud-words")
    click("collapse")
    take("recording", False)
    tap(".nav-record")
    take("recording")
    # Pausing ends the stream on the phone's side. The words stay where they are.
    click("pause")
    stopped("paused")
    take("paused")
    see(status, "已暂停")
    assert P.dom(words).count("云端第二句。") == 1
    click("pause")
    take("recording")
    pieces.append(lend())
    P.dom("fakeCloud.text(0, [], '离开时说到一半')")
    see(words, "云端第二句。\n")
    see(words, "离开时说到一半")
    before = P.dom(clock)
    P.sh("input keyevent KEYCODE_HOME")
    time.sleep(3)
    P.sh("am start-activity -W -n " + P.PKG + "/" + P.LAUNCHER
         + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    V.wait_for(lambda: P.dom("document.visibilityState"), lambda s: s == "visible", "app is back")
    stopped("background")
    take("recording")
    assert "离开时说到一半" in P.dom(words)
    V.wait_for(lambda: P.dom(clock), lambda c: c and c > before, "the recording went on")
    # A page that no longer wants the sound just says so.
    pieces.append(lend())
    ended = P.dom("fakeCloud.stopped.length")
    P.dom("fakeCloud.stream = null")
    time.sleep(2)
    assert P.dom("fakeCloud.stopped.length") == ended
    assert P.dom(status) == "录音中"
    info["cloud_captions"] = {"pieces":pieces, "requests":len(P.fixture_calls()) - requests}
    P.dom("delete window.__phoneCloudCaptions")
    P.save_report()


def exercise(args):
    global tone, runner
    P.prepare_phone()
    P.root_adb()
    P.set_network(True)
    P.adb("install", args.old, timeout=240)
    V.fixture("/__widget_login", "POST")
    P.fit_viewport()  # completes before creating any data
    P.sh(f"pm grant {P.PKG} android.permission.RECORD_AUDIO")
    # AVD mute also replaces injected samples with a faint non-zero signal.
    # The only configured source on this runner is the synthetic monitor.
    P.adb("emu", "avd", "hostmicon", check=False)
    P.launch("before", extra=P.EMULATOR_HOST)
    P.wait_for_worker()
    P.dom("localStorage.setItem('upgrade-draft','课后整理笔记'); document.cookie='fixture=lecture; path=/; Max-Age=3600'")
    screen("01-before")
    info["uid"] = version("5.3.1", "01-installed")
    # Hold an unacknowledged short recording in the old cache across the actual replacement.
    P.dom("""window.__haoduoyuNativeRecord=e=>window.oldVoice=e.event;
      window.clip=action=>HaoduoyuVoicePort.postMessage(JSON.stringify({type:'native-record',id:'lecture-upgrade',action}));
      clip('start')""")
    see("window.oldVoice", "started")
    time.sleep(2)
    P.dom("clip('stop')")
    see("window.oldVoice", "finished")
    assert P.dom("JSON.parse(localStorage.getItem('haoduoyu.session.v1')).diaryPage === true")
    assert not P.dom("localStorage.getItem('haoduoyu:lecture:public-business')")
    assert "Success" in P.adb("install", "-r", args.previous, timeout=240)
    P.sh(f"pm grant {P.PKG} android.permission.POST_NOTIFICATIONS")
    P.launch("previous", extra=P.EMULATOR_HOST)
    P.wait_for_worker()
    assert info["uid"] == version("5.3.3", "01-previous")
    V.wait_for(lambda: P.visible_box(".mobile-nav-item[data-nav=diary]"), bool, "5.3.3 diary")
    time.sleep(2)
    start_take()
    draft = P.sh("ls " + lessons).strip()
    # Cross a real five-minute AAC boundary in the official previous APK.
    V.wait_for(lambda: read_row(draft)["saved"], lambda ms: ms >= 300000,
               "5.3.3 automatic file rotation", 480, 4)
    time.sleep(2)
    click("pause")
    see(status, "已暂停")
    click("pause")
    see(status, "录音中")
    time.sleep(2)
    tap(".nav-record")
    see("document.querySelector('#phone-choice')?.innerText", "长录音")
    original = read_row(draft)
    assert original["mode"] == "pick" and original["ended"] and len(original["files"]) == 3
    assert original["files"][1]["start"] == 300000 and original["saved"] > 300000
    assert not any(c.get("id") == draft for c in P.fixture_calls())
    storage("5.3.3")
    assert "Success" in P.adb("install", "-r", args.apk, timeout=240)
    storage("candidate-installed")
    info["install"] = "adb install -r"
    P.launch("after", extra=P.EMULATOR_HOST)
    see("document.querySelector('#phone-choice')?.innerText", "长录音")
    upgraded = read_row(draft)
    assert upgraded["mode"] == "pick" and upgraded["files"] == original["files"]
    assert upgraded["owner"] == original["owner"] and upgraded["saved"] == original["saved"]
    for seq, meta in enumerate(upgraded["files"], 1):
        data = subprocess.check_output(["adb", "exec-out", "cat", f"{lessons}/{draft}/{seq}.m4a"])
        assert hashlib.sha256(data).hexdigest() == meta["sha"]
    assert not any(c.get("id") == draft for c in P.fixture_calls())
    screen("02-upgraded-draft")
    # The shell offers two kinds of recording here. The website's own sheet has three columns.
    info["chooser_columns"] = P.dom(
        "getComputedStyle(document.querySelector('#phone-choice .rl-kinds')).gridTemplateColumns.split(' ').length")
    P.publish("Chooser under the website's Content-Security-Policy", {"columns": info["chooser_columns"]})
    assert info["chooser_columns"] == 2
    V.fixture("/__lecture", "POST")
    tap('[data-phone=kind][data-mode="long"]')
    click("done")
    verify_upload(draft)
    info["original_draft_533"] = {"parts":len(upgraded["files"]), "ms":upgraded["saved"], "verified":True}
    P.save_report()
    delayed_grant(draft)
    P.wait_for_worker()
    time.sleep(3)
    screen("02-after")
    assert info["uid"] == version("5.4.0", "02-upgraded")
    assert P.dom("localStorage.getItem('upgrade-draft')") == "课后整理笔记"
    assert "fixture=lecture" in P.dom("document.cookie")
    cache = "/data/user/0/" + P.PKG + "/cache/voice-fixture"
    assert ".m4a.json" in P.sh("ls " + cache)
    P.dom("HaoduoyuVoicePort.postMessage(JSON.stringify({type:'native-record',id:'lecture-upgrade',action:'ack'}))")
    V.wait_for(lambda: P.sh("ls " + cache), lambda text: ".m4a.json" not in text, "old receipt acknowledged")
    # Exercise the real chooser renderer at its segment boundaries, without
    # sending a synthetic id to the service or recording hours of filler.
    limits = P.dom("""(() => {
      const owner = window.__recordingOwner();
      const result = [2,24,25].map(parts => {
        window.__phoneRecorder({owner, rows:[{id:'choice-' + parts, mode:'pick', parts, saved:parts * 1000}]});
        const sheet = document.querySelector('#phone-choice');
        const disabled = [...sheet.querySelectorAll('[data-phone=kind]:disabled')].map(b => b.dataset.mode);
        sheet.querySelector('[data-mode=long]').click();
        return {parts, disabled, selected:sheet.querySelector('.is-on').dataset.mode};
      });
      window.__phoneRecorder({owner, rows:[]});
      return result;
    })()""")
    assert limits == [{"parts":n, "disabled":(["diary"] if n > 24 else []), "selected":"long"}
                      for n in [2, 24, 25]], limits
    info["choice_limits"] = limits
    info["preview"] = P.dom("!!HaoduoyuApp.localPreview")
    P.adb("install", "-r", args.probe + "/debug/app-debug.apk")
    P.adb("install", "-r", "-t", args.probe + "/androidTest/debug/app-debug-androidTest.apk")
    runner = re.search(r"instrumentation:(\S+/androidx.test.runner.AndroidJUnitRunner)",
                       P.sh("pm list instrumentation"))[1]
    tone = microphone()
    print("Virtual microphone:", info["input"], flush=True)
    V.fixture("/__lecture", "POST")
    V.wait_for(lambda: P.visible_box(".mobile-nav-item[data-nav=diary]"), bool, "authenticated diary")
    known = set(P.sh("ls " + lessons).split())
    # Deliberately synthesize a click after moving away and back. Both the
    # native command and the site's MediaRecorder must remain idle.
    assert P.dom("""(() => {
      const key = document.querySelector('.nav-record');
      const box = key.getBoundingClientRect();
      const x = box.left + box.width / 2, y = box.top + box.height / 2;
      for (const [type,dx] of [['pointerdown',0],['pointermove',15],['pointerup',0],['click',0]])
        key.dispatchEvent(new PointerEvent(type,{bubbles:true,cancelable:true,detail:1,
          isPrimary:true,pointerId:7,clientX:x+dx,clientY:y}));
      return true;
    })()""")
    time.sleep(1)
    assert not P.dom("!!document.querySelector('#phone-pause')")
    assert set(P.sh("ls " + lessons).split()) == known
    policy = P.watch_policy()
    arm_latency_probe()
    # Force the second tap at the tricky boundary, after the native snapshot
    # cleared "opening" but before the double-tap interval has elapsed.
    P.dom("""(() => {
      const receive = window.__phoneRecorder;
      window.__phoneRecorder = snapshot => {
        receive(snapshot);
        if (!snapshot?.rows?.some(r => r.active)) return;
        window.__phoneRecorder = receive;
        document.querySelector('[data-phone=finish]').click();
        window.secondTap = true;
      };
    })()""")
    info["entry"] = dict(taps_to_recording=1, clock=start_take())
    assert P.dom("window.secondTap") is True
    P.recorder_page(policy)
    assert P.visible_box("#phone-words")
    collect_latency("first")
    screen("record-full")
    click("collapse")
    assert not P.visible_box("#phone-pause")
    before = P.dom(clock)
    V.wait_for(lambda: P.dom(clock), lambda c: c and c > before, "collapsed timer advances")
    screen("record-collapsed")
    tap(".nav-record")
    assert P.visible_box("#phone-words") and P.dom(status) == "录音中"
    if not info["preview"]:
        see("document.querySelector('#phone-words')?.innerText", "原声继续录制")
    click("captions")
    assert P.dom("document.querySelector('#phone-words').hidden")
    screen("05-collapsed")
    click("captions")
    assert P.visible_box("#phone-words")
    assert P.dom("window.micOpens") == 0
    time.sleep(4)
    screen("05-record")
    key, = set(P.sh("ls " + lessons).split()) - known
    before = P.dom(clock)
    # This disposable CI image normally wakes directly to the launcher. Enable its
    # swipe screen, without setting credentials or changing any notification policy.
    P.sh("locksettings set-disabled false", check=False)
    P.sh("input keyevent KEYCODE_HOME")
    P.sh("input keyevent KEYCODE_SLEEP")
    time.sleep(16)
    P.sh("input keyevent KEYCODE_WAKEUP")
    screen("06-lock")
    (OUT / "keyguard.txt").write_text(P.sh("dumpsys window policy | grep -Ei 'keyguard|showing=|occluded='", check=False))
    P.sh("wm dismiss-keyguard")
    time.sleep(1)
    P.sh("cmd statusbar expand-notifications")
    time.sleep(1)
    tap_notification(runner)
    time.sleep(2)
    V.wait_for(lambda: P.dom("document.visibilityState"), lambda state: state == "visible", "notification returned to the app")
    see(status, "录音中")
    after = P.dom(clock)
    assert after > before and before > "00:00", (before, after)
    info["sleep"] = [before, after]
    V.capture("07-return", "点通知回到原来的课")
    exercise_interruption()
    exercise_call()
    _, saved = pause_once(key, "wrap", read_row(key))
    assert saved >= after
    assert read_row(key)["saved"] > 0
    verify_first_segment(key, "first")
    screen("08-pause")
    assert saved == P.dom(clock)
    assert "|" + P.PKG + "|529|" not in P.sh("cmd notification list")
    P.set_network(False)
    click("pause")
    see(status, "录音中")
    time.sleep(4)
    assert P.dom(clock) > saved
    V.capture("09-offline", "断网后继续")
    choose("long", listen_key=key)
    assert not any(c.get("id") == key for c in P.fixture_calls())
    screen("10-local")
    P.set_network(True)
    verify_upload(key)
    tap(".mobile-nav-item.library-link")
    see(library, "长录音")
    screen("11-library")
    # A cancelled discard must keep the original choice, and a confirmed one must never reach the server.
    arm_latency_probe()
    start_take()
    collect_latency("repeat")
    discard, = set(P.sh("ls " + lessons).split()) - known - {key}
    cloud_captions(discard)
    click("finish")
    see("document.querySelector('#phone-choice')?.innerText", "长录音")
    saved_words = read_row(discard).get("captionDraft", "")
    for line in ("云端第一句。", "云端第二句。", "离开时说到一半"):
        assert saved_words.count(line) == 1, (line, saved_words)
    assert "云端还没说完" not in saved_words
    verify_first_segment(discard, "repeat")
    # Real system back: out of the discard question, then keep the take for later. Never delete.
    click("drop")
    see("document.querySelector('#phone-choice')?.innerText", "不要这段")
    P.sh("input keyevent KEYCODE_BACK")
    see("document.querySelector('#phone-choice')?.innerText", "稍后归类")
    P.sh("input keyevent KEYCODE_BACK")
    V.wait_for(lambda: P.dom("!document.querySelector('#phone-choice')"), bool, "back put the take aside")
    assert read_row(discard)["deferred"] is True and len(read_row(discard)["files"]) >= 1
    info["back_keeps_take"] = True
    assert read_row(discard)["mode"] == "pick" and not any(c.get("id") == discard for c in P.fixture_calls())
    tap('#phone-uploads [data-id="' + discard + '"] [data-phone=classify]')
    see("document.querySelector('#phone-choice')?.innerText", "长录音")
    click("drop")
    click("cancel")
    click("drop")
    click("discard")
    V.wait_for(lambda: P.sh("ls " + lessons), lambda ids: discard not in ids, "confirmed local discard")
    assert not any(c.get("id") == discard for c in P.fixture_calls())
    info["discard"] = True
    for fault in ("reject", "lose"):
        mode = "diary"
        known = set(P.sh("ls " + lessons).split())
        if fault == "reject":
            # Let the 1.5 s command retry window expire before delivering
            # the first active snapshot. A tap 30 ms later must not finish it.
            P.dom("""(() => {
              const receive = window.__phoneRecorder;
              let pending = false;
              window.__phoneRecorder = snapshot => {
                if (!snapshot?.rows?.some(r => r.active)) return receive(snapshot);
                if (pending) return;
                pending = true;
                setTimeout(() => {
                  window.__phoneRecorder = receive;
                  receive(snapshot);
                  setTimeout(() => {
                    document.querySelector('[data-phone=finish]').click();
                    window.slowSecondTap = true;
                  }, 30);
                }, 1800);
              };
            })()""")
        start_take()
        if fault == "reject":
            V.wait_for(lambda: P.dom("window.slowSecondTap"), bool, "delayed double tap")
            time.sleep(1)
            assert P.dom(status) == "录音中"
            info["slow_double_tap"] = True
        short = next(k for k in P.sh("ls " + lessons).split() if k not in known)
        time.sleep(3)
        # Force one permanent refusal before creation and one lost successful reply.

        assert V.fixture("/__create-fault?once=" + fault, "POST") == fault
        P.set_network(False)
        choose(mode)
        card = '#phone-uploads [data-id="' + short + '"]'
        see("document.querySelector('" + card + "')?.innerText", "等待上传")
        assert not any(c.get("id") == short for c in P.fixture_calls())
        original = read_row(short)["files"]
        P.set_network(True)
        seen = see("document.querySelector('" + card + "')?.innerText", "重试")
        assert "已上传" not in seen and read_row(short)["files"] == original
        screen("11-" + fault)
        if fault == "reject":
            assert read_row(short)["blocked"] and read_row(short)["next"] == 0
            P.sh("am force-stop " + P.PKG)
            P.launch("refused-create-restart", extra=P.EMULATOR_HOST)
            tap(".mobile-nav-item.library-link")
            see("document.querySelector('" + card + "')?.innerText", "网站未接收")
            assert len([c for c in P.fixture_calls() if c.get("id") == short]) == 1
            tap(card + ' [data-phone=retry]')
        verify_upload(short, rejected=int(fault == "reject"))
        V.wait_for(lambda: P.dom("!document.querySelector('" + card + "')"), bool, "pending card retired")
        assert read_row(short)["files"] == original
        info.setdefault("creation_faults", {})[fault] = fault
        result = V.fixture("/api/v1/recordings/" + short)["data"]
        assert result["mode"] == mode and result["segment_count"] == 1


def arm_caption_change(scenario):
    # Change only the preview in a real snapshot, during the actual touch.
    # Do not simulate a pause command, a service reply or the saved file.
    P.dom("""((scenario) => {
      const receive = window.__phoneRecorder;
      // A drag away and back may generate a click. It must leave the capture
      // running and the temporary bottom inset released before a real tap.
      const button = document.querySelector('[data-phone=pause]');
      const box = button.getBoundingClientRect(), bottom = button.closest('#phone-pause').style.bottom;
      for (const [type, dx] of [['pointerdown',0], ['pointermove',15], ['pointerup',0], ['click',0]]) {
        button.dispatchEvent(new PointerEvent(type, {bubbles:true, cancelable:true, detail:1,
          isPrimary:true, pointerId:8, clientX:box.x + box.width/2 + dx, clientY:box.y + box.height/2}));
      }
      if (bottom !== button.closest('#phone-pause').style.bottom) throw Error('stale pause inset');
      let latest;
      window.__phoneRecorder = snapshot => {
        latest = snapshot;
        receive(snapshot);
      };
      window.changeCaption = () => {
        window.__phoneRecorder = receive;
        const unavailable = scenario === 'retry';
        const text = unavailable ? '故障前的字幕仍在' : '一二三四五六七八九十'.repeat(24);
        const captions = {text, unavailable};
        receive({...latest, rows:latest.rows.map(r => r.active ? {...r, captions} : r)});
        const words = document.querySelector('#phone-words');
        const retry = document.querySelector('[data-phone=retry-captions]');
        return unavailable ? !!retry.getClientRects().length && words.innerText.includes(text) && words.innerText.includes('原声继续录制')
                           : words.innerText === text && words.scrollHeight > words.clientHeight;
      };
      window.hasActiveRow = () => latest?.rows?.some(r => r.active && !r.paused);
    })(""" + json.dumps(scenario) + ")")
    V.wait_for(lambda: P.dom("window.hasActiveRow()"), bool, "native row for caption reflow")


def pause_once(key, scenario, before):
    # Wait only for a foreground, enabled, hit-testable button. Do not wait for
    # the displayed time to advance or send a second gesture if the first misses.
    if scenario != "unlock":
        arm_caption_change(scenario)
    point = V.wait_for(lambda: P.dom("""(() => {
      const button = document.querySelector('#phone-pause [data-phone=pause]');
      if (document.hidden || !document.hasFocus() || !button || button.disabled ||
          button.innerText !== '暂停' || document.querySelector('.nav-record-status')?.innerText !== '录音中') return;
      const center = () => {
        const r = button.getBoundingClientRect();
        return {x:r.left + r.width/2, y:r.top + r.height/2};
      };
      const point = center();
      if (!button.contains(document.elementFromPoint(point.x, point.y))) return;
      const probe = window.pauseProbe = {ready:Date.now(), point, touches:[],
        clock:document.querySelector('.nav-record .nav-label').innerText};
      for (const type of ['pointerdown', 'pointerup']) {
        window.addEventListener(type, e => {
          probe.touches.push([type, e.target.closest('[data-phone]')?.dataset.phone, e.isTrusted]);
          if (type === 'pointerdown') {
            probe.downMs = Date.now() - probe.ready;
            if (window.changeCaption) {
              probe.changed = window.changeCaption();
              delete window.changeCaption;
            }
          }
          probe[type] = center();
        }, {capture:true, once:true});
      }
      return point;
    })()"""), bool, "first interactive pause target", 20, .02)
    P.web_command("Input.dispatchTouchEvent", {"type":"touchStart", "touchPoints":[point]})
    P.web_command("Input.dispatchTouchEvent", {"type":"touchEnd", "touchPoints":[]})
    probe = V.wait_for(lambda: P.dom("window.pauseProbe"), lambda p: len(p["touches"]) == 2,
                       "one down and up on pause")
    info[scenario + "_pause"] = probe
    P.save_report()
    assert probe["touches"] == [["pointerdown", "pause", True], ["pointerup", "pause", True]], probe
    assert probe["pointerdown"] == point == probe["pointerup"], probe
    if scenario != "unlock":
        assert probe["changed"], probe
    see(status, "已暂停")
    see("document.querySelector('#phone-pause [data-phone=pause]')?.innerText", "继续")
    saved = P.dom(clock)
    manifest = read_row(key)
    assert manifest["paused_at"] >= probe["ready"] > before.get("paused_at", 0)
    assert manifest["mode"] == "pick" and not manifest.get("ended")
    assert manifest["saved"] > before["saved"] and manifest["files"][:-1] == before["files"]
    screen("pause-" + scenario)
    assert saved >= probe["clock"] and saved == P.dom(clock)
    assert read_row(key)["files"] == manifest["files"]
    # A touch ending on the button can still produce a click on a different
    # element. Require one accepted bridge command and an actual sealed tail.
    log = P.adb("logcat", "-d", "-s", "HaoduoyuPwa:I")
    accepted = [action for action, ms in re.findall(r"audio lecture (pause|finish) (\d+)", log)
                if int(ms) >= probe["ready"]]
    probe.update(paused=saved, sealed_ms=manifest["saved"], accepted=accepted)
    P.save_report()
    assert accepted == ["pause"], probe
    return manifest, saved


def exercise_recovery():
    known = set(P.sh("ls " + lessons).split())
    # No wait for a timer or service snapshot before locking.
    assert P.tap_web(".nav-record")
    P.sh("input keyevent KEYCODE_SLEEP")
    try:
        key = V.wait_for(lambda: next((k for k in P.sh("ls " + lessons).split() if k not in known), None),
                         bool, "instant lock still starts the original")
        folder = lessons + "/" + key
        time.sleep(3)
        # Only local decoding may continue with the display off. Audio and text
        # must stay private until classification, even after rotating the file.
        def decoder_bound():
            return "OfflineCaptionService" in P.sh("dumpsys activity services " + P.PKG)
        V.wait_for(decoder_bound, lambda bound: bound == info["preview"], "locked caption service", 10, .5)
        info["locked_decoder"] = info["preview"]
        assert "|" + P.PKG + "|528|" in P.sh("cmd notification list")
        info["instant_lock"] = True
        V.wait_for(lambda: read_row(key)["saved"], lambda ms: ms >= 300000, "locked file rotation", 480, 4)
        time.sleep(6)
        locked = read_row(key)
        assert locked["saved"] == 300000 and len(locked["files"]) == 1
    finally:
        P.sh("input keyevent KEYCODE_WAKEUP")
        V.wait_for(lambda: P.sh("dumpsys power | grep mWakefulness=", check=False),
                   lambda text: "mWakefulness=Awake" in text, "display awake")
        P.sh("wm dismiss-keyguard")
    # The recorder was the foreground activity when the screen went off.
    # Do not relaunch it or wait for another layout pass after unlocking.
    manifest, saved = pause_once(key, "unlock", locked)
    V.wait_for(decoder_bound, lambda bound: not bound, "pause releases caption service", 15, .5)
    info["locked_draft_chars"] = len(manifest.get("captionDraft", ""))
    assert "mIsShowing=false" in P.sh("dumpsys window policy | grep mIsShowing=")
    assert manifest["paused_at"] > manifest["started_at"] and manifest["saved"] > 300000
    assert len(manifest["files"]) == 2 and manifest["files"][1]["start"] == 300000
    assert not any(c.get("id") == key for c in P.fixture_calls())
    info["rotation"] = []
    boundary = bytearray()
    for i, meta in enumerate(manifest["files"], 1):
        data = subprocess.check_output(["adb", "exec-out", "cat", folder + "/" + str(i) + ".m4a"])
        assert hashlib.sha256(data).hexdigest() == meta["sha"]
        with tempfile.NamedTemporaryFile(suffix=".m4a") as audio:
            audio.write(data)
            audio.flush()
            decoded = subprocess.check_output(["ffmpeg", "-v", "error", "-i", audio.name, "-f", "s16le", "-"])
        assert abs(len(decoded) / 32 - meta["duration"]) < 500
        # Save only the synthetic audio around the exact AAC container switch, without gain adjustment.
        boundary.extend(decoded[-6 * 32000:] if i == 1 else decoded[:6 * 32000])
        peaks = [max(map(abs, array("h", decoded[b:b + 32000]))) for b in range(0, len(decoded) - 31999, 32000)]
        assert peaks
        info["rotation"].append(dict(ms=meta["duration"], bytes=len(data), decoded_samples=len(decoded)//2,
                                     first_peak=peaks[0], last_peak=peaks[-1], peak=max(peaks), quiet_seconds=peaks.count(0),
                                     sha256=meta["sha"]))
        if tone:
            info["rotation"][-1]["speech_match"] = [speech_match(tone[2], block) for block in
                (decoded, decoded[len(decoded)//4*2:], decoded[-8 * 32000:])]
    wav("device-boundary.wav", boundary, 16000)
    P.set_network(False)
    P.sh("am force-stop " + P.PKG)
    P.launch("offline-restart", extra=P.EMULATOR_HOST)
    see(status, "已暂停")
    assert not P.dom("navigator.onLine")
    V.capture("16a-offline-paused", "断网重开仍能看到暂停的课")
    click("pause")
    see(status, "录音中")
    V.wait_for(lambda: P.dom(clock), lambda t: t > saved, "offline clock resumes")
    V.capture("16b-offline-resumed", "没有网络也能继续同一堂课")
    pause_once(key, "retry", read_row(key))
    P.set_network(True)
    click("pause")
    see(status, "录音中")
    prior = read_row(key)["saved"]
    time.sleep(4)
    P.sh("am force-stop " + P.PKG)
    P.launch("interrupted", extra=P.EMULATOR_HOST)
    see(status, "已暂停")
    assert read_row(key)["saved"] >= prior + 3000, "unfinished AAC tail missing"
    click("pause")
    see(status, "录音中")
    time.sleep(4)
    choose("long")
    verify_upload(key)
    info["recovered_id"] = key
    info["microphone_match"] = all(entry["peak"] > 200 and max(entry["speech_match"]) > .25
                                   for entry in info["rotation"])
    assert not P.report["failures"]


def exercise_decoding():
    # Collect direct PCM evidence independently of the subsequent screen-lock
    # and AAC tests. It must never be counted as a microphone UI transcript.
    P.set_network(False)
    pkg = "xyz.haoduoyu.personal.nativepreview"
    P.sh("pm grant " + pkg + " android.permission.RECORD_AUDIO")
    P.sh("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS")
    raw = OUT / "counting.pcm"
    subprocess.check_call(["ffmpeg", "-v", "error", "-i", str(OUT / "source.wav"), "-ar", "16000",
                           "-ac", "1", "-f", "s16le", "-y", str(raw)])
    P.adb("push", str(raw), "/data/local/tmp/counting.pcm")
    P.sh("chmod 644 /data/local/tmp/counting.pcm")
    if info["preview"] and any(t["tap_to_chinese_ms"] is None for t in info["signed_latency"].values()):
        signed_pcm_fallback(raw.read_bytes())
    raw.unlink()
    # Deny the decoder process microphone use at the app-op level. PCM is
    # supplied by this synthetic test only. Restore the isolated debug app for AAC.
    P.sh(f"cmd appops set {pkg} RECORD_AUDIO deny")
    try:
        captions = "xyz.haoduoyu.personal.pwa.OfflineCaptionTest"
        result = P.sh(f"am instrument -w -e class {captions} {runner}", timeout=120)
        (OUT / "offline-captions.txt").write_text(result)
        assert "OK (1 test)" in result, result
        info["offline_mandarin"] = json.loads(P.sh("cat /data/user/0/" + pkg + "/files/decoder-times.json"))
        P.save_report()
    finally:
        P.sh(f"cmd appops set {pkg} RECORD_AUDIO allow")
    P.set_network(True)
    V.wait_for(lambda: P.dom("navigator.onLine && document.visibilityState === 'visible'"),
               bool, "foreground fixture restored after offline decode")


def exercise_encoding():
    # Isolate the Android PCM -> AAC -> journal path from the virtual device driver.
    P.set_network(False)
    pkg = "xyz.haoduoyu.personal.nativepreview"
    started = time.monotonic()
    probe = "xyz.haoduoyu.personal.pwa.LectureEncodingTest"
    output = P.sh(f"am instrument -w -e class {probe} {runner}", timeout=1200)
    (OUT / "encoding-test.txt").write_text(output)
    assert "OK (1 test)" in output, output
    folder = "/data/user/0/" + pkg
    device = subprocess.check_output(["adb", "exec-out", "cat", folder + "/files/device.pcm"])
    direct_peak = max(map(abs, array("h", device)))
    info["raw_device"] = {"peak": direct_peak, "match": speech_match(tone[2], device)}
    # A silent emulator has no speech onset. Keep first PCM and decoder timings
    # but do not present the separate instrumented test as signed UI evidence.
    if direct_peak >= 200 and info["preview"]:
        assert all(t["signal_to_chinese_ms"] is not None for t in info["signed_latency"].values())
    if direct_peak >= 200:
        assert all(t["first_2s_signal_ms"] is not None for t in info["signed_latency"].values())
    # If the comparator microphone is usable, require real speech in BOTH signed recordings.
    # If this AVD supplies only muted samples, record that limitation explicitly.
    if not info["microphone_match"]:
        assert direct_peak < 200, "signed recording lost audible input from a working emulator microphone"
        print("::warning::The AVD's own raw input is muted. The signed APK validated timing and file recovery only.")
    manifest = json.loads(P.sh("cat " + folder + "/no_backup/lectures/*/state.json"))
    info["accelerated"] = dict(seconds=round(time.monotonic() - started, 2), files=[], duration=manifest["saved"])
    info["accelerated"]["slow_save_ms"] = int(P.sh("cat " + folder + "/files/slow-save.txt"))
    assert info["accelerated"]["slow_save_ms"] >= 3800
    assert len(manifest["files"]) == 36 and manifest["saved"] == 10800000
    boundary = bytearray()
    for seq, meta in enumerate(manifest["files"], 1):
        assert meta["start"] == (seq - 1) * 300000 and meta["duration"] == 300000
        file = folder + "/no_backup/lectures/" + manifest["id"] + "/" + str(seq) + ".m4a"
        data = subprocess.check_output(["adb", "exec-out", "cat", file])
        assert len(data) == meta["size"] and hashlib.sha256(data).hexdigest() == meta["sha"]
        with tempfile.NamedTemporaryFile(suffix=".m4a") as item:
            item.write(data)
            item.flush()
            pcm = subprocess.check_output(["ffmpeg", "-v", "error", "-xerror", "-i", item.name, "-f", "s16le", "-"])
        if seq == 1:
            boundary.extend(pcm[-6 * 32000:])
        if seq == 2:
            boundary.extend(pcm[:6 * 32000])
        matches = [speech_match(tone[2], pcm[x:]) for x in (0, len(pcm)//4*2, len(pcm) - 8*32000)]
        info["accelerated"]["files"].append(dict(**meta, matches=matches, samples=len(pcm)//2))
        assert min(matches) > .4 and abs(len(pcm) / 32 - 300000) < 500, (seq, matches)
    wav("boundary.wav", boundary, 16000)
    assert not P.report["failures"]


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    for name in ("apk", "old", "previous", "web-commit", "probe"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    info["apk"] = hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()
    info["web"] = args.web_commit
    tone = None
    try:
        exercise(args)
        exercise_decoding()
        exercise_recovery()
        exercise_encoding()
    except Exception:
        screen("error")
        (OUT / "logcat.txt").write_text(P.adb("logcat", "-d", "-t", "2500", check=False))
        (OUT / "states.txt").write_text(P.sh("cat /data/user/0/" + P.PKG + "/no_backup/lectures/*/state.json", check=False))
        (OUT / "calls.json").write_text(json.dumps(P.fixture_calls(), ensure_ascii=False))
        raise
    finally:
        if tone:
            if tone[1] is not None:
                tone[1].cancel()
                tone[0].close()
            tone[3].terminate()
            tone[3].wait(timeout=5)
        P.save_report()

"""Signed 5.2.7 -> candidate, real mic service + loopback Worker. Only model replies are synthetic."""
import argparse
import hashlib
import json
import math
import os
import re
import subprocess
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
clock = "document.querySelector('.rl-clock-num')?.textContent"
status = "document.querySelector('.rl-clock small')?.textContent"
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
    tap('button[data-rl-action="' + action + '"]')


def open_long_sheet(steps=False):
    """碎碎念 → 录音 → 录一段 → 长录音. Stops at the sheet: nothing records until 开始 is tapped.

    The large microphone no longer opens this sheet (haoduoyu-web #358, #344): a tap there records a short
    note with captions, so both lessons below enter through the recording tab.
    """
    tap('[data-notes-view="recordings"]')
    if steps:
        V.capture("03b-library", "第 2 下：碎碎念顶上的「录音」")
    click("record")
    see(sheet, "录一段")
    cards = P.dom("""Array.from(document.querySelectorAll('#rl-sheet-layer .rl-mode-card'), card => {
      const box = card.getBoundingClientRect();
      return {name: card.querySelector('.rl-mode-name').textContent.trim(), cap: card.querySelector('.rl-mode-cap').textContent.trim(),
        on_screen: box.height > 0 && box.top >= 0 && box.bottom <= innerHeight};
    })""")
    # The card must be there without scrolling, and say what this App adds over the web page's 60 minutes.
    assert [card["name"] for card in cards] == ["随手记", "日记", "长录音"], cards
    assert cards[2]["cap"] == "最长 3 小时" and cards[2]["on_screen"], cards
    if steps:
        V.capture("03c-sheet", "第 3 下：「录一段」，第三张卡是长录音，最长 3 小时")
    tap('.rl-mode-card[data-mode="long"]')
    see(sheet, "点一下开始长录音")
    return cards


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


def exercise_collapsed():
    """收起 the lesson, then touch where the large microphone is. The same lesson keeps recording
    and no second microphone opens. Records whether that touch reaches the button on this site version."""
    button = """(() => {
      const node = document.getElementById('app-voice-button');
      if (!node || !node.getClientRects().length) return null;
      const r = node.getBoundingClientRect(), point = [r.x + r.width / 2, r.y + r.height / 2];
      const top = document.elementFromPoint(...point);
      return {point, reachable: node.contains(top), top: top?.id || String(top?.className || top?.tagName)};
    })()"""
    collapsed = "!!document.querySelector('#rl-rec-layer .rl-rec.is-collapsed')"
    ids = P.sh("ls " + lessons).split()
    microphones = P.active_recordings()["clients"]
    started = len([c for c in P.fixture_calls() if c["path"] == "/api/v1/recordings" and c["method"] == "POST"])
    assert len(ids) == 1 and microphones, (ids, microphones)
    before = P.dom(clock)
    click("collapse")
    V.wait_for(lambda: P.dom(collapsed), bool, "lesson collapsed")
    spot = V.wait_for(lambda: P.dom(button), bool, "large microphone position")
    V.capture("05a-collapsed", "收起后课还在录")
    V.quick_tap(spot["point"])
    time.sleep(2)
    assert P.dom(V.OVERLAY) is None, "the touch started a short note while a lesson records"
    assert not P.dom("!!document.querySelector('#rl-sheet-layer')")
    if P.dom(collapsed):
        # This site version keeps its dimmed layer above the button, so the touch lands on the layer.
        tap('#rl-rec-layer button[data-rl-action="collapse"]')
    V.wait_for(lambda: P.dom(collapsed), lambda value: not value, "lesson expanded again")
    see(status, "正在录音")
    after = V.wait_for(lambda: P.dom(clock), lambda t: t > before, "same clock keeps counting")
    assert P.sh("ls " + lessons).split() == ids
    assert P.active_recordings()["clients"] == microphones, "a second microphone opened"
    assert started == len([c for c in P.fixture_calls() if c["path"] == "/api/v1/recordings" and c["method"] == "POST"])
    V.capture("05b-expanded", "点大麦克风的位置没有另开录音，展开后仍是同一堂课")
    info["collapsed"] = dict(id=ids[0], before=before, after=after, microphones=len(microphones),
                             button_reachable=spot["reachable"], touch_landed_on=spot["top"])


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
    reason = see("document.querySelector('.rl-rec-tip')?.innerText", "录音已暂停")
    see("document.querySelector('button[data-rl-action=pause]')?.innerText", "继续")
    assert not P.dom("!!document.querySelector('.rl-rec.is-collapsed')")
    assert "|" + P.PKG + "|529|" in P.sh("cmd notification list"), "notice must persist after open"
    paused = P.dom(clock)
    V.capture(name + "-paused", caption)
    assert before <= paused == P.dom(clock)
    click("pause")
    see(status, "正在录音")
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
    click("collapse")
    assert P.dom("!!document.querySelector('.rl-rec.is-collapsed')")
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
    info["call"] = verify_pause(before, "07f", "通话后从应用图标回来，收起过的录音自动展开")
    info["call"].update(seconds=seconds, vibrations=count, observed_after_hangup_seconds=latency)
    P.save_report()


def reopen_with_weak_signal():
    # Android reports online, but the capability response takes longer than the site's five-second timeout.
    V.fixture("/__lecture-signal?slow=1", "POST")
    try:
        P.sh("am force-stop " + P.PKG)
        P.launch("weak-signal", extra=P.EMULATOR_HOST)
        signal = V.wait_for(lambda: V.fixture("/__lecture-signal"), lambda r: r["elapsed"] > 6000,
                            "capability request timed out", 20, .4)
        assert P.dom("navigator.onLine")
        tap(".mobile-nav-item[data-nav=notes]")
        V.wait_for(lambda: P.visible_box('[data-notes-view="recordings"]'), bool, "recording tab still available")
        open_long_sheet()
        V.capture("15a-weak-signal", "有信号但网站超时，仍能从「录音 → 录一段」选长录音，最长 3 小时")
        info["weak_signal"] = dict(online=True, waited_ms=signal["elapsed"])
    finally:
        V.fixture("/__lecture-signal?slow=0", "POST")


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
    P.sh("am start -W -a android.intent.action.VIEW_DOWNLOADS", check=False)
    time.sleep(2)
    node = P.find_node(P.ui_nodes(save_as="downloads"), name)
    if node is not None:
        screen("01-download")
        touch_node(node)
        time.sleep(3)
        nodes = P.ui_nodes(save_as="installer")
        settings = P.find_node(nodes, "设置")
        if settings is not None and any("未知应用" in label for label in P.node_labels(nodes)):
            screen("01-source")
            touch_node(settings)
            time.sleep(1)
            nodes = P.ui_nodes(save_as="source-permission")
            switch = next((n for n in nodes if n.get("checkable") == "true" and n.get("checked") == "false"), None)
            if switch is not None:
                touch_node(switch)
            time.sleep(2)
            nodes = P.ui_nodes(save_as="installer-after-permission")
            if not any("更新" in s for s in P.node_labels(nodes)):
                P.sh("input keyevent BACK")
                time.sleep(2)
                nodes = P.ui_nodes(save_as="installer-after-return")
        labels = P.node_labels(nodes)
        if any("更新" in label or "Update" in label for label in labels):
            screen("01-update")
        P.sh("input keyevent BACK")
    P.sh("input keyevent BACK")


def exercise(args):
    global tone, runner
    P.prepare_phone()
    P.root_adb()
    P.set_network(True)
    P.adb("install", args.old, timeout=240)
    P.fit_viewport()  # completes before creating any data
    P.sh(f"pm grant {P.PKG} android.permission.RECORD_AUDIO")
    # AVD mute also replaces injected samples with a faint non-zero signal.
    # The only configured source on this runner is the synthetic monitor.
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
    P.wait_for_worker()
    time.sleep(3)
    screen("02-after")
    assert info["uid"] == version("5.2.8", "02-upgraded")
    assert P.dom("localStorage.getItem('upgrade-draft')") == "课后整理笔记"
    assert "fixture=lecture" in P.dom("document.cookie")
    cache = "/data/user/0/" + P.PKG + "/cache/voice-fixture"
    assert ".m4a.json" in P.sh("ls " + cache)
    P.dom("HaoduoyuVoicePort.postMessage(JSON.stringify({type:'native-record',id:'lecture-upgrade',action:'ack'}))")
    V.wait_for(lambda: P.sh("ls " + cache), lambda text: ".m4a.json" not in text, "old receipt acknowledged")
    info["preview"] = P.dom("!!HaoduoyuApp.localPreview")
    P.adb("install", "-r", args.probe + "/debug/app-debug.apk")
    P.adb("install", "-r", "-t", args.probe + "/androidTest/debug/app-debug-androidTest.apk")
    runner = re.search(r"instrumentation:(\S+/androidx.test.runner.AndroidJUnitRunner)",
                       P.sh("pm list instrumentation"))[1]
    tone = microphone()
    print("Virtual microphone:", info["input"], flush=True)
    # From the first screen to a running lesson, one screenshot per tap.
    V.capture("03-home", "打开 App：首页和 5.2.7 一样，大麦克风仍是录随手记")
    tap(".mobile-nav-item[data-nav=notes]")
    V.capture("03a-notes", "第 1 下：底栏「碎碎念」")
    cards = open_long_sheet(steps=True)
    V.capture("03d-long", "第 4 下：选「长录音」，按钮变成「点一下开始长录音」")
    assert P.fill_web("#rl-title", "宏观经济学 第 7 讲")
    P.dom("document.activeElement.blur()")
    V.capture("04-name", "名字可填可不填")
    click("start")
    see(status, "正在录音")
    info["entry"] = dict(path="碎碎念 → 录音 → 录一段 → 长录音 → 开始", taps_to_card=4, taps_to_recording=5, cards=cards)
    time.sleep(5)
    V.capture("05-record", "正在录音")
    exercise_collapsed()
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
    see(status, "正在录音")
    after = P.dom(clock)
    assert after > before and before > "00:00:00", (before, after)
    info["sleep"] = [before, after]
    V.capture("07-return", "点通知回到原来的课")
    exercise_interruption()
    exercise_call()
    click("pause")
    see(status, "已暂停")
    saved = P.dom(clock)
    assert saved >= after
    see("document.querySelector('.rl-segs p')?.innerText", "已上传")
    V.capture("08-pause", "课间暂停，已存手机并上传")
    assert saved == P.dom(clock)
    assert "|" + P.PKG + "|529|" not in P.sh("cmd notification list")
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
    assert not any("/retry" in c["path"] or c["method"] == "DELETE" for c in P.fixture_calls()
                   if c["path"].startswith("/api/v1/recordings/"))
    V.fixture("/__lecture", "POST")
    click("retry")
    see(library, "AI 整理好了")
    assert P.dom("document.querySelectorAll('.rl-list .rl-item').length") == 1
    V.capture("13-done", "补传后仍是一堂课")
    tap(".rl-item")
    see("document.querySelector('.rl-detail')?.innerText", "咖啡")
    V.wait_for(lambda: P.visible_box(".rl-detail .rl-back"), bool, "detail on screen")
    time.sleep(2)
    V.capture("14-summary", "整理好的要点与提纲")
    tap('[data-rl-action="tab"][data-tab="text"]')
    time.sleep(1)
    V.capture("15-text", "完整原文")
    info["calls"] = [c for c in P.fixture_calls() if "/recordings" in c["path"]]
    assert len(set(c.get("id") for c in info["calls"] if c["path"] == "/api/v1/recordings" and c["method"] == "POST")) == 1
    assert any(c["path"].endswith("/parts/0") for c in info["calls"])
    assert not P.report["failures"]


def exercise_recovery():
    # Second take, entered the same way: 录音 → 录一段 → 长录音. Cross a real five-minute file
    # boundary, then simulate the OS killing the process while a later file is still open.
    click("back")
    V.fixture("/__lecture?enabled=0", "POST")
    reopen_with_weak_signal()
    time.sleep(1)
    assert not P.dom("!!document.querySelector('#rl-rec-layer')"), "choosing 长录音 started a recording before 开始 was tapped"
    assert P.dom("!!document.querySelector('.rl-mode-card.is-on[data-mode=long]')")
    V.capture("15b-long-sheet", "录音 → 录一段 → 长录音，等待本人点开始")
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
    boundary = bytearray()
    for i, meta in enumerate(manifest["files"], 1):
        data = subprocess.check_output(["adb", "exec-out", "cat", folder + "/" + str(i) + ".m4a"])
        assert hashlib.sha256(data).hexdigest() == meta["sha"]
        import tempfile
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
    see(status, "正在录音")
    V.wait_for(lambda: P.dom(clock), lambda t: t > saved, "offline clock resumes")
    V.capture("16b-offline-resumed", "没有网络也能继续同一堂课")
    click("pause")
    see(status, "已暂停")
    P.set_network(True)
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
    see(library, "免费")
    assert P.dom("document.querySelectorAll('.rl-list .rl-item').length") == 2
    tap('button[data-rl-action="delete"][data-id="' + key + '"]')
    info["delete_notice"] = see("document.querySelector('.rl-dialog')?.innerText", "30 天")
    click("confirm-delete")
    V.wait_for(lambda: [c for c in P.fixture_calls() if c["path"].endswith("/" + key)
                        and c["method"] == "DELETE" and c["status"] == 200],
               bool, "confirmation removes only the selected lesson", 90, 1)
    V.wait_for(lambda: P.sh("test -d " + folder + " && echo kept || echo removed").strip(),
               lambda s: s == "removed", "local copy cleared after website confirmation")
    V.wait_for(lambda: P.dom("document.querySelectorAll('.rl-list .rl-item').length"),
               lambda count: count == 1, "other lesson still present")
    click("deleted")
    # 网站 97：最近删除里的手机长录音只显示种类、时间和「找回」，不再露出标题和正文。保留 30 天写在上面的确认框里。
    see(library, "找回")
    assert P.dom("document.querySelectorAll('.rl-list [data-rl-action=restore]').length") == 1
    assert P.dom("document.querySelector('.rl-list [data-rl-action=restore]').dataset.id") == key
    V.capture("18-deleted", "确认删除后，这堂课在「最近删除」里，可以找回")
    info["recovered_id"] = key
    info["deleted"] = True
    info["microphone_match"] = all(entry["peak"] > 200 and max(entry["speech_match"]) > .25
                                   for entry in info["rotation"])
    assert not P.report["failures"]


def exercise_encoding():
    # Isolate the Android PCM -> AAC -> journal path from the virtual device driver.
    # None of this changes the signed app or any of the real-time checks above.
    P.set_network(False)
    pkg = "xyz.haoduoyu.personal.nativepreview"
    P.sh("pm grant " + pkg + " android.permission.RECORD_AUDIO")
    P.sh("pm grant " + pkg + " android.permission.POST_NOTIFICATIONS")
    raw = OUT / "counting.pcm"
    subprocess.check_call(["ffmpeg", "-v", "error", "-i", str(OUT / "source.wav"), "-ar", "16000",
                           "-ac", "1", "-f", "s16le", "-y", str(raw)])
    P.adb("push", str(raw), "/data/local/tmp/counting.pcm")
    P.sh("chmod 644 /data/local/tmp/counting.pcm")
    raw.unlink()
    started = time.monotonic()
    probe = "xyz.haoduoyu.personal.pwa.LectureEncodingTest"
    output = P.sh(f"am instrument -w -e class {probe} {runner}", timeout=1200)
    (OUT / "encoding-test.txt").write_text(output)
    assert "OK (1 test)" in output, output
    folder = "/data/user/0/" + pkg
    device = subprocess.check_output(["adb", "exec-out", "cat", folder + "/files/device.pcm"])
    direct_peak = max(map(abs, array("h", device)))
    info["raw_device"] = {"peak": direct_peak, "match": speech_match(tone[2], device)}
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
        import tempfile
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
    for name in ("apk", "old", "web-commit", "probe"):
        parser.add_argument("--" + name, required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    info["apk"] = hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()
    info["web"] = args.web_commit
    tone = None
    try:
        exercise(args)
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

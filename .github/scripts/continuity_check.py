"""Run only in the API 34 Android CI emulator with generated speech. No production calls."""
import json
import math
import random
import struct
import subprocess
import sys
from pathlib import Path


def run(*command, **kwargs):
    return subprocess.check_output(command, **kwargs)


def shell(*cmd):
    return run("adb", "shell", *cmd).decode("utf8").strip()


def tone(line, ms):
    raw = run("espeak-ng", "--stdout", "-v", "cmn", "-s", "140", "-z", line)
    code = run("ffmpeg", "-v", "error", "-i", "pipe:0", "-ar", "16000", "-ac", "1",
               "-f", "s16le", "-threads", "1", "-bitexact", "-",
               input=raw)
    if len(line)>1:
        print("synthesized", len(line), "characters in", len(code)//32, "ms", flush=True)
        assert len(code) < 32*ms, "sentence would be cut"
    return code[:32*ms].ljust(32*ms, b"\0")


def echoes(raw):
    samples = struct.unpack("<%dh" % (len(raw)//2), raw)
    delayed = [0]*880 + list(samples)
    rng = random.Random(217)
    rms = math.sqrt(sum(x*x for x in samples) / len(samples))
    assert rms>0
    noisy = []
    for i, x in enumerate(samples):
        v = .48*(x + .32*delayed[i] + rng.gauss(0, rms*.18))
        noisy.append(max(-32768, min(32767, round(v))))
    return struct.pack("<%dh" % len(noisy), *noisy)


def distance(actual, expected):
    prev = list(range(len(expected)+1))
    for i,a in enumerate(actual,1):
        cur = [i]
        for j,b in enumerate(expected,1):
            cur.append(min(prev[j]+1,cur[-1]+1,prev[j-1]+int(a!=b)))
        prev = cur
    return prev[-1]


def push(name, buf):
    filename = name + ".pcm"
    Path(filename).write_bytes(buf)
    target = "/data/local/tmp/" + filename
    run("adb", "push", filename, target)
    shell("chmod","644",target)


def main():
    version = sys.argv[1]
    assert version in ("5.4.1","5.4.2")
    assert shell("getprop","ro.hardware") in ("ranchu","goldfish")
    package = "xyz.haoduoyu.personal.nativepreview"
    shell("svc", "wifi", "disable")
    shell("svc", "data", "disable")
    for area in ["debug","androidTest/debug"]:
        folder = Path("source/native-app/android/app/build/outputs/apk") / area
        apk, = folder.glob("*.apk")
        run("adb", "install", "-t", str(apk))
    text = shell("dumpsys","package",package)
    assert "versionName="+version in text
    assert "android.permission.RECORD_AUDIO: granted=true" not in text
    digits = b"".join(tone(c,t) for c,t in zip("一二三四五六七八九十",[700,900,800,700,900,800,900,700,700,900]))
    push("digits",digits.ljust(12*32000,b"\0"))
    lines = ["今天天气好","我们去公园","下课我去看书"]
    spoken = b"".join(tone(s,4800) for s in lines).ljust(16*32000,b"\0")
    push("reading",spoken)
    push("room",echoes(spoken))
    probe = "xyz.haoduoyu.personal.pwa.CaptionContinuityTest"
    runner = package + ".test/androidx.test.runner.AndroidJUnitRunner"
    log = run("adb", "shell", "am", "instrument", "-w", "-e", "class", probe, runner, timeout=475)
    passed = b"OK (1 test)" in log
    if not passed:
        print(log.decode("utf8")[:2300],flush=True)
    payload = json.loads(run("adb","exec-out","run-as",package,"cat","files/continuity.json"))
    assert payload["version"].startswith(version)
    for row in payload["stages"]:
        sample = row.pop("sample")
        if row["name"].startswith(("clear_", "room_")):
            row["reference_hanzi"]=len("".join(lines))
            row["edits"]=distance(sample, "".join(lines))
        print(row,flush=True)
    print("duration_ms",payload["duration_ms"],"bindings",payload["bindings"],
          "draft_hanzi",payload["draft_hanzi"],flush=True)
    Path("continuity.json").write_text(json.dumps(payload,indent=2))
    assert passed
    assert payload["duration_ms"]==226000


if __name__ == "__main__":
    main()

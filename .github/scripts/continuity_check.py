"""Run only in the API 34 Android CI emulator with generated speech. No production calls."""
import hashlib
import json
import re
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


# Short original synthetic samples only. Both emulators replay these exact bytes.
LECTURES = [
    "早上出门的时候还在下小雨，到了中午太阳出来了，我沿着河边走了一圈，又去附近的书店看书。",
    "下班以后我坐地铁回家，在菜市场买了番茄和鸡蛋，吃完晚饭以后我把今天的事情写进了日记。",
    "同学们先看黑板上的图，阳光照在水面上，水会慢慢变成水蒸气，遇到冷空气再凝结成小水滴。",
    "请把课本翻到下一页，读完这一段以后想一想，作者看到了什么，为什么要写河岸旁的那棵树。",
    "周末我想把阳台上的几盆花换个位置，让喜阴的那几盆留在窗边，其他的搬到院子里。",
    "晚上整理书桌时，发现一本很久以前的笔记，第一页还夹着一张从山上带回来的叶子。",
    "今天早上地铁临时改了线路，我换乘公交车，到办公室的时候正好赶上晨会。",
    "下午去取上周送修的手表，路过水果店买了两个梨，回来时给朋友打了个电话。",
    "请大家想一想，为什么刚洗过的衣服挂在通风的地方，通常会比放在屋里干得快。",
    "做这道题的时候先把图形分成两个三角形，分别算出面积，最后把结果加起来。",
    "同学们翻到第三章，先读开头两段，再把文中描述季节变化的词语画出来。",
    "现在把量杯放在水平的桌面上，眼睛和水面保持同样的高度，然后读出刻度。",
]
START = "我先试试现在能不能听清，接下来我要开始做笔记了。"


def letters(text):
    return re.sub("[^一-鿿]", "", text)


def clip(line, seconds):
    model = Path("vits-melo-tts-zh_en")
    run("sherpa-onnx-offline-tts", "--num-threads=2",
        "--vits-model=" + str(model/"model.onnx"),
        "--vits-lexicon=" + str(model/"lexicon.txt"),
        "--vits-tokens=" + str(model/"tokens.txt"),
        "--output-filename=generated.wav", line, stderr=subprocess.STDOUT)
    pcm = run("ffmpeg", "-v", "error", "-i", "generated.wav",
              "-ar", "16000", "-ac", "1", "-f", "s16le", "-threads", "1", "-bitexact", "-")
    print("synthesized", len(letters(line)), "characters in", len(pcm)//32, "ms", flush=True)
    assert 2*32000 < len(pcm) < 32000*(seconds-1), "invalid clip or not enough trailing silence"
    return pcm.ljust(seconds*32000, b"\0")


def prepare():
    Path("samples").mkdir(exist_ok=True)
    def save(name, pcm):
        Path("samples", name+".pcm").write_bytes(pcm)

    save("digits", clip(START, 12))
    for i, line in enumerate(LECTURES, 1):
        pcm = clip(line, 16)
        save("reading"+str(i), pcm)
        save("room"+str(i), echoes(pcm))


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


def edits(actual, expected):
    # Minimum Levenshtein alignment. Break ties in favor of fewer insertions and deletions.
    prev = [(j, 0, 0, j) for j in range(len(expected)+1)]
    for i, a in enumerate(actual, 1):
        cur = [(i, 0, i, 0)]
        for j, b in enumerate(expected, 1):
            def inc(row, pos):
                out = list(row)
                out[0] += 1
                out[pos] += 1
                return tuple(out)
            if a == b:
                cur.append(prev[j-1])
            else:
                choices = [inc(prev[j-1], 1), inc(prev[j], 2), inc(cur[-1], 3)]
                cur.append(min(choices, key=lambda x: (x[0], x[2]+x[3])))
        prev = cur
    return dict(zip(["edits", "sub", "ins", "del"], prev[-1]))


def push(filename):
    target = "/data/local/tmp/" + filename.name
    run("adb", "push", str(filename), target)
    shell("chmod", "644", target)


def main():
    version = sys.argv[1]
    if version == "prepare":
        prepare()
        return
    assert version in ("5.4.2","5.4.3")
    assert shell("getprop","ro.hardware") in ("ranchu","goldfish")
    package = "xyz.haoduoyu.personal.nativepreview"
    shell("svc", "wifi", "disable")
    shell("svc", "data", "disable")
    for area in ["debug","androidTest/debug"]:
        folder = Path("source-"+version, "native-app/android/app/build/outputs/apk") / area
        apk, = folder.glob("*.apk")
        run("adb", "install", "-t", str(apk))
    text = shell("dumpsys","package",package)
    assert "versionName="+version in text
    assert "android.permission.RECORD_AUDIO: granted=true" not in text
    files = sorted(Path("samples").glob("*.pcm"))
    assert len(files) == 25
    sha = hashlib.sha256()
    for filename in files:
        sha.update(filename.read_bytes())
        push(filename)
    probe = "xyz.haoduoyu.personal.pwa.CaptionContinuityTest"
    runner = package + ".test/androidx.test.runner.AndroidJUnitRunner"
    log = run("adb", "shell", "am", "instrument", "-w", "-e", "class", probe, runner, timeout=1200)
    passed = b"OK (1 test)" in log
    if not passed:
        print(log.decode("utf8")[:2300],flush=True)
    payload = json.loads(run("adb","exec-out","run-as",package,"cat","files/continuity.json"))
    assert payload["version"].startswith(version)
    payload["samples_sha256"] = sha.hexdigest()
    # Compare against the same audio with no interruption as well as the script.
    # Retain counts, never recognizer output or audio in the report.
    for row in payload["stages"]:
        sample = row.pop("sample")
        if row["name"] == "start":
            continue
        i = int(row["name"].split("_")[-1])
        ref = letters(LECTURES[i-1])
        row["reference_hanzi"] = len(ref)
        row["kind"] = "classroom" if i in (3,4,9,10,11,12) else "diary"
        row.update(edits(sample,ref))
        assert len(sample) == row["hanzi"]
        assert len(sample) == len(ref) - row["del"] + row["ins"]
    Path("continuity-"+version+".json").write_text(json.dumps(payload, indent=2))
    assert passed and payload["duration_ms"] == 396000 and payload["bindings"] == 1
    rows = payload["stages"][1:]
    assert len(rows)==24 and len({r["name"] for r in rows})==24
    assert all(r["no_sink_ms"] == 0 and r["kept_prefix"] and not r["disconnected"] and r["updates"]>0 for r in rows)
    if version == "5.4.3":
        earlier = json.loads(Path("continuity-5.4.2.json").read_text())
        assert earlier["samples_sha256"] == payload["samples_sha256"]
        assert [r["name"] for r in earlier["stages"][1:]] == [r["name"] for r in rows]
        for data in (earlier, payload):
            for label in ("clear_", "room_", ""):
                frames = [r for r in data["stages"][1:] if r["name"].startswith(label)]
                print(data["version"], label or "all", len(frames),
                      {k: sum(r[k] for r in frames) for k in ("edits", "del", "sub", "ins", "reference_hanzi", "no_sink_ms")}, flush=True)


if __name__ == "__main__":
    main()

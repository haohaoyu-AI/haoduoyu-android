"""The real Android file picker with the signed APKs on an emulator.

A page input with ``multiple`` asks the launcher shell for files. The published 5.4.0 is
measured first, then this build is installed over it. Everything is synthetic: a 68:36 export and three tiny
tone files made here, one local page on 127.0.0.1:8797 that only reports what it was given,
no website, no upload and no recording from the phone.
"""
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import argparse
import hashlib
import io
import json
import math
import re
import struct
import subprocess
import sys
import threading
import time
import wave
import xml.etree.ElementTree as ET

PKG = "xyz.haoduoyu.personal.livepwa.preview2"
ROOT = "http://127.0.0.1:8797"
OUT = Path("validation/file-chooser")
NAMES = ["hdy-pick-a.wav", "hdy-pick-b.wav", "hdy-pick-c.wav"]
files = {}
export_fixture = None
events = []
lock = threading.Lock()
lines = []

PAGE = """<!doctype html><meta charset="utf-8">
<meta name="haoduoyu-shell-version" content="fixture">
<meta name="viewport" content="width=device-width,initial-scale=1">
<style>html,body{margin:0;height:100%}
label{display:flex;height:50vh;box-sizing:border-box;align-items:center;justify-content:center;font:20px sans-serif;border:3px solid #777}
input{display:none}</style>
<body class="shell" data-user="fixture"><main id="main">
<label>synthetic: several files<input id="multi" type="file" multiple accept="audio/*,.mp3,.m4a,.mp4,.wav,.webm,.ogg,.opus,.aac,.flac"></label>
<label>synthetic: one file<input id="single" type="file" accept="audio/*,.wav"></label></main>
<script>
let seq = 0;
const send = body => fetch('/report', {method: 'POST', headers: {'content-type': 'application/json'}, body: JSON.stringify(body)});
const hex = data => [...new Uint8Array(data)].map(b => b.toString(16).padStart(2, '0')).join('');
for (const input of document.querySelectorAll('input')) {
  input.addEventListener('change', async () => {
    const n = ++seq, rows = [];
    for (const file of [...input.files]) {
      try { rows.push({name: file.name, size: file.size, hex: hex(await file.arrayBuffer())}); }
      catch (error) { rows.push({name: file.name, size: file.size, error: String(error)}); }
    }
    await send({event: 'change', input: input.id, seq: n, files: rows});
    input.value = '';
  });
  input.addEventListener('cancel', () => send({event: 'cancel', input: input.id, seq: ++seq}));
}
const button = document.createElement('button');
button.style.cssText = 'position:fixed;left:0;top:43vh;width:100%;height:14vh';
button.textContent = 'synthetic export';
button.onclick = async () => {
  try {
    const response = await fetch('/audio-fixture');
    const saved = await window.HaoduoyuApp.saveAudio(await response.blob(), response.headers.get('X-Filename'));
    await send({event:'export', saved});
  } catch (e) { await send({event:'export', error:String(e)}); }
};
document.body.append(button);
send({event: 'ready', agent: navigator.userAgent, kept: localStorage.getItem('installed-by')});
localStorage.setItem('installed-by', localStorage.getItem('installed-by') || 'first');
</script>"""


class Page(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_GET(self):
        body = b"" if self.path.startswith("/favicon") else PAGE.encode()
        mime, filename = "text/html; charset=UTF-8", None
        if self.path == "/audio-fixture":
            body, mime, filename = export_fixture
        self.send_response(200 if body else 204)
        self.send_header("Content-Type", mime)
        if filename:
            self.send_header("X-Filename", filename)
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def do_POST(self):
        data = self.rfile.read(int(self.headers.get("Content-Length", "0")))
        with lock:
            events.append(json.loads(data))
        self.send_response(204)
        self.send_header("Content-Length", "0")
        self.end_headers()


def say(text):
    print(text, flush=True)
    lines.append(text)


def adb(*args, timeout=120):
    done = subprocess.run(["adb", *args], capture_output=True, timeout=timeout)
    return (done.stdout + done.stderr).decode(errors="replace").strip()


def sh(command, timeout=60):
    return adb("shell", command, timeout=timeout)


def wait(test, timeout, what):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = test()
        if value:
            return value
        time.sleep(0.4)
    raise AssertionError("timed out: " + what)


def tree(controls=False):
    """Visible nodes as (text, description, id, package, x, y), optionally class/enabled/clickable."""
    for _ in range(8):
        xml = sh("rm -f /sdcard/hdy-view.xml && "
                 "uiautomator dump /sdcard/hdy-view.xml >/dev/null 2>&1 && cat /sdcard/hdy-view.xml 2>/dev/null")
        start = xml.find("<hierarchy")
        if start >= 0:
            try:
                root = ET.fromstring(xml[start:])
            except ET.ParseError:
                time.sleep(0.5)
                continue
            nodes = []
            for e in root.iter("node"):
                box = [int(v) for v in re.findall(r"-?\d+", e.get("bounds", ""))]
                if len(box) == 4 and box[2] > box[0] and box[3] > box[1]:
                    node = (e.get("text", ""), e.get("content-desc", ""), e.get("resource-id", ""),
                            e.get("package", ""), (box[0] + box[2]) // 2, (box[1] + box[3]) // 2)
                    if controls:
                        node += (e.get("class", ""), e.get("enabled") == "true", e.get("clickable") == "true")
                    nodes.append(node)
            return nodes
        time.sleep(0.5)
    return []


def texts(nodes):
    return sorted({n[0] or n[1] for n in nodes if n[0] or n[1]})


def focus():
    return sh("dumpsys window | grep -E 'mCurrentFocus' | tail -1")


def in_app():
    return PKG + "/" in focus()


def tap(x, y):
    sh(f"input tap {x} {y}")


def find(nodes, test):
    for node in nodes:
        if test(node):
            return node
    return None


def named(name):
    return lambda n: n[0] == name


def shot(name):
    time.sleep(0.5)
    data = subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout
    (OUT / (name + ".png")).write_bytes(data)


def since(mark):
    with lock:
        return list(events[mark:])


def mark():
    with lock:
        return len(events)


def screen():
    w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    return w, h


def open_picker(which):
    """Tap the page's label like a finger. Returns once another window has the focus."""
    w, h = screen()
    y = int(h * (0.30 if which == "multi" else 0.70))
    for attempt in range(3):
        assert in_app(), "the app is not in front: " + focus()
        tap(w // 2, y)
        try:
            wait(lambda: not in_app(), 8, "picker window")
            time.sleep(1.2)
            return
        except AssertionError:
            say(f"  tap {attempt + 1} on the {which} input opened nothing yet")
    raise AssertionError("the page input did not open a picker: " + focus())


def show_files(wanted, controls=False):
    """Bring the synthetic files into view inside the picker. Returns the nodes."""
    def visible():
        nodes = tree(controls=controls)
        return nodes if all(find(nodes, named(name)) for name in wanted) else None
    try:
        return wait(visible, 6, "files in the first picker view")
    except AssertionError:
        pass
    nodes = tree()
    drawer = find(nodes, lambda n: n[1] == "Show roots")
    if drawer:
        tap(drawer[4], drawer[5])
        time.sleep(1.0)
        nodes = tree()
    target = find(nodes, lambda n: n[0] == "Downloads" and "documentsui" in n[3])
    if not target:
        raise AssertionError("no Downloads place in the picker: " + " | ".join(texts(nodes)))
    tap(target[4], target[5])
    time.sleep(1.0)
    try:
        return wait(visible, 12, "files under Downloads")
    except AssertionError:
        raise AssertionError("synthetic files are not listed: " + " | ".join(texts(tree())))


def confirm_button(nodes):
    return find(nodes, lambda n: "documentsui" in n[3] and (
        n[2].endswith(":id/action_menu_select") or n[2].endswith(":id/action_menu_open")
        or n[0].lower() in ("select", "open")))


def choose_many(first, second):
    """Long-press one file, add a second, confirm. Returns what the picker let us do."""
    nodes = show_files([first, second])
    a = find(nodes, named(first))
    sh(f"input swipe {a[4]} {a[5]} {a[4]} {a[5]} 900")
    time.sleep(1.2)
    if in_app():
        return "the picker closed on the long press"
    nodes = tree()
    b = find(nodes, named(second))
    if not b:
        raise AssertionError("second file vanished: " + " | ".join(texts(nodes)))
    tap(b[4], b[5])
    time.sleep(1.2)
    if in_app():
        return "the picker took a single file and closed"
    nodes = tree()
    selected = [t for t in texts(nodes) if re.search(r"\b\d+ selected", t)]
    button = confirm_button(nodes)
    if not button:
        raise AssertionError("no confirm button in multi-select: " + " | ".join(texts(nodes)))
    shot("picker-two-selected")
    tap(button[4], button[5])
    wait(in_app, 12, "back in the app after confirming")
    return "confirmed " + (selected[0] if selected else "a multiple choice")


def choose_one(name):
    nodes = show_files([name])
    node = find(nodes, named(name))
    tap(node[4], node[5])
    wait(in_app, 12, "back in the app after one tap")


def leave_picker():
    for _ in range(5):
        if in_app():
            return
        sh("input keyevent 4")
        time.sleep(1.0)
    raise AssertionError("could not leave the picker: " + focus())


def changes(mark_at, settle=2.5):
    """Change events the page reported since the mark, after waiting for late duplicates."""
    time.sleep(settle)
    return [e for e in since(mark_at) if e.get("event") == "change"]


def delivered(event):
    rows = event.get("files", [])
    for row in rows:
        assert "error" not in row, row
        assert row["name"] in files, row["name"]
        assert row["hex"] == files[row["name"]].hex(), "content of " + row["name"] + " differs"
        assert row["size"] == len(files[row["name"]]), row
    return sorted(row["name"] for row in rows)


def launch():
    sh(f"am start -W -n {PKG}/xyz.haoduoyu.personal.pwa.PwaShellActivity "
       f"--es xyz.haoduoyu.personal.SYNTHETIC_BACKEND {ROOT}")


def package():
    """What Android has recorded about the installed App. An in-place upgrade keeps uid and first install time."""
    text = sh(f"dumpsys package {PKG}")
    return {"code": int(re.search(r"versionCode=(\d+)", text)[1]), "name": re.search(r"versionName=(\S+)", text)[1],
            "first": re.search(r"firstInstallTime=([\d-]+ [\d:]+)", text)[1],
            "uid": re.search(r"uid:(\d+)", sh(f"pm list packages -U {PKG}"))[1]}


def start(label, apk, fresh):
    at = mark()
    if fresh:
        sh(f"pm uninstall {PKG}")
        say(f"{label}: install -> " + adb("install", apk, timeout=300).splitlines()[-1])
    else:
        sh(f"am force-stop {PKG}")
        say(f"{label}: install over the previous one -> " + adb("install", "-r", apk, timeout=300).splitlines()[-1])
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    say(f"{label}: " + sh(f"dumpsys package {PKG} | grep -E 'versionName|lastUpdateTime' | tr -s ' ' | tr '\\n' ' '"))
    launch()
    ready = wait(lambda: [e for e in since(at) if e.get("event") == "ready"], 90, "synthetic page in " + label)
    say(f"{label}: page loaded in " + re.sub(r".*(Chrome/[\d.]+).*", r"\1", ready[0].get("agent", "")))
    wait(in_app, 20, "app in front")
    time.sleep(1.5)
    return package() | {"kept": ready[0]["kept"]}


def file_choice_log():
    return [line.split("file choice ", 1)[1] for line in sh("logcat -d -v raw -s HaoduoyuPwa:I").splitlines()
            if "file choice " in line]


def before(apk):
    published = start("5.4.0", apk, True)
    assert (published["name"], published["code"], published["kept"]) == ("5.4.0", 50400, None), published
    at = mark()
    open_picker("multi")
    outcome = choose_many(NAMES[0], NAMES[1])
    leave_picker()
    got = changes(at, 4)
    names = [delivered(e) for e in got]
    say(f"5.4.0 several files: picker {outcome}; the page was given {names if names else 'nothing'}")
    shot("before-after-choosing-two")
    if names == [sorted(NAMES[:2])]:
        raise AssertionError("5.4.0 already hands over both files here, so this run shows no defect to fix")
    at = mark()
    open_picker("multi")
    choose_one(NAMES[2])
    got = changes(at)
    assert [delivered(e) for e in got] == [[NAMES[2]]], got
    say("5.4.0 one file from the same input: the page was given " + NAMES[2])
    return published


def after(apk, published):
    upgraded = start("this build", apk, False)
    assert (upgraded["name"], upgraded["code"], upgraded["kept"]) == ("5.4.5", 50405, "first"), upgraded
    assert (upgraded["first"], upgraded["uid"]) == (published["first"], published["uid"]), (published, upgraded)
    say(f"in-place upgrade: {published['name']} ({published['code']}) -> {upgraded['name']} ({upgraded['code']}), "
        "same uid and first install time, page storage kept")
    sh("logcat -c")

    at = mark()
    open_picker("multi")
    outcome = choose_many(NAMES[0], NAMES[1])
    got = changes(at, 4)
    assert len(got) == 1, f"expected one change event, got {len(got)}: {since(at)}"
    assert got[0]["input"] == "multi" and delivered(got[0]) == sorted(NAMES[:2]), got
    say(f"this build several files: picker {outcome}; the page was given both, byte for byte, in one event")
    shot("after-two-files")

    at = mark()
    open_picker("multi")
    choose_one(NAMES[2])
    got = changes(at)
    assert len(got) == 1 and delivered(got[0]) == [NAMES[2]], since(at)
    say("this build one file from the same input: the page was given " + NAMES[2])

    at = mark()
    open_picker("single")
    choose_one(NAMES[1])
    got = changes(at)
    assert len(got) == 1 and got[0]["input"] == "single" and delivered(got[0]) == [NAMES[1]], since(at)
    say("this build single-file input: the page was given " + NAMES[1])

    at = mark()
    open_picker("multi")
    show_files(NAMES[:1])
    leave_picker()
    got = changes(at)
    assert not got, got
    say("this build cancel: no file reached the page; page events " + json.dumps([e["event"] for e in since(at)]))
    assert "无法读取所选文件" not in " ".join(texts(tree())), "a cancelled choice must not show an error"

    at = mark()
    open_picker("multi")
    outcome = choose_many(NAMES[1], NAMES[2])
    got = changes(at, 4)
    assert len(got) == 1 and delivered(got[0]) == sorted(NAMES[1:]), since(at)
    say("this build after a cancel: the next choice of two files arrives once, complete")

    shapes = file_choice_log()
    for shape in shapes:
        say("  shell log: " + shape)
    assert len(shapes) == 5, shapes
    assert all("refused=false" in shape for shape in shapes), shapes
    assert sum("files=2" in shape for shape in shapes) == 2 and sum("files=1" in shape for shape in shapes) == 2, shapes
    assert sum("code=0" in shape and "files=0" in shape for shape in shapes) == 1, shapes


def export_audio():
    global export_fixture
    target = "/sdcard/Download/hdy-tone-2026-12-31.wav"
    assert sh(f"test ! -e {target} && echo absent") == "absent"
    buffer = io.BytesIO()
    with wave.open(buffer, "wb") as audio:
        audio.setparams((1, 1, 8000, 0, "NONE", "NONE"))
        for part in range(14):
            # Change frequency at each boundary, with zero phase at both ends.
            tone = bytes(round(128 + 90 * math.sin(2 * math.pi * (330 + part) * i / 8000)) for i in range(8000))
            audio.writeframes(tone * (300 if part < 13 else 216))
    export_wav = buffer.getvalue()
    assert len(export_wav) == 4116 * 8000 + 44
    digest = hashlib.sha256(export_wav).hexdigest()

    def open_export():
        at = mark()
        button = wait(lambda: find(tree(), named("synthetic export")), 20, "export button")
        tap(*button[4:])
        wait(lambda: "documentsui" in focus().lower() or since(at), 120, "system save dialog")
        assert not since(at), since(at)
        return at

    def confirm_save():
        confirm = wait(lambda: find(tree(), lambda n: n[0].lower() in {"save", "保存"}), 20, "save")
        tap(*confirm[4:])

    def outcome(at):
        return wait(lambda: [e for e in since(at) if e["event"] == "export"], 60, "export result")

    export_fixture = (export_wav, "audio/wav", "hdy-tone-2026-12-31.wav")
    for save in (False, True):
        at = open_export()
        if save:
            confirm_save()
        else:
            leave_picker()
        result = outcome(at)
        assert result == [{"event": "export", "saved": save}], result
        if not save:
            assert sh(f"test ! -e {target} && echo absent") == "absent"
    assert sh(f"sha256sum {target}").split()[0] == digest
    say(f"14 segments, 68:36, cancel then save, {len(export_wav)} bytes, SHA-256 {digest}")

    amr = b"#!AMR\n" + bytes([0x7c]) * 50
    export_fixture = (amr, "audio/amr", "hdy-history.amr")
    at = open_export()
    confirm_save()
    assert outcome(at) == [{"event": "export", "saved": True}]
    assert sh("sha256sum /sdcard/Download/hdy-history.amr").split()[0] == hashlib.sha256(amr).hexdigest()
    say("Historical AMR saved byte for byte")

    # Reuse the nonempty WAV just created through the same system provider.
    # A duplicate suggested name alone may simply create a numbered copy.
    existing = Path(target).name
    # Android 14 DownloadManager re-derives audio/x-wav from .wav. DocumentsUI
    # disables the existing row for the site's audio/wav even though it can create it.
    # Keep that real first save above. Only the second, conflicting Blob uses the alias.
    index = sh("content query --uri content://media/external_primary/downloads "
               "--projection mime_type:_size:is_pending "
               f"--where \"_display_name='{existing}'\"")
    say("MediaStore for saved synthetic WAV: " + index)
    export_fixture = (files[NAMES[1]], "audio/x-wav", "hdy-other.wav")
    at = open_export()
    old = find(show_files([existing], controls=True),
               lambda n: n[3].endswith(".documentsui") and n[0] == existing and n[6].endswith("TextView"))
    assert old, "saved WAV missing from DocumentsUI"
    say(f"existing WAV for audio/x-wav: {old[2]} at {old[4:6]}, enabled={old[7]}, SHA-256 {digest}")
    assert old[7], "DocumentsUI disabled the existing WAV for audio/x-wav"
    tap(*old[4:6])

    def control(stage):
        if since(at):
            raise AssertionError(f"picker ended before {stage}: {since(at)}")
        nodes = [n for n in tree(controls=True) if n[3].endswith(".documentsui")]
        # Log control roles and synthetic matches only, never arbitrary screen text.
        say(f"{stage}: " + str([(n[2], n[4:9], existing in n[0]) for n in nodes
                               if n[6].endswith(("Button", "EditText")) or existing in n[0]]))
        selected = any(n[2] == "android:id/title" and n[6].endswith("EditText")
                       and n[0] == existing for n in nodes)
        dialog = any(n[2] == "android:id/message" and existing in n[0] for n in nodes)
        if (stage == "save" and not selected) or (stage == "overwrite" and not dialog):
            return None
        labels = {"save", "保存"} if stage == "save" else {"ok", "确定", "replace", "替换", "覆盖"}
        return find(nodes, lambda n: n[2] == "android:id/button1" and n[6].endswith("Button")
                    and n[7] and n[8] and n[0].strip().lower() in labels)

    try:
        for stage in ("save", "overwrite"):
            positive = wait(lambda: control(stage), 20, stage + " for the selected WAV")
            say(f"tap {stage}: {positive[2]} at {positive[4:6]}")
            tap(*positive[4:6])
        refused = outcome(at)
        assert len(refused) == 1 and "文件已有内容" in refused[0].get("error", "") and \
            "换个文件名" in refused[0]["error"], refused
    finally:
        actual = sh(f"sha256sum {target}").split()[0]
        say(f"existing WAV after picker: SHA-256 {actual}")
        assert actual == digest, "saved WAV changed during replacement"
    say("Confirmed overwrite refused, original SHA-256 unchanged")


def push_fixture(path, dest):
    # On a cold emulator the directory can pass test -w before Android lets
    # the media provider create a file. Retry only that setup race. Do not
    # retry any picker interaction or relax the digest and index checks.
    deadline = time.monotonic() + 45
    while True:
        copy = subprocess.run(["adb", "push", str(path), dest], capture_output=True, text=True, timeout=60)
        if copy.returncode == 0:
            return
        message = copy.stdout + copy.stderr
        if "remote couldn't create file: Operation not permitted" not in message or time.monotonic() >= deadline:
            raise RuntimeError(f"Could not stage {path.name}: {message.strip()}")
        say("Waiting for the emulator's shared storage to accept the synthetic WAV")
        time.sleep(2)


def prepare_downloads():
    """Wait for shared storage, then verify both the device bytes and the Downloads index."""
    wait(lambda: sh("mkdir -p /sdcard/Download && test -w /sdcard/Download && echo ready") == "ready",
         45, "writable Download directory")
    for index, name in enumerate(NAMES):
        path = OUT / name
        with wave.open(str(path), "wb") as tone:
            tone.setnchannels(1)
            tone.setsampwidth(2)
            tone.setframerate(8000)
            tone.writeframes(b"".join(struct.pack("<h", int(3000 * math.sin(i * (index + 2) / 9)))
                                      for i in range(400 * (index + 1))))
        files[name] = path.read_bytes()
        dest = "/sdcard/Download/" + name
        try:
            push_fixture(path, dest)
        finally:
            path.unlink()
        digest = hashlib.sha256(files[name]).hexdigest()
        assert sh("sha256sum " + dest).split()[:1] == [digest], "device copy differs: " + name
        sh("content call --uri content://media --method scan_file --arg " + dest)

    # Only query our fixtures. A cold emulator may still be indexing when adb push returns.
    names = ", ".join(f"'{name}'" for name in NAMES)
    query = ("content query --uri content://media/external_primary/downloads "
             "--projection _display_name:_size:mime_type:is_pending "
             f'--where "_display_name IN ({names})"')

    rows = ""

    def indexed():
        nonlocal rows
        rows = sh(query)
        return all(re.search(rf"_display_name={re.escape(name)}, _size={len(files[name])}, "
                             r"mime_type=audio/[^,]+, is_pending=0(?:,|$)", rows, re.MULTILINE)
                   for name in NAMES)

    try:
        wait(indexed, 45, "three complete audio files in Downloads")
    except AssertionError:
        say("Downloads index for synthetic files: " + rows)
        raise
    say("device bytes verified and indexed in Downloads: " +
        ", ".join(f"{name} {len(data)} bytes" for name, data in files.items()))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    threading.Thread(target=ThreadingHTTPServer(("127.0.0.1", 8797), Page).serve_forever, daemon=True).start()
    adb("reverse", "tcp:8797", "tcp:8797")
    say("system WebView: " + sh("dumpsys webviewupdate | grep -E 'Current WebView package' | tr -s ' '"))
    try:
        prepare_downloads()
        after(args.after, before(args.before))
        export_audio()
        say("File picker walkthrough passed")
    except Exception as error:
        say("FAILED: " + repr(error))
        say("focus: " + focus())
        say("screen texts: " + " | ".join(texts(tree())))
        say("page events: " + json.dumps([{k: v for k, v in e.items() if k != "files"} | {"files": [r.get("name") for r in e.get("files", [])]}
                                          for e in since(0)], ensure_ascii=False))
        for shape in file_choice_log():
            say("  shell log: " + shape)
        say(sh("logcat -d -s AndroidRuntime:E | tail -40"))
        try:
            shot("failure")
        except Exception:
            pass
        raise
    finally:
        (OUT / "summary.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
        for name in NAMES:
            sh(f"rm -f /sdcard/Download/{name}")


if __name__ == "__main__":
    main()

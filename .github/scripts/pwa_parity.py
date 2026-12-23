#!/usr/bin/env python3
"""PWA and APK side by side: same viewport, same synthetic data, same front-end files.

The website's own Worker runs on the runner with synthetic records (pwa_fixture_server.mjs).
The APK under test is the CI-built preview, installed on an Android 14 emulator; it loads its
website and service worker from that fixture over adb reverse on the emulator.
The emulator display is set so the APK's WebView is exactly 360x800 CSS px at 3x, the size the
independent PWA baseline uses. The PWA side is the same production front-end build in Chromium as
an installed phone app (standalone, touch, Edge Android user agent) at that size. Pages are reached
by tapping the same controls on both sides. Nothing is sent to the production website.

Output (validation/pwa-parity): pwa-*.png, apk-*.png (WebView area), apk-*-full.png (whole
phone screen), compare-*.png (PWA | APK | difference), report.json and summary.md.
"""
import argparse
from datetime import date, timedelta
import hashlib
import json
import math
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from urllib.request import urlopen
from websocket import create_connection
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFont
from playwright.sync_api import sync_playwright

PKG = "xyz.haoduoyu.personal.livepwa.preview2"
LAUNCHER = "xyz.haoduoyu.personal.pwa.PwaShellActivity"
EXTRA = "xyz.haoduoyu.personal.SYNTHETIC_BACKEND"
HOST = "http://127.0.0.1:8797"
EMULATOR_HOST = HOST  # adb reverse, same request body and headers as the production WebView
ANDROID_UA = ("Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) "
              "Chrome/141.0.0.0 Mobile Safari/537.36 EdgA/141.0.0.0")
STANDALONE = """(() => {
  const native = window.matchMedia.bind(window);
  window.matchMedia = query => /display-mode:\\s*standalone/.test(query) ? native('(min-width: 0px)') : native(query);
})();"""
TARGET = (360, 800, 3.0)
SKINS = ("night", "journal", "plain", "default")
SKIN_COLORS = """[document.querySelector('meta[name="theme-color"]').content,
                    getComputedStyle(document.documentElement).getPropertyValue('--color-nav-solid').trim()]"""
DATE_BOX = """(() => {
  const input = Array.from(document.querySelectorAll('#todo-date,#notes-date')).find(el => el.getClientRects().length);
  if (!input) return null;
  const {x,y,width,height} = input.getBoundingClientRect();
  return [x,y,x+width,y+height];
})()"""
FUTURE_LAYOUT = """(() => {
  const tab = document.querySelector('.todo-page-tab[data-panel=future][aria-current=page]');
  const due = document.querySelector('#todo-future-items .todo-future-due');
  const label = due?.parentElement.querySelector('.daily-todo-text');
  if (!tab || !label) return null;
  const text = label.getBoundingClientRect(), badge = due.getBoundingClientRect();
  return {color:getComputedStyle(tab).color, sameRow:badge.top < text.bottom && text.top < badge.bottom};
})()"""
OUT = Path("validation/pwa-parity")
report = {"synthetic": True, "pages": {}, "launches": [], "notes": [], "failures": []}


def log(message):
    print(f"[pwa-parity] {message}", flush=True)


def adb(*args, check=True, timeout=90):
    run = subprocess.run(["adb", *args], capture_output=True, text=True, timeout=timeout)
    if check and run.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed ({run.returncode}): {run.stdout}{run.stderr}")
    return run.stdout


def sh(command, check=True, timeout=90):
    return adb("shell", command, check=check, timeout=timeout)


def save_report():
    (OUT / "report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")


def fail(message):
    log("FAIL " + message)
    report["failures"].append(message)
    save_report()


def default_network():
    found = re.search(r"Active default network:\s*(\S+)", sh("dumpsys connectivity", check=False))
    return found.group(1) if found else "unknown"


def set_network(online):
    if online:
        adb("reverse", "tcp:8797", "tcp:8797")
        sh("cmd connectivity airplane-mode disable", check=False)
        sh("svc wifi enable", check=False)
        sh("svc data enable", check=False)
    else:
        adb("reverse", "--remove", "tcp:8797", check=False)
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
        fail(f"network did not become {'online' if online else 'offline'} ({network})")
    time.sleep(2)
    log(f"network {'online' if online else 'offline'} ({network})")


def ui_nodes(save_as=None):
    for _ in range(5):
        dumped = subprocess.run(["adb", "shell", "uiautomator", "dump", "/sdcard/ui.xml"],
                                capture_output=True, text=True, timeout=60)
        if "dumped" in dumped.stdout:
            raw = adb("exec-out", "cat", "/sdcard/ui.xml")
            try:
                nodes = list(ET.fromstring(raw).iter("node"))
            except ET.ParseError:
                continue
            # Immediately after the locale reboot the runner's System UI sometimes
            # offers to close *System UI*. Wait for that process. Never dismiss an
            # ANR belonging to the app under test.
            system_anr = {"系统界面没有响应", "Pixel Launcher isn't responding", "System UI isn't responding", "Pixel 启动器没有响应"}
            if any(n.get("text") in system_anr for n in nodes):
                wait = next((n for n in nodes if n.get("resource-id") == "android:id/aerr_wait"), None)
                if wait is not None:
                    (OUT / "runner-system-ui-anr.xml").write_text(raw, encoding="utf-8")
                    l, t, r, b = bounds(wait)
                    tap((l+r)/2, (t+b)/2)
                    time.sleep(2)
                    continue
            if save_as:
                (OUT / f"{save_as}.xml").write_text(raw, encoding="utf-8")
            return nodes
        time.sleep(1)
    return []


def bounds(node):
    return tuple(map(int, re.findall(r"\d+", node.get("bounds"))))


def node_labels(nodes):
    return [(n.get("text") or "") + "|" + (n.get("content-desc") or "") for n in nodes]


def find_node(nodes, label):
    for node in nodes:
        if (node.get("text") or "").strip() == label or (node.get("content-desc") or "").strip() == label:
            return node
    return None


def webview_box():
    nodes = ui_nodes()
    for node in nodes:
        if node.get("class") == "android.webkit.WebView":
            return bounds(node)
    return None


def wait_for_labels(labels, seconds=25):
    deadline = time.time() + seconds
    seen = []
    while time.time() < deadline:
        seen = node_labels(ui_nodes())
        if all(any(label in item for item in seen) for label in labels):
            return True
        time.sleep(1)
    return False


def launch(scenario, extra=None, fallback=False, first_frame=False, observe_today=False):
    adb("logcat", "-c", check=False)
    sh(f"pm grant {PKG} android.permission.POST_NOTIFICATIONS")
    command = f"am start-activity -W -n {PKG}/{LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
    if extra:
        command += f" --es {EXTRA} {extra}"
    started = sh(command)
    if first_frame:
        (OUT / (scenario + "-first.png")).write_bytes(subprocess.check_output(["adb","exec-out","screencap","-p"]))
    total = re.search(r"TotalTime:\s*(\d+)", started)
    ready = None
    observed = False
    deadline = time.time() + 40
    while time.time() < deadline:
        lines = adb("logcat", "-d", "-s", "HaoduoyuPwa:I", check=False)
        ready = re.search(r"page ready (\d+)ms viewport (.+)", lines)
        if ready:
            break
        # Older base builds report Fully drawn only for a subset of workspace states.
        # For the baseline also accept the actual rendered controls, checking data separately.
        if observe_today and wait_for_labels(["未来待办", "添加", "每日待办"], 2):
            observed = True
            break
        time.sleep(0.5)
    entry = {"scenario": scenario, "total_time_ms": int(total.group(1)) if total else None,
             "page_ready_ms": int(ready.group(1)) if ready else None,
             "viewport": ready.group(2).strip() if ready else None}
    if observe_today:
        entry["observed_today_controls"] = observed or bool(ready)
    report["launches"].append(entry)
    save_report()
    log(f"launch {scenario}: {entry}")
    if not observed and (not ready or ("fallback" if fallback else " today ") not in ready.group(2)):
        (OUT / (scenario + "-failed-launch.txt")).write_text(started + "\n" + adb("logcat","-d","-t","1000"))
        ui_nodes(save_as="last-failed-launch")
        fail(f"{scenario}: the page never reported ready")
    return entry


def console_log(name):
    lines = adb("logcat", "-d", "-s", "HaoduoyuPwa:I", check=False)
    (OUT / f"apk-{name}-console.txt").write_text(lines, encoding="utf-8")


def screencap(name, box):
    full = OUT / f"apk-{name}-full.png"
    full.write_bytes(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)
    image = Image.open(full).convert("RGB")
    if box:
        image.crop(box).save(OUT / f"apk-{name}.png")
    console_log(name)
    # Correlate each screenshot with the actual focused control, CSS viewport and
    # scroll position. Only the test WebView's loopback document is inspectable.
    metrics = dom("""(() => {
      const box = selector => {
        const node = document.querySelector(selector);
        if (!node) return null;
        const {x,y,width,height} = node.getBoundingClientRect();
        return {x,y,width,height, weight:getComputedStyle(node).fontWeight};
      };
      return {viewport:[innerWidth,innerHeight,devicePixelRatio], scrollY,
        active:document.activeElement?.outerHTML.slice(0,220), coarse:matchMedia('(pointer:coarse)').matches,
        semibold:getComputedStyle(document.documentElement).getPropertyValue('--apk-semibold'),
        bounds:Object.fromEntries(['.mobile-bar','.mobile-nav','h1','#todo-main','#todo-future',
          '#todo-future-items','.todo-future-due','#notes-composer','#notes-active-entry textarea']
          .map(s => [s,box(s)]))};
    })()""")
    (OUT / f"apk-{name}-layout.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2))
    report.setdefault("apk_date_boxes", {})[name] = dom(DATE_BOX)
    return OUT / f"apk-{name}.png"


def tap(x, y):
    sh(f"input tap {int(x)} {int(y)}")


class TestWebView:
    """DevTools for the explicitly selected emulator loopback document only."""
    def __init__(self):
        self.pid = None
        self.port = None
        self.socket = None
        self.sequence = 0

    def connect(self):
        pid = sh(f"pidof {PKG}").strip().split()[0]
        if self.pid == pid and self.socket and self.socket.connected:
            return
        if self.socket:
            self.socket.close()
        if self.port:
            adb("forward", "--remove", "tcp:" + self.port, check=False)
        self.port = adb("forward", "tcp:0", f"localabstract:webview_devtools_remote_{pid}").strip()
        with urlopen(f"http://127.0.0.1:{self.port}/json/list", timeout=5) as response:
            target = next(t for t in json.load(response) if t["url"].startswith(HOST + "/"))
        self.socket = create_connection(target["webSocketDebuggerUrl"], timeout=5, suppress_origin=True)
        self.pid = pid

    def command(self, method, params):
        self.connect()
        self.sequence += 1
        self.socket.send(json.dumps({"id": self.sequence, "method": method, "params": params}))
        while True:
            reply = json.loads(self.socket.recv())
            if reply.get("id") == self.sequence:
                if "error" in reply:
                    raise RuntimeError(str(reply["error"]))
                return reply["result"]


test_webview = TestWebView()
web_command = test_webview.command


def dom(expression):
    result = web_command("Runtime.evaluate", {"expression": expression, "returnByValue": True, "awaitPromise": True})
    if result.get("exceptionDetails"):
        raise RuntimeError(str(result["exceptionDetails"].get("exception", result["exceptionDetails"])))
    return result["result"].get("value")


def wait_for_worker():
    deadline = time.monotonic() + 45
    while time.monotonic() < deadline:
        if dom("navigator.serviceWorker.getRegistration().then(r=>r?.active?.state === 'activated' ? r.active.scriptURL : null)") == HOST + "/sw.js":
            return
        time.sleep(0.25)
    raise RuntimeError("website service worker did not activate")


def visible_box(selector):
    return dom("""(() => {
        const el = document.querySelector(""" + json.dumps(selector) + """);
        if (!el || el.disabled || !el.getClientRects().length) return null;
        const center = () => { const r=el.getBoundingClientRect(); return [r.x+r.width/2,r.y+r.height/2]; };
        let point = center();
        if (!el.contains(document.elementFromPoint(...point))) {
          el.scrollIntoView({block:'center',inline:'nearest',behavior:'instant'});
          point = center();
        }
        return el.contains(document.elementFromPoint(...point)) ? point : null;
    })()""")


def tap_web(selector):
    deadline = time.monotonic() + 8
    point = visible_box(selector)
    while not point and time.monotonic() < deadline:
        time.sleep(0.2)
        point = visible_box(selector)
    if not point:
        fail(f"网页中找不到 {selector}")
        return False
    touch = [{"x": point[0], "y": point[1]}]
    web_command("Input.dispatchTouchEvent", {"type": "touchStart", "touchPoints": touch})
    web_command("Input.dispatchTouchEvent", {"type": "touchEnd", "touchPoints": []})
    return True


def publish(title, facts):
    """Put measurements in the job log and on the run's summary page."""
    log(title + " " + json.dumps(facts, ensure_ascii=False))
    if os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(os.environ["GITHUB_STEP_SUMMARY"], "a", encoding="utf-8") as handle:
            handle.write("### " + title + "\n\n```json\n" + json.dumps(facts, ensure_ascii=False, indent=1) + "\n```\n")


def watch_policy():
    """Start recording what the website's Content-Security-Policy refuses on this page.

    The page first has to refuse one inline style, so a page served without the policy cannot
    pass as clean. Returns the policy the WebView enforced.
    """
    seen = dom("""(async () => {
      if (!window.__policyRefused) {
        window.__policyRefused = [];
        document.addEventListener('securitypolicyviolation', event => {
          window.__policyEnforced = event.originalPolicy;
          window.__policyRefused.push({directive: event.effectiveDirective, blocked: event.blockedURI,
            source: event.sourceFile, line: event.lineNumber});
        });
      }
      window.__policyRefused.length = 0;
      document.createElement('i').setAttribute('style', 'color:red');
      for (let turn = 0; turn < 30 && !window.__policyRefused.length; turn++)
        await new Promise(done => setTimeout(done, 100));
      return {refused: window.__policyRefused.splice(0), policy: window.__policyEnforced};
    })()""")
    refused = seen["refused"]
    assert len(refused) == 1 and refused[0]["directive"].startswith("style-src") and refused[0]["blocked"] == "inline", seen
    return seen["policy"]


def recorder_page(policy):
    """Measure the full-screen recorder the shell draws, after watch_policy() and with the page open.

    The shell sets this layout from script, because the website's policy drops style attributes.
    Without it the clock shrinks to body text and 暂停 sits against 完成, which ends the take.
    """
    seen = dom("""(() => {
      const page = document.querySelector('#phone-pause');
      const style = (node, ...names) => Object.fromEntries(names.map(name => [name, getComputedStyle(node)[name]]));
      const row = page.querySelector(':scope > div:last-child');
      const pause = row.querySelector('[data-phone=pause]').getBoundingClientRect();
      const finish = row.querySelector('[data-phone=finish]').getBoundingClientRect();
      return {
        viewport: [innerWidth, innerHeight],
        header: style(page.querySelector(':scope > header'), 'display', 'justifyContent'),
        words: style(page.querySelector('#phone-words'), 'fontSize', 'whiteSpace'),
        clock: style(page.querySelector(':scope > strong'), 'fontSize'),
        tip: style(page.querySelector(':scope > span'), 'fontSize'),
        buttons: style(row, 'display', 'justifyContent'),
        pause: [Math.round(pause.width), Math.round(pause.height)],
        pause_to_finish: Math.round(Math.hypot(
          Math.max(0, finish.left - pause.right, pause.left - finish.right),
          Math.max(0, finish.top - pause.bottom, pause.top - finish.bottom))),
        refused: window.__policyRefused,
      };
    })()""")
    seen["policy"] = policy
    report["recorder_page"] = seen
    save_report()
    publish("Recorder page under the website's Content-Security-Policy", seen)
    assert seen["clock"]["fontSize"] == "42px", ("recorder clock", seen)
    assert seen["buttons"]["display"] == "flex", ("recorder buttons", seen)
    assert seen.get("refused") == [], ("refused by the website's policy", seen.get("refused"))
    return seen


def fill_web(selector, value):
    focused = "document.activeElement.matches(" + json.dumps(selector) + ")"
    if not dom(focused):
        if not tap_web(selector):
            return False
        deadline = time.monotonic() + 3
        while not dom(focused) and time.monotonic() < deadline:
            time.sleep(0.1)
    if not dom(focused):
        active = dom("document.activeElement.outerHTML.slice(0,170)")
        fail(f"点按 {selector} 后焦点错误：{active}")
        return False
    if dom("Boolean(document.activeElement.value)"):
        dom("document.activeElement.select()")
    web_command("Input.insertText", {"text": value})
    actual = dom("document.activeElement.value")
    if actual != value:
        fail(f"输入值不符 {selector}: {actual!r}")
        return False
    return True


def type_note(value):
    # “＋ 写一条” puts the caret in the editor. A second tap during the IME
    # animation can hit the control which has just moved under the old position.
    selector = "#notes-active-entry textarea"
    deadline = time.monotonic() + 4
    while not dom("document.activeElement.matches('#notes-active-entry textarea')") and time.monotonic() < deadline:
        time.sleep(0.1)
    return fill_web(selector, value)


def recover_note(value):
    # After navigation or restart, a draft may be below the published cards and
    # outside Android's current accessibility viewport. Use its real edit button.
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        opened = dom("""(() => { const el = document.querySelector('#notes-active-entry textarea');
              return el?.getClientRects().length ? el.value : null; })()""")
        if opened == value:
            # An edit tap restores the draft text before Android finishes opening the IME.
            # Wait for the resize before Back, otherwise the keyboard can open just after
            # hide_keyboard() returns and the site's mobile nav stays hidden.
            until = time.monotonic() + 3
            while not keyboard_visible() and time.monotonic() < until:
                time.sleep(.1)
            hide_keyboard()
            until = time.monotonic() + 5
            while not visible_box(".mobile-nav-item[data-nav=todos]"):
                if time.monotonic() >= until:
                    state = dom("({height:innerHeight, keyboard:document.documentElement.dataset.mobileKeyboard})")
                    (OUT / "draft-keyboard.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
                    fail(f"恢复碎碎念草稿后未能收起键盘并显示底栏 {state}")
                    return False
                time.sleep(.1)
            return True
        row = dom("""Array.from(document.querySelectorAll('#notes-unpublished [data-draft=true]')).find(
          el => el.getClientRects().length && el.querySelector('.note-entry-reader')?.textContent === """
          + json.dumps(value) + ")?.dataset.noteEntry")
        if row and re.fullmatch("[0-9a-f-]{36}", row):
            if not tap_web(f'[data-note-entry="{row}"] [data-note-entry-action=edit]'):
                return False
        time.sleep(0.25)
    return False


def keyboard_visible():
    # The window resizes for IME insets. dumpsys also contains historical IME
    # states which can wrongly turn Back into a real navigation action.
    return dom("innerHeight") < TARGET[1] * 0.85


def hide_keyboard():
    if keyboard_visible():
        sh("input keyevent KEYCODE_BACK")
        time.sleep(0.5)


def tap_label(label, fallback):
    node = find_node(ui_nodes(), label)
    if node is not None:
        x1, y1, x2, y2 = bounds(node)
        tap((x1 + x2) / 2, (y1 + y2) / 2)
        return "accessibility"
    tap(*fallback)
    return "pwa-coordinates"


def font(size):
    for path in ("/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
                 "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"):
        try:
            return ImageFont.truetype(path, size)
        except OSError:
            continue
    return ImageFont.load_default()


def compare(name, title, left_path=None, right_path=None, out=None, left_label="PWA · Chromium", scale=None):
    """Three panels: left | right | difference. With scale, both are reduced to that size first."""
    left_path = left_path or OUT / f"pwa-{name}.png"
    right_path = right_path or OUT / f"apk-{name}.png"
    out = out or f"compare-{name}"
    if not Path(left_path).exists() or not Path(right_path).exists():
        fail(f"{out}: missing {'left' if not Path(left_path).exists() else 'APK'} screenshot")
        return
    left, right = Image.open(left_path).convert("RGB"), Image.open(right_path).convert("RGB")
    raw_right = right.size
    size = scale or left.size
    if left.size != size:
        left = left.resize(size, Image.LANCZOS)
    right = right.resize(size, Image.LANCZOS) if right.size != size else right
    delta = ImageChops.difference(left, right).convert("L")
    hist = delta.histogram()
    total = size[0] * size[1]
    changed = sum(hist[24:]) / total
    strong = sum(hist[96:]) / total
    shade = Image.blend(left.convert("L").convert("RGB"), Image.new("RGB", size, "white"), 0.6)
    red = Image.new("RGB", size, (220, 30, 30))
    overlay = Image.composite(red, shade, delta.point(lambda v: 255 if v >= 24 else 0))
    date = None
    right_box = report.get("apk_date_boxes", {}).get(name)
    left_box = report.get("pwa_date_boxes", {}).get(name)
    if scale:
        archive = Path(left_path).parent.parent / "layout" / (Path(left_path).stem + ".json")
        element = next((e for e in json.loads(archive.read_text())["elements"]
                        if e.get("id") in ("todo-date", "notes-date")), None)
        left_box = ([element["x"], element["y"], element["x"]+element["w"], element["y"]+element["h"]]
                    if element else None)
    if left_box and right_box:
        sx, sy = size[0] / TARGET[0], size[1] / TARGET[1]
        rect = (max(0, math.floor(min(left_box[0], right_box[0])*sx)),
                max(0, math.floor(min(left_box[1], right_box[1])*sy)),
                min(size[0], math.ceil(max(left_box[2], right_box[2])*sx)),
                min(size[1], math.ceil(max(left_box[3], right_box[3])*sy)))
        area = (rect[2]-rect[0])*(rect[3]-rect[1])
        if area > 0:
            date_delta = delta.crop(rect)
            date_changed = sum(date_delta.histogram()[24:])
            date = {"rect":list(rect), "pixels":area, "changed":date_changed,
                    "changed_fraction":date_changed/area}
            amber = Image.new("RGB", date_delta.size, (205, 138, 30))
            overlay.paste(Image.composite(amber, shade.crop(rect), date_delta.point(lambda v: 255 if v >= 24 else 0)), rect)
            pair = Image.new("RGB", (2*date_delta.width, date_delta.height))
            pair.paste(left.crop(rect), (0, 0))
            pair.paste(right.crop(rect), (date_delta.width, 0))
            pair.save(OUT / f"{out}-date.png")
    comparable = (sum(hist[24:]) - (date["changed"] if date else 0)) / (total - (date["pixels"] if date else 0))
    unit = max(12, size[0] // 30)
    head = unit * 4
    sheet = Image.new("RGB", (size[0] * 3 + unit * 4, size[1] + head), (245, 245, 245))
    draw = ImageDraw.Draw(sheet)
    labels = [f"{left_label} {size[0]}x{size[1]}", f"APK WebView {raw_right[0]}x{raw_right[1]}",
              f"diff {comparable:.1%} / all {changed:.1%}"]
    for i, (label, image) in enumerate(zip(labels, (left, right, overlay))):
        x = unit + i * (size[0] + unit)
        draw.text((x, unit // 2), label, fill=(30, 30, 30), font=font(unit))
        sheet.paste(image, (x, head))
    draw.text((unit, unit * 2), title, fill=(90, 90, 90), font=font(unit))
    sheet.save(OUT / f"{out}.png", optimize=True)
    report["pages"][out] = {"title": title, "left": Path(left_path).name, "apk": Path(right_path).name,
                            "compared_at": list(size), "apk_size": list(raw_right), "changed_pixels": round(changed, 4),
                            "outside_date_changed_pixels": round(comparable, 4), "system_date": date,
                            "strongly_changed_pixels": round(strong, 4)}
    save_report()
    log(f"{out}: changed {changed:.2%}, strong {strong:.2%}")


def phone_context(browser, viewport):
    width, height, ratio = viewport
    context = browser.new_context(viewport={"width": width, "height": height}, device_scale_factor=ratio,
                                  is_mobile=True, has_touch=True, locale="zh-CN", timezone_id="Asia/Shanghai",
                                  user_agent=ANDROID_UA, service_workers="block", color_scheme="light")
    context.add_init_script(STANDALONE)
    blocked = []

    def local_only(route):
        if route.request.url.startswith(HOST + "/"):
            route.continue_()
        else:
            blocked.append(route.request.url)
            route.abort()

    context.route("**/*", local_only)
    return context, blocked


def records_for_page(name):
    selectors = {"today": ("#todo-items", "todos"), "future": ("#todo-future-items", "future"),
                 "notes": ("#daily-notes", "notes")}
    if name not in selectors:
        return None
    selector, key = selectors[name]
    # Wait for the displayed records themselves. A selected tab and networkidle may
    # precede the async IndexedDB read and the final render on either device.
    texts = [row["text"] for row in report["fixture"][key]]
    return """(() => { const root=document.querySelector(%s);
        return !!root && %s.every(text=>root.innerText.includes(text)); })()""" % (
            json.dumps(selector), json.dumps(texts))


def wait_for_apk_records(name):
    expression = records_for_page(name)
    if expression:
        deadline = time.monotonic() + 30
        while not dom(expression):
            if time.monotonic() >= deadline:
                raise RuntimeError(f"APK {name}: synthetic records not displayed")
            time.sleep(0.25)


def wait_for_pwa_records(page, name):
    # Playwright's wait_for_function evaluates its text again inside the page on every poll,
    # which the website's policy refuses (script-src 'self'). Ask from here instead.
    expression = records_for_page(name)
    if expression:
        deadline = time.monotonic() + 30
        while not page.evaluate(expression):
            if time.monotonic() >= deadline:
                raise RuntimeError(f"PWA {name}: synthetic records not displayed")
            page.wait_for_timeout(250)


def capture_pwa(viewport, steps):
    """Production front end in Chromium at the APK's own viewport; returns tap points in device pixels."""
    width, height, ratio = viewport
    points = {}
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(args=["--lang=zh-CN"])
        report["pwa_browser"] = "Chromium " + browser.version
        context, blocked = phone_context(browser, viewport)
        page = context.new_page()
        probe = Path("native-app/android/app/src/main/assets/shell-ready.js").read_text()
        for html in ['<main class="minimal-login">工作台暂时无法打开</main>',
                     '<form id="login-form"></form>', '<nav class="mobile-nav"></nav>',
                     '<section id="daily-todos"><input id="todo-text"><ul id="todo-items"></ul></section>']:
            page.set_content(html)
            if page.evaluate(probe):
                fail("错误页、登录页或未完成的今日页被判为已就绪")
        errors = []
        page.on("pageerror", lambda error: errors.append(str(error)))
        page.goto(HOST + "/?page=todos")
        page.locator(".mobile-nav").wait_for()
        for name, selector, wait in steps:
            try:
                if selector:
                    element = page.locator(selector).first
                    box = element.bounding_box()
                    points[name] = ((box["x"] + box["width"] / 2) * ratio, (box["y"] + box["height"] / 2) * ratio)
                    element.tap()
                if wait:
                    page.locator(wait).first.wait_for(timeout=20000)
                page.wait_for_load_state("networkidle")
                page.wait_for_timeout(1500)
            except Exception as error:  # Keep going: the screenshot shows what the page did instead.
                fail(f"PWA {name}: {error}")
            wait_for_pwa_records(page, name)
            page.screenshot(path=str(OUT / f"pwa-{name}.png"))
            report.setdefault("pwa_date_boxes", {})[name] = page.evaluate(DATE_BOX)
            if name == "future":
                report["pwa_future_layout"] = page.evaluate(FUTURE_LAYOUT)
            if name == "editor":
                report["pwa_editor_after_tap"] = page.evaluate("""() => ({
                    height:innerHeight, focused:document.activeElement.matches('#notes-active-entry textarea')})""")
            log(f"PWA {name} captured")
        page.goto(HOST + "/?page=settings")
        report["pwa_skins"] = {}
        for skin in SKINS:
            page.locator("#workbench-skin").select_option(skin)
            page.wait_for_timeout(300)
            report["pwa_skins"][skin] = page.evaluate(SKIN_COLORS)
            page.screenshot(path=str(OUT / f"pwa-skin-{skin}.png"))
        assert len({colors[0] for colors in report["pwa_skins"].values()}) == len(SKINS)
        report["pwa_page_errors"] = errors
        report["pwa_blocked_requests"] = blocked
        browser.close()
    save_report()
    return points


def parse_viewport(text):
    try:
        width, height, ratio = text.split()[:3]
        return int(float(width)), int(float(height)), float(ratio)
    except (AttributeError, ValueError):
        return None


def submit_reference_note():
    """The same explicit send in the original PWA, after every screenshot is complete."""
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(args=["--lang=zh-CN"])
        context, blocked = phone_context(browser, TARGET)
        page = context.new_page()
        page.goto(HOST + "/?page=notes")
        page.locator("[data-notes-action=new]").tap()
        page.locator("#notes-active-entry textarea").fill("pwa-note-write-209")
        with page.expect_response(lambda r: r.url == HOST + "/api/v1/note-suggest" and r.request.method == "POST"):
            page.locator("#notes-active-entry [data-note-entry-action=save]").tap()
        if blocked:
            fail(f"PWA 写入测试请求了夹具以外的地址 {blocked}")
        browser.close()


def fit_viewport():
    """Size the emulator display so the WebView is 360x800 CSS px at 3x below the system bars."""
    sh("wm density 480")
    sh("wm size 1080x2600")
    height_px = 2600
    for attempt in range(3):
        sh(f"pm clear {PKG}")
        entry = launch(f"viewport fitting #{attempt + 1}", extra=EMULATOR_HOST)
        box = webview_box()
        sh(f"am force-stop {PKG}")
        viewport = parse_viewport(entry["viewport"])
        if not viewport or not box:
            fail("viewport fitting: no viewport reported")
            return
        actual_height = box[3] - box[1]
        if viewport == TARGET and actual_height == 2400:
            report["display"] = {"size": f"1080x{height_px}", "density": 480, "viewport": list(viewport)}
            save_report()
            return
        height_px += 2400 - actual_height
        sh(f"wm size 1080x{height_px}")
        time.sleep(2)
    fail("viewport fitting did not reach 360x800")


def root_adb():
    # adbd can disconnect while switching users even after the emulator reports boot complete.
    for _ in range(3):
        adb("wait-for-device")
        adb("root", check=False)
        adb("wait-for-device")
        if sh("id -u", check=False).strip() == "0":
            return
        time.sleep(1)
    raise RuntimeError("emulator adbd did not become root")


def prepare_phone():
    # WebView uses Chromium's process locale for native date widgets. Configure the test
    # phone itself, including the zygote inherited by the WebView renderer.
    root_adb()
    sh("setprop persist.sys.locale zh-CN")
    adb("reboot")
    adb("wait-for-device", timeout=120)
    for _ in range(90):
        if sh("getprop sys.boot_completed").strip() == "1":
            break
        time.sleep(2)
    sh("svc power stayon true")
    sh("settings put system screen_off_timeout 1800000")
    sh("input keyevent KEYCODE_WAKEUP")
    sh("wm dismiss-keyguard")
    sh("cmd alarm set-timezone Asia/Shanghai")


DRAFT_INPUT = "document.querySelector('#todo-text')?.value"


def wait_value(read, expected, label):
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        actual = read()
        if actual == expected:
            return
        time.sleep(0.2)
    raise AssertionError(f"{label}: expected {expected!r}, saw {actual!r}")


def first_offline_input(raw, scenario):
    sh(f"pm clear {PKG}")
    set_network(False)
    launch(scenario + " fresh install offline", extra=EMULATOR_HOST, fallback=True)
    assert wait_for_labels(["需要联网一次"])
    if raw.isascii():
        field = find_node(ui_nodes(), "断网待办草稿")
        x1, y1, x2, y2 = bounds(field)
        tap((x1+x2)/2, (y1+y2)/2)
        for char in raw:
            sh("input keyevent KEYCODE_" + ("SPACE" if char == " " else char))
    else:
        # adb input keyevent cannot compose Chinese. Use the native EditText's
        # accessibility action, exercising the same TextWatcher and private store.
        import uiautomator2
        device = uiautomator2.connect()
        try:
            device(description="断网待办草稿").set_text(raw)
        finally:
            device.stop_uiautomator()
    assert find_node(ui_nodes(), "断网待办草稿").get("text") == raw
    sh(f"am force-stop {PKG}")
    launch(scenario + " offline draft restart", fallback=True)
    assert find_node(ui_nodes(save_as=scenario + "-offline-ui"), "断网待办草稿").get("text") == raw
    (OUT / (scenario + "-offline.png")).write_bytes(subprocess.check_output(["adb","exec-out","screencap","-p"]))
    set_network(True)
    assert wait_for_labels([raw.strip(), "每日待办"], 45), "automatic reconnect or draft transfer failed"
    assert dom(DRAFT_INPUT) == raw, "raw draft changed during handoff"


def verify_first_offline_draft():
    raw = " 761209 "
    first_offline_input(raw, "apk-fresh")
    input_value = DRAFT_INPUT
    with urlopen(HOST + "/__calls", timeout=5) as response:
        assert not any(c.get("text") == raw.strip() for c in json.load(response)), "draft submitted automatically"
    assert tap_web("#todo-form button[type=submit]")
    matches = "Array.from(document.querySelectorAll('#todo-items .daily-todo-text')).filter(n=>n.textContent === '761209').length"
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        if dom(matches) == 1 and dom(input_value) == "":
            break
        time.sleep(0.2)
    else:
        raise AssertionError("the website did not add the trimmed draft and clear its input")
    sh(f"am force-stop {PKG}")
    launch("submitted first offline draft after restart")
    assert wait_for_labels([raw.strip()]) and dom(matches) == 1 and dom(input_value) == "", "submitted draft refilled"
    report["first_offline_draft"] = {"entered": raw, "submitted": raw.strip(), "rows_after_restart": 1,
                                     "field_after_restart": dom(input_value)}
    save_report()


def fixture_calls():
    with urlopen(HOST + "/__calls", timeout=5) as response:
        return json.load(response)


def native_draft():
    # Android saves preferences by moving the old file aside and writing a new one, so a read
    # that lands in between comes back empty. That is "not written yet", never "no draft".
    path = f"/data/user/0/{PKG}/shared_prefs/first-offline-draft.xml"
    deadline = time.monotonic() + 10
    while True:
        pref = adb("exec-out", "cat", path)
        if pref.strip():
            try:
                return ET.fromstring(pref).findtext("./string[@name='text']", default="")
            except ET.ParseError:
                pass
        if time.monotonic() >= deadline:
            raise AssertionError(f"native draft file stayed unreadable: {pref!r}")
        time.sleep(0.2)


def verify_routed_draft(raw, title, future=False, interrupt=None):
    scenario = interrupt or ("future" if future else "tomorrow")
    first_offline_input(raw, scenario)
    today = date.fromisoformat(dom("document.querySelector('#todo-form').dataset.date"))
    tomorrow = (today + timedelta(days=1)).isoformat()
    target_list = "#todo-future-items" if future else "#todo-items"
    target_route = "/api/v1/unscheduled-todos" if future else "/api/v1/todos"
    confirm = "#todo-smart .todo-smart-actions button.primary"

    def restart(reason, expected):
        sh(f"am force-stop {PKG}")
        launch(scenario + " " + reason)
        wait_value(lambda: dom(DRAFT_INPUT), expected, reason)

    def propose():
        assert tap_web("#todo-form button[type=submit]")
        wait_value(lambda: dom("document.querySelector('#todo-smart .todo-smart-text')?.textContent"), title, "proposal title")
        assert dom("document.querySelector('#todo-smart .todo-smart-day').textContent") == (
            "加到 未来 · 下周" if future else "加到 明天")

    def creates():
        return [c for c in fixture_calls() if c["path"] == target_route and c["method"] == "POST" and c.get("text") == title]

    propose()
    assert creates() == [], "reading a sentence created a record"
    recovered = {}
    if not interrupt:
        assert tap_web("#todo-smart .todo-smart-actions button:last-child")
        restart("after cancelling", raw)
        recovered["cancelled"] = dom(DRAFT_INPUT)
        assert creates() == [], "cancelling created a record"
        propose()
        # The site accepts a save when its local transaction commits, then syncs
        # that operation in the background. Fail the actual save before it commits.
        dom("""(() => {
            const put = IDBObjectStore.prototype.put;
            IDBObjectStore.prototype.put = function(record, ...args) {
                if (this.name === "outbox" && record.body?.text === TITLE) {
                    IDBObjectStore.prototype.put = put;
                    throw new DOMException("合成保存失败", "QuotaExceededError");
                }
                return put.call(this, record, ...args);
            };
        })()""".replace("TITLE", json.dumps(title)))
        assert tap_web(confirm)
        wait_value(lambda: dom("document.querySelector('#todo-smart .todo-smart-error')?.textContent"),
                   "合成保存失败", "injected rejection")
        restart("after rejected save", raw)
        recovered["save_failed"] = dom(DRAFT_INPUT)
        assert creates() == [], "failed local transaction created a record"
        propose()
    assert tap_web(confirm)
    if not interrupt:
        wait_value(lambda: dom(DRAFT_INPUT), "", "website consumed the submitted draft")
    wait_value(lambda: [c["status"] for c in creates()], [201], "successful create on the fixture")
    receipts = creates()
    saved = receipts[-1]
    if future:
        week = (today + timedelta(weeks=1)).isocalendar()
        expected_period = f"{week.year}-W{week.week:02d}"
        def periods():
            return [c.get("period") for c in fixture_calls() if c["method"] == "PATCH" and c["status"] == 200
                    and c["path"] == target_route + "/" + saved["id"] + "/period"]
        if interrupt:
            path = target_route + "/" + saved["id"] + "/period"
            def fault():
                with urlopen(HOST + "/__period", timeout=5) as response:
                    return json.load(response).get(title)
            wait_value(fault, {"path":path, "period":expected_period, "state":interrupt}, "partial save")
            if interrupt == "rejected":
                wait_value(lambda: [c["status"] for c in fixture_calls() if c["path"] == path], [400], "rejection")
            assert native_draft() == raw
            sh(f"am force-stop {PKG}")
            if interrupt in ("held", "committed"):
                with urlopen(HOST + "/__period", data=b"", timeout=5) as response:
                    response.read()
            launch(scenario + " after partial save")
            if interrupt == "committed":
                # The period was committed but its success reply never reached the APK.
                wait_value(native_draft, "", "verified server commit on reopen")
                assert creates() == receipts and dom(DRAFT_INPUT) == ""
                recovered["cleared_by_readback"] = True
            else:
                wait_value(lambda: dom(DRAFT_INPUT), raw, "original text after partial save")
                hint = "document.getElementById('apk-future-retry')?.textContent"
                wait_value(lambda: expected_period in (dom(hint) or ""), True, "recovered absolute target week")
                with urlopen(HOST + target_route + "/" + saved["id"], timeout=5) as response:
                    before_retry = json.load(response)["data"]
                assert before_retry["text"] == title and not before_retry.get("period"), before_retry
                recovered.update(raw=dom(DRAFT_INPUT), target=dom(hint), before_retry=before_retry)
                assert native_draft() == raw and creates() == receipts and not periods()
                # Both the recovery control and pressing 添加 again must target the same UUID.
                retry = "#apk-future-retry button" if interrupt == "held" else "#todo-form button[type=submit]"
                assert tap_web(retry)
        wait_value(periods, [expected_period], "persisted future period")
        with urlopen(HOST + target_route + "/" + saved["id"], timeout=5) as response:
            final_row = json.load(response)["data"]
        assert final_row["period"] == expected_period and final_row["id"] == saved["id"]
        recovered["verified_server_period"] = final_row["period"]
    else:
        assert saved["date"] == tomorrow, saved

    # Read the real preference before killing the process so a blank initial web
    # field cannot pass while the native port is still about to restore an old draft.
    wait_value(native_draft, "", "cleared native draft")
    restart("after successful confirmation", "")
    navigate = ".todo-page-tab[data-panel=future]" if future else "#todo-date-bar [data-action=todo-next]"
    assert tap_web(navigate)
    if not future:
        wait_value(lambda: dom("document.querySelector('#todo-form').dataset.date"), tomorrow, "selected date")
    labels = json.dumps(target_list + " .daily-todo-text")
    id_key = "futureTodoId" if future else "todoId"
    row_ids = (f"Array.from(document.querySelectorAll({labels})).filter(label => label.textContent.trim() === {json.dumps(title)})"
               f".map(label => label.control.dataset.{id_key})")
    wait_value(lambda: dom(row_ids), [saved["id"]], "single persisted row on its destination")
    assert creates() == receipts, "restart created another record"
    report.setdefault("routed_drafts", {})[scenario] = {"raw": raw, "title": title, "restored_after_restart": recovered,
        "destination": expected_period if future else tomorrow,
        "create_statuses": [c["status"] for c in receipts], "row_ids_after_restart": dom(row_ids), "native_after_save": native_draft()}
    save_report()
    return saved["id"]


def verify_microphone():
    sh(f"pm clear {PKG}")
    adb("emu", "avd", "hostmicon")
    launch("microphone permission and recording", extra=EMULATOR_HOST)
    wait_value(lambda: dom("Boolean(navigator.mediaDevices[Symbol.for('haoduoyu.android.voice')])"),
               True, "site audio connected to Android")
    button = '#todo-form [data-action="voice-toggle"]'
    dom("""(() => {
        const devices = navigator.mediaDevices, open = devices.getUserMedia.bind(devices);
        window.audioProbe = {opens:0, streams:[], errors:[]};
        devices.getUserMedia = async (...args) => {
            audioProbe.opens++;
            try { const stream = await open(...args); audioProbe.streams.push(stream); return stream; }
            catch (e) { audioProbe.errors.push(e.name + ": " + e.message); throw e; }
        };
    })()""")
    recording = "Boolean(document.querySelector('#todo-form .is-recording'))"
    tracks = "audioProbe.streams.flatMap(s => s.getAudioTracks().map(t => t.readyState))"
    def replies():
        return [c for c in fixture_calls() if c["path"] == "/api/v1/speech/transcribe"]
    # Two starts in the very same JS turn, before the Android permission prompt resolves.
    dom("(() => { const b=document.querySelector(" + json.dumps(button) + "); b.click(); b.click(); })()")
    grant = None
    deadline = time.monotonic() + 15
    while grant is None and time.monotonic() < deadline:
        grant = next((node for node in ui_nodes(save_as="audio-system-permission")
                      if node.get("resource-id", "").endswith("permission_allow_foreground_only_button")), None)
    assert grant is not None, ("expected Android microphone dialog", dom("audioProbe.errors"))
    l, t, r, b = bounds(grant)
    tap((l+r)/2, (t+b)/2)
    for index in (1, 2, 3):
        if index > 1:
            assert tap_web(button)
        wait_value(lambda: dom(recording), True, "WebView recording " + str(index))
        assert dom(tracks) == ["ended"] * (index - 1) + ["live"], dom("audioProbe.errors")
        time.sleep(1)
        if index == 2:
            sh("input keyevent KEYCODE_HOME")
            time.sleep(1)
            sh(f"am start -W -n {PKG}/{LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
        else:
            assert tap_web(button)
        wait_value(lambda: dom(tracks), ["ended"] * index, "released every microphone track")
        wait_value(lambda: len(replies()), index, "one transcription per capture")
        wait_value(lambda: dom("!document.querySelector('#todo-form .is-transcribing, #todo-form .is-recording')"),
                   True, "website ready for another recording")
    evidence = replies()
    assert dom("audioProbe.opens") == 3 and dom("audioProbe.errors") == []
    assert "合成语音" in dom(DRAFT_INPUT)
    assert all(c["status"] == 200 and c["audioBytes"] > 32 and c["publicWrite"] for c in evidence)
    report["microphone"] = {"opens":3, "tracks_after_stop":dom(tracks), "errors":dom("audioProbe.errors"),
                            "transcriptions":evidence, "background_during_capture":2, "source":"CI virtual microphone, 440 Hz"}
    save_report()


def active_recordings():
    """Active microphone clients of this app, as Android's audio service reports them (API 29+)."""
    listed = sh(f"pm list packages -U {PKG}", check=False)
    uid = re.search(rf"^package:{re.escape(PKG)} uid:(\d+)", listed, re.MULTILINE)
    assert uid, listed
    section = sh("dumpsys audio", check=False).split("RecordActivityMonitor dump time:", 1)[-1]
    section = section.split("\n\n\n", 1)[0]
    clients, active = [], False
    for line in section.splitlines():
        line = line.strip()
        state = re.match(r"riid \d+; active\?? (true|false)", line)
        if state:
            active = state[1] == "true"
        elif active and line.startswith("session:") and f" uid:{uid[1]} " in line:
            source = re.search(r"source client=([A-Z_]+)", line)
            clients.append({"source": source[1] if source else None, "silenced": "silenced:true" in line,
                            "reported": "silenced:" in line})
            active = False
    return {"uid": int(uid[1]), "clients": clients, "monitor": section[:4000]}


def verify_native_record():
    # This document never satisfies shell-ready.js, including after its 15-second timeout.
    dom("location.assign('/__app_info')")
    wait_value(lambda: dom("location.pathname"), "/__app_info", "standalone document")
    time.sleep(16)
    assert dom("window.HaoduoyuApp.nativeRecord && window.HaoduoyuApp.nativeRecordStream") is True
    dom("""window.addEventListener('pointerdown', () => {
        window.heldContext = new AudioContext({sampleRate:16000});
        heldContext.createMediaStreamDestination();
        void heldContext.resume();
    }, {once:true})""")
    web_command("Input.dispatchTouchEvent", {"type":"touchStart", "touchPoints":[{"x":40, "y":70}]})
    try:
        wait_value(lambda: dom("window.heldContext?.state"), "running", "AudioContext running before finger release")
    finally:
        web_command("Input.dispatchTouchEvent", {"type":"touchEnd", "touchPoints":[]})
    dom("heldContext.close()")
    dom("""(() => {
        window.nativeProbe = {chunks:[]};
        window.__haoduoyuNativeRecord = async ({id, event, base64, mime, ext, reason, durationMs, code,
                                                seq, sampleRate, pcm16, totalSamples, chunks, streamInterrupted}) => {
            if (event === 'chunk') {
                nativeProbe.chunks.push({id, seq, sampleRate, bytes:atob(pcm16).length, at:performance.now()});
                return;
            }
            Object.assign(nativeProbe, {event, mime, ext, reason, durationMs, code});
            if (event === 'started') nativeProbe.startMs = performance.now() - nativeProbe.sent;
            if (base64) {
                Object.assign(nativeProbe, {totalSamples, sentChunks:chunks, streamInterrupted});
                const bytes = atob(base64);
                nativeProbe.bytes = bytes.length;
                nativeProbe.header = bytes.slice(4, 8);
                const context = new OfflineAudioContext(1, 1, 16000);
                const decoded = await context.decodeAudioData(Uint8Array.from(bytes, c => c.charCodeAt(0)).buffer);
                nativeProbe.decodedSeconds = decoded.duration;
                nativeProbe.channels = decoded.numberOfChannels;
                const signal = decoded.getChannelData(0);
                let energy = 0, quiet = 0, frames = 0;
                for (let start = 0; start < signal.length; start += 320) {
                    const frame = signal.subarray(start, start + 320);
                    const square = frame.reduce((sum, x) => sum + x*x, 0);
                    energy += square;
                    if (square/frame.length < 0.0001) quiet++;
                    frames++;
                }
                nativeProbe.rms = Math.sqrt(energy/signal.length);
                nativeProbe.silentFraction = quiet/frames;
            }
        };
        window.nativeCommand = action => window.dispatchEvent(new CustomEvent('haoduoyu:native-record',
          {detail:{type:'native-record', id:'ci-voice', action, stream:true, maxMs:600000}}));
        nativeProbe.sent = performance.now();
        nativeCommand('start');
    })()""")
    wait_value(lambda: dom("nativeProbe.event"), "started", "Android started recording")
    # The whole recording (MediaRecorder) and the caption reader (AudioRecord) must both hear the microphone.
    time.sleep(1)
    sharing = active_recordings()
    report["native_record_sharing"] = sharing
    save_report()
    assert len(sharing["clients"]) >= 2 and all(c["reported"] and not c["silenced"] for c in sharing["clients"]), sharing
    time.sleep(2)
    sh("input keyevent KEYCODE_HOME")
    time.sleep(1)
    sh(f"am start -W -n {PKG}/{LAUNCHER} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER")
    wait_value(lambda: dom("nativeProbe.event"), "finished", "Android returned the clip")
    wait_value(lambda: dom("nativeProbe.decodedSeconds > 0"), True, "decode actual AAC file")
    clip = dom("nativeProbe")
    chunks = clip["chunks"]
    assert clip["startMs"] < 300 and clip["channels"] == 1 and clip["decodedSeconds"] > 2, clip
    assert len(chunks) >= 20 and [c["seq"] for c in chunks] == list(range(len(chunks))), chunks
    assert all(c["sampleRate"] == 16000 and c["id"] == "ci-voice" and c["bytes"] == 3200 for c in chunks), chunks
    assert clip["sentChunks"] == len(chunks) and clip["streamInterrupted"] is True, clip
    assert clip["totalSamples"] == sum(c["bytes"] // 2 for c in chunks), clip
    intervals = sorted(b["at"] - a["at"] for a, b in zip(chunks, chunks[1:]))
    clip["medianChunkMs"] = intervals[len(intervals) // 2]
    clip["meanChunkMs"] = sum(intervals) / len(intervals)
    assert 75 <= clip["meanChunkMs"] <= 130, clip
    assert clip["reason"] == "background" and clip["mime"] == "audio/mp4" and clip["ext"] == "m4a", clip
    assert clip["header"] == "ftyp" and clip["bytes"] > 128 and clip["durationMs"] > 500, clip
    # The non-stream path runs the 5.2.5 recorder on the same emulator and input.
    dom("""(() => {
        const receive = window.__haoduoyuNativeRecord;
        window.__haoduoyuNativeRecord = async e => {
            if (e.id === 'ci-reference') await receive(e);
        };
        window.referenceCommand = action => window.dispatchEvent(new CustomEvent('haoduoyu:native-record',
            {detail:{type:'native-record', action, id:'ci-reference'}}));
        window.nativeProbe = {chunks:[],sent:performance.now()};
        referenceCommand('start');
    })()""")
    wait_value(lambda: dom("nativeProbe.event"), "started", "MediaRecorder reference started")
    time.sleep(3)
    dom("referenceCommand('stop')")
    wait_value(lambda: dom("nativeProbe.decodedSeconds > 0"), True, "decode reference recording")
    reference = dom("nativeProbe")
    # Loudness is recorded for comparison only: the CI emulator microphone is silent (rms 0).
    report["native_record_quality"] = {"whole_only":reference, "with_captions":clip}
    save_report()
    assert reference["chunks"] == [] and reference.get("sentChunks") is None, reference
    assert reference["reason"] == "stop" and reference["channels"] == 1 and reference["decodedSeconds"] > 2, reference
    assert reference["header"] == "ftyp" and reference["mime"] == "audio/mp4", reference
    dom("referenceCommand('ack')")
    # Lose the page before it acknowledges, then recover the same bytes on restart.
    sh(f"am force-stop {PKG}")
    launch("recover unacknowledged audio", extra=EMULATOR_HOST)
    dom("""window.__haoduoyuNativeRecord = e => {
        window.recovered = [e.id, e.reason, e.durationMs, atob(e.base64).length, e.totalSamples, e.chunks, e.streamInterrupted];
        window.dispatchEvent(new CustomEvent('haoduoyu:native-record', {
            detail:{type:'native-record', action:'ack', id:e.id}}));
    }""")
    wait_value(lambda: dom("window.recovered"), ["ci-voice", "background", clip["durationMs"], clip["bytes"],
                                                  clip["totalSamples"], len(chunks), True],
               "same clip delivered after process death")
    # Exercise the actual encoder and the automatic ten-minute cutoff, including the MP4 container.
    dom("""(() => {
        window.longClip = {chunks:0};
        const send = action => window.dispatchEvent(new CustomEvent('haoduoyu:native-record',
          {detail:{type:'native-record', action, id:'ci-ten-minutes', maxMs:600000}}));
        window.__haoduoyuNativeRecord = e => {
            if (e.id !== 'ci-ten-minutes') return;
            if (e.event === 'chunk') { longClip.chunks++; return; }
            longClip.event = e.event;
            if (e.event === 'finished') {
                Object.assign(longClip, {durationMs:e.durationMs, reason:e.reason, bytes:atob(e.base64).length});
                send('ack');
            }
        };
        send('start');
    })()""")
    wait_value(lambda: dom("longClip.event"), "started", "ten-minute capture started")
    deadline = time.monotonic() + 630
    while time.monotonic() < deadline and dom("longClip.event") == "started":
        time.sleep(10)
    full = dom("longClip")
    assert full["chunks"] == 0, full
    assert full["event"] == "finished" and full["reason"] == "max", full
    assert 599000 <= full["durationMs"] <= 600000 and 128 < full["bytes"] < 3000000, full
    report["native_record_full_length"] = full
    report["native_record"] = clip
    save_report()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True)
    parser.add_argument("--baseline", help="independent PWA baseline 1x directory (docs/pwa-baseline/209/1x)")
    args = parser.parse_args()
    report["apk_sha256"] = hashlib.sha256(Path(args.apk).read_bytes()).hexdigest()
    OUT.mkdir(parents=True, exist_ok=True)
    report["fixture"] = json.loads(subprocess.run(["curl", "-sf", HOST + "/__fixture"], capture_output=True,
                                                  text=True, timeout=30).stdout or "{}")
    report["device"] = {"model": sh("getprop ro.product.model").strip(), "sdk": sh("getprop ro.build.version.sdk").strip(),
                        "density": sh("wm density").strip(), "size": sh("wm size").strip(),
                        "webview": sh("dumpsys webviewupdate | grep -m1 'Current WebView package'", check=False).strip()}
    save_report()

    prepare_phone()
    root_adb()
    adb("reverse", "tcp:8797", "tcp:8797")
    adb("install", "-r", args.apk, timeout=240)
    report["font_scale"] = sh("settings get system font_scale", check=False).strip()
    set_network(True)
    fit_viewport()
    # Run desktop Chromium while the calibrated APK is stopped. Each side then
    # captures its full sequence without leaving the tested screen idle mid-run.
    steps = [("today", None, ".mobile-nav"),
             ("notes", ".mobile-nav-item[data-nav=notes]", ".mobile-nav-item.active[data-nav=notes]"),
             ("todos-again", ".mobile-nav-item[data-nav=todos]", ".todo-page-tabs"),
             ("future", ".todo-page-tab[data-panel=future]", "#todo-future:not([hidden])"),
             ("notes-again", ".mobile-nav-item[data-nav=notes]", "[data-notes-action=new]"),
             ("editor", "[data-notes-action=new]", "#notes-active-entry textarea")]
    points = capture_pwa(tuple(report["display"]["viewport"]), steps)
    try:
        verify_microphone()
        verify_native_record()
    except Exception as error:
        # Keep the evidence, then continue so the draft scenarios below still run.
        (OUT / "microphone-logcat.txt").write_text(adb("logcat", "-d", "-t", "1500", check=False))
        try:
            report["microphone_failure"] = dom("""({
                trace: navigator.mediaDevices[Symbol.for('haoduoyu.android.voice')]?.trace,
                probe: window.audioProbe && {opens: audioProbe.opens, errors: audioProbe.errors,
                  tracks: audioProbe.streams.flatMap(s => s.getAudioTracks().map(t => t.readyState))},
                visibility: document.visibilityState, focus: document.hasFocus(),
                button: document.querySelector('#todo-form [data-action="voice-toggle"]')?.className,
                toasts: Array.from(document.querySelectorAll('#toasts > *'), n => n.textContent.trim())})""")
        except Exception as probe:
            report["microphone_failure"] = {"unreadable": str(probe)}
        fail(f"microphone: {error} {report['microphone_failure']}")
        sh(f"am force-stop {PKG}")
        launch("after microphone check", extra=EMULATOR_HOST)
    build_time = (Path(args.apk).parent / "build-time.txt").read_text().strip()
    assert re.fullmatch(r"\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}Z", build_time)
    dom("location.assign('/__app_info')")
    expected_info = {"atStart":True, "emptyTextQueue":True, "version":"5.4.0", "buildTime":build_time, "frozen":True, "protected":True}
    wait_value(lambda: dom("window.probeResult"), expected_info, "read-only app metadata in the first page script")
    report["app_metadata"] = expected_info
    save_report()
    # Remove the live microphone test task before installing the fresh-online fixture.
    # Android can otherwise finish removing that task after the new process starts.
    sh(f"am force-stop {PKG}")
    adb("uninstall", PKG)
    sh("am wait-for-broadcast-idle")
    adb("install", args.apk, timeout=240)
    sh(f"cmd locale set-app-locales {PKG} --locales zh-CN")
    report["app_locale"] = sh(f"cmd locale get-app-locales {PKG}").strip()
    launch("fresh install online", extra=EMULATOR_HOST)
    viewport = tuple(dom("[innerWidth,innerHeight,devicePixelRatio]"))
    report["viewport_css"] = list(viewport)
    assert viewport == TARGET and dom("navigator.language").startswith("zh"), (viewport,dom("navigator.language"))
    wait_for_worker()
    seeded = report["fixture"].get("todos", [])
    if seeded and not wait_for_labels([seeded[0]["text"]], 30):
        fail("今日首屏没有显示合成待办")
    time.sleep(2)
    box = webview_box()
    ui_nodes(save_as="apk-today-ui")
    wait_for_apk_records("today")
    screencap("today", box)

    top = box[1] if box else 0
    for name in ("notes", "todos-again", "future", "notes-again", "editor"):
        if name not in points:
            fail(f"APK {name}: no PWA control position to mirror")
            continue
        x, y = points[name]
        label = {"editor": "＋ 写一条", "notes-again": "碎碎念", "notes": "碎碎念", "todos-again": "每日待办", "future": "未来待办"}[name]
        how = tap_label(label, (x, y + top))
        report["notes"].append(f"{name}: tapped {label} via {how}")
        time.sleep(3)
        if name == "future":
            if keyboard_visible():
                fail("切换未来待办意外弹出软键盘")
            layout = dom(FUTURE_LAYOUT)
            report["apk_future_layout"] = layout
            if not layout or layout != report.get("pwa_future_layout"):
                fail(f"未来页签选中色或截止日期换行与同轮 PWA 不同：{layout}")
        if name == "editor":
            if not wait_for_labels(["未发送", "取消"], 8):
                fail("碎碎念没有打开可编辑的写入面板")
            # Compare before any further touch or Back action.
            screencap("editor-after-tap", box)
            report["editor_ime_after_tap"] = keyboard_visible()
            state = dom("""({height:innerHeight, focused:document.activeElement.matches('#notes-active-entry textarea')})""")
            report["apk_editor_after_tap"] = state
            if not report["editor_ime_after_tap"] or not state["focused"] or dom("getComputedStyle(document.querySelector('.mobile-nav')).display") != "none":
                fail(f"点写一条后编辑器焦点或视口不同：{state}")
            hide_keyboard()
            time.sleep(0.6)
        if name not in ("todos-again", "notes-again"):
            wait_for_apk_records(name)
            ui_nodes(save_as=f"apk-{name}-ui")
            screencap(name, box)
        if name == "editor":
            point = visible_box("#notes-active-entry textarea")
            if point:
                tap(point[0] * viewport[2], top + point[1] * viewport[2])
            deadline = time.monotonic() + 5
            while not keyboard_visible() and time.monotonic() < deadline:
                time.sleep(0.1)
            report["editor_ime_after_field_tap"] = keyboard_visible()
            screencap("editor-after-field-tap", box)
            if not keyboard_visible() or not dom("document.activeElement.matches('#notes-active-entry textarea')"):
                fail("主动点正文后未能打开输入法或编辑器失去焦点")
            hide_keyboard()

    # 3. Cold start without network after the first sync: records come from the phone.
    sh(f"am force-stop {PKG}")
    set_network(False)
    launch("offline, with records on the phone")
    time.sleep(3)
    assert wait_for_labels([seeded[0]["text"]])
    assert dom("navigator.serviceWorker.controller?.scriptURL") == HOST + "/sw.js"
    ui_nodes(save_as="apk-today-offline-ui")
    screencap("today-offline", box)
    set_network(True)
    sh(f"am force-stop {PKG}")
    for run in range(3):
        launch(f"cold start online #{run + 1}")
        sh(f"am force-stop {PKG}")

    for name, title in (("today", "今日 · 首屏（联网，合成记录）"), ("notes", "碎碎念（点底栏）"),
                        ("future", "未来待办（点「未来待办」标签）"), ("editor", "碎碎念写入面板")):
        compare(name, title)
    if args.baseline:
        base = Path(args.baseline)
        for name, file, title in (("today", "01-first-screen-today.png", "今日首屏：验收基准 PWA 1x 对 APK"),
                                  ("future", "05-future.png", "未来待办：验收基准 PWA 1x 对 APK"),
                                  ("notes", "08-notes.png", "碎碎念：验收基准 PWA 1x 对 APK"),
                                  ("editor", "09-notes-new-editor.png", "碎碎念写入面板：验收基准 PWA 1x 对 APK"),
                                  ("today-offline", "10-offline-cold-start.png", "断网冷启动：验收基准 PWA 1x 对 APK")):
            compare(name, title, left_path=base / file, out=f"compare-baseline-{name}",
                    left_label="baseline PWA 209 (1x)", scale=(360, 800))
    # Capture first, then submit using the unmodified website writer to the local Worker.
    launch("public workspace write")
    row_id = None
    if fill_web("#todo-text", "apk-contract-209"):
        hide_keyboard()
        tap_web("#todo-form button[type=submit]")
        time.sleep(3)
        row_id = dom("""Array.from(document.querySelectorAll('#todo-items li')).find(
            n => n.querySelector('.daily-todo-text')?.textContent === 'apk-contract-209'
        )?.querySelector('[data-todo-id]')?.dataset.todoId""")
        if row_id:
            tap_web(f'input[data-todo-id="{row_id}"]')
        else:
            fail("新增今日待办未出现在可勾选列表")
    tap_web(".todo-page-tab[data-panel=future]")
    if fill_web("#todo-future-text", "apk-future-209"):
        hide_keyboard()
        tap_web("#todo-future-form button[type=submit]")
        time.sleep(3)
    if tap_web(".mobile-nav-item[data-nav=notes]") and tap_web("[data-notes-action=new]"):
        if type_note("apk-note-write-209"):
            hide_keyboard()
            tap_web("#notes-active-entry [data-note-entry-action=save]")
            time.sleep(3)
            if dom("Boolean(document.querySelector('#notes-composer:not([hidden]) [data-notes-action=collapse]'))"):
                tap_web("#notes-composer [data-notes-action=collapse]")
            tap_web("[data-notes-action=new]")
        if type_note("apk-note-draft-209"):
            hide_keyboard()
            time.sleep(2)
            tap_web(".mobile-nav-item[data-nav=todos]")
            tap_web(".mobile-nav-item[data-nav=notes]")
            if not recover_note("apk-note-draft-209"):
                fail("碎碎念草稿未在切页后恢复")
            sh(f"am force-stop {PKG}")
            launch("note draft after process restart")
            tap_web(".mobile-nav-item[data-nav=notes]")
            if not recover_note("apk-note-draft-209"):
                fail("碎碎念草稿未在冷启动后恢复")
    for name, subtitle in [("review", "数据表现与爆款方法沉淀"), ("ideas", "碎碎念里的灵感，想好了就转成待办"),
                           ("ai-reports", "一页纸、待拍板、日报和周报")]:
        if tap_web(f".mobile-nav-item[data-nav={name}]") and not wait_for_labels([subtitle], 12):
            fail(f"底栏没有进入{name}")

    assert tap_web(".mobile-settings-trigger[data-nav=settings]")
    assert wait_for_labels(["皮肤"])
    report["skins"] = {}
    for skin in SKINS:
        value = json.dumps(skin)
        dom("(() => {const s=document.querySelector('#workbench-skin');s.value=" + value
            + ";s.dispatchEvent(new Event('change',{bubbles:true}));})()")
        time.sleep(0.7)
        assert dom("(document.documentElement.dataset.skin || 'default')") == skin
        report["skins"][skin] = dom(SKIN_COLORS)
        assert report["skins"][skin] == report["pwa_skins"][skin]
        screencap("skin-" + skin, box)
        compare("skin-" + skin, "网站皮肤 · " + skin)
    submit_reference_note()
    verify_first_offline_draft()
    verify_routed_draft(" 明天买牛奶 ", "买牛奶")
    future_ids = [verify_routed_draft(" 下周取快递 ", "取快递", future=True),
                  verify_routed_draft(" 下周取干洗 ", "取干洗", future=True, interrupt="rejected"),
                  verify_routed_draft(" 下周还图书 ", "还图书", future=True, interrupt="held"),
                  verify_routed_draft(" 下周修雨伞 ", "修雨伞", future=True, interrupt="committed")]
    calls = json.loads(subprocess.run(["curl", "-sf", HOST + "/__calls"], capture_output=True, text=True,
                                      timeout=30).stdout or "[]")
    report["fixture_calls"] = calls
    writes = [c for c in calls if c["agent"] == "apk" and c["method"] not in ("GET", "HEAD")]
    allowed = {
        *(("PATCH", "/api/v1/unscheduled-todos/" + row + "/period") for row in future_ids),
        ("POST", "/api/v1/speech/transcribe"), ("POST", "/api/v1/todo-carry"), ("POST", "/api/v1/todos"),
        ("POST", "/api/v1/unscheduled-todos"), ("POST", "/api/v1/todo-parse"),
    }
    for call in writes:
        method, path = call["method"], call["path"]
        note = method == "PUT" and re.fullmatch(r"/api/v1/note-entries/[0-9a-f-]{36}", path)
        check = method == "PATCH" and path == "/api/v1/todos/" + (row_id or "")
        suggest = method == "POST" and path == "/api/v1/note-suggest" and call.get("text") == "apk-note-write-209"
        if not ((method,path) in allowed or note or check or suggest) or not call["publicWrite"] or call["origin"] != HOST:
            fail(f"隔离夹具收到意外写入 {method} {path}")
    for value in ("apk-contract-209", "apk-future-209", "apk-note-write-209", "761209"):
        receipts = [c for c in writes if c.get("text") == value and c["path"] != "/api/v1/note-suggest"
                    and c["status"] in (200, 201)]
        if len(receipts) != 1:
            fail(f"公开工作区应只收到一次 {value} 的成功写入，实际 {len(receipts)} 次")
    if not row_id or not any(c["method"] == "PATCH" and c["path"].endswith("/" + row_id)
                             and c.get("completed") is True and c["status"] == 200 for c in writes):
        fail("夹具未收到新增待办的勾选")
    if any(c.get("text") in ("apk-note-draft-209", "first-note-209") for c in writes):
        fail("未提交的草稿被写入夹具")
    def note_contract(agent):
        return [(c["method"], re.sub(r"/[0-9a-f-]{36}$", "/{id}", c["path"]), c["status"],
                 c["fields"], c["origin"], c["publicWrite"])
                for c in calls if c["agent"] == agent and
                c.get("text") == ("apk" if agent == "apk" else "pwa") + "-note-write-209"]
    reference = note_contract("browser")
    if len(reference) != 2 or note_contract("apk") != reference:
        fail("主动发送的碎碎念请求、建议请求或回执与同版 PWA 不一致")
    rows = ["| 对照 | 左图 | APK | 日期框以外 | 系统日期框内 | 全图原始差异 |", "| --- | --- | --- | ---: | ---: | ---: |"]
    for name, page in report["pages"].items():
        date = page["system_date"]
        region = f"{date['changed_fraction']:.2%}" if date else "无"
        rows.append(f"| {page['title']} | {page['left']} | {page['apk']} | {page['outside_date_changed_pixels']:.2%} | "
                    f"{region} | {page['changed_pixels']:.2%} |")
    rows.append("\n日期框保留手机系统控件与语言。归档 Chromium 与中文 Android 的日期格式和图标不同。"
                "主对照只计算日期框以外的像素；橙色是日期区域内的差异，裁图区及原始计数见 report.json。")
    launches = ["| 场景 | TotalTime ms | 页面就绪 ms | 视口 |", "| --- | --- | --- | --- |"]
    for item in report["launches"]:
        launches.append(f"| {item['scenario']} | {item['total_time_ms']} | {item['page_ready_ms']} | {item['viewport']} |")
    (OUT / "summary.md").write_text("\n".join(["# PWA / APK 同尺寸同数据对照", "", *rows, "", *launches, "",
                                               *("- " + n for n in report["notes"]),
                                               *("- 失败：" + f for f in report["failures"])]) + "\n", encoding="utf-8")
    save_report()
    if report["failures"]:
        raise SystemExit("; ".join(report["failures"]))


if __name__ == "__main__":
    try:
        main()
    except Exception as error:
        fail(str(error))
        (OUT / "runner-exit-info.txt").write_text(sh("dumpsys activity exit-info " + PKG, check=False))
        (OUT / "runner-logcat.txt").write_text(adb("logcat", "-d", "-t", "800", check=False))
        ui_nodes(save_as="runner-last-screen")
        raise

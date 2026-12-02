#!/usr/bin/env python3
"""PWA and APK side by side: same viewport, same synthetic data, same front-end files.

The website's own Worker runs on the runner with synthetic records (pwa_fixture_server.mjs).
The APK under test is the CI-built preview, installed on an Android 14 emulator; it loads its
packaged front end and, on the emulator only, sends /api/ to that fixture over adb reverse.
The emulator display is set so the APK's WebView is exactly 360x800 CSS px at 3x, the size the
independent PWA baseline uses. The PWA side is the same production front-end build in Chromium as
an installed phone app (standalone, touch, Edge Android user agent) at that size. Pages are reached
by tapping the same controls on both sides. Nothing is sent to the production website.

Output (validation/pwa-parity): pwa-*.png, apk-*.png (WebView area), apk-*-full.png (whole
phone screen), compare-*.png (PWA | APK | difference), report.json and summary.md.
"""
import argparse
import hashlib
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from urllib.request import urlopen
from websocket import create_connection
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFont
from playwright.sync_api import sync_playwright

PKG = "xyz.haoduoyu.personal.pwashell"
ACT = PKG + "/xyz.haoduoyu.personal.pwa.PwaShellActivity"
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
        sh("cmd connectivity airplane-mode disable", check=False)
        sh("svc wifi enable", check=False)
        sh("svc data enable", check=False)
    else:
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
            if save_as:
                (OUT / f"{save_as}.xml").write_text(raw, encoding="utf-8")
            try:
                return list(ET.fromstring(raw).iter("node"))
            except ET.ParseError:
                pass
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


def launch(scenario, extra=None):
    adb("logcat", "-c", check=False)
    command = f"am start-activity -W -n {ACT} -a android.intent.action.MAIN -c android.intent.category.LAUNCHER"
    if extra:
        command += f" --es {EXTRA} {extra}"
    started = sh(command)
    total = re.search(r"TotalTime:\s*(\d+)", started)
    ready = None
    deadline = time.time() + 40
    while time.time() < deadline:
        lines = adb("logcat", "-d", "-s", "HaoduoyuPwa:I", check=False)
        ready = re.search(r"page ready (\d+)ms viewport (.+)", lines)
        if ready:
            break
        time.sleep(0.5)
    entry = {"scenario": scenario, "total_time_ms": int(total.group(1)) if total else None,
             "page_ready_ms": int(ready.group(1)) if ready else None,
             "viewport": ready.group(2).strip() if ready else None}
    report["launches"].append(entry)
    save_report()
    log(f"launch {scenario}: {entry}")
    if not ready or " today " not in ready.group(2):
        (OUT / "last-failed-launch.txt").write_text(started + "\n" + lines)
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
        bounds:Object.fromEntries(['#todo-date','#notes-date','.mobile-bar','.mobile-nav','h1','#todo-main','#todo-future',
          '#todo-future-items','.todo-future-due','#notes-composer','#notes-active-entry textarea']
          .map(s => [s,box(s)]))};
    })()""")
    (OUT / f"apk-{name}-layout.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2))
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
    result = web_command("Runtime.evaluate", {"expression": expression, "returnByValue": True})
    if result.get("exceptionDetails"):
        raise RuntimeError(result["exceptionDetails"].get("text", "WebView evaluation failed"))
    return result["result"].get("value")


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
    deadline = time.monotonic() + 10
    while not visible_box(selector) and time.monotonic() < deadline:
        time.sleep(0.25)
    point = visible_box(selector)
    if not point:
        fail(f"网页中找不到 {selector}")
        return False
    box = webview_box()
    if not box:
        fail("无法定位 Android WebView")
        return False
    ratio = dom("devicePixelRatio")
    tap(box[0] + point[0] * ratio, box[1] + point[1] * ratio)
    return True


def fill_web(selector, value):
    focused = "document.activeElement.matches(" + json.dumps(selector) + ")"
    if not dom(focused) and not tap_web(selector):
        return False
    deadline = time.monotonic() + 4
    while not dom(focused) and time.monotonic() < deadline:
        time.sleep(0.1)
    if not dom(focused):
        fail(f"点按 {selector} 后焦点错误")
        return False
    if dom("Boolean(document.activeElement.value)"):
        dom("document.activeElement.select()")
    web_command("Input.insertText", {"text": value})
    actual = dom("document.activeElement.value")
    if actual != value:
        fail(f"输入值不符 {selector}: {actual!r}")
        return False
    return True


def tap_node(node):
    left, top, right, bottom = bounds(node)
    tap((left + right) / 2, (top + bottom) / 2)


def tap_control(*, label=None, resource=None, widget=None):
    nodes = ui_nodes()
    node = next((n for n in nodes if
                 (resource is None or n.get("resource-id") == resource) and
                 (widget is None or n.get("class") == widget) and
                 (label is None or label in (n.get("text"), n.get("content-desc")))), None)
    if node is None:
        fail(f"未找到控件 {label or resource or widget}")
        return False
    tap_node(node)
    return True


def type_note(value):
    # Wait for the website's own autofocus and scroll after opening its composer.
    deadline = time.monotonic() + 4
    while not dom("document.activeElement.matches('#notes-active-entry textarea')") and time.monotonic() < deadline:
        time.sleep(0.1)
    return fill_web("#notes-active-entry textarea", value)


def recover_note(value):
    # After navigation or restart, a draft may be below the published cards and
    # outside Android's current accessibility viewport. Use its real edit button.
    deadline = time.monotonic() + 15
    while time.monotonic() < deadline:
        opened = dom("""(() => { const el = document.querySelector('#notes-active-entry textarea');
              return el?.getClientRects().length ? el.value : null; })()""")
        if opened == value:
            hide_keyboard()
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
    # This Activity uses adjustResize. On API 34 the IME service can still report
    # mIsInputViewShown=true after its window disappears; Back then leaves the app.
    return dom("innerHeight") < TARGET[1] - 100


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
    unit = max(12, size[0] // 30)
    head = unit * 4
    sheet = Image.new("RGB", (size[0] * 3 + unit * 4, size[1] + head), (245, 245, 245))
    draw = ImageDraw.Draw(sheet)
    labels = [f"{left_label} {size[0]}x{size[1]}", f"APK WebView {raw_right[0]}x{raw_right[1]}",
              f"diff {changed:.1%} (strong {strong:.1%})"]
    for i, (label, image) in enumerate(zip(labels, (left, right, overlay))):
        x = unit + i * (size[0] + unit)
        draw.text((x, unit // 2), label, fill=(30, 30, 30), font=font(unit))
        sheet.paste(image, (x, head))
    draw.text((unit, unit * 2), title, fill=(90, 90, 90), font=font(unit))
    sheet.save(OUT / f"{out}.png", optimize=True)
    report["pages"][out] = {"title": title, "left": Path(left_path).name, "apk": Path(right_path).name,
                            "compared_at": list(size), "apk_size": list(raw_right), "changed_pixels": round(changed, 4),
                            "strongly_changed_pixels": round(strong, 4)}
    save_report()
    log(f"{out}: changed {changed:.2%}, strong {strong:.2%}")


def capture_pwa(viewport, steps):
    """Production front end in Chromium at the APK's own viewport; returns tap points in device pixels."""
    width, height, ratio = viewport
    points = {}
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(args=["--lang=zh-CN"])
        report["pwa_browser"] = "Chromium " + browser.version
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
        page = context.new_page()
        context.new_cdp_session(page).send("Emulation.setEmulatedMedia", {
            "features": [{"name": "display-mode", "value": "standalone"}]
        })
        probe = Path("native-app/android/app/src/main/assets/pwa-ready.js").read_text()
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
            page.screenshot(path=str(OUT / f"pwa-{name}.png"))
            layout = page.evaluate("""() => ({scrollY, height:innerHeight, editorFocus:document.activeElement.matches('#notes-active-entry textarea'), bounds:Object.fromEntries(
                ['#todo-date','#notes-date','.mobile-bar','.mobile-nav','h1','#todo-main','#todo-future','.todo-future-due','#notes-composer','#notes-active-entry textarea']
                .map(s => {const n=document.querySelector(s); return [s,n ? n.getBoundingClientRect().toJSON() : null]}))})""")
            (OUT / f"pwa-{name}-layout.json").write_text(json.dumps(layout, indent=2))
            log(f"PWA {name} captured")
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


def offline_composer_check(panel):
    selector = "#todo-text" if panel == "today" else "#todo-future-text"
    value = f"audit-offline-{panel}-280"
    observations = report.setdefault("offline_composer_checks", {}).setdefault(panel, {})
    sh(f"pm clear {PKG}")
    set_network(False)
    for stage in ("typed", "offline_restart", "first_online"):
        if stage != "typed":
            sh(f"am force-stop {PKG}")
        if stage == "first_online":
            set_network(True)
        launch(panel + " " + stage, extra=EMULATOR_HOST)
        if stage == "first_online" and not wait_for_labels([report["fixture"]["todos"][0]["text"]]):
            fail(panel + ": 首次联网未显示已验证工作区的合成记录")
        if panel == "future":
            tap_web('.todo-page-tab[data-panel="future"]')
        if stage == "typed":
            fill_web(selector, value)
        actual = dom("document.querySelector(" + json.dumps(selector) + ")?.value")
        observations[stage] = actual
        if actual != value:
            fail(f"{panel}: {stage} 输入框读回 {actual!r}")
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

    # WebView uses Chromium's process locale for native date widgets. Configure the test
    # phone itself, including the zygote inherited by the WebView renderer.
    adb("root")
    adb("wait-for-device")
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
    adb("reverse", "tcp:8797", "tcp:8797")
    adb("install", "-r", args.apk, timeout=240)
    report["font_scale"] = sh("settings get system font_scale", check=False).strip()
    set_network(False)
    fit_viewport()
    offline_composer_check("today")
    sh(f"pm clear {PKG}")
    sh(f"cmd locale set-app-locales {PKG} --locales zh-CN")
    report["app_locale"] = sh(f"cmd locale get-app-locales {PKG}").strip()
    set_network(False)
    launch("fresh install, offline", extra=EMULATOR_HOST)
    time.sleep(3)
    box = webview_box()
    report["apk_webview_bounds"] = box
    ui_nodes(save_as="apk-fresh-offline-ui")
    screencap("fresh-offline", box)
    # 2. Online: the page reads the synthetic records once and keeps them on the phone.
    set_network(True)
    sh(f"am force-stop {PKG}")
    entry = launch("online, after first install")
    viewport = parse_viewport(entry["viewport"]) or TARGET
    report["viewport_css"] = list(viewport)
    if " zh" not in (entry["viewport"] or ""):
        fail("APK WebView 未使用中文")
    if viewport != TARGET:
        fail(f"APK viewport {viewport} is not {TARGET}")
    seeded = report["fixture"].get("todos", [])
    if seeded and not wait_for_labels([seeded[0]["text"]], 30):
        fail("今日首屏没有显示合成待办")
    time.sleep(2)
    box = webview_box() or box
    ui_nodes(save_as="apk-today-ui")
    screencap("today", box)

    steps = [("today", None, ".mobile-nav"),
             ("notes", ".mobile-nav-item[data-nav=notes]", ".mobile-nav-item.active[data-nav=notes]"),
             ("todos-again", ".mobile-nav-item[data-nav=todos]", ".todo-page-tabs"),
             ("future", ".todo-page-tab[data-panel=future]", "#todo-future:not([hidden])"),
             ("notes-again", ".mobile-nav-item[data-nav=notes]", "[data-notes-action=new]"),
             ("editor", "[data-notes-action=new]", "#notes-active-entry textarea")]
    points = capture_pwa(viewport, steps)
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
        if name in ("editor", "future"):
            report.setdefault("keyboard_after_tap", {})[name] = keyboard_visible()
        if name == "future":
            screencap("future-after-tap", box)
        if name == "future" and keyboard_visible():
            fail("切换未来待办意外弹出软键盘")
            hide_keyboard()
        if name == "editor":
            if not wait_for_labels(["未发送", "取消"], 8):
                fail("碎碎念没有打开可编辑的写入面板")
            # Keep the immediate interaction as well as the stable, IME-free comparison.
            screencap("editor-after-tap", box)
            report["editor_ime_after_tap"] = keyboard_visible()
            hide_keyboard()
        if name not in ("todos-again", "notes-again"):
            ui_nodes(save_as=f"apk-{name}-ui")
            screencap(name, box)

    report["editor_open_state"] = dom("({height:innerHeight, focus:document.activeElement.matches('#notes-active-entry textarea')})")
    pwa_editor = json.loads((OUT / "pwa-editor-layout.json").read_text())
    if report.get("editor_ime_after_tap") or report["editor_open_state"] != {"height": 800, "focus": True} or not pwa_editor["editorFocus"] or pwa_editor["height"] != 800:
        fail("点写一条后两端焦点或可见高度不符合预期")
    tap_web("#notes-active-entry textarea")
    time.sleep(1)
    report["editor_field_tap_state"] = dom("({height:innerHeight, focus:document.activeElement.matches('#notes-active-entry textarea')})")
    screencap("editor-after-field-tap", box)
    if not keyboard_visible() or not report["editor_field_tap_state"]["focus"]:
        fail("正文点按后的输入法或焦点异常")
    hide_keyboard()

    # The stable four-page evidence is already saved. Use the open editor itself
    # to verify the Send button, independently of restoring a later draft.
    if fill_web("#notes-active-entry textarea", "audit-explicit-note"):
        hide_keyboard()
        before_send = json.loads(subprocess.check_output(["curl", "-fsS", HOST + "/__calls"]))
        if any(c["agent"] == "apk" and c["method"] == "PUT" and "/note-entries/" in c["path"] for c in before_send):
            fail("主动发送前出现碎碎念写入")
        tap_web('#notes-active-entry [data-note-entry-action="save"]')
        time.sleep(4)
        report["note_after_submit"] = dom("document.querySelector('#main')?.innerText?.slice(-1300)")
        save_report()

    # 3. Cold start without network after the first sync: records come from the phone.
    sh(f"am force-stop {PKG}")
    set_network(False)
    launch("offline, with records on the phone")
    time.sleep(3)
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
    if fill_web("#todo-text", "apk-contract-209"):
        hide_keyboard()
        tap_web("#todo-form button[type=submit]")
        time.sleep(3)
    tap_web('.todo-page-tab[data-panel="future"]')
    if fill_web("#todo-future-text", "apk-future-209"):
        hide_keyboard()
        tap_web("#todo-future-form button[type=submit]")
        time.sleep(3)
    if tap_web('.mobile-nav-item[data-nav="notes"]') and (visible_box("#notes-active-entry textarea") or tap_web('[data-notes-action="new"]')):
        if type_note("apk-note-draft-209"):
            hide_keyboard()
            time.sleep(2)
            tap_web('.mobile-nav-item[data-nav="todos"]')
            tap_web('.mobile-nav-item[data-nav="notes"]')
            if not recover_note("apk-note-draft-209"):
                fail("碎碎念草稿未在切页后恢复")
            sh(f"am force-stop {PKG}")
            launch("note draft after process restart")
            tap_web('.mobile-nav-item[data-nav="notes"]')
            if not recover_note("apk-note-draft-209"):
                fail("碎碎念草稿未在冷启动后恢复")
    for name, subtitle in [("内容复盘", "数据表现与爆款方法沉淀"),
                           ("想法池", "碎碎念里的灵感，想好了就转成待办"),
                           ("AI 日报", "一页纸、待拍板、日报和周报")]:
        if tap_control(label=name) and not wait_for_labels([subtitle], 12):
            fail(f"底栏没有进入{name}")

    # Start with an empty emulator profile to prove a pre-workspace note survives
    # both process death and its first verified connection, without sending the note.
    sh(f"am force-stop {PKG}")
    sh(f"pm clear {PKG}")
    set_network(False)
    launch("first offline note", extra=EMULATOR_HOST)
    if tap_web('.mobile-nav-item[data-nav="notes"]') and tap_web('[data-notes-action="new"]') and type_note("first-note-209"):
        hide_keyboard()
        time.sleep(2)
        sh(f"am force-stop {PKG}")
        launch("first offline note restored")
        tap_web('.mobile-nav-item[data-nav="notes"]')
        if not recover_note("first-note-209"):
            fail("首装碎碎念草稿未在断网冷启动后恢复")
        sh(f"am force-stop {PKG}")
        set_network(True)
        launch("first verified note workspace")
        tap_web('.mobile-nav-item[data-nav="notes"]')
        if not recover_note("first-note-209"):
            fail("首次联网后未找到原碎碎念草稿")
    # This case also clears the app profile. Keep its network transitions
    # independent from the screenshot and note scenarios.
    offline_composer_check("future")
    calls = json.loads(subprocess.run(["curl", "-sf", HOST + "/__calls"], capture_output=True, text=True,
                                      timeout=30).stdout or "[]")
    report["fixture_calls"] = calls
    writes = [c for c in calls if c["agent"] == "apk" and c["method"] not in ("GET", "HEAD")]
    note_receipts = [c for c in writes if c["method"] == "PUT" and "/note-entries/" in c["path"]]
    if len(note_receipts) != 1 or not all(c.get("text") == "audit-explicit-note" and
            c["status"] in (200, 201, 204) and c["publicWrite"] and c["origin"] == HOST for c in note_receipts):
        fail("主动发送的碎碎念没有恰好一条成功的合成接口回执")
    suggestions = [c for c in writes if c["path"] == "/api/v1/note-suggest"]
    if any(c["method"] != "POST" or c.get("text") != "audit-explicit-note" or
           c["origin"] != HOST or not c["publicWrite"] for c in suggestions):
        fail("碎碎念建议请求的内容或来源不符合主动发送操作")
    report["note_suggestion_statuses"] = [c["status"] for c in suggestions]
    writes = [c for c in writes if c not in note_receipts and c not in suggestions]
    if not writes or any(c["path"] not in ("/api/v1/todo-carry", "/api/v1/todos", "/api/v1/unscheduled-todos", "/api/v1/todo-parse") or
                         c["method"] != "POST" or not c["publicWrite"] or c["origin"] != HOST for c in writes):
        fail("隔离夹具收到的 APK 写入不符合本轮待办操作合同")
    for path, value in [("/api/v1/todos", "apk-contract-209"), ("/api/v1/unscheduled-todos", "apk-future-209")]:
        receipts = [c for c in writes if c["path"] == path and c.get("text") == value and c["status"] in (200, 201)]
        if len(receipts) != 1:
            fail(f"公开工作区应只收到一次 {value} 的成功写入，实际 {len(receipts)} 次")
    rows = ["| 对照 | 左图 | APK | 差异像素 |", "| --- | --- | --- | --- |"]
    for name, page in report["pages"].items():
        rows.append(f"| {page['title']} | {page['left']} | {page['apk']} | {page['changed_pixels']:.1%} |")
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
    except Exception:
        OUT.mkdir(parents=True, exist_ok=True)
        (OUT / "device-crash.log").write_text(adb("logcat", "-d", "-b", "crash", check=False))
        (OUT / "device-exit-info.txt").write_text(sh(f"dumpsys activity exit-info {PKG}", check=False))
        raise

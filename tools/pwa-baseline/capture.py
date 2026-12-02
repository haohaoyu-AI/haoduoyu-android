"""Render the deployed PWA as an installed phone app (standalone, touch) on synthetic loopback data only.

Usage: python capture.py <website checkout> <output dir> <dataset.json>
Writes <out>/{1x,3x}/*.png, <out>/layout/*.json, <out>/interaction.json and <out>/manifest.json.
Every request outside the loopback fixture is aborted and listed; production is never contacted here.
"""
import json
import os
import subprocess
import sys
import time
import traceback
import urllib.request
from pathlib import Path

from playwright.sync_api import sync_playwright, expect

web, out, dataset_path = Path(sys.argv[1]).resolve(), Path(sys.argv[2]).resolve(), Path(sys.argv[3]).resolve()
dataset = json.loads(dataset_path.read_text(encoding="utf-8"))
out.mkdir(parents=True, exist_ok=True)
expect.set_options(timeout=20000)

WIDTH, HEIGHT = 360, 800
EDGE_ANDROID_UA = ("Mozilla/5.0 (Linux; Android 14; K) AppleWebKit/537.36 (KHTML, like Gecko) "
                   "Chrome/141.0.0.0 Mobile Safari/537.36 EdgA/141.0.0.0")
# An installed PWA answers (display-mode: standalone); the web app reads it through matchMedia.
STANDALONE = """(() => {
  const native = window.matchMedia.bind(window);
  window.matchMedia = query => /display-mode:\\s*standalone/.test(query) ? native('(min-width: 0px)') : native(query);
})();"""
# Records when each synthetic text first enters the document (performance.now(), from navigation start).
SEEN = """(() => {
  const want = %s; window.__seen = {};
  const check = () => { const text = document.body ? document.body.textContent : '';
    for (const value of want) if (!(value in window.__seen) && text.includes(value)) window.__seen[value] = performance.now(); };
  new MutationObserver(check).observe(document, {subtree: true, childList: true, characterData: true});
})();""" % json.dumps([dataset["todos_today"][0]["text"], dataset["future"][0]["text"], dataset["notes_today"][0]["text"]],
                      ensure_ascii=False)
LAYOUT = """() => {
  const rows = [], vw = innerWidth, vh = innerHeight;
  for (const el of document.querySelectorAll('body *')) {
    const r = el.getBoundingClientRect();
    if (!r.width || !r.height || r.bottom <= 0 || r.top >= vh || r.right <= 0 || r.left >= vw) continue;
    const s = getComputedStyle(el);
    if (s.visibility === 'hidden' || s.display === 'none' || Number(s.opacity) === 0) continue;
    const own = [...el.childNodes].filter(n => n.nodeType === 3).map(n => n.textContent.trim()).join(' ').trim();
    const interactive = el.matches('button,a[href],input,textarea,select,summary,[role=button],[role=tab],[role=checkbox]');
    const fixed = s.position === 'fixed' || s.position === 'sticky';
    if (!own && !interactive && !fixed) continue;
    rows.push({tag: el.tagName.toLowerCase(), id: el.id || undefined,
      cls: typeof el.className === 'string' && el.className ? el.className.slice(0, 80) : undefined,
      text: own.slice(0, 60) || undefined, label: el.getAttribute('aria-label') || undefined,
      action: el.dataset.action || el.dataset.notesAction || el.dataset.noteEntryAction || undefined,
      x: Math.round(r.left), y: Math.round(r.top), w: Math.round(r.width), h: Math.round(r.height),
      font: s.fontSize + '/' + s.lineHeight + ' ' + s.fontWeight, color: s.color,
      bg: s.backgroundColor !== 'rgba(0, 0, 0, 0)' ? s.backgroundColor : undefined,
      radius: s.borderRadius !== '0px' ? s.borderRadius : undefined, position: fixed ? s.position : undefined});
  }
  return {viewport: [vw, vh], scrollY: Math.round(scrollY), elements: rows};
}"""

server_log = open(out / "server.log", "w", encoding="utf-8")
server = subprocess.Popen(["node", "tests/pwa-baseline-server.mjs"], cwd=web, stdout=subprocess.PIPE, stderr=server_log,
                          text=True, env={**os.environ, "BASELINE_DATASET": str(dataset_path)})
external, page_errors, manifest, interaction = [], [], {}, {}


def get_json(path):
    with urllib.request.urlopen(origin + path, timeout=10) as response:
        return json.loads(response.read().decode("utf-8"))


def new_context(browser, dpr):
    ctx = browser.new_context(viewport={"width": WIDTH, "height": HEIGHT}, device_scale_factor=dpr, is_mobile=True,
                              has_touch=True, locale="zh-CN", timezone_id="Asia/Shanghai", color_scheme="light",
                              user_agent=EDGE_ANDROID_UA, service_workers="allow")
    ctx.add_init_script(STANDALONE)
    ctx.add_init_script(SEEN)

    def guard(route):
        if route.request.url.startswith(origin + "/"):
            return route.continue_()
        external.append(route.request.url)
        return route.abort()

    ctx.route("**/*", guard)
    return ctx


def open_page(ctx):
    page = ctx.new_page()
    page.on("pageerror", lambda error: page_errors.append(str(error)))
    try:  # Also switch CSS @media (display-mode: standalone) where this Chromium supports it.
        ctx.new_cdp_session(page).send("Emulation.setEmulatedMedia",
                                       {"features": [{"name": "display-mode", "value": "standalone"}]})
        manifest["css_display_mode_emulated"] = True
    except Exception as error:  # noqa: BLE001
        manifest["css_display_mode_emulated"] = "unsupported: " + str(error)[:120]
    return page


def settle(page, ms=700):
    page.wait_for_timeout(ms)
    page.evaluate("document.fonts.ready.then(() => true)")


def shot(page, dpr, name, full=False):
    folder = out / (str(dpr) + "x")
    folder.mkdir(exist_ok=True)
    page.screenshot(path=str(folder / (name + (".full" if full else "") + ".png")), full_page=full)
    if dpr == 1 and not full:
        (out / "layout").mkdir(exist_ok=True)
        (out / "layout" / (name + ".json")).write_text(json.dumps(page.evaluate(LAYOUT), ensure_ascii=False, indent=1),
                                                       encoding="utf-8")


def nav(page, words):
    items = page.locator(".mobile-nav .mobile-nav-item")
    for i in range(items.count()):
        if words in items.nth(i).inner_text():
            return items.nth(i)
    raise AssertionError("No bottom navigation item containing " + words)


def step(name, action, results):
    try:
        results[name] = action()
    except Exception:  # noqa: BLE001
        results[name] = {"error": traceback.format_exc(limit=3)[-1500:]}


TODAY, FUTURE, NOTE = dataset["todos_today"][0]["text"], dataset["future"][0]["text"], dataset["notes_today"][0]["text"]
START = "/?page=todos"


def screens(browser, dpr):
    done = {}
    ctx = new_context(browser, dpr)
    page = open_page(ctx)
    page.goto(origin + START)
    expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
    settle(page, 1200)
    manifest["matchMedia_standalone"] = page.evaluate("matchMedia('(display-mode: standalone)').matches")
    manifest["css_standalone_rule_applied"] = page.evaluate("getComputedStyle(document.documentElement).touchAction")
    manifest["pointer_coarse"] = page.evaluate("matchMedia('(pointer: coarse)').matches")
    shot(page, dpr, "01-first-screen-today")
    shot(page, dpr, "01-first-screen-today", full=True)

    def top_menu():
        trigger = page.locator(".mobile-settings-trigger").first
        trigger.tap()
        settle(page)
        shot(page, dpr, "02-top-menu")
        page.goto(origin + START)
        expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
        return "ok"

    step("top_menu", top_menu, done)

    def bottom_nav():
        items = page.locator(".mobile-nav .mobile-nav-item")
        labels = [items.nth(i).inner_text().strip().replace("\n", " ") for i in range(items.count())]
        for i, label in enumerate(labels):
            items.nth(i).tap()
            settle(page, 1500)
            shot(page, dpr, "03-nav-%d-%s" % (i + 1, label.replace(" ", "")))
        return labels

    step("bottom_nav", bottom_nav, done)

    def today_menu():
        page.goto(origin + START)
        expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
        settle(page)
        page.locator("#todo-items [data-action=todo-menu]").first.tap()
        settle(page)
        shot(page, dpr, "04-today-row-menu")
        return "ok"

    step("today_menu", today_menu, done)

    def future():
        page.goto(origin + START + "&todo_panel=future")
        expect(page.locator("#todo-future-items")).to_contain_text(FUTURE)
        settle(page, 1000)
        shot(page, dpr, "05-future")
        shot(page, dpr, "05-future", full=True)
        page.locator("#todo-future-items [data-action=todo-future-menu]").first.tap()
        settle(page)
        shot(page, dpr, "06-future-row-menu")
        page.goto(origin + START + "&todo_panel=future")
        expect(page.locator("#todo-future-items")).to_contain_text(FUTURE)
        settle(page)
        period = page.locator("#todo-future-items [data-action=todo-future-period]")
        if period.count():
            period.first.tap()
            settle(page)
            shot(page, dpr, "07-future-period")
        return {"row_period_controls": period.count()}

    step("future", future, done)

    def notes():
        page.goto(origin + "/?page=notes")
        expect(page.get_by_text(NOTE).first).to_be_visible()
        settle(page, 1000)
        shot(page, dpr, "08-notes")
        shot(page, dpr, "08-notes", full=True)
        page.locator("[data-notes-action=new]").first.tap()
        settle(page)
        shot(page, dpr, "09-notes-new-editor")
        return "ok"

    step("notes", notes, done)
    ctx.close()
    return done


def visible_text(page, selector):
    return page.evaluate("s => { const n = document.querySelector(s); return n ? n.innerText : null; }", selector)


def interactions(browser):
    r = interaction
    ctx = new_context(browser, 1)
    page = open_page(ctx)
    page.goto(origin + START)
    expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
    page.evaluate("navigator.serviceWorker && navigator.serviceWorker.ready.then(() => true)")
    if not page.evaluate("Boolean(navigator.serviceWorker && navigator.serviceWorker.controller)"):
        page.reload()
        expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
    page.wait_for_timeout(2500)
    r["service_worker_controls_page"] = page.evaluate("Boolean(navigator.serviceWorker && navigator.serviceWorker.controller)")

    def cold_start(offline):
        def run():
            for old in list(ctx.pages):
                old.close()
            ctx.set_offline(offline)
            fresh = open_page(ctx)
            started = time.monotonic()
            fresh.goto(origin + START, wait_until="commit")
            expect(fresh.get_by_text(TODAY, exact=True).first).to_be_visible(timeout=20000)
            wall = round((time.monotonic() - started) * 1000)
            seen = fresh.evaluate("window.__seen || {}")
            paint = fresh.evaluate("(performance.getEntriesByName('first-contentful-paint')[0] || {}).startTime || null")
            settle(fresh, 800)
            name = "10-offline-cold-start" if offline else "10-online-cold-start"
            shot(fresh, 1, name)
            return {"today_text_in_document_ms": round(seen.get(TODAY, -1)), "first_contentful_paint_ms": paint and round(paint),
                    "wall_clock_until_visible_ms": wall, "screenshot": "1x/" + name + ".png"}
        return run

    step("online_cold_start", cold_start(False), r)
    step("offline_cold_start", cold_start(True), r)
    page = ctx.pages[-1] if ctx.pages else open_page(ctx)

    def offline_add_then_sync():
        text = dataset["interaction"]["offline_todo"]
        ctx.set_offline(True)
        field = page.locator("#todo-text")
        field.fill(text)
        started = time.monotonic()
        field.press("Enter")
        expect(page.locator("#todo-items")).to_contain_text(text, timeout=10000)
        local_ms = round((time.monotonic() - started) * 1000)
        settle(page)
        shot(page, 1, "11-offline-added")
        row = page.locator("#todo-items li", has_text=text).first.inner_text()
        before = [c for c in get_json("/__baseline/calls") if c.get("text") == text]
        ctx.set_offline(False)
        back, back_ms = time.monotonic(), time.time() * 1000

        def arrived():
            return any(c.get("text") == text and c["method"] in ("POST", "PUT") and c.get("status") in (200, 201)
                       for c in get_json("/__baseline/calls"))

        synced_ms, focus_ms = None, None
        while time.monotonic() - back < 90 and synced_ms is None:
            if arrived():
                synced_ms = round((time.monotonic() - back) * 1000)
            time.sleep(0.25)
        if synced_ms is None:  # Same as switching back to the app: a focus event.
            page.evaluate("window.dispatchEvent(new Event('focus'))")
            focused = time.monotonic()
            while time.monotonic() - focused < 30 and focus_ms is None:
                if arrived():
                    focus_ms = round((time.monotonic() - focused) * 1000)
                time.sleep(0.25)
        after = [{"method": c["method"], "path": c["path"], "status": c.get("status"), "text": c.get("text"),
                  "after_reconnect_ms": round(c["at"] - back_ms)} for c in get_json("/__baseline/calls") if c["at"] >= back_ms]
        settle(page, 1500)
        shot(page, 1, "12-after-sync")
        return {"local_row_visible_ms": local_ms, "row_text_offline": row, "server_writes_while_offline": len(before),
                "server_write_after_reconnect_ms": synced_ms, "waited_without_action_s": 90,
                "server_write_after_focus_event_ms": focus_ms, "requests_after_reconnect": after[:40],
                "row_text_after_sync": page.locator("#todo-items li", has_text=text).first.inner_text()}

    step("offline_add_then_background_sync", offline_add_then_sync, r)

    def tap_feedback():
        ctx.set_offline(False)
        page.goto(origin + START)
        expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
        settle(page, 1000)
        page.evaluate("""() => { window.__tap = {};
          addEventListener('pointerdown', () => { window.__tap = {down: performance.now()}; }, true);
          new MutationObserver(list => { const t = window.__tap; if (!t.down) return;
            for (const m of list) { if (m.type === 'attributes' && m.attributeName === 'data-touch-pressed' && !t.pressed) t.pressed = performance.now();
              if (!t.first) t.first = performance.now(); } })
            .observe(document.documentElement, {subtree: true, childList: true, attributes: true, characterData: true}); }""")
        results = {}
        check = page.locator("#todo-items .daily-todo-check").first
        check.tap()
        page.wait_for_timeout(600)
        t = page.evaluate("window.__tap")
        results["todo_check"] = {"pressed_state_ms": t.get("pressed") and round(t["pressed"] - t["down"], 1),
                                 "first_dom_change_ms": t.get("first") and round(t["first"] - t["down"], 1)}
        check.tap()  # put it back
        page.wait_for_timeout(600)
        target = nav(page, "碎碎念")
        started = time.monotonic()
        target.tap()
        expect(page.locator("[data-notes-action=new]").first).to_be_visible()
        t = page.evaluate("window.__tap || {}")
        results["bottom_nav_to_notes"] = {"pressed_state_ms": t.get("pressed") and round(t["pressed"] - t["down"], 1),
                                          "first_dom_change_ms": t.get("first") and round(t["first"] - t["down"], 1),
                                          "notes_page_visible_wall_ms": round((time.monotonic() - started) * 1000),
                                          "same_document": bool(t.get("down"))}
        return results

    step("tap_feedback", tap_feedback, r)

    def return_position():
        ctx.set_offline(False)
        get_json("/__baseline/seed-extra?count=%d" % dataset["interaction"]["extra_today_for_scroll"])
        page.goto(origin + START)
        expect(page.get_by_text("用于滚动的合成待办 1", exact=True).first).to_be_attached()
        settle(page, 1000)
        page.evaluate("window.scrollTo(0, 400)")
        settle(page, 300)
        before = page.evaluate("Math.round(scrollY)")
        nav(page, "碎碎念").tap()
        expect(page.locator("[data-notes-action=new]").first).to_be_visible()
        settle(page, 500)
        nav(page, "待办").tap()
        expect(page.get_by_text(TODAY, exact=True).first).to_be_attached()
        settle(page, 800)
        via_nav = page.evaluate("Math.round(scrollY)")
        shot(page, 1, "13-return-via-bottom-nav")
        page.evaluate("window.scrollTo(0, 400)")
        settle(page, 300)
        nav(page, "碎碎念").tap()
        expect(page.locator("[data-notes-action=new]").first).to_be_visible()
        settle(page, 500)
        page.go_back()
        expect(page.get_by_text(TODAY, exact=True).first).to_be_attached()
        settle(page, 800)
        via_back = page.evaluate("Math.round(scrollY)")
        page.goto(origin + START)
        expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
        page.locator("[data-action=todo-panel][data-panel=future]").first.tap()
        expect(page.locator("#todo-future")).to_be_visible()
        nav(page, "碎碎念").tap()
        expect(page.locator("[data-notes-action=new]").first).to_be_visible()
        nav(page, "待办").tap()
        page.wait_for_timeout(1200)
        future_kept = page.locator("#todo-future").is_visible()
        return {"scrolled_to": before, "after_bottom_nav_return": via_nav, "after_back_gesture": via_back,
                "future_panel_kept_after_switching": future_kept}

    step("switch_and_return_position", return_position, r)

    def drafts():
        ctx.set_offline(False)
        results = {}
        todo, note = dataset["interaction"]["todo_draft"], dataset["interaction"]["note_draft"]
        page.goto(origin + START)
        expect(page.get_by_text(TODAY, exact=True).first).to_be_visible()
        page.locator("[data-action=todo-panel][data-panel='']").first.tap() if page.locator(
            "[data-action=todo-panel][data-panel='']").count() else None
        page.locator("#todo-text").fill(todo)
        page.wait_for_timeout(800)
        nav(page, "碎碎念").tap()
        expect(page.locator("[data-notes-action=new]").first).to_be_visible()
        nav(page, "待办").tap()
        expect(page.locator("#todo-text")).to_be_visible()
        results["todo_draft_after_switch"] = page.locator("#todo-text").input_value() == todo
        page.reload()
        expect(page.locator("#todo-text")).to_be_visible()
        page.wait_for_timeout(800)
        results["todo_draft_after_reload"] = page.locator("#todo-text").input_value() == todo
        page.goto(origin + "/?page=notes")
        page.locator("[data-notes-action=new]").first.tap()
        editor = page.locator("#notes-active-entry textarea")
        editor.fill(note)
        page.wait_for_timeout(1200)
        nav(page, "待办").tap()
        expect(page.locator("#todo-text")).to_be_visible()
        nav(page, "碎碎念").tap()
        page.wait_for_timeout(1200)
        results["note_draft_after_switch"] = note in (page.evaluate("document.body.innerText") or "") or any(
            page.locator("textarea").nth(i).input_value() == note for i in range(page.locator("textarea").count()))
        shot(page, 1, "14-note-draft-after-switch")
        page.reload()
        page.wait_for_timeout(1500)
        results["note_draft_after_reload"] = note in (page.evaluate("document.body.innerText") or "") or any(
            page.locator("textarea").nth(i).input_value() == note for i in range(page.locator("textarea").count()))
        return results

    step("drafts", drafts, r)
    ctx.close()


try:
    origin = server.stdout.readline().strip()
    assert origin.startswith("http://127.0.0.1:"), "Synthetic fixture did not start; see server.log"
    info = get_json("/__baseline/info")
    manifest.update({"synthetic": True, "day": info["day"], "local_shell_version": info["shellVersion"],
                     "committed_shell_version": info["committedVersion"], "adjusted_times": info["adjusted"],
                     "viewport_css_px": [WIDTH, HEIGHT], "device_scale_factors": [1, 3], "user_agent": EDGE_ANDROID_UA,
                     "color_scheme": "light", "locale": "zh-CN", "timezone": "Asia/Shanghai",
                     "website_ref": os.environ.get("WEB_REF", ""), "seeded": info["seeded"]})
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(headless=True, args=["--lang=zh-CN"])
        manifest["browser"] = "Chromium " + browser.version
        for dpr in (1, 3):
            manifest["screens_%dx" % dpr] = screens(browser, dpr)
        interactions(browser)
        browser.close()
finally:
    try:
        (out / "calls.json").write_text(json.dumps(get_json("/__baseline/calls"), ensure_ascii=False, indent=1), encoding="utf-8")
    except Exception:  # noqa: BLE001
        pass
    manifest["external_requests_blocked"] = external
    manifest["page_errors"] = page_errors
    (out / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8")
    (out / "interaction.json").write_text(json.dumps(interaction, ensure_ascii=False, indent=1), encoding="utf-8")
    server.terminate()
    try:
        server.wait(timeout=10)
    except subprocess.TimeoutExpired:
        server.kill()
print(json.dumps({"manifest": manifest, "interaction": interaction}, ensure_ascii=False, indent=1)[:6000])

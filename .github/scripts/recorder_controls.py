"""Exercise the signed recorder and settings assets with touch input and a synthetic bridge in Chromium."""
import sys
from zipfile import ZipFile

from playwright.sync_api import sync_playwright


def prepare(page, script):
    page.route("**/*", lambda route: route.fulfill(content_type="text/html", body="""
      <meta name="viewport" content="width=device-width,initial-scale=1">
      <style>button {min-width:64px; min-height:44px; touch-action:manipulation}</style>
      <button class="nav-record"><span class="nav-label"></span></button>"""))
    page.goto("https://fixture.invalid/")
    page.evaluate("""() => {
      localStorage.setItem('haoduoyu.session.v1', JSON.stringify({me:{login:true, recordingScope:'test'}}));
      window.connected = true;
      window.calls = [];
      window.levels = [];
      window.port = {postMessage(raw) {
        const {action, id, level} = JSON.parse(raw);
        if (action !== 'snapshot') calls.push([id, action, tick]);
        else levels.push(level);
      }};
      window.taps = 0;
      window.addEventListener('click', e => { if (e.isTrusted) taps++; }, true);
      window.show = (id, paused) => __phoneRecorder({owner:'test', rows:[
        {id, active:true, paused, saved:10000, duration_ms:10000}
      ]});
    }""")
    # Only virtualize the script's monotonic clock. The browser still dispatches
    # real touches, including the second click that must not reach the bridge.
    page.add_script_tag(content="(performance => {\n" + script + "\n})({now:()=>window.tick});")


def check_controls(page, script):
    prepare(page, script)
    expected = []
    taps = 0

    def tap(ms, action, target="[data-phone=pause]"):
        nonlocal taps
        page.evaluate("ms => window.tick = ms", ms)
        page.locator(target).tap(timeout=3000)
        taps += 1
        if action:
            expected.append([key, action, ms])
        actual = page.evaluate("[taps, calls]")
        assert actual == [taps, expected], (key, ms, actual, expected)

    start = 0
    for paused in (False, True):
        first, reverse = ("resume", "pause") if paused else ("pause", "resume")
        for reply in ("fast", "slow", "missing"):
            key = first + "-" + reply
            page.evaluate("([id,p,t]) => { window.tick = t; show(id,p); }", [key, paused, start])
            tap(start, first)
            if reply != "missing":
                # Replace the entire control bar, with or without a new paused state.
                page.evaluate("""([id,p]) => {
                  document.querySelector('#phone-pause').remove();
                  show(id,p);
                }""", [key, not paused if reply == "fast" else paused])
            tap(start + 145, None)
            if reply == "slow":
                page.evaluate("([id,p]) => show(id,p)", [key, not paused])
            tap(start + 499, None)
            tap(start + 500, first if reply == "missing" else reverse)
            start += 510
    # The previous resume must not block another recording or intentional finish.
    key = "restored"
    page.evaluate("id => show(id,true)", key)
    tap(start, "resume")
    tap(start + 10, "finish", "[data-phone=finish]")
    print("Recorder controls:", taps, "trusted clicks,", len(expected), "expected commands")


def check_back(page, script):
    prepare(page, script)
    back = "window.__phoneRecorderBack()"
    page.evaluate("""() => {
      window.tick = 0;
      window.pending = row => __phoneRecorder({owner:'test', rows:[{mode:'pick', parts:1, business_day:'2026-12-23', ...row}]});
      window.sheet = () => document.querySelector('#phone-choice');
    }""")
    assert page.evaluate(back) is False
    # Recording, full screen: collapse first, then let the website or the app have the press.
    page.evaluate("show('take', false)")
    assert page.evaluate(back) is True and not page.locator("#phone-pause").is_visible()
    assert page.evaluate(back) is False
    # Saved audio: from the discard question to the chooser, then the same command as 稍后归类.
    page.evaluate("pending({id:'saved', saved:7000})")
    page.locator("[data-phone=kind][data-mode=long]").tap()
    page.locator("[data-phone=drop]").tap()
    assert page.locator("#phone-choice [data-phone=discard]").is_visible()
    assert page.evaluate(back) is True
    assert page.locator("#phone-choice [data-phone=later]").is_visible()
    assert page.locator("#phone-choice [aria-pressed=true]").get_attribute("data-mode") == "long"
    assert page.evaluate("calls") == []
    assert page.evaluate(back) is True
    assert page.evaluate("calls") == [["saved", "defer", 0]]
    page.evaluate("pending({id:'saved', saved:7000, deferred:true})")
    assert page.evaluate("!sheet() && document.querySelector('#phone-record-hint').textContent") == "原声已存手机，可在录音库归类"
    assert page.evaluate(back) is False
    # No sound: close without a command. The files stay and the same sheet is not reopened.
    page.evaluate("pending({id:'silent', saved:0})")
    assert "未录到声音" in page.locator("#phone-choice").inner_text()
    assert page.evaluate(back) is True and page.evaluate("!sheet()")
    page.evaluate("pending({id:'silent', saved:0})")
    assert page.evaluate("!sheet() && calls.length") == 1
    page.evaluate("""__phoneRecorder({owner:'test', rows:[{id:'silent', mode:'pick', parts:0, saved:0},
      {id:'next', mode:'pick', parts:1, saved:5000}]})""")
    assert "录好了" in page.locator("#phone-choice").inner_text()
    print("Recorder back: collapse, question, chooser, silent take")


def check_level(page, script):
    prepare(page, script)
    page.evaluate("window.tick = 0; show('take', false)")
    level = "([id, value, ms]) => { tick += 100; return __phoneLevel(id, value, ms); }"
    clock = "document.querySelector('#phone-pause strong').textContent"
    heights = "Array.from(document.querySelectorAll('#phone-level i'), n => parseFloat(n.style.height))"
    seen = []
    for i in range(1, 31):
        assert page.evaluate(level, ["take", 900, 10000 + i * 100]) is True
        seen.append(page.evaluate(clock))
    assert list(dict.fromkeys(seen)) == ["00:10", "00:11", "00:12", "00:13"], seen
    assert page.evaluate("document.querySelector('.nav-record .nav-label').textContent") == "00:13"
    assert set(page.evaluate(heights)) == {17}
    # A snapshot between two pushes must not add another step or turn the clock back.
    page.evaluate("""() => { document.querySelector('#phone-level i').style.height = '9px';
      __phoneRecorder({owner:'test', rows:[{id:'take', active:true, paused:false, saved:10000, duration_ms:13000, level:0}]}); }""")
    assert page.evaluate(heights)[0] == 9 and page.evaluate(clock) == "00:13"
    page.wait_for_function("levels.at(-1) === true")
    assert page.evaluate(level, ["other", 900, 14000]) is False
    page.evaluate("__phoneRecorderBack()")
    assert page.evaluate(level, ["take", 900, 14000]) is False
    page.evaluate("show('take', false)")
    page.wait_for_function("levels.at(-1) === false")
    page.locator(".nav-record").tap()
    assert page.evaluate(level, ["take", 900, 14000]) is True
    page.evaluate("show('take', true)")
    assert set(page.evaluate(heights)) == {2}
    assert page.evaluate(level, ["take", 900, 14100]) is False
    # Captions that hear nothing offer a retry without being called unavailable.
    page.evaluate("""() => __phoneRecorder({owner:'test', rows:[{id:'take', active:true, paused:false, saved:10000,
      duration_ms:15000, captions:{text:'前面的话', unavailable:false, unheard:true}}]})""")
    words = page.locator("#phone-words").inner_text()
    assert "前面的话" in words and "原声继续录制" in words and "无法" not in words, words
    assert page.locator("[data-phone=retry-captions]").is_visible()
    page.emulate_media(reduced_motion="reduce")
    assert page.evaluate(level, ["take", 900, 15100]) is False
    print("Recorder level: 100 ms steps, whole seconds, stops when collapsed, paused or reduced")


def check_showing(page, script):
    """Cloud captions need to know whether the words can be seen. An older website is told nothing."""
    prepare(page, script)
    page.evaluate("""() => { window.tick = 0; window.cloud = [];
      const {postMessage} = port;
      window.port = {postMessage(raw) {
        const data = JSON.parse(raw);
        if (data.type === 'cloud-captions') cloud.push([data.v, data.action, data.pageOwner, __phoneShowing('take')]);
        else postMessage(raw);
      }}; }""")
    page.evaluate("show('take', false)")
    page.evaluate("__phoneRecorderBack()")
    page.locator(".nav-record").tap()
    assert page.evaluate("cloud") == [], "a website without cloud captions"
    page.evaluate("window.__phoneCloudCaptions = () => true")
    message = lambda showing: [1, "showing", "test", showing]
    for _ in range(3):
        page.evaluate("show('take', false)")
    assert page.evaluate("cloud.splice(0)") == [message(True)], "snapshots alone repeat nothing"
    page.locator("[data-phone=collapse]").tap()
    assert page.evaluate("cloud.splice(0)") == [message(False)]
    page.locator(".nav-record").tap()
    assert page.evaluate("cloud.splice(0)") == [message(True)]
    page.locator("[data-phone=captions]").tap()
    assert page.evaluate("cloud.splice(0)") == [message(False)]
    page.locator("[data-phone=captions]").tap()
    assert page.evaluate("cloud.splice(0)") == [message(True)]
    assert page.evaluate("__phoneShowing('other')") is False
    page.evaluate("show('second', false)")
    assert len(page.evaluate("cloud.splice(0)")) == 1, "a new take is announced"
    assert page.evaluate("__phoneShowing('second')") is True
    page.evaluate("__phoneRecorder({owner:'test', rows:[]})")
    assert page.evaluate("__phoneShowing('second')") is False
    print("Recorder showing: collapse, expand, words hidden and shown, new take, older website")


def check_settings(page, script):
    """The app's own settings, on a website with and without places reserved for them."""
    page.route("**/*", lambda route: route.fulfill(content_type="text/html", body='<main id="main"></main>'))
    page.goto("https://fixture.invalid/")
    page.evaluate("() => { window.HaoduoyuApp = {version:'9.9.9', nativeLecture:true}; window.sent = []; }")
    page.add_script_tag(content="window.install = " + script + ";")
    page.evaluate("install(data => sent.push(data), true)")

    def render(html):
        page.evaluate("html => { document.querySelector('#main').innerHTML = html; }", html)
        # Repeated repaints and unrelated changes must not add a second card.
        page.evaluate("() => { for (let i = 0; i < 3; i++) document.querySelector('#main').append(document.createElement('i')); }")

    cards = "Array.from(document.querySelectorAll('[id^=android-]'), n => [n.id, n.parentNode.dataset.clientSlot || ''])"
    entry = '<section class="card panel"><div id="offline-settings-entry"></div></section>'
    render(entry)
    assert page.evaluate(cards) == [["android-today-settings", ""]]
    assert page.evaluate("document.querySelector('section + #android-today-settings').innerText.includes('检查 App 更新')")
    page.evaluate("() => { for (const b of document.querySelectorAll('#android-today-settings button')) b.click(); }")
    assert page.evaluate("sent.splice(0)") == [{"todayPin":True}, {"offlineFocus":True}, {"checkUpdate":True}]

    for _ in range(2):
        render('<div data-client-slot="todo"></div>')
        assert page.evaluate(cards) == [["android-today-settings", "todo"]]
        assert page.evaluate("document.querySelectorAll('[data-update]').length") == 0
        page.evaluate("document.querySelector('#android-today-settings input').click()")
        page.evaluate("() => { for (const b of document.querySelectorAll('#android-today-settings button')) b.click(); }")
        enabled = page.evaluate("document.querySelector('#android-today-settings input').checked")
        assert page.evaluate("sent.splice(0)") == [{"todayEnabled":enabled}, {"todayPin":True}, {"offlineFocus":True}]
        render('<div data-client-slot="todo"></div>')
        assert page.evaluate("document.querySelector('#android-today-settings input').checked") is enabled

    render('<div data-client-slot="about"></div>' + entry)
    assert page.evaluate(cards) == [["android-update-settings", "about"]]
    assert "当前版本 9.9.9" in page.locator("#android-update-settings").inner_text()
    page.evaluate("document.querySelector('#android-update-settings button').click()")
    assert page.evaluate("sent.splice(0)") == [{"checkUpdate":True}]
    render('<div data-client-slot="general"></div>')
    assert page.evaluate(cards) == []
    print("App settings: old page, reserved places, repaints")


with ZipFile(sys.argv[1]) as apk, sync_playwright() as playwright:
    browser = playwright.chromium.launch()
    try:
        for check, asset in ((check_controls, "shell-recorder.js"), (check_back, "shell-recorder.js"),
                             (check_level, "shell-recorder.js"), (check_showing, "shell-recorder.js"),
                             (check_settings, "live-today.js")):
            check(browser.new_page(is_mobile=True, has_touch=True, viewport={"width": 360, "height": 800}),
                  apk.read("assets/" + asset).decode())
    finally:
        browser.close()

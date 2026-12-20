"""Exercise the signed recorder asset with touch input and a synthetic bridge in Chromium."""
import sys
from zipfile import ZipFile

from playwright.sync_api import sync_playwright


def check_controls(page, script):
    page.route("**/*", lambda route: route.fulfill(content_type="text/html", body="""
      <meta name="viewport" content="width=device-width,initial-scale=1">
      <style>button {min-width:64px; min-height:44px; touch-action:manipulation}</style>
      <button class="nav-record"><span class="nav-label"></span></button>"""))
    page.goto("https://fixture.invalid/")
    page.evaluate("""() => {
      localStorage.setItem('haoduoyu.session.v1', JSON.stringify({me:{login:true, recordingScope:'test'}}));
      window.connected = true;
      window.calls = [];
      window.port = {postMessage(raw) {
        const {action, id} = JSON.parse(raw);
        if (action !== 'snapshot') calls.push([id, action, tick]);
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


with ZipFile(sys.argv[1]) as apk, sync_playwright() as playwright:
    browser = playwright.chromium.launch()
    try:
        check_controls(browser.new_page(is_mobile=True, has_touch=True, viewport={"width": 360, "height": 800}),
                       apk.read("assets/shell-recorder.js").decode())
    finally:
        browser.close()

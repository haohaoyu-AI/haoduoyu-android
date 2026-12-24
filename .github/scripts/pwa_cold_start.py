"""Compare PR base and head with separate app identities on the same emulator and isolated website."""
from contextlib import contextmanager
import argparse
import json
import os
import re
import subprocess
import time
from pathlib import Path
from urllib.error import URLError
from urllib.request import urlopen

import cold_start as metrics
import pwa_parity as phone

OUT = Path("validation/cold-start")
BASE_PACKAGE = "xyz.haoduoyu.personal.pwashell"
PREVIOUS_LIVE_PACKAGE = "xyz.haoduoyu.personal.livepwa"
HEAD_PACKAGE = phone.PKG


def capture(label, online, fallback=False, expected=()):
    phone.sh(f"am force-stop {phone.PKG}")
    phone.set_network(online)
    result = phone.launch(label, phone.HOST, fallback=fallback, first_frame=True, observe_today=label.startswith("base-"))
    if phone.report["failures"]:
        raise RuntimeError(phone.report["failures"])
    if label.endswith("-first-online"):
        deadline = time.monotonic() + 30
        while time.monotonic() < deadline:
            with urlopen(phone.HOST + "/__calls", timeout=3) as response:
                calls = json.load(response)
            if any(c["method"] == "GET" and c["path"].startswith("/api/v1/todos?") and c["status"] == 200 for c in calls):
                break
            time.sleep(0.3)
        else:
            raise RuntimeError(f"{label}: website did not read today's empty list: {calls}")
    if expected:
        wait_for_records(expected)
    events = phone.adb("logcat", "-d", "-s", "ActivityTaskManager:I")
    drawn = re.search(r"Fully drawn .*?PwaShellActivity: \+(?:(\d+)s)?(\d+)ms", events)
    result.update(fully_drawn_ms=metrics.millis(drawn), sockets=metrics.sockets(metrics.app_uid()),
                  webview_mappings=metrics.webview_mappings(phone.PKG))
    phone.ui_nodes(save_as=label)
    (OUT / (label + "-settled.png")).write_bytes(subprocess.check_output(["adb","exec-out","screencap","-p"]))
    phone.save_report()


def wait_for_records(expected):
    deadline = time.monotonic() + 25
    while time.monotonic() < deadline:
        rows = phone.dom("Array.from(document.querySelectorAll('#todo-items .daily-todo-text'), n=>n.textContent)")
        if all(item in rows for item in expected):
            return
        time.sleep(0.3)
    raise RuntimeError(f"expected {expected}, saw {rows}")


def seed(label):
    for i in range(3):
        value = f"cold-{label}-{i}"
        assert phone.fill_web("#todo-text", value)
        phone.hide_keyboard()
        assert phone.tap_web("#todo-form button[type=submit]")
        wait_for_records([value])


@contextmanager
def empty_workspace(label):
    dataset = OUT / "empty.json"
    dataset.write_text(json.dumps({key: [] for key in ("todos_today", "notes_today", "notes_yesterday", "future")}))
    command = ["node", ".github/scripts/pwa_fixture_server.mjs", "web", "web/public", str(dataset), "8797"]
    with (OUT / (label + "-fixture.log")).open("w") as log:
        worker = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
        try:
            for _ in range(60):
                if worker.poll() is not None:
                    raise RuntimeError("fixture exited before becoming ready")
                try:
                    with urlopen(phone.HOST + "/__fixture", timeout=2) as response:
                        assert json.load(response)["todos"] == []
                    break
                except URLError:
                    time.sleep(1)
            else:
                raise RuntimeError("fixture did not start")
            yield
        finally:
            if worker.poll() is None:
                with urlopen(phone.HOST + "/__calls", timeout=5) as response:
                    (OUT / (label + "-requests.json")).write_bytes(response.read())
            worker.terminate()
            worker.wait(timeout=15)


def exercise_cached_launches(label):
    capture(label + "-first-online", True)
    if label == "head":
        phone.wait_for_worker()
    seed(label)
    records = [f"cold-{label}-{i}" for i in range(3)]
    if label == "base":
        # This historical build renders optimistically. Stopping it between
        # rendering and sending the last fixture write races its old sync queue.
        deadline = time.monotonic() + 25
        while time.monotonic() < deadline:
            with urlopen(phone.HOST + "/__calls", timeout=5) as response:
                saved = {c.get("text") for c in json.load(response)
                         if c["method"] == "POST" and c["path"] == "/api/v1/todos" and c["status"] == 201}
            if set(records) <= saved:
                break
            time.sleep(.25)
        else:
            raise RuntimeError("baseline did not commit all three synthetic tasks")
    capture(label + "-cached-offline", False, expected=records)
    capture(label + "-cached-online", True, expected=records)


def old_draft_values():
    return phone.dom("""new Promise((resolve, reject) => {
        const open = indexedDB.open('haoduoyu-apk-composers');
        open.onerror = () => reject(open.error);
        open.onsuccess = () => {
            const db = open.result;
            if (!db.objectStoreNames.contains('meta')) { db.close(); resolve([]); return; }
            const read = db.transaction('meta').objectStore('meta').getAll();
            read.onsuccess = () => { db.close(); resolve(read.result.map(row => row.value).filter(Boolean)); };
            read.onerror = () => reject(read.error);
        };
    })""")


def verify_coexistence(candidate, previous_live):
    # Use the bundled app's original first-offline composer UI to create two genuine
    # local drafts. Keep the radio and the site tunnel off across both installations.
    old_drafts = {"#todo-text": "cold-old-today-draft", "#todo-future-text": "cold-old-future-draft"}
    assert phone.fill_web("#todo-text", old_drafts["#todo-text"])
    phone.hide_keyboard()
    assert phone.tap_web(".todo-page-tab[data-panel=future]")
    assert phone.fill_web("#todo-future-text", old_drafts["#todo-future-text"])
    phone.hide_keyboard()
    before = old_draft_values()
    assert set(old_drafts.values()) <= set(before), f"old drafts were not on disk before installation: {before}"
    phone.sh(f"am force-stop {BASE_PACKAGE}")

    phone.adb("install", previous_live, timeout=240)
    phone.PKG = metrics.PKG = PREVIOUS_LIVE_PACKAGE
    capture("previous-live-first-offline", False, fallback=True)
    field = phone.find_node(phone.ui_nodes(), "断网待办草稿")
    x1, y1, x2, y2 = phone.bounds(field)
    phone.tap((x1+x2)/2, (y1+y2)/2)
    phone.sh("input text current-phone-draft")
    assert phone.find_node(phone.ui_nodes(), "断网待办草稿").get("text") == "current-phone-draft"
    phone.sh(f"am force-stop {PREVIOUS_LIVE_PACKAGE}")
    phone.adb("install", candidate, timeout=240)
    for installed in (BASE_PACKAGE, PREVIOUS_LIVE_PACKAGE, HEAD_PACKAGE):
        component = phone.sh(f"cmd package resolve-activity --brief -a android.intent.action.MAIN "
                             f"-c android.intent.category.LAUNCHER {installed}").strip().splitlines()[-1]
        assert component == f"{installed}/{phone.LAUNCHER}", component
    phone.PKG = metrics.PKG = HEAD_PACKAGE
    capture("coinstalled-head-offline", False, fallback=True)
    field = phone.find_node(phone.ui_nodes(), "断网待办草稿")
    assert field is not None and field.get("text") in ("", "今天想完成什么？"), "candidate reused an old draft"
    phone.sh(f"am force-stop {HEAD_PACKAGE}")
    phone.PKG = metrics.PKG = PREVIOUS_LIVE_PACKAGE
    capture("previous-live-coinstalled-offline", False, fallback=True)
    previous = phone.find_node(phone.ui_nodes(save_as="previous-live-preserved"), "断网待办草稿").get("text")
    assert previous == "current-phone-draft"
    phone.PKG = metrics.PKG = BASE_PACKAGE
    capture("base-coinstalled-offline", False)
    after = old_draft_values()
    assert sorted(before) == sorted(after), (before, after)
    assert phone.dom("document.querySelector('#todo-text').value") == old_drafts["#todo-text"]
    assert phone.tap_web(".todo-page-tab[data-panel=future]")
    assert phone.dom("document.querySelector('#todo-future-text').value") == old_drafts["#todo-future-text"]
    phone.ui_nodes(save_as="base-coinstalled-future")
    phone.report["coexistence"] = {"launchers": [BASE_PACKAGE, PREVIOUS_LIVE_PACKAGE, HEAD_PACKAGE],
                                   "previous_live_draft_after": previous,
                                   "old_drafts_before": before, "old_drafts_after": after,
                                   "both_old_fields_restored": True, "head_offline_draft_empty": True}
    phone.save_report()


def record_without_receipt():
    # Keep a real MediaRecorder clip in the emulator's isolated cache. Deliberately
    # withhold the page ack so that an install-replace must preserve the original file.
    phone.dom("""(() => {
      window.__upgradeClip = {};
      const prior = window.__haoduoyuNativeRecord;
      window.__haoduoyuNativeRecord = event => {
        if (event.id !== 'synthetic-upgrade') return prior?.(event);
        const {id, event:kind, durationMs, base64} = event;
        window.__upgradeClip = {id, kind, durationMs, bytes:base64 ? atob(base64).length : 0};
      };
      window.__upgradeAction = action => window.dispatchEvent(new CustomEvent('haoduoyu:native-record',
        {detail:{type:'native-record', id:'synthetic-upgrade', action, maxMs:30000}}));
      __upgradeAction('start');
    })()""")
    phone.wait_value(lambda: phone.dom("__upgradeClip.kind"), "started", "original native microphone")
    time.sleep(3.2)
    phone.dom("__upgradeAction('stop')")
    phone.wait_value(lambda: phone.dom("__upgradeClip.kind"), "finished", "original native clip on disk")
    event = phone.dom("__upgradeClip")
    assert event["bytes"] > 128 and event["durationMs"] >= 3000, event
    return event


def pending_clip():
    # adb root is used only on this disposable emulator. Never export audio or cookies.
    folder = "/data/user/0/" + HEAD_PACKAGE + "/cache/voice-fixture"
    receipt = phone.sh(f"cd {folder} && ls *.m4a.json").strip()
    assert re.fullmatch(r"voice-[a-zA-Z0-9_-]+[.]m4a[.]json", receipt), receipt
    meta = json.loads(phone.sh(f"cat {folder}/{receipt}"))
    assert meta["id"] == "synthetic-upgrade" and meta["event"] == "finished"
    path = folder + "/" + receipt[:-5]
    digest = phone.sh("sha256sum " + path).split()[0]
    assert re.fullmatch("[0-9a-f]{64}", digest)
    return {"id": meta["id"], "bytes": int(phone.sh("stat -c %s " + path)),
            "durationMs": meta["durationMs"], "sha256": digest}


def draft_screen(name):
    phone.hide_keyboard()
    (phone.OUT / (name + ".png")).write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))


def draft_snapshot(stage):
    # The old archive groups by text. Check the underlying entry ID, page owners
    # and the absence of a queued send instead of inferring uniqueness from the UI.
    snapshot = phone.dom("""new Promise((resolve, reject) => {
      const open = indexedDB.open('haoduoyu-offline');
      open.onupgradeneeded = () => open.transaction.abort();
      open.onerror = reject;
      open.onsuccess = () => {
        const db = open.result, tx = db.transaction(['meta', 'outbox']);
        const meta = tx.objectStore('meta').getAll(), queue = tx.objectStore('outbox').getAll();
        tx.oncomplete = () => {
          db.close();
          const rows = meta.result.filter(r => r.draft_kind === 'note_entry');
          resolve({copies:rows.length, ids:[...new Set(rows.map(r => r.data.id))],
            pageCount:new Set(rows.map(r => r.draft_owner)).size,
            unchanged:rows.every(r => r.data.draft === 'upgrade-unsent-note' && !r.data.pending),
            queued:queue.result.filter(r => JSON.stringify(r).includes('upgrade-unsent-note')).length,
            summary:document.querySelector('#notes-retained-archive summary')?.textContent});
        };
        tx.onabort = reject;
      };
    })""")
    history = phone.report.setdefault("draft_reopens", [])
    history.append({"stage":stage, **snapshot})
    phone.save_report()
    assert snapshot["unchanged"] and not snapshot["queued"], snapshot
    assert snapshot["copies"] == snapshot["pageCount"] > 0, snapshot
    assert len(snapshot["ids"]) == 1 and snapshot["ids"][0] and snapshot["ids"] == history[0]["ids"], snapshot


def offline_shell(stage):
    # The previous online registration alone cannot prove that a cold WebView
    # loaded the persisted shell. Read the exact fixture generation, without
    # creating caches, fetching assets or retrying the navigation.
    worker = Path("web/public/sw.js").read_text()
    config = json.loads(worker.split("HAODUOYU_SHELL_START */")[1].split("/* HAODUOYU_SHELL_END")[0])
    version = config["version"]
    expected = {asset["url"]: asset["sha256"] for asset in config["assets"]}
    assert "/" in expected and "/app.js" in expected
    phone.wait_value(lambda: phone.dom("!navigator.onLine"), True, stage + " offline")
    snapshot = phone.dom("""(async config => {
        const cacheName = 'haoduoyu-shell-v1-' + config.version;
        const read = async (key, cacheName) =>
            (await caches.match('/__haoduoyu_sw_internal__/' + key, {cacheName}))?.json();
        const active = await read('active', 'haoduoyu-shell-clients-v1'), ready = await read('ready', cacheName);
        const hashes = {};
        for (const {url} of config.assets) {
            const response = await caches.match(location.origin + url, {cacheName});
            if (!response?.ok) continue;
            const hash = await crypto.subtle.digest('SHA-256', await response.arrayBuffer());
            hashes[url] = Array.from(new Uint8Array(hash), b=>b.toString(16).padStart(2,'0')).join('');
        }
        return {controller:navigator.serviceWorker.controller?.scriptURL, active:active?.version,
                ready:ready?.config?.version, page:document.querySelector('meta[name=haoduoyu-shell-version]')?.content,
                hashes};
    })(""" + json.dumps(config) + ")")
    (phone.OUT / (stage + "-shell.json")).write_text(json.dumps(snapshot, indent=2))
    assert snapshot == {"controller": phone.HOST + "/sw.js", "active": version, "ready": version,
                        "page": version, "hashes": expected}, stage + ": offline shell differs"


def worker_storage(stage):
    # Observe only aggregate disk sizes on the isolated rooted emulator, even
    # when the failed WebView can no longer answer JavaScript queries.
    folder = f"/data/user/0/{HEAD_PACKAGE}/app_webview/Default/Service Worker"
    try:
        sizes = phone.sh(f'cd "{folder}" && du -sk Database ScriptCache CacheStorage', check=False)
        (phone.OUT / (stage + "-worker-kib.txt")).write_text(sizes or "unavailable")
    except (OSError, subprocess.TimeoutExpired) as error:
        phone.log(f"{stage}: worker disk observation unavailable ({type(error).__name__})")


def verify_signed_upgrade(earlier, candidate, source):
    # All three cold-start packages have already been measured on this disposable emulator.
    # Start this separate install sequence from the older signed preview2 artifact.
    phone.PKG = metrics.PKG = HEAD_PACKAGE
    phone.adb("uninstall", HEAD_PACKAGE)
    phone.adb("install", earlier, timeout=240)
    phone.sh(f"pm grant {HEAD_PACKAGE} android.permission.RECORD_AUDIO")
    capture("upgrade-before-first-online", True)
    phone.wait_for_worker()
    assert phone.dom("window.HaoduoyuApp.version") == source
    phone.adb("emu","avd","hostmicon",check=False)
    recorded = record_without_receipt()
    seed("upgrade")
    records = [f"cold-upgrade-{i}" for i in range(3)]
    draft = "upgrade-unsent-note"
    assert phone.tap_web(".mobile-nav-item[data-nav=notes]") and phone.tap_web("[data-notes-action=new]")
    assert phone.type_note(draft)
    phone.hide_keyboard()
    draft_snapshot("new-source")
    capture("upgrade-before-cached-offline", False, expected=records)
    assert phone.tap_web(".mobile-nav-item[data-nav=notes]") and phone.recover_note(draft)
    draft_screen("upgrade-source-draft")
    draft_snapshot("reopen-source")
    offline_shell("before-replace")
    worker_storage("before-replace")
    original = pending_clip()
    assert recorded["bytes"] == original["bytes"] and recorded["durationMs"] == original["durationMs"]
    uid = phone.sh("cmd package list packages -U " + HEAD_PACKAGE).strip()
    assert "uid:" in uid
    assert "Success" in phone.adb("install", "-r", candidate, timeout=240)
    worker_storage("after-replace")
    try:
        capture("upgrade-after-cached-offline", False, expected=records)
    finally:
        worker_storage("first-launch")
    offline_shell("first-launch")
    assert phone.sh("cmd package list packages -U " + HEAD_PACKAGE).strip() == uid
    assert phone.tap_web(".mobile-nav-item[data-nav=notes]") and phone.recover_note(draft)
    draft_screen("upgrade-replaced-draft")
    draft_snapshot("upgrade-target")
    for attempt in (1, 2):
        stage = f"reopen-target-{attempt}"
        phone.sh(f"am force-stop {HEAD_PACKAGE}")
        phone.launch(stage, extra=phone.HOST)
        assert not phone.report["failures"], phone.report["failures"]
        wait_for_records(records)
        assert phone.tap_web(".mobile-nav-item[data-nav=notes]") and phone.recover_note(draft)
        draft_screen(stage)
        draft_snapshot(stage)
    assert pending_clip() == original
    release_time = os.environ.get("EXPECTED_RELEASE_TIME")
    if release_time:
        assert phone.dom("window.HaoduoyuApp.releaseTime") == release_time
        assert phone.dom("window.HaoduoyuApp.version") == os.environ["EXPECTED_RELEASE_VERSION"]
        phone.report["published_apk_release_time"] = release_time
    phone.report["signed_upgrade_" + source] = {"install_replace":"Success", "from_version":source,
                                     "to_version":phone.dom("window.HaoduoyuApp.version"),
                                     "unacked_clip_before_and_after":original, "uid_before_and_after":uid,
                                     "records_before_and_after":records, "offline_unsent_note_before_and_after":draft}
    phone.save_report()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--upgrade-534", required=True)
    parser.add_argument("--upgrade-base", required=True)
    parser.add_argument("--previous-live", required=True)
    parser.add_argument("--before", required=True)
    parser.add_argument("--after", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    phone.OUT = OUT
    phone.prepare_phone()
    # Reading process mappings and sockets needs root again after the locale reboot.
    phone.root_adb()
    phone.sh("wm size 720x1600")
    phone.sh("wm density 320")
    phone.PKG = metrics.PKG = BASE_PACKAGE
    with empty_workspace("base"):
        phone.adb("install", args.before, timeout=240)
        capture("base-first-offline", False)
        verify_coexistence(args.after, args.previous_live)
        exercise_cached_launches("base")
        with urlopen(phone.HOST + "/__calls", timeout=5) as response:
            assert all(not (c.get("text") or "").startswith("cold-old-") for c in json.load(response))
        phone.sh(f"am force-stop {BASE_PACKAGE}")
    phone.PKG = metrics.PKG = HEAD_PACKAGE
    with empty_workspace("head"):
        assert phone.sh(f"pm clear {HEAD_PACKAGE}").strip() == "Success"
        capture("head-first-offline", False, fallback=True)
        exercise_cached_launches("head")
    for source, earlier in (("5.3.3", args.upgrade_base), ("5.3.4", args.upgrade_534)):
        phone.OUT = OUT / source
        phone.OUT.mkdir(exist_ok=True)
        phone.report["draft_reopens"] = []
        with empty_workspace("signed-upgrade-" + source):
            verify_signed_upgrade(earlier, args.after, source)
        phone.report["drafts_" + source] = phone.report["draft_reopens"]
        phone.OUT = OUT
        phone.save_report()


if __name__ == "__main__":
    try:
        main()
    finally:
        (OUT / "process-exits.txt").write_text(phone.sh("dumpsys activity exit-info " + phone.PKG))
        (OUT / "last-logcat.txt").write_text(phone.adb("logcat","-d"))
        phone.ui_nodes(save_as="last-screen")
        phone.save_report()

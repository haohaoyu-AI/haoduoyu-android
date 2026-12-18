#!/usr/bin/env python3
"""换图标时的模拟器截图：应用列表里的图标、拖到桌面的图标、长按快捷菜单、启动画面、快捷设置磁贴。

全程断网，App 不连网站；只装 CI 刚打好的体验包，不碰任何数据。结果放在 validation/icon-shots/。
"""
import argparse
import pathlib
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PKG = "xyz.haoduoyu.personal.livepwa.preview2"
ACTIVITY = "xyz.haoduoyu.personal.pwa.PwaShellActivity"
TILE = "xyz.haoduoyu.personal.CaptureTile"
LABEL = "好多鱼·新版"
OUT = pathlib.Path("validation/icon-shots")
NOTES = []


def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True, text=True).stdout


def shell(cmd, check=True):
    return adb("shell", cmd, check=check)


def shot(name):
    (OUT / f"{name}.png").write_bytes(subprocess.check_output(["adb", "exec-out", "screencap", "-p"]))
    NOTES.append(name)


def find(label, tries=6):
    """在当前界面里按文字或说明找控件，返回中心点。"""
    for _ in range(tries):
        shell("uiautomator dump /sdcard/ui.xml", check=False)
        raw = adb("exec-out", "cat", "/sdcard/ui.xml", check=False)
        try:
            root = ET.fromstring(raw)
        except ET.ParseError:
            time.sleep(1)
            continue
        for node in root.iter("node"):
            if label in (node.get("text"), node.get("content-desc")):
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
                return (x1 + x2) // 2, (y1 + y2) // 2
        time.sleep(1)
    return None


def home():
    shell("input keyevent KEYCODE_HOME")
    time.sleep(2)


def open_all_apps():
    home()
    width, height = map(int, re.findall(r"(\d+)x(\d+)", shell("wm size"))[-1])
    shell(f"input swipe {width // 2} {height * 9 // 10} {width // 2} {height // 4} 400")
    time.sleep(2)
    return width, height


def step(name, fn):
    try:
        fn()
    except Exception as error:  # 一步拍不到不影响别的
        NOTES.append(f"{name} 没拍到：{error}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--apk", required=True)
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    adb("wait-for-device")
    shell("svc wifi disable", check=False)
    shell("svc data disable", check=False)
    adb("install", "-r", args.apk)

    def drawer_and_desktop():
        width, height = open_all_apps()
        spot = find(LABEL)
        if not spot:
            raise RuntimeError("应用列表里没找到图标")
        shot("1-应用列表里的图标")
        # 拖到桌面：按住图标往上拖到屏幕中间放下
        shell(f"input draganddrop {spot[0]} {spot[1]} {width // 2} {height // 2} 2500", check=False)
        time.sleep(2)
        home()
        shot("2-桌面图标")

    def long_press():
        home()
        spot = find(LABEL, tries=2)
        if not spot:
            open_all_apps()
            spot = find(LABEL)
        if not spot:
            raise RuntimeError("没找到图标")
        shell(f"input swipe {spot[0]} {spot[1]} {spot[0]} {spot[1]} 1500")
        time.sleep(2)
        shot("3-长按快捷菜单")
        shell("input keyevent KEYCODE_BACK")
        home()

    def splash():
        original = shell("settings get global animator_duration_scale").strip()
        try:
            for scale, label in [(1, "启动画面"), (0, "关闭动画")]:
                shell(f"am force-stop {PKG}")
                shell(f"settings put global animator_duration_scale {scale}")
                time.sleep(1)
                # No artificial delay in the app. The system may hand off before one wave completes.
                shell(f"am start -n {PKG}/{ACTIVITY} >/dev/null; for i in 1 2 3 4 5; do screencap -p /sdcard/splash-$i.png; done")
                for i in range(1, 6):
                    data = subprocess.check_output(["adb", "exec-out", "cat", f"/sdcard/splash-{i}.png"])
                    (OUT / f"4-{label}-连拍{i}.png").write_bytes(data)
                NOTES.append(f"4-{label}-连拍1..5")
                time.sleep(3)
                shot(f"4-{label}-启动后")
        finally:
            shell(f"am force-stop {PKG}")
            shell("settings delete global animator_duration_scale" if original == "null" else
                  f"settings put global animator_duration_scale {original}")

    def tile():
        shell(f"cmd statusbar add-tile {PKG}/{TILE}", check=False)
        time.sleep(1)
        shell("cmd statusbar expand-settings")
        time.sleep(3)
        shot("5-快捷设置磁贴")
        shell("cmd statusbar collapse", check=False)

    for name, fn in [("桌面图标", drawer_and_desktop), ("长按快捷菜单", long_press), ("启动画面", splash), ("磁贴", tile)]:
        step(name, fn)
    (OUT / "说明.txt").write_text("\n".join(NOTES) + "\n", encoding="utf-8")
    print("\n".join(NOTES))


if __name__ == "__main__":
    main()

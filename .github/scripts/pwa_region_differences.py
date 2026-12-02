"""Measure the share of differing pixels by page region, at 360x800, without alignment."""
import argparse
import json
import math
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

def date_rectangle(args, name, filename, reference):
    field = {"today": "todo-date", "notes": "notes-date", "editor": "notes-date"}.get(name)
    if not field:
        return None
    selector = "#" + field
    def measured(side):
        path = args.capture / f"{side}-{name}-layout.json"
        rect = json.loads(path.read_text())["bounds"][selector]
        return rect["x"], rect["y"], rect["width"], rect["height"]
    right = measured("apk")
    if reference == "209":
        layouts = args.baseline.parent / "layout"
        elements = json.loads((layouts / f"{filename}.json").read_text())["elements"]
        row = next(el for el in elements if el.get("id") == field)
        left = row["x"], row["y"], row["w"], row["h"]
    else:
        left = measured("pwa")
    return (max(0, math.floor(min(left[0], right[0]))), max(0, math.floor(min(left[1], right[1]))),
            min(360, math.ceil(max(left[0] + left[2], right[0] + right[2]))),
            min(800, math.ceil(max(left[1] + left[3], right[1] + right[3]))))


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("baseline", type=Path)
    parser.add_argument("capture", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    pages = {"today":"01-first-screen-today", "future":"05-future", "notes":"08-notes", "editor":"09-notes-new-editor"}
    rows = {}
    for name, filename in pages.items():
        apk = args.capture / f"apk-{name}.png"
        if not apk.exists():
            raise FileNotFoundError(apk)
        with Image.open(apk) as src:
            if src.size != (1080, 2400):
                raise ValueError(f"{apk}: unexpected dimensions {src.size}")
            right = src.convert("RGB").resize((360,800), Image.Resampling.LANCZOS)
        for reference, path in [("209", args.baseline / f"{filename}.png"), ("live", args.capture / f"pwa-{name}.png")]:
            with Image.open(path) as src:
                target = (360,800) if reference == "209" else (1080,2400)
                if src.size != target:
                    raise ValueError(f"{path}: unexpected dimensions {src.size}")
                left = src.convert("RGB").resize((360,800), Image.Resampling.LANCZOS)
            delta = ImageChops.difference(left,right).convert("L")
            mask = delta.point(lambda p: 255 if p >= 24 else 0)
            regions = {"all":[0,800],"brand":[0,52],"title":[52,126],"tabs":[126,200],
                       "upper_content":[200,355],"lower_content":[355,724],"nav":[724,800]}
            result = {}
            for key,(y0,y1) in regions.items():
                changed = mask.crop((0,y0,360,y1)).histogram()[255]
                result[key] = round(100*changed/(360*(y1-y0)),3)
            rect = date_rectangle(args, name, filename, reference)
            changed = mask.histogram()[255]
            area = 360 * 800
            if rect:
                x0, y0, x1, y1 = rect
                excluded = (x1 - x0) * (y1 - y0)
                in_date = mask.crop(rect).histogram()[255]
                result["date"] = {"rect": rect, "pixels": excluded, "changed": in_date}
                changed -= in_date
                area -= excluded
                mask.paste(0, rect)
                pair = Image.new("RGB", (2 * (x1 - x0), y1 - y0))
                pair.paste(left.crop(rect), (0, 0))
                pair.paste(right.crop(rect), (x1 - x0, 0))
                pair.save(args.output / f"{name}-{reference}-date.png")
            result["outside_date_percent"] = round(100 * changed / area, 4)
            rows[f"{reference}-{name}"] = result
            overlay = Image.composite(Image.new("RGB",(360,800),"#d62828"),Image.blend(left,Image.new("RGB",(360,800),"white"),0.7),mask)
            sheet = Image.new("RGB",(1096,832),"white")
            draw = ImageDraw.Draw(sheet)
            for i,(label,img) in enumerate([(f"PWA {reference}",left),("APK",right),(f"Diff {result['outside_date_percent']:.2f}%",overlay)]):
                x = 368*i
                draw.text((x+6,8),label,fill="black")
                sheet.paste(img,(x,32))
            sheet.save(args.output/f"{name}-{reference}.png")
    (args.output/"regions.json").write_text(json.dumps(rows,indent=2))
    report = json.loads((args.capture/"report.json").read_text())
    labels = {"brand":"顶部品牌","title":"页标题","tabs":"页签高度带","upper_content":"上方内容","lower_content":"下方内容","nav":"底部导航"}
    lines = ["# 四页对照", "", "打开每页的 *-209.png。左列是第 209 版 PWA 基准，中列是 APK，标红表示 RGB 绝对差的加权灰度至少为 24。两侧比较尺寸均为 360×800。", "",
             "|页面|日期框单列后的差异|区域内原始差异比例最高的位置|", "|---|---:|---|"]
    for name in pages:
        rates = rows[f"209-{name}"]
        worst = max(labels, key=lambda key: rates[key])
        lines.append(f"|{name}|{rates['outside_date_percent']:.2f}%|{labels[worst]} {rates[worst]:.2f}%|")
    lines += ["", "区域名称按固定屏幕坐标分段；编辑器展开后应结合原图核对滚动。"]
    for page, visible in report.get("keyboard_after_tap", {}).items():
        lines.append(f"- {page} 点击后键盘{'弹出' if visible else '收起'}，原图为 apk-{page}-after-tap.png。")
    lines += ["", "基准为 Chromium 模拟手机 standalone，输入法与系统控件仍需在手机 Edge 核对。", *report.get("failures", [])]
    (args.output/"说明.md").write_text("\n".join(lines) + "\n")

if __name__ == "__main__":
    main()

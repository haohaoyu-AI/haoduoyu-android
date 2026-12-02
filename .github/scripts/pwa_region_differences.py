"""Measure the share of differing pixels by page region, at 360x800, without alignment."""
import argparse
import json
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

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
            continue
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
            rows[f"{reference}-{name}"] = result
            overlay = Image.composite(Image.new("RGB",(360,800),"#d62828"),Image.blend(left,Image.new("RGB",(360,800),"white"),0.7),mask)
            sheet = Image.new("RGB",(1096,832),"white")
            draw = ImageDraw.Draw(sheet)
            for i,(label,img) in enumerate([(f"PWA {reference}",left),("APK",right),(f"Diff {result['all']:.2f}%",overlay)]):
                x = 368*i
                draw.text((x+6,8),label,fill="black")
                sheet.paste(img,(x,32))
            sheet.save(args.output/f"{name}-{reference}.png")
    (args.output/"regions.json").write_text(json.dumps(rows,indent=2))
if __name__ == "__main__":
    main()

#!/usr/bin/env python3
"""Renders every filter on sample photos with the app's shaders, builds a contact sheet, and flags near-duplicates.

  python3 tools/contact_sheet.py [--photos a.jpg b.jpg ...] [--out docs/contact_sheet.jpg]
Exits 1 if any pair of filters is closer than --min-distance.
"""
import argparse, itertools, sys
import numpy as np
from PIL import Image, ImageDraw, ImageFont, ImageOps
from engine import Engine
from samples import SCENES
from build_filters import lin, oklab

def features(a):
    """Colour: OKLab of an 8x8-pixel-averaged picture. Texture: fine-detail energy along and across rows, and coarse grain."""
    x = a.astype("f4") / 255; h, w = x.shape[0] // 8 * 8, x.shape[1] // 8 * 8
    m = x[:h, :w].reshape(h // 8, 8, w // 8, 8, 3).mean((1, 3)); L = x @ np.array([.2627, .678, .0593])
    t = [np.abs(np.diff(L, axis=0)).mean(), np.abs(np.diff(L, axis=1)).mean(), np.abs(L[4:] - L[:-4]).mean(), np.abs(L[:, 4:] - L[:, :-4]).mean()]
    return oklab(lin(m.reshape(-1, 3))), np.array(t)

def distances(feats):
    ids = list(feats); out = []
    for a, b in itertools.combinations(ids, 2):
        c = t = 0
        for (ca, ta), (cb, tb) in zip(feats[a], feats[b]):
            c += 100 * np.sqrt(((ca - cb) ** 2).sum(1)).mean(); t += 100 * np.abs(ta - tb).mean()
        n = len(feats[a]); out.append((c / n + 1.0 * t / n, c / n, t / n, a, b))
    return sorted(out)

def main():
    ap = argparse.ArgumentParser(); ap.add_argument("--photos", nargs="*"); ap.add_argument("--out", default="docs/contact_sheet.jpg")
    ap.add_argument("--min-distance", type=float, default=3.0); ap.add_argument("--cell", type=int, default=240); a = ap.parse_args()
    if a.photos: pics = [np.asarray(ImageOps.exif_transpose(Image.open(p)).convert("RGB")) for p in a.photos]
    else: pics = [np.asarray(s()) for s in SCENES.values()]
    E = Engine(); font = ImageFont.load_default(17); big = ImageFont.load_default(26)
    small = [np.asarray(Image.fromarray(p).resize((480, round(480 * p.shape[0] / p.shape[1])), Image.LANCZOS)) for p in pics]
    feats, cells = {}, {}
    for f in E.order:
        r = [E.render(p, f) for p in small]; feats[f] = [features(x) for x in r]; cells[f] = r
    d = distances(feats); bad = [x for x in d if x[0] < a.min_distance]
    fams = {}
    for f in E.order: fams.setdefault(E.filters[f]["family"], []).append(f)
    show = min(len(pics), 2) if not a.photos else 1; c = a.cell; ch = c * 4 // 3 * 1; cw = c * show + 8
    W, block = 5 * cw + 24, 2 * (ch + 28) + 48
    sheet = Image.new("RGB", (W, block * len(fams) + 16), (24, 25, 27)); q = ImageDraw.Draw(sheet)
    for i, (fam, ids) in enumerate(fams.items()):
        y0 = 12 + i * block; q.text((16, y0 + 4), fam, font=big, fill=(255, 171, 46))
        for k, f in enumerate(ids):
            x, y = 16 + k % 5 * cw, y0 + 42 + k // 5 * (ch + 28)
            if a.photos: tiles = [cells[f][i % len(pics)]]
            else: tiles = [cells[f][{"Mono Scan": 1, "Flash Dream": 1, "Motion Film": 2, "Honey Rose": 2}.get(fam, 0)], cells[f][{"Meadow": 2}.get(fam, 0)]]
            for j, t in enumerate(tiles): sheet.paste(ImageOps.fit(Image.fromarray(t), (c, ch), Image.LANCZOS), (x + j * c, y))
            q.text((x, y + ch + 3), E.filters[f]["name"], font=font, fill=(230, 226, 218))
    sheet.save(a.out, quality=92)
    print(f"{len(E.order)} filters, {len(d)} pairs, {len(pics)} pictures. Closest pairs (total = colour + texture):")
    for t, col, tx, x, y in d[:12]: print(f"  {t:5.2f} = {col:5.2f} + {tx:4.2f}  {x} / {y}")
    print(f"near-duplicates under {a.min_distance}: {len(bad)}"); sys.exit(1 if bad else 0)
if __name__ == "__main__": main()

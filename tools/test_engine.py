#!/usr/bin/env python3
"""Checks on the real shaders: tiling is seamless, preview matches the full-size result, 16-bit output is really 16-bit."""
import sys, numpy as np
from PIL import Image
from engine import Engine
from samples import meadow, window
E = Engine(); bad = 0
big = np.asarray(meadow().resize((1152, 1536), Image.LANCZOS))
rng = np.random.default_rng(1)
worst = (0, ""); 
for f in E.order:                                   # every filter: one pass vs 700px tiles
    e = E.filters[f]["effects"]; img = big[:640, :480]; g = E.glow(img, e)
    a = E.render(img, f, glow_maps=g, bits=16).astype(int); b = E.render(img, f, glow_maps=g, bits=16, tile=200).astype(int)
    d = np.abs(a - b).max() / 65535
    worst = max(worst, (d, f))
print(f"tiled vs whole, all {len(E.order)} filters: worst pixel difference {worst[0]*255:.3f} of 255 ({worst[1]})"); bad += worst[0] * 255 > 1
small = np.asarray(Image.fromarray(big).resize((576, 768), Image.BOX)); res = []
for f in E.order:                                   # same picture at preview size and at double size
    k = dict(grain=0); a = E.render(small, f, **k).astype(float); b = E.render(big, f, **k).reshape(768, 2, 576, 2, 3).mean((1, 3))
    q = lambda x: x.reshape(96, 8, 72, 8, 3).mean((1, 3)); res.append((np.abs(q(a) - q(b)).mean(), f))
res.sort(); print(f"preview vs 4x-pixel render (8px areas): median {res[30][0]:.2f}, worst {res[-1][0]:.2f} of 255 ({res[-1][1]})"); bad += res[-1][0] > 4
sizes = {E.filters[f]["effects"]["grainSize"]: f for f in E.order if E.filters[f]["effects"]["grain"]}
gr = []
for f in sizes.values():                            # one filter per grain size, at a 1080-pixel preview and at 2160
    s = lambda n: (lambda im: (E.render(im, f).astype(float) - E.render(im, f, grain=0)).mean(2))(np.full((n, n, 3), 128, "u1"))
    a, b = s(1080).reshape(270, 4, 270, 4).mean((1, 3)).std(), s(2160).reshape(270, 8, 270, 8).mean((1, 3)).std(); gr.append((abs(a / b - 1), f))
print(f"grain strength preview vs full: worst mismatch {max(gr)[0]*100:.0f}% ({max(gr)[1]})"); bad += max(gr)[0] > .15
grad = np.repeat(np.linspace(.2, .5, 1536)[None, :, None], 64, 0).repeat(3, 2)
n = [len(np.unique(E.render(x, "motion_film_blue_hour_cut", grain=0, bits=16)[32, :, 1])) for x in (np.round(grad * 255).astype("u1"), grad.astype("f2"))]
print(f"levels in a smooth ramp: {n[0]} from an 8-bit source, {n[1]} from a merged 16-bit source"); bad += n[1] < 4 * n[0] * .7
print("FAILED" if bad else "PASSED"); sys.exit(int(bad))

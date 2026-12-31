#!/usr/bin/env python3
"""Writes the 60 filter recipes (JSON) and their LUTs. Everything here is original work.

Edit the table below, run `python3 tools/build_filters.py`, then check tools/contact_sheet.py.
LUT file: b"KLUT", uint16 size, then 256x3 curve, then size^3 x3 (blue slowest), all uint16 LE.
"""
import json, os, shutil, struct
import numpy as np

OUT = os.path.join(os.path.dirname(__file__), "..", "app/src/main/assets")
N = 25
HUES = dict(r=29, o=60, y=110, g=142, c=195, b=264, m=328)   # OKLCh hue angles

# Grade keys: exp stops, con contrast, piv pivot, sat, temp (+warm), tint (+magenta),
#   sh/mid/hi added RGB, fade black lift, white ceiling, hue {sector:(shift deg, chroma x, light +)},
#   mono (channel mix) or None, inv, curve control points
G0 = dict(exp=0, con=1, piv=.45, sat=1, temp=0, tint=0, sh=(0, 0, 0), mid=(0, 0, 0), hi=(0, 0, 0),
          fade=0, white=1, hue={}, mono=None, inv=False, post=0, curve=[(0, 0), (1, 1)])
E0 = dict(grain=0, grainSize=1, grainColor=0, halation=0, halationColor=(1, .35, .12), bloom=0, bloomThreshold=.62,
          diffusion=0, vignette=0, vignetteStart=.35, leak=0, leakKind=0, leakColor=(1, .5, .2), leakPos=(1, .3),
          scan=0, scanCount=260, scanJitter=0, chroma=0, blur=0, blurAngle=0, blurMask=0)

F = []
def f(fam, name, g, e): F.append((fam, name, {**G0, **g}, {**E0, **e}))

M = "Mono Scan"
f(M, "Raster", dict(mono=(.35, .5, .15), con=1.65, piv=.5), dict(scan=.55, scanCount=300, scanJitter=.004, blur=.10, blurMask=2, grain=.07, grainSize=1.2))
f(M, "Drumscan", dict(mono=(.3, .55, .15), con=1.12, white=.97), dict(scan=.16, scanCount=420, grain=.025))
f(M, "Halfvoid", dict(mono=(.5, .4, .1), con=2.3, piv=.56, exp=-.35), dict(blur=.17, blurMask=2, vignette=.75, vignetteStart=.2, grain=.05, scan=.15, scanCount=340))
f(M, "Newsprint", dict(mono=(.3, .5, .2), con=1.5, fade=.17, white=.88, hi=(.03, .015, -.05), sh=(.01, .01, .0)), dict(scan=.42, scanCount=120, grain=.05, grainSize=2.2))
f(M, "Toner", dict(mono=(.2, .3, .5), con=3.6, piv=.42, exp=.15), dict(grain=.14, grainSize=1.8))
f(M, "Graphite", dict(mono=(.25, .6, .15), con=.78, fade=.12, white=.80, sh=(-.01, 0, .025)), dict(diffusion=.35, grain=.045, vignette=.25))
f(M, "Static Veil", dict(mono=(.4, .45, .15), con=1.05, exp=.25), dict(grain=.21, grainSize=1.0, scan=.3, scanCount=210, scanJitter=.012))
f(M, "Silver Drift", dict(mono=(.6, .35, .05), con=1.3, sh=(-.01, .0, .03), hi=(-.03, .0, .03)), dict(blur=.055, blurMask=0, bloom=.55, bloomThreshold=.55, grain=.03))
f(M, "Signal Loss", dict(mono=(.35, .5, .15), con=1.9, piv=.4), dict(scan=.75, scanCount=90, scanJitter=.05, blur=.05, grain=.10, grainSize=1.6))
f(M, "Chalk", dict(mono=(.7, .3, .0), exp=.75, con=.95, fade=.06), dict(diffusion=.75, bloom=.35, grain=.07, grainSize=1.5))

D = "Flash Dream"
f(D, "Pearl", dict(exp=-.25, con=1.2, sat=.72, sh=(.0, .005, .018), hi=(.03, .0, -.035), fade=.05), dict(diffusion=.5, bloom=.5, halation=.35, vignette=.5, blur=.02, blurMask=1, grain=.022))
f(D, "Night Bloom", dict(exp=-.75, con=1.35, sat=.95, sh=(.03, -.005, .05), hi=(.03, -.02, .02)), dict(bloom=1.25, bloomThreshold=.45, diffusion=.35, vignette=.65, grain=.025))
f(D, "Velvet Rope", dict(exp=-.55, con=1.5, sat=1.12, sh=(.055, .0, .012), hi=(.03, -.03, -.06), hue=dict(r=(-6, 1.35, -.03))), dict(halation=.9, halationColor=(1, .15, .12), vignette=.8, vignetteStart=.22, grain=.03))
f(D, "Cold Flash", dict(exp=.3, con=1.55, sat=.62, temp=-.30, sh=(-.01, .01, .045), hi=(-.03, .01, .03)), dict(bloom=.28, vignette=.85, vignetteStart=.18, grain=.035, chroma=.0025))
f(D, "Rosewater", dict(exp=.2, con=.88, sat=.8, tint=.13, fade=.10, hi=(.05, -.025, .01), sh=(.045, .015, .04)), dict(diffusion=.85, bloom=.35, grain=.02))
f(D, "Mirrorball", dict(exp=-.3, con=1.3, sat=1.15, hue=dict(b=(18, 1.4, 0), y=(-12, 1.1, 0))), dict(chroma=.011, bloom=.85, bloomThreshold=.55, blur=.035, blurMask=1, blurAngle=.6, vignette=.35, grain=.02))
f(D, "Champagne", dict(exp=.12, con=1.02, sat=.58, temp=.16, fade=.07, hi=(.035, .015, -.075), sh=(.035, .02, 0)), dict(bloom=.7, diffusion=.4, halation=.25, halationColor=(1, .7, .35), vignette=.28, grain=.045, grainSize=1.3))
f(D, "Strobe Milk", dict(exp=.8, con=1.15, sat=.45, white=.97, fade=.03, sh=(.0, .0, .03)), dict(diffusion=.6, bloom=.85, blur=.045, blurMask=1, vignette=.3, grain=.015))
f(D, "Midnight Satin", dict(exp=-1.0, con=1.12, sat=.8, temp=-.22, sh=(.0, .02, .075), hi=(.0, .0, .05), fade=.03), dict(bloom=.6, bloomThreshold=.4, diffusion=.3, vignette=.45, grain=.05))
f(D, "Neon Breath", dict(exp=-.35, con=1.22, sat=1.35, sh=(.045, -.02, .11), hi=(.05, -.05, .06), hue=dict(g=(38, 1.0, -.04), o=(-22, 1.2, 0), y=(-30, 1.0, 0))), dict(halation=1.0, halationColor=(1, .1, .55), bloom=.5, chroma=.004, vignette=.4, grain=.03))

R = "Motion Film"
f(R, "Umber Room", dict(exp=-.45, con=1.38, sat=.82, temp=.14, sh=(.045, .018, -.012), hi=(.03, .0, -.06), hue=dict(b=(-14, .6, 0), g=(-22, .6, -.03))), dict(vignette=.55, diffusion=.22, grain=.04))
f(R, "Slow Pan", dict(con=1.1, sat=.85, fade=.05, sh=(.01, .02, .02)), dict(blur=.042, blurMask=0, grain=.035))
f(R, "Curtain Call", dict(exp=-.9, con=1.75, sat=1.18, temp=.22, piv=.4, sh=(.03, -.01, .01), hi=(.05, .0, -.08)), dict(vignette=.9, vignetteStart=.12, halation=.45, grain=.035))
f(R, "Tungsten Alley", dict(exp=-.2, con=1.25, sat=1.1, sh=(-.03, .035, .05), hi=(.07, .01, -.12), hue=dict(b=(-30, 1.1, 0), g=(28, .8, -.02))), dict(halation=.7, vignette=.35, grain=.04))
f(R, "Blue Hour Cut", dict(exp=-.3, con=1.12, sat=.7, temp=-.42, sh=(.0, .015, .07), hi=(-.01, .01, .02), fade=.04), dict(diffusion=.18, vignette=.25, grain=.035))
f(R, "Matinee", dict(exp=.22, con=.85, sat=.92, fade=.14, white=.93, sh=(.05, .015, -.01), hi=(.02, .015, -.05), hue=dict(b=(-25, .75, .02))), dict(grain=.075, grainSize=1.7, grainColor=.4, vignette=.2, leak=.18, leakKind=1, leakPos=(.0, .5)))
f(R, "Shutter Drag", dict(exp=-.1, con=1.3, sat=1.05, sh=(.02, .0, .03)), dict(blur=.14, blurMask=1, blurAngle=-.35, bloom=.35, grain=.03, vignette=.2))
f(R, "Smoke Break", dict(con=.72, sat=.42, fade=.20, white=.86, sh=(.0, .015, .0), hi=(.01, .01, -.03)), dict(diffusion=.6, grain=.06, grainSize=1.4))
f(R, "Cyan Stair", dict(exp=.05, con=1.28, sat=.88, sh=(-.06, .035, .05), mid=(-.03, .015, .01), hi=(.02, .02, -.03), hue=dict(r=(12, 1.15, 0), b=(-34, .9, 0))), dict(grain=.03, vignette=.22))
f(R, "End Credits", dict(exp=-.25, con=2.0, sat=.28, piv=.42, hi=(.02, .01, -.03)), dict(grain=.09, grainSize=1.2, vignette=.4, scan=.0))

W = "Meadow"
f(W, "Daisy Chain", dict(exp=.18, con=.95, sat=1.12, temp=.08, sh=(-.01, .05, .05), hi=(.02, .03, -.10), fade=.05, hue=dict(g=(-12, 1.2, .02), y=(4, 1.15, .02))), dict(diffusion=.35, bloom=.25, grain=.03))
f(W, "Clover", dict(exp=-.2, con=1.25, sat=1.12, sh=(-.02, .025, .0), hue=dict(g=(4, 1.0, -.05), y=(14, .9, -.03))), dict(vignette=.35, grain=.02))
f(W, "Sunfleck", dict(exp=.05, con=1.15, sat=1.0, temp=.18, sh=(.0, .025, .0), hi=(.03, .02, -.09), hue=dict(g=(-24, 1.0, 0))), dict(leak=.75, leakKind=2, leakPos=(1.05, -.1), leakColor=(1, .92, .55), bloom=.4, grain=.02))
f(W, "Wild Mint", dict(exp=.25, con=.9, sat=.78, temp=-.14, tint=-.10, sh=(-.01, .05, .055), hi=(-.03, .03, .01), fade=.08, hue=dict(g=(26, .9, .03), y=(26, .7, .02))), dict(diffusion=.3, grain=.025))
f(W, "Dew Point", dict(exp=.55, con=.78, sat=.65, temp=-.08, fade=.12, sh=(.0, .02, .05), hi=(-.01, .01, .02)), dict(diffusion=.9, bloom=.3, grain=.015))
f(W, "Haymaker", dict(exp=.1, con=1.12, sat=.95, temp=.26, sh=(.035, .025, -.02), hi=(.03, .015, -.13), hue=dict(g=(-46, .95, .02), y=(-12, 1.1, 0))), dict(grain=.05, grainSize=1.4, vignette=.2))
f(W, "Canopy", dict(exp=-.65, con=1.32, sat=.85, sh=(-.015, .03, .02), hi=(.03, .035, -.08), hue=dict(g=(6, 1.05, -.06))), dict(bloom=.75, bloomThreshold=.5, vignette=.6, leak=.3, leakKind=2, leakPos=(.1, -.15), leakColor=(.9, 1, .6), grain=.03))
f(W, "Spring Haze", dict(exp=.42, con=.82, sat=.92, tint=.06, fade=.09, sh=(.04, .03, .05), hi=(.04, .0, -.03), hue=dict(g=(-14, .8, .05), m=(0, 1.3, 0), r=(-8, 1.2, .02))), dict(diffusion=.65, leak=.4, leakKind=0, leakPos=(.0, .0), leakColor=(1, .72, .62), grain=.02))
f(W, "Dragonfly", dict(exp=-.1, con=1.2, sat=1.18, sh=(-.05, .02, .08), hi=(.03, .02, -.05), hue=dict(g=(30, .78, -.02), b=(-18, 1.35, 0), y=(10, 1.1, 0))), dict(chroma=.005, grain=.025, vignette=.25))
f(W, "Orchard", dict(exp=.0, con=1.08, sat=.72, fade=.10, white=.92, sh=(.03, .035, .01), hi=(.02, .01, -.06), hue=dict(g=(-6, .6, -.02), r=(4, 1.6, 0), o=(-4, 1.2, 0))), dict(grain=.075, grainSize=1.5, grainColor=.3, vignette=.25))

H = "Honey Rose"
f(H, "Honeycomb", dict(exp=-.05, con=1.18, sat=1.12, temp=.28, sh=(.055, .015, -.02), hi=(.06, -.015, -.16), hue=dict(b=(38, .8, .02), g=(-36, .8, -.02), y=(-10, 1, 0))), dict(diffusion=.6, halation=.4, vignette=.3, grain=.025))
f(H, "Tea Rose", dict(exp=.1, con=1.08, sat=.98, tint=.07, temp=.12, sh=(.055, .02, .025), hi=(.04, -.01, -.05), fade=.06, hue=dict(r=(-10, 1.15, .02), g=(-10, .55, 0))), dict(diffusion=.7, bloom=.2, grain=.02))
f(H, "Apricot", dict(exp=.4, con=.98, sat=1.0, temp=.22, tint=.05, sh=(.07, .025, .0), hi=(.03, -.015, -.10), hue=dict(y=(-24, 1.0, .02), g=(-34, .7, .03))), dict(diffusion=.4, bloom=.5, grain=.03))
f(H, "Amber Jar", dict(exp=-.6, con=1.42, sat=1.18, temp=.42, sh=(.06, .005, -.03), hi=(.07, -.03, -.22), hue=dict(b=(50, .5, 0), g=(-26, .8, 0), y=(-12, 1, 0))), dict(vignette=.6, halation=.35, grain=.03))
f(H, "Silk Slip", dict(exp=.32, con=1.0, sat=.5, tint=.05, sh=(.045, .015, .035), hi=(.015, .0, .02), fade=.05), dict(diffusion=1.0, bloom=.45, grain=.012))
f(H, "Old Letter", dict(exp=.08, con=.82, sat=.38, temp=.20, fade=.18, white=.88, sh=(.045, .02, -.02), hi=(.03, .01, -.10)), dict(grain=.085, grainSize=1.8, vignette=.35))
f(H, "Candle Room", dict(exp=-.95, con=1.28, sat=.95, temp=.36, sh=(.05, .012, .0), hi=(.08, -.01, -.14), fade=.03, hue=dict(g=(-24, .7, 0))), dict(bloom=1.1, bloomThreshold=.4, halation=.6, vignette=.6, vignetteStart=.25, grain=.05))
f(H, "Saffron Milk", dict(exp=.62, con=.86, sat=.78, temp=.30, fade=.07, sh=(.055, .025, .0), hi=(.04, -.015, -.12), white=.98, hue=dict(g=(-20, .7, 0))), dict(diffusion=.8, bloom=.55, grain=.02))
f(H, "Copper Bloom", dict(exp=-.2, con=1.32, sat=.98, temp=.16, tint=.10, sh=(.08, .0, .02), mid=(.03, -.01, -.02), hi=(.04, -.03, -.10), hue=dict(g=(-52, .6, -.03), y=(-34, 1.0, 0), b=(44, .7, 0))), dict(halation=.75, halationColor=(1, .28, .18), diffusion=.3, vignette=.3, grain=.035))
f(H, "Lace", dict(exp=.3, con=1.12, sat=.72, sh=(.045, .02, .06), hi=(.01, -.01, .055), hue=dict(y=(-14, 1.5, .01), o=(0, 1.4, 0), g=(-8, .7, 0))), dict(diffusion=.5, bloom=.25, grain=.02, vignette=.12))

S = "Golden Hour"
f(S, "Low Sun", dict(exp=.05, con=1.08, sat=1.05, temp=.32, sh=(.06, .01, .015), hi=(.06, -.035, -.12), fade=.04, hue=dict(y=(-22, 1.1, 0), g=(-16, .9, 0))), dict(leak=.55, leakKind=0, leakPos=(.95, .25), leakColor=(1, .58, .2), bloom=.4, grain=.03))
f(S, "Wheat", dict(exp=.28, con=.9, sat=.72, temp=.24, fade=.08, sh=(.035, .025, .0), hi=(.04, .0, -.09), hue=dict(g=(-38, .7, .02))), dict(grain=.045, grainSize=1.3, bloom=.2))
f(S, "Ember Sky", dict(exp=-.35, con=1.45, sat=1.35, temp=.20, sh=(.05, -.01, .035), hi=(.05, -.02, -.14), hue=dict(o=(-14, 1.2, 0), y=(-24, 1.15, 0), b=(22, 1.1, -.02))), dict(halation=.6, vignette=.4, grain=.03))
f(S, "Sunflare", dict(exp=.3, con=.92, sat=.95, temp=.24, fade=.10, sh=(.07, .02, .015), hi=(.05, -.02, -.09), hue=dict(y=(-16, 1, 0))), dict(leak=.95, leakKind=2, leakPos=(.75, .15), leakColor=(1, .72, .34), bloom=.85, bloomThreshold=.5, grain=.02))
f(S, "Lens Kiss", dict(exp=.15, con=1.0, sat=.9, temp=.14, sh=(.04, .01, .03), hi=(.03, .0, -.04)), dict(leak=.95, leakKind=1, leakPos=(.97, .5), leakColor=(1, .32, .14), diffusion=.35, chroma=.004, grain=.035))
f(S, "Terracotta", dict(exp=-.1, con=1.2, sat=.85, temp=.18, tint=.04, sh=(.065, .015, -.005), mid=(.025, .0, -.015), hi=(.02, -.01, -.08), hue=dict(b=(-40, .8, 0), g=(-40, .65, -.03), o=(-10, 1.15, -.02))), dict(grain=.05, vignette=.28))
f(S, "Lilac Dusk", dict(exp=.05, con=.95, sat=.85, tint=.17, temp=-.02, sh=(.045, .0, .08), hi=(.05, -.01, -.02), fade=.06, hue=dict(b=(24, 1.25, .02), y=(-28, 1.1, 0))), dict(bloom=.4, diffusion=.3, leak=.28, leakKind=0, leakPos=(.5, 1.0), leakColor=(.75, .4, .9), grain=.025))
f(S, "Backlit", dict(exp=-.5, con=1.0, sat=.88, temp=.26, fade=.11, sh=(.05, .02, .0), hi=(.08, -.02, -.09), hue=dict(y=(-20, 1.1, 0))), dict(bloom=.95, bloomThreshold=.6, halation=.85, halationColor=(1, .5, .18), diffusion=.3, grain=.035))
f(S, "Rust Cloud", dict(exp=-.15, con=1.1, sat=.55, temp=.12, sh=(.02, .02, .04), hi=(.045, .0, -.06), fade=.07, hue=dict(o=(-12, 1.6, 0), r=(0, 1.4, 0))), dict(grain=.09, grainSize=1.4, vignette=.35))
f(S, "Afterglow", dict(exp=.3, con=.85, sat=1.1, temp=.10, tint=.12, sh=(.08, .01, .07), hi=(.04, .0, -.09), fade=.09, hue=dict(y=(-30, 1.1, 0), g=(-30, .8, 0))), dict(diffusion=.55, halation=.45, halationColor=(1, .35, .3), bloom=.45, leak=.3, leakKind=0, leakPos=(.1, .9), leakColor=(1, .4, .45), grain=.02))

# ---------------------------------------------------------------- colour maths
def lin(x): return np.where(x <= .04045, x / 12.92, ((x + .055) / 1.055) ** 2.4)
def enc(x):
    x = np.clip(x, 0, None); return np.where(x <= .0031308, x * 12.92, 1.055 * x ** (1 / 2.4) - .055)
M1 = np.array([[.4122214708, .5363325363, .0514459929], [.2119034982, .6806995451, .1073969566], [.0883024619, .2817188376, .6299787005]])
M2 = np.array([[.2104542553, .7936177850, -.0040720468], [1.9779984951, -2.4285922050, .4505937099], [.0259040371, .7827717662, -.8086757660]])
def oklab(l): return np.cbrt(np.clip(l, 0, None) @ M1.T) @ M2.T
def unoklab(o): return ((o @ np.linalg.inv(M2).T) ** 3) @ np.linalg.inv(M1).T

def grade(rgb, g):
    x = lin(rgb) * 2.0 ** g["exp"]
    t, m = g["temp"], g["tint"]
    w = np.array([1 + .55 * t + .25 * m, 1 - .35 * m, 1 - .65 * t + .25 * m]); w /= w @ [.2627, .678, .0593]
    x = x * w
    top = max(x.max(), 1.0)                                  # shoulder: brightest input lands on 1
    x = np.where(x > .7, .7 + .3 * np.tanh((x - .7) * 1.6) / np.tanh((top - .7) * 1.6), x) if top > 1 else x
    lab = oklab(x)
    ch = np.hypot(lab[:, 1], lab[:, 2]); h = np.degrees(np.arctan2(lab[:, 2], lab[:, 1])) % 360
    dh = np.zeros_like(h); k = np.ones_like(h); dl = np.zeros_like(h)
    for s, (a, b, c) in g["hue"].items():
        d = (h - HUES[s] + 180) % 360 - 180; q = np.exp(-.5 * (d / 26) ** 2)
        dh += a * q; k *= 1 + (b - 1) * q; dl += c * q * np.clip(ch / .12, 0, 1)
    ch2 = ch * k * g["sat"]; h2 = np.radians(h + dh)
    lab = np.stack([lab[:, 0] + dl, ch2 * np.cos(h2), ch2 * np.sin(h2)], 1)
    y = np.clip(enc(unoklab(lab)), 0, 1)
    if g["mono"]: y = np.repeat((y @ np.array(g["mono"]))[:, None], 3, 1)
    # filmic S curve through the pivot, endpoints fixed
    p, c = g["piv"], g["con"]
    if c >= 1:
        y = np.where(y < p, p * (y / p) ** c, 1 - (1 - p) * ((1 - y) / (1 - p)) ** c)
    else:
        y = p + (y - p) * c + (1 - c) * .5 * (y - p) * np.abs(y - p) * 2
    L = (y @ np.array([.2627, .678, .0593]))[:, None]
    y = y + np.array(g["sh"]) * (1 - L) ** 2.2 * 1.6 + np.array(g["mid"]) * 4 * L * (1 - L) + np.array(g["hi"]) * L ** 1.6 * 1.25
    return np.clip(y, 0, 1)

def curve(g):
    x = np.linspace(0, 1, 256); pts = g["curve"]
    y = np.interp(x, [a for a, _ in pts], [b for _, b in pts])
    lo, hi = g["fade"] * .8, g["white"]
    return np.clip(lo + (hi - lo) * y, 0, 1)

def main():
    for d in ("filters", "luts"):
        shutil.rmtree(os.path.join(OUT, d), ignore_errors=True); os.makedirs(os.path.join(OUT, d))
    a = np.linspace(0, 1, N); b, gg, r = np.meshgrid(a, a, a, indexing="ij")
    grid = np.stack([r.ravel(), gg.ravel(), b.ravel()], 1)
    order = []
    for fam, name, g, e in F:
        fid = f"{fam} {name}".lower().replace(" ", "_")
        u16 = lambda v: np.round(np.clip(v, 0, 1) * 65535).astype("<u2").tobytes()
        cv = np.repeat(curve(g)[:, None], 3, 1)
        with open(os.path.join(OUT, "luts", fid + ".lut"), "wb") as o:
            o.write(b"KLUT" + struct.pack("<H", N) + u16(cv) + u16(grade(grid, g)))
        grade_json = {k: v for k, v in g.items() if v != G0[k] or k in ("exp", "con", "sat")}
        json.dump(dict(id=fid, name=name, family=fam, lut=f"luts/{fid}.lut", grade=grade_json, effects=e),
                  open(os.path.join(OUT, "filters", fid + ".json"), "w"), indent=1)
        order.append(fid)
    json.dump(order, open(os.path.join(OUT, "filters", "index.json"), "w"), indent=0)
    fams = {}
    for x in F: fams.setdefault(x[0], []).append(x[1])
    assert len(F) == 60 and all(len(set(v)) == 10 for v in fams.values()), {k: len(v) for k, v in fams.items()}
    print("wrote", len(F), "filters:", {k: len(v) for k, v in fams.items()})

if __name__ == "__main__": main()

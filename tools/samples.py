"""Original procedural test scenes, so the contact sheet needs no third-party photos."""
import numpy as np
from PIL import Image, ImageDraw, ImageFilter
W, H = 768, 1024
def ramp(stops, h=H, w=W):
    y = np.linspace(0, 1, h); a = np.stack([np.interp(y, [s[0] for s in stops], [s[1][i] for s in stops]) for i in range(3)], 1)
    return np.repeat(a[:, None], w, 1)
def glow(a, x, y, r, col, k):
    yy, xx = np.mgrid[0:H, 0:W]; g = np.exp(-((xx - x) ** 2 + (yy - y) ** 2) / (2 * r * r))[..., None]
    return a + g * np.array(col) * k
def im(a): return Image.fromarray(np.clip(a, 0, 255).astype("u1"))
def flower(d, x, y, s, col, r, ce=(222, 160, 40)):
    a0 = r.uniform(0, 6)
    for i in range(14):
        a = a0 + i * 6.2832 / 14; cx, cy = x + np.cos(a) * s * .6, y + np.sin(a) * s * .55; q = s * .28; sh = r.uniform(.82, 1)
        d.ellipse([cx - q, cy - q, cx + q, cy + q], fill=tuple(int(c * sh) for c in col))
    d.ellipse([x - s * .27, y - s * .27, x + s * .27, y + s * .25], fill=ce)
def meadow():
    r = np.random.default_rng(4); a = ramp([(0, (92, 132, 178)), (.35, (190, 205, 210)), (.52, (240, 222, 190)), (1, (240, 222, 190))])
    a = glow(a, 540, 430, 90, (255, 240, 190), .6); i = im(a); d = ImageDraw.Draw(i)
    for y, c, k in ((540, (118, 142, 136), 26), (590, (84, 116, 84), 34)):
        d.polygon([(0, H)] + [(x, y + np.sin(x / 110 + k) * k) for x in range(0, W + 8, 8)] + [(W, H)], fill=c)
    i = i.filter(ImageFilter.GaussianBlur(2)); d = ImageDraw.Draw(i); d.rectangle([0, 650, W, H], fill=(58, 86, 40))
    for _ in range(6000):
        y = r.uniform(645, H + 30); x = r.uniform(0, W); h = 14 + (y - 640) * .2; g = r.uniform(.5, 1.25)
        d.line([x, y, x + r.normal(0, h * .3), y - h], fill=tuple(int(c * g) for c in (98, 134, 52)), width=1 + int((y - 640) / 170))
    for _ in range(60):
        y = r.uniform(680, 1010); flower(d, r.uniform(0, W), y, 5 + (y - 670) * .07, (250, 248, 240) if r.random() < .75 else (226, 130, 150), r)
    for x, y, s in ((150, 800, 46), (330, 900, 52), (600, 850, 60)): flower(d, x, y, s, (252, 250, 244), r)
    return i
def night():
    r = np.random.default_rng(8); a = ramp([(0, (20, 21, 26)), (1, (38, 32, 34))])
    for _ in range(34): a = glow(a, r.uniform(0, W), r.uniform(60, 620), r.uniform(6, 20), [(255, 190, 110), (120, 160, 255), (255, 90, 90)][r.integers(3)], r.uniform(.25, .75))
    a = glow(a, 470, 330, 150, (255, 232, 200), .55); i = im(a).filter(ImageFilter.GaussianBlur(3)); d = ImageDraw.Draw(i)
    d.ellipse([318, 292, 602, 640], fill=(250, 214, 170)); d.ellipse([326, 302, 594, 648], fill=(44, 30, 26))
    d.polygon([(330, 480), (310, 860), (420, 900), (470, 600)], fill=(40, 27, 24)); d.polygon([(560, 480), (640, 900), (520, 900), (480, 600)], fill=(40, 27, 24))
    d.ellipse([352, 372, 512, 612], fill=(206, 152, 122)); d.ellipse([352, 380, 470, 600], fill=(224, 172, 142)); d.rectangle([410, 580, 480, 690], fill=(188, 134, 106))
    d.polygon([(200, H), (270, 730), (420, 670), (560, 690), (690, 800), (720, H)], fill=(196, 190, 184)); d.polygon([(420, 670), (560, 690), (690, 800), (720, H), (480, H)], fill=(142, 136, 136))
    return i.filter(ImageFilter.GaussianBlur(2.2))
def window():
    r = np.random.default_rng(3); yy, xx = np.mgrid[0:H, 0:W]; a = ramp([(0, (92, 78, 70)), (.68, (70, 58, 52)), (.69, (112, 78, 52)), (1, (84, 56, 38))])
    beam = ((xx * .5 + yy > 330) & (xx * .5 + yy < 760) & ((xx + yy * .1) % 210 > 26)).astype(float)
    beam = np.asarray(Image.fromarray((beam * 255).astype("u1")).filter(ImageFilter.GaussianBlur(9)), float) / 255
    a = a * (1 + beam[..., None] * np.array([1.75, 1.45, 1.05])); i = im(a); d = ImageDraw.Draw(i)
    d.ellipse([290, 600, 480, 880], fill=(116, 142, 160)); d.rectangle([345, 560, 425, 640], fill=(116, 142, 160)); d.ellipse([305, 620, 370, 850], fill=(176, 200, 212))
    for x, y, c in ((300, 420, (238, 178, 88)), (400, 340, (244, 196, 104)), (490, 430, (226, 120, 110)), (370, 480, (246, 206, 130)), (450, 520, (214, 98, 96))):
        d.line([385, 580, x, y], fill=(66, 92, 48), width=8); flower(d, x, y, 62, c, r, (190, 110, 40))
    for x, y in ((250, 520), (540, 540), (330, 560)): d.ellipse([x - 44, y - 18, x + 44, y + 18], fill=(76, 108, 58))
    d.ellipse([560, 800, 660, 890], fill=(196, 62, 48)); d.ellipse([110, 830, 210, 915], fill=(226, 168, 52))
    return i.filter(ImageFilter.GaussianBlur(1.6))
def chart():
    i = im(ramp([(0, (0, 0, 0)), (1, (0, 0, 0))])); d = ImageDraw.Draw(i)
    cc = "735244 c29682 627a9d 576c43 8580b1 67bdaa d67e2c 505ba6 c15a63 5e3c6c 9dbc40 e0a32e 383d96 469449 af363c e7c71f bb5695 0885a1 f3f3f2 c8c8c8 a0a0a0 7a7a79 555555 343434".split()
    for k, c in enumerate(cc):
        x, y = k % 4, k // 4; d.rectangle([x * 192, y * 128, x * 192 + 188, y * 128 + 124], fill="#" + c)
    a = np.asarray(i, float).copy(); g = np.linspace(0, 255, W)
    for k, m in enumerate(((1, 1, 1), (1, .3, .2), (.95, .7, .55), (.3, .8, .3), (.3, .45, 1), (1, .85, .2), (1, 1, 1), (.6, .45, .38))): a[770 + k * 32:800 + k * 32] = (g[:, None] * np.array(m))[None]
    return im(a)
SCENES = dict(meadow=meadow, night=night, window=window, chart=chart)

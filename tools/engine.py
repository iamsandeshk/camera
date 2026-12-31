"""Runs the app's own shader files on a headless GLES-compatible context (Mesa llvmpipe works)."""
import json, math, os, struct
import moderngl, numpy as np

ASSETS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "app/src/main/assets")
def text(p): return open(os.path.join(ASSETS, p)).read()

class Engine:
    PROXY = 512
    def __init__(self):
        self.c = moderngl.create_standalone_context(backend="egl")
        v = text("shaders/quad.vert"); self.p = {}
        for n in ("copy", "bright", "gauss", "film"):
            self.p[n] = self.c.program(vertex_shader=v, fragment_shader=text(f"shaders/{n}.frag"))
        self.p["film16"] = self.c.program(vertex_shader=v, fragment_shader=text("shaders/film.frag").replace("#version 300 es", "#version 300 es\n#define OUT16"))
        self.vao = {n: self.c.vertex_array(p, []) for n, p in self.p.items()}
        self.luts = {}
        self.order = json.loads(text("filters/index.json"))
        self.filters = {i: json.loads(text(f"filters/{i}.json")) for i in self.order}

    def tex(self, a, mip=False):
        dt = "f1" if a.dtype == np.uint8 else "f2"
        t = self.c.texture((a.shape[1], a.shape[0]), 3, a.astype("u1" if dt == "f1" else "f2").tobytes(), dtype=dt, alignment=1)
        t.repeat_x = t.repeat_y = False; t.filter = (moderngl.LINEAR, moderngl.LINEAR)
        if mip: t.build_mipmaps(); t.filter = (moderngl.LINEAR_MIPMAP_LINEAR, moderngl.LINEAR)
        return t
    def _set(self, p, **kw):
        for k, v in kw.items():
            if k in p: p[k].value = v
    def _pass(self, name, src, w, h, **kw):
        t = self.c.texture((w, h), 4, dtype="f2"); t.repeat_x = t.repeat_y = False
        fb = self.c.framebuffer([t]); fb.use(); self.c.viewport = (0, 0, w, h)
        src.use(0); self._set(self.p[name], uSrc=0, **kw); self.vao[name].render(moderngl.TRIANGLES, 3); fb.release()
        return t
    def blur(self, src, w, h, sigma):
        a = self._pass("gauss", src, w, h, uStep=(1 / w, 0), uSigma=sigma)
        b = self._pass("gauss", a, w, h, uStep=(0, 1 / h), uSigma=sigma); a.release(); return b
    def glow(self, img, e):
        """Same three maps as GlowMaps.kt."""
        H, W = img.shape[:2]; s = min(W, H); k = self.PROXY / s
        pw, ph = round(W * k), round(H * k)
        t = self.tex(img, True)
        px = self._pass("copy", t, pw, ph, uLod=max(0, math.log2(1 / k)))
        soft = self.blur(px, pw, ph, .009 * self.PROXY)
        br = self._pass("bright", px, pw // 2, ph // 2, uThreshold=e["bloomThreshold"])
        halo = self.blur(br, pw // 2, ph // 2, .016 * self.PROXY / 2)
        b4 = self._pass("copy", halo, pw // 4, ph // 4, uLod=0)
        bloom = self.blur(b4, pw // 4, ph // 4, .06 * self.PROXY / 4)
        for x in (t, px, br, b4): x.release()
        return soft, halo, bloom
    def lut(self, fid):
        if fid not in self.luts:
            d = open(os.path.join(ASSETS, self.filters[fid]["lut"]), "rb").read(); n = struct.unpack("<H", d[4:6])[0]
            v = np.frombuffer(d[6:], "<u2").astype("f4") / 65535
            cv = self.c.texture((256, 1), 3, v[:768].astype("f2").tobytes(), dtype="f2", alignment=1); cv.repeat_x = cv.repeat_y = False
            l3 = self.c.texture3d((n,) * 3, 3, v[768:].astype("f2").tobytes(), dtype="f2", alignment=1)
            l3.repeat_x = l3.repeat_y = l3.repeat_z = False
            self.luts[fid] = (n, cv, l3)
        return self.luts[fid]
    @staticmethod
    def margin(e, s, blur=1.0):
        return int(math.ceil(s * (e["blur"] * blur / 2 + e["scanJitter"] * 2 + abs(e["chroma"]) * 1.8))) + 3
    def render(self, img, fid, strength=1, grain=1, glow=1, blur=1, tile=None, bits=8, glow_maps=None):
        e = self.filters[fid]["effects"]; H, W = img.shape[:2]; s = min(W, H)
        maps = glow_maps or self.glow(img, e); n, cv, l3 = self.lut(fid)
        p = self.p["film16" if bits == 16 else "film"]; vao = self.vao["film16" if bits == 16 else "film"]
        out = np.zeros((H, W, 3), "u2" if bits == 16 else "u1"); T = tile or max(W, H); m = self.margin(e, s, blur)
        for y in range(0, H, T):
            for x in range(0, W, T):
                w, h = min(T, W - x), min(T, H - y)
                x0, y0, x1, y1 = max(0, x - m), max(0, y - m), min(W, x + w + m), min(H, y + h + m)
                t = self.tex(np.ascontiguousarray(img[y0:y1, x0:x1]))
                rt = self.c.texture((w, h), 4, dtype="u2" if bits == 16 else "f1"); fb = self.c.framebuffer([rt]); fb.use(); self.c.viewport = (0, 0, w, h)
                for i, q in enumerate((t, *maps, l3, cv)): q.use(i)
                self._set(p, uTile=0, uSoft=1, uHalo=2, uBloom=3, uLut=4, uCurve=5, uTileOrigin=(x0, y0), uTileSize=(x1 - x0, y1 - y0),
                    uFull=(W, H), uOutOrigin=(x, y), uLutSize=float(n), uStrength=strength, uGrain=e["grain"] * grain, uGrainSize=e["grainSize"],
                    uGrainColor=e["grainColor"], uHalation=e["halation"] * glow, uHalationColor=tuple(e["halationColor"]), uBloomAmt=e["bloom"] * glow,
                    uDiffusion=min(1, e["diffusion"] * glow), uVignette=e["vignette"], uVignetteStart=e["vignetteStart"], uLeak=e["leak"],
                    uLeakKind=float(e["leakKind"]), uLeakColor=tuple(e["leakColor"]), uLeakPos=tuple(e["leakPos"]), uScan=e["scan"],
                    uScanCount=float(e["scanCount"]), uScanJitter=e["scanJitter"], uChroma=e["chroma"], uBlurLen=e["blur"] * blur,
                    uBlurAngle=e["blurAngle"], uBlurMask=float(e["blurMask"]), uDither=1 / 255 if bits == 8 else 0.)
                vao.render(moderngl.TRIANGLES, 3)
                a = np.frombuffer(rt.read(alignment=1), out.dtype).reshape(h, w, 4)[..., :3]; out[y:y + h, x:x + w] = a
                for q in (t, rt, fb): q.release()
        if not glow_maps:
            for q in maps: q.release()
        return out

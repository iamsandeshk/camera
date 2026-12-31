#version 300 es
// The whole look in one pass. Every distance is a fraction of the image's short side and every
// pattern is a function of image position only, so a small preview, the full-size photo, and any
// tile of the full-size photo all evaluate the same picture.
precision highp float;
precision highp int;
precision highp sampler3D;

uniform sampler2D uTile;        // piece of the image at native resolution (plus margin)
uniform vec2 uTileOrigin;       // image position of that piece's first texel
uniform vec2 uTileSize;
uniform vec2 uFull;             // upright image size in pixels
uniform vec2 uOutOrigin;        // image position of this render target's first pixel

uniform sampler2D uSoft;        // whole image, lightly blurred
uniform sampler2D uHalo;        // whole image, blurred highlights
uniform sampler2D uBloom;       // whole image, widely blurred highlights
uniform sampler3D uLut;
uniform sampler2D uCurve;
uniform float uLutSize;

uniform float uStrength;
uniform float uGrain, uGrainSize, uGrainColor;
uniform float uHalation;
uniform vec3 uHalationColor;
uniform float uBloomAmt;
uniform float uDiffusion;
uniform float uVignette, uVignetteStart;
uniform float uLeak, uLeakKind;
uniform vec3 uLeakColor;
uniform vec2 uLeakPos;
uniform float uScan, uScanCount, uScanJitter;
uniform float uChroma;
uniform float uBlurLen, uBlurAngle, uBlurMask;
uniform float uDither;          // 1/255 for 8-bit targets, 0 for 16-bit

#ifdef OUT16
out highp uvec4 oColor;
#else
out vec4 oColor;
#endif

uint mixBits(uint x) {
    x ^= x >> 16; x *= 0x7feb352du;
    x ^= x >> 15; x *= 0x846ca68bu;
    return x ^ (x >> 16);
}
float hash(ivec2 p, int k) {
    uint h = mixBits(uint(p.x) + 0x9e3779b9u * mixBits(uint(p.y) + 0x85ebca6bu * uint(k + 1)));
    return float(h >> 8) / 16777216.0;
}
// Band-limited lattice noise, about unit variance.
float noise(vec2 p, int k) {
    vec2 f = fract(p);
    ivec2 i = ivec2(floor(p));
    f = f * f * (3.0 - 2.0 * f);
    float a = mix(hash(i, k), hash(i + ivec2(1, 0), k), f.x);
    float b = mix(hash(i + ivec2(0, 1), k), hash(i + ivec2(1, 1), k), f.x);
    return (mix(a, b, f.y) - 0.5) * 5.2;
}
vec3 src(vec2 p) { return texture(uTile, (p - uTileOrigin) / uTileSize).rgb; }
vec3 srcSplit(vec2 p, vec2 d) { return vec3(src(p + d).r, src(p).g, src(p - d).b); }
vec3 screenMix(vec3 a, vec3 b) { return a + b - a * b; }

void main() {
    vec2 p = uOutOrigin + gl_FragCoord.xy;
    vec2 uv = p / uFull;
    float s = min(uFull.x, uFull.y);
    vec2 centred = (p - 0.5 * uFull) / s;           // short side spans -0.5..0.5
    vec3 original = src(p);

    // Scanner rows: a fixed number of rows across the image height.
    float row = floor(uv.y * uScanCount);
    float slip = uScanJitter * s * (hash(ivec2(int(row), 7), 11) - 0.5);
    float band = hash(ivec2(int(row / 9.0), 3), 12);
    slip *= 1.0 + 3.0 * step(0.93, band);

    // Motion: even smear, edges only, or growing to the right-hand side.
    float mask = 1.0;
    if (uBlurMask > 1.5) mask = smoothstep(0.42, 0.80, uv.x);
    else if (uBlurMask > 0.5) mask = smoothstep(0.16, 0.62, length(centred));
    float len = uBlurLen * mask * s;
    vec2 dir = vec2(cos(uBlurAngle), sin(uBlurAngle));
    vec2 split = centred * uChroma * 2.0 * s;
    vec3 c;
    if (len > 0.75) {
        c = vec3(0.0);
        float j = hash(ivec2(floor(p / s * 1080.0)), 5) - 0.5;
        for (int i = 0; i < 40; i++) {
            float t = (float(i) + 0.5 + j) / 40.0 - 0.5;
            c += srcSplit(p + dir * (t * len) + vec2(slip, 0.0), split);
        }
        c /= 40.0;
    } else {
        c = srcSplit(p + vec2(slip, 0.0), split);
    }

    // Glass: diffusion, red-orange halation, wide bloom.
    vec3 soft = texture(uSoft, uv).rgb;
    c = mix(c, screenMix(c, soft) * 0.62 + soft * 0.22, uDiffusion);
    c = screenMix(clamp(c, 0.0, 1.0), clamp(texture(uHalo, uv).rgb * uHalationColor * uHalation, 0.0, 1.0));
    c = screenMix(c, clamp(texture(uBloom, uv).rgb * uBloomAmt, 0.0, 1.0));

    // Colour: self-made LUT, then the per-channel curve.
    c = clamp(c, 0.0, 1.0);
    c = texture(uLut, c * ((uLutSize - 1.0) / uLutSize) + 0.5 / uLutSize).rgb;
    vec3 k = clamp(c, 0.0, 1.0) * (255.0 / 256.0) + 0.5 / 256.0;
    c = vec3(texture(uCurve, vec2(k.r, 0.5)).r, texture(uCurve, vec2(k.g, 0.5)).g, texture(uCurve, vec2(k.b, 0.5)).b);

    // Light leaks: 0 = soft corner glow, 1 = vertical film-door bar, 2 = slanted sunbeams.
    if (uLeak > 0.0) {
        float g;
        if (uLeakKind < 0.5) g = exp(-3.4 * dot((uv - uLeakPos), (uv - uLeakPos)) * 2.2);
        else if (uLeakKind < 1.5) g = exp(-pow(abs(uv.x - uLeakPos.x) * 7.0, 1.6)) * (0.65 + 0.35 * sin(uv.y * 5.0 + 1.0));
        else {
            vec2 d = uv - uLeakPos;
            float a = atan(d.y, d.x);
            float rays = 0.5 + 0.13 * noise(vec2(a * 4.0 + 40.0, 0.5), 31) + 0.07 * noise(vec2(a * 11.0 + 80.0, 0.5), 32);
            float r = length(d);
            g = mix(0.75, clamp(rays, 0.0, 1.0), smoothstep(0.02, 0.35, r)) * exp(-1.7 * r);
        }
        c = screenMix(c, clamp(uLeakColor * g * uLeak, 0.0, 1.0));
    }

    float vig = smoothstep(uVignetteStart, uVignetteStart + 0.55, length(centred));
    c *= 1.0 - uVignette * vig;

    float l = dot(c, vec3(0.2627, 0.678, 0.0593));
    if (uScan > 0.0) {
        float wave = 0.5 + 0.5 * cos(6.2831853 * uv.y * uScanCount);
        float dropout = step(0.985, hash(ivec2(int(row), int(floor(uv.x * 14.0))), 13));
        c = c * (1.0 - uScan * wave * (1.0 - 0.55 * l)) + dropout * uScan * 0.35 * (1.0 - l);
    }
    if (uGrain > 0.0) {
        vec2 g = p / s * (1000.0 / uGrainSize);
        float m = 0.75 * noise(g, 1) + 0.45 * noise(g * 0.47 + 17.0, 2);
        vec3 n = vec3(m);
        if (uGrainColor > 0.0) n = mix(n, vec3(noise(g, 3), noise(g, 4), noise(g, 6)), uGrainColor);
        c += n * uGrain * (0.35 + 1.5 * sqrt(max(l, 0.0)) * (1.0 - 0.75 * l));
    }

    c = mix(original, clamp(c, 0.0, 1.0), uStrength);
    c += (hash(ivec2(p), 21) + hash(ivec2(p), 22) - 1.0) * uDither;
#ifdef OUT16
    oColor = uvec4(clamp(c, 0.0, 1.0) * 65535.0 + 0.5, 65535u);
#else
    oColor = vec4(clamp(c, 0.0, 1.0), 1.0);
#endif
}

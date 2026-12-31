#version 300 es
// One direction of a separable Gaussian; sigma is in texels of the source.
precision highp float;
uniform sampler2D uSrc;
uniform vec2 uStep;
uniform float uSigma;
in vec2 vUv;
out vec4 oColor;
void main() {
    int r = int(ceil(uSigma * 2.6));
    vec3 sum = texture(uSrc, vUv).rgb;
    float w = 1.0;
    for (int i = 1; i <= r; i++) {
        float x = float(i);
        float g = exp(-0.5 * x * x / (uSigma * uSigma));
        sum += g * (texture(uSrc, vUv + uStep * x).rgb + texture(uSrc, vUv - uStep * x).rgb);
        w += 2.0 * g;
    }
    oColor = vec4(sum / w, 1.0);
}

#version 300 es
// Keeps highlights only, with a soft knee.
precision highp float;
uniform sampler2D uSrc;
uniform float uThreshold;
in vec2 vUv;
out vec4 oColor;
void main() {
    vec3 c = texture(uSrc, vUv).rgb;
    float l = dot(c, vec3(0.2627, 0.678, 0.0593));
    oColor = vec4(c * smoothstep(uThreshold - 0.18, uThreshold + 0.18, l), 1.0);
}

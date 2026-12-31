#version 300 es
// Mip-filtered copy, used to build the small glow proxy from the scene.
precision highp float;
uniform sampler2D uSrc;
uniform float uLod;
in vec2 vUv;
out vec4 oColor;
void main() { oColor = vec4(textureLod(uSrc, vUv, uLod).rgb, 1.0); }

#version 300 es
// Finished picture -> screen (rows run the other way there), turned to match how the phone is held.
precision highp float;
uniform sampler2D uSrc;
uniform mat3 uMap;
in vec2 vUv;
out vec4 oColor;
void main() { oColor = vec4(texture(uSrc, (uMap * vec3(vUv.x, 1.0 - vUv.y, 1.0)).xy).rgb, 1.0); }

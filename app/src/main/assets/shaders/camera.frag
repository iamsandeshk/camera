#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
// Camera frame -> upright, cropped scene. uMap takes scene position to portrait position.
precision highp float;
uniform samplerExternalOES uSrc;
uniform mat4 uTexMatrix;
uniform mat3 uMap;
in vec2 vUv;
out vec4 oColor;
void main() {
    vec2 p = (uMap * vec3(vUv, 1.0)).xy;
    oColor = vec4(texture(uSrc, (uTexMatrix * vec4(p.x, 1.0 - p.y, 0.0, 1.0)).xy).rgb, 1.0);
}

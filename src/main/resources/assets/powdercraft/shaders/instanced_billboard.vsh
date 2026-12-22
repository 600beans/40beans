#version 150

in vec2 aCorner;
in vec3 aPos;
in vec4 aColBot;
in vec4 aColTop;
in float aScale;
in vec3 aOffset;
in float aFrac;

uniform mat4 uProj;
uniform mat4 uPose;
uniform vec3 uRight;
uniform vec3 uUp;
uniform vec3 uOffScale;
uniform float uFracScale;

out vec4 vColor;

void main() {
    vec3 p = aPos + aOffset * uOffScale + (uRight * aCorner.x + uUp * aCorner.y) * aScale;
    p.y -= aFrac * uFracScale;
    gl_Position = uProj * uPose * vec4(p, 1.0);
    vColor = aCorner.y > 0.0 ? aColTop : aColBot;
}

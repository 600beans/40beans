#version 150

in vec2 aCorner;
in vec3 aPos;
in vec4 aColBot;
in vec4 aColTop;
in float aScale;

uniform mat4 uProj;
uniform mat4 uPose;
uniform vec3 uRight;
uniform vec3 uUp;

out vec4 vColor;

void main() {
    vec3 p = aPos + (uRight * aCorner.x + uUp * aCorner.y) * aScale;
    gl_Position = uProj * uPose * vec4(p, 1.0);
    vColor = aCorner.y > 0.0 ? aColTop : aColBot;
}

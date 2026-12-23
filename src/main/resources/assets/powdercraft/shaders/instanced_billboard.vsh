#version 150

in vec2 aCorner;
in vec3 aPos;
in vec4 aColBot;
in vec4 aColTop;
in float aScale;
in vec3 aOffset;
in float aFrac;
in float aFlags;

uniform mat4 uProj;
uniform mat4 uPose;
uniform vec3 uRight;
uniform vec3 uUp;
uniform vec3 uOffScale;
uniform float uFracScale;

out vec4 vColor;
out vec3 vWorld;
out float vFlags;
out float vMotion;

void main() {
    // Actual drawn displacement from the cell centre: the interpolated previous offset plus
    // the sub-cell fall remainder. Both come from simulation movement data, never estimates.
    vec3 mov = aOffset * uOffScale;
    mov.y -= aFrac * uFracScale;
    float speed = length(mov);

    // Falling stretch: elongate the billboard along the projected motion direction,
    // centred on the voxel. Max 1.25x, approached as the offset grows.
    vec2 basis = vec2(dot(mov, uRight), dot(mov, uUp));
    float bl = length(basis);
    vec2 c2 = aCorner;
    if (bl > 1e-5) {
        vec2 dir = basis / bl;
        float stretch = 1.0 + 0.25 * clamp(speed * 16.0, 0.0, 1.0);
        float along = dot(c2, dir);
        c2 += dir * along * (stretch - 1.0);
    }

    vec3 p = aPos + mov;
    p += (uRight * c2.x + uUp * c2.y) * aScale;
    gl_Position = uProj * uPose * vec4(p, 1.0);

    vColor = aCorner.y > 0.0 ? aColTop : aColBot;
    vWorld = aPos;
    vFlags = aFlags;
    vMotion = clamp(speed * 16.0, 0.0, 1.0);
}

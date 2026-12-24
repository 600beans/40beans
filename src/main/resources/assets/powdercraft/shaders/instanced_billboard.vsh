#version 150

in vec3 aCorner;
in vec3 aPos;
in vec4 aColBot;
in vec4 aColTop;
in float aScale;
in vec3 aOffset;
in float aFrac;
in float aFlags;
in float aStretch;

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
    vec3 mov = aOffset * uOffScale;
    mov.y -= aFrac * uFracScale;
    float speed = length(mov);

    // True 3D unit cube sized to the voxel footprint. uRight/uUp carry the camera axes
    // multiplied by the voxel half-size (the old billboard path scaled by them too), so
    // aScale = 1 reproduces the legacy voxel pixel size at any voxelSize setting.
    float halfExtent = length(uRight) * aScale;
    vec3 c3 = aCorner;
    float stretch = 1.0 + 0.25 * clamp(speed * 16.0, 0.0, 1.0);
    if (aStretch > 1.0001) stretch = max(stretch, aStretch);
    c3.y *= stretch;

    vec3 p = aPos + mov + c3 * halfExtent;
    gl_Position = uProj * uPose * vec4(p, 1.0);

    // Crisp directional face tinting matching GelBlobRenderer so 3D cubes read clearly.
    vec4 base = aCorner.y > 0.0 ? aColTop : aColBot;
    float sideShade = 0.88 + 0.08 * aCorner.x + 0.04 * aCorner.z;
    vColor = vec4(base.rgb * sideShade, base.a);
    vWorld = aPos;
    vFlags = aFlags;
    vMotion = clamp(speed * 16.0, 0.0, 1.0);
}

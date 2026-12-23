#version 150

in vec4 vColor;
in vec3 vWorld;
in float vFlags;
in float vMotion;

uniform float uTime;

out vec4 fragColor;

void main() {
    vec3 c = vColor.rgb;

    // Liquid surface ripple on exposed top surfaces only. Wrapping time at PI keeps the
    // phase continuous because the wave has period PI in time.
    if (vFlags > 0.5) {
        float t = mod(uTime, 3.14159265358979);
        c *= 1.0 + 0.04 * sin(2.0 * t + 3.0 * vWorld.x * 16.0 + 2.0 * vWorld.z * 16.0);
    }

    // Impact brightening: up to 15%, fading as the movement offset interpolates to zero.
    c *= 1.0 + 0.15 * vMotion;

    fragColor = vec4(c, vColor.a);
}

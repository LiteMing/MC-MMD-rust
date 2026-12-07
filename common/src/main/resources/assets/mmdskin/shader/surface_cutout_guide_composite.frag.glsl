#version 330 core
in vec2 coord;
layout(location = 0) out vec4 color;
uniform isampler2D guideIds;
uniform ivec2 radii;

int groupAt(ivec2 p, ivec2 size) {
    if (any(lessThan(p, ivec2(0))) || any(greaterThanEqual(p, size))) return 0;
    return texelFetch(guideIds, p, 0).x;
}

void main() {
    ivec2 size = textureSize(guideIds, 0);
    ivec2 p = ivec2(coord * vec2(size));
    ivec2 center = texelFetch(guideIds, p, 0).rg;
    if (center.x == 0) discard;

    bool activeGuide = center.y != 0;
    int radius = activeGuide ? radii.y : radii.x;
    int diagonal = max(1, int(round(float(radius) * 0.7)));
    ivec2 axis = ivec2(radius, 0);
    ivec2 diagA = ivec2(diagonal, diagonal);
    ivec2 diagB = ivec2(diagonal, -diagonal);
    bool edge = groupAt(p + axis, size) != center.x || groupAt(p - axis, size) != center.x
            || groupAt(p + axis.yx, size) != center.x || groupAt(p - axis.yx, size) != center.x
            || groupAt(p + diagA, size) != center.x || groupAt(p - diagA, size) != center.x
            || groupAt(p + diagB, size) != center.x || groupAt(p - diagB, size) != center.x;
    if (activeGuide) color = edge ? vec4(0.55, 0.95, 1.0, 1.0) : vec4(0.32, 0.84, 1.0, 0.24);
    else color = edge ? vec4(0.18, 0.66, 1.0, 0.92) : vec4(0.18, 0.62, 1.0, 0.14);
}

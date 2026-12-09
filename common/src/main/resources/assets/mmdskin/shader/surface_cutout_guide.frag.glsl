#version 330 core
#define MMD_CUTOUT_GRID
in vec2 texCoord;
in vec3 restAnchor;
layout(location = 0) out ivec2 guide;
uniform sampler2D diffuse;
uniform bool textured, depthPass;
uniform float opacity;
uniform int materialGroup;
uniform int patchGroups[24];
uniform isampler2D patchGroupTable; // guide group per grid table row

/* MMD_SURFACE_NOISE */
/* MMD_SURFACE_CUTOUT */

int mmdGridGroup(vec3 rest) {
    uvec4 ids;
    if (!mmdCutoutGridCell(rest, ids)) return 0;
    int hole = 0;
    for (int s = 0; s < 4; s++) {
        uint id = ids[s];
        if (id == 65535u) break;
        vec4 center;
        if (mmdCutoutTableDistance(rest, id, center) >= center.w) continue;
        int group = texelFetch(patchGroupTable, ivec2(0, int(id)), 0).r;
        if (group != 0) {
            hole = group;
            if (group < 0) break;
        }
    }
    return hole;
}

void main() {
    float textureAlpha = textured ? texture(diffuse, texCoord).a : 1.0;
    bool solid = !textured || textureAlpha * opacity >= 0.02;
    if (depthPass) {
        vec3 albedo = vec3(0.0);
        if (!solid || mmdSurfaceCutout(restAnchor, albedo)) discard;
        guide = ivec2(0);
        return;
    }

    // A negative group ID marks an active target. Prefer an active patch in overlapping holes.
    int hole = 0;
    if (opacity >= 0.001 && solid) {
        if (mmdCutoutGridOn != 0) hole = mmdGridGroup(restAnchor);
        else for (int i = 0; i < mmdCutoutCount; i++) {
            int group = patchGroups[i];
            if (group != 0 && mmdCutoutDistance(restAnchor, i) < mmdCutoutCenter[i].w) {
                hole = group;
                if (group < 0) break;
            }
        }
    }

    int group = hole != 0 ? hole : materialGroup;
    if (group == 0 || textureAlpha < 0.02) discard;
    guide = ivec2(abs(group), group < 0 ? 1 : 0);
}

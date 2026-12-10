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
uniform sampler2DArray canvas;      // this material's surface canvas, for canvas-mark guides
uniform int canvasMask;             // 1 dirt, 2 blood, 8 soot, 16 paint; 0 = no canvas guide
const int CANVAS_GROUP = 60;
// Decal guide: the selected decals of this material are the only ones in the mmdDecal* grid (or uniforms), so a
// fragment they cover is guided; decalActive lists active seeds as packed in the rows (seed mod 2^19).
uniform int decalGuide;
uniform int decalActive[8];
uniform int decalActiveCount;
const int DECAL_GROUP = 61;
const float DECAL_VISIBLE = 0.05;

/* MMD_SURFACE_NOISE */
/* MMD_SURFACE_CANVAS */
/* MMD_SURFACE_CUTOUT */

int mmdGridGroup(vec3 rest) {
    uvec4 ids, more;
    if (!mmdCutoutGridCell(rest, ids, more)) return 0;
    int hole = 0;
    for (int s = 0; s < 8; s++) {
        uint id = mmdCutoutGridSlot(ids, more, s);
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

// Layers match surface_canvas.glsl: mask RGBA (dirt, blood, heat, soot) then paint, one layer per body half
// (rest x) unless canvasMask has 32, the single layout of a material without shared mirrored UVs.
bool canvasMarked(vec2 uv, vec3 rest) {
    if ((canvasMask & 27) == 0) return false;
    const float visible = 4.0 / 255.0;
    bool single = (canvasMask & 32) != 0;
    float side = rest.x >= 0.0 ? 1.0 : 0.0;
    if ((canvasMask & 11) != 0) {
        vec4 mask = texture(canvas, vec3(uv, single ? 0.0 : side));
        if (((canvasMask & 1) != 0 && mask.r >= visible) || ((canvasMask & 2) != 0 && mask.g >= visible)
                || ((canvasMask & 8) != 0 && mask.a >= visible)) return true;
    }
    return (canvasMask & 16) != 0 && texture(canvas, vec3(uv, single ? 1.0 : 2.0 + side)).a >= visible;
}

bool decalActiveSeed(float packedStyle) {
    int seed = int(floor(packedStyle / 16.0) + 0.5);
    for (int i = 0; i < decalActiveCount && i < 8; i++) if (decalActive[i] == seed) return true;
    return false;
}

// Coverage of each selected decal exactly as the colour pass evaluates it (shape, jaggedness, surface frame,
// strip band): visible where its own alpha is. Negative when an active decal covers the fragment.
int decalGroup(vec3 rest, float restPerPixel) {
    if (decalGuide == 0) return 0;
    int group = 0;
    if (mmdDecalGridOn != 0) {
        ivec3 cell = ivec3(floor((rest - mmdDecalGridOrigin) * mmdDecalGridInvCell));
        if (any(lessThan(cell, ivec3(0))) || any(greaterThanEqual(cell, mmdDecalGridSize))) return 0;
        int index = (cell.z * mmdDecalGridSize.y + cell.y) * mmdDecalGridSize.x + cell.x;
        vec4 first = mmdDecalTexel(index * 2), second = mmdDecalTexel(index * 2 + 1);
        for (int k = 0; k < 8; k++) {
            float slot = k < 4 ? first[k] : second[k - 4];
            if (slot < 0.5) break;
            int base = int(slot + 0.5) - 1;
            float height;
            if (mmdDecalRow(rest, base, restPerPixel, height).a < DECAL_VISIBLE) continue;
            if (decalActiveSeed(mmdDecalTexel(base).w)) return -DECAL_GROUP;
            group = DECAL_GROUP;
        }
        return group;
    }
    int n = min(mmdDecalCount, 24);
    for (int i = 0; i < n; i++) {
        if (mmdDecal(rest, i).a < DECAL_VISIBLE) continue;
        if (decalActiveSeed(mmdDecalCenter[i].w)) return -DECAL_GROUP;
        group = DECAL_GROUP;
    }
    return group;
}

void main() {
    float restPerPixel = length(fwidth(restAnchor));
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

    if (hole == 0 && opacity >= 0.001 && solid && canvasMarked(texCoord, restAnchor)) hole = CANVAS_GROUP;
    if (hole == 0 && opacity >= 0.001 && solid) hole = decalGroup(restAnchor, restPerPixel);
    int group = hole != 0 ? hole : materialGroup;
    if (group == 0 || textureAlpha < 0.02) discard;
    guide = ivec2(abs(group), group < 0 ? 1 : 0);
}

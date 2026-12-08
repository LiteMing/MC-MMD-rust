#version 330 core
layout(triangles) in;
layout(triangle_strip, max_vertices = 12) out;
in vec3 stampRest[];
in vec2 stampUv[];
out vec3 canvasRest;
out vec2 canvasUv;
uniform int uSide;
uniform int uGutterPass;

void emitTriangle(vec2 shift, vec2 uv[3], vec2 center) {
    for (int i = 0; i < 3; ++i) {
        vec2 p = uv[i] + shift;
        if (uGutterPass != 0) {
            vec2 direction = p - (center + shift);
            float distanceFromCenter = length(direction);
            if (distanceFromCenter > 1e-6) p += normalize(direction) * (1.5 / 256.0);
        }
        canvasRest = stampRest[i];
        canvasUv = p;
        gl_Position = vec4(p * 2.0 - 1.0, uGutterPass == 0 ? -0.5 : 0.5, 1.0);
        EmitVertex();
    }
    EndPrimitive();
}

void main() {
    float minX = min(stampRest[0].x, min(stampRest[1].x, stampRest[2].x));
    float maxX = max(stampRest[0].x, max(stampRest[1].x, stampRest[2].x));
    if ((uSide == 0 && minX > 0.08) || (uSide == 1 && maxX < -0.08)) return;
    vec2 low = min(stampUv[0], min(stampUv[1], stampUv[2]));
    vec2 high = max(stampUv[0], max(stampUv[1], stampUv[2]));
    if (any(greaterThanEqual(high - low, vec2(1.0)))) return;
    vec2 base = floor(low);
    vec2 uv[3] = vec2[3](stampUv[0] - base, stampUv[1] - base, stampUv[2] - base);
    vec2 center = (uv[0] + uv[1] + uv[2]) / 3.0;
    bool wrapU = high.x - base.x > 1.0;
    bool wrapV = high.y - base.y > 1.0;
    emitTriangle(vec2(0.0), uv, center);
    if (wrapU) emitTriangle(vec2(-1.0, 0.0), uv, center);
    if (wrapV) emitTriangle(vec2(0.0, -1.0), uv, center);
    if (wrapU && wrapV) emitTriangle(vec2(-1.0, -1.0), uv, center);
}

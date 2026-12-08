#version 330 core
layout(triangles) in;
layout(triangle_strip, max_vertices = 12) out;
in vec3 stampRest[];
in vec2 stampUv[];
out vec3 canvasRest;
out vec2 canvasUv;
uniform int canvasLayer;
void main() {
    vec2 baseTile = floor(min(stampUv[0], min(stampUv[1], stampUv[2])));
    vec2 shifted[3] = vec2[3](stampUv[0] - baseTile, stampUv[1] - baseTile, stampUv[2] - baseTile);
    for (int i = 0; i < 3; ++i) {
        canvasRest = stampRest[i];
        canvasUv = shifted[i];
        gl_Position = vec4(shifted[i] * 2.0 - 1.0, 0.0, 1.0);
        gl_Layer = canvasLayer;
        EmitVertex();
    }
    EndPrimitive();
}

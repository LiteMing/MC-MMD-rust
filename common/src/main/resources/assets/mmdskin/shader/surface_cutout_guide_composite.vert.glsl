#version 330 core
out vec2 coord;

void main() {
    coord = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
    gl_Position = vec4(coord * 2.0 - 1.0, 0.0, 1.0);
}

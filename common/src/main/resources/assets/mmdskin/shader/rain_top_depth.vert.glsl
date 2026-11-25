#version 430 core
layout(location = 0) in vec3 Position;
layout(location = 1) in vec2 UV0;
uniform mat4 TopProjView;
out vec2 uv;

void main() {
    uv = UV0;
    gl_Position = TopProjView * vec4(Position, 1.0);
}

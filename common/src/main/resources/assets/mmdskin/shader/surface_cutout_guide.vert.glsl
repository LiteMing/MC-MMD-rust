#version 330 core
layout(location = 0) in vec3 position;
layout(location = 1) in vec2 uv;
layout(location = 2) in vec3 rest;
uniform mat4 view, projection;
out vec2 texCoord;
out vec3 restAnchor;

void main() {
    gl_Position = projection * (view * vec4(position, 1.0));
    texCoord = uv;
    restAnchor = rest;
}

#version 330 core
layout(location = 0) in vec3 restPosition;
layout(location = 1) in vec2 restUv;
out vec3 stampRest;
out vec2 stampUv;
void main() {
    stampRest = restPosition;
    stampUv = restUv;
    gl_Position = vec4(restUv * 2.0 - 1.0, 0.0, 1.0);
}

#version 430 core
layout(binding = 0) uniform sampler2D Albedo;
uniform float Opacity;
uniform bool HasAlphaTexture;
in vec2 uv;

void main() {
    if (HasAlphaTexture && texture(Albedo, uv).a * Opacity < 0.50) discard;
}

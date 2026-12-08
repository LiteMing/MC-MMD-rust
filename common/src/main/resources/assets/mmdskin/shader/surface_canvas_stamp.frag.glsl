#version 330 core
in vec3 canvasRest;
in vec2 canvasUv;
layout(location = 0) out vec4 stampColor;
uniform vec3 strokeA;
uniform vec3 strokeB;
uniform float strokeRadius;
uniform float strokeStrength;
uniform int strokeChannel;
uniform int strokeBrush;
uniform int strokeSeed;
float segmentDistance(vec3 p, vec3 a, vec3 b) {
    vec3 ab = b - a;
    float t = clamp(dot(p - a, ab) / max(dot(ab, ab), 1e-8), 0.0, 1.0);
    return length(p - a - t * ab);
}
void main() {
    float distanceToStroke = segmentDistance(canvasRest, strokeA, strokeB);
    float coverage = 1.0 - smoothstep(strokeRadius * 0.72, strokeRadius, distanceToStroke);
    if (strokeBrush == 1) coverage *= 0.65 + 0.35 * fract(sin(dot(floor(canvasRest * 16.0), vec3(12.9898,78.233,37.719)) + float(strokeSeed)) * 43758.5453);
    if (strokeBrush == 2) coverage *= smoothstep(-strokeRadius, strokeRadius, strokeA.y - canvasRest.y + strokeRadius * 0.4);
    if (coverage <= 0.001) discard;
    stampColor = vec4(coverage * clamp(strokeStrength, 0.0, 1.0));
}

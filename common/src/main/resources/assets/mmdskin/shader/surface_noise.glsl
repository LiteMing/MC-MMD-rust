float mmdSurfaceHash(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}
float mmdSurfaceNoise(vec3 p) {
    vec3 base = floor(p), t = fract(p);
    t = t*t*(3.0-2.0*t);
    return mix(mix(mix(mmdSurfaceHash(base),mmdSurfaceHash(base+vec3(1,0,0)),t.x),
                   mix(mmdSurfaceHash(base+vec3(0,1,0)),mmdSurfaceHash(base+vec3(1,1,0)),t.x),t.y),
               mix(mix(mmdSurfaceHash(base+vec3(0,0,1)),mmdSurfaceHash(base+vec3(1,0,1)),t.x),
                   mix(mmdSurfaceHash(base+vec3(0,1,1)),mmdSurfaceHash(base+vec3(1)),t.x),t.y),t.z);
}

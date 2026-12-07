float mmdPatchHash(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.yzx + 33.33);
    return fract((p.x + p.y) * p.z);
}
float mmdPatchNoise(vec3 p) {
    vec3 base = floor(p), t = fract(p);
    t = t*t*(3.0-2.0*t);
    return mix(mix(mix(mmdPatchHash(base),mmdPatchHash(base+vec3(1,0,0)),t.x),
                   mix(mmdPatchHash(base+vec3(0,1,0)),mmdPatchHash(base+vec3(1,1,0)),t.x),t.y),
               mix(mix(mmdPatchHash(base+vec3(0,0,1)),mmdPatchHash(base+vec3(1,0,1)),t.x),
                   mix(mmdPatchHash(base+vec3(0,1,1)),mmdPatchHash(base+vec3(1)),t.x),t.y),t.z);
}

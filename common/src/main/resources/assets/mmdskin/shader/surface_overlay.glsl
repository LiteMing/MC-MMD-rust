uniform int mmdPatchCount;
uniform vec4 mmdPatchCenter[16]; // rest center and opacity
uniform vec4 mmdPatchShape[16];  // inverse PMX radii and grain amount
uniform vec4 mmdPatchPaint[16];  // tint and stable seed

vec3 mmdSurfaceColor(vec3 albedo, vec3 rest) {
    for (int i=0; i<mmdPatchCount; i++) {
        vec3 delta = (rest-mmdPatchCenter[i].xyz)*mmdPatchShape[i].xyz;
        float d = dot(delta,delta);
        if (d >= 1.0) continue;
        float mask = (1.0-smoothstep(0.0,1.0,d))*mmdPatchCenter[i].w;
        if (mmdPatchShape[i].w > 0.0) {
            vec3 p = delta*3.0 + mmdPatchPaint[i].w;
            float grain = smoothstep(.20,.70,.7*mmdPatchNoise(p)+.3*mmdPatchNoise(3.1*p));
            mask *= mix(1.0,grain,mmdPatchShape[i].w);
        }
        albedo = mix(albedo,albedo*mmdPatchPaint[i].rgb,mask);
    }
    return albedo;
}

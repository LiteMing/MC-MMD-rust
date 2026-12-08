uniform int mmdPatchCount;
uniform vec4 mmdPatchCenter[16]; // rest center and opacity
uniform vec4 mmdPatchShape[16];  // inverse PMX radii and grain amount
uniform vec4 mmdPatchPaint[16];  // tint and stable seed
uniform vec4 mmdPatchDetail[16]; // normal strength and solid-color mode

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
        vec3 color = mmdPatchDetail[i].y > 0.5 ? mmdPatchPaint[i].rgb : albedo*mmdPatchPaint[i].rgb;
        albedo = mix(albedo,color,mask);
    }
    return albedo;
}

// Convert the normal detail of a local patch into a view-space bump.
// The raised crosshatch is scaled by each patch's undeformed PMX-space footprint.
vec3 mmdSurfaceNormal(vec3 normal, vec3 viewPos, vec3 rest) {
    float height = 0.0;
    for (int i=0; i<mmdPatchCount; i++) {
        float strength = mmdPatchDetail[i].x;
        if (strength <= 0.0) continue;
        vec3 delta = (rest-mmdPatchCenter[i].xyz)*mmdPatchShape[i].xyz;
        float d = dot(delta,delta);
        if (d >= 1.0) continue;
        float edge = 1.0-smoothstep(0.70,1.0,d);
        float seed = mmdPatchPaint[i].w;
        float along = abs(sin((delta.x*0.82+delta.y*0.57)*34.0+seed*0.13));
        float across = abs(sin((-delta.x*0.57+delta.y*0.82)*28.0+seed*0.17));
        float weave = 0.5*(along+across);
        height += edge*strength*0.035*(0.25+0.75*weave);
    }
    vec3 dpdx = dFdx(viewPos), dpdy = dFdy(viewPos);
    vec3 r1 = cross(dpdy,normal), r2 = cross(normal,dpdx);
    float determinant = dot(dpdx,r1);
    float heightDx = dFdx(height), heightDy = dFdy(height);
    if (height <= 0.0 || abs(determinant) < 1e-10) return normal;
    vec3 gradient = sign(determinant)*(heightDx*r1+heightDy*r2);
    return normalize(abs(determinant)*normal-gradient);
}

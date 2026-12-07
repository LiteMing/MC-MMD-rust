in vec3 mmdShadowRest;

/* MMD_SURFACE_NOISE */
/* MMD_SURFACE_CUTOUT */

void mmdApplyShadowCutout() {
    vec3 albedo = vec3(0.0);
    if (mmdSurfaceCutout(mmdShadowRest, albedo)) discard;
}

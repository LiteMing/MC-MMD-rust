package com.shiroha.mmdskin.compat.iris;

import com.shiroha.mmdskin.render.shader.ShaderCompiler;
import com.shiroha.mmdskin.render.shader.SurfaceShaderSource;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL46C;

/** Adds the MMD material to Iris's translated entity shader before it is linked. */
public final class IrisEntityShaderPatch {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Pattern ENTITY_PROGRAM = Pattern.compile("\"vertex\"\\s*:\\s*\"entities_translucent\"");
    private static final Pattern ENTITY_SHADOW_PROGRAM = Pattern.compile("\"vertex\"\\s*:\\s*\"shadow_entities_cutout\"");
    private static final Pattern POSITION = Pattern.compile("\\bin\\s+vec([34])\\s+iris_Position\\s*;");
    private static final Pattern NORMAL = Pattern.compile("\\bin\\s+vec3\\s+iris_Normal\\s*;");
    private static final Pattern MAIN = Pattern.compile("\\bvoid\\s+main\\s*\\(\\s*(?:void\\s*)?\\)\\s*\\{");
    private static final Pattern PROLOGUE = Pattern.compile("\\A(?:[ \\t]*#[^\\r\\n]*\\R|\\s)+");
    // Iris assigns these diffuse aliases to the entity texture on unit zero.
    private static final Pattern DIFFUSE_SAMPLER = Pattern.compile("\\buniform\\s+sampler2D\\s+(tex|texture|gtexture)\\s*;");
    private static final String DIFFUSE_SAMPLE =
            "(texture(?:2D|Lod|Grad)?)\\s*\\(\\s*(tex|texture|gtexture)\\s*,";
    private static final Pattern DIFFUSE_INITIALIZER = Pattern.compile(
            "(?:\\bvec4\\s+)?([a-zA-Z_]\\w*)\\s*=\\s*" + DIFFUSE_SAMPLE);
    private static final Pattern DIFFUSE_UV = Pattern.compile("\\s*([a-zA-Z_]\\w*)\\s*(?=[,)])");
    private static final Pattern COLOR_HELPER = Pattern.compile("\\bvec4\\s+([a-zA-Z_]\\w*)\\s*\\([^;{}]*\\)\\s*\\{");
    private static final Pattern DIRECTIONAL_LIGHT_CALL = Pattern.compile(
            "\\bDoLighting\\(color,\\s*shadowMult,\\s*playerPos,\\s*viewPos,\\s*lViewPos,\\s*geoNormal,\\s*normalM,");
    private static final Pattern DIRECTIONAL_GEOMETRY = Pattern.compile(
            "\\bvec3 geoNormal\\s*=\\s*normalM\\s*;");
    private static final Pattern DIRECTIONAL_ATTENUATION = Pattern.compile(
            "\\bfloat NdotLM\\s*=\\s*NdotLmax0\\s*\\*\\s*0\\.9999f?\\s*;");
    private static final Pattern DIRECTIONAL_COLOR_TINT = Pattern.compile(
            "\\blightColorM\\s*=\\s*mix\\(lightColorM\\s*\\*\\s*0\\.75f?,\\s*ambientColorM,[^;]+;\\s*NdotLM\\s*=\\s*NdotLM\\s*\\*\\s*0\\.75f?\\s*\\+\\s*0\\.25f?\\s*;");
    private static final Pattern DIRECTIONAL_SHADOW_GATE = Pattern.compile(
            "\\bif\\s*\\(NdotLM\\s*>\\s*[0-9.eEfF+-]+\\)\\s*\\{");
    private static final Pattern DIRECTIONAL_SHADOW_FACTOR = Pattern.compile(
            "\\bshadowMult\\s*\\*=\\s*max\\(NdotLM\\s*\\*\\s*shadowTime,");
    private static final Pattern FORWARD_DIFFUSE_CALL = Pattern.compile(
            "\\bGetLighting\\(\\s*albedo\\.rgb,\\s*shadow,\\s*viewPos,\\s*worldPos,\\s*normal,\\s*lightmap,"
                    + "\\s*1\\.0f?,\\s*NoL,\\s*vanillaDiffuse,");
    private static final Pattern FORWARD_SPECULAR_CALL = Pattern.compile(
            "\\bGetSpecularHighlight\\(newNormal,\\s*viewPos,\\s*smoothness,");
    private static final Pattern FORWARD_REFLECTION_NORMAL = Pattern.compile("\\bEncodeNormal\\(newNormal\\)");
    private static final Pattern FORWARD_SHADOW = Pattern.compile("\\bvec3 shadow\\s*=\\s*vec3\\(0\\.0f?\\);");
    private static final Pattern PACKED_NORMAL = Pattern.compile(
            "(\\b[a-zA-Z_]\\w*\\.z\\s*=\\s*pack_unorm_2x8\\s*\\(\\s*encode_unit_vector\\s*\\(\\s*)"
                    + "([a-zA-Z_]\\w*)\\s*\\[\\s*2\\s*](\\s*\\)\\s*\\)\\s*;)");
    private static final Pattern FLAT_BASIS = Pattern.compile("\\bflat\\s+in\\s+mat3\\s+([a-zA-Z_]\\w*)\\s*;");
    private static final Pattern SCENE_FROM_VIEW = Pattern.compile("\\buniform\\s+mat4\\s+gbufferModelViewInverse\\s*;");
    private static final Pattern SCENE_LIGHT = Pattern.compile("\\buniform\\s+vec3\\s+light_dir\\s*;");
    private static final Pattern VIEW_FROM_SCENE = Pattern.compile("\\buniform\\s+mat4\\s+gbufferModelView\\s*;");
    private static final Pattern PACKED_SMOOTHNESS = Pattern.compile(
            "(\\b[a-zA-Z_]\\w*\\.z\\s*=\\s*pack_unorm_2x8\\s*\\(\\s*)(specular_map)\\.xy(\\s*\\)\\s*;)");

    private static final String LOCAL_LIGHT = "vec3(0.0), vec3(0.0, 1.0, 0.0)";
    private static final String VIEW_LIGHT = "lightVec, upVec";
    private static final String SCENE_LIGHT_IN_VIEW =
            "mat3(gbufferModelView) * light_dir, normalize(gbufferModelView[1].xyz)";
    private static final String VIEW_TO_SCENE = "mat3(gbufferModelViewInverse)";

    private record FragmentHooks(String source, String afterMaterial, String lightAndUp, String description,
                                 boolean packedDeferred) {
        static FragmentHooks base(String source) {
            return new FragmentHooks(source, "", LOCAL_LIGHT, "base material", false);
        }
    }

    private IrisEntityShaderPatch() {}

    public record Sources(String vertex, String fragment) {}

    public static Sources patch(String json, String vertex, String fragment) {
        if (vertex == null || fragment == null) return null;

        try {
            if (ENTITY_SHADOW_PROGRAM.matcher(json).find()) return patchShadow(vertex, fragment);
            if (!ENTITY_PROGRAM.matcher(json).find()) return null;
            var uv = Pattern.compile("\\bin\\s+vec[234]\\s+(iris_UV0|UV0)\\s*;").matcher(vertex);
            boolean hasUv = uv.find();
            String patchedVertex = patchVertex(vertex, hasUv ? uv.group(1) + ".xy" : "vec2(0.0)");
            String baseMaterial = SurfaceShaderSource.load("iris_entity_material.glsl");
            if (!hasUv) baseMaterial = baseMaterial.replace("uniform ivec2 mmdPbrMaps;",
                    "const ivec2 mmdPbrMaps = ivec2(0);").replace("texture(mmdEmissionMap, uv)", "vec4(0.0)");
            // The rest-space cutout grid has no hole limit; a pack that cannot compile it keeps the 24-hole loop.
            for (boolean grid : new boolean[]{true, false}) {
                String materialSource = grid ? GRID_DEFINE + baseMaterial : baseMaterial;
                FragmentHooks hooks = adaptFragment(fragment);
                String patchedFragment = patchFragment(hooks, materialSource);
                if (patchedVertex == null || patchedFragment == null) {
                    LOGGER.warn("MMD Iris material skipped for unsupported entities_translucent source");
                    return null;
                }

                int validation = ShaderCompiler.compileRenderProgram(patchedVertex, patchedFragment, "MMD Iris material");
                if (validation == 0 && !hooks.source().equals(fragment)) {
                    hooks = FragmentHooks.base(fragment);
                    patchedFragment = patchFragment(hooks, materialSource);
                    if (patchedFragment == null) return null;
                    validation = ShaderCompiler.compileRenderProgram(patchedVertex, patchedFragment, "MMD Iris material fallback");
                }
                if (validation == 0) continue;
                GL46C.glDeleteProgram(validation);
                LOGGER.info("Injected MMD Toon, outline and precipitation into Iris entities_translucent ({}, {} cutouts)",
                        hooks.description(), grid ? "grid" : "24-hole");
                return new Sources(patchedVertex, patchedFragment);
            }
            return null;
        } catch (RuntimeException e) {
            LOGGER.warn("Could not add MMD material to Iris entities_translucent", e);
            return null;
        }
    }

    private static final String GRID_DEFINE = "#define MMD_CUTOUT_GRID\n";

    private static Sources patchShadow(String vertex, String fragment) {
        String patchedVertex = insert(vertex, """
                in vec3 mmdShadowReference;
                out vec3 mmdShadowRest;
                """, "mmdShadowRest = mmdShadowReference;");
        if (patchedVertex == null) return null;
        String cutout = SurfaceShaderSource.load("iris_entity_shadow_cutout.glsl");
        for (boolean grid : new boolean[]{true, false}) {
            String patchedFragment = insert(fragment, grid ? GRID_DEFINE + cutout : cutout,
                    grid ? "if (mmdCutoutCount > 0 || mmdCutoutGridOn != 0) mmdApplyShadowCutout();"
                         : "if (mmdCutoutCount > 0) mmdApplyShadowCutout();");
            if (patchedFragment == null) return null;
            int validation = ShaderCompiler.compileRenderProgram(patchedVertex, patchedFragment, "MMD Iris cutout shadow");
            if (validation == 0) continue;
            GL46C.glDeleteProgram(validation);
            return new Sources(patchedVertex, patchedFragment);
        }
        return null;
    }

    private static String patchVertex(String source, String uvExpression) {
        var position = POSITION.matcher(source);
        if (!position.find() || !NORMAL.matcher(source).find()) return null;
        String viewPosition = position.group(1).equals("3") ? "vec4(iris_Position, 1.0)" : "iris_Position";
        String patched = insert(source, """
                in vec3 mmdRainReference;
                in float mmdSurfaceWater;
                uniform bool mmdMaterialEnabled;
                uniform bool mmdToonEnabled;
                uniform float mmdOutlineWidth;
                uniform mat4 mmdProjection;
                uniform mat4 mmdModelView;
                uniform mat3 mmdNormalMatrix;
                out vec3 mmdViewPosition;
                out vec3 mmdViewNormal;
                out vec4 mmdRainData;
                out vec2 mmdMaterialUv;
                """, """
                if (mmdMaterialEnabled) {
                    mmdViewPosition = (mmdModelView * %s).xyz;
                    mmdViewNormal = mmdNormalMatrix * iris_Normal;
                    mmdRainData = vec4(mmdRainReference, mmdSurfaceWater);
                    mmdMaterialUv = %s;
                }
                """.formatted(viewPosition, uvExpression));
        if (patched == null) return null;
        int end = endOfMain(patched);
        if (end < 0) return null;
        return patched.substring(0, end) + """
                if (mmdMaterialEnabled && mmdOutlineWidth > 0.0) {
                    vec3 n = normalize(mmdViewNormal);
                    float depth = max(-mmdViewPosition.z, 0.5);
                    float scale = clamp(depth / 2.5, 0.72, 3.0);
                    float fade = clamp(1.0 - (depth - 25.0) / 15.0, 0.0, 1.0);
                    vec3 offset = vec3(n.xy, -0.75 - 0.45 * max(0.0, n.z));
                    gl_Position += mmdProjection * vec4(offset * (mmdOutlineWidth * scale * fade), 0.0);
                }
                """ + patched.substring(end);
    }

    private static String patchFragment(FragmentHooks hooks, String material) {
        String source = hooks.source();
        var main = MAIN.matcher(source);
        if (!main.find()) return null;
        int end = endOfMain(source, main.end());
        if (end < 0) return null;
        String body = source.substring(main.end(), end);
        var initialColor = diffuseColor(source, body);
        String rewrittenBody;
        if (initialColor != null) {
            // Other samples from this texture (edge checks, generated normals) stay raw.
            var samples = Pattern.compile("(\\b" + initialColor.group(1) + "\\s*=\\s*)"
                            + "(texture(?:2D|Lod|Grad)?)\\s*\\(\\s*(" + initialColor.group(3) + ")\\s*,")
                    .matcher(body.substring(initialColor.start()));
            rewrittenBody = body.substring(0, initialColor.start()) + samples.replaceAll(match -> {
                String function = switch (match.group(2)) {
                    case "textureLod" -> "mmdSampleLod";
                    case "textureGrad" -> "mmdSampleGrad";
                    default -> "mmdSample";
                };
                return match.group(1) + function + "(" + match.group(3) + ",";
            });
        } else {
            rewrittenBody = wrapFilteredDiffuse(source.substring(0, main.start()), body);
            if (rewrittenBody == null) return null;
        }
        String rewritten = source.substring(0, main.end()) + rewrittenBody + source.substring(end);
        if (hooks.description().equals("base material")) {
            // Only apply a post-light floor to an unambiguous single color output, never to auxiliary MRT data.
            var output = Pattern.compile("\\bout\\s+vec4\\s+(\\w+)\\s*;").matcher(source);
            if (output.find()) {
                String name = output.group(1);
                if (!output.find()) {
                    int tail = endOfMain(rewritten);
                    rewritten = rewritten.substring(0, tail) + "\n" + name + ".rgb = mmdEmissionFloor(" + name
                            + ".rgb);\n" + rewritten.substring(tail);
                }
            }
        }
        // Iris supplies translated, preprocessed GLSL. Inspect the outputs surviving this pack profile.
        boolean packedOutput = source.contains("mmdPackedReflectance(specular_map.y)")
                || source.contains("metalness = mmdMetalness(metalness)") || source.contains("mmdWetHighlight(highlightMult)");
        // Forward diffuse packs like BSL only pass mmdWetNormal(newNormal) to specular/reflections, not diffuse.
        boolean normalOutput = source.contains("mmdWetNormal(mmdShadingNormal")
                || source.contains("mmdWetNormalInSpace(");
        String deferredFlag = "const bool mmdDeferredPackedMaterial = " + hooks.packedDeferred() + ";\n"
                + "const bool mmdPackReadsRmo = " + packedOutput + ";\n"
                + "const bool mmdPackReadsNormal = " + normalOutput + ";\n";
        String patched = insert(rewritten, deferredFlag + """
                void mmdEvaluateMaterial(vec3 packLight, vec3 packUp);
                void mmdApplyCameraFade();
                vec4 mmdApplyMaterial(vec4 color);
                float mmdEmissionStrength();
                vec3 mmdEmissionFloor(vec3 lit);
                bool mmdUsesToonLighting();
                bool mmdDrawingOutline();
                vec3 mmdShadingNormal(vec3 original);
                float mmdDirectionalLightFactor();
                vec3 mmdWetNormal(vec3 normal);
                float mmdWetSmoothness(float original);
                float mmdMetalness(float original);
                float mmdPackedReflectance(float original);
                float mmdWetHighlight(float original);
                float mmdBlendDiffuse(float original, float modelValue, float bodyWeight);
                vec3 mmdPreserveFaceFeatureLighting(vec3 litColor, vec3 baseColor, vec2 lightmap);
                mat3 mmdSmoothBasis(mat3 original, mat3 viewToScene, vec2 uv);
                vec3 mmdSmoothNormal(vec3 original, mat3 viewToScene);
                vec3 mmdWetNormalInSpace(vec3 normal, mat3 viewToScene);
                void mmdTestPackedAlpha(float alpha);
                vec4 mmdSample(sampler2D diffuse, vec2 uv);
                vec4 mmdSample(sampler2D diffuse, vec2 uv, float bias);
                vec4 mmdSampleLod(sampler2D diffuse, vec2 uv, float lod);
                vec4 mmdSampleGrad(sampler2D diffuse, vec2 uv, vec2 dx, vec2 dy);
                """, "mmdEvaluateMaterial(" + hooks.lightAndUp() + ");\n" + hooks.afterMaterial() + "mmdApplyCameraFade();");
        return patched == null ? null : patched + "\n" + material;
    }

    private static MatchResult diffuseColor(String source, String body) {
        var samplers = DIFFUSE_SAMPLER.matcher(source).results().map(match -> match.group(1)).toList();
        var candidates = DIFFUSE_INITIALIZER.matcher(body).results()
                .filter(match -> samplers.contains(match.group(3))).toList();
        if (candidates.size() == 1) return candidates.get(0);
        return candidates.stream().filter(match -> switch (match.group(1)) {
            case "albedo", "base_color", "baseColor", "color", "fragment_color" -> true;
            default -> false;
        }).findFirst().orElse(null);
    }

    private static String wrapFilteredDiffuse(String declarations, String body) {
        // Collect vec4 helpers which read the Iris diffuse sampler themselves.
        // Apply the modifier to their returned color once, after all filter taps.
        var helpers = COLOR_HELPER.matcher(declarations);
        Pattern diffuseRead = Pattern.compile(DIFFUSE_SAMPLE);
        var samplers = DIFFUSE_SAMPLER.matcher(declarations).results().map(match -> match.group(1)).toList();
        MatchResult color = null;
        while (helpers.find()) {
            int end = endOfMain(declarations, helpers.end());
            if (end < 0 || diffuseRead.matcher(declarations.substring(helpers.end(), end))
                    .results().noneMatch(match -> samplers.contains(match.group(2)))) continue;
            var call = Pattern.compile("\\bvec4\\s+[a-zA-Z_]\\w*\\s*=\\s*(" + helpers.group(1) + "\\s*\\()")
                    .matcher(body);
            if (!call.find()) continue;
            if (color != null) return null;
            color = call.toMatchResult();
            if (call.find()) return null;
        }
        if (color == null) return null;
        int end = matchingBrace(body, color.end(), '(', ')');
        if (end < 0) return null;
        return body.substring(0, color.start(1)) + "mmdApplyMaterial(" + body.substring(color.start(1), end + 1)
                + ")" + body.substring(end + 1);
    }

    private static FragmentHooks adaptFragment(String source) {
        FragmentHooks hooks = patchPackedMaterial(source);
        if (hooks != null) return hooks;
        if (DIRECTIONAL_LIGHT_CALL.matcher(source).find() && DIRECTIONAL_GEOMETRY.matcher(source).find()
                && DIRECTIONAL_ATTENUATION.matcher(source).find() && DIRECTIONAL_SHADOW_FACTOR.matcher(source).find()) {
            return new FragmentHooks(patchDirectionalLighting(source), "", VIEW_LIGHT, "directional lighting hooks", false);
        }
        if (FORWARD_DIFFUSE_CALL.matcher(source).find() && source.contains("vec3 newNormal = normal;")) {
            return new FragmentHooks(patchForwardDiffuse(source), "", VIEW_LIGHT, "forward diffuse inputs", false);
        }
        return FragmentHooks.base(source);
    }

    private static String patchForwardDiffuse(String source) {
        var materials = Pattern.compile("(GetMaterials\\(smoothness,\\s*metalness,[^;]+;)").matcher(source);
        boolean readsMaterial = materials.find();
        if (readsMaterial) source = materials.replaceFirst(
                "$1\nsmoothness = mmdWetSmoothness(smoothness);\nmetalness = mmdMetalness(metalness);");
        source = FORWARD_DIFFUSE_CALL.matcher(source).replaceFirst(
                "vec3 mmdBaseAlbedo = albedo.rgb;\n"
                        + "GetLighting(albedo.rgb, shadow, viewPos, worldPos, mmdShadingNormal(normal), lightmap, 1.0, "
                        + "mmdBlendDiffuse(NoL, mmdDirectionalLightFactor(), 0.72), mmdBlendDiffuse(vanillaDiffuse, 0.96, 0.55),");
        source = source.replaceFirst("(GetLighting\\(albedo\\.rgb,[^;]+;)",
                "$1\nalbedo.rgb = mmdEmissionFloor(mmdPreserveFaceFeatureLighting(albedo.rgb, mmdBaseAlbedo, lightmap));");
        source = FORWARD_SPECULAR_CALL.matcher(source).replaceFirst(
                "GetSpecularHighlight(mmdWetNormal(newNormal), viewPos, smoothness,");
        var reflection = FORWARD_REFLECTION_NORMAL.matcher(source);
        // The shader can rebuild the normal from its normal map before encoding reflections.
        if (reflection.find()) source = reflection.replaceAll("EncodeNormal(mmdWetNormal(newNormal))");
        return readsMaterial ? source : FORWARD_SHADOW.matcher(source)
                .replaceFirst("smoothness = mmdWetSmoothness(smoothness);\n$0");
    }

    private static FragmentHooks patchPackedMaterial(String source) {
        if (!SCENE_FROM_VIEW.matcher(source).find()) return null;
        var main = MAIN.matcher(source);
        if (!main.find()) return null;
        int start = main.end();
        int end = endOfMain(source, start);
        if (end < 0) return null;
        String body = source.substring(start, end);
        var normalWrite = PACKED_NORMAL.matcher(body);
        if (!normalWrite.find()) return null;
        String basis = normalWrite.group(2);
        if (FLAT_BASIS.matcher(source).results().noneMatch(match -> basis.equals(match.group(1)))) return null;

        var color = diffuseColor(source, body);
        var uv = DIFFUSE_UV.matcher(body);
        boolean hasSimpleUv = color != null && uv.region(color.end(), body.length()).lookingAt()
                && Pattern.compile("\\bin\\s+vec2\\s+" + uv.group(1) + "\\s*;").matcher(source).find();
        var normalMap = Pattern.compile("\\b([a-zA-Z_]\\w*)\\s*=\\s*" + basis + "\\s*\\*\\s*\\1\\s*;")
                .matcher(body);
        boolean hasDetail = normalMap.find();
        String normal = "mmdSmoothNormal(" + basis + "[2], " + VIEW_TO_SCENE + ")";
        if (!hasDetail) normal = "mmdWetNormalInSpace(" + normal + ", " + VIEW_TO_SCENE + ")";
        body = normalWrite.replaceFirst("$1" + normal + "$3");

        String afterMaterial = "";
        if (hasDetail && hasSimpleUv) {
            body = normalMap.reset(body).replaceFirst("$1 = mmdWetNormalInSpace(mmdBasis * $1, " + VIEW_TO_SCENE + ");");
            afterMaterial = "mat3 mmdBasis = mmdSmoothBasis(" + basis + ", " + VIEW_TO_SCENE + ", " + uv.group(1) + ");\n";
        }
        body = PACKED_SMOOTHNESS.matcher(body).replaceFirst("$1vec2(mmdWetSmoothness($2.x), mmdPackedReflectance($2.y))$3");
        var emissionWrite = Pattern.compile("\\bspecular_map\\.a\\s*\\*=").matcher(body);
        if (emissionWrite.find()) {
            // 255 is the LabPBR non-emissive sentinel. Let the pack encode its POM bit afterwards.
            body = emissionWrite.replaceFirst("if (mmdEmissionStrength() > 0.0) specular_map.a = max("
                    + "specular_map.a < 0.999 ? specular_map.a : 0.0, min(1.0, mmdEmissionStrength()) * (254.0/255.0));\n$0");
        } else {
            // Profiles without the specular G-buffer still retain per-pixel block light.
            body = body.replaceFirst("(dither_8bit\\(\\s*)adjusted_light_levels(\\s*,)",
                    "$1vec2(max(adjusted_light_levels.x, min(1.0, mmdEmissionStrength())), adjusted_light_levels.y)$2");
        }

        // Coverage is optional: some profiles let Iris perform the alpha test.
        if (color != null) {
            String alpha = color.group(1) + ".a";
            body = Pattern.compile("\\bif\\s*\\(\\s*" + Pattern.quote(alpha) + "\\s*<\\s*0\\.1f?\\b")
                    .matcher(body).replaceFirst("mmdTestPackedAlpha(" + alpha + ");\n$0");
        }
        String lighting = SCENE_LIGHT.matcher(source).find() && VIEW_FROM_SCENE.matcher(source).find()
                ? SCENE_LIGHT_IN_VIEW : LOCAL_LIGHT;
        return new FragmentHooks(source.substring(0, start) + body + source.substring(end),
                afterMaterial, lighting, "packed scene-space normals", true);
    }

    private static String patchDirectionalLighting(String source) {
        source = DIRECTIONAL_LIGHT_CALL.matcher(source).replaceFirst("emission = max(emission, mmdEmissionStrength());\n$0");
        // The model's Toon ramp owns directional shading. Keep the pack's
        // shadow lookup and geometric bias, as well as its wet-specular normal.
        source = DIRECTIONAL_GEOMETRY.matcher(source).replaceFirst("""
                vec3 geoNormal = mmdShadingNormal(normalM);
                noDirectionalShading = noDirectionalShading || mmdUsesToonLighting();
                normalM = mmdWetNormal(mmdShadingNormal(normalM));
                smoothnessG = mmdWetSmoothness(smoothnessG);
                smoothnessD = mmdWetSmoothness(smoothnessD);
                highlightMult = mmdWetHighlight(highlightMult);
                """);
        // Some profiles tint the sunlight before doing shadow-map sampling.
        source = DIRECTIONAL_COLOR_TINT.matcher(source).replaceFirst("if (!mmdUsesToonLighting()) {\n$0\n}");
        source = DIRECTIONAL_SHADOW_GATE.matcher(source).replaceFirst(
                "if (mmdUsesToonLighting()) NdotLM = mmdDrawingOutline() ? 0.58 : 0.72;\n$0");
        // Drive directional sunlight from our smooth cel factor so face and body share clean cel boundaries.
        return DIRECTIONAL_SHADOW_FACTOR.matcher(source).replaceFirst(
                "if (mmdUsesToonLighting()) NdotLM = mmdDirectionalLightFactor();\n$0");
    }

    private static int endOfMain(String source) {
        var main = MAIN.matcher(source);
        if (!main.find()) return -1;
        return endOfMain(source, main.end());
    }

    private static int endOfMain(String source, int bodyStart) {
        return matchingBrace(source, bodyStart, '{', '}');
    }

    private static int matchingBrace(String source, int bodyStart, char open, char close) {
        int depth = 1;
        for (int i = bodyStart; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == open) depth++;
            if (c == close && --depth == 0) return i;
        }
        return -1;
    }

    private static String insert(String source, String declarations, String mainCode) {
        var prologue = PROLOGUE.matcher(source);
        var main = MAIN.matcher(source);
        if (!prologue.find() || !main.find()) return null;
        return source.substring(0, prologue.end()) + "\n" + declarations + source.substring(prologue.end(), main.end())
                + "\n" + mainCode + "\n" + source.substring(main.end());
    }
}

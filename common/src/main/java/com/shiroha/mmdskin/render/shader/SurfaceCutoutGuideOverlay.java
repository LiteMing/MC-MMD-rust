package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.surface.SurfaceChannels;
import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.api.SurfaceCutoutApi;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper.AlphaResolver;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.surface.Decal;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.ObjIntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.lwjgl.opengl.ARBDrawBuffersBlend;
import org.lwjgl.opengl.EXTPolygonOffsetClamp;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL41C;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL33C.*;

/** Captures model-space guides into a screen-space ID mask for the GUI pass. */
public final class SurfaceCutoutGuideOverlay {
    private static final String CAPTURE_SHADER = "surface_cutout_guide";
    private static final String COMPOSITE_SHADER = "surface_cutout_guide_composite";
    private static final MaskTarget MASK = new MaskTarget();
    private static volatile Selection requestedGuide;
    // The capture belongs to this exact selection. Changing it invalidates the image.
    private static Selection captured;
    private static int vao, captureProgram, compositeProgram;
    private static int viewLocation, projectionLocation, texturedLocation, opacityLocation;
    private static int depthPassLocation, materialGroupLocation, radiiLocation;
    private static final int[] PATCH_GROUP_LOCATIONS = new int[SurfaceCutoutUniforms.LEGACY_LIMIT];
    private static SurfaceCutoutUniforms cutouts;
    /** Guide group per grid table row, uploaded for each guided material on this unit. */
    static final int GROUP_UNIT = 14;
    private static int groupTexture;
    private static int[] rowGroups = new int[64];
    /** Material canvas (sampler2DArray) for canvas-mark guides. Unit 15 is the last one OpenGL 3.3 guarantees. */
    static final int CANVAS_UNIT = 15;
    static final int CANVAS_CHANNELS = 1 | 2 | 8 | 16;
    private static int canvasMaskLocation;
    /** Decal guides: the selected decals go through their own rest-space grid on these units (strip texture, data). */
    static final int DECAL_STRIP_UNIT = 9, DECAL_DATA_UNIT = 10;
    /** Style bits (1 << style) a decal guide may select: the preset styles and strips. */
    static final int DECAL_STYLES = 0b1111110;
    static final int ACTIVE_DECAL_LIMIT = 8;
    private static int decalGuideLocation, decalActiveCountLocation;
    private static final int[] DECAL_ACTIVE_LOCATIONS = new int[ACTIVE_DECAL_LIMIT];
    private static SurfaceCanvasUniforms decalUniforms;
    private record GuideDecals(List<Decal> source, Selection selection, SurfaceCanvasClient.DecalSet set) {}
    /** The selected decals per owner, model and material, the same list while neither the decals nor the guide change. */
    private static final Map<String, GuideDecals> GUIDE_DECALS = new HashMap<>();

    private SurfaceCutoutGuideOverlay() {}

    /**
     * Every surface object a guide can name: cutout patches by key, whole materials, canvas channels and decals (by
     * style bits and seed; a null seed set takes every decal of those styles).
     */
    record Selection(WeakReference<Entity> entity, String model, Set<String> cutoutKeys,
                     Set<String> materialNames, String activeCutoutKey, Set<String> activeMaterialNames,
                     int canvasChannels, int decalStyles, Set<Integer> decalSeeds, Set<Integer> activeDecalSeeds) {
        /** Whether a decal guide selects this decal: one of its styles and, unless every seed is wanted, its seed. */
        boolean decalSelected(Decal decal) {
            if (decal == null || (decalStyles & (1 << decal.style())) == 0) return false;
            return decalSeeds == null || decalSeeds.contains(decal.seed());
        }

        /** Active seeds as the shaders pack them (seed mod 2^19), at most {@link #ACTIVE_DECAL_LIMIT}. */
        int[] activeDecalSlots() {
            return activeDecalSeeds.stream().mapToInt(seed -> Math.floorMod(seed, 1 << 19)).distinct().sorted()
                    .limit(ACTIVE_DECAL_LIMIT).toArray();
        }

        /** Channels of {@code canvasChannels} that this material's canvas holds, by its content flags. */
        int canvasMask(UUID owner, String material) {
            if (canvasChannels == 0 || owner == null || material == null) return 0;
            int flags = SurfaceCanvasClient.flags(owner, model, material);
            // Persistent mask channels (not decaying heat) and paint; the guide shader reads the preset components.
            int mask = canvasChannels & (((flags & 1) != 0 ? SurfaceChannels.persistentBits(SurfaceChannels.Group.MASK) : 0)
                    | ((flags & 2) != 0 ? SurfaceChannels.bits(SurfaceChannels.Group.PAINT) : 0));
            // 32 tells the shader the canvas keeps one layer per group (see surface_cutout_guide.frag.glsl).
            return mask != 0 && !SurfaceCanvasClient.split(owner, model, material) ? mask | 32 : mask;
        }

        boolean matches(Entity candidate, String model) {
            return candidate != null && entity.get() == candidate && this.model.equals(model) && !candidate.isRemoved();
        }

        int materialGroup(String material) {
            if (material == null || !materialNames.contains(material)) return 0;
            return activeMaterialNames.contains(material) ? -2 : 1;
        }

        int cutoutGroup(SurfaceCutoutApi.Patch patch, int index) {
            if (!model.equals(patch.model()) || !cutoutKeys.contains(patch.key())) return 0;
            int group = 100 + index;
            return patch.key().equals(activeCutoutKey) ? -group : group;
        }
    }

    /**
     * The one guide selection: replaces any guide before; nothing selected clears. Blank names, unknown channel and
     * style bits are dropped; active targets outside the selection are ignored. {@code decalSeeds} null takes every
     * decal of {@code decalStyles}, empty takes none.
     */
    public static void select(Entity entity, String model, String[] cutoutKeys, String[] materialNames, int canvasChannels,
                              int decalStyles, int[] decalSeeds, String activeCutoutKey, String[] activeMaterialNames,
                              int[] activeDecalSeeds) {
        Set<String> keys = names(cutoutKeys), materials = names(materialNames);
        int channels = canvasChannels & CANVAS_CHANNELS;
        Set<Integer> seeds = decalSeeds == null ? null : ints(decalSeeds);
        int styles = seeds != null && seeds.isEmpty() ? 0 : decalStyles & DECAL_STYLES;
        if (styles == 0) seeds = Set.of();
        if (keys.isEmpty() && materials.isEmpty() && channels == 0 && styles == 0) {
            clear();
            return;
        }
        String activeKey = activeCutoutKey != null && keys.contains(activeCutoutKey) ? activeCutoutKey : null;
        var activeMaterials = new HashSet<>(names(activeMaterialNames));
        activeMaterials.retainAll(materials);
        var activeSeeds = new HashSet<>(styles == 0 ? Set.of() : ints(activeDecalSeeds));
        if (seeds != null) activeSeeds.retainAll(seeds);
        Selection previous = requestedGuide;
        var next = new Selection(previous != null && previous.entity().get() == entity
                ? previous.entity() : new WeakReference<>(entity), model, keys, materials, activeKey,
                Set.copyOf(activeMaterials), channels, styles, seeds, Set.copyOf(activeSeeds));
        if (!next.equals(previous)) requestedGuide = next;
    }

    private static Set<String> names(String[] values) {
        if (values == null || values.length == 0) return Set.of();
        var result = new HashSet<String>();
        for (String value : values) {
            if (value != null && !value.isBlank()) result.add(value);
        }
        return Set.copyOf(result);
    }

    private static Set<Integer> ints(int[] values) {
        if (values == null || values.length == 0) return Set.of();
        var result = new HashSet<Integer>();
        for (int value : values) result.add(value);
        return Set.copyOf(result);
    }

    /** The selected decals of one material, the same set while its decals and the guide stay the same. */
    static SurfaceCanvasClient.DecalSet guideDecals(UUID owner, Selection selection, String material) {
        if (owner == null || material == null || selection.decalStyles() == 0) return SurfaceCanvasClient.DecalSet.EMPTY;
        var source = SurfaceCanvasClient.decals(owner, selection.model(), material);
        if (source.isEmpty()) return SurfaceCanvasClient.DecalSet.EMPTY;
        String key = owner + "\u0000" + selection.model() + "\u0000" + material;
        GuideDecals cached = GUIDE_DECALS.get(key);
        if (cached != null && cached.source() == source.all() && cached.selection() == selection) return cached.set();
        var picked = source.all().stream().filter(d -> !d.isGapFill() && selection.decalSelected(d)).toList();
        var set = picked.isEmpty() ? SurfaceCanvasClient.DecalSet.EMPTY : SurfaceCanvasClient.DecalSet.of(picked);
        if (GUIDE_DECALS.size() >= 64) GUIDE_DECALS.clear();
        GUIDE_DECALS.put(key, new GuideDecals(source.all(), selection, set));
        return set;
    }

    public static void clear() {
        requestedGuide = null;
    }

    public static void beginFrame() {
        captured = null;
    }

    static Selection selectionFor(Entity entity, String model) {
        Selection selection = requestedGuide;
        return selection != null && selection.matches(entity, model) ? selection : null;
    }

    public static boolean requested(Entity entity, String model, RenderScene scene) {
        return selectionFor(entity, model) != null && scene != null && scene.isWorldScene()
                && !IrisCompat.isRenderingShadows();
    }

    public static void capture(Entity entity, String model, int positions, IntSupplier restPositions, int uv,
                               int indices, int indexSize, int indexType, ModelMaterial[] materials, ByteBuffer meshes,
                               int count, AlphaResolver alpha, FloatBuffer view, FloatBuffer projection) {
        Selection selection = selectionFor(entity, model);
        if (selection == null || positions == 0 || indices == 0 || count == 0) return;

        List<SurfaceCutoutApi.Patch> patches = SurfaceCutoutApi.forDraw(entity);
        UUID canvasOwner = SurfaceCanvasClient.owner(entity);
        boolean canvas = selection.canvasChannels() != 0 && SurfaceCanvasClient.hasCanvas(canvasOwner, model);
        boolean decals = selection.decalStyles() != 0 && SurfaceCanvasClient.hasCanvas(canvasOwner, model);
        // The canvas side (left/right layer) is chosen by the rest-space x, like the Toon shader.
        // Decals lie in rest space too.
        int reference = canvas || decals || patches.stream().anyMatch(patch -> patch.model().equals(model))
                ? restPositions.getAsInt() : 0;
        if (reference == 0) patches = List.of();
        if (reference == 0) decals = false;
        var patchGroups = new HashMap<String, Integer>();
        var patchMaterials = new HashSet<String>();
        for (int i = 0; i < patches.size(); i++) {
            var patch = patches.get(i);
            int group = selection.cutoutGroup(patch, i);
            if (group == 0) continue;
            patchGroups.put(patch.key(), group);
            patchMaterials.addAll(patch.materials());
        }
        if (selection.materialNames().isEmpty() && patchGroups.isEmpty() && !canvas && !decals) return;
        if (captureProgram == 0) initCaptureProgram();
        if (captureProgram < 0) return;

        try (MemoryStack stack = MemoryStack.stackPush()) {
            var caps = GL.getCapabilities();
            var viewport = stack.mallocFloat(4);
            if (caps.OpenGL41) GL41C.glGetFloati_v(GL_VIEWPORT, 0, viewport);
            else glGetFloatv(GL_VIEWPORT, viewport);
            int width = (int) viewport.get(2), height = (int) viewport.get(3);
            if (width <= 0 || height <= 0) return;
            var colorMask = stack.malloc(4);
            glGetBooleani_v(GL_COLOR_WRITEMASK, 0, colorMask);
            int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING), renderbuffer = glGetInteger(GL_RENDERBUFFER_BINDING);
            int oldProgram = glGetInteger(GL_CURRENT_PROGRAM), oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
            int array = glGetInteger(GL_ARRAY_BUFFER_BINDING), active = glGetInteger(GL_ACTIVE_TEXTURE);
            int depthFunc = glGetInteger(GL_DEPTH_FUNC), cullMode = glGetInteger(GL_CULL_FACE_MODE);
            boolean reverse = depthFunc == GL_GREATER || depthFunc == GL_GEQUAL;
            boolean writeDepth = glGetBoolean(GL_DEPTH_WRITEMASK), depth = glIsEnabled(GL_DEPTH_TEST);
            boolean cull = glIsEnabled(GL_CULL_FACE), stencil = glIsEnabled(GL_STENCIL_TEST);
            boolean scissor = glIsEnabledi(GL_SCISSOR_TEST, 0), blend = glIsEnabledi(GL_BLEND, 0);
            boolean logic = glIsEnabled(GL_COLOR_LOGIC_OP), offset = glIsEnabled(GL_POLYGON_OFFSET_FILL);
            float factor = glGetFloat(GL_POLYGON_OFFSET_FACTOR), units = glGetFloat(GL_POLYGON_OFFSET_UNITS);
            boolean clampSupported = caps.OpenGL46 || caps.GL_EXT_polygon_offset_clamp;
            float clamp = clampSupported ? glGetFloat(GL46C.GL_POLYGON_OFFSET_CLAMP) : 0f;
            glActiveTexture(GL_TEXTURE0 + GROUP_UNIT);
            int groupBinding = glGetInteger(GL_TEXTURE_BINDING_2D);
            glActiveTexture(GL_TEXTURE0 + CANVAS_UNIT);
            int canvasBinding = glGetInteger(GL_TEXTURE_BINDING_2D_ARRAY);
            glActiveTexture(GL_TEXTURE0 + DECAL_DATA_UNIT);
            int decalDataBinding = glGetInteger(GL_TEXTURE_BINDING_2D);
            glActiveTexture(GL_TEXTURE0 + DECAL_STRIP_UNIT);
            int decalStripBinding = glGetInteger(GL_TEXTURE_BINDING_2D);
            glActiveTexture(GL_TEXTURE0);
            int texture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
            try {
                captured = null;
                if (!MASK.bind(width, height)) return;
                viewport(caps.OpenGL41, 0, 0, width, height);
                glDisablei(GL_SCISSOR_TEST, 0);
                glDisablei(GL_BLEND, 0);
                glDisable(GL_STENCIL_TEST);
                glDisable(GL_COLOR_LOGIC_OP);
                glDisable(GL_POLYGON_OFFSET_FILL);
                glEnable(GL_DEPTH_TEST);
                glDepthFunc(reverse ? GL_GEQUAL : GL_LEQUAL);
                glCullFace(GL_BACK);
                glColorMaski(0, true, true, true, true);
                glDepthMask(true);
                glClearBufferiv(GL_COLOR, 0, stack.ints(0, 0, 0, 0));
                glClearBufferfv(GL_DEPTH, 0, stack.floats(reverse ? 0f : 1f));

                glUseProgram(captureProgram);
                glUniformMatrix4fv(viewLocation, false, view);
                glUniformMatrix4fv(projectionLocation, false, projection);
                glBindVertexArray(vao);
                attribute(0, positions, 3);
                attribute(1, uv, 2);
                attribute(2, reference, 3);
                glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indices);
                glBindSampler(0, 0);
                cutouts.select(patches, model);

                glColorMaski(0, false, false, false, false);
                glUniform1i(depthPassLocation, 1);
                drawMeshes(indexSize, indexType, materials, meshes, count, alpha, uv != 0,
                        null, Set.of(), Map.of(), null, null);

                glColorMaski(0, true, true, true, true);
                glDepthMask(false);
                glEnable(GL_POLYGON_OFFSET_FILL);
                glPolygonOffset(0f, reverse ? 1f : -1f);
                glUniform1i(depthPassLocation, 0);
                drawMeshes(indexSize, indexType, materials, meshes, count, alpha, uv != 0,
                        selection, patchMaterials, patchGroups, canvas ? canvasOwner : null, decals ? canvasOwner : null);
                captured = selection;
            } finally {
                cutouts.clear();
                glActiveTexture(GL_TEXTURE0 + DECAL_DATA_UNIT);
                glBindTexture(GL_TEXTURE_2D, decalDataBinding);
                glActiveTexture(GL_TEXTURE0 + DECAL_STRIP_UNIT);
                glBindTexture(GL_TEXTURE_2D, decalStripBinding);
                glActiveTexture(GL_TEXTURE0 + GROUP_UNIT);
                glBindTexture(GL_TEXTURE_2D, groupBinding);
                glActiveTexture(GL_TEXTURE0 + CANVAS_UNIT);
                glBindTexture(GL_TEXTURE_2D_ARRAY, canvasBinding);
                glActiveTexture(GL_TEXTURE0);
                glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
                glBindRenderbuffer(GL_RENDERBUFFER, renderbuffer);
                viewport(caps.OpenGL41, viewport.get(0), viewport.get(1), viewport.get(2), viewport.get(3));
                glUseProgram(oldProgram);
                glBindVertexArray(oldVao);
                glBindBuffer(GL_ARRAY_BUFFER, array);
                glBindTexture(GL_TEXTURE_2D, texture);
                glBindSampler(0, sampler);
                glActiveTexture(active);
                glColorMaski(0, colorMask.get(0) != 0, colorMask.get(1) != 0, colorMask.get(2) != 0, colorMask.get(3) != 0);
                glDepthMask(writeDepth);
                glDepthFunc(depthFunc);
                setEnabled(GL_DEPTH_TEST, depth);
                glCullFace(cullMode);
                setEnabled(GL_CULL_FACE, cull);
                setEnabled(GL_STENCIL_TEST, stencil);
                setEnabled(GL_COLOR_LOGIC_OP, logic);
                if (caps.OpenGL46) GL46C.glPolygonOffsetClamp(factor, units, clamp);
                else if (clampSupported) EXTPolygonOffsetClamp.glPolygonOffsetClampEXT(factor, units, clamp);
                else glPolygonOffset(factor, units);
                setEnabled(GL_POLYGON_OFFSET_FILL, offset);
                if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
                if (blend) glEnablei(GL_BLEND, 0);
            }
        }
    }

    private static void drawMeshes(int indexSize, int indexType, ModelMaterial[] materials,
                                   ByteBuffer meshes, int count, AlphaResolver alpha, boolean hasUv,
                                   Selection selection, Set<String> patchMaterials, Map<String, Integer> patchGroups,
                                   UUID canvasOwner, UUID decalOwner) {
        boolean depthPass = selection == null;
        int[] rows = {0};
        if (!depthPass && decalOwner != null) {
            int[] active = selection.activeDecalSlots();
            glUniform1i(decalActiveCountLocation, active.length);
            for (int i = 0; i < active.length; i++) glUniform1i(DECAL_ACTIVE_LOCATIONS[i], active[i]);
        }
        // Grid path: slot is the table row, gathered into a texture. Loop path: slot is the uniform index.
        ObjIntConsumer<SurfaceCutoutApi.Patch> gatherGroup = (patch, slot) -> {
            if (slot >= rowGroups.length) rowGroups = java.util.Arrays.copyOf(rowGroups, Math.max(slot + 1, rowGroups.length * 2));
            rowGroups[slot] = patchGroups.getOrDefault(patch.key(), 0);
            rows[0] = Math.max(rows[0], slot + 1);
        };
        for (int i = 0; i < count; i++) {
            int base = i * 20;
            int id = meshes.getInt(base);
            boolean visible = meshes.get(base + 16) != 0;
            float opacity = visible ? alpha.resolve(id, meshes.getFloat(base + 12)) : 0f;
            ModelMaterial material = materials[id];
            if (depthPass) {
                if (opacity < 0.001f) continue;
                cutouts.bind(material.name);
            } else {
                int group = selection.materialGroup(material.name);
                boolean hasHoles = opacity >= 0.001f && material.name != null && patchMaterials.contains(material.name);
                int canvasMask = opacity >= 0.001f ? selection.canvasMask(canvasOwner, material.name) : 0;
                var decals = opacity >= 0.001f && decalOwner != null
                        ? guideDecals(decalOwner, selection, material.name) : SurfaceCanvasClient.DecalSet.EMPTY;
                if (group == 0 && !hasHoles && canvasMask == 0 && decals.isEmpty()) continue;
                glUniform1i(materialGroupLocation, group);
                glUniform1i(canvasMaskLocation, canvasMask);
                glUniform1i(decalGuideLocation, decals.isEmpty() ? 0 : 1);
                // The guide's own grid key; its units are put back by capture, not by SurfaceDecalGrid.restore.
                if (!decals.isEmpty()) SurfaceDecalGrid.withoutSaving(() -> decalUniforms.upload(decals,
                        "guide\u0000" + decalOwner + "\u0000" + selection.model() + "\u0000" + material.name));
                if (canvasMask != 0) {
                    glActiveTexture(GL_TEXTURE0 + CANVAS_UNIT);
                    glBindTexture(GL_TEXTURE_2D_ARRAY, SurfaceCanvasClient.texture(canvasOwner, selection.model(), material.name));
                    glActiveTexture(GL_TEXTURE0);
                }
                rows[0] = 0;
                cutouts.bind(hasHoles ? material.name : null, gatherGroup);
                if (cutouts.boundGrid()) SurfaceCutoutGrid.uploadColumn(groupTexture, GROUP_UNIT, rowGroups, rows[0]);
                else for (int slot = 0; slot < rows[0] && slot < PATCH_GROUP_LOCATIONS.length; slot++)
                    glUniform1i(PATCH_GROUP_LOCATIONS[slot], rowGroups[slot]);
            }
            setEnabled(GL_CULL_FACE, meshes.get(base + 17) == 0);
            int diffuse = hasUv ? material.tex : 0;
            glBindTexture(GL_TEXTURE_2D, diffuse);
            glUniform1i(texturedLocation, diffuse != 0 ? 1 : 0);
            glUniform1f(opacityLocation, opacity);
            glDrawElements(GL_TRIANGLES, meshes.getInt(base + 8), indexType, (long) meshes.getInt(base + 4) * indexSize);
        }
    }

    private static void initCaptureProgram() {
        captureProgram = compile(CAPTURE_SHADER, "Surface cutout guide capture");
        if (captureProgram < 0) return;
        vao = glGenVertexArrays();
        viewLocation = glGetUniformLocation(captureProgram, "view");
        projectionLocation = glGetUniformLocation(captureProgram, "projection");
        texturedLocation = glGetUniformLocation(captureProgram, "textured");
        opacityLocation = glGetUniformLocation(captureProgram, "opacity");
        depthPassLocation = glGetUniformLocation(captureProgram, "depthPass");
        materialGroupLocation = glGetUniformLocation(captureProgram, "materialGroup");
        canvasMaskLocation = glGetUniformLocation(captureProgram, "canvasMask");
        decalGuideLocation = glGetUniformLocation(captureProgram, "decalGuide");
        decalActiveCountLocation = glGetUniformLocation(captureProgram, "decalActiveCount");
        for (int i = 0; i < DECAL_ACTIVE_LOCATIONS.length; i++) {
            DECAL_ACTIVE_LOCATIONS[i] = glGetUniformLocation(captureProgram, "decalActive[" + i + "]");
        }
        for (int i = 0; i < PATCH_GROUP_LOCATIONS.length; i++) {
            PATCH_GROUP_LOCATIONS[i] = glGetUniformLocation(captureProgram, "patchGroups[" + i + "]");
        }
        cutouts = new SurfaceCutoutUniforms(captureProgram, SurfaceCutoutUniforms.GRID_UNIT, SurfaceCutoutUniforms.TABLE_UNIT);
        groupTexture = glGenTextures();
        int groups = glGetUniformLocation(captureProgram, "patchGroupTable");
        int canvasSampler = glGetUniformLocation(captureProgram, "canvas");
        int sharedCanvasSampler = glGetUniformLocation(captureProgram, "mmdSurfaceCanvas");
        int previous = glGetInteger(GL_CURRENT_PROGRAM);
        glUseProgram(captureProgram);
        if (groups >= 0) glUniform1i(groups, GROUP_UNIT);
        // Never leave the array sampler on unit 0 with the diffuse sampler2D.
        if (canvasSampler >= 0) glUniform1i(canvasSampler, CANVAS_UNIT);
        if (sharedCanvasSampler >= 0) glUniform1i(sharedCanvasSampler, CANVAS_UNIT);
        glUseProgram(previous);
        // The shared decal code (surface_canvas.glsl) reads the selected decals' grid; it sets its own sampler units.
        decalUniforms = new SurfaceCanvasUniforms(captureProgram);
        decalUniforms.setUnits(DECAL_DATA_UNIT, DECAL_STRIP_UNIT);
    }

    private static int compile(String shader, String label) {
        int program = ShaderCompiler.compileRenderProgram(SurfaceShaderSource.load(shader + ".vert.glsl"),
                SurfaceShaderSource.load(shader + ".frag.glsl"), label);
        return program == 0 ? -1 : program;
    }

    private static void attribute(int location, int buffer, int size) {
        if (buffer == 0) {
            glDisableVertexAttribArray(location);
            return;
        }
        glBindBuffer(GL_ARRAY_BUFFER, buffer);
        glVertexAttribPointer(location, size, GL_FLOAT, false, 0, 0L);
        glEnableVertexAttribArray(location);
    }

    public static void drawOverlay() {
        if (captured == null || !RenderSystem.isOnRenderThread()) return;
        drawOverlay(Minecraft.getInstance().getWindow().getGuiScaledWidth());
    }

    static void drawOverlay(int guiWidth) {
        Selection selection = captured;
        captured = null;
        if (selection == null || selection != requestedGuide || guiWidth <= 0) return;
        Entity entity = selection.entity().get();
        if (entity == null || entity.isRemoved()) return;
        if (compositeProgram == 0) {
            compositeProgram = compile(COMPOSITE_SHADER, "Surface cutout guide composite");
            if (compositeProgram > 0) radiiLocation = glGetUniformLocation(compositeProgram, "radii");
        }
        if (compositeProgram < 0) return;

        int oldProgram = glGetInteger(GL_CURRENT_PROGRAM), oldVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        boolean depth = glIsEnabled(GL_DEPTH_TEST), cull = glIsEnabled(GL_CULL_FACE);
        boolean blend = glIsEnabledi(GL_BLEND, 0), logic = glIsEnabled(GL_COLOR_LOGIC_OP);
        var caps = GL.getCapabilities();
        boolean indexedBlend = caps.OpenGL40 || caps.GL_ARB_draw_buffers_blend;
        int srcRgb = blendState(GL_BLEND_SRC_RGB, indexedBlend), dstRgb = blendState(GL_BLEND_DST_RGB, indexedBlend);
        int srcAlpha = blendState(GL_BLEND_SRC_ALPHA, indexedBlend), dstAlpha = blendState(GL_BLEND_DST_ALPHA, indexedBlend);
        int eqRgb = blendState(GL_BLEND_EQUATION_RGB, indexedBlend), eqAlpha = blendState(GL_BLEND_EQUATION_ALPHA, indexedBlend);
        glActiveTexture(GL_TEXTURE0);
        int texture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
        try {
            glBindTexture(GL_TEXTURE_2D, MASK.ids);
            glBindSampler(0, 0);
            glUseProgram(compositeProgram);
            float scale = (float) MASK.width / guiWidth;
            glUniform2i(radiiLocation, Math.max(1, Math.round(1.6f * scale)), Math.max(1, Math.round(2.5f * scale)));
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            glDisable(GL_COLOR_LOGIC_OP);
            glEnablei(GL_BLEND, 0);
            setBlend(GL_FUNC_ADD, GL_FUNC_ADD, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA, GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
            glBindVertexArray(vao);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } finally {
            glBindVertexArray(oldVao);
            setEnabled(GL_DEPTH_TEST, depth);
            setEnabled(GL_CULL_FACE, cull);
            setEnabled(GL_COLOR_LOGIC_OP, logic);
            setBlend(eqRgb, eqAlpha, srcRgb, dstRgb, srcAlpha, dstAlpha);
            if (!blend) glDisablei(GL_BLEND, 0);
            glUseProgram(oldProgram);
            glBindTexture(GL_TEXTURE_2D, texture);
            glBindSampler(0, sampler);
            glActiveTexture(active);
        }
    }

    private static int blendState(int name, boolean indexed) {
        return indexed ? glGetIntegeri(name, 0) : glGetInteger(name);
    }

    private static void setBlend(int eqRgb, int eqAlpha, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
        var caps = GL.getCapabilities();
        if (caps.OpenGL40) {
            GL40C.glBlendEquationSeparatei(0, eqRgb, eqAlpha);
            GL40C.glBlendFuncSeparatei(0, srcRgb, dstRgb, srcAlpha, dstAlpha);
        } else if (caps.GL_ARB_draw_buffers_blend) {
            ARBDrawBuffersBlend.glBlendEquationSeparateiARB(0, eqRgb, eqAlpha);
            ARBDrawBuffersBlend.glBlendFuncSeparateiARB(0, srcRgb, dstRgb, srcAlpha, dstAlpha);
        } else {
            glBlendEquationSeparate(eqRgb, eqAlpha);
            glBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }
    }

    private static void setEnabled(int capability, boolean enabled) {
        if (enabled) glEnable(capability);
        else glDisable(capability);
    }

    private static void viewport(boolean indexed, float x, float y, float width, float height) {
        if (indexed) GL41C.glViewportIndexedf(0, x, y, width, height);
        else glViewport((int) x, (int) y, (int) width, (int) height);
    }

    public static void release() {
        clear();
        beginFrame();
        MASK.release();
        if (vao != 0) glDeleteVertexArrays(vao);
        if (captureProgram > 0) glDeleteProgram(captureProgram);
        if (compositeProgram > 0) glDeleteProgram(compositeProgram);
        if (groupTexture != 0) glDeleteTextures(groupTexture);
        vao = captureProgram = compositeProgram = groupTexture = 0;
        cutouts = null;
        decalUniforms = null;
        GUIDE_DECALS.clear();
    }

    private static final class MaskTarget {
        private int framebuffer, ids, depthBuffer, width, height;
        private boolean complete;

        boolean bind(int width, int height) {
            if (framebuffer == 0) framebuffer = glGenFramebuffers();
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            if (this.width == width && this.height == height) return complete;
            if (ids == 0) ids = glGenTextures();
            glBindTexture(GL_TEXTURE_2D, ids);
            int unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            try {
                glTexImage2D(GL_TEXTURE_2D, 0, GL_RG16I, width, height, 0, GL_RG_INTEGER, GL_SHORT, 0L);
            } finally {
                glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack);
            }
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, ids, 0);
            if (depthBuffer == 0) depthBuffer = glGenRenderbuffers();
            glBindRenderbuffer(GL_RENDERBUFFER, depthBuffer);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT32F, width, height);
            glFramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depthBuffer);
            complete = glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
            this.width = width;
            this.height = height;
            return complete;
        }

        void release() {
            if (ids != 0) glDeleteTextures(ids);
            if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
            if (depthBuffer != 0) glDeleteRenderbuffers(depthBuffer);
            framebuffer = ids = depthBuffer = width = height = 0;
            complete = false;
        }
    }
}

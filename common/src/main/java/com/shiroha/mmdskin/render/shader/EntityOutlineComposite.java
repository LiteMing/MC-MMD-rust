package com.shiroha.mmdskin.render.shader;

import org.lwjgl.system.MemoryStack;

import static org.lwjgl.opengl.GL33C.*;

/** A supersampled silhouette shared by highlighted PMX actors in one world frame. */
public final class EntityOutlineComposite {
    private static final String VERTEX = """
            #version 330 core
            out vec2 uv;
            void main() {
                uv = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(uv * 2.0 - 1.0, 0.0, 1.0);
            }
            """;

    private static final String FRAGMENT = """
            #version 330 core
            uniform sampler2D silhouette;
            in vec2 uv;
            out vec4 color;
            const vec2 dirs[8] = vec2[8](
                vec2(1,0), vec2(0,1), vec2(-1,0), vec2(0,-1),
                vec2(0.7071,0.7071), vec2(-0.7071,0.7071),
                vec2(-0.7071,-0.7071), vec2(0.7071,-0.7071));
            vec4 strokeAt(vec2 point, vec2 pixel) {
                vec4 center = textureLod(silhouette, point, 0.0);
                vec4 ink = center;
                float lo = center.a, hi = center.a, outerLo = lo, outerHi = hi;
                for (int i = 0; i < 8; ++i) {
                    vec2 stepUV = dirs[i] * pixel;
                    vec4 nearSample = textureLod(silhouette, point + stepUV * 1.10, 0.0);
                    vec4 farSample = textureLod(silhouette, point + stepUV * 2.95, 0.0);
                    lo = min(lo, nearSample.a);
                    hi = max(hi, nearSample.a);
                    outerLo = min(outerLo, farSample.a);
                    outerHi = max(outerHi, farSample.a);
                    if (nearSample.a > ink.a) ink = nearSample;
                    if (farSample.a > ink.a) ink = farSample;
                }
                float core = hi - lo;
                float rim = max(core, outerHi - outerLo) * 0.96;
                float coverage = core + rim * (1.0 - core);
                vec3 team = ink.rgb / max(ink.a, 0.001);
                vec3 bright = mix(team, vec3(1), 0.60);
                vec3 dark = vec3(0.024) + team * 0.04;
                return vec4(dark * (coverage - core) + bright * core, coverage);
            }
            void main() {
                vec2 pixel = fwidth(uv);
                // Skip homogeneous areas before sampling the subpixel stroke. At level four
                // each cell spans at least four output pixels, including at the maximum scale.
                vec2 extent = 3.9 * pixel;
                vec4 coarse = vec4(textureLod(silhouette, uv - extent, 4.0).a,
                                   textureLod(silhouette, uv + extent, 4.0).a,
                                   textureLod(silhouette, uv + vec2(extent.x,-extent.y), 4.0).a,
                                   textureLod(silhouette, uv + vec2(-extent.x,extent.y), 4.0).a);
                float mid = textureLod(silhouette, uv, 4.0).a;
                if ((mid == 0.0 && all(equal(coarse, vec4(0)))) ||
                    (mid == 1.0 && all(equal(coarse, vec4(1))))) discard;
                // Integrate the finished bright core AND rim with a separable tent.
                // Filtering premultiplied colors keeps dark fringes out of partial white pixels.
                vec4 sum = vec4(0);
                for (int y = -1; y <= 1; ++y)
                    for (int x = -1; x <= 1; ++x) {
                        float weight = float((2 - abs(x)) * (2 - abs(y))) / 16.0;
                        sum += strokeAt(uv + vec2(x,y) * pixel * 0.80, pixel) * weight;
                    }
                if (sum.a <= 0.001) discard;
                color = vec4(sum.rgb / sum.a, sum.a);
            }
            """;

    private static int program, vao, framebuffer, texture, width, height;
    private static int screenWidth, screenHeight;
    private static boolean ready, pending;

    private EntityOutlineComposite() {}

    public static void beginFrame() { pending = false; }

    static int framebuffer() { return framebuffer; }
    static int width() { return width; }
    static int height() { return height; }

    static boolean prepare(int w, int h) {
        if (w < 1 || h < 1 || program < 0) return false;
        if (program == 0) {
            program = ShaderCompiler.compileRenderProgram(VERTEX, FRAGMENT, "PMX smooth outline");
            if (program == 0) {
                program = -1;
                return false;
            }
            vao = glGenVertexArrays();
            framebuffer = glGenFramebuffers();
            texture = glGenTextures();
        }
        if (w != screenWidth || h != screenHeight) {
            screenWidth = w;
            screenHeight = h;
            pending = false;
            ready = resize(w, h);
        }
        if (!ready) return false;
        if (!pending) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
                var mask = stack.malloc(4);
                glGetBooleani_v(GL_COLOR_WRITEMASK, 0, mask);
                boolean scissor = glIsEnabledi(GL_SCISSOR_TEST, 0);
                try {
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
                    glColorMaski(0, true, true, true, true);
                    glDisablei(GL_SCISSOR_TEST, 0);
                    glClearBufferfv(GL_COLOR, 0, stack.floats(0f, 0f, 0f, 0f));
                } finally {
                    if (scissor) glEnablei(GL_SCISSOR_TEST, 0);
                    glColorMaski(0, mask.get(0) != 0, mask.get(1) != 0, mask.get(2) != 0, mask.get(3) != 0);
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
                }
            }
            pending = true;
        }
        return true;
    }

    private static boolean resize(int w, int h) {
        int maxSize = glGetInteger(GL_MAX_TEXTURE_SIZE);
        // Limit the base level to 64 MiB. Lower resolutions can use four subpixels per axis.
        double scale = Math.min(4.0, Math.min((double) maxSize / Math.max(w, h),
                Math.sqrt((4096.0 * 4096.0) / ((double) w * h))));
        width = Math.max(1, (int) (w * scale));
        height = Math.max(1, (int) (h * scale));
        int draw = glGetInteger(GL_DRAW_FRAMEBUFFER_BINDING);
        int boundTexture = glGetInteger(GL_TEXTURE_BINDING_2D);
        int unpack = glGetInteger(GL_PIXEL_UNPACK_BUFFER_BINDING);
        try {
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
            glBindTexture(GL_TEXTURE_2D, texture);
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, 0L);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 4);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_NEAREST);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
            glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, framebuffer);
            glFramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, texture, 0);
            return glCheckFramebufferStatus(GL_DRAW_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE;
        } finally {
            glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
            glBindTexture(GL_TEXTURE_2D, boundTexture);
            glBindBuffer(GL_PIXEL_UNPACK_BUFFER, unpack);
        }
    }

    /** Called immediately after vanilla composites outlines with its straight-alpha blend state. */
    public static void draw() {
        if (!pending) return;
        pending = false;
        int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
        int previousVao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int active = glGetInteger(GL_ACTIVE_TEXTURE);
        boolean depth = glIsEnabled(GL_DEPTH_TEST), cull = glIsEnabled(GL_CULL_FACE);
        glActiveTexture(GL_TEXTURE0);
        int boundTexture = glGetInteger(GL_TEXTURE_BINDING_2D), sampler = glGetInteger(GL_SAMPLER_BINDING);
        try {
            glDisable(GL_DEPTH_TEST);
            glDisable(GL_CULL_FACE);
            glUseProgram(program);
            glBindVertexArray(vao);
            glBindTexture(GL_TEXTURE_2D, texture);
            glBindSampler(0, 0);
            glGenerateMipmap(GL_TEXTURE_2D);
            glDrawArrays(GL_TRIANGLES, 0, 3);
        } finally {
            glBindSampler(0, sampler);
            glBindTexture(GL_TEXTURE_2D, boundTexture);
            glActiveTexture(active);
            glBindVertexArray(previousVao);
            glUseProgram(previousProgram);
            if (cull) glEnable(GL_CULL_FACE);
            if (depth) glEnable(GL_DEPTH_TEST);
        }
    }

    static void clear() {
        if (program > 0) glDeleteProgram(program);
        glDeleteVertexArrays(vao);
        glDeleteFramebuffers(framebuffer);
        glDeleteTextures(texture);
        program = vao = framebuffer = texture = screenWidth = screenHeight = width = height = 0;
        pending = ready = false;
    }
}

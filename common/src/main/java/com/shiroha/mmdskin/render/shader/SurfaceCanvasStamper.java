package com.shiroha.mmdskin.render.shader;

import org.lwjgl.opengl.GL33C;

/** OpenGL 3.3 canvas-rasterizer limits and shader source locations. */
public final class SurfaceCanvasStamper {
    public static final int WIDTH = 256;
    public static final int HEIGHT = 256;
    public static final String VERTEX_SHADER = "shader/surface_canvas_stamp.vert.glsl";
    public static final String GEOMETRY_SHADER = "shader/surface_canvas_stamp.geom.glsl";
    public static final String FRAGMENT_SHADER = "shader/surface_canvas_stamp.frag.glsl";

    private SurfaceCanvasStamper() {}

    public static int glVersion() { return GL33C.glGetInteger(GL33C.GL_MAJOR_VERSION) * 100
            + GL33C.glGetInteger(GL33C.GL_MINOR_VERSION); }
}

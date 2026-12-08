package com.shiroha.mmdskin.surface;

/** A discrete rest-space wound or bandage baked into a canvas decal layer. */
public record Decal(String material, int style, double x, double y, double z,
                    double rx, double ry, double rz, int rgb, double opacity,
                    double jagged, int seed) {}

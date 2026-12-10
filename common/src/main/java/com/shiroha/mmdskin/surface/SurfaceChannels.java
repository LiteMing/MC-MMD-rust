package com.shiroha.mmdskin.surface;

import java.util.ArrayList;
import java.util.List;

/**
 * Registry of surface canvas channels and decal palettes. MmdSkin gives them no gameplay meaning: a channel is a
 * storage slot (layer group, RGBA component, wire bit) plus a look, which is a generic blend primitive with
 * parameters. The presets reproduce the 0.9.50 appearance exactly under the old {@code CHANNEL_*} bits and
 * {@code DECAL_*} styles, so callers of the old API see no change. Packs registering their own channels comes later
 * (surface API generalization, step 3); until then {@link #register} is internal.
 */
public final class SurfaceChannels {
    /** Canvas layer groups: scalar mask RGBA, premultiplied paint, transient premultiplied wet film. */
    public enum Group { MASK, PAINT, WET }

    /** Looks for mask channels, applied in registration order. */
    public static final int LOOK_NONE = 0;
    /** Multiplies by a colour with noise grain at the edge: colorA tint, colorB.xy grain brightness range. */
    public static final int LOOK_GRAIN_TINT = 1;
    /** Mixes toward colorA by value × strength. */
    public static final int LOOK_MIX = 2;
    /** Hard noisy contour at {@code threshold} with a darker rim: colorA light, colorB dark, mixed by cover. */
    public static final int LOOK_CONTOUR = 3;

    /** Look parameters; their use per mode is documented on the modes and in surface_canvas.glsl. */
    public record Look(int mode, float strength, boolean skipFacial, float[] colorA, float[] colorB,
                       float noise1, float noise2, float amp, float threshold, float rim, float cover) {
        public Look {
            colorA = rgb(colorA);
            colorB = rgb(colorB);
        }
        static Look none() { return new Look(LOOK_NONE, 0, false, null, null, 0, 0, 0, 0, 0, 0); }
    }

    /**
     * {@code bit} is the channel's bit in stroke tags and masks (0 for channels without one, such as the wet film);
     * {@code component} is its RGBA index inside a MASK layer, -1 otherwise. Transient channels (heat) decay on the
     * client and are not offered to guides or saved strokes.
     */
    public record Channel(String id, int bit, Group group, int component, boolean persistent, Look look) {}

    /** Up to three colours a decal style mixes (see mmdDecal in surface_canvas.glsl). */
    public record DecalStyle(String id, int style, float[][] palette) {}

    public static final int MASK_SLOTS = 4, DECAL_STYLES = 5, DECAL_PALETTE = 3;

    private static final List<Channel> CHANNELS = new ArrayList<>();
    private static final DecalStyle[] STYLES = new DecalStyle[DECAL_STYLES + 1];
    private static int revision;

    static {
        // Order is application order in the material shaders: dirt, heat, soot, then blood on top.
        register(new Channel("legacy.dirt", 1, Group.MASK, 0, true, new Look(LOOK_GRAIN_TINT, .76f, true,
                new float[]{.34f, .27f, .18f}, new float[]{.88f, 1.12f, 0}, 38, 84, .14f, .005f, 0, 0)));
        register(new Channel("legacy.heat", 4, Group.MASK, 2, false, new Look(LOOK_MIX, .24f, false,
                new float[]{1, .48f, .46f}, null, 0, 0, 0, 0, 0, 0)));
        register(new Channel("legacy.soot", 8, Group.MASK, 3, true, new Look(LOOK_MIX, .72f, false,
                new float[]{.20f, .17f, .15f}, null, 0, 0, 0, 0, 0, 0)));
        register(new Channel("legacy.blood", 2, Group.MASK, 1, true, new Look(LOOK_CONTOUR, 0, false,
                new float[]{.54f, .04f, .07f}, new float[]{.24f, .015f, .03f}, 28, 68, .20f, .22f, .28f, .80f)));
        register(new Channel("legacy.paint", 16, Group.PAINT, -1, true, Look.none()));
        register(new Channel("legacy.wet", 0, Group.WET, -1, false, Look.none()));
        style(new DecalStyle("legacy.cut", 1, new float[][]{{.62f, .06f, .09f}, {.26f, .02f, .045f}}));
        // Bruise: the decal's own colour, mottled between palette[0].x and .y, coverage palette[0].z.
        style(new DecalStyle("legacy.bruise", 2, new float[][]{{.60f, 1.15f, .78f}}));
        style(new DecalStyle("legacy.burn", 3, new float[][]{{.14f, .07f, .045f}, {.36f, .11f, .06f}, {.66f, .18f, .12f}}));
        style(new DecalStyle("legacy.puncture", 4, new float[][]{{.58f, .05f, .085f}, {.24f, .015f, .035f}}));
        style(new DecalStyle("legacy.bandage", 5, new float[][]{{.92f, .86f, .76f}, {.98f, .96f, .91f}}));
    }

    private SurfaceChannels() {}

    /** Bumped on every change, so programs re-upload their look uniforms. */
    public static synchronized int revision() { return revision; }

    public static synchronized List<Channel> channels() { return List.copyOf(CHANNELS); }

    public static synchronized Channel byId(String id) {
        for (Channel c : CHANNELS) if (c.id().equals(id)) return c;
        return null;
    }

    public static synchronized Channel byBit(int bit) {
        if (bit == 0) return null;
        for (Channel c : CHANNELS) if (c.bit() == bit) return c;
        return null;
    }

    /** OR of the bits of every channel in the group. */
    public static synchronized int bits(Group group) {
        int bits = 0;
        for (Channel c : CHANNELS) if (c.group() == group) bits |= c.bit();
        return bits;
    }

    public static synchronized int persistentBits(Group group) {
        int bits = 0;
        for (Channel c : CHANNELS) if (c.group() == group && c.persistent()) bits |= c.bit();
        return bits;
    }

    /** Group a stroke with these channel bits stamps: PAINT only when every bit is a paint channel. */
    public static synchronized Group groupOf(int bits) {
        int paint = bits(Group.PAINT);
        return bits != 0 && (bits & ~paint) == 0 ? Group.PAINT : Group.MASK;
    }

    /** RGBA write mask for the mask-group channels among {@code bits}. */
    public static synchronized boolean[] components(int bits) {
        boolean[] out = new boolean[4];
        for (Channel c : CHANNELS) if (c.group() == Group.MASK && (bits & c.bit()) != 0 && c.component() >= 0) out[c.component()] = true;
        return out;
    }

    /** Mask channels in application order, at most MASK_SLOTS. */
    public static synchronized List<Channel> maskSlots() {
        List<Channel> out = new ArrayList<>();
        for (Channel c : CHANNELS) if (c.group() == Group.MASK && out.size() < MASK_SLOTS) out.add(c);
        return out;
    }

    /** Four vec4 per mask slot: (mode, component, strength, skipFacial), (colorA, noise1), (colorB, noise2), (amp, threshold, rim, cover). */
    public static synchronized float[] lookUniforms() {
        List<Channel> slots = maskSlots();
        float[] out = new float[slots.size() * 16];
        for (int i = 0; i < slots.size(); i++) {
            Channel c = slots.get(i);
            Look l = c.look();
            float[] row = {l.mode(), c.component(), l.strength(), l.skipFacial() ? 1 : 0,
                    l.colorA()[0], l.colorA()[1], l.colorA()[2], l.noise1(),
                    l.colorB()[0], l.colorB()[1], l.colorB()[2], l.noise2(),
                    l.amp(), l.threshold(), l.rim(), l.cover()};
            System.arraycopy(row, 0, out, i * 16, 16);
        }
        return out;
    }

    /** DECAL_STYLES × DECAL_PALETTE vec4 (rgb, 0): style s colour k at (s - 1) * DECAL_PALETTE + k. */
    public static synchronized float[] decalPalette() {
        float[] out = new float[DECAL_STYLES * DECAL_PALETTE * 4];
        for (int s = 1; s <= DECAL_STYLES; s++) {
            DecalStyle style = STYLES[s];
            if (style == null) continue;
            for (int k = 0; k < Math.min(DECAL_PALETTE, style.palette().length); k++) {
                float[] rgb = rgb(style.palette()[k]);
                System.arraycopy(rgb, 0, out, ((s - 1) * DECAL_PALETTE + k) * 4, 3);
            }
        }
        return out;
    }

    public static synchronized DecalStyle style(int style) {
        return style >= 1 && style <= DECAL_STYLES ? STYLES[style] : null;
    }

    /** Adds or replaces a channel by id. Bits, and components inside the mask group, must be unique. */
    static synchronized void register(Channel channel) {
        if (channel == null || channel.id() == null || channel.id().isBlank() || channel.group() == null || channel.look() == null)
            throw new IllegalArgumentException("incomplete surface channel");
        if (channel.bit() != 0 && Integer.bitCount(channel.bit()) != 1)
            throw new IllegalArgumentException("surface channel bit must be a single bit: " + channel.id());
        if (channel.group() == Group.MASK && (channel.component() < 0 || channel.component() > 3))
            throw new IllegalArgumentException("mask channel needs an RGBA component: " + channel.id());
        List<Channel> next = new ArrayList<>(CHANNELS);
        next.removeIf(c -> c.id().equals(channel.id()));
        for (Channel c : next) {
            if (channel.bit() != 0 && c.bit() == channel.bit())
                throw new IllegalArgumentException("surface channel bit " + channel.bit() + " already used by " + c.id());
            if (channel.group() == Group.MASK && c.group() == Group.MASK && c.component() == channel.component())
                throw new IllegalArgumentException("mask component " + channel.component() + " already used by " + c.id());
        }
        if (channel.group() == Group.MASK && next.stream().filter(c -> c.group() == Group.MASK).count() >= MASK_SLOTS)
            throw new IllegalArgumentException("at most " + MASK_SLOTS + " mask channels");
        int at = -1;
        for (int i = 0; i < CHANNELS.size(); i++) if (CHANNELS.get(i).id().equals(channel.id())) at = i;
        if (at >= 0) CHANNELS.set(at, channel); else CHANNELS.add(channel);
        revision++;
    }

    static synchronized void style(DecalStyle style) {
        if (style == null || style.style() < 1 || style.style() > DECAL_STYLES || style.palette() == null)
            throw new IllegalArgumentException("decal style must be 1.." + DECAL_STYLES);
        STYLES[style.style()] = style;
        revision++;
    }

    private static float[] rgb(float[] value) {
        float[] out = new float[3];
        if (value != null) System.arraycopy(value, 0, out, 0, Math.min(3, value.length));
        return out;
    }
}

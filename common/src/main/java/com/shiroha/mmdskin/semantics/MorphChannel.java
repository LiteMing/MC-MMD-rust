package com.shiroha.mmdskin.semantics;

import java.util.Locale;

public enum MorphChannel {
    VOWEL_A, VOWEL_I, VOWEL_U, VOWEL_E, VOWEL_O,
    MOUTH_SMILE, MOUTH_GRIN, MOUTH_CAT, MOUTH_FROWN, MOUTH_POUT, MOUTH_SMILE_L, MOUTH_SMILE_R,
    BROW_HAPPY, BROW_HAPPY_L, BROW_HAPPY_R, BROW_UP, BROW_UP_L, BROW_UP_R,
    BROW_DOWN, BROW_DOWN_L, BROW_DOWN_R, BROW_ANGRY, BROW_ANGRY_L, BROW_ANGRY_R,
    BROW_SAD, BROW_SAD_L, BROW_SAD_R,
    EYE_SMILE, EYE_GENTLE, EYE_GENTLE_L, EYE_GENTLE_R, EYE_HALF, EYE_HALF_L, EYE_HALF_R,
    EYE_SERIOUS, EYE_SURPRISE, EYE_SHY, EYE_WINK_L, EYE_WINK_R, PUPIL_SMALL,
    BLUSH, PALE, SWEAT;

    public String key() { return name().toLowerCase(Locale.ROOT); }

    public static MorphChannel fromKey(String key) {
        if (key == null) return null;
        for (MorphChannel channel : values()) if (channel.key().equals(key)) return channel;
        return null;
    }
}

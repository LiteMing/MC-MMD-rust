package com.shiroha.mmdskin.util;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

public class AssetsUtil {

    public static InputStream getAssetsAsStream(String assetsPath) {
        return AssetsUtil.class.getClassLoader().getResourceAsStream("assets/mmdskin/" + assetsPath);
    }

    public static String getAssetsAsString(String assetsPath) {
        try (InputStream stream = getAssetsAsStream(assetsPath)) {
            if (stream == null) {
                return null;
            }
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return null;
        }
    }
}

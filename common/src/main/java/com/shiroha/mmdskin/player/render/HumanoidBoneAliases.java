package com.shiroha.mmdskin.player.render;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** An index of a model's names for joints covered by the attachment fallback. */
public final class HumanoidBoneAliases {
    private static final Pattern SEPARATORS = Pattern.compile("[\\s_:\\-]+", Pattern.UNICODE_CHARACTER_CLASS);
    private static final Map<String, List<String>> JOINTS = jointAliases();

    private final Map<String, String> boneNames = new HashMap<>();

    public HumanoidBoneAliases(List<String> names) {
        for (String name : names) {
            String key = normalize(name);
            if (JOINTS.containsKey(key)) boneNames.putIfAbsent(key, name);
        }
    }

    /** Returns the raw model name to try after the requested spelling misses. */
    public String resolve(String requestedName) {
        String key = normalize(requestedName);
        List<String> aliases = JOINTS.get(key);
        if (aliases == null) return null;

        String modelName = boneNames.get(key);
        if (modelName != null && !modelName.equals(requestedName)) return modelName;
        for (String alias : aliases) {
            modelName = boneNames.get(alias);
            if (modelName != null && !modelName.equals(requestedName)) return modelName;
        }
        return null;
    }

    private static String normalize(String name) {
        String folded = Normalizer.normalize(name, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return SEPARATORS.matcher(folded).replaceAll("");
    }

    private static Map<String, List<String>> jointAliases() {
        Map<String, List<String>> joints = new HashMap<>();
        addJoint(joints, "頭", "头", "头部", "head", "bip001 head", "bip01 head", "mixamorig:head",
                "j_bip_c_head", "valvebiped.bip01_head1");
        addJoint(joints, "首", "脖", "脖子", "颈", "颈部", "neck", "bip001 neck", "bip01 neck",
                "mixamorig:neck", "j_bip_c_neck");
        addJoint(joints, "上半身", "上身", "spine", "bip001 spine", "bip01 spine", "mixamorig:spine", "j_bip_c_spine");
        addJoint(joints, "上半身2", "chest", "spine1", "bip001 spine1", "bip01 spine1", "mixamorig:spine1", "j_bip_c_chest");
        addJoint(joints, "上半身3", "upperchest", "spine2", "bip001 spine2", "bip01 spine2", "mixamorig:spine2", "j_bip_c_upperchest");
        addJoint(joints, "下半身", "下身", "hips", "pelvis", "bip001 pelvis", "bip01 pelvis", "mixamorig:hips", "j_bip_c_hips");

        addJoint(joints, "左肩", "leftshoulder", "bip001 l clavicle", "bip01 l clavicle", "j_bip_l_shoulder", "mixamorig:leftshoulder");
        addJoint(joints, "右肩", "rightshoulder", "bip001 r clavicle", "bip01 r clavicle", "j_bip_r_shoulder", "mixamorig:rightshoulder");
        addJoint(joints, "左腕", "左大臂", "左上臂", "leftupperarm", "bip001 l upperarm", "bip01 l upperarm",
                "j_bip_l_upperarm", "mixamorig:leftarm");
        addJoint(joints, "右腕", "右大臂", "右上臂", "rightupperarm", "bip001 r upperarm", "bip01 r upperarm",
                "j_bip_r_upperarm", "mixamorig:rightarm");
        addJoint(joints, "左ひじ", "左肘", "左小臂", "左前臂", "leftlowerarm", "bip001 l forearm", "bip01 l forearm",
                "j_bip_l_lowerarm", "mixamorig:leftforearm");
        addJoint(joints, "右ひじ", "右肘", "右小臂", "右前臂", "rightlowerarm", "bip001 r forearm", "bip01 r forearm",
                "j_bip_r_lowerarm", "mixamorig:rightforearm");
        addJoint(joints, "左手首", "左手腕", "左手", "lefthand", "bip001 l hand", "bip01 l hand", "j_bip_l_hand", "mixamorig:lefthand");
        addJoint(joints, "右手首", "右手腕", "右手", "righthand", "bip001 r hand", "bip01 r hand", "j_bip_r_hand", "mixamorig:righthand");
        addJoint(joints, "左足", "左足d", "左大腿", "leftupperleg", "bip001 l thigh", "bip01 l thigh", "j_bip_l_upperleg", "mixamorig:leftupleg");
        addJoint(joints, "右足", "右足d", "右大腿", "rightupperleg", "bip001 r thigh", "bip01 r thigh", "j_bip_r_upperleg", "mixamorig:rightupleg");
        addJoint(joints, "左ひざ", "左ひざd", "左膝", "左小腿", "leftlowerleg", "bip001 l calf", "bip01 l calf",
                "j_bip_l_lowerleg", "mixamorig:leftleg");
        addJoint(joints, "右ひざ", "右ひざd", "右膝", "右小腿", "rightlowerleg", "bip001 r calf", "bip01 r calf",
                "j_bip_r_lowerleg", "mixamorig:rightleg");
        addJoint(joints, "左足首", "左足首d", "左脚踝", "左腳踝", "左脚", "左腳", "leftfoot", "bip001 l foot", "bip01 l foot",
                "j_bip_l_foot", "mixamorig:leftfoot");
        addJoint(joints, "右足首", "右足首d", "右脚踝", "右腳踝", "右脚", "右腳", "rightfoot", "bip001 r foot", "bip01 r foot",
                "j_bip_r_foot", "mixamorig:rightfoot");
        addJoint(joints, "左つま先", "左足先ex", "左脚趾", "左腳趾", "lefttoes", "bip001 l toe0", "bip01 l toe0",
                "j_bip_l_toebase", "mixamorig:lefttoebase");
        addJoint(joints, "右つま先", "右足先ex", "右脚趾", "右腳趾", "righttoes", "bip001 r toe0", "bip01 r toe0",
                "j_bip_r_toebase", "mixamorig:righttoebase");
        addJoint(joints, "左目", "左眼", "lefteye", "j_adj_l_faceeye", "j_bip_l_eye");
        addJoint(joints, "右目", "右眼", "righteye", "j_adj_r_faceeye", "j_bip_r_eye");
        return Map.copyOf(joints);
    }

    private static void addJoint(Map<String, List<String>> joints, String... names) {
        List<String> keys = Arrays.stream(names).map(HumanoidBoneAliases::normalize).toList();
        for (String key : keys) {
            if (joints.putIfAbsent(key, keys) != null) {
                throw new IllegalStateException("Duplicate humanoid bone alias: " + key);
            }
        }
    }
}

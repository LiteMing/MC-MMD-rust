package com.shiroha.mmdskin.player.render;

import java.util.List;
import java.util.Map;
import com.shiroha.mmdskin.semantics.HumanoidJoint;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class HumanoidBoneAliasesTest {
    @Test
    void resolvesSupportedRigNamesInBothDirections() {
        String[][] joints = {
                {"頭", "Head", "Bip001 Head", "mixamorig:Head", "J_Bip_C_Head", "头部", "ValveBiped.Bip01_Head1"},
                {"首", "Neck", "Bip01 Neck", "mixamorig:Neck", "J_Bip_C_Neck", "脖子"},
                {"上半身", "Spine", "Bip001 Spine", "mixamorig:Spine", "J_Bip_C_Spine", "上身"},
                {"上半身2", "Chest", "Bip001 Spine1", "mixamorig:Spine1", "J_Bip_C_Chest", "上半身２"},
                {"上半身3", "UpperChest", "Bip001 Spine2", "mixamorig:Spine2", "J_Bip_C_UpperChest", "上半身３"},
                {"下半身", "Hips", "Bip001 Pelvis", "mixamorig:Hips", "J_Bip_C_Hips", "下身"},
                {"左肩", "LeftShoulder", "Bip001 L Clavicle", "mixamorig:LeftShoulder", "J_Bip_L_Shoulder"},
                {"右肩", "RightShoulder", "Bip001 R Clavicle", "mixamorig:RightShoulder", "J_Bip_R_Shoulder"},
                {"左腕", "LeftUpperArm", "Bip001 L UpperArm", "mixamorig:LeftArm", "J_Bip_L_UpperArm", "左大臂"},
                {"右腕", "RightUpperArm", "Bip001 R UpperArm", "mixamorig:RightArm", "J_Bip_R_UpperArm", "右上臂"},
                {"左ひじ", "LeftLowerArm", "Bip001 L Forearm", "mixamorig:LeftForeArm", "J_Bip_L_LowerArm", "左前臂"},
                {"右ひじ", "RightLowerArm", "Bip001 R Forearm", "mixamorig:RightForeArm", "J_Bip_R_LowerArm", "右肘"},
                {"左手首", "LeftHand", "Bip001 L Hand", "mixamorig:LeftHand", "J_Bip_L_Hand", "左手腕"},
                {"右手首", "RightHand", "Bip001 R Hand", "mixamorig:RightHand", "J_Bip_R_Hand", "右手"},
                {"左足", "LeftUpperLeg", "Bip001 L Thigh", "mixamorig:LeftUpLeg", "J_Bip_L_UpperLeg", "左大腿", "左足Ｄ"},
                {"右足", "RightUpperLeg", "Bip001 R Thigh", "mixamorig:RightUpLeg", "J_Bip_R_UpperLeg", "右大腿", "右足D"},
                {"左ひざ", "LeftLowerLeg", "Bip001 L Calf", "mixamorig:LeftLeg", "J_Bip_L_LowerLeg", "左小腿", "左ひざＤ"},
                {"右ひざ", "RightLowerLeg", "Bip001 R Calf", "mixamorig:RightLeg", "J_Bip_R_LowerLeg", "右膝", "右ひざD"},
                {"左足首", "LeftFoot", "Bip001 L Foot", "mixamorig:LeftFoot", "J_Bip_L_Foot", "左脚踝", "左足首D"},
                {"右足首", "RightFoot", "Bip001 R Foot", "mixamorig:RightFoot", "J_Bip_R_Foot", "右脚", "右足首Ｄ"},
                {"左つま先", "LeftToes", "Bip001 L Toe0", "mixamorig:LeftToeBase", "J_Bip_L_ToeBase", "左足先EX"},
                {"右つま先", "RightToes", "Bip001 R Toe0", "mixamorig:RightToeBase", "J_Bip_R_ToeBase", "右足先ＥＸ"},
                {"左目", "LeftEye", "J_Adj_L_FaceEye", "左眼"},
                {"右目", "RightEye", "J_Adj_R_FaceEye", "右眼"}
        };
        for (String[] joint : joints) {
            String mmd = joint[0];
            HumanoidBoneAliases mmdRig = new HumanoidBoneAliases(List.of(mmd));
            for (int i = 1; i < joint.length; i++) {
                String other = joint[i];
                assertEquals(other, new HumanoidBoneAliases(List.of(other)).resolve(mmd));
                assertEquals(mmd, mmdRig.resolve(other));
            }
            for (String[] differentJoint : joints) {
                if (differentJoint == joint) continue;
                for (String alias : differentJoint) assertNull(mmdRig.resolve(alias), mmd + " / " + alias);
            }
        }
    }

    @Test
    void normalizesCompatibilityCharactersAndSeparatorsButReturnsTheRawModelName() {
        String rawName = "  Ｂｉｐ００１＿Ｌ-ＦｏｒｅＡｒｍ  ";
        var aliases = new HumanoidBoneAliases(List.of(rawName, "上半身２"));

        assertEquals(rawName, aliases.resolve("Bip001:L ForeArm"));
        assertEquals(rawName, aliases.resolve("左ひじ"));
        assertEquals("上半身２", aliases.resolve("上半身2"));
        assertEquals("上半身２", aliases.resolve(" Chest "));
    }

    @Test
    void prefersTheRequestedNormalizedSpellingBeforeTheJointOrder() {
        var aliases = new HumanoidBoneAliases(List.of("LeftUpperLeg", "左足Ｄ", "左足"));

        assertEquals("左足Ｄ", aliases.resolve("左足d"));
        assertEquals("左足", aliases.resolve("左大腿"));
    }

    @Test
    void excludesControlBonesAndUnknownNamesFromFallback() {
        var aliases = new HumanoidBoneAliases(List.of("左足ＩＫ", "左つま先ＩＫ", "センター", "Custom-Bone"));

        for (String requested : List.of("左足", "左足首", "左つま先", "hips", "custom bone")) {
            assertNull(aliases.resolve(requested), requested);
        }
    }

    @Test
    void semanticOverridesPrecedeAliasesAndRequireAnExistingRawBone() {
        var rig = new HumanoidBoneAliases(List.of("頭", "Bone_Head_Custom"), Map.of(HumanoidJoint.HEAD, "Bone_Head_Custom"));
        assertEquals("Bone_Head_Custom", rig.resolve("head"));
        assertEquals("頭", new HumanoidBoneAliases(List.of("頭", "Bone_Head_Custom"),
                Map.of(HumanoidJoint.HEAD, "MissingHead")).resolve("head"));
        assertEquals("頭", new HumanoidBoneAliases(List.of("頭"), Map.of(HumanoidJoint.HEAD, "頭")).resolve("head"));
    }
}

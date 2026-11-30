package com.shiroha.mmdskin.player.animation;

import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import net.minecraft.world.item.UseAnim;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AnimationStateManagerTest {
    @Test
    void shouldResolveDrinkAnimationForEatAndDrinkTriggers() {
        assertEquals("Drink", AnimationStateManager.resolveUseTriggerAnimationName(UseAnim.DRINK));
        assertEquals("Drink", AnimationStateManager.resolveUseTriggerAnimationName(UseAnim.EAT));
    }

    @Test
    void shouldIgnoreNonConsumableUseTriggers() {
        assertNull(AnimationStateManager.resolveUseTriggerAnimationName(UseAnim.BOW));
        assertNull(AnimationStateManager.resolveUseTriggerAnimationName(UseAnim.BLOCK));
        assertNull(AnimationStateManager.resolveUseTriggerAnimationName(UseAnim.NONE));
    }

    @Test
    void shouldRespectRightHandBowMappingAndKeepTheLegacyLeftClipOffTheRightArm() {
        assertEquals(
                List.of("itemActive_minecraft.bow_Right_using"),
                AnimationStateManager.resolveItemAnimationKeys("minecraft.bow", "Right", UseAnim.BOW, "using")
        );
        assertEquals(
                List.of("bowRight", "itemActive_minecraft.bow_Right_using"),
                AnimationStateManager.resolveItemAnimationKeys("minecraft.bow", "Right", UseAnim.BOW, "using", true)
        );
    }

    @Test
    void shouldKeepSingleLookupForNormalUsingItems() {
        assertEquals(
                List.of("itemActive_minecraft.shield_Right_using"),
                AnimationStateManager.resolveItemAnimationKeys("minecraft.shield", "Right", UseAnim.BLOCK, "using")
        );
    }

    @Test
    void shouldUseTheItemClipAndLegacyStrikeUnlessTheCategoryIsMapped() {
        for (String side : List.of("Right", "Left")) {
            assertEquals(List.of("strike" + side),
                    AnimationStateManager.resolveSwingAnimationKeys("minecraft.iron_sword", side, "sword"));
            assertEquals(List.of("swordSwing" + side, "strike" + side),
                    AnimationStateManager.resolveSwingAnimationKeys("minecraft.iron_sword", side, "sword", true));
        }
        assertEquals(
                List.of("itemActive_minecraft.diamond_sword_Right_swinging"),
                AnimationStateManager.resolveSwingAnimationKeys("minecraft.diamond_sword", "Right", "sword")
        );
        assertEquals(
                List.of("itemActive_example.modded_pickaxe_Left_swinging"),
                AnimationStateManager.resolveSwingAnimationKeys("example.modded_pickaxe", "Left", "pickaxe")
        );
        assertEquals(
                List.of("swordSwingRight", "itemActive_minecraft.diamond_sword_Right_swinging"),
                AnimationStateManager.resolveSwingAnimationKeys("minecraft.diamond_sword", "Right", "sword", true)
        );
    }

    @Test
    void shouldResolveInteractionMappingsForCrossbowsAndPolearms() {
        assertEquals(
                List.of("itemActive_minecraft.crossbow_Left_using"),
                AnimationStateManager.resolveItemAnimationKeys("minecraft.crossbow", "Left", UseAnim.CROSSBOW, "using")
        );
        assertEquals(
                List.of("itemActive_minecraft.trident_Right_using"),
                AnimationStateManager.resolveItemAnimationKeys("minecraft.trident", "Right", UseAnim.SPEAR, "using")
        );
        assertEquals(
                List.of("itemActive_minecraft.trident_Right_swinging"),
                AnimationStateManager.resolveSwingAnimationKeys("minecraft.trident", "Right", "spear")
        );
    }

    @Test
    void shouldOmitCategoryCandidateWhenNoCategoryIsKnown() {
        assertEquals(
                List.of("itemActive_minecraft.air_Right_swinging"),
                AnimationStateManager.resolveSwingAnimationKeys("minecraft.air", "Right", null)
        );
    }

    @Test
    void shouldKeepCrawlingPoseWhileCreativeFlying() {
        assertEquals(
                EntityAnimState.State.Crawl,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, true, true, false, false, 0.0, true
                )
        );
        assertEquals(
                EntityAnimState.State.LieDown,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, true, true, false, false, 0.0, false
                )
        );
    }

    @Test
    void shouldPrioritizeCrawlingAndSwimmingOverClimbingAndFlying() {
        assertEquals(
                EntityAnimState.State.Crawl,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, true, false, true, false, 0.1, true
                )
        );
        assertEquals(
                EntityAnimState.State.Swim,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        true, false, true, true, false, 0.0, false
                )
        );
        assertEquals(
                EntityAnimState.State.Fly,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, false, true, true, false, 0.1, true
                )
        );
    }

    @Test
    void shouldNotTriggerClimbAnimationWhenStandingOnGroundNextToClimbable() {
        assertNull(
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, false, false, true, true, 0.0, false
                )
        );
        assertEquals(
                EntityAnimState.State.OnClimbableUp,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, false, false, true, true, 0.12, false
                )
        );
        assertEquals(
                EntityAnimState.State.OnClimbable,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, false, false, true, false, 0.0, false
                )
        );
        assertEquals(
                EntityAnimState.State.OnClimbableDown,
                AnimationStateManager.resolveMovementState(
                        false, false, false, false, false,
                        false, false, false, true, false, -0.1, false
                )
        );
    }

    @Test
    void shouldRespectVanillaHighPriorityPoseOrder() {
        assertEquals(
                EntityAnimState.State.Die,
                AnimationStateManager.resolveMovementState(
                        true, true, true, true, true,
                        true, true, true, true, false, 0.1, true
                )
        );
        assertEquals(
                EntityAnimState.State.ElytraFly,
                AnimationStateManager.resolveMovementState(
                        false, true, false, false, false,
                        true, true, true, true, false, 0.0, true
                )
        );
        assertEquals(
                EntityAnimState.State.OnHorse,
                AnimationStateManager.resolveMovementState(
                        false, false, false, true, true,
                        true, true, true, true, false, 0.0, true
                )
        );
    }
}

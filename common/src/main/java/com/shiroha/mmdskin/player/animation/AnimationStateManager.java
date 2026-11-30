package com.shiroha.mmdskin.player.animation;

import com.shiroha.mmdskin.api.BattlePoseApi;
import com.shiroha.mmdskin.config.ModelAnimConfig;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import com.shiroha.mmdskin.player.render.EquipmentAttachments;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.player.sync.PlayerActionSyncService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.item.TieredItem;
import net.minecraft.world.item.UseAnim;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class AnimationStateManager {

    private static final int BODY = 0;
    private static final int UPPER_BODY = 1;
    private static final int RIGHT = 2;
    private static final int LEFT = 3;
    private static final float LOCOMOTION_BLEND = 0.18f;
    private static final float ACTION_BLEND = 0.09f;
    private static final float HOLD_BLEND = 0.17f;
    private static final float TAKEOFF_BLEND = 0.12f;
    private static final float FALL_BLEND = 0.28f;
    private static final float LAND_BLEND = 0.15f;
    static final String DRINK_ANIMATION = "Drink";

    private enum HoldPose {
        CARRY("carry"), WEAPON("ready"), SHIELD("shieldReady"), RANGED("rangedCarry"), POLEARM("polearmCarry");

        private final String right;
        private final String left;

        HoldPose(String prefix) {
            right = prefix + "Right";
            left = prefix + "Left";
        }

        private String key(int layer) {
            return layer == RIGHT ? right : left;
        }

        private static HoldPose resolve(ItemStack item, boolean battle) {
            if (isShield(item)) return SHIELD;
            return switch (item.getUseAnimation()) {
                case BOW, CROSSBOW -> RANGED;
                case SPEAR -> POLEARM;
                default -> battle && (item.getItem() instanceof TieredItem || hasPositiveAttackDamage(item))
                        ? WEAPON : CARRY;
            };
        }
    }

    public static boolean isShield(ItemStack item) {
        return item.getItem() instanceof ShieldItem || item.getUseAnimation() == UseAnim.BLOCK;
    }

    private static boolean hasPositiveAttackDamage(ItemStack item) {
        // Weapons normally declare damage in MAINHAND even when carried in the off hand.
        for (var modifier : item.getAttributeModifiers(EquipmentSlot.MAINHAND).get(Attributes.ATTACK_DAMAGE)) {
            if (modifier.getAmount() > 0) return true;
        }
        return false;
    }

    public static boolean isHoldingShieldPose(ManagedModel model, HumanoidArm arm) {
        int layer = arm == HumanoidArm.RIGHT ? RIGHT : LEFT;
        return HoldPose.SHIELD.key(layer).equals(model.entityState().layerAnimationKeys[layer]);
    }

    public static void updateAnimationState(AbstractClientPlayer player, ManagedModel model) {
        var gesture = model.entityState().gesture;
        if (gesture != null) {
            if (!player.isAlive() || player.isSleeping() || player.isFallFlying() || player.getAbilities().flying
                    || isSwimmingPose(player) || player.isVisuallyCrawling()
                    || (gesture.upperBody() && (player.swinging || player.isUsingItem()))) {
                gesture.stop(model);
            } else if (gesture.update(model)) {
                if (gesture.upperBody()) updateBody(player, model);
                return;
            }
        }
        if (model.entityState().playCustomAnim) {
            if (!model.entityState().playStageAnim) {
                boolean local = isLocalPlayer(player);
                if (local && shouldStopCustomAnimation(player)) {
                    stopCustomAnim(model);
                    PlayerActionSyncService.getInstance().syncAnimStop();
                }
            }
        }

        if (model.entityState().playCustomAnim) return;

        initializeMasks(model);
        EntityAnimState.State target = updateBody(player, model);
        updateActions(player, model, target);
    }

    static boolean initializeMasks(ManagedModel model) {
        var state = model.entityState();
        if (state.actionMasksInitialized) return state.actionMasks[UPPER_BODY];
        state.actionMasks[UPPER_BODY] = setMask(model, UPPER_BODY, "上半身", "Spine", "spine", "Chest", "chest", "J_Bip_C_Spine");
        state.actionMasks[RIGHT] = setMask(model, RIGHT, "右肩P", "右肩", "右腕", "RightShoulder", "RightArm", "J_Bip_R_UpperArm");
        state.actionMasks[LEFT] = setMask(model, LEFT, "左肩P", "左肩", "左腕", "LeftShoulder", "LeftArm", "J_Bip_L_UpperArm");
        state.actionMasksInitialized = true;
        return state.actionMasks[UPPER_BODY];
    }

    private static boolean setMask(ManagedModel model, int layer, String... roots) {
        for (String root : roots) {
            if (model.modelInstance().setLayerBoneMask(layer, root)) return true;
        }
        return false;
    }

    private static EntityAnimState.State updateBody(AbstractClientPlayer player, ManagedModel model) {
        var state = model.entityState();
        boolean inBattle = BattlePoseApi.isInBattle(player);
        var target = resolveMovement(player);
        if (target == null) {
            double dx = player.getX() - player.xo;
            double dz = player.getZ() - player.zo;
            boolean hasInput = player instanceof LocalPlayer local
                    && (Math.abs(local.input.leftImpulse) > 0.01f || Math.abs(local.input.forwardImpulse) > 0.01f);
            state.locomotion.sample(player.tickCount, player.onGround() || player.isInWater(),
                    player.getY(), player.yo, player.fallDistance, dx * dx + dz * dz, hasInput);
            boolean moving = state.locomotion.isMoving();
            boolean splitJump = state.locomotion.airPose(false) == EntityAnimState.State.Jump
                    && (model.animationLibrary().hasLocomotionOverride("jump")
                    || model.animationLibrary().hasLocomotionOverride("air"));
            target = state.locomotion.airPose(splitJump);
            EntityAnimState.State previous = state.stateLayers[BODY];
            if (target == null && state.locomotion.shouldHoldGroundPose()
                    && (previous == EntityAnimState.State.Idle || previous == EntityAnimState.State.Walk
                    || previous == EntityAnimState.State.Sprint || previous == EntityAnimState.State.Sneak
                    || previous == EntityAnimState.State.SneakWalk)) {
                target = previous;
            }
            if (target == null) {
                if (!player.isInWater() && state.locomotion.shouldLand(state.stateLayers[BODY] == EntityAnimState.State.Land
                        && !model.modelInstance().isLayerAnimationFinished(BODY))) {
                    target = EntityAnimState.State.Land;
                } else if (player.isCrouching()) {
                    target = moving ? EntityAnimState.State.SneakWalk : EntityAnimState.State.Sneak;
                } else if (player.isSprinting() && moving) {
                    target = EntityAnimState.State.Sprint;
                } else {
                    target = moving ? EntityAnimState.State.Walk : EntityAnimState.State.Idle;
                }
            }
        } else {
            state.locomotion.reset();
        }

        if ((target == EntityAnimState.State.Walk || target == EntityAnimState.State.Sprint)
                && model.animationLibrary().animationIfPresent(target.propertyName) == 0L
                && updateMatchedGait(player, model, target)) {
            return target;
        }
        String key = target == EntityAnimState.State.Sneak ? "sneakIdle" : target.propertyName;
        if (target == EntityAnimState.State.Idle && inBattle
                && model.animationLibrary().animation("idle_battle") != 0L) {
            key = "idle_battle";
        }
        if (state.stateLayers[BODY] != target || !Objects.equals(state.layerAnimationKeys[BODY], key)) {
            long handle = model.animationLibrary().animation(key);
            if (handle == 0) handle = model.animationLibrary().animation("idle");
            boolean loop = target != EntityAnimState.State.Land && target != EntityAnimState.State.Jump
                    && target != EntityAnimState.State.Die;
            float blend = switch (target) {
                case Jump -> TAKEOFF_BLEND;
                case Air -> FALL_BLEND;
                case Land -> LAND_BLEND;
                default -> state.stateLayers[BODY] == EntityAnimState.State.Land ? 0.10f : LOCOMOTION_BLEND;
            };
            model.modelInstance().setLocomotion(-1.0f, 1.0f);
            setLayer(model, BODY, target, key, handle, loop, blend);
        }
        return target;
    }

    private static boolean updateMatchedGait(AbstractClientPlayer player, ManagedModel model, EntityAnimState.State target) {
        var data = model.entityState();
        int tick = player.tickCount;
        if (data.stateLayers[BODY] == target && data.gaitTick != Integer.MIN_VALUE && tick - data.gaitTick < 4) {
            return data.layerAnimationKeys[BODY] != null && data.layerAnimationKeys[BODY].startsWith("gait");
        }
        double yaw = Math.toRadians(player.yBodyRot);
        double dx = player.getX() - player.xo;
        double dz = player.getZ() - player.zo;
        double side = dx * Math.cos(yaw) + dz * Math.sin(yaw);
        double forward = dz * Math.cos(yaw) - dx * Math.sin(yaw);
        double nextSide = side + (side - data.gaitSide) * 0.38;
        double nextForward = forward + (forward - data.gaitForward) * 0.38;
        data.gaitTick = tick;
        data.gaitSide = side;
        data.gaitForward = forward;
        var instance = model.modelInstance();
        String currentKey = data.layerAnimationKeys[BODY];
        var match = GaitMatcher.match(side, forward, nextSide, nextForward, target == EntityAnimState.State.Sprint ? 0.28 : 0.20,
                instance.locomotionPhase(), currentKey, target == EntityAnimState.State.Sprint ? "gaitRun" : "gaitWalk");
        boolean changed = !Objects.equals(currentKey, match.key());
        if (changed) {
            long handle = model.animationLibrary().animation(match.key());
            if (handle == 0) return false;
            float blend = data.stateLayers[BODY] == EntityAnimState.State.Land ? 0.10f : LOCOMOTION_BLEND;
            setLayer(model, BODY, target, match.key(), handle, true, blend);
        }
        instance.setLocomotion(changed ? match.phase() : -1.0f, match.speed());
        return true;
    }

    /** 统一判定原版游泳姿态（含水下 1 格矮空间静止或飞行时被强制维持的 Pose.SWIMMING）。 */
    public static boolean isSwimmingPose(Entity entity) {
        return entity != null && (entity.isSwimming() || (entity.isVisuallySwimming() && entity.isInWater()));
    }

    private static EntityAnimState.State resolveMovement(AbstractClientPlayer player) {
        var vehicle = player.getVehicle();
        boolean ridingHorse = vehicle != null && isHorselike(vehicle.getType());
        return resolveMovementState(
                player.getHealth() <= 0.0f || !player.isAlive(),
                player.isFallFlying(),
                player.isSleeping(),
                player.isPassenger(),
                ridingHorse,
                isSwimmingPose(player),
                player.isVisuallyCrawling(),
                player.getAbilities().flying,
                player.onClimbable(),
                player.onGround(),
                player.getY() - player.yo,
                hasMovement(player)
        );
    }

    static EntityAnimState.State resolveMovementState(
            boolean dead,
            boolean fallFlying,
            boolean sleeping,
            boolean passenger,
            boolean ridingHorse,
            boolean swimmingPose,
            boolean visuallyCrawling,
            boolean creativeFlying,
            boolean onClimbable,
            boolean onGround,
            double verticalDelta,
            boolean horizontalMoving) {
        if (dead) return EntityAnimState.State.Die;
        if (fallFlying) return EntityAnimState.State.ElytraFly;
        if (sleeping) return EntityAnimState.State.Sleep;
        if (passenger) {
            return (ridingHorse && horizontalMoving) ? EntityAnimState.State.OnHorse : EntityAnimState.State.Ride;
        }
        if (swimmingPose) return EntityAnimState.State.Swim;
        if (visuallyCrawling) {
            return horizontalMoving ? EntityAnimState.State.Crawl : EntityAnimState.State.LieDown;
        }
        if (creativeFlying) return EntityAnimState.State.Fly;
        if (onClimbable && (!onGround || verticalDelta > 0.001)) {
            if (verticalDelta > 0.0) return EntityAnimState.State.OnClimbableUp;
            if (verticalDelta < 0.0) return EntityAnimState.State.OnClimbableDown;
            return EntityAnimState.State.OnClimbable;
        }
        return null;
    }

    private static void updateActions(AbstractClientPlayer player, ManagedModel model, EntityAnimState.State body) {
        var state = model.entityState();
        int swingTime = player.swinging && player.swingTime >= 0 ? player.swingTime : -1;
        boolean newSwing = swingTime >= 0 && (state.lastSwingTime < 0 || swingTime < state.lastSwingTime);
        state.lastSwingTime = swingTime;
        if (body == EntityAnimState.State.Die || body == EntityAnimState.State.Sleep || body == EntityAnimState.State.Swim
                || body == EntityAnimState.State.ElytraFly || body == EntityAnimState.State.OnClimbable
                || body == EntityAnimState.State.OnClimbableDown || body == EntityAnimState.State.OnClimbableUp
                || body == EntityAnimState.State.Crawl || body == EntityAnimState.State.LieDown) {
            clearAction(model, UPPER_BODY);
            clearAction(model, RIGHT);
            clearAction(model, LEFT);
            return;
        }

        int useLayer = 0;
        if (player.isUsingItem()) {
            int hand = physicalHand(player, player.getUsedItemHand());
            ItemStack item = player.getUseItem();
            UseAnim use = item.getUseAnimation();
            useLayer = switch (use) {
                case BOW, CROSSBOW -> UPPER_BODY;
                default -> hand;
            };
            if (!state.actionMasks[useLayer]) useLayer = hand;
            if (state.actionMasks[useLayer]) {
                String interaction = interactionAnimationKey(use, side(hand));
                var keys = resolveItemAnimationKeys(getItemId(item), side(hand), use, "using",
                        hasModelAnimationMapping(model, interaction));
                String fallback = switch (use) {
                    case BOW -> "bow" + side(hand);
                    case CROSSBOW -> "crossbow" + side(hand);
                    case BLOCK -> "block" + side(hand);
                    case EAT -> "eat" + side(hand);
                    case DRINK -> "drink" + side(hand);
                    case SPEAR -> "spear" + side(hand);
                    case SPYGLASS, TOOT_HORN, BRUSH -> "hold" + side(hand);
                    default -> null;
                };
                boolean started = startFirstAvailable(model, useLayer, hand == RIGHT ? EntityAnimState.State.ItemRight : EntityAnimState.State.ItemLeft,
                        keys, fallback, false);
                state.queuedSwings[useLayer] = null;
                if (!started) useLayer = 0;
            } else {
                useLayer = 0;
            }
        }

        int swingLayer = player.swingingArm == null ? 0 : physicalHand(player, player.swingingArm);
        if (useLayer == UPPER_BODY) return;
        if (useLayer == 0 && !newSwing
                && (state.stateLayers[UPPER_BODY] == EntityAnimState.State.SwingRight
                || state.stateLayers[UPPER_BODY] == EntityAnimState.State.SwingLeft)
                && !model.modelInstance().isLayerAnimationFinished(UPPER_BODY)) return;
        if (useLayer == 0 && newSwing && player.swingingArm != null && state.actionMasks[UPPER_BODY]) {
            String category = swingCategory(player.getItemInHand(player.swingingArm));
            String key = category + "Swing" + side(swingLayer);
            if (category != null && !category.equals("shield") && hasModelAnimationMapping(model, key)
                    && ModelAnimConfig.findMappedFile(model.modelInstance().modelDir(),
                            ModelAnimConfig.getMappedFile(model.modelInstance().modelDir(), key)) != null) {
                long handle = model.animationLibrary().animationIfPresent(key);
                if (handle != 0L) {
                    var target = swingLayer == RIGHT ? EntityAnimState.State.SwingRight : EntityAnimState.State.SwingLeft;
                    state.layerAnimationKeys[UPPER_BODY] = null;
                    applyAction(model, UPPER_BODY, target, key, handle, false);
                    return;
                }
            }
        }
        clearAction(model, UPPER_BODY);
        boolean inBattle = BattlePoseApi.isInBattle(player);
        for (int layer = RIGHT; layer <= LEFT; layer++) {
            if (useLayer != layer) {
                List<String> swingKeys = List.of();
                if (newSwing && player.swingingArm != null && swingLayer == layer) {
                    ItemStack swungItem = player.getItemInHand(player.swingingArm);
                    String category = swingCategory(swungItem);
                    String categoryAnimation = category == null ? null : category + "Swing" + side(layer);
                    swingKeys = resolveSwingAnimationKeys(getItemId(swungItem), side(layer), category,
                            hasModelAnimationMapping(model, categoryAnimation));
                }
                if (!updateSwing(model, layer, swingKeys)) updateHold(player, model, layer, inBattle);
            }
        }
    }

    /** Category bindings used by both the equipment editor and action playback. */
    public static List<String> equipmentActions(ItemStack item, HumanoidArm arm) {
        if (item.isEmpty()) return List.of();
        int layer = arm == HumanoidArm.RIGHT ? RIGHT : LEFT;
        String hand = side(layer);
        List<String> actions = new ArrayList<>();
        actions.add(swingCategory(item) + "Swing" + hand);
        String use = interactionAnimationKey(item.getUseAnimation(), hand);
        if (use != null) actions.add(use);
        HoldPose pose = HoldPose.resolve(item, false);
        if (pose == HoldPose.RANGED || pose == HoldPose.POLEARM) actions.add(pose.key(layer));
        return actions;
    }

    private static boolean hasModelAnimationMapping(ManagedModel model, String animationKey) {
        if (animationKey == null) return false;
        String modelDir = model.modelInstance().modelDir();
        return modelDir != null && ModelAnimConfig.getMappedFile(modelDir, animationKey) != null;
    }

    private static int physicalHand(AbstractClientPlayer player, InteractionHand hand) {
        HumanoidArm arm = player.getMainArm();
        if (hand == InteractionHand.OFF_HAND) arm = arm.getOpposite();
        return arm == HumanoidArm.RIGHT ? RIGHT : LEFT;
    }

    private static String side(int layer) {
        return layer == RIGHT ? "Right" : "Left";
    }

    private static boolean updateSwing(ManagedModel model, int layer, List<String> request) {
        var state = model.entityState();
        if (!state.actionMasks[layer]) return false;
        var swingState = layer == RIGHT ? EntityAnimState.State.SwingRight : EntityAnimState.State.SwingLeft;
        if (!request.isEmpty()) state.queuedSwings[layer] = List.copyOf(request);
        if (state.stateLayers[layer] == swingState && !model.modelInstance().isLayerAnimationFinished(layer)) return true;
        List<String> queued = state.queuedSwings[layer];
        if (queued == null) return false;
        state.queuedSwings[layer] = null;
        state.layerAnimationKeys[layer] = null;
        return startFirstAvailable(model, layer, swingState, queued, "strike" + side(layer), false);
    }

    private static void updateHold(AbstractClientPlayer player, ManagedModel model, int layer, boolean inBattle) {
        var state = model.entityState();
        InteractionHand hand = physicalHand(player, InteractionHand.MAIN_HAND) == layer
                ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        ItemStack item = player.getItemInHand(hand);
        EquipmentSlot slot = hand == InteractionHand.MAIN_HAND ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND;
        if (!state.actionMasks[layer] || item.isEmpty() || EquipmentAttachments.isStowed(player, model.modelName(), slot)) {
            clearAction(model, layer);
            return;
        }

        if (state.heldItems[layer] != item.getItem()) {
            state.heldItems[layer] = item.getItem();
            state.holdAnimationKeys[layer] = buildItemAnimationKey(getItemId(item), side(layer), "holding");
        }
        if (state.holdPoseTick[layer] != player.tickCount || state.holdStacks[layer] != item
                || state.holdBattle[layer] != inBattle) {
            state.holdPoseTick[layer] = player.tickCount;
            state.holdStacks[layer] = item;
            state.holdBattle[layer] = inBattle;
            state.fallbackHoldKeys[layer] = HoldPose.resolve(item, inBattle).key(layer);
        }
        String pose = state.fallbackHoldKeys[layer];
        String key = state.holdAnimationKeys[layer];
        if (hasModelAnimationMapping(model, pose)) key = pose;
        long handle = model.animationLibrary().animationIfPresent(key);
        if (handle == 0) {
            key = pose;
            handle = model.animationLibrary().animationIfPresent(key);
            if (handle == 0 && !key.equals(HoldPose.CARRY.key(layer))) {
                key = HoldPose.CARRY.key(layer);
                handle = model.animationLibrary().animation(key);
            }
        }
        if (handle != 0) {
            var target = layer == RIGHT ? EntityAnimState.State.HoldRight : EntityAnimState.State.HoldLeft;
            if (state.stateLayers[layer] != target || !Objects.equals(state.layerAnimationKeys[layer], key)) {
                setLayer(model, layer, target, key, handle, true, HOLD_BLEND);
            }
        } else {
            clearAction(model, layer);
        }
    }

    private static boolean startFirstAvailable(ManagedModel model, int layer, EntityAnimState.State target,
                                               List<String> keys, String fallback, boolean loop) {
        for (String key : keys) {
            long handle = model.animationLibrary().animationIfPresent(key);
            if (handle != 0) {
                applyAction(model, layer, target, key, handle, loop);
                return true;
            }
        }
        long handle = model.animationLibrary().animation(fallback);
        if (handle == 0) return false;
        applyAction(model, layer, target, fallback, handle, loop);
        return true;
    }

    private static void applyAction(ManagedModel model, int layer, EntityAnimState.State state, String key, long handle, boolean loop) {
        if (model.entityState().stateLayers[layer] != state || !Objects.equals(model.entityState().layerAnimationKeys[layer], key)) {
            setLayer(model, layer, state, key, handle, loop, ACTION_BLEND);
            if (layer == UPPER_BODY) {
                // The body snapshot already includes the displayed arm poses.
                for (int arm = RIGHT; arm <= LEFT; arm++) {
                    model.entityState().queuedSwings[arm] = null;
                    setLayer(model, arm, EntityAnimState.State.Idle, null, 0, false, 0f);
                }
            }
        }
    }

    private static void clearAction(ManagedModel model, int layer) {
        var state = model.entityState();
        state.queuedSwings[layer] = null;
        if (state.stateLayers[layer] == null || state.stateLayers[layer] == EntityAnimState.State.Idle) return;
        setLayer(model, layer, EntityAnimState.State.Idle, null, 0, false, LOCOMOTION_BLEND);
    }

    private static void setLayer(ManagedModel model, int layer, EntityAnimState.State target, String key,
                                 long handle, boolean loop, float fade) {
        model.entityState().stateLayers[layer] = target;
        model.entityState().layerAnimationKeys[layer] = key;
        model.modelInstance().setLayerLoop(layer, loop);
        model.modelInstance().transitionAnim(handle, layer, fade);
    }

    private static void stopCustomAnim(ManagedModel model) {
        MmdSkinRendererPlayerHelper.resetModelAnimationState(model);
    }

    private static boolean shouldStopCustomAnimation(AbstractClientPlayer player) {
        boolean activelyClimbing = player.onClimbable() && (!player.onGround() || player.getY() - player.yo > 0.001);
        return player.getHealth() <= 0.0f || !player.isAlive() || player.isFallFlying() || player.getAbilities().flying
                || player.isSleeping() || isSwimmingPose(player)
                || activelyClimbing || player.isSprinting()
                || player.isVisuallyCrawling() || player.isPassenger()
                || hasMovement(player);
    }

    private static boolean hasMovement(AbstractClientPlayer player) {
        double dx = player.getX() - player.xo;
        double dz = player.getZ() - player.zo;
        return dx * dx + dz * dz > 0.012 * 0.012;
    }

    private static boolean isLocalPlayer(AbstractClientPlayer player) {
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.player.getUUID().equals(player.getUUID());
    }

    private static boolean isHorselike(EntityType<?> type) {
        return type == EntityType.HORSE || type == EntityType.DONKEY
                || type == EntityType.MULE || type == EntityType.SKELETON_HORSE
                || type == EntityType.ZOMBIE_HORSE;
    }

    static String resolveUseTriggerAnimationName(UseAnim useAnim) {
        if (useAnim == null) {
            return null;
        }
        return switch (useAnim) {
            case EAT, DRINK -> DRINK_ANIMATION;
            default -> null;
        };
    }

    static List<String> resolveItemAnimationKeys(String itemName, String activeHand, UseAnim useAnim,
                                                 String handState) {
        return resolveItemAnimationKeys(itemName, activeHand, useAnim, handState, false);
    }

    static List<String> resolveItemAnimationKeys(String itemName, String activeHand, UseAnim useAnim,
                                                 String handState, boolean preferInteraction) {
        List<String> animationKeys = new ArrayList<>();
        String interaction = interactionAnimationKey(useAnim, activeHand);
        if (preferInteraction && interaction != null) animationKeys.add(interaction);
        animationKeys.add(buildItemAnimationKey(itemName, activeHand, handState));
        if (useAnim == UseAnim.BOW && !"Right".equals(activeHand)) {
            animationKeys.add(buildItemAnimationKey(itemName, "Right", handState));
        }
        return animationKeys;
    }

    private static String interactionAnimationKey(UseAnim useAnim, String activeHand) {
        if (useAnim == null) return null;
        return switch (useAnim) {
            case BOW -> "bow" + activeHand;
            case CROSSBOW -> "crossbow" + activeHand;
            case SPEAR -> "spear" + activeHand;
            case BLOCK -> "block" + activeHand;
            case EAT -> "eat" + activeHand;
            case DRINK -> "drink" + activeHand;
            case SPYGLASS, TOOT_HORN, BRUSH -> "hold" + activeHand;
            default -> null;
        };
    }

    static List<String> resolveSwingAnimationKeys(String itemName, String activeHand, String category) {
        return resolveSwingAnimationKeys(itemName, activeHand, category, false);
    }

    static List<String> resolveSwingAnimationKeys(String itemName, String activeHand, String category,
                                                  boolean preferCategory) {
        String itemAnimation = "minecraft.iron_sword".equals(itemName)
                ? "strike" + activeHand : buildItemAnimationKey(itemName, activeHand, "swinging");
        if (preferCategory && category != null && !category.isBlank()) {
            return List.of(category + "Swing" + activeHand, itemAnimation);
        }
        return List.of(itemAnimation);
    }

    private static String swingCategory(ItemStack item) {
        if (item.isEmpty()) return null;
        if (item.getItem() instanceof ShieldItem) return "shield";
        if (item.getUseAnimation() == UseAnim.SPEAR) return "spear";
        if (item.is(ItemTags.SWORDS)) return "sword";
        if (item.is(ItemTags.AXES)) return "axe";
        if (item.is(ItemTags.PICKAXES)) return "pickaxe";
        if (item.is(ItemTags.SHOVELS)) return "shovel";
        if (item.is(ItemTags.HOES)) return "hoe";
        return "item";
    }

    private static String buildItemAnimationKey(String itemName, String activeHand, String handState) {
        return "itemActive_" + itemName + "_" + activeHand + "_" + handState;
    }

    private static String getItemId(ItemStack itemStack) {
        String descriptionId = itemStack.getItem().getDescriptionId();
        int dotIndex = descriptionId.indexOf('.');
        return dotIndex >= 0 ? descriptionId.substring(dotIndex + 1) : descriptionId;
    }
}

use std::collections::{HashMap, VecDeque};

use glam::{Mat4, Quat, Vec3};

use crate::physics::breast_physics::{BreastGrab, BreastPhysics};
use crate::physics::{ClothGrab, ClothGrabNode, ClothHoldTarget, MMDPhysics};
use crate::skeleton::BoneManager;

use super::arrangement_rig::ArrangementRig;

const HEAD_MAX_ANGLE: f32 = 25.0 * std::f32::consts::PI / 180.0;
const TORSO_MAX_ANGLE: f32 = 10.0 * std::f32::consts::PI / 180.0;
const SHOULDER_MAX_ANGLE: f32 = 12.0 * std::f32::consts::PI / 180.0;
const LIMB_HOLD_SECONDS: f32 = 1.2;
const LIMB_DRAG_OMEGA: f32 = 20.0;
const LIMB_RETURN_OMEGA: f32 = 2.6;
const LIMB_FAST_RETURN_OMEGA: f32 = 6.0;
const HEAD_DRAG_OMEGA: f32 = 16.0;
const TORSO_DRAG_OMEGA: f32 = 14.0;
const ROT_RETURN_OMEGA: f32 = 7.0;
const DEFAULT_CLOTH_RADIUS: f32 = 6.2;
const MIN_CLOTH_RADIUS: f32 = 1.0;
const MAX_CLOTH_RADIUS: f32 = 14.0;
const CLOTH_BFS_MAX_HOPS: u8 = 6;
const CLOTH_HOLD_FADE_SECONDS: f32 = 1.5;
const CLOTH_HOLD_CAPTURE_MIN_DELTA: f32 = 0.15;
/// Java scales `model_transform` world positions by `MODEL_SCALE = 0.09` before passing them to Rust.
const MODEL_TRANSFORM_WORLD_SCALE: f32 = 0.09;
/// ~0.6 m/s horizontal walk speed in scaled `model_transform` units.
const MOVE_CANCEL_SPEED_SCALED: f32 = 0.6 * MODEL_TRANSFORM_WORLD_SCALE;
/// Teleport reset threshold in scaled `model_transform` units (aligned <= mmd_physics.rs 2.25).
const TELEPORT_DISTANCE_SCALED: f32 = 2.20;
const LIMB_SETTLE_DIST_SQ: f32 = 0.005 * 0.005;
const LIMB_SETTLE_VEL_SQ: f32 = 0.01 * 0.01;
const ROT_SETTLE_SQ: f32 = 1e-6;

const LEFT_SHOULDER_NAMES: &[&str] = &["左肩", "leftShoulder", "LeftShoulder", "left_shoulder", "clavicle_l"];
const RIGHT_SHOULDER_NAMES: &[&str] = &["右肩", "rightShoulder", "RightShoulder", "right_shoulder", "clavicle_r"];
const LEFT_UPPER_ARM_NAMES: &[&str] = &["左腕", "leftUpperArm", "LeftUpperArm", "left_arm", "LeftArm"];
const LEFT_LOWER_ARM_NAMES: &[&str] = &["左ひじ", "leftLowerArm", "LeftLowerArm", "left_elbow", "LeftElbow"];
const LEFT_WRIST_NAMES: &[&str] = &["左手首", "leftHand", "LeftHand", "left_wrist", "LeftWrist"];
const RIGHT_UPPER_ARM_NAMES: &[&str] = &["右腕", "rightUpperArm", "RightUpperArm", "right_arm", "RightArm"];
const RIGHT_LOWER_ARM_NAMES: &[&str] = &["右ひじ", "rightLowerArm", "RightLowerArm", "right_elbow", "RightElbow"];
const RIGHT_WRIST_NAMES: &[&str] = &["右手首", "rightHand", "RightHand", "right_wrist", "RightWrist"];
const LEFT_UPPER_LEG_NAMES: &[&str] = &["左足", "leftUpperLeg", "LeftUpperLeg", "left_thigh", "LeftThigh"];
const LEFT_LOWER_LEG_NAMES: &[&str] = &["左ひざ", "leftLowerLeg", "LeftLowerLeg", "left_knee", "LeftKnee"];
const LEFT_ANKLE_NAMES: &[&str] = &["左足首", "leftFoot", "LeftFoot", "left_ankle", "LeftAnkle"];
const RIGHT_UPPER_LEG_NAMES: &[&str] = &["右足", "rightUpperLeg", "RightUpperLeg", "right_thigh", "RightThigh"];
const RIGHT_LOWER_LEG_NAMES: &[&str] = &["右ひざ", "rightLowerLeg", "RightLowerLeg", "right_knee", "RightKnee"];
const RIGHT_ANKLE_NAMES: &[&str] = &["右足首", "rightFoot", "RightFoot", "right_ankle", "RightAnkle"];
const HEAD_NAMES: &[&str] = &["頭", "head", "Head"];
const NECK_NAMES: &[&str] = &["首", "neck", "Neck"];
const UPPER_BODY_NAMES: &[&str] = &["上半身", "spine", "Spine"];
const CHEST_NAMES: &[&str] = &["上半身2", "chest", "Chest"];
const PELVIS_NAMES: &[&str] = &["下半身", "hips", "Hips", "pelvis", "Pelvis"];

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum LimbKind {
    LeftArm = 0,
    RightArm = 1,
    LeftLeg = 2,
    RightLeg = 3,
}

impl LimbKind {
    const ALL: [LimbKind; 4] = [
        LimbKind::LeftArm,
        LimbKind::RightArm,
        LimbKind::LeftLeg,
        LimbKind::RightLeg,
    ];

    fn is_arm(self) -> bool {
        matches!(self, LimbKind::LeftArm | LimbKind::RightArm)
    }

    fn is_left(self) -> bool {
        matches!(self, LimbKind::LeftArm | LimbKind::LeftLeg)
    }
}

#[derive(Clone, Debug)]
struct LimbChain {
    kind: LimbKind,
    shoulder: Option<usize>,
    /// Grant bones driven by `shoulder` (e.g. `左肩C` counter-rotation) that must refresh
    /// right after shoulder follow and BEFORE solving the 2-bone arm IK.
    shoulder_grants: Vec<usize>,
    upper: usize,
    lower: usize,
    tip: usize,
    /// Grant bones driven by `upper`/`lower`/`tip` (e.g. `左足D`/`左ひざD`/`左腕捩`).
    grants: Vec<usize>,
}

#[derive(Clone, Copy, Debug, PartialEq)]
enum LimbPhase {
    Dragging,
    Holding { remaining: f32 },
    Returning,
}

#[derive(Clone, Debug)]
struct LimbState {
    chain: LimbChain,
    phase: LimbPhase,
    /// Rest-aligned target offset from the animated tip position (clamped to limb reach).
    target_offset: Vec3,
    /// Rest-aligned current smoothed offset.
    current_offset: Vec3,
    /// Velocity for the critically damped spring.
    velocity: Vec3,
    /// Base offset captured when a fresh drag begins while the limb is still holding/returning.
    base_offset: Vec3,
}

#[derive(Clone, Debug)]
struct RotSpringState {
    primary: usize,
    secondary: Option<usize>,
    grants: Vec<usize>,
    max_angle: f32,
    dragging: bool,
    /// Axis-angle vector in rest-aligned model space.
    target_rot: Vec3,
    current_rot: Vec3,
    velocity: Vec3,
    base_rot: Vec3,
}

#[derive(Clone, Debug)]
struct ClothNodeAnchor {
    bone: usize,
    kinematic_anchor: Option<usize>,
    anchor_local: Vec3,
    weight: f32,
}

#[derive(Clone, Copy, Debug)]
struct ClothHold {
    kinematic_anchor: Option<usize>,
    local_in_k: Vec3,
    strength: f32,
}

#[derive(Clone, Debug)]
struct ActiveClothGrab {
    /// Original bone picked by the client.
    picked_bone: usize,
    /// Dynamic rigid body bone receiving the primary pull.
    primary_bone: usize,
    /// Contact point in `primary_bone` local space (model right-handed coords).
    contact_local: Vec3,
    /// Nearest kinematic (non-dynamic) ancestor bone for drift-free target anchoring.
    kinematic_anchor: Option<usize>,
    /// Initial contact point expressed in `kinematic_anchor` local space (or model space if None).
    anchor_local: Vec3,
    /// Current model-space drag delta from initial click.
    delta_model: Vec3,
    /// Current BFS radius in PMX model units.
    radius: f32,
    /// Multi-ring BFS guided nodes (empty for breast rigid bodies).
    nodes: Vec<ClothNodeAnchor>,
    /// True if routed to a PMX breast rigid body.
    is_breast_body: bool,
    /// True if routed to procedural BreastPhysics instead of Bullet.
    procedural_breast: bool,
}

#[derive(Clone, Debug)]
enum ActiveGrab {
    Cloth(ActiveClothGrab),
    Limb {
        picked_bone: usize,
        kind: LimbKind,
        delta_model: Vec3,
    },
    Head {
        picked_bone: usize,
        anchor_bone: usize,
        anchor_local: Vec3,
        delta_model: Vec3,
    },
    UpperTorso {
        picked_bone: usize,
        anchor_bone: usize,
        anchor_local: Vec3,
        delta_model: Vec3,
    },
    Locked {
        picked_bone: usize,
    },
}

impl ActiveGrab {
    fn picked_bone(&self) -> usize {
        match *self {
            ActiveGrab::Cloth(ref c) => c.picked_bone,
            ActiveGrab::Limb { picked_bone, .. }
            | ActiveGrab::Head { picked_bone, .. }
            | ActiveGrab::UpperTorso { picked_bone, .. }
            | ActiveGrab::Locked { picked_bone } => picked_bone,
        }
    }
}

#[derive(Default)]
pub(crate) struct BodyGrabState {
    /// Concurrent active grabs keyed by slot (0 = player mouse, >0 = macro playback slots).
    active_slots: HashMap<i32, ActiveGrab>,
    limbs: [Option<LimbState>; 4],
    head: Option<RotSpringState>,
    torso: Option<RotSpringState>,
    cloth_holds: HashMap<usize, ClothHold>,
    cloth_hold_releasing: bool,
    prev_model_pos: Option<Vec3>,
    entity_moving_fast: bool,
}

impl BodyGrabState {
    pub(crate) fn clear_all(&mut self) {
        self.active_slots.clear();
        self.limbs = [None, None, None, None];
        self.head = None;
        self.torso = None;
        self.cloth_holds.clear();
        self.cloth_hold_releasing = false;
        self.prev_model_pos = None;
        self.entity_moving_fast = false;
    }

    pub(crate) fn is_idle(&self) -> bool {
        self.active_slots.is_empty()
            && self.limbs.iter().all(Option::is_none)
            && self.head.is_none()
            && self.torso.is_none()
            && self.cloth_holds.is_empty()
    }

    pub(crate) fn has_cloth_activity(&self) -> bool {
        self.active_slots.values().any(|g| {
            matches!(g, ActiveGrab::Cloth(ref c) if !c.procedural_breast && !c.is_breast_body)
        }) || !self.cloth_holds.is_empty()
    }

    /// Server `body_arm_targets` takes priority over local client arm grabs on that side.
    pub(crate) fn yield_arm_for_server(&mut self, bones: &BoneManager, upper_bone: usize) {
        for kind in [LimbKind::LeftArm, LimbKind::RightArm] {
            let matches_existing = self.limbs[kind as usize]
                .as_ref()
                .is_some_and(|s| s.chain.upper == upper_bone);
            let matches_resolved = resolve_limb_chain(bones, kind)
                .is_some_and(|c| c.upper == upper_bone);
            if matches_existing || matches_resolved {
                self.limbs[kind as usize] = None;
                self.active_slots
                    .retain(|_, g| !matches!(g, ActiveGrab::Limb { kind: active_kind, .. } if *active_kind == kind));
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn set_grab(
        &mut self,
        slot: i32,
        bones: &BoneManager,
        rig: &ArrangementRig,
        physics: Option<&MMDPhysics>,
        breast_physics: Option<&BreastPhysics>,
        posed_from_rest: Quat,
        bone: usize,
        delta_model: Vec3,
        hit_model: Vec3,
        hit_local: Vec3,
        cloth_radius: f32,
    ) {
        if bones.get_bone(bone).is_none()
            || !delta_model.is_finite()
            || !hit_model.is_finite()
            || !hit_local.is_finite()
        {
            return;
        }
        let delta_model = delta_model.clamp_length_max(20.0);
        let radius = if cloth_radius.is_finite() && cloth_radius > 0.0 {
            cloth_radius.clamp(MIN_CLOTH_RADIUS, MAX_CLOTH_RADIUS)
        } else {
            DEFAULT_CLOTH_RADIUS
        };

        // Update existing grab in place if it's the same picked bone on this slot.
        if let Some(active) = self.active_slots.get_mut(&slot) {
            if active.picked_bone() == bone {
                match active {
                    ActiveGrab::Cloth(c) => {
                        c.delta_model = delta_model;
                        if !c.procedural_breast && !c.is_breast_body && (c.radius - radius).abs() > 0.05 {
                            if let Some(p) = physics {
                                c.radius = radius;
                                c.nodes = build_cloth_bfs_nodes(
                                    bones,
                                    rig,
                                    p,
                                    c.primary_bone,
                                    radius,
                                    &c.nodes,
                                    c.delta_model,
                                );
                            }
                        }
                    }
                    ActiveGrab::Limb { delta_model: d, .. }
                    | ActiveGrab::Head { delta_model: d, .. }
                    | ActiveGrab::UpperTorso { delta_model: d, .. } => {
                        *d = delta_model;
                    }
                    ActiveGrab::Locked { .. } => {}
                }
                return;
            }
            // Switched bone mid-session on this slot: release prior smoothly.
            self.release_slot(slot, true, bones, physics);
        }

        // Classify new grab by strict domain priority:
        // 1. Breast -> 2. Cloth -> 3. Limb -> 4. Head -> 5. UpperTorso -> 6. Locked.
        if let Some(breast_grab) =
            try_build_breast_grab(bones, rig, physics, breast_physics, bone, hit_model, hit_local, delta_model)
        {
            self.active_slots.insert(slot, ActiveGrab::Cloth(breast_grab));
            return;
        }

        if rig.movable(bone) {
            if let Some(cloth_grab) =
                try_build_cloth_grab(bones, rig, physics, bone, hit_model, hit_local, delta_model, radius)
            {
                self.active_slots.insert(slot, ActiveGrab::Cloth(cloth_grab));
                return;
            }
        }

        if let Some(chain) = classify_limb(bones, bone) {
            let kind = chain.kind;
            let idx = kind as usize;
            let rest_from_posed = posed_from_rest.conjugate();
            let base_offset = self.limbs[idx]
                .as_ref()
                .map(|existing| existing.current_offset)
                .unwrap_or(Vec3::ZERO);
            let initial_target = clamp_limb_offset(bones, &chain, posed_from_rest, base_offset + rest_from_posed * delta_model);
            let (current_offset, velocity) = self.limbs[idx]
                .as_ref()
                .map(|existing| (existing.current_offset, existing.velocity))
                .unwrap_or((Vec3::ZERO, Vec3::ZERO));
            self.limbs[idx] = Some(LimbState {
                chain,
                phase: LimbPhase::Dragging,
                target_offset: initial_target,
                current_offset,
                velocity,
                base_offset,
            });
            self.active_slots.insert(
                slot,
                ActiveGrab::Limb {
                    picked_bone: bone,
                    kind,
                    delta_model,
                },
            );
            return;
        }

        if let Some((primary, secondary, grants, anchor_bone)) = classify_head(bones, bone) {
            let anchor_local = bones
                .get_global_transform(anchor_bone)
                .inverse()
                .transform_point3(hit_model);
            let (current_rot, velocity) = self
                .head
                .as_ref()
                .map(|h| (h.current_rot, h.velocity))
                .unwrap_or((Vec3::ZERO, Vec3::ZERO));
            self.head = Some(RotSpringState {
                primary,
                secondary,
                grants,
                max_angle: HEAD_MAX_ANGLE,
                dragging: true,
                target_rot: current_rot,
                current_rot,
                velocity,
                base_rot: current_rot,
            });
            self.active_slots.insert(
                slot,
                ActiveGrab::Head {
                    picked_bone: bone,
                    anchor_bone,
                    anchor_local,
                    delta_model,
                },
            );
            return;
        }

        if let Some((primary, secondary, grants, anchor_bone)) = classify_upper_torso(bones, bone) {
            let anchor_local = bones
                .get_global_transform(anchor_bone)
                .inverse()
                .transform_point3(hit_model);
            let (current_rot, velocity) = self
                .torso
                .as_ref()
                .map(|t| (t.current_rot, t.velocity))
                .unwrap_or((Vec3::ZERO, Vec3::ZERO));
            self.torso = Some(RotSpringState {
                primary,
                secondary,
                grants,
                max_angle: TORSO_MAX_ANGLE,
                dragging: true,
                target_rot: current_rot,
                current_rot,
                velocity,
                base_rot: current_rot,
            });
            self.active_slots.insert(
                slot,
                ActiveGrab::UpperTorso {
                    picked_bone: bone,
                    anchor_bone,
                    anchor_local,
                    delta_model,
                },
            );
            return;
        }

        self.active_slots.insert(slot, ActiveGrab::Locked { picked_bone: bone });
    }

    /// Release only the specified grab slot; idempotent if that slot is inactive so other
    /// concurrent slots, Holding/Returning limbs, and settled cloth holds remain untouched.
    pub(crate) fn clear_grab(&mut self, slot: i32, smooth: bool, bones: &BoneManager, physics: Option<&MMDPhysics>) {
        self.release_slot(slot, smooth, bones, physics);
    }

    fn release_slot(&mut self, slot: i32, smooth: bool, bones: &BoneManager, physics: Option<&MMDPhysics>) {
        let Some(active) = self.active_slots.remove(&slot) else { return };
        match active {
            ActiveGrab::Cloth(c) => {
                // Capture settled Bullet positions into the multi-part cloth hold pool when genuinely dragged.
                if smooth
                    && !c.procedural_breast
                    && !c.is_breast_body
                    && c.delta_model.length() > CLOTH_HOLD_CAPTURE_MIN_DELTA
                {
                    if let Some(p) = physics {
                        let mut captured = false;
                        for node in &c.nodes {
                            if node.weight < 0.25 {
                                continue;
                            }
                            let Some(center_model) = p.get_dynamic_body_center_model(node.bone) else {
                                continue;
                            };
                            let local_in_k = match node.kinematic_anchor {
                                Some(k) => bones.get_global_transform(k).inverse().transform_point3(center_model),
                                None => center_model,
                            };
                            if local_in_k.is_finite() {
                                self.cloth_holds.insert(
                                    node.bone,
                                    ClothHold {
                                        kinematic_anchor: node.kinematic_anchor,
                                        local_in_k,
                                        strength: 1.0,
                                    },
                                );
                                captured = true;
                            }
                        }
                        if captured {
                            self.cloth_hold_releasing = false;
                        }
                    }
                }
            }
            ActiveGrab::Locked { .. } => {}
            ActiveGrab::Limb { kind, .. } => {
                if smooth {
                    if let Some(state) = self.limbs[kind as usize].as_mut() {
                        state.phase = LimbPhase::Holding {
                            remaining: LIMB_HOLD_SECONDS,
                        };
                        state.target_offset = state.current_offset;
                    }
                } else {
                    self.limbs[kind as usize] = None;
                }
            }
            ActiveGrab::Head { .. } => {
                if smooth {
                    if let Some(state) = self.head.as_mut() {
                        state.dragging = false;
                        state.target_rot = Vec3::ZERO;
                    }
                } else {
                    self.head = None;
                }
            }
            ActiveGrab::UpperTorso { .. } => {
                if smooth {
                    if let Some(state) = self.torso.as_mut() {
                        state.dragging = false;
                        state.target_rot = Vec3::ZERO;
                    }
                } else {
                    self.torso = None;
                }
            }
        }
    }

    /// Advance springs and apply pre-physics kinematics top-down:
    /// UpperTorso -> Head -> Limbs.
    pub(crate) fn step_and_apply_kinematics(
        &mut self,
        bones: &mut BoneManager,
        model_transform: Mat4,
        posed_from_rest: Quat,
        dt: f32,
    ) {
        let world_pos = model_transform.w_axis.truncate();
        if world_pos.is_finite() {
            if let Some(prev) = self.prev_model_pos {
                let displacement = world_pos - prev;
                if displacement.length_squared() > TELEPORT_DISTANCE_SCALED * TELEPORT_DISTANCE_SCALED {
                    self.clear_all();
                    self.prev_model_pos = Some(world_pos);
                    return;
                }
                if dt > 1e-4 {
                    let horiz_speed = Vec3::new(displacement.x, 0.0, displacement.z).length() / dt;
                    self.entity_moving_fast = horiz_speed > MOVE_CANCEL_SPEED_SCALED;
                }
            }
            self.prev_model_pos = Some(world_pos);
        }

        if self.is_idle() {
            return;
        }

        // Fade out cloth holds smoothly over 1.5s once the entity starts moving.
        if !self.cloth_holds.is_empty() {
            if self.entity_moving_fast {
                self.cloth_hold_releasing = true;
            }
            if self.cloth_hold_releasing && dt > 0.0 && dt.is_finite() {
                let fade = dt.min(0.1) / CLOTH_HOLD_FADE_SECONDS;
                self.cloth_holds.retain(|_, hold| {
                    hold.strength -= fade;
                    hold.strength > 0.01
                });
                if self.cloth_holds.is_empty() {
                    self.cloth_hold_releasing = false;
                }
            }
        }

        let rest_from_posed = posed_from_rest.conjugate();

        // 1. UpperTorso (top of hierarchy, max 10 degrees, no translation).
        for grab in self.active_slots.values() {
            if let ActiveGrab::UpperTorso {
                anchor_bone,
                anchor_local,
                delta_model,
                ..
            } = *grab
            {
                if let Some(state) = self.torso.as_mut() {
                    let pivot = bones.get_global_transform(state.primary).w_axis.truncate();
                    let anchor_pos = bones.get_global_transform(anchor_bone).transform_point3(anchor_local);
                    let bone_rot = mat4_rotation(bones.get_global_transform(state.primary));
                    let delta_rot = compute_lever_rotation(pivot, anchor_pos, bone_rot, delta_model, state.max_angle);
                    let combined = state.base_rot + rest_from_posed * delta_rot;
                    state.target_rot = clamp_rot_vec(combined, state.max_angle);
                }
            }
        }
        if let Some(state) = self.torso.as_mut() {
            let omega = if state.dragging { TORSO_DRAG_OMEGA } else { ROT_RETURN_OMEGA };
            let target = if state.dragging { state.target_rot } else { Vec3::ZERO };
            step_critically_damped_spring(&mut state.current_rot, &mut state.velocity, target, omega, dt);
            state.current_rot = clamp_rot_vec(state.current_rot, state.max_angle);
            if !state.dragging
                && state.current_rot.length_squared() < ROT_SETTLE_SQ
                && state.velocity.length_squared() < ROT_SETTLE_SQ
            {
                self.torso = None;
            } else {
                apply_two_joint_rotation(bones, state.primary, state.secondary, &state.grants, posed_from_rest * state.current_rot, 0.40);
            }
        }

        // 2. Head / Neck (max 25 degrees, after torso so neck inherits torso tilt).
        for grab in self.active_slots.values() {
            if let ActiveGrab::Head {
                anchor_bone,
                anchor_local,
                delta_model,
                ..
            } = *grab
            {
                if let Some(state) = self.head.as_mut() {
                    let pivot = bones.get_global_transform(state.primary).w_axis.truncate();
                    let anchor_pos = bones.get_global_transform(anchor_bone).transform_point3(anchor_local);
                    let bone_rot = mat4_rotation(bones.get_global_transform(state.primary));
                    let delta_rot = compute_lever_rotation(pivot, anchor_pos, bone_rot, delta_model, state.max_angle);
                    let combined = state.base_rot + rest_from_posed * delta_rot;
                    state.target_rot = clamp_rot_vec(combined, state.max_angle);
                }
            }
        }
        if let Some(state) = self.head.as_mut() {
            let omega = if state.dragging { HEAD_DRAG_OMEGA } else { ROT_RETURN_OMEGA };
            let target = if state.dragging { state.target_rot } else { Vec3::ZERO };
            step_critically_damped_spring(&mut state.current_rot, &mut state.velocity, target, omega, dt);
            state.current_rot = clamp_rot_vec(state.current_rot, state.max_angle);
            if !state.dragging
                && state.current_rot.length_squared() < ROT_SETTLE_SQ
                && state.velocity.length_squared() < ROT_SETTLE_SQ
            {
                self.head = None;
            } else {
                apply_two_joint_rotation(bones, state.primary, state.secondary, &state.grants, posed_from_rest * state.current_rot, 0.35);
            }
        }

        // 3. Limbs (2-Bone IK with Hold -> Return state machine; all 4 limbs can run concurrently).
        for grab in self.active_slots.values() {
            if let ActiveGrab::Limb { kind, delta_model, .. } = *grab {
                if let Some(state) = self.limbs[kind as usize].as_mut() {
                    let desired = state.base_offset + rest_from_posed * delta_model;
                    state.target_offset = clamp_limb_offset(bones, &state.chain, posed_from_rest, desired);
                }
            }
        }

        for kind in LimbKind::ALL {
            let idx = kind as usize;
            let Some(mut state) = self.limbs[idx].take() else { continue };

            match state.phase {
                LimbPhase::Dragging => {
                    step_critically_damped_spring(
                        &mut state.current_offset,
                        &mut state.velocity,
                        state.target_offset,
                        LIMB_DRAG_OMEGA,
                        dt,
                    );
                }
                LimbPhase::Holding { mut remaining } => {
                    if self.entity_moving_fast {
                        state.phase = LimbPhase::Returning;
                        state.target_offset = Vec3::ZERO;
                        step_critically_damped_spring(
                            &mut state.current_offset,
                            &mut state.velocity,
                            Vec3::ZERO,
                            LIMB_FAST_RETURN_OMEGA,
                            dt,
                        );
                    } else {
                        remaining -= dt.max(0.0);
                        if remaining <= 0.0 {
                            state.phase = LimbPhase::Returning;
                            state.target_offset = Vec3::ZERO;
                        } else {
                            state.phase = LimbPhase::Holding { remaining };
                            step_critically_damped_spring(
                                &mut state.current_offset,
                                &mut state.velocity,
                                state.target_offset,
                                LIMB_DRAG_OMEGA * 0.5,
                                dt,
                            );
                        }
                    }
                }
                LimbPhase::Returning => {
                    let omega = if self.entity_moving_fast {
                        LIMB_FAST_RETURN_OMEGA
                    } else {
                        LIMB_RETURN_OMEGA
                    };
                    step_critically_damped_spring(
                        &mut state.current_offset,
                        &mut state.velocity,
                        Vec3::ZERO,
                        omega,
                        dt,
                    );
                }
            }

            let settled = matches!(state.phase, LimbPhase::Returning)
                && state.current_offset.length_squared() < LIMB_SETTLE_DIST_SQ
                && state.velocity.length_squared() < LIMB_SETTLE_VEL_SQ;
            if settled {
                continue;
            }

            let offset_model = posed_from_rest * state.current_offset;
            if offset_model.length_squared() > 1e-8 {
                solve_limb_2bone_ik(bones, &state.chain, offset_model);
            }
            self.limbs[idx] = Some(state);
        }
    }

    /// Build all active Bullet ClothGrabs across concurrent slots (mouse + playback macros).
    pub(crate) fn bullet_cloth_grabs(&self, bones: &BoneManager) -> Vec<ClothGrab> {
        let mut out = Vec::new();
        for active in self.active_slots.values() {
            let ActiveGrab::Cloth(c) = active else { continue };
            if c.procedural_breast {
                continue;
            }
            let anchor_model = match c.kinematic_anchor {
                Some(k) => bones.get_global_transform(k).transform_point3(c.anchor_local),
                None => c.anchor_local,
            };
            let target_model = anchor_model + c.delta_model;
            if !target_model.is_finite() {
                continue;
            }
            let nodes = c
                .nodes
                .iter()
                .filter_map(|n| {
                    let base = match n.kinematic_anchor {
                        Some(k) => bones.get_global_transform(k).transform_point3(n.anchor_local),
                        None => n.anchor_local,
                    };
                    let target = base + c.delta_model * n.weight;
                    target.is_finite().then_some(ClothGrabNode {
                        bone: n.bone,
                        target_model: target,
                        weight: n.weight,
                    })
                })
                .collect();
            out.push(ClothGrab {
                bone: c.primary_bone,
                contact_local: c.contact_local,
                target_model,
                is_breast: c.is_breast_body,
                nodes,
                twist_torque_model: Vec3::ZERO,
            });
        }
        out
    }

    /// Build all active stationary cloth holds for gentle Bullet anti-clipping support.
    pub(crate) fn bullet_cloth_holds(&self, bones: &BoneManager) -> Vec<ClothHoldTarget> {
        if self.cloth_holds.is_empty() {
            return Vec::new();
        }
        self.cloth_holds
            .iter()
            .filter_map(|(&bone, hold)| {
                let target_model = match hold.kinematic_anchor {
                    Some(k) => bones.get_global_transform(k).transform_point3(hold.local_in_k),
                    None => hold.local_in_k,
                };
                target_model.is_finite().then_some(ClothHoldTarget {
                    bone,
                    target_model,
                    strength: hold.strength.clamp(0.0, 1.0),
                })
            })
            .collect()
    }

    /// Build the active procedural BreastGrab (if any slot is dragging a procedural BreastPhysics chain).
    pub(crate) fn procedural_breast_grab(&self, bones: &BoneManager) -> Option<BreastGrab> {
        for active in self.active_slots.values() {
            let ActiveGrab::Cloth(c) = active else { continue };
            if !c.procedural_breast {
                continue;
            }
            let anchor_model = match c.kinematic_anchor {
                Some(k) => bones.get_global_transform(k).transform_point3(c.anchor_local),
                None => c.anchor_local,
            };
            let target_model = anchor_model + c.delta_model;
            if !target_model.is_finite() {
                continue;
            }
            return Some(BreastGrab {
                bone: c.primary_bone,
                contact_local: c.contact_local,
                target_model,
                twist_rad: 0.0,
            });
        }
        None
    }
}

fn find_first_bone(bones: &BoneManager, names: &[&str]) -> Option<usize> {
    names.iter().find_map(|name| bones.find_bone_by_name(name))
}

fn collect_grants(bones: &BoneManager, sources: &[usize]) -> Vec<usize> {
    let driven = bones.driven_by(sources);
    bones
        .sorted_indices()
        .iter()
        .copied()
        .filter(|&idx| {
            driven.get(idx).copied().unwrap_or(false)
                && !sources.contains(&idx)
                && bones.get_bone(idx).is_some_and(|b| {
                    (b.is_append_rotate() || b.is_append_translate()) && !b.deform_after_physics()
                })
        })
        .collect()
}

fn resolve_limb_chain(bones: &BoneManager, kind: LimbKind) -> Option<LimbChain> {
    let (shoulder_names, upper_names, lower_names, tip_names) = match kind {
        LimbKind::LeftArm => (
            Some(LEFT_SHOULDER_NAMES),
            LEFT_UPPER_ARM_NAMES,
            LEFT_LOWER_ARM_NAMES,
            LEFT_WRIST_NAMES,
        ),
        LimbKind::RightArm => (
            Some(RIGHT_SHOULDER_NAMES),
            RIGHT_UPPER_ARM_NAMES,
            RIGHT_LOWER_ARM_NAMES,
            RIGHT_WRIST_NAMES,
        ),
        LimbKind::LeftLeg => (None, LEFT_UPPER_LEG_NAMES, LEFT_LOWER_LEG_NAMES, LEFT_ANKLE_NAMES),
        LimbKind::RightLeg => (None, RIGHT_UPPER_LEG_NAMES, RIGHT_LOWER_LEG_NAMES, RIGHT_ANKLE_NAMES),
    };
    let upper = find_first_bone(bones, upper_names)?;
    let lower = find_first_bone(bones, lower_names)?;
    let tip = find_first_bone(bones, tip_names)?;
    if upper == lower || lower == tip || !bones.is_in_chain(lower, upper) || !bones.is_in_chain(tip, lower) {
        return None;
    }
    let shoulder = shoulder_names
        .and_then(|names| find_first_bone(bones, names))
        .filter(|&s| s != upper && bones.is_in_chain(upper, s));
    let grants = collect_grants(bones, &[upper, lower, tip]);
    let shoulder_grants = shoulder
        .map(|s| {
            collect_grants(bones, &[s])
                .into_iter()
                .filter(|g| *g != upper && *g != lower && *g != tip && !grants.contains(g))
                .collect()
        })
        .unwrap_or_default();
    Some(LimbChain {
        kind,
        shoulder,
        shoulder_grants,
        upper,
        lower,
        tip,
        grants,
    })
}

fn classify_limb(bones: &BoneManager, bone: usize) -> Option<LimbChain> {
    for kind in LimbKind::ALL {
        let Some(chain) = resolve_limb_chain(bones, kind) else { continue };
        let driven = bones.driven_by(&[chain.upper]);
        if driven.get(bone).copied().unwrap_or(false) {
            return Some(chain);
        }
    }
    None
}

fn classify_head(bones: &BoneManager, bone: usize) -> Option<(usize, Option<usize>, Vec<usize>, usize)> {
    let head = find_first_bone(bones, HEAD_NAMES);
    let neck = find_first_bone(bones, NECK_NAMES);
    if let Some(h) = head {
        if bones.is_in_chain(bone, h) {
            let (primary, secondary) = match neck {
                Some(n) if n != h && bones.is_in_chain(h, n) => (n, Some(h)),
                _ => (h, None),
            };
            let sources: Vec<usize> = std::iter::once(primary).chain(secondary).collect();
            let grants = collect_grants(bones, &sources);
            let anchor = usize::try_from(bones.parent_index(primary)).ok().unwrap_or(primary);
            return Some((primary, secondary, grants, anchor));
        }
    }
    if let Some(n) = neck {
        if bones.is_in_chain(bone, n) {
            let grants = collect_grants(bones, &[n]);
            let anchor = usize::try_from(bones.parent_index(n)).ok().unwrap_or(n);
            return Some((n, None, grants, anchor));
        }
    }
    None
}

fn classify_upper_torso(bones: &BoneManager, bone: usize) -> Option<(usize, Option<usize>, Vec<usize>, usize)> {
    let upper = find_first_bone(bones, UPPER_BODY_NAMES);
    let chest = find_first_bone(bones, CHEST_NAMES);
    let root = upper.or(chest)?;
    if !bones.is_in_chain(bone, root) {
        return None;
    }
    let secondary = match (upper, chest) {
        (Some(u), Some(c)) if u != c && bones.is_in_chain(c, u) => Some(c),
        _ => None,
    };
    let sources: Vec<usize> = std::iter::once(root).chain(secondary).collect();
    let grants = collect_grants(bones, &sources);
    let anchor = usize::try_from(bones.parent_index(root)).ok().unwrap_or(root);
    Some((root, secondary, grants, anchor))
}

fn find_kinematic_ancestor(
    bones: &BoneManager,
    rig: &ArrangementRig,
    physics: Option<&MMDPhysics>,
    mut bone: usize,
) -> Option<usize> {
    let mut visited = 0;
    while visited < bones.bone_count() {
        let Ok(parent) = usize::try_from(bones.parent_index(bone)) else {
            return None;
        };
        let is_dynamic = rig.movable(parent)
            || physics.is_some_and(|p| p.get_dynamic_bone_indices().contains(&parent));
        if !is_dynamic {
            return Some(parent);
        }
        bone = parent;
        visited += 1;
    }
    None
}

#[allow(clippy::too_many_arguments)]
fn try_build_breast_grab(
    bones: &BoneManager,
    rig: &ArrangementRig,
    physics: Option<&MMDPhysics>,
    breast_physics: Option<&BreastPhysics>,
    bone: usize,
    hit_model: Vec3,
    hit_local: Vec3,
    delta_model: Vec3,
) -> Option<ActiveClothGrab> {
    // 1. Procedural BreastPhysics chain (covers root, secondary, and tip descendants).
    if let Some(bp) = breast_physics {
        if bp.owns_bone(bones, bone) {
            let kinematic_anchor = find_kinematic_ancestor(bones, rig, physics, bone);
            let anchor_local = match kinematic_anchor {
                Some(k) => bones.get_global_transform(k).inverse().transform_point3(hit_model),
                None => hit_model,
            };
            return Some(ActiveClothGrab {
                picked_bone: bone,
                primary_bone: bone,
                contact_local: hit_local,
                kinematic_anchor,
                anchor_local,
                delta_model,
                radius: DEFAULT_CLOTH_RADIUS,
                nodes: Vec::new(),
                is_breast_body: true,
                procedural_breast: true,
            });
        }
    }

    // 2. PMX breast rigid body (climb parent chain in case a child tip bone was picked).
    let physics = physics?;
    let mut cursor = bone;
    for _ in 0..8 {
        if physics.is_breast_rigid_bone(cursor) {
            let contact_local = if cursor == bone {
                hit_local
            } else {
                bones.get_global_transform(cursor).inverse().transform_point3(hit_model)
            };
            let kinematic_anchor = find_kinematic_ancestor(bones, rig, Some(physics), cursor);
            let anchor_local = match kinematic_anchor {
                Some(k) => bones.get_global_transform(k).inverse().transform_point3(hit_model),
                None => hit_model,
            };
            return Some(ActiveClothGrab {
                picked_bone: bone,
                primary_bone: cursor,
                contact_local,
                kinematic_anchor,
                anchor_local,
                delta_model,
                radius: DEFAULT_CLOTH_RADIUS,
                nodes: Vec::new(),
                is_breast_body: true,
                procedural_breast: false,
            });
        }
        let Ok(parent) = usize::try_from(bones.parent_index(cursor)) else { break };
        cursor = parent;
    }
    None
}

#[allow(clippy::too_many_arguments)]
fn try_build_cloth_grab(
    bones: &BoneManager,
    rig: &ArrangementRig,
    physics: Option<&MMDPhysics>,
    bone: usize,
    hit_model: Vec3,
    hit_local: Vec3,
    delta_model: Vec3,
    radius: f32,
) -> Option<ActiveClothGrab> {
    let physics = physics?;
    // If an unbound cloth leaf tip was picked, walk up to its nearest movable dynamic body.
    let mut primary = bone;
    let mut found = false;
    for _ in 0..bones.bone_count() {
        if physics.has_dynamic_body_for_bone(primary) {
            found = true;
            break;
        }
        let Ok(parent) = usize::try_from(bones.parent_index(primary)) else { break };
        if !rig.movable(parent) {
            break;
        }
        primary = parent;
    }
    if !found {
        return None;
    }

    let contact_local = if primary == bone {
        hit_local
    } else {
        bones.get_global_transform(primary).inverse().transform_point3(hit_model)
    };
    let kinematic_anchor = find_kinematic_ancestor(bones, rig, Some(physics), primary);
    let anchor_local = match kinematic_anchor {
        Some(k) => bones.get_global_transform(k).inverse().transform_point3(hit_model),
        None => hit_model,
    };
    let nodes = build_cloth_bfs_nodes(bones, rig, physics, primary, radius, &[], Vec3::ZERO);

    Some(ActiveClothGrab {
        picked_bone: bone,
        primary_bone: primary,
        contact_local,
        kinematic_anchor,
        anchor_local,
        delta_model,
        radius,
        nodes,
        is_breast_body: false,
        procedural_breast: false,
    })
}

fn build_cloth_bfs_nodes(
    bones: &BoneManager,
    rig: &ArrangementRig,
    physics: &MMDPhysics,
    primary: usize,
    radius: f32,
    existing: &[ClothNodeAnchor],
    current_delta: Vec3,
) -> Vec<ClothNodeAnchor> {
    let Some(primary_center) = physics.get_dynamic_body_center_model(primary) else {
        return Vec::new();
    };
    let primary_anchor = find_kinematic_ancestor(bones, rig, Some(physics), primary);
    let existing_map: HashMap<usize, &ClothNodeAnchor> = existing.iter().map(|n| (n.bone, n)).collect();
    let mut visited: HashMap<usize, u8> = HashMap::new();
    let mut queue: VecDeque<(usize, u8)> = VecDeque::new();
    visited.insert(primary, 0);
    queue.push_back((primary, 0));

    let mut nodes = Vec::new();
    let mut seen_nodes = std::collections::HashSet::new();
    let mut push_node = |curr: usize, hop: u8, center: Vec3, spatial_only: bool| {
        if !seen_nodes.insert(curr) {
            return;
        }
        let dist = center.distance(primary_center);
        if curr != primary && dist > radius {
            return;
        }
        let t = (1.0 - dist / radius.max(1e-4)).clamp(0.0, 1.0);
        let bell = t * t * (3.0 - 2.0 * t);
        let hop_decay = if spatial_only { 0.85 } else { 0.90_f32.powi(hop as i32) };
        let parent_is_kinematic = usize::try_from(bones.parent_index(curr))
            .ok()
            .is_none_or(|p| !rig.movable(p));
        let mut weight = if curr == primary {
            if parent_is_kinematic { 0.82 } else { 1.0 }
        } else {
            let raw = bell * hop_decay;
            if parent_is_kinematic { raw * 0.42 } else { raw }
        };
        weight = weight.clamp(0.0, 1.0);
        if weight < 0.08 {
            return;
        }
        let (kinematic_anchor, anchor_local) = if let Some(prev) = existing_map.get(&curr) {
            (prev.kinematic_anchor, prev.anchor_local)
        } else {
            let k = find_kinematic_ancestor(bones, rig, Some(physics), curr);
            let base_pos = center - current_delta * weight;
            let local = match k {
                Some(anc) => bones.get_global_transform(anc).inverse().transform_point3(base_pos),
                None => base_pos,
            };
            (k, local)
        };
        nodes.push(ClothNodeAnchor {
            bone: curr,
            kinematic_anchor,
            anchor_local,
            weight,
        });
    };

    while let Some((curr, hop)) = queue.pop_front() {
        if let Some(center) = physics.get_dynamic_body_center_model(curr) {
            push_node(curr, hop, center, false);
        }

        if hop >= CLOTH_BFS_MAX_HOPS {
            continue;
        }
        let parent_opt = usize::try_from(bones.parent_index(curr)).ok();
        for &next in rig
            .seams(curr)
            .iter()
            .chain(bones.children(curr).iter())
            .chain(parent_opt.iter())
        {
            if rig.movable(next) && !visited.contains_key(&next) {
                visited.insert(next, hop + 1);
                queue.push_back((next, hop + 1));
            }
        }
    }

    // Many PMX skirts author only vertical joints without horizontal seam joints between panels.
    // Include spatially nearby dynamic cloth bodies sharing the same kinematic anchor (e.g. 下半身)
    // so dragging a skirt sweeps adjacent panels naturally without ever pulling hair or sleeves.
    if let Some(anchor) = primary_anchor {
        for bone in 0..bones.bone_count() {
            if visited.contains_key(&bone) || !rig.movable(bone) {
                continue;
            }
            let Some(center) = physics.get_dynamic_body_center_model(bone) else {
                continue;
            };
            if center.distance(primary_center) <= radius
                && find_kinematic_ancestor(bones, rig, Some(physics), bone) == Some(anchor)
            {
                push_node(bone, 1, center, true);
            }
        }
    }
    nodes
}

fn clamp_limb_offset(
    bones: &BoneManager,
    chain: &LimbChain,
    posed_from_rest: Quat,
    rest_offset: Vec3,
) -> Vec3 {
    let upper_pos = bones.get_global_transform(chain.upper).w_axis.truncate();
    let lower_pos = bones.get_global_transform(chain.lower).w_axis.truncate();
    let tip_pos = bones.get_global_transform(chain.tip).w_axis.truncate();
    let upper_len = upper_pos.distance(lower_pos);
    let lower_len = lower_pos.distance(tip_pos);
    let max_reach = (upper_len + lower_len) * 0.98;
    let min_reach = ((upper_len - lower_len).abs() + 0.05).min(max_reach);
    if max_reach <= 1e-4 {
        return Vec3::ZERO;
    }

    let desired_tip = tip_pos + posed_from_rest * rest_offset;
    let rel = desired_tip - upper_pos;
    let dist = rel.length();
    let clamped_tip = if dist > max_reach {
        upper_pos + rel * (max_reach / dist)
    } else if dist < min_reach && dist > 1e-5 {
        upper_pos + rel * (min_reach / dist)
    } else {
        desired_tip
    };
    let effective_model = clamped_tip - tip_pos;
    posed_from_rest.conjugate() * effective_model
}

fn solve_limb_2bone_ik(bones: &mut BoneManager, chain: &LimbChain, offset_model: Vec3) {
    let animated_tip = bones.get_global_transform(chain.tip).w_axis.truncate();
    let target_tip = animated_tip + offset_model;

    // Subtle clavicle/shoulder follow for arms (<= 12 deg) before solving the 2-bone chain.
    if chain.kind.is_arm() {
        if let Some(shoulder) = chain.shoulder {
            let s_mat = bones.get_global_transform(shoulder);
            let (_, s_rot, s_pos) = s_mat.to_scale_rotation_translation();
            let from = (animated_tip - s_pos).normalize_or_zero();
            let to = (target_tip - s_pos).normalize_or_zero();
            if from.length_squared() > 0.5 && to.length_squared() > 0.5 {
                let arc = Quat::from_rotation_arc(from, to);
                let scaled = Quat::IDENTITY.slerp(arc, 0.18);
                let angle = scaled.angle_between(Quat::IDENTITY);
                let clamped = if angle > SHOULDER_MAX_ANGLE {
                    Quat::IDENTITY.slerp(scaled, SHOULDER_MAX_ANGLE / angle)
                } else {
                    scaled
                };
                let target = Mat4::from_rotation_translation((clamped * s_rot).normalize(), s_pos);
                bones.apply_world_rotation(shoulder, target);
                if !chain.shoulder_grants.is_empty() {
                    bones.refresh_grants(&chain.shoulder_grants);
                }
            }
        }
    }

    let upper_mat = bones.get_global_transform(chain.upper);
    let (_, upper_rot, upper_pos) = upper_mat.to_scale_rotation_translation();
    let lower_pos = bones.get_global_transform(chain.lower).w_axis.truncate();
    let tip_pos = bones.get_global_transform(chain.tip).w_axis.truncate();
    let upper_len = upper_pos.distance(lower_pos);
    let lower_len = lower_pos.distance(tip_pos);
    if upper_len < 1e-4 || lower_len < 1e-4 {
        return;
    }

    let to_target = target_tip - upper_pos;
    let raw_dist = to_target.length();
    if raw_dist < 1e-4 {
        return;
    }
    let min_dist = ((upper_len - lower_len).abs() + 1e-3).min(upper_len + lower_len - 1e-3);
    let max_dist = (upper_len + lower_len) * 0.995;
    let dist = raw_dist.clamp(min_dist, max_dist);
    let forward = to_target / raw_dist;

    let anim_bend = (lower_pos - upper_pos).reject_from_normalized(forward);
    let bend_dir = if chain.kind.is_arm() {
        let parent_rot = usize::try_from(bones.parent_index(chain.upper))
            .ok()
            .map(|p| mat4_rotation(bones.get_global_transform(p)))
            .unwrap_or(Quat::IDENTITY);
        // BoneSet model space: +Z is forward, -Z is back, +X is left, -X is right.
        let default_pole = parent_rot
            * Vec3::new(
                if chain.kind.is_left() { 0.35 } else { -0.35 },
                -0.45,
                -0.82,
            );
        let fallback = default_pole.reject_from_normalized(forward).normalize_or_zero();
        if anim_bend.length_squared() > 1e-3 * upper_len * upper_len {
            anim_bend.normalize()
        } else if fallback.length_squared() > 1e-4 {
            fallback
        } else {
            Vec3::NEG_Z.reject_from_normalized(forward).normalize_or_zero()
        }
    } else {
        // Legs: knees must bend toward pelvis forward (+Z in BoneSet model space).
        let pelvis_rot = find_first_bone(bones, PELVIS_NAMES)
            .or_else(|| usize::try_from(bones.parent_index(chain.upper)).ok())
            .map(|p| mat4_rotation(bones.get_global_transform(p)))
            .unwrap_or(Quat::IDENTITY);
        let pelvis_fwd = pelvis_rot * Vec3::Z;
        let mut fwd_pole = pelvis_fwd.reject_from_normalized(forward);
        if fwd_pole.length_squared() < 1e-4 {
            fwd_pole = (pelvis_rot * Vec3::Y).reject_from_normalized(forward);
        }
        let fwd_dir = fwd_pole.normalize_or_zero();
        if anim_bend.length_squared() > 1e-4 {
            let anim_dir = anim_bend.normalize();
            let alignment = anim_dir.dot(fwd_dir);
            if alignment >= 0.2 {
                anim_dir
            } else {
                // Prevent hyperextension / backward knee bending.
                let blended = (anim_dir * alignment.max(0.0) + fwd_dir * 1.2).normalize_or_zero();
                if blended.length_squared() > 1e-4 { blended } else { fwd_dir }
            }
        } else {
            fwd_dir
        }
    };

    let along = ((upper_len * upper_len + dist * dist - lower_len * lower_len) / (2.0 * dist))
        .clamp(-upper_len, upper_len);
    let out = (upper_len * upper_len - along * along).max(0.0).sqrt();
    let new_lower = upper_pos + forward * along + bend_dir * out;
    let new_tip = upper_pos + forward * dist;

    // Step 1: Rotate upper joint via apply_world_rotation (preserves ik_rotate compensation).
    let old_upper_dir = (lower_pos - upper_pos).normalize_or_zero();
    let new_upper_dir = (new_lower - upper_pos).normalize_or_zero();
    if old_upper_dir.length_squared() > 0.5 && new_upper_dir.length_squared() > 0.5 {
        let delta = Quat::from_rotation_arc(old_upper_dir, new_upper_dir);
        let target = Mat4::from_rotation_translation((delta * upper_rot).normalize(), upper_pos);
        bones.apply_world_rotation(chain.upper, target);
    }

    // Step 2: Re-read lower/tip after upper rotation, then rotate lower joint toward new_tip.
    let cur_lower_mat = bones.get_global_transform(chain.lower);
    let (_, cur_lower_rot, cur_lower_pos) = cur_lower_mat.to_scale_rotation_translation();
    let cur_tip_pos = bones.get_global_transform(chain.tip).w_axis.truncate();
    let old_lower_dir = (cur_tip_pos - cur_lower_pos).normalize_or_zero();
    let new_lower_dir = (new_tip - cur_lower_pos).normalize_or_zero();
    if old_lower_dir.length_squared() > 0.5 && new_lower_dir.length_squared() > 0.5 {
        let delta = Quat::from_rotation_arc(old_lower_dir, new_lower_dir);
        let target = Mat4::from_rotation_translation((delta * cur_lower_rot).normalize(), cur_lower_pos);
        bones.apply_world_rotation(chain.lower, target);
    }

    // Step 3: Refresh grant/append bones (e.g. 左足D/左ひざD/左腕捩) without re-running Foot IK.
    if !chain.grants.is_empty() {
        bones.refresh_grants(&chain.grants);
    }
}

fn compute_lever_rotation(
    pivot: Vec3,
    anchor_pos: Vec3,
    bone_rot: Quat,
    delta_model: Vec3,
    max_angle: f32,
) -> Vec3 {
    if delta_model.length_squared() < 1e-10 {
        return Vec3::ZERO;
    }
    let mut lever = anchor_pos - pivot;
    if lever.length_squared() < 1.5 * 1.5 {
        // Guard against coincident bone origins (e.g. 上半身 == 下半身 in TDA/YYB models).
        lever = bone_rot * (Vec3::Y * 2.0);
    }
    let Some(from) = lever.try_normalize() else { return Vec3::ZERO };
    let Some(to) = (lever + delta_model).try_normalize() else { return Vec3::ZERO };
    let arc = Quat::from_rotation_arc(from, to);
    let (axis, angle) = arc.to_axis_angle();
    if !angle.is_finite() || angle < 1e-6 || !axis.is_finite() {
        return Vec3::ZERO;
    }
    // Soft saturation via tanh so approaching the anatomical limit feels cushioned.
    let softened = max_angle * (angle / max_angle).tanh();
    axis * softened.min(max_angle)
}

fn clamp_rot_vec(v: Vec3, max_angle: f32) -> Vec3 {
    let len = v.length();
    if !len.is_finite() || len <= 1e-8 {
        Vec3::ZERO
    } else if len > max_angle {
        v * (max_angle / len)
    } else {
        v
    }
}

fn quat_from_rot_vec(v: Vec3) -> Quat {
    let angle = v.length();
    if !angle.is_finite() || angle < 1e-6 {
        Quat::IDENTITY
    } else {
        Quat::from_axis_angle(v / angle, angle)
    }
}

fn apply_two_joint_rotation(
    bones: &mut BoneManager,
    primary: usize,
    secondary: Option<usize>,
    grants: &[usize],
    rot_vec_model: Vec3,
    primary_share: f32,
) {
    if rot_vec_model.length_squared() < 1e-8 {
        return;
    }
    if let Some(sec) = secondary {
        let q1 = quat_from_rot_vec(rot_vec_model * primary_share);
        let q2 = quat_from_rot_vec(rot_vec_model * (1.0 - primary_share));
        apply_bone_world_delta_rot(bones, primary, q1);
        apply_bone_world_delta_rot(bones, sec, q2);
    } else {
        let q = quat_from_rot_vec(rot_vec_model);
        apply_bone_world_delta_rot(bones, primary, q);
    }
    if !grants.is_empty() {
        bones.refresh_grants(grants);
    }
}

fn apply_bone_world_delta_rot(bones: &mut BoneManager, bone: usize, delta_rot: Quat) {
    let mat = bones.get_global_transform(bone);
    let (_, rot, pos) = mat.to_scale_rotation_translation();
    let target = Mat4::from_rotation_translation((delta_rot * rot).normalize(), pos);
    bones.apply_world_rotation(bone, target);
}

/// Exact analytical critically damped spring step (unconditionally stable for any dt >= 0).
fn step_critically_damped_spring(value: &mut Vec3, velocity: &mut Vec3, target: Vec3, omega: f32, dt: f32) {
    if dt <= 0.0 || !dt.is_finite() {
        return;
    }
    let dt = dt.min(0.1);
    let x0 = *value - target;
    let exp = (-omega * dt).exp();
    let c2 = *velocity + x0 * omega;
    *value = target + (x0 + c2 * dt) * exp;
    *velocity = (c2 - (x0 + c2 * dt) * omega) * exp;
}

#[inline]
fn mat4_rotation(m: Mat4) -> Quat {
    let (_, rot, _) = m.to_scale_rotation_translation();
    if rot.is_finite() { rot.normalize() } else { Quat::IDENTITY }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::{AppendConfig, BoneFlags, BoneLink};

    fn make_bone(name: &str, parent: i32, pos: Vec3) -> BoneLink {
        let mut b = BoneLink::new(name.into());
        b.parent_index = parent;
        b.initial_position = pos;
        b
    }

    fn build_humanoid() -> BoneManager {
        let mut bones = BoneManager::new();
        // 0: センター, 1: 下半身, 2: 上半身 (coincident with 下半身 like TDA!), 3: 上半身2,
        // 4: 首, 5: 頭, 6: 左肩, 7: 左腕, 8: 左ひじ, 9: 左手首,
        // 10: 左足, 11: 左ひざ, 12: 左足首,
        // 13: 左足D (grant from 10), 14: 左ひざD (grant from 11),
        // 15: 右腕, 16: 右ひじ, 17: 右手首
        bones.add_bone(make_bone("センター", -1, Vec3::new(0.0, 9.0, 0.0)));
        bones.add_bone(make_bone("下半身", 0, Vec3::new(0.0, 9.0, 0.0)));
        bones.add_bone(make_bone("上半身", 0, Vec3::new(0.0, 9.0, 0.0)));
        bones.add_bone(make_bone("上半身2", 2, Vec3::new(0.0, 11.5, 0.0)));
        bones.add_bone(make_bone("首", 3, Vec3::new(0.0, 14.0, 0.0)));
        bones.add_bone(make_bone("頭", 4, Vec3::new(0.0, 15.0, 0.0)));
        bones.add_bone(make_bone("左肩", 3, Vec3::new(0.8, 13.5, 0.0)));
        bones.add_bone(make_bone("左腕", 6, Vec3::new(1.5, 13.5, 0.0)));
        bones.add_bone(make_bone("左ひじ", 7, Vec3::new(4.0, 13.5, 0.0)));
        bones.add_bone(make_bone("左手首", 8, Vec3::new(6.5, 13.5, 0.0)));
        bones.add_bone(make_bone("左足", 1, Vec3::new(1.0, 8.5, 0.0)));
        bones.add_bone(make_bone("左ひざ", 10, Vec3::new(1.0, 4.5, 0.05)));
        bones.add_bone(make_bone("左足首", 11, Vec3::new(1.0, 0.5, 0.0)));

        let mut leg_d = make_bone("左足D", 1, Vec3::new(1.0, 8.5, 0.0));
        leg_d.flags |= BoneFlags::APPEND_ROTATE;
        leg_d.append_config = Some(AppendConfig { parent: 10, rate: 1.0 });
        bones.add_bone(leg_d);

        let mut knee_d = make_bone("左ひざD", 13, Vec3::new(1.0, 4.5, 0.05));
        knee_d.flags |= BoneFlags::APPEND_ROTATE;
        knee_d.append_config = Some(AppendConfig { parent: 11, rate: 1.0 });
        bones.add_bone(knee_d);

        bones.add_bone(make_bone("右腕", 3, Vec3::new(-1.5, 13.5, 0.0)));
        bones.add_bone(make_bone("右ひじ", 15, Vec3::new(-4.0, 13.5, 0.0)));
        bones.add_bone(make_bone("右手首", 16, Vec3::new(-6.5, 13.5, 0.0)));

        bones.build_hierarchy();
        bones.update_transforms(false);
        bones
    }

    #[test]
    fn pelvis_and_root_are_locked_while_upper_torso_clamps_to_ten_degrees() {
        let mut bones = build_humanoid();
        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();

        // Pelvis (下半身) must never move.
        let pelvis_before = bones.get_global_transform(1);
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 1, Vec3::new(5.0, 5.0, 5.0), Vec3::new(0.0, 9.0, 0.0), Vec3::ZERO, 5.5);
        grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.05);
        assert!(bones.get_global_transform(1).abs_diff_eq(pelvis_before, 1e-6));
        grab.clear_grab(0, true, &bones, None);

        // Coincident 上半身 must tilt gently (<= 10 deg) and never translate.
        let torso_origin = bones.get_global_transform(2).w_axis.truncate();
        let chest_rot_before = mat4_rotation(bones.get_global_transform(3));
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 2, Vec3::new(10.0, 0.0, 0.0), Vec3::new(0.0, 11.5, 0.0), Vec3::new(0.0, 2.5, 0.0), 5.5);
        for _ in 0..30 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.03);
        }
        assert!(bones.get_global_transform(2).w_axis.truncate().abs_diff_eq(torso_origin, 1e-5));
        let total_angle = chest_rot_before.angle_between(mat4_rotation(bones.get_global_transform(3)));
        assert!(total_angle > 3.0_f32.to_radians(), "upper torso should tilt noticeably, got {} deg", total_angle.to_degrees());
        assert!(total_angle <= TORSO_MAX_ANGLE + 1e-3, "upper torso exceeded 10 deg: {} deg", total_angle.to_degrees());
    }

    #[test]
    fn limb_holds_then_returns_smoothly_without_dead_zone() {
        let mut bones = build_humanoid();
        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();

        let rest_wrist = bones.get_global_transform(9).w_axis.truncate();
        // Pull way past reach (18 PMX units) to verify effective reach clamping eliminates dead zone.
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 9, Vec3::new(0.0, 18.0, 0.0), rest_wrist, Vec3::ZERO, 5.5);
        for _ in 0..25 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.02);
        }
        let raised = bones.get_global_transform(9).w_axis.truncate();
        assert!(raised.y > rest_wrist.y + 3.0, "arm should lift strongly");

        // Release: should remain held near raised height during the 1.2s hold window.
        grab.clear_grab(0, true, &bones, None);
        for _ in 0..20 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.03);
        }
        let held = bones.get_global_transform(9).w_axis.truncate();
        assert!((held.y - raised.y).abs() < 0.35, "limb should hold during hold window: raised={}, held={}", raised.y, held.y);

        // Advance past hold (1.2s) into return; should begin returning immediately without a dead zone.
        for _ in 0..45 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.03);
        }
        let mid_return = bones.get_global_transform(9).w_axis.truncate();
        assert!(mid_return.y < held.y - 0.5, "limb should smoothly return after hold");

        // After ~4s total, should fully settle back to rest pose.
        for _ in 0..160 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.03);
        }
        assert!(grab.limbs[LimbKind::LeftArm as usize].is_none());
        assert!(bones.get_global_transform(9).w_axis.truncate().abs_diff_eq(rest_wrist, 1e-4));
    }

    #[test]
    fn leg_ik_bends_knee_forward_plus_z_and_syncs_d_bones_without_double_ik_rotation() {
        let mut bones = build_humanoid();
        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();

        // Simulate an active Foot IK rotation already on 左足 (10) and 左ひざ (11).
        let ik_q = Quat::from_rotation_x(-0.25);
        bones.get_bone_mut(10).unwrap().flags |= BoneFlags::IK_ENABLED;
        bones.get_bone_mut(10).unwrap().ik_rotate = ik_q;
        bones.get_bone_mut(11).unwrap().flags |= BoneFlags::IK_ENABLED;
        bones.get_bone_mut(11).unwrap().ik_rotate = ik_q.conjugate();
        bones.update_transforms(false);

        // Pick 左ひざD (14): must still classify as LeftLeg via driven_by!
        let ankle_before = bones.get_global_transform(12).w_axis.truncate();
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 14, Vec3::new(0.0, 3.0, 2.0), ankle_before, Vec3::ZERO, 5.5);
        for _ in 0..30 {
            bones.begin_update();
            bones.get_bone_mut(10).unwrap().flags |= BoneFlags::IK_ENABLED;
            bones.get_bone_mut(10).unwrap().ik_rotate = ik_q;
            bones.get_bone_mut(11).unwrap().flags |= BoneFlags::IK_ENABLED;
            bones.get_bone_mut(11).unwrap().ik_rotate = ik_q.conjugate();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.02);
        }

        let hip = bones.get_global_transform(10).w_axis.truncate();
        let knee = bones.get_global_transform(11).w_axis.truncate();
        let ankle = bones.get_global_transform(12).w_axis.truncate();
        let mid_line_z = (hip.z + ankle.z) * 0.5;
        assert!(knee.z > mid_line_z, "knee must bend toward +Z (forward), knee.z={}, mid={}", knee.z, mid_line_z);

        // 左足D (13) and 左ひざD (14) must match 左足 (10) and 左ひざ (11) without double IK rotation.
        let leg_rot = mat4_rotation(bones.get_global_transform(10));
        let leg_d_rot = mat4_rotation(bones.get_global_transform(13));
        assert!(leg_rot.angle_between(leg_d_rot) < 1e-3, "左足D rotation diverged from 左足: {}", leg_rot.angle_between(leg_d_rot));
        let knee_rot = mat4_rotation(bones.get_global_transform(11));
        let knee_d_rot = mat4_rotation(bones.get_global_transform(14));
        assert!(knee_rot.angle_between(knee_d_rot) < 1e-3, "左ひざD rotation diverged from 左ひざ: {}", knee_rot.angle_between(knee_d_rot));
    }

    #[test]
    fn cancelling_right_arm_does_not_wipe_holding_left_arm() {
        let mut bones = build_humanoid();
        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();

        let left_wrist = bones.get_global_transform(9).w_axis.truncate();
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 9, Vec3::new(0.0, 4.0, 0.0), left_wrist, Vec3::ZERO, 5.5);
        for _ in 0..10 {
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.02);
        }
        grab.clear_grab(0, true, &bones, None);
        assert!(matches!(grab.limbs[LimbKind::LeftArm as usize].as_ref().unwrap().phase, LimbPhase::Holding { .. }));

        // Grab right arm then cancel (e.g. server BodyMorphProfiles takes over right arm).
        let right_wrist = bones.get_global_transform(17).w_axis.truncate();
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 17, Vec3::new(0.0, 4.0, 0.0), right_wrist, Vec3::ZERO, 5.5);
        grab.clear_grab(0, false, &bones, None);

        assert!(grab.limbs[LimbKind::RightArm as usize].is_none());
        assert!(grab.limbs[LimbKind::LeftArm as usize].is_some(), "holding left arm must survive right arm cancel");
    }

    #[test]
    fn fast_entity_movement_accelerates_limb_return() {
        let mut bones = build_humanoid();
        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();

        let rest_wrist = bones.get_global_transform(9).w_axis.truncate();
        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 9, Vec3::new(0.0, 5.0, 0.0), rest_wrist, Vec3::ZERO, 5.5);
        for _ in 0..20 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.02);
        }
        grab.clear_grab(0, true, &bones, None);
        assert!(matches!(grab.limbs[LimbKind::LeftArm as usize].as_ref().unwrap().phase, LimbPhase::Holding { .. }));

        // Move horizontally at ~2.0 m/s in scaled model_transform units (0.09 * 2.0 * 0.03 = 0.0054):
        // Holding must immediately yield to Returning.
        let moved_transform = Mat4::from_translation(Vec3::new(2.0 * MODEL_TRANSFORM_WORLD_SCALE * 0.03, 0.0, 0.0));
        bones.begin_update();
        bones.update_transforms(false);
        grab.step_and_apply_kinematics(&mut bones, moved_transform, Quat::IDENTITY, 0.03);
        assert!(matches!(grab.limbs[LimbKind::LeftArm as usize].as_ref().unwrap().phase, LimbPhase::Returning));
    }

    #[test]
    fn arm_with_counter_rotating_shoulder_c_grant_still_hits_wrist_target() {
        let mut bones = BoneManager::new();
        bones.add_bone(make_bone("センター", -1, Vec3::new(0.0, 9.0, 0.0)));
        bones.add_bone(make_bone("上半身2", 0, Vec3::new(0.0, 12.0, 0.0)));
        bones.add_bone(make_bone("左肩", 1, Vec3::new(0.8, 13.5, 0.0)));
        // Semi-standard PMX counter-rotating shoulder cancel bone: 左肩 -> 左肩C (rate -1.0) -> 左腕
        let mut shoulder_c = make_bone("左肩C", 2, Vec3::new(1.5, 13.5, 0.0));
        shoulder_c.flags |= BoneFlags::APPEND_ROTATE;
        shoulder_c.append_config = Some(AppendConfig { parent: 2, rate: -1.0 });
        bones.add_bone(shoulder_c);
        bones.add_bone(make_bone("左腕", 3, Vec3::new(1.5, 13.5, 0.0)));
        bones.add_bone(make_bone("左ひじ", 4, Vec3::new(4.0, 13.5, 0.0)));
        bones.add_bone(make_bone("左手首", 5, Vec3::new(6.5, 13.5, 0.0)));
        bones.build_hierarchy();
        bones.update_transforms(false);

        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();
        let rest_wrist = bones.get_global_transform(6).w_axis.truncate();
        let delta = Vec3::new(-1.0, 2.5, 1.0);
        let expected_wrist = rest_wrist + delta;

        grab.set_grab(0, &bones, &rig, None, None, Quat::IDENTITY, 6, delta, rest_wrist, Vec3::ZERO, 5.5);
        for _ in 0..40 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.02);
        }
        let solved_wrist = bones.get_global_transform(6).w_axis.truncate();
        assert!(
            solved_wrist.distance(expected_wrist) < 0.05,
            "左肩C refresh must not pull solved wrist off target: solved={:?}, expected={:?}",
            solved_wrist,
            expected_wrist
        );
    }

    #[test]
    fn high_damping_skirt_pulls_strongly_holds_while_stationary_and_releases_when_walking() {
        use mmd::pmx::joint::{Joint, JointType};
        use mmd::pmx::rigid_body::{RigidBody, RigidBodyMode, RigidBodyShape};
        use std::collections::HashSet;

        let mut bones = BoneManager::new();
        bones.add_bone(make_bone("下半身", -1, Vec3::new(0.0, 9.0, 0.0)));
        bones.add_bone(make_bone("skirt_0", 0, Vec3::new(0.0, 7.0, 1.0)));
        bones.add_bone(make_bone("skirt_1", 1, Vec3::new(0.0, 5.0, 1.0)));
        bones.build_hierarchy();
        bones.update_transforms(false);

        let anchor_rb = RigidBody {
            local_name: "hips".into(),
            universal_name: String::new(),
            bone_index: 0,
            group: 0,
            un_collision_group_flag: u16::MAX,
            shape: RigidBodyShape::Sphere,
            size: [0.5; 3],
            position: [0.0, 9.0, 0.0],
            rotation: [0.0; 3],
            mass: 0.0,
            move_attenuation: 0.0,
            rotation_attenuation: 0.0,
            repulsion: 0.0,
            friction: 0.0,
            mode: RigidBodyMode::Static,
        };
        let make_skirt_rb = |bone_index, y| RigidBody {
            local_name: format!("skirt_{bone_index}"),
            universal_name: String::new(),
            bone_index,
            group: 1,
            un_collision_group_flag: u16::MAX,
            shape: RigidBodyShape::Sphere,
            size: [0.4; 3],
            position: [0.0, y, -1.0], // PMX left-handed Z = -model.z
            rotation: [0.0; 3],
            mass: 1.0,
            // Extreme damping like real high-detail PMX skirts (1.0 clamped to 0.992)
            move_attenuation: 1.0,
            rotation_attenuation: 0.95,
            repulsion: 0.0,
            friction: 0.0,
            mode: RigidBodyMode::Dynamic,
        };
        let skirt_0 = make_skirt_rb(1, 7.0);
        let skirt_1 = make_skirt_rb(2, 5.0);
        let make_joint = |a, b, y| Joint {
            local_name: format!("j_{a}_{b}"),
            universal_name: String::new(),
            type_: JointType::Spring6DOF,
            rigid_body_a_index: a,
            rigid_body_b_index: b,
            position: [0.0, y, -1.0],
            rotation: [0.0; 3],
            position_min: [0.0; 3],
            position_max: [0.0; 3],
            rotation_min: [-1.2; 3],
            rotation_max: [1.2; 3],
            position_spring: [0.0; 3],
            rotation_spring: [2.0; 3],
        };
        let j0 = make_joint(0, 1, 8.0);
        let j1 = make_joint(1, 2, 6.0);

        let pose: Vec<_> = (0..bones.bone_count()).map(|i| bones.get_global_transform(i)).collect();
        let mut physics = MMDPhysics::new().unwrap();
        let bodies = [anchor_rb, skirt_0, skirt_1];
        let joints = [j0, j1];
        physics.build_physics(&bodies, &joints, &pose);
        let rig = ArrangementRig::build(&bones, &bodies, &joints, &HashSet::new());
        assert!(rig.movable(1) && rig.movable(2));

        let mut grab = BodyGrabState::default();
        let initial_pos = Vec3::new(0.0, 5.0, 1.0);
        grab.set_grab(0, &bones, &rig, Some(&physics), None, Quat::IDENTITY, 2, Vec3::new(0.0, 2.0, 2.5), initial_pos, Vec3::ZERO, 5.5);
        let cloth_grabs = grab.bullet_cloth_grabs(&bones);
        assert!(!cloth_grabs.is_empty(), "movable cloth must route to Bullet ClothGrab");
        assert!(cloth_grabs[0].nodes.len() >= 2, "BFS should drive both skirt_1 and skirt_0");
        physics.set_cloth_grabs(cloth_grabs);

        for _ in 0..25 {
            physics.advance_with_fps_cap(&pose, 1.0 / 60.0, Mat4::IDENTITY, 0.0);
        }
        let pulled = physics.get_dynamic_body_center_model(2).unwrap();
        assert!(pulled.z > initial_pos.z + 0.8, "high-damping skirt must pull strongly (+Z), got {:?}", pulled);

        // Release: stationary multi-part hold must keep the skirt near its sculpted pose!
        grab.clear_grab(0, true, &bones, Some(&physics));
        assert!(grab.bullet_cloth_grabs(&bones).is_empty());
        let holds = grab.bullet_cloth_holds(&bones);
        assert!(!holds.is_empty(), "releasing a dragged skirt must register stationary cloth holds");
        physics.set_cloth_grabs(Vec::new());
        physics.set_cloth_holds(holds);
        for _ in 0..35 {
            physics.advance_with_fps_cap(&pose, 1.0 / 60.0, Mat4::IDENTITY, 0.0);
        }
        let held = physics.get_dynamic_body_center_model(2).unwrap();
        assert!((held.z - pulled.z).abs() < 0.6, "stationary hold should prevent immediate collapse: pulled={:?}, held={:?}", pulled, held);

        // Once the entity starts walking (> 0.6 m/s), holds fade out smoothly over ~1.5s.
        let mut x = 0.0_f32;
        for _ in 0..70 {
            x += 2.0 * MODEL_TRANSFORM_WORLD_SCALE * 0.03;
            grab.step_and_apply_kinematics(&mut bones, Mat4::from_translation(Vec3::new(x, 0.0, 0.0)), Quat::IDENTITY, 0.03);
        }
        assert!(grab.bullet_cloth_holds(&bones).is_empty(), "walking must fade out and clear cloth holds");
    }

    #[test]
    fn concurrent_slots_drive_both_arms_simultaneously_without_overwriting() {
        let mut bones = build_humanoid();
        let rig = ArrangementRig::default();
        let mut grab = BodyGrabState::default();

        let left_wrist = bones.get_global_transform(9).w_axis.truncate();
        let right_wrist = bones.get_global_transform(17).w_axis.truncate();
        grab.set_grab(1, &bones, &rig, None, None, Quat::IDENTITY, 9, Vec3::new(0.0, 4.0, 0.0), left_wrist, Vec3::ZERO, 5.5);
        grab.set_grab(2, &bones, &rig, None, None, Quat::IDENTITY, 17, Vec3::new(0.0, 4.0, 0.0), right_wrist, Vec3::ZERO, 5.5);
        for _ in 0..25 {
            bones.begin_update();
            bones.update_transforms(false);
            grab.step_and_apply_kinematics(&mut bones, Mat4::IDENTITY, Quat::IDENTITY, 0.02);
        }
        assert!(bones.get_global_transform(9).w_axis.y > left_wrist.y + 2.0, "slot 1 should lift left arm");
        assert!(bones.get_global_transform(17).w_axis.y > right_wrist.y + 2.0, "slot 2 should lift right arm concurrently");
    }
}

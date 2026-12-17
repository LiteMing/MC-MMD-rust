//! 轻量级程序化乳摇物理（面向未绑定 PMX 胸部刚体的模型）
//!
//! - 零 Bullet3 刚体开销：每侧仅需 2 个 Vec3 状态，二阶阻尼弹簧振子，固定子步稳定积分
//! - 自动识别未绑定动态刚体的左右胸骨骼链（左胸→左乳 / 右胸→右乳 / Bust_L / Breast_R）
//! - 保护躯干主干骨骼（胸/上半身 或其子孙含 首/頭/肩/腕 一律跳过）
//! - 若模型已在 PMX 中自带胸部动态刚体，则自动跳过该侧避免双重驱动

use std::collections::HashSet;

use glam::{EulerRot, Mat4, Quat, Vec3};

use crate::skeleton::BoneSet;

use super::config::{PhysicsConfig, BREAST_PHYSICS_MODE_MMD_EXTENDED};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Side {
    Left,
    Right,
}

#[derive(Debug, Clone)]
struct BreastChain {
    side: Side,
    root_bone: usize,
    secondary_bone: Option<usize>,
    anchor_bone: usize,
    stiffness_bias: f32,
    disp: Vec3,
    vel: Vec3,
    secondary_disp: Vec3,
    prev_world_pos: Option<Vec3>,
    prev_world_vel: Vec3,
    prev_world_rot: Option<Quat>,
    prev_angular_velocity: Vec3,
}

impl BreastChain {
    fn new(side: Side, root_bone: usize, secondary_bone: Option<usize>, anchor_bone: usize) -> Self {
        Self {
            side,
            root_bone,
            secondary_bone,
            anchor_bone,
            stiffness_bias: if side == Side::Left { 0.985 } else { 1.015 },
            disp: Vec3::ZERO,
            vel: Vec3::ZERO,
            secondary_disp: Vec3::ZERO,
            prev_world_pos: None,
            prev_world_vel: Vec3::ZERO,
            prev_world_rot: None,
            prev_angular_velocity: Vec3::ZERO,
        }
    }

    fn reset(&mut self) {
        self.disp = Vec3::ZERO;
        self.vel = Vec3::ZERO;
        self.secondary_disp = Vec3::ZERO;
        self.prev_world_pos = None;
        self.prev_world_vel = Vec3::ZERO;
        self.prev_world_rot = None;
        self.prev_angular_velocity = Vec3::ZERO;
    }
}

#[derive(Clone, Copy, Debug)]
pub(crate) struct BreastGrab {
    pub bone: usize,
    pub contact_local: Vec3,
    pub target_model: Vec3,
    pub twist_rad: f32,
}

/// 轻量级程序化乳摇控制器
#[derive(Debug, Clone)]
pub struct BreastPhysics {
    chains: Vec<BreastChain>,
    touch_probe: Option<super::touch_probe::TouchProbe>,
    grab: Option<BreastGrab>,
}

fn is_tip_bone_name(name: &str) -> bool {
    let trimmed = name.trim();
    let lower = trimmed.to_ascii_lowercase();
    trimmed.ends_with('先')
        || lower.ends_with("_end")
        || lower.ends_with(".end")
        || lower.ends_with(" end")
        || lower.ends_with("_tip")
        || lower.ends_with(".tip")
        || lower.contains("dummy")
        || lower.contains("null")
}

fn is_spine_or_limb_name(name: &str) -> bool {
    let trimmed = name.trim();
    let lower = trimmed.to_ascii_lowercase();
    trimmed == "首"
        || trimmed == "頭"
        || trimmed.contains("肩")
        || trimmed.contains("腕")
        || trimmed.contains("ひじ")
        || trimmed.contains("手首")
        || lower == "neck"
        || lower == "head"
        || lower.contains("shoulder")
        || lower.contains("upperarm")
        || lower.contains("arm_l")
        || lower.contains("arm_r")
}

/// 判断 PMX 刚体名称是否属于胸部物理刚体，避免把乳摇力矩误施加到头发/衣物等非胸部 mode=2 刚体
pub(crate) fn is_breast_rigid_body_name(name: &str) -> bool {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        return false;
    }
    let lower = trimmed.to_ascii_lowercase();
    if matches!(trimmed, "胸" | "上半身" | "上半身2" | "上半身3")
        || matches!(
            lower.as_str(),
            "chest" | "torso" | "spine" | "upper body" | "upper body 2"
        )
    {
        return false;
    }
    if detect_breast_side(trimmed).is_some() {
        return true;
    }
    const BREAST_JP_TOKENS: &[&str] = &[
        "おっぱい", "オッパイ", "バスト", "ﾊﾞｽﾄ", "乳", "胸物理", "胸揺れ", "胸ゆれ",
        "左胸", "右胸", "胸左", "胸右", "胸_L", "胸_R", "胸.L", "胸.R", "胸L", "胸R",
    ];
    if BREAST_JP_TOKENS.iter().any(|tok| trimmed.contains(tok)) {
        return true;
    }
    lower.contains("breast")
        || lower.contains("bust")
        || lower.contains("oppai")
        || lower.contains("boob")
}

fn detect_breast_side(name: &str) -> Option<Side> {
    let trimmed = name.trim();
    if trimmed.is_empty() || is_tip_bone_name(trimmed) {
        return None;
    }
    if matches!(trimmed, "胸" | "上半身" | "上半身2" | "上半身3") {
        return None;
    }

    const LEFT_JP: &[&str] = &[
        "左胸", "左乳", "左おっぱい", "左オッパイ", "左ﾊﾞｽﾄ", "左バスト",
        "胸左", "乳左", "胸_L", "胸.L", "乳_L", "乳.L",
    ];
    const RIGHT_JP: &[&str] = &[
        "右胸", "右乳", "右おっぱい", "右オッパイ", "右ﾊﾞｽﾄ", "右バスト",
        "胸右", "乳右", "胸_R", "胸.R", "乳_R", "乳.R",
    ];
    for pat in LEFT_JP {
        if trimmed.contains(pat) {
            return Some(Side::Left);
        }
    }
    for pat in RIGHT_JP {
        if trimmed.contains(pat) {
            return Some(Side::Right);
        }
    }

    let lower = trimmed.to_ascii_lowercase();
    let is_breast_kw = lower.contains("breast")
        || lower.contains("bust")
        || lower.contains("oppai")
        || lower.contains("boob");
    if !is_breast_kw {
        return None;
    }
    let is_left = lower.contains("left")
        || lower.ends_with("_l")
        || lower.ends_with(".l")
        || lower.ends_with(" l")
        || lower.starts_with("l_")
        || lower.starts_with("l.")
        || lower.contains("_l_")
        || lower.contains(".l.")
        || trimmed.contains('左');
    let is_right = lower.contains("right")
        || lower.ends_with("_r")
        || lower.ends_with(".r")
        || lower.ends_with(" r")
        || lower.starts_with("r_")
        || lower.starts_with("r.")
        || lower.contains("_r_")
        || lower.contains(".r.")
        || trimmed.contains('右');

    match (is_left, is_right) {
        (true, false) => Some(Side::Left),
        (false, true) => Some(Side::Right),
        _ => None,
    }
}

fn has_spine_or_limb_descendant(bones: &BoneSet, bone_idx: usize) -> bool {
    for desc in bones.collect_descendants(bone_idx) {
        if desc != bone_idx {
            if let Some(name) = bones.bone_name(desc) {
                if is_spine_or_limb_name(name) {
                    return true;
                }
            }
        }
    }
    false
}

#[inline]
fn soft_clamp_asymmetric(value: f32, neg_limit: f32, pos_limit: f32) -> f32 {
    if value >= 0.0 {
        pos_limit * (value / pos_limit).tanh()
    } else {
        -neg_limit * ((-value) / neg_limit).tanh()
    }
}

#[inline]
fn soft_clamp(value: f32, limit: f32) -> f32 {
    limit * (value / limit).tanh()
}

fn disp_to_rotation(disp: Vec3, side: Side, strength: f32, scale: f32) -> Quat {
    let s = strength * scale;
    let raw_pitch = (-disp.y * 0.95 + disp.z * 0.30) * s;
    let raw_yaw = (disp.x * 0.72) * s;
    let side_sign = if side == Side::Left { 1.0 } else { -1.0 };
    let raw_roll = (-disp.x * 0.24 + side_sign * disp.y * 0.14) * s;

    let pitch = soft_clamp_asymmetric(raw_pitch, 14.0_f32.to_radians(), 18.0_f32.to_radians());
    let yaw = soft_clamp(raw_yaw, 12.0_f32.to_radians());
    let roll = soft_clamp(raw_roll, 6.0_f32.to_radians());

    Quat::from_euler(EulerRot::YXZ, yaw, pitch, roll)
}

impl BreastPhysics {
    /// 从骨架自动检测未绑定动态刚体的胸部骨骼链
    pub fn from_skeleton(
        bones: &BoneSet,
        dynamic_physics_bones: &HashSet<usize>,
    ) -> Option<Self> {
        let bone_count = bones.bone_count();
        if bone_count == 0 {
            return None;
        }

        let mut left_candidates: Vec<usize> = Vec::new();
        let mut right_candidates: Vec<usize> = Vec::new();

        for idx in 0..bone_count {
            let Some(name) = bones.bone_name(idx) else { continue };
            let Some(side) = detect_breast_side(name) else { continue };
            if has_spine_or_limb_descendant(bones, idx) {
                continue;
            }
            match side {
                Side::Left => left_candidates.push(idx),
                Side::Right => right_candidates.push(idx),
            }
        }

        let mut chains = Vec::with_capacity(2);
        for (side, candidates) in [(Side::Left, left_candidates), (Side::Right, right_candidates)] {
            if candidates.is_empty() {
                continue;
            }
            let cand_set: HashSet<usize> = candidates.iter().copied().collect();
            let already_rigged = candidates.iter().any(|&idx| {
                dynamic_physics_bones.contains(&idx)
                    || bones.collect_descendants(idx).iter().any(|d| dynamic_physics_bones.contains(d))
            });
            if already_rigged {
                continue;
            }

            let root = candidates
                .iter()
                .copied()
                .find(|&idx| {
                    let p = bones.parent_index(idx);
                    p < 0 || !cand_set.contains(&(p as usize))
                })
                .unwrap_or(candidates[0]);

            let secondary = bones
                .children(root)
                .iter()
                .copied()
                .find(|&child| cand_set.contains(&child))
                .or_else(|| {
                    bones.children(root).iter().copied().find(|&child| {
                        bones.bone_name(child).map_or(false, |n| !is_tip_bone_name(n))
                    })
                });

            let parent_idx = bones.parent_index(root);
            let anchor_bone = if parent_idx >= 0 && (parent_idx as usize) < bone_count {
                parent_idx as usize
            } else {
                root
            };

            chains.push(BreastChain::new(side, root, secondary, anchor_bone));
        }

        if chains.is_empty() {
            None
        } else {
            log::info!(
                "[BreastPhysics] 检测到 {} 条未绑定刚体的胸部骨骼链: {:?}",
                chains.len(),
                chains
                    .iter()
                    .map(|c| (
                        bones.bone_name(c.root_bone).unwrap_or("?"),
                        c.secondary_bone.and_then(|s| bones.bone_name(s))
                    ))
                    .collect::<Vec<_>>()
            );
            Some(Self { chains, touch_probe: None, grab: None })
        }
    }

    pub(crate) fn set_touch_probe(&mut self, probe: Option<super::touch_probe::TouchProbe>) {
        self.touch_probe = probe;
    }

    pub(crate) fn set_grab(&mut self, grab: Option<BreastGrab>) {
        self.grab = grab;
    }

    pub(crate) fn owns_bone(&self, bones: &BoneSet, bone: usize) -> bool {
        self.chains.iter().any(|chain| bones.is_in_chain(bone, chain.root_bone))
    }

    pub fn chain_count(&self) -> usize {
        self.chains.len()
    }

    pub fn reset(&mut self) {
        for chain in &mut self.chains {
            chain.reset();
        }
    }

    pub fn update(
        &mut self,
        bones: &mut BoneSet,
        model_transform: Mat4,
        dt: f32,
        config: &PhysicsConfig,
    ) {
        if !config.enabled
            || !config.breast_physics_enabled
            || config.breast_physics_strength <= 0.001
        {
            self.reset();
            return;
        }
        if !dt.is_finite() || dt < 0.0 || dt > 0.25 {
            self.reset();
            return;
        }

        let strength = config.breast_physics_strength.clamp(0.0, 2.5);
        let stiffness_mult = config.breast_physics_stiffness.clamp(0.3, 2.5);
        let damping_mult = config.breast_physics_damping.clamp(0.3, 2.5);

        for chain in &mut self.chains {
            let touch_drive = self.touch_probe.map_or(Vec3::ZERO, |probe| {
                let owns_contact = probe.bone == chain.root_bone || Some(probe.bone) == chain.secondary_bone;
                let root = bones.get_global_transform(chain.root_bone);
                let point = if owns_contact {
                    bones.get_global_transform(probe.bone).transform_point3(probe.contact)
                } else {
                    root.w_axis.truncate()
                };
                let displacement = if owns_contact {
                    probe.attachment_displacement(point) + probe.contact_displacement(point, probe.radius * 0.35)
                } else {
                    probe.contact_displacement(point, probe.radius * 0.35)
                };
                bones.get_global_transform(chain.anchor_bone).inverse().transform_vector3(displacement)
                    * (50.0 / probe.radius)
            });
            let grab_drive = self.grab.map_or(Vec3::ZERO, |grab| {
                if !bones.is_in_chain(grab.bone, chain.root_bone)
                    || !grab.target_model.is_finite()
                    || !grab.contact_local.is_finite()
                {
                    return Vec3::ZERO;
                }
                let current = bones.get_global_transform(grab.bone).transform_point3(grab.contact_local);
                let displacement = (grab.target_model - current).clamp_length_max(1.8);
                let local = bones
                    .get_global_transform(chain.anchor_bone)
                    .inverse()
                    .transform_vector3(displacement);
                let twist_drive = Vec3::new(grab.twist_rad * 45.0, grab.twist_rad.abs() * 18.0, 0.0);
                (local * 110.0 + twist_drive).clamp_length_max(220.0)
            });
            let anchor_world = model_transform * bones.get_global_transform(chain.anchor_bone);
            let (_, world_rot, world_pos) = anchor_world.to_scale_rotation_translation();
            let root_world_pos =
                (model_transform * bones.get_global_transform(chain.root_bone)).w_axis.truncate();

            if !world_pos.is_finite() || !world_rot.is_finite() || !root_world_pos.is_finite() {
                chain.reset();
                continue;
            }

            if dt > 1e-6 {
                match (chain.prev_world_pos, chain.prev_world_rot) {
                    (Some(prev_pos), Some(prev_rot)) => {
                        let delta_pos = world_pos - prev_pos;
                        if delta_pos.length_squared() > 2.5_f32 * 2.5_f32 {
                            chain.reset();
                            chain.prev_world_pos = Some(world_pos);
                            chain.prev_world_rot = Some(world_rot);
                            continue;
                        }

                        let raw_vel = (delta_pos / dt).clamp_length_max(24.0);
                        let alpha = 1.0 - (-18.0 * dt).exp();
                        let filtered_vel = chain.prev_world_vel.lerp(raw_vel, alpha);
                        let accel_world =
                            ((filtered_vel - chain.prev_world_vel) / dt).clamp_length_max(55.0);
                        chain.prev_world_vel = filtered_vel;

                        let inv_rot = world_rot.conjugate();
                        let mut inertia_local = -(inv_rot * accel_world);

                        let mut dq = prev_rot.conjugate() * world_rot;
                        if dq.w < 0.0 {
                            dq = -dq;
                        }
                        let omega_local = (Vec3::new(dq.x, dq.y, dq.z) * (2.0 / dt))
                            .clamp_length_max(18.0);
                        inertia_local.x -= omega_local.y * 1.85;
                        inertia_local.y += omega_local.x * 1.10;

                        let drive = if config.breast_physics_mode == BREAST_PHYSICS_MODE_MMD_EXTENDED {
                            let angular_accel =
                                ((omega_local - chain.prev_angular_velocity) / dt)
                                    .clamp_length_max(32.0);
                            let root_offset = (inv_rot * (root_world_pos - world_pos))
                                .clamp_length_max(1.75);
                            let rotational_accel = -(angular_accel.cross(root_offset)
                                + omega_local.cross(omega_local.cross(root_offset)))
                                .clamp_length_max(38.0);
                            let extended_inertia = inertia_local + rotational_accel * 1.8;
                            Vec3::new(
                                extended_inertia.x * 0.42,
                                extended_inertia.y * 0.50,
                                extended_inertia.z * 0.42,
                            )
                        } else {
                            // 保留轻量档既有调校，适合日常移动和跳跃。
                            Vec3::new(
                                inertia_local.x * 0.28,
                                inertia_local.y * 0.44,
                                inertia_local.z * 0.22,
                            )
                        };
                        chain.prev_angular_velocity = omega_local;

                        let omega = 15.5 * stiffness_mult * chain.stiffness_bias;
                        let k = omega * omega;
                        let zeta = 0.28 * damping_mult;
                        let c = 2.0 * zeta * omega;

                        let substeps = ((dt * 120.0).ceil() as usize).clamp(1, 16);
                        let h = dt / (substeps as f32);
                        for _ in 0..substeps {
                            let acc = drive + touch_drive + grab_drive - chain.disp * k - chain.vel * c;
                            chain.vel = (chain.vel + acc * h).clamp_length_max(6.0);
                            chain.disp = (chain.disp + chain.vel * h).clamp_length_max(1.2);
                        }

                        let sec_alpha = 1.0 - (-16.0 * dt).exp();
                        chain.secondary_disp = chain.secondary_disp.lerp(chain.disp, sec_alpha);

                        chain.prev_world_pos = Some(world_pos);
                        chain.prev_world_rot = Some(world_rot);
                    }
                    _ => {
                        chain.prev_world_pos = Some(world_pos);
                        chain.prev_world_rot = Some(world_rot);
                        chain.prev_world_vel = Vec3::ZERO;
                        chain.prev_angular_velocity = Vec3::ZERO;
                    }
                }
            }

            if chain.disp.length_squared() > 1e-8 || chain.secondary_disp.length_squared() > 1e-8 {
                let root_rot = disp_to_rotation(chain.disp, chain.side, strength, 1.0);
                bones.apply_post_physics_local_rotation(chain.root_bone, root_rot);

                if let Some(sec_bone) = chain.secondary_bone {
                    let sec_rot = disp_to_rotation(chain.secondary_disp, chain.side, strength, 0.45);
                    bones.apply_post_physics_local_rotation(sec_bone, sec_rot);
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;

    fn make_bone(name: &str, parent: i32, pos: Vec3) -> BoneLink {
        let mut b = BoneLink::new(name.to_string());
        b.parent_index = parent;
        b.initial_position = pos;
        b
    }

    fn build_yuyuko_like_skeleton() -> BoneSet {
        let mut bones = BoneSet::new();
        bones.add_bone(make_bone("上半身2", -1, Vec3::new(0.0, 12.0, 0.0)));
        bones.add_bone(make_bone("胸", 0, Vec3::new(0.0, 13.0, 0.0)));
        bones.add_bone(make_bone("首", 1, Vec3::new(0.0, 14.5, 0.0)));
        bones.add_bone(make_bone("頭", 2, Vec3::new(0.0, 15.5, 0.0)));
        bones.add_bone(make_bone("左胸", 0, Vec3::new(0.6, 13.0, 0.5)));
        bones.add_bone(make_bone("左乳", 4, Vec3::new(0.6, 13.0, 1.0)));
        bones.add_bone(make_bone("左乳先", 5, Vec3::new(0.6, 13.0, 1.4)));
        bones.add_bone(make_bone("右胸", 0, Vec3::new(-0.6, 13.0, 0.5)));
        bones.add_bone(make_bone("右乳", 7, Vec3::new(-0.6, 13.0, 1.0)));
        bones.add_bone(make_bone("右乳先", 8, Vec3::new(-0.6, 13.0, 1.4)));
        bones.build_hierarchy();
        bones.update_transforms(false);
        bones
    }

    #[test]
    fn detects_left_right_chains_and_skips_torso_chest() {
        let bones = build_yuyuko_like_skeleton();
        let bp = BreastPhysics::from_skeleton(&bones, &HashSet::new()).expect("should detect chains");
        assert_eq!(bp.chain_count(), 2);
        assert_eq!(bp.chains[0].root_bone, 4);
        assert_eq!(bp.chains[0].secondary_bone, Some(5));
        assert_eq!(bp.chains[0].anchor_bone, 0);
        assert_eq!(bp.chains[1].root_bone, 7);
        assert_eq!(bp.chains[1].secondary_bone, Some(8));
        assert!(bp.chains.iter().all(|c| c.root_bone != 1));
    }

    #[test]
    fn skips_pmx_rigged_breast_bones() {
        let bones = build_yuyuko_like_skeleton();
        let mut rigged = HashSet::new();
        rigged.insert(4);
        rigged.insert(7);
        assert!(BreastPhysics::from_skeleton(&bones, &rigged).is_none());
    }

    #[test]
    fn landing_impulse_oscillates_bounded_and_converges() {
        let mut bones = build_yuyuko_like_skeleton();
        let mut bp = BreastPhysics::from_skeleton(&bones, &HashSet::new()).unwrap();
        let cfg = PhysicsConfig::default();
        let dt = 1.0 / 60.0;

        let mut y = 3.0_f32;
        for _ in 0..15 {
            y -= 0.14;
            bones.begin_update();
            bones.update_transforms(false);
            bp.update(&mut bones, Mat4::from_translation(Vec3::new(0.0, y, 0.0)), dt, &cfg);
        }

        let mut max_disp = 0.0_f32;
        for _ in 0..180 {
            bones.begin_update();
            bones.update_transforms(false);
            bp.update(&mut bones, Mat4::from_translation(Vec3::new(0.0, y, 0.0)), dt, &cfg);
            let d = bp.chains[0].disp.length();
            assert!(d.is_finite());
            max_disp = max_disp.max(d);
        }
        assert!(max_disp > 0.02, "expected noticeable landing jiggle, got {max_disp}");
        assert!(bp.chains[0].disp.length() < 0.01, "expected damped convergence");
    }

    #[test]
    fn teleport_spike_resets_cleanly_without_nan() {
        let mut bones = build_yuyuko_like_skeleton();
        let mut bp = BreastPhysics::from_skeleton(&bones, &HashSet::new()).unwrap();
        let cfg = PhysicsConfig::default();
        let dt = 1.0 / 60.0;

        bp.update(&mut bones, Mat4::IDENTITY, dt, &cfg);
        bp.update(&mut bones, Mat4::from_translation(Vec3::new(100.0, 50.0, -80.0)), dt, &cfg);
        for c in &bp.chains {
            assert!(c.disp.is_finite() && c.vel.is_finite());
            assert_eq!(c.disp, Vec3::ZERO);
        }
    }

    #[test]
    fn extended_mode_responds_to_mmd_anchor_yaw_on_multiple_axes() {
        let mut bones = build_yuyuko_like_skeleton();
        let mut bp = BreastPhysics::from_skeleton(&bones, &HashSet::new()).unwrap();
        let mut cfg = PhysicsConfig::default();
        cfg.breast_physics_mode = BREAST_PHYSICS_MODE_MMD_EXTENDED;
        let dt = 1.0 / 60.0;

        bp.update(&mut bones, Mat4::IDENTITY, dt, &cfg);
        for frame in 1..=24 {
            let angle = 0.35 * (frame as f32 * std::f32::consts::TAU / 24.0).sin();
            bones.begin_update();
            bones.set_bone_rotation(0, Quat::from_rotation_y(angle));
            bones.update_transforms(false);
            bp.update(&mut bones, Mat4::IDENTITY, dt, &cfg);
        }

        let displacement = bp.chains[0].disp;
        assert!(displacement.x.abs() > 0.001, "expected lateral response, got {displacement:?}");
        assert!(displacement.z.abs() > 0.001, "expected depth response, got {displacement:?}");
    }
}

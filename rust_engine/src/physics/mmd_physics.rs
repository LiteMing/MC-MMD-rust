//! MMD 物理世界管理器
//!
//! 移植自 babylon-mmd，使用 Bullet3 引擎。
//! 实现 commitBodyStates / syncBodies / stepSimulation / syncBones 全套流程。

use std::collections::{HashMap, HashSet};

use glam::{DVec3, Mat4, Quat, Vec3};

use mmd::pmx::joint::Joint as PmxJoint;
use mmd::pmx::rigid_body::{RigidBody as PmxRigidBody, RigidBodyShape};

use super::bullet_ffi::{self, BulletWorld};
use super::config::{get_config, PhysicsConfig};
use super::cloth_terrain::{ClothTerrain, RenderFrame, TERRAIN_FILTER_BIT};
use super::mmd_joint::MmdJointData;
use super::mmd_rigid_body::{MmdRigidBodyData, PhysicsMode};

const GLIDE_GRAVITY_SCALE: f32 = 0.15;
const GLIDE_DRAG_COEFFICIENT: f32 = 12.0;
const MAX_GLIDE_DRAG_ACCELERATION: f32 = 24.0;
const EXTERNAL_FILTER_BIT: i32 = 1 << 17;

struct ExternalCapsule {
    body: bullet_ffi::BulletRigidBody,
    _shape: bullet_ffi::BulletShape,
    radius: f32,
    length: f32,
}

fn median_dynamic_mass(bodies: &[PmxRigidBody]) -> f32 {
    let mut masses: Vec<f32> = bodies.iter()
        .filter(|body| body.mode != mmd::pmx::rigid_body::RigidBodyMode::Static)
        .map(|body| body.mass)
        .filter(|mass| mass.is_finite() && *mass > 0.0)
        .collect();
    if masses.is_empty() { return 1.0; }
    masses.sort_by(f32::total_cmp);
    let middle = masses.len() / 2;
    if masses.len() % 2 == 0 { (masses[middle - 1] + masses[middle]) * 0.5 } else { masses[middle] }
}

fn sanitized_dynamic_mass(mass: f32, median: f32) -> f32 {
    let median = if median.is_finite() && median > 0.0 { median } else { 1.0 };
    let lower = (median * 0.15).max(0.05);
    let upper = (median * 6.0).max(lower);
    if mass.is_finite() && mass > 0.0 { mass.clamp(lower, upper) } else { lower }
}

#[derive(Clone, Copy, Default)]
struct VelocityHistory {
    previous: Vec3,
    reversed: bool,
}

impl VelocityHistory {
    fn damp(&mut self, current: Vec3, micro_speed: f32, settle_speed: f32) -> Vec3 {
        let speed_product = self.previous.length_squared() * current.length_squared();
        let direction = self.previous.dot(current);
        let micro_flip = direction < -0.3 * speed_product.sqrt()
            && self.previous.length_squared() < micro_speed * micro_speed
            && current.length_squared() < micro_speed * micro_speed;
        let damped = if micro_flip && self.reversed {
            let velocity = current * 0.22;
            if velocity.length_squared() < settle_speed * settle_speed { Vec3::ZERO } else { velocity }
        } else if speed_product > 1e-24 && direction < -0.15 * speed_product.sqrt() {
            current * 0.62
        } else {
            current
        };
        self.previous = damped;
        self.reversed = micro_flip;
        damped
    }
}

fn to_bullet_space(vector: Vec3) -> Vec3 {
    Vec3::new(vector.x, vector.y, -vector.z)
}

#[derive(Clone, Copy)]
struct Pose {
    position: Vec3,
    rotation: Quat,
}

impl Pose {
    fn from_matrix(transform: Mat4) -> Self {
        let (_, rotation, position) = transform.to_scale_rotation_translation();
        Self { position, rotation }
    }

    fn interpolate(self, target: Self, fraction: f32) -> Self {
        Self {
            position: self.position.lerp(target.position, fraction),
            rotation: self.rotation.slerp(target.rotation, fraction),
        }
    }

    fn matrix(self) -> Mat4 {
        Mat4::from_rotation_translation(self.rotation, self.position)
    }

    fn is_finite(self) -> bool {
        self.position.is_finite() && self.rotation.to_array().iter().all(|value| value.is_finite())
    }
}

struct KinematicTarget {
    body_index: usize,
    bone_index: usize,
    previous: Pose,
    current: Pose,
}

pub(crate) struct ArrangementCollider {
    body_index: usize,
    pose: Mat4,
    baseline: f32,
}

// Above one turn/second the head carries the excess rotation of its attached
// chains. Bullet still sees ordinary turns and solves the remaining inertia.
const HEAD_TURN_RATE: f32 = std::f32::consts::TAU;

struct HeadAttachments {
    bone: usize,
    previous: Option<Pose>,
    dynamics: Vec<usize>,
    kinematics: Vec<usize>, // indices into kinematic_targets
}

impl Pose {
    fn carried_by(self, delta: Pose) -> Self {
        Self {
            position: delta.rotation * self.position + delta.position,
            rotation: delta.rotation * self.rotation,
        }
    }
}

struct DynamicTarget {
    bone_index: usize,
    // Sampled on the solver's timeline for PhysicsWithBone anchoring.
    pose: Pose,
    step_start: Pose,
    sampled: Pose,
}

struct KinematicCapsuleSpec {
    body_index: usize,
    half_height: f32,
    radius: f32,
    group_bit: u16,
    group_mask: u16,
}

#[derive(Clone, Copy)]
struct CachedCapsule {
    cap_idx: usize,
    body_index: usize,
    p0: Vec3,
    ab: Vec3,
    ab_len_sq: f32,
    inv_ab_len_sq: f32,
    k_rot: Quat,
    radius: f32,
    group_bit: u16,
    group_mask: u16,
}

#[derive(Debug, Clone, Copy, PartialEq)]
struct FixedStepSchedule {
    steps: usize,
    dropped: usize,
    prior_remainder: f64,
    remainder: f64,
}

#[derive(Clone, Copy, Debug)]
pub(crate) struct ClothGrabNode {
    pub bone: usize,
    pub target_model: Vec3,
    pub weight: f32,
}

#[derive(Clone, Debug)]
pub(crate) struct ClothGrab {
    pub bone: usize,
    pub contact_local: Vec3,
    pub target_model: Vec3,
    pub is_breast: bool,
    pub nodes: Vec<ClothGrabNode>,
    /// Pseudovector twist torque in model right-handed coordinates.
    pub twist_torque_model: Vec3,
}

#[derive(Clone, Copy, Debug)]
pub(crate) struct ClothHoldTarget {
    pub bone: usize,
    pub target_model: Vec3,
    pub strength: f32,
}

/// MMD 物理世界管理器（Bullet3 引擎）
///
/// 移植自 babylon-mmd，管理 Bullet3 世界、刚体、关节。
/// 物理在模型局部空间运行，世界重力和惯性按模型姿态变换。
/// 流程：build_physics → 每帧 [sync_bodies → stepSimulation → sync_bones]
pub struct MMDPhysics {
    /// MMD 关节数据列表（Drop 顺序：约束先于刚体先于世界）
    joints: Vec<MmdJointData>,
    /// MMD 刚体数据列表
    pub rigid_bodies: Vec<MmdRigidBodyData>,
    /// Bullet3 物理世界
    world: BulletWorld,
    cloth_terrain: Option<ClothTerrain>,
    external_capsules: HashMap<i64, ExternalCapsule>,
    touch_probe: Option<super::touch_probe::TouchProbe>,
    cloth_grabs: Vec<ClothGrab>,
    cloth_holds: Vec<ClothHoldTarget>,
    touch_bodies: Vec<usize>,
    /// 物理 FPS
    fps: f32,
    /// 当前求解器迭代次数（随运行时物理 FPS 变化同步更新）
    solver_iterations: i32,
    /// 最大子步数
    max_substep_count: i32,

    // --- 预分配缓冲区（避免每帧堆分配） ---
    /// 动态刚体关联的骨骼索引集合（构建时计算一次）
    dynamic_bone_indices: HashSet<usize>,
    ignored_collision_pairs: HashSet<(usize, usize)>,
    /// 动态骨骼变换结果缓冲区（复用内存）
    dynamic_bone_buf: Vec<(usize, Mat4)>,

    kinematic_targets: Vec<KinematicTarget>,
    head_attachments: Option<HeadAttachments>,
    dynamic_targets: Vec<Option<DynamicTarget>>,
    jointed_collision_pairs: HashSet<(usize, usize)>,
    previous_velocities: Vec<[VelocityHistory; 2]>,
    target_step_start: Vec<Pose>,
    target_sampled: Vec<Pose>,
    render_previous_dynamic_pose: Vec<Option<Pose>>,
    render_current_dynamic_pose: Vec<Option<Pose>>,
    arrangement_releases: Vec<(usize, Pose)>,
    previous_model_pose: Option<Pose>,
    simulated_model_pose: Option<Pose>,
    is_gliding: bool,
    last_follow_frame_rate: bool,
    last_step_position: Vec3,
    smoothed_velocity: Vec3,
    step_remainder: f64,
    render_fraction: f32,
    local_gravity: Vec3,
    inertia_multiplier: f32,
    kinematic_capsules: Vec<KinematicCapsuleSpec>,
    capsule_frame_buf: Vec<CachedCapsule>,
    dynamic_rest_outward: Vec<Option<(usize, Vec3, f32)>>,
}

impl MMDPhysics {
    /// 创建新的物理世界（C++ OOM 时返回 None）
    fn solver_iterations_for_fps(fps: f32) -> i32 {
        if fps >= 110.0 {
            14
        } else if fps <= 60.0 {
            18
        } else {
            (18.0 - (fps - 60.0) * 4.0 / 60.0).round() as i32
        }
    }

    pub fn new() -> Option<Self> {
        let config = get_config();
        let initial_fps = if config.physics_fps.is_finite() {
            config.physics_fps.clamp(30.0, 120.0)
        } else {
            60.0
        };
        let solver_iterations = Self::solver_iterations_for_fps(initial_fps);
        let world = BulletWorld::new(0.0, config.gravity_y, 0.0, solver_iterations)?;

        if config.debug_log {
            log::info!(
                "[Bullet3] 物理世界创建: FPS={}, 重力Y={}",
                config.physics_fps,
                config.gravity_y
            );
        }

        Some(Self {
            joints: Vec::new(),
            rigid_bodies: Vec::new(),
            world,
            cloth_terrain: None,
            external_capsules: HashMap::new(),
            touch_probe: None,
            cloth_grabs: Vec::new(),
            cloth_holds: Vec::new(),
            touch_bodies: Vec::new(),
            inertia_multiplier: 1.0,
            fps: initial_fps,
            solver_iterations,
            max_substep_count: config.max_substep_count.max(1),
            dynamic_bone_indices: HashSet::new(),
            ignored_collision_pairs: HashSet::new(),
            dynamic_bone_buf: Vec::new(),
            kinematic_targets: Vec::new(),
            head_attachments: None,
            dynamic_targets: Vec::new(),
            jointed_collision_pairs: HashSet::new(),
            previous_velocities: Vec::new(),
            target_step_start: Vec::new(),
            target_sampled: Vec::new(),
            render_previous_dynamic_pose: Vec::new(),
            render_current_dynamic_pose: Vec::new(),
            arrangement_releases: Vec::new(),
            previous_model_pose: None,
            simulated_model_pose: None,
            is_gliding: false,
            last_follow_frame_rate: config.follow_frame_rate,
            last_step_position: Vec3::ZERO,
            smoothed_velocity: Vec3::ZERO,
            step_remainder: 0.0,
            render_fraction: 1.0,
            local_gravity: Vec3::new(0.0, config.gravity_y, 0.0),
            kinematic_capsules: Vec::new(),
            capsule_frame_buf: Vec::new(),
            dynamic_rest_outward: Vec::new(),
        })
    }

    /// 构建物理系统（移植自 babylon-mmd buildPhysics）
    ///
    /// 一次性创建所有刚体和关节，并添加到 Bullet3 世界。
    /// 先将对象存入 Vec（所有权转移），再添加到世界，保证 panic 安全。
    pub fn build_physics(
        &mut self,
        pmx_rigid_bodies: &[PmxRigidBody],
        pmx_joints: &[PmxJoint],
        bone_transforms: &[Mat4],
    ) {
        let config = get_config();

        let reference_mass = median_dynamic_mass(pmx_rigid_bodies);
        self.jointed_collision_pairs = if config.joints_enabled {
            pmx_joints.iter().filter_map(|joint| {
                let a = usize::try_from(joint.rigid_body_a_index).ok()?;
                let b = usize::try_from(joint.rigid_body_b_index).ok()?;
                (a < pmx_rigid_bodies.len() && b < pmx_rigid_bodies.len() && a != b)
                    .then_some((a.min(b), a.max(b)))
            }).collect()
        } else {
            HashSet::new()
        };

        self.rigid_bodies.reserve(pmx_rigid_bodies.len());

        // 第一步：创建所有刚体并存入 Vec（还未加入世界）
        for pmx_rb in pmx_rigid_bodies {
            let bone_transform =
                if pmx_rb.bone_index >= 0 && (pmx_rb.bone_index as usize) < bone_transforms.len() {
                    Some(bone_transforms[pmx_rb.bone_index as usize])
                } else {
                    None
                };

            let mut rb_data = MmdRigidBodyData::from_pmx(pmx_rb, bone_transform);
            let runtime_mass = if rb_data.physics_mode == PhysicsMode::FollowBone {
                pmx_rb.mass
            } else {
                sanitized_dynamic_mass(pmx_rb.mass, reference_mass)
            };
            rb_data.mass = runtime_mass;
            let shape = MmdRigidBodyData::create_shape(pmx_rb);
            let body = shape
                .as_ref()
                .and_then(|shape| rb_data.create_rigid_body(pmx_rb, shape, runtime_mass));

            if shape.is_none() || body.is_none() {
                log::warn!("[Bullet3] 刚体 '{}' 创建失败，跳过", rb_data.name);
            }

            // 先转移所有权到 rb_data，再 push 到 Vec
            rb_data.bullet_body = body;
            rb_data.bullet_shape = shape;
            self.rigid_bodies.push(rb_data);
        }

        // 第二步：统一将已存储的刚体添加到世界
        // 此时所有权已在 self.rigid_bodies 中，panic 时 Drop 链会正确清理
        for rb_data in &self.rigid_bodies {
            if let Some(ref body) = rb_data.bullet_body {
                let group = 1i32 << (rb_data.group.min(15) as i32);
                let external_groups = if rb_data.physics_mode != PhysicsMode::FollowBone && rb_data.mass > 0.0 {
                    TERRAIN_FILTER_BIT | EXTERNAL_FILTER_BIT
                } else {
                    0
                };
                let mask = rb_data.group_mask as i32 | external_groups;
                self.world.add_rigid_body(body, group, mask);
            }
        }

        // 第三步：创建关节并存入 Vec
        if config.joints_enabled {
            self.joints.reserve(pmx_joints.len());

            for pmx_joint in pmx_joints {
                let rb_a_idx = pmx_joint.rigid_body_a_index as usize;
                let rb_b_idx = pmx_joint.rigid_body_b_index as usize;

                if rb_a_idx >= self.rigid_bodies.len()
                    || rb_b_idx >= self.rigid_bodies.len()
                    || rb_a_idx == rb_b_idx
                {
                    continue;
                }

                let (rb_a_body, rb_b_body, rb_a_init, rb_b_init) = {
                    let rb_a = &self.rigid_bodies[rb_a_idx];
                    let rb_b = &self.rigid_bodies[rb_b_idx];
                    match (&rb_a.bullet_body, &rb_b.bullet_body) {
                        (Some(a), Some(b)) => {
                            (a, b, rb_a.initial_transform, rb_b.initial_transform)
                        }
                        _ => continue,
                    }
                };

                let touching = self.world.pair_has_penetration(rb_a_body, rb_b_body, -0.01);
                let joint_data = MmdJointData::from_pmx(
                    pmx_joint, rb_a_body, rb_b_body, rb_a_init, rb_b_init, touching,
                );

                // 先存入 Vec，再添加到世界
                self.joints.push(joint_data);
            }

            // 统一添加约束到世界
            for joint_data in &self.joints {
                if let Some(ref constraint) = joint_data.constraint {
                    self.world.add_constraint(constraint, true);
                }
            }
        }

        // 第四步：预计算动态骨骼索引集合（一次性，避免每帧重算）
        self.dynamic_bone_indices = self
            .rigid_bodies
            .iter()
            .filter(|rb| rb.physics_mode != PhysicsMode::FollowBone && rb.bone_index >= 0)
            .map(|rb| rb.bone_index as usize)
            .collect();

        // 预分配动态骨骼缓冲区
        self.dynamic_bone_buf
            .reserve(self.dynamic_bone_indices.len());

        self.kinematic_capsules.clear();
        for (idx, pmx_rb) in pmx_rigid_bodies.iter().enumerate() {
            if self.rigid_bodies[idx].physics_mode != PhysicsMode::FollowBone
                || self.rigid_bodies[idx].bullet_body.is_none()
            {
                continue;
            }
            let (radius, half_height) = match pmx_rb.shape {
                RigidBodyShape::Sphere if pmx_rb.size[0].is_finite() && pmx_rb.size[0] > 0.02 => {
                    (pmx_rb.size[0], 0.0)
                }
                RigidBodyShape::Capsule
                    if pmx_rb.size[0].is_finite()
                        && pmx_rb.size[1].is_finite()
                        && pmx_rb.size[0] > 0.02 =>
                {
                    (pmx_rb.size[0], pmx_rb.size[1].max(0.0) * 0.5)
                }
                _ => continue,
            };
            self.kinematic_capsules.push(KinematicCapsuleSpec {
                body_index: idx,
                half_height,
                radius,
                group_bit: 1u16 << pmx_rb.group.min(15),
                group_mask: pmx_rb.un_collision_group_flag,
            });
        }
        self.dynamic_rest_outward.resize(self.rigid_bodies.len(), None);
        for (dyn_idx, dyn_rb) in self.rigid_bodies.iter().enumerate() {
            if dyn_rb.physics_mode != PhysicsMode::Physics {
                continue;
            }
            let dyn_bit = 1u16 << dyn_rb.group.min(15);
            let dyn_pos = dyn_rb.initial_transform.w_axis.truncate();
            let mut best: Option<(f32, usize, Vec3, f32)> = None;
            for (cap_idx, cap) in self.kinematic_capsules.iter().enumerate() {
                if (dyn_rb.group_mask & cap.group_bit) == 0 || (cap.group_mask & dyn_bit) == 0 {
                    continue;
                }
                let pair = (dyn_idx.min(cap.body_index), dyn_idx.max(cap.body_index));
                if self.jointed_collision_pairs.contains(&pair) {
                    continue;
                }
                let k_tf = self.rigid_bodies[cap.body_index].initial_transform;
                let k_local = k_tf.inverse().transform_point3(dyn_pos);
                let clamped_y = k_local.y.clamp(-cap.half_height, cap.half_height);
                let delta = k_local - Vec3::new(0.0, clamped_y, 0.0);
                let dist = delta.length();
                if dist > 1e-3 && dist < cap.radius * 3.5 {
                    let clearance = (dist - cap.radius).abs();
                    if best.map_or(true, |(best_c, _, _, _)| clearance < best_c) {
                        best = Some((clearance, cap_idx, delta / dist, dist));
                    }
                }
            }
            if let Some((_, cap_idx, local_dir, rest_dist)) = best {
                self.dynamic_rest_outward[dyn_idx] = Some((cap_idx, local_dir, rest_dist));
            }
        }

        self.render_previous_dynamic_pose.resize(self.rigid_bodies.len(), None);
        self.render_current_dynamic_pose.resize(self.rigid_bodies.len(), None);
        self.target_step_start.reserve(self.rigid_bodies.len());
        self.target_sampled.reserve(self.rigid_bodies.len());
        self.kinematic_targets = self.rigid_bodies.iter().enumerate()
            .filter(|(_, body)| body.physics_mode == PhysicsMode::FollowBone && body.bullet_body.is_some())
            .filter_map(|(body_index, body)| {
                let bone_index = usize::try_from(body.bone_index).ok()?;
                let bone = *bone_transforms.get(bone_index)?;
                let pose = Pose::from_matrix(body.compute_body_matrix(super::inv_z(bone)));
                Some(KinematicTarget { body_index, bone_index, previous: pose, current: pose })
            })
            .collect();
        self.dynamic_targets = self.rigid_bodies.iter().map(|body| {
            if body.physics_mode == PhysicsMode::FollowBone || body.bullet_body.is_none() {
                return None;
            }
            let bone_index = usize::try_from(body.bone_index).ok()?;
            let bone = *bone_transforms.get(bone_index)?;
            let pose = Pose::from_matrix(body.compute_body_matrix(super::inv_z(bone)));
            Some(DynamicTarget { bone_index, pose, step_start: pose, sampled: pose })
        }).collect();
        self.previous_velocities = vec![[VelocityHistory::default(); 2]; self.rigid_bodies.len()];

        let kinematic_count = self
            .rigid_bodies
            .iter()
            .filter(|rb| rb.physics_mode == PhysicsMode::FollowBone)
            .count();
        let dynamic_count = self
            .rigid_bodies
            .iter()
            .filter(|rb| rb.physics_mode == PhysicsMode::Physics)
            .count();
        let dynamic_bone_count = self
            .rigid_bodies
            .iter()
            .filter(|rb| rb.physics_mode == PhysicsMode::PhysicsWithBone)
            .count();

        log::info!(
            "Bullet3 物理构建完成: {} 刚体 ({}跟骨 + {}物理 + {}物理跟骨), {} 关节",
            self.rigid_bodies.len(),
            kinematic_count,
            dynamic_count,
            dynamic_bone_count,
            self.joints.len()
        );
    }

    /// Latch a discontinuity. The next evaluated animation pose supplies the reset transforms.
    pub fn request_reset(&mut self) {
        self.previous_model_pose = None;
    }

    pub(crate) fn bind_head_attachments(&mut self, head: usize, head_bones: &HashSet<usize>) {
        // Walk actual PMX constraints. A chain also pinned to the torso must stay
        // in the model frame, even when some of its bones descend from the head.
        let belongs_to_head = |i: usize| {
            usize::try_from(self.rigid_bodies[i].bone_index).is_ok_and(|b| head_bones.contains(&b))
        };
        let mut neighbors = vec![Vec::new(); self.rigid_bodies.len()];
        for joint in self.joints.iter().filter(|j| j.constraint.is_some()) {
            let (a, b) = (joint.rigid_body_a_index as usize, joint.rigid_body_b_index as usize);
            neighbors[a].push(b);
            neighbors[b].push(a);
        }
        let mut visited = vec![false; neighbors.len()];
        let mut dynamics = Vec::new();
        let mut anchors = HashSet::new();
        for start in 0..neighbors.len() {
            if visited[start] || self.rigid_bodies[start].physics_mode == PhysicsMode::FollowBone {
                continue;
            }
            visited[start] = true;
            let mut component = vec![start];
            let mut outside_pin = false;
            let mut has_head_pin = false;
            let mut cursor = 0;
            while cursor < component.len() {
                let i = component[cursor];
                cursor += 1;
                let mode = self.rigid_bodies[i].physics_mode;
                if mode != PhysicsMode::Physics {
                    has_head_pin |= belongs_to_head(i);
                    outside_pin |= !belongs_to_head(i);
                }
                for &j in &neighbors[i] {
                    if self.rigid_bodies[j].physics_mode == PhysicsMode::FollowBone {
                        // A static/static joint applies no impulses. A shared
                        // moving pin, however, must use one clock for both chains.
                        if mode == PhysicsMode::FollowBone { continue; }
                        if !belongs_to_head(j) {
                            outside_pin = true;
                            continue;
                        }
                    }
                    if !visited[j] {
                        visited[j] = true;
                        component.push(j);
                    }
                }
            }
            if has_head_pin && !outside_pin {
                for i in component {
                    if self.rigid_bodies[i].physics_mode == PhysicsMode::FollowBone {
                        anchors.insert(i);
                    } else {
                        dynamics.push(i);
                    }
                }
            }
        }
        let kinematics = self.kinematic_targets.iter().enumerate()
            .filter_map(|(i, target)| anchors.contains(&target.body_index).then_some(i))
            .collect();
        self.head_attachments = (!dynamics.is_empty()).then_some(HeadAttachments {
            bone: head, previous: None, dynamics, kinematics,
        });
    }

    fn carry_fast_head_turn(&mut self, bones: &[Mat4], elapsed: f32) {
        let Some(head) = &mut self.head_attachments else { return };
        let current = Pose::from_matrix(super::inv_z(bones[head.bone]));
        let previous = head.previous.replace(current);
        let Some(previous) = previous.filter(|p| p.is_finite() && current.is_finite()) else { return };
        let turn = (current.rotation * previous.rotation.conjugate()).normalize();
        let turn = if turn.w < 0.0 { -turn } else { turn };
        let angle = turn.angle_between(Quat::IDENTITY);
        let budget = HEAD_TURN_RATE * elapsed;
        if angle <= budget || angle <= 1e-5 { return; }
        let rotation = Quat::IDENTITY.slerp(turn, 1.0 - budget / angle);
        let delta = Pose { rotation, position: previous.position - rotation * previous.position };
        let matrix = delta.matrix().to_cols_array();

        // Rebase both ends of the render interpolation, including frames with
        // no fixed tick. The next target sample is already in the new frame.
        for &i in &head.dynamics {
            if let Some(body) = &self.rigid_bodies[i].bullet_body {
                body.transport(&matrix);
            }
            for history in &mut self.previous_velocities[i] {
                history.previous = rotation * history.previous;
            }
            for pose in [&mut self.render_previous_dynamic_pose[i], &mut self.render_current_dynamic_pose[i]]
                .into_iter().flatten() {
                *pose = pose.carried_by(delta);
            }
            if let Some(target) = &mut self.dynamic_targets[i] {
                target.pose = target.pose.carried_by(delta);
            }
        }
        for &i in &head.kinematics {
            let target = &mut self.kinematic_targets[i];
            target.previous = target.previous.carried_by(delta);
            target.current = target.current.carried_by(delta);
            self.rigid_bodies[target.body_index].bullet_body.as_ref().unwrap().transport(&matrix);
        }
    }

    pub(crate) fn apply_sidecar(&mut self, pairs: &[[usize; 2]], damping: f32, inertia: f32,
                                 original: &[PmxRigidBody]) {
        self.apply_contact_exclusions(pairs);
        self.inertia_multiplier = inertia;
        for (runtime, source) in self.rigid_bodies.iter().zip(original) {
            if let Some(body) = &runtime.bullet_body {
                let dynamic = runtime.physics_mode != PhysicsMode::FollowBone;
                let linear = (source.move_attenuation * damping).clamp(0.0, 0.992);
                let angular = (source.rotation_attenuation * damping).clamp(0.0, 0.992);
                body.set_damping(if dynamic { linear.max(0.01) } else { linear },
                                 if dynamic { angular.max(0.04) } else { angular });
            }
        }
    }

    pub fn set_gliding(&mut self, is_gliding: bool) {
        self.is_gliding = is_gliding;
    }

    pub(crate) fn set_external_capsule(&mut self, owner: i64, a: Vec3, b: Vec3, radius: f32) {
        let a = to_bullet_space(a);
        let b = to_bullet_space(b);
        let length = a.distance(b);
        let valid = a.is_finite() && b.is_finite() && length.is_finite() && radius.is_finite() && radius > 0.0;
        if valid {
            let rotation = if length > 1e-5 {
                Quat::from_rotation_arc(Vec3::Y, (b - a) / length)
            } else {
                Quat::IDENTITY
            };
            let transform = Mat4::from_rotation_translation(rotation, (a + b) * 0.5);
            if let Some(slot) = self.external_capsules.get(&owner) {
                if (radius - slot.radius).abs() <= radius * 1e-4
                    && (length - slot.length).abs() <= length.max(radius) * 1e-4 {
                    slot.body.set_kinematic_transform(transform);
                    return;
                }
            }
            self.remove_external_capsule(owner);
            let shape = if length > 1e-5 { bullet_ffi::BulletShape::capsule(radius, length) }
                else { bullet_ffi::BulletShape::sphere(radius) };
            let Some(shape) = shape else { return };
            let info = bullet_ffi::RigidBodyInfo {
                mass: 0.0, linear_damping: 0.0, angular_damping: 0.0, friction: 0.35,
                restitution: 0.0, additional_damping: false, is_kinematic: true,
                disable_deactivation: true, no_contact_response: false, initial_transform: transform,
            };
            let Some(body) = bullet_ffi::BulletRigidBody::new(&info, &shape) else { return };
            self.world.add_rigid_body(&body, EXTERNAL_FILTER_BIT, 0xffff);
            self.external_capsules.insert(owner, ExternalCapsule { body, _shape: shape, radius, length });
        } else {
            self.remove_external_capsule(owner);
        }
    }

    fn remove_external_capsule(&mut self, owner: i64) {
        if let Some(slot) = self.external_capsules.remove(&owner) {
            self.world.remove_rigid_body(&slot.body);
        }
    }

    pub(crate) fn set_cloth_terrain(&mut self, frame: RenderFrame, anchor: DVec3, boxes: Option<&[f32]>) {
        let terrain = self.cloth_terrain.get_or_insert_with(ClothTerrain::new);
        terrain.set_frame(frame);
        if let Some(boxes) = boxes {
            terrain.replace_boxes(&self.world, anchor, boxes);
        }
    }

    pub(crate) fn clear_cloth_terrain(&mut self) {
        if let Some(terrain) = &mut self.cloth_terrain {
            terrain.clear(&self.world);
        }
    }

    pub(crate) fn gpu_terrain_box_count(&self) -> usize {
        self.cloth_terrain
            .as_ref()
            .map_or(0, ClothTerrain::gpu_box_count)
    }

    pub(crate) fn pack_gpu_terrain_boxes(&self, out: &mut Vec<f32>, max_boxes: usize) -> usize {
        self.cloth_terrain
            .as_ref()
            .map_or(0, |t| t.pack_gpu_boxes(out, max_boxes))
    }

    pub fn advance(
        &mut self,
        bone_transforms: &[Mat4],
        elapsed: f32,
        model_transform: Mat4,
    ) {
        self.advance_with_fps_cap(bone_transforms, elapsed, model_transform, 0.0);
    }

    pub fn advance_with_fps_cap(
        &mut self,
        bone_transforms: &[Mat4],
        elapsed: f32,
        model_transform: Mat4,
        fps_cap: f32,
    ) {
        let mut config = get_config();
        if fps_cap.is_finite() && fps_cap > 0.0 {
            config.physics_fps = config.physics_fps.min(fps_cap.max(30.0));
        }
        self.advance_with_config(bone_transforms, elapsed, model_transform, config);
    }

    fn advance_with_config(
        &mut self,
        bone_transforms: &[Mat4],
        elapsed: f32,
        model_transform: Mat4,
        config: PhysicsConfig,
    ) {
        let configured_fps = if config.physics_fps.is_finite() {
            config.physics_fps.clamp(30.0, 120.0)
        } else {
            60.0
        };
        if self.fps != configured_fps {
            self.fps = configured_fps;
            self.step_remainder = 0.0;
            self.render_fraction = 1.0;
            let iterations = Self::solver_iterations_for_fps(configured_fps);
            if iterations != self.solver_iterations {
                self.world.set_solver_iterations(iterations);
                self.solver_iterations = iterations;
            }
        }
        self.max_substep_count = config.max_substep_count.clamp(1, 10);

        let current_model = Pose::from_matrix(model_transform);
        if self.last_follow_frame_rate != config.follow_frame_rate {
            if let Some(head) = &mut self.head_attachments { head.previous = None; }
            self.last_follow_frame_rate = config.follow_frame_rate;
            self.step_remainder = 0.0;
            self.render_fraction = 1.0;
            self.simulated_model_pose = Some(current_model);
            for target in &mut self.kinematic_targets {
                let bone = super::inv_z(bone_transforms[target.bone_index]);
                let rb = &self.rigid_bodies[target.body_index];
                let current = Pose::from_matrix(rb.compute_body_matrix(bone));
                target.previous = current;
                target.current = current;
                rb.bullet_body.as_ref().unwrap().reset_transform(current.matrix());
            }
            self.reset_dynamic_targets(bone_transforms);
            for (rb, target) in self.rigid_bodies.iter().zip(&self.dynamic_targets) {
                if let Some(target) = target.as_ref().filter(|_| rb.physics_mode == PhysicsMode::PhysicsWithBone) {
                    self.world.anchor_rigid_body_position(rb.bullet_body.as_ref().unwrap(), target.pose.position);
                }
            }
            self.world.reset_contacts();
            self.last_step_position = current_model.position;
            self.smoothed_velocity = Vec3::ZERO;
        }

        let previous_render_model = self.previous_model_pose.replace(current_model);
        let Some(previous_render_model) = previous_render_model.filter(|previous| {
            elapsed.is_finite()
                && elapsed < 0.25
                && previous.position.distance_squared(current_model.position) < 2.25_f32.powi(2)
        }) else {
            self.initialize(bone_transforms);
            if let Some(head) = &mut self.head_attachments {
                head.previous = Some(Pose::from_matrix(super::inv_z(bone_transforms[head.bone])));
            }
            if let Some(terrain) = &mut self.cloth_terrain { terrain.reset(&self.world); }
            self.world.reset_contacts();
            self.cloth_holds.clear();
            self.render_previous_dynamic_pose.fill(None);
            self.render_current_dynamic_pose.fill(None);
            self.capture_dynamic_poses();
            self.last_step_position = current_model.position;
            self.smoothed_velocity = Vec3::ZERO;
            self.step_remainder = 0.0;
            self.render_fraction = 1.0;
            self.simulated_model_pose = Some(current_model);
            for target in &mut self.kinematic_targets {
                let bone = super::inv_z(bone_transforms[target.bone_index]);
                let rb = &self.rigid_bodies[target.body_index];
                let current = Pose::from_matrix(rb.compute_body_matrix(bone));
                target.previous = current;
                target.current = current;
            }
            self.reset_dynamic_targets(bone_transforms);
            self.update_gravity(current_model.rotation, config.gravity_y);
            self.apply_arrangement_releases();
            return;
        };
        self.apply_arrangement_releases();
        if !elapsed.is_finite() || elapsed <= 0.0 {
            return;
        }
        self.carry_fast_head_turn(bone_transforms, elapsed);

        if config.follow_frame_rate {
            self.render_previous_dynamic_pose.clone_from(&self.render_current_dynamic_pose);
            let step = elapsed.min(0.25);
            for target in &mut self.kinematic_targets {
                let bone = super::inv_z(bone_transforms[target.bone_index]);
                let rb = &self.rigid_bodies[target.body_index];
                let pose = Pose::from_matrix(rb.compute_body_matrix(bone));
                target.previous = target.current;
                target.current = pose;
                let collider = rb.bullet_body.as_ref().unwrap();
                if step < 0.25 {
                    collider.set_kinematic_transform(pose.matrix());
                } else {
                    collider.reset_transform(pose.matrix());
                }
            }
            self.sample_dynamic_targets(bone_transforms);
            self.set_dynamic_targets(1.0);
            let previous_model = self.simulated_model_pose.unwrap_or(previous_render_model);
            self.last_step_position = previous_model.position;
            self.smoothed_velocity = Vec3::ZERO;
            if let Some(terrain) = &mut self.cloth_terrain { terrain.reset(&self.world); }
            self.step_physics(current_model, step, &config, true);
            self.simulated_model_pose = Some(current_model);
            self.step_remainder = 0.0;
            self.render_fraction = 1.0;
            return;
        }

        let simulation_start_model = self.simulated_model_pose.unwrap_or(previous_render_model);
        let interval = 1.0 / f64::from(self.fps);
        let schedule = self.schedule_fixed_steps(f64::from(elapsed), interval);
        self.step_remainder = schedule.remainder;
        self.render_fraction = (schedule.remainder / interval).clamp(0.0, 1.0) as f32;

        self.target_step_start.clear();
        self.target_sampled.clear();
        for target in &mut self.kinematic_targets {
            let bone = super::inv_z(bone_transforms[target.bone_index]);
            let rb = &self.rigid_bodies[target.body_index];
            let sampled = Pose::from_matrix(rb.compute_body_matrix(bone));
            self.target_step_start.push(target.previous);
            self.target_sampled.push(sampled);
            target.current = sampled;
        }

        self.sample_dynamic_targets(bone_transforms);

        if schedule.steps == 0 {
            return;
        }

        let total_time = schedule.prior_remainder + f64::from(elapsed);
        let discarded_time = schedule.dropped as f64 * interval;
        let retained_time = (total_time - discarded_time).max(f64::EPSILON);
        let rebase_fraction = (discarded_time / total_time).clamp(0.0, 1.0) as f32;
        let fixed_start_model = if schedule.dropped > 0 {
            simulation_start_model.interpolate(current_model, rebase_fraction)
        } else {
            simulation_start_model
        };

        if schedule.dropped > 0 {
            for (index, target) in self.kinematic_targets.iter_mut().enumerate() {
                let rebased = self.target_step_start[index]
                    .interpolate(self.target_sampled[index], rebase_fraction);
                target.previous = rebased;
                self.target_step_start[index] = rebased;
                self.rigid_bodies[target.body_index].bullet_body.as_ref().unwrap()
                    .reset_transform(rebased.matrix());
            }
            for target in self.dynamic_targets.iter_mut().flatten() {
                target.pose = target.step_start.interpolate(target.sampled, rebase_fraction);
                target.step_start = target.pose;
            }
            self.world.reset_contacts();
            self.last_step_position = fixed_start_model.position;
            self.smoothed_velocity = Vec3::ZERO;
        }

        let terrain_frames = self.cloth_terrain.as_ref().and_then(ClothTerrain::start_frame);
        for step_index in 0..schedule.steps {
            let tick_time = (schedule.dropped + step_index + 1) as f64 * interval;
            let fraction = ((tick_time - discarded_time) / retained_time).clamp(0.0, 1.0) as f32;
            let model_pose = fixed_start_model.interpolate(current_model, fraction);
            for (index, target) in self.kinematic_targets.iter_mut().enumerate() {
                let target_pose = self.target_step_start[index].interpolate(self.target_sampled[index], fraction);
                self.rigid_bodies[target.body_index].bullet_body.as_ref().unwrap()
                    .set_kinematic_transform(target_pose.matrix());
                target.previous = target_pose;
            }
            self.set_dynamic_targets(fraction);
            let capture_poses = step_index + 2 >= schedule.steps;
            if capture_poses {
                self.render_previous_dynamic_pose.clone_from(&self.render_current_dynamic_pose);
            }
            if let (Some(terrain), Some((previous, current))) = (&mut self.cloth_terrain, terrain_frames) {
                let terrain_fraction = rebase_fraction + (1.0 - rebase_fraction) * fraction;
                terrain.sync(&self.world, previous.interpolate(current, terrain_fraction));
            }
            self.step_physics(model_pose, interval as f32, &config, capture_poses);
            self.simulated_model_pose = Some(model_pose);
        }
    }

    fn schedule_fixed_steps(&self, elapsed: f64, interval: f64) -> FixedStepSchedule {
        let prior_remainder = self.step_remainder;
        let total = prior_remainder + elapsed;
        let available = ((total + 1e-9) / interval).floor() as usize;
        let steps = available.min(self.max_substep_count as usize);
        let dropped = available.saturating_sub(steps);
        FixedStepSchedule {
            steps,
            dropped,
            prior_remainder,
            remainder: (total - available as f64 * interval).max(0.0),
        }
    }

    fn step_physics(
        &mut self,
        pose: Pose,
        step: f32,
        config: &PhysicsConfig,
        capture_all_poses: bool,
    ) {
        let gravity_scale = if self.is_gliding { GLIDE_GRAVITY_SCALE } else { 1.0 };
        self.update_gravity(pose.rotation, config.gravity_y * gravity_scale);
        self.apply_inertia(pose, step, config, self.is_gliding);
        self.apply_touch_probe(config.breast_physics_enabled);
        self.apply_cloth_holds(step);
        self.apply_cloth_grab(step, config);
        self.world.step(step, 1, step);
        self.post_step_velocity_control(config);
        if config.anti_clipping_enabled {
            self.apply_anti_inversion();
        }
        if capture_all_poses {
            self.capture_dynamic_poses();
        } else {
            self.anchor_physics_with_bone_poses();
        }
    }

    pub(crate) fn set_touch_probe(&mut self, probe: Option<super::touch_probe::TouchProbe>) {
        self.touch_probe = probe;
    }

    pub(crate) fn set_cloth_grabs(&mut self, grabs: Vec<ClothGrab>) {
        self.cloth_grabs = grabs;
    }

    pub(crate) fn set_cloth_holds(&mut self, holds: Vec<ClothHoldTarget>) {
        self.cloth_holds = holds;
    }

    pub(crate) fn get_dynamic_body_center_model(&self, bone: usize) -> Option<Vec3> {
        self.rigid_bodies.iter().find_map(|rb| {
            if rb.bone_index == bone as i32
                && rb.physics_mode == PhysicsMode::Physics
                && !rb.is_breast_body
                && rb.mass > 0.0
            {
                let body = rb.bullet_body.as_ref()?;
                let pos = to_bullet_space(body.get_simulated_transform().w_axis.truncate());
                pos.is_finite().then_some(pos)
            } else {
                None
            }
        })
    }

    pub(crate) fn has_dynamic_body_for_bone(&self, bone: usize) -> bool {
        self.rigid_bodies.iter().any(|rb| {
            rb.bone_index == bone as i32
                && rb.physics_mode != PhysicsMode::FollowBone
                && rb.mass > 0.0
                && rb.bullet_body.is_some()
        })
    }

    pub(crate) fn is_breast_rigid_bone(&self, bone: usize) -> bool {
        self.rigid_bodies.iter().any(|rb| {
            rb.bone_index == bone as i32
                && rb.is_breast_body
                && rb.physics_mode != PhysicsMode::FollowBone
                && rb.mass > 0.0
                && rb.bullet_body.is_some()
        })
    }

    pub(crate) fn bind_touch_bodies(&mut self, bones: &crate::skeleton::BoneSet) {
        fn is_body_bone(name: &str) -> bool {
            let name = name.to_ascii_lowercase();
            matches!(name.as_str(), "root" | "全ての親" | "センター" | "グルーブ" | "腰" |
                "pelvis" | "hips" | "chest" | "torso" | "head" | "neck" | "首" | "頭")
                || ["上半身", "下半身", "肩", "腕", "手首", "ひじ", "足", "ひざ", "spine", "shoulder",
                    "upperarm", "forearm", "thigh", "calf", "wrist", "ankle"].iter()
                    .any(|term| name.contains(term))
        }

        self.touch_bodies.clear();
        for (index, body) in self.rigid_bodies.iter().enumerate() {
            let bone = body.bone_index as usize;
            if body.physics_mode == PhysicsMode::FollowBone || body.bone_index < 0 || body.mass <= 0.0
                || (body.physics_mode == PhysicsMode::PhysicsWithBone && !body.is_breast_body) {
                continue;
            }
            if bones.bone_name(bone).is_some_and(|name| !is_body_bone(name))
                && bones.collect_descendants(bone).into_iter()
                    .all(|child| bones.bone_name(child).is_none_or(|name| !is_body_bone(name))) {
                self.touch_bodies.push(index);
            }
        }
    }

    fn apply_touch_probe(&self, breast_enabled: bool) {
        let Some(probe) = self.touch_probe else { return };
        let flip = Vec3::new(1.0, 1.0, -1.0);
        for &index in &self.touch_bodies {
            let rb = &self.rigid_bodies[index];
            if rb.is_breast_body && !breast_enabled { continue; }
            let Some(body) = &rb.bullet_body else { continue };
            let matrix = body.get_simulated_transform();
            let origin = matrix.w_axis.truncate();
            let radius = rb.collision_radius.min(probe.radius);
            let pressure = probe.contact_displacement(origin * flip, radius) * flip;
            let attached = rb.bone_index as usize == probe.bone;
            if !attached && pressure == Vec3::ZERO {
                continue;
            }
            let contact = if attached {
                (matrix * rb.body_offset_matrix_inverse).transform_point3(probe.contact * flip)
            } else {
                let direction = -pressure.normalize_or_zero();
                origin + direction * radius
            };
            let lever = contact - origin;
            let velocity = body.get_linear_velocity() + body.get_angular_velocity().cross(lever);
            let displacement = if attached {
                probe.attachment_displacement(contact * flip) * flip + pressure
            } else {
                pressure
            };
            if displacement == Vec3::ZERO {
                continue;
            }
            let force = (displacement * 180.0 - velocity * 13.0).clamp_length_max(probe.radius * 180.0)
                * rb.mass;
            if rb.physics_mode == PhysicsMode::Physics {
                body.apply_central_force(force.x, force.y, force.z);
            }
            let torque = lever.cross(force).clamp_length_max(rb.mass * probe.radius * probe.radius * 120.0);
            body.apply_torque(torque.x, torque.y, torque.z);
        }
    }

    fn apply_cloth_holds(&self, step: f32) {
        if self.cloth_holds.is_empty() {
            return;
        }
        let flip = Vec3::new(1.0, 1.0, -1.0);
        let damping = 16.0_f32.min(0.45 / step.max(1e-4));
        let max_accel = 260.0_f32;
        for hold in &self.cloth_holds {
            if hold.strength <= 1e-4 || !hold.target_model.is_finite() {
                continue;
            }
            if self.cloth_grabs.iter().any(|grab| {
                grab.bone == hold.bone || grab.nodes.iter().any(|n| n.bone == hold.bone)
            }) {
                continue;
            }
            let target_bullet = hold.target_model * flip;
            for rb in &self.rigid_bodies {
                if rb.bone_index != hold.bone as i32
                    || rb.physics_mode != PhysicsMode::Physics
                    || rb.is_breast_body
                    || rb.mass <= 0.0
                {
                    continue;
                }
                let Some(body) = &rb.bullet_body else { continue };
                let origin = body.get_simulated_transform().w_axis.truncate();
                let err = (target_bullet - origin).clamp_length_max(4.5);
                let vel = body.get_linear_velocity();
                let accel = ((err * 165.0 - vel * damping - self.local_gravity) * hold.strength)
                    .clamp_length_max(max_accel);
                let force = accel * rb.mass;
                body.apply_central_force(force.x, force.y, force.z);
            }
        }
    }

    fn apply_cloth_grab(&self, step: f32, config: &PhysicsConfig) {
        if self.cloth_grabs.is_empty() {
            return;
        }
        for grab in &self.cloth_grabs {
            self.apply_single_cloth_grab(grab, step, config);
        }
    }

    fn apply_single_cloth_grab(&self, grab: &ClothGrab, step: f32, config: &PhysicsConfig) {
        if !grab.target_model.is_finite() || !grab.contact_local.is_finite() {
            return;
        }
        let flip = Vec3::new(1.0, 1.0, -1.0);
        // Pseudovector (torque/angular axis) flips sign under reflection (det = -1): (-tx, -ty, tz).
        let twist_bullet = Vec3::new(
            -grab.twist_torque_model.x,
            -grab.twist_torque_model.y,
            grab.twist_torque_model.z,
        );

        if grab.is_breast || grab.nodes.is_empty() {
            let target_bullet = grab.target_model * flip;
            let stiffness = 240.0_f32;
            let damping = 22.0_f32.min(0.55 / step.max(1e-4));
            let max_accel = 320.0_f32;
            for rb in &self.rigid_bodies {
                if rb.bone_index != grab.bone as i32
                    || rb.physics_mode == PhysicsMode::FollowBone
                    || rb.mass <= 0.0
                    || (rb.is_breast_body && !config.breast_physics_enabled)
                {
                    continue;
                }
                let Some(body) = &rb.bullet_body else { continue };
                let matrix = body.get_simulated_transform();
                let origin = matrix.w_axis.truncate();
                let contact = (matrix * rb.body_offset_matrix_inverse)
                    .transform_point3(grab.contact_local * flip);
                let err = (target_bullet - contact).clamp_length_max(6.0);
                let mut lever = contact - origin;
                if rb.physics_mode != PhysicsMode::Physics && lever.length_squared() < 0.04 {
                    let (_, rot, _) = matrix.to_scale_rotation_translation();
                    lever = rot * Vec3::new(0.0, 0.0, -0.45);
                }
                let velocity = body.get_linear_velocity() + body.get_angular_velocity().cross(lever);
                let accel = (err * stiffness - velocity * damping).clamp_length_max(max_accel);
                let force = accel * rb.mass;
                if rb.physics_mode == PhysicsMode::Physics {
                    body.apply_central_force(force.x, force.y, force.z);
                    let torque = (lever.cross(force) * 0.45 + twist_bullet * rb.mass)
                        .clamp_length_max(rb.mass * 240.0);
                    body.apply_torque(torque.x, torque.y, torque.z);
                } else {
                    let torque = (lever.cross(force) * 0.85 + twist_bullet * rb.mass)
                        .clamp_length_max(rb.mass * 180.0);
                    body.apply_torque(torque.x, torque.y, torque.z);
                }
            }
            return;
        }

        // Broad multi-ring cloth sculpt: PD velocity steering + bounded position assist bypasses
        // high PMX damping and unsticks clipped skirts while Bullet resolves 6DOF joints & capsules.
        let max_speed = (0.65 / step.max(1e-4)).min(config.max_linear_velocity * 2.5).max(24.0);
        for node in &grab.nodes {
            if node.weight <= 1e-4 || !node.target_model.is_finite() {
                continue;
            }
            let target_bullet = node.target_model * flip;
            for rb in &self.rigid_bodies {
                if rb.bone_index != node.bone as i32
                    || rb.physics_mode != PhysicsMode::Physics
                    || rb.is_breast_body
                    || rb.mass <= 0.0
                {
                    continue;
                }
                let Some(body) = &rb.bullet_body else { continue };
                let origin = body.get_simulated_transform().w_axis.truncate();
                let err = (target_bullet - origin).clamp_length_max(12.0);
                // Soft position assist on core sculpted nodes pulls deeply clipped skirts free smoothly.
                if node.weight >= 0.35 && err.length_squared() > 1e-4 {
                    let pos_step = (err * (0.30 * node.weight)).clamp_length_max(0.35);
                    self.world.anchor_rigid_body_position(body, origin + pos_step);
                }
                let cur_vel = body.get_linear_velocity();
                let desired_vel = (err * (28.0 * node.weight)).clamp_length_max(max_speed);
                let blend = (0.78 * node.weight).clamp(0.28, 0.90);
                let next_vel = cur_vel.lerp(desired_vel, blend);
                body.set_linear_velocity(next_vel.x, next_vel.y, next_vel.z);
                // Counter gravity proportional to sculpt weight so lifted skirts don't sag away from the cursor.
                let lift = -self.local_gravity * (rb.mass * node.weight);
                body.apply_central_force(lift.x, lift.y, lift.z);
                if rb.bone_index == grab.bone as i32 && twist_bullet.length_squared() > 1e-8 {
                    let torque = (twist_bullet * rb.mass).clamp_length_max(rb.mass * 220.0);
                    body.apply_torque(torque.x, torque.y, torque.z);
                }
            }
        }
    }

    fn anchor_physics_with_bone_poses(&mut self) {
        let mut recovered_invalid_pose = false;
        for (index, rb) in self.rigid_bodies.iter().enumerate() {
            if rb.physics_mode != PhysicsMode::PhysicsWithBone {
                continue;
            }
            let Some(body) = &rb.bullet_body else { continue };
            let Some(target) = self.dynamic_targets[index].as_ref() else { continue };
            let pos = body.get_position();
            if !pos.is_finite() {
                if target.pose.is_finite() {
                    body.reset_transform(target.pose.matrix());
                    self.previous_velocities[index] = [VelocityHistory::default(); 2];
                    recovered_invalid_pose = true;
                }
            } else {
                self.world.anchor_rigid_body_position(body, target.pose.position);
            }
        }
        if recovered_invalid_pose {
            self.world.reset_contacts();
        }
    }

    fn reset_dynamic_targets(&mut self, bones: &[Mat4]) {
        self.sample_dynamic_targets(bones);
        for target in self.dynamic_targets.iter_mut().flatten() {
            target.pose = target.sampled;
        }
        self.previous_velocities.fill([VelocityHistory::default(); 2]);
    }

    fn sample_dynamic_targets(&mut self, bones: &[Mat4]) {
        for (rb, target) in self.rigid_bodies.iter().zip(&mut self.dynamic_targets) {
            if let Some(target) = target {
                target.step_start = target.pose;
                let bone = super::inv_z(bones[target.bone_index]);
                target.sampled = Pose::from_matrix(rb.compute_body_matrix(bone));
            }
        }
    }

    fn set_dynamic_targets(&mut self, fraction: f32) {
        for (rb, target) in self.rigid_bodies.iter().zip(&mut self.dynamic_targets) {
            if let Some(target) = target {
                target.pose = target.step_start.interpolate(target.sampled, fraction);
                if rb.physics_mode == PhysicsMode::PhysicsWithBone {
                    self.world.anchor_rigid_body_position(rb.bullet_body.as_ref().unwrap(), target.pose.position);
                }
            }
        }
    }

    fn capture_dynamic_poses(&mut self) {
        let mut recovered_invalid_pose = false;
        for (index, rb) in self.rigid_bodies.iter().enumerate() {
            if rb.physics_mode == PhysicsMode::FollowBone { continue; }
            let Some(body) = &rb.bullet_body else { continue };
            // MotionState is already interpolated on Bullet's timeline.
            let mut pose = Pose::from_matrix(body.get_simulated_transform());
            if !pose.is_finite() {
                let Some(target) = self.dynamic_targets[index].as_ref() else { continue };
                if !target.pose.is_finite() { continue; }
                pose = target.pose;
                body.reset_transform(pose.matrix());
                self.previous_velocities[index] = [VelocityHistory::default(); 2];
                recovered_invalid_pose = true;
            } else if rb.physics_mode == PhysicsMode::PhysicsWithBone {
                if let Some(target) = self.dynamic_targets[index].as_ref() {
                    pose.position = target.pose.position;
                    self.world.anchor_rigid_body_position(body, pose.position);
                }
            }
            if self.render_previous_dynamic_pose[index].is_none() {
                self.render_previous_dynamic_pose[index] = Some(pose);
            }
            self.render_current_dynamic_pose[index] = Some(pose);
        }
        if recovered_invalid_pose {
            self.world.reset_contacts();
        }
    }

    fn update_gravity(&mut self, rotation: Quat, gravity_y: f32) {
        let gravity = to_bullet_space(rotation.conjugate() * Vec3::new(0.0, gravity_y, 0.0));
        if (gravity - self.local_gravity).length_squared() > 0.0025 {
            self.set_gravity(gravity.x, gravity.y, gravity.z);
        }
    }

    fn apply_inertia(&mut self, pose: Pose, step: f32, config: &PhysicsConfig, is_gliding: bool) {
        let velocity = ((pose.position - self.last_step_position) / step).clamp_length_max(20.0);
        self.last_step_position = pose.position;
        let filtered = self.smoothed_velocity.lerp(velocity, 1.0 - (-12.0 * step).exp());
        let raw_acceleration = (self.smoothed_velocity - filtered) / step;
        let mut acceleration = raw_acceleration;
        self.smoothed_velocity = filtered;
        acceleration.y = if acceleration.y > 0.0 {
            (acceleration.y * 0.10).clamp(0.0, 2.0)
        } else {
            (acceleration.y * 0.25).clamp(-10.0, 0.0)
        };
        let inertia_force = to_bullet_space(pose.rotation.conjugate() * acceleration)
            .clamp_length_max(config.max_linear_velocity * 6.0)
            * config.inertia_strength;
        let glide_drag = if is_gliding {
            to_bullet_space(pose.rotation.conjugate() * -velocity * GLIDE_DRAG_COEFFICIENT)
                .clamp_length_max(MAX_GLIDE_DRAG_ACCELERATION)
        } else {
            Vec3::ZERO
        };
        let force_per_mass = (inertia_force + glide_drag) * self.inertia_multiplier;

        // Track B: PhysicsWithBone (m=2) 刚体位置锚定骨骼，仅响应旋转，需通过力矩激发自然晃动
        let m2_torque_force = if config.breast_physics_enabled && config.breast_physics_strength > 0.001 {
            let m2_accel = Vec3::new(
                raw_acceleration.x,
                raw_acceleration.y.clamp(-24.0, 24.0) * 0.65,
                raw_acceleration.z,
            );
            let strength = config.breast_physics_strength.clamp(0.0, 2.5);
            to_bullet_space(pose.rotation.conjugate() * m2_accel)
                .clamp_length_max(config.max_linear_velocity * 5.0)
                * config.inertia_strength.max(0.35)
                * strength
                * self.inertia_multiplier
        } else {
            Vec3::ZERO
        };

        let apply_linear = force_per_mass.length_squared() > 1e-8;
        let apply_m2_torque = m2_torque_force.length_squared() > 1e-8;
        if !apply_linear && !apply_m2_torque {
            return;
        }
        let max_torque = config.max_angular_velocity * 12.0;

        for rb in &self.rigid_bodies {
            match rb.physics_mode {
                PhysicsMode::Physics if apply_linear => {
                    if let Some(body) = &rb.bullet_body {
                        let force = force_per_mass * body.get_mass();
                        body.apply_central_force(force.x, force.y, force.z);
                    }
                }
                PhysicsMode::PhysicsWithBone if apply_m2_torque && rb.is_breast_body => {
                    if let Some(body) = &rb.bullet_body {
                        let mut lever_local = rb.body_offset_matrix.w_axis.truncate();
                        if lever_local.length_squared() < 0.04 {
                            // Bullet 左手系中 -Z 朝向角色前方
                            lever_local = Vec3::new(0.0, 0.0, -0.45);
                        }
                        let (_, body_rot, _) =
                            body.get_simulated_transform().to_scale_rotation_translation();
                        let lever_world = body_rot * lever_local;
                        let torque = (lever_world.cross(m2_torque_force) * body.get_mass())
                            .clamp_length_max(max_torque);
                        if torque.is_finite() {
                            body.apply_torque(torque.x, torque.y, torque.z);
                        }
                    }
                }
                _ => {}
            }
        }
    }

    /// 物理侧轻量级反翻转保护：预计算本子步所有静态胶囊世界位姿，仅在动态刚体深度嵌入静态胶囊内部或翻转到错误一侧时平滑推回
    fn apply_anti_inversion(&mut self) {
        if self.kinematic_capsules.is_empty() {
            return;
        }
        self.capsule_frame_buf.clear();
        for (cap_idx, cap) in self.kinematic_capsules.iter().enumerate() {
            let Some(k_body) = self.rigid_bodies[cap.body_index].bullet_body.as_ref() else {
                continue;
            };
            let k_tf = k_body.get_simulated_transform();
            let (_, k_rot, k_origin) = k_tf.to_scale_rotation_translation();
            let k_up = k_rot * Vec3::Y;
            let p0 = k_origin - k_up * cap.half_height;
            let ab = k_up * (cap.half_height * 2.0);
            let ab_len_sq = ab.length_squared();
            self.capsule_frame_buf.push(CachedCapsule {
                cap_idx,
                body_index: cap.body_index,
                p0,
                ab,
                ab_len_sq,
                inv_ab_len_sq: if ab_len_sq > 1e-8 { 1.0 / ab_len_sq } else { 0.0 },
                k_rot,
                radius: cap.radius,
                group_bit: cap.group_bit,
                group_mask: cap.group_mask,
            });
        }
        if self.capsule_frame_buf.is_empty() {
            return;
        }

        for (dyn_idx, dyn_rb) in self.rigid_bodies.iter().enumerate() {
            if dyn_rb.physics_mode != PhysicsMode::Physics {
                continue;
            }
            let Some(dyn_body) = dyn_rb.bullet_body.as_ref() else {
                continue;
            };
            let dyn_bit = 1u16 << dyn_rb.group.min(15);
            let mut dyn_pos = dyn_body.get_position();
            if !dyn_pos.is_finite() {
                continue;
            }

            let mut total_push = Vec3::ZERO;
            let mut push_dir_accum = Vec3::ZERO;

            for cap in &self.capsule_frame_buf {
                if (dyn_rb.group_mask & cap.group_bit) == 0 || (cap.group_mask & dyn_bit) == 0 {
                    continue;
                }
                let surface_sep = cap.radius + dyn_rb.collision_radius;
                let rest_info = self
                    .dynamic_rest_outward
                    .get(dyn_idx)
                    .and_then(|opt| *opt)
                    .filter(|(c_idx, _, _)| *c_idx == cap.cap_idx);
                let target_sep = match rest_info {
                    Some((_, _, rest_dist)) => surface_sep.min(rest_dist.max(cap.radius)),
                    None => surface_sep,
                };
                let t = if cap.ab_len_sq > 1e-8 {
                    ((dyn_pos - cap.p0).dot(cap.ab) * cap.inv_ab_len_sq).clamp(0.0, 1.0)
                } else {
                    0.0
                };
                let closest = cap.p0 + cap.ab * t;
                let delta = dyn_pos - closest;
                let dist_sq = delta.length_squared();
                if dist_sq >= target_sep * target_sep {
                    continue;
                }

                let pair = (dyn_idx.min(cap.body_index), dyn_idx.max(cap.body_index));
                if self.ignored_collision_pairs.contains(&pair)
                    || self.jointed_collision_pairs.contains(&pair)
                {
                    continue;
                }

                let dist = dist_sq.sqrt();
                let rest_dir_world = rest_info
                    .map(|(_, local_d, _)| (cap.k_rot * local_d).normalize_or_zero())
                    .filter(|v| v.length_squared() > 0.25);

                let mut dir = if dist > 1e-4 {
                    delta / dist
                } else {
                    rest_dir_world.unwrap_or(Vec3::NEG_Z)
                };
                if let Some(rest_dir) = rest_dir_world {
                    if dir.dot(rest_dir) < -0.25 {
                        dir = (dir * 0.25 + rest_dir * 0.75).normalize_or_zero();
                        if dir.length_squared() < 0.25 {
                            dir = rest_dir;
                        }
                    }
                }

                let signed_along_dir = delta.dot(dir);
                let deficit = (target_sep - signed_along_dir).max(0.0);
                let push_mag = if signed_along_dir < cap.radius {
                    let min_exit = (cap.radius - signed_along_dir) + 1e-3;
                    (deficit * 0.85).max(min_exit).min(deficit)
                } else {
                    deficit * 0.65
                };
                total_push += dir * push_mag;
                push_dir_accum += dir;
            }

            if total_push.length_squared() > 1e-8 && total_push.is_finite() {
                dyn_pos += total_push;
                let vel = dyn_body.get_linear_velocity();
                let push_dir = push_dir_accum.normalize_or_zero();
                let inward = vel.dot(push_dir);
                let damped_vel = if inward < 0.0 {
                    vel - push_dir * inward
                } else {
                    vel
                };
                self.world.anchor_rigid_body_position(dyn_body, dyn_pos);
                dyn_body.set_linear_velocity(damped_vel.x, damped_vel.y, damped_vel.z);
            }
        }
    }

    /// 合并限速与反向微振阻尼为单次遍历，将每子步 Bullet 速度 FFI 往返减半
    fn post_step_velocity_control(&mut self, config: &PhysicsConfig) {
        let max_lin = config.max_linear_velocity;
        let max_ang = config.max_angular_velocity;
        let max_ang_sq = max_ang * max_ang;

        for index in 0..self.rigid_bodies.len() {
            if self.rigid_bodies[index].physics_mode == PhysicsMode::FollowBone {
                continue;
            }
            let Some(body) = self.rigid_bodies[index].bullet_body.as_ref() else {
                continue;
            };
            let bone_idx = self.rigid_bodies[index].bone_index;
            let actively_sculpted = self.cloth_grabs.iter().any(|grab| {
                !grab.is_breast
                    && (grab.bone as i32 == bone_idx
                        || grab.nodes.iter().any(|n| n.bone as i32 == bone_idx))
            });

            let raw_linear = body.get_linear_velocity();
            let raw_angular = body.get_angular_velocity();

            let eff_max_lin = if actively_sculpted { max_lin * 2.5 } else { max_lin };
            let eff_max_lin_sq = eff_max_lin * eff_max_lin;
            let clamped_linear = {
                let lin_sq = raw_linear.length_squared();
                if lin_sq > eff_max_lin_sq {
                    raw_linear * (eff_max_lin / lin_sq.sqrt())
                } else {
                    raw_linear
                }
            };
            let clamped_angular = {
                let ang_sq = raw_angular.length_squared();
                if ang_sq > max_ang_sq {
                    raw_angular * (max_ang / ang_sq.sqrt())
                } else {
                    raw_angular
                }
            };

            let [linear_history, angular_history] = &mut self.previous_velocities[index];
            let final_linear = if actively_sculpted {
                *linear_history = VelocityHistory::default();
                clamped_linear
            } else {
                linear_history.damp(clamped_linear, 0.20, 0.025)
            };
            let final_angular = angular_history.damp(clamped_angular, 0.50, 0.055);

            if final_linear != raw_linear {
                body.set_linear_velocity(final_linear.x, final_linear.y, final_linear.z);
            }
            if final_angular != raw_angular {
                body.set_angular_velocity(final_angular.x, final_angular.y, final_angular.z);
            }
        }
    }

    /// 将动态刚体变换同步回骨骼（babylon-mmd syncBones）
    ///
    /// 从 Bullet3 读取左手空间变换，通过 inv_z 转回右手空间写入骨骼。
    pub fn sync_bones(&self, bone_transforms: &mut [Mat4]) {
        for rb_data in &self.rigid_bodies {
            if rb_data.physics_mode == PhysicsMode::FollowBone {
                continue;
            }
            let bone_idx = rb_data.bone_index;
            if bone_idx < 0 || (bone_idx as usize) >= bone_transforms.len() {
                continue;
            }
            if let Some(ref body) = rb_data.bullet_body {
                let rb_matrix = body.get_transform();
                let new_bone_left = match rb_data.physics_mode {
                    PhysicsMode::Physics => rb_data.compute_bone_matrix(rb_matrix),
                    PhysicsMode::PhysicsWithBone => {
                        // 骨骼位置(右手) → inv_z → 左手
                        let bone_right = bone_transforms[bone_idx as usize];
                        let pos_left = Vec3::new(
                            bone_right.w_axis.x,
                            bone_right.w_axis.y,
                            -bone_right.w_axis.z,
                        );
                        rb_data.compute_bone_matrix_rotation_only(rb_matrix, pos_left)
                    }
                    PhysicsMode::FollowBone => unreachable!(),
                };

                // 左手 → inv_z → 右手
                bone_transforms[bone_idx as usize] = super::inv_z(new_bone_left);
            }
        }
    }

    /// 初始化物理（commitBodyStates 的初始版本）
    ///
    /// 在骨骼初始姿态确定后调用，将所有刚体设置到正确的初始位置（左手空间）。
    pub fn initialize(&self, bone_transforms: &[Mat4]) {
        for rb in &self.rigid_bodies {
            if let Some(body) = &rb.bullet_body {
                let transform = usize::try_from(rb.bone_index).ok()
                    .and_then(|index| bone_transforms.get(index))
                    .map_or(rb.initial_transform, |bone| rb.compute_body_matrix(super::inv_z(*bone)));
                body.reset_transform(transform);
            }
        }
    }

    /// 设置重力
    pub fn set_gravity(&mut self, x: f32, y: f32, z: f32) {
        self.local_gravity = Vec3::new(x, y, z);
        self.world.set_gravity(x, y, z);
    }

    pub(crate) fn apply_contact_exclusions(&mut self, pairs: &[[usize; 2]]) {
        for &[left, right] in pairs {
            let pair = (left.min(right), left.max(right));
            if left == right || !self.ignored_collision_pairs.insert(pair) {
                continue;
            }
            let body = |index: usize| self.rigid_bodies.get(index)?.bullet_body.as_ref();
            match (body(left), body(right)) {
                (Some(a), Some(b)) => a.ignore_pair(b),
                _ => log::warn!("PMX collision exclusion references missing rigid bodies: {left}, {right}"),
            }
        }
    }

    pub(crate) fn ignore_initial_dynamic_overlaps(&mut self, minimum_depth: f32) -> usize {
        let mut ignored = 0;
        for left_index in 0..self.rigid_bodies.len() {
            let left = &self.rigid_bodies[left_index];
            if left.physics_mode == PhysicsMode::FollowBone { continue; }
            let left_bit = 1u16 << left.group.min(15);
            for right_index in (left_index + 1)..self.rigid_bodies.len() {
                let right = &self.rigid_bodies[right_index];
                if right.physics_mode == PhysicsMode::FollowBone
                    || self.jointed_collision_pairs.contains(&(left_index, right_index))
                    || (left.group_mask & (1u16 << right.group.min(15))) == 0
                    || (right.group_mask & left_bit) == 0
                { continue; }
                let pair = (left_index, right_index);
                if self.ignored_collision_pairs.contains(&pair) { continue; }
                let (Some(left_body), Some(right_body)) = (&left.bullet_body, &right.bullet_body) else {
                    continue;
                };
                if self.world.pair_has_penetration(left_body, right_body, minimum_depth) {
                    left_body.ignore_pair(right_body);
                    self.ignored_collision_pairs.insert(pair);
                    ignored += 1;
                }
            }
        }
        if ignored > 0 { self.world.reset_contacts(); }
        ignored
    }

    pub(crate) fn ignore_initial_kinematic_overlaps(&mut self, minimum_depth: f32) -> usize {
        let mut ignored = 0;
        for target_index in 0..self.kinematic_targets.len() {
            let kinematic_index = self.kinematic_targets[target_index].body_index;
            let kinematic = &self.rigid_bodies[kinematic_index];
            let kinematic_bit = 1u16 << kinematic.group.min(15);

            for dynamic_index in 0..self.rigid_bodies.len() {
                let dynamic = &self.rigid_bodies[dynamic_index];
                if dynamic.physics_mode == PhysicsMode::FollowBone
                    || (dynamic_index == kinematic_index)
                    || (kinematic.group_mask & (1u16 << dynamic.group.min(15))) == 0
                    || (dynamic.group_mask & kinematic_bit) == 0
                {
                    continue;
                }

                let pair = (kinematic_index.min(dynamic_index), kinematic_index.max(dynamic_index));
                if self.ignored_collision_pairs.contains(&pair) {
                    continue;
                }
                let (Some(kinematic_body), Some(dynamic_body)) =
                    (&kinematic.bullet_body, &dynamic.bullet_body)
                else {
                    continue;
                };

                if self.world.pair_has_penetration(kinematic_body, dynamic_body, minimum_depth) {
                    kinematic_body.ignore_pair(dynamic_body);
                    self.ignored_collision_pairs.insert(pair);
                    ignored += 1;
                }
            }
        }
        if ignored > 0 {
            self.world.reset_contacts();
        }
        ignored
    }

    pub fn rigid_body_count(&self) -> usize {
        self.rigid_bodies.len()
    }
    pub fn joint_count(&self) -> usize {
        self.joints.len()
    }

    /// 获取动态刚体关联的骨骼变换（复用内部缓冲区，零堆分配）
    ///
    /// 从 Bullet3 读取左手空间变换，通过 inv_z 转回右手空间返回。
    pub fn get_dynamic_bone_transforms(
        &mut self,
        current_bone_transforms: &[Mat4],
    ) -> &[(usize, Mat4)] {
        self.dynamic_bone_buf.clear();
        let fraction = self.render_fraction;
        for (index, rb_data) in self.rigid_bodies.iter().enumerate() {
            if rb_data.physics_mode == PhysicsMode::FollowBone {
                continue;
            }
            let bone_idx = rb_data.bone_index;
            if bone_idx < 0 || (bone_idx as usize) >= current_bone_transforms.len() {
                continue;
            }
            if let Some(ref body) = rb_data.bullet_body {
                let rb_matrix = self.render_previous_dynamic_pose[index]
                    .zip(self.render_current_dynamic_pose[index])
                    .map_or_else(|| Pose::from_matrix(body.get_simulated_transform()).matrix(),
                        |(previous, latest)| previous.interpolate(latest, fraction).matrix());
                let new_bone_left = match rb_data.physics_mode {
                    PhysicsMode::Physics => rb_data.compute_bone_matrix(rb_matrix),
                    PhysicsMode::PhysicsWithBone => {
                        let bone_right = current_bone_transforms[bone_idx as usize];
                        let pos_left = Vec3::new(
                            bone_right.w_axis.x,
                            bone_right.w_axis.y,
                            -bone_right.w_axis.z,
                        );
                        rb_data.compute_bone_matrix_rotation_only(rb_matrix, pos_left)
                    }
                    PhysicsMode::FollowBone => unreachable!(),
                };
                let mut resolved = super::inv_z(new_bone_left);
                if rb_data.is_breast_body {
                    let animated = current_bone_transforms[bone_idx as usize];
                    let (_, rest, origin) = animated.to_scale_rotation_translation();
                    let (_, simulated, target) = resolved.to_scale_rotation_translation();
                    let translation = target - origin;
                    // Preserve the authored frame and allow short recoil without a persistent
                    // high ride or a flipped bone when an authored collider pins the chain.
                    let max_translation = 0.14;
                    let angle = rest.angle_between(simulated);
                    let max_angle = 14.0_f32.to_radians();
                    if translation.is_finite() && angle.is_finite() {
                        let rotation = if angle > max_angle { rest.slerp(simulated, max_angle / angle) } else { simulated };
                        resolved = Mat4::from_rotation_translation(rotation, origin + translation.clamp_length_max(max_translation));
                    } else {
                        resolved = animated;
                    }
                }
                self.dynamic_bone_buf.push((bone_idx as usize, resolved));
            }
        }
        &self.dynamic_bone_buf
    }

    /// 获取动态骨骼索引集合的引用（构建时已预计算，零分配）
    pub fn get_dynamic_bone_indices(&self) -> &HashSet<usize> {
        &self.dynamic_bone_indices
    }

    pub(crate) fn queue_arrangement_release(&mut self, before: &[Mat4], after: &[Mat4]) {
        for (body_index, rigid) in self.rigid_bodies.iter().enumerate() {
            if rigid.physics_mode == PhysicsMode::FollowBone || rigid.bullet_body.is_none() {
                continue;
            }
            let bone = rigid.bone_index as usize;
            let (Some(&original), Some(&arranged)) = (before.get(bone), after.get(bone)) else {
                continue;
            };
            if original.abs_diff_eq(arranged, 1e-5) {
                continue;
            }
            let released = Pose::from_matrix(rigid.compute_body_matrix(super::inv_z(arranged)));
            if !released.is_finite() {
                continue;
            }
            if let Some((_, pending)) = self.arrangement_releases.iter_mut().find(|(index, _)| *index == body_index) {
                *pending = released;
            } else {
                self.arrangement_releases.push((body_index, released));
            }
        }
    }

    fn apply_arrangement_releases(&mut self) {
        for (index, pose) in self.arrangement_releases.drain(..) {
            let body = self.rigid_bodies[index].bullet_body.as_ref().unwrap();
            self.world.release_rigid_body_at(body, pose.matrix());
            self.previous_velocities[index] = [VelocityHistory::default(); 2];
            self.render_previous_dynamic_pose[index] = Some(pose);
            self.render_current_dynamic_pose[index] = Some(pose);
        }
    }

    pub(crate) fn arrangement_colliders(
        &self, pose: &[Mat4], affected: &[usize], source_bone: usize, center: Vec3, radius: f32, travel: f32,
    ) -> Vec<ArrangementCollider> {
        let center = to_bullet_space(center);
        let sources: Vec<_> = self.rigid_bodies.iter().enumerate()
            .filter(|(_, rigid)| rigid.bone_index == source_bone as i32 && rigid.bullet_body.is_some())
            .collect();
        self.rigid_bodies.iter().enumerate().filter_map(|(body_index, rigid)| {
            let body = rigid.bullet_body.as_ref()?;
            if !sources.is_empty() && !sources.iter().any(|&(source_index, source)| {
                let pair = (source_index.min(body_index), source_index.max(body_index));
                source.group_mask & (1 << rigid.group.min(15)) != 0
                    && rigid.group_mask & (1 << source.group.min(15)) != 0
                    && !self.ignored_collision_pairs.contains(&pair)
                    && !self.jointed_collision_pairs.contains(&pair)
            }) {
                return None;
            }
            let transform = match usize::try_from(rigid.bone_index) {
                Ok(index) if affected.contains(&index) => return None,
                Ok(index) => rigid.compute_body_matrix(super::inv_z(*pose.get(index)?)),
                Err(_) => rigid.initial_transform,
            };
            if !body.aabb_overlaps_sphere(transform, center, radius + travel) {
                return None;
            }
            Some(ArrangementCollider {
                body_index,
                pose: transform,
                baseline: self.world.sphere_penetration(center, radius, body, transform),
            })
        }).collect()
    }

    pub(crate) fn arrangement_increases_penetration(
        &self, colliders: &[ArrangementCollider], center: Vec3, radius: f32,
    ) -> bool {
        let center = to_bullet_space(center);
        colliders.iter().any(|collider| {
            self.rigid_bodies[collider.body_index].bullet_body.as_ref().is_some_and(|body| {
                self.world.sphere_penetration(center, radius, body, collider.pose) > collider.baseline + 0.001
            })
        })
    }

    /// 获取 C++ 侧存活对象计数（调试用）
    pub fn alloc_stats() -> bullet_ffi::BulletAllocStats {
        bullet_ffi::get_alloc_stats()
    }
}

impl Drop for MMDPhysics {
    fn drop(&mut self) {
        self.clear_cloth_terrain();
        for (_, slot) in self.external_capsules.drain() {
            self.world.remove_rigid_body(&slot.body);
        }
        // Bullet3 要求：必须在 destroy 对象前先从世界中移除。
        // Rust 默认按声明顺序 drop 字段（joints → rigid_bodies → world），
        // 如果不先移除，bw_world_destroy 会访问已释放的指针导致崩溃。
        for joint in &self.joints {
            if let Some(ref constraint) = joint.constraint {
                self.world.remove_constraint(constraint);
            }
        }
        for rb in &self.rigid_bodies {
            if let Some(ref body) = rb.bullet_body {
                self.world.remove_rigid_body(body);
            }
        }
        // 之后 Rust 自动 drop 各字段（约束/刚体/世界），此时世界已为空，安全释放

        // 泄漏检测日志（仅在当前实例释放后检查全局计数）
        let stats = bullet_ffi::get_alloc_stats();
        if !stats.is_clean() {
            log::warn!(
                "[Bullet3] C++ 侧仍有存活对象: worlds={}, shapes={}, bodies={}, constraints={}, motionStates={}",
                stats.worlds, stats.shapes, stats.rigid_bodies,
                stats.constraints, stats.motion_states
            );
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use mmd::pmx::rigid_body::{RigidBodyMode, RigidBodyShape};
    use std::f32::consts::FRAC_PI_2;

    fn sphere(mode: RigidBodyMode, x: f32, group: u8, mask: u16) -> PmxRigidBody {
        PmxRigidBody {
            local_name: String::new(),
            universal_name: String::new(),
            bone_index: -1,
            group,
            un_collision_group_flag: mask,
            shape: RigidBodyShape::Sphere,
            size: [1.0, 0.0, 0.0],
            position: [x, 0.0, 0.0],
            rotation: [0.0; 3],
            mass: 1.0,
            move_attenuation: 0.0,
            rotation_attenuation: 0.0,
            repulsion: 0.0,
            friction: 0.5,
            mode,
        }
    }

    fn spring_joint(a: i32, b: i32, position: [f32; 3]) -> mmd::pmx::joint::Joint {
        mmd::pmx::joint::Joint {
            local_name: String::new(), universal_name: String::new(),
            type_: mmd::pmx::joint::JointType::Spring6DOF,
            rigid_body_a_index: a, rigid_body_b_index: b,
            position, rotation: [0.0; 3],
            position_min: [-0.02; 3], position_max: [0.02; 3],
            rotation_min: [-0.3; 3], rotation_max: [0.3; 3],
            position_spring: [24.0; 3], rotation_spring: [12.0; 3],
        }
    }

    #[test]
    fn head_turn_carries_only_exclusively_head_pinned_chains_before_a_solver_tick() {
        use RigidBodyMode::{Dynamic, Static};
        let mut physics = MMDPhysics::new().unwrap();
        let bones: Vec<_> = (0..7).map(|i| Mat4::from_translation(Vec3::X * i as f32)).collect();
        let bodies: Vec<_> = [Static, Dynamic, Dynamic, Dynamic, Static, Static, Dynamic].into_iter()
            .enumerate().map(|(i, mode)| {
                let mut b = sphere(mode, i as f32, 0, u16::MAX);
                b.bone_index = i as i32;
                b
            }).collect();
        let joints = [spring_joint(0, 1, [0.5, 0., 0.]), spring_joint(1, 2, [1.5, 0., 0.]),
            spring_joint(5, 3, [4.0, 0., 0.]), spring_joint(3, 4, [3.5, 0., 0.]),
            spring_joint(5, 6, [5.5, 0., 0.])];
        physics.build_physics(&bodies, &joints, &bones);
        physics.bind_head_attachments(0, &HashSet::from([0, 1, 2, 3, 5, 6]));
        let mut config = get_config();
        config.follow_frame_rate = false;
        config.physics_fps = 60.0;
        physics.advance_with_config(&bones, 0.0, Mat4::IDENTITY, config.clone());
        let dt = 1.0 / 240.0;
        let body = physics.rigid_bodies[2].bullet_body.as_ref().unwrap();
        body.set_linear_velocity(2.0, 0.0, 0.0);
        body.set_angular_velocity(0.0, 0.0, 1.0);
        let turn = Mat4::from_rotation_y(FRAC_PI_2);
        let rotated: Vec<_> = bones.iter().enumerate()
            .map(|(i, b)| if i == 4 { *b } else { turn * *b }).collect();
        physics.advance_with_config(&rotated, dt, Mat4::IDENTITY, config);
        let carry = Quat::from_rotation_y(-(FRAC_PI_2 - HEAD_TURN_RATE * dt));
        for i in [1, 2] {
            let body = physics.rigid_bodies[i].bullet_body.as_ref().unwrap();
            let expected = carry * (Vec3::X * i as f32);
            assert!(body.get_position().distance(expected) < 1e-4);
            assert!(physics.render_previous_dynamic_pose[i].unwrap().position.distance(expected) < 1e-4);
            assert!(physics.render_current_dynamic_pose[i].unwrap().position.distance(expected) < 1e-4);
        }
        let body = physics.rigid_bodies[2].bullet_body.as_ref().unwrap();
        assert!(body.get_linear_velocity().distance(carry * (2.0 * Vec3::X)) < 1e-4);
        assert!(body.get_angular_velocity().distance(carry * Vec3::Z) < 1e-4);
        for i in [3, 5, 6] {
            assert!(physics.rigid_bodies[i].bullet_body.as_ref().unwrap()
                .get_position().distance(i as f32 * Vec3::X) < 1e-4);
        }
    }

    #[test]
    fn dynamic_masses_are_soft_clamped_around_the_model_median() {
        let mut light = sphere(RigidBodyMode::Dynamic, 0.0, 1, 0);
        light.mass = 0.001;
        let normal = sphere(RigidBodyMode::Dynamic, 4.0, 1, 0);
        let mut heavy = sphere(RigidBodyMode::Dynamic, 8.0, 1, 0);
        heavy.mass = 1000.0;
        let median = median_dynamic_mass(&[light.clone(), normal, heavy]);
        assert_eq!(median, 1.0);
        assert!((sanitized_dynamic_mass(light.mass, median) - 0.15).abs() < 1e-6);
        assert!((sanitized_dynamic_mass(1.0, median) - 1.0).abs() < 1e-6);
        assert!((sanitized_dynamic_mass(1000.0, median) - 6.0).abs() < 1e-6);
        assert!((sanitized_dynamic_mass(f32::NAN, median) - 0.15).abs() < 1e-6);
    }

    #[test]
    fn reversing_micro_velocities_decay_without_damping_smooth_swing() {
        let mut history = VelocityHistory::default();
        let vibration = Vec3::new(0.10, 0.0, 0.0);
        assert_eq!(history.damp(vibration, 0.20, 0.025), vibration);
        assert_eq!(history.damp(-vibration, 0.20, 0.025), -vibration * 0.62);
        assert_eq!(history.damp(vibration, 0.20, 0.025), Vec3::ZERO);
        let smooth = Vec3::new(2.0, 0.0, 0.0);
        assert_eq!(history.damp(smooth, 0.20, 0.025), smooth);
        assert_eq!(history.damp(smooth, 0.20, 0.025), smooth);
    }

    #[test]
    fn dynamic_squeeze_and_spring_chains_remain_bounded_and_settle() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut left_anchor = sphere(RigidBodyMode::Static, -1.8, 0, 1 << 1);
        let mut right_anchor = sphere(RigidBodyMode::Static, 1.8, 0, 1 << 1);
        left_anchor.mass = 0.0;
        right_anchor.mass = 0.0;
        let left = sphere(RigidBodyMode::Dynamic, -0.9, 1, (1 << 0) | (1 << 1));
        let right = sphere(RigidBodyMode::Dynamic, 0.9, 1, (1 << 0) | (1 << 1));
        physics.build_physics(&[left_anchor, right_anchor, left, right],
            &[spring_joint(0, 2, [-1.35, 0.0, 0.0]), spring_joint(1, 3, [1.35, 0.0, 0.0])], &[]);
        physics.advance(&[], 0.0, Mat4::IDENTITY);
        physics.rigid_bodies[2].bullet_body.as_ref().unwrap().set_linear_velocity(2.0, 0.0, 0.0);
        physics.rigid_bodies[3].bullet_body.as_ref().unwrap().set_linear_velocity(-2.0, 0.0, 0.0);
        physics.rigid_bodies[2].bullet_body.as_ref().unwrap().set_angular_velocity(0.0, 0.0, 3.0);
        physics.rigid_bodies[3].bullet_body.as_ref().unwrap().set_angular_velocity(0.0, 0.0, -3.0);
        let mut maximum_speed = 0.0_f32;
        for _ in 0..120 {
            physics.advance(&[], 1.0 / 60.0, Mat4::IDENTITY);
            for index in [2, 3] {
                let body = physics.rigid_bodies[index].bullet_body.as_ref().unwrap();
                let linear = body.get_linear_velocity();
                let angular = body.get_angular_velocity();
                assert!(linear.is_finite() && angular.is_finite());
                maximum_speed = maximum_speed.max(linear.length()).max(angular.length());
            }
        }
        let settled_speed = [2, 3].iter().map(|&index| {
            let body = physics.rigid_bodies[index].bullet_body.as_ref().unwrap();
            body.get_linear_velocity().length() + body.get_angular_velocity().length()
        }).sum::<f32>();
        assert!(maximum_speed < 20.0, "peak speed {maximum_speed}");
        assert!(settled_speed < 2.0, "final squeeze speed {settled_speed}");
    }

    #[test]
    fn finite_physics_flip_is_not_snapped_to_the_animation_pose() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::Dynamic, 0.0, 1, 0);
        cloth.bone_index = 0;
        let mut config = get_config();
        config.gravity_y = 0.0;
        physics.build_physics(&[cloth], &[], &[Mat4::IDENTITY]);
        physics.advance_with_config(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY, config.clone());

        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        body.set_transform(Mat4::from_quat(Quat::from_rotation_x(std::f32::consts::PI)));
        for _ in 0..6 {
            physics.advance_with_config(&[Mat4::IDENTITY], 1.0 / 60.0,
                Mat4::IDENTITY, config.clone());
        }

        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        let (_, rotation, position) = body.get_transform().to_scale_rotation_translation();
        let flipped = Quat::from_rotation_x(std::f32::consts::PI);
        assert!(rotation.dot(flipped).abs() > 0.999, "rotation {rotation:?}");
        assert!(position.length() < 1e-4, "position {position:?}");
        assert!(body.get_linear_velocity().length() < 1e-4);
        assert!(body.get_angular_velocity().length() < 1e-4);
    }

    #[test]
    fn reversed_joint_limits_do_not_explode() {
        let mut reversed = spring_joint(0, 1, [1.5, 0.0, 0.0]);
        reversed.position_min[0] = 0.5; reversed.position_max[0] = -0.5;
        reversed.rotation_min[1] = 0.8; reversed.rotation_max[1] = -0.8;
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 1, 0),
            sphere(RigidBodyMode::Dynamic, 3.0, 1, 0)], &[reversed], &[]);
        physics.advance(&[], 0.0, Mat4::IDENTITY);
        for _ in 0..120 { physics.advance(&[], 1.0 / 60.0, Mat4::IDENTITY); }
        for rb in &physics.rigid_bodies {
            let body = rb.bullet_body.as_ref().unwrap();
            assert!(body.get_position().is_finite());
            assert!(body.get_linear_velocity().is_finite());
            assert!(body.get_angular_velocity().is_finite());
        }
    }

    #[test]
    fn external_capsule_turns_bone_position_cloth_and_releases_only_its_owner() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::DynamicWithBonePosition, 0.0, 0, u16::MAX);
        cloth.bone_index = 0;
        cloth.shape = RigidBodyShape::Box;
        cloth.size = [0.30, 1.0, 0.60];
        let bones = [Mat4::IDENTITY];
        physics.build_physics(&[cloth], &[], &bones);
        physics.advance(&bones, 0.0, Mat4::IDENTITY);
        physics.set_external_capsule(2, Vec3::splat(20.0), Vec3::splat(20.0), 0.2);
        for i in 0..30 {
            let a = Vec3::new(1.0 - i as f32 * 0.03, 0.7, -0.5);
            physics.set_external_capsule(1, a, a + Vec3::Z, 0.16);
            physics.advance(&bones, 1.0 / 60.0, Mat4::IDENTITY);
        }
        let rb = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert!(rb.get_rotation().angle_between(Quat::IDENTITY) > 0.05);
        physics.set_external_capsule(1, Vec3::ZERO, Vec3::ZERO, 0.0);
        assert_eq!(physics.external_capsules.keys().copied().collect::<Vec<_>>(), [2]);
    }

    #[test]
    fn physics_with_bone_tracks_interpolated_position_and_preserves_rotation_velocity() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::DynamicWithBonePosition, 0.0, 1, 0);
        cloth.bone_index = 0;
        physics.build_physics(&[cloth], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);
        physics.rigid_bodies[0].bullet_body.as_ref().unwrap().set_angular_velocity(0.0, 0.0, 2.0);
        for frame in 1..=120 {
            let target_x = frame as f32 * 0.005;
            let bone = Mat4::from_translation(Vec3::new(target_x, 2.0, 0.0));
            physics.advance(&[bone], 1.0 / 60.0, Mat4::IDENTITY);
        }
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        let position = body.get_position();
        assert!(position.is_finite());
        assert!((position.x - 0.6).abs() < 0.03, "position {position:?}");
        assert!((position.y - 2.0).abs() < 0.06, "position {position:?}");
        assert!(body.get_angular_velocity().length() > 0.1);
    }

    #[test]
    fn deeply_overlapping_unjointed_dynamic_pairs_are_ignored_but_jointed_pairs_are_kept() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic,0.0,1,1<<1),
            sphere(RigidBodyMode::Dynamic,1.8,1,1<<1), sphere(RigidBodyMode::Dynamic,10.0,1,1<<1),
            sphere(RigidBodyMode::Dynamic,11.8,1,1<<1)],
            &[spring_joint(2,3,[10.9,0.0,0.0])], &[]);
        assert_eq!(physics.ignore_initial_dynamic_overlaps(0.05), 1);
        assert!(physics.ignored_collision_pairs.contains(&(0,1)));
        assert!(!physics.ignored_collision_pairs.contains(&(2,3)));
    }

    #[test]
    fn follow_frame_rate_anchors_physics_with_bone_at_the_current_pose() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::DynamicWithBonePosition, 0.0, 1, 0);
        cloth.bone_index = 0;
        let mut config = get_config();
        config.follow_frame_rate = true;
        let initial_bone = Mat4::IDENTITY;
        physics.build_physics(&[cloth], &[], &[initial_bone]);

        physics.advance_with_config(&[initial_bone], 0.0, Mat4::IDENTITY, config.clone());
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        body.set_angular_velocity(0.0, 0.0, 1.5);

        let current_bone = Mat4::from_translation(Vec3::new(1.25, 2.0, -0.5));
        physics.advance_with_config(&[current_bone], 1.0 / 60.0, Mat4::IDENTITY, config);

        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        let position = body.get_position();
        assert!(position.abs_diff_eq(Vec3::new(1.25, 2.0, 0.5), 1e-4), "{position:?}");
        assert!(body.get_angular_velocity().length() > 0.1);
        assert_eq!(body.get_linear_velocity(), Vec3::ZERO);
    }

    #[test]
    fn fixed_rate_scheduler_uses_constant_steps_and_caps_per_frame_catch_up() {
        let run = |fps: f64, max_steps: i32| {
            let mut physics = MMDPhysics::new().unwrap();
            physics.fps = 60.0;
            physics.max_substep_count = max_steps;
            let interval = 1.0 / f64::from(physics.fps);
            let mut steps = 0;
            let mut deltas = Vec::new();
            for _ in 0..(fps as usize * 2) {
                let schedule = physics.schedule_fixed_steps(1.0 / fps, interval);
                physics.step_remainder = schedule.remainder;
                steps += schedule.steps;
                deltas.extend(std::iter::repeat_n(interval, schedule.steps));
            }
            (steps, deltas)
        };
        for fps in [30.0, 60.0, 144.0] {
            let (steps, deltas) = run(fps, 5);
            assert_eq!(steps, 120, "{fps} FPS");
            assert!(deltas.iter().all(|step| (*step - 1.0 / 60.0).abs() < 1e-9));
        }
        let (steps, deltas) = run(15.0, 5);
        assert_eq!(steps, 120);
        assert!(deltas.iter().all(|step| (*step - 1.0 / 60.0).abs() < 1e-9));

        let (steps, deltas) = run(10.0, 5);
        assert_eq!(steps, 100);
        assert!(deltas.iter().all(|step| (*step - 1.0 / 60.0).abs() < 1e-9));

        let (steps, deltas) = run(10.0, 2);
        assert_eq!(steps, 40);
        assert!(deltas.iter().all(|step| (*step - 1.0 / 60.0).abs() < 1e-9));
    }

    #[test]
    fn fixed_rate_scheduler_supports_120_hz_at_60_fps_rendering() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.fps = 120.0;
        physics.max_substep_count = 5;
        let interval = 1.0 / f64::from(physics.fps);
        let mut simulated_steps = 0;
        for _ in 0..120 {
            let schedule = physics.schedule_fixed_steps(1.0 / 60.0, interval);
            physics.step_remainder = schedule.remainder;
            assert_eq!(schedule.steps, 2);
            simulated_steps += schedule.steps;
        }
        assert_eq!(simulated_steps, 240);
        assert!((interval - 1.0 / 120.0).abs() < 1e-9);
    }

    #[test]
    fn a_render_frame_samples_the_kinematic_pose_at_the_fixed_tick() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut collider = sphere(RigidBodyMode::Static, 0.0, 0, 0);
        collider.bone_index = 0;
        physics.build_physics(&[collider], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);
        let next = Mat4::from_translation(Vec3::X * 3.0);
        physics.advance(&[next], 1.5 / 60.0, Mat4::IDENTITY);
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert!((body.get_position().x - 2.0).abs() < 1e-4);
        let velocity = physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_linear_velocity();
        assert!((velocity.x - 120.0).abs() < 1e-3, "{velocity:?}");
    }

    #[test]
    fn fixed_step_catch_up_keeps_the_follow_bone_velocity_bounded() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.max_substep_count = 2;
        let mut collider = sphere(RigidBodyMode::Static, 0.0, 0, 0);
        collider.bone_index = 0;
        physics.build_physics(&[collider], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);
        let next = Mat4::from_translation(Vec3::X);
        physics.advance(&[next], 0.1, Mat4::IDENTITY);
        let velocity = physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_linear_velocity();
        assert!(velocity.x <= 60.1, "{velocity:?}");
    }

    #[test]
    fn moving_follow_bone_colliders_push_dynamics_on_the_fixed_timeline() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut kinematic = sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1);
        kinematic.bone_index = 0;
        let dynamic = sphere(RigidBodyMode::Dynamic, 2.4, 1, 1 << 0);
        physics.build_physics(&[kinematic, dynamic], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);
        for frame in 1..=4 {
            let bone = Mat4::from_translation(Vec3::X * (frame as f32 * 0.5));
            physics.advance(&[bone], 1.0 / 60.0, Mat4::IDENTITY);
        }
        let body = physics.rigid_bodies[1].bullet_body.as_ref().unwrap();
        assert!(body.get_position().x > 2.4, "{}", body.get_position().x);
    }

    #[test]
    fn fixed_steps_produce_the_same_continuous_root_response_at_different_render_rates() {
        let simulate = |frames: usize| {
            let mut physics = MMDPhysics::new().unwrap();
            physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
            physics.advance(&[], 0.0, Mat4::IDENTITY);
            for frame in 1..=frames {
                let position = Vec3::X * (frame as f32 / frames as f32);
                physics.advance(&[], 1.0 / frames as f32, Mat4::from_translation(position));
            }
            physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_position().x
        };
        let expected = simulate(60);
        assert!(expected < -0.01);
        for frames in [30, 144] {
            assert!((simulate(frames) - expected).abs() < 0.02);
        }
    }

    #[test]
    fn high_refresh_frames_interpolate_the_render_pose_without_advancing_the_solver() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::Dynamic, 0.0, 0, 0);
        cloth.bone_index = 0;
        let bones = [Mat4::IDENTITY];
        physics.build_physics(&[cloth], &[], &bones);
        let step = 1.0 / 60.0;
        physics.advance(&bones, 0.0, Mat4::IDENTITY);

        let previous = Pose::from_matrix(
            physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_transform(),
        );
        let latest = Pose::from_matrix(Mat4::from_translation(Vec3::Y * -1.0));
        physics.rigid_bodies[0].bullet_body.as_ref().unwrap().set_transform(latest.matrix());
        physics.render_previous_dynamic_pose[0] = Some(previous);
        physics.render_current_dynamic_pose[0] = Some(latest);
        physics.advance(&bones, step * 0.5, Mat4::IDENTITY);
        let rendered = physics.get_dynamic_bone_transforms(&bones)[0].1.w_axis.y;
        assert_eq!(physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_position().y, -1.0);
        assert!((rendered - -0.5).abs() < 1e-4);
    }

    #[test]
    fn multiple_fixed_steps_keep_the_previous_dynamic_pose_at_the_last_tick() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
        physics.advance(&[], 0.0, Mat4::IDENTITY);

        physics.advance(&[], 3.0 / 60.0, Mat4::IDENTITY);

        let previous = physics.render_previous_dynamic_pose[0].unwrap();
        let latest = physics.render_current_dynamic_pose[0].unwrap();
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert!(latest.position.y < previous.position.y);
        let solved = Pose::from_matrix(body.get_simulated_transform());
        assert!((solved.position.y - body.get_position().y).abs() > 0.001);
        assert!(latest.position.abs_diff_eq(solved.position, 1e-5),
                "captured={:?}, solved={:?}", latest.position, solved.position);
    }

    #[test]
    fn reset_uses_the_current_pose_and_clears_dynamics() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::Dynamic, 0.0, 0, 0);
        cloth.bone_index = 0;
        physics.build_physics(&[cloth], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);
        physics.advance(&[Mat4::IDENTITY], 1.0 / 60.0, Mat4::IDENTITY);
        assert!(physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_linear_velocity().y < -1.0);

        physics.request_reset();
        let next = Mat4::from_translation(Vec3::X * 3.0);
        physics.advance(&[next], 1.0 / 60.0, Mat4::IDENTITY);
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert_eq!(body.get_position(), Vec3::X * 3.0);
        assert_eq!(body.get_linear_velocity(), Vec3::ZERO);
        assert_eq!(body.get_angular_velocity(), Vec3::ZERO);
        assert_eq!(physics.step_remainder, 0.0);
    }

    #[test]
    fn unbound_rigid_bodies_reset_to_the_authored_transform() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 5.0, 0, 0)], &[], &[]);
        physics.advance(&[], 0.0, Mat4::IDENTITY);
        assert!((physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_position().x - 5.0).abs() < 1e-5);

        physics.request_reset();
        physics.advance(&[], 1.0 / 60.0, Mat4::IDENTITY);
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert!((body.get_position().x - 5.0).abs() < 1e-5);
        assert_eq!(body.get_linear_velocity(), Vec3::ZERO);
    }

    #[test]
    fn direct_transform_set_clears_interpolation_velocity() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
        physics.advance(&[], 0.0, Mat4::IDENTITY);
        physics.advance(&[], 1.0 / 60.0, Mat4::IDENTITY);
        assert!(physics.rigid_bodies[0].bullet_body.as_ref().unwrap()
            .get_linear_velocity().length_squared() > 0.0);

        let transform = Mat4::from_translation(Vec3::X * 3.0);
        physics.rigid_bodies[0].bullet_body.as_ref().unwrap().set_transform(transform);

        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert_eq!(body.get_position(), Vec3::X * 3.0);
        assert_eq!(body.get_linear_velocity(), Vec3::ZERO);
        assert_eq!(body.get_angular_velocity(), Vec3::ZERO);
    }

    #[test]
    fn glide_gravity_follows_pitch_and_bank_in_bullet_space() {
        let mut physics = MMDPhysics::new().unwrap();
        let dt = 1.0 / 60.0;
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
        let pitch = Quat::from_rotation_x(FRAC_PI_2);
        physics.advance(&[], 0.0, Mat4::from_quat(pitch));
        physics.advance(&[], dt, Mat4::from_quat(pitch));
        let vel = physics.rigid_bodies[0]
            .bullet_body
            .as_ref()
            .unwrap()
            .get_linear_velocity();
        assert!(vel.x.abs() < 0.001 && vel.y.abs() < 0.001 && vel.z < -1.0);

        let bank = Quat::from_rotation_y(FRAC_PI_2);
        physics.advance(&[], dt, Mat4::from_quat(pitch * bank));
        assert!((physics.local_gravity - Vec3::X * get_config().gravity_y).length() < 0.001);
        physics.advance(&[], dt, Mat4::IDENTITY);
        assert!((physics.local_gravity - Vec3::Y * get_config().gravity_y).length() < 0.001);
    }

    #[test]
    fn gliding_applies_reverse_motion_drag_with_reduced_gravity() {
        let simulate = |is_gliding: bool| {
            let mut physics = MMDPhysics::new().unwrap();
            physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
            physics.advance(&[], 0.0, Mat4::IDENTITY);
            physics.set_gliding(is_gliding);
            physics.advance(
                &[],
                1.0 / 60.0,
                Mat4::from_translation(Vec3::X * 0.1),
            );
            let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
            (body.get_linear_velocity(), physics.local_gravity)
        };

        let (ground_velocity, ground_gravity) = simulate(false);
        let (glide_velocity, glide_gravity) = simulate(true);
        assert!(glide_velocity.x < ground_velocity.x);
        assert!(glide_velocity.y > ground_velocity.y);
        assert!((glide_gravity.y - ground_gravity.y * GLIDE_GRAVITY_SCALE).abs() < 0.001);
    }

    #[test]
    fn authored_contacts_are_kept_except_for_pmx_masks_and_explicit_pairs() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(
            &[
                sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1),
                sphere(RigidBodyMode::Dynamic, 1.5, 1, 1 << 0),
                sphere(RigidBodyMode::Static, 10.0, 0, 0),
                sphere(RigidBodyMode::Dynamic, 11.5, 1, 1 << 0),
                sphere(RigidBodyMode::Static, 20.0, 0, 1 << 1),
                sphere(RigidBodyMode::Dynamic, 21.5, 1, 1 << 0),
            ],
            &[],
            &[],
        );
        physics.apply_contact_exclusions(&[[4, 5], [5, 4]]);
        physics.advance(&[], 0.0, Mat4::IDENTITY);
        physics.advance(&[], 1.0 / 60.0, Mat4::IDENTITY);
        let x = |index: usize| {
            physics.rigid_bodies[index].bullet_body.as_ref().unwrap().get_position().x
        };
        assert!(x(1) > 1.501);
        assert_eq!(x(3), 11.5);
        assert_eq!(x(5), 21.5);
    }

    #[test]
    fn initial_follow_bone_penetrations_are_ignored_only_when_masks_allow_contact() {
        let simulate = |dynamic_x: f32, kinematic_mask: u16| {
            let mut physics = MMDPhysics::new().unwrap();
            let mut kinematic = sphere(RigidBodyMode::Static, 0.0, 0, kinematic_mask);
            kinematic.bone_index = 0;
            physics.build_physics(
                &[
                    kinematic,
                    sphere(RigidBodyMode::Dynamic, dynamic_x, 1, 1 << 0),
                ],
                &[],
                &[Mat4::IDENTITY],
            );
            physics.apply_contact_exclusions(&[]);
            let ignored = physics.ignore_initial_kinematic_overlaps(0.001);
            physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);
            physics.advance(&[Mat4::IDENTITY], 1.0 / 60.0, Mat4::IDENTITY);
            let dynamic_x = physics.rigid_bodies[1]
                .bullet_body.as_ref().unwrap().get_position().x;
            (ignored, dynamic_x)
        };

        let (overlap_ignored, overlapping_x) = simulate(1.5, 1 << 1);
        assert_eq!(overlap_ignored, 1);
        assert!((overlapping_x - 1.5).abs() < 1e-4);

        let (separated_ignored, separated_x) = simulate(4.0, 1 << 1);
        assert_eq!(separated_ignored, 0);
        assert!((separated_x - 4.0).abs() < 1e-4);

        let (masked_ignored, masked_x) = simulate(1.5, 0);
        assert_eq!(masked_ignored, 0);
        assert!((masked_x - 1.5).abs() < 1e-4);
    }

    #[test]
    fn physics_with_bone_receives_inertia_torque_on_landing() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut breast = sphere(RigidBodyMode::DynamicWithBonePosition, 0.0, 1, 0);
        breast.local_name = "左胸".to_string();
        breast.bone_index = 0;
        let mut hair_root = sphere(RigidBodyMode::DynamicWithBonePosition, 1.0, 2, 0);
        hair_root.local_name = "前髪根元".to_string();
        hair_root.bone_index = 0;
        let mut torso = sphere(RigidBodyMode::DynamicWithBonePosition, 2.0, 3, 0);
        torso.local_name = "胸".to_string();
        torso.bone_index = 0;
        physics.build_physics(&[breast, hair_root, torso], &[], &[Mat4::IDENTITY]);
        assert!(physics.rigid_bodies[0].is_breast_body);
        assert!(!physics.rigid_bodies[1].is_breast_body);
        assert!(!physics.rigid_bodies[2].is_breast_body);

        let dt = 1.0 / 60.0;
        let mut y = 2.0_f32;
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::from_translation(Vec3::Y * y));
        for _ in 0..8 {
            y -= 0.15;
            physics.advance(&[Mat4::IDENTITY], dt, Mat4::from_translation(Vec3::Y * y));
        }
        // 急停落地
        physics.advance(&[Mat4::IDENTITY], dt, Mat4::from_translation(Vec3::Y * y));
        let breast_ang_vel = physics.rigid_bodies[0]
            .bullet_body.as_ref().unwrap().get_angular_velocity();
        let hair_ang_vel = physics.rigid_bodies[1]
            .bullet_body.as_ref().unwrap().get_angular_velocity();
        let torso_ang_vel = physics.rigid_bodies[2]
            .bullet_body.as_ref().unwrap().get_angular_velocity();
        assert!(
            breast_ang_vel.x.abs() > 0.05,
            "expected breast PhysicsWithBone (m=2) to receive vertical landing torque, got {:?}",
            breast_ang_vel
        );
        assert!(
            hair_ang_vel.length() < 1e-4 && torso_ang_vel.length() < 1e-4,
            "expected non-breast PhysicsWithBone bodies to be unaffected, got hair={:?} torso={:?}",
            hair_ang_vel, torso_ang_vel
        );
    }

    #[test]
    fn anti_inversion_pushes_deeply_penetrated_dynamic_body_outward() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut thigh = sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1);
        thigh.size = [1.0, 0.0, 0.0];
        let mut skirt = sphere(RigidBodyMode::Dynamic, 0.0, 1, 1 << 0);
        skirt.position = [0.0, 0.0, -1.5];
        skirt.size = [0.2, 0.0, 0.0];
        physics.build_physics(&[thigh, skirt], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);

        // 1) 单步必须把深度嵌入的刚体完全推出代理胶囊表面 (z <= -1.0)
        physics.rigid_bodies[1]
            .bullet_body.as_ref().unwrap()
            .reset_transform(Mat4::from_translation(Vec3::new(0.0, 0.0, -0.1)));
        physics.apply_anti_inversion();
        let after_one = physics.rigid_bodies[1].bullet_body.as_ref().unwrap().get_position();
        assert!(
            after_one.z <= -1.0,
            "expected single anti-inversion pass to clear capsule radius 1.0, got {:?}",
            after_one
        );

        // 2) 多步收敛应到达完整碰撞分离距离 (cap.radius + collision_radius = 1.2)
        for _ in 0..8 {
            physics.apply_anti_inversion();
        }
        let converged = physics.rigid_bodies[1].bullet_body.as_ref().unwrap().get_position();
        assert!(
            (converged.z - -1.2).abs() < 0.02,
            "expected convergence to full surface separation -1.2, got {:?}",
            converged
        );

        // 3) 翻转到错误一侧 (0, 0, +0.1) 时也应单步推回外侧 (z <= -1.0)
        physics.rigid_bodies[1]
            .bullet_body.as_ref().unwrap()
            .reset_transform(Mat4::from_translation(Vec3::new(0.0, 0.0, 0.1)));
        physics.apply_anti_inversion();
        let unflipped = physics.rigid_bodies[1].bullet_body.as_ref().unwrap().get_position();
        assert!(
            unflipped.z <= -1.0,
            "expected inverted dynamic body to exit to outward side (z <= -1.0), got {:?}",
            unflipped
        );
    }

    #[test]
    fn anti_inversion_separates_and_converges_under_pinching_spring_joint() {
        let mut physics = MMDPhysics::new().unwrap();
        // 真实裙摆夹穿拓扑：腰部静态锚点(0)通过关节拉住裙摆(2)，大腿胶囊(1)是独立碰撞体
        let mut hip = sphere(RigidBodyMode::Static, 0.0, 2, 0);
        hip.position = [0.0, 1.2, -0.3];
        hip.size = [0.3, 0.0, 0.0];
        let mut thigh = sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1);
        thigh.size = [1.0, 0.0, 0.0];
        let mut skirt = sphere(RigidBodyMode::Dynamic, 0.0, 1, 1 << 0);
        skirt.position = [0.0, 0.0, -1.5];
        skirt.size = [0.2, 0.0, 0.0];
        let mut joint = spring_joint(0, 2, [0.0, 0.4, -0.3]);
        joint.position_min = [-0.5, -1.5, -1.5];
        joint.position_max = [0.5, 0.5, 0.5];
        physics.build_physics(&[hip, thigh, skirt], &[joint], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY);

        physics.rigid_bodies[2]
            .bullet_body.as_ref().unwrap()
            .reset_transform(Mat4::from_translation(Vec3::new(0.0, 0.0, -0.2)));
        let mut prev_pos = Vec3::ZERO;
        let mut last_pos = Vec3::ZERO;
        for _ in 0..20 {
            prev_pos = last_pos;
            physics.advance(&[Mat4::IDENTITY], 1.0 / 60.0, Mat4::IDENTITY);
            last_pos = physics.rigid_bodies[2].bullet_body.as_ref().unwrap().get_position();
        }
        let dist = last_pos.length();
        assert!(
            dist >= 1.0,
            "expected pinched body to remain separated outside capsule radius 1.0, got pos={:?} dist={}",
            last_pos, dist
        );
        assert!(
            (last_pos - prev_pos).length() < 0.08,
            "expected pinched body motion to converge stably, delta={}",
            (last_pos - prev_pos).length()
        );
    }


    #[test]
    fn advance_with_fps_cap_reduces_substeps_cleanly_without_dropping() {
        let mut physics = MMDPhysics::new().unwrap();
        let bones = [Mat4::IDENTITY];
        let rbs = [
            sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1),
            sphere(RigidBodyMode::Dynamic, 1.0, 1, 1 << 0),
        ];
        physics.build_physics(&rbs, &[], &bones);
        let mut cfg = PhysicsConfig::default();
        cfg.physics_fps = 120.0;
        cfg.max_substep_count = 5;
        cfg.follow_frame_rate = false;

        physics.advance_with_config(&bones, 1.0 / 60.0, Mat4::IDENTITY, cfg.clone());
        assert_eq!(physics.fps, 120.0);

        let mut capped_cfg = cfg;
        capped_cfg.physics_fps = capped_cfg.physics_fps.min(60.0);
        physics.advance_with_config(&bones, 1.0 / 30.0, Mat4::IDENTITY, capped_cfg);
        assert_eq!(physics.fps, 60.0);
        let schedule = physics.schedule_fixed_steps(1.0 / 30.0, 1.0 / 60.0);
        assert_eq!(schedule.steps, 2);
        assert_eq!(schedule.dropped, 0);
    }

    #[test]
    fn parallel_rayon_physics_worlds_step_safely() {
        use rayon::prelude::*;
        let bones = [Mat4::IDENTITY];
        let mut dyn_rb = sphere(RigidBodyMode::Dynamic, 1.0, 1, 1 << 0);
        dyn_rb.bone_index = 0;
        let rbs = [
            sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1),
            dyn_rb,
        ];
        let mut worlds: Vec<MMDPhysics> = (0..8)
            .map(|_| {
                let mut physics = MMDPhysics::new().unwrap();
                physics.build_physics(&rbs, &[], &bones);
                physics.advance(&bones, 1.0 / 60.0, Mat4::IDENTITY);
                physics
            })
            .collect();

        for _ in 0..10 {
            worlds.par_iter_mut().for_each(|physics| {
                physics.advance_with_fps_cap(&bones, 1.0 / 30.0, Mat4::IDENTITY, 60.0);
                let out = physics.get_dynamic_bone_transforms(&bones);
                assert_eq!(out.len(), 1);
                assert!(out[0].1.w_axis.is_finite());
            });
        }
    }

    #[test]
    fn solver_iterations_adapt_when_runtime_physics_fps_changes() {
        let mut physics = MMDPhysics::new().unwrap();
        let bones = vec![Mat4::IDENTITY];
        let mut cfg = PhysicsConfig::default();
        cfg.follow_frame_rate = false;
        cfg.physics_fps = 120.0;
        physics.advance_with_config(&bones, 1.0 / 60.0, Mat4::IDENTITY, cfg.clone());
        assert_eq!(physics.solver_iterations, 14);

        cfg.physics_fps = 60.0;
        physics.advance_with_config(&bones, 1.0 / 60.0, Mat4::IDENTITY, cfg.clone());
        assert_eq!(physics.solver_iterations, 18);

        cfg.physics_fps = 90.0;
        physics.advance_with_config(&bones, 1.0 / 60.0, Mat4::IDENTITY, cfg.clone());
        assert_eq!(physics.solver_iterations, 16);
    }
}

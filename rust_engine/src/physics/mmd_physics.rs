//! MMD 物理世界管理器
//!
//! 移植自 babylon-mmd，使用 Bullet3 引擎。
//! 实现 commitBodyStates / syncBodies / stepSimulation / syncBones 全套流程。

use std::collections::HashSet;

use glam::{Mat4, Quat, Vec3};

use mmd::pmx::joint::Joint as PmxJoint;
use mmd::pmx::rigid_body::RigidBody as PmxRigidBody;

use super::bullet_ffi::{self, BulletWorld};
use super::config::{get_config, PhysicsConfig};
use super::mmd_joint::MmdJointData;
use super::mmd_rigid_body::{MmdRigidBodyData, PhysicsMode};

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
}

struct KinematicTarget {
    body_index: usize,
    bone_index: usize,
    previous: Pose,
    current: Pose,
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
    /// 物理 FPS
    fps: f32,
    /// 最大子步数
    max_substep_count: i32,

    // --- 预分配缓冲区（避免每帧堆分配） ---
    /// 动态刚体关联的骨骼索引集合（构建时计算一次）
    dynamic_bone_indices: HashSet<usize>,
    /// 动态骨骼变换结果缓冲区（复用内存）
    dynamic_bone_buf: Vec<(usize, Mat4)>,

    kinematic_targets: Vec<KinematicTarget>,
    previous_model_pose: Option<Pose>,
    last_step_position: Vec3,
    smoothed_velocity: Vec3,
    step_remainder: f64,
    local_gravity: Vec3,
    kinematic_filter_enabled: bool,
}

impl MMDPhysics {
    /// 创建新的物理世界（C++ OOM 时返回 None）
    pub fn new() -> Option<Self> {
        let config = get_config();
        let world = BulletWorld::new(0.0, config.gravity_y, 0.0)?;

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
            fps: config.physics_fps.clamp(1.0, 240.0),
            max_substep_count: config.max_substep_count.max(1),
            dynamic_bone_indices: HashSet::new(),
            dynamic_bone_buf: Vec::new(),
            kinematic_targets: Vec::new(),
            previous_model_pose: None,
            last_step_position: Vec3::ZERO,
            smoothed_velocity: Vec3::ZERO,
            step_remainder: 0.0,
            local_gravity: Vec3::new(0.0, config.gravity_y, 0.0),
            kinematic_filter_enabled: false,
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

        // 预分配容量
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
            let shape = MmdRigidBodyData::create_shape(pmx_rb);
            let body = shape
                .as_ref()
                .and_then(|s| rb_data.create_rigid_body(pmx_rb, s));

            if shape.is_none() || body.is_none() {
                log::warn!("[Bullet3] 刚体 '{}' 创建失败，跳过", rb_data.name);
            }

            // 先转移所有权到 rb_data，再 push 到 Vec
            rb_data.bullet_body = body;
            rb_data.bullet_shape = shape;
            self.rigid_bodies.push(rb_data);
        }

        self.set_kinematic_filter(config.kinematic_filter);

        // 第二步：统一将已存储的刚体添加到世界
        // 此时所有权已在 self.rigid_bodies 中，panic 时 Drop 链会正确清理
        for rb_data in &self.rigid_bodies {
            if let Some(ref body) = rb_data.bullet_body {
                let group = 1i32 << (rb_data.group.min(15) as i32);
                let mask = rb_data.group_mask as i32;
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

                let joint_data =
                    MmdJointData::from_pmx(pmx_joint, rb_a_body, rb_b_body, rb_a_init, rb_b_init);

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

        self.kinematic_targets = self.rigid_bodies.iter().enumerate()
            .filter(|(_, body)| body.physics_mode == PhysicsMode::FollowBone && body.bullet_body.is_some())
            .filter_map(|(body_index, body)| {
                let bone_index = usize::try_from(body.bone_index).ok()?;
                let bone = *bone_transforms.get(bone_index)?;
                let pose = Pose::from_matrix(body.compute_body_matrix(super::inv_z(bone)));
                Some(KinematicTarget { body_index, bone_index, previous: pose, current: pose })
            })
            .collect();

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

    pub fn advance(
        &mut self,
        bone_transforms: &[Mat4],
        elapsed: f32,
        model_transform: Mat4,
        flight: bool,
    ) {
        let config = get_config();
        self.set_kinematic_filter(config.kinematic_filter && !flight);
        let current = Pose::from_matrix(model_transform);
        for target in &mut self.kinematic_targets {
            let bone = super::inv_z(bone_transforms[target.bone_index]);
            let body = &self.rigid_bodies[target.body_index];
            target.previous = target.current;
            target.current = Pose::from_matrix(body.compute_body_matrix(bone));
        }

        let previous = self.previous_model_pose.replace(current);
        let Some(previous) = previous.filter(|pose| {
            elapsed.is_finite() && elapsed < 0.25
                // The Java bridge scales world positions by 0.09.
                && pose.position.distance_squared(current.position) < 2.25_f32.powi(2)
        }) else {
            self.initialize(bone_transforms);
            self.world.reset_contacts();
            self.last_step_position = current.position;
            self.smoothed_velocity = Vec3::ZERO;
            self.step_remainder = 0.0;
            self.update_gravity(current.rotation, config.gravity_y);
            return;
        };

        if elapsed <= 0.0 {
            return;
        }
        let step = f64::from(1.0 / self.fps);
        self.step_remainder += f64::from(elapsed);
        let available = (self.step_remainder / step).floor() as i32;
        self.step_remainder -= f64::from(available) * step;
        let steps = available.min(self.max_substep_count);
        for remaining in (0..steps).rev() {
            // If over budget, discard the oldest time and start with the latest substeps.
            let offset = self.step_remainder + f64::from(remaining) * step;
            let fraction = (1.0 - offset / f64::from(elapsed)).clamp(0.0, 1.0) as f32;
            for target in &self.kinematic_targets {
                let body = self.rigid_bodies[target.body_index].bullet_body.as_ref().unwrap();
                body.set_transform(target.previous.interpolate(target.current, fraction).matrix());
            }

            let pose = previous.interpolate(current, fraction);
            let step = step as f32;
            self.update_gravity(pose.rotation, config.gravity_y);
            if available > steps && remaining == steps - 1 {
                // Dropped time is not a physical acceleration.
                self.last_step_position = pose.position;
                self.smoothed_velocity = Vec3::ZERO;
            }
            self.apply_inertia(pose, step, &config);
            self.world.step(step, 0, step);
            self.clamp_velocities(&config);
        }
    }

    fn update_gravity(&mut self, rotation: Quat, gravity_y: f32) {
        let gravity = to_bullet_space(rotation.conjugate() * Vec3::new(0.0, gravity_y, 0.0));
        if (gravity - self.local_gravity).length_squared() > 0.0025 {
            self.set_gravity(gravity.x, gravity.y, gravity.z);
        }
    }

    fn apply_inertia(&mut self, pose: Pose, step: f32, config: &PhysicsConfig) {
        let velocity = ((pose.position - self.last_step_position) / step).clamp_length_max(20.0);
        self.last_step_position = pose.position;
        let filtered = self.smoothed_velocity.lerp(velocity, 1.0 - (-12.0 * step).exp());
        let mut acceleration = (self.smoothed_velocity - filtered) / step;
        self.smoothed_velocity = filtered;
        acceleration.y = (acceleration.y * 0.25).clamp(-10.0, 10.0);
        let force_per_mass = to_bullet_space(pose.rotation.conjugate() * acceleration)
            .clamp_length_max(config.max_linear_velocity * 6.0)
            * config.inertia_strength;
        if force_per_mass.length_squared() <= 1e-8 {
            return;
        }
        for rb in &self.rigid_bodies {
            if rb.physics_mode != PhysicsMode::FollowBone {
                if let Some(body) = &rb.bullet_body {
                    let force = force_per_mass * body.get_mass();
                    body.apply_central_force(force.x, force.y, force.z);
                }
            }
        }
    }

    fn clamp_velocities(&self, config: &PhysicsConfig) {
        let max_lin = config.max_linear_velocity;
        let max_ang = config.max_angular_velocity;
        let max_lin_sq = max_lin * max_lin;
        let max_ang_sq = max_ang * max_ang;

        for rb_data in &self.rigid_bodies {
            if rb_data.physics_mode == PhysicsMode::FollowBone {
                continue;
            }
            if let Some(ref body) = rb_data.bullet_body {
                let lin_vel = body.get_linear_velocity();
                let lin_sq = lin_vel.length_squared();
                if lin_sq > max_lin_sq {
                    let clamped = lin_vel * (max_lin / lin_sq.sqrt());
                    body.set_linear_velocity(clamped.x, clamped.y, clamped.z);
                }

                let ang_vel = body.get_angular_velocity();
                let ang_sq = ang_vel.length_squared();
                if ang_sq > max_ang_sq {
                    let clamped = ang_vel * (max_ang / ang_sq.sqrt());
                    body.set_angular_velocity(clamped.x, clamped.y, clamped.z);
                }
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

    fn set_kinematic_filter(&mut self, enabled: bool) {
        if self.kinematic_filter_enabled != enabled {
            self.world.set_kinematic_filter(enabled);
            self.kinematic_filter_enabled = enabled;
        }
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
        for rb_data in &self.rigid_bodies {
            if rb_data.physics_mode == PhysicsMode::FollowBone {
                continue;
            }
            let bone_idx = rb_data.bone_index;
            if bone_idx < 0 || (bone_idx as usize) >= current_bone_transforms.len() {
                continue;
            }
            if let Some(ref body) = rb_data.bullet_body {
                let rb_matrix = body.get_transform();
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
                self.dynamic_bone_buf
                    .push((bone_idx as usize, super::inv_z(new_bone_left)));
            }
        }
        &self.dynamic_bone_buf
    }

    /// 获取动态骨骼索引集合的引用（构建时已预计算，零分配）
    pub fn get_dynamic_bone_indices(&self) -> &HashSet<usize> {
        &self.dynamic_bone_indices
    }

    /// 获取 C++ 侧存活对象计数（调试用）
    pub fn alloc_stats() -> bullet_ffi::BulletAllocStats {
        bullet_ffi::get_alloc_stats()
    }
}

impl Drop for MMDPhysics {
    fn drop(&mut self) {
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

    #[test]
    fn a_render_frame_samples_the_kinematic_pose_at_the_fixed_tick() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut collider = sphere(RigidBodyMode::Static, 0.0, 0, 0);
        collider.bone_index = 0;
        physics.build_physics(&[collider], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY, true);
        let next = Mat4::from_translation(Vec3::X * 3.0);
        physics.advance(&[next], 1.5 / 60.0, Mat4::IDENTITY, true);
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert!((body.get_position().x - 2.0).abs() < 1e-4);
    }

    #[test]
    fn fixed_steps_produce_the_same_continuous_root_response_at_different_render_rates() {
        let simulate = |frames: usize| {
            let mut physics = MMDPhysics::new().unwrap();
            physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
            physics.advance(&[], 0.0, Mat4::IDENTITY, true);
            for frame in 1..=frames {
                let position = Vec3::X * (frame as f32 / frames as f32);
                physics.advance(&[], 1.0 / frames as f32, Mat4::from_translation(position), true);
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
    fn reset_uses_the_current_pose_and_clears_dynamics() {
        let mut physics = MMDPhysics::new().unwrap();
        let mut cloth = sphere(RigidBodyMode::Dynamic, 0.0, 0, 0);
        cloth.bone_index = 0;
        physics.build_physics(&[cloth], &[], &[Mat4::IDENTITY]);
        physics.advance(&[Mat4::IDENTITY], 0.0, Mat4::IDENTITY, true);
        physics.advance(&[Mat4::IDENTITY], 1.0 / 60.0, Mat4::IDENTITY, true);
        assert!(physics.rigid_bodies[0].bullet_body.as_ref().unwrap().get_linear_velocity().y < -1.0);

        physics.request_reset();
        let next = Mat4::from_translation(Vec3::X * 3.0);
        physics.advance(&[next], 1.0 / 60.0, Mat4::IDENTITY, true);
        let body = physics.rigid_bodies[0].bullet_body.as_ref().unwrap();
        assert_eq!(body.get_position(), Vec3::X * 3.0);
        assert_eq!(body.get_linear_velocity(), Vec3::ZERO);
        assert_eq!(body.get_angular_velocity(), Vec3::ZERO);
        assert_eq!(physics.step_remainder, 0.0);
    }

    #[test]
    fn glide_gravity_follows_pitch_and_bank_in_bullet_space() {
        let mut physics = MMDPhysics::new().unwrap();
        let dt = 1.0 / 60.0;
        physics.build_physics(&[sphere(RigidBodyMode::Dynamic, 0.0, 0, 0)], &[], &[]);
        let pitch = Quat::from_rotation_x(FRAC_PI_2);
        physics.advance(&[], 0.0, Mat4::from_quat(pitch), true);
        physics.advance(&[], dt, Mat4::from_quat(pitch), true);
        let vel = physics.rigid_bodies[0]
            .bullet_body
            .as_ref()
            .unwrap()
            .get_linear_velocity();
        assert!(vel.x.abs() < 0.001 && vel.y.abs() < 0.001 && vel.z < -1.0);

        let bank = Quat::from_rotation_y(FRAC_PI_2);
        physics.advance(&[], dt, Mat4::from_quat(pitch * bank), true);
        assert!((physics.local_gravity - Vec3::X * get_config().gravity_y).length() < 0.001);
        physics.advance(&[], dt, Mat4::IDENTITY, false);
        assert_eq!(physics.local_gravity, Vec3::Y * get_config().gravity_y);
    }

    #[test]
    fn flight_restores_authored_contacts_for_already_overlapping_bodies() {
        let mut physics = MMDPhysics::new().unwrap();
        physics.build_physics(
            &[
                sphere(RigidBodyMode::Static, 0.0, 0, 1 << 1),
                sphere(RigidBodyMode::Dynamic, 1.5, 1, 1 << 0),
                sphere(RigidBodyMode::Static, 10.0, 0, 0),
                sphere(RigidBodyMode::Dynamic, 11.5, 1, 1 << 0),
            ],
            &[],
            &[],
        );
        let dt = 1.0 / 60.0;
        for (flight, expected_contact) in [(false, false), (true, true), (false, false)] {
            physics.request_reset();
            physics.advance(&[], 0.0, Mat4::IDENTITY, flight);
            physics.advance(&[], dt, Mat4::IDENTITY, flight);
            let x = |index: usize| {
                physics.rigid_bodies[index]
                    .bullet_body
                    .as_ref()
                    .unwrap()
                    .get_position()
                    .x
            };
            assert_eq!(x(1) > 1.501, expected_contact);
            assert_eq!(x(3), 11.5);
        }
    }
}

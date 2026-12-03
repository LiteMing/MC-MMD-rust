//! MMD 物理配置

use once_cell::sync::Lazy;
use std::sync::RwLock;

pub const BREAST_PHYSICS_MODE_LIGHTWEIGHT: i32 = 0;
pub const BREAST_PHYSICS_MODE_MMD_EXTENDED: i32 = 1;

/// 物理配置
#[derive(Debug, Clone)]
pub struct PhysicsConfig {
    /// 是否启用物理模拟
    pub enabled: bool,
    /// 重力 Y 分量（负数向下），默认 -98.0（MMD 标准）
    pub gravity_y: f32,
    /// 物理 FPS（Bullet3 固定时间步），默认 60.0
    pub physics_fps: f32,
    pub follow_frame_rate: bool,
    /// 每帧最大子步数，默认 5
    pub max_substep_count: i32,
    /// 惯性效果强度（0.0=无惯性, 1.0=正常）
    pub inertia_strength: f32,
    /// 最大线速度（防止物理爆炸），默认 12.0
    pub max_linear_velocity: f32,
    /// 最大角速度（防止物理爆炸），默认 8.0
    pub max_angular_velocity: f32,
    /// 是否启用关节
    pub joints_enabled: bool,
    /// 调试日志
    pub debug_log: bool,
    /// 是否启用轻量级乳摇物理（无刚体模型程序化弹簧 + m=2 刚体扭矩激励）
    pub breast_physics_enabled: bool,
    /// 乳摇物理模式：0 为轻量，1 为 MMD 多轴旋转惯性
    pub breast_physics_mode: i32,
    /// 乳摇幅度倍率（默认 1.0）
    pub breast_physics_strength: f32,
    /// 乳摇弹性/回弹频率倍率（默认 1.0）
    pub breast_physics_stiffness: f32,
    /// 乳摇阻尼倍率（默认 1.0）
    pub breast_physics_damping: f32,
    /// 是否启用轻量防穿模（GPU 代理胶囊投影 + Bullet 反翻转修正）
    pub anti_clipping_enabled: bool,
}

impl Default for PhysicsConfig {
    fn default() -> Self {
        Self {
            enabled: true,
            gravity_y: -98.0,
            physics_fps: 60.0,
            follow_frame_rate: false,
            max_substep_count: 5,
            inertia_strength: 0.5,
            max_linear_velocity: 12.0,
            max_angular_velocity: 8.0,
            joints_enabled: true,
            debug_log: false,
            breast_physics_enabled: true,
            breast_physics_mode: BREAST_PHYSICS_MODE_LIGHTWEIGHT,
            breast_physics_strength: 1.0,
            breast_physics_stiffness: 1.0,
            breast_physics_damping: 1.0,
            anti_clipping_enabled: true,
        }
    }
}

static PHYSICS_CONFIG: Lazy<RwLock<PhysicsConfig>> =
    Lazy::new(|| RwLock::new(PhysicsConfig::default()));

pub fn get_config() -> PhysicsConfig {
    PHYSICS_CONFIG
        .read()
        .unwrap_or_else(|e| e.into_inner())
        .clone()
}

pub fn set_config(config: PhysicsConfig) {
    *PHYSICS_CONFIG.write().unwrap_or_else(|e| e.into_inner()) = config;
}

/// 仅更新基础 Bullet 物理参数，保留乳摇与防穿模配置（避免 JNI 调用顺序互相覆盖）
pub fn update_core_config(
    enabled: bool,
    gravity_y: f32,
    physics_fps: f32,
    follow_frame_rate: bool,
    max_substep_count: i32,
    inertia_strength: f32,
    max_linear_velocity: f32,
    max_angular_velocity: f32,
    joints_enabled: bool,
    debug_log: bool,
) {
    let mut cfg = PHYSICS_CONFIG.write().unwrap_or_else(|e| e.into_inner());
    cfg.enabled = enabled;
    cfg.gravity_y = gravity_y;
    cfg.physics_fps = physics_fps;
    cfg.follow_frame_rate = follow_frame_rate;
    cfg.max_substep_count = max_substep_count;
    cfg.inertia_strength = inertia_strength;
    cfg.max_linear_velocity = max_linear_velocity;
    cfg.max_angular_velocity = max_angular_velocity;
    cfg.joints_enabled = joints_enabled;
    cfg.debug_log = debug_log;
}

/// 更新乳摇物理与防穿模配置
pub fn update_breast_and_anti_clipping_config(
    breast_physics_enabled: bool,
    breast_physics_mode: i32,
    breast_physics_strength: f32,
    breast_physics_stiffness: f32,
    breast_physics_damping: f32,
    anti_clipping_enabled: bool,
) {
    let mut cfg = PHYSICS_CONFIG.write().unwrap_or_else(|e| e.into_inner());
    cfg.breast_physics_enabled = breast_physics_enabled;
    cfg.breast_physics_mode =
        breast_physics_mode.clamp(BREAST_PHYSICS_MODE_LIGHTWEIGHT, BREAST_PHYSICS_MODE_MMD_EXTENDED);
    cfg.breast_physics_strength = if breast_physics_strength.is_finite() {
        breast_physics_strength.clamp(0.0, 2.5)
    } else {
        1.0
    };
    cfg.breast_physics_stiffness = if breast_physics_stiffness.is_finite() {
        breast_physics_stiffness.clamp(0.3, 2.5)
    } else {
        1.0
    };
    cfg.breast_physics_damping = if breast_physics_damping.is_finite() {
        breast_physics_damping.clamp(0.3, 2.5)
    } else {
        1.0
    };
    cfg.anti_clipping_enabled = anti_clipping_enabled;
}

pub fn reset_config() {
    *PHYSICS_CONFIG.write().unwrap_or_else(|e| e.into_inner()) = PhysicsConfig::default();
}

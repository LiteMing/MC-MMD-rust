//! MMD 物理系统模块

use glam::{Mat4, Vec3};

pub mod anti_clipping;
pub mod breast_physics;
pub mod bullet_ffi;
pub mod config;
mod mmd_joint;
mod mmd_physics;
mod mmd_rigid_body;
pub(crate) mod player_ragdoll;
pub(crate) mod cloth_terrain;
pub mod cloth_mesh;
pub mod terrain_sdf;
pub(crate) mod touch_probe;

/// Z 轴翻转变换（左手 ↔ 右手坐标系转换，与 saba InvZ 一致）
///
/// 骨骼系统在右手坐标（Z 翻转），Bullet3 物理在左手坐标（MMD 原生）。
/// InvZ(M) = Z * M * Z，其中 Z = diag(1, 1, -1, 1)。
#[inline]
pub(crate) fn inv_z(m: Mat4) -> Mat4 {
    let z = Mat4::from_scale(Vec3::new(1.0, 1.0, -1.0));
    z * m * z
}

pub use anti_clipping::{AntiClippingData, FLOATS_PER_COLLIDER, MAX_GPU_COLLIDERS};
pub use cloth_mesh::{ClothMeshData, ClothMeshHeader};
pub use terrain_sdf::{
    ClothTerrainFrameUniforms, TerrainSdfGrid, CLOTH_FRAME_UNIFORM_BYTES,
    FLOATS_PER_GPU_SDF_BOX, MAX_GPU_SDF_BOXES, SDF_DIM, SDF_VOXEL_COUNT,
};
pub use breast_physics::BreastPhysics;
pub use bullet_ffi::{get_alloc_stats, BulletAllocStats};
pub use config::{
    get_config, reset_config, set_config, update_breast_and_anti_clipping_config,
    update_core_config, PhysicsConfig,
};
pub use mmd_joint::MmdJointData;
pub use mmd_physics::MMDPhysics;
pub(crate) use mmd_physics::{ClothGrab, ClothGrabNode, ClothHoldTarget};
pub use mmd_rigid_body::{MmdRigidBodyData, PhysicsMode};

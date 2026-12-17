//! MMD 运行时模型

use crate::animation::{AnimationLayerManager, VmdAnimation};
use crate::morph::MorphManager;
use crate::physics::{AntiClippingData, BreastPhysics, ClothMeshData, ClothTerrainFrameUniforms, MMDPhysics, TerrainSdfGrid};
use crate::physics::player_ragdoll::PlayerRagdoll;
use crate::skeleton::BoneManager;
use crate::vr::{VrDebugState, VrIkSolver, VrTrackingFrame};
use crate::vrm_runtime::{
    pmx_controller_hand_tracking_calibration, resolve_java_tracking_frame_for_model,
    resolve_tracking_frame_for_model, vivecraft_body_tracking_calibration,
    vrm_controller_hand_tracking_calibration, ArmIkCalibration, BodyTrackingCalibration,
    HandTrackingCalibration, TrackedPose, VrmModelRuntimeState, VrmRuntimeInput, VrmRuntimeOutput,
    VrmTrackingInput,
};
use glam::{Mat4, Quat, Vec2, Vec3, Vec4};
use rayon::prelude::*;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use std::time::{SystemTime, UNIX_EPOCH};

use super::VrmExtensions;
use super::arrangement_rig::ArrangementRig;
use super::{Arrangement, MmdMaterial, RuntimeVertex, SubMesh, VertexWeight};

const MMD_NEUTRAL_BONES: &[(&str, f32)] = &[
    ("センター", 0.0), ("下半身", 0.0), ("上半身", 0.0), ("上半身2", 0.0),
    ("右肩", 0.0), ("左肩", 0.0), ("右肩P", 0.0), ("左肩P", 0.0),
    ("右ひじ", 5.0), ("左ひじ", -5.0), ("右手首", 0.0), ("左手首", 0.0),
    ("右人指１", 8.0), ("右人指２", 5.6), ("右人指３", 3.2),
    ("右中指１", 8.0), ("右中指２", 5.6), ("右中指３", 3.2),
    ("右薬指１", 8.0), ("右薬指２", 5.6), ("右薬指３", 3.2),
    ("右小指１", 8.0), ("右小指２", 5.6), ("右小指３", 3.2),
    ("右親指１", -4.8), ("右親指２", 2.8),
    ("左人指１", -8.0), ("左人指２", -5.6), ("左人指３", -3.2),
    ("左中指１", -8.0), ("左中指２", -5.6), ("左中指３", -3.2),
    ("左薬指１", -8.0), ("左薬指２", -5.6), ("左薬指３", -3.2),
    ("左小指１", -8.0), ("左小指２", -5.6), ("左小指３", -3.2),
    ("左親指１", 4.8), ("左親指２", -2.8),
];

thread_local! {
    /// 线程局部 PRNG 状态（xorshift32），避免多线程竞态
    static PRNG_STATE: std::cell::Cell<u32> = std::cell::Cell::new(0);
}

#[derive(Clone, Copy, Debug, Default)]
pub struct ModelVrDebugSnapshot {
    pub head_local_model: Vec3,
    pub body_anchor_model: Vec3,
    pub left_palm_target_model: Vec3,
    pub right_palm_target_model: Vec3,
    pub left_auto_wrist_offset_model: Vec3,
    pub right_auto_wrist_offset_model: Vec3,
    pub left_wrist_solved_model: Vec3,
    pub right_wrist_solved_model: Vec3,
    pub left_wrist_error_cm: f32,
    pub right_wrist_error_cm: f32,
}

/// 线程安全的伪随机数生成（0.0 - 1.0），使用 xorshift32
fn rand_float() -> f32 {
    PRNG_STATE.with(|cell| {
        let mut s = cell.get();
        if s == 0 {
            s = SystemTime::now()
                .duration_since(UNIX_EPOCH)
                .unwrap_or_default()
                .subsec_nanos()
                | 1;
        }
        s ^= s << 13;
        s ^= s >> 17;
        s ^= s << 5;
        cell.set(s);
        (s as f32) / (u32::MAX as f32)
    })
}

const HEAD_BONE_NAMES: [&str; 4] = ["頭", "head", "Head", "あたま"];
const NECK_BONE_NAMES: [&str; 3] = ["首", "neck", "Neck"];

struct FirstPersonHeadPose {
    eye: Vec3,
    target: Vec3,
    head: (usize, Mat4),
    neck: Option<(usize, Mat4)>,
    cpu_skinning: bool,
}

#[derive(Default)]
struct FootSupport {
    probes: Vec<(Vec3, usize)>,
    grants: Vec<usize>,
}

/// Sleep pose input. The render thread writes it every frame while a model sleeps; going through the
/// model lock would wait for that model's background animation and physics step.
pub struct SleepPhaseInput(std::sync::atomic::AtomicU64);

impl SleepPhaseInput {
    const NONE: u64 = u64::MAX;

    pub fn new() -> Self { Self(std::sync::atomic::AtomicU64::new(Self::NONE)) }

    /// A negative or non-finite frame clears the phase.
    pub fn set(&self, frame: f32, arm_weight: f32) {
        let packed = if frame >= 0.0 && frame.is_finite() && arm_weight.is_finite() {
            (u64::from(frame.to_bits()) << 32) | u64::from(arm_weight.clamp(0.0, 1.0).to_bits())
        } else {
            Self::NONE
        };
        self.0.store(packed, std::sync::atomic::Ordering::Relaxed);
    }

    pub fn get(&self) -> Option<(f32, f32)> {
        let packed = self.0.load(std::sync::atomic::Ordering::Relaxed);
        (packed != Self::NONE).then(|| (f32::from_bits((packed >> 32) as u32), f32::from_bits(packed as u32)))
    }
}

/// MMD runtime model.
pub struct MmdModel {
    // 静态数据
    pub name: String,
    pub vertices: Vec<RuntimeVertex>,
    pub indices: Vec<u32>,
    pub weights: Vec<VertexWeight>,
    pub materials: Vec<MmdMaterial>,
    pub submeshes: Vec<SubMesh>,
    pub texture_paths: Vec<String>,
    pub rigid_bodies: Vec<mmd::pmx::rigid_body::RigidBody>,
    pub joints: Vec<mmd::pmx::joint::Joint>,

    // 运行时数据
    pub update_positions: Vec<Vec3>,
    pub update_normals: Vec<Vec3>,
    pub update_uvs: Vec<Vec2>,
    /// JNI/渲染用平铺缓冲区（避免 Vec3/Vec2 内存对齐导致错位）
    pub update_positions_raw: Vec<f32>,
    pub update_normals_raw: Vec<f32>,
    pub update_uvs_raw: Vec<f32>,
    pub sphere_uvs: Vec<f32>,
    foot_terrain_targets: [Vec3; 2],
    foot_terrain_normals: [Vec3; 2],
    foot_terrain_slopes: [glam::Vec2; 2],
    foot_terrain_grounded: [bool; 2],
    foot_terrain_pelvis_allowed: bool,
    plant_crouching_feet: bool,
    foot_terrain_pelvis: f32,
    player_ragdoll: Option<PlayerRagdoll>,
    foot_terrain_offsets: [Vec3; 2],
    foot_terrain_applied: [Vec3; 2],
    foot_lift: [f32; 2],
    sole_probes: Option<[FootSupport; 2]>,

    // 子系统
    pub bone_manager: BoneManager,
    pub morph_manager: MorphManager,

    // 动画层系统（支持多轨并行动画）
    animation_layer_manager: AnimationLayerManager,

    // 头部旋转
    head_angle_x: f32,
    head_angle_y: f32,
    head_angle_z: f32,
    head_bone_cached: Option<usize>, // 缓存头部骨骼索引（避免每帧查找）
    head_bone_searched: bool,        // 是否已搜索过头部骨骼

    // 眼球追踪（看向摄像头）
    eye_angle_x: f32,
    eye_angle_y: f32,
    eye_tracking_enabled: bool,
    eye_bone_left: Option<usize>,  // 缓存左眼骨骼索引
    eye_bone_right: Option<usize>, // 缓存右眼骨骼索引
    eye_max_angle: f32,            // 最大眼球角度（弧度）

    // 自动眨眼
    auto_blink_enabled: bool,
    blink_timer: f32,                 // 当前计时器
    blink_interval: f32,              // 眨眼间隔（秒）
    blink_duration: f32,              // 眨眼持续时间（秒）
    blink_phase: f32,                 // 眨眼进度 0-1（0=督开, 0.5=闭眼, 1=督开）
    is_blinking: bool,                // 是否正在眨眼
    blink_morph_index: Option<usize>, // 缓存眨眼 Morph 索引
    blink_double_pending: bool,       // 是否处于自然双眨眼第二下
    blink_saccade_cooldown: f32,      // 扫视联动眨眼冷却（秒）
    last_eye_angle_x: f32,
    last_eye_angle_y: f32,
    eyelid_closure_morphs: Vec<usize>, // 与眨眼共享眼睑空间的表情 Morph（防止双重合眼）

    debug_logged: bool,

    /// VRM 模型标志（影响坐标系处理）
    is_vrm: bool,
    vrm_runtime_state: Option<Box<VrmModelRuntimeState>>,

    // 模型全局变换
    model_transform: Mat4,
    model_is_gliding: bool,
    item_grips: [once_cell::unsync::OnceCell<Option<(usize, Mat4)>>; 2],
    neutral_pose_bones: Vec<(usize, Quat)>,
    neutral_pose_bones_ready: bool,

    // 物理系统
    physics: Option<MMDPhysics>,
    pub(crate) physics_contact_exclusions: Vec<[usize; 2]>,
    physics_enabled: bool,
    /// 骨骼变换缓冲区（避免每帧堆分配）
    physics_bone_transforms_buf: Vec<Mat4>,
    /// 轻量级程序化乳摇物理（针对未绑定 PMX 胸部刚体的模型）
    breast_physics: Option<BreastPhysics>,
    model_morph_overrides: Vec<(usize, f32)>,
    model_morph_preview: Vec<(usize, f32)>,
    model_morph_drag_preview: Option<(usize, f32)>,
    pub(super) morph_centers: Option<super::morph_centers::MorphCenters>,
    pub(super) alt_morphs: std::sync::OnceLock<Vec<bool>>,
    body_arm_targets: Vec<([usize; 3], Vec3, f32)>,
    body_grab: super::body_grab::BodyGrabState,
    body_pinch: super::body_pinch::BodyPinchState,
    body_sleep_phase: Arc<SleepPhaseInput>,
    body_physics_suspended: bool,
    /// 离线构建的防穿模代理胶囊与顶点掩码数据
    anti_clipping: Option<AntiClippingData>,
    /// 离线构建的动态布料网格拓扑（用于 GPU XPBD 布料解算）
    cloth_mesh: Option<ClothMeshData>,
    garment: Option<Box<super::garment::Garment>>,
    mesh_cloth_excluded_bones: std::collections::HashSet<usize>,
    /// 局部 3D 方块有符号距离场（与 MC 1/16 方块像素对齐的 64^3 网格）
    terrain_sdf: TerrainSdfGrid,
    /// 绑定姿态全局骨骼变换缓存（用于离线构建防穿模数据）
    rest_bone_transforms: Vec<Mat4>,
    /// GPU 代理胶囊每帧打包缓冲区（复用内存）
    gpu_collider_buf: Vec<f32>,

    // 材质可见性控制（用于脱外套等功能）
    material_visible: Vec<bool>,
    user_material_visible: Vec<bool>,

    // GPU 蒙皮数据缓冲区
    /// 骨骼索引（ivec4 格式，每顶点 4 个索引）
    bone_indices: Vec<i32>,
    /// 骨骼权重（vec4 格式，每顶点 4 个权重）
    bone_weights: Vec<f32>,
    /// 原始顶点位置（未蒙皮，用于 GPU 蒙皮）
    original_positions: Vec<f32>,
    /// 原始法线（未蒙皮，用于 GPU 蒙皮）
    original_normals: Vec<f32>,

    // GPU Morph 数据缓冲区
    /// 顶点 Morph 偏移数据（稀疏 CSR：[row_ptr[0..=V], (morph_idx, dx_bits, dy_bits, dz_bits)...]）
    gpu_morph_offsets: Vec<u32>,
    /// Morph 权重数组（用于 GPU）
    gpu_morph_weights: Vec<f32>,
    gpu_morph_bounds: Vec<Vec3>,
    gpu_skin_bounds: Option<Option<super::render_bounds::GpuSkinBounds>>,
    /// 顶点 Morph 索引映射（GPU Morph 索引 -> MorphManager 索引）
    vertex_morph_indices: Vec<usize>,
    /// 顶点 Morph 数量
    vertex_morph_count: usize,
    /// GPU Morph 数据是否已初始化
    gpu_morph_initialized: bool,

    // GPU UV Morph 数据缓冲区
    /// UV Morph 偏移数据（稀疏 CSR：[row_ptr[0..=V], (morph_idx, du_bits, dv_bits)...]）
    gpu_uv_morph_offsets: Vec<u32>,
    /// UV Morph 权重数组（用于 GPU）
    gpu_uv_morph_weights: Vec<f32>,
    /// UV Morph 索引映射（GPU UV Morph 索引 -> MorphManager 索引）
    uv_morph_indices: Vec<usize>,
    /// UV Morph 数量
    uv_morph_count: usize,
    /// GPU UV Morph 数据是否已初始化
    gpu_uv_morph_initialized: bool,

    /// Group/Flip Morph 递归展开后的有效权重缓冲区（每帧复用，避免分配）
    effective_weights_buf: Vec<f32>,

    /// 材质 Morph 结果展平缓存（避免每帧分配）
    material_morph_results_flat_cache: Vec<f32>,

    // VPD 骨骼姿势覆盖（骨骼索引 -> (位移, 旋转)）
    vpd_bone_overrides: HashMap<usize, (Vec3, Quat)>,
    model_touch: Option<(crate::physics::touch_probe::TouchProbe, std::time::Instant)>,
    pub(crate) arrangements: Vec<Arrangement>,
    pub(crate) arrangement_preview: Option<Arrangement>,
    arrangement_rig: ArrangementRig,
    arrangement_pose: Vec<Mat4>,
    arrangement_preview_base: Vec<Mat4>,
    arrangement_affected: Vec<usize>,
    external_ik_overrides: HashMap<String, bool>,

    // ======== 第一人称模式 ========
    /// 第一人称模式是否启用
    first_person_enabled: bool,
    /// 头部骨骼索引缓存（模型加载后计算一次）
    head_bone_index: Option<usize>,
    /// 每个子网格是否属于头部（基于顶点位置自动检测）
    head_submesh_flags: Vec<bool>,
    first_person_hidden_triangles: Vec<u32>,
    /// 头部检测是否已初始化
    head_detection_initialized: bool,
    first_person_head_pose: Option<FirstPersonHeadPose>,
    /// 用户设置的材质可见性备份（进入第一人称前保存，退出时恢复）
    /// 眼睛骨骼索引缓存（両目 > 目 > 左目/右目 > 头部 fallback）
    eye_bone_index: Option<usize>,
    /// 左/右目的索引（用于取中点）
    eye_bone_pair: Option<(usize, usize)>,
    /// Relative eye offset used when a single-eye control bone is implausibly high.
    eye_bone_offset: Vec3,

    // ======== VR 手部模式 ========
    /// VR 手部渲染模式：0=全身, 1=仅左手, 2=仅右手
    vr_hand_mode: u8,
    /// 每个子网格的手部归属标记：0=身体, 1=左手, 2=右手
    hand_submesh_flags: Vec<u8>,
    /// 手部检测是否已初始化
    hand_detection_initialized: bool,
    /// 进入手部模式前的材质可见性备份

    // ======== VR 联动 ========
    /// VR 模式是否启用
    vr_enabled: bool,
    /// VR 追踪数据（3 追踪点 × 7 float = 21）
    vr_tracking_data: [f32; 21],
    /// 结构化 VR 追踪帧（共享 runtime 主通道）
    vr_tracking_frame: Option<VrTrackingFrame>,
    /// VR 手臂 IK 强度 (0.0~1.0)
    vr_ik_strength: f32,
    /// VR IK 求解器（缓存骨骼索引）
    vr_ik_solver: VrIkSolver,
    /// 最新一帧 VR 调试遥测
    vr_debug_state: VrDebugState,
}

impl MmdModel {
    /// 创建空模型
    pub fn new() -> Self {
        Self {
            name: String::new(),
            vertices: Vec::new(),
            indices: Vec::new(),
            weights: Vec::new(),
            materials: Vec::new(),
            submeshes: Vec::new(),
            texture_paths: Vec::new(),
            rigid_bodies: Vec::new(),
            joints: Vec::new(),
            update_positions: Vec::new(),
            update_normals: Vec::new(),
            update_uvs: Vec::new(),
            update_positions_raw: Vec::new(),
            update_normals_raw: Vec::new(),
            update_uvs_raw: Vec::new(),
            sphere_uvs: Vec::new(),
            foot_terrain_targets: [Vec3::ZERO; 2],
            foot_terrain_normals: [Vec3::Y; 2],
            foot_terrain_slopes: [glam::Vec2::ZERO; 2],
            foot_terrain_grounded: [false; 2],
            foot_terrain_pelvis_allowed: false,
            plant_crouching_feet: false,
            foot_terrain_pelvis: 0.0,
            player_ragdoll: None,
            foot_terrain_offsets: [Vec3::ZERO; 2],
            foot_terrain_applied: [Vec3::ZERO; 2],
            foot_lift: [0.0; 2],
            sole_probes: None,
            bone_manager: BoneManager::new(),
            morph_manager: MorphManager::new(),
            animation_layer_manager: AnimationLayerManager::new(4), // 默认4层
            head_angle_x: 0.0,
            head_angle_y: 0.0,
            head_angle_z: 0.0,
            head_bone_cached: None,
            head_bone_searched: false,
            eye_angle_x: 0.0,
            eye_angle_y: 0.0,
            eye_tracking_enabled: false,
            eye_bone_left: None,
            eye_bone_right: None,
            eye_max_angle: 0.35, // 默认约 20 度
            auto_blink_enabled: false,
            blink_timer: 0.0,
            blink_interval: 4.0,  // 默认 4 秒眨一次
            blink_duration: 0.15, // 眨眼持续 0.15 秒
            blink_phase: 0.0,
            is_blinking: false,
            blink_morph_index: None,
            blink_double_pending: false,
            blink_saccade_cooldown: 0.0,
            last_eye_angle_x: 0.0,
            last_eye_angle_y: 0.0,
            eyelid_closure_morphs: Vec::new(),
            debug_logged: false,
            is_vrm: false,
            vrm_runtime_state: None,
            model_transform: Mat4::IDENTITY,
            model_is_gliding: false,
            item_grips: Default::default(),
            neutral_pose_bones: Vec::new(),
            neutral_pose_bones_ready: false,
            physics: None,
            physics_contact_exclusions: Vec::new(),
            physics_enabled: false,
            physics_bone_transforms_buf: Vec::new(),
            breast_physics: None,
            model_morph_overrides: Vec::new(),
            model_morph_preview: Vec::new(),
            model_morph_drag_preview: None,
            morph_centers: None,
            alt_morphs: std::sync::OnceLock::new(),
            body_arm_targets: Vec::new(),
            body_grab: super::body_grab::BodyGrabState::default(),
            body_pinch: super::body_pinch::BodyPinchState::default(),
            body_sleep_phase: Arc::new(SleepPhaseInput::new()),
            body_physics_suspended: false,
            anti_clipping: None,
            cloth_mesh: None,
            garment: None,
            mesh_cloth_excluded_bones: std::collections::HashSet::new(),
            terrain_sdf: TerrainSdfGrid::new(),
            rest_bone_transforms: Vec::new(),
            gpu_collider_buf: Vec::new(),
            material_visible: Vec::new(),
            user_material_visible: Vec::new(),
            bone_indices: Vec::new(),
            bone_weights: Vec::new(),
            original_positions: Vec::new(),
            original_normals: Vec::new(),
            gpu_morph_offsets: Vec::new(),
            gpu_morph_weights: Vec::new(),
            gpu_morph_bounds: Vec::new(),
            gpu_skin_bounds: None,
            vertex_morph_indices: Vec::new(),
            vertex_morph_count: 0,
            gpu_morph_initialized: false,
            gpu_uv_morph_offsets: Vec::new(),
            gpu_uv_morph_weights: Vec::new(),
            uv_morph_indices: Vec::new(),
            uv_morph_count: 0,
            gpu_uv_morph_initialized: false,
            effective_weights_buf: Vec::new(),
            material_morph_results_flat_cache: Vec::new(),
            vpd_bone_overrides: HashMap::new(),
            model_touch: None,
            arrangements: Vec::new(),
            arrangement_preview: None,
            arrangement_rig: ArrangementRig::default(),
            arrangement_pose: Vec::new(),
            arrangement_preview_base: Vec::new(),
            arrangement_affected: Vec::new(),
            external_ik_overrides: HashMap::new(),
            vr_hand_mode: 0,
            hand_submesh_flags: Vec::new(),
            hand_detection_initialized: false,
            vr_enabled: false,
            vr_tracking_data: [0.0; 21],
            vr_tracking_frame: None,
            vr_ik_strength: 1.0,
            vr_ik_solver: VrIkSolver::new(),
            vr_debug_state: VrDebugState::default(),
            first_person_enabled: false,
            head_bone_index: None,
            head_submesh_flags: Vec::new(),
            first_person_hidden_triangles: Vec::new(),
            head_detection_initialized: false,
            first_person_head_pose: None,
            eye_bone_index: None,
            eye_bone_pair: None,
            eye_bone_offset: Vec3::ZERO,
        }
    }

    /// 获取顶点数量
    pub fn vertex_count(&self) -> usize {
        self.vertices.len()
    }

    /// 获取索引数量
    pub fn index_count(&self) -> usize {
        self.indices.len()
    }

    /// 获取材质数量
    pub fn material_count(&self) -> usize {
        self.materials.len()
    }

    /// 获取子网格数量
    pub fn submesh_count(&self) -> usize {
        self.submeshes.len()
    }

    pub(crate) fn tracked_head_bone_index(&self) -> Option<usize> {
        self.head_bone_index
    }

    pub(crate) fn replace_material_visibility(&mut self, visible: Vec<bool>) {
        self.material_visible = visible;
    }

    pub(crate) fn user_material_visibility_snapshot(&self) -> Vec<bool> {
        normalized_material_visibility(&self.user_material_visible, self.material_count())
    }

    fn refresh_effective_material_visibility(&mut self) {
        let user_visible = self.user_material_visibility_snapshot();
        self.replace_material_visibility(user_visible);

        if self.first_person_enabled {
            self.apply_first_person_material_mask();
        }
        if self.vr_hand_mode != 0 {
            self.apply_vr_hand_material_mask();
        }
    }

    fn set_user_material_visibility(&mut self, visible: Vec<bool>) {
        self.user_material_visible =
            normalized_material_visibility(&visible, self.material_count());
        self.refresh_effective_material_visibility();
    }

    pub(crate) fn build_first_person_heuristic_masks(
        &mut self,
        baseline_visible: &[bool],
    ) -> (Vec<bool>, Vec<bool>) {
        let (head_materials, body_materials) = self.classify_head_materials();
        let mut mirror_visible_materials = baseline_visible.to_vec();
        if mirror_visible_materials.len() != self.material_count() {
            mirror_visible_materials = vec![true; self.material_count()];
        }

        let mut hmd_visible_materials = mirror_visible_materials.clone();
        for material_id in head_materials {
            if !body_materials.contains(&material_id) && material_id < hmd_visible_materials.len() {
                hmd_visible_materials[material_id] = false;
            }
        }

        (hmd_visible_materials, mirror_visible_materials)
    }

    fn apply_first_person_material_mask(&mut self) {
        let (head_materials, body_materials) = self.classify_head_materials();
        let mut hidden_count = 0;
        for material_id in head_materials {
            if body_materials.contains(&material_id) || material_id >= self.material_visible.len() {
                continue;
            }
            self.material_visible[material_id] = false;
            hidden_count += 1;
        }
        log::info!(
            "First person material mask applied: hidden_materials={}, head_submeshes={}",
            hidden_count,
            self.head_submesh_flags.iter().filter(|&&x| x).count()
        );
    }

    fn apply_vr_hand_material_mask(&mut self) {
        if self.vr_hand_mode == 0 {
            return;
        }

        if !self.hand_detection_initialized {
            self.init_hand_detection();
        }

        let mut hand_mat_ids = std::collections::HashSet::new();
        for (i, &flag) in self.hand_submesh_flags.iter().enumerate() {
            if flag == self.vr_hand_mode && i < self.submeshes.len() {
                hand_mat_ids.insert(self.submeshes[i].material_id as usize);
            }
        }

        for (i, vis) in self.material_visible.iter_mut().enumerate() {
            *vis = *vis && hand_mat_ids.contains(&i);
        }
    }

    pub(crate) fn classify_head_materials(&mut self) -> (HashSet<usize>, HashSet<usize>) {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        let mut head_materials = HashSet::new();
        let mut body_materials = HashSet::new();
        for (index, submesh) in self.submeshes.iter().enumerate() {
            let material_id = submesh.material_id.max(0) as usize;
            if index < self.head_submesh_flags.len() && self.head_submesh_flags[index] {
                head_materials.insert(material_id);
            } else {
                body_materials.insert(material_id);
            }
        }

        (head_materials, body_materials)
    }

    pub fn initialize_vrm_runtime(&mut self, extensions: VrmExtensions) {
        if !self.is_vrm {
            return;
        }

        let mut runtime_state = VrmModelRuntimeState::new(self, extensions);
        runtime_state.initialize_output(self);
        self.vrm_runtime_state = Some(Box::new(runtime_state));
    }

    pub fn set_vrm_runtime_input(&mut self, input: VrmRuntimeInput) {
        self.first_person_enabled = input.first_person;
        if let Some(runtime_state) = self.vrm_runtime_state.as_mut() {
            runtime_state.input = input;
        }
    }

    pub fn vrm_runtime_output(&self) -> Option<&VrmRuntimeOutput> {
        self.vrm_runtime_state
            .as_deref()
            .map(|runtime_state| &runtime_state.output)
    }

    fn with_vrm_runtime_state<R>(
        &mut self,
        f: impl FnOnce(&mut Self, &mut VrmModelRuntimeState) -> R,
    ) -> Option<R> {
        let mut runtime_state = self.vrm_runtime_state.take()?;
        let result = f(self, &mut runtime_state);
        self.vrm_runtime_state = Some(runtime_state);
        Some(result)
    }

    pub fn apply_vr_tracking_input(
        &mut self,
        tracking: Option<VrmTrackingInput>,
        hand_calibration: HandTrackingCalibration,
        arm_ik_calibration: ArmIkCalibration,
        body_calibration: BodyTrackingCalibration,
    ) {
        let Some(frame) = resolve_tracking_frame_for_model(
            self,
            tracking,
            hand_calibration,
            arm_ik_calibration,
            body_calibration,
        ) else {
            self.set_vr_enabled(false);
            self.set_vr_tracking_frame(None);
            return;
        };

        self.set_vr_enabled(true);
        self.set_vr_tracking_frame(Some(frame));
    }

    pub fn apply_java_vr_tracking_input_packet(&mut self, tracking_packet: &[f32]) {
        if tracking_packet.len() != 21 {
            return;
        }

        let mut packet = [0.0f32; 21];
        packet.copy_from_slice(tracking_packet);

        let current_strength = self.vr_ik_strength;
        let hand_calibration = if self.is_vrm {
            vrm_controller_hand_tracking_calibration()
        } else {
            pmx_controller_hand_tracking_calibration()
        };
        let tracking = java_tracking_input_from_packet(&packet);
        let Some(mut frame) = resolve_java_tracking_frame_for_model(
            self,
            Some(tracking),
            hand_calibration,
            ArmIkCalibration::default(),
            BodyTrackingCalibration::default(),
        ) else {
            self.set_vr_enabled(false);
            self.set_vr_tracking_frame(None);
            return;
        };

        let defaults = frame.body_calibration;
        let calibration = vivecraft_body_tracking_calibration();
        frame.body_calibration = BodyTrackingCalibration {
            head_rest_anchor_model: defaults.head_rest_anchor_model,
            shoulder_width_model: defaults.shoulder_width_model,
            shoulder_depth_model: defaults.shoulder_depth_model,
            body_yaw_follow_gain: calibration.body_yaw_follow_gain,
            horizontal_translation_follow_gain: calibration.horizontal_translation_follow_gain,
            vertical_translation_follow_gain: calibration.vertical_translation_follow_gain,
            body_translation_clamp_model: calibration.body_translation_clamp_model,
            shoulder_follow_gain: calibration.shoulder_follow_gain,
        };

        self.set_vr_enabled(true);
        self.set_vr_tracking_frame(Some(frame));
        self.set_vr_ik_strength(current_strength);
    }

    // ========== 材质可见性控制 ==========

    /// 初始化材质可见性（默认全部可见）
    pub fn init_material_visibility(&mut self) {
        let visible = vec![true; self.materials.len()];
        self.user_material_visible = visible.clone();
        self.material_visible = visible;
    }

    /// 获取材质是否可见
    pub fn is_material_visible(&self, index: usize) -> bool {
        self.material_visible.get(index).copied().unwrap_or(true)
    }

    /// 设置材质可见性
    pub fn set_material_visible(&mut self, index: usize, visible: bool) {
        self.user_material_visible =
            normalized_material_visibility(&self.user_material_visible, self.material_count());
        if index < self.user_material_visible.len() {
            self.user_material_visible[index] = visible;
            self.refresh_effective_material_visibility();
        }
    }

    /// 根据材质名称设置可见性（支持部分匹配）
    pub fn set_material_visible_by_name(&mut self, name: &str, visible: bool) -> usize {
        let mut count = 0;
        self.user_material_visible =
            normalized_material_visibility(&self.user_material_visible, self.material_count());
        for (i, mat) in self.materials.iter().enumerate() {
            if mat.name.contains(name) {
                if i < self.user_material_visible.len() {
                    self.user_material_visible[i] = visible;
                    count += 1;
                }
            }
        }
        if count > 0 {
            self.refresh_effective_material_visibility();
        }
        count
    }

    /// 设置所有材质可见性
    pub fn set_all_materials_visible(&mut self, visible: bool) {
        self.set_user_material_visibility(vec![visible; self.material_count()]);
    }

    /// 获取材质名称
    pub fn get_material_name(&self, index: usize) -> Option<&str> {
        self.materials.get(index).map(|m| m.name.as_str())
    }

    /// 获取所有材质名称列表
    pub fn get_material_names(&self) -> Vec<String> {
        self.materials.iter().map(|m| m.name.clone()).collect()
    }

    // ========== 第一人称模式 ==========

    /// 初始化头部检测（模型加载后调用一次）
    /// 基于顶点位置判断：颈部骨骼 Y 坐标以上的子网格标记为头部
    pub fn init_head_detection(&mut self) {
        if self.head_detection_initialized {
            return;
        }
        self.head_detection_initialized = true;

        // 1. 查找头部骨骼（眼睛骨骼 fallback 用）
        self.head_bone_index = None;
        for name in &HEAD_BONE_NAMES {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.head_bone_index = Some(idx);
                break;
            }
        }

        // 2. 确定颈部分界线 Y 坐标（优先颈部骨骼，fallback 到头部骨骼）
        let mut neck_y: Option<f32> = None;
        for name in &NECK_BONE_NAMES {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                if let Some(bone) = self.bone_manager.get_bone(idx) {
                    neck_y = Some(bone.initial_position.y);
                    log::info!(
                        "第一人称分界线: 使用颈部骨骼 '{}' Y={:.2}",
                        name,
                        bone.initial_position.y
                    );
                }
                break;
            }
        }
        if neck_y.is_none() {
            if let Some(idx) = self.head_bone_index {
                if let Some(bone) = self.bone_manager.get_bone(idx) {
                    neck_y = Some(bone.initial_position.y);
                    log::info!(
                        "第一人称分界线: 颈部骨骼未找到，fallback 到头部骨骼 Y={:.2}",
                        bone.initial_position.y
                    );
                }
            }
        }

        let cutoff_y = match neck_y {
            Some(y) => y,
            None => {
                log::warn!("颈部/头部骨骼均未找到，第一人称头部隐藏不可用");
                self.head_submesh_flags = vec![false; self.submeshes.len()];
                return;
            }
        };

        // 3. 对每个子网格，按顶点位置判断是否在脖子以上
        self.head_submesh_flags = Vec::with_capacity(self.submeshes.len());
        let head_weights = self.head_bone_index.filter(|_| !self.is_vrm).map(|head| {
            let driven = self.bone_manager.driven_by(&[head]);
            let weight = |bone: i32| f32::from(driven.get(bone as usize).copied().unwrap_or(false));
            self.weights.iter().map(|binding| match binding {
                VertexWeight::Bdef1 { bone } => weight(*bone),
                VertexWeight::Bdef2 { bones, weight: w } | VertexWeight::Sdef { bones, weight: w, .. } =>
                    weight(bones[0]) * w + weight(bones[1]) * (1.0 - w),
                VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } =>
                    bones.iter().zip(weights).map(|(&bone, &w)| weight(bone) * w).sum(),
            }).collect::<Vec<f32>>()
        });

        for submesh in &self.submeshes {
            let begin = submesh.begin_index as usize;
            let count = submesh.index_count as usize;

            if count == 0 {
                self.head_submesh_flags.push(false);
                continue;
            }

            let mut above_count: usize = 0;
            let mut total_count: usize = 0;

            for idx_offset in 0..count {
                let index_pos = begin + idx_offset;
                if index_pos >= self.indices.len() {
                    break;
                }
                let vertex_idx = self.indices[index_pos] as usize;
                if vertex_idx >= self.vertices.len() {
                    continue;
                }

                total_count += 1;
                if self.vertices[vertex_idx].position.y >= cutoff_y {
                    above_count += 1;
                }
            }

            let ratio = if total_count > 0 {
                above_count as f32 / total_count as f32
            } else {
                0.0
            };
            let mut is_head = ratio > 0.5;
            if let (Some(weights), Some(indices)) = (&head_weights, self.indices.get(begin..begin + count)) {
                let start = self.first_person_hidden_triangles.len();
                for (triangle, vertices) in indices.chunks_exact(3).enumerate() {
                    let head_weight: f32 = vertices.iter().filter_map(|&v| weights.get(v as usize)).sum();
                    if head_weight >= 1.5 {
                        self.first_person_hidden_triangles.push((begin + triangle * 3) as u32);
                    }
                }
                let hidden = self.first_person_hidden_triangles.len() - start;
                if hidden > 0 {
                    is_head = hidden * 3 == count;
                    if is_head {
                        // Entire PMX materials are already handled by the material mask.
                        self.first_person_hidden_triangles.truncate(start);
                    }
                }
            }
            self.head_submesh_flags.push(is_head);

            let mat_name = self
                .materials
                .get(submesh.material_id as usize)
                .map(|m| m.name.as_str())
                .unwrap_or("?");
            if is_head {
                log::info!(
                    "  [HEAD] submesh={}, material={}, 脖子以上顶点={:.1}%",
                    self.head_submesh_flags.len() - 1,
                    mat_name,
                    ratio * 100.0
                );
            } else if ratio > 0.1 {
                log::info!(
                    "  [BODY] submesh={}, material={}, 脖子以上顶点={:.1}%",
                    self.head_submesh_flags.len() - 1,
                    mat_name,
                    ratio * 100.0
                );
            }
        }

        // Prefer the two eye anchors. MMD's 両目 is often an animation handle above the head.
        let left_names = [
            "左目", "eye_L", "Eye_L", "LeftEye", "left_eye", "Left_Eye", "eyeL", "EyeL",
            "左眼", "L_Eye", "eye.L", "Eye.L",
        ];
        let right_names = [
            "右目", "eye_R", "Eye_R", "RightEye", "right_eye", "Right_Eye", "eyeR", "EyeR",
            "右眼", "R_Eye", "eye.R", "Eye.R",
        ];
        self.eye_bone_index = None;
        self.eye_bone_pair = None;
        self.eye_bone_offset = Vec3::ZERO;

        let left_idx = left_names.iter().find_map(|name| self.bone_manager.find_bone_by_name(name));
        let right_idx = right_names.iter().find_map(|name| self.bone_manager.find_bone_by_name(name));
        match (left_idx, right_idx) {
            (Some(left), Some(right)) => {
                self.eye_bone_pair = Some((left, right));
                log::info!("眼睛骨骼检测: 使用左目({left})+右目({right})中点");
            }
            (Some(index), None) | (None, Some(index)) => {
                self.eye_bone_index = Some(index);
                log::info!("眼睛骨骼检测: 使用单侧眼骨骼({index})");
            }
            (None, None) => {
                let single_eye_names = ["両目", "目", "eye", "Eye", "Eyes", "eyes"];
                let single_eye = single_eye_names.iter()
                    .find_map(|name| self.bone_manager.find_bone_by_name(name));
                let head_position = self.head_bone_index
                    .and_then(|index| self.bone_manager.get_bone(index))
                    .map(|bone| bone.initial_position);

                if let Some(index) = single_eye {
                    let eye_position = self.bone_manager.get_bone(index).map(|bone| bone.initial_position);
                    let floating_control = eye_position.zip(head_position)
                        .map(|(eye, head)| eye.y - head.y > 2.2)
                        .unwrap_or(false);
                    if floating_control {
                        if let Some(head_index) = self.head_bone_index {
                            self.eye_bone_index = Some(head_index);
                            self.eye_bone_offset = Vec3::new(0.0, 0.9, -0.35);
                            log::warn!("眼睛骨骼检测: 单眼骨骼({index})高于头部，使用头部估算眼位");
                        } else {
                            self.eye_bone_index = Some(index);
                        }
                    } else {
                        self.eye_bone_index = Some(index);
                    }
                } else {
                    log::info!("眼睛骨骼检测: 未找到眼睛骨骼，保留既有相机锚点回退逻辑");
                }
            }
        }
    }

    pub(crate) fn first_person_indices_bytes(&mut self) -> usize {
        self.init_head_detection();
        if self.first_person_hidden_triangles.is_empty() { 0 } else { self.indices.len() * 4 }
    }

    pub(crate) fn write_first_person_indices(&self, output: &mut [u8]) {
        for (dst, index) in output.chunks_exact_mut(4).zip(&self.indices) {
            dst.copy_from_slice(&index.to_ne_bytes());
        }
        // Retain all draw ranges and transparent primitive order. A collapsed
        // triangle produces no fragments in either the body or outline pass.
        for &index in &self.first_person_hidden_triangles {
            let offset = index as usize * 4;
            let first = self.indices[index as usize].to_ne_bytes();
            output[offset + 4..offset + 8].copy_from_slice(&first);
            output[offset + 8..offset + 12].copy_from_slice(&first);
        }
    }

    /// 设置第一人称模式
    /// 启用时只生成临时有效遮罩，用户材质配置不被覆盖。
    pub fn set_first_person_mode(&mut self, enabled: bool) {
        if self.first_person_enabled == enabled {
            return;
        }

        if !enabled {
            self.constrain_first_person_eye(None, false);
        }
        self.first_person_enabled = enabled;
        if let Some(mut runtime_state) = self.vrm_runtime_state.take() {
            runtime_state.input.first_person = enabled;
            runtime_state.refresh_output(self);
            self.vrm_runtime_state = Some(runtime_state);
            return;
        }

        self.refresh_effective_material_visibility();
    }

    /// 获取第一人称模式是否启用
    pub fn is_first_person_enabled(&self) -> bool {
        self.first_person_enabled
    }

    /// 获取头部骨骼的初始 Y 坐标（静态休息姿势，用于相机高度）
    /// 返回值为模型局部空间的 Y 坐标
    pub fn get_head_bone_rest_position_y(&mut self) -> f32 {
        // 确保头部检测已初始化
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        match self.head_bone_index {
            Some(idx) => {
                if let Some(bone) = self.bone_manager.get_bone(idx) {
                    bone.initial_position.y
                } else {
                    0.0
                }
            }
            None => 0.0,
        }
    }

    /// 获取眼睛骨骼的当前动画位置（模型局部空间）
    /// 每帧调用，返回经过动画/物理更新后的实时位置 [x, y, z]
    /// 用于第一人称模式下的相机跟踪
    pub fn get_eye_bone_animated_position(&mut self) -> Vec3 {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        // 优先使用左右眼中点
        if let Some((left, right)) = self.eye_bone_pair {
            let left_pos = self
                .bone_manager
                .get_bone(left)
                .map(|b| b.position())
                .unwrap_or(Vec3::ZERO);
            let right_pos = self
                .bone_manager
                .get_bone(right)
                .map(|b| b.position())
                .unwrap_or(Vec3::ZERO);
            return (left_pos + right_pos) * 0.5;
        }

        // 单一眼睛骨骼
        if let Some(idx) = self.eye_bone_index {
            return self.bone_manager.get_bone(idx)
                .map(|bone| bone.local_to_world.transform_point3(self.eye_bone_offset))
                .unwrap_or(Vec3::ZERO);
        }

        Vec3::ZERO
    }

    pub(crate) fn unconstrained_eye_position(&mut self) -> Vec3 {
        if let Some(pose) = &self.first_person_head_pose {
            pose.eye
        } else {
            self.get_eye_bone_animated_position()
        }
    }

    pub(crate) fn constrain_first_person_eye(&mut self, target: Option<Vec3>, cpu_skinning: bool) -> bool {
        let target = target.filter(|target| target.is_finite() && self.first_person_enabled && !self.vr_enabled);
        if let (Some(target), Some(previous)) = (target, &self.first_person_head_pose) {
            if previous.target.abs_diff_eq(target, 1e-5) {
                return false;
            }
        }

        let previous = self.first_person_head_pose.take();
        if let Some(pose) = &previous {
            if let Some((neck, transform)) = pose.neck {
                self.bone_manager.override_render_transform(neck, transform);
            }
            self.bone_manager.override_render_transform(pose.head.0, pose.head.1);
        }

        if let Some(target) = target {
            self.solve_first_person_head(target, cpu_skinning);
        }
        if previous.is_none() && self.first_person_head_pose.is_none() {
            return false;
        }
        self.end_animation();
        self.with_vrm_runtime_state(|model, runtime| runtime.refresh_output(model));
        if cpu_skinning || previous.is_some_and(|pose| pose.cpu_skinning) {
            self.update();
        }
        true
    }

    fn solve_first_person_head(&mut self, target: Vec3, cpu_skinning: bool) {
        let eye = self.get_eye_bone_animated_position();
        let Some(head) = self.head_bone_index else { return; };
        let tracked = self.eye_bone_pair.map_or_else(
            || self.eye_bone_index.is_some_and(|eye| self.bone_manager.is_in_chain(eye, head)),
            |(left, right)| self.bone_manager.is_in_chain(left, head) && self.bone_manager.is_in_chain(right, head),
        );
        if !tracked || !eye.is_finite() || eye.abs_diff_eq(target, 1e-5) {
            return;
        }

        let head_transform = self.bone_manager.get_global_transform(head);
        let head_position = head_transform.w_axis.truncate();
        let neck = NECK_BONE_NAMES.iter().find_map(|name| self.bone_manager.find_bone_by_name(name))
            .filter(|&neck| neck != head && self.bone_manager.is_in_chain(head, neck))
            .map(|neck| (neck, self.bone_manager.get_global_transform(neck)));
        if let Some((neck, transform)) = neck {
            let pivot = transform.w_axis.truncate();
            if let (Some(from), Some(to)) = ((eye - pivot).try_normalize(), (target - pivot).try_normalize()) {
                let turn = Quat::from_rotation_arc(from, to);
                let angle = from.dot(to).clamp(-1.0, 1.0).acos();
                let turn = Quat::IDENTITY.slerp(turn, (0.45 / angle.max(0.45)).min(1.0));
                let rotated = Mat4::from_translation(pivot) * Mat4::from_quat(turn)
                    * Mat4::from_translation(-pivot) * transform;
                self.bone_manager.override_render_transform(neck, rotated);
            }
        }

        // Retain the authored gaze. Let the neck bend before using limited head travel
        // for the residual, so distant targets cannot pull the head off its chain.
        let bent_head = self.bone_manager.get_global_transform(head).w_axis.truncate();
        let eye_from_head = eye - head_position;
        let neck_length = neck.map_or(0.0, |(_, transform)| head_position.distance(transform.w_axis.truncate()));
        let travel = (neck_length * 1.5).max(eye_from_head.length());
        let remaining = (target - bent_head - eye_from_head).clamp_length_max(travel);
        let mut solved_head = head_transform;
        solved_head.w_axis = (bent_head + remaining).extend(1.0);
        self.bone_manager.override_render_transform(head, solved_head);
        self.first_person_head_pose = Some(FirstPersonHeadPose {
            eye, target, head: (head, head_transform), neck, cpu_skinning,
        });
    }

    pub fn current_head_rotation(&mut self) -> Quat {
        if !self.head_detection_initialized {
            self.init_head_detection();
        }

        self.head_bone_index
            .map(|index| Quat::from_mat4(&self.bone_manager.get_global_transform(index)))
            .map(|rotation| {
                if rotation.length_squared() > 1e-6 {
                    rotation.normalize()
                } else {
                    Quat::IDENTITY
                }
            })
            .unwrap_or(Quat::IDENTITY)
    }

    /// 初始化动画状态
    pub fn initialize_animation(&mut self) {
        self.bone_manager.reset_all_transforms();
        self.morph_manager.reset_all_weights();
    }

    /// 开始动画帧
    pub fn begin_animation(&mut self) {
        self.first_person_head_pose = None;
        self.bone_manager.begin_update();
        self.morph_manager.begin_animation_frame();
    }

    /// 结束动画帧
    pub fn end_animation(&mut self) {
        self.bone_manager.end_update();
    }

    /// 更新 Morph 动画
    pub fn update_morph_animation(&mut self) {
        // 先将 update_positions 重置为原始顶点位置（因为 apply_morphs 是累加操作）
        for (i, vertex) in self.vertices.iter().enumerate() {
            if i < self.update_positions.len() {
                self.update_positions[i] = vertex.position;
            }
        }
        // 应用所有 Morph 变形（顶点/骨骼/材质/UV/Group）
        self.morph_manager
            .apply_morphs(&mut self.bone_manager, &mut self.update_positions);

        // 将 UV Morph 偏移应用到 UV 缓冲区
        let uv_deltas = self.morph_manager.get_uv_morph_deltas();
        if !uv_deltas.is_empty() {
            for (i, vertex) in self.vertices.iter().enumerate() {
                if i < self.update_uvs.len() && i < uv_deltas.len() {
                    self.update_uvs[i] = vertex.uv + uv_deltas[i];
                }
            }
        }
    }

    /// 更新骨骼动画（物理前/后）
    pub fn update_node_animation(&mut self, after_physics: bool) {
        self.bone_manager.update_transforms(after_physics);
    }

    /// 更新顶点（蒙皮计算）- 使用 rayon 并行加速
    pub fn update(&mut self) {
        // 准备 CPU 蒙皮轻量级防穿模数据（在借用 bone_matrices 前完成打包，与 GPU compute_skinning 保持一致）
        let run_anti_clip = !self.is_vrm
            && !self.body_physics_suspended
            && self.physics_enabled
            && self.anti_clipping.is_some()
            && crate::physics::config::get_config().anti_clipping_enabled;
        if run_anti_clip {
            self.pack_anti_clipping_colliders();
        } else {
            self.gpu_collider_buf.clear();
        }

        let bone_matrices = self.bone_manager.get_skinning_matrices();
        let vertex_count = self.vertices.len();
        let raw_len = vertex_count * 3;

        if self.update_positions_raw.len() != raw_len {
            self.update_positions_raw.resize(raw_len, 0.0);
        }
        if self.update_normals_raw.len() != raw_len {
            self.update_normals_raw.resize(raw_len, 0.0);
        }
        if self.update_uvs_raw.len() != self.update_uvs.len() * 2 {
            self.update_uvs_raw.resize(self.update_uvs.len() * 2, 0.0);
        }

        // UV 拷贝（并行）
        self.update_uvs_raw
            .par_chunks_mut(2)
            .zip(self.update_uvs.par_iter())
            .for_each(|(chunk, uv)| {
                chunk[0] = uv.x;
                chunk[1] = uv.y;
            });

        // 并行蒙皮计算
        let vertices = &self.vertices;
        let weights = &self.weights;
        let packed_colliders: &[f32] = if run_anti_clip {
            &self.gpu_collider_buf
        } else {
            &[]
        };
        let vertex_masks: Option<&[u32]> = if run_anti_clip && !packed_colliders.is_empty() {
            self.anti_clipping.as_ref().map(|a| a.vertex_masks())
        } else {
            None
        };

        let pinch_uniforms = self.body_pinch.active_or_touch_uniforms(&self.bone_manager);

        // 将输出切片分块，每个顶点对应 3 个 f32
        let pos_raw = &mut self.update_positions_raw;
        let norm_raw = &mut self.update_normals_raw;
        let positions = &self.update_positions;
        let normals = &mut self.update_normals;

        // 并行计算所有顶点（使用已应用 Morph 的 update_positions）
        positions
            .par_iter()
            .enumerate()
            .zip(normals.par_iter_mut())
            .zip(pos_raw.par_chunks_mut(3))
            .zip(norm_raw.par_chunks_mut(3))
            .zip(vertices.par_iter())
            .zip(weights.par_iter())
            .for_each(
                |((((((vid, morph_position), norm_out), pos_chunk), norm_chunk), vertex), weight)| {
                    // Keep the morphed input for repeat skinning after a camera pose correction.
                    let (mut pos, mut norm) = compute_vertex_skinning(
                        *morph_position,
                        vertex.normal,
                        weight,
                        &bone_matrices,
                    );

                    if let Some(masks) = vertex_masks {
                        if let Some(&mask) = masks.get(vid) {
                            if mask != 0 {
                                pos = AntiClippingData::apply_cpu_vertex_projection(
                                    pos,
                                    norm,
                                    mask,
                                    packed_colliders,
                                );
                            }
                        }
                    }

                    if let Some(ref pinch) = pinch_uniforms {
                        super::body_pinch::deform_vertex(&mut pos, &mut norm, pinch);
                    }

                    *norm_out = norm;

                    pos_chunk[0] = pos.x;
                    pos_chunk[1] = pos.y;
                    pos_chunk[2] = pos.z;
                    norm_chunk[0] = norm.x;
                    norm_chunk[1] = norm.y;
                    norm_chunk[2] = norm.z;
                },
            );

        // 调试日志（只在首次执行）
        if !self.debug_logged {
            self.debug_logged = true;
            log::info!(
                "MMD Debug: vertex_count={}, pos_raw_len={}, uv_raw_len={} (rayon并行蒙皮)",
                vertex_count,
                self.update_positions_raw.len(),
                self.update_uvs_raw.len(),
            );
        }
    }

    /// 完整动画更新流程
    pub fn update_all_animation(&mut self, vmd: Option<&VmdAnimation>, frame: f32, _elapsed: f32) {
        self.begin_animation();

        if let Some(animation) = vmd {
            animation.evaluate(frame, &mut self.bone_manager, &mut self.morph_manager);
        }

        self.animation_layer_manager.record_animation_pose(&self.bone_manager);
        // 应用头部旋转
        self.apply_head_rotation();

        self.update_morph_animation();
        self.update_node_animation(false);
        self.update_node_animation(true);

        self.end_animation();
        self.update();
    }

    /// 设置指定层的动画（新版多动画层接口）
    pub fn set_layer_animation(&mut self, layer_id: usize, animation: Option<Arc<VmdAnimation>>) {
        // 如果这是第一个层且设置了动画，先评估第一帧
        // 避免骨骼瞬间回到 T-pose 导致物理系统异常
        if layer_id == 0 {
            if let Some(ref anim) = animation {
                self.initialize_animation();
                self.begin_animation();
                anim.evaluate(0.0, &mut self.bone_manager, &mut self.morph_manager);
                self.animation_layer_manager.record_animation_pose(&self.bone_manager);
                self.update_node_animation(false);
                self.update_node_animation(true);
                self.end_animation();
            }
        }

        self.animation_layer_manager
            .set_layer_animation(layer_id, animation);
    }

    /// 播放指定层的动画
    pub fn play_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.play_layer(layer_id);
    }

    /// 停止指定层的动画
    pub fn stop_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.stop_layer(layer_id);
    }

    /// 暂停指定层的动画
    pub fn pause_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.pause_layer(layer_id);
    }

    /// 恢复指定层的动画
    pub fn resume_layer(&mut self, layer_id: usize) {
        self.animation_layer_manager.resume_layer(layer_id);
    }

    /// 设置层权重
    pub fn set_layer_weight(&mut self, layer_id: usize, weight: f32) {
        self.animation_layer_manager
            .set_layer_weight(layer_id, weight);
    }

    /// 设置层播放速度
    pub fn set_layer_speed(&mut self, layer_id: usize, speed: f32) {
        self.animation_layer_manager
            .set_layer_speed(layer_id, speed);
    }

    /// 设置层是否循环播放
    pub fn set_layer_loop(&mut self, layer_id: usize, loop_play: bool) {
        self.animation_layer_manager
            .set_layer_loop(layer_id, loop_play);
    }

    /// 跳转到指定帧
    pub fn seek_layer(&mut self, layer_id: usize, frame: f32) {
        self.animation_layer_manager.seek_layer(layer_id, frame);
    }

    pub fn get_layer_current_frame(&self, layer_id: usize) -> f32 {
        self.animation_layer_manager
            .get_layer(layer_id)
            .map_or(0.0, |layer| layer.current_frame())
    }

    pub fn locomotion_phase(&self) -> f32 {
        self.animation_layer_manager.get_layer(0).map_or(0.0, |layer| {
            (layer.current_frame() / layer.max_frame().max(1) as f32).rem_euclid(1.0)
        })
    }

    pub fn set_locomotion(&mut self, phase: f32, speed: f32) {
        if speed.is_finite() {
            self.set_layer_speed(0, speed.clamp(0.65, 1.65));
        }
        if (0.0..1.0).contains(&phase) {
            self.seek_layer(0, phase * self.get_layer_max_frame(0) as f32);
        }
    }

    /// 设置层淡入淡出时间
    pub fn set_layer_fade_times(&mut self, layer_id: usize, fade_in: f32, fade_out: f32) {
        self.animation_layer_manager
            .set_layer_fade_times(layer_id, fade_in, fade_out);
    }

    /// 在求解 IK 和物理之前混合局部骨骼姿态，让蒙皮和挂载读取相同的姿态。
    pub fn transition_layer_to(
        &mut self,
        layer_id: usize,
        animation: Option<Arc<VmdAnimation>>,
        transition_time: f32,
    ) {
        self.animation_layer_manager.transition_layer_to(
            layer_id,
            animation,
            transition_time,
            &self.bone_manager,
            &self.morph_manager,
        );
    }

    /// 获取指定层的最大帧数
    pub fn get_layer_max_frame(&self, layer_id: usize) -> u32 {
        self.animation_layer_manager
            .get_layer(layer_id)
            .map(|l| l.max_frame())
            .unwrap_or(0)
    }

    /// 检测层动画是否播放完毕
    pub fn is_layer_finished(&self, layer_id: usize) -> bool {
        self.animation_layer_manager.is_layer_finished(layer_id)
    }

    pub fn has_animation_transition(&self) -> bool {
        self.animation_layer_manager.has_transition()
    }

    /// 按根骨骼名设置层的骨骼遮罩（仅影响该骨骼及其子孙）
    pub fn set_layer_bone_mask_by_name(
        &mut self,
        layer_id: usize,
        root_bone_name: Option<&str>,
    ) -> bool {
        let mask = match root_bone_name {
            Some(name) => {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    Some(self.bone_manager.collect_descendants(idx))
                } else {
                    return false;
                }
            }
            None => None,
        };
        if let Some(layer) = self.animation_layer_manager.get_layer_mut(layer_id) {
            layer.set_bone_mask(mask);
            true
        } else {
            false
        }
    }

    /// 按根骨骼名设置层的骨骼排除集（该骨骼及其子孙不受动画影响）
    pub fn set_layer_bone_exclude_by_name(
        &mut self,
        layer_id: usize,
        root_bone_name: Option<&str>,
    ) -> bool {
        let exclude = match root_bone_name {
            Some(name) => {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    Some(self.bone_manager.collect_descendants(idx))
                } else {
                    return false;
                }
            }
            None => None,
        };
        if let Some(layer) = self.animation_layer_manager.get_layer_mut(layer_id) {
            layer.set_bone_exclude(exclude);
            true
        } else {
            false
        }
    }

    /// 获取所有活跃层中的最大帧数
    pub fn get_max_frame(&self) -> u32 {
        (0..self.animation_layer_manager.layer_count())
            .map(|i| self.get_layer_max_frame(i))
            .max()
            .unwrap_or(0)
    }

    /// 更新动画（每帧调用）- 多动画层版本（CPU蒙皮模式）
    #[allow(unreachable_code)]
    pub fn tick_animation(&mut self, elapsed: f32) {
        self.tick_animation_internal(elapsed, true, 0.0);
        return;
        // 更新所有动画层
        self.animation_layer_manager.update(elapsed);

        // 执行动画更新
        self.begin_animation();

        // 评估所有层并混合结果
        self.animation_layer_manager
            .evaluate_normalized(&mut self.bone_manager, &mut self.morph_manager);

        // 应用 VPD 骨骼姿势覆盖（在动画评估后）
        self.apply_vpd_bone_overrides();

        // 自动眨眼
        self.update_auto_blink(elapsed);

        // VR 模式下跳过普通头部旋转，由 VR IK 接管
        if !self.vr_enabled {
            self.apply_head_rotation();
        }
        self.update_morph_animation();

        // 骨骼更新（物理前）— 先计算当前帧全局变换
        self.update_node_animation(false);

        // VR IK 求解（在全局变换计算之后，确保用当前帧的骨骼位置）
        if self.vr_enabled {
            let strength = self.vr_ik_strength;
            if let Some(frame) = self.vr_tracking_frame {
                self.vr_debug_state = self.vr_ik_solver.solve_tracking_frame(
                    &mut self.bone_manager,
                    &frame,
                    strength,
                );
            } else {
                let tracking = self.vr_tracking_data;
                self.vr_ik_solver
                    .solve(&mut self.bone_manager, &tracking, strength);
                self.vr_debug_state = VrDebugState::default();
            }
        }

        // 物理更新
        self.update_physics(elapsed);

        // 骨骼更新（物理后）
        self.update_node_animation(true);

        // 清除物理骨骼保护（允许下一帧重新计算）
        self.end_physics_update();

        self.update_breast_physics(elapsed);

        self.end_animation();

        self.update();
    }

    /// 设置头部角度
    pub fn set_head_angle(&mut self, x: f32, y: f32, z: f32) {
        self.head_angle_x = x;
        self.head_angle_y = y;
        self.head_angle_z = z;
    }

    /// 应用头部旋转到骨骼
    fn apply_head_rotation(&mut self) {
        // 延迟搜索 + 缓存头部骨骼索引（只搜索一次）
        if !self.head_bone_searched {
            self.head_bone_searched = true;
            for name in &HEAD_BONE_NAMES {
                if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                    self.head_bone_cached = Some(idx);
                    break;
                }
            }
        }

        if let Some(bone_idx) = self.head_bone_cached {
            let rotation = glam::Quat::from_euler(
                glam::EulerRot::XYZ,
                self.head_angle_x,
                self.head_angle_y,
                self.head_angle_z,
            );
            self.bone_manager.add_bone_rotation(bone_idx, rotation);
        }

        // 应用眼球追踪
        self.apply_eye_rotation();
    }

    /// 设置眼球追踪角度（会自动限制在最大角度内，大幅扫视可触发自然联动眨眼）
    pub fn set_eye_angle(&mut self, x: f32, y: f32) {
        let clamped_x = x.clamp(-self.eye_max_angle, self.eye_max_angle);
        let clamped_y = y.clamp(-self.eye_max_angle, self.eye_max_angle);
        let saccade_delta = (clamped_x - self.last_eye_angle_x)
            .hypot(clamped_y - self.last_eye_angle_y);
        self.eye_angle_x = clamped_x;
        self.eye_angle_y = clamped_y;
        self.last_eye_angle_x = clamped_x;
        self.last_eye_angle_y = clamped_y;

        if self.auto_blink_enabled
            && !self.is_blinking
            && self.blink_morph_index.is_some()
            && self.blink_saccade_cooldown <= 0.0
            && saccade_delta > 0.13
        {
            self.is_blinking = true;
            self.blink_phase = 0.0;
            self.blink_saccade_cooldown = 1.6;
        }
    }

    /// 设置眼球最大转动角度（弧度）
    pub fn set_eye_max_angle(&mut self, max_angle: f32) {
        self.eye_max_angle = max_angle.clamp(0.02, 1.0); // 约 1.1° - 57°
    }

    /// 启用/禁用眼球追踪
    pub fn set_eye_tracking_enabled(&mut self, enabled: bool) {
        self.eye_tracking_enabled = enabled;
        if enabled && self.eye_bone_left.is_none() {
            // 首次启用时查找眼睛骨骼
            self.find_eye_bones();
        }
    }

    /// 获取眼球追踪是否启用
    pub fn is_eye_tracking_enabled(&self) -> bool {
        self.eye_tracking_enabled
    }

    /// 查找眼睛骨骼并缓存索引
    fn find_eye_bones(&mut self) {
        // 扩展的眼睛骨骼名称列表
        let left_eye_names = [
            "左目", "eye_L", "Eye_L", "LeftEye", "left_eye", "Left_Eye", "eyeL", "EyeL", "左眼",
            "L_Eye", "eye.L", "Eye.L",
        ];
        let right_eye_names = [
            "右目",
            "eye_R",
            "Eye_R",
            "RightEye",
            "right_eye",
            "Right_Eye",
            "eyeR",
            "EyeR",
            "右眼",
            "R_Eye",
            "eye.R",
            "Eye.R",
        ];

        // 查找左眼
        self.eye_bone_left = None;
        for name in &left_eye_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.eye_bone_left = Some(idx);
                break;
            }
        }

        // 查找右眼
        self.eye_bone_right = None;
        for name in &right_eye_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                self.eye_bone_right = Some(idx);
                break;
            }
        }
    }

    /// 应用眼球旋转到骨骼（左目、右目）
    fn apply_eye_rotation(&mut self) {
        if !self.eye_tracking_enabled {
            return;
        }

        // 使用缓存的骨骼索引
        let left_idx = self.eye_bone_left;
        let right_idx = self.eye_bone_right;

        if left_idx.is_none() && right_idx.is_none() {
            return;
        }

        // 眼球旋转（上下左右看）
        // 直接使用眼球追踪角度覆盖动画旋转，确保实时响应
        let rotation =
            glam::Quat::from_euler(glam::EulerRot::XYZ, self.eye_angle_x, self.eye_angle_y, 0.0);

        // 在动画旋转基础上叠加眼球追踪旋转
        if let Some(idx) = left_idx {
            self.bone_manager.add_bone_rotation(idx, rotation);
        }

        // 应用到右眼
        if let Some(idx) = right_idx {
            self.bone_manager.add_bone_rotation(idx, rotation);
        }
    }

    // ========== 自动眨眼 ==========

    /// 启用/禁用自动眨眼
    pub fn set_auto_blink_enabled(&mut self, enabled: bool) {
        self.auto_blink_enabled = enabled;
        if enabled {
            // 初始化眨眼 Morph 索引缓存
            self.find_blink_morph();
            // 随机初始计时器，避免所有模型同时眨眼
            self.blink_timer = rand_float() * self.blink_interval;
        }
    }

    /// 获取自动眨眼是否启用
    pub fn is_auto_blink_enabled(&self) -> bool {
        self.auto_blink_enabled
    }

    /// 设置眨眼参数
    pub fn set_blink_params(&mut self, interval: f32, duration: f32) {
        self.blink_interval = interval.max(0.5); // 最小 0.5 秒间隔
        self.blink_duration = duration.clamp(0.05, 0.5); // 0.05-0.5 秒
    }

    /// 查找眨眼 Morph 索引及共享眼睑闭合空间的表情 Morph
    fn find_blink_morph(&mut self) {
        let blink_names = [
            "まばたき",
            "眨眼",
            "blink",
            "Blink",
            "まばたき両目",
            "ウィンク",
            "wink",
        ];

        self.blink_morph_index = None;
        for name in &blink_names {
            if let Some(idx) = self.morph_manager.find_morph_by_name(name) {
                self.blink_morph_index = Some(idx);
                break;
            }
        }

        // 收集可能与眨眼叠加导致眼睑过度挤压的表情 Morph
        let closure_names = [
            "笑い",
            "笑い目",
            "はぅ",
            "なごみ",
            "喜び",
            "ウィンク",
            "ウィンク右",
            "ウィンク２",
            "ウィンク2",
            "ｳｨﾝｸ２右",
        ];
        self.eyelid_closure_morphs.clear();
        for name in &closure_names {
            if let Some(idx) = self.morph_manager.find_morph_by_name(name) {
                if Some(idx) != self.blink_morph_index && !self.eyelid_closure_morphs.contains(&idx) {
                    self.eyelid_closure_morphs.push(idx);
                }
            }
        }
    }

    /// 生理非对称眨眼曲线：快闭（前 32%）+ 柔开（后 68%）
    pub(crate) fn biological_blink_curve(phase: f32) -> f32 {
        let p = phase.clamp(0.0, 1.0);
        const CLOSE_SPLIT: f32 = 0.32;
        if p <= CLOSE_SPLIT {
            ((p / CLOSE_SPLIT) * std::f32::consts::FRAC_PI_2).sin().powf(1.25)
        } else {
            let t = (p - CLOSE_SPLIT) / (1.0 - CLOSE_SPLIT);
            (0.5 * (1.0 + (t * std::f32::consts::PI).cos())).powf(1.15)
        }
    }

    /// 更新自动眨眼（每帧调用）：生理快闭柔开 + 偶发双眨眼 + 眼睑闭合余量仲裁
    /// 返回是否需要同步 GPU Morph 权重
    fn update_auto_blink(&mut self, delta_time: f32) -> bool {
        if !self.auto_blink_enabled {
            return false;
        }

        self.blink_saccade_cooldown = (self.blink_saccade_cooldown - delta_time.max(0.0)).max(0.0);

        let morph_idx = match self.blink_morph_index {
            Some(idx) => idx,
            None => return false,
        };

        let mut needs_sync = false;

        if self.is_blinking {
            self.blink_phase += delta_time / self.blink_duration.max(0.05);

            if self.blink_phase >= 1.0 {
                self.is_blinking = false;
                self.blink_phase = 0.0;
                if !self.blink_double_pending && rand_float() < 0.12 {
                    self.blink_double_pending = true;
                    self.blink_timer = 0.14 + rand_float() * 0.08;
                } else {
                    self.blink_double_pending = false;
                    self.blink_timer = self.blink_interval * (0.68 + rand_float() * 0.64);
                }
                needs_sync = true;
            } else {
                let raw_blink = Self::biological_blink_curve(self.blink_phase);
                let existing_closure = self
                    .eyelid_closure_morphs
                    .iter()
                    .map(|&idx| self.morph_manager.get_morph_weight(idx))
                    .fold(0.0f32, f32::max);
                let headroom = (1.0 - existing_closure * 0.85).clamp(0.0, 1.0);
                let weight = (raw_blink * headroom).max(self.morph_manager.get_morph_weight(morph_idx));
                self.morph_manager.set_animation_weight(morph_idx, weight);
                needs_sync = true;
            }
        } else {
            self.blink_timer -= delta_time;

            if self.blink_timer <= 0.0 {
                self.is_blinking = true;
                self.blink_phase = 0.0;
            }
        }

        needs_sync
    }

    /// 设置模型全局变换
    pub fn set_model_transform(&mut self, transform: Mat4) {
        self.model_transform = transform;
        self.model_is_gliding = false;
    }

    pub fn set_model_glide_transform(&mut self, rotation: Quat, position: Vec3) {
        self.model_transform = Mat4::from_rotation_translation(rotation, position);
        self.model_is_gliding = true;
    }

    /// 设置模型位置和朝向（用于惯性计算）
    pub fn set_model_position_and_yaw(&mut self, x: f32, y: f32, z: f32, yaw: f32) {
        let cos_y = yaw.cos();
        let sin_y = yaw.sin();
        self.set_model_transform(Mat4::from_cols(
            Vec4::new(cos_y, 0.0, sin_y, 0.0),
            Vec4::new(0.0, 1.0, 0.0, 0.0),
            Vec4::new(-sin_y, 0.0, cos_y, 0.0),
            Vec4::new(x, y, z, 1.0),
        ));
    }

    /// 获取模型全局变换
    pub fn model_transform(&self) -> Mat4 {
        self.model_transform
    }

    /// 设置 VRM 模型标志
    pub fn set_vrm(&mut self, is_vrm: bool) {
        self.is_vrm = is_vrm;
    }

    /// 是否为 VRM 模型
    pub fn is_vrm(&self) -> bool {
        self.is_vrm
    }

    /// 获取右手矩阵
    pub fn get_right_hand_matrix(&self) -> Mat4 {
        let names = [
            "右item", "右アイテム", "右持ち物", "right_item", "rightitem", "ritem", "item_r",
            "右手首", "右腕", "right_hand", "RightHand",
        ];
        for name in &names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                return self.bone_manager.get_global_transform(idx);
            }
        }
        Mat4::IDENTITY
    }

    /// 获取左手矩阵
    pub fn get_left_hand_matrix(&self) -> Mat4 {
        let names = [
            "左item", "左アイテム", "左持ち物", "left_item", "leftitem", "litem", "item_l",
            "左手首", "左腕", "left_hand", "LeftHand",
        ];
        for name in &names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                return self.bone_manager.get_global_transform(idx);
            }
        }
        Mat4::IDENTITY
    }

    /// Returns an animated palm frame for the vanilla item display transform.
    pub(crate) fn item_grip_matrix(&self, left: bool) -> Option<Mat4> {
        let grip = self.item_grips[usize::from(left)].get_or_init(|| self.derive_item_grip(left));
        grip.map(|(bone, local)| self.bone_manager.get_global_transform(bone) * local)
    }

    fn derive_item_grip(&self, left: bool) -> Option<(usize, Mat4)> {
        if self.is_vrm {
            return None;
        }
        let (wrist_names, index_names, little_names, middle_names) = if left {
            (
                ["左手首", "left_wrist", "LeftWrist", "left_hand", "LeftHand"],
                ["左人指１", "左人指1", "left_index_1", "LeftIndexProximal"],
                ["左小指１", "左小指1", "left_little_1", "LeftLittleProximal"],
                ["左中指１", "左中指1", "left_middle_1", "LeftMiddleProximal"],
            )
        } else {
            (
                ["右手首", "right_wrist", "RightWrist", "right_hand", "RightHand"],
                ["右人指１", "右人指1", "right_index_1", "RightIndexProximal"],
                ["右小指１", "右小指1", "right_little_1", "RightLittleProximal"],
                ["右中指１", "右中指1", "right_middle_1", "RightMiddleProximal"],
            )
        };
        let bones = &self.bone_manager;
        let wrist = wrist_names.iter().find_map(|name| bones.find_bone_by_name(name))?;
        let wrist_position = bones.get_bone(wrist)?.initial_position;
        let position = |names: &[&str]| {
            names.iter().find_map(|name| {
                bones.find_bone_by_name(name)
                    .and_then(|index| bones.get_bone(index))
                    .map(|bone| bone.initial_position)
            })
        };
        let index = position(&index_names)?;
        let little = position(&little_names)?;
        let middle = position(&middle_names).unwrap_or((index + little) * 0.5);
        let knuckles = (index + little + middle) / 3.0;
        let forward = (knuckles - wrist_position).try_normalize()?;
        let across = if left { little - index } else { index - little };
        let up = forward.cross(across).try_normalize()?;
        let right = up.cross(forward);
        // The knuckle plane runs through the hand skeleton. The handle sits
        // toward the curled fingers, on the -up side for both hands.
        let origin = (knuckles - wrist_position) * 0.74 - up * (across.length() * 0.45);
        Some((
            wrist,
            Mat4::from_cols(
                right.extend(0.0),
                up.extend(0.0),
                forward.extend(0.0),
                origin.extend(1.0),
            ),
        ))
    }

    /// 获取更新后的顶点位置数据指针
    pub fn get_positions_ptr(&self) -> *const f32 {
        self.update_positions_raw.as_ptr()
    }

    /// 获取更新后的法线数据指针
    pub fn get_normals_ptr(&self) -> *const f32 {
        self.update_normals_raw.as_ptr()
    }

    /// 获取 UV 数据指针
    pub fn get_uvs_ptr(&self) -> *const f32 {
        self.update_uvs_raw.as_ptr()
    }

    /// 获取索引数据指针
    pub fn get_indices_ptr(&self) -> *const u32 {
        self.indices.as_ptr()
    }

    // ========== 批量子网格元数据（G3 优化）==========

    /// 批量获取所有子网格的渲染元数据，避免 Java 侧逐子网格 JNI 调用
    ///
    /// 输出布局（每子网格 20 字节）：
    /// - offset  0: i32 materialID
    /// - offset  4: i32 beginIndex
    /// - offset  8: i32 vertexCount
    /// - offset 12: f32 alpha（基础材质 alpha，Java 侧再叠加 morph）
    /// - offset 16: u8  isVisible (0/1)
    /// - offset 17: u8  bothFace  (0/1)
    /// - offset 18: u8  hasEdge   (0/1)
    /// - offset 19: u8  padding
    ///
    /// 返回写入的子网格数量
    pub fn batch_get_sub_mesh_data(&self, output: &mut [u8]) -> usize {
        const STRIDE: usize = 20;
        let count = self.submeshes.len();
        if output.len() < count * STRIDE {
            return 0;
        }

        for (i, submesh) in self.submeshes.iter().enumerate() {
            let mat_id = submesh.material_id as i32;
            let begin = submesh.begin_index as i32;
            let vert_count = submesh.index_count as i32;
            let alpha = self
                .materials
                .get(submesh.material_id as usize)
                .map(|m| m.diffuse.w)
                .unwrap_or(1.0f32);
            let visible: u8 = if self.is_material_visible(submesh.material_id as usize) {
                1
            } else {
                0
            };
            let mat = self.materials.get(submesh.material_id as usize);
            let both_face: u8 = mat
                .map(|m| if m.is_double_sided() { 1u8 } else { 0u8 })
                .unwrap_or(0u8);
            let has_edge: u8 = mat
                .map(|m| if m.has_edge() { 1u8 } else { 0u8 })
                .unwrap_or(0u8);

            unsafe {
                let p = output.as_mut_ptr().add(i * STRIDE);
                (p as *mut i32).write_unaligned(mat_id);
                (p.add(4) as *mut i32).write_unaligned(begin);
                (p.add(8) as *mut i32).write_unaligned(vert_count);
                (p.add(12) as *mut f32).write_unaligned(alpha);
                *p.add(16) = visible;
                *p.add(17) = both_face;
                *p.add(18) = has_edge;
            }
        }

        count
    }

    // ========== GPU 蒙皮相关方法 ==========

    /// 初始化 GPU 蒙皮数据（模型加载后调用）
    pub fn init_gpu_skinning_data(&mut self) {
        self.gpu_skin_bounds = None;
        let vertex_count = self.vertices.len();

        // 初始化骨骼索引和权重缓冲区（每顶点 4 个）
        self.bone_indices = vec![-1; vertex_count * 4];
        self.bone_weights = vec![0.0; vertex_count * 4];

        // 从权重数据填充
        for (i, weight) in self.weights.iter().enumerate() {
            let base = i * 4;
            match weight {
                VertexWeight::Bdef1 { bone } => {
                    self.bone_indices[base] = *bone;
                    self.bone_weights[base] = 1.0;
                }
                VertexWeight::Bdef2 { bones, weight } => {
                    self.bone_indices[base] = bones[0];
                    self.bone_indices[base + 1] = bones[1];
                    self.bone_weights[base] = *weight;
                    self.bone_weights[base + 1] = 1.0 - *weight;
                }
                VertexWeight::Bdef4 { bones, weights } => {
                    for j in 0..4 {
                        self.bone_indices[base + j] = bones[j];
                        self.bone_weights[base + j] = weights[j];
                    }
                }
                VertexWeight::Sdef { bones, weight, .. } => {
                    self.bone_indices[base] = bones[0];
                    self.bone_indices[base + 1] = bones[1];
                    self.bone_weights[base] = *weight;
                    self.bone_weights[base + 1] = 1.0 - *weight;
                }
                VertexWeight::Qdef { bones, weights } => {
                    for j in 0..4 {
                        self.bone_indices[base + j] = bones[j];
                        self.bone_weights[base + j] = weights[j];
                    }
                }
            }
        }

        // 初始化原始顶点数据（未蒙皮）
        self.original_positions = Vec::with_capacity(vertex_count * 3);
        self.original_normals = Vec::with_capacity(vertex_count * 3);

        for vertex in &self.vertices {
            self.original_positions.push(vertex.position.x);
            self.original_positions.push(vertex.position.y);
            self.original_positions.push(vertex.position.z);
            self.original_normals.push(vertex.normal.x);
            self.original_normals.push(vertex.normal.y);
            self.original_normals.push(vertex.normal.z);
        }

        // 调试：检查骨骼索引范围和权重
        let bone_count = self.bone_manager.bone_count();
        let mut max_bone_idx = -1i32;
        let mut invalid_idx_count = 0usize;
        let mut zero_weight_count = 0usize;

        for i in 0..vertex_count {
            let base = i * 4;
            let mut total_weight = 0.0f32;
            let mut valid_bones = 0;

            for j in 0..4 {
                let idx = self.bone_indices[base + j];
                let weight = self.bone_weights[base + j];

                if idx > max_bone_idx {
                    max_bone_idx = idx;
                }
                if idx >= 0 && idx < bone_count as i32 {
                    valid_bones += 1;
                    total_weight += weight;
                } else if idx >= bone_count as i32 {
                    invalid_idx_count += 1;
                }
            }

            if valid_bones > 0 && total_weight < 0.001 {
                zero_weight_count += 1;
            }
        }

        if invalid_idx_count > 0 {
            log::warn!(
                "GPU 蒙皮: 发现 {} 个无效骨骼索引 (>= {})",
                invalid_idx_count,
                bone_count
            );
        }
        if zero_weight_count > 0 {
            log::warn!("GPU 蒙皮: 发现 {} 个顶点权重为0", zero_weight_count);
        }

        self.rebuild_anti_clipping_data();

        log::info!(
            "GPU 蒙皮数据初始化完成: {} 顶点, {} 骨骼, 最大骨骼索引: {}",
            vertex_count,
            bone_count,
            max_bone_idx
        );
    }

    /// 获取骨骼索引数据指针
    pub fn get_bone_indices_ptr(&self) -> *const i32 {
        self.bone_indices.as_ptr()
    }

    /// 获取骨骼索引数据引用
    pub fn get_bone_indices(&self) -> &[i32] {
        &self.bone_indices
    }

    /// 获取骨骼权重数据指针
    pub fn get_bone_weights_ptr(&self) -> *const f32 {
        self.bone_weights.as_ptr()
    }

    /// 获取骨骼权重数据引用
    pub fn get_bone_weights(&self) -> &[f32] {
        &self.bone_weights
    }

    /// 获取物理系统动态骨骼数量
    pub fn get_dynamic_bone_count(&self) -> usize {
        if let Some(ref physics) = self.physics {
            physics.get_dynamic_bone_indices().len()
        } else {
            0
        }
    }

    /// 获取原始顶点位置数据指针
    pub fn get_original_positions_ptr(&self) -> *const f32 {
        if self.original_positions.is_empty() {
            std::ptr::null()
        } else {
            self.original_positions.as_ptr()
        }
    }

    /// 获取原始法线数据指针
    pub fn get_original_normals_ptr(&self) -> *const f32 {
        self.original_normals.as_ptr()
    }

    // ========== GPU Morph ==========

    /// Both sparse CSR morph buffers must fit within the GPU memory budget.
    pub fn gpu_morphs_fit_budget(&self) -> bool {
        use crate::morph::MorphType;
        let vertex_count = self.vertices.len();
        let mut vertex_entries: usize = 0;
        let mut has_vertex_morph = false;
        let mut uv_entries: usize = 0;
        let mut has_uv_morph = false;

        for i in 0..self.morph_manager.morph_count() {
            let Some(morph) = self.morph_manager.get_morph(i) else {
                continue;
            };
            match morph.morph_type {
                MorphType::Vertex if !morph.vertex_offsets.is_empty() => {
                    let count = morph
                        .vertex_offsets
                        .iter()
                        .filter(|o| {
                            (o.vertex_index as usize) < vertex_count
                                && o.offset.length_squared() > 0.0
                        })
                        .count();
                    if count > 0 {
                        has_vertex_morph = true;
                        vertex_entries = vertex_entries.saturating_add(count);
                    }
                }
                MorphType::Uv | MorphType::AdditionalUv1 if !morph.uv_offsets.is_empty() => {
                    let count = morph
                        .uv_offsets
                        .iter()
                        .filter(|o| {
                            (o.vertex_index as usize) < vertex_count
                                && (o.offset.x != 0.0 || o.offset.y != 0.0)
                        })
                        .count();
                    if count > 0 {
                        has_uv_morph = true;
                        uv_entries = uv_entries.saturating_add(count);
                    }
                }
                _ => {}
            }
        }

        sparse_morphs_fit_budget(
            vertex_count,
            has_vertex_morph,
            vertex_entries,
            has_uv_morph,
            uv_entries,
        )
    }

    /// 初始化 GPU 顶点 Morph 数据（按顶点压缩的稀疏 CSR 格式）
    pub fn init_gpu_morph_data(&mut self) {
        if self.gpu_morph_initialized || !self.gpu_morphs_fit_budget() {
            return;
        }

        let vertex_count = self.vertices.len();
        let mut counts = vec![0u32; vertex_count];
        let mut total_entries: usize = 0;
        let mut indices = Vec::new();

        for i in 0..self.morph_manager.morph_count() {
            let Some(morph) = self.morph_manager.get_morph(i) else {
                continue;
            };
            if morph.morph_type != crate::morph::MorphType::Vertex
                || morph.vertex_offsets.is_empty()
            {
                continue;
            }
            let mut morph_valid_count = 0usize;
            for offset in &morph.vertex_offsets {
                let vid = offset.vertex_index as usize;
                if vid < vertex_count && offset.offset.length_squared() > 0.0 {
                    counts[vid] += 1;
                    morph_valid_count += 1;
                }
            }
            if morph_valid_count > 0 {
                indices.push(i);
                total_entries += morph_valid_count;
            }
        }

        self.vertex_morph_indices = indices;
        self.vertex_morph_count = self.vertex_morph_indices.len();

        if self.vertex_morph_count == 0 || total_entries == 0 {
            self.vertex_morph_count = 0;
            self.vertex_morph_indices.clear();
            log::info!("模型没有有效顶点 Morph，跳过 GPU Morph 初始化");
            self.gpu_morph_initialized = true;
            return;
        }

        let header_len = vertex_count + 1;
        let total_words = header_len + total_entries * 4;
        let mut data = vec![0u32; total_words];
        let mut cursor = vec![0u32; vertex_count];
        let mut acc: u32 = 0;
        for v in 0..vertex_count {
            data[v] = acc;
            cursor[v] = acc;
            acc += counts[v];
        }
        data[vertex_count] = acc;

        self.gpu_morph_weights = vec![0.0f32; self.vertex_morph_count];
        self.gpu_morph_bounds = vec![Vec3::ZERO; self.vertex_morph_count];

        for (morph_idx, &global_morph_idx) in self.vertex_morph_indices.iter().enumerate() {
            if let Some(morph) = self.morph_manager.get_morph(global_morph_idx) {
                let morph_idx_u32 = morph_idx as u32;
                for offset in &morph.vertex_offsets {
                    let vid = offset.vertex_index as usize;
                    if vid < vertex_count && offset.offset.length_squared() > 0.0 {
                        let entry_pos = cursor[vid] as usize;
                        cursor[vid] += 1;
                        let idx = header_len + entry_pos * 4;
                        data[idx] = morph_idx_u32;
                        data[idx + 1] = offset.offset.x.to_bits();
                        data[idx + 2] = offset.offset.y.to_bits();
                        data[idx + 3] = offset.offset.z.to_bits();
                        self.gpu_morph_bounds[morph_idx] =
                            self.gpu_morph_bounds[morph_idx].max(offset.offset.abs());
                    }
                }
            }
        }

        self.gpu_morph_offsets = data;
        self.gpu_morph_initialized = true;
        log::info!(
            "GPU Morph 稀疏 CSR 初始化完成: {} 个顶点 Morph, {} 条非零偏移, 数据大小 {:.2} MB",
            self.vertex_morph_count,
            total_entries,
            (total_words * std::mem::size_of::<u32>()) as f64 / 1024.0 / 1024.0
        );
    }

    /// 计算并缓存所有 Morph 的有效权重（递归展开 Group/Flip）
    fn compute_and_cache_effective_weights(&mut self) {
        let morph_count = self.morph_manager.morph_count();
        if morph_count == 0 {
            return;
        }
        self.effective_weights_buf.resize(morph_count, 0.0);
        for w in self.effective_weights_buf.iter_mut() {
            *w = 0.0;
        }
        self.morph_manager
            .compute_effective_weights_into(&mut self.effective_weights_buf);
    }

    /// 同步 GPU Morph 权重（公共接口，供 JNI 调用）
    pub fn sync_gpu_morph_weights(&mut self) {
        // The Java facial solver can publish its base weights after the batch pose is ready.
        self.apply_model_morph_preview();
        self.compute_and_cache_effective_weights();
        self.sync_gpu_morph_weights_from_cache();
        self.sync_gpu_uv_morph_weights_from_cache();
    }

    /// 同步 GPU 顶点 Morph 有效权重（从已缓存的有效权重读取）
    fn sync_gpu_morph_weights_from_cache(&mut self) {
        if !self.gpu_morph_initialized || self.vertex_morph_count == 0 {
            return;
        }
        for (gpu_idx, &morph_idx) in self.vertex_morph_indices.iter().enumerate() {
            if gpu_idx < self.gpu_morph_weights.len()
                && morph_idx < self.effective_weights_buf.len()
            {
                self.gpu_morph_weights[gpu_idx] = self.effective_weights_buf[morph_idx];
            }
        }
    }

    pub fn get_vertex_morph_count(&self) -> usize {
        self.vertex_morph_count
    }

    /// CPU skinning already supplies final positions. GPU skinning uses a conservative
    /// per-bone envelope to avoid reading the skinned vertex buffer back from the GPU.
    pub fn render_bounds(&mut self, gpu_bones: usize, gpu_morphs: usize) -> Option<[f32; 6]> {
        use super::render_bounds::{Bounds, GpuSkinBounds};

        if gpu_bones == 0 {
            let mut bounds = Bounds::EMPTY;
            for position in self.update_positions_raw.chunks_exact(3) {
                bounds.include(Vec3::from_slice(position));
            }
            return bounds.to_array();
        }

        let matrices = self.bone_manager.get_skinning_matrices();
        let skin = self.gpu_skin_bounds.get_or_insert_with(|| GpuSkinBounds::new(
            &self.vertices, &self.bone_indices, &self.bone_weights, &self.weights, matrices.len(), gpu_bones,
        )).as_ref()?;
        let morph_margin = self.gpu_morph_bounds.iter()
            .zip(&self.gpu_morph_weights).take(gpu_morphs)
            .fold(Vec3::ZERO, |margin, (&bounds, &weight)| {
                margin + bounds * weight.max(0.0)
            });
        skin.posed(matrices, morph_margin).to_array()
    }

    pub fn get_gpu_morph_offsets_ptr(&self) -> *const u32 {
        self.gpu_morph_offsets.as_ptr()
    }

    pub fn get_gpu_morph_offsets_size(&self) -> usize {
        self.gpu_morph_offsets.len() * std::mem::size_of::<u32>()
    }

    pub fn get_gpu_morph_weights_ptr(&self) -> *const f32 {
        self.gpu_morph_weights.as_ptr()
    }

    pub fn is_gpu_morph_initialized(&self) -> bool {
        self.gpu_morph_initialized
    }

    // ========== GPU UV Morph ==========

    /// 初始化 GPU UV Morph 数据（按顶点压缩的稀疏 CSR 格式）
    pub fn init_gpu_uv_morph_data(&mut self) {
        if self.gpu_uv_morph_initialized || !self.gpu_morphs_fit_budget() {
            return;
        }

        let vertex_count = self.vertices.len();
        let mut counts = vec![0u32; vertex_count];
        let mut total_entries: usize = 0;
        let mut indices = Vec::new();

        for i in 0..self.morph_manager.morph_count() {
            let Some(morph) = self.morph_manager.get_morph(i) else {
                continue;
            };
            if !(morph.morph_type == crate::morph::MorphType::Uv
                || morph.morph_type == crate::morph::MorphType::AdditionalUv1)
                || morph.uv_offsets.is_empty()
            {
                continue;
            }
            let mut morph_valid_count = 0usize;
            for offset in &morph.uv_offsets {
                let vid = offset.vertex_index as usize;
                if vid < vertex_count && (offset.offset.x != 0.0 || offset.offset.y != 0.0) {
                    counts[vid] += 1;
                    morph_valid_count += 1;
                }
            }
            if morph_valid_count > 0 {
                indices.push(i);
                total_entries += morph_valid_count;
            }
        }

        self.uv_morph_indices = indices;
        self.uv_morph_count = self.uv_morph_indices.len();

        if self.uv_morph_count == 0 || total_entries == 0 {
            self.uv_morph_count = 0;
            self.uv_morph_indices.clear();
            log::info!("模型没有有效 UV Morph，跳过 GPU UV Morph 初始化");
            self.gpu_uv_morph_initialized = true;
            return;
        }

        let header_len = vertex_count + 1;
        let total_words = header_len + total_entries * 3;
        let mut data = vec![0u32; total_words];
        let mut cursor = vec![0u32; vertex_count];
        let mut acc: u32 = 0;
        for v in 0..vertex_count {
            data[v] = acc;
            cursor[v] = acc;
            acc += counts[v];
        }
        data[vertex_count] = acc;

        self.gpu_uv_morph_weights = vec![0.0f32; self.uv_morph_count];

        for (morph_idx, &global_morph_idx) in self.uv_morph_indices.iter().enumerate() {
            if let Some(morph) = self.morph_manager.get_morph(global_morph_idx) {
                let morph_idx_u32 = morph_idx as u32;
                for offset in &morph.uv_offsets {
                    let vid = offset.vertex_index as usize;
                    if vid < vertex_count && (offset.offset.x != 0.0 || offset.offset.y != 0.0) {
                        let entry_pos = cursor[vid] as usize;
                        cursor[vid] += 1;
                        let idx = header_len + entry_pos * 3;
                        data[idx] = morph_idx_u32;
                        data[idx + 1] = offset.offset.x.to_bits();
                        data[idx + 2] = offset.offset.y.to_bits();
                    }
                }
            }
        }

        self.gpu_uv_morph_offsets = data;
        self.gpu_uv_morph_initialized = true;
        log::info!(
            "GPU UV Morph 稀疏 CSR 初始化完成: {} 个 UV Morph, {} 条非零偏移, 数据大小 {:.2} KB",
            self.uv_morph_count,
            total_entries,
            (total_words * std::mem::size_of::<u32>()) as f64 / 1024.0
        );
    }

    /// 同步 GPU UV Morph 有效权重（从已缓存的有效权重读取）
    fn sync_gpu_uv_morph_weights_from_cache(&mut self) {
        if !self.gpu_uv_morph_initialized || self.uv_morph_count == 0 {
            return;
        }
        for (gpu_idx, &morph_idx) in self.uv_morph_indices.iter().enumerate() {
            if gpu_idx < self.gpu_uv_morph_weights.len()
                && morph_idx < self.effective_weights_buf.len()
            {
                self.gpu_uv_morph_weights[gpu_idx] = self.effective_weights_buf[morph_idx];
            }
        }
    }

    /// 获取 UV Morph 数量
    pub fn get_uv_morph_count(&self) -> usize {
        self.uv_morph_count
    }

    /// 获取 GPU UV Morph 偏移数据指针
    pub fn get_gpu_uv_morph_offsets_ptr(&self) -> *const u32 {
        self.gpu_uv_morph_offsets.as_ptr()
    }

    /// 获取 GPU UV Morph 偏移数据大小（字节）
    pub fn get_gpu_uv_morph_offsets_size(&self) -> usize {
        self.gpu_uv_morph_offsets.len() * std::mem::size_of::<u32>()
    }

    /// 获取 GPU UV Morph 权重数据指针
    pub fn get_gpu_uv_morph_weights_ptr(&self) -> *const f32 {
        self.gpu_uv_morph_weights.as_ptr()
    }

    /// GPU UV Morph 是否已初始化
    pub fn is_gpu_uv_morph_initialized(&self) -> bool {
        self.gpu_uv_morph_initialized
    }

    // ========== 材质 Morph 结果访问 ==========

    /// 获取材质 Morph 结果数量
    pub fn get_material_morph_result_count(&self) -> usize {
        self.morph_manager.get_material_morph_results().len()
    }

    /// 获取材质 Morph 结果展平数据（每材质 56 个 float）
    /// 布局：mul[diffuse(4) + specular(3) + specular_strength(1) +
    ///        ambient(3) + edge_color(4) + edge_size(1) + texture_tint(4) +
    ///        environment_tint(4) + toon_tint(4)] = 28 floats
    ///     + add[同上布局] = 28 floats
    /// 渲染时：final = base * mul + add
    pub fn get_material_morph_results_flat(&mut self) -> &[f32] {
        let results = self.morph_manager.get_material_morph_results();
        let expected_len = results.len() * 56;
        self.material_morph_results_flat_cache.clear();
        self.material_morph_results_flat_cache.reserve(expected_len);
        for r in results {
            // 乘算部分 (28 floats)
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.diffuse.x,
                r.mul.diffuse.y,
                r.mul.diffuse.z,
                r.mul.diffuse.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.specular.x,
                r.mul.specular.y,
                r.mul.specular.z,
            ]);
            self.material_morph_results_flat_cache
                .push(r.mul.specular_strength);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.ambient.x,
                r.mul.ambient.y,
                r.mul.ambient.z,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.edge_color.x,
                r.mul.edge_color.y,
                r.mul.edge_color.z,
                r.mul.edge_color.w,
            ]);
            self.material_morph_results_flat_cache.push(r.mul.edge_size);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.texture_tint.x,
                r.mul.texture_tint.y,
                r.mul.texture_tint.z,
                r.mul.texture_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.environment_tint.x,
                r.mul.environment_tint.y,
                r.mul.environment_tint.z,
                r.mul.environment_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.mul.toon_tint.x,
                r.mul.toon_tint.y,
                r.mul.toon_tint.z,
                r.mul.toon_tint.w,
            ]);
            // 加算部分 (28 floats)
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.diffuse.x,
                r.add.diffuse.y,
                r.add.diffuse.z,
                r.add.diffuse.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.specular.x,
                r.add.specular.y,
                r.add.specular.z,
            ]);
            self.material_morph_results_flat_cache
                .push(r.add.specular_strength);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.ambient.x,
                r.add.ambient.y,
                r.add.ambient.z,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.edge_color.x,
                r.add.edge_color.y,
                r.add.edge_color.z,
                r.add.edge_color.w,
            ]);
            self.material_morph_results_flat_cache.push(r.add.edge_size);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.texture_tint.x,
                r.add.texture_tint.y,
                r.add.texture_tint.z,
                r.add.texture_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.environment_tint.x,
                r.add.environment_tint.y,
                r.add.environment_tint.z,
                r.add.environment_tint.w,
            ]);
            self.material_morph_results_flat_cache.extend_from_slice(&[
                r.add.toon_tint.x,
                r.add.toon_tint.y,
                r.add.toon_tint.z,
                r.add.toon_tint.w,
            ]);
        }
        &self.material_morph_results_flat_cache
    }

    // ========== VPD 骨骼姿势覆盖 ==========

    /// 设置 VPD 骨骼姿势覆盖
    pub fn set_vpd_bone_override(&mut self, bone_index: usize, translation: Vec3, rotation: Quat) {
        self.vpd_bone_overrides
            .insert(bone_index, (translation, rotation));
    }

    /// 清除所有 VPD 骨骼姿势覆盖
    pub fn clear_vpd_bone_overrides(&mut self) {
        self.vpd_bone_overrides.clear();
    }

    /// 应用 VPD 骨骼姿势覆盖到 BoneManager
    fn apply_vpd_bone_overrides(&mut self) {
        for (&bone_index, &(translation, rotation)) in &self.vpd_bone_overrides {
            let t = self.bone_manager.convert_vmd_translation(translation);
            let r = self.bone_manager.convert_vmd_rotation(rotation);
            self.bone_manager.set_bone_translation(bone_index, t);
            self.bone_manager.set_bone_rotation(bone_index, r);
        }
    }

    fn apply_mmd_neutral_pose(&mut self) {
        if self.is_vrm {
            return;
        }
        if !self.neutral_pose_bones_ready {
            let mut neutral_bones = Vec::with_capacity(MMD_NEUTRAL_BONES.len());
            for &(name, degrees) in MMD_NEUTRAL_BONES {
                if let Some(index) = self.bone_manager.find_bone_by_name(name) {
                    neutral_bones.push((index, Quat::from_rotation_z(degrees.to_radians())));
                }
            }
            self.neutral_pose_bones = neutral_bones;
            self.neutral_pose_bones_ready = true;
        }
        for &(index, rotation) in &self.neutral_pose_bones {
            self.bone_manager.set_bone_rotation(index, rotation);
        }
    }

    pub fn set_external_ik_override(&mut self, ik_name: String, enabled: bool) {
        if ik_name.is_empty() {
            return;
        }
        self.external_ik_overrides.insert(ik_name, enabled);
    }

    pub fn clear_external_ik_overrides(&mut self) {
        self.external_ik_overrides.clear();
    }

    fn apply_external_ik_overrides(&mut self) {
        for (ik_name, enabled) in &self.external_ik_overrides {
            self.bone_manager.set_ik_enabled_by_name(ik_name, *enabled);
        }
    }

    /// 仅更新动画（不执行 CPU 蒙皮，用于 GPU 蒙皮模式）
    #[allow(unreachable_code)]
    pub fn tick_animation_no_skinning(&mut self, elapsed: f32) {
        self.tick_animation_internal(elapsed, false, 0.0);
        return;
        self.animation_layer_manager.update(elapsed);
        self.begin_animation();

        self.animation_layer_manager
            .evaluate_normalized(&mut self.bone_manager, &mut self.morph_manager);

        // 应用 VPD 骨骼姿势覆盖（在动画评估后）
        self.apply_vpd_bone_overrides();

        // 自动眨眼
        self.update_auto_blink(elapsed);

        // VR 模式下跳过普通头部旋转，由 VR IK 接管
        if !self.vr_enabled {
            self.apply_head_rotation();
        }
        self.update_morph_animation();

        // 一次性计算所有 Morph 有效权重，供顶点和 UV Morph 同步使用
        self.compute_and_cache_effective_weights();
        self.sync_gpu_morph_weights_from_cache();
        self.sync_gpu_uv_morph_weights_from_cache();

        // 骨骼更新（物理前）— 先计算当前帧全局变换
        self.update_node_animation(false);

        // VR IK 求解（在全局变换计算之后，确保用当前帧的骨骼位置）
        if self.vr_enabled {
            let strength = self.vr_ik_strength;
            if let Some(frame) = self.vr_tracking_frame {
                self.vr_debug_state = self.vr_ik_solver.solve_tracking_frame(
                    &mut self.bone_manager,
                    &frame,
                    strength,
                );
            } else {
                let tracking = self.vr_tracking_data;
                self.vr_ik_solver
                    .solve(&mut self.bone_manager, &tracking, strength);
                self.vr_debug_state = VrDebugState::default();
            }
        } else {
            self.vr_debug_state = VrDebugState::default();
        }

        // 记录物理更新前的动态骨骼数量
        let physics_enabled = self.physics_enabled && self.physics.is_some();

        self.update_physics(elapsed);
        self.update_node_animation(true);
        self.end_physics_update();
        self.update_breast_physics(elapsed);
        self.end_animation();

        // 调试日志（仅首次）
        if !self.debug_logged && physics_enabled {
            self.debug_logged = true;
            if let Some(ref physics) = self.physics {
                let dynamic_count = physics.get_dynamic_bone_indices().len();
                log::info!("GPU蒙皮物理调试: 物理已启用, {} 个动态骨骼", dynamic_count);
            }
        }
        // 注意：不调用 self.update()，跳过 CPU 蒙皮
    }

    // ========== 物理系统方法 ==========

    /// 初始化物理系统（Bullet3）
    pub fn tick_animation_with_physics_fps_cap(&mut self, elapsed: f32, physics_fps_cap: f32) {
        self.tick_animation_internal(elapsed, true, physics_fps_cap);
    }

    pub fn tick_animation_no_skinning_with_physics_fps_cap(
        &mut self,
        elapsed: f32,
        physics_fps_cap: f32,
    ) {
        self.tick_animation_internal(elapsed, false, physics_fps_cap);
    }

    pub fn model_morph_override(&self, index: usize) -> f32 {
        self.model_morph_overrides
            .iter()
            .find_map(|&(morph, weight)| (morph == index).then_some(weight))
            .unwrap_or(0.0)
    }

    pub fn set_model_morph_override(&mut self, index: usize, weight: f32) {
        if index >= self.morph_manager.morph_count() { return; }
        let existing = self.model_morph_overrides.iter().position(|(i, _)| *i == index);
        if !weight.is_finite() || weight <= 0.0 {
            if let Some(at) = existing { self.model_morph_overrides.remove(at); }
        } else if let Some(at) = existing {
            self.model_morph_overrides[at].1 = weight.min(1.0);
        } else {
            self.model_morph_overrides.push((index, weight.min(1.0)));
        }
    }

    pub(crate) fn set_model_morph_preview(&mut self, weights: Vec<(usize, f32)>) {
        self.model_morph_preview = weights;
    }

    pub(crate) fn set_model_morph_drag_preview(&mut self, index: i32, weight: f32) {
        self.model_morph_drag_preview = usize::try_from(index).ok()
            .filter(|&index| index < self.morph_manager.morph_count() && weight.is_finite())
            .map(|index| (index, weight.clamp(0.0, 1.0)));
    }

    pub(crate) fn add_body_arm_target(&mut self, [upper, elbow, wrist]: [&str; 3], offset: Vec3, weight: f32) {
        if !offset.is_finite() || !weight.is_finite() { return; }
        let chain = (|| {
            let upper = self.bone_manager.find_bone_by_name(upper)?;
            let elbow = self.bone_manager.find_bone_by_name(elbow)?;
            let wrist = self.bone_manager.find_bone_by_name(wrist)?;
            (upper != elbow && elbow != wrist && self.bone_manager.is_in_chain(elbow, upper)
                && self.bone_manager.is_in_chain(wrist, elbow))
                .then_some(([upper, elbow, wrist], offset, weight.clamp(0.0, 1.0)))
        })();
        self.body_arm_targets.extend(chain);
    }

    pub(crate) fn clear_body_arm_targets(&mut self) {
        self.body_arm_targets.clear();
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn set_body_interaction_grab(
        &mut self,
        slot: i32,
        bone: usize,
        delta_model: Vec3,
        hit_model: Vec3,
        hit_local: Vec3,
        cloth_radius: f32,
    ) {
        if self.is_vrm || self.vr_enabled || self.player_ragdoll.is_some() {
            self.body_grab.clear_all();
            return;
        }
        let posed_from_rest = self.body_pull_rotation();
        let physics_active = self.physics_enabled && !self.body_physics_suspended;
        let physics = physics_active.then_some(self.physics.as_ref()).flatten();
        let breast_physics = physics_active.then_some(self.breast_physics.as_ref()).flatten();
        self.body_grab.set_grab(
            slot,
            &self.bone_manager,
            &self.arrangement_rig,
            physics,
            breast_physics,
            posed_from_rest,
            bone,
            delta_model,
            hit_model,
            hit_local,
            cloth_radius,
        );
    }

    pub(crate) fn clear_body_interaction_grab(&mut self, slot: i32, smooth: bool) {
        let physics_active = self.physics_enabled && !self.body_physics_suspended;
        let physics = physics_active.then_some(self.physics.as_ref()).flatten();
        self.body_grab.clear_grab(slot, smooth, &self.bone_manager, physics);
    }

    #[allow(clippy::too_many_arguments)]
    pub(crate) fn begin_body_pinch(
        &mut self,
        bone: usize,
        center_model: Vec3,
        normal_model: Vec3,
        axis_model: Vec3,
        max_span_model: f32,
        min_flat_span_model: f32,
    ) -> f32 {
        if self.is_vrm || self.vr_enabled || self.player_ragdoll.is_some() {
            self.body_pinch.clear();
            return min_flat_span_model.max(0.0);
        }
        let physics_active = self.physics_enabled && !self.body_physics_suspended;
        let physics = physics_active.then_some(self.physics.as_ref()).flatten();
        let breast_physics = physics_active.then_some(self.breast_physics.as_ref()).flatten();
        self.body_pinch.begin(
            &self.bone_manager,
            &self.arrangement_rig,
            physics,
            breast_physics,
            &self.vertices,
            &self.weights,
            bone,
            center_model,
            normal_model,
            axis_model,
            max_span_model,
            min_flat_span_model,
        )
    }

    pub(crate) fn update_body_pinch(&mut self, squeeze: f32, twist_rad: f32, max_span_model: f32) {
        self.body_pinch.update(squeeze, twist_rad, max_span_model);
    }

    pub(crate) fn end_body_pinch(&mut self, smooth: bool) {
        self.body_pinch.end(smooth);
    }

    pub(crate) fn body_pinch_uniforms(&self) -> Option<[f32; 16]> {
        self.body_pinch
            .active_or_touch_uniforms(&self.bone_manager)
            .map(|u| u.to_array())
    }

    pub(crate) fn set_body_sleep_phase(&self, frame: f32, arm_weight: f32) {
        self.body_sleep_phase.set(frame, arm_weight);
    }

    /// Shared handle the JNI layer keeps so later writes skip the model lock.
    pub(crate) fn sleep_phase_input(&self) -> Arc<SleepPhaseInput> {
        Arc::clone(&self.body_sleep_phase)
    }

    // The center inherits the master root and can also carry a pose when the master is stationary.
    pub(crate) fn body_pull_rotation(&self) -> Quat {
        let bone = ["センター", "グルーブ", "全ての親", "root", "Root"]
            .iter()
            .find_map(|name| self.bone_manager.find_bone_by_name(name))
            .and_then(|index| self.bone_manager.get_bone(index));
        let Some(bone) = bone else { return Quat::IDENTITY };
        let (_, rotation, _) = bone.get_skinning_matrix().to_scale_rotation_translation();
        if rotation.is_finite() { rotation.normalize() } else { Quat::IDENTITY }
    }

    fn apply_model_morph_preview(&mut self) {
        for &(index, weight) in &self.model_morph_preview {
            self.morph_manager.set_animation_weight(index, weight);
        }
        if let Some((index, weight)) = self.model_morph_drag_preview {
            self.morph_manager.set_animation_weight(index, weight);
        }
    }

    fn tick_animation_internal(&mut self, elapsed: f32, cpu_skinning: bool, physics_fps_cap: f32) {
        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.apply_inputs(model);
        });

        self.animation_layer_manager.update(elapsed);
        let arm_weight = if let Some((frame, weight)) = self.body_sleep_phase.get() {
            self.animation_layer_manager.seek_layer(0, frame);
            weight
        } else {
            1.0
        };
        self.begin_animation();
        self.apply_mmd_neutral_pose();
        self.bone_manager.reset_all_ik_enabled();

        self.animation_layer_manager
            .evaluate_normalized(&mut self.bone_manager, &mut self.morph_manager);

        self.apply_vpd_bone_overrides();
        self.apply_external_ik_overrides();
        self.update_auto_blink(elapsed);

        if !self.vr_enabled {
            self.apply_head_rotation();
        }

        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.process_expressions(model);
        });

        for &(index, weight) in &self.model_morph_overrides {
            self.morph_manager.set_animation_weight(index, weight);
        }
        self.apply_model_morph_preview();
        if cpu_skinning {
            self.update_morph_animation();
        } else {
            self.morph_manager
                .apply_non_geometry_morphs(&mut self.bone_manager);
            self.compute_and_cache_effective_weights();
            self.sync_gpu_morph_weights_from_cache();
            self.sync_gpu_uv_morph_weights_from_cache();
        }

        let slope_ankles = self.apply_foot_terrain(elapsed);
        self.update_node_animation(false);
        self.apply_ankle_slopes(slope_ankles);
        if arm_weight > 0.0 && !self.body_arm_targets.is_empty() && !self.vr_enabled && self.player_ragdoll.is_none() {
            let posed_from_rest = self.body_pull_rotation();
            for &([upper, elbow, wrist], offset, weight) in &self.body_arm_targets {
                self.body_grab.yield_arm_for_server(&self.bone_manager, upper);
                self.vr_ik_solver.apply_body_interaction_arm(
                    &mut self.bone_manager, upper, elbow, wrist,
                    posed_from_rest * offset * arm_weight, weight * arm_weight,
                );
            }
        }
        self.clear_sole_penetration(slope_ankles);

        if self.vr_enabled {
            let strength = self.vr_ik_strength;
            if let Some(frame) = self.vr_tracking_frame {
                self.vr_debug_state = self.vr_ik_solver.solve_tracking_frame(
                    &mut self.bone_manager,
                    &frame,
                    strength,
                );
            } else {
                let tracking = self.vr_tracking_data;
                self.vr_ik_solver
                    .solve(&mut self.bone_manager, &tracking, strength);
                self.vr_debug_state = VrDebugState::default();
            }
        } else {
            self.vr_debug_state = VrDebugState::default();
            if !self.is_vrm && self.player_ragdoll.is_none() {
                let posed_from_rest = self.body_pull_rotation();
                self.body_grab.step_and_apply_kinematics(
                    &mut self.bone_manager,
                    self.model_transform,
                    posed_from_rest,
                    elapsed,
                );
                self.body_pinch.step_and_apply_kinematics(&mut self.bone_manager, elapsed);
                let active_touch = self.active_model_touch();
                self.body_pinch.step_touch_skin(&self.bone_manager, active_touch, elapsed);
            }
        }

        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.process_post_ik(model, elapsed);
        });

        let physics_enabled = !self.is_vrm && !self.body_physics_suspended && self.physics_enabled && self.physics.is_some();
        if self.player_ragdoll.is_some() {
            self.update_node_animation(true);
            if let Some(ragdoll) = &self.player_ragdoll {
                ragdoll.step(elapsed, &mut self.bone_manager);
            }
        } else if !self.is_vrm {
            if physics_enabled {
                self.update_physics_with_fps_cap(elapsed, physics_fps_cap);
            }
            self.update_node_animation(true);
            if physics_enabled {
                self.end_physics_update();
            }
            if !self.body_physics_suspended {
                self.update_breast_physics(elapsed);
            }
        }

        if self.player_ragdoll.is_none() {
            self.apply_arrangements(physics_enabled);
        }
        self.end_animation();

        self.with_vrm_runtime_state(|model, runtime_state| {
            runtime_state.refresh_output(model);
        });

        if cpu_skinning {
            self.update();
        } else if !self.debug_logged && physics_enabled {
            self.debug_logged = true;
            if let Some(ref physics) = self.physics {
                let dynamic_count = physics.get_dynamic_bone_indices().len();
                log::info!(
                    "GPU skinning physics debug: {} dynamic bones",
                    dynamic_count
                );
            }
            /*
            if let Some(ref physics) = self.physics {
                let dynamic_count = physics.get_dynamic_bone_indices().len();
                log::info!("GPU钂欑毊鐗╃悊璋冭瘯: 鐗╃悊宸插惎鐢? {} 涓姩鎬侀楠?, dynamic_count);
            }
            */
        }
    }

    pub(crate) fn arrangement_anchor(&self, bone: usize) -> Option<[f32; 7]> {
        if self.is_vrm { return None; }
        let transform = self.bone_manager.get_bone(bone)?.local_to_world;
        let parent = usize::try_from(self.bone_manager.parent_index(bone)).ok()
            .map(|index| self.bone_manager.get_global_transform(index)).unwrap_or(Mat4::IDENTITY);
        Self::arrangement_anchor_from_pose(transform, parent)
    }

    fn arrangement_anchor_from_pose(transform: Mat4, parent: Mat4) -> Option<[f32; 7]> {
        let (_, rotation, _) = (parent.inverse() * transform).to_scale_rotation_translation();
        let [x, y, z] = transform.w_axis.truncate().to_array();
        let [qx, qy, qz, qw] = rotation.to_array();
        let result = [x, y, z, qx, qy, qz, qw];
        result.iter().all(|value| value.is_finite()).then_some(result)
    }

    fn apply_arrangements(&mut self, physics_enabled: bool) {
        self.arrangement_preview_base.clear();
        if self.is_vrm || self.arrangements.is_empty() && self.arrangement_preview.is_none() { return; }
        self.arrangement_pose.clear();
        self.arrangement_pose.extend((0..self.bone_manager.bone_count())
            .map(|bone| self.bone_manager.get_global_transform(bone)));
        for (index, arrangement) in self.arrangements.iter().enumerate() {
            arrangement.apply_to_rig(
                &self.bone_manager, &mut self.arrangement_pose, &mut self.arrangement_affected,
                self.physics.as_ref(), physics_enabled && arrangement.collision, &self.arrangement_rig,
                &self.arrangements[..index],
            );
        }
        if let Some(preview) = self.arrangement_preview {
            self.arrangement_preview_base.extend_from_slice(&self.arrangement_pose);
            preview.apply_to_rig(
                &self.bone_manager, &mut self.arrangement_pose, &mut self.arrangement_affected,
                self.physics.as_ref(), physics_enabled && preview.collision, &self.arrangement_rig, &self.arrangements,
            );
        }
        self.bone_manager.apply_arranged_pose(&self.arrangement_pose);
    }

    pub(crate) fn release_arrangement_preview(&mut self) -> Option<[f32; 7]> {
        let preview = self.arrangement_preview.take()?;
        if self.is_vrm || self.player_ragdoll.is_some() { return None; }
        let physics_enabled = self.is_physics_enabled() && crate::physics::config::get_config().enabled;

        if self.arrangement_preview_base.is_empty() {
            // Mouse input can finish before the next animation update. The most
            // recent pose already contains the published arrangements.
            self.arrangement_preview_base.extend((0..self.bone_manager.bone_count())
                .map(|bone| self.bone_manager.get_global_transform(bone)));
        }
        self.arrangement_pose.clone_from(&self.arrangement_preview_base);
        preview.apply_to_rig(
            &self.bone_manager, &mut self.arrangement_pose, &mut self.arrangement_affected,
            self.physics.as_ref(), physics_enabled && preview.collision, &self.arrangement_rig, &self.arrangements,
        );
        if physics_enabled && !preview.stretches() {
            self.physics.as_mut().unwrap()
                .queue_arrangement_release(&self.arrangement_preview_base, &self.arrangement_pose);
        }
        let transform = self.arrangement_pose[preview.bone];
        let parent = usize::try_from(self.bone_manager.parent_index(preview.bone)).ok()
            .and_then(|index| self.arrangement_pose.get(index)).copied().unwrap_or(Mat4::IDENTITY);
        Self::arrangement_anchor_from_pose(transform, parent)
    }

    pub(crate) fn set_external_capsule(&mut self, owner: i64, a: Vec3, b: Vec3, radius: f32) {
        if let Some(physics) = &mut self.physics {
            physics.set_external_capsule(owner, a, b, radius);
        }
    }

    pub(crate) fn set_model_touch(&mut self, probe: Option<crate::physics::touch_probe::TouchProbe>) {
        self.model_touch = probe.filter(|probe| !self.is_vrm
            && self.bone_manager.get_bone(probe.bone).is_some()
            && probe.contact.is_finite() && probe.center.is_finite()
            && probe.direction.is_finite() && probe.direction.is_normalized()
            && probe.radius.is_finite() && probe.radius > 0.0)
            .map(|probe| (probe, std::time::Instant::now()));
    }

    fn active_model_touch(&self) -> Option<crate::physics::touch_probe::TouchProbe> {
        self.model_touch.filter(|(_, refreshed)| refreshed.elapsed().as_millis() < 350)
            .map(|(probe, _)| probe)
    }

    pub(crate) fn cloth_touch_parameters(&self) -> Option<[f32; 12]> {
        if !self.physics_enabled { return None; }
        let probe = self.active_model_touch()?;
        let point = self.bone_manager.get_global_transform(probe.bone).transform_point3(probe.contact);
        Some([probe.center.x, probe.center.y, probe.center.z, probe.radius,
              point.x, point.y, point.z, 0.0,
              probe.direction.x, probe.direction.y, probe.direction.z, 0.0])
    }

    pub(crate) fn raycast_model_grab(&self, origin: Vec3, end: Vec3, hide_head: bool) -> Option<(usize, Vec3, f32, u32)> {
        let ray = end - origin;
        if self.is_vrm || !origin.is_finite() || !ray.is_finite() || ray.length_squared() < 1e-10 {
            return None;
        }
        let bones = self.bone_manager.get_skinning_matrices();
        let positions: Vec<_> = self.vertices.par_iter().zip(self.weights.par_iter())
            .map(|(vertex, weight)| compute_vertex_skinning(vertex.position, vertex.normal, weight, bones).0)
            .collect();
        let mut nearest = 1.0;
        let mut hit = None;
        for (mesh_index, mesh) in self.submeshes.iter().enumerate() {
            if hide_head && self.head_submesh_flags.get(mesh_index) == Some(&true) { continue; }
            if !self.is_material_visible(mesh.material_id as usize) {
                continue;
            }
            let first = mesh.begin_index as usize;
            let Some(indices) = self.indices.get(first..first.saturating_add(mesh.index_count as usize)) else { continue };
            for (index, triangle) in indices.chunks_exact(3).enumerate() {
                if hide_head && self.first_person_hidden_triangles.binary_search(&((first + index * 3) as u32)).is_ok() {
                    continue;
                }
                let [Some(&a), Some(&b), Some(&c)] = [
                    positions.get(triangle[0] as usize),
                    positions.get(triangle[1] as usize),
                    positions.get(triangle[2] as usize),
                ] else { continue };
                if let Some((distance, barycentric)) = model_grab_triangle(origin, ray, a, b, c, nearest) {
                    nearest = distance;
                    hit = Some((first + index * 3, barycentric, mesh.material_id as u32));
                }
            }
        }
        let (first, barycentric, material) = hit?;
        let bone = self.triangle_contact_bone(first, barycentric)?;
        let contact = self.bone_manager.get_global_transform(bone).inverse().transform_point3(origin + ray * nearest);
        contact.is_finite().then_some((bone, contact, nearest, material))
    }

    /// Intersect the current native mesh, using the same morphs and skeletal pose as skinning.
    pub(crate) fn raycast_model_surface(
        &self, origin: Vec3, end: Vec3, hide_head: bool,
    ) -> Option<(usize, Vec3, Vec3, f32, u32)> {
        if self.is_vrm || !origin.is_finite() || !(end - origin).is_finite() || end == origin {
            return None;
        }
        let mut effective = vec![0.0; self.morph_manager.morph_count()];
        self.morph_manager.compute_effective_weights_into(&mut effective);
        let mut positions: Vec<_> = self.vertices.iter().map(|vertex| vertex.position).collect();
        for (index, weight) in effective.into_iter().enumerate() {
            let Some(morph) = self.morph_manager.get_morph(index) else { continue };
            if morph.morph_type != crate::morph::MorphType::Vertex || weight == 0.0 {
                continue;
            }
            for offset in &morph.vertex_offsets {
                if let Some(position) = positions.get_mut(offset.vertex_index as usize) {
                    *position += offset.offset * weight;
                }
            }
        }
        let bones = self.bone_manager.get_skinning_matrices();
        let masks = self.anti_clipping.as_ref().map(|data| data.vertex_masks()).unwrap_or_default();
        let colliders = &self.gpu_collider_buf;
        let positions: Vec<f32> = positions.par_iter().zip(&self.vertices).zip(&self.weights).enumerate()
            .flat_map_iter(|(index, ((&position, vertex), weight))| {
                let (mut position, normal) = compute_vertex_skinning(position, vertex.normal, weight, bones);
                if let Some(&mask) = masks.get(index).filter(|&&mask| mask != 0 && !colliders.is_empty()) {
                    position = AntiClippingData::apply_cpu_vertex_projection(
                        position, normal, mask, colliders,
                    );
                }
                position.to_array()
            })
            .collect();
        self.raycast_rendered_model_surface(origin, end, hide_head, &positions)
    }

    /// The render backend can supply the exact drawn vertices, including GPU cloth.
    pub(crate) fn raycast_rendered_model_surface(
        &self, origin: Vec3, end: Vec3, hide_head: bool, positions: &[f32],
    ) -> Option<(usize, Vec3, Vec3, f32, u32)> {
        let ray = end - origin;
        if self.is_vrm || !origin.is_finite() || !ray.is_finite() || ray == Vec3::ZERO
            || positions.len() != self.vertices.len().checked_mul(3)?
        {
            return None;
        }

        let origin64 = origin.as_dvec3();
        let ray64 = ray.as_dvec3();
        let mut nearest = 1.0;
        let mut hit = None;
        for (mesh_index, mesh) in self.submeshes.iter().enumerate() {
            let material = mesh.material_id as usize;
            let Some(base) = self.materials.get(material) else { continue };
            let alpha = self.morph_manager.get_material_morph_result(material)
                .map_or(base.diffuse.w, |morph| base.diffuse.w * morph.mul.diffuse.w + morph.add.diffuse.w);
            if !self.is_material_visible(material) || alpha < 0.001
                || (hide_head && self.head_submesh_flags.get(mesh_index) == Some(&true))
            {
                continue;
            }
            let first = mesh.begin_index as usize;
            let Some(indices) = self.indices.get(first..first.saturating_add(mesh.index_count as usize)) else {
                continue;
            };
            for (index, triangle) in indices.chunks_exact(3).enumerate() {
                let first = first + index * 3;
                if hide_head && self.first_person_hidden_triangles.binary_search(&(first as u32)).is_ok() {
                    continue;
                }
                let position = |vertex: u32| {
                    let i = (vertex as usize).checked_mul(3)?;
                    Some(Vec3::from_slice(positions.get(i..i.checked_add(3)?)?))
                };
                let (Some(a), Some(b), Some(c)) = (position(triangle[0]), position(triangle[1]), position(triangle[2])) else {
                    continue;
                };
                // Moller-Trumbore in f64 so short segments and very small triangles can still hit.
                let a = a.as_dvec3();
                let ab = b.as_dvec3() - a;
                let ac = c.as_dvec3() - a;
                let across = ray64.cross(ac);
                let determinant = ab.dot(across);
                if determinant == 0.0 || !determinant.is_finite() {
                    continue;
                }
                let from_a = origin64 - a;
                let u = from_a.dot(across) / determinant;
                let cross = from_a.cross(ab);
                let v = ray64.dot(cross) / determinant;
                let fraction = ac.dot(cross) / determinant;
                if u >= 0.0 && v >= 0.0 && u + v <= 1.0 && (0.0..=nearest).contains(&fraction)
                    && (hit.is_none() || fraction < nearest)
                {
                    nearest = fraction;
                    hit = Some((first, triangle, [(1.0 - u - v) as f32, u as f32, v as f32], mesh.material_id));
                }
            }
        }
        let (first, triangle, barycentric, material) = hit?;
        let bone = self.triangle_contact_bone(first, barycentric)?;
        let rest = triangle.iter().zip(barycentric).fold(Vec3::ZERO, |rest, (&vertex, factor)| {
            rest + self.vertices[vertex as usize].position * factor
        });
        let fraction = nearest as f32;
        let point = (origin64 + ray64 * nearest).as_vec3();
        (point.is_finite() && rest.is_finite()).then_some((bone, point, rest, fraction, material as u32))
    }

    pub(crate) fn triangle_contact_bone(&self, first: usize, barycentric: [f32; 3]) -> Option<usize> {
        let triangle = self.indices.get(first..first.checked_add(3)?)?;
        let mut influences = HashMap::<usize, f32>::new();
        for (&vertex, factor) in triangle.iter().zip(barycentric) {
            let mut add = |bone: i32, weight: f32| {
                if weight > 0.0 && self.bone_manager.get_bone(bone as usize).is_some() {
                    *influences.entry(bone as usize).or_default() += weight * factor;
                }
            };
            match self.weights.get(vertex as usize)? {
                VertexWeight::Bdef1 { bone } => add(*bone, 1.0),
                VertexWeight::Bdef2 { bones, weight } | VertexWeight::Sdef { bones, weight, .. } => {
                    add(bones[0], *weight);
                    add(bones[1], 1.0 - weight);
                }
                VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } => {
                    for (&bone, &weight) in bones.iter().zip(weights) {
                        add(bone, weight);
                    }
                }
            }
        }
        influences.into_iter().max_by(|(a, x), (b, y)| x.total_cmp(y).then_with(|| b.cmp(a))).map(|(bone, _)| bone)
    }

    pub fn foot_ik_position(&self, side: usize) -> Option<[f32; 3]> {
        self.bone_manager.get_bone(self.foot_ik_index(side)?)
            .map(|foot| {
                let position = foot.local_to_world.w_axis.truncate() - self.foot_terrain_applied[side];
                [position.x, position.z, self.foot_lift[side]]
            })
    }

    pub(crate) fn start_player_ragdoll(&mut self, yaw: f32, scale: f32, velocity: Vec3, boxes: &[f32]) -> bool {
        if self.is_vrm || self.vr_enabled {
            return false;
        }
        self.player_ragdoll = PlayerRagdoll::new(&self.bone_manager, yaw, scale, velocity, boxes);
        if self.player_ragdoll.is_some() {
            self.body_grab.clear_all();
            self.body_pinch.clear();
            self.set_foot_terrain(&[0.0; 14]);
        }
        self.player_ragdoll.is_some()
    }

    pub(crate) fn stop_player_ragdoll(&mut self) {
        if self.player_ragdoll.take().is_some() {
            self.reset_physics();
        }
    }

    fn foot_ik_index(&self, side: usize) -> Option<usize> {
        let names = match side {
            0 => ["左足ＩＫ", "左足IK", "LeftFootIK"],
            _ => ["右足ＩＫ", "右足IK", "RightFootIK"],
        };
        names.into_iter().find_map(|name| {
            let index = self.bone_manager.find_bone_by_name(name)?;
            let bone = self.bone_manager.get_bone(index)?;
            let chain = bone.ik_config.as_ref()?;
            (!bone.deform_after_physics() && chain.links.len() >= 2).then_some(index)
        })
    }

    /// Per foot: model-space translation and normal. A zero normal clears contact.
    pub fn set_foot_terrain(&mut self, values: &[f32; 14]) {
        let value = |v: f32| if v.is_finite() { v.clamp(-8.0, 8.0) } else { 0.0 };
        for side in 0..2 {
            let i = side * 6;
            self.foot_terrain_targets[side] =
                Vec3::new(value(values[i]), value(values[i + 1]), value(values[i + 2]));
            let normal = Vec3::from_slice(&values[i + 3..i + 6]).normalize_or_zero();
            self.foot_terrain_grounded[side] = normal.y > 0.35;
            self.foot_terrain_normals[side] = if self.foot_terrain_grounded[side] { normal } else { Vec3::Y };
        }
        self.foot_terrain_pelvis_allowed = values[12] > 0.0;
        self.plant_crouching_feet = values[13] > 0.0;
    }

    fn apply_foot_terrain(&mut self, elapsed: f32) -> [Option<usize>; 2] {
        let mut ankles = [None; 2];
        if !self.foot_terrain_grounded.iter().any(|&grounded| grounded)
            && self.foot_terrain_offsets.iter().all(|offset| *offset == Vec3::ZERO)
            && self.foot_terrain_slopes.iter().all(|slope| *slope == glam::Vec2::ZERO)
            && self.foot_terrain_pelvis == 0.0
        {
            return ankles;
        }

        let blend = 1.0 - (-18.0 * elapsed).exp();
        let active = !self.vr_enabled && self.player_ragdoll.is_none();
        let mut feet = [None; 2];
        let mut leg_reaches = [0.0; 2];
        let mut contact = [0.0; 2];
        for side in 0..2 {
            self.foot_terrain_applied[side] = Vec3::ZERO;
            let mut target_offset = Vec3::ZERO;
            let mut target_slope = glam::Vec2::ZERO;
            if let Some(index) = self.foot_ik_index(side) {
                let foot = self.bone_manager.get_bone(index).unwrap();
                let chain = foot.ik_config.as_ref().unwrap();
                let ankle_index = chain.target_bone as usize;
                if let Some(ankle) = self.bone_manager.get_bone(ankle_index) {
                    feet[side] = Some(index);
                    let upper_leg_height = chain.links.iter()
                        .filter_map(|link| self.bone_manager.get_bone(link.bone_index as usize))
                        .map(|bone| bone.initial_position.y)
                        .fold(ankle.initial_position.y, f32::max);
                    leg_reaches[side] = (upper_leg_height - ankle.initial_position.y).max(1.0);
                    let lift = foot.animation_translate.y.max(0.0) / ankle.initial_position.y.max(1.0);
                    self.foot_lift[side] = lift;
                    if active && self.bone_manager.ik_enabled_for_bone(index) {
                        ankles[side] = Some(ankle_index);
                        contact[side] = if self.plant_crouching_feet { 1.0 } else { (1.0 - lift / 0.16).clamp(0.0, 1.0) };
                        if self.foot_terrain_grounded[side] {
                            target_offset = self.foot_terrain_targets[side] * contact[side];
                            let normal = self.foot_terrain_normals[side];
                            let limit = 30.0_f32.to_radians();
                            target_slope = glam::Vec2::new(
                                normal.z.atan2(normal.y).clamp(-limit, limit),
                                (-normal.x).atan2(normal.y).clamp(-limit, limit),
                            ) * contact[side];
                        }
                    }
                }
            }
            let offset = self.foot_terrain_offsets[side].lerp(target_offset, blend);
            self.foot_terrain_offsets[side] = if offset.length_squared() > 1e-8 { offset } else { Vec3::ZERO };
            let slope = self.foot_terrain_slopes[side].lerp(target_slope, blend);
            self.foot_terrain_slopes[side] = if slope.length_squared() > 1e-8 { slope } else { glam::Vec2::ZERO };
        }

        let [left, right] = self.foot_terrain_offsets;
        let reach = leg_reaches[0].min(leg_reaches[1]);
        let target_pelvis = if active && self.foot_terrain_pelvis_allowed
            && self.foot_terrain_grounded == [true, true]
            && (left.y - right.y).abs() > 0.015 * reach
        {
            left.y.min(right.y).clamp(-0.22 * reach, 0.0) * contact[0].min(contact[1])
        } else {
            0.0
        };
        self.foot_terrain_pelvis += (target_pelvis - self.foot_terrain_pelvis) * blend;
        if self.foot_terrain_pelvis.abs() < 1e-4 { self.foot_terrain_pelvis = 0.0; }
        let mut pelvis = None;
        let mut drop = Vec3::ZERO;
        if active && self.foot_terrain_pelvis != 0.0 {
            if let [Some(left_ankle), Some(right_ankle)] = ankles {
                pelvis = ["センター", "Center", "center"].into_iter()
                    .filter_map(|name| self.bone_manager.find_bone_by_name(name))
                    .find(|&center| {
                        self.bone_descends_from(left_ankle, center) && self.bone_descends_from(right_ankle, center)
                    });
            }
            if let Some(center) = pelvis {
                let bone = self.bone_manager.get_bone(center).unwrap();
                drop = Vec3::Y * self.foot_terrain_pelvis;
                let correction = bone.parent_to_world.inverse().transform_vector3(drop);
                self.bone_manager.set_bone_translation(center, bone.animation_translate + correction);
            }
        }

        for side in 0..2 {
            let Some(index) = feet[side].filter(|_| ankles[side].is_some()) else { continue };
            let foot = self.bone_manager.get_bone(index).unwrap();
            let inherited = if pelvis.is_some_and(|center| self.bone_descends_from(index, center)) {
                drop
            } else {
                Vec3::ZERO
            };
            let applied = self.foot_terrain_offsets[side];
            let correction = foot.parent_to_world.inverse().transform_vector3(applied - inherited);
            if correction.is_finite() {
                self.bone_manager.set_bone_translation(index, foot.animation_translate + correction);
                self.foot_terrain_applied[side] = applied;
            }
        }
        ankles
    }

    fn bone_descends_from(&self, index: usize, ancestor: usize) -> bool {
        let mut child = index;
        for _ in 0..self.bone_manager.bone_count() {
            let Some(parent) = self.bone_manager.get_bone(child).and_then(|bone| bone.parent_id()) else { break };
            if parent == ancestor { return true; }
            child = parent;
        }
        false
    }

    fn collect_sole_probes(&self) -> [FootSupport; 2] {
        std::array::from_fn(|side| {
            let Some(index) = self.foot_ik_index(side) else { return FootSupport::default() };
            let ik = self.bone_manager.get_bone(index).unwrap().ik_config.as_ref().unwrap();
            let ankle = ik.target_bone as usize;
            let belongs = self.bone_manager.driven_by(&[ankle]);
            let mut sources = vec![ankle, index];
            sources.extend(ik.links.iter().map(|link| link.bone_index as usize));
            let affected = self.bone_manager.driven_by(&sources);
            let grants = self.bone_manager.sorted_indices().iter().copied().filter(|&i| {
                let b = self.bone_manager.get_bone(i).unwrap();
                affected[i] && b.append_config.is_some() && !b.deform_after_physics()
            }).collect();
            let directions: [Vec3; 9] = std::array::from_fn(|i| {
                Vec3::new((i % 3) as f32 * 0.55 - 0.55, -1.0, (i / 3) as f32 * 0.55 - 0.55)
            });
            let mut best = [f32::NEG_INFINITY; 9];
            let mut samples = [None; 9];
            for (v, weight) in self.vertices.iter().zip(&self.weights) {
                let bone = match weight {
                    VertexWeight::Bdef1 { bone } => *bone,
                    VertexWeight::Bdef2 { bones, weight } | VertexWeight::Sdef { bones, weight, .. } =>
                        bones[usize::from(*weight < 0.5)],
                    VertexWeight::Qdef { bones, weights } | VertexWeight::Bdef4 { bones, weights } => {
                        let k = (0..4).max_by(|&a, &b| weights[a].total_cmp(&weights[b])).unwrap();
                        bones[k]
                    }
                } as usize;
                if !belongs.get(bone).copied().unwrap_or(false) { continue; }
                for (i, direction) in directions.iter().enumerate() {
                    let support = direction.dot(v.position);
                    if support > best[i] {
                        best[i] = support;
                        samples[i] = Some((v.position,bone));
                    }
                }
            }
            let mut probes = Vec::new();
            for sample in samples.into_iter().flatten() {
                if !probes.contains(&sample) { probes.push(sample); }
            }
            FootSupport { probes, grants }
        })
    }

    fn clear_sole_penetration(&mut self, ankles: [Option<usize>; 2]) {
        if ankles == [None, None] { return; }
        if self.sole_probes.is_none() { self.sole_probes = Some(self.collect_sole_probes()); }
        for (side, ankle) in ankles.into_iter().enumerate() {
            let Some(ankle) = ankle.filter(|_| self.foot_terrain_grounded[side]) else { continue };
            let Some(ik) = self.foot_ik_index(side) else { continue };
            let foot = self.bone_manager.get_global_transform(ik).w_axis.truncate();
            let ground = Vec3::new(foot.x, self.foot_terrain_targets[side].y, foot.z);
            let normal = self.foot_terrain_normals[side];
            let support = &self.sole_probes.as_ref().unwrap()[side];
            if self.foot_terrain_slopes[side] != glam::Vec2::ZERO {
                self.bone_manager.refresh_grants(&support.grants);
            }
            let mut penetration = f32::NEG_INFINITY;
            for &(point, bone) in &support.probes {
                let matrix = self.bone_manager.get_bone(bone).unwrap().get_skinning_matrix();
                penetration = penetration.max(normal.dot(ground - matrix.transform_point3(point)));
            }
            if !penetration.is_finite() || penetration.abs() <= 0.002
                || (penetration < 0.0 && !self.plant_crouching_feet) { continue; }
            let ankle_pose = self.bone_manager.get_global_transform(ankle);
            let rest_height = self.bone_manager.get_bone(ankle).unwrap().initial_position.y.abs();
            let reach = rest_height.max(0.1);
            let height = (penetration / normal.y).clamp(-reach, reach);
            let shift = Vec3::Y * height;
            self.bone_manager.lift_ik_target(ik, shift);
            self.foot_terrain_applied[side] += shift;
            let mut corrected = ankle_pose;
            corrected.w_axis = self.bone_manager.get_global_transform(ankle).w_axis;
            self.bone_manager.apply_world_rotation(ankle, corrected);
            self.bone_manager.refresh_grants(&support.grants);
        }
    }

    fn apply_ankle_slopes(&mut self, ankles: [Option<usize>; 2]) {
        for (side, index) in ankles.into_iter().enumerate() {
            let Some(index) = index else { continue };
            let slope = self.foot_terrain_slopes[side];
            if slope == glam::Vec2::ZERO { continue; }
            let transform = self.bone_manager.get_global_transform(index);
            let (scale, rotation, position) = transform.to_scale_rotation_translation();
            let tilt = Quat::from_rotation_x(slope.x) * Quat::from_rotation_z(slope.y);
            let target = Mat4::from_scale_rotation_translation(scale, tilt * rotation, position);
            self.bone_manager.apply_world_rotation(index, target);
        }
    }

    pub(crate) fn set_world_cloth_terrain(
        &mut self,
        frame: Option<crate::physics::cloth_terrain::RenderFrame>,
        anchor: glam::DVec3,
        boxes: Option<&[f32]>,
    ) {
        if let Some(frame) = frame {
            self.terrain_sdf.update_frame(frame);
            if let Some(values) = boxes {
                use crate::physics::cloth_terrain::{BOX_STRIDE, MAX_SDF_BOXES};
                use crate::physics::terrain_sdf::SdfBox;
                let mut sdf_boxes = Vec::with_capacity((values.len() / BOX_STRIDE).min(MAX_SDF_BOXES));
                for entry in values.chunks_exact(BOX_STRIDE).take(MAX_SDF_BOXES) {
                    let center = anchor + glam::Vec3::from_slice(entry).as_dvec3();
                    let half = glam::Vec3::from_slice(&entry[3..6]);
                    let rot = glam::Quat::from_slice(&entry[6..10]);
                    if center.is_finite()
                        && half.is_finite()
                        && half.min_element() > 0.0
                        && rot.is_finite()
                        && rot.length_squared() >= 0.5
                    {
                        sdf_boxes.push(SdfBox {
                            center,
                            half,
                            rotation: rot.normalize(),
                        });
                    }
                }
                self.terrain_sdf.rebuild_if_needed(frame.origin, &sdf_boxes);
            }
            if let Some(physics) = &mut self.physics {
                physics.set_cloth_terrain(frame, anchor, boxes);
            }
        } else {
            self.terrain_sdf.clear();
            if let Some(physics) = &mut self.physics {
                physics.clear_cloth_terrain();
            }
        }
    }

    pub(crate) fn apply_physics_sidecar(&mut self, exclusions: &[[usize; 2]], damping: f32, inertia: f32) {
        if let Some(physics) = &mut self.physics {
            physics.apply_sidecar(exclusions, damping, inertia, &self.rigid_bodies);
        }
    }

    pub fn init_physics(&mut self) -> bool {
        let bone_count = self.bone_manager.bone_count();
        self.physics_bone_transforms_buf
            .resize(bone_count, Mat4::IDENTITY);
        for i in 0..bone_count {
            self.physics_bone_transforms_buf[i] = self.bone_manager.get_global_transform(i);
        }
        if self.rest_bone_transforms.is_empty() {
            self.rest_bone_transforms = self.physics_bone_transforms_buf.clone();
        }

        let mut bullet_ready = false;
        if !self.rigid_bodies.is_empty() {
            match MMDPhysics::new() {
                Some(mut physics) => {
                    physics.build_physics(
                        &self.rigid_bodies,
                        &self.joints,
                        &self.physics_bone_transforms_buf,
                    );
                    let head = HEAD_BONE_NAMES.iter()
                        .find_map(|name| self.bone_manager.find_bone_by_name(name));
                    if let Some(head) = head {
                        physics.bind_head_attachments(head, &self.bone_manager.collect_descendants(head));
                    }
                    physics.bind_touch_bodies(&self.bone_manager);
                    physics.apply_contact_exclusions(&self.physics_contact_exclusions);
                    let ignored_overlaps = physics.ignore_initial_kinematic_overlaps(0.001);
                    if ignored_overlaps > 0 {
                        log::info!("[Bullet3] Ignored {ignored_overlaps} penetrated kinematic/dynamic pairs in the initial PMX pose");
                    }
                    let ignored_dynamic_overlaps = physics.ignore_initial_dynamic_overlaps(0.02);
                    if ignored_dynamic_overlaps > 0 {
                        log::info!("[Bullet3] Ignored {ignored_dynamic_overlaps} deeply overlapped, unjointed dynamic pairs in the initial PMX pose");
                    }
                    physics.initialize(&self.physics_bone_transforms_buf);
                    self.physics = Some(physics);
                    bullet_ready = true;
                }
                None => {
                    log::error!("[Bullet3] 物理世界创建失败，跳过刚体物理初始化");
                }
            }
        } else {
            log::debug!("模型没有刚体数据，跳过 Bullet 刚体初始化");
        }

        if !self.is_vrm {
            let empty_set = std::collections::HashSet::new();
            let dynamic_bones = self
                .physics
                .as_ref()
                .map_or(&empty_set, |p| p.get_dynamic_bone_indices());
            self.breast_physics = BreastPhysics::from_skeleton(&self.bone_manager, dynamic_bones);
            if !self.original_positions.is_empty() {
                self.rebuild_anti_clipping_data();
            }
        } else {
            self.breast_physics = None;
            self.anti_clipping = None;
        }

        let any_ready = bullet_ready || self.breast_physics.is_some();
        if any_ready {
            self.physics_enabled = true;
        }
        any_ready
    }

    fn rebuild_anti_clipping_data(&mut self) {
        self.cloth_mesh = None;
        if self.is_vrm || self.rigid_bodies.is_empty() || self.original_positions.is_empty() {
            self.anti_clipping = None;
            return;
        }
        let bone_count = self.bone_manager.bone_count();
        let rest_transforms = if self.rest_bone_transforms.len() == bone_count {
            self.rest_bone_transforms.clone()
        } else {
            (0..bone_count)
                .map(|i| self.bone_manager.get_global_transform(i))
                .collect()
        };
        self.anti_clipping = AntiClippingData::build(
            &self.rigid_bodies,
            &self.bone_manager,
            &self.bone_indices,
            &self.bone_weights,
            &self.original_positions,
            &rest_transforms,
        );
    }

    fn update_breast_physics(&mut self, delta_time: f32) {
        if self.is_vrm || !self.physics_enabled || self.breast_physics.is_none() {
            return;
        }
        let config = crate::physics::config::get_config();
        let model_transform = self.model_transform;
        if let Some(mut bp) = self.breast_physics.take() {
            bp.set_touch_probe(self.active_model_touch());
            let grab = self
                .body_grab
                .procedural_breast_grab(&self.bone_manager)
                .or_else(|| self.body_pinch.procedural_breast_grab(&self.bone_manager));
            bp.set_grab(grab);
            bp.update(&mut self.bone_manager, model_transform, delta_time, &config);
            self.breast_physics = Some(bp);
        }
    }

    pub fn anti_clipping_collider_count(&self) -> usize {
        if self.is_vrm || !self.physics_enabled || !crate::physics::config::get_config().anti_clipping_enabled {
            return 0;
        }
        let body_count = self.anti_clipping.as_ref().map_or(0, |a| a.collider_count());
        let terrain_count = self.physics.as_ref().map_or(0, |p| p.gpu_terrain_box_count());
        (body_count + terrain_count).min(crate::physics::MAX_GPU_COLLIDERS)
    }

    pub fn anti_clipping_vertex_masks(&mut self) -> Option<&[u32]> {
        if self.is_vrm || self.rigid_bodies.is_empty() {
            return None;
        }
        if self.anti_clipping.is_none() && !self.original_positions.is_empty() {
            self.rebuild_anti_clipping_data();
        }
        self.anti_clipping.as_ref().map(|a| a.vertex_masks())
    }

    pub fn pack_anti_clipping_colliders(&mut self) -> &[f32] {
        if self.is_vrm || !self.physics_enabled || !crate::physics::config::get_config().anti_clipping_enabled {
            self.gpu_collider_buf.clear();
            return &self.gpu_collider_buf;
        }
        self.gpu_collider_buf.clear();
        let mut packed = 0usize;
        if let Some(ref ac) = self.anti_clipping {
            packed = ac.pack_gpu_colliders(&self.bone_manager, &mut self.gpu_collider_buf);
            let remaining = crate::physics::MAX_GPU_COLLIDERS.saturating_sub(packed);
            if remaining > 0 {
                if let Some(ref physics) = self.physics {
                    physics.pack_gpu_terrain_boxes(&mut self.gpu_collider_buf, remaining);
                }
            }
        }
        let _ = packed;
        &self.gpu_collider_buf
    }

    /// 仅打包身体代理胶囊（网格布料模式由 3D SDF 处理方块碰撞，避免重复逐点推出）
    pub fn pack_body_colliders_only(&mut self) -> &[f32] {
        if self.is_vrm || !self.physics_enabled || !crate::physics::config::get_config().anti_clipping_enabled {
            self.gpu_collider_buf.clear();
            return &self.gpu_collider_buf;
        }
        self.gpu_collider_buf.clear();
        if let Some(ref ac) = self.anti_clipping {
            ac.pack_gpu_colliders(&self.bone_manager, &mut self.gpu_collider_buf);
        }
        &self.gpu_collider_buf
    }

    pub(crate) fn set_mesh_cloth_excluded_roots<'a>(&mut self, roots: impl Iterator<Item = &'a str>) {
        self.mesh_cloth_excluded_bones.clear();
        for root in roots.filter_map(|name| self.bone_manager.find_bone_by_name(name)) {
            self.mesh_cloth_excluded_bones.insert(root);
            self.mesh_cloth_excluded_bones.extend(self.bone_manager.collect_descendants(root));
        }
        self.cloth_mesh = None;
        self.rebuild_arrangement_rig();
    }

    pub(crate) fn rebuild_arrangement_rig(&mut self) {
        self.arrangement_rig = ArrangementRig::build(
            &self.bone_manager, &self.rigid_bodies, &self.joints, &self.mesh_cloth_excluded_bones,
        );
    }

    /// 懒加载构建并返回 PMX 动态布料网格拓扑（仅需首次上传到 GPU SSBO）
    pub fn cloth_mesh_data(&mut self) -> Option<&ClothMeshData> {
        if self.is_vrm || self.rigid_bodies.is_empty() || self.original_positions.is_empty() {
            return None;
        }
        if self.cloth_mesh.is_none() {
            self.cloth_mesh = ClothMeshData::build(
                &self.rigid_bodies,
                &self.bone_manager,
                &self.bone_indices,
                &self.bone_weights,
                &self.original_positions,
                &self.original_normals,
                &self.indices,
                &self.mesh_cloth_excluded_bones,
            );
        }
        self.cloth_mesh.as_ref()
    }

    pub fn build_cloth_terrain_frame_uniforms(
        &mut self,
        consume_reset: bool,
    ) -> Option<ClothTerrainFrameUniforms> {
        self.terrain_sdf.build_frame_uniforms(consume_reset)
    }

    pub fn cloth_terrain_sdf_data(&self) -> Option<&[f32]> {
        if self.terrain_sdf.has_solid() {
            Some(self.terrain_sdf.data())
        } else {
            None
        }
    }

    pub fn cloth_terrain_sdf_boxes(&self) -> &[f32] {
        self.terrain_sdf.gpu_boxes_data()
    }

    pub(crate) fn set_garment_roots(&mut self, sleeves: &str) {
        self.garment = self.physics.as_ref().and_then(|physics| {
            super::garment::Garment::build(&self.bone_manager, physics.get_dynamic_bone_indices(), sleeves)
        }).map(Box::new);
    }

    pub(crate) fn set_skirt_roots(&mut self, roots: &str) {
        if let Some(garment) = &mut self.garment {
            garment.bind_skirt(&self.bone_manager, roots);
        }
    }

    /// 重置物理系统
    pub fn reset_physics(&mut self) {
        if let Some(garment) = &mut self.garment {
            garment.reset();
        }
        if let Some(ref mut physics) = self.physics {
            physics.request_reset();
        }
        if let Some(ref mut bp) = self.breast_physics {
            bp.reset();
        }
        self.terrain_sdf.request_reset();
        self.body_grab.clear_all();
        self.body_pinch.clear();
    }

    pub(crate) fn set_body_physics_suspended(&mut self, suspended: bool) {
        if self.body_physics_suspended != suspended {
            self.body_physics_suspended = suspended;
            self.reset_physics();
        }
    }

    /// 启用/禁用物理
    pub fn set_physics_enabled(&mut self, enabled: bool) {
        if self.physics_enabled != enabled {
            self.reset_physics();
            self.physics_enabled = enabled;
        }
    }

    /// 获取物理是否启用
    pub fn is_physics_enabled(&self) -> bool {
        self.physics_enabled && self.physics.is_some()
    }

    /// 获取物理系统是否已初始化
    pub fn has_physics(&self) -> bool {
        self.physics.is_some()
    }

    /// 更新物理模拟（Bullet3）
    ///
    /// 流程：sync_bodies → stepSimulation → sync_bones
    /// 所有中间数据复用预分配缓冲区，零堆分配。
    pub fn update_physics(&mut self, delta_time: f32) {
        self.update_physics_with_fps_cap(delta_time, 0.0);
    }

    pub fn update_physics_with_fps_cap(&mut self, delta_time: f32, physics_fps_cap: f32) {
        // 全局开关 + per-model 开关双重检查
        if !crate::physics::config::get_config().enabled
            || !self.physics_enabled
            || self.physics.is_none()
        {
            return;
        }

        self.bone_manager.refresh_pose_for_physics();

        // 收集骨骼变换（复用缓冲区，resize + 索引赋值避免 push 分支开销）
        let bone_count = self.bone_manager.bone_count();
        self.physics_bone_transforms_buf
            .resize(bone_count, Mat4::IDENTITY);
        for i in 0..bone_count {
            self.physics_bone_transforms_buf[i] = self.bone_manager.get_global_transform(i);
        }
        for (index, arrangement) in self.arrangements.iter().chain(self.arrangement_preview.iter()).enumerate() {
            if arrangement.collision {
                arrangement.apply_to_rig(
                    &self.bone_manager, &mut self.physics_bone_transforms_buf, &mut self.arrangement_affected,
                    self.physics.as_ref(), false, &self.arrangement_rig, &self.arrangements[..index],
                );
            }
        }

        let model_transform = self.model_transform;
        let model_is_gliding = self.model_is_gliding;

        // 拆分借用：先取出 physics 避免同时借用 self
        let mut physics = self.physics.take().unwrap();

        // Advance kinematic colliders and dynamics on the same fixed clock.
        physics.set_gliding(model_is_gliding);
        physics.set_touch_probe(self.active_model_touch());
        let mut cloth_grabs = self.body_grab.bullet_cloth_grabs(&self.bone_manager);
        if let Some(pinch_grab) = self.body_pinch.bullet_cloth_grab(&self.bone_manager) {
            cloth_grabs.push(pinch_grab);
        }
        physics.set_cloth_grabs(cloth_grabs);
        physics.set_cloth_holds(self.body_grab.bullet_cloth_holds(&self.bone_manager));
        physics.advance_with_fps_cap(
            &self.physics_bone_transforms_buf,
            delta_time,
            model_transform,
            physics_fps_cap,
        );


        // 3. 同步物理结果回骨骼（复用内部缓冲区）
        let dynamic_bone_transforms =
            physics.get_dynamic_bone_transforms(&self.physics_bone_transforms_buf);

        for &(bone_idx, transform) in dynamic_bone_transforms {
            self.bone_manager
                .set_global_transform_physics(bone_idx, transform);
        }

        if let Some(garment) = &mut self.garment {
            if self.body_grab.has_cloth_activity() {
                garment.reset();
            } else {
                garment.apply(&mut self.bone_manager, delta_time);
            }
        }
        let physics_bone_indices = physics.get_dynamic_bone_indices();
        self.bone_manager
            .set_physics_bone_indices(physics_bone_indices);
        self.bone_manager
            .update_non_physics_children(physics_bone_indices);

        // 归还所有权
        self.physics = Some(physics);
    }

    /// 结束物理更新，清除物理骨骼保护
    /// 在 tick_animation 结束时调用
    fn end_physics_update(&mut self) {
        self.bone_manager.clear_physics_bone_indices();
    }

    /// 获取物理调试信息（JSON 格式）
    pub fn get_physics_debug_info(&self) -> String {
        use crate::physics::PhysicsMode;

        if let Some(ref physics) = self.physics {
            let mut info = String::from("{\n");

            // 刚体信息
            info.push_str("  \"rigid_bodies\": [\n");
            for (i, rb) in physics.rigid_bodies.iter().enumerate() {
                let type_str = match rb.physics_mode {
                    PhysicsMode::FollowBone => "FollowBone",
                    PhysicsMode::Physics => "Physics",
                    PhysicsMode::PhysicsWithBone => "PhysicsWithBone",
                };
                let escaped_name = rb.name.replace('\\', "\\\\").replace('"', "\\\"");
                info.push_str(&format!(
                    "    {{\"index\": {}, \"name\": \"{}\", \"type\": \"{}\", \"bone\": {}, \"mass\": {:.3}}}",
                    i, escaped_name, type_str, rb.bone_index, rb.mass
                ));
                if i < physics.rigid_bodies.len() - 1 {
                    info.push_str(",\n");
                } else {
                    info.push_str("\n");
                }
            }
            info.push_str("  ],\n");

            // 统计信息
            let kinematic_count = physics
                .rigid_bodies
                .iter()
                .filter(|rb| rb.physics_mode == PhysicsMode::FollowBone)
                .count();
            let dynamic_count = physics
                .rigid_bodies
                .iter()
                .filter(|rb| rb.physics_mode == PhysicsMode::Physics)
                .count();
            let dynamic_bone_count = physics
                .rigid_bodies
                .iter()
                .filter(|rb| rb.physics_mode == PhysicsMode::PhysicsWithBone)
                .count();

            info.push_str(&format!(
                "  \"stats\": {{\"total_rb\": {}, \"kinematic\": {}, \"dynamic\": {}, \"dynamic_bone\": {}, \"joints\": {}}}\n",
                physics.rigid_bodies.len(), kinematic_count, dynamic_count, dynamic_bone_count, physics.joint_count()
            ));

            info.push_str("}");
            info
        } else {
            String::from("{\"error\": \"no physics\"}")
        }
    }

    // ======== VR 联动 ========

    pub fn set_vr_enabled(&mut self, enabled: bool) {
        if enabled && !self.vr_enabled {
            self.body_grab.clear_all();
            self.body_pinch.clear();
        }
        self.vr_enabled = enabled;
    }

    pub fn is_vr_enabled(&self) -> bool {
        self.vr_enabled
    }

    pub(crate) fn set_vr_tracking_frame(&mut self, frame: Option<VrTrackingFrame>) {
        self.vr_tracking_frame = frame;
        if let Some(frame) = frame {
            self.vr_tracking_data = frame.to_tracking_packet();
        } else {
            self.vr_tracking_data = [0.0; 21];
        }
    }

    /// 设置 VR 追踪数据（长度必须为 21）
    pub fn set_vr_tracking_data(&mut self, data: &[f32]) {
        if data.len() == 21 {
            self.vr_tracking_data.copy_from_slice(data);
            let arm_ik_calibration = self
                .vr_tracking_frame
                .map(|frame| frame.arm_ik_calibration)
                .unwrap_or_else(ArmIkCalibration::default);
            let body_calibration = self
                .vr_tracking_frame
                .map(|frame| frame.body_calibration)
                .unwrap_or_default();
            self.vr_tracking_frame = Some(VrTrackingFrame::from_tracking_packet(
                &self.vr_tracking_data,
                arm_ik_calibration,
                body_calibration,
            ));
        }
    }

    pub fn set_vr_ik_strength(&mut self, strength: f32) {
        self.vr_ik_strength = strength.clamp(0.0, 1.0);
    }

    pub fn vr_tracking_data(&self) -> &[f32; 21] {
        &self.vr_tracking_data
    }

    pub fn vr_ik_strength(&self) -> f32 {
        self.vr_ik_strength
    }

    pub fn vr_debug_snapshot(&self) -> ModelVrDebugSnapshot {
        ModelVrDebugSnapshot {
            head_local_model: self.vr_debug_state.head_local_model,
            body_anchor_model: self.vr_debug_state.body_anchor_model,
            left_palm_target_model: self.vr_debug_state.left_palm_target_model,
            right_palm_target_model: self.vr_debug_state.right_palm_target_model,
            left_auto_wrist_offset_model: self.vr_debug_state.left_auto_wrist_offset_model,
            right_auto_wrist_offset_model: self.vr_debug_state.right_auto_wrist_offset_model,
            left_wrist_solved_model: self.vr_debug_state.left_wrist_solved_model,
            right_wrist_solved_model: self.vr_debug_state.right_wrist_solved_model,
            left_wrist_error_cm: self.vr_debug_state.left_wrist_error_cm,
            right_wrist_error_cm: self.vr_debug_state.right_wrist_error_cm,
        }
    }

    pub(crate) fn vr_debug_state(&self) -> VrDebugState {
        self.vr_debug_state
    }

    // ======== VR 手部模式 ========

    /// 初始化手部子网格检测（基于骨骼权重判断左/右手归属）
    fn init_hand_detection(&mut self) {
        if self.hand_detection_initialized {
            return;
        }
        self.hand_detection_initialized = true;

        // 收集左/右手骨骼索引
        let left_names = [
            "左腕",
            "左手首",
            "左親指０",
            "左親指１",
            "左親指２",
            "左人指１",
            "左人指２",
            "左人指３",
            "左中指１",
            "左中指２",
            "左中指３",
            "左薬指１",
            "左薬指２",
            "左薬指３",
            "左小指１",
            "左小指２",
            "左小指３",
        ];
        let right_names = [
            "右腕",
            "右手首",
            "右親指０",
            "右親指１",
            "右親指２",
            "右人指１",
            "右人指２",
            "右人指３",
            "右中指１",
            "右中指２",
            "右中指３",
            "右薬指１",
            "右薬指２",
            "右薬指３",
            "右小指１",
            "右小指２",
            "右小指３",
        ];

        let mut left_bones = std::collections::HashSet::new();
        let mut right_bones = std::collections::HashSet::new();

        for name in &left_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                left_bones.insert(idx as i32);
            }
        }
        for name in &right_names {
            if let Some(idx) = self.bone_manager.find_bone_by_name(name) {
                right_bones.insert(idx as i32);
            }
        }

        log::info!(
            "VR 手部检测: 左手骨骼={}, 右手骨骼={}",
            left_bones.len(),
            right_bones.len()
        );

        if left_bones.is_empty() && right_bones.is_empty() {
            self.hand_submesh_flags = vec![0u8; self.submeshes.len()];
            log::warn!("未找到手部骨骼，手部模式不可用");
            return;
        }

        // 对每个子网格，统计顶点的骨骼权重归属
        self.hand_submesh_flags = Vec::with_capacity(self.submeshes.len());

        for submesh in &self.submeshes {
            let begin = submesh.begin_index as usize;
            let count = submesh.index_count as usize;
            let mut left_weight_sum = 0.0f32;
            let mut right_weight_sum = 0.0f32;
            let mut total_weight_sum = 0.0f32;

            for idx_offset in 0..count {
                let index_pos = begin + idx_offset;
                if index_pos >= self.indices.len() {
                    break;
                }
                let vi = self.indices[index_pos] as usize;
                if vi >= self.weights.len() {
                    continue;
                }

                // 提取该顶点的骨骼索引和权重
                let pairs: Vec<(i32, f32)> = match &self.weights[vi] {
                    VertexWeight::Bdef1 { bone } => vec![(*bone, 1.0)],
                    VertexWeight::Bdef2 { bones, weight } => {
                        vec![(bones[0], *weight), (bones[1], 1.0 - *weight)]
                    }
                    VertexWeight::Bdef4 { bones, weights } => {
                        (0..4).map(|j| (bones[j], weights[j])).collect()
                    }
                    VertexWeight::Sdef { bones, weight, .. } => {
                        vec![(bones[0], *weight), (bones[1], 1.0 - *weight)]
                    }
                    VertexWeight::Qdef { bones, weights } => {
                        (0..4).map(|j| (bones[j], weights[j])).collect()
                    }
                };

                for (bone_id, w) in &pairs {
                    total_weight_sum += w;
                    if left_bones.contains(bone_id) {
                        left_weight_sum += w;
                    }
                    if right_bones.contains(bone_id) {
                        right_weight_sum += w;
                    }
                }
            }

            // 阈值：超过 60% 权重属于某只手则标记
            let flag = if total_weight_sum > 0.0 {
                let left_ratio = left_weight_sum / total_weight_sum;
                let right_ratio = right_weight_sum / total_weight_sum;
                if left_ratio > 0.6 {
                    1u8
                } else if right_ratio > 0.6 {
                    2u8
                } else {
                    0u8
                }
            } else {
                0u8
            };

            self.hand_submesh_flags.push(flag);

            if flag != 0 {
                let mat_name = self
                    .materials
                    .get(submesh.material_id as usize)
                    .map(|m| m.name.as_str())
                    .unwrap_or("?");
                let side = if flag == 1 { "左手" } else { "右手" };
                log::info!(
                    "  [{}] submesh={}, material={}",
                    side,
                    self.hand_submesh_flags.len() - 1,
                    mat_name
                );
            }
        }
    }

    /// 设置 VR 手部渲染模式
    /// mode: 0=全身（恢复）, 1=仅左手, 2=仅右手
    pub fn set_vr_hand_mode(&mut self, mode: u8) {
        if !self.hand_detection_initialized {
            self.init_hand_detection();
        }

        let old_mode = self.vr_hand_mode;
        self.vr_hand_mode = mode;

        if mode == old_mode {
            return;
        }

        self.refresh_effective_material_visibility();
    }

    pub fn memory_usage(&self) -> u64 {
        use std::mem::size_of;
        let mut total: u64 = 0;

        // 静态数据
        total += (self.vertices.capacity() * size_of::<RuntimeVertex>()) as u64;
        total += (self.indices.capacity() * size_of::<u32>()) as u64;
        total += (self.weights.capacity() * size_of::<VertexWeight>()) as u64;
        total += (self.materials.capacity() * size_of::<MmdMaterial>()) as u64;
        total += (self.submeshes.capacity() * size_of::<SubMesh>()) as u64;
        // texture_paths: 每个 String 有堆分配
        for s in &self.texture_paths {
            total += s.capacity() as u64;
        }
        total += (self.texture_paths.capacity() * size_of::<String>()) as u64;

        // PMX 原始数据（刚体/关节）
        total +=
            (self.rigid_bodies.capacity() * size_of::<mmd::pmx::rigid_body::RigidBody>()) as u64;
        total += (self.joints.capacity() * size_of::<mmd::pmx::joint::Joint>()) as u64;

        // 运行时更新缓冲区
        total += (self.update_positions.capacity() * size_of::<Vec3>()) as u64;
        total += (self.update_normals.capacity() * size_of::<Vec3>()) as u64;
        total += (self.update_uvs.capacity() * size_of::<Vec2>()) as u64;
        total += (self.update_positions_raw.capacity() * size_of::<f32>()) as u64;
        total += (self.update_normals_raw.capacity() * size_of::<f32>()) as u64;
        total += (self.update_uvs_raw.capacity() * size_of::<f32>()) as u64;
        total += (self.sphere_uvs.capacity() * size_of::<f32>()) as u64;

        // GPU 蒙皮缓冲区
        total += (self.bone_indices.capacity() * size_of::<i32>()) as u64;
        total += (self.bone_weights.capacity() * size_of::<f32>()) as u64;
        total += (self.original_positions.capacity() * size_of::<f32>()) as u64;
        total += (self.original_normals.capacity() * size_of::<f32>()) as u64;

        // GPU Morph 稀疏 CSR 缓冲区
        total += (self.gpu_morph_offsets.capacity() * size_of::<u32>()) as u64;
        total += (self.gpu_morph_weights.capacity() * size_of::<f32>()) as u64;
        total += (self.vertex_morph_indices.capacity() * size_of::<usize>()) as u64;

        // GPU UV Morph 稀疏 CSR 缓冲区
        total += (self.gpu_uv_morph_offsets.capacity() * size_of::<u32>()) as u64;
        total += (self.gpu_uv_morph_weights.capacity() * size_of::<f32>()) as u64;
        total += (self.uv_morph_indices.capacity() * size_of::<usize>()) as u64;

        // 材质 Morph 结果缓存
        total += (self.material_morph_results_flat_cache.capacity() * size_of::<f32>()) as u64;

        // 物理缓冲区
        total += (self.physics_bone_transforms_buf.capacity() * size_of::<Mat4>()) as u64;
        total += (self.arrangements.capacity() * size_of::<Arrangement>()) as u64;
        total += self.arrangement_rig.memory_usage();
        total += (self.arrangement_pose.capacity() * size_of::<Mat4>()) as u64;
        total += (self.arrangement_preview_base.capacity() * size_of::<Mat4>()) as u64;
        total += (self.arrangement_affected.capacity() * size_of::<usize>()) as u64;

        // 材质可见性
        total += (self.material_visible.capacity() * size_of::<bool>()) as u64;
        total += (self.head_submesh_flags.capacity() * size_of::<bool>()) as u64;
        total += (self.first_person_hidden_triangles.capacity() * size_of::<u32>()) as u64;

        // 子系统估算
        total += self.bone_manager.memory_usage();
        total += self.morph_manager.memory_usage();

        // VPD 骨骼覆盖
        total += (self.vpd_bone_overrides.capacity()
            * (size_of::<usize>() + size_of::<(Vec3, Quat)>())) as u64;

        total
    }
}

fn java_tracking_input_from_packet(packet: &[f32; 21]) -> VrmTrackingInput {
    VrmTrackingInput {
        head: java_tracked_pose_from_slice(&packet[0..7]),
        right_hand: java_tracked_pose_from_slice(&packet[7..14]),
        left_hand: java_tracked_pose_from_slice(&packet[14..21]),
    }
}

fn java_tracked_pose_from_slice(values: &[f32]) -> TrackedPose {
    let rotation = Quat::from_xyzw(values[3], values[4], values[5], values[6]);
    let valid = rotation.length_squared() > 1e-6;

    TrackedPose {
        position: Vec3::new(values[0], values[1], values[2]),
        orientation: if valid {
            rotation.normalize()
        } else {
            Quat::IDENTITY
        },
        valid,
    }
}

fn sparse_morphs_fit_budget(
    vertices: usize,
    has_vertex_morph: bool,
    vertex_entries: usize,
    has_uv_morph: bool,
    uv_entries: usize,
) -> bool {
    const SPARSE_OFFSETS_LIMIT_BYTES: usize = 128 * 1024 * 1024;
    let vertex_words = if has_vertex_morph {
        let Some(header) = vertices.checked_add(1) else { return false; };
        let Some(payload) = vertex_entries.checked_mul(4) else { return false; };
        let Some(sum) = header.checked_add(payload) else { return false; };
        sum
    } else {
        0
    };
    let uv_words = if has_uv_morph {
        let Some(header) = vertices.checked_add(1) else { return false; };
        let Some(payload) = uv_entries.checked_mul(3) else { return false; };
        let Some(sum) = header.checked_add(payload) else { return false; };
        sum
    } else {
        0
    };
    vertex_words
        .checked_add(uv_words)
        .and_then(|words| words.checked_mul(std::mem::size_of::<u32>()))
        .is_some_and(|bytes| bytes <= SPARSE_OFFSETS_LIMIT_BYTES)
}

impl Default for MmdModel {
    fn default() -> Self {
        Self::new()
    }
}

fn normalized_material_visibility(source: &[bool], material_count: usize) -> Vec<bool> {
    if source.len() == material_count {
        return source.to_vec();
    }

    let mut visible = vec![true; material_count];
    for (index, value) in source.iter().copied().enumerate().take(material_count) {
        visible[index] = value;
    }
    visible
}

#[cfg(test)]
mod tests {
    #[test]
    fn sleep_phase_input_round_trips_and_clears_without_the_model_lock() {
        let input = super::SleepPhaseInput::new();
        assert_eq!(input.get(), None);
        input.set(712.5, 0.25);
        assert_eq!(input.get(), Some((712.5, 0.25)));
        input.set(0.0, 3.0);
        assert_eq!(input.get(), Some((0.0, 1.0)));
        input.set(-1.0, 1.0);
        assert_eq!(input.get(), None);
        input.set(f32::NAN, 1.0);
        assert_eq!(input.get(), None);
        let model = super::MmdModel::new();
        let shared = model.sleep_phase_input();
        shared.set(40.0, 0.5);
        assert_eq!(model.body_sleep_phase.get(), Some((40.0, 0.5)));
    }

    #[test]
    fn model_morph_preview_takes_precedence_over_vmd_and_restores_model_override() {
        use super::MmdModel;
        use crate::animation::{MorphKeyframe, Motion, VmdAnimation};
        use crate::morph::{Morph, MorphType};
        use std::sync::Arc;

        for cpu_skinning in [false, true] {
            let mut model = MmdModel::new();
            model.morph_manager.add_morph(Morph::new("mouth".into(), MorphType::Vertex));
            let mut motion = Motion::new();
            motion.insert_morph_keyframe("mouth", MorphKeyframe::new(0, 0.25));
            let base = model.animation_layer_manager.get_layer_mut(0).unwrap();
            base.set_animation(Some(Arc::new(VmdAnimation::from_motion(motion))));
            base.play();

            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.25);
            assert_eq!(model.model_morph_override(0), 0.0);

            model.set_model_morph_override(0, 0.60);
            model.set_model_morph_preview(vec![(0, 0.8)]);
            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.8);
            assert_eq!(model.model_morph_override(0), 0.60);

            model.morph_manager.set_morph_weight(0, 0.4);
            model.sync_gpu_morph_weights();
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.8);
            assert_eq!(model.effective_weights_buf[0], 0.8);

            model.set_model_morph_drag_preview(0, 0.0);
            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.0);
            assert_eq!(model.model_morph_override(0), 0.60);
            model.set_model_morph_drag_preview(-1, 0.0);
            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.8);

            model.set_model_morph_preview(vec![(0, 0.0)]);
            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.0);

            model.set_model_morph_preview(Vec::new());
            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.60);

            model.set_model_morph_override(0, 0.0);
            model.tick_animation_internal(0.0, cpu_skinning, 0.0);
            assert_eq!(model.morph_manager.get_morph_weight(0), 0.25);
            assert_eq!(model.model_morph_override(0), 0.0);
        }
    }

    #[test]
    fn surface_raycast_interpolates_rest_coordinates_and_resolves_dominant_bone() {
        use crate::morph::{Morph, MorphType, VertexMorphOffset};
        let mut model = MmdModel::new();
        model.bone_manager.add_bone(BoneLink::new("root".into()));
        model.bone_manager.add_bone(BoneLink::new("sleeve".into()));
        model.bone_manager.build_hierarchy();

        let rest = [
            Vec3::new(0.0, 0.0, -3.0),
            Vec3::new(4.0, 0.0, -5.0),
            Vec3::new(0.0, 4.0, -7.0),
        ];
        model.vertices = rest.into_iter().map(|position| RuntimeVertex {
            position, normal: Vec3::Z, uv: Vec2::ZERO,
        }).collect();
        model.weights = vec![
            VertexWeight::Bdef1 { bone: 0 },
            VertexWeight::Bdef1 { bone: 1 },
            VertexWeight::Bdef2 { bones: [1, 0], weight: 0.75 },
        ];
        model.materials.resize_with(2, MmdMaterial::default);
        model.indices = vec![0, 1, 2];
        model.submeshes.push(SubMesh::new(0, 3, 1));
        model.init_material_visibility();
        let displacement = Vec3::new(0.0, 0.0, 5.0);
        let mut morph = Morph::new("damage".into(), MorphType::Vertex);
        for vertex_index in 0..3 {
            morph.vertex_offsets.push(VertexMorphOffset { vertex_index, offset: displacement });
        }
        morph.weight = 1.0;
        model.morph_manager.add_morph(morph);

        // The hit has barycentric weights [0.25, 0.50, 0.25].
        let expected_rest = Vec3::new(2.0, 1.0, -5.0);
        let origin = Vec3::new(2.0, 1.0, 2.0);
        let end = Vec3::new(2.0, 1.0, -6.0);
        let (bone, position, anchor, fraction, material) =
            model.raycast_model_surface(origin, end, false).unwrap();
        assert_eq!((bone, material), (1, 1));
        assert_eq!(fraction, 0.25);
        assert_eq!(position, expected_rest + displacement);
        assert_eq!(anchor, expected_rest);

        // A different rendered mesh (e.g. after GPU cloth) still uses the original anchors.
        let rendered: Vec<_> = rest.iter().flat_map(|&p| (p + displacement + Vec3::Z).to_array()).collect();
        let (_, position, anchor, fraction, _) =
            model.raycast_rendered_model_surface(origin, end, false, &rendered).unwrap();
        assert_eq!(fraction, 0.125);
        assert_eq!(position, expected_rest + displacement + Vec3::Z);
        assert_eq!(anchor, expected_rest);
        assert!(model.raycast_rendered_model_surface(origin, end, false, &rendered[..6]).is_none());
        assert!(model.raycast_model_surface(origin, Vec3::new(2.0, 1.0, 1.0), false).is_none());
        assert!(model.raycast_model_surface(origin, origin, false).is_none());
        assert!(model.raycast_model_surface(Vec3::splat(f32::NAN), end, false).is_none());

        assert_eq!(model.raycast_model_surface(origin, origin.with_z(0.0), false).unwrap().3, 1.0);
        model.first_person_hidden_triangles.push(0);
        assert!(model.raycast_model_surface(origin, end, true).is_none());
        assert!(model.raycast_model_surface(origin, end, false).is_some());
        model.materials[1].diffuse.w = 0.0;
        assert!(model.raycast_model_surface(origin, end, false).is_none());
        model.materials[1].diffuse.w = 1.0;
        model.set_material_visible(1, false);
        assert!(model.raycast_model_surface(origin, end, false).is_none());
    }

    #[test]
    fn bounds_combined_sparse_gpu_morph_buffers() {
        // High-poly model (e.g. 108k verts, 800k non-zero vertex morph entries => ~13.2 MB) easily fits
        assert!(super::sparse_morphs_fit_budget(108_133, true, 800_383, false, 0));
        // Exceeding 128 MB sparse budget (~8.5M entries * 16B) is rejected
        assert!(!super::sparse_morphs_fit_budget(100_000, true, 8_500_000, false, 0));
        // Overflow protection
        assert!(!super::sparse_morphs_fit_budget(usize::MAX, true, 1, false, 0));
    }

    #[test]
    fn sparse_csr_vertex_and_uv_morphs_pack_accurately() {
        use crate::morph::{Morph, MorphType, UvMorphOffset, VertexMorphOffset};
        let mut model = MmdModel::new();
        model.vertices = vec![RuntimeVertex { position: Vec3::ZERO, normal: Vec3::Y, uv: Vec2::ZERO }; 4];

        let mut vm0 = Morph::new("blink".into(), MorphType::Vertex);
        vm0.vertex_offsets.push(VertexMorphOffset { vertex_index: 1, offset: Vec3::new(0.5, -0.25, 1.0) });
        vm0.vertex_offsets.push(VertexMorphOffset { vertex_index: 2, offset: Vec3::ZERO }); // zero ignored
        vm0.vertex_offsets.push(VertexMorphOffset { vertex_index: 99, offset: Vec3::ONE }); // out-of-range ignored
        model.morph_manager.add_morph(vm0);

        let mut vm1 = Morph::new("smile".into(), MorphType::Vertex);
        vm1.vertex_offsets.push(VertexMorphOffset { vertex_index: 1, offset: Vec3::new(0.0, 2.0, 0.0) });
        vm1.vertex_offsets.push(VertexMorphOffset { vertex_index: 3, offset: Vec3::new(-1.0, 0.0, 0.5) });
        model.morph_manager.add_morph(vm1);

        let mut um0 = Morph::new("eye_uv".into(), MorphType::Uv);
        um0.uv_offsets.push(UvMorphOffset { vertex_index: 2, offset: glam::Vec4::new(0.25, -0.5, 0.0, 0.0) });
        model.morph_manager.add_morph(um0);

        assert!(model.gpu_morphs_fit_budget());
        model.init_gpu_morph_data();
        model.init_gpu_uv_morph_data();

        assert_eq!(model.get_vertex_morph_count(), 2);
        // Header: 5 u32s -> [0, 0, 2, 2, 3]; payload: 3 * 4 = 12 u32s => total 17 u32s
        assert_eq!(model.gpu_morph_offsets.len(), 17);
        assert_eq!(&model.gpu_morph_offsets[0..5], &[0, 0, 2, 2, 3]);
        // Vertex 1 has 2 entries: morph 0 and morph 1
        assert_eq!(model.gpu_morph_offsets[5], 0);
        assert_eq!(f32::from_bits(model.gpu_morph_offsets[6]), 0.5);
        assert_eq!(f32::from_bits(model.gpu_morph_offsets[7]), -0.25);
        assert_eq!(f32::from_bits(model.gpu_morph_offsets[8]), 1.0);
        assert_eq!(model.gpu_morph_offsets[9], 1);
        assert_eq!(f32::from_bits(model.gpu_morph_offsets[11]), 2.0);
        // Vertex 3 has 1 entry: morph 1
        assert_eq!(model.gpu_morph_offsets[13], 1);
        assert_eq!(f32::from_bits(model.gpu_morph_offsets[14]), -1.0);
        assert_eq!(f32::from_bits(model.gpu_morph_offsets[16]), 0.5);
        // Morph bounds
        assert_eq!(model.gpu_morph_bounds[0], Vec3::new(0.5, 0.25, 1.0));
        assert_eq!(model.gpu_morph_bounds[1], Vec3::new(1.0, 2.0, 0.5));

        // UV CSR: header [0, 0, 0, 1, 1] + 1 entry (3 u32s) = 8 u32s
        assert_eq!(model.get_uv_morph_count(), 1);
        assert_eq!(model.gpu_uv_morph_offsets.len(), 8);
        assert_eq!(&model.gpu_uv_morph_offsets[0..5], &[0, 0, 0, 1, 1]);
        assert_eq!(model.gpu_uv_morph_offsets[5], 0);
        assert_eq!(f32::from_bits(model.gpu_uv_morph_offsets[6]), 0.25);
        assert_eq!(f32::from_bits(model.gpu_uv_morph_offsets[7]), -0.5);
    }

    #[test]
    fn gpu_skinning_tick_skips_cpu_vertex_and_uv_morph_buffers() {
        use crate::morph::{MaterialMorphOffset, Morph, MorphType, UvMorphOffset, VertexMorphOffset};
        let mut model = MmdModel::new();
        model.vertices = vec![
            RuntimeVertex { position: Vec3::new(1.0, 2.0, 3.0), normal: Vec3::Y, uv: Vec2::new(0.1, 0.2) };
            2
        ];
        // Sentinel values prove GPU path never touches update_positions / update_uvs
        model.update_positions = vec![Vec3::new(99.0, 99.0, 99.0); 2];
        model.update_uvs = vec![Vec2::new(99.0, 99.0); 2];
        model.morph_manager.set_material_count(1);
        model.morph_manager.set_vertex_count(2);

        let mut vm = Morph::new("vm".into(), MorphType::Vertex);
        vm.vertex_offsets.push(VertexMorphOffset { vertex_index: 0, offset: Vec3::new(5.0, 0.0, 0.0) });
        vm.weight = 0.75;
        model.morph_manager.add_morph(vm);

        let mut um = Morph::new("um".into(), MorphType::Uv);
        um.uv_offsets.push(UvMorphOffset { vertex_index: 1, offset: glam::Vec4::new(0.5, 0.5, 0.0, 0.0) });
        um.weight = 0.5;
        model.morph_manager.add_morph(um);

        let mut mm = Morph::new("mm".into(), MorphType::Material);
        mm.material_offsets.push(MaterialMorphOffset {
            material_index: 0,
            operation: 0,
            diffuse: glam::Vec4::new(1.0, 1.0, 1.0, 0.0),
            specular: Vec3::ONE,
            specular_strength: 1.0,
            ambient: Vec3::ONE,
            edge_color: glam::Vec4::ONE,
            edge_size: 1.0,
            texture_tint: glam::Vec4::ONE,
            environment_tint: glam::Vec4::ONE,
            toon_tint: glam::Vec4::ONE,
        });
        mm.weight = 1.0;
        model.morph_manager.add_morph(mm);

        model.init_gpu_morph_data();
        model.init_gpu_uv_morph_data();
        model.tick_animation_no_skinning_with_physics_fps_cap(1.0 / 60.0, 0.0);

        // GPU weights synced and material morph applied
        assert!((model.gpu_morph_weights[0] - 0.75).abs() < 1e-5);
        assert!((model.gpu_uv_morph_weights[0] - 0.5).abs() < 1e-5);
        assert!((model.morph_manager.get_material_morph_results()[0].mul.diffuse.w - 0.0).abs() < 1e-5);
        // CPU vertex/UV buffers untouched (no wasted O(V) copy)
        assert_eq!(model.update_positions[0], Vec3::new(99.0, 99.0, 99.0));
        assert_eq!(model.update_uvs[1], Vec2::new(99.0, 99.0));
    }

    use super::*;
    use crate::skeleton::BoneLink;

    #[test]
    fn sdef_preserves_cross_section_between_bending_bones() {
        let center = Vec3::new(0.5, 1.0, -4.0);
        let weight = VertexWeight::Sdef {
            bones: [0, 1], weight: 0.5, c: center, r0: center + Vec3::Y, r1: center - Vec3::Y,
        };
        let bend = 60_f32.to_radians();
        let matrices = [-bend, bend].map(|angle| {
            Mat4::from_translation(center) * Mat4::from_rotation_x(angle) * Mat4::from_translation(-center)
        });
        let (point, normal) = compute_vertex_skinning(center + Vec3::Y, Vec3::Y, &weight, &matrices);
        assert!(point.abs_diff_eq(center + Vec3::Y - Vec3::Z * (0.5 * bend.sin()), 1e-5));
        assert!(normal.abs_diff_eq(Vec3::Y, 1e-5));
    }

    #[test]
    fn biological_blink_curve_closes_faster_than_it_opens() {
        let peak = MmdModel::biological_blink_curve(0.32);
        assert!((peak - 1.0).abs() < 1e-4, "peak at 0.32 should be 1.0, got {peak}");
        let early_close = MmdModel::biological_blink_curve(0.16);
        let late_open = MmdModel::biological_blink_curve(0.84);
        assert!(early_close > late_open, "closing at 16% ({early_close}) should be further closed than opening at 84% ({late_open})");
        assert!(MmdModel::biological_blink_curve(0.0) < 1e-5);
        assert!(MmdModel::biological_blink_curve(1.0) < 1e-5);
    }
    use crate::vr::{VrTrackedPose, XR_TO_MODEL_SCALE};
    use crate::vrm_runtime::{ArmIkHandCalibration, BodyTrackingCalibration};

    #[test]
    fn eye_pair_takes_priority_over_high_mmd_both_eyes_handle() {
        let mut model = MmdModel::new();
        for (name, position) in [
            ("頭", Vec3::new(0.0, 10.0, 0.0)),
            ("両目", Vec3::new(0.0, 14.0, 0.0)),
            ("左目", Vec3::new(-0.2, 12.0, -0.4)),
            ("右目", Vec3::new(0.2, 12.2, -0.4)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();

        let eye = model.get_eye_bone_animated_position();

        assert!(eye.abs_diff_eq(Vec3::new(0.0, 12.1, -0.4), 1e-5), "{eye:?}");
        assert!(model.eye_bone_pair.is_some());
        assert_eq!(model.eye_bone_offset, Vec3::ZERO);
    }

    #[test]
    fn first_person_head_ik_reaches_and_releases_eye_target() {
        let mut model = MmdModel::new();
        for (name, parent, position) in [
            ("上半身", -1, Vec3::new(0.0, 9.0, 0.0)),
            ("首", 0, Vec3::new(0.0, 12.0, 0.0)),
            ("頭", 1, Vec3::new(0.0, 13.0, 0.0)),
            ("左目", 2, Vec3::new(-0.2, 14.0, -0.4)),
            ("右目", 2, Vec3::new(0.2, 14.0, -0.4)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();
        model.set_first_person_mode(true);
        let input = Vec3::new(0.5, 10.0, 0.0);
        model.vertices.push(RuntimeVertex { position: input, normal: Vec3::Y, uv: Vec2::ZERO });
        model.weights.push(VertexWeight::Bdef1 { bone: 0 });
        model.update_positions.push(input);
        model.update_normals.push(Vec3::Y);
        model.bone_manager.set_bone_translation(0, Vec3::X);
        model.update_node_animation(false);
        model.end_animation();
        model.update();
        let skinned = model.update_positions_raw.clone();
        assert_eq!(skinned[0], input.x + 1.0);
        let eye = model.get_eye_bone_animated_position();
        let head = model.current_head_rotation();
        let torso = model.bone_manager.get_global_transform(0);
        let target = eye + Vec3::new(0.3, -0.2, 1.25);
        assert!(model.constrain_first_person_eye(Some(target), true));
        assert!(model.get_eye_bone_animated_position().abs_diff_eq(target, 1e-5));
        assert!(model.unconstrained_eye_position().abs_diff_eq(eye, 1e-5));
        assert!(model.current_head_rotation().abs_diff_eq(head, 1e-5));
        assert_eq!(model.bone_manager.get_global_transform(0), torso);
        assert_eq!(model.update_positions_raw, skinned);
        assert!(!model.constrain_first_person_eye(Some(target), true));
        assert!(model.constrain_first_person_eye(Some(eye + Vec3::Z * 20.0), true));
        assert!(model.get_eye_bone_animated_position().distance(eye) < 4.0);
        assert!(model.constrain_first_person_eye(None, true));
        assert!(model.get_eye_bone_animated_position().abs_diff_eq(eye, 1e-5));
        assert_eq!(model.update_positions_raw, skinned);
    }

    #[test]
    fn floating_single_eye_handle_falls_back_to_a_head_relative_eye_position() {
        let mut model = MmdModel::new();
        for (name, position) in [
            ("頭", Vec3::new(0.0, 10.0, 0.0)),
            ("両目", Vec3::new(0.0, 14.0, 0.0)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();

        let eye = model.get_eye_bone_animated_position();

        assert!(eye.abs_diff_eq(Vec3::new(0.0, 10.9, -0.35), 1e-5), "{eye:?}");
    }

    #[test]
    fn terrain_smooths_ankle_tilt_and_compensates_foot_targets_under_the_pelvis() {
        use crate::skeleton::{BoneFlags, IkConfig, IkLink};

        let mut model = MmdModel::new();
        let mut add = |name: &str, parent: i32, position: Vec3| {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        };
        add("センター", -1, Vec3::ZERO);
        for (side, x, first) in [("左", 1.0, 1), ("右", -1.0, 5)] {
            add(&format!("{side}足"), 0, Vec3::new(x, 7.0, 0.0));
            add(&format!("{side}ひざ"), first, Vec3::new(x, 4.0, -0.25));
            add(&format!("{side}足首"), first + 1, Vec3::new(x, 1.0, 0.0));
            add(&format!("{side}足ＩＫ"), 0, Vec3::new(x, 1.0, 0.0));
        }
        for (controller, ankle, knee, thigh) in [(4, 3, 2, 1), (8, 7, 6, 5)] {
            let bone = model.bone_manager.get_bone_mut(controller).unwrap();
            bone.flags.insert(BoneFlags::IK);
            bone.ik_config = Some(IkConfig {
                target_bone: ankle,
                iterations: 16,
                limit_angle: 1.0,
                links: [knee, thigh].into_iter().map(|bone_index| IkLink {
                    bone_index, has_limits: false, limit_min: Vec3::ZERO, limit_max: Vec3::ZERO,
                }).collect(),
            });
        }
        model.bone_manager.build_hierarchy();
        let angle = 22.5_f32.to_radians();
        model.set_foot_terrain(&[0.0, -0.6, 0.0, 0.0, angle.cos(), angle.sin(),
            0.0, 0.2, 0.0, 0.0, angle.cos(), angle.sin(), 1.0, 0.0]);
        model.tick_animation_no_skinning(1.0 / 60.0);
        assert!(model.foot_terrain_slopes[0].x > 0.0 && model.foot_terrain_slopes[0].x < angle);
        for _ in 0..120 { model.tick_animation_no_skinning(1.0 / 60.0); }
        assert!((model.bone_manager.get_global_transform(0).w_axis.y + 0.6).abs() < 1e-4);
        assert!((model.bone_manager.get_global_transform(4).w_axis.y - 0.4).abs() < 1e-4);
        assert!((model.bone_manager.get_global_transform(8).w_axis.y - 1.2).abs() < 1e-4);
        assert!(model.bone_manager.get_global_transform(3).y_axis.z.abs() > 0.25);

        model.set_foot_terrain(&[0.0; 14]);
        for _ in 0..120 { model.tick_animation_no_skinning(1.0 / 60.0); }
        assert_eq!(model.foot_terrain_pelvis, 0.0);
        assert_eq!(model.foot_terrain_slopes, [glam::Vec2::ZERO; 2]);

        // A static crouch VMD can keep one ankle raised for the whole clip.
        let mut ground = [0.0; 14];
        ground[4] = 1.0;
        ground[7] = -0.85;
        ground[10] = 1.0;
        model.bone_manager.set_bone_translation(8, Vec3::Y * 0.51);
        model.set_foot_terrain(&ground);
        model.apply_foot_terrain(1.0);
        assert_eq!(model.foot_terrain_offsets[1].y, 0.0);
        ground[13] = 1.0;
        model.set_foot_terrain(&ground);
        model.apply_foot_terrain(1.0);
        assert!((model.foot_terrain_offsets[1].y + 0.85).abs() < 1e-4);
    }

    #[test]
    fn item_grip_uses_the_palm_and_tracks_the_animated_wrist() {
        let mut model = MmdModel::new();
        for (name, position) in [
            ("右手首", Vec3::ZERO),
            ("右人指１", Vec3::new(-1.0, 0.0, 0.25)),
            ("右小指１", Vec3::new(-1.0, 0.0, -0.25)),
            ("右item", Vec3::new(2.0, 0.0, 0.0)),
            ("左手首", Vec3::ZERO),
            ("左人指1", Vec3::new(1.0, 0.0, 0.25)),
            ("左小指1", Vec3::new(1.0, 0.0, -0.25)),
            ("左item", Vec3::new(-2.0, 0.0, 0.0)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();

        let turn = Quat::from_rotation_y(0.5);
        for (left, direction, wrist) in [(false, -1.0, 0), (true, 1.0, 4)] {
            let grip = model.item_grip_matrix(left).unwrap();
            assert!(grip.w_axis.truncate().abs_diff_eq(Vec3::new(direction * 0.74, -0.225, 0.0), 1e-5));
            assert!(grip.y_axis.truncate().abs_diff_eq(Vec3::Y, 1e-5));
            assert!(grip.z_axis.truncate().abs_diff_eq(Vec3::X * direction, 1e-5));
            assert!((grip.determinant() - 1.0).abs() < 1e-5);
            model.bone_manager.set_bone_rotation(wrist, turn);
            model.update_node_animation(false);
            let animated = model.item_grip_matrix(left).unwrap();
            assert!(animated.abs_diff_eq(Mat4::from_quat(turn) * grip, 1e-5));
        }
        assert_eq!(model.get_right_hand_matrix().w_axis.truncate(), Vec3::X * 2.0);
        assert_eq!(model.get_left_hand_matrix().w_axis.truncate(), -Vec3::X * 2.0);
    }

    #[test]
    fn body_transition_blends_the_solved_pose_without_reapplying_head_tracking() {
        use crate::animation::{BoneKeyframe, Motion};

        let mut model = MmdModel::new();
        model.bone_manager.add_bone(BoneLink::new("head".into()));
        model.bone_manager.build_hierarchy();
        model.animation_layer_manager = AnimationLayerManager::new(1);
        model.set_head_angle(0.25, 0.0, 0.0);
        model.tick_animation_no_skinning(0.0);

        let mut motion = Motion::new();
        motion.insert_bone_keyframe(
            "head",
            BoneKeyframe::with_transform(0, Vec3::Y, Quat::IDENTITY),
        );
        model.transition_layer_to(0, Some(Arc::new(VmdAnimation::from_motion(motion))), 0.2);
        model.tick_animation_no_skinning(0.1);

        let head = model.bone_manager.get_bone(0).unwrap();
        assert_eq!(head.local_to_world.w_axis.truncate(), Vec3::Y * 0.5);
        assert!(head.animation_rotate.dot(Quat::from_rotation_x(0.25)).abs() > 1.0 - 1e-6);
        assert_eq!(model.bone_manager.get_skinning_matrices()[0], head.get_skinning_matrix());
    }

    #[test]
    fn arrangement_collision_moves_the_follow_bone_collider_during_simulation() {
        use mmd::pmx::rigid_body::{RigidBody, RigidBodyMode, RigidBodyShape};

        let mut model = MmdModel::new();
        model.bone_manager.add_bone(BoneLink::new("root".into()));
        let mut joint = BoneLink::new("joint".into());
        joint.parent_index = 0;
        joint.initial_position = Vec3::X;
        model.bone_manager.add_bone(joint);
        model.bone_manager.build_hierarchy();
        model.rigid_bodies.push(RigidBody {
            local_name: "joint".into(), universal_name: "joint".into(), bone_index: 1, group: 0,
            un_collision_group_flag: u16::MAX, shape: RigidBodyShape::Sphere, size: [0.1; 3],
            position: [1.0, 0.0, 0.0], rotation: [0.0; 3], mode: RigidBodyMode::Static, mass: 0.0,
            move_attenuation: 0.0, rotation_attenuation: 0.0, repulsion: 0.0, friction: 0.0,
        });
        assert!(model.init_physics());
        let values = [0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.2, 0.0, 0.0, 0.0];
        for flags in [8, 0] {
            model.arrangements = vec![Arrangement::new(1, &values, flags).unwrap()];
            for _ in 0..3 { model.tick_animation_no_skinning(1.0 / 60.0); }
            let expected = Vec3::new(1.0, 1.0, 0.0).normalize();
            assert!(model.bone_manager.get_global_transform(1).w_axis.truncate().abs_diff_eq(expected, 1e-5));
            let collider = model.physics.as_ref().unwrap().rigid_bodies[0].bullet_body.as_ref().unwrap();
            let expected_collider = if flags == 8 { expected } else { Vec3::X };
            assert!(collider.get_simulated_transform().w_axis.truncate().abs_diff_eq(expected_collider, 1e-5));
        }
    }

    #[test]
    fn arrangement_release_preserves_latest_preview_and_only_resets_moved_bodies() {
        use mmd::pmx::rigid_body::{RigidBody, RigidBodyMode, RigidBodyShape};

        let mut model = MmdModel::new();
        for (index, (name, parent, position)) in [
            ("root", -1, Vec3::ZERO),
            ("sleeve", 0, Vec3::X),
            ("hem", 1, Vec3::X * 2.0),
            ("other", 0, Vec3::NEG_X * 2.0),
        ].into_iter().enumerate() {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
            if index == 0 { continue; }
            model.rigid_bodies.push(RigidBody {
                local_name: name.into(), universal_name: name.into(), bone_index: index as i32, group: 0,
                un_collision_group_flag: 0, shape: RigidBodyShape::Sphere, size: [0.1; 3],
                position: position.to_array(), rotation: [0.0; 3], mode: RigidBodyMode::Dynamic, mass: 1.0,
                move_attenuation: 0.0, rotation_attenuation: 0.0, repulsion: 0.0, friction: 0.0,
            });
        }
        model.bone_manager.build_hierarchy();
        assert!(model.init_physics());
        let edit = |offset: Vec3, flags| {
            let mut values = [0.0; Arrangement::STRIDE];
            values[..3].copy_from_slice(&offset.to_array());
            Arrangement::new(1, &values, flags).unwrap()
        };

        // A cancelled preview does not seed Bullet.
        model.arrangement_preview = Some(edit(Vec3::Y, 0));
        model.tick_animation_no_skinning(0.0);
        model.arrangement_preview = None;
        model.tick_animation_no_skinning(0.0);
        assert_eq!(model.bone_manager.get_global_transform(1).w_axis.truncate(), Vec3::X);

        model.arrangement_preview = Some(edit(Vec3::Y, 0));
        model.tick_animation_no_skinning(0.0);
        let displayed = model.bone_manager.get_global_transform(1).w_axis.truncate();
        assert!(displayed.abs_diff_eq(Vec3::new(1.0, 1.0, 0.0).normalize(), 1e-5));

        // The mouse can post a newer delta after posing, then release before posing again.
        model.arrangement_preview = Some(edit(Vec3::Z * 2.0, 0));
        let expected = Vec3::new(1.0, 0.0, 2.0).normalize();
        let anchor = model.release_arrangement_preview().unwrap();
        assert!(Vec3::from_slice(&anchor).abs_diff_eq(expected, 1e-5));
        assert!((Quat::from_array(anchor[3..].try_into().unwrap()) * Vec3::X).abs_diff_eq(expected, 1e-5));
        assert!(model.release_arrangement_preview().is_none());
        for rb in &model.physics.as_ref().unwrap().rigid_bodies {
            let body = rb.bullet_body.as_ref().unwrap();
            body.set_linear_velocity(1.0, 2.0, 0.0);
            body.set_angular_velocity(0.0, 0.0, 3.0);
        }
        model.tick_animation_no_skinning(0.0);
        assert!(model.bone_manager.get_global_transform(1).w_axis.truncate().abs_diff_eq(expected, 1e-5));
        assert!(model.bone_manager.get_global_transform(2).w_axis.truncate().abs_diff_eq(expected * 2.0, 1e-5));
        let physics = model.physics.as_ref().unwrap();
        for rb in &physics.rigid_bodies[..2] {
            assert_eq!(rb.bullet_body.as_ref().unwrap().get_linear_velocity(), Vec3::ZERO);
            assert_eq!(rb.bullet_body.as_ref().unwrap().get_angular_velocity(), Vec3::ZERO);
        }
        let other = physics.rigid_bodies[2].bullet_body.as_ref().unwrap();
        assert_eq!(other.get_linear_velocity(), Vec3::new(1.0, 2.0, 0.0));
        assert_eq!(other.get_angular_velocity(), Vec3::new(0.0, 0.0, 3.0));
        for _ in 0..3 { model.tick_animation_no_skinning(1.0 / 60.0); }
        assert!(model.bone_manager.get_global_transform(1).w_axis.y < -1e-5);
    }

    #[test]
    fn body_interaction_grab_drives_limb_ik_without_creating_saved_arrangement() {
        let mut model = MmdModel::new();
        for (name, parent, pos) in [
            ("センター", -1, Vec3::new(0.0, 9.0, 0.0)),
            ("上半身", 0, Vec3::new(0.0, 9.0, 0.0)),
            ("左腕", 1, Vec3::new(1.5, 13.0, 0.0)),
            ("左ひじ", 2, Vec3::new(4.0, 13.0, 0.0)),
            ("左手首", 3, Vec3::new(6.5, 13.0, 0.0)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = pos;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();
        model.tick_animation_no_skinning(0.0);

        let rest_wrist = model.bone_manager.get_global_transform(4).w_axis.truncate();
        model.set_body_interaction_grab(0, 4, Vec3::new(0.0, 3.0, 0.0), rest_wrist, Vec3::ZERO, 5.5);
        for _ in 0..20 {
            model.tick_animation_no_skinning(0.02);
        }
        let raised = model.bone_manager.get_global_transform(4).w_axis.truncate();
        assert!(raised.y > rest_wrist.y + 1.5);
        assert!(model.arrangements.is_empty());
        assert!(model.arrangement_preview.is_none());

        model.clear_body_interaction_grab(0, true);
        for _ in 0..10 {
            model.tick_animation_no_skinning(0.03);
        }
        let held = model.bone_manager.get_global_transform(4).w_axis.truncate();
        assert!((held.y - raised.y).abs() < 0.4);

        for _ in 0..200 {
            model.tick_animation_no_skinning(0.03);
        }
        assert!(model.bone_manager.get_global_transform(4).w_axis.truncate().abs_diff_eq(rest_wrist, 1e-4));
    }

    #[test]
    fn missing_base_tracks_use_the_static_mmd_neutral_pose() {
        let mut model = MmdModel::new();
        model.bone_manager.add_bone(BoneLink::new("右人指１".into()));
        model.bone_manager.build_hierarchy();
        model.animation_layer_manager = AnimationLayerManager::new(1);
        model.bone_manager.set_bone_rotation(0, Quat::from_rotation_x(1.0));

        model.tick_animation_no_skinning(1.0 / 60.0);

        let expected = Quat::from_rotation_z(8.0_f32.to_radians());
        let actual = model.bone_manager.get_bone(0).unwrap().animation_rotate;
        assert!(actual.dot(expected).abs() > 1.0 - 1e-6);
    }

    #[test]
    fn first_person_culls_head_triangles_in_a_shared_body_material() {
        let mut model = MmdModel::new();
        model.bone_manager.add_bone(BoneLink::new("首".into()));
        let mut head = BoneLink::new("頭".into());
        head.parent_index = 0;
        model.bone_manager.add_bone(head);
        let mut hair = BoneLink::new("strand".into());
        hair.parent_index = 1;
        model.bone_manager.add_bone(hair);
        model.bone_manager.build_hierarchy();
        model.materials.push(MmdMaterial::default());
        model.submeshes.push(SubMesh::new(0, 6, 0));
        model.indices = vec![0, 1, 2, 3, 4, 5];
        model.vertices.resize(6, RuntimeVertex { position: Vec3::ZERO, normal: Vec3::Y, uv: glam::Vec2::ZERO });
        model.weights = [2, 1, 2, 0, 0, 0].map(|bone| VertexWeight::Bdef1 { bone }).to_vec();
        model.set_first_person_mode(true);
        assert!(model.is_material_visible(0));
        let mut data = vec![0; model.first_person_indices_bytes()];
        model.write_first_person_indices(&mut data);
        let view: Vec<_> = data.chunks_exact(4).map(|b| u32::from_ne_bytes(b.try_into().unwrap())).collect();
        assert_eq!(view, [0, 0, 0, 3, 4, 5]);
        model.set_first_person_mode(false);
        assert_eq!(model.indices, [0, 1, 2, 3, 4, 5]);
    }

    #[test]
    fn set_first_person_mode_should_restore_user_material_visibility() {
        let mut model = make_material_visibility_test_model();
        model.set_material_visible(2, false);

        model.set_first_person_mode(true);

        assert!(model.is_material_visible(0));
        assert!(!model.is_material_visible(1));
        assert!(!model.is_material_visible(2));
        assert_eq!(
            model.user_material_visibility_snapshot(),
            vec![true, true, false]
        );

        model.set_first_person_mode(false);

        assert!(model.is_material_visible(0));
        assert!(model.is_material_visible(1));
        assert!(!model.is_material_visible(2));
        assert_eq!(
            model.user_material_visibility_snapshot(),
            vec![true, true, false]
        );
    }

    #[test]
    fn set_vr_tracking_data_should_preserve_arm_and_body_calibration() {
        let mut model = MmdModel::new();
        let arm_ik_calibration = ArmIkCalibration {
            left: ArmIkHandCalibration {
                wrist_offset_model: Vec3::new(1.0, 2.0, 3.0),
                wrist_rotation_offset_model: Quat::from_rotation_z(0.1),
            },
            right: ArmIkHandCalibration {
                wrist_offset_model: Vec3::new(-1.0, -2.0, -3.0),
                wrist_rotation_offset_model: Quat::from_rotation_z(-0.2),
            },
            forearm_twist_ratio: 0.75,
            hand_face_flip: false,
        };
        let body_calibration = BodyTrackingCalibration {
            head_rest_anchor_model: Vec3::new(0.0, 17.0, 0.0),
            shoulder_width_model: XR_TO_MODEL_SCALE * 0.3,
            shoulder_depth_model: XR_TO_MODEL_SCALE * 0.08,
            body_yaw_follow_gain: 0.65,
            horizontal_translation_follow_gain: 0.9,
            vertical_translation_follow_gain: 0.95,
            body_translation_clamp_model: 2.0,
            shoulder_follow_gain: 0.45,
        };
        model.set_vr_tracking_frame(Some(VrTrackingFrame {
            head: VrTrackedPose::default(),
            right_palm: VrTrackedPose::default(),
            left_palm: VrTrackedPose::default(),
            arm_ik_calibration,
            body_calibration,
        }));

        model.set_vr_tracking_data(&[0.0; 21]);

        let frame = model
            .vr_tracking_frame
            .expect("tracking frame should exist");
        assert_eq!(
            frame.arm_ik_calibration.left.wrist_offset_model,
            arm_ik_calibration.left.wrist_offset_model
        );
        assert_eq!(
            frame.arm_ik_calibration.right.wrist_offset_model,
            arm_ik_calibration.right.wrist_offset_model
        );
        let left_similarity = frame
            .arm_ik_calibration
            .left
            .wrist_rotation_offset_model
            .dot(arm_ik_calibration.left.wrist_rotation_offset_model)
            .abs();
        assert!(left_similarity > 1.0 - 1e-6);
        let right_similarity = frame
            .arm_ik_calibration
            .right
            .wrist_rotation_offset_model
            .dot(arm_ik_calibration.right.wrist_rotation_offset_model)
            .abs();
        assert!(right_similarity > 1.0 - 1e-6);
        assert_eq!(
            frame.arm_ik_calibration.forearm_twist_ratio,
            arm_ik_calibration.forearm_twist_ratio
        );
        assert_eq!(
            frame.body_calibration.head_rest_anchor_model,
            body_calibration.head_rest_anchor_model
        );
        assert_eq!(
            frame.body_calibration.shoulder_width_model,
            body_calibration.shoulder_width_model
        );
    }

    fn make_material_visibility_test_model() -> MmdModel {
        let mut model = MmdModel::new();
        model.materials = vec![
            MmdMaterial::default(),
            MmdMaterial::default(),
            MmdMaterial::default(),
        ];
        model.submeshes = vec![
            SubMesh::new(0, 3, 0),
            SubMesh::new(3, 3, 1),
            SubMesh::new(6, 3, 2),
        ];
        model.head_submesh_flags = vec![false, true, false];
        model.head_detection_initialized = true;
        model
            .bone_manager
            .add_bone(BoneLink::new("Head".to_string()));
        model.init_material_visibility();
        model
    }
}

/// 计算单个顶点的蒙皮
#[cfg(test)]
mod model_grab_tests {
    use super::*;

    #[test]
    fn grab_raycast_reports_contact_weights_and_respects_nearer_hits() {
        let origin = Vec3::new(0.25, 0.5, -2.0);
        let segment = Vec3::Z * 4.0;
        let hit = model_grab_triangle(origin, segment, Vec3::ZERO, Vec3::X, Vec3::Y, 1.0);
        assert_eq!(hit, Some((0.5, [0.25, 0.25, 0.5])));
        assert!(model_grab_triangle(origin, segment, Vec3::ZERO, Vec3::X, Vec3::Y, 0.4).is_none());
    }


}

fn model_grab_triangle(origin: Vec3, ray: Vec3, a: Vec3, b: Vec3, c: Vec3, nearest: f32) -> Option<(f32, [f32; 3])> {
    let ab = b - a;
    let ac = c - a;
    let across = ray.cross(ac);
    let determinant = ab.dot(across);
    if determinant.abs() < 1e-7 {
        return None;
    }
    let from_a = origin - a;
    let u = from_a.dot(across) / determinant;
    let cross = from_a.cross(ab);
    let v = ray.dot(cross) / determinant;
    let distance = ac.dot(cross) / determinant;
    (u >= 0.0 && v >= 0.0 && u + v <= 1.0 && distance > 0.0 && distance < nearest)
        .then_some((distance, [1.0 - u - v, u, v]))
}

pub(super) fn compute_vertex_skinning(
    position: Vec3,
    normal: Vec3,
    weight: &VertexWeight,
    matrices: &[Mat4],
) -> (Vec3, Vec3) {
    match weight {
        VertexWeight::Bdef1 { bone } => {
            let m = matrices
                .get(*bone as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let pos = m.transform_point3(position);
            let norm = m.transform_vector3(normal).normalize_or_zero();
            (pos, norm)
        }
        VertexWeight::Bdef2 { bones, weight } => {
            let m0 = matrices
                .get(bones[0] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let m1 = matrices
                .get(bones[1] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let w0 = *weight;
            let w1 = 1.0 - w0;

            let pos = m0.transform_point3(position) * w0 + m1.transform_point3(position) * w1;
            let norm = (m0.transform_vector3(normal) * w0 + m1.transform_vector3(normal) * w1)
                .normalize_or_zero();
            (pos, norm)
        }
        VertexWeight::Bdef4 { bones, weights } => {
            let mut pos = Vec3::ZERO;
            let mut norm = Vec3::ZERO;

            for i in 0..4 {
                let m = matrices
                    .get(bones[i] as usize)
                    .copied()
                    .unwrap_or(Mat4::IDENTITY);
                let w = weights[i];
                pos += m.transform_point3(position) * w;
                norm += m.transform_vector3(normal) * w;
            }

            (pos, norm.normalize_or_zero())
        }
        VertexWeight::Sdef {
            bones,
            weight,
            c,
            r0,
            r1,
        } => {
            let m0 = matrices
                .get(bones[0] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let m1 = matrices
                .get(bones[1] as usize)
                .copied()
                .unwrap_or(Mat4::IDENTITY);
            let w0 = *weight;
            let w1 = 1.0 - w0;

            let radius = *r0 * w0 + *r1 * w1;
            let (_, q0, _) = m0.to_scale_rotation_translation();
            let (_, q1, _) = m1.to_scale_rotation_translation();
            let rotation = q0.slerp(q1, w1);
            let pivot0 = *c + (*r0 - radius) * 0.5;
            let pivot1 = *c + (*r1 - radius) * 0.5;
            let center = m0.transform_point3(pivot0) * w0 + m1.transform_point3(pivot1) * w1;
            (center + rotation * (position - *c), rotation * normal)
        }
        VertexWeight::Qdef { bones, weights } => {
            // QDEF 与 BDEF4 相同处理
            let mut pos = Vec3::ZERO;
            let mut norm = Vec3::ZERO;

            for i in 0..4 {
                let m = matrices
                    .get(bones[i] as usize)
                    .copied()
                    .unwrap_or(Mat4::IDENTITY);
                let w = weights[i];
                pos += m.transform_point3(position) * w;
                norm += m.transform_vector3(normal) * w;
            }

            (pos, norm.normalize_or_zero())
        }
    }
}

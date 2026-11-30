//! 局部 3D 方块有符号距离场（Signed Distance Field）
//!
//! 将 Minecraft 周围 `VoxelShape` 实体碰撞盒光栅化到与 1/16 方块像素完全对齐的 `64³` 网格
//! （体素尺寸 `0.0625m`，覆盖 `4.0m × 4.0m × 4.0m`），使用可分离 O(N) 精确欧氏距离变换
//! （Felzenszwalb & Huttenlocher 2012）与表面 1-ring 精确立方体距离细化生成水密、无内部接缝的距离场。

use glam::{DVec3, Mat4, Quat, Vec3};

use super::cloth_terrain::RenderFrame;

pub const SDF_DIM: usize = 64;
pub const MAX_GPU_SDF_BOXES: usize = 64;
pub const FLOATS_PER_GPU_SDF_BOX: usize = 12;
pub const SDF_VOXEL_COUNT: usize = SDF_DIM * SDF_DIM * SDF_DIM;
/// 与 Minecraft 1/16 方块像素网格完全对齐的体素边长（米）
pub const SDF_VOXEL_SIZE: f32 = 0.0625;
pub const SDF_EXTENT: f32 = SDF_DIM as f32 * SDF_VOXEL_SIZE; // 4.0m
/// 网格原点对齐步长（0.25m = 4 体素），确保体素面与 MC 像素面始终对齐
const ORIGIN_SNAP: f64 = 0.25;
/// 水平方向居中 [-2.0, +2.0]m，竖直方向覆盖脚下 -1.25m 至头顶 +2.75m
const ORIGIN_OFFSET_XZ: f64 = 2.0;
const ORIGIN_OFFSET_Y: f64 = 1.25;

#[derive(Clone, Copy, Debug)]
pub(crate) struct SdfBox {
    pub center: DVec3,
    pub half: Vec3,
    pub rotation: Quat,
}

impl SdfBox {
    #[inline]
    fn is_axis_aligned(&self) -> bool {
        let y = self.rotation * Vec3::Y;
        let x = self.rotation * Vec3::X;
        y.y > 0.999 && x.x.abs() > 0.999
    }
}

/// 传给 GPU Compute Shader 的每帧布料-地形坐标变换参数（32 floats）
#[repr(C)]
#[derive(Clone, Copy, Debug)]
pub struct ClothTerrainFrameUniforms {
    /// 右手模型空间 -> SDF 纹理 UVW [0, 1]^3（列主序 4x4）
    pub model_to_sdf_uvw: [f32; 16],
    /// 上一帧模型空间 -> 当前帧模型空间（用于世界空间惯性与静摩擦连续性）
    pub prev_to_curr_model: [f32; 16],
    /// 世界空间重力转换到模型局部空间的加速度向量 (PMX units / s^2)
    pub model_gravity: [f32; 3],
    /// 1.0 / model_scale（每米对应的 PMX 模型单位数）
    pub pmx_per_meter: f32,
    /// 当前帧模型旋转四元数的共轭 (world -> model 方向向量变换)
    pub world_to_model_quat: [f32; 4],
    /// bit 0: has_sdf_solid, bit 1: force_reset, bit 2: has_overflow_boxes
    pub flags: u32,
    /// 当前 SDF 修订号（供 Java 判断是否需要重新上传 3D 纹理与精确盒缓冲）
    pub sdf_revision: u32,
    /// 供 GPU 精确解析 SDF 联合使用的 3D 合并轴对齐方块盒数量（<= 64）
    pub gpu_box_count: u32,
    /// Content revision of the voxel distances, independent of the analytic boxes.
    pub volume_revision: u32,
}

pub const CLOTH_FRAME_UNIFORM_BYTES: usize = std::mem::size_of::<ClothTerrainFrameUniforms>();

pub struct TerrainSdfGrid {
    grid_origin: DVec3,
    solid: Vec<u8>,
    previous_solid: Vec<u8>,
    volume_revision: u32,
    dist_out_sq: Vec<f32>,
    dist_in_sq: Vec<f32>,
    sdf_meters: Vec<f32>,
    has_solid: bool,
    has_overflow_boxes: bool,
    gpu_boxes_grid: Vec<f32>,
    revision: u64,
    last_boxes_hash: u64,
    last_frame: Option<RenderFrame>,
    last_dispatched_frame: Option<RenderFrame>,
    force_reset: bool,
}

impl TerrainSdfGrid {
    pub fn new() -> Self {
        Self {
            grid_origin: DVec3::ZERO,
            solid: vec![0u8; SDF_VOXEL_COUNT],
            previous_solid: Vec::new(),
            volume_revision: 0,
            dist_out_sq: vec![0.0; SDF_VOXEL_COUNT],
            dist_in_sq: vec![0.0; SDF_VOXEL_COUNT],
            sdf_meters: vec![SDF_EXTENT; SDF_VOXEL_COUNT],
            has_solid: false,
            has_overflow_boxes: false,
            gpu_boxes_grid: Vec::new(),
            revision: 0,
            last_boxes_hash: 0,
            last_frame: None,
            last_dispatched_frame: None,
            force_reset: true,
        }
    }

    pub fn clear(&mut self) {
        if self.has_solid || self.last_frame.is_some() {
            self.has_solid = false;
            self.has_overflow_boxes = false;
            self.gpu_boxes_grid.clear();
            self.last_frame = None;
            self.last_dispatched_frame = None;
            self.last_boxes_hash = 0;
            self.force_reset = true;
            self.revision = self.revision.wrapping_add(1);
        }
    }

    pub fn request_reset(&mut self) {
        self.force_reset = true;
    }

    pub fn revision(&self) -> u64 {
        self.revision
    }

    pub fn has_solid(&self) -> bool {
        self.has_solid
    }

    pub fn data(&self) -> &[f32] {
        &self.sdf_meters
    }

    pub fn gpu_boxes_data(&self) -> &[f32] {
        &self.gpu_boxes_grid
    }

    pub fn gpu_box_count(&self) -> usize {
        self.gpu_boxes_grid.len() / FLOATS_PER_GPU_SDF_BOX
    }

    pub fn grid_origin(&self) -> DVec3 {
        self.grid_origin
    }

    pub(crate) fn update_frame(&mut self, frame: RenderFrame) {
        if let Some(prev) = self.last_frame {
            let jump_sq = (frame.origin - prev.origin).length_squared();
            let scale_jump = (frame.scale - prev.scale).abs() > prev.scale * 0.25;
            if jump_sq > 0.6 * 0.6 || scale_jump {
                self.force_reset = true;
            }
        } else {
            self.force_reset = true;
        }
        self.last_frame = Some(frame);
    }

    pub(crate) fn rebuild_if_needed(&mut self, focus_world: DVec3, boxes: &[SdfBox]) -> bool {
        let new_origin = DVec3::new(
            (focus_world.x / ORIGIN_SNAP).floor() * ORIGIN_SNAP - ORIGIN_OFFSET_XZ,
            (focus_world.y / ORIGIN_SNAP).floor() * ORIGIN_SNAP - ORIGIN_OFFSET_Y,
            (focus_world.z / ORIGIN_SNAP).floor() * ORIGIN_SNAP - ORIGIN_OFFSET_XZ,
        );
        let boxes_hash = hash_boxes(boxes);
        if self.revision > 0 && new_origin == self.grid_origin && boxes_hash == self.last_boxes_hash {
            return false;
        }
        self.grid_origin = new_origin;
        self.last_boxes_hash = boxes_hash;
        self.rebuild(new_origin, boxes);
        self.revision = self.revision.wrapping_add(1);
        true
    }

    pub(crate) fn rebuild(&mut self, origin: DVec3, boxes: &[SdfBox]) {
        self.grid_origin = origin;
        self.previous_solid.resize(SDF_VOXEL_COUNT, 0);
        std::mem::swap(&mut self.previous_solid, &mut self.solid);
        self.solid.fill(0);
        self.gpu_boxes_grid.clear();
        self.has_overflow_boxes = false;

        let inv_h = 1.0 / f64::from(SDF_VOXEL_SIZE);
        let mut solid_count = 0usize;
        let mut exact_boxes = Vec::new();
        let mut aa_boxes: Vec<([f32; 3], [f32; 3])> = Vec::new();

        for b in boxes {
            if !b.center.is_finite() || !b.half.is_finite() || b.half.min_element() <= 0.0 {
                continue;
            }
            if b.is_axis_aligned() {
                let min_m = ((b.center - b.half.as_dvec3()) - origin).as_vec3();
                let max_m = ((b.center + b.half.as_dvec3()) - origin).as_vec3();
                if max_m.x > 0.0
                    && min_m.x < SDF_EXTENT
                    && max_m.y > 0.0
                    && min_m.y < SDF_EXTENT
                    && max_m.z > 0.0
                    && min_m.z < SDF_EXTENT
                {
                    aa_boxes.push(([min_m.x, min_m.y, min_m.z], [max_m.x, max_m.y, max_m.z]));
                }
                let min_v = ((b.center - b.half.as_dvec3()) - origin) * inv_h;
                let max_v = ((b.center + b.half.as_dvec3()) - origin) * inv_h;
                // 体素中心在 i + 0.5；落入 [min_v, max_v] 等价于 i >= ceil(min_v - 0.5) 且 i <= floor(max_v - 0.5)
                let x0 = ((min_v.x - 0.5 + 1e-4).ceil() as isize).clamp(0, SDF_DIM as isize) as usize;
                let y0 = ((min_v.y - 0.5 + 1e-4).ceil() as isize).clamp(0, SDF_DIM as isize) as usize;
                let z0 = ((min_v.z - 0.5 + 1e-4).ceil() as isize).clamp(0, SDF_DIM as isize) as usize;
                let x1 = (((max_v.x - 0.5 - 1e-4).floor() as isize) + 1).clamp(0, SDF_DIM as isize) as usize;
                let y1 = (((max_v.y - 0.5 - 1e-4).floor() as isize) + 1).clamp(0, SDF_DIM as isize) as usize;
                let z1 = (((max_v.z - 0.5 - 1e-4).floor() as isize) + 1).clamp(0, SDF_DIM as isize) as usize;
                if x0 >= x1 || y0 >= y1 || z0 >= z1 {
                    continue;
                }
                for z in z0..z1 {
                    let z_off = z * SDF_DIM * SDF_DIM;
                    for y in y0..y1 {
                        let row = z_off + y * SDF_DIM;
                        for x in x0..x1 {
                            let idx = row + x;
                            if self.solid[idx] == 0 {
                                self.solid[idx] = 1;
                                solid_count += 1;
                            }
                        }
                    }
                }
            } else {
                // OBB 保守包围盒光栅化（支持斜坡/倾斜方块代理）
                let rx = b.rotation * Vec3::new(b.half.x, 0.0, 0.0);
                let ry = b.rotation * Vec3::new(0.0, b.half.y, 0.0);
                let rz = b.rotation * Vec3::new(0.0, 0.0, b.half.z);
                let ext = (rx.abs() + ry.abs() + rz.abs()).as_dvec3();
                let center = (b.center - origin).as_vec3();
                let extent = ext.as_vec3();
                if (center + extent).min_element() > 0.0 && (center - extent).max_element() < SDF_EXTENT {
                    exact_boxes.push((center, b.half, b.rotation));
                }
                let min_v = ((b.center - ext) - origin) * inv_h;
                let max_v = ((b.center + ext) - origin) * inv_h;
                let x0 = ((min_v.x - 0.5).floor() as isize).clamp(0, SDF_DIM as isize) as usize;
                let y0 = ((min_v.y - 0.5).floor() as isize).clamp(0, SDF_DIM as isize) as usize;
                let z0 = ((min_v.z - 0.5).floor() as isize).clamp(0, SDF_DIM as isize) as usize;
                let x1 = (((max_v.x - 0.5).ceil() as isize) + 1).clamp(0, SDF_DIM as isize) as usize;
                let y1 = (((max_v.y - 0.5).ceil() as isize) + 1).clamp(0, SDF_DIM as isize) as usize;
                let z1 = (((max_v.z - 0.5).ceil() as isize) + 1).clamp(0, SDF_DIM as isize) as usize;
                if x0 >= x1 || y0 >= y1 || z0 >= z1 {
                    continue;
                }
                let inv_rot = b.rotation.conjugate();
                let h = f64::from(SDF_VOXEL_SIZE);
                for z in z0..z1 {
                    let wz = origin.z + (z as f64 + 0.5) * h;
                    let z_off = z * SDF_DIM * SDF_DIM;
                    for y in y0..y1 {
                        let wy = origin.y + (y as f64 + 0.5) * h;
                        let row = z_off + y * SDF_DIM;
                        for x in x0..x1 {
                            let idx = row + x;
                            if self.solid[idx] != 0 {
                                continue;
                            }
                            let wx = origin.x + (x as f64 + 0.5) * h;
                            let local = inv_rot * (DVec3::new(wx, wy, wz) - b.center).as_vec3();
                            if local.x.abs() <= b.half.x
                                && local.y.abs() <= b.half.y
                                && local.z.abs() <= b.half.z
                            {
                                self.solid[idx] = 1;
                                solid_count += 1;
                            }
                        }
                    }
                }
            }
        }

        merge_axis_aligned_boxes(&mut aa_boxes);
        let focus_grid = self
            .last_frame
            .map(|f| (f.origin - origin).as_vec3() + Vec3::new(0.0, 0.55, 0.0))
            .unwrap_or(Vec3::new(
                ORIGIN_OFFSET_XZ as f32,
                ORIGIN_OFFSET_Y as f32 + 0.55,
                ORIGIN_OFFSET_XZ as f32,
            ));
        for (mn, mx) in aa_boxes {
            let min = Vec3::from_array(mn);
            let max = Vec3::from_array(mx);
            exact_boxes.push(((max + min) * 0.5, (max - min) * 0.5, Quat::IDENTITY));
        }
        let distance_sq = |&(center, half, rotation): &(Vec3, Vec3, Quat)| {
            let local = rotation.conjugate() * (focus_grid - center);
            (local.abs() - half).max(Vec3::ZERO).length_squared()
        };
        exact_boxes.sort_by(|a, b| distance_sq(a).total_cmp(&distance_sq(b)));
        self.has_overflow_boxes = exact_boxes.len() > MAX_GPU_SDF_BOXES;
        for (center, half, rotation) in exact_boxes.into_iter().take(MAX_GPU_SDF_BOXES) {
            self.gpu_boxes_grid.extend_from_slice(&center.extend(0.0).to_array());
            self.gpu_boxes_grid.extend_from_slice(&half.extend(0.0).to_array());
            self.gpu_boxes_grid.extend_from_slice(&rotation.to_array());
        }

        // Translation across a uniform floor often changes the exact boxes and
        // grid origin but leaves every voxel identical in grid coordinates.
        let has_solid = solid_count != 0 || !self.gpu_boxes_grid.is_empty();
        if has_solid && self.has_solid && self.previous_solid == self.solid {
            return;
        }
        self.volume_revision = self.volume_revision.wrapping_add(1);
        self.has_solid = has_solid;
        if !has_solid {
            self.sdf_meters.fill(SDF_EXTENT);
            return;
        }
        const INF: f32 = 1e9;
        for i in 0..SDF_VOXEL_COUNT {
            if self.solid[i] != 0 {
                self.dist_out_sq[i] = 0.0;
                self.dist_in_sq[i] = INF;
            } else {
                self.dist_out_sq[i] = INF;
                self.dist_in_sq[i] = 0.0;
            }
        }

        edt_3d(&mut self.dist_out_sq);
        edt_3d(&mut self.dist_in_sq);

        // 结合 1-ring 精确立方体距离与 EDT 生成亚体素精度有符号距离
        for z in 0..SDF_DIM {
            let z_off = z * SDF_DIM * SDF_DIM;
            for y in 0..SDF_DIM {
                let row = z_off + y * SDF_DIM;
                for x in 0..SDF_DIM {
                    let idx = row + x;
                    let is_solid = self.solid[idx] != 0;
                    let d_sq = if is_solid {
                        self.dist_in_sq[idx]
                    } else {
                        self.dist_out_sq[idx]
                    };
                    let voxel_dist = if d_sq <= 3.1 {
                        exact_one_ring_cube_distance(&self.solid, x, y, z, !is_solid)
                    } else {
                        (d_sq.sqrt() - 0.5).max(0.5)
                    };
                    let signed = if is_solid { -voxel_dist } else { voxel_dist };
                    self.sdf_meters[idx] = signed * SDF_VOXEL_SIZE;
                }
            }
        }
    }

    /// 计算并导出当前帧传给 GPU Cloth Compute Shader 的统一帧参数（消费一次 force_reset）
    pub fn build_frame_uniforms(&mut self, consume_reset: bool) -> Option<ClothTerrainFrameUniforms> {
        let curr = self.last_frame?;
        if !(curr.scale > 0.0 && curr.scale.is_finite()) {
            return None;
        }
        let prev = if self.force_reset { curr } else { self.last_dispatched_frame.unwrap_or(curr) };
        if consume_reset {
            self.last_dispatched_frame = Some(curr);
        }
        let inv_extent = 1.0 / SDF_EXTENT;
        let inv_scale = 1.0 / curr.scale;

        let uvw_trans = ((curr.origin - self.grid_origin).as_vec3()) * inv_extent;
        let model_to_sdf = Mat4::from_scale_rotation_translation(
            Vec3::splat(curr.scale * inv_extent),
            curr.rotation,
            uvw_trans,
        );

        let inv_curr_rot = curr.rotation.conjugate();
        let rel_rot = inv_curr_rot * prev.rotation;
        let rel_scale = prev.scale * inv_scale;
        let rel_trans = (inv_curr_rot * (prev.origin - curr.origin).as_vec3()) * inv_scale;
        let prev_to_curr =
            Mat4::from_scale_rotation_translation(Vec3::splat(rel_scale), rel_rot, rel_trans);

        let model_gravity = (inv_curr_rot * Vec3::new(0.0, -9.8, 0.0)) * inv_scale;
        let mut flags = 0u32;
        if self.has_solid || !self.gpu_boxes_grid.is_empty() {
            flags |= 1;
        }
        if self.force_reset {
            flags |= 2;
            if consume_reset {
                self.force_reset = false;
            }
        }
        if self.has_overflow_boxes {
            flags |= 4;
        }

        Some(ClothTerrainFrameUniforms {
            model_to_sdf_uvw: model_to_sdf.to_cols_array(),
            prev_to_curr_model: prev_to_curr.to_cols_array(),
            model_gravity: model_gravity.to_array(),
            pmx_per_meter: inv_scale,
            world_to_model_quat: [inv_curr_rot.x, inv_curr_rot.y, inv_curr_rot.z, inv_curr_rot.w],
            flags,
            sdf_revision: (self.revision & 0xFFFF_FFFF) as u32,
            gpu_box_count: self.gpu_box_count() as u32,
            volume_revision: self.volume_revision,
        })
    }

    /// CPU 端三线性采样（供单元测试验证与 GPU `texture(uTerrainSdf, uvw)` 一致）
    pub fn sample_trilinear(&self, world_pos: DVec3) -> f32 {
        let rel = (world_pos - self.grid_origin).as_vec3() / SDF_VOXEL_SIZE - Vec3::splat(0.5);
        let max_c = (SDF_DIM - 1) as f32;
        let cx = rel.x.clamp(0.0, max_c);
        let cy = rel.y.clamp(0.0, max_c);
        let cz = rel.z.clamp(0.0, max_c);

        let x0 = cx.floor() as usize;
        let y0 = cy.floor() as usize;
        let z0 = cz.floor() as usize;
        let x1 = (x0 + 1).min(SDF_DIM - 1);
        let y1 = (y0 + 1).min(SDF_DIM - 1);
        let z1 = (z0 + 1).min(SDF_DIM - 1);

        let fx = cx - x0 as f32;
        let fy = cy - y0 as f32;
        let fz = cz - z0 as f32;

        let at = |x: usize, y: usize, z: usize| self.sdf_meters[(z * SDF_DIM + y) * SDF_DIM + x];
        let c000 = at(x0, y0, z0);
        let c100 = at(x1, y0, z0);
        let c010 = at(x0, y1, z0);
        let c110 = at(x1, y1, z0);
        let c001 = at(x0, y0, z1);
        let c101 = at(x1, y0, z1);
        let c011 = at(x0, y1, z1);
        let c111 = at(x1, y1, z1);

        let c00 = c000 + (c100 - c000) * fx;
        let c10 = c010 + (c110 - c010) * fx;
        let c01 = c001 + (c101 - c001) * fx;
        let c11 = c011 + (c111 - c011) * fx;
        let c0 = c00 + (c10 - c00) * fy;
        let c1 = c01 + (c11 - c01) * fy;
        c0 + (c1 - c0) * fz
    }
}

#[inline]
fn exact_one_ring_cube_distance(
    solid: &[u8],
    x: usize,
    y: usize,
    z: usize,
    target_solid: bool,
) -> f32 {
    let target = u8::from(target_solid);
    let mut best_sq = 100.0f32;
    let x_min = x.saturating_sub(1);
    let x_max = (x + 1).min(SDF_DIM - 1);
    let y_min = y.saturating_sub(1);
    let y_max = (y + 1).min(SDF_DIM - 1);
    let z_min = z.saturating_sub(1);
    let z_max = (z + 1).min(SDF_DIM - 1);
    for nz in z_min..=z_max {
        let dz = (nz as isize - z as isize).unsigned_abs() as f32;
        let qz = (dz - 0.5).max(0.0);
        let qz_sq = qz * qz;
        let z_off = nz * SDF_DIM * SDF_DIM;
        for ny in y_min..=y_max {
            let dy = (ny as isize - y as isize).unsigned_abs() as f32;
            let qy = (dy - 0.5).max(0.0);
            let qyz_sq = qz_sq + qy * qy;
            let row = z_off + ny * SDF_DIM;
            for nx in x_min..=x_max {
                if solid[row + nx] == target {
                    let dx = (nx as isize - x as isize).unsigned_abs() as f32;
                    let qx = (dx - 0.5).max(0.0);
                    let d_sq = qyz_sq + qx * qx;
                    if d_sq < best_sq {
                        best_sq = d_sq;
                    }
                }
            }
        }
    }
    best_sq.sqrt()
}

/// Felzenszwalb-Huttenlocher 1D 精确平方欧氏距离变换（O(N)）
#[inline]
fn edt_1d(f: &[f32; SDF_DIM], d: &mut [f32; SDF_DIM], v: &mut [usize; SDF_DIM], z: &mut [f32; SDF_DIM + 1]) {
    let mut k: usize = 0;
    v[0] = 0;
    z[0] = f32::NEG_INFINITY;
    z[1] = f32::INFINITY;

    for q in 1..SDF_DIM {
        let fq = f[q];
        if fq >= 1e8 {
            continue;
        }
        loop {
            let vk = v[k];
            let fvk = f[vk];
            if fvk >= 1e8 {
                v[k] = q;
                break;
            }
            let s = ((fq + (q * q) as f32) - (fvk + (vk * vk) as f32)) / (2.0 * (q as f32 - vk as f32));
            if s <= z[k] {
                if k == 0 {
                    v[0] = q;
                    break;
                }
                k -= 1;
            } else {
                k += 1;
                v[k] = q;
                z[k] = s;
                z[k + 1] = f32::INFINITY;
                break;
            }
        }
    }

    let mut idx = 0usize;
    for q in 0..SDF_DIM {
        let qf = q as f32;
        while z[idx + 1] < qf {
            idx += 1;
        }
        let vk = v[idx];
        let diff = qf - vk as f32;
        d[q] = diff * diff + f[vk];
    }
}

fn edt_3d(vol: &mut [f32]) {
    let mut f = [0.0f32; SDF_DIM];
    let mut d = [0.0f32; SDF_DIM];
    let mut v = [0usize; SDF_DIM];
    let mut z_env = [0.0f32; SDF_DIM + 1];

    // Pass 1: X 轴
    for z in 0..SDF_DIM {
        let z_off = z * SDF_DIM * SDF_DIM;
        for y in 0..SDF_DIM {
            let row = z_off + y * SDF_DIM;
            f.copy_from_slice(&vol[row..row + SDF_DIM]);
            edt_1d(&f, &mut d, &mut v, &mut z_env);
            vol[row..row + SDF_DIM].copy_from_slice(&d);
        }
    }

    // Pass 2: Y 轴
    for z in 0..SDF_DIM {
        let z_off = z * SDF_DIM * SDF_DIM;
        for x in 0..SDF_DIM {
            for y in 0..SDF_DIM {
                f[y] = vol[z_off + y * SDF_DIM + x];
            }
            edt_1d(&f, &mut d, &mut v, &mut z_env);
            for y in 0..SDF_DIM {
                vol[z_off + y * SDF_DIM + x] = d[y];
            }
        }
    }

    // Pass 3: Z 轴
    for y in 0..SDF_DIM {
        let y_off = y * SDF_DIM;
        for x in 0..SDF_DIM {
            for z in 0..SDF_DIM {
                f[z] = vol[z * SDF_DIM * SDF_DIM + y_off + x];
            }
            edt_1d(&f, &mut d, &mut v, &mut z_env);
            for z in 0..SDF_DIM {
                vol[z * SDF_DIM * SDF_DIM + y_off + x] = d[z];
            }
        }
    }
}

fn hash_boxes(boxes: &[SdfBox]) -> u64 {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325 ^ (boxes.len() as u64);
    let mut mix = |bits: u64| {
        h ^= bits;
        h = h.wrapping_mul(0x0000_0100_0000_01b3);
    };
    for b in boxes {
        mix((b.center.x * 1024.0).round() as i64 as u64);
        mix((b.center.y * 1024.0).round() as i64 as u64);
        mix((b.center.z * 1024.0).round() as i64 as u64);
        mix((b.half.x * 1024.0).round() as i32 as u64);
        mix((b.half.y * 1024.0).round() as i32 as u64);
        mix((b.half.z * 1024.0).round() as i32 as u64);
        mix((b.rotation.x * 1024.0).round() as i32 as u64);
        mix((b.rotation.y * 1024.0).round() as i32 as u64);
        mix((b.rotation.z * 1024.0).round() as i32 as u64);
        mix((b.rotation.w * 1024.0).round() as i32 as u64);
    }
    h
}


/// 沿 X -> Z -> Y 贪心合并相邻共面方块盒，消除内部接缝并大幅缩减 GPU 精确 SDF 遍历数量
fn merge_axis_aligned_boxes(boxes: &mut Vec<([f32; 3], [f32; 3])>) {
    const EPS: f32 = 1e-3;
    for _pass in 0..2 {
        for axis in [0usize, 2usize, 1usize] {
            let a1 = (axis + 1) % 3;
            let a2 = (axis + 2) % 3;
            let mut merged_any = true;
            while merged_any {
                merged_any = false;
                let mut i = 0;
                while i < boxes.len() {
                    let mut j = i + 1;
                    while j < boxes.len() {
                        let (mn_a, mx_a) = boxes[i];
                        let (mn_b, mx_b) = boxes[j];
                        let same_cross = (mn_a[a1] - mn_b[a1]).abs() <= EPS
                            && (mx_a[a1] - mx_b[a1]).abs() <= EPS
                            && (mn_a[a2] - mn_b[a2]).abs() <= EPS
                            && (mx_a[a2] - mx_b[a2]).abs() <= EPS;
                        let touches = mn_a[axis] <= mx_b[axis] + EPS && mn_b[axis] <= mx_a[axis] + EPS;
                        if same_cross && touches {
                            boxes[i].0[axis] = mn_a[axis].min(mn_b[axis]);
                            boxes[i].1[axis] = mx_a[axis].max(mx_b[axis]);
                            boxes.swap_remove(j);
                            merged_any = true;
                        } else {
                            j += 1;
                        }
                    }
                    i += 1;
                }
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn aabb(min: [f64; 3], max: [f64; 3]) -> SdfBox {
        let lo = DVec3::from_array(min);
        let hi = DVec3::from_array(max);
        SdfBox {
            center: (lo + hi) * 0.5,
            half: ((hi - lo) * 0.5).as_vec3(),
            rotation: Quat::IDENTITY,
        }
    }

    #[test]
    fn flat_floor_sdf_is_zero_exact_on_surface_and_seam_free_across_blocks() {
        let mut grid = TerrainSdfGrid::new();
        // 两块相邻地板 [-1..0] 和 [0..1]，在 x = 0 处紧贴
        let boxes = [
            aabb([-1.0, -1.0, -1.0], [0.0, 0.0, 1.0]),
            aabb([0.0, -1.0, -1.0], [1.0, 0.0, 1.0]),
        ];
        grid.rebuild(DVec3::new(-2.0, -1.25, -2.0), &boxes);
        assert!(grid.has_solid());

        // 地板顶面 y = 0.0 处三线性采样应精确为 0
        let on_top = grid.sample_trilinear(DVec3::new(0.0, 0.0, 0.0));
        assert!(on_top.abs() < 1e-4, "expected 0.0 on floor surface, got {on_top}");

        // 上方 0.5m 处距离应为 +0.5m
        let above = grid.sample_trilinear(DVec3::new(0.25, 0.5, 0.25));
        assert!((above - 0.5).abs() < 0.02, "expected +0.5 above floor, got {above}");

        // 接缝 x = 0 内部 y = -0.35m 必须保持严格负值，绝不能出现内部零缝隙
        let inside_seam = grid.sample_trilinear(DVec3::new(0.0, -0.35, 0.0));
        assert!(
            inside_seam < -0.30,
            "adjacent blocks must merge watertight without internal seam at x=0, got {inside_seam}"
        );
    }

    #[test]
    fn moving_grid_reuses_voxel_distances_and_invalidates_on_geometry_change() {
        let mut grid = TerrainSdfGrid::new();
        let box_at = |x: f64, height: f64| aabb([x, -1.0, -1.0], [x + 1.0, height, 1.0]);
        let origin = DVec3::new(-1.0, -1.25, -2.0);
        grid.rebuild(origin, &[box_at(0.0, 0.0)]);
        let initial = grid.volume_revision;
        grid.rebuild(origin + DVec3::X, &[box_at(1.0, 0.0)]);
        assert_eq!(grid.volume_revision, initial);
        let point = DVec3::new(1.5, 0.25, 0.0);
        assert!(grid.sample_trilinear(point) > 0.2);
        grid.rebuild(origin + DVec3::X, &[box_at(1.0, 0.5)]);
        assert_ne!(grid.volume_revision, initial);
        assert!(grid.sample_trilinear(point) < -0.2);
    }

    #[test]
    fn staircase_two_boxes_form_watertight_corner_sdf() {
        let mut grid = TerrainSdfGrid::new();
        let boxes = [
            // 下半台阶 [0..1, 0..0.5, 0..1]
            aabb([0.0, 0.0, 0.0], [1.0, 0.5, 1.0]),
            // 上半台阶 [0.5..1, 0.5..1, 0..1]
            aabb([0.5, 0.5, 0.0], [1.0, 1.0, 1.0]),
        ];
        grid.rebuild(DVec3::new(-1.0, -1.0, -1.0), &boxes);

        // 下踏面中心 (0.25, 0.5, 0.5) 应为 0
        let tread = grid.sample_trilinear(DVec3::new(0.25, 0.5, 0.5));
        assert!(tread.abs() < 1e-4, "expected 0 on lower tread, got {tread}");

        // 阶梯内部接缝 (0.75, 0.5, 0.5) 应为严格负值（水密内部）
        let inner = grid.sample_trilinear(DVec3::new(0.75, 0.5, 0.5));
        assert!(inner < -0.18, "expected negative interior at stair seam, got {inner}");

        // 台阶内凹拐角外侧 (0.35, 0.65, 0.5) 应为正值
        let air = grid.sample_trilinear(DVec3::new(0.35, 0.65, 0.5));
        assert!(air > 0.10, "expected positive air outside stair corner, got {air}");
    }

    #[test]
    fn frame_uniforms_preserve_world_position_across_player_motion() {
        let mut grid = TerrainSdfGrid::new();
        let boxes = [aabb([-1.0, -1.0, -1.0], [1.0, 0.0, 1.0])];
        let prev = RenderFrame {
            origin: DVec3::new(1000.0, 64.0, -500.0),
            rotation: Quat::from_rotation_y(0.3),
            scale: 0.09,
        };
        let curr = RenderFrame {
            origin: DVec3::new(1000.2, 64.0, -499.9),
            rotation: Quat::from_rotation_y(0.4),
            scale: 0.09,
        };
        grid.update_frame(prev);
        grid.rebuild_if_needed(prev.origin, &boxes);
        let u0 = grid.build_frame_uniforms(true).unwrap();
        assert_ne!(u0.flags & 2, 0, "first frame should request reset");

        grid.update_frame(RenderFrame { rotation: Quat::from_rotation_y(0.36), ..prev });
        grid.build_frame_uniforms(false).unwrap();
        grid.update_frame(curr);
        let u1 = grid.build_frame_uniforms(true).unwrap();
        assert_eq!(u1.flags & 2, 0, "small motion should keep temporal state");

        let p_prev = Vec3::new(2.0, 4.0, -3.0);
        let p_world_prev = prev.origin + (prev.rotation * (p_prev * prev.scale)).as_dvec3();
        let p_curr = Mat4::from_cols_array(&u1.prev_to_curr_model).transform_point3(p_prev);
        let p_world_curr = curr.origin + (curr.rotation * (p_curr * curr.scale)).as_dvec3();
        assert!(
            (p_world_curr - p_world_prev).length() < 1e-4,
            "prev_to_curr_model must preserve world position, err={}",
            (p_world_curr - p_world_prev).length()
        );
    }

    #[test]
    fn gpu_boxes_preserve_sloped_board_axes_and_mark_overflow() {
        let mut grid = TerrainSdfGrid::new();
        let board = SdfBox {
            center: DVec3::splat(1.5),
            half: Vec3::new(0.5, 0.0375, 0.4),
            rotation: Quat::from_rotation_x(-0.4),
        };
        grid.rebuild(DVec3::ZERO, &[board]);
        assert_eq!(grid.gpu_box_count(), 1);
        let packed = grid.gpu_boxes_data();
        assert_eq!(Vec3::from_slice(packed), board.center.as_vec3());
        assert_eq!(Vec3::from_slice(&packed[4..]), board.half);
        assert_eq!(Quat::from_slice(&packed[8..]), board.rotation);
        assert!(!grid.has_overflow_boxes);
        grid.rebuild(DVec3::ZERO, &[board; MAX_GPU_SDF_BOXES + 1]);
        assert_eq!(grid.gpu_box_count(), MAX_GPU_SDF_BOXES);
        assert!(grid.has_overflow_boxes);
    }

    #[test]
    fn merges_adjacent_floor_and_preserves_sharp_stair_boxes() {
        let mut grid = TerrainSdfGrid::new();
        let mut boxes = Vec::new();
        for ix in 0..2 {
            for iz in 0..2 {
                boxes.push(SdfBox {
                    center: DVec3::new(ix as f64 + 0.5, -0.5, iz as f64 + 0.5),
                    half: Vec3::splat(0.5),
                    rotation: Quat::IDENTITY,
                });
            }
        }
        boxes.push(SdfBox {
            center: DVec3::new(0.5, 0.5, 0.5),
            half: Vec3::splat(0.5),
            rotation: Quat::IDENTITY,
        });
        grid.rebuild(DVec3::new(-1.0, -1.5, -1.0), &boxes);
        assert_eq!(grid.gpu_box_count(), 2);
    }
}

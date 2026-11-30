//! 轻量级防穿模数据准备（GPU 代理胶囊投影）
//!
//! 复用 PMX 自带的 FollowBone (mode=0) 球体/胶囊刚体作为身体代理胶囊，
//! 为每个顶点离线预计算：
//! - 16-bit 双边碰撞组掩码（来自绑定动态骨骼的 PMX 刚体碰撞掩码；静态身体顶点恒为 0）
//! - 8-bit 动态权重（平滑过渡腰部/发根交界）
//! - 8-bit Rest-Pose 初始穿透容差（防止原本紧贴身体的衣物在静态姿态下被顶鼓膨胀）

use glam::{Mat4, Vec3};
use mmd::pmx::rigid_body::{RigidBody as PmxRigidBody, RigidBodyMode, RigidBodyShape};

use crate::skeleton::BoneSet;

use super::inv_z;
use super::mmd_rigid_body::pmx_rotation;

pub const MAX_BODY_CAPSULES: usize = 64;
pub const MAX_GPU_COLLIDERS: usize = 80;
pub const FLOATS_PER_COLLIDER: usize = 8;
pub const REST_ALLOWANCE_STEP: f32 = 0.015;

#[derive(Debug, Clone)]
struct ProxyColliderLocal {
    bone_index: usize,
    p0_local: Vec3,
    p1_local: Vec3,
    radius: f32,
    group: u8,
    volume_score: f32,
}

#[derive(Debug, Clone)]
pub struct AntiClippingData {
    colliders: Vec<ProxyColliderLocal>,
    vertex_masks: Vec<u32>,
}

#[inline]
fn distance_point_to_segment(p: Vec3, a: Vec3, b: Vec3) -> f32 {
    let ab = b - a;
    let ab_len_sq = ab.length_squared();
    if ab_len_sq <= 1e-8 {
        return (p - a).length();
    }
    let t = ((p - a).dot(ab) / ab_len_sq).clamp(0.0, 1.0);
    (p - (a + ab * t)).length()
}

impl AntiClippingData {
    pub fn build(
        pmx_rigid_bodies: &[PmxRigidBody],
        bones: &BoneSet,
        bone_indices: &[i32],
        bone_weights: &[f32],
        original_positions: &[f32],
        rest_bone_transforms: &[Mat4],
    ) -> Option<Self> {
        let bone_count = rest_bone_transforms.len();
        let vertex_count = original_positions.len() / 3;
        if pmx_rigid_bodies.is_empty()
            || bone_count == 0
            || vertex_count == 0
            || bone_indices.len() < vertex_count * 4
            || bone_weights.len() < vertex_count * 4
        {
            return None;
        }

        let mut colliders: Vec<ProxyColliderLocal> = Vec::new();
        let mut static_bone_flags = vec![false; bone_count];
        let mut kinematic_group_allows = [0u16; 16];

        for rb in pmx_rigid_bodies {
            if rb.mode != RigidBodyMode::Static {
                continue;
            }
            if rb.bone_index < 0 || (rb.bone_index as usize) >= bone_count {
                continue;
            }
            let bone_idx = rb.bone_index as usize;
            static_bone_flags[bone_idx] = true;

            let (radius, half_height, volume_score) = match rb.shape {
                RigidBodyShape::Sphere => {
                    let r = rb.size[0];
                    if !r.is_finite() || r <= 0.01 {
                        continue;
                    }
                    (r, 0.0, r * r * r)
                }
                RigidBodyShape::Capsule => {
                    let r = rb.size[0];
                    let h = rb.size[1].max(0.0);
                    if !r.is_finite() || !h.is_finite() || r <= 0.01 {
                        continue;
                    }
                    (r, h * 0.5, r * r * (r + h))
                }
                RigidBodyShape::Box => continue,
            };

            let group = rb.group.min(15);
            kinematic_group_allows[group as usize] |= rb.un_collision_group_flag;

            let rb_rot = pmx_rotation(rb.rotation);
            let rb_pos = Vec3::new(rb.position[0], rb.position[1], rb.position[2]);
            let rb_world_left = Mat4::from_rotation_translation(rb_rot, rb_pos);
            let bone_left = inv_z(rest_bone_transforms[bone_idx]);
            let offset_left = bone_left.inverse() * rb_world_left;

            let p0_left = offset_left.transform_point3(Vec3::new(0.0, -half_height, 0.0));
            let p1_left = offset_left.transform_point3(Vec3::new(0.0, half_height, 0.0));
            let p0_local = Vec3::new(p0_left.x, p0_left.y, -p0_left.z);
            let p1_local = Vec3::new(p1_left.x, p1_left.y, -p1_left.z);

            if !p0_local.is_finite() || !p1_local.is_finite() {
                continue;
            }

            colliders.push(ProxyColliderLocal {
                bone_index: bone_idx,
                p0_local,
                p1_local,
                radius,
                group,
                volume_score,
            });
        }

        if colliders.len() > MAX_BODY_CAPSULES {
            colliders.sort_by(|a, b| {
                b.volume_score
                    .partial_cmp(&a.volume_score)
                    .unwrap_or(std::cmp::Ordering::Equal)
            });
            colliders.truncate(MAX_BODY_CAPSULES);
        }

        let mut bone_dynamic_mask = vec![0u16; bone_count];
        let mut bone_is_dynamic = vec![false; bone_count];
        for rb in pmx_rigid_bodies {
            if rb.mode == RigidBodyMode::Static {
                continue;
            }
            if rb.bone_index < 0 || (rb.bone_index as usize) >= bone_count {
                continue;
            }
            let bone_idx = rb.bone_index as usize;
            bone_is_dynamic[bone_idx] = true;
            let dyn_bit = 1u16 << rb.group.min(15);
            let mut effective_mask = 0u16;
            for g in 0..16u8 {
                let g_bit = 1u16 << g;
                if (rb.un_collision_group_flag & g_bit) != 0
                    && (kinematic_group_allows[g as usize] & dyn_bit) != 0
                {
                    effective_mask |= g_bit;
                }
            }
            bone_dynamic_mask[bone_idx] |= effective_mask;
        }

        let mut changed = true;
        let mut passes = 0;
        while changed && passes < 4 {
            changed = false;
            passes += 1;
            for idx in 0..bone_count {
                if static_bone_flags[idx] {
                    continue;
                }
                let parent = bones.parent_index(idx);
                if parent >= 0 && (parent as usize) < bone_count {
                    let p_idx = parent as usize;
                    if !bone_is_dynamic[idx] && bone_is_dynamic[p_idx] {
                        bone_is_dynamic[idx] = true;
                        changed = true;
                    }
                    if bone_dynamic_mask[idx] == 0 && bone_dynamic_mask[p_idx] != 0 {
                        bone_dynamic_mask[idx] = bone_dynamic_mask[p_idx];
                        changed = true;
                    }
                }
            }
        }

        let rest_world_colliders: Vec<(Vec3, Vec3, f32, u16)> = colliders
            .iter()
            .map(|c| {
                let m = rest_bone_transforms[c.bone_index];
                (
                    m.transform_point3(c.p0_local),
                    m.transform_point3(c.p1_local),
                    c.radius,
                    1u16 << c.group,
                )
            })
            .collect();

        let mut vertex_masks = vec![0u32; vertex_count];
        let mut active_vertices = 0usize;
        for v in 0..vertex_count {
            let base4 = v * 4;
            let mut mask16 = 0u16;
            let mut dyn_weight = 0.0f32;
            for j in 0..4 {
                let b = bone_indices[base4 + j];
                let w = bone_weights[base4 + j];
                if b >= 0 && (b as usize) < bone_count && w > 1e-4 {
                    let b_idx = b as usize;
                    if bone_is_dynamic[b_idx] {
                        dyn_weight += w;
                    }
                    let bm = bone_dynamic_mask[b_idx];
                    if bm != 0 {
                        mask16 |= bm;
                    }
                }
            }
            if dyn_weight < 0.05 {
                continue;
            }

            let base3 = v * 3;
            let rest_pos = Vec3::new(
                original_positions[base3],
                original_positions[base3 + 1],
                original_positions[base3 + 2],
            );
            let mut max_rest_pen = 0.0f32;
            for &(p0, p1, radius, g_bit) in &rest_world_colliders {
                if (mask16 & g_bit) == 0 {
                    continue;
                }
                let d = distance_point_to_segment(rest_pos, p0, p1);
                let pen = (radius - d).max(0.0);
                if pen > max_rest_pen {
                    max_rest_pen = pen;
                }
            }

            let push_u8 = ((dyn_weight.clamp(0.0, 1.0) * 255.0).round() as u32).max(1);
            let allow_u8 = if max_rest_pen > 1e-4 {
                ((max_rest_pen / REST_ALLOWANCE_STEP).ceil() as u32).min(255)
            } else {
                0
            };

            vertex_masks[v] = (mask16 as u32) | (push_u8 << 16) | (allow_u8 << 24);
            active_vertices += 1;
        }

        if active_vertices == 0 {
            return None;
        }

        log::info!(
            "[AntiClipping] 已构建 GPU 代理胶囊: {} 个静态胶囊, {}/{} 个动态顶点受保护",
            colliders.len(),
            active_vertices,
            vertex_count
        );

        Some(Self {
            colliders,
            vertex_masks,
        })
    }

    #[inline]
    pub fn collider_count(&self) -> usize {
        self.colliders.len()
    }

    #[inline]
    pub fn vertex_masks(&self) -> &[u32] {
        &self.vertex_masks
    }

    pub fn pack_gpu_colliders(&self, bones: &BoneSet, out: &mut Vec<f32>) -> usize {
        out.clear();
        out.reserve(self.colliders.len() * FLOATS_PER_COLLIDER);
        for c in &self.colliders {
            let m = bones.get_global_transform(c.bone_index);
            let p0 = m.transform_point3(c.p0_local);
            let p1 = m.transform_point3(c.p1_local);
            out.push(p0.x);
            out.push(p0.y);
            out.push(p0.z);
            out.push(c.radius);
            out.push(p1.x);
            out.push(p1.y);
            out.push(p1.z);
            out.push(c.group as f32);
        }
        self.colliders.len()
    }

    /// CPU skinning parity implementation of `compute_skinning.comp.glsl` anti-clipping:
    /// Pass 1: Body proxy capsules (`c1.w >= -0.5`)
    /// Pass 2: Walkable terrain top-surface C1 soft-floor clamp (`c1.w < -0.5`)
    #[inline]
    pub fn apply_cpu_vertex_projection(
        mut p: Vec3,
        skinned_nor: Vec3,
        packed_mask: u32,
        packed_colliders: &[f32],
    ) -> Vec3 {
        if packed_mask == 0 || packed_colliders.len() < FLOATS_PER_COLLIDER {
            return p;
        }
        let mask_bits = packed_mask & 0xFFFF;
        let push_weight = ((packed_mask >> 16) & 0xFF) as f32 * (1.0 / 255.0);
        let rest_allowance = ((packed_mask >> 24) & 0xFF) as f32 * REST_ALLOWANCE_STEP;
        let count = (packed_colliders.len() / FLOATS_PER_COLLIDER).min(MAX_GPU_COLLIDERS);

        // Pass 1: Body proxy capsules
        if mask_bits != 0 {
            let mut total_push = Vec3::ZERO;
            for c in 0..count {
                let base = c * FLOATS_PER_COLLIDER;
                let tag = packed_colliders[base + 7];
                if tag < -0.5 {
                    continue;
                }
                let group = ((tag + 0.5) as i32).clamp(0, 15) as u32;
                if (mask_bits & (1u32 << group)) == 0 {
                    continue;
                }
                let a = Vec3::new(
                    packed_colliders[base],
                    packed_colliders[base + 1],
                    packed_colliders[base + 2],
                );
                let r = packed_colliders[base + 3];
                let b = Vec3::new(
                    packed_colliders[base + 4],
                    packed_colliders[base + 5],
                    packed_colliders[base + 6],
                );
                let eff_radius = r - rest_allowance + if rest_allowance <= 0.001 { 0.015 } else { 0.0 };
                if eff_radius <= 0.001 {
                    continue;
                }
                let ab = b - a;
                let ab_len_sq = ab.length_squared();
                let t = if ab_len_sq > 1e-6 {
                    ((p - a).dot(ab) / ab_len_sq).clamp(0.0, 1.0)
                } else {
                    0.0
                };
                let closest = a + ab * t;
                let delta = p - closest;
                let dist = delta.length();
                if dist < eff_radius {
                    let dir = if dist > 1e-4 {
                        delta / dist
                    } else if skinned_nor.length_squared() > 1e-8 {
                        skinned_nor.normalize()
                    } else {
                        Vec3::Z
                    };
                    total_push += dir * (eff_radius - dist);
                }
            }
            let push_len = total_push.length();
            if push_len > 1e-5 {
                let clamped_len = 1.1 * (push_len / 1.1).tanh() * push_weight;
                p += (total_push / push_len) * clamped_len;
            }
        }

        // Pass 2: Merged 3D terrain OBB Minimum-Penetration-Vector (MPV) escape.
        // Layout when tag < -0.5: [center.x, center.y, center.z, yaw, half_x, half_y, half_z, -pmx_per_meter]
        // - Standing above ground: strictly outside box -> 0.000 force, zero hovercraft/floating!
        // - Brushing fence/wall side: penX/penZ << penTop -> smooth horizontal side escape, zero upward snap!
        // - Crouching on floor: penTop << penX/penZ -> smooth upward escape with 4mm layer-order cushion!
        // - Cliff corners: 2.2cm horizontal side skin pushes grazing cloth cleanly outside the corner!
        let ground_weight = smoothstep(0.05, 0.35, push_weight);
        if ground_weight > 0.001 {
            for c in 0..count {
                let base = c * FLOATS_PER_COLLIDER;
                let tag = packed_colliders[base + 7];
                if tag >= -0.5 {
                    continue;
                }
                let pmx_per_meter = -tag;
                let skin_top = 0.008 * pmx_per_meter;
                let skin_side = 0.022 * pmx_per_meter;
                let hx = packed_colliders[base + 4] + skin_side;
                let hy = packed_colliders[base + 5] + skin_top;
                let hz = packed_colliders[base + 6] + skin_side;

                let rel_x = p.x - packed_colliders[base];
                let rel_y = p.y - packed_colliders[base + 1];
                let rel_z = p.z - packed_colliders[base + 2];
                let yaw = packed_colliders[base + 3];
                let cy = yaw.cos();
                let sy = yaw.sin();
                let lx = rel_x * cy + rel_z * sy;
                let lz = -rel_x * sy + rel_z * cy;
                let ly = rel_y;

                if lx.abs() < hx && ly.abs() < hy && lz.abs() < hz {
                    let pen_x = hx - lx.abs();
                    let pen_z = hz - lz.abs();
                    let pen_top = hy - ly;
                    let max_top = 0.45 * pmx_per_meter;
                    let max_side = 0.55 * pmx_per_meter;

                    let mut local_push = Vec3::ZERO;
                    if pen_top <= pen_x && pen_top <= pen_z && pen_top < max_top {
                        // Reserve 4mm of the 8mm top skin as a monotonic depth cushion so outer ribbons
                        // stay strictly above inner skirt layers (zero Z-fighting).
                        let cushion_max = 0.004 * pmx_per_meter;
                        let depth = (pen_top - cushion_max).max(0.0);
                        let cushion = cushion_max * (1.0 - (-depth / (0.04 * pmx_per_meter)).exp());
                        local_push.y = (pen_top - cushion).max(0.0);
                    } else if pen_x <= pen_z && pen_x < max_side {
                        local_push.x = if lx >= 0.0 { pen_x } else { -pen_x };
                    } else if pen_z < max_side {
                        local_push.z = if lz >= 0.0 { pen_z } else { -pen_z };
                    }

                    if local_push.length_squared() > 1e-10 {
                        let wx = local_push.x * cy - local_push.z * sy;
                        let wz = local_push.x * sy + local_push.z * cy;
                        p.x += wx * ground_weight;
                        p.y += local_push.y * ground_weight;
                        p.z += wz * ground_weight;
                    }
                }
            }
        }
        p
    }
}

#[inline]
fn smoothstep(edge0: f32, edge1: f32, x: f32) -> f32 {
    if (edge1 - edge0).abs() < 1e-6 {
        return if x >= edge1 { 1.0 } else { 0.0 };
    }
    let t = ((x - edge0) / (edge1 - edge0)).clamp(0.0, 1.0);
    t * t * (3.0 - 2.0 * t)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;

    fn make_rb(
        mode: RigidBodyMode,
        shape: RigidBodyShape,
        bone_index: i32,
        group: u8,
        mask: u16,
        pos: [f32; 3],
        size: [f32; 3],
    ) -> PmxRigidBody {
        PmxRigidBody {
            local_name: String::new(),
            universal_name: String::new(),
            bone_index,
            group,
            un_collision_group_flag: mask,
            shape,
            size,
            position: pos,
            rotation: [0.0, 0.0, 0.0],
            mass: 1.0,
            move_attenuation: 0.5,
            rotation_attenuation: 0.5,
            repulsion: 0.0,
            friction: 0.5,
            mode,
        }
    }

    fn make_test_bones() -> BoneSet {
        let mut bones = BoneSet::new();
        let mut thigh = BoneLink::new("左足".to_string());
        thigh.parent_index = -1;
        thigh.initial_position = Vec3::new(0.0, 5.0, 0.0);
        let mut skirt = BoneLink::new("スカート1".to_string());
        skirt.parent_index = -1;
        skirt.initial_position = Vec3::new(0.0, 5.0, 1.5);
        bones.add_bone(thigh);
        bones.add_bone(skirt);
        bones.build_hierarchy();
        bones.update_transforms(false);
        bones
    }

    #[test]
    fn static_vertex_zero_mask_and_rest_overlap_gets_allowance() {
        let bones = make_test_bones();
        let rest_transforms = vec![
            bones.get_global_transform(0),
            bones.get_global_transform(1),
        ];
        let rbs = vec![
            make_rb(
                RigidBodyMode::Static,
                RigidBodyShape::Capsule,
                0,
                0,
                1 << 1,
                [0.0, 5.0, 0.0],
                [1.0, 2.0, 0.0],
            ),
            make_rb(
                RigidBodyMode::Dynamic,
                RigidBodyShape::Sphere,
                1,
                1,
                1 << 0,
                [0.0, 5.0, -1.5],
                [0.5, 0.0, 0.0],
            ),
        ];

        let bone_indices = vec![0, 0, 0, 0, 1, 0, 0, 0, 1, 0, 0, 0];
        let bone_weights = vec![1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0];
        let positions = vec![
            0.0, 5.0, 0.5,
            0.0, 5.0, 1.5,
            0.0, 5.0, 0.7,
        ];

        let data = AntiClippingData::build(
            &rbs,
            &bones,
            &bone_indices,
            &bone_weights,
            &positions,
            &rest_transforms,
        )
        .expect("should build anti-clipping data");

        assert_eq!(data.collider_count(), 1);
        let masks = data.vertex_masks();
        assert_eq!(masks[0], 0);
        assert_eq!(masks[1] & 0xFFFF, 1 << 0);
        assert_eq!((masks[1] >> 16) & 0xFF, 255);
        assert_eq!((masks[1] >> 24) & 0xFF, 0);

        let allow_v2 = ((masks[2] >> 24) & 0xFF) as f32 * REST_ALLOWANCE_STEP;
        assert!(allow_v2 >= 0.30 - 1e-4 && allow_v2 <= 0.33, "got {allow_v2}");

        let mut packed = Vec::new();
        let count = data.pack_gpu_colliders(&bones, &mut packed);
        assert_eq!(count, 1);
        assert_eq!(packed.len(), FLOATS_PER_COLLIDER);
        assert!((packed[1] - 4.0).abs() < 1e-4);
        assert!((packed[3] - 1.0).abs() < 1e-4);
        assert!((packed[5] - 6.0).abs() < 1e-4);
    }

    #[test]
    fn terrain_3d_mpv_fixes_crouch_clipping_without_floating_or_fence_suction() {
        let pmx = 12.5_f32; // 1m = 12.5 PMX units
        // Box 0: merged 3x1x3 grass floor (y in [-1, 0] -> center_y = -6.25, half = [18.75, 6.25, 18.75])
        // Box 1: fence post beside player at x = +0.5m (center_x = 6.25, y in [0, 1] -> center_y = +6.25, half = [1.5625, 6.25, 1.5625])
        let colliders: Vec<f32> = vec![
            0.0,  -6.25, 0.0, 0.0, 18.75,  6.25, 18.75, -pmx,
            6.25,  6.25, 0.0, 0.0,  1.5625, 6.25,  1.5625, -pmx,
        ];
        let cloth_mask: u32 = 255u32 << 16;

        // 1. Standing on flat grass (y = +0.25 PMX = +2cm above ground): 0.000 movement (ZERO anti-gravity float!)
        let standing = AntiClippingData::apply_cpu_vertex_projection(
            Vec3::new(0.0, 0.25, 2.5),
            Vec3::Z,
            cloth_mask,
            &colliders,
        );
        assert_eq!(standing, Vec3::new(0.0, 0.25, 2.5));

        // 2. Brushing the SIDE of the fence post (3cm inside left face of post, 60cm below post top):
        // Left expanded face of post is 6.25 - (1.5625 + 0.022*12.5) = 4.4125. Put vertex at x = 4.80, y = 4.0 (32cm high).
        let beside_post = AntiClippingData::apply_cpu_vertex_projection(
            Vec3::new(4.80, 4.0, 0.0),
            Vec3::X,
            cloth_mask,
            &colliders,
        );
        assert!(
            (beside_post.y - 4.0).abs() < 1e-5,
            "brushing fence post side MUST NOT lift upward! got y={}",
            beside_post.y
        );
        assert!(
            beside_post.x <= 4.42,
            "expected horizontal side escape around post, got x={}",
            beside_post.x
        );

        // 3. Crouching on flat grass: mid-skirt (y = -1.5) and outer ribbon (y = -0.4) lifted strictly above grass
        // with outer > inner (zero Z-fighting) and ZERO horizontal flare!
        let outer_ribbon = AntiClippingData::apply_cpu_vertex_projection(
            Vec3::new(0.0, -0.4, 2.5),
            Vec3::Z,
            cloth_mask,
            &colliders,
        );
        let inner_skirt = AntiClippingData::apply_cpu_vertex_projection(
            Vec3::new(0.0, -1.5, 2.5),
            Vec3::Z,
            cloth_mask,
            &colliders,
        );
        assert!(
            outer_ribbon.y > inner_skirt.y && inner_skirt.y > 0.04,
            "layer order violated: outer={} inner={}",
            outer_ribbon.y,
            inner_skirt.y
        );
        assert!((inner_skirt.z - 2.5).abs() < 1e-5, "expected pure vertical floor support, got z={}", inner_skirt.z);

        // 4. Cliff edge (single 1x1x1 block): vertex grazing cliff side 3cm inward & 25cm below top escapes HORIZONTALLY
        let cliff_block: Vec<f32> = vec![0.0, -6.25, 0.0, 0.0, 6.25, 6.25, 6.25, -pmx];
        let cliff_side = AntiClippingData::apply_cpu_vertex_projection(
            Vec3::new(0.0, -3.0, 6.10),
            Vec3::Z,
            cloth_mask,
            &cliff_block,
        );
        assert!(
            (cliff_side.y - (-3.0)).abs() < 1e-5 && cliff_side.z >= 6.50,
            "cliff side vertex should slide horizontally past corner, got {:?}",
            cliff_side
        );

        // 5. Vertex past cliff edge (outside box) hangs completely freely
        let cliff_free = AntiClippingData::apply_cpu_vertex_projection(
            Vec3::new(0.0, -2.5, 7.5),
            Vec3::Z,
            cloth_mask,
            &cliff_block,
        );
        assert_eq!(cliff_free, Vec3::new(0.0, -2.5, 7.5));
    }
}

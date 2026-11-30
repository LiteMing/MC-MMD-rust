//! PMX 动态布料网格拓扑构建器（面向 GPU XPBD 布料解算）
//!
//! 在模型加载期一次性完成：
//! 1. 识别受 `RigidBodyMode::Dynamic` 驱动（且排除胸部刚体）的布料顶点及 1-ring 锚定边界
//! 2. 空间焊缝（合并 UV/法线拆分产生的重复顶点为同一模拟粒子，防止沿 UV 缝撕裂）
//! 3. 提取结构边约束、2-ring 弯曲约束，按粒子打包为无锁 CSR 邻接表（供 GPU Jacobi 并行求解）
//! 4. 基于锚定边界 BFS 计算测地深度与父子防穿层链接（用于腰→裙摆拓扑脱困）
//! 5. 为每个布料网格顶点打包关联三角形 CSR 表（供 GPU 零原子重算折叠法线）

use std::collections::{HashMap, VecDeque};

use glam::Vec3;
use mmd::pmx::rigid_body::{RigidBody as PmxRigidBody, RigidBodyMode};

use crate::skeleton::BoneSet;

use super::breast_physics::is_breast_rigid_body_name;

pub const MAX_CLOTH_PARTICLES: usize = 32_768;
const MAX_CONSTRAINTS_PER_PARTICLE: usize = 24;
const MAX_TRIS_PER_VERTEX: usize = 12;
const MAX_LAYER_CONTACTS_PER_PARTICLE: usize = 6;
const WELD_QUANTIZE: f32 = 2000.0;
const BEND_COMPLIANCE: f32 = 0.0006;

/// Size of the four packed arrays exposed through JNI (four u32).
#[repr(C)]
#[derive(Clone, Copy, Debug, Default)]
pub struct ClothMeshHeader {
    pub particle_count: u32,
    pub cloth_vertex_count: u32,
    pub constraint_entry_count: u32,
    pub vert_tri_count: u32,
}

#[derive(Debug, Clone)]
pub struct ClothMeshData {
    pub particle_count: usize,
    pub cloth_vertex_count: usize,
    /// 每个粒子对应的代表网格顶点索引（用于从 skinnedPositions 读取动画目标 & 身体胶囊掩码）
    pub particle_rep_vertex: Vec<u32>,
    /// Skinned upper reference of each structurally connected cloth island.
    pub upper_vertex: Vec<u32>,
    /// 每个粒子 4 个 f32: [inv_mass, anim_stiffness, geodesic_norm, layer_bias_meters]
    pub particle_params: Vec<f32>,
    /// 每个粒子 2 个 u32: [parent_particle (or u32::MAX), f32::to_bits(parent_rest_len)]
    pub parent_links: Vec<u32>,
    /// CSR 偏移（长度 = particle_count + 1）
    pub constraint_offsets: Vec<u32>,
    /// CSR 约束条目（每条 4 个 u32: [neighbor_p, rest_len_bits, compliance_bits, flags]）
    /// Tags 0/1 are structural/bend edges. Layer contacts use the same four words;
    /// see pack_layer_contacts and cloth_solve.comp.glsl.
    pub constraint_entries: Vec<u32>,
    /// 每个布料网格顶点 2 个 u32: [mesh_vertex_id, particle_id]
    pub cloth_vert_info: Vec<u32>,
    /// 布料网格顶点关联三角形 CSR 偏移（长度 = cloth_vertex_count + 1）
    pub vert_tri_offsets: Vec<u32>,
    /// 关联三角形列表（每个三角形 3 个粒子索引 [p0, p1, p2]）
    pub vert_tri_particles: Vec<u32>,
    /// 每个粒子对应的代表布料顶点槽位，用于 solve 阶段做三角形接触检测
    pub particle_rep_cloth_slot: Vec<u32>,
}

fn island_upper_vertices(edges: &[Vec<(u32, f32)>], positions: &[Vec3], vertices: &[u32]) -> Vec<u32> {
    let mut upper = vec![u32::MAX; edges.len()];
    let mut island = Vec::new();
    for first in 0..edges.len() {
        if upper[first] != u32::MAX { continue; }
        island.clear();
        island.push(first);
        upper[first] = vertices[first];
        let mut highest = first;
        let mut next = 0;
        while next < island.len() {
            let p = island[next];
            next += 1;
            if positions[p].y > positions[highest].y ||
                (positions[p].y == positions[highest].y && p < highest) {
                highest = p;
            }
            for &(q, _) in &edges[p] {
                let q = q as usize;
                if upper[q] == u32::MAX {
                    upper[q] = vertices[first];
                    island.push(q);
                }
            }
        }
        for &p in &island { upper[p] = vertices[highest]; }
    }
    upper
}

impl ClothMeshData {
    pub fn header(&self) -> ClothMeshHeader {
        ClothMeshHeader {
            particle_count: self.particle_count as u32,
            cloth_vertex_count: self.cloth_vertex_count as u32,
            constraint_entry_count: (self.constraint_entries.len() / 4) as u32,
            vert_tri_count: (self.vert_tri_particles.len() / 3) as u32,
        }
    }

    pub fn build(
        pmx_rigid_bodies: &[PmxRigidBody],
        bones: &BoneSet,
        bone_indices: &[i32],
        bone_weights: &[f32],
        original_positions: &[f32],
        original_normals: &[f32],
        indices: &[u32],
        excluded_bones: &std::collections::HashSet<usize>,
    ) -> Option<Self> {
        let bone_count = bones.bone_count();
        let vertex_count = original_positions.len() / 3;
        if pmx_rigid_bodies.is_empty()
            || bone_count == 0
            || vertex_count == 0
            || indices.len() < 3
            || bone_indices.len() < vertex_count * 4
            || bone_weights.len() < vertex_count * 4
        {
            return None;
        }

        // 1. 识别受纯动态刚体（mode=1 且非胸部）驱动的布料骨骼
        let mut static_bone_flags = vec![false; bone_count];
        let mut cloth_bone_flags = vec![false; bone_count];
        for rb in pmx_rigid_bodies {
            if rb.bone_index < 0 || (rb.bone_index as usize) >= bone_count {
                continue;
            }
            let b_idx = rb.bone_index as usize;
            if excluded_bones.contains(&b_idx) { continue; }
            match rb.mode {
                RigidBodyMode::Static => {
                    static_bone_flags[b_idx] = true;
                }
                RigidBodyMode::Dynamic => {
                    if !is_breast_rigid_body_name(&rb.local_name)
                        && !is_breast_rigid_body_name(&rb.universal_name)
                    {
                        cloth_bone_flags[b_idx] = true;
                    }
                }
                RigidBodyMode::DynamicWithBonePosition => {}
            }
        }

        // 向下传播到未绑定静态刚体的子骨骼（如裙摆末端/丝带末端骨）
        let mut changed = true;
        let mut passes = 0;
        while changed && passes < 4 {
            changed = false;
            passes += 1;
            for idx in 0..bone_count {
                if static_bone_flags[idx] || cloth_bone_flags[idx] || excluded_bones.contains(&idx) {
                    continue;
                }
                let parent = bones.parent_index(idx);
                if parent >= 0 && (parent as usize) < bone_count && cloth_bone_flags[parent as usize] {
                    cloth_bone_flags[idx] = true;
                    changed = true;
                }
            }
        }

        if !cloth_bone_flags.iter().any(|&f| f) {
            return None;
        }

        // 2. 计算每个顶点的动态布料权重
        let mut vert_dyn_weight = vec![0.0f32; vertex_count];
        for v in 0..vertex_count {
            let base4 = v * 4;
            let mut w_sum = 0.0f32;
            for j in 0..4 {
                let b = bone_indices[base4 + j];
                let w = bone_weights[base4 + j];
                if b >= 0 && (b as usize) < bone_count && w > 1e-4 && cloth_bone_flags[b as usize] {
                    w_sum += w;
                }
            }
            vert_dyn_weight[v] = w_sum.clamp(0.0, 1.0);
        }

        // 3. 筛选含动态布料顶点的三角形，将 1-ring 边界锚定顶点一并纳入
        let mut active_tris: Vec<[usize; 3]> = Vec::new();
        let mut vertex_participates = vec![false; vertex_count];
        for tri in indices.chunks_exact(3) {
            let (v0, v1, v2) = (tri[0] as usize, tri[1] as usize, tri[2] as usize);
            if v0 >= vertex_count || v1 >= vertex_count || v2 >= vertex_count {
                continue;
            }
            if v0 == v1 || v1 == v2 || v2 == v0 {
                continue;
            }
            if vert_dyn_weight[v0] > 0.08
                || vert_dyn_weight[v1] > 0.08
                || vert_dyn_weight[v2] > 0.08
            {
                active_tris.push([v0, v1, v2]);
                vertex_participates[v0] = true;
                vertex_participates[v1] = true;
                vertex_participates[v2] = true;
            }
        }
        if active_tris.is_empty() {
            return None;
        }

        // 4. 空间焊缝：将位置重合的 UV 缝/硬边/双面顶点合并为同一模拟粒子
        let mut weld_map: HashMap<(i64, i64, i64), u32> = HashMap::new();
        let mut vert_to_particle = vec![u32::MAX; vertex_count];
        let mut particle_rest_pos: Vec<Vec3> = Vec::new();
        let mut particle_rest_nor: Vec<Vec3> = Vec::new();
        let mut particle_rep_vertex: Vec<u32> = Vec::new();
        let mut particle_dyn_weight: Vec<f32> = Vec::new();

        for v in 0..vertex_count {
            if !vertex_participates[v] {
                continue;
            }
            let pos = Vec3::new(
                original_positions[v * 3],
                original_positions[v * 3 + 1],
                original_positions[v * 3 + 2],
            );
            if !pos.is_finite() {
                continue;
            }
            let nor = if original_normals.len() >= (v + 1) * 3 {
                Vec3::new(
                    original_normals[v * 3],
                    original_normals[v * 3 + 1],
                    original_normals[v * 3 + 2],
                )
            } else {
                Vec3::Y
            };
            let key = (
                (pos.x * WELD_QUANTIZE).round() as i64,
                (pos.y * WELD_QUANTIZE).round() as i64,
                (pos.z * WELD_QUANTIZE).round() as i64,
            );
            let w = vert_dyn_weight[v];
            if let Some(&pid) = weld_map.get(&key) {
                vert_to_particle[v] = pid;
                let p = pid as usize;
                // 若有重复顶点属于更强动态权重，则提升代表顶点；若其中一个权重为 0（边界缝），保持较高权重但不覆盖 pinned 判断
                if w > particle_dyn_weight[p] {
                    particle_dyn_weight[p] = w;
                    particle_rep_vertex[p] = v as u32;
                }
                if nor.is_finite() {
                    particle_rest_nor[p] += nor;
                }
            } else {
                if particle_rest_pos.len() >= MAX_CLOTH_PARTICLES {
                    continue;
                }
                let pid = particle_rest_pos.len() as u32;
                weld_map.insert(key, pid);
                vert_to_particle[v] = pid;
                particle_rest_pos.push(pos);
                particle_rest_nor.push(if nor.is_finite() { nor } else { Vec3::Y });
                particle_rep_vertex.push(v as u32);
                particle_dyn_weight.push(w);
            }
        }

        // Sub-millimetre trim edges share the collision displacement. Preserve their
        // animated separation at writeback and never weld across disconnected panels.
        let compact = compact_trim_edges(
            &active_tris, &vert_to_particle, &particle_rest_pos, &particle_dyn_weight,
        );
        for p in &mut vert_to_particle {
            if *p != u32::MAX { *p = compact[*p as usize]; }
        }
        // Representatives are always the lowest original id in the group.
        let mut next = 0;
        for old in 0..compact.len() {
            if compact[old] as usize != next { continue; }
            particle_rest_pos[next] = particle_rest_pos[old];
            particle_rep_vertex[next] = particle_rep_vertex[old];
            particle_rest_nor[next] = particle_rest_nor[old];
            particle_dyn_weight[next] = particle_dyn_weight[old];
            next += 1;
        }
        particle_rest_pos.truncate(next);
        particle_rep_vertex.truncate(next);
        particle_rest_nor.truncate(next);
        particle_dyn_weight.truncate(next);
        let particle_count = next;
        if particle_count < 3 {
            return None;
        }

        // 5. 提取唯一结构边与共享边三角形对（用于 2-ring 弯曲约束），同时记录每个布料顶点的关联三角形
        // edge_map: (min_p, max_p) -> (opposite_p_1, Option<opposite_p_2>)
        let mut edge_map: HashMap<(u32, u32), (u32, Option<u32>)> = HashMap::new();
        let mut cloth_vert_indices: Vec<u32> = Vec::new();
        let mut vert_to_cloth_slot = vec![u32::MAX; vertex_count];
        for v in 0..vertex_count {
            if vert_to_particle[v] != u32::MAX {
                vert_to_cloth_slot[v] = cloth_vert_indices.len() as u32;
                cloth_vert_indices.push(v as u32);
            }
        }
        let cloth_vertex_count = cloth_vert_indices.len();
        let mut vert_tris: Vec<Vec<[u32; 3]>> = vec![Vec::new(); cloth_vertex_count];

        let mut add_edge = |a: u32, b: u32, opp: u32| {
            let key = if a < b { (a, b) } else { (b, a) };
            edge_map
                .entry(key)
                .and_modify(|e| {
                    if e.1.is_none() && e.0 != opp {
                        e.1 = Some(opp);
                    }
                })
                .or_insert((opp, None));
        };

        let mut cloth_triangles = Vec::with_capacity(active_tris.len());
        for [v0, v1, v2] in active_tris {
            let (p0, p1, p2) = (
                vert_to_particle[v0],
                vert_to_particle[v1],
                vert_to_particle[v2],
            );
            if p0 == u32::MAX || p1 == u32::MAX || p2 == u32::MAX {
                continue;
            }
            if p0 == p1 || p1 == p2 || p2 == p0 {
                continue;
            }
            add_edge(p0, p1, p2);
            add_edge(p1, p2, p0);
            add_edge(p2, p0, p1);
            cloth_triangles.push([p0, p1, p2]);

            for v in [v0, v1, v2] {
                let slot = vert_to_cloth_slot[v] as usize;
                if vert_tris[slot].len() < MAX_TRIS_PER_VERTEX {
                    vert_tris[slot].push([p0, p1, p2]);
                }
            }
        }

        // 6. 构建邻接表（结构边优先，其次弯曲约束）
        let mut struct_adj: Vec<Vec<(u32, f32)>> = vec![Vec::new(); particle_count];
        let mut bend_edges: HashMap<(u32, u32), f32> = HashMap::new();

        for (&(a, b), &(opp1, opp2_opt)) in &edge_map {
            let rest = (particle_rest_pos[a as usize] - particle_rest_pos[b as usize]).length();
            if rest > 1e-4 && rest.is_finite() {
                struct_adj[a as usize].push((b, rest));
                struct_adj[b as usize].push((a, rest));
            }
            if let Some(opp2) = opp2_opt {
                if opp1 != opp2 {
                    let bkey = if opp1 < opp2 { (opp1, opp2) } else { (opp2, opp1) };
                    if !edge_map.contains_key(&bkey) {
                        let brest =
                            (particle_rest_pos[opp1 as usize] - particle_rest_pos[opp2 as usize]).length();
                        if brest > 1e-4 && brest.is_finite() {
                            bend_edges.entry(bkey).or_insert(brest);
                        }
                    }
                }
            }
        }

        let upper_vertex = island_upper_vertices(&struct_adj, &particle_rest_pos, &particle_rep_vertex);

        // 7. 计算初始 inv_mass，并从 pinned 锚点粒子做 BFS 测地深度与父子链
        let mut inv_mass = vec![0.0f32; particle_count];
        let mut depth = vec![u32::MAX; particle_count];
        let mut parent = vec![u32::MAX; particle_count];
        let mut parent_rest_len = vec![0.0f32; particle_count];
        let mut queue: VecDeque<usize> = VecDeque::new();

        for p in 0..particle_count {
            let w = particle_dyn_weight[p];
            if w < 0.12 {
                inv_mass[p] = 0.0;
                depth[p] = 0;
                queue.push_back(p);
            } else {
                let t = ((w - 0.12) / (0.55 - 0.12)).clamp(0.0, 1.0);
                inv_mass[p] = t * t * (3.0 - 2.0 * t);
            }
        }

        while let Some(u) = queue.pop_front() {
            let next_d = depth[u] + 1;
            for &(v_u32, rest_len) in &struct_adj[u] {
                let v = v_u32 as usize;
                if depth[v] == u32::MAX {
                    depth[v] = next_d;
                    parent[v] = u as u32;
                    parent_rest_len[v] = rest_len;
                    queue.push_back(v);
                } else if depth[v] == next_d && rest_len < parent_rest_len[v] {
                    parent[v] = u as u32;
                    parent_rest_len[v] = rest_len;
                }
            }
        }

        let max_depth = depth
            .iter()
            .copied()
            .filter(|&d| d != u32::MAX)
            .max()
            .unwrap_or(1)
            .max(1);

        // 8. 打包 particle_params 和 parent_links
        let mut particle_params = Vec::with_capacity(particle_count * 4);
        let mut parent_links = Vec::with_capacity(particle_count * 2);
        for p in 0..particle_count {
            let (geodesic_norm, anim_stiffness) = if depth[p] == u32::MAX {
                // 孤立无锚点布料岛（如浮空飘带）：提高软跟随强度防止掉落
                (0.5f32, 0.28f32)
            } else {
                let g = (depth[p] as f32 / max_depth as f32).clamp(0.0, 1.0);
                let stiffness = 0.22 + (0.045 - 0.22) * g.powf(0.7);
                (g, stiffness)
            };

            // 多层裙摆外层微小偏置（0..4mm），减轻内外层在平面方块上叠压闪烁
            let pos = particle_rest_pos[p];
            let nor = particle_rest_nor[p].normalize_or_zero();
            let radial_xz = Vec3::new(pos.x, 0.0, pos.z);
            let outward = if radial_xz.length_squared() > 1e-4 {
                radial_xz.normalize().dot(Vec3::new(nor.x, 0.0, nor.z)).clamp(0.0, 1.0)
            } else {
                0.5
            };
            let layer_bias_meters = outward * 0.004;

            particle_params.push(inv_mass[p]);
            particle_params.push(anim_stiffness);
            particle_params.push(geodesic_norm);
            particle_params.push(layer_bias_meters);

            parent_links.push(parent[p]);
            parent_links.push(parent_rest_len[p].to_bits());
        }

        // 9. 打包约束 CSR（每个粒子最多 MAX_CONSTRAINTS_PER_PARTICLE 条，结构边优先）
        let mut bend_adj: Vec<Vec<(u32, f32)>> = vec![Vec::new(); particle_count];
        for (&(a, b), &rest) in &bend_edges {
            bend_adj[a as usize].push((b, rest));
            bend_adj[b as usize].push((a, rest));
        }

        let layer_contacts = pack_layer_contacts(
            &particle_rest_pos, &particle_rest_nor, &cloth_triangles, &struct_adj, &inv_mass,
        );
        let mut constraint_offsets = Vec::with_capacity(particle_count + 1);
        let mut constraint_entries = Vec::new();
        for p in 0..particle_count {
            constraint_offsets.push((constraint_entries.len() / 4) as u32);
            let mut added = 0usize;
            for &(q, rest) in &struct_adj[p] {
                if added >= MAX_CONSTRAINTS_PER_PARTICLE {
                    break;
                }
                constraint_entries.push(q);
                constraint_entries.push(rest.to_bits());
                constraint_entries.push(0.0f32.to_bits());
                constraint_entries.push(0u32); // structural
                added += 1;
            }
            for &(q, rest) in &bend_adj[p] {
                if added >= MAX_CONSTRAINTS_PER_PARTICLE {
                    break;
                }
                constraint_entries.push(q);
                constraint_entries.push(rest.to_bits());
                constraint_entries.push(BEND_COMPLIANCE.to_bits());
                constraint_entries.push(1u32); // bending
                added += 1;
            }
            for entry in &layer_contacts[p] {
                constraint_entries.extend_from_slice(entry);
            }
        }
        constraint_offsets.push((constraint_entries.len() / 4) as u32);

        // 10. 打包布料网格顶点写回与法线重算 CSR
        let mut cloth_vert_info = Vec::with_capacity(cloth_vertex_count * 2);
        let mut vert_tri_offsets = Vec::with_capacity(cloth_vertex_count + 1);
        let mut vert_tri_particles = Vec::new();
        let mut particle_rep_cloth_slot = vec![u32::MAX; particle_count];
        for (slot, &v_idx) in cloth_vert_indices.iter().enumerate() {
            cloth_vert_info.push(v_idx);
            let pid = vert_to_particle[v_idx as usize];
            cloth_vert_info.push(pid);
            let previous = particle_rep_cloth_slot[pid as usize];
            if previous == u32::MAX || vert_tris[slot].len() > vert_tris[previous as usize].len() {
                particle_rep_cloth_slot[pid as usize] = slot as u32;
            }
            vert_tri_offsets.push((vert_tri_particles.len() / 3) as u32);
            for &[p0, p1, p2] in &vert_tris[slot] {
                vert_tri_particles.push(p0);
                vert_tri_particles.push(p1);
                vert_tri_particles.push(p2);
            }
        }
        vert_tri_offsets.push((vert_tri_particles.len() / 3) as u32);

        Some(Self {
            particle_count,
            cloth_vertex_count,
            particle_rep_vertex,
            upper_vertex,
            particle_params,
            parent_links,
            constraint_offsets,
            constraint_entries,
            cloth_vert_info,
            vert_tri_offsets,
            vert_tri_particles,
            particle_rep_cloth_slot,
        })
    }
}

fn compact_trim_edges(
    triangles: &[[usize; 3]],
    vertices: &[u32],
    positions: &[Vec3],
    weights: &[f32],
) -> Vec<u32> {
    fn root(parents: &mut [u32], mut i: usize) -> usize {
        while parents[i] as usize != i {
            parents[i] = parents[parents[i] as usize];
            i = parents[i] as usize;
        }
        i
    }
    let mut parents: Vec<u32> = (0..positions.len() as u32).collect();
    let mut low = positions.to_vec();
    let mut high = positions.to_vec();
    let lower = positions.iter().copied().fold(Vec3::splat(f32::INFINITY), Vec3::min);
    let upper = positions.iter().copied().fold(Vec3::splat(f32::NEG_INFINITY), Vec3::max);
    let max_diameter_sq = ((upper - lower).max_element() * 0.002).powi(2);
    for tri in triangles {
        for corner in 0..3 {
            let a = vertices[tri[corner]];
            let b = vertices[tri[(corner + 1) % 3]];
            if a == u32::MAX || b == u32::MAX || a == b { continue; }
            let a = root(&mut parents, a as usize);
            let b = root(&mut parents, b as usize);
            if a == b || (weights[a] < 0.12) != (weights[b] < 0.12)
                || (weights[a] - weights[b]).abs() > 0.05 { continue; }
            let lo = low[a].min(low[b]);
            let hi = high[a].max(high[b]);
            if (hi - lo).length_squared() > max_diameter_sq { continue; }
            let keep = a.min(b);
            parents[a.max(b)] = keep as u32;
            low[keep] = lo;
            high[keep] = hi;
        }
    }
    let mut dense = Vec::with_capacity(positions.len());
    let mut count = 0;
    for i in 0..positions.len() {
        let p = root(&mut parents, i);
        if p == i {
            dense.push(count);
            count += 1;
        } else {
            dense.push(dense[p]);
        }
    }
    dense
}

/// Capture the side of a nearby *face* in the bind pose. A vertex-only spring
/// misses coarse outer panels and reverses its push once the layers cross.
fn pack_layer_contacts(
    pos: &[Vec3],
    normals: &[Vec3],
    triangles: &[[u32; 3]],
    edges: &[Vec<(u32, f32)>],
    inv_mass: &[f32],
) -> Vec<Vec<[u32; 4]>> {
    let mut entries = vec![Vec::new(); pos.len()];
    if triangles.is_empty() || pos.is_empty() { return entries; }
    let lo = pos.iter().copied().fold(pos[0], Vec3::min);
    let hi = pos.iter().copied().fold(pos[0], Vec3::max);
    let reach = (hi - lo).max_element() * 0.065;
    if !reach.is_finite() || reach < 1e-5 { return entries; }
    let cell = |p: Vec3| ((p - lo) / reach).floor().as_ivec3();
    let mut grid = HashMap::<_, Vec<usize>>::new();
    for (i, &p) in pos.iter().enumerate() {
        grid.entry(cell(p)).or_default().push(i);
    }
    #[derive(Clone, Copy)]
    struct Candidate { distance: f32, tri: [u32; 3], flipped: bool }
    // Only the nearest face on each side of a sample can separate adjacent layers.
    let mut best = vec![[None::<Candidate>; 2]; pos.len()];
    for &tri in triangles {
        let [a, b, c] = tri.map(|id| pos[id as usize]);
        let ab = b - a;
        let ac = c - a;
        let cross = ab.cross(ac);
        let area = cross.length();
        if area < 1e-8 { continue; }
        let normal = cross / area;
        let lower = cell(a.min(b).min(c) - Vec3::splat(reach));
        let upper = cell(a.max(b).max(c) + Vec3::splat(reach));
        for z in lower.z..=upper.z {
            for y in lower.y..=upper.y {
                for x in lower.x..=upper.x {
                    let Some(points) = grid.get(&glam::IVec3::new(x, y, z)) else { continue };
                    for &p in points {
                        let rel = pos[p] - a;
                        let signed = rel.dot(normal);
                        let d = signed.abs();
                        if d < reach * 0.001 || d > reach { continue; }
                        let alignment = normals[p].normalize_or_zero().dot(normal);
                        if alignment.abs() < 0.5 { continue; }
                        let side = usize::from(signed * alignment < 0.0);
                        if best[p][side].is_some_and(|old| old.distance <= d) { continue; }
                        let v = rel.cross(ac).dot(normal) / area;
                        let w = ab.cross(rel).dot(normal) / area;
                        if v < -0.002 || w < -0.002 || v + w > 1.002 { continue; }
                        if tri.contains(&(p as u32))
                            || edges[p].iter().any(|&(q, _)| tri.contains(&q))
                            || edges[p].iter().any(|&(q, _)| edges[q as usize].iter().any(|&(r, _)| tri.contains(&r)))
                            || (inv_mass[p] == 0.0 && tri.iter().all(|&q| inv_mass[q as usize] == 0.0))
                        { continue; }
                        best[p][side] = Some(Candidate { distance: d, tri, flipped: signed < 0.0 });
                    }
                }
            }
        }
    }
    let mut candidates: Vec<_> = best.into_iter().enumerate()
        .flat_map(|(p, sides)| sides.into_iter().flatten().map(move |c| (p, c))).collect();
    candidates.sort_by(|a, b| a.1.distance.total_cmp(&b.1.distance).then(a.0.cmp(&b.0)));
    for (p, candidate) in candidates {
        let [a, b, c] = candidate.tri;
        let ids = [p as u32, a, b, c];
        if ids.iter().any(|&id| entries[id as usize].len() >= MAX_LAYER_CONTACTS_PER_PARTICLE) {
            continue;
        }
        // Four gather records make the Jacobi reaction available to every endpoint.
        // The low nibble stores the role and side; the upper bits encode the rest gap.
        let gap_bits = candidate.distance.to_bits() & !15;
        for role in 0..4 {
            entries[ids[role] as usize].push([
                ids[(role + 1) % 4], ids[(role + 2) % 4], ids[(role + 3) % 4],
                gap_bits | (2 + 2 * role as u32 + u32::from(candidate.flipped)),
            ]);
        }
    }
    entries
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn disconnected_lower_cloth_uses_its_own_upper_reference() {
        let edges = vec![vec![(1, 1.0)], vec![(0, 1.0)], vec![]];
        let positions = [Vec3::ZERO, Vec3::Y, -Vec3::Y];
        assert_eq!(island_upper_vertices(&edges, &positions, &[10, 11, 12]), [11, 11, 12]);
    }
    use crate::skeleton::BoneLink;
    use mmd::pmx::rigid_body::RigidBodyShape;

    #[test]
    fn compact_trim_only_shares_displacement_across_short_connected_edges() {
        let pos = [Vec3::ZERO, Vec3::X * 0.001, Vec3::Y, Vec3::X * 0.0015, Vec3::Z * 0.001];
        let ids = [0, 1, 2, 3, 4];
        let groups = compact_trim_edges(&[[0, 1, 2], [1, 4, 2]], &ids, &pos, &[1., 1., 1., 1., 0.]);
        assert_eq!(groups, [0, 0, 1, 2, 3]);
    }

    #[test]
    fn layer_contact_keeps_rest_side_for_all_four_endpoints_and_excludes_attached_faces() {
        let pos = [Vec3::new(0.25, 0.25, -0.04), Vec3::ZERO, Vec3::X, Vec3::Y];
        let tri = [[1, 2, 3]];
        let normals = [Vec3::Z; 4];
        let mut edges = vec![Vec::new(); 4];
        let all = pack_layer_contacts(&pos, &normals, &tri, &edges, &[1.0; 4]);
        for (role, records) in all.iter().enumerate() {
            assert_eq!(records.len(), 1);
            let e = records[0];
            assert_eq!(e[3] & 15, 3 + 2 * role as u32);
            assert!((f32::from_bits(e[3] & !15) - 0.04).abs() < 1e-6);
            for i in 0..3 { assert_eq!(e[i], ((role + 1 + i) % 4) as u32); }
        }
        assert!(pack_layer_contacts(&pos, &normals, &tri, &edges, &[0.0; 4]).iter().all(Vec::is_empty));
        edges[0].push((1, 0.35));
        assert!(pack_layer_contacts(&pos, &normals, &tri, &edges, &[1.0; 4]).iter().all(Vec::is_empty));
    }

    fn make_rb(name: &str, mode: RigidBodyMode, bone_index: i32) -> PmxRigidBody {
        PmxRigidBody {
            local_name: name.to_string(),
            universal_name: String::new(),
            bone_index,
            group: 1,
            un_collision_group_flag: 0xFFFF,
            shape: RigidBodyShape::Sphere,
            size: [0.5, 0.0, 0.0],
            position: [0.0; 3],
            rotation: [0.0; 3],
            mass: 1.0,
            move_attenuation: 0.5,
            rotation_attenuation: 0.5,
            repulsion: 0.0,
            friction: 0.5,
            mode,
        }
    }

    #[test]
    fn welds_uv_seam_vertices_builds_bending_constraints_and_excludes_breasts() {
        let mut bones = BoneSet::new();
        let mut waist = BoneLink::new("腰".to_string());
        waist.parent_index = -1;
        let mut skirt = BoneLink::new("スカート1".to_string());
        skirt.parent_index = 0;
        let mut breast = BoneLink::new("左胸".to_string());
        breast.parent_index = 0;
        bones.add_bone(waist);
        bones.add_bone(skirt);
        bones.add_bone(breast);
        bones.build_hierarchy();

        let rbs = vec![
            make_rb("腰", RigidBodyMode::Static, 0),
            make_rb("スカート1", RigidBodyMode::Dynamic, 1),
            make_rb("左胸", RigidBodyMode::Dynamic, 2),
        ];

        // 构造一个 2x2 格子的裙片（含 1 个 UV 缝重复顶点 v4 与 v1 重合），再加 1 个胸部三角形
        // v0=(0,1,0) waist, v1=(1,1,0) waist, v2=(0,0,0) skirt, v3=(1,0,0) skirt, v4=(1,1,0) UV seam dup of v1
        // v5=(2,1,0) breast, v6=(2,0,0) breast, v7=(3,0,0) breast
        let positions = vec![
            0.0, 1.0, 0.0,
            1.0, 1.0, 0.0,
            0.0, 0.0, 0.0,
            1.0, 0.0, 0.0,
            1.0, 1.0, 0.0, // UV seam duplicate of v1
            2.0, 1.0, 0.0,
            2.0, 0.0, 0.0,
            3.0, 0.0, 0.0,
        ];
        let normals = vec![0.0, 0.0, 1.0].repeat(8);
        let bone_indices = vec![
            0, 0, 0, 0,
            0, 0, 0, 0,
            1, 0, 0, 0,
            1, 0, 0, 0,
            0, 0, 0, 0,
            2, 0, 0, 0,
            2, 0, 0, 0,
            2, 0, 0, 0,
        ];
        let bone_weights = vec![1.0, 0.0, 0.0, 0.0].repeat(8);
        let indices = vec![
            0, 2, 1, // tri 1
            4, 2, 3, // tri 2 (uses UV seam duplicate v4!)
            5, 6, 7, // breast tri (must be excluded!)
        ];

        let mesh = ClothMeshData::build(
            &rbs,
            &bones,
            &bone_indices,
            &bone_weights,
            &positions,
            &normals,
            &indices,
            &std::collections::HashSet::new(),
        )
        .expect("should build cloth mesh");
        assert!(ClothMeshData::build(
            &rbs,
            &bones,
            &bone_indices,
            &bone_weights,
            &positions,
            &normals,
            &indices,
            &std::collections::HashSet::from([1]),
        ).is_none());

        // v1 和 v4 必须焊缝为同一个粒子 -> 总粒子数为 4，布料网格顶点数为 5（胸部 3 个顶点被排除）
        assert_eq!(mesh.particle_count, 4);
        assert_eq!(mesh.cloth_vertex_count, 5);

        // 腰部两个粒子 inv_mass == 0，裙摆两个粒子 inv_mass == 1
        assert_eq!(mesh.particle_params[0], 0.0);
        assert_eq!(mesh.particle_params[4], 0.0);
        assert!((mesh.particle_params[8] - 1.0).abs() < 1e-5);
        assert!((mesh.particle_params[12] - 1.0).abs() < 1e-5);

        // 两个三角形共享对角边 (p1, p2)，因此应该自动生成 (p0, p3) 的 2-ring 弯曲约束 (flags == 1)
        let bend_count = mesh
            .constraint_entries
            .chunks_exact(4)
            .filter(|e| e[3] == 1)
            .count();
        assert_eq!(bend_count, 2, "expected symmetric bending constraint between opposite corners");

        // 裙摆粒子必须有指向腰部锚点的父链接
        assert_ne!(mesh.parent_links[2 * 2], u32::MAX);
        assert_ne!(mesh.parent_links[3 * 2], u32::MAX);
    }
}

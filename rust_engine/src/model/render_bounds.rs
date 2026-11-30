use glam::{Mat4, Vec3};

use super::{RuntimeVertex, VertexWeight};

#[derive(Clone, Copy)]
pub(super) struct Bounds {
    min: Vec3,
    max: Vec3,
}

impl Bounds {
    pub(super) const EMPTY: Self = Self {
        min: Vec3::splat(f32::INFINITY),
        max: Vec3::splat(f32::NEG_INFINITY),
    };

    pub(super) fn include(&mut self, point: Vec3) {
        self.min = self.min.min(point);
        self.max = self.max.max(point);
    }

    fn include_transformed(&mut self, bounds: Self, matrix: Mat4, morph_margin: Vec3) {
        let center = matrix.transform_point3((bounds.min + bounds.max) * 0.5);
        let radius = (bounds.max - bounds.min) * 0.5 + morph_margin;
        let extent = matrix.x_axis.truncate().abs() * radius.x
            + matrix.y_axis.truncate().abs() * radius.y
            + matrix.z_axis.truncate().abs() * radius.z;
        self.include(center - extent);
        self.include(center + extent);
    }

    pub(super) fn to_array(self) -> Option<[f32; 6]> {
        if !self.min.is_finite() || !self.max.is_finite() {
            return None;
        }
        let [x, y, z] = self.min.to_array();
        let [end_x, end_y, end_z] = self.max.to_array();
        Some([x, y, z, end_x, end_y, end_z])
    }
}

pub(super) struct GpuSkinBounds {
    bones: Vec<(usize, Bounds)>,
    unweighted: Bounds,
    sdef_pivots: Vec<(usize, Bounds)>,
    sdef_radius: f32,
}

impl GpuSkinBounds {
    pub(super) fn new(
        vertices: &[RuntimeVertex],
        indices: &[i32],
        weights: &[f32],
        deforms: &[VertexWeight],
        available_bones: usize,
        shader_bone_limit: usize,
    ) -> Option<Self> {
        if indices.len() != vertices.len() * 4 || indices.len() != weights.len() {
            return None;
        }
        let mut by_bone = vec![Bounds::EMPTY; available_bones.min(shader_bone_limit)];
        let mut unweighted = Bounds::EMPTY;
        let mut sdef_pivots = vec![Bounds::EMPTY; by_bone.len()];
        let mut sdef_radius = 0.0_f32;
        for (i, ((vertex, indices), weights)) in vertices.iter().zip(indices.chunks_exact(4)).zip(weights.chunks_exact(4)).enumerate() {
            if let Some(VertexWeight::Sdef { bones, weight, c, r0, r1 }) = deforms.get(i) {
                let [a, b] = bones.map(|index| index as usize);
                if a < by_bone.len() && b < by_bone.len() && (0.0..=1.0).contains(weight) {
                    let radius = *r0 * *weight + *r1 * (1.0 - *weight);
                    sdef_pivots[a].include(*c + (*r0 - radius) * 0.5);
                    sdef_pivots[b].include(*c + (*r1 - radius) * 0.5);
                    sdef_radius = sdef_radius.max(vertex.position.distance(*c));
                }
            }
            let mut total = 0.0;
            for (&index, &weight) in indices.iter().zip(weights) {
                if index < 0 || index as usize >= shader_bone_limit {
                    continue;
                }
                // Nonnegative normalized weights keep each GPU-skinned vertex inside the union.
                if !weight.is_finite() || weight < 0.0 || index as usize >= by_bone.len() {
                    return None;
                }
                if weight > 0.0 {
                    by_bone[index as usize].include(vertex.position);
                    total += weight;
                }
            }
            if total <= 0.001 {
                unweighted.include(vertex.position);
            }
        }
        let bones = by_bone.into_iter().enumerate()
            .filter(|(_, bounds)| bounds.min.is_finite()).collect();
        let sdef_pivots = sdef_pivots.into_iter().enumerate()
            .filter(|(_, bounds)| bounds.min.is_finite()).collect();
        Some(Self { bones, unweighted, sdef_pivots, sdef_radius })
    }

    pub(super) fn posed(&self, matrices: &[Mat4], morph_margin: Vec3) -> Bounds {
        let mut bounds = Bounds::EMPTY;
        if self.unweighted.min.is_finite() {
            bounds.include_transformed(self.unweighted, Mat4::IDENTITY, morph_margin);
        }
        for &(index, local) in &self.bones {
            bounds.include_transformed(local, matrices[index], morph_margin);
        }
        let mut sdef = Bounds::EMPTY;
        for &(index, pivot) in &self.sdef_pivots {
            sdef.include_transformed(pivot, matrices[index], Vec3::ZERO);
        }
        if sdef.min.is_finite() {
            // A blended pivot stays inside this AABB and the interpolated rotation preserves radius.
            let padding = Vec3::splat(self.sdef_radius + morph_margin.length());
            bounds.include(sdef.min - padding);
            bounds.include(sdef.max + padding);
        }
        bounds
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use glam::Vec2;

    #[test]
    fn gpu_bounds_cover_blended_bones_and_morph_offsets() {
        let point = Vec3::new(2.0, 3.0, -1.0);
        let vertex = RuntimeVertex { position: point, normal: Vec3::Y, uv: Vec2::ZERO };
        let bounds = GpuSkinBounds::new(&[vertex], &[0, 1, -1, -1], &[0.3, 0.7, 0.0, 0.0], &[], 2, 2048).unwrap();
        let matrices = [Mat4::from_translation(Vec3::Y), Mat4::from_rotation_z(1.2)];
        let morph = Vec3::new(0.5, 1.0, -0.3);
        let posed = bounds.posed(&matrices, morph.abs());
        let blended = matrices[0].transform_point3(point + morph) * 0.3
            + matrices[1].transform_point3(point + morph) * 0.7;
        assert!(posed.min.cmple(blended).all());
        assert!(posed.max.cmpge(blended).all());
    }
}

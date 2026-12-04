use super::{runtime::compute_vertex_skinning, MmdModel, VertexWeight};
use crate::morph::{Morph, MorphType};
use glam::{Mat4, Quat, Vec3};

fn influences(weight: &VertexWeight) -> &[i32] {
    match weight {
        VertexWeight::Bdef1 { bone } => std::slice::from_ref(bone),
        VertexWeight::Bdef2 { bones, .. } | VertexWeight::Sdef { bones, .. } => bones,
        VertexWeight::Bdef4 { bones, .. } | VertexWeight::Qdef { bones, .. } => bones,
    }
}

impl MmdModel {
    /// Tangent of the picked, skinned surface point per unit of authored weight.
    /// Sampled once on press without modifying the live pose or morph weights.
    pub fn triangle_morph_drag(&self, first: usize, material: i32, bary: [f32; 3]) -> Vec<f32> {
        if self.is_vrm()
            || bary.iter().any(|x| !x.is_finite() || *x < 0.0)
            || (bary.iter().sum::<f32>() - 1.0).abs() > 0.001
        {
            return vec![];
        }
        let Some(indices) = first
            .checked_add(3)
            .and_then(|end| self.indices.get(first..end))
        else {
            return vec![];
        };
        let keys = self.triangle_morphs(first, material);
        if keys.is_empty() {
            return vec![];
        }
        let ids = [indices[0], indices[1], indices[2]].map(|i| i as usize);
        if ids
            .iter()
            .any(|&i| i >= self.vertices.len() || i >= self.weights.len())
        {
            return vec![];
        }
        let count = self.morph_manager.morph_count();
        let mut effective = vec![0.0; count];
        self.morph_manager
            .compute_effective_weights_into(&mut effective);
        let matrices = self.bone_manager.get_skinning_matrices();
        let mut posed = matrices.to_vec();
        let mut positions = ids.map(|v| self.vertices[v].position);
        let mut local = vec![[Vec3::ZERO; 3]; count];
        let mut tangents = vec![(Vec3::ZERO, 0usize); count];
        for &key in &keys {
            let index = key as usize;
            let morph = self.morph_manager.get_morph(index).unwrap();
            for offset in &morph.vertex_offsets {
                for (corner, &v) in ids.iter().enumerate() {
                    if offset.vertex_index as usize == v {
                        local[index][corner] += offset.offset;
                        positions[corner] += offset.offset * effective[index];
                    }
                }
            }
        }
        let point = |corner: usize, p, palette: &[Mat4]| {
            compute_vertex_skinning(p, Vec3::ZERO, &self.weights[ids[corner]], palette).0
        };
        let rest = [0, 1, 2].map(|i| point(i, positions[i], matrices));
        for &key in &keys {
            let index = key as usize;
            let morph = self.morph_manager.get_morph(index).unwrap();
            let mut delta = Vec3::ZERO;
            match morph.morph_type {
                MorphType::Vertex => {
                    for i in 0..3 {
                        delta += bary[i]
                            * (point(i, positions[i] + local[index][i], matrices) - rest[i]);
                    }
                }
                MorphType::Bone => {
                    const STEP: f32 = 0.005;
                    for i in 0..3 {
                        let bones = influences(&self.weights[ids[i]]);
                        for &bone in bones {
                            if let Some(matrix) = posed.get_mut(bone as usize) {
                                *matrix =
                                    self.drag_bone_transform(bone, morph, effective[index], STEP)
                                        * matrices[bone as usize];
                            }
                        }
                        delta += bary[i] * (point(i, positions[i], &posed) - rest[i]) / STEP;
                        for &bone in bones {
                            if let Some(matrix) = posed.get_mut(bone as usize) {
                                *matrix = matrices[bone as usize];
                            }
                        }
                    }
                }
                _ => {}
            }
            tangents[index] = (delta, morph.vertex_offsets.len() + morph.bone_offsets.len());
        }
        let mut cache = vec![None; count];
        let mut visiting = vec![false; count];
        let mut out = Vec::new();
        for key in keys {
            let index = key as usize;
            let (delta, extent) = self.drag_group(index, &tangents, &mut cache, &mut visiting, 0);
            if delta.is_finite() && delta.length_squared() > 1e-10 {
                let weight = self.morph_manager.get_morph_weight(index).clamp(0.0, 1.0);
                out.extend([key as f32, weight, delta.x, delta.y, delta.z, extent as f32]);
            }
        }
        out
    }

    fn drag_group(
        &self,
        index: usize,
        direct: &[(Vec3, usize)],
        cache: &mut [Option<(Vec3, usize)>],
        visiting: &mut [bool],
        depth: usize,
    ) -> (Vec3, usize) {
        let Some(m) = self.morph_manager.get_morph(index) else {
            return (Vec3::ZERO, 0);
        };
        if depth > 16 || visiting[index] {
            return (Vec3::ZERO, 0);
        }
        if m.morph_type != MorphType::Group {
            return direct[index];
        }
        if let Some(value) = cache[index] {
            return value;
        }
        visiting[index] = true;
        let mut delta = Vec3::ZERO;
        let mut extent = 1usize;
        for child in &m.group_offsets {
            if child.influence == 0.0 {
                continue;
            }
            let (motion, size) = self.drag_group(
                child.morph_index as usize,
                direct,
                cache,
                visiting,
                depth + 1,
            );
            delta += child.influence * motion;
            extent = extent.saturating_add(size.max(1));
        }
        visiting[index] = false;
        cache[index] = Some((delta, extent));
        (delta, extent)
    }

    fn drag_bone_transform(&self, mut bone: i32, morph: &Morph, weight: f32, step: f32) -> Mat4 {
        let mut delta = Mat4::IDENTITY;
        for _ in 0..self.bone_manager.bone_count() {
            let Some(link) = self.bone_manager.get_bone(bone as usize) else {
                break;
            };
            for offset in morph
                .bone_offsets
                .iter()
                .filter(|o| o.bone_index == bone as u32)
            {
                let world = link.local_to_world;
                let parent = self
                    .bone_manager
                    .get_global_transform(link.parent_index as usize);
                let mut q = Quat::from_array(offset.rotation.to_array());
                if q.w < 0.0 {
                    q = -q;
                }
                let rotation = |w: f32| (Quat::IDENTITY * (1.0 - w) + q * w).normalize();
                let turn = rotation(weight).inverse() * rotation(weight + step);
                let shift = parent.transform_vector3(offset.translation) * step;
                delta = Mat4::from_translation(shift)
                    * world
                    * Mat4::from_quat(turn)
                    * world.inverse()
                    * delta;
            }
            bone = link.parent_index;
        }
        delta
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{RuntimeVertex, SubMesh};
    use crate::morph::{GroupMorphOffset, VertexMorphOffset};
    use glam::Vec2;

    #[test]
    fn uses_clicked_point_and_follows_geometric_groups_without_changing_weights() {
        let mut model = MmdModel::new();
        model.indices = vec![0, 1, 2];
        model.submeshes.push(SubMesh::new(0, 3, 1));
        for position in [Vec3::ZERO, Vec3::X, Vec3::Y] {
            model.vertices.push(RuntimeVertex {
                position,
                normal: Vec3::Z,
                uv: Vec2::ZERO,
            });
            model.weights.push(VertexWeight::default());
        }
        let mut leaf = Morph::new("edge".into(), MorphType::Vertex);
        leaf.vertex_offsets.push(VertexMorphOffset {
            vertex_index: 1,
            offset: Vec3::Y * 2.0,
        });
        model.morph_manager.add_morph(leaf);
        let mut group = Morph::new("outfit".into(), MorphType::Group);
        group.group_offsets.push(GroupMorphOffset {
            morph_index: 0,
            influence: 0.5,
        });
        model.morph_manager.add_morph(group);
        model.morph_manager.set_morph_weight(0, 0.3);
        let rows = model.triangle_morph_drag(0, 1, [0.25, 0.25, 0.5]);
        let expected = [0.0, 0.3, 0.0, 0.5, 0.0, 1.0, 1.0, 0.0, 0.0, 0.25, 0.0, 2.0];
        assert_eq!(rows.len(), expected.len());
        assert!(rows.iter().zip(expected).all(|(a, b)| (a - b).abs() < 1e-5));
        assert!(model.triangle_morph_drag(0, 1, [1.0, 0.0, 0.0]).is_empty());
        assert!(model.triangle_morph_drag(0, 2, [0.0, 1.0, 0.0]).is_empty());
        assert!(model
            .triangle_morph_drag(0, 1, [f32::NAN, 0.0, 1.0])
            .is_empty());
        assert_eq!(model.morph_manager.get_morph_weight(0), 0.3);
    }
}

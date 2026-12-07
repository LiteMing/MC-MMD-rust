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
    /// All PMX keys influenced by this input, including the input itself.
    pub(crate) fn morph_input_dependencies(&self, index: usize) -> Vec<i32> {
        let mut pending = vec![index];
        let mut seen = std::collections::HashSet::new();
        let mut result = Vec::new();
        while let Some(index) = pending.pop() {
            let Some(morph) = self.morph_manager.get_morph(index) else { continue };
            if !seen.insert(index) { continue }
            result.push(index as i32);
            match morph.morph_type {
                MorphType::Group | MorphType::Flip => pending.extend(morph.group_offsets.iter()
                    .filter(|child| child.influence.is_finite() && child.influence != 0.0)
                    .map(|child| child.morph_index as usize)),
                _ => {}
            }
        }
        result
    }

    pub(super) fn alt_morphs(&self) -> &[bool] {
        self.alt_morphs.get_or_init(|| {
            let count = self.morph_manager.morph_count();
            let mut parents = vec![Vec::new(); count];
            let mut geometry = Vec::new();
            let mut visibility = Vec::new();
            for index in 0..count {
                let morph = self.morph_manager.get_morph(index).unwrap();
                if morph
                    .vertex_offsets
                    .iter()
                    .any(|offset| offset.offset.length_squared() > 1e-10)
                    || !morph.bone_offsets.is_empty()
                {
                    geometry.push(index);
                }
                if morph.material_offsets.iter().any(|offset| {
                    let switches = |alpha: f32| {
                        let end = if offset.operation == 0 {
                            alpha * offset.diffuse.w
                        } else {
                            alpha + offset.diffuse.w
                        };
                        (alpha >= 0.02) != (end >= 0.02)
                    };
                    if offset.material_index == -1 {
                        self.materials
                            .iter()
                            .any(|material| switches(material.diffuse.w))
                    } else {
                        self.materials
                            .get(offset.material_index as usize)
                            .is_some_and(|material| switches(material.diffuse.w))
                    }
                }) {
                    visibility.push(index);
                }
                for child in morph
                    .group_offsets
                    .iter()
                    .filter(|_| morph.morph_type == MorphType::Group)
                {
                    if child.influence.is_finite() && child.influence != 0.0 {
                        if let Some(used_by) = parents.get_mut(child.morph_index as usize) {
                            used_by.push(index);
                        }
                    }
                }
            }
            let expand = |mut queue: Vec<usize>| {
                let mut affected = vec![false; count];
                while let Some(index) = queue.pop() {
                    if !std::mem::replace(&mut affected[index], true) {
                        queue.extend(&parents[index]);
                    }
                }
                affected
            };
            expand(geometry)
                .into_iter()
                .zip(expand(visibility))
                .map(|(geometric, switches_visibility)| geometric && !switches_visibility)
                .collect()
        })
    }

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
        let allowed = self.alt_morphs();
        for key in keys {
            let index = key as usize;
            if !allowed[index] {
                continue;
            }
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
    use crate::model::{MmdMaterial, RuntimeVertex, SubMesh};
    use crate::morph::{GroupMorphOffset, MaterialMorphOffset, VertexMorphOffset};
    use glam::{Vec2, Vec4};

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

    #[test]
    fn an_alpha_switch_cannot_enter_alt_drag_through_geometric_group() {
        let mut model = MmdModel::new();
        model.indices = vec![0, 1, 2];
        model.submeshes.push(SubMesh::new(0, 3, 0));
        model.materials.push(MmdMaterial::default());
        for position in [Vec3::ZERO, Vec3::X, Vec3::Y] {
            model.vertices.push(RuntimeVertex {
                position,
                normal: Vec3::Z,
                uv: Vec2::ZERO,
            });
            model.weights.push(VertexWeight::default());
        }
        let mut pull = Morph::new("Loosen".into(), MorphType::Vertex);
        pull.vertex_offsets.push(VertexMorphOffset {
            vertex_index: 1,
            offset: Vec3::Y,
        });
        model.morph_manager.add_morph(pull);
        let mut hide = Morph::new("Remove".into(), MorphType::Material);
        hide.material_offsets.push(MaterialMorphOffset {
            material_index: 0,
            operation: 0,
            diffuse: Vec4::new(1.0, 1.0, 1.0, 0.0),
            specular: Vec3::ONE,
            specular_strength: 1.0,
            ambient: Vec3::ONE,
            edge_color: Vec4::ONE,
            edge_size: 1.0,
            texture_tint: Vec4::ONE,
            environment_tint: Vec4::ONE,
            toon_tint: Vec4::ONE,
        });
        model.morph_manager.add_morph(hide);
        let mut combined = Morph::new("Remove and loosen".into(), MorphType::Group);
        combined
            .group_offsets
            .extend([0, 1].map(|morph_index| GroupMorphOffset {
                morph_index,
                influence: 1.0,
            }));
        model.morph_manager.add_morph(combined);

        assert_eq!(model.alt_morphs(), &[true, false, false]);
        assert_eq!(model.triangle_morph_drag(0, 0, [0.0, 1.0, 0.0]).len(), 6);
        assert_eq!(model.posed_morph_centers().len(), 5);
    }
}

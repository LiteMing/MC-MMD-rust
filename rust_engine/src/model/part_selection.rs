use std::collections::HashSet;

use super::{MmdModel, VertexWeight};

impl MmdModel {
    /// Per-triangle selection footprint, computed only when the editor selects a morph.
    pub fn morph_triangle_mask(&self, index: usize) -> Vec<i32> {
        let mut mask = vec![0; self.indices.len() / 3];
        let (vertices, materials) = self.morph_selection_parts(index, true);
        for mesh in &self.submeshes {
            let first = mesh.begin_index as usize;
            let end = first.saturating_add(mesh.index_count as usize);
            if let Some(indices) = self.indices.get(first..end) {
                let all = materials.contains(&-1) || materials.contains(&mesh.material_id);
                for (i, tri) in indices.chunks_exact(3).enumerate() {
                    mask[first / 3 + i] = i32::from(all || tri.iter().any(|v| vertices.contains(v)));
                }
            }
        }
        mask
    }

    pub(super) fn morph_selection_parts(&self, index: usize, include_non_geometric: bool) -> (HashSet<u32>, HashSet<i32>) {
        let mut vertices = HashSet::new();
        let mut materials = HashSet::new();
        let mut bones = HashSet::new();
        let mut visited = HashSet::new();
        let mut pending = vec![index];
        while let Some(i) = pending.pop() {
            if !visited.insert(i) { continue; }
            let Some(m) = self.morph_manager.get_morph(i) else { continue };
            vertices.extend(m.vertex_offsets.iter().map(|v| v.vertex_index));
            if include_non_geometric {
                vertices.extend(m.uv_offsets.iter().map(|v| v.vertex_index));
                materials.extend(m.material_offsets.iter().map(|v| v.material_index));
            }
            bones.extend(m.bone_offsets.iter().map(|b| b.bone_index as usize));
            pending.extend(m.group_offsets.iter().filter(|g| g.influence != 0.0).map(|g| g.morph_index as usize));
        }
        if !bones.is_empty() {
            let mut children = vec![Vec::new(); self.bone_manager.bone_count()];
            for i in 0..children.len() {
                if let Some(b) = self.bone_manager.get_bone(i) {
                    if let Some(siblings) = children.get_mut(b.parent_index as usize) { siblings.push(i); }
                }
            }
            let mut queue: Vec<_> = bones.iter().copied().collect();
            while let Some(i) = queue.pop() {
                if let Some(descendants) = children.get(i) {
                    for &child in descendants { if bones.insert(child) { queue.push(child); } }
                }
            }
            let hit = |bone: i32, weight: f32| weight > 0.0 && bones.contains(&(bone as usize));
            for (i, w) in self.weights.iter().enumerate() {
                let affected = match w {
                    VertexWeight::Bdef1 { bone } => hit(*bone, 1.0),
                    VertexWeight::Bdef2 { bones, weight } | VertexWeight::Sdef { bones, weight, .. } =>
                        hit(bones[0], *weight) || hit(bones[1], 1.0 - weight),
                    VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } =>
                        bones.iter().zip(weights).any(|(&b, &w)| hit(b,w)),
                };
                if affected { vertices.insert(i as u32); }
            }
        }
        (vertices, materials)
    }

    /// All editable morphs which can affect this rendered triangle, in PMX order.
    pub fn triangle_morphs(&self, first_index: usize, material: i32) -> Vec<i32> {
        let Some(mesh) = self.submeshes.iter().find(|s| {
            let start = s.begin_index as usize;
            s.material_id == material
                && first_index >= start
                && (first_index - start) % 3 == 0
                && first_index + 3 <= start + s.index_count as usize
        }) else {
            return Vec::new();
        };
        let Some(vertices) = self.indices.get(first_index..first_index + 3) else {
            return Vec::new();
        };
        let mut bones = HashSet::new();
        let mut add_bone = |mut index: i32, weight: f32| {
            if weight <= 0.0 {
                return;
            }
            while let Some(bone) = self.bone_manager.get_bone(index as usize) {
                if !bones.insert(index as u32) {
                    break;
                }
                index = bone.parent_index;
            }
        };
        for &vertex in vertices {
            match self.weights.get(vertex as usize) {
                Some(VertexWeight::Bdef1 { bone }) => add_bone(*bone, 1.0),
                Some(
                    VertexWeight::Bdef2 { bones, weight }
                    | VertexWeight::Sdef { bones, weight, .. },
                ) => {
                    add_bone(bones[0], *weight);
                    add_bone(bones[1], 1.0 - weight);
                }
                Some(
                    VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights },
                ) => {
                    for (&bone, &weight) in bones.iter().zip(weights) {
                        add_bone(bone, weight);
                    }
                }
                None => {}
            }
        }
        let count = self.morph_manager.morph_count();
        let mut parents = vec![Vec::new(); count];
        let mut affected = vec![false; count];
        let mut queue = Vec::new();
        for (i, hit) in affected.iter_mut().enumerate() {
            let m = self.morph_manager.get_morph(i).unwrap();
            *hit = m
                .vertex_offsets
                .iter()
                .any(|o| vertices.contains(&o.vertex_index))
                || m.uv_offsets
                    .iter()
                    .any(|o| vertices.contains(&o.vertex_index))
                || m.bone_offsets.iter().any(|o| bones.contains(&o.bone_index))
                || m.material_offsets
                    .iter()
                    .any(|o| o.material_index == -1 || o.material_index == mesh.material_id);
            if *hit {
                queue.push(i);
            }
            for o in &m.group_offsets {
                if o.influence != 0.0 {
                    if let Some(p) = parents.get_mut(o.morph_index as usize) {
                        p.push(i);
                    }
                }
            }
        }
        // Group/flip morphs can nest and malformed files can contain cycles.
        while let Some(child) = queue.pop() {
            for &parent in &parents[child] {
                if !affected[parent] {
                    affected[parent] = true;
                    queue.push(parent);
                }
            }
        }
        affected
            .iter()
            .enumerate()
            .filter_map(|(i, &hit)| hit.then_some(i as i32))
            .collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::SubMesh;
    use crate::morph::{GroupMorphOffset, Morph, MorphType, VertexMorphOffset};

    #[test]
    fn picks_only_the_hit_triangle_and_its_nested_groups_even_with_a_cycle() {
        let mut model = MmdModel::new();
        model.indices = vec![0, 1, 2, 3, 4, 5];
        model.submeshes.push(SubMesh::new(0, 6, 3));
        for index in [0, 5] {
            let mut morph = Morph::new(format!("vertex {index}"), MorphType::Vertex);
            morph.vertex_offsets.push(VertexMorphOffset {
                vertex_index: index,
                offset: glam::Vec3::X,
            });
            model.morph_manager.add_morph(morph);
        }
        for refs in [vec![0, 3], vec![2]] {
            let mut group = Morph::new("group".into(), MorphType::Group);
            group.group_offsets = refs
                .into_iter()
                .map(|morph_index| GroupMorphOffset {
                    morph_index,
                    influence: 1.0,
                })
                .collect();
            model.morph_manager.add_morph(group);
        }
        assert_eq!(model.triangle_morphs(0, 3), vec![0, 2, 3]);
        assert_eq!(model.triangle_morphs(3, 3), vec![1]);
        assert_eq!(model.morph_triangle_mask(2), vec![1, 0]);
        assert_eq!(model.morph_triangle_mask(1), vec![0, 1]);
        assert!(model.triangle_morphs(0, 1).is_empty());
        assert!(model.triangle_morphs(1, 3).is_empty());
    }
}

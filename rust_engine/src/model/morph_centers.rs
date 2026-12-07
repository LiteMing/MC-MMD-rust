use std::collections::HashMap;

use glam::Vec3;

use super::{runtime::compute_vertex_skinning, MmdModel};
use crate::morph::MorphType;

struct Triangle {
    mesh: usize,
    vertices: [u32; 3],
    center: Vec3,
    area: f32,
}

struct Anchor {
    morph: usize,
    mesh: usize,
    vertices: [u32; 3],
}

pub(super) struct MorphCenters {
    anchors: Vec<Anchor>,
    offsets: HashMap<u32, Vec<(usize, Vec3)>>,
}

impl MorphCenters {
    fn build(model: &MmdModel) -> Self {
        let mut anchors = Vec::new();
        let mut offsets = HashMap::<u32, Vec<(usize, Vec3)>>::new();
        let mut triangles = Vec::with_capacity(model.indices.len() / 3);
        let mut vertex_triangles = vec![Vec::new(); model.vertices.len()];
        let mut mesh_ranges = Vec::with_capacity(model.submeshes.len());
        for (mesh, submesh) in model.submeshes.iter().enumerate() {
            let start = triangles.len();
            let first = submesh.begin_index as usize;
            let end = first + submesh.index_count as usize;
            for vertices in model
                .indices
                .get(first..end)
                .unwrap_or_default()
                .chunks_exact(3)
            {
                let vertices = [vertices[0], vertices[1], vertices[2]];
                let [Some(a), Some(b), Some(c)] =
                    vertices.map(|i| model.vertices.get(i as usize).map(|vertex| vertex.position))
                else {
                    continue;
                };
                let area = (b - a).cross(c - a).length();
                if area.is_finite() && area > 0.0 {
                    for vertex in vertices {
                        vertex_triangles[vertex as usize].push(triangles.len());
                    }
                    triangles.push(Triangle {
                        mesh,
                        vertices,
                        center: (a + b + c) / 3.0,
                        area,
                    });
                }
            }
            mesh_ranges.push((submesh.material_id, start..triangles.len()));
        }
        let mut visited = vec![usize::MAX; triangles.len()];
        let mut affected = Vec::new();
        for index in 0..model.morph_manager.morph_count() {
            let (vertices, materials) = model.morph_selection_parts(index);
            let vertex_faces = vertices
                .iter()
                .filter_map(|&v| vertex_triangles.get(v as usize))
                .flatten()
                .copied();
            let material_faces = mesh_ranges
                .iter()
                .filter(|(material, _)| materials.contains(&-1) || materials.contains(material))
                .flat_map(|(_, range)| range.clone());
            affected.clear();
            for triangle in vertex_faces.chain(material_faces) {
                if visited[triangle] != index {
                    visited[triangle] = index;
                    affected.push(triangle);
                }
            }
            affected.sort_unstable();
            let (sum, area) = affected
                .iter()
                .fold((Vec3::ZERO, 0.0), |(sum, total), &id| {
                    let triangle = &triangles[id];
                    (sum + triangle.center * triangle.area, total + triangle.area)
                });
            if area == 0.0 {
                continue;
            }
            let center = sum / area;
            if let Some(triangle) = affected.iter().map(|&id| &triangles[id]).min_by(|a, b| {
                a.center
                    .distance_squared(center)
                    .total_cmp(&b.center.distance_squared(center))
            }) {
                anchors.push(Anchor {
                    morph: index,
                    mesh: triangle.mesh,
                    vertices: triangle.vertices,
                });
                for vertex in triangle.vertices {
                    offsets.entry(vertex).or_default();
                }
            }
        }
        for index in 0..model.morph_manager.morph_count() {
            let morph = model.morph_manager.get_morph(index).unwrap();
            if morph.morph_type == MorphType::Vertex {
                for offset in &morph.vertex_offsets {
                    if let Some(samples) = offsets.get_mut(&offset.vertex_index) {
                        samples.push((index, offset.offset));
                    }
                }
            }
        }
        Self { anchors, offsets }
    }
}

impl MmdModel {
    /// One surface anchor per morph, evaluated with the current vertex weights and posed bones.
    pub(crate) fn posed_morph_centers(&mut self) -> Vec<f32> {
        if self.is_vrm() {
            return Vec::new();
        }
        if self.morph_centers.is_none() {
            self.morph_centers = Some(MorphCenters::build(self));
        }
        let centers = self.morph_centers.as_ref().unwrap();
        let mut result = Vec::with_capacity(centers.anchors.len() * 5);
        let mut effective = vec![0.0; self.morph_manager.morph_count()];
        self.morph_manager
            .compute_effective_weights_into(&mut effective);
        let bones = self.bone_manager.get_skinning_matrices();
        for anchor in &centers.anchors {
            let point = anchor
                .vertices
                .into_iter()
                .map(|index| {
                    let v = &self.vertices[index as usize];
                    let position = centers.offsets[&index]
                        .iter()
                        .fold(v.position, |position, (morph, offset)| {
                            position + *offset * effective[*morph]
                        });
                    self.weights.get(index as usize).map_or(position, |weight| {
                        compute_vertex_skinning(position, v.normal, weight, bones).0
                    })
                })
                .sum::<Vec3>()
                / 3.0;
            if point.is_finite() {
                result.extend([
                    anchor.morph as f32,
                    anchor.mesh as f32,
                    point.x,
                    point.y,
                    point.z,
                ]);
            }
        }
        result
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::{
        model::{RuntimeVertex, SubMesh, VertexWeight},
        morph::{GroupMorphOffset, Morph, VertexMorphOffset},
    };

    #[test]
    fn centers_follow_the_affected_surface_and_group_weights() {
        let mut model = MmdModel::new();
        model.indices = vec![0, 1, 2, 3, 4, 5];
        model.submeshes = vec![SubMesh::new(0, 3, 0), SubMesh::new(3, 3, 1)];
        for position in [
            Vec3::ZERO,
            Vec3::X,
            Vec3::Y,
            Vec3::Z,
            Vec3::X + Vec3::Z,
            Vec3::Y + Vec3::Z,
        ] {
            model.vertices.push(RuntimeVertex {
                position,
                normal: Vec3::Z,
                uv: glam::Vec2::ZERO,
            });
            model.weights.push(VertexWeight::default());
        }
        let mut vertex = Morph::new("hem".into(), MorphType::Vertex);
        vertex.vertex_offsets.push(VertexMorphOffset {
            vertex_index: 3,
            offset: Vec3::Y * 6.0,
        });
        model.morph_manager.add_morph(vertex);
        let mut group = Morph::new("layer".into(), MorphType::Group);
        group.group_offsets.push(GroupMorphOffset {
            morph_index: 0,
            influence: 1.0,
        });
        model.morph_manager.add_morph(group);
        model
            .morph_manager
            .add_morph(Morph::new("empty".into(), MorphType::Vertex));

        let rest = model.posed_morph_centers();
        assert_eq!(rest.len(), 10);
        assert_eq!([rest[0], rest[1], rest[5], rest[6]], [0.0, 1.0, 1.0, 1.0]);
        assert_eq!(&rest[2..5], &rest[7..10]);
        assert_eq!(rest[4], 1.0);

        model.morph_manager.set_morph_weight(1, 0.5);
        let posed = model.posed_morph_centers();
        assert!((posed[3] - rest[3] - 1.0).abs() < 1e-6);
        assert_eq!(&posed[2..5], &posed[7..10]);
    }
}

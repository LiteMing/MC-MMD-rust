use crate::physics::breast_physics::is_breast_rigid_body_name;
use crate::skeleton::BoneManager;
use mmd::pmx::joint::Joint;
use mmd::pmx::rigid_body::{RigidBody, RigidBodyMode};
use std::collections::HashSet;

use super::bone_mapping::{mmd_to_vrm_bone_name, vrm_to_mmd_bone_name};

/// PMX cloth-bone topology shared by drawing and physics.
#[derive(Default)]
pub(crate) struct ArrangementRig {
    movable: Vec<bool>,
    seams: Vec<Vec<usize>>,
}

impl ArrangementRig {
    pub(crate) fn build(
        bones: &BoneManager,
        bodies: &[RigidBody],
        joints: &[Joint],
        excluded: &HashSet<usize>,
    ) -> Self {
        if bodies.is_empty() {
            return Self::default();
        }

        let bone_count = bones.bone_count();
        let mut movable = vec![false; bone_count];
        let mut blocked: Vec<bool> = (0..bone_count)
            .map(|bone| {
                excluded.contains(&bone)
                    || bones.bone_name(bone).is_some_and(|name| {
                        mmd_to_vrm_bone_name(name).is_some()
                            || vrm_to_mmd_bone_name(name) != name
                            || is_breast_rigid_body_name(name)
                    })
            })
            .collect();

        for body in bodies {
            let bone = body.bone_index as usize;
            if bone >= bone_count {
                continue;
            }
            if body.mode == RigidBodyMode::Dynamic
                && !is_breast_rigid_body_name(&body.local_name)
                && !is_breast_rigid_body_name(&body.universal_name)
            {
                movable[bone] = true;
            } else {
                blocked[bone] = true;
            }
        }

        let mut pending = Vec::new();
        for bone in 0..bone_count {
            movable[bone] &= !blocked[bone];
            if movable[bone] {
                pending.push(bone);
            }
        }
        // An unbound cloth tip follows the authored bone hierarchy.
        while let Some(bone) = pending.pop() {
            for &child in bones.children(bone) {
                if !blocked[child] && !movable[child] {
                    movable[child] = true;
                    pending.push(child);
                }
            }
        }

        let mut seams = vec![Vec::new(); bone_count];
        let body_bone = |index: i32| {
            let body = bodies.get(index as usize)?;
            let bone = body.bone_index as usize;
            movable.get(bone).copied().unwrap_or(false).then_some(bone)
        };
        for joint in joints {
            let (Some(a), Some(b)) = (
                body_bone(joint.rigid_body_a_index),
                body_bone(joint.rigid_body_b_index),
            ) else {
                continue;
            };
            if a != b && bones.parent_index(a) != b as i32 && bones.parent_index(b) != a as i32 {
                seams[a].push(b);
                seams[b].push(a);
            }
        }
        for neighbors in &mut seams {
            neighbors.sort_unstable();
            neighbors.dedup();
        }
        Self { movable, seams }
    }

    pub(crate) fn movable(&self, bone: usize) -> bool {
        self.movable.get(bone).copied().unwrap_or(false)
    }

    pub(crate) fn seams(&self, bone: usize) -> &[usize] {
        self.seams.get(bone).map(Vec::as_slice).unwrap_or_default()
    }

    pub(crate) fn memory_usage(&self) -> u64 {
        (self.movable.capacity()
            + self.seams.capacity() * size_of::<Vec<usize>>()
            + self.seams.iter().map(Vec::capacity).sum::<usize>() * size_of::<usize>())
            as u64
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;
    use mmd::pmx::{joint::JointType, rigid_body::RigidBodyShape};

    fn body(bone_index: i32, mode: RigidBodyMode, name: &str) -> RigidBody {
        RigidBody {
            local_name: name.into(),
            universal_name: String::new(),
            bone_index,
            group: 0,
            un_collision_group_flag: u16::MAX,
            shape: RigidBodyShape::Sphere,
            size: [0.2; 3],
            position: [0.0; 3],
            rotation: [0.0; 3],
            mass: 1.0,
            move_attenuation: 0.0,
            rotation_attenuation: 0.0,
            repulsion: 0.0,
            friction: 0.0,
            mode,
        }
    }

    fn joint(a: i32, b: i32) -> Joint {
        Joint {
            local_name: String::new(),
            universal_name: String::new(),
            type_: JointType::Spring6DOF,
            rigid_body_a_index: a,
            rigid_body_b_index: b,
            position: [0.0; 3],
            rotation: [0.0; 3],
            position_min: [0.0; 3],
            position_max: [0.0; 3],
            rotation_min: [-0.2; 3],
            rotation_max: [0.2; 3],
            position_spring: [0.0; 3],
            rotation_spring: [0.0; 3],
        }
    }

    #[test]
    fn long_pulls_move_the_common_sleeve_branch_but_respect_anchors_and_saved_locks() {
        use crate::model::Arrangement;
        use glam::{Mat4, Vec3};

        let mut bones = BoneManager::new();
        for (name, parent, location) in [
            ("arm", -1, Vec3::ZERO),
            ("cuff", 0, Vec3::X),
            ("strip joint", 1, Vec3::X * 2.0),
            ("tip", 2, Vec3::X * 3.0),
            ("other panel", 1, Vec3::new(2.0, 0.5, 0.0)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = location;
            bones.add_bone(bone);
        }
        bones.build_hierarchy();
        let bodies: Vec<_> = (1..5)
            .map(|i| body(i, RigidBodyMode::Dynamic, "fabric"))
            .collect();
        let rig = ArrangementRig::build(&bones, &bodies, &[joint(2, 3)], &HashSet::new());
        let base: Vec<_> = (0..5).map(|i| bones.get_global_transform(i)).collect();
        let solve = |drag: f32, previous: &[Arrangement]| {
            let mut data = [0.0; Arrangement::STRIDE];
            data[1] = drag;
            let edit = Arrangement::new(3, &data, 16).unwrap();
            let mut pose = base.clone();
            edit.apply_to_rig(
                &bones,
                &mut pose,
                &mut Vec::new(),
                None,
                false,
                &rig,
                previous,
            );
            pose
        };
        let short = solve(0.08, &[]);
        let long = solve(4.0, &[]);
        let shift = |pose: &[Mat4], i: usize| {
            pose[i]
                .w_axis
                .truncate()
                .distance(base[i].w_axis.truncate())
        };
        assert!(shift(&short, 3) > 0.07);
        assert!(shift(&short, 1) < 0.001 && shift(&short, 4) < 0.001);
        assert!(shift(&long, 2) > 0.1 && shift(&long, 4) > 0.1);
        assert_eq!(long[0], base[0]);
        for (i, parent) in [(1usize, 0usize), (2, 1), (3, 2), (4, 1)] {
            let length = |pose: &[Mat4]| {
                pose[i]
                    .w_axis
                    .truncate()
                    .distance(pose[parent].w_axis.truncate())
            };
            assert!((length(&base) - length(&long)).abs() < 1e-5);
        }
        let mut data = [0.0; Arrangement::STRIDE];
        data[3..6].copy_from_slice(&base[4].w_axis.truncate().to_array());
        let lock = Arrangement::new(4, &data, 2).unwrap();
        let pinned = solve(4.0, &[lock]);
        assert_eq!(pinned[4], base[4]);
        assert!(shift(&pinned, 3) > 0.1);
    }

    #[test]
    fn identifies_the_cloth_graph_and_filters_seam_edges() {
        let mut bones = BoneManager::new();
        for (name, parent) in [
            ("左肩", -1),
            ("sleeve root", 0),
            ("sleeve hem", 1),
            ("second panel", 1),
            ("unbound hem tip", 2),
            ("胸揺れ", 1),
            ("excluded panel", 1),
            ("excluded tip", 6),
            ("mixed body", 1),
            ("mixed tip", 8),
            ("bone-following rotation", 1),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bones.add_bone(bone);
        }
        bones.build_hierarchy();
        let bodies = [
            body(0, RigidBodyMode::Dynamic, "shoulder"),
            body(1, RigidBodyMode::Dynamic, "root"),
            body(2, RigidBodyMode::Dynamic, "hem"),
            body(3, RigidBodyMode::Dynamic, "panel"),
            body(5, RigidBodyMode::Dynamic, "breast"),
            body(6, RigidBodyMode::Dynamic, "excluded"),
            body(8, RigidBodyMode::Dynamic, "dynamic"),
            body(8, RigidBodyMode::Static, "static"),
            body(10, RigidBodyMode::DynamicWithBonePosition, "mode 2"),
        ];
        let joints = [
            joint(0, 2),
            joint(1, 2),
            joint(2, 2),
            joint(2, 3),
            joint(3, 2),
            joint(2, 4),
            joint(2, 5),
            joint(2, 6),
            joint(2, 7),
            joint(2, 8),
            joint(2, -1),
        ];
        let rig = ArrangementRig::build(&bones, &bodies, &joints, &HashSet::from([6]));
        assert_eq!(
            (0..11)
                .filter(|&bone| rig.movable(bone))
                .collect::<Vec<_>>(),
            vec![1, 2, 3, 4]
        );
        assert_eq!(rig.seams(2), &[3]);
        assert_eq!(rig.seams(3), &[2]);
        assert!(rig.seams(1).is_empty());
        assert!(rig.seams(99).is_empty());
        assert!(!rig.movable(99));
    }
}

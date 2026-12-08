use super::arrangement_rig::ArrangementRig;
use crate::physics::MMDPhysics;
use crate::skeleton::BoneManager;
use glam::{Mat4, Quat, Vec3};

#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct Arrangement {
    pub bone: usize,
    offset: Vec3,
    stretch: bool,
    linked: bool,
    position: Option<Vec3>,
    direction: Option<Quat>,
    pub collision: bool,
    patch_radius: f32,
    sphere_radius: f32,
    hit: Vec3,
}

impl Arrangement {
    pub const STRIDE: usize = 15;

    pub(crate) fn scaled_offset(mut self, scale: f32) -> Self {
        self.offset *= scale.clamp(0.0, 1.0);
        self
    }

    pub(crate) fn offset_length_squared(&self) -> f32 {
        self.offset.length_squared()
    }

    pub(crate) fn stretches(&self) -> bool {
        self.stretch
    }

    pub fn new(bone: usize, values: &[f32; Self::STRIDE], flags: i32) -> Option<Self> {
        let offset = Vec3::from_slice(values);
        let position = (flags & 2 != 0).then(|| Vec3::from_slice(&values[3..]));
        let direction =
            (flags & 4 != 0).then(|| Quat::from_array(values[6..10].try_into().unwrap()));
        let hit = Vec3::from_slice(&values[12..]);
        if !offset.is_finite()
            || position.is_some_and(|value| !value.is_finite())
            || direction.is_some_and(|value| {
                let length = value.length_squared();
                !length.is_finite() || length < 1e-8
            })
            || !values[10].is_finite()
            || !values[11].is_finite()
            || !hit.is_finite()
        {
            return None;
        }
        Some(Self {
            bone,
            offset: offset.clamp_length_max(if flags & 17 == 16 { 32.0 } else { 6.0 }),
            linked: flags & 16 != 0,
            stretch: flags & 1 != 0,
            position,
            direction: direction.map(Quat::normalize),
            collision: flags & 8 != 0,
            patch_radius: values[10].clamp(0.0, 24.0),
            sphere_radius: values[11].clamp(0.0, 24.0),
            hit,
        })
    }

    pub fn apply_to_rig(
        &self,
        bones: &BoneManager,
        pose: &mut [Mat4],
        affected: &mut Vec<usize>,
        physics: Option<&MMDPhysics>,
        keep_dynamic_descendants: bool,
        rig: &ArrangementRig,
        previous: &[Arrangement],
    ) {
        if !self.linked || self.stretch || !rig.movable(self.bone) {
            let local = Self {
                offset: self.offset.clamp_length_max(6.0),
                ..*self
            };
            local.apply(bones, pose, affected, physics, keep_dynamic_descendants);
            return;
        }

        let selected = pose[self.bone];
        let contact_local = if self.position.is_some() {
            Vec3::ZERO
        } else {
            self.hit
        };
        let origin = selected.transform_point3(contact_local);
        let target = self
            .position
            .unwrap_or_else(|| origin + selected.transform_vector3(self.offset));
        let mut links = Vec::new();
        let mut link = self.bone;
        // CCD only turns links on the garment side of its attachment. A rotation of a
        // common link also carries the other strips sewn into that part of the sleeve.
        while rig.movable(link) && links.len() < 12 {
            let Ok(parent) = usize::try_from(bones.parent_index(link)) else {
                break;
            };
            if Self::carries_lock(link, previous, bones) {
                break;
            }
            links.push((link, parent));
            link = parent;
        }
        if links.is_empty() {
            return;
        }
        let length = selected
            .w_axis
            .truncate()
            .distance(pose[links[0].1].w_axis.truncate());
        let slack = (0.12 * length).max(0.005);

        // Use the undisturbed pose of this stroke, so an inherited movement of a
        // neighbouring strip is never applied a second time.
        let mut neighbors = Vec::new();
        for &neighbor in rig
            .seams(self.bone)
            .iter()
            .chain(bones.children(self.bone))
            .chain(bones.children(links[0].1))
        {
            if !rig.movable(neighbor)
                || links.iter().any(|&(bone, _)| bone == neighbor)
                || neighbors.iter().any(|&(bone, _, _)| bone == neighbor)
                || Self::carries_lock(neighbor, previous, bones)
                || Self::descends_from(self.bone, neighbor, bones)
            {
                continue;
            }
            let point = pose[neighbor].w_axis.truncate();
            let distance = origin.distance(point);
            let brush = if self.patch_radius > 0.0 {
                (1.0 - distance / self.patch_radius).clamp(0.0, 1.0)
            } else {
                0.0
            };
            if brush > 0.0 || rig.seams(self.bone).contains(&neighbor) {
                neighbors.push((neighbor, point, brush * brush));
            }
        }

        let mut local_excess = 0.0;
        for (index, &(bone, parent)) in links.iter().enumerate() {
            let contact = pose[self.bone].transform_point3(contact_local);
            let residual = target - contact;
            let remaining = residual.length();
            if index == 1 {
                local_excess = (remaining - slack).max(0.0);
            }
            if index != 0 && remaining <= slack {
                break;
            }
            let goal = if index == 0 {
                target
            } else {
                target - residual * (slack / remaining)
            };
            let angle_limit = if index == 0 {
                65f32.to_radians()
            } else {
                32f32.to_radians()
            };
            self.rotate_link(
                bone,
                parent,
                contact,
                goal,
                angle_limit,
                bones,
                pose,
                affected,
                physics,
                rig,
            );
        }
        if links.len() == 1 {
            local_excess =
                (target.distance(pose[self.bone].transform_point3(contact_local)) - slack).max(0.0);
        }

        let contact = pose[self.bone].transform_point3(contact_local);
        let travel = contact - origin;
        for (bone, before, brush) in neighbors {
            let Ok(parent) = usize::try_from(bones.parent_index(bone)) else {
                continue;
            };
            let current = pose[bone].w_axis.truncate();
            let gap = contact - current;
            let distance = gap.length();
            // A transverse joint only transfers tension once its original separation
            // has been used. A wider brush can pick the adjacent strip up sooner.
            let taut = (distance - before.distance(origin) - slack).clamp(0.0, local_excess);
            let mut goal = current + gap.normalize_or_zero() * taut;
            if brush > 0.0 {
                goal = goal.lerp(before + travel, brush * 0.35);
            }
            self.rotate_link(
                bone,
                parent,
                current,
                goal,
                32f32.to_radians(),
                bones,
                pose,
                affected,
                physics,
                rig,
            );
        }

        if self.direction.is_some() {
            let lock = Self {
                offset: Vec3::ZERO,
                position: None,
                ..*self
            };
            lock.apply_to_bone(bones, pose, affected, physics, false, None, Some(rig));
        }
    }

    fn descends_from(mut bone: usize, ancestor: usize, bones: &BoneManager) -> bool {
        for _ in 0..bones.bone_count() {
            if bone == ancestor {
                return true;
            }
            let Ok(parent) = usize::try_from(bones.parent_index(bone)) else {
                break;
            };
            bone = parent;
        }
        false
    }

    fn carries_lock(bone: usize, previous: &[Arrangement], bones: &BoneManager) -> bool {
        previous.iter().any(|edit| {
            (edit.position.is_some() || edit.direction.is_some())
                && Self::descends_from(edit.bone, bone, bones)
        })
    }

    fn rotate_link(
        &self,
        bone: usize,
        parent: usize,
        contact: Vec3,
        goal: Vec3,
        limit: f32,
        bones: &BoneManager,
        pose: &mut [Mat4],
        affected: &mut Vec<usize>,
        physics: Option<&MMDPhysics>,
        rig: &ArrangementRig,
    ) {
        if contact.distance_squared(goal) < 1e-10 {
            return;
        }
        let pivot = pose[parent].w_axis.truncate();
        let (Some(from), Some(to)) = (
            (contact - pivot).try_normalize(),
            (goal - pivot).try_normalize(),
        ) else {
            return;
        };
        let arc = Quat::from_rotation_arc(from, to);
        let angle = arc.angle_between(Quat::IDENTITY);
        let swing = if angle > limit {
            Quat::IDENTITY.slerp(arc, limit / angle)
        } else {
            arc
        };
        let link = Self {
            bone,
            offset: Vec3::ZERO,
            position: None,
            direction: None,
            hit: pose[bone].inverse().transform_point3(contact),
            ..*self
        };
        link.apply_to_bone(
            bones,
            pose,
            affected,
            physics,
            false,
            Some(swing),
            Some(rig),
        );
    }

    pub fn apply(
        &self,
        bones: &BoneManager,
        pose: &mut [Mat4],
        affected: &mut Vec<usize>,
        physics: Option<&MMDPhysics>,
        keep_dynamic_descendants: bool,
    ) {
        if self.patch_radius > 0.0 && self.offset != Vec3::ZERO {
            let anchor = pose[self.bone];
            let hit = anchor.transform_point3(self.hit);
            let pull = anchor.transform_vector3(self.offset);
            let siblings = usize::try_from(bones.parent_index(self.bone))
                .ok()
                .filter(|&parent| bones.parent_index(parent) >= 0)
                .map_or(&[][..], |parent| bones.children(parent));
            for &neighbor in bones.children(self.bone).iter().chain(siblings) {
                if neighbor == self.bone {
                    continue;
                }
                let transform = pose[neighbor];
                let distance = transform.w_axis.truncate().distance(hit);
                let influence = (1.0 - distance / self.patch_radius).max(0.0);
                if influence == 0.0 {
                    continue;
                }
                let adjacent = Self {
                    bone: neighbor,
                    offset: transform.inverse().transform_vector3(pull)
                        * (0.35 * influence * influence),
                    position: None,
                    direction: None,
                    hit: transform.inverse().transform_point3(hit),
                    ..*self
                };
                adjacent.apply_to_bone(
                    bones,
                    pose,
                    affected,
                    physics,
                    keep_dynamic_descendants,
                    None,
                    None,
                );
            }
        }
        self.apply_to_bone(
            bones,
            pose,
            affected,
            physics,
            keep_dynamic_descendants,
            None,
            None,
        );
    }

    fn apply_to_bone(
        &self,
        bones: &BoneManager,
        pose: &mut [Mat4],
        affected: &mut Vec<usize>,
        physics: Option<&MMDPhysics>,
        keep_dynamic_descendants: bool,
        requested_swing: Option<Quat>,
        rig: Option<&ArrangementRig>,
    ) {
        let initial = pose[self.bone];
        let (scale, initial_rotation, initial_position) = initial.to_scale_rotation_translation();
        let parent = usize::try_from(bones.parent_index(self.bone))
            .ok()
            .and_then(|i| pose.get(i))
            .copied();
        let pivot = parent.map(|parent| parent.w_axis.truncate());
        let segment = pivot
            .map(|pivot| initial_position - pivot)
            .unwrap_or(Vec3::ZERO);
        let length = segment.length();
        let rigid_segment = pivot.is_some() && !self.stretch;
        let desired_position = self
            .position
            .unwrap_or_else(|| initial_position + initial.transform_vector3(self.offset));
        let desired_direction = pivot
            .map(|pivot| {
                (desired_position - pivot)
                    .try_normalize()
                    .unwrap_or(segment.normalize_or_zero())
            })
            .unwrap_or(Vec3::ZERO);
        let swing = if let Some(rotation) = requested_swing {
            rotation
        } else if rigid_segment && length > 1e-6 {
            Quat::from_rotation_arc(segment / length, desired_direction)
        } else {
            Quat::IDENTITY
        };
        let frozen_rotation = self.direction.map(|rotation| {
            parent
                .map(|parent| parent.to_scale_rotation_translation().1 * rotation)
                .unwrap_or(rotation)
        });
        let transform_at = |fraction: f32| {
            let swing_at = Quat::IDENTITY.slerp(swing, fraction);
            let position = if let Some(pivot) = pivot.filter(|_| rigid_segment) {
                pivot + swing_at * segment
            } else {
                initial_position.lerp(desired_position, fraction)
            };
            let rotation = frozen_rotation
                .map(|rotation| initial_rotation.slerp(rotation, fraction))
                .unwrap_or(swing_at * initial_rotation);
            Mat4::from_scale_rotation_translation(scale, rotation, position)
        };
        let target = transform_at(1.0);
        if target.abs_diff_eq(initial, 1e-6) {
            return;
        }

        affected.clear();
        affected.push(self.bone);
        let mut cursor = 0;
        while let Some(&bone) = affected.get(cursor) {
            affected.extend(bones.children(bone).iter().copied().filter(|&child| {
                rig.is_none_or(|rig| rig.movable(child))
                    && (!keep_dynamic_descendants
                        || !physics.is_some_and(|physics| {
                            physics.get_dynamic_bone_indices().contains(&child)
                        }))
            }));
            cursor += 1;
        }
        let inverse = initial.inverse();
        let delta =
            if let Some(physics) = physics.filter(|_| self.collision && self.sphere_radius > 0.0) {
                let origin = initial.transform_point3(self.hit);
                let angle = swing.angle_between(Quat::IDENTITY);
                let angular_travel = frozen_rotation
                    .map_or(angle, |rotation| rotation.angle_between(initial_rotation));
                let linear_travel = if rigid_segment {
                    length * angle
                } else {
                    desired_position.distance(initial_position)
                };
                let travel = linear_travel + angular_travel * origin.distance(initial_position);
                let colliders = physics.arrangement_colliders(
                    pose,
                    affected,
                    self.bone,
                    origin,
                    self.sphere_radius,
                    travel,
                );
                let clear = |fraction: f32| {
                    !physics.arrangement_increases_penetration(
                        &colliders,
                        transform_at(fraction).transform_point3(self.hit),
                        self.sphere_radius,
                    )
                };
                // Walk along the arm's arc to reject a pose on the far side of a collider.
                let mut previous = 0.0;
                let mut allowed = 1.0;
                if !colliders.is_empty() {
                    let steps = (travel / self.sphere_radius).ceil().clamp(8.0, 32.0) as usize;
                    for step in 1..=steps {
                        let fraction = step as f32 / steps as f32;
                        if !clear(fraction) {
                            allowed = fraction;
                            for _ in 0..6 {
                                let middle = (previous + allowed) * 0.5;
                                if clear(middle) {
                                    previous = middle;
                                } else {
                                    allowed = middle;
                                }
                            }
                            allowed = previous;
                            break;
                        }
                        previous = fraction;
                    }
                }
                transform_at(allowed) * inverse
            } else {
                target * inverse
            };
        for &bone in affected.iter() {
            pose[bone] = delta * pose[bone];
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::MmdModel;
    use crate::skeleton::BoneLink;
    use mmd::pmx::rigid_body::{RigidBody, RigidBodyMode, RigidBodyShape};

    fn model() -> MmdModel {
        let mut model = MmdModel::new();
        for (name, parent, position) in [
            ("root", -1, Vec3::ZERO),
            ("joint", 0, Vec3::X),
            ("tip", 1, Vec3::X * 2.0),
            ("remote", 0, Vec3::Z),
            ("collider", 0, Vec3::new(1.4, 0.0, 0.0)),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = position;
            model.bone_manager.add_bone(bone);
        }
        model.bone_manager.build_hierarchy();
        model
    }

    fn placement(offset: Vec3, flags: i32) -> Arrangement {
        let [x, y, z] = offset.to_array();
        Arrangement::new(
            1,
            &[
                x, y, z, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0,
            ],
            flags,
        )
        .unwrap()
    }

    fn pose(model: &MmdModel) -> Vec<Mat4> {
        (0..model.bone_manager.bone_count())
            .map(|index| model.bone_manager.get_global_transform(index))
            .collect()
    }

    #[test]
    fn arrangement_preserves_lengths_and_reaches_both_skinning_paths() {
        let mut model = model();
        model.arrangements.push(placement(Vec3::Y, 0));
        let expected = Vec3::new(1.0, 1.0, 0.0).normalize();
        model.tick_animation_no_skinning(0.0);
        let after_gpu = pose(&model);
        assert!(after_gpu[1].w_axis.truncate().abs_diff_eq(expected, 1e-5));
        assert!(after_gpu[2]
            .w_axis
            .truncate()
            .abs_diff_eq(expected * 2.0, 1e-5));
        assert_eq!(after_gpu[3].w_axis.truncate(), Vec3::Z);
        model.tick_animation(0.0);
        assert!(pose(&model)[1].abs_diff_eq(after_gpu[1], 1e-5));
        assert!(model.bone_manager.get_skinning_matrices()[1]
            .transform_point3(Vec3::X)
            .abs_diff_eq(expected, 1e-5));
    }

    #[test]
    fn repeated_bone_edits_retain_their_different_modes() {
        let model = model();
        let mut transforms = pose(&model);
        let mut affected = Vec::new();
        placement(Vec3::Y, 0).apply(
            &model.bone_manager,
            &mut transforms,
            &mut affected,
            None,
            false,
        );
        placement(Vec3::X, 1).apply(
            &model.bone_manager,
            &mut transforms,
            &mut affected,
            None,
            false,
        );
        let expected = Vec3::new(1.0, 1.0, 0.0).normalize() * 2.0;
        assert!(transforms[1].w_axis.truncate().abs_diff_eq(expected, 1e-5));
        assert!(transforms[2]
            .w_axis
            .truncate()
            .abs_diff_eq(expected * 1.5, 1e-5));
    }

    #[test]
    fn frozen_position_and_relative_rotation_are_independent() {
        let model = model();
        let mut transforms = pose(&model);
        let root_motion = Mat4::from_rotation_translation(Quat::from_rotation_x(0.5), Vec3::X);
        for transform in &mut transforms {
            *transform = root_motion * *transform;
        }
        let locked_rotation = Quat::from_rotation_z(0.9);
        let [qx, qy, qz, qw] = locked_rotation.to_array();
        let values = [
            0.0, 0.0, 0.0, 1.0, 3.0, 0.0, qx, qy, qz, qw, 0.0, 0.0, 0.0, 0.0, 0.0,
        ];
        let mut affected = Vec::new();

        let mut position_only = transforms.clone();
        Arrangement::new(1, &values, 2).unwrap().apply(
            &model.bone_manager,
            &mut position_only,
            &mut affected,
            None,
            false,
        );
        assert!(position_only[1]
            .w_axis
            .truncate()
            .abs_diff_eq(Vec3::X + Vec3::Y, 1e-5));

        let mut direction_only = transforms.clone();
        Arrangement::new(1, &values, 4).unwrap().apply(
            &model.bone_manager,
            &mut direction_only,
            &mut affected,
            None,
            false,
        );
        assert!(direction_only[1]
            .w_axis
            .truncate()
            .abs_diff_eq(Vec3::X * 2.0, 1e-5));
        assert!(
            ((root_motion.inverse() * direction_only[1])
                .to_scale_rotation_translation()
                .1
                .dot(locked_rotation)
                .abs()
                - 1.0)
                .abs()
                < 1e-5
        );

        Arrangement::new(1, &values, 7).unwrap().apply(
            &model.bone_manager,
            &mut transforms,
            &mut affected,
            None,
            false,
        );
        assert_eq!(transforms[1].w_axis.truncate(), Vec3::new(1.0, 3.0, 0.0));
        assert!(
            ((root_motion.inverse() * transforms[1])
                .to_scale_rotation_translation()
                .1
                .dot(locked_rotation)
                .abs()
                - 1.0)
                .abs()
                < 1e-5
        );
    }

    #[test]
    fn drag_radius_moves_only_nearby_bones_along_the_same_branch() {
        let model = model();
        let mut affected = Vec::new();
        let mut narrow = pose(&model);
        let mut wide = narrow.clone();
        let mut edit = placement(Vec3::Y, 0);
        edit.hit = Vec3::X;
        edit.apply(&model.bone_manager, &mut narrow, &mut affected, None, false);
        edit.patch_radius = 1.0;
        edit.apply(&model.bone_manager, &mut wide, &mut affected, None, false);
        assert!(wide[1].abs_diff_eq(narrow[1], 1e-5));
        assert!(!wide[2].abs_diff_eq(narrow[2], 1e-5));
        assert_eq!(wide[3], narrow[3]);
        assert!(
            (wide[2]
                .w_axis
                .truncate()
                .distance(wide[1].w_axis.truncate())
                - 1.0)
                .abs()
                < 1e-5
        );
    }

    #[test]
    fn bullet_sphere_radius_limits_the_drag_at_its_contact_point() {
        let model = model();
        let mut physics = MMDPhysics::new().unwrap();
        let initial = pose(&model);
        let collider = RigidBody {
            local_name: "collider".into(),
            universal_name: "collider".into(),
            bone_index: 4,
            group: 0,
            un_collision_group_flag: u16::MAX,
            shape: RigidBodyShape::Sphere,
            size: [0.1; 3],
            position: [1.4, 0.0, 0.0],
            rotation: [0.0; 3],
            mode: RigidBodyMode::Static,
            mass: 0.0,
            move_attenuation: 0.0,
            rotation_attenuation: 0.0,
            repulsion: 0.0,
            friction: 0.0,
        };
        physics.build_physics(&[collider], &[], &initial);
        let mut edit = placement(Vec3::X, 9);
        edit.hit = Vec3::X * 0.05;
        let mut affected = Vec::new();
        let mut apply = |radius| {
            let mut transforms = initial.clone();
            edit.sphere_radius = radius;
            edit.apply(
                &model.bone_manager,
                &mut transforms,
                &mut affected,
                Some(&physics),
                false,
            );
            transforms[1].w_axis.x
        };
        assert!((apply(0.05) - 1.20).abs() < 0.01);
        assert!((apply(0.15) - 1.10).abs() < 0.01);
        assert_eq!(apply(0.0), 2.0);
    }

    #[test]
    fn bullet_drag_respects_both_collision_group_masks() {
        let model = model();
        let initial = pose(&model);
        let body = |bone_index, group, mask, x| RigidBody {
            local_name: format!("body {bone_index}"),
            universal_name: String::new(),
            bone_index,
            group,
            un_collision_group_flag: mask,
            shape: RigidBodyShape::Sphere,
            size: [0.1; 3],
            position: [x, 0.0, 0.0],
            rotation: [0.0; 3],
            mode: RigidBodyMode::Static,
            mass: 0.0,
            move_attenuation: 0.0,
            rotation_attenuation: 0.0,
            repulsion: 0.0,
            friction: 0.0,
        };
        let mut edit = placement(Vec3::X, 9);
        edit.sphere_radius = 0.1;
        for (source_mask, target_mask, expected) in
            [(1 << 2, 1 << 1, 1.2), (0, 1 << 1, 2.0), (1 << 2, 0, 2.0)]
        {
            let mut physics = MMDPhysics::new().unwrap();
            physics.build_physics(
                &[body(1, 1, source_mask, 1.0), body(4, 2, target_mask, 1.4)],
                &[],
                &initial,
            );
            let mut transforms = initial.clone();
            edit.apply(
                &model.bone_manager,
                &mut transforms,
                &mut Vec::new(),
                Some(&physics),
                false,
            );
            assert!((transforms[1].w_axis.x - expected).abs() < 0.01);
        }
    }
}

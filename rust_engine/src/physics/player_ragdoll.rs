use std::collections::HashSet;

use glam::{Mat4, Quat, Vec3};

use super::bullet_ffi::{
    BulletConstraint, BulletRigidBody, BulletShape, BulletWorld, RigidBodyInfo,
};
use crate::skeleton::BoneManager;

const BODY_GROUP: i32 = 1;
const SCENE_GROUP: i32 = 2;
pub const MAX_SCENE_BOXES: usize = 64;

struct Segment {
    bone: usize,
    bone_from_body: Mat4,
    body: BulletRigidBody,
    _shape: BulletShape,
}

struct SceneBox {
    body: BulletRigidBody,
    _shape: BulletShape,
}

pub(crate) struct PlayerRagdoll {
    constraints: Vec<BulletConstraint>,
    segments: Vec<Segment>,
    scene: Vec<SceneBox>,
    world: BulletWorld,
    bones: HashSet<usize>,
    model_from_world: Mat4,
}

struct SegmentSpec {
    start: &'static [&'static str],
    end: &'static [&'static str],
    parent: Option<usize>,
    radius: f32,
    mass: f32,
}

const PELVIS: &[&str] = &["下半身", "LowerBody", "Hips"];
const TORSO: &[&str] = &["上半身", "UpperBody", "Spine"];
const NECK: &[&str] = &["首", "Neck"];
const HEAD: &[&str] = &["頭", "Head"];
const LEFT_ARM: &[&str] = &["左腕", "LeftArm"];
const LEFT_ELBOW: &[&str] = &["左ひじ", "LeftForeArm"];
const LEFT_WRIST: &[&str] = &["左手首", "LeftHand"];
const RIGHT_ARM: &[&str] = &["右腕", "RightArm"];
const RIGHT_ELBOW: &[&str] = &["右ひじ", "RightForeArm"];
const RIGHT_WRIST: &[&str] = &["右手首", "RightHand"];
const LEFT_LEG: &[&str] = &["左足", "LeftUpLeg"];
const LEFT_KNEE: &[&str] = &["左ひざ", "LeftLeg"];
const LEFT_ANKLE: &[&str] = &["左足首", "LeftFoot"];
const RIGHT_LEG: &[&str] = &["右足", "RightUpLeg"];
const RIGHT_KNEE: &[&str] = &["右ひざ", "RightLeg"];
const RIGHT_ANKLE: &[&str] = &["右足首", "RightFoot"];

const SEGMENTS: [SegmentSpec; 11] = [
    SegmentSpec {
        start: PELVIS,
        end: TORSO,
        parent: None,
        radius: 0.38,
        mass: 7.5,
    },
    SegmentSpec {
        start: TORSO,
        end: NECK,
        parent: Some(0),
        radius: 0.29,
        mass: 6.0,
    },
    SegmentSpec {
        start: HEAD,
        end: &[],
        parent: Some(1),
        radius: 0.35,
        mass: 3.5,
    },
    SegmentSpec {
        start: LEFT_ARM,
        end: LEFT_ELBOW,
        parent: Some(1),
        radius: 0.19,
        mass: 1.7,
    },
    SegmentSpec {
        start: LEFT_ELBOW,
        end: LEFT_WRIST,
        parent: Some(3),
        radius: 0.17,
        mass: 1.2,
    },
    SegmentSpec {
        start: RIGHT_ARM,
        end: RIGHT_ELBOW,
        parent: Some(1),
        radius: 0.19,
        mass: 1.7,
    },
    SegmentSpec {
        start: RIGHT_ELBOW,
        end: RIGHT_WRIST,
        parent: Some(5),
        radius: 0.17,
        mass: 1.2,
    },
    SegmentSpec {
        start: LEFT_LEG,
        end: LEFT_KNEE,
        parent: Some(0),
        radius: 0.23,
        mass: 4.1,
    },
    SegmentSpec {
        start: LEFT_KNEE,
        end: LEFT_ANKLE,
        parent: Some(7),
        radius: 0.18,
        mass: 2.8,
    },
    SegmentSpec {
        start: RIGHT_LEG,
        end: RIGHT_KNEE,
        parent: Some(0),
        radius: 0.23,
        mass: 4.1,
    },
    SegmentSpec {
        start: RIGHT_KNEE,
        end: RIGHT_ANKLE,
        parent: Some(9),
        radius: 0.18,
        mass: 2.8,
    },
];

impl PlayerRagdoll {
    pub fn new(
        bones: &BoneManager,
        yaw: f32,
        scale: f32,
        velocity: Vec3,
        boxes: &[f32],
    ) -> Option<Self> {
        if !yaw.is_finite() || !(0.025..=0.5).contains(&scale) || !velocity.is_finite() {
            return None;
        }
        let world_from_model = Mat4::from_rotation_y(-yaw.to_radians());
        let find = |aliases: &[&str]| {
            aliases
                .iter()
                .find_map(|name| bones.find_bone_by_name(name))
        };
        let mut ragdoll = Self {
            constraints: Vec::with_capacity(SEGMENTS.len() - 1),
            segments: Vec::with_capacity(SEGMENTS.len()),
            scene: Vec::with_capacity(boxes.len() / 6),
            world: BulletWorld::new(0.0, -9.81 / scale, 0.0, 18)?,
            bones: HashSet::with_capacity(SEGMENTS.len()),
            model_from_world: world_from_model.inverse(),
        };
        let velocity = velocity.clamp_length_max(8.0) / scale;
        for spec in SEGMENTS {
            let index = find(spec.start)?;
            let bone = world_from_model * bones.get_global_transform(index);
            let start = bone.w_axis.truncate();
            let end = if spec.end.is_empty() {
                start + Vec3::Y * (0.22 / scale)
            } else {
                let end_index = find(spec.end)?;
                (world_from_model * bones.get_global_transform(end_index))
                    .w_axis
                    .truncate()
            };
            let axis =
                if spec.parent.is_none() && start.distance_squared(end) < (0.035 / scale).powi(2) {
                    Vec3::Y * (0.24 / scale)
                } else {
                    end - start
                };
            let length = axis.length();
            if !length.is_finite()
                || length < 0.035 / scale
                || length > 1.2 / scale
                || !ragdoll.bones.insert(index)
            {
                return None;
            }
            let rotation = Quat::from_rotation_arc(Vec3::Y, axis / length);
            let body_transform = Mat4::from_rotation_translation(rotation, start + axis * 0.5);
            let radius = (spec.radius * length).clamp(0.035 / scale, 0.17 / scale);
            let shape = BulletShape::capsule(radius, (length - radius * 1.4).max(0.02 / scale))?;
            let body = BulletRigidBody::new(&body_info(spec.mass, body_transform), &shape)?;
            body.set_linear_velocity(velocity.x, velocity.y, velocity.z);
            if spec.parent.is_none() {
                body.set_angular_velocity(2.1, 0.1, -0.45);
            }
            let body_from_bone = body_transform.inverse() * bone;
            if let Some(parent) = spec.parent {
                let parent_body = &ragdoll.segments[parent].body;
                let joint = Mat4::from_translation(start);
                let constraint = BulletConstraint::new_6dof_spring(
                    parent_body,
                    &body,
                    parent_body.get_transform().inverse() * joint,
                    body_transform.inverse() * joint,
                    true,
                )?;
                constraint.set_linear_lower_limit(0.0, 0.0, 0.0);
                constraint.set_linear_upper_limit(0.0, 0.0, 0.0);
                constraint.set_angular_lower_limit(-1.15, -0.75, -1.0);
                constraint.set_angular_upper_limit(1.15, 0.75, 1.0);
                // Add only after the corresponding body is owned by this world.
                ragdoll.world.add_rigid_body(&body, BODY_GROUP, SCENE_GROUP);
                ragdoll.world.add_constraint(&constraint, true);
                ragdoll.constraints.push(constraint);
            } else {
                ragdoll.world.add_rigid_body(&body, BODY_GROUP, SCENE_GROUP);
            }
            ragdoll.segments.push(Segment {
                bone: index,
                bone_from_body: body_from_bone,
                body,
                _shape: shape,
            });
        }

        for bounds in boxes.chunks_exact(6).take(MAX_SCENE_BOXES) {
            let min = Vec3::from_slice(bounds) / scale;
            let max = Vec3::from_slice(&bounds[3..]) / scale;
            let half = (max - min) * 0.5;
            if !min.is_finite() || !max.is_finite() || half.min_element() <= 0.0 {
                continue;
            }
            let shape = BulletShape::r#box(half.x, half.y, half.z)?;
            let body = BulletRigidBody::new(
                &body_info(0.0, Mat4::from_translation((min + max) * 0.5)),
                &shape,
            )?;
            ragdoll.world.add_rigid_body(&body, SCENE_GROUP, BODY_GROUP);
            ragdoll.scene.push(SceneBox {
                body,
                _shape: shape,
            });
        }
        Some(ragdoll)
    }

    pub fn step(&self, dt: f32, bones: &mut BoneManager) {
        self.world.step(dt.clamp(0.0, 0.12), 7, 1.0 / 60.0);
        for part in &self.segments {
            let transform = self.model_from_world * part.body.get_transform() * part.bone_from_body;
            bones.set_global_transform_physics(part.bone, transform);
        }
        bones.update_non_physics_children(&self.bones);
    }
}

fn body_info(mass: f32, transform: Mat4) -> RigidBodyInfo {
    RigidBodyInfo {
        mass,
        linear_damping: 0.18,
        angular_damping: 0.5,
        friction: 0.76,
        restitution: 0.03,
        additional_damping: true,
        is_kinematic: false,
        disable_deactivation: false,
        no_contact_response: false,
        initial_transform: transform,
    }
}

impl Drop for PlayerRagdoll {
    fn drop(&mut self) {
        for constraint in &self.constraints {
            self.world.remove_constraint(constraint);
        }
        for part in &self.segments {
            self.world.remove_rigid_body(&part.body);
        }
        for part in &self.scene {
            self.world.remove_rigid_body(&part.body);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;

    #[test]
    fn humanoid_falls_and_stops_at_scene_floor() {
        let mut bones = BoneManager::new();
        for (name, parent, x, y) in [
            ("Hips", -1, 0., 10.),
            ("Spine", 0, 0., 10.),
            ("Neck", 1, 0., 15.),
            ("Head", 2, 0., 16.),
            ("LeftArm", 1, -2., 14.),
            ("LeftForeArm", 4, -4., 13.),
            ("LeftHand", 5, -6., 12.),
            ("RightArm", 1, 2., 14.),
            ("RightForeArm", 7, 4., 13.),
            ("RightHand", 8, 6., 12.),
            ("LeftUpLeg", 0, -1., 10.),
            ("LeftLeg", 10, -1., 6.),
            ("LeftFoot", 11, -1., 2.),
            ("RightUpLeg", 0, 1., 10.),
            ("RightLeg", 13, 1., 6.),
            ("RightFoot", 14, 1., 2.),
        ] {
            let mut bone = BoneLink::new(name.into());
            bone.parent_index = parent;
            bone.initial_position = Vec3::new(x, y, 0.0);
            bones.add_bone(bone);
        }
        bones.build_hierarchy();
        let floor = [-5.0, -0.5, -5.0, 5.0, 0.0, 5.0];
        let ragdoll = PlayerRagdoll::new(&bones, 0.0, 0.09, Vec3::ZERO, &floor).unwrap();
        for _ in 0..90 {
            ragdoll.step(1.0 / 60.0, &mut bones);
        }
        let hips = bones.get_global_transform(0).w_axis.truncate();
        assert!(hips.is_finite());
        assert!(hips.y > -0.8 && hips.y < 7.5, "hips: {hips:?}");
    }
}

use glam::{DVec3, Mat4, Quat, Vec3};

use super::bullet_ffi::{BulletRigidBody, BulletShape, BulletWorld, RigidBodyInfo};

pub(crate) const MAX_BOXES: usize = 24;
pub(crate) const BOX_STRIDE: usize = 10;
pub(super) const TERRAIN_FILTER_BIT: i32 = 1 << 16;
const PMX_GROUPS: i32 = 0xffff;

#[derive(Clone, Copy, Debug, PartialEq)]
pub(crate) struct RenderFrame {
    pub origin: DVec3,
    pub rotation: Quat,
    pub scale: f32,
}

impl RenderFrame {
    pub(super) fn interpolate(self, target: Self, fraction: f32) -> Self {
        Self {
            origin: self.origin.lerp(target.origin, f64::from(fraction)),
            rotation: self.rotation.slerp(target.rotation, fraction),
            scale: target.scale,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
struct WorldBox {
    center: DVec3,
    half: Vec3,
    rotation: Quat,
}

impl WorldBox {
    fn model_transform(self, frame: RenderFrame) -> Mat4 {
        let inverse = frame.rotation.conjugate();
        let center = inverse * (self.center - frame.origin).as_vec3() / frame.scale;
        super::inv_z(Mat4::from_rotation_translation(
            inverse * self.rotation,
            center,
        ))
    }
}

struct Slot {
    body: BulletRigidBody,
    _shape: BulletShape,
    bounds: Option<WorldBox>,
    half: Vec3,
    in_world: bool,
}

pub(super) struct ClothTerrain {
    slots: Vec<Slot>,
    current: Option<RenderFrame>,
    simulated: Option<RenderFrame>,
    last_synced: Option<RenderFrame>,
    dirty: bool,
}

impl ClothTerrain {
    pub(super) fn new() -> Self {
        let mut slots = Vec::with_capacity(MAX_BOXES);
        for _ in 0..MAX_BOXES {
            let Some(shape) = BulletShape::r#box(1.0, 1.0, 1.0) else {
                break;
            };
            let info = RigidBodyInfo {
                mass: 0.0,
                linear_damping: 0.0,
                angular_damping: 0.0,
                friction: 0.03,
                restitution: 0.0,
                additional_damping: false,
                is_kinematic: false,
                disable_deactivation: false,
                no_contact_response: false,
                initial_transform: Mat4::IDENTITY,
            };
            let Some(body) = BulletRigidBody::new(&info, &shape) else {
                break;
            };
            slots.push(Slot {
                body,
                _shape: shape,
                bounds: None,
                half: Vec3::ONE,
                in_world: false,
            });
        }
        Self {
            slots,
            current: None,
            simulated: None,
            last_synced: None,
            dirty: false,
        }
    }

    pub(super) fn set_frame(&mut self, frame: RenderFrame) {
        self.current = Some(frame);
    }

    pub(super) fn replace_boxes(&mut self, world: &BulletWorld, anchor: DVec3, values: &[f32]) {
        let mut retained = [false; MAX_BOXES];
        let mut pending = [None; MAX_BOXES];
        let mut count = 0;
        for entry in values.chunks_exact(BOX_STRIDE).take(self.slots.len()) {
            let center = anchor + Vec3::from_slice(entry).as_dvec3();
            let half = Vec3::from_slice(&entry[3..6]);
            let rotation = Quat::from_slice(&entry[6..10]);
            if !center.is_finite()
                || !half.is_finite()
                || half.min_element() <= 0.0
                || !rotation.is_finite()
                || rotation.length_squared() < 0.5
            {
                continue;
            }
            let bounds = WorldBox {
                center,
                half,
                rotation: rotation.normalize(),
            };
            if let Some(index) = self.slots.iter().enumerate().position(|(i, slot)| {
                !retained[i]
                    && slot.bounds.is_some_and(|previous| {
                        (previous.center - bounds.center).length_squared() < 1e-12
                            && previous.half == bounds.half
                            && previous.rotation == bounds.rotation
                    })
            }) {
                retained[index] = true;
            } else {
                pending[count] = Some(bounds);
                count += 1;
            }
        }

        let mut next = pending[..count].iter().copied().flatten();
        for (i, slot) in self.slots.iter_mut().enumerate() {
            if retained[i] {
                continue;
            }
            if slot.in_world {
                world.remove_rigid_body(&slot.body);
                slot.in_world = false;
            }
            let bounds = next.next();
            self.dirty |= bounds.is_some() || slot.bounds.is_some();
            slot.bounds = bounds;
        }
    }

    pub(super) fn clear(&mut self, world: &BulletWorld) {
        self.replace_boxes(world, DVec3::ZERO, &[]);
        self.current = None;
        self.simulated = None;
        self.last_synced = None;
    }

    pub(super) fn start_frame(&self) -> Option<(RenderFrame, RenderFrame)> {
        self.current
            .map(|frame| (self.simulated.unwrap_or(frame), frame))
    }

    pub(super) fn reset(&mut self, world: &BulletWorld) {
        if let Some(frame) = self.current {
            self.sync(world, frame);
        }
    }

    pub(super) fn sync(&mut self, world: &BulletWorld, frame: RenderFrame) {
        self.simulated = Some(frame);
        if !self.dirty && self.last_synced == Some(frame) {
            return;
        }
        for slot in &mut self.slots {
            let Some(bounds) = slot.bounds else { continue };
            let half = (bounds.half / frame.scale).max(Vec3::splat(0.002));
            world.set_static_box(
                &slot.body,
                bounds.model_transform(frame),
                half,
                slot.half != half,
                slot.in_world,
            );
            slot.half = half;
            if !slot.in_world {
                world.add_rigid_body(&slot.body, TERRAIN_FILTER_BIT, PMX_GROUPS);
                slot.in_world = true;
            }
        }
        self.dirty = false;
        self.last_synced = Some(frame);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn body(
        world: &BulletWorld,
        shape: &BulletShape,
        position: Vec3,
        kinematic: bool,
    ) -> BulletRigidBody {
        let info = RigidBodyInfo {
            mass: 1.0,
            linear_damping: 0.0,
            angular_damping: 0.0,
            friction: 0.8,
            restitution: 0.0,
            additional_damping: false,
            is_kinematic: kinematic,
            disable_deactivation: true,
            no_contact_response: false,
            initial_transform: Mat4::from_translation(position),
        };
        let body = BulletRigidBody::new(&info, shape).unwrap();
        // PMX group 15 is the last valid PMX group. The world bit must not alias it.
        let pmx_mask = 0x8000 | if kinematic { 0 } else { TERRAIN_FILTER_BIT };
        world.add_rigid_body(&body, 0x8000, pmx_mask);
        body
    }

    #[test]
    fn world_boxes_stop_dynamic_bodies_and_slide_on_a_rotated_plane_without_moving_follow_bone() {
        for degrees in [0.0_f32, 22.5] {
            let world = BulletWorld::new(0.0, -9.81, 0.0).unwrap();
            let mut terrain = ClothTerrain::new();
            let frame = RenderFrame {
                origin: DVec3::ZERO,
                rotation: Quat::IDENTITY,
                scale: 1.0,
            };
            let rotation = Quat::from_rotation_z(degrees.to_radians());
            let normal = rotation * Vec3::Y;
            let center = normal * -0.04;
            terrain.set_frame(frame);
            terrain.replace_boxes(
                &world,
                DVec3::ZERO,
                &[
                    center.x, center.y, center.z, 8.0, 0.04, 5.0, rotation.x, rotation.y,
                    rotation.z, rotation.w,
                ],
            );
            terrain.sync(&world, frame);

            let sphere = BulletShape::sphere(0.2).unwrap();
            let dynamic = body(&world, &sphere, Vec3::new(0.0, 0.7, 1.5), false);
            let follow = body(&world, &sphere, Vec3::new(0.0, -0.02, -1.5), true);
            let step = 1.0 / 120.0;
            // A deep intersection would generate a response if FollowBone used the environment mask.
            assert!(world.pair_has_penetration(&terrain.slots[0].body, &follow, 0.01));
            dynamic.set_linear_velocity(0.0, 0.0, 1.0);
            for index in 0..120 {
                // Move the model origin tangentially without injecting a kinematic surface velocity.
                let moving = RenderFrame {
                    origin: DVec3::new(0.0, 0.0, f64::from(index) * 0.0001),
                    ..frame
                };
                terrain.sync(&world, moving);
                world.step(step, 1, step);
            }
            let position = dynamic.get_transform().w_axis.truncate();
            assert!(
                (position.dot(normal) - 0.2).abs() < 0.025,
                "{degrees}: {position}"
            );
            assert!(
                dynamic.get_linear_velocity().z > 0.75,
                "{degrees}: {position}"
            );
            if degrees > 0.0 {
                assert!(position.x < -0.55, "{position}");
            }
            assert_eq!(
                follow.get_transform().w_axis.truncate(),
                Vec3::new(0.0, -0.02, -1.5)
            );
            let proxy = &terrain.slots[0].body;
            assert!(world.has_broadphase_pair(proxy, &dynamic));
            assert!(!world.has_broadphase_pair(proxy, &follow));
            assert_eq!(terrain.slots.iter().filter(|slot| slot.in_world).count(), 1);

            terrain.clear(&world);
            for _ in 0..40 {
                world.step(step, 1, step);
            }
            assert!(dynamic.get_transform().w_axis.truncate().dot(normal) < -0.18);
            assert!(terrain.slots.iter().all(|slot| !slot.in_world));
            world.remove_rigid_body(&dynamic);
            world.remove_rigid_body(&follow);
        }
    }

    #[test]
    fn box_coordinates_keep_precision_after_large_world_translation_and_yaw() {
        let origin = DVec3::new(25_000_000.125, -63.1875, -27_000_000.0625);
        let rotation = Quat::from_rotation_y(90.0_f32.to_radians());
        let frame = RenderFrame {
            origin,
            rotation,
            scale: 0.125,
        };
        let world_box = WorldBox {
            center: origin + DVec3::new(0.25, -0.5, 0.75),
            half: Vec3::ONE,
            rotation: Quat::IDENTITY,
        };
        let transform = world_box.model_transform(frame);
        assert!(transform
            .w_axis
            .truncate()
            .abs_diff_eq(Vec3::new(-6.0, -4.0, -2.0), 1e-5));
    }
}

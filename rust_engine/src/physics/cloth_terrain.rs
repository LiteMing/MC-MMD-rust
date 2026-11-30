use glam::{DVec3, Mat4, Quat, Vec3};

use super::bullet_ffi::{BulletRigidBody, BulletShape, BulletWorld, RigidBodyInfo};

pub(crate) const MAX_BOXES: usize = 24;
pub(crate) const MAX_SDF_BOXES: usize = 128;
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

    fn is_world_axis_aligned(self) -> bool {
        let y = self.rotation * Vec3::Y;
        let x = self.rotation * Vec3::X;
        y.y > 0.999 && x.x.abs() > 0.999
    }
}

#[derive(Clone, Copy, Debug)]
struct WorldAabb {
    min: DVec3,
    max: DVec3,
}

impl WorldAabb {
    fn from_box(b: WorldBox) -> Self {
        let h = b.half.as_dvec3();
        Self {
            min: b.center - h,
            max: b.center + h,
        }
    }
}

/// 3-pass greedy merge of adjacent coplanar axis-aligned Minecraft block boxes.
/// Eliminates internal seams between flat floor blocks and vertical wall columns
/// so 3D Minimum-Penetration-Vector (MPV) escape always resolves to true exposed faces.
fn merge_axis_aligned_boxes(boxes: &mut Vec<WorldAabb>) {
    const EPS: f64 = 1e-3;
    let eq = |a: f64, b: f64| (a - b).abs() <= EPS;

    // Pass 1: merge along X
    let mut changed = true;
    while changed {
        changed = false;
        'outer_x: for i in 0..boxes.len() {
            for j in (i + 1)..boxes.len() {
                let (a, b) = (boxes[i], boxes[j]);
                if eq(a.min.y, b.min.y)
                    && eq(a.max.y, b.max.y)
                    && eq(a.min.z, b.min.z)
                    && eq(a.max.z, b.max.z)
                    && (eq(a.max.x, b.min.x) || eq(b.max.x, a.min.x))
                {
                    boxes[i] = WorldAabb {
                        min: a.min.min(b.min),
                        max: a.max.max(b.max),
                    };
                    boxes.swap_remove(j);
                    changed = true;
                    break 'outer_x;
                }
            }
        }
    }

    // Pass 2: merge along Z
    changed = true;
    while changed {
        changed = false;
        'outer_z: for i in 0..boxes.len() {
            for j in (i + 1)..boxes.len() {
                let (a, b) = (boxes[i], boxes[j]);
                if eq(a.min.x, b.min.x)
                    && eq(a.max.x, b.max.x)
                    && eq(a.min.y, b.min.y)
                    && eq(a.max.y, b.max.y)
                    && (eq(a.max.z, b.min.z) || eq(b.max.z, a.min.z))
                {
                    boxes[i] = WorldAabb {
                        min: a.min.min(b.min),
                        max: a.max.max(b.max),
                    };
                    boxes.swap_remove(j);
                    changed = true;
                    break 'outer_z;
                }
            }
        }
    }

    // Pass 3: merge along Y (stacks of walls/columns)
    changed = true;
    while changed {
        changed = false;
        'outer_y: for i in 0..boxes.len() {
            for j in (i + 1)..boxes.len() {
                let (a, b) = (boxes[i], boxes[j]);
                if eq(a.min.x, b.min.x)
                    && eq(a.max.x, b.max.x)
                    && eq(a.min.z, b.min.z)
                    && eq(a.max.z, b.max.z)
                    && (eq(a.max.y, b.min.y) || eq(b.max.y, a.min.y))
                {
                    boxes[i] = WorldAabb {
                        min: a.min.min(b.min),
                        max: a.max.max(b.max),
                    };
                    boxes.swap_remove(j);
                    changed = true;
                    break 'outer_y;
                }
            }
        }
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
            let Some(bounds) = slot.bounds else {
                continue;
            };
            let half = (bounds.half / frame.scale).max(Vec3::splat(0.002));
            let model_tf = bounds.model_transform(frame);
            world.set_static_box(
                &slot.body,
                model_tf,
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

    pub(super) fn gpu_box_count(&self) -> usize {
        if self.current.is_none() {
            return 0;
        }
        self.slots.iter().filter(|s| s.bounds.is_some()).count()
    }

    /// Packs merged 3D Minecraft terrain OBB boxes into right-handed model space
    /// for per-vertex 3D Minimum-Penetration-Vector (MPV) anti-clipping.
    /// Layout per box (8 floats, matching FLOATS_PER_COLLIDER):
    ///   [center.x, center.y, center.z, yaw_rad, half_x, half_y, half_z, -pmx_per_meter]
    pub(super) fn pack_gpu_boxes(&self, out: &mut Vec<f32>, max_boxes: usize) -> usize {
        if max_boxes == 0 {
            return 0;
        }
        let Some(frame) = self.current else {
            return 0;
        };
        if !(frame.scale > 0.0 && frame.scale.is_finite()) {
            return 0;
        }
        // Only apply yaw-aligned 3D box projection when the character is roughly upright
        // (normal standing/walking/crouching); tilted poses rely on Bullet3 OBBs directly.
        let inv_rot = frame.rotation.conjugate();
        let upright_y = inv_rot * Vec3::Y;
        if upright_y.y < 0.96 {
            return 0;
        }

        let inv_scale = 1.0 / frame.scale;
        let mut aabbs: Vec<WorldAabb> = Vec::with_capacity(MAX_BOXES);
        for slot in &self.slots {
            if let Some(bounds) = slot.bounds {
                if bounds.is_world_axis_aligned() {
                    aabbs.push(WorldAabb::from_box(bounds));
                }
            }
        }
        if aabbs.is_empty() {
            return 0;
        }
        merge_axis_aligned_boxes(&mut aabbs);

        let axis_x = inv_rot * Vec3::X;
        let yaw = axis_x.z.atan2(axis_x.x);

        let mut packed_items: Vec<(f32, f32, [f32; 8])> = Vec::with_capacity(aabbs.len());
        for aabb in aabbs {
            let center_w = (aabb.min + aabb.max) * 0.5;
            let half_w = ((aabb.max - aabb.min) * 0.5).as_vec3();
            let center_rh = (inv_rot * (center_w - frame.origin).as_vec3()) * inv_scale;
            let half_rh = (half_w * inv_scale).max(Vec3::splat(0.002));
            if !center_rh.is_finite() || !half_rh.is_finite() {
                continue;
            }
            let top_y = center_rh.y + half_rh.y;
            let dx = (center_rh.x.abs() - half_rh.x).max(0.0);
            let dz = (center_rh.z.abs() - half_rh.z).max(0.0);
            let dist_sq = dx * dx + dz * dz;
            packed_items.push((
                top_y,
                dist_sq,
                [
                    center_rh.x,
                    center_rh.y,
                    center_rh.z,
                    yaw,
                    half_rh.x,
                    half_rh.y,
                    half_rh.z,
                    -inv_scale,
                ],
            ));
        }

        // If more boxes than available slots, keep closest horizontally first
        if packed_items.len() > max_boxes {
            packed_items.sort_by(|a, b| a.1.total_cmp(&b.1));
            packed_items.truncate(max_boxes);
        }
        // Sort ascending by top_y so floor boxes resolve before posts/walls standing on top of them
        packed_items.sort_by(|a, b| a.0.total_cmp(&b.0));

        for &(_, _, packed) in &packed_items {
            out.extend_from_slice(&packed);
        }
        packed_items.len()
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
            let world = BulletWorld::new(0.0, -9.81, 0.0, 18).unwrap();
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

    #[test]
    fn pack_gpu_boxes_merges_adjacent_floor_blocks_and_preserves_fence_post() {
        let world = BulletWorld::new(0.0, -9.81, 0.0, 18).unwrap();
        let mut terrain = ClothTerrain::new();
        let frame = RenderFrame {
            origin: DVec3::new(10.0, 64.0, 20.0),
            rotation: Quat::IDENTITY,
            scale: 0.08,
        };
        terrain.set_frame(frame);
        // 4 adjacent floor blocks forming a 2x1x2 grass slab (y in [-1, 0]) + 1 fence post beside player (y in [0, 1])
        let boxes: [f32; 50] = [
            -0.5, -0.5, -0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 1.0,
             0.5, -0.5, -0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 1.0,
            -0.5, -0.5,  0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 1.0,
             0.5, -0.5,  0.5, 0.5, 0.5, 0.5, 0.0, 0.0, 0.0, 1.0,
             0.7,  0.5,  0.0, 0.125, 0.5, 0.125, 0.0, 0.0, 0.0, 1.0,
        ];
        terrain.replace_boxes(&world, frame.origin, &boxes);

        let mut packed = Vec::new();
        let count = terrain.pack_gpu_boxes(&mut packed, 16);
        // 4 floor blocks merged into 1 single 2x1x2 box + 1 fence post = 2 boxes total!
        assert_eq!(count, 2);
        assert_eq!(packed.len(), 16);
        // Box 0 (floor, sorted first by ascending top_y): center=(0, -6.25, 0), half=(12.5, 6.25, 12.5), tag=-12.5
        assert!((packed[1] - (-6.25)).abs() < 1e-3, "floor center_y = {}", packed[1]);
        assert!((packed[4] - 12.5).abs() < 1e-3, "merged floor half_x = {}", packed[4]);
        assert!((packed[5] - 6.25).abs() < 1e-3, "merged floor half_y = {}", packed[5]);
        assert!((packed[6] - 12.5).abs() < 1e-3, "merged floor half_z = {}", packed[6]);
        assert!((packed[7] - (-12.5)).abs() < 1e-3, "pmx_per_meter tag = {}", packed[7]);
        // Box 1 (fence post): center_y = +6.25, half_x = 0.125 / 0.08 = 1.5625
        assert!((packed[9] - 6.25).abs() < 1e-3, "post center_y = {}", packed[9]);
        assert!((packed[12] - 1.5625).abs() < 1e-3, "post half_x = {}", packed[12]);
    }
}

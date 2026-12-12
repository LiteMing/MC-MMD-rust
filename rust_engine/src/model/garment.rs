//! Post-Bullet sleeve motion in the animated attachment frame.
use crate::skeleton::{BoneManager, BoneTransform};
use glam::{Mat4, Quat, Vec3};
use std::collections::HashSet;

pub(super) struct Garment {
    sleeves: Vec<Sleeve>,
    skirt: Option<Skirt>,
}

struct Sleeve {
    root: usize,
    correction: Option<Vec3>,
    filtered_turn: Option<Vec3>,
    anchor: usize,
    nodes: Vec<Node>,
}

struct Node {
    index: usize,
    previous: Option<BoneTransform>,
}

impl Garment {
    pub(super) fn build(
        bones: &BoneManager,
        dynamic: &HashSet<usize>,
        sleeves: &str,
    ) -> Option<Self> {
        let mut seen = HashSet::new();
        let mut branches = Vec::new();
        for name in sleeves.lines() {
            let root = bones.find_bone_by_name(name)?;
            let anchor = if dynamic.contains(&root) {
                usize::try_from(bones.parent_index(root)).ok()?
            } else {
                root
            };
            if anchor >= bones.bone_count() || dynamic.contains(&anchor) || branches.len() == 2 {
                return None;
            }
            let mut stack = vec![root];
            let mut nodes = Vec::new();
            while let Some(index) = stack.pop() {
                // Reject overlapping roots, cyclic hierarchies and whole-model selectors.
                if !seen.insert(index) || seen.len() > 256 {
                    return None;
                }
                if dynamic.contains(&index) {
                    nodes.push(Node {
                        index,
                        previous: None,
                    });
                }
                stack.extend_from_slice(bones.children_of(index));
            }
            if nodes.is_empty() {
                return None;
            }
            branches.push(Sleeve {
                root,
                anchor,
                nodes,
                correction: None,
                filtered_turn: None,
            });
        }
        (!branches.is_empty()).then_some(Self {
            sleeves: branches,
            skirt: None,
        })
    }

    pub(super) fn bind_skirt(&mut self, bones: &BoneManager, roots: &str) {
        let mut used = HashSet::new();
        for sleeve in &self.sleeves {
            used.insert(sleeve.anchor);
            used.extend(sleeve.nodes.iter().map(|node| node.index));
        }
        self.skirt = Skirt::build(bones, roots, used);
    }

    pub(super) fn reset(&mut self) {
        for sleeve in &mut self.sleeves {
            sleeve.clear_contact();
            for node in &mut sleeve.nodes {
                node.previous = None;
            }
        }
    }

    pub(super) fn apply(&mut self, bones: &mut BoneManager, dt: f32) {
        if !dt.is_finite() || dt < 0.0 || dt > 0.15 {
            self.reset();
            return;
        }
        // 32 ms time constant. Follow the arm immediately, damp only cloth motion.
        let blend = 1.0 - (-dt / 0.032).exp();
        for sleeve in &mut self.sleeves {
            let anchor = bones.get_global_transform(sleeve.anchor);
            if !anchor.is_finite() || anchor.determinant().abs() < 1e-8 {
                for node in &mut sleeve.nodes {
                    node.previous = None;
                }
                continue;
            }
            let inverse = anchor.inverse();
            for node in &mut sleeve.nodes {
                let local = inverse * bones.get_global_transform(node.index);
                if !local.is_finite() || local.determinant().abs() < 1e-8 {
                    node.previous = None;
                    continue;
                }
                let mut pose = BoneTransform::from_matrix(local);
                pose.rotation = pose.rotation.normalize();
                if let Some(prev) = node.previous {
                    pose.translation = prev.translation.lerp(pose.translation, blend);
                    pose.rotation = prev.rotation.slerp(pose.rotation, blend);
                    bones.set_global_transform_physics(node.index, anchor * pose.to_matrix());
                }
                node.previous = Some(pose);
            }
        }
        let Some(skirt) = &mut self.skirt else {
            return;
        };
        if !skirt.sample(bones)
            || self
                .sleeves
                .iter()
                .flat_map(|s| &s.nodes)
                .any(|n| n.previous.is_none())
        {
            for sleeve in &mut self.sleeves {
                sleeve.clear_contact();
            }
            return;
        }
        // Compute both turns from the same pose to avoid order-dependent contact.
        let contact_blend = 1.0 - (-dt / 0.055).exp();
        let separation = match self.sleeves.as_slice() {
            [a, b] => separation_turn(bones, a, b, skirt.rings[0].radius),
            _ => Vec3::ZERO,
        };
        for (sleeve, offset) in self.sleeves.iter_mut().zip([separation, -separation]) {
            let turn = skirt.clearance(bones, sleeve, offset);
            sleeve.rotate(bones, turn, contact_blend);
        }
    }
}

fn position(bones: &BoneManager, index: usize) -> Vec3 {
    bones.get_global_transform(index).w_axis.truncate()
}

// The attachment line rotates with crossed arms. Fade the axis to zero when
// the roots coincide, so swapping sides never flips a full-strength turn.
fn separation_turn(bones: &BoneManager, a: &Sleeve, b: &Sleeve, radius: f32) -> Vec3 {
    let axis = (position(bones, a.root) - position(bones, b.root)).with_y(0.0);
    let bounds = |sleeve: &Sleeve| {
        let root = position(bones, sleeve.root);
        sleeve.nodes.iter().fold((root, root), |(lo, hi), node| {
            let point = position(bones, node.index);
            (lo.min(point), hi.max(point))
        })
    };
    let (a_min, a_max) = bounds(a);
    let (b_min, b_max) = bounds(b);
    let gap = (a_min - b_max).max(b_min - a_max).max(Vec3::ZERO);
    let reach = radius * 1.6;
    if gap.length_squared() >= reach * reach {
        return Vec3::ZERO;
    }
    let mut nearest = reach * reach;
    // At most 128 x 128 pairs. Inside the core the response saturates.
    'search: for left in &a.nodes {
        let point = position(bones, left.index);
        for right in &b.nodes {
            nearest = nearest.min(point.distance_squared(position(bones, right.index)));
            if nearest <= (radius * 0.6).powi(2) {
                break 'search;
            }
        }
    }
    let strength = ((reach - nearest.sqrt()) / radius).clamp(0.0, 1.0);
    Vec3::NEG_Y.cross(axis / axis.length().max(radius)) * (strength * 0.76)
}

impl Sleeve {
    fn clear_contact(&mut self) {
        self.correction = None;
        self.filtered_turn = None;
    }

    // One rotation preserves all distances inside a branch. The filter above
    // stores the uncorrected pose so contact cannot accumulate frame to frame.
    fn rotate(&mut self, bones: &mut BoneManager, target: Vec3, blend: f32) {
        if !target.is_finite() {
            self.clear_contact();
            return;
        }
        // A soft dead zone keeps tiny changes in the skirt rings from shaking
        // the long lever at the hem. Release fully when contact ends.
        let previous = self.correction.unwrap_or(target);
        let sensitivity = if target == Vec3::ZERO {
            1.0
        } else {
            (previous.distance(target) / 0.10).min(1.0)
        };
        let turn = previous.lerp(target, blend * sensitivity);
        self.correction = Some(turn);
        // The first stage follows changing contact depth. Suppress its residual
        // high-frequency motion at rest, bypassing the extra lag on large turns.
        let last = self.filtered_turn.unwrap_or(turn);
        let response = (last.distance(target) / 0.35).clamp(blend, 1.0);
        let turn = last.lerp(turn, response);
        self.filtered_turn = Some(turn);
        if turn.length_squared() < 1e-8 {
            return;
        }
        let pivot = position(bones, self.root);
        let rotation = Quat::from_scaled_axis(turn);
        let transform = Mat4::from_rotation_translation(rotation, pivot - rotation * pivot);
        for node in &self.nodes {
            let global = transform * bones.get_global_transform(node.index);
            bones.set_global_transform_physics(node.index, global);
        }
    }
}

struct Skirt {
    rings: Vec<Ring>,
}

struct Ring {
    indices: Vec<usize>,
    center: Vec3,
    radius: f32,
}

impl Skirt {
    fn build(bones: &BoneManager, roots: &str, mut used: HashSet<usize>) -> Option<Self> {
        let mut level: Vec<_> = roots
            .lines()
            .take(33)
            .map(|name| bones.find_bone_by_name(name))
            .collect::<Option<_>>()?;
        if !(3..=32).contains(&level.len()) {
            return None;
        }
        let mut rings = Vec::new();
        while rings.len() < 16 {
            if !level.iter().all(|&index| used.insert(index)) {
                return None;
            }
            let next: Option<Vec<_>> = level
                .iter()
                .map(|&index| match bones.children_of(index) {
                    [child] => Some(*child),
                    _ => None,
                })
                .collect();
            rings.push(Ring {
                indices: level,
                center: Vec3::ZERO,
                radius: 0.0,
            });
            let Some(children) = next else {
                break;
            };
            level = children;
        }
        (rings.len() >= 2).then_some(Self { rings })
    }

    fn sample(&mut self, bones: &BoneManager) -> bool {
        for ring in &mut self.rings {
            let count = ring.indices.len() as f32;
            ring.center = ring
                .indices
                .iter()
                .map(|&i| position(bones, i))
                .sum::<Vec3>()
                / count;
            ring.radius = ring
                .indices
                .iter()
                .map(|&i| position(bones, i).distance(ring.center))
                .sum::<f32>()
                / count;
            if !ring.radius.is_finite() || ring.radius < 1e-5 {
                return false;
            }
        }
        true
    }

    fn clearance(&self, bones: &BoneManager, sleeve: &Sleeve, separation: Vec3) -> Vec3 {
        let waist = &self.rings[0];
        let root = position(bones, sleeve.root);
        let mut distance_sq = f32::INFINITY;
        let mut sum = Vec3::ZERO;
        let mut bottom = root.y;
        for node in &sleeve.nodes {
            let point = position(bones, node.index);
            sum += point;
            bottom = bottom.min(point.y);
            for ring in &self.rings {
                let delta = point - ring.center;
                let outside = (delta.with_y(0.0).length() - ring.radius).max(0.0);
                distance_sq = distance_sq.min(delta.y * delta.y + outside * outside);
            }
        }
        // Use waist radius as the unit for clearance and fade short sleeves out.
        let contact = (0.95 - distance_sq.sqrt() / waist.radius).max(0.0);
        let length_factor = ((root.y - bottom) / (2.0 * waist.radius)).min(1.0);
        // Bias toward the attachment when the loose end crosses the skirt axis.
        let center = sum / sleeve.nodes.len() as f32;
        let outward = ((center - waist.center) + (root - waist.center) * 0.55).with_y(0.0);
        let direction = outward / outward.length().max(0.6 * waist.radius);
        let skirt_turn = Vec3::NEG_Y.cross(direction) * (0.94 * contact * length_factor).min(0.78);
        // Bound the combined turn to about 49 degrees, including deep overlap.
        (skirt_turn + separation * length_factor).clamp_length_max(0.85)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::Bone;
    use glam::{Mat4, Vec3};

    fn rig() -> BoneManager {
        let mut bones = BoneManager::new();
        bones.add_bone(Bone::new("arm".into()));
        let mut tip = Bone::new("cloth".into());
        tip.parent_index = 0;
        bones.add_bone(tip);
        bones.build_hierarchy();
        bones
    }

    #[test]
    fn filters_small_contact_changes_but_tracks_large_turns_and_reset() {
        let mut bones = rig();
        let mut garment = Garment::build(&bones, &HashSet::from([1]), "arm").unwrap();
        let sleeve = &mut garment.sleeves[0];
        sleeve.rotate(&mut bones, Vec3::ZERO, 0.25);
        sleeve.rotate(&mut bones, Vec3::Z * 0.04, 0.25);
        assert!(sleeve.filtered_turn.unwrap().z < sleeve.correction.unwrap().z);
        sleeve.rotate(&mut bones, Vec3::Z * 0.8, 0.25);
        assert_eq!(sleeve.filtered_turn, sleeve.correction);
        garment.reset();
        assert!(garment.sleeves[0].filtered_turn.is_none());
    }

    #[test]
    fn separation_is_symmetric_and_fades_at_coincident_roots_or_distant_sleeves() {
        let mut bones = rig();
        bones.add_bone(Bone::new("other".into()));
        let mut tip = Bone::new("tip".into());
        tip.parent_index = 2;
        bones.add_bone(tip);
        bones.build_hierarchy();
        let rig = Garment::build(&bones, &HashSet::from([1, 3]), "arm\nother").unwrap();
        let [a, b] = rig.sleeves.as_slice() else {
            panic!()
        };
        let at = |x| Mat4::from_translation(Vec3::X * x);
        assert_eq!(separation_turn(&bones, a, b, 1.0), Vec3::ZERO);
        bones.set_global_transform_physics(0, at(2.0));
        bones.set_global_transform_physics(2, at(-2.0));
        let turn = separation_turn(&bones, a, b, 1.0);
        assert!(turn.z > 0.0);
        assert_eq!(turn, -separation_turn(&bones, b, a, 1.0));
        bones.set_global_transform_physics(1, at(2.0));
        bones.set_global_transform_physics(3, at(-2.0));
        assert_eq!(separation_turn(&bones, a, b, 1.0), Vec3::ZERO);
    }

    #[test]
    fn contact_turns_tip_outward_without_moving_anchor_or_changing_length() {
        let mut bones = rig();
        let mut garment = Garment::build(&bones, &HashSet::from([1]), "arm").unwrap();
        for (i, x) in [-1.0, 0.0, 1.0].into_iter().enumerate() {
            let mut waist = Bone::new(format!("w{i}"));
            waist.initial_position = Vec3::X * x;
            bones.add_bone(waist);
            let mut hem = Bone::new(format!("h{i}"));
            hem.initial_position = Vec3::new(x, -2.0, 0.0);
            hem.parent_index = 2 + i as i32 * 2;
            bones.add_bone(hem);
        }
        bones.build_hierarchy();
        garment.bind_skirt(&bones, "w0\nw0\nw2");
        assert!(garment.skirt.is_none());
        garment.bind_skirt(&bones, "w0\nw1\nw2");
        let root = Vec3::X * 0.4;
        let tip = root - Vec3::Y * 2.0;
        bones.set_global_transform_physics(0, Mat4::from_translation(root));
        bones.set_global_transform_physics(1, Mat4::from_translation(tip));
        garment.apply(&mut bones, 0.016);
        assert_eq!(position(&bones, 0), root);
        assert!(position(&bones, 1).x > tip.x);
        assert!((position(&bones, 1).distance(root) - 2.0).abs() < 1e-5);
    }

    #[test]
    fn rejects_inactive_unknown_and_overlapping_branches() {
        let bones = rig();
        for name in ["", "missing", "arm\ncloth"] {
            assert!(Garment::build(&bones, &HashSet::from([1]), name).is_none());
        }
        assert!(Garment::build(&bones, &HashSet::new(), "cloth").is_none());
    }

    #[test]
    fn follows_arm_and_damps_relative_motion_until_reset() {
        let mut bones = rig();
        let mut garment = Garment::build(&bones, &HashSet::from([1]), "cloth").unwrap();
        let at = |x| Mat4::from_translation(Vec3::X * x);
        garment.apply(&mut bones, 0.016);
        bones.set_global_transform_physics(0, at(5.0));
        bones.set_global_transform_physics(1, at(6.0));
        garment.apply(&mut bones, 0.016);
        assert!((5.0..5.5).contains(&bones.get_global_transform(1).w_axis.x));
        assert_eq!(bones.get_global_transform(0), at(5.0));
        garment.reset();
        bones.set_global_transform_physics(1, at(2.0));
        garment.apply(&mut bones, 0.016);
        assert_eq!(bones.get_global_transform(1), at(2.0));
    }
}

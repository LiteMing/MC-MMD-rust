//! Post-Bullet sleeve motion in the animated attachment frame.
use crate::skeleton::{BoneManager, BoneTransform};
use std::collections::HashSet;

pub(super) struct Garment {
    sleeves: Vec<Sleeve>,
}

struct Sleeve {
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
            branches.push(Sleeve { anchor, nodes });
        }
        (!branches.is_empty()).then_some(Self { sleeves: branches })
    }

    pub(super) fn reset(&mut self) {
        for sleeve in &mut self.sleeves {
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

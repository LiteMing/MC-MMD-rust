//! MMD 关节（约束）封装
//!
//! 移植自 babylon-mmd 的关节构建逻辑。
//! 使用 Bullet3 btGeneric6DofSpringConstraint。

use glam::{Mat4, Vec3};

use mmd::pmx::joint::Joint as PmxJoint;

use super::bullet_ffi::{
    BulletConstraint, BulletRigidBody, BT_CONSTRAINT_STOP_CFM, BT_CONSTRAINT_STOP_ERP,
};
use super::mmd_rigid_body::pmx_rotation;

fn sanitize_limits(lower: [f32; 3], upper: [f32; 3]) -> ([f32; 3], [f32; 3]) {
    let mut safe_lower = lower;
    let mut safe_upper = upper;
    for axis in 0..3 {
        if !safe_lower[axis].is_finite() || !safe_upper[axis].is_finite() {
            // Bullet represents an unrestricted axis with lower > upper.
            safe_lower[axis] = 1.0;
            safe_upper[axis] = -1.0;
        }
    }
    (safe_lower, safe_upper)
}

/// MMD 关节数据
pub struct MmdJointData {
    /// 关节名称
    pub name: String,
    /// 刚体 A 索引
    pub rigid_body_a_index: i32,
    /// 刚体 B 索引
    pub rigid_body_b_index: i32,
    /// Bullet3 约束
    pub constraint: Option<BulletConstraint>,
}

impl MmdJointData {
    /// 从 PMX 关节数据创建 Bullet3 6DOF 弹簧约束
    ///
    /// 移植自 babylon-mmd buildPhysics() 关节部分。
    pub fn from_pmx(
        pmx_joint: &PmxJoint,
        rb_a: &BulletRigidBody,
        rb_b: &BulletRigidBody,
        rb_a_initial_transform: Mat4,
        rb_b_initial_transform: Mat4,
        initially_touching: bool,
    ) -> Self {
        let position = Vec3::new(
            pmx_joint.position[0],
            pmx_joint.position[1],
            pmx_joint.position[2],
        );

        let rotation = pmx_rotation(pmx_joint.rotation);

        let joint_transform = Mat4::from_rotation_translation(rotation, position);

        // frameA = rbA_initialTransform.inverse() * jointTransform
        // frameB = rbB_initialTransform.inverse() * jointTransform
        let frame_a = rb_a_initial_transform.inverse() * joint_transform;
        let frame_b = rb_b_initial_transform.inverse() * joint_transform;

        let (linear_min, linear_max) =
            sanitize_limits(pmx_joint.position_min, pmx_joint.position_max);
        let (angular_min, angular_max) =
            sanitize_limits(pmx_joint.rotation_min, pmx_joint.rotation_max);

        let constraint = BulletConstraint::new_6dof_spring(rb_a, rb_b, frame_a, frame_b, true);
        if let Some(ref c) = constraint {
            let spans = linear_min.into_iter().zip(linear_max)
                .chain(angular_min.into_iter().zip(angular_max));
            for (axis, (lower, upper)) in spans.enumerate() {
                let narrow = (0.0..0.001).contains(&(upper - lower));
                let cfm = if initially_touching && narrow { 0.02 } else { 0.01 };
                c.set_param(BT_CONSTRAINT_STOP_ERP, 0.24, axis as i32);
                c.set_param(BT_CONSTRAINT_STOP_CFM, cfm, axis as i32);
            }

            c.set_linear_lower_limit(linear_min[0], linear_min[1], linear_min[2]);
            c.set_linear_upper_limit(linear_max[0], linear_max[1], linear_max[2]);
            c.set_angular_lower_limit(angular_min[0], angular_min[1], angular_min[2]);
            c.set_angular_upper_limit(angular_max[0], angular_max[1], angular_max[2]);

            for i in 0..6 {
                let stiffness = if i < 3 {
                    pmx_joint.position_spring[i]
                } else {
                    pmx_joint.rotation_spring[i - 3]
                };
                if stiffness.is_finite() && stiffness > 1e-6 {
                    c.set_stiffness(i as i32, stiffness);
                    c.set_damping(i as i32, 0.95);
                    c.enable_spring(i as i32, true);
                } else {
                    c.enable_spring(i as i32, false);
                }
            }
        }

        Self {
            name: pmx_joint.local_name.clone(),
            rigid_body_a_index: pmx_joint.rigid_body_a_index,
            rigid_body_b_index: pmx_joint.rigid_body_b_index,
            constraint,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::sanitize_limits;

    #[test]
    fn reversed_limits_remain_unrestricted_bullet_axes() {
        let (lower, upper) = sanitize_limits([0.5, f32::NAN, -0.25], [-0.5, 1.0, 0.25]);
        assert_eq!(lower, [0.5, 1.0, -0.25]);
        assert_eq!(upper, [-0.5, -1.0, 0.25]);
    }
}

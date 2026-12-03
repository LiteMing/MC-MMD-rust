use glam::Vec3;

#[derive(Clone, Copy, Debug)]
pub(crate) struct TouchProbe {
    pub bone: usize,
    pub contact: Vec3,
    pub center: Vec3,
    pub direction: Vec3,
    pub radius: f32,
}

impl TouchProbe {
    pub fn attachment_target(self) -> Vec3 {
        self.center + self.direction * self.radius
    }

    pub fn attachment_displacement(self, point: Vec3) -> Vec3 {
        let delta = self.attachment_target() - point;
        let distance = delta.length() / self.radius;
        let weight = ((3.0 - distance) / 1.6).clamp(0.0, 1.0);
        delta.clamp_length_max(self.radius * 1.4) * weight
    }

    pub fn contact_displacement(self, point: Vec3, body_radius: f32) -> Vec3 {
        let delta = point - self.center;
        let distance = delta.length();
        let penetration = self.radius + body_radius - distance;
        if penetration <= 0.0 || delta.dot(self.direction) < -body_radius {
            return Vec3::ZERO;
        }
        delta.try_normalize().unwrap_or(self.direction) * penetration.min(self.radius * 0.6)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pressure_is_local_and_points_away_from_the_contact_sphere() {
        let probe = TouchProbe {
            bone: 1, contact: Vec3::ZERO, center: Vec3::ZERO,
            direction: Vec3::Z, radius: 1.0,
        };
        assert_eq!(probe.contact_displacement(Vec3::Z * 4.0, 0.2), Vec3::ZERO);
        assert_eq!(probe.contact_displacement(-Vec3::Z * 0.4, 0.2), Vec3::ZERO);
        let push = probe.contact_displacement(Vec3::Z * 0.7, 0.1);
        assert!((push - Vec3::Z * 0.4).length() < 1e-5);
        assert_eq!(probe.attachment_target(), Vec3::Z);
    }

    #[test]
    fn attachment_falls_off_beyond_the_contact_area() {
        let probe = TouchProbe {
            bone: 1,
            contact: Vec3::ZERO,
            center: Vec3::ZERO,
            direction: Vec3::Z,
            radius: 1.0,
        };
        assert_eq!(probe.attachment_displacement(Vec3::ZERO), Vec3::Z);
        assert!(probe.attachment_displacement(Vec3::NEG_Z).length() < 1.0);
        assert_eq!(probe.attachment_displacement(Vec3::NEG_Z * 2.0), Vec3::ZERO);
    }
}

use glam::{Mat4, Quat, Vec3};

use crate::physics::breast_physics::{BreastGrab, BreastPhysics};
use crate::physics::{ClothGrab, MMDPhysics};
use crate::skeleton::BoneManager;

use super::arrangement_rig::ArrangementRig;
use super::{RuntimeVertex, VertexWeight};

const MAX_TWIST_RAD: f32 = 75.0 * std::f32::consts::PI / 180.0;
const FINGER_MAX_ANGLE: f32 = 55.0 * std::f32::consts::PI / 180.0;
const DRAG_OMEGA: f32 = 11.5;
const RELEASE_OMEGA: f32 = 9.0;
const RELEASE_ZETA: f32 = 0.88;
const TOUCH_SKIN_OMEGA: f32 = 12.5;
const SETTLE_EPS: f32 = 0.002;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum PinchBoneTarget {
    None,
    Finger { bone: usize, parent_finger: Option<usize> },
    ClothTip { bone: usize },
    BreastBullet { bone: usize },
    BreastProcedural { bone: usize },
}

#[derive(Clone, Copy, Debug)]
pub(crate) struct PinchUniforms {
    pub center: Vec3,
    pub strength: f32,
    pub normal: Vec3,
    pub half_gap: f32,
    pub axis: Vec3,
    pub finger_radius: f32,
    pub twist_rad: f32,
    pub indent_depth: f32,
    pub bulge_height: f32,
    pub influence_radius: f32,
}

impl PinchUniforms {
    pub(crate) fn to_array(self) -> [f32; 16] {
        [
            self.center.x, self.center.y, self.center.z, self.strength,
            self.normal.x, self.normal.y, self.normal.z, self.half_gap,
            self.axis.x, self.axis.y, self.axis.z, self.finger_radius,
            self.twist_rad, self.indent_depth, self.bulge_height, self.influence_radius,
        ]
    }
}

#[derive(Clone, Debug)]
struct PinchSession {
    anchor_bone: usize,
    center_local: Vec3,
    normal_local: Vec3,
    axis_local: Vec3,
    /// Contact point expressed in the physics target bone's local space (differs from
    /// `center_local` when an unbound cloth/breast child bone climbs to an ancestor rigid body).
    target_contact_local: Vec3,
    max_half_span: f32,
    min_half_span: f32,
    finger_radius: f32,
    influence_radius: f32,
    bone_target: PinchBoneTarget,
    active: bool,
    target_squeeze: f32,
    target_twist: f32,
    squeeze: f32,
    squeeze_vel: f32,
    twist: f32,
    twist_vel: f32,
}

#[derive(Clone, Debug)]
struct TouchSkinSession {
    bone: usize,
    contact_local: Vec3,
    normal_local: Vec3,
    radius: f32,
    strength: f32,
    vel: f32,
}

#[derive(Default)]
pub(crate) struct BodyPinchState {
    session: Option<PinchSession>,
    touch_skin: Option<TouchSkinSession>,
}

impl BodyPinchState {
    pub(crate) fn clear(&mut self) {
        self.session = None;
        self.touch_skin = None;
    }

    pub(crate) fn step_touch_skin(
        &mut self,
        bones: &BoneManager,
        probe: Option<crate::physics::touch_probe::TouchProbe>,
        dt: f32,
    ) {
        let dt = if dt.is_finite() && dt > 0.0 { dt.min(0.08) } else { 0.0 };
        if let Some(p) = probe {
            if bones.get_bone(p.bone).is_some() && p.radius.is_finite() && p.radius > 1e-4 {
                let inv = bones.get_global_transform(p.bone).inverse();
                // Probe direction points inward along the view ray; outward surface normal is -direction.
                let outward_local = inv.transform_vector3(-p.direction).normalize_or_zero();
                if outward_local.length_squared() > 0.5 && p.contact.is_finite() {
                    let s = self.touch_skin.get_or_insert(TouchSkinSession {
                        bone: p.bone,
                        contact_local: p.contact,
                        normal_local: outward_local,
                        radius: p.radius,
                        strength: 0.0,
                        vel: 0.0,
                    });
                    s.bone = p.bone;
                    s.contact_local = p.contact;
                    s.normal_local = outward_local;
                    s.radius = p.radius;
                    if dt > 0.0 {
                        step_damped_scalar(&mut s.strength, &mut s.vel, 1.0, TOUCH_SKIN_OMEGA, 0.95, dt);
                        s.strength = s.strength.clamp(0.0, 1.0);
                    }
                    return;
                }
            }
        }
        if let Some(s) = self.touch_skin.as_mut() {
            if dt > 0.0 {
                step_damped_scalar(&mut s.strength, &mut s.vel, 0.0, RELEASE_OMEGA, 0.90, dt);
                s.strength = s.strength.clamp(0.0, 1.0);
            }
            if s.strength < SETTLE_EPS && s.vel.abs() < 0.01 {
                self.touch_skin = None;
            }
        }
    }

    #[cfg(test)]
    pub(crate) fn is_active(&self) -> bool {
        self.session.is_some()
    }

    /// Begin a new pinch anchored in `bone`'s local space and return the measured minimum full span
    /// (in PMX model units) after probing local mesh protrusion between the two fingers.
    #[allow(clippy::too_many_arguments)]
    pub(crate) fn begin(
        &mut self,
        bones: &BoneManager,
        rig: &ArrangementRig,
        physics: Option<&MMDPhysics>,
        breast_physics: Option<&BreastPhysics>,
        vertices: &[RuntimeVertex],
        weights: &[VertexWeight],
        bone: usize,
        center_model: Vec3,
        normal_model: Vec3,
        axis_model: Vec3,
        max_span_model: f32,
        min_flat_span_model: f32,
    ) -> f32 {
        if bones.get_bone(bone).is_none()
            || !center_model.is_finite()
            || !normal_model.is_finite()
            || !axis_model.is_finite()
            || !max_span_model.is_finite()
            || max_span_model <= 1e-4
        {
            self.session = None;
            return min_flat_span_model.max(0.0);
        }

        let normal = normal_model.normalize_or_zero();
        if normal.length_squared() < 0.5 {
            self.session = None;
            return min_flat_span_model.max(0.0);
        }
        let mut axis = axis_model.reject_from_normalized(normal).normalize_or_zero();
        if axis.length_squared() < 0.5 {
            let fallback = if normal.y.abs() < 0.9 { Vec3::Y } else { Vec3::X };
            axis = fallback.cross(normal).normalize_or_zero();
        }

        let max_half_span = (max_span_model * 0.5).clamp(0.04, 2.5);
        let min_flat_half = (min_flat_span_model * 0.5).clamp(0.01, max_half_span * 0.85);
        let finger_radius = (max_half_span * 0.34).clamp(0.03, 0.32);
        let influence_radius = (max_half_span * 2.2).clamp(0.18, 2.8);

        let measured_min_span = measure_pinch_protrusion_span(
            bones,
            vertices,
            weights,
            center_model,
            normal,
            axis,
            max_half_span,
            finger_radius,
            min_flat_half * 2.0,
        );
        let min_half_span = (measured_min_span * 0.5).clamp(min_flat_half, max_half_span * 0.85);

        let inv = bones.get_global_transform(bone).inverse();
        let center_local = inv.transform_point3(center_model);
        let normal_local = inv.transform_vector3(normal).normalize_or_zero();
        let axis_local = inv.transform_vector3(axis).normalize_or_zero();
        if !center_local.is_finite() || normal_local.length_squared() < 0.5 || axis_local.length_squared() < 0.5 {
            self.session = None;
            return min_half_span * 2.0;
        }

        let bone_target = classify_pinch_bone_target(bones, rig, physics, breast_physics, bone);
        let target_contact_local = match bone_target {
            PinchBoneTarget::ClothTip { bone: target }
            | PinchBoneTarget::BreastBullet { bone: target }
            | PinchBoneTarget::BreastProcedural { bone: target }
                if target != bone =>
            {
                let local = bones.get_global_transform(target).inverse().transform_point3(center_model);
                if local.is_finite() { local } else { center_local }
            }
            _ => center_local,
        };
        self.session = Some(PinchSession {
            anchor_bone: bone,
            center_local,
            normal_local,
            axis_local,
            target_contact_local,
            max_half_span,
            min_half_span,
            finger_radius,
            influence_radius,
            bone_target,
            active: true,
            target_squeeze: 0.0,
            target_twist: 0.0,
            squeeze: 0.0,
            squeeze_vel: 0.0,
            twist: 0.0,
            twist_vel: 0.0,
        });
        min_half_span * 2.0
    }

    pub(crate) fn update(&mut self, squeeze: f32, twist_rad: f32, max_span_model: f32) {
        let Some(s) = self.session.as_mut() else { return };
        if !s.active {
            return;
        }
        if squeeze.is_finite() {
            s.target_squeeze = squeeze.clamp(0.0, 1.0);
        }
        if twist_rad.is_finite() {
            s.target_twist = twist_rad.clamp(-MAX_TWIST_RAD, MAX_TWIST_RAD);
        }
        if max_span_model.is_finite() && max_span_model > 1e-4 {
            let half = (max_span_model * 0.5).clamp(0.04, 3.0);
            s.max_half_span = half.max(s.min_half_span);
            s.finger_radius = (s.max_half_span * 0.34).clamp(0.03, 0.32);
            s.influence_radius = (s.max_half_span * 2.2).clamp(0.18, 3.2);
        }
    }

    pub(crate) fn end(&mut self, smooth: bool) {
        if !smooth {
            self.session = None;
            return;
        }
        if let Some(s) = self.session.as_mut() {
            s.active = false;
            s.target_squeeze = 0.0;
            s.target_twist = 0.0;
        }
    }

    /// Advance pinch springs and apply pre-physics protruding finger bone twist/flex.
    pub(crate) fn step_and_apply_kinematics(&mut self, bones: &mut BoneManager, dt: f32) {
        let Some(s) = self.session.as_mut() else { return };
        let dt = if dt.is_finite() && dt > 0.0 { dt.min(0.08) } else { 0.0 };

        if dt > 0.0 {
            if s.active {
                step_damped_scalar(&mut s.squeeze, &mut s.squeeze_vel, s.target_squeeze, DRAG_OMEGA, 1.0, dt);
                step_damped_scalar(&mut s.twist, &mut s.twist_vel, s.target_twist, DRAG_OMEGA, 1.0, dt);
            } else {
                step_damped_scalar(&mut s.squeeze, &mut s.squeeze_vel, 0.0, RELEASE_OMEGA, RELEASE_ZETA, dt);
                step_damped_scalar(&mut s.twist, &mut s.twist_vel, 0.0, RELEASE_OMEGA, RELEASE_ZETA, dt);
            }
            s.squeeze = s.squeeze.clamp(0.0, 1.15);
            s.twist = s.twist.clamp(-MAX_TWIST_RAD * 1.15, MAX_TWIST_RAD * 1.15);
        }

        if !s.active
            && s.squeeze.abs() < SETTLE_EPS
            && s.squeeze_vel.abs() < 0.01
            && s.twist.abs() < SETTLE_EPS
            && s.twist_vel.abs() < 0.01
        {
            self.session = None;
            return;
        }

        if let PinchBoneTarget::Finger { bone, parent_finger } = s.bone_target {
            let mat = bones.get_global_transform(s.anchor_bone);
            let normal = mat.transform_vector3(s.normal_local).normalize_or_zero();
            let axis = mat.transform_vector3(s.axis_local).reject_from_normalized(normal).normalize_or_zero();
            let v_axis = normal.cross(axis).normalize_or_zero();
            if normal.length_squared() > 0.5 && v_axis.length_squared() > 0.5 {
                let twist_angle = (s.twist * 0.85).clamp(-FINGER_MAX_ANGLE, FINGER_MAX_ANGLE);
                let flex_angle = (s.squeeze * 0.16).clamp(0.0, 0.20);
                let rot_vec = normal * twist_angle + v_axis * flex_angle;
                let total = rot_vec.length();
                let clamped_vec = if total > FINGER_MAX_ANGLE {
                    rot_vec * (FINGER_MAX_ANGLE / total)
                } else {
                    rot_vec
                };
                if clamped_vec.length_squared() > 1e-8 {
                    if let Some(parent) = parent_finger {
                        apply_bone_delta(bones, parent, clamped_vec * 0.35);
                        apply_bone_delta(bones, bone, clamped_vec * 0.65);
                    } else {
                        apply_bone_delta(bones, bone, clamped_vec);
                    }
                }
            }
        }
    }

    pub(crate) fn uniforms(&self, bones: &BoneManager) -> Option<PinchUniforms> {
        let s = self.session.as_ref()?;
        let strength = s.squeeze.clamp(0.0, 1.0);
        if strength <= 1e-4 && s.twist.abs() <= 1e-4 {
            return None;
        }
        let mat = bones.get_global_transform(s.anchor_bone);
        let center = mat.transform_point3(s.center_local);
        let normal = mat.transform_vector3(s.normal_local).normalize_or_zero();
        let axis = mat.transform_vector3(s.axis_local).reject_from_normalized(normal).normalize_or_zero();
        if !center.is_finite() || normal.length_squared() < 0.5 || axis.length_squared() < 0.5 {
            return None;
        }
        let half_gap = s.max_half_span + (s.min_half_span - s.max_half_span) * strength;
        // Restrained physical depth prevents outer skin/clothes from punching past inner layers even at 10 cm span.
        let indent_depth = (s.max_half_span * 0.12).clamp(0.015, 0.055);
        let bulge_height = (s.max_half_span * 0.08).clamp(0.008, 0.032);
        Some(PinchUniforms {
            center,
            strength,
            normal,
            half_gap,
            axis,
            finger_radius: s.finger_radius,
            twist_rad: s.twist,
            indent_depth,
            bulge_height,
            influence_radius: s.influence_radius,
        })
    }

    pub(crate) fn active_or_touch_uniforms(&self, bones: &BoneManager) -> Option<PinchUniforms> {
        if let Some(pinch) = self.uniforms(bones) {
            return Some(pinch);
        }
        let t = self.touch_skin.as_ref()?;
        let raw = t.strength.clamp(0.0, 1.0);
        if raw <= 1e-4 {
            return None;
        }
        // J-curve ease-in so touch indentation appears gently instead of popping.
        let strength = (0.15 * raw + 0.85 * raw * raw).clamp(0.0, 1.0);
        let mat = bones.get_global_transform(t.bone);
        let center = mat.transform_point3(t.contact_local);
        let normal = mat.transform_vector3(t.normal_local).normalize_or_zero();
        if !center.is_finite() || normal.length_squared() < 0.5 {
            return None;
        }
        let ref_vec = if normal.y.abs() < 0.9 { Vec3::Y } else { Vec3::X };
        let axis = ref_vec.cross(normal).normalize_or_zero();
        if axis.length_squared() < 0.5 {
            return None;
        }
        let finger_radius = (t.radius * 0.85).clamp(0.08, 1.6);
        let indent_depth = (t.radius * 0.16).clamp(0.015, 0.050);
        let bulge_height = indent_depth * 0.30;
        let influence_radius = (finger_radius * 2.5).clamp(0.24, 3.6);
        Some(PinchUniforms {
            center,
            strength,
            normal,
            half_gap: 0.0, // <= 1e-4 selects smooth single-sphere soft-tissue press mode.
            axis,
            finger_radius,
            twist_rad: 0.0,
            indent_depth,
            bulge_height,
            influence_radius,
        })
    }

    pub(crate) fn bullet_cloth_grab(&self, bones: &BoneManager) -> Option<ClothGrab> {
        let s = self.session.as_ref()?;
        let u = self.uniforms(bones)?;
        match s.bone_target {
            PinchBoneTarget::ClothTip { bone } => {
                let target_model = u.center + u.normal * (u.bulge_height * 0.8 * u.strength);
                Some(ClothGrab {
                    bone,
                    contact_local: s.target_contact_local,
                    target_model,
                    is_breast: false,
                    nodes: Vec::new(),
                    twist_torque_model: u.normal * (u.twist_rad * 150.0),
                })
            }
            PinchBoneTarget::BreastBullet { bone } => {
                let target_model = u.center - u.normal * (u.indent_depth * 1.6 * u.strength);
                Some(ClothGrab {
                    bone,
                    contact_local: s.target_contact_local,
                    target_model,
                    is_breast: true,
                    nodes: Vec::new(),
                    twist_torque_model: u.normal * (u.twist_rad * 130.0),
                })
            }
            _ => None,
        }
    }

    pub(crate) fn procedural_breast_grab(&self, bones: &BoneManager) -> Option<BreastGrab> {
        let s = self.session.as_ref()?;
        let PinchBoneTarget::BreastProcedural { bone } = s.bone_target else { return None };
        let u = self.uniforms(bones)?;
        Some(BreastGrab {
            bone,
            contact_local: s.target_contact_local,
            target_model: u.center - u.normal * (u.indent_depth * 2.2 * u.strength),
            twist_rad: u.twist_rad,
        })
    }
}

/// CPU skinning counterpart of the C² spatial-only soft-tissue pinch & touch field in `compute_skinning.comp.glsl`.
/// Position displacement depends strictly on spatial position `pos` (never per-vertex `nor`), mathematically
/// guaranteeing zero seam splitting across hard-edge / UV / material boundaries, while the monotone inner depth
/// envelope preserves layer ordering so inner skin/underlayers never punch through outer surfaces.
pub(crate) fn deform_vertex(pos: &mut Vec3, nor: &mut Vec3, u: &PinchUniforms) {
    if u.strength <= 1e-4 && u.twist_rad.abs() <= 1e-4 {
        return;
    }
    let d = *pos - u.center;
    let r_lim = u.influence_radius;
    if d.length_squared() >= r_lim * r_lim {
        return;
    }
    let v_axis = u.normal.cross(u.axis).normalize_or_zero();
    if v_axis.length_squared() < 0.5 {
        return;
    }

    let coord_u = d.dot(u.axis);
    let coord_v = d.dot(v_axis);
    let coord_w = d.dot(u.normal);

    // Asymmetric monotone depth window:
    // - Outer (cw >= 0): compact falloff.
    // - Inner (cw < 0): wide smooth envelope with |d(indent)/dw| < 0.45 < 1 so inner layers move
    //   slightly with the outer layer and never invert/clip through it, while far backfaces stay 0.
    let outer_d = (r_lim * 0.45).max(0.08);
    let inner_d = (u.indent_depth * 3.8).max(r_lim * 0.42).max(0.12);
    let w_norm = if coord_w >= 0.0 { coord_w / outer_d } else { coord_w / inner_d };
    let depth_win = (-(w_norm * w_norm)).exp();
    if depth_win <= 1e-4 {
        return;
    }

    let rf = u.finger_radius.max(1e-4);
    let inv_rf2 = 1.0 / (rf * rf);
    let r_sq = coord_u * coord_u + coord_v * coord_v;

    if u.half_gap <= 1e-4 {
        // Single-sphere soft-tissue press (Shift + left-drag touch probe).
        let g = (-r_sq * inv_rf2).exp();
        let r = r_sq.sqrt();
        let ring_n = (r - rf * 1.25) / (rf * 0.55);
        let ring = (-(ring_n * ring_n)).exp();
        let indent = -u.indent_depth * u.strength * g * depth_win;
        let bulge = u.bulge_height * u.strength * ring * depth_win;
        let dh = indent + bulge;
        *pos += u.normal * dh;

        let grad_boost = 1.45;
        let mut grad_u = grad_boost * u.indent_depth * u.strength * depth_win * 2.0 * inv_rf2 * coord_u * g;
        let mut grad_v = grad_boost * u.indent_depth * u.strength * depth_win * 2.0 * inv_rf2 * coord_v * g;
        if r > 1e-5 {
            let ring_slope = -grad_boost * u.bulge_height * u.strength * depth_win * ring * 2.0 * ring_n / (rf * 0.55);
            grad_u += ring_slope * (coord_u / r);
            grad_v += ring_slope * (coord_v / r);
        }
        let grad_len = (grad_u * grad_u + grad_v * grad_v).sqrt();
        if grad_len > 0.72 {
            let s = 0.72 / grad_len;
            grad_u *= s;
            grad_v *= s;
        }
        let candidate = *nor - u.axis * grad_u - v_axis * grad_v;
        if candidate.length_squared() > 1e-8 {
            *nor = candidate.normalize();
        }
        return;
    }

    // Two-finger pinch & twist (Alt + left-drag).
    let du1 = coord_u - u.half_gap;
    let du2 = coord_u + u.half_gap;
    let g1 = (-(du1 * du1 + coord_v * coord_v) * inv_rf2).exp();
    let g2 = (-(du2 * du2 + coord_v * coord_v) * inv_rf2).exp();

    let indent = -u.indent_depth * u.strength * (g1 + g2) * depth_win;

    let band_u = (u.half_gap * 1.15).max(rf);
    let band_v = rf * 1.25;
    let bu = coord_u / band_u;
    let bv = coord_v / band_v;
    let between = (-(bu * bu + bv * bv)).exp();
    let shift_u = -coord_u * (0.28 * u.strength) * between * depth_win;

    let mid_u = (u.half_gap * 0.55).max(rf * 0.55);
    let mid_v = rf * 0.9;
    let mu = coord_u / mid_u;
    let mv = coord_v / mid_v;
    let center_g = (-(mu * mu + mv * mv)).exp();
    let bulge = u.bulge_height
        * u.strength
        * center_g
        * depth_win
        * (1.0 - 0.65 * (g1 + g2).clamp(0.0, 1.0));

    let dh = indent + bulge;
    let new_u = coord_u + shift_u;
    let new_v = coord_v;

    let twist_sigma2 = (r_lim * r_lim * 0.36).max(1e-5);
    let twist_w = (-r_sq / twist_sigma2).exp() * depth_win;
    let ang = u.twist_rad * twist_w;
    let (sa, ca) = ang.sin_cos();
    let rot_u = new_u * ca - new_v * sa;
    let rot_v = new_u * sa + new_v * ca;

    *pos = u.center + u.axis * rot_u + v_axis * rot_v + u.normal * (coord_w + dh);

    // Analytic height-field gradient for crisp lighting on the two pressed fingertip dimples.
    let grad_boost = 1.45;
    let grad_scale = grad_boost * u.indent_depth * u.strength * depth_win * 2.0 * inv_rf2;
    let mut grad_u = grad_scale * (du1 * g1 + du2 * g2);
    let mut grad_v = grad_scale * coord_v * (g1 + g2);
    let bulge_scale = grad_boost * u.bulge_height * u.strength * depth_win * center_g * 2.0;
    grad_u -= bulge_scale * coord_u / (mid_u * mid_u);
    grad_v -= bulge_scale * coord_v / (mid_v * mid_v);
    let grad_len = (grad_u * grad_u + grad_v * grad_v).sqrt();
    if grad_len > 0.72 {
        let s = 0.72 / grad_len;
        grad_u *= s;
        grad_v *= s;
    }

    let n_u = nor.dot(u.axis) - grad_u;
    let n_v = nor.dot(v_axis) - grad_v;
    let n_w = nor.dot(u.normal);
    let rn_u = n_u * ca - n_v * sa;
    let rn_v = n_u * sa + n_v * ca;
    let candidate = u.axis * rn_u + v_axis * rn_v + u.normal * n_w;
    if candidate.length_squared() > 1e-8 {
        *nor = candidate.normalize();
    }
}

fn is_finger_bone_name(name: &str) -> bool {
    let lower = name.to_ascii_lowercase();
    if lower.contains("wrist") || lower.contains("palm") || name.contains("手首") || name.contains("手掌") {
        return false;
    }
    ["親指", "人指", "人差", "中指", "薬指", "小指", "thumb", "index", "middle", "ring", "pinky", "little"]
        .iter()
        .any(|k| name.contains(k) || lower.contains(k))
}

fn classify_pinch_bone_target(
    bones: &BoneManager,
    rig: &ArrangementRig,
    physics: Option<&MMDPhysics>,
    breast_physics: Option<&BreastPhysics>,
    bone: usize,
) -> PinchBoneTarget {
    if let Some(bp) = breast_physics {
        if bp.owns_bone(bones, bone) {
            return PinchBoneTarget::BreastProcedural { bone };
        }
    }
    if let Some(p) = physics {
        let mut cursor = bone;
        for _ in 0..8 {
            if p.is_breast_rigid_bone(cursor) {
                return PinchBoneTarget::BreastBullet { bone: cursor };
            }
            let Ok(parent) = usize::try_from(bones.parent_index(cursor)) else { break };
            cursor = parent;
        }
    }
    if bones.bone_name(bone).is_some_and(is_finger_bone_name) {
        let parent_finger = usize::try_from(bones.parent_index(bone))
            .ok()
            .filter(|&p| bones.bone_name(p).is_some_and(is_finger_bone_name));
        return PinchBoneTarget::Finger { bone, parent_finger };
    }
    if rig.movable(bone) {
        if let Some(p) = physics {
            let mut cursor = bone;
            for _ in 0..bones.bone_count() {
                if p.has_dynamic_body_for_bone(cursor) {
                    return PinchBoneTarget::ClothTip { bone: cursor };
                }
                let Ok(parent) = usize::try_from(bones.parent_index(cursor)) else { break };
                if !rig.movable(parent) {
                    break;
                }
                cursor = parent;
            }
        }
    }
    PinchBoneTarget::None
}

/// Two-stage local vertex skinning + dual-sidewall closure test.
/// Distinguishes protruding geometry (fingers, ears, pigtails) from broad curved surfaces (cheeks, thighs).
#[allow(clippy::too_many_arguments)]
fn measure_pinch_protrusion_span(
    bones: &BoneManager,
    vertices: &[RuntimeVertex],
    weights: &[VertexWeight],
    center: Vec3,
    normal: Vec3,
    axis: Vec3,
    max_half_span: f32,
    finger_radius: f32,
    min_flat_span: f32,
) -> f32 {
    let count = vertices.len().min(weights.len());
    if count == 0 {
        return min_flat_span;
    }
    let skin_mats = bones.get_skinning_matrices();
    let v_axis = normal.cross(axis).normalize_or_zero();
    if v_axis.length_squared() < 0.5 {
        return min_flat_span;
    }

    let coarse_r = max_half_span * 1.8;
    let coarse_r_sq = coarse_r * coarse_r;
    let u_lim = max_half_span * 1.15;
    let v_lim = (finger_radius * 1.15).max(max_half_span * 0.45);
    let n_min = -max_half_span * 1.1;
    let n_max = max_half_span * 0.85;

    let mut pos_wall: Vec<f32> = Vec::new();
    let mut neg_wall: Vec<f32> = Vec::new();
    let mut outer_surface_u: Vec<f32> = Vec::new();

    for i in 0..count {
        let primary_bone = match weights[i] {
            VertexWeight::Bdef1 { bone } => bone,
            VertexWeight::Bdef2 { bones, weight } | VertexWeight::Sdef { bones, weight, .. } => {
                if weight >= 0.5 { bones[0] } else { bones[1] }
            }
            VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } => {
                let mut best = 0usize;
                for k in 1..4 {
                    if weights[k] > weights[best] { best = k; }
                }
                bones[best]
            }
        };
        let Some(&m0) = usize::try_from(primary_bone).ok().and_then(|idx| skin_mats.get(idx)) else {
            continue;
        };
        let p_coarse = m0.transform_point3(vertices[i].position);
        if p_coarse.distance_squared(center) > coarse_r_sq {
            continue;
        }

        // Full 4-bone linear skinning only for local neighborhood vertices.
        let (p, n) = skin_vertex_full(vertices[i].position, vertices[i].normal, &weights[i], skin_mats);
        let rel = p - center;
        let cu = rel.dot(axis);
        let cv = rel.dot(v_axis);
        let cw = rel.dot(normal);
        if cu.abs() > u_lim || cv.abs() > v_lim || cw < n_min || cw > n_max {
            continue;
        }

        let dot_u = n.dot(axis);
        if cu > 0.0 && dot_u >= 0.50 {
            pos_wall.push(cu);
        } else if cu < 0.0 && -dot_u >= 0.50 {
            neg_wall.push(cu);
        }
        if cw.abs() <= max_half_span * 0.45 && n.dot(normal) >= 0.25 {
            outer_surface_u.push(cu);
        }
    }

    if pos_wall.len() < 2 || neg_wall.len() < 2 {
        return min_flat_span;
    }
    pos_wall.sort_by(f32::total_cmp);
    neg_wall.sort_by(f32::total_cmp);
    let u_pos = pos_wall[(pos_wall.len() * 9) / 10];
    let u_neg = neg_wall[neg_wall.len() / 10];
    let span = u_pos - u_neg;
    if span <= min_flat_span || u_pos >= max_half_span * 0.90 || -u_neg >= max_half_span * 0.90 {
        return min_flat_span;
    }

    // Verify outer closure: a genuine protrusion (finger/ear) has almost no continuous surface
    // extending past [u_neg - margin, u_pos + margin] in the shallow depth band.
    let margin = (max_half_span * 0.15).max(0.02);
    let outside = outer_surface_u
        .iter()
        .filter(|&&u| u > u_pos + margin || u < u_neg - margin)
        .count();
    if outside > (outer_surface_u.len() / 5).max(2) {
        return min_flat_span;
    }

    // Retain ~22% soft compression give while stopping the fingers on solid protruding anatomy.
    (span * 0.78).clamp(min_flat_span, max_half_span * 1.7)
}

fn skin_vertex_full(pos: Vec3, nor: Vec3, weight: &VertexWeight, mats: &[Mat4]) -> (Vec3, Vec3) {
    let mut sum = Mat4::ZERO;
    let mut total = 0.0_f32;
    let mut accum = |bone: i32, w: f32| {
        if w > 0.0 {
            if let Some(&m) = usize::try_from(bone).ok().and_then(|idx| mats.get(idx)) {
                sum += m * w;
                total += w;
            }
        }
    };
    match *weight {
        VertexWeight::Bdef1 { bone } => accum(bone, 1.0),
        VertexWeight::Bdef2 { bones, weight } | VertexWeight::Sdef { bones, weight, .. } => {
            accum(bones[0], weight);
            accum(bones[1], 1.0 - weight);
        }
        VertexWeight::Bdef4 { bones, weights } | VertexWeight::Qdef { bones, weights } => {
            for k in 0..4 {
                accum(bones[k], weights[k]);
            }
        }
    }
    if total <= 1e-5 {
        return (pos, nor);
    }
    let mat = sum * (1.0 / total);
    let p = mat.transform_point3(pos);
    let n = mat.transform_vector3(nor).normalize_or_zero();
    (p, if n.length_squared() > 1e-6 { n } else { nor })
}

fn apply_bone_delta(bones: &mut BoneManager, bone: usize, rot_vec: Vec3) {
    let angle = rot_vec.length();
    if !angle.is_finite() || angle < 1e-6 {
        return;
    }
    let q = Quat::from_axis_angle(rot_vec / angle, angle);
    let mat = bones.get_global_transform(bone);
    let (_, rot, pos) = mat.to_scale_rotation_translation();
    bones.apply_world_rotation(bone, Mat4::from_rotation_translation((q * rot).normalize(), pos));
}

fn step_damped_scalar(val: &mut f32, vel: &mut f32, target: f32, omega: f32, zeta: f32, dt: f32) {
    let substeps = 4;
    let h = dt / substeps as f32;
    let k = omega * omega;
    let c = 2.0 * zeta * omega;
    for _ in 0..substeps {
        let acc = (target - *val) * k - *vel * c;
        *vel += acc * h;
        *val += *vel * h;
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::skeleton::BoneLink;

    fn make_bone(name: &str, parent: i32, pos: Vec3) -> BoneLink {
        let mut b = BoneLink::new(name.into());
        b.parent_index = parent;
        b.initial_position = pos;
        b
    }

    #[test]
    fn protrusion_measurement_stops_on_finger_cylinder_but_allows_flat_cheek_to_close() {
        let mut bones = BoneManager::new();
        bones.add_bone(make_bone("左人指２", -1, Vec3::ZERO));
        bones.build_hierarchy();
        bones.update_transforms(false);
        bones.update_skinning_matrices();

        // 1. Finger-like cylinder along Y of radius 0.10 (full width 0.20, max_span = 0.56).
        let mut vertices = Vec::new();
        for iy in -2..=2 {
            for seg in 0..16 {
                let a = seg as f32 * std::f32::consts::TAU / 16.0;
                let n = Vec3::new(a.cos(), 0.0, a.sin());
                vertices.push(RuntimeVertex {
                    position: Vec3::new(n.x * 0.10, iy as f32 * 0.05, n.z * 0.10),
                    normal: n,
                    uv: glam::Vec2::ZERO,
                });
            }
        }
        let weights = vec![VertexWeight::Bdef1 { bone: 0 }; vertices.len()];
        let finger_min = measure_pinch_protrusion_span(
            &bones,
            &vertices,
            &weights,
            Vec3::new(0.0, 0.0, 0.10),
            Vec3::Z,
            Vec3::X,
            0.28,
            0.10,
            0.056,
        );
        assert!(finger_min > 0.13 && finger_min < 0.19, "finger protrusion should stop fingers near cylinder thickness, got {}", finger_min);

        // 2. Broad curved cheek (radius 1.0 >> max_half_span 0.28): must collapse down to flat min_span.
        let mut cheek_verts = Vec::new();
        for ix in -6..=6 {
            for iy in -3..=3 {
                let ax = ix as f32 * 0.08;
                let ay = iy as f32 * 0.08;
                let n = Vec3::new(ax.sin(), ay.sin(), (1.0 - ax.sin().powi(2) - ay.sin().powi(2)).max(0.05).sqrt()).normalize();
                cheek_verts.push(RuntimeVertex {
                    position: n * 1.0 - Vec3::Z,
                    normal: n,
                    uv: glam::Vec2::ZERO,
                });
            }
        }
        let cheek_weights = vec![VertexWeight::Bdef1 { bone: 0 }; cheek_verts.len()];
        let cheek_min = measure_pinch_protrusion_span(
            &bones,
            &cheek_verts,
            &cheek_weights,
            Vec3::ZERO,
            Vec3::Z,
            Vec3::X,
            0.28,
            0.10,
            0.056,
        );
        assert!((cheek_min - 0.056).abs() < 1e-5, "broad cheek surface should allow full flat closure, got {}", cheek_min);
    }

    #[test]
    fn soft_tissue_pinch_is_seam_free_order_preserving_and_supports_single_sphere_touch() {
        let u = PinchUniforms {
            center: Vec3::ZERO,
            strength: 1.0,
            normal: Vec3::Z,
            half_gap: 0.15,
            axis: Vec3::X,
            finger_radius: 0.08,
            twist_rad: 0.25,
            indent_depth: 0.045,
            bulge_height: 0.025,
            influence_radius: 0.60,
        };
        // 1. Fingertip indents inward (-Z).
        let mut tip_pos = Vec3::new(0.15, 0.0, 0.0);
        let mut tip_nor = Vec3::Z;
        deform_vertex(&mut tip_pos, &mut tip_nor, &u);
        assert!(tip_pos.z < -0.02, "fingertip contact must indent inward (-Z), got {}", tip_pos.z);

        // 2. Seam invariance: coincident vertices with divergent normals MUST get identical positions!
        let mut seam_a_pos = Vec3::new(0.12, 0.03, 0.0);
        let mut seam_a_nor = Vec3::Z;
        let mut seam_b_pos = Vec3::new(0.12, 0.03, 0.0);
        let mut seam_b_nor = Vec3::new(0.8, 0.5, 0.1).normalize();
        deform_vertex(&mut seam_a_pos, &mut seam_a_nor, &u);
        deform_vertex(&mut seam_b_pos, &mut seam_b_nor, &u);
        assert!(seam_a_pos.abs_diff_eq(seam_b_pos, 1e-6), "seam vertices must never split apart");

        // 3. Layer-order preservation: inner layer (z = -0.02) stays strictly behind outer layer (z = 0.0).
        let mut inner_pos = Vec3::new(0.15, 0.0, -0.02);
        let mut inner_nor = Vec3::Z;
        deform_vertex(&mut inner_pos, &mut inner_nor, &u);
        assert!(inner_pos.z < tip_pos.z - 0.005, "inner layer must never punch through outer layer: inner={}, outer={}", inner_pos.z, tip_pos.z);

        // 4. Center between fingers bulges slightly outward (+Z).
        let mut mid_pos = Vec3::ZERO;
        let mut mid_nor = Vec3::Z;
        deform_vertex(&mut mid_pos, &mut mid_nor, &u);
        assert!(mid_pos.z > 0.005, "center between fingers should bulge slightly outward (+Z), got {}", mid_pos.z);

        // 5. Far opposite backface (outside influence radius) is untouched.
        let mut back_pos = Vec3::new(0.15, 0.0, -0.80);
        let mut back_nor = Vec3::NEG_Z;
        deform_vertex(&mut back_pos, &mut back_nor, &u);
        assert!((back_pos.z - (-0.80)).abs() < 1e-6);

        // 6. Single-sphere Shift touch mode (half_gap = 0.0) smoothly indents center.
        let touch_u = PinchUniforms { half_gap: 0.0, twist_rad: 0.0, ..u };
        let mut center_p = Vec3::ZERO;
        let mut center_n = Vec3::Z;
        deform_vertex(&mut center_p, &mut center_n, &touch_u);
        assert!(center_p.z < -0.03, "single-sphere touch must indent center inward, got {}", center_p.z);
    }

    #[test]
    fn finger_pinch_twists_protruding_finger_bone_and_rebounds_on_release() {
        let mut bones = BoneManager::new();
        bones.add_bone(make_bone("左手首", -1, Vec3::ZERO));
        bones.add_bone(make_bone("左人指１", 0, Vec3::new(0.4, 0.0, 0.0)));
        bones.add_bone(make_bone("左人指２", 1, Vec3::new(0.8, 0.0, 0.0)));
        bones.build_hierarchy();
        bones.update_transforms(false);
        bones.update_skinning_matrices();

        let rig = ArrangementRig::default();
        let mut pinch = BodyPinchState::default();
        let rest_rot = Quat::from_mat4(&bones.get_global_transform(2));
        pinch.begin(&bones, &rig, None, None, &[], &[], 2, Vec3::new(0.8, 0.0, 0.0), Vec3::Z, Vec3::Y, 0.5, 0.06);
        pinch.update(0.9, 0.4, 0.5);
        for _ in 0..25 {
            bones.begin_update();
            bones.update_transforms(false);
            pinch.step_and_apply_kinematics(&mut bones, 0.02);
        }
        let twisted_rot = Quat::from_mat4(&bones.get_global_transform(2));
        let delta_angle = rest_rot.angle_between(twisted_rot);
        assert!(delta_angle > 5.0_f32.to_radians(), "finger bone should twist when pinched, got {} deg", delta_angle.to_degrees());
        assert!(delta_angle <= FINGER_MAX_ANGLE + 1e-3);

        pinch.end(true);
        for _ in 0..60 {
            bones.begin_update();
            bones.update_transforms(false);
            pinch.step_and_apply_kinematics(&mut bones, 0.02);
        }
        assert!(!pinch.is_active(), "pinch should settle and clear after release rebound");
    }
}

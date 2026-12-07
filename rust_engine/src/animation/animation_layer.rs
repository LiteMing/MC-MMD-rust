//! 动画层系统 - 复刻 mdanceio 实现

use std::collections::{HashMap, HashSet};
use std::sync::Arc;

use glam::{Quat, Vec3};

use crate::morph::MorphManager;
use crate::skeleton::BoneManager;

use super::VmdAnimation;

/// 单个骨骼的姿态数据
#[derive(Clone, Debug)]
pub struct BonePose {
    pub translation: Vec3,
    pub rotation: Quat,
}

impl Default for BonePose {
    fn default() -> Self {
        Self {
            translation: Vec3::ZERO,
            rotation: Quat::IDENTITY,
        }
    }
}

/// 姿态快照 - 存储切换动画时的骨骼和 Morph 状态
#[derive(Clone, Debug, Default)]
pub struct PoseSnapshot {
    /// 骨骼姿态（索引 -> 姿态）
    pub bone_poses: HashMap<usize, BonePose>,
    /// Morph 权重（索引 -> 权重）
    pub morph_weights: HashMap<usize, f32>,
}

impl PoseSnapshot {
    pub fn capture(bone_manager: &BoneManager, morph_manager: &MorphManager) -> Self {
        let mut bone_poses = HashMap::new();
        let mut morph_weights = HashMap::new();

        for i in 0..bone_manager.bone_count() {
            if let Some(bone) = bone_manager.get_bone(i) {
                bone_poses.insert(
                    i,
                    BonePose {
                        translation: bone.animation_translate,
                        rotation: bone.animation_rotate,
                    },
                );
            }
        }

        for i in 0..morph_manager.morph_count() {
            let weight = morph_manager.get_morph_weight(i);
            if weight.abs() > 0.001 {
                morph_weights.insert(i, weight);
            }
        }

        Self {
            bone_poses,
            morph_weights,
        }
    }

    pub fn is_empty(&self) -> bool {
        self.bone_poses.is_empty() && self.morph_weights.is_empty()
    }
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum AnimationLayerState {
    Stopped,
    Playing,
    /// 暂停
    Paused,
    FadingIn,
    FadingOut,
    Transitioning,
}

#[derive(Clone, Debug)]
pub struct AnimationLayerConfig {
    pub weight: f32,
    pub speed: f32,
    pub loop_playback: bool,
    pub fade_in_time: f32,
    pub fade_out_time: f32,
}

impl Default for AnimationLayerConfig {
    fn default() -> Self {
        Self {
            weight: 1.0,
            speed: 1.0,
            loop_playback: true,
            fade_in_time: 0.0,
            fade_out_time: 0.0,
        }
    }
}

pub struct AnimationLayer {
    pub id: usize,
    pub name: String,
    animation: Option<Arc<VmdAnimation>>,
    current_frame: f32,
    state: AnimationLayerState,
    config: AnimationLayerConfig,
    effective_weight: f32,
    fade_progress: f32,
    /// 是否启用
    enabled: bool,

    transition_snapshot: Option<PoseSnapshot>,
    transition_duration: f32,
    transition_progress: f32,
    bone_mask: Option<HashSet<usize>>,
    bone_exclude: Option<HashSet<usize>>,
}

impl AnimationLayer {
    /// 创建新层
    pub fn new(id: usize, name: impl Into<String>) -> Self {
        Self {
            id,
            name: name.into(),
            animation: None,
            current_frame: 0.0,
            state: AnimationLayerState::Stopped,
            config: AnimationLayerConfig::default(),
            effective_weight: 0.0,
            fade_progress: 0.0,
            enabled: true,
            transition_snapshot: None,
            transition_duration: 0.0,
            transition_progress: 0.0,
            bone_mask: None,
            bone_exclude: None,
        }
    }

    /// 设置动画（无过渡，直接替换）
    pub fn set_animation(&mut self, animation: Option<Arc<VmdAnimation>>) {
        self.animation = animation;
        self.current_frame = 0.0;
        self.state = AnimationLayerState::Stopped;
        self.effective_weight = 0.0;
        self.fade_progress = 0.0;
        self.transition_snapshot = None;
        self.transition_progress = 0.0;
    }

    /// 带过渡地切换动画（姿态缓存过渡）
    fn transition_to(
        &mut self,
        animation: Option<Arc<VmdAnimation>>,
        transition_time: f32,
        bone_manager: &BoneManager,
        morph_manager: &MorphManager,
        previous_pose: &[BonePose],
    ) {
        if transition_time <= 0.0 {
            self.set_animation(animation);
            self.play();
            return;
        }

        let mut snapshot = self.transition_snapshot.take().unwrap_or_default();
        let mut bone_indices: HashSet<_> = snapshot.bone_poses.keys().copied().collect();
        let mut morph_indices: HashSet<_> = snapshot.morph_weights.keys().copied().collect();
        for animation in self.animation.iter().chain(animation.iter()) {
            bone_indices.extend(animation.bone_track_names().iter()
                .filter_map(|name| bone_manager.find_bone_by_name(name)));
            morph_indices.extend(animation.morph_track_names().iter()
                .filter_map(|name| morph_manager.find_morph_by_name(name)));
        }
        snapshot.bone_poses.clear();
        snapshot.morph_weights.clear();
        for index in bone_indices.into_iter().filter(|&index| self.affects_bone(index)) {
            if let Some(pose) = previous_pose.get(index) {
                snapshot.bone_poses.insert(index, pose.clone());
            } else if let Some(bone) = bone_manager.get_bone(index) {
                snapshot.bone_poses.insert(index, BonePose {
                    translation: bone.animation_translate,
                    rotation: bone.animation_rotate,
                });
            }
        }
        for index in morph_indices {
            snapshot.morph_weights.insert(index, morph_manager.get_morph_weight(index));
        }

        // 设置新动画
        self.animation = animation;
        self.current_frame = 0.0;

        if !snapshot.is_empty() {
            // HAST-SEC 自适应角差过渡：姿态跨度大时自动平滑拉长过渡，防止手臂/上身抽动
            let mut max_gap_rad = 0.0f32;
            if let Some(ref next_anim) = self.animation {
                for (&bone_idx, from_pose) in &snapshot.bone_poses {
                    if let Some(bone) = bone_manager.get_bone(bone_idx) {
                        if next_anim.contains_bone_track(&bone.name) {
                            let target_rot = next_anim.get_bone_transform(&bone.name, 0, 0.0).orientation;
                            let dot = from_pose.rotation.dot(target_rot).abs().clamp(0.0, 1.0);
                            let gap = 2.0 * dot.acos();
                            if gap > max_gap_rad {
                                max_gap_rad = gap;
                            }
                        }
                    }
                }
            }
            let effective_duration = adaptive_transition_duration(transition_time, max_gap_rad);

            self.transition_snapshot = Some(snapshot);
            self.transition_duration = effective_duration;
            self.transition_progress = 0.0;
            self.state = AnimationLayerState::Transitioning;
            self.effective_weight = self.config.weight;
        } else {
            // 无过渡，直接播放
            self.transition_snapshot = None;
            self.state = AnimationLayerState::Playing;
            self.effective_weight = self.config.weight;
        }
    }

    /// 播放动画
    pub fn play(&mut self) {
        if self.animation.is_some() {
            if self.config.fade_in_time > 0.0 {
                self.state = AnimationLayerState::FadingIn;
                self.fade_progress = 0.0;
            } else {
                self.state = AnimationLayerState::Playing;
                self.effective_weight = self.config.weight;
            }
        }
    }

    /// 暂停动画
    pub fn pause(&mut self) {
        if self.state == AnimationLayerState::Playing || self.state == AnimationLayerState::FadingIn
        {
            self.state = AnimationLayerState::Paused;
        }
    }

    /// 恢复播放
    pub fn resume(&mut self) {
        if self.state == AnimationLayerState::Paused {
            self.state = AnimationLayerState::Playing;
        }
    }

    /// 停止动画
    pub fn stop(&mut self) {
        if self.config.fade_out_time > 0.0 && self.effective_weight > 0.0 {
            self.state = AnimationLayerState::FadingOut;
            self.fade_progress = 1.0;
        } else {
            self.state = AnimationLayerState::Stopped;
            self.effective_weight = 0.0;
            self.current_frame = 0.0;
        }
    }

    /// 立即重置
    pub fn reset(&mut self) {
        self.current_frame = 0.0;
        self.state = AnimationLayerState::Stopped;
        self.effective_weight = 0.0;
        self.fade_progress = 0.0;
        self.transition_snapshot = None;
        self.transition_progress = 0.0;
    }

    /// 跳转到指定帧
    pub fn seek_to(&mut self, frame: f32) {
        self.current_frame = frame.max(0.0);
    }

    /// 设置权重
    pub fn set_weight(&mut self, weight: f32) {
        self.config.weight = weight.clamp(0.0, 1.0);
        if self.state != AnimationLayerState::FadingIn
            && self.state != AnimationLayerState::FadingOut
        {
            self.effective_weight = self.config.weight;
        }
    }

    /// 设置播放速度
    pub fn set_speed(&mut self, speed: f32) {
        self.config.speed = speed.max(0.0);
    }

    /// 设置是否循环播放
    pub fn set_loop_playback(&mut self, loop_play: bool) {
        self.config.loop_playback = loop_play;
    }

    /// 更新层状态
    pub fn update(&mut self, delta_time: f32) -> bool {
        if !self.enabled || (self.animation.is_none() && self.state != AnimationLayerState::Transitioning) {
            return false;
        }

        let dt = delta_time * self.config.speed;

        match self.state {
            AnimationLayerState::Playing => {
                self.update_frame(dt);
                true
            }
            AnimationLayerState::FadingIn => {
                self.update_fade_in(dt);
                self.update_frame(dt);
                true
            }
            AnimationLayerState::FadingOut => {
                self.update_fade_out(dt);
                self.update_frame(dt);
                true
            }
            AnimationLayerState::Transitioning => {
                self.update_transition(delta_time); // 使用原始 delta_time，不受速度影响
                self.update_frame(dt);
                true
            }
            AnimationLayerState::Paused => true,
            AnimationLayerState::Stopped => false,
        }
    }

    /// 更新帧位置
    fn update_frame(&mut self, dt: f32) {
        if let Some(ref anim) = self.animation {
            let max_frame = anim.max_frame() as f32;

            if max_frame == 0.0 && !self.config.loop_playback && self.state != AnimationLayerState::Transitioning {
                self.state = AnimationLayerState::Stopped;
            } else if max_frame > 0.0 {
                self.current_frame += dt * 30.0; // 30 FPS

                if self.current_frame > max_frame {
                    if self.config.loop_playback {
                        self.current_frame = self.current_frame % max_frame;
                    } else if self.state != AnimationLayerState::Transitioning {
                        self.current_frame = max_frame;
                        self.state = AnimationLayerState::Stopped;
                    } else {
                        self.current_frame = max_frame;
                    }
                }
            }
        }
    }

    /// 更新淡入
    fn update_fade_in(&mut self, dt: f32) {
        if self.config.fade_in_time > 0.0 {
            self.fade_progress += dt / self.config.fade_in_time;
            if self.fade_progress >= 1.0 {
                self.fade_progress = 1.0;
                self.state = AnimationLayerState::Playing;
            }
        } else {
            self.fade_progress = 1.0;
            self.state = AnimationLayerState::Playing;
        }
        self.effective_weight = self.config.weight * self.fade_progress;
    }

    /// 更新淡出
    fn update_fade_out(&mut self, dt: f32) {
        if self.config.fade_out_time > 0.0 {
            self.fade_progress -= dt / self.config.fade_out_time;
            if self.fade_progress <= 0.0 {
                self.fade_progress = 0.0;
                self.state = AnimationLayerState::Stopped;
                self.current_frame = 0.0;
            }
        } else {
            self.fade_progress = 0.0;
            self.state = AnimationLayerState::Stopped;
            self.current_frame = 0.0;
        }
        self.effective_weight = self.config.weight * self.fade_progress;
    }

    /// 更新过渡状态
    fn update_transition(&mut self, dt: f32) {
        if self.transition_duration > 0.0 {
            self.transition_progress += dt / self.transition_duration;
            if self.transition_progress >= 1.0 {
                self.transition_progress = 1.0;
                self.state = AnimationLayerState::Playing;
                self.transition_snapshot = None; // 过渡完成，清除快照
            }
        } else {
            self.transition_progress = 1.0;
            self.state = AnimationLayerState::Playing;
            self.transition_snapshot = None;
        }
    }

    /// 评估动画并应用到骨骼管理器
    pub fn evaluate(&self, bone_manager: &mut BoneManager, morph_manager: &mut MorphManager) {
        if !self.enabled {
            return;
        }

        if self.state == AnimationLayerState::Transitioning {
            self.evaluate_transition(bone_manager, morph_manager);
        } else if let Some(ref animation) = self.animation {
            if self.effective_weight > 0.001 {
                animation.evaluate_masked(
                    self.current_frame,
                    self.effective_weight,
                    bone_manager,
                    morph_manager,
                    |index| self.affects_bone(index),
                );
            }
        }
    }

    fn affects_bone(&self, index: usize) -> bool {
        self.bone_mask.as_ref().map_or(true, |mask| mask.contains(&index))
            && self.bone_exclude.as_ref().map_or(true, |excluded| !excluded.contains(&index))
    }

    /// 评估过渡动画（混合缓存姿态和新动画）
    fn evaluate_transition(
        &self,
        bone_manager: &mut BoneManager,
        morph_manager: &mut MorphManager,
    ) {
        let t = self.transition_progress;

        // 平滑过渡曲线（smoothstep）
        let smooth_t = t * t * (3.0 - 2.0 * t);

        // 先应用新动画（权重 = 1.0，获取完整的新动画姿态）
        if let Some(ref animation) = self.animation {
            animation.evaluate_masked(
                self.current_frame,
                self.effective_weight,
                bone_manager,
                morph_manager,
                |index| self.affects_bone(index),
            );
        }

        // 然后混合快照姿态（快照权重 = 1 - smooth_t）
        if let Some(ref snapshot) = self.transition_snapshot {
            let snapshot_weight = 1.0 - smooth_t;

            for (&bone_idx, pose) in &snapshot.bone_poses {
                if let Some(bone) = bone_manager.get_bone(bone_idx) {
                    // 混合：当前骨骼动画值（新动画）与快照值
                    let blended_translation = bone
                        .animation_translate
                        .lerp(pose.translation, snapshot_weight);
                    let blended_rotation =
                        bone.animation_rotate.slerp(pose.rotation, snapshot_weight);
                    bone_manager.set_bone_translation(bone_idx, blended_translation);
                    bone_manager.set_bone_rotation(bone_idx, blended_rotation);
                }
            }

            for (&morph_idx, &snapshot_morph_weight) in &snapshot.morph_weights {
                let new_anim_weight = morph_manager.get_morph_weight(morph_idx);
                // 手动线性插值: new_anim_weight * (1 - snapshot_weight) + snapshot_morph_weight * snapshot_weight
                let blended =
                    new_anim_weight + (snapshot_morph_weight - new_anim_weight) * snapshot_weight;
                morph_manager.set_animation_weight(morph_idx, blended);
            }
        }
    }

    /// 设置骨骼遮罩
    pub fn set_bone_mask(&mut self, mask: Option<HashSet<usize>>) {
        self.bone_mask = mask;
    }

    /// 设置骨骼排除集
    pub fn set_bone_exclude(&mut self, exclude: Option<HashSet<usize>>) {
        self.bone_exclude = exclude;
    }

    /// 获取当前状态
    pub fn state(&self) -> AnimationLayerState {
        self.state.clone()
    }

    /// 获取当前帧
    pub fn current_frame(&self) -> f32 {
        self.current_frame
    }

    /// 获取有效权重
    pub fn effective_weight(&self) -> f32 {
        self.effective_weight
    }

    /// 获取配置权重
    pub fn weight(&self) -> f32 {
        self.config.weight
    }

    /// 是否启用
    pub fn is_enabled(&self) -> bool {
        self.enabled
    }

    /// 设置启用状态
    pub fn set_enabled(&mut self, enabled: bool) {
        self.enabled = enabled;
    }

    /// 获取动画最大帧数
    pub fn max_frame(&self) -> u32 {
        self.animation.as_ref().map(|a| a.max_frame()).unwrap_or(0)
    }

    /// 是否正在播放
    pub fn is_playing(&self) -> bool {
        matches!(
            self.state,
            AnimationLayerState::Playing | AnimationLayerState::FadingIn
        )
    }
}

/// 动画层管理器
pub struct AnimationLayerManager {
    /// 所有层
    layers: Vec<AnimationLayer>,
    // 原始动画局部姿态，不含头部追踪、地形修正、IK 和物理。
    previous_pose: Vec<BonePose>,
}

impl AnimationLayerManager {
    /// 创建层管理器
    pub fn new(max_layers: usize) -> Self {
        let mut layers = Vec::with_capacity(max_layers);
        for i in 0..max_layers {
            layers.push(AnimationLayer::new(i, format!("Layer_{}", i)));
        }

        Self {
            layers,
            previous_pose: Vec::new(),
        }
    }

    /// 获取层（可变）
    pub fn get_layer_mut(&mut self, layer_id: usize) -> Option<&mut AnimationLayer> {
        self.layers.get_mut(layer_id)
    }

    /// 获取层（只读）
    pub fn get_layer(&self, layer_id: usize) -> Option<&AnimationLayer> {
        self.layers.get(layer_id)
    }

    /// 设置层的动画
    pub fn set_layer_animation(&mut self, layer_id: usize, animation: Option<Arc<VmdAnimation>>) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_animation(animation);
        }
    }

    /// 播放指定层
    pub fn play_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.play();
        }
    }

    /// 停止指定层
    pub fn stop_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.stop();
        }
    }

    /// 暂停指定层
    pub fn pause_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.pause();
        }
    }

    /// 恢复指定层
    pub fn resume_layer(&mut self, layer_id: usize) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.resume();
        }
    }

    /// 设置层权重
    pub fn set_layer_weight(&mut self, layer_id: usize, weight: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_weight(weight);
        }
    }

    /// 设置层播放速度
    pub fn set_layer_speed(&mut self, layer_id: usize, speed: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_speed(speed);
        }
    }

    /// 设置层是否循环播放
    pub fn set_layer_loop(&mut self, layer_id: usize, loop_play: bool) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.set_loop_playback(loop_play);
        }
    }

    /// 跳转到指定帧
    pub fn seek_layer(&mut self, layer_id: usize, frame: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.seek_to(frame);
        }
    }

    /// 设置层淡入淡出时间
    pub fn set_layer_fade_times(&mut self, layer_id: usize, fade_in: f32, fade_out: f32) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.config.fade_in_time = fade_in.max(0.0);
            layer.config.fade_out_time = fade_out.max(0.0);
        }
    }

    /// 带过渡地切换层动画（姿态缓存过渡）
    ///
    /// # 参数
    /// - `layer_id`: 层 ID
    /// - `animation`: 新动画
    /// - `transition_time`: 过渡时间（秒）
    /// - `bone_manager`: 当前骨骼管理器（用于捕获姿态）
    /// - `morph_manager`: 当前 Morph 管理器
    pub fn transition_layer_to(
        &mut self,
        layer_id: usize,
        animation: Option<Arc<VmdAnimation>>,
        transition_time: f32,
        bone_manager: &BoneManager,
        morph_manager: &MorphManager,
    ) {
        if let Some(layer) = self.layers.get_mut(layer_id) {
            layer.transition_to(animation, transition_time, bone_manager, morph_manager, &self.previous_pose);
        }
    }

    /// 更新所有层
    pub fn update(&mut self, delta_time: f32) {
        for layer in &mut self.layers {
            layer.update(delta_time);
        }
    }

    pub fn has_transition(&self) -> bool {
        self.layers.iter().any(|layer| layer.enabled && layer.state == AnimationLayerState::Transitioning)
    }

    /// 评估所有层（带权重归一化）
    pub fn evaluate_normalized(
        &mut self,
        bone_manager: &mut BoneManager,
        morph_manager: &mut MorphManager,
    ) {
        for layer in &self.layers {
            layer.evaluate(bone_manager, morph_manager);
        }
        self.record_animation_pose(bone_manager);
    }

    pub(crate) fn record_animation_pose(&mut self, bone_manager: &BoneManager) {
        self.previous_pose.clear();
        self.previous_pose.extend(
            (0..bone_manager.bone_count())
                .filter_map(|index| bone_manager.get_bone(index))
                .map(|bone| BonePose {
                    translation: bone.animation_translate,
                    rotation: bone.animation_rotate,
                }),
        );
    }

    /// 获取层数量
    pub fn layer_count(&self) -> usize {
        self.layers.len()
    }

    /// 停止所有层
    pub fn stop_all(&mut self) {
        for layer in &mut self.layers {
            layer.stop();
        }
    }

    /// 重置所有层
    pub fn reset_all(&mut self) {
        for layer in &mut self.layers {
            layer.reset();
        }
    }

    /// 检测层动画是否播完（非循环动画到达末帧后 Stopped）
    pub fn is_layer_finished(&self, layer_id: usize) -> bool {
        match self.layers.get(layer_id) {
            Some(layer) => {
                if layer.animation.is_none() {
                    return true;
                }
                // 非循环 + 已停止 = 播放完毕
                !layer.config.loop_playback
                    && layer.state == AnimationLayerState::Stopped
                    && layer.current_frame >= layer.max_frame() as f32
            }
            None => true,
        }
    }

    /// 获取活跃层数量
    pub fn active_layer_count(&self) -> usize {
        self.layers
            .iter()
            .filter(|l| l.is_enabled() && l.is_playing())
            .count()
    }
}

impl Default for AnimationLayerManager {
    fn default() -> Self {
        Self::new(4)
    }
}

/// 根据首帧骨骼角差自适应拉伸过渡时间（小幅切换干脆利落，大幅摆臂自然丝滑）
fn adaptive_transition_duration(base_duration: f32, max_angular_gap_rad: f32) -> f32 {
    if base_duration <= 0.0 {
        return 0.0;
    }
    let t = ((max_angular_gap_rad - 0.35) / (1.75 - 0.35)).clamp(0.0, 1.0);
    let smooth = t * t * (3.0 - 2.0 * t);
    (base_duration * (1.0 + 0.85 * smooth)).min(0.75_f32.max(base_duration))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::animation::{BoneKeyframe, Motion};
    use crate::skeleton::BoneLink;

    #[test]
    fn action_expression_fades_to_the_manual_weight() {
        use crate::animation::MorphKeyframe;
        use crate::morph::{Morph, MorphType};

        let mut bones = BoneManager::new();
        let mut morphs = MorphManager::new();
        morphs.add_morph(Morph::new("surprised".into(), MorphType::Vertex));
        morphs.set_morph_weight(0, 0.2);
        let mut motion = Motion::new();
        motion.insert_morph_keyframe("surprised", MorphKeyframe::new(0, 0.8));
        let mut layers = AnimationLayerManager::new(4);
        let action = layers.get_layer_mut(2).unwrap();
        action.set_animation(Some(Arc::new(VmdAnimation::from_motion(motion))));
        action.play();

        layers.evaluate_normalized(&mut bones, &mut morphs);
        assert!((morphs.get_morph_weight(0) - 0.8).abs() < 1e-6);
        layers.transition_layer_to(2, None, 0.2, &bones, &morphs);
        morphs.begin_animation_frame();
        layers.update(0.1);
        layers.evaluate_normalized(&mut bones, &mut morphs);
        assert!((morphs.get_morph_weight(0) - 0.5).abs() < 1e-6);
        morphs.begin_animation_frame();
        layers.update(0.1);
        layers.evaluate_normalized(&mut bones, &mut morphs);
        assert!((morphs.get_morph_weight(0) - 0.2).abs() < 1e-6);
    }

    #[test]
    fn fading_out_an_arm_does_not_freeze_the_leg_pose() {
        let mut bones = BoneManager::new();
        bones.add_bone(BoneLink::new("arm".into()));
        bones.add_bone(BoneLink::new("leg".into()));
        let mut morphs = MorphManager::new();
        let mut motion = Motion::new();
        motion.insert_bone_keyframe("arm", BoneKeyframe::with_transform(0, Vec3::X, Quat::IDENTITY));
        motion.insert_bone_keyframe("leg", BoneKeyframe::with_transform(0, Vec3::Z, Quat::IDENTITY));
        let mut layers = AnimationLayerManager::new(4);
        let arm = layers.get_layer_mut(2).unwrap();
        arm.set_bone_mask(Some(HashSet::from([0])));
        arm.set_animation(Some(Arc::new(VmdAnimation::from_motion(motion))));
        arm.play();
        layers.evaluate_normalized(&mut bones, &mut morphs);
        assert_eq!(bones.get_bone(0).unwrap().animation_translate, Vec3::X);
        assert_eq!(bones.get_bone(1).unwrap().animation_translate, Vec3::ZERO);

        layers.transition_layer_to(2, None, 0.2, &bones, &morphs);
        bones.begin_update();
        bones.set_bone_translation(1, Vec3::Y);
        layers.update(0.1);
        layers.evaluate_normalized(&mut bones, &mut morphs);
        assert_eq!(bones.get_bone(0).unwrap().animation_translate, Vec3::X * 0.5);
        assert_eq!(bones.get_bone(1).unwrap().animation_translate, Vec3::Y);

        bones.begin_update();
        layers.update(0.1);
        layers.evaluate_normalized(&mut bones, &mut morphs);
        assert_eq!(bones.get_bone(0).unwrap().animation_translate, Vec3::ZERO);
    }

    #[test]
    fn authored_vmd_clips_load_with_both_handed_variants() {
        let defaults = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
            .join("../common/src/main/resources/assets/mmdskin/default_anim");
        for key in ["air", "jump", "land", "sneakIdle", "sneakWalk"] {
            let clip = VmdAnimation::load(defaults.join(format!("{key}.vmd"))).unwrap();
            assert!(clip.max_frame() > 0);
            assert!(clip.contains_bone_track("左足ＩＫ"));
            assert!(clip.contains_bone_track("右足ＩＫ"));
        }
        for key in ["block", "bow", "crossbow", "drink", "eat", "hold", "spear", "strike"] {
            for (side, arm) in [("Right", "右腕"), ("Left", "左腕")] {
                let clip = VmdAnimation::load(defaults.join(format!("{key}{side}.vmd"))).unwrap();
                if matches!(key, "block" | "hold") {
                    assert_eq!(clip.max_frame(), 0, "{key}{side} is a static pose");
                } else {
                    assert!(clip.max_frame() > 0, "{key}{side} is animated");
                }
                assert!(clip.contains_bone_track(arm));
            }
        }
        for gait in ["Walk", "Run"] {
            for heading in ["North", "NorthEast", "East", "SouthEast", "South", "SouthWest", "West", "NorthWest"] {
                let clip = VmdAnimation::load(defaults.join(format!("gait{gait}{heading}.vmd"))).unwrap();
                assert!(clip.max_frame() >= 20);
                assert!(clip.contains_bone_track("左足ＩＫ"));
                assert!(clip.contains_bone_track("右足ＩＫ"));
            }
        }
    }

    #[test]
    fn adaptive_transition_duration_scales_with_pose_angular_gap() {
        let base = 0.22;
        let small = adaptive_transition_duration(base, 0.15);
        let medium = adaptive_transition_duration(base, 1.05);
        let large = adaptive_transition_duration(base, 2.20);
        assert!((small - base).abs() < 1e-5);
        assert!(medium > base && medium < large);
        assert!(large > base * 1.7 && large <= 0.75);
    }
}

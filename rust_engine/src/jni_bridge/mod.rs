//! JNI 绑定层 - 与 Java 代码交互

mod animation_handle;
mod model_handle;
mod native_func;

pub use animation_handle::AnimationHandle;
pub use model_handle::ModelHandle;
pub use native_func::*;

use once_cell::sync::Lazy;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, LockResult, Mutex, MutexGuard, RwLock};

use crate::animation::fbx_loader::FbxCache;
use crate::animation::VmdAnimation;
use crate::model::MmdModel;
use crate::texture::Texture;

/// 跨帧异步批量更新协调器：跟踪当前在后台 Rayon 线程池中运行的所有模型更新任务。
pub struct BatchCoordinator {
    pending_count: AtomicUsize,
    state: Mutex<usize>,
    cvar: Condvar,
}

impl BatchCoordinator {
    pub fn new() -> Self {
        Self {
            pending_count: AtomicUsize::new(0),
            state: Mutex::new(0),
            cvar: Condvar::new(),
        }
    }

    pub fn add_pending(&self, count: usize) {
        if count == 0 {
            return;
        }
        let mut active = self.state.lock().unwrap_or_else(|e| e.into_inner());
        *active += count;
        self.pending_count.store(*active, Ordering::Release);
    }

    pub fn complete_one(&self) {
        let mut active = self.state.lock().unwrap_or_else(|e| e.into_inner());
        *active = active.saturating_sub(1);
        self.pending_count.store(*active, Ordering::Release);
        if *active == 0 {
            self.cvar.notify_all();
        }
    }

    #[inline]
    pub fn await_all(&self) {
        if self.pending_count.load(Ordering::Acquire) == 0 {
            return;
        }
        let mut active = self.state.lock().unwrap_or_else(|e| e.into_inner());
        while *active > 0 {
            active = self.cvar.wait(active).unwrap_or_else(|e| e.into_inner());
        }
    }
}

/// 带按模型粒度异步等待语义的模型槽位。
///
/// 当模型正在后台 Rayon 线程执行批量动画/物理步进时，任何通过 `lock()` 访问该模型的 JNI 调用
/// 都会自动等待该单个模型完成（无批量任务时走 1 次 `AtomicBool::load(Acquire)` 无锁快路径），
/// 既保证与地形渲染完全重叠并行，又不阻塞其他已完成模型的访问，也避免遗漏任何 JNI 同步点。
pub struct ModelSlot<T = MmdModel> {
    value: Mutex<T>,
    pending_flag: AtomicBool,
    pending_state: Mutex<bool>,
    pending_cvar: Condvar,
}

impl<T> ModelSlot<T> {
    pub fn new(value: T) -> Self {
        Self {
            value: Mutex::new(value),
            pending_flag: AtomicBool::new(false),
            pending_state: Mutex::new(false),
            pending_cvar: Condvar::new(),
        }
    }

    #[inline]
    pub fn wait_pending_batch(&self) {
        if !self.pending_flag.load(Ordering::Acquire) {
            return;
        }
        let mut pending = self.pending_state.lock().unwrap_or_else(|e| e.into_inner());
        while *pending {
            pending = self.pending_cvar.wait(pending).unwrap_or_else(|e| e.into_inner());
        }
    }

    #[inline]
    pub fn lock(&self) -> LockResult<MutexGuard<'_, T>> {
        self.wait_pending_batch();
        self.value.lock()
    }

    #[inline]
    pub(crate) fn lock_for_batch(&self) -> LockResult<MutexGuard<'_, T>> {
        self.value.lock()
    }

    pub(crate) fn mark_batch_pending(&self) -> bool {
        let mut pending = self.pending_state.lock().unwrap_or_else(|e| e.into_inner());
        if *pending {
            return false;
        }
        *pending = true;
        self.pending_flag.store(true, Ordering::Release);
        true
    }

    pub(crate) fn finish_batch_pending(&self) {
        let mut pending = self.pending_state.lock().unwrap_or_else(|e| e.into_inner());
        *pending = false;
        self.pending_flag.store(false, Ordering::Release);
        self.pending_cvar.notify_all();
    }
}

/// 将一批模型更新任务异步提交到 Rayon 线程池；在返回前完成所有槽位的 pending 标记，
/// 消除提交线程与渲染线程首次访问之间的竞态窗口。
pub fn spawn_batch_tasks<T, F>(
    coordinator: &Arc<BatchCoordinator>,
    tasks: Vec<(Arc<ModelSlot<T>>, F)>,
) where
    T: Send + 'static,
    F: FnOnce(&mut T) + Send + 'static,
{
    let mut armed = Vec::with_capacity(tasks.len());
    for (slot, task) in tasks {
        if slot.mark_batch_pending() {
            armed.push((slot, task));
        }
    }
    if armed.is_empty() {
        return;
    }

    coordinator.add_pending(armed.len());

    for (slot, task) in armed {
        let coord = Arc::clone(coordinator);
        rayon::spawn(move || {
            struct SlotGuard<'a, T> {
                slot: &'a ModelSlot<T>,
                coord: &'a BatchCoordinator,
            }
            impl<T> Drop for SlotGuard<'_, T> {
                fn drop(&mut self) {
                    self.slot.finish_batch_pending();
                    self.coord.complete_one();
                }
            }

            let _guard = SlotGuard {
                slot: &slot,
                coord: &coord,
            };
            let _ = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
                if let Ok(mut value) = slot.lock_for_batch() {
                    task(&mut value);
                }
            }));
        });
    }
}

/// 全局批量更新协调器
pub static GLOBAL_BATCH: Lazy<Arc<BatchCoordinator>> =
    Lazy::new(|| Arc::new(BatchCoordinator::new()));

/// 等待所有已提交的后台批量模型更新任务完成
#[inline]
pub fn await_all_pending_batch_updates() {
    GLOBAL_BATCH.await_all();
}

/// FBX 文件解析缓存（避免重复解析大文件）
pub static FBX_CACHE: Lazy<RwLock<HashMap<String, Arc<FbxCache>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 全局模型存储
pub static MODELS: Lazy<RwLock<HashMap<i64, Arc<ModelSlot<MmdModel>>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 全局动画存储
pub static ANIMATIONS: Lazy<RwLock<HashMap<i64, Arc<VmdAnimation>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 全局纹理存储
pub static TEXTURES: Lazy<RwLock<HashMap<i64, Arc<Texture>>>> =
    Lazy::new(|| RwLock::new(HashMap::new()));

/// 生成唯一句柄 ID
fn next_handle_id() -> i64 {
    use std::sync::atomic::AtomicI64;
    static COUNTER: AtomicI64 = AtomicI64::new(1);
    COUNTER.fetch_add(1, Ordering::SeqCst)
}

/// 注册模型并返回句柄
pub fn register_model(model: MmdModel) -> i64 {
    let id = next_handle_id();
    let mut models = MODELS.write().unwrap();
    models.insert(id, Arc::new(ModelSlot::new(model)));
    id
}

/// 注册动画并返回句柄
pub fn register_animation(animation: VmdAnimation) -> i64 {
    let id = next_handle_id();
    let mut animations = ANIMATIONS.write().unwrap();
    animations.insert(id, Arc::new(animation));
    id
}

/// 注册纹理并返回句柄
pub fn register_texture(texture: Texture) -> i64 {
    let id = next_handle_id();
    let mut textures = TEXTURES.write().unwrap();
    textures.insert(id, Arc::new(texture));
    id
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::Barrier;
    use std::time::{Duration, Instant};

    #[test]
    fn model_slot_lock_waits_for_its_async_batch_update_without_blocking_other_models() {
        let coord = Arc::new(BatchCoordinator::new());
        let slow_slot = Arc::new(ModelSlot::new(0i32));
        let fast_slot = Arc::new(ModelSlot::new(0i32));

        let slow_release = Arc::new(Barrier::new(2));
        let slow_release_worker = Arc::clone(&slow_release);

        spawn_batch_tasks(
            &coord,
            vec![
                (
                    Arc::clone(&slow_slot),
                    Box::new(move |val: &mut i32| {
                        slow_release_worker.wait();
                        *val = 42;
                    }) as Box<dyn FnOnce(&mut i32) + Send>,
                ),
                (
                    Arc::clone(&fast_slot),
                    Box::new(move |val: &mut i32| {
                        *val = 7;
                    }) as Box<dyn FnOnce(&mut i32) + Send>,
                ),
            ],
        );

        // fast_slot 必须独立完成且立即可读，不需要等待被屏障卡住的 slow_slot
        let start = Instant::now();
        let fast_value = *fast_slot.lock().unwrap();
        assert_eq!(fast_value, 7);
        assert!(start.elapsed() < Duration::from_secs(2));

        // 放行 slow_slot 后，lock() 必须观察到后台写入后的结果
        slow_release.wait();
        let slow_value = *slow_slot.lock().unwrap();
        assert_eq!(slow_value, 42);

        coord.await_all();
    }

    #[test]
    fn model_slot_clears_pending_flag_even_if_batch_task_panics() {
        let coord = Arc::new(BatchCoordinator::new());
        let slot = Arc::new(ModelSlot::new(10i32));

        spawn_batch_tasks(
            &coord,
            vec![(Arc::clone(&slot), |_val: &mut i32| {
                panic!("simulated batch panic");
            })],
        );

        coord.await_all();
        slot.wait_pending_batch();
        assert!(!slot.pending_flag.load(Ordering::Acquire));
    }
}

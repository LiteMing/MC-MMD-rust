//! JNI 原生函数实现

use jni::objects::{JByteBuffer, JClass, JFloatArray, JIntArray, JObjectArray, JString};
use jni::sys::{jboolean, jbyte, jbyteArray, jfloat, jint, jlong, jstring};
use jni::JNIEnv;
use glam::Vec3;
use std::ptr;
use std::sync::Arc;

use crate::animation::fbx_loader;
use crate::animation::{VmdAnimation, VmdFile};
use crate::model::{load_pmx, load_vrm, Arrangement};
use crate::texture::load_texture;

use super::{
    await_all_pending_batch_updates, register_animation, register_model, register_texture,
    spawn_batch_tasks, ANIMATIONS, FBX_CACHE, GLOBAL_BATCH, MODELS, TEXTURES,
};

const VERSION: &str = "v1.0.5";
const BONE_OVERRIDE_TRANSFORM_STRIDE: usize = 7;

fn make_override_rotation(qx: f32, qy: f32, qz: f32, qw: f32) -> Option<glam::Quat> {
    if !qx.is_finite() || !qy.is_finite() || !qz.is_finite() || !qw.is_finite() {
        return None;
    }

    let rotation = glam::Quat::from_xyzw(qx, qy, qz, qw);
    if rotation.length_squared() <= f32::EPSILON {
        return None;
    }

    Some(rotation.normalize())
}

/// 获取版本号
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVersion(
    env: JNIEnv,
    _class: JClass,
) -> jstring {
    match env.new_string(VERSION) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

/// 读取字节
/// # Safety
/// Java 侧必须保证 data 为有效的 Rust 堆指针，pos 在数据范围内
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ReadByte(
    _env: JNIEnv,
    _class: JClass,
    data: jlong,
    pos: jlong,
) -> jbyte {
    if data == 0 {
        return 0;
    }
    unsafe {
        let ptr = (data + pos) as *const u8;
        *ptr as jbyte
    }
}

/// 复制数据到 ByteBuffer
/// # Safety
/// Java 侧必须保证 data 为有效指针且 len 不超过实际数据长度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyDataToByteBuffer(
    env: JNIEnv,
    _class: JClass,
    buffer: JByteBuffer,
    data: jlong,
    len: jlong,
) {
    if data == 0 || len <= 0 {
        return;
    }

    let dst = match env.get_direct_buffer_address(&buffer) {
        Ok(p) => p,
        Err(_) => return,
    };
    let capacity = match env.get_direct_buffer_capacity(&buffer) {
        Ok(c) => c,
        Err(_) => return,
    };
    let copy_len = len as usize;
    if copy_len > capacity {
        log::error!(
            "CopyDataToByteBuffer: 长度 {} 超过缓冲区容量 {}，已阻止越界写入",
            copy_len,
            capacity
        );
        return;
    }
    unsafe {
        let src = data as *const u8;
        ptr::copy_nonoverlapping(src, dst, copy_len);
    }
}

// ============================================================================
// 模型相关函数
// ============================================================================

/// 加载 PMX 模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelPMX(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    match load_pmx(&filename_str) {
        Ok(mut model) => {
            // 自动初始化物理系统（即使无 PMX 刚体也尝试初始化轻量乳摇物理）
            if !model.rigid_bodies.is_empty() {
                log::info!(
                    "模型包含 {} 个刚体, {} 个关节, 自动初始化物理",
                    model.rigid_bodies.len(),
                    model.joints.len()
                );
            }
            model.init_physics();
            register_model(model)
        }
        Err(e) => {
            log::error!("Failed to load PMX: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetGarmentRoots(
    mut env: JNIEnv, _class: JClass, model: jlong, sleeves: JString,
) {
    let Ok(sleeves) = env.get_string(&sleeves) else { return; };
    let sleeves: String = sleeves.into();
    if sleeves.len() > 1024 || sleeves.lines().count() > 2 { return; }
    if let Some(model) = MODELS.read().unwrap().get(&model) {
        model.lock().unwrap().set_garment_roots(&sleeves);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetSkirtRoots(
    mut env: JNIEnv, _class: JClass, model: jlong, roots: JString,
) {
    let Ok(roots) = env.get_string(&roots) else { return; };
    let roots: String = roots.into();
    if roots.len() > 12288 { return; }
    if let Some(model) = MODELS.read().unwrap().get(&model) {
        model.lock().unwrap().set_skirt_roots(&roots);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMeshClothExcludedRoots(
    mut env: JNIEnv, _class: JClass, model: jlong, roots: JString,
) {
    let Ok(roots) = env.get_string(&roots) else { return; };
    let roots: String = roots.into();
    if roots.len() > 32 * 1024 { return; }
    if let Some(model) = MODELS.read().unwrap().get(&model) {
        model.lock().unwrap().set_mesh_cloth_excluded_roots(roots.lines().take(64));
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyModelPhysicsSidecar(
    env: JNIEnv, _class: JClass, model: jlong, exclusions: JIntArray, damping: f32, inertia: f32,
) {
    if !damping.is_finite() || !inertia.is_finite() { return; }
    let Ok(size) = env.get_array_length(&exclusions) else { return; };
    if size > 512 || size % 2 != 0 { return; }
    let mut values = vec![0; size as usize];
    if env.get_int_array_region(&exclusions, 0, &mut values).is_err() { return; }
    let pairs: Vec<_> = values.chunks_exact(2).filter(|pair| pair[0] >= 0 && pair[1] >= 0)
        .map(|pair| [pair[0] as usize, pair[1] as usize]).collect();
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&model) {
        model.lock().unwrap().apply_physics_sidecar(&pairs, damping.clamp(0.0, 3.0), inertia.clamp(0.0, 3.0));
    }
}

/// 加载 PMD 模型（暂不支持）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelPMD(
    _env: JNIEnv,
    _class: JClass,
    _filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    log::warn!("PMD format not supported yet");
    0
}

/// 删除模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let removed = {
        let mut models = MODELS.write().unwrap_or_else(|e| e.into_inner());
        models.remove(&model)
    };
    SLEEP_INPUTS.write().unwrap_or_else(|e| e.into_inner()).remove(&model);
    if let Some(slot) = removed {
        slot.wait_pending_batch();
    }
}

/// 更新模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    delta_time: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        // 更新动画（内部已包含物理更新）
        model.tick_animation(delta_time);
    }
}

// ============================================================================
// 顶点数据函数
// ============================================================================

/// 获取顶点数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().vertex_count() as jlong)
        .unwrap_or(0)
}

/// 获取顶点位置数据指针
/// # Safety
/// 返回的裸指针仅在当前帧内有效，Java 侧必须在同一帧内完成读取
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPoss(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let mg = m.lock().unwrap();
            if mg.update_positions_raw.is_empty() {
                0
            } else {
                mg.get_positions_ptr() as jlong
            }
        })
        .unwrap_or(0)
}

/// 获取法线数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetNormals(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let mg = m.lock().unwrap();
            if mg.update_normals_raw.is_empty() {
                0
            } else {
                mg.get_normals_ptr() as jlong
            }
        })
        .unwrap_or(0)
}

/// 获取 UV 数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUVs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let mg = m.lock().unwrap();
            if mg.update_uvs_raw.is_empty() {
                0
            } else {
                mg.get_uvs_ptr() as jlong
            }
        })
        .unwrap_or(0)
}

// ============================================================================
// 索引数据函数
// ============================================================================

/// 获取索引元素大小
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndexElementSize(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
) -> jlong {
    4 // u32 索引
}

/// 获取索引数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().index_count() as jlong)
        .unwrap_or(0)
}

/// Return the required byte count with a null buffer, or fill the first-person EBO.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyFirstPersonIndices(
    env: JNIEnv, _class: JClass, model: jlong, buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(handle) = models.get(&model) else { return 0 };
    let mut model = handle.lock().unwrap();
    let bytes = model.first_person_indices_bytes();
    let Ok(size) = jint::try_from(bytes) else { return 0 };
    if buffer.is_null() || bytes == 0 { return size; }
    if env.get_direct_buffer_capacity(&buffer).unwrap_or(0) < bytes { return 0; }
    let Ok(dst) = env.get_direct_buffer_address(&buffer) else { return 0 };
    model.write_first_person_indices(unsafe { std::slice::from_raw_parts_mut(dst, bytes) });
    size
}

/// 获取索引数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_indices_ptr() as jlong)
        .unwrap_or(0)
}

// ============================================================================
// 材质相关函数
// ============================================================================

/// 获取材质数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().material_count() as jlong)
        .unwrap_or(0)
}

/// 获取材质纹理路径
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let tex_idx = model.materials[idx].texture_index;
            if tex_idx >= 0 && (tex_idx as usize) < model.texture_paths.len() {
                if let Ok(s) = env.new_string(&model.texture_paths[tex_idx as usize]) {
                    return s.into_raw();
                }
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// 获取材质 Sphere 纹理路径
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let env_idx = model.materials[idx].environment_index;
            if env_idx >= 0 && (env_idx as usize) < model.texture_paths.len() {
                if let Ok(s) = env.new_string(&model.texture_paths[env_idx as usize]) {
                    return s.into_raw();
                }
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// 获取材质 Toon 纹理路径
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTex(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let toon_idx = model.materials[idx].toon_index;
            if toon_idx >= 0 && (toon_idx as usize) < model.texture_paths.len() {
                if let Ok(s) = env.new_string(&model.texture_paths[toon_idx as usize]) {
                    return s.into_raw();
                }
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

// 颜色数据缓存（每种颜色独立缓冲区，避免互相覆盖）
thread_local! {
    static AMBIENT_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
    static DIFFUSE_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
    static SPECULAR_BUFFER: std::cell::RefCell<[f32; 4]> = std::cell::RefCell::new([0.0; 4]);
}

/// 获取材质环境光颜色指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialAmbient(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let ambient = model.materials[idx].ambient;
            AMBIENT_BUFFER.with(|buf| {
                let mut b = buf.borrow_mut();
                b[0] = ambient.x;
                b[1] = ambient.y;
                b[2] = ambient.z;
                b[3] = 1.0;
                b.as_ptr() as jlong
            })
        } else {
            0
        }
    } else {
        0
    }
}

/// 获取材质漫反射颜色指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialDiffuse(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let diffuse = model.materials[idx].diffuse;
            DIFFUSE_BUFFER.with(|buf| {
                let mut b = buf.borrow_mut();
                b[0] = diffuse.x;
                b[1] = diffuse.y;
                b[2] = diffuse.z;
                b[3] = diffuse.w;
                b.as_ptr() as jlong
            })
        } else {
            0
        }
    } else {
        0
    }
}

/// 获取材质高光颜色指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpecular(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.materials.len() {
            let specular = model.materials[idx].specular;
            SPECULAR_BUFFER.with(|buf| {
                let mut b = buf.borrow_mut();
                b[0] = specular.x;
                b[1] = specular.y;
                b[2] = specular.z;
                b[3] = 1.0;
                b.as_ptr() as jlong
            })
        } else {
            0
        }
    } else {
        0
    }
}

/// 获取材质高光强度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpecularPower(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .and_then(|m| {
            let model = m.lock().unwrap();
            model
                .materials
                .get(pos as usize)
                .map(|mat| mat.specular_strength)
        })
        .unwrap_or(1.0)
}

/// 获取材质透明度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialAlpha(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .and_then(|m| {
            let model = m.lock().unwrap();
            model.materials.get(pos as usize).map(|mat| mat.diffuse.w)
        })
        .unwrap_or(1.0)
}

/// 获取纹理乘法因子指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    // 返回默认白色乘法因子
    static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
    DEFAULT_MUL.as_ptr() as jlong
}

/// 获取纹理加法因子指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
    DEFAULT_ADD.as_ptr() as jlong
}

/// 获取 Sphere 纹理模式
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models.get(&model).map_or(0, |model| {
        let model = model.lock().unwrap();
        model.materials.get(pos as usize).map_or(0, |m| {
            if m.environment_mode == 3 && model.sphere_uvs.is_empty() {
                return 0;
            }
            jint::from(m.environment_mode)
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSharedToon(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models.get(&model).map_or(-1, |model| {
        model.lock().unwrap().materials.get(pos as usize)
            .and_then(|m| m.shared_toon)
            .map_or(-1, jint::from)
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSphereUVs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models.get(&model).map_or(0, |model| {
        let model = model.lock().unwrap();
        if model.sphere_uvs.is_empty() { 0 } else { model.sphere_uvs.as_ptr() as jlong }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPmxRenderMaterial(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jint,
    values: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0 };
    let model = model.lock().unwrap();
    if model.is_vrm() {
        return 0;
    }
    let Some(mat) = model.materials.get(pos as usize) else { return 0 };
    let parameters = [
        mat.diffuse.x, mat.diffuse.y, mat.diffuse.z,
        mat.ambient.x, mat.ambient.y, mat.ambient.z,
        mat.specular.x, mat.specular.y, mat.specular.z, mat.specular_strength,
        mat.edge_color.x, mat.edge_color.y, mat.edge_color.z, mat.edge_color.w, mat.edge_scale,
        if mat.has_edge() { 1.0 } else { 0.0 },
    ];
    env.set_float_array_region(&values, 0, &parameters).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetRenderBounds(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    gpu_bones: jint,
    gpu_morphs: jint,
    bounds: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0 };
    let Some(values) = model.lock().unwrap().render_bounds(
        gpu_bones.max(0) as usize, gpu_morphs.max(0) as usize,
    ) else { return 0 };
    env.set_float_array_region(&bounds, 0, &values).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetFootIkPositions(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    positions: jni::objects::JFloatArray,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0 };
    let model = model.lock().unwrap();
    let mut mask = 0;
    for side in 0..2 {
        if let Some(position) = model.foot_ik_position(side) {
            if env.set_float_array_region(&positions, side as jint * 3, &position).is_ok() {
                mask |= 1 << side;
            }
        }
    }
    mask
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetFootTerrain(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    offsets: JFloatArray,
) {
    let mut values = [0.0; 14];
    if !offsets.is_null() {
        let Ok(length) = env.get_array_length(&offsets) else { return };
        if length < 13 { return; }
        let count = values.len().min(length as usize);
        if env.get_float_array_region(&offsets, 0, &mut values[..count]).is_err() { return; }
    }
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&model) {
        model.lock().unwrap().set_foot_terrain(&values);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetWorldClothTerrain(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    boxes: JFloatArray,
    count: jint,
    x: f64,
    y: f64,
    z: f64,
    origin_x: jint,
    origin_y: jint,
    origin_z: jint,
    scale: f32,
    qx: f32,
    qy: f32,
    qz: f32,
    qw: f32,
) {
    use crate::physics::cloth_terrain::{RenderFrame, BOX_STRIDE, MAX_SDF_BOXES};
    let anchor = glam::DVec3::new(origin_x.into(), origin_y.into(), origin_z.into());
    let origin = anchor + glam::DVec3::new(x, y, z);
    let rotation = glam::Quat::from_xyzw(qx, qy, qz, qw);
    let frame = (count > 0 && origin.is_finite() && rotation.is_finite()
        && rotation.length_squared() > 0.5 && scale.is_finite() && scale >= 0.001)
        .then(|| RenderFrame { origin, rotation: rotation.normalize(), scale });
    if count < 0 || count as usize > MAX_SDF_BOXES { return; }
    let mut data = [0.0; MAX_SDF_BOXES * BOX_STRIDE];
    let values = if frame.is_some() && !boxes.is_null() {
        let data = &mut data[..count as usize * BOX_STRIDE];
        if env.get_float_array_region(&boxes, 0, data).is_err() { return; }
        Some(&data[..])
    } else {
        None
    };
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&model) {
        model.lock().unwrap().set_world_cloth_terrain(frame, anchor, values);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_StartPlayerRagdoll(
    env: JNIEnv, _class: JClass, model: jlong, yaw: jfloat, scale: jfloat,
    vx: jfloat, vy: jfloat, vz: jfloat, scene: JFloatArray, count: jint,
) -> jboolean {
    use crate::physics::player_ragdoll::MAX_SCENE_BOXES;
    if count < 0 || count as usize > MAX_SCENE_BOXES { return 0; }
    let mut bounds = [0.0; MAX_SCENE_BOXES * 6];
    let boxes = &mut bounds[..count as usize * 6];
    if env.get_float_array_region(&scene, 0, boxes).is_err() { return 0; }
    let models = MODELS.read().unwrap();
    models.get(&model).is_some_and(|model| {
        model.lock().unwrap().start_player_ragdoll(yaw, scale, glam::Vec3::new(vx, vy, vz), boxes)
    }) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_StopPlayerRagdoll(
    _env: JNIEnv, _class: JClass, model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&model) {
        model.lock().unwrap().stop_player_ragdoll();
    }
}

/// 获取 Sphere 纹理乘法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
    DEFAULT_MUL.as_ptr() as jlong
}

/// 获取 Sphere 纹理加法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialSpTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
    DEFAULT_ADD.as_ptr() as jlong
}

/// 获取 Toon 纹理乘法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTextureMulFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_MUL: [f32; 4] = [1.0, 1.0, 1.0, 1.0];
    DEFAULT_MUL.as_ptr() as jlong
}

/// 获取 Toon 纹理加法因子
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialToonTextureAddFactor(
    _env: JNIEnv,
    _class: JClass,
    _model: jlong,
    _pos: jlong,
) -> jlong {
    static DEFAULT_ADD: [f32; 4] = [0.0, 0.0, 0.0, 0.0];
    DEFAULT_ADD.as_ptr() as jlong
}

/// 获取材质双面标志
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialBothFace(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .and_then(|m| {
            let model = m.lock().unwrap();
            model
                .materials
                .get(pos as usize)
                .map(|mat| mat.is_double_sided())
        })
        .map(|v| if v { 1u8 } else { 0u8 })
        .unwrap_or(0u8)
}

// ============================================================================
// 子网格函数
// ============================================================================

/// 获取子网格数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().submesh_count() as jlong)
        .unwrap_or(0)
}

/// 获取子网格材质 ID
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshMaterialID(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.submeshes.len() {
            return model.submeshes[idx].material_id;
        }
    }
    0
}

/// 获取子网格起始索引
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshBeginIndex(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.submeshes.len() {
            return model.submeshes[idx].begin_index as jint;
        }
    }
    0
}

/// 获取子网格索引数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSubMeshVertexCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let idx = pos as usize;
        if idx < model.submeshes.len() {
            return model.submeshes[idx].index_count as jint;
        }
    }
    0
}

// ============================================================================
// 动画相关函数
// ============================================================================

/// 切换动画（支持多动画层）
/// layer: 动画层ID（0-3），0为基础层，1-3为叠加层
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ChangeModelAnim(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    anim: jlong,
    layer: jlong,
) {
    // 先读取动画并释放锁，避免同时持有 MODELS+ANIMATIONS 双锁
    let anim_opt = {
        let animations = ANIMATIONS.read().unwrap();
        animations.get(&anim).cloned()
    };
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let layer_id = layer as usize;
        model.set_layer_animation(layer_id, anim_opt);
        model.play_layer(layer_id);
    }
}

/// 重置物理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetModelPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.reset_physics();
    }
}

/// 加载动画
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadAnimation(
    mut env: JNIEnv,
    _class: JClass,
    model_handle: jlong,
    filename: JString,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    // 支持 "path.fbx#StackName" 语法选择指定 AnimationStack
    let (file_path, stack_name) = if let Some(pos) = filename_str.rfind('#') {
        let lower = filename_str[..pos].to_ascii_lowercase();
        if lower.ends_with(".fbx") {
            (&filename_str[..pos], Some(&filename_str[pos + 1..]))
        } else {
            (filename_str.as_str(), None)
        }
    } else {
        (filename_str.as_str(), None)
    };

    let lower = file_path.to_ascii_lowercase();
    let is_fbx = lower.ends_with(".fbx");

    // FBX 手臂校正需要模型骨骼位置，先提取后释放 MODELS 锁
    let arm_positions = if is_fbx {
        let models = MODELS.read().unwrap();
        if let Some(model_arc) = models.get(&model_handle) {
            let model = model_arc.lock().unwrap();
            let mut pos = std::collections::HashMap::new();
            for name in &[
                "左肩",
                "左腕",
                "左ひじ",
                "左手首",
                "右肩",
                "右腕",
                "右ひじ",
                "右手首",
            ] {
                if let Some(idx) = model.bone_manager.find_bone_by_name(name) {
                    if let Some(bone) = model.bone_manager.get_bone(idx) {
                        pos.insert(name.to_string(), bone.initial_position);
                    }
                }
            }
            pos
        } else {
            std::collections::HashMap::new()
        }
    } else {
        std::collections::HashMap::new()
    };

    let result = if is_fbx {
        // 使用 FBX 缓存避免重复解析大文件
        let cache = {
            let cache_map = FBX_CACHE.read().unwrap();
            cache_map.get(file_path).cloned()
        };
        let cache = match cache {
            Some(c) => c,
            None => match fbx_loader::FbxCache::load(file_path) {
                Ok(c) => {
                    let arc = Arc::new(c);
                    let mut cache_map = FBX_CACHE.write().unwrap();
                    cache_map.insert(file_path.to_string(), arc.clone());
                    arc
                }
                Err(e) => {
                    log::error!("FBX 解析失败: {}", e);
                    return 0;
                }
            },
        };
        cache.load_animation(stack_name).map(|mut anim| {
            fbx_loader::apply_arm_retarget_correction_with_reference(
                &mut anim,
                &arm_positions,
                Some(cache.arm_reference_dirs()),
            );
            register_animation(anim)
        })
    } else {
        VmdFile::load(file_path).map(|vmd| register_animation(VmdAnimation::from_vmd_file(vmd)))
    };

    match result {
        Ok(handle) => handle,
        Err(e) => {
            log::error!("Failed to load animation: {}", e);
            0
        }
    }
}

/// 预加载 FBX 文件到缓存（避免首次加载动画时阻塞）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PreloadFbxFile(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jboolean {
    let path: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    {
        let cache_map = FBX_CACHE.read().unwrap();
        if cache_map.contains_key(&path) {
            return 1; // 已缓存
        }
    }
    match fbx_loader::FbxCache::load(&path) {
        Ok(c) => {
            let mut cache_map = FBX_CACHE.write().unwrap();
            cache_map.insert(path, Arc::new(c));
            1
        }
        Err(e) => {
            log::error!("FBX 预加载失败: {}", e);
            0
        }
    }
}

/// 列出 FBX 文件中所有 AnimationStack 名称（JSON 数组）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ListFbxStacks(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jstring {
    let path: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return ptr::null_mut(),
    };
    // 优先从缓存获取
    let stacks = {
        let cache_map = FBX_CACHE.read().unwrap();
        cache_map.get(&path).map(|c| c.stack_names().to_vec())
    };
    let stacks = match stacks {
        Some(s) => s,
        None => match fbx_loader::list_fbx_stacks(&path) {
            Ok(s) => s,
            Err(e) => {
                log::error!("列出 FBX Stack 失败: {}", e);
                return ptr::null_mut();
            }
        },
    };
    let json = serde_json::to_string(&stacks).unwrap_or_else(|_| "[]".to_string());
    match env.new_string(&json) {
        Ok(s) => s.into_raw(),
        Err(_) => ptr::null_mut(),
    }
}

/// 清除 FBX 文件缓存
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearFbxCache(
    _env: JNIEnv,
    _class: JClass,
) {
    let mut cache_map = FBX_CACHE.write().unwrap();
    cache_map.clear();
}

/// 删除动画
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteAnimation(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) {
    let mut animations = ANIMATIONS.write().unwrap_or_else(|e| e.into_inner());
    animations.remove(&anim);
}

/// 查询动画是否包含相机数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasCameraData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        if animation.has_camera() {
            1u8
        } else {
            0u8
        }
    } else {
        0u8
    }
}

/// 获取动画最大帧数（包含相机轨道）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetAnimMaxFrame(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jfloat {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        animation.max_frame() as jfloat
    } else {
        0.0
    }
}

/// Sample the sleep reference without moving the bones or playback cursor of the live model.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SampleSleepBones(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    anim: jlong,
    names: JObjectArray,
    output: JFloatArray,
) -> jboolean {
    let animation = ANIMATIONS.read().unwrap().get(&anim).cloned();
    let Some(animation) = animation else { return 0 };
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0 };
    let mut bones = model.lock().unwrap().bone_manager.clone();
    drop(models);
    bones.begin_update();
    bones.reset_all_ik_enabled();
    bones.clear_physics_bone_indices();
    animation.evaluate(0.0, &mut bones, &mut crate::morph::MorphManager::new());
    bones.update_transforms(false);
    bones.update_transforms(true);

    let mut positions = [f32::NAN; 12];
    for index in 0..4 {
        let Ok(name) = env.get_object_array_element(&names, index as i32) else { return 0 };
        let name = JString::from(name);
        let Ok(name) = env.get_string(&name) else { return 0 };
        if let Some(index_in_model) = bones.find_bone_by_name(&name.to_string_lossy()) {
            let position = bones.get_global_transform(index_in_model).w_axis.truncate().to_array();
            positions[index * 3..index * 3 + 3].copy_from_slice(&position);
        }
    }
    env.set_float_array_region(&output, 0, &positions).is_ok() as jboolean
}

/// 获取相机变换数据，写入 ByteBuffer
/// 布局: pos_x, pos_y, pos_z (3×f32) + rot_x, rot_y, rot_z (3×f32) + fov (f32) + is_perspective (i32) = 32 字节
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetCameraTransform(
    env: JNIEnv,
    _class: JClass,
    anim: jlong,
    frame: jfloat,
    buffer: JByteBuffer,
) {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        let transform = animation.get_camera_transform(frame);

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if capacity < 32 {
            log::error!("GetCameraTransform: 缓冲区容量 {} < 32 字节", capacity);
            return;
        }
        unsafe {
            let ptr = dst as *mut f32;
            // position (3 × f32)
            *ptr.add(0) = transform.position.x;
            *ptr.add(1) = transform.position.y;
            *ptr.add(2) = transform.position.z;
            // rotation (3 × f32, 欧拉角弧度)
            *ptr.add(3) = transform.rotation.x;
            *ptr.add(4) = transform.rotation.y;
            *ptr.add(5) = transform.rotation.z;
            // fov (f32)
            *ptr.add(6) = transform.fov;
            // is_perspective (i32, 0/1)
            let i_ptr = ptr.add(7) as *mut i32;
            *i_ptr = if transform.is_perspective { 1 } else { 0 };
        }
    }
}

/// 查询动画是否包含骨骼关键帧
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasBoneData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        if animation.has_bones() {
            1u8
        } else {
            0u8
        }
    } else {
        0u8
    }
}

/// 查询动画是否包含表情关键帧
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasMorphData(
    _env: JNIEnv,
    _class: JClass,
    anim: jlong,
) -> jboolean {
    let animations = ANIMATIONS.read().unwrap();
    if let Some(animation) = animations.get(&anim) {
        if animation.has_morphs() {
            1u8
        } else {
            0u8
        }
    } else {
        0u8
    }
}

/// 将 source 动画的骨骼和 Morph 数据合并到 target 动画中
/// 实现方式：克隆 target → 合并 source → 替换回 HashMap
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_MergeAnimation(
    _env: JNIEnv,
    _class: JClass,
    target: jlong,
    source: jlong,
) {
    // 先读取并克隆两个动画，避免借用冲突
    let (target_clone, source_ref) = {
        let animations = ANIMATIONS.read().unwrap();
        let t = animations.get(&target).cloned();
        let s = animations.get(&source).cloned();
        (t, s)
    };

    if let (Some(target_arc), Some(source_arc)) = (target_clone, source_ref) {
        let mut merged = (*target_arc).clone();
        merged.merge(&source_arc);
        // 写回 HashMap，替换原 target
        let mut animations = ANIMATIONS.write().unwrap();
        animations.insert(target, Arc::new(merged));
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_OverlayStageMorphs(
    _env: JNIEnv, _class: JClass, target: jlong, source: jlong,
) {
    let mut animations = ANIMATIONS.write().unwrap();
    let Some(overlay) = animations.get(&source).cloned() else { return };
    if let Some(base) = animations.get_mut(&target) {
        Arc::make_mut(base).overlay_morphs(&overlay);
    }
}

/// 设置模型全局变换（用于人物移动时传递位置给物理系统）
/// 传入 4x4 矩阵的 16 个 float 值（列主序）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelTransform(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    m00: jfloat,
    m01: jfloat,
    m02: jfloat,
    m03: jfloat,
    m10: jfloat,
    m11: jfloat,
    m12: jfloat,
    m13: jfloat,
    m20: jfloat,
    m21: jfloat,
    m22: jfloat,
    m23: jfloat,
    m30: jfloat,
    m31: jfloat,
    m32: jfloat,
    m33: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let transform = glam::Mat4::from_cols_array(&[
            m00, m01, m02, m03, m10, m11, m12, m13, m20, m21, m22, m23, m30, m31, m32, m33,
        ]);
        model.set_model_transform(transform);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelGlideTransform(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    x: jfloat,
    y: jfloat,
    z: jfloat,
    qx: jfloat,
    qy: jfloat,
    qz: jfloat,
    qw: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        model_arc.lock().unwrap().set_model_glide_transform(
            glam::Quat::from_xyzw(qx, qy, qz, qw),
            glam::Vec3::new(x, y, z),
        );
    }
}

/// 设置模型位置和朝向（简化版，用于惯性计算）
/// pos_x, pos_y, pos_z: 模型位置（已缩放）
/// yaw: 人物朝向角度（弧度）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelPositionAndYaw(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    pos_x: jfloat,
    pos_y: jfloat,
    pos_z: jfloat,
    yaw: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_model_position_and_yaw(pos_x, pos_y, pos_z, yaw);
    }
}

/// 设置头部角度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetHeadAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    head_x: jfloat,
    head_y: jfloat,
    head_z: jfloat,
    _is_head_in_sync: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_head_angle(head_x, head_y, head_z);
    }
}

/// 设置眼球追踪角度（眼睛看向摄像头）
/// eye_x: 上下看的角度（弧度，正值向上）
/// eye_y: 左右看的角度（弧度，正值向左）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    eye_x: jfloat,
    eye_y: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_eye_angle(eye_x, eye_y);
    }
}

/// 设置眼球最大转动角度
/// max_angle: 最大角度（弧度），默认 0.35（约 20 度）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeMaxAngle(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    max_angle: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_eye_max_angle(max_angle);
    }
}

/// 启用/禁用眼球追踪
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetEyeTrackingEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_eye_tracking_enabled(enabled != 0);
    }
}

/// 获取眼球追踪是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsEyeTrackingEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let model = m.lock().unwrap();
            if model.is_eye_tracking_enabled() {
                1u8
            } else {
                0u8
            }
        })
        .unwrap_or(0u8)
}

/// 启用/禁用自动眨眼
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetAutoBlinkEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_auto_blink_enabled(enabled != 0);
    }
}

/// 获取自动眨眼是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsAutoBlinkEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| {
            let model = m.lock().unwrap();
            if model.is_auto_blink_enabled() {
                1u8
            } else {
                0u8
            }
        })
        .unwrap_or(0u8)
}

/// 设置眨眼参数
/// interval: 眨眼间隔（秒），默认 4.0
/// duration: 眨眼持续时间（秒），默认 0.15
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBlinkParams(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    interval: jfloat,
    duration: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_blink_params(interval, duration);
    }
}

// ============================================================================
// 动画层控制函数（新增）
// ============================================================================

/// 播放指定层的动画
/// layer: 动画层ID（0-3）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PlayLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.play_layer(layer as usize);
    }
}

/// 停止指定层的动画
/// layer: 动画层ID（0-3）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_StopLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.stop_layer(layer as usize);
    }
}

/// 暂停指定层的动画
/// layer: 动画层ID（0-3）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_PauseLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.pause_layer(layer as usize);
    }
}

/// 恢复指定层的动画
/// layer: 动画层ID（0-3）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResumeLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.resume_layer(layer as usize);
    }
}

/// 设置动画层权重
/// layer: 动画层ID（0-3）
/// weight: 权重值（0.0 - 1.0）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    weight: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_weight(layer as usize, weight);
    }
}

/// 设置动画层播放速度
/// layer: 动画层ID（0-3）
/// speed: 速度倍率（0.0+，1.0为正常速度）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerSpeed(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    speed: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_speed(layer as usize, speed);
    }
}

/// 跳转到指定帧
/// layer: 动画层ID（0-3）
/// frame: 目标帧号
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SeekLayer(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    frame: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.seek_layer(layer as usize, frame);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLocomotionPhase(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    models.get(&model).map_or(0.0, |model| model.lock().unwrap().locomotion_phase())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLocomotion(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    phase: jfloat,
    speed: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&model) {
        model.lock().unwrap().set_locomotion(phase, speed);
    }
}

/// 设置动画层淡入淡出时间
/// layer: 动画层ID（0-3）
/// fadeIn: 淡入时间（秒）
/// fadeOut: 淡出时间（秒）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerFadeTimes(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    fade_in: jfloat,
    fade_out: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_fade_times(layer as usize, fade_in, fade_out);
    }
}

/// 带过渡地切换指定层的动画（姿态缓存过渡）
///
/// 从当前骨骼姿态平滑过渡到新动画，避免动作切换时的突兀感。
///
/// # 参数
/// - model: 模型句柄
/// - layer: 动画层ID（0-3）
/// - animation: 动画句柄（0表示清除动画）
/// - transition_time: 过渡时间（秒），推荐 0.2 ~ 0.5 秒
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TransitionLayerTo(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    animation: jlong,
    transition_time: jfloat,
) {
    let anim = if animation != 0 {
        let animations = ANIMATIONS.read().unwrap();
        animations.get(&animation).cloned()
    } else {
        None
    };
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.transition_layer_to(layer as usize, anim, transition_time);
    }
}

/// 获取动画层最大帧数
/// layer: 动画层ID（0-3）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLayerMaxFrame(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_layer_max_frame(layer as usize) as jfloat;
    }
    0.0
}

/// 检测层动画是否播放完毕（非循环动画到达末帧）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsLayerAnimationFinished(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_layer_finished(layer as usize) {
            1
        } else {
            0
        }
    } else {
        1 // 无模型视为已完成
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasAnimationTransition(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    MODELS.read().unwrap().get(&model).is_some_and(|instance| {
        instance.lock().unwrap().has_animation_transition()
    }) as jboolean
}

/// 设置层骨骼遮罩（按根骨骼名，仅影响该骨骼及其子孙）
/// bone_name 为 null 时清除遮罩
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerBoneMask(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    bone_name: JString,
) -> jboolean {
    let name_opt: Option<String> = if bone_name.is_null() {
        None
    } else {
        match env.get_string(&bone_name) {
            Ok(s) => Some(s.into()),
            Err(_) => return 0,
        }
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let ok = model.set_layer_bone_mask_by_name(layer as usize, name_opt.as_deref());
        if ok {
            1
        } else {
            0
        }
    } else {
        0
    }
}

/// 设置层骨骼排除集（按根骨骼名，该骨骼及其子孙不受动画影响）
/// bone_name 为 null 时清除排除
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerBoneExclude(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    bone_name: JString,
) -> jboolean {
    let name_opt: Option<String> = if bone_name.is_null() {
        None
    } else {
        match env.get_string(&bone_name) {
            Ok(s) => Some(s.into()),
            Err(_) => return 0,
        }
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let ok = model.set_layer_bone_exclude_by_name(layer as usize, name_opt.as_deref());
        if ok {
            1
        } else {
            0
        }
    } else {
        0
    }
}

/// 设置动画层是否循环播放
/// loop_play: true=循环，false=播放到尾帧后停留
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetLayerLoop(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
    loop_play: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_layer_loop(layer as usize, loop_play != 0);
    }
}

// ============================================================================
// 纹理相关函数
// ============================================================================

/// 加载纹理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadTexture(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    match load_texture(&filename_str) {
        Ok(texture) => register_texture(texture),
        Err(e) => {
            log::error!("Failed to load texture: {}", e);
            0
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_EncodeRelayTexture(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
    limit: jint,
) -> jbyteArray {
    let Ok(filename) = env.get_string(&filename) else { return ptr::null_mut(); };
    let filename: String = filename.into();
    let Ok(bytes) = crate::texture::encode_relay_texture(
        std::path::Path::new(&filename), limit.clamp(1, 2048) as u32,
    ) else { return ptr::null_mut(); };
    env.byte_array_from_slice(&bytes)
        .map(|array| array.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// 删除纹理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteTexture(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) {
    let mut textures = TEXTURES.write().unwrap_or_else(|e| e.into_inner());
    textures.remove(&tex);
}

/// 获取纹理宽度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureX(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jint {
    let textures = TEXTURES.read().unwrap();
    textures.get(&tex).map(|t| t.width as jint).unwrap_or(0)
}

/// 获取纹理高度
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureY(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jint {
    let textures = TEXTURES.read().unwrap();
    textures.get(&tex).map(|t| t.height as jint).unwrap_or(0)
}

/// 获取纹理数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTextureData(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jlong {
    let textures = TEXTURES.read().unwrap();
    textures
        .get(&tex)
        .map(|t| t.data.as_ptr() as jlong)
        .unwrap_or(0)
}

/// 检查纹理是否有透明通道
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_TextureHasAlpha(
    _env: JNIEnv,
    _class: JClass,
    tex: jlong,
) -> jboolean {
    let textures = TEXTURES.read().unwrap();
    textures
        .get(&tex)
        .map(|t| if t.has_alpha { 1u8 } else { 0u8 })
        .unwrap_or(0u8)
}

// ============================================================================
// 矩阵相关函数
// ============================================================================

use once_cell::sync::Lazy;
use std::sync::Mutex;

/// 矩阵存储（使用 HashMap + ID，避免 Vec 扩容导致指针失效）
static MATRICES: Lazy<Mutex<std::collections::HashMap<i64, glam::Mat4>>> =
    Lazy::new(|| Mutex::new(std::collections::HashMap::new()));

/// 矩阵 ID 计数器
fn next_matrix_id() -> i64 {
    use std::sync::atomic::{AtomicI64, Ordering};
    static MAT_COUNTER: AtomicI64 = AtomicI64::new(1);
    MAT_COUNTER.fetch_add(1, Ordering::SeqCst)
}

/// 创建矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CreateMat(
    _env: JNIEnv,
    _class: JClass,
) -> jlong {
    let id = next_matrix_id();
    let mut matrices = MATRICES.lock().unwrap();
    matrices.insert(id, glam::Mat4::IDENTITY);
    id
}

/// 删除矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_DeleteMat(
    _env: JNIEnv,
    _class: JClass,
    mat: jlong,
) {
    let mut matrices = MATRICES.lock().unwrap_or_else(|e| e.into_inner());
    matrices.remove(&mat);
}

/// 将矩阵数据复制到 ByteBuffer（64 字节 = 16 floats）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyMatToBuffer(
    env: JNIEnv,
    _class: JClass,
    mat: jlong,
    buffer: JByteBuffer,
) -> jboolean {
    let matrices = MATRICES.lock().unwrap();
    if let Some(m) = matrices.get(&mat) {
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if capacity < 64 {
            log::error!("CopyMatToBuffer: 缓冲区容量 {} < 64 字节", capacity);
            return 0;
        }
        unsafe {
            let src = m as *const glam::Mat4 as *const u8;
            ptr::copy_nonoverlapping(src, dst, 64);
        }
        return 1;
    }
    0
}

/// 获取右手矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetRightHandMat(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model_guard = model_arc.lock().unwrap();
        let hand_mat = model_guard.get_right_hand_matrix();
        drop(model_guard);
        drop(models);
        let mut matrices = MATRICES.lock().unwrap();
        if let Some(m) = matrices.get_mut(&mat) {
            *m = hand_mat;
        }
    }
}

/// 获取左手矩阵
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLeftHandMat(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mat: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model_guard = model_arc.lock().unwrap();
        let hand_mat = model_guard.get_left_hand_matrix();
        drop(model_guard);
        drop(models);
        let mut matrices = MATRICES.lock().unwrap();
        if let Some(m) = matrices.get_mut(&mat) {
            *m = hand_mat;
        }
    }
}

// ============================================================================
// 物理系统相关函数
// ============================================================================

/// 初始化模型物理系统
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        if model.init_physics() {
            return 1;
        }
    }
    0
}

/// 重置物理系统
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.reset_physics();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBodyPhysicsSuspended(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    suspended: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        model_arc.lock().unwrap().set_body_physics_suspended(suspended != 0);
    }
}

/// 启用/禁用物理
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPhysicsEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_physics_enabled(enabled != 0);
    }
}

/// 获取物理是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsPhysicsEnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_physics_enabled() {
            return 1;
        }
    }
    0
}

/// 获取物理是否已初始化
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_HasPhysics(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.has_physics() {
            return 1;
        }
    }
    0
}

/// 获取物理调试信息（返回 JSON 字符串）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPhysicsDebugInfo(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let debug_info = model.get_physics_debug_info();
        if let Ok(s) = env.new_string(&debug_info) {
            return s.into_raw();
        }
    }
    env.new_string("{}")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

// ============================================================================
// 材质可见性控制（用于脱外套等功能）
// ============================================================================

/// 获取材质是否可见
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsMaterialVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_material_visible(index as usize) {
            1
        } else {
            0
        }
    } else {
        1 // 默认可见
    }
}

/// 设置材质可见性
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMaterialVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
    visible: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_material_visible(index as usize, visible != 0);
    }
}

/// 根据材质名称设置可见性（支持部分匹配，返回匹配的材质数量）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMaterialVisibleByName(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    name: JString,
    visible: jboolean,
) -> jint {
    let name_str: String = match env.get_string(&name) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_material_visible_by_name(&name_str, visible != 0) as jint
    } else {
        0
    }
}

/// 设置所有材质可见性
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetAllMaterialsVisible(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    visible: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_all_materials_visible(visible != 0);
    }
}

/// 获取材质名称
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if let Some(name) = model.get_material_name(index as usize) {
            if let Ok(s) = env.new_string(name) {
                return s.into_raw();
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// 获取所有材质名称（JSON 数组格式）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialNames(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let names = model.get_material_names();
        // 构建简单的 JSON 数组
        let json = format!(
            "[{}]",
            names
                .iter()
                .map(|n| format!("\"{}\"", n.replace('"', "\\\"")))
                .collect::<Vec<_>>()
                .join(",")
        );
        if let Ok(s) = env.new_string(&json) {
            return s.into_raw();
        }
    }
    env.new_string("[]")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

// ============================================================================
// GPU 蒙皮相关函数
// ============================================================================

/// 获取骨骼数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().bone_manager.bone_count() as jint)
        .unwrap_or(0)
}

/// 获取蒙皮矩阵数据指针（用于 GPU 蒙皮）
/// 返回所有骨骼的蒙皮矩阵（skinning matrix = global * inverse_bind）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetSkinningMatrices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let matrices = model.bone_manager.get_skinning_matrices();
        if !matrices.is_empty() {
            return matrices.as_ptr() as jlong;
        }
    }
    0
}

/// 复制蒙皮矩阵到 ByteBuffer（线程安全，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopySkinningMatricesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let matrices = model.bone_manager.get_skinning_matrices();
        if matrices.is_empty() {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let bone_count = matrices.len();
        let byte_size = bone_count * 64; // 每个 Mat4 = 16 floats * 4 bytes
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopySkinningMatricesToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = matrices.as_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return bone_count as jint;
    }
    0
}

/// 获取顶点骨骼索引数据指针（ivec4 格式，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneIndices(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_bone_indices_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

/// 复制骨骼索引到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBoneIndicesToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_bone_indices_ptr();
        if ptr.is_null() {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let byte_size = (vertex_count as usize) * 16; // 4 int * 4 bytes
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyBoneIndicesToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = ptr as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return vertex_count;
    }
    0
}

/// 获取顶点骨骼权重数据指针（vec4 格式，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_bone_weights_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

/// 复制骨骼权重到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBoneWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_bone_weights_ptr();
        if ptr.is_null() {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let byte_size = (vertex_count as usize) * 16; // 4 float * 4 bytes
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyBoneWeightsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = ptr as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return vertex_count;
    }
    0
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetModelMorphOverride(
    _env: JNIEnv, _class: JClass, handle: jlong, index: jint,
) -> jfloat {
    MODELS.read().unwrap().get(&handle)
        .map_or(0.0, |model| model.lock().unwrap().model_morph_override(index as usize))
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelMorphOverride(
    _env: JNIEnv, _class: JClass, handle: jlong, index: jint, weight: jfloat,
) {
    if let Some(model) = MODELS.read().unwrap().get(&handle) {
        model.lock().unwrap().set_model_morph_override(index as usize, weight);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelMorphDragPreview(
    _env: JNIEnv, _class: JClass, model: jlong, index: jint, weight: jfloat,
) {
    if let Some(instance) = MODELS.read().unwrap().get(&model) {
        instance.lock().unwrap().set_model_morph_drag_preview(index, weight);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelMorphPreview(
    mut env: JNIEnv,
    _class: JClass,
    handle: jlong,
    names: JObjectArray,
    weights: JFloatArray,
) {
    let Ok(count) = env.get_array_length(&names) else { return };
    if env.get_array_length(&weights).ok() != Some(count) { return; }
    let mut values = vec![0.0; count as usize];
    if env.get_float_array_region(&weights, 0, &mut values).is_err() { return; }
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&handle) else { return };
    let mut model = model.lock().unwrap();
    let mut preview = Vec::with_capacity(values.len());
    for (index, weight) in values.into_iter().enumerate() {
        let Ok(object) = env.get_object_array_element(&names, index as jint) else { return };
        let name = JString::from(object);
        if !name.is_null() && weight.is_finite() {
            let Ok(decoded) = env.get_string(&name) else { return };
            if let Some(morph) = model.morph_manager.find_morph_by_name(&decoded.to_string_lossy()) {
                preview.push((morph, weight.clamp(0.0, 1.0)));
            }
        }
        let _ = env.delete_local_ref(name);
    }
    model.set_model_morph_preview(preview);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_AddBodyArmTarget(
    mut env: JNIEnv, _class: JClass, handle: jlong, upper: JString, elbow: JString, wrist: JString,
    x: jfloat, y: jfloat, z: jfloat, weight: jfloat,
) {
    let Ok(upper) = env.get_string(&upper).map(|name| name.to_string_lossy().into_owned()) else { return };
    let Ok(elbow) = env.get_string(&elbow).map(|name| name.to_string_lossy().into_owned()) else { return };
    let Ok(wrist) = env.get_string(&wrist).map(|name| name.to_string_lossy().into_owned()) else { return };
    if let Some(model) = MODELS.read().unwrap().get(&handle) {
        model.lock().unwrap().add_body_arm_target([&upper, &elbow, &wrist], Vec3::new(x, y, z), weight);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearBodyArmTargets(
    _env: JNIEnv, _class: JClass, handle: jlong,
) {
    if let Some(model) = MODELS.read().unwrap().get(&handle) {
        model.lock().unwrap().clear_body_arm_targets();
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBodyInteractionGrab(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    bone: jint,
    dx: jfloat,
    dy: jfloat,
    dz: jfloat,
    hit_model_x: jfloat,
    hit_model_y: jfloat,
    hit_model_z: jfloat,
    hit_local_x: jfloat,
    hit_local_y: jfloat,
    hit_local_z: jfloat,
    cloth_radius: jfloat,
) {
    let models = MODELS.read().unwrap();
    let Some(entry) = models.get(&handle) else { return };
    let mut model = entry.lock().unwrap();
    let Some(bone) = usize::try_from(bone)
        .ok()
        .filter(|&bone| model.bone_manager.get_bone(bone).is_some())
    else {
        model.clear_body_interaction_grab(slot, false);
        return;
    };
    model.set_body_interaction_grab(
        slot,
        bone,
        Vec3::new(dx, dy, dz),
        Vec3::new(hit_model_x, hit_model_y, hit_model_z),
        Vec3::new(hit_local_x, hit_local_y, hit_local_z),
        cloth_radius,
    );
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearBodyInteractionGrab(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    slot: jint,
    smooth: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&handle) {
        model.lock().unwrap().clear_body_interaction_grab(slot, smooth != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BeginBodyPinch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    bone: jint,
    cx: jfloat,
    cy: jfloat,
    cz: jfloat,
    nx: jfloat,
    ny: jfloat,
    nz: jfloat,
    ax: jfloat,
    ay: jfloat,
    az: jfloat,
    max_span_model: jfloat,
    min_flat_span_model: jfloat,
) -> jfloat {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&handle) else { return min_flat_span_model };
    let mut model = slot.lock().unwrap();
    let Some(bone) = usize::try_from(bone)
        .ok()
        .filter(|&bone| model.bone_manager.get_bone(bone).is_some())
    else {
        model.end_body_pinch(false);
        return min_flat_span_model;
    };
    model.begin_body_pinch(
        bone,
        Vec3::new(cx, cy, cz),
        Vec3::new(nx, ny, nz),
        Vec3::new(ax, ay, az),
        max_span_model,
        min_flat_span_model,
    )
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateBodyPinch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    squeeze: jfloat,
    twist_rad: jfloat,
    max_span_model: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&handle) {
        model.lock().unwrap().update_body_pinch(squeeze, twist_rad, max_span_model);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_EndBodyPinch(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
    smooth: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&handle) {
        model.lock().unwrap().end_body_pinch(smooth != 0);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBodyPinchUniforms(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    output: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&handle) else { return 0 };
    let model = slot.lock().unwrap();
    model
        .body_pinch_uniforms()
        .is_some_and(|data| env.set_float_array_region(&output, 0, &data).is_ok()) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopySdefData(
    env: JNIEnv, _class: JClass, handle: jlong, buffer: JByteBuffer,
) -> jint {
    use crate::model::VertexWeight;
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&handle) else { return 0 };
    let model = model.lock().unwrap();
    if !model.weights.iter().any(|weight| matches!(weight, VertexWeight::Sdef { .. })) { return 0; }
    let count = model.weights.len().saturating_mul(10);
    if buffer.is_null() { return count as jint; }
    let Ok(capacity) = env.get_direct_buffer_capacity(&buffer) else { return 0 };
    let Ok(address) = env.get_direct_buffer_address(&buffer) else { return 0 };
    if capacity < count * 4 { return 0; }
    for (i, weight) in model.weights.iter().enumerate() {
        let record = match weight {
            VertexWeight::Sdef { c, r0, r1, .. } => [1.0, c.x, c.y, c.z, r0.x, r0.y, r0.z, r1.x, r1.y, r1.z],
            _ => [0.0; 10],
        };
        unsafe { ptr::copy_nonoverlapping(record.as_ptr().cast::<u8>(), address.add(i * 40), 40) };
    }
    count as jint
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetOriginalPositions(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_original_positions_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

/// 复制原始顶点位置到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalPositionsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if vertex_count <= 0 || vertex_count as usize > model.vertices.len() {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let byte_size = (vertex_count as usize) * 12; // 3 float * 4 bytes
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyOriginalPositionsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        let positions = model.get_original_positions_ptr();
        if positions.is_null() {
            // CPU models do not initialize GPU skinning data. Their bind positions are in vertices.
            let output = unsafe { std::slice::from_raw_parts_mut(dst, byte_size) };
            for (vertex, xyz) in model.vertices.iter().zip(output.chunks_exact_mut(12)) {
                for (value, coordinate) in vertex.position.to_array().into_iter().zip(xyz.chunks_exact_mut(4)) {
                    coordinate.copy_from_slice(&value.to_ne_bytes());
                }
            }
        } else {
            unsafe { ptr::copy_nonoverlapping(positions.cast::<u8>(), dst, byte_size) };
        }
        return vertex_count;
    }
    0
}

/// Copy the original texture coordinates, including when a damage morph moves UVs off the texture.
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalUvsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0 };
    let model = model.lock().unwrap();
    let length = model.vertices.len() * 8;
    let Ok(dst) = env.get_direct_buffer_address(&buffer) else { return 0 };
    if env.get_direct_buffer_capacity(&buffer).unwrap_or(0) < length {
        return 0;
    }
    let output = unsafe { std::slice::from_raw_parts_mut(dst, length) };
    for (vertex, uv) in model.vertices.iter().zip(output.chunks_exact_mut(8)) {
        uv[..4].copy_from_slice(&vertex.uv.x.to_ne_bytes());
        uv[4..].copy_from_slice(&vertex.uv.y.to_ne_bytes());
    }
    model.vertices.len() as jint
}

/// 获取原始法线数据指针（未蒙皮，用于 GPU 蒙皮）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetOriginalNormals(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_original_normals_ptr();
        if ptr.is_null() {
            return 0;
        }
        return ptr as jlong;
    }
    0
}

/// 复制原始法线到 ByteBuffer（线程安全）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyOriginalNormalsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let ptr = model.get_original_normals_ptr();
        if ptr.is_null() {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let byte_size = (vertex_count as usize) * 12; // 3 float * 4 bytes
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyOriginalNormalsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = ptr as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return vertex_count;
    }
    0
}

/// 获取 GPU 蒙皮调试信息（返回 JSON 字符串）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuSkinningDebugInfo<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();

        let vertex_count = model.vertices.len();
        let bone_count = model.bone_manager.bone_count();
        let bone_indices = model.get_bone_indices();
        let bone_weights = model.get_bone_weights();

        // 统计信息
        let mut max_bone_idx = -1i32;
        let mut invalid_idx_count = 0usize;
        let mut zero_weight_count = 0usize;
        let mut bdef1_count = 0usize;
        let mut bdef2_count = 0usize;
        let mut bdef4_count = 0usize;

        for i in 0..vertex_count {
            let base = i * 4;
            let mut total_weight = 0.0f32;
            let mut valid_bones = 0;
            let mut used_slots = 0;

            for j in 0..4 {
                let idx = bone_indices[base + j];
                let weight = bone_weights[base + j];

                if idx > max_bone_idx {
                    max_bone_idx = idx;
                }
                if idx >= 0 {
                    used_slots += 1;
                    if idx < bone_count as i32 {
                        valid_bones += 1;
                        total_weight += weight;
                    } else {
                        invalid_idx_count += 1;
                    }
                }
            }

            if valid_bones > 0 && total_weight < 0.001 {
                zero_weight_count += 1;
            }

            // 统计权重类型
            match used_slots {
                1 => bdef1_count += 1,
                2 => bdef2_count += 1,
                _ => bdef4_count += 1,
            }
        }

        // 物理信息
        let physics_enabled = model.is_physics_enabled();
        let dynamic_bones = model.get_dynamic_bone_count();

        let info = format!(
            "顶点:{}, 骨骼:{}, 最大索引:{}, 无效索引:{}, 零权重:{}, BDEF1:{}, BDEF2:{}, BDEF4+:{}, 物理:{}, 动态骨骼:{}",
            vertex_count, bone_count, max_bone_idx, invalid_idx_count, zero_weight_count,
            bdef1_count, bdef2_count, bdef4_count, physics_enabled, dynamic_bones
        );

        if let Ok(s) = env.new_string(&info) {
            return s.into_raw();
        }
    }

    ptr::null_mut()
}

/// 仅更新动画（不执行 CPU 蒙皮，用于 GPU 蒙皮模式）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_UpdateAnimationOnly(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    delta_time: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.tick_animation_no_skinning(delta_time);
    }
}

/// 并行批量更新多个模型的动画与物理（不执行 CPU 蒙皮，使用 rayon 多核加速）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BatchUpdateAnimationOnly(
    env: JNIEnv,
    _class: JClass,
    model_handles: jni::objects::JLongArray,
    delta_times: jni::objects::JFloatArray,
    physics_fps_caps: jni::objects::JFloatArray,
    count: jint,
) {
    if count <= 0 || model_handles.is_null() || delta_times.is_null() {
        return;
    }
    let count = count as usize;
    let Ok(handles_len) = env.get_array_length(&model_handles) else { return };
    let Ok(dts_len) = env.get_array_length(&delta_times) else { return };
    let actual_count = count
        .min(handles_len.max(0) as usize)
        .min(dts_len.max(0) as usize);
    if actual_count == 0 {
        return;
    }

    let mut handles = vec![0i64; actual_count];
    let mut dts = vec![0.0f32; actual_count];
    if env.get_long_array_region(&model_handles, 0, &mut handles).is_err()
        || env.get_float_array_region(&delta_times, 0, &mut dts).is_err()
    {
        return;
    }

    let mut fps_caps = vec![0.0f32; actual_count];
    if !physics_fps_caps.is_null() {
        if let Ok(caps_len) = env.get_array_length(&physics_fps_caps) {
            let cap_count = actual_count.min(caps_len.max(0) as usize);
            if cap_count > 0 {
                let _ = env.get_float_array_region(&physics_fps_caps, 0, &mut fps_caps[..cap_count]);
            }
        }
    }

    await_all_pending_batch_updates();

    // 短暂持有读锁收集 Arc 并按 handle 去重，防止重复句柄在同一并行批次竞争互斥锁
    let mut jobs = Vec::with_capacity(actual_count);
    let mut seen = Vec::with_capacity(actual_count);
    {
        let models = MODELS.read().unwrap();
        for i in 0..actual_count {
            let handle = handles[i];
            let dt = dts[i];
            if handle == 0 || !dt.is_finite() || dt <= 0.0 || seen.contains(&handle) {
                continue;
            }
            if let Some(model_arc) = models.get(&handle) {
                seen.push(handle);
                jobs.push((std::sync::Arc::clone(model_arc), dt, fps_caps[i]));
            }
        }
    }

    if jobs.is_empty() {
        return;
    }
    if jobs.len() == 1 {
        let (model_arc, dt, fps_cap) = &jobs[0];
        if let Ok(mut model) = model_arc.lock() {
            model.tick_animation_no_skinning_with_physics_fps_cap(*dt, *fps_cap);
        }
        return;
    }

    use rayon::prelude::*;
    jobs.par_iter().for_each(|(model_arc, dt, fps_cap)| {
        if let Ok(mut model) = model_arc.lock() {
            model.tick_animation_no_skinning_with_physics_fps_cap(*dt, *fps_cap);
        }
    });
}

/// 并行批量更新多个模型的动画、物理与可选 CPU 蒙皮（使用 rayon 多核加速）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BatchUpdateModels(
    env: JNIEnv,
    _class: JClass,
    model_handles: jni::objects::JLongArray,
    delta_times: jni::objects::JFloatArray,
    physics_fps_caps: jni::objects::JFloatArray,
    cpu_skinning_flags: jni::objects::JByteArray,
    count: jint,
) {
    if count <= 0 || model_handles.is_null() || delta_times.is_null() {
        return;
    }
    let count = count as usize;
    let Ok(handles_len) = env.get_array_length(&model_handles) else { return };
    let Ok(dts_len) = env.get_array_length(&delta_times) else { return };
    let actual_count = count
        .min(handles_len.max(0) as usize)
        .min(dts_len.max(0) as usize);
    if actual_count == 0 {
        return;
    }

    let mut handles = vec![0i64; actual_count];
    let mut dts = vec![0.0f32; actual_count];
    if env.get_long_array_region(&model_handles, 0, &mut handles).is_err()
        || env.get_float_array_region(&delta_times, 0, &mut dts).is_err()
    {
        return;
    }

    let mut fps_caps = vec![0.0f32; actual_count];
    if !physics_fps_caps.is_null() {
        if let Ok(caps_len) = env.get_array_length(&physics_fps_caps) {
            let cap_count = actual_count.min(caps_len.max(0) as usize);
            if cap_count > 0 {
                let _ = env.get_float_array_region(&physics_fps_caps, 0, &mut fps_caps[..cap_count]);
            }
        }
    }

    let mut cpu_flags = vec![0i8; actual_count];
    if !cpu_skinning_flags.is_null() {
        if let Ok(flags_len) = env.get_array_length(&cpu_skinning_flags) {
            let flag_count = actual_count.min(flags_len.max(0) as usize);
            if flag_count > 0 {
                let _ = env.get_byte_array_region(&cpu_skinning_flags, 0, &mut cpu_flags[..flag_count]);
            }
        }
    }

    let mut jobs = Vec::with_capacity(actual_count);
    let mut seen = Vec::with_capacity(actual_count);
    {
        let models = MODELS.read().unwrap();
        for i in 0..actual_count {
            let handle = handles[i];
            let dt = dts[i];
            if handle == 0 || !dt.is_finite() || dt <= 0.0 || seen.contains(&handle) {
                continue;
            }
            if let Some(model_arc) = models.get(&handle) {
                seen.push(handle);
                jobs.push((std::sync::Arc::clone(model_arc), dt, fps_caps[i], cpu_flags[i] != 0));
            }
        }
    }

    if jobs.is_empty() {
        return;
    }
    if jobs.len() == 1 {
        let (model_arc, dt, fps_cap, cpu_skinning) = &jobs[0];
        if let Ok(mut model) = model_arc.lock() {
            if *cpu_skinning {
                model.tick_animation_with_physics_fps_cap(*dt, *fps_cap);
            } else {
                model.tick_animation_no_skinning_with_physics_fps_cap(*dt, *fps_cap);
            }
        }
        return;
    }

    await_all_pending_batch_updates();

    use rayon::prelude::*;
    jobs.par_iter().for_each(|(model_arc, dt, fps_cap, cpu_skinning)| {
        if let Ok(mut model) = model_arc.lock() {
            if *cpu_skinning {
                model.tick_animation_with_physics_fps_cap(*dt, *fps_cap);
            } else {
                model.tick_animation_no_skinning_with_physics_fps_cap(*dt, *fps_cap);
            }
        }
    });
}

/// 异步提交多个模型的动画、物理与可选 CPU 蒙皮到 Rayon 后台线程池。
/// Render 线程提交后立即返回继续执行地形/阴影渲染，真正读取某个模型数据时由 `ModelSlot::lock()` 自动按单模型粒度汇合。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BeginBatchUpdateModels(
    env: JNIEnv,
    _class: JClass,
    model_handles: jni::objects::JLongArray,
    delta_times: jni::objects::JFloatArray,
    physics_fps_caps: jni::objects::JFloatArray,
    cpu_skinning_flags: jni::objects::JByteArray,
    count: jint,
) {
    if count <= 0 || model_handles.is_null() || delta_times.is_null() {
        return;
    }
    let count = count as usize;
    let Ok(handles_len) = env.get_array_length(&model_handles) else { return };
    let Ok(dts_len) = env.get_array_length(&delta_times) else { return };
    let actual_count = count
        .min(handles_len.max(0) as usize)
        .min(dts_len.max(0) as usize);
    if actual_count == 0 {
        return;
    }

    let mut handles = vec![0i64; actual_count];
    let mut dts = vec![0.0f32; actual_count];
    if env.get_long_array_region(&model_handles, 0, &mut handles).is_err()
        || env.get_float_array_region(&delta_times, 0, &mut dts).is_err()
    {
        return;
    }

    let mut fps_caps = vec![0.0f32; actual_count];
    if !physics_fps_caps.is_null() {
        if let Ok(caps_len) = env.get_array_length(&physics_fps_caps) {
            let cap_count = actual_count.min(caps_len.max(0) as usize);
            if cap_count > 0 {
                let _ = env.get_float_array_region(&physics_fps_caps, 0, &mut fps_caps[..cap_count]);
            }
        }
    }

    let mut cpu_flags = vec![0i8; actual_count];
    if !cpu_skinning_flags.is_null() {
        if let Ok(flags_len) = env.get_array_length(&cpu_skinning_flags) {
            let flag_count = actual_count.min(flags_len.max(0) as usize);
            if flag_count > 0 {
                let _ = env.get_byte_array_region(&cpu_skinning_flags, 0, &mut cpu_flags[..flag_count]);
            }
        }
    }

    await_all_pending_batch_updates();

    let mut tasks = Vec::with_capacity(actual_count);
    let mut seen = Vec::with_capacity(actual_count);
    {
        let models = MODELS.read().unwrap();
        for i in 0..actual_count {
            let handle = handles[i];
            let dt = dts[i];
            if handle == 0 || !dt.is_finite() || dt <= 0.0 || seen.contains(&handle) {
                continue;
            }
            if let Some(model_slot) = models.get(&handle) {
                seen.push(handle);
                let fps_cap = fps_caps[i];
                let cpu_skinning = cpu_flags[i] != 0;
                tasks.push((
                    Arc::clone(model_slot),
                    move |model: &mut crate::model::MmdModel| {
                        if cpu_skinning {
                            model.tick_animation_with_physics_fps_cap(dt, fps_cap);
                        } else {
                            model.tick_animation_no_skinning_with_physics_fps_cap(dt, fps_cap);
                        }
                    },
                ));
            }
        }
    }

    if !tasks.is_empty() {
        spawn_batch_tasks(&GLOBAL_BATCH, tasks);
    }
}

/// 等待当前帧所有尚未被读取触发汇合的后台批量模型更新任务完成（如被视锥剔除的模型）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_AwaitBatchUpdates(
    _env: JNIEnv,
    _class: JClass,
) {
    await_all_pending_batch_updates();
}

/// 初始化 GPU 蒙皮数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuSkinningData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.init_gpu_skinning_data();
    }
}

// ============================================================================
// GPU Morph 相关函数
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GpuMorphsFitBudget(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    models.get(&model)
        .is_some_and(|m| m.lock().unwrap().gpu_morphs_fit_budget()) as jboolean
}

/// 初始化 GPU Morph 数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuMorphData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.init_gpu_morph_data();
    }
}

/// 获取顶点 Morph 数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetVertexMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_vertex_morph_count() as jint)
        .unwrap_or(0)
}

/// 获取 GPU Morph 偏移数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphOffsets(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_gpu_morph_offsets_ptr() as jlong;
    }
    0
}

/// 获取 GPU Morph 偏移数据大小（字节）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphOffsetsSize(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_gpu_morph_offsets_size() as jlong)
        .unwrap_or(0)
}

/// 获取 GPU Morph 权重数据指针
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuMorphWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_gpu_morph_weights_ptr() as jlong;
    }
    0
}

/// 同步 GPU Morph 权重（从 MorphManager 更新到 GPU 缓冲区）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SyncGpuMorphWeights(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.sync_gpu_morph_weights();
    }
}

/// 复制 GPU Morph 偏移数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuMorphOffsetsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let size = model.get_gpu_morph_offsets_size();
        if size == 0 {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if size > capacity {
            log::error!(
                "CopyGpuMorphOffsetsToBuffer: 需要 {} 字节, 容量 {}",
                size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_morph_offsets_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, size);
        }
        return size as jlong;
    }
    0
}

/// 复制 GPU Morph 权重数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuMorphWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let morph_count = model.get_vertex_morph_count();
        if morph_count == 0 {
            return 0;
        }

        let byte_size = morph_count * 4; // float = 4 bytes
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyGpuMorphWeightsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_morph_weights_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return morph_count as jint;
    }
    0
}

/// 获取 GPU Morph 是否已初始化
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsGpuMorphInitialized(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_gpu_morph_initialized() {
            return 1;
        }
    }
    0
}

// ============================================================================
// VPD 表情预设相关函数
// ============================================================================

/// 加载 VPD 表情预设并应用到模型
///
/// VPD 文件可以同时包含骨骼姿势（Bone）和表情权重（Morph）数据，此函数会同时应用两者。
///
/// 返回值编码: 高16位为骨骼匹配数，低16位为 Morph 匹配数
/// - 成功: (bone_count << 16) | morph_count
/// - -1: 文件加载失败
/// - -2: 模型不存在
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVpdMorph(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    filename: JString,
) -> jint {
    use crate::animation::VpdFile;

    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return -1,
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();

        match VpdFile::load(&filename_str) {
            Ok(vpd) => {
                let mut morph_count = 0i32;
                let mut bone_count = 0i32;

                // 1. 应用 Morph 表情
                for morph_data in &vpd.morphs {
                    if let Some(idx) = model.morph_manager.find_morph_by_name(&morph_data.name) {
                        model.morph_manager.set_morph_weight(idx, morph_data.weight);
                        morph_count += 1;
                    }
                }

                // 2. 设置 VPD 骨骼姿势覆盖（会在每帧动画评估后自动应用）
                model.clear_vpd_bone_overrides();
                for bone_data in &vpd.bones {
                    if let Some(idx) = model.bone_manager.find_bone_by_name(&bone_data.name) {
                        model.set_vpd_bone_override(idx, bone_data.translation, bone_data.rotation);
                        bone_count += 1;
                    }
                }

                // 同步到 GPU 缓冲区（用于 GPU 蒙皮模式）
                model.sync_gpu_morph_weights();

                // 返回编码值: 高16位骨骼数，低16位 Morph 数
                return ((bone_count & 0xFFFF) << 16) | (morph_count & 0xFFFF);
            }
            Err(_) => {
                return -1;
            }
        }
    }
    -2
}

/// 设置单个外部骨骼姿态覆盖。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBoneOverride(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_index: jint,
    tx: jfloat,
    ty: jfloat,
    tz: jfloat,
    qx: jfloat,
    qy: jfloat,
    qz: jfloat,
    qw: jfloat,
) -> jboolean {
    if bone_index < 0 {
        return 0;
    }
    let Some(rotation) = make_override_rotation(qx, qy, qz, qw) else {
        return 0;
    };

    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };

    let mut model = model_arc.lock().unwrap();
    let bone_index = bone_index as usize;
    if bone_index >= model.bone_manager.bone_count() {
        return 0;
    }

    model.set_vpd_bone_override(bone_index, glam::Vec3::new(tx, ty, tz), rotation);
    1
}

/// 通过骨骼名设置外部骨骼姿态覆盖。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBoneOverrideByName(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_name: JString,
    tx: jfloat,
    ty: jfloat,
    tz: jfloat,
    qx: jfloat,
    qy: jfloat,
    qz: jfloat,
    qw: jfloat,
) -> jboolean {
    let Some(rotation) = make_override_rotation(qx, qy, qz, qw) else {
        return 0;
    };

    let bone_name: String = match env.get_string(&bone_name) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };

    let mut model = model_arc.lock().unwrap();
    let Some(bone_index) = model.bone_manager.find_bone_by_name(&bone_name) else {
        return 0;
    };

    model.set_vpd_bone_override(bone_index, glam::Vec3::new(tx, ty, tz), rotation);
    1
}

/// 清除所有外部骨骼姿态覆盖。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearBoneOverrides(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.clear_vpd_bone_overrides();
    }
}

/// 批量设置外部骨骼姿态覆盖。transforms 的布局为 [tx, ty, tz, qx, qy, qz, qw]。
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBoneOverrideBatch(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_indices: JIntArray,
    transforms: JFloatArray,
) -> jint {
    let index_len = match env.get_array_length(&bone_indices) {
        Ok(len) if len > 0 => len as usize,
        _ => return 0,
    };
    let transform_len = match env.get_array_length(&transforms) {
        Ok(len) if len > 0 => len as usize,
        _ => return 0,
    };
    let count = index_len.min(transform_len / BONE_OVERRIDE_TRANSFORM_STRIDE);
    if count == 0 {
        return 0;
    }

    let mut indices = vec![0i32; count];
    if env
        .get_int_array_region(&bone_indices, 0, &mut indices)
        .is_err()
    {
        return 0;
    }

    let mut transform_values = vec![0.0f32; count * BONE_OVERRIDE_TRANSFORM_STRIDE];
    if env
        .get_float_array_region(&transforms, 0, &mut transform_values)
        .is_err()
    {
        return 0;
    }

    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return -1;
    };

    let mut model = model_arc.lock().unwrap();
    let bone_count = model.bone_manager.bone_count();
    let mut applied = 0i32;

    for (i, &bone_index) in indices.iter().enumerate() {
        if bone_index < 0 {
            continue;
        }

        let bone_index = bone_index as usize;
        if bone_index >= bone_count {
            continue;
        }

        let off = i * BONE_OVERRIDE_TRANSFORM_STRIDE;
        let Some(rotation) = make_override_rotation(
            transform_values[off + 3],
            transform_values[off + 4],
            transform_values[off + 5],
            transform_values[off + 6],
        ) else {
            continue;
        };

        model.set_vpd_bone_override(
            bone_index,
            glam::Vec3::new(
                transform_values[off],
                transform_values[off + 1],
                transform_values[off + 2],
            ),
            rotation,
        );
        applied += 1;
    }

    applied
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetExternalIkOverride(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    ik_name: JString,
    enabled: jboolean,
) {
    let ik_name: String = match env.get_string(&ik_name) {
        Ok(s) => s.into(),
        Err(_) => return,
    };

    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return;
    };

    let mut model = model_arc.lock().unwrap();
    model.set_external_ik_override(ik_name, enabled != 0);
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ClearExternalIkOverrides(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return;
    };

    let mut model = model_arc.lock().unwrap();
    model.clear_external_ik_overrides();
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ResetAllMorphs(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.morph_manager.reset_all_weights();
        model.clear_vpd_bone_overrides();
        model.sync_gpu_morph_weights();
    }
}

/// 设置单个 Morph 权重（通过名称）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMorphWeightByName(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    morph_name: JString,
    weight: jfloat,
) -> jboolean {
    let name_str: String = match env.get_string(&morph_name) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        if let Some(idx) = model.morph_manager.find_morph_by_name(&name_str) {
            model.morph_manager.set_morph_weight(idx, weight);
            model.sync_gpu_morph_weights();
            return 1;
        }
    }
    0
}

/// 获取 Morph 数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.morph_manager.morph_count() as jlong;
    }
    0
}

/// 获取 Morph 名称（通过索引）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphName(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if let Some(morph) = model.morph_manager.get_morph(index as usize) {
            if let Ok(s) = env.new_string(&morph.name) {
                return s.into_raw();
            }
        }
    }
    env.new_string("")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTriangleMorphs(
    env: JNIEnv, _class: JClass, model: jlong, first_index: jint, material: jint,
) -> jni::sys::jintArray {
    if first_index < 0 { return ptr::null_mut() }
    let hits = MODELS.read().unwrap().get(&model)
        .map(|m| m.lock().unwrap().triangle_morphs(first_index as usize, material))
        .unwrap_or_default();
    let Ok(result) = env.new_int_array(hits.len() as jint) else { return ptr::null_mut() };
    if env.set_int_array_region(&result, 0, &hits).is_err() { return ptr::null_mut() }
    result.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTriangleMorphDragCandidates(
    env: JNIEnv, _class: JClass, model: jlong, first: jint, material: jint, a: jfloat, b: jfloat, c: jfloat,
) -> jni::sys::jfloatArray {
    let Some(instance) = MODELS.read().unwrap().get(&model).cloned() else { return ptr::null_mut() };
    let Ok(index) = usize::try_from(first) else { return ptr::null_mut() };
    let candidates = instance.lock().unwrap().triangle_morph_drag(index, material, [a, b, c]);
    let Ok(result) = env.new_float_array(candidates.len() as jint) else { return ptr::null_mut() };
    if env.set_float_array_region(&result, 0, &candidates).is_err() { return ptr::null_mut(); }
    result.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphInputDependencies(
    env: JNIEnv, _class: JClass, handle: jlong, index: jint,
) -> jni::sys::jintArray {
    let Some(instance) = MODELS.read().unwrap().get(&handle).cloned() else { return ptr::null_mut() };
    let indices = instance.lock().unwrap().morph_input_dependencies(index as usize);
    let Ok(array) = env.new_int_array(indices.len() as jint) else { return ptr::null_mut() };
    if env.set_int_array_region(&array, 0, &indices).is_err() { return ptr::null_mut() }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetPosedMorphCenters(
    env: JNIEnv, _class: JClass, handle: jlong,
) -> jni::sys::jfloatArray {
    let Some(instance) = MODELS.read().unwrap().get(&handle).cloned() else { return ptr::null_mut() };
    let rows = instance.lock().unwrap().posed_morph_centers();
    let Ok(array) = env.new_float_array(rows.len() as jint) else { return ptr::null_mut() };
    if env.set_float_array_region(&array, 0, &rows).is_err() { return ptr::null_mut() }
    array.into_raw()
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphTriangleMask(
    env: JNIEnv, _class: JClass, model: jlong, index: jint,
) -> jni::sys::jintArray {
    let Some(instance) = MODELS.read().unwrap().get(&model).cloned() else { return ptr::null_mut() };
    let mask = instance.lock().unwrap().morph_triangle_mask(index as usize);
    let Ok(result) = env.new_int_array(mask.len() as jint) else { return ptr::null_mut() };
    if env.set_int_array_region(&result, 0, &mask).is_err() { return ptr::null_mut() }
    result.into_raw()
}

/// 获取 Morph 权重（通过索引）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMorphWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
) -> jfloat {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if let Some(morph) = model.morph_manager.get_morph(index as usize) {
            return morph.weight;
        }
    }
    0.0
}

/// 设置 Morph 权重（通过索引）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetMorphWeight(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    index: jint,
    weight: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.morph_manager.set_morph_weight(index as usize, weight);
    }
}

// ====================================================================
// GPU UV Morph 相关函数
// ====================================================================

/// 初始化 GPU UV Morph 数据
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_InitGpuUvMorphData(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.init_gpu_uv_morph_data();
    }
}

/// 获取 UV Morph 数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUvMorphCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_uv_morph_count() as jint)
        .unwrap_or(0)
}

/// 获取 GPU UV Morph 偏移数据大小（字节）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetGpuUvMorphOffsetsSize(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    models
        .get(&model)
        .map(|m| m.lock().unwrap().get_gpu_uv_morph_offsets_size() as jlong)
        .unwrap_or(0)
}

/// 复制 GPU UV Morph 偏移数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuUvMorphOffsetsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let size = model.get_gpu_uv_morph_offsets_size();
        if size == 0 {
            return 0;
        }

        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if size > capacity {
            log::error!(
                "CopyGpuUvMorphOffsetsToBuffer: 需要 {} 字节, 容量 {}",
                size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_uv_morph_offsets_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, size);
        }
        return size as jlong;
    }
    0
}

/// 复制 GPU UV Morph 权重数据到 ByteBuffer
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuUvMorphWeightsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let morph_count = model.get_uv_morph_count();
        if morph_count == 0 {
            return 0;
        }

        let byte_size = morph_count * 4;
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyGpuUvMorphWeightsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = model.get_gpu_uv_morph_weights_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return morph_count as jint;
    }
    0
}

// ====================================================================
// 材质 Morph 结果相关函数
// ====================================================================

/// 获取材质 Morph 结果数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetMaterialMorphResultCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.get_material_morph_result_count() as jint;
    }
    0
}

/// 复制材质 Morph 结果到 ByteBuffer
/// 每个材质 56 个 float:
/// mul[diffuse(4) + specular(3) + specular_strength(1) + ambient(3) +
///     edge_color(4) + edge_size(1) + texture_tint(4) + environment_tint(4) + toon_tint(4)] = 28
/// + add[同上布局] = 28
/// 渲染时：final = base * mul + add
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyMaterialMorphResultsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let result_count = model.get_material_morph_result_count();
        let flat = model.get_material_morph_results_flat();
        if flat.is_empty() {
            return 0;
        }

        let byte_size = flat.len() * 4;
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyMaterialMorphResultsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }
        unsafe {
            let src = flat.as_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return result_count as jint;
    }
    0
}

// ==================== 物理配置相关 ====================

/// 设置全局物理配置（Bullet3，实时调整）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetPhysicsConfig(
    _env: JNIEnv,
    _class: JClass,
    enabled: jboolean,
    gravity_y: jfloat,
    physics_fps: jfloat,
    follow_frame_rate: jboolean,
    max_substep_count: jint,
    inertia_strength: jfloat,
    max_linear_velocity: jfloat,
    max_angular_velocity: jfloat,
    joints_enabled: jboolean,
    debug_log: jboolean,
) {
    use crate::physics::config::update_core_config;

    update_core_config(
        enabled != 0,
        gravity_y,
        physics_fps,
        follow_frame_rate != 0,
        max_substep_count as i32,
        inertia_strength,
        max_linear_velocity,
        max_angular_velocity,
        joints_enabled != 0,
        debug_log != 0,
    );

    if debug_log != 0 {
        log::info!(
            "[Bullet3 物理配置] 重力={}, FPS={}, 惯性={}",
            gravity_y,
            physics_fps,
            inertia_strength
        );
    }
}



/// 设置乳摇物理与轻量防穿模配置（实时调整）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBreastAndAntiClippingConfig(
    _env: JNIEnv,
    _class: JClass,
    breast_enabled: jboolean,
    breast_mode: jint,
    breast_strength: jfloat,
    breast_stiffness: jfloat,
    breast_damping: jfloat,
    anti_clipping_enabled: jboolean,
) {
    crate::physics::config::update_breast_and_anti_clipping_config(
        breast_enabled != 0,
        breast_mode,
        breast_strength,
        breast_stiffness,
        breast_damping,
        anti_clipping_enabled != 0,
    );
}

/// 获取模型防穿模代理胶囊数量（若未启用或无数据返回 0）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetAntiClippingColliderCount(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        return model.anti_clipping_collider_count() as jint;
    }
    0
}

/// 复制每顶点防穿模掩码到 ByteBuffer（uint32，静态数据仅需初始化上传一次）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyAntiClippingVertexMasksToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    vertex_count: jint,
) -> jint {
    if vertex_count <= 0 {
        return 0;
    }
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let Some(masks) = model.anti_clipping_vertex_masks() else {
            return 0;
        };
        let count = (vertex_count as usize).min(masks.len());
        let byte_size = count * std::mem::size_of::<u32>();
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            return 0;
        }
        unsafe {
            ptr::copy_nonoverlapping(masks.as_ptr() as *const u8, dst, byte_size);
        }
        return count as jint;
    }
    0
}

/// 复制当前帧防穿模代理胶囊数据到 ByteBuffer（每胶囊 8 个 float = 32 字节），返回有效胶囊数量
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuCollidersToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    max_colliders: jint,
) -> jint {
    if max_colliders <= 0 {
        return 0;
    }
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let floats = model.pack_anti_clipping_colliders();
        let stride = crate::physics::FLOATS_PER_COLLIDER;
        let count = (floats.len() / stride).min(max_colliders as usize);
        if count == 0 {
            return 0;
        }
        let byte_size = count * stride * std::mem::size_of::<f32>();
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            return 0;
        }
        unsafe {
            ptr::copy_nonoverlapping(floats.as_ptr() as *const u8, dst, byte_size);
        }
        return count as jint;
    }
    0
}

// ========== 第一人称模式相关 ==========

/// 设置第一人称模式（启用时自动隐藏头部子网格，禁用时恢复）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetFirstPersonMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.set_first_person_mode(enabled != 0);
    }
}

/// 获取第一人称模式是否启用
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsFirstPersonMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        if model.is_first_person_enabled() {
            1
        } else {
            0
        }
    } else {
        0
    }
}

/// 获取头部骨骼的静态 Y 坐标（模型局部空间，用于相机高度计算）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetHeadBonePositionY(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        model.get_head_bone_rest_position_y()
    } else {
        0.0
    }
}

/// 获取眼睛骨骼的当前动画位置（模型局部空间）
/// 每帧调用，返回经过动画/物理更新后的实时 [x, y, z]
/// 如果传入的 out 数组长度 < 3 则不写入
#[no_mangle]
#[allow(unused_mut)]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetEyeBonePosition(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    out: jni::objects::JFloatArray,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut model = model_arc.lock().unwrap();
        let pos = model.get_eye_bone_animated_position();
        let buf: [f32; 3] = [pos.x, pos.y, pos.z];
        let _ = env.set_float_array_region(&out, 0, &buf);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetUnconstrainedEyeBonePosition(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out: jni::objects::JFloatArray,
) {
    let models = MODELS.read().unwrap();
    if let Some(model) = models.get(&model) {
        let eye = model.lock().unwrap().unconstrained_eye_position();
        let _ = env.set_float_array_region(&out, 0, &eye.to_array());
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ConstrainFirstPersonEye(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    constrained: jboolean,
    x: jfloat,
    y: jfloat,
    z: jfloat,
    cpu_skinning: jboolean,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let target = (constrained != 0).then(|| Vec3::new(x, y, z));
    models.get(&model).is_some_and(|model| {
        model.lock().unwrap().constrain_first_person_eye(target, cpu_skinning != 0)
    }) as jboolean
}

// ============================================================================
// 批量子网格元数据（G3 优化）
// ============================================================================

/// 批量获取所有子网格的渲染元数据，消除 Java 侧逐子网格 JNI 调用
/// 每子网格 20 字节：materialID(i32) + beginIndex(i32) + vertexCount(i32) + alpha(f32) + isVisible(u8) + bothFace(u8) + hasEdge(u8) + pad(1)
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_BatchGetSubMeshData(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let out_ptr = match env.get_direct_buffer_address(&buffer) {
        Ok(p) => p,
        Err(_) => return 0,
    };
    let out_cap = match env.get_direct_buffer_capacity(&buffer) {
        Ok(c) => c,
        Err(_) => return 0,
    };
    let output = unsafe { std::slice::from_raw_parts_mut(out_ptr, out_cap) };

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        model.batch_get_sub_mesh_data(output) as jint
    } else {
        0
    }
}

// ============================================================================
// 公共 API 相关
// ============================================================================

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_RaycastModelGrab(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    ray: JFloatArray,
    hide_head: jboolean,
    output: JFloatArray,
) -> jint {
    let mut points = [0.0; 6];
    if env.get_float_array_region(&ray, 0, &mut points).is_err() { return -1; }
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return -1 };
    let model = slot.lock().unwrap();
    let origin = Vec3::new(points[0], points[1], points[2]);
    let end = Vec3::new(points[3], points[4], points[5]);
    let Some((bone, contact, fraction, material)) = model.raycast_model_grab(origin, end, hide_head != 0) else { return -1 };
    if env.set_float_array_region(&output, 0, &[contact.x, contact.y, contact.z, fraction]).is_err() { return -1; }
    if env.get_array_length(&output).unwrap_or(0) >= 5 {
        if env.set_float_array_region(&output, 4, &[material as f32]).is_err() { return -1; }
    }
    bone as jint
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_RaycastModelSurface(
    env: JNIEnv, _class: JClass, model: jlong, ray: JFloatArray, hide_head: jboolean, output: JFloatArray,
) -> jint {
    raycast_surface(env, model, ray, hide_head, output, None)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_RaycastRenderedModelSurface(
    env: JNIEnv, _class: JClass, model: jlong, ray: JFloatArray, hide_head: jboolean, output: JFloatArray,
    positions: JByteBuffer,
) -> jint {
    raycast_surface(env, model, ray, hide_head, output, Some(positions))
}

fn raycast_surface(
    env: JNIEnv, handle: jlong, ray: JFloatArray, hide_head: jboolean, output: JFloatArray,
    positions: Option<JByteBuffer>,
) -> jint {
    if ray.is_null() || output.is_null() || env.get_array_length(&ray).unwrap_or(0) < 6
        || env.get_array_length(&output).unwrap_or(0) < 8
    {
        return -1;
    }
    let mut points = [0.0; 6];
    if env.get_float_array_region(&ray, 0, &mut points).is_err() { return -1; }
    let Ok(models) = MODELS.read() else { return -1 };
    let Some(slot) = models.get(&handle) else { return -1 };
    let Ok(model) = slot.lock() else { return -1 };
    let origin = Vec3::from_slice(&points[..3]);
    let end = Vec3::from_slice(&points[3..]);
    let hit = if let Some(buffer) = positions {
        let Ok(ptr) = env.get_direct_buffer_address(&buffer) else { return -1 };
        let Ok(bytes) = env.get_direct_buffer_capacity(&buffer) else { return -1 };
        let Some(expected) = model.vertices.len().checked_mul(3 * size_of::<f32>()) else { return -1 };
        if bytes != expected || bytes > isize::MAX as usize || ptr.cast::<f32>().align_offset(1) != 0 {
            return -1;
        }
        // The Java render thread keeps the direct buffer alive and exclusively owned for this call.
        let positions = unsafe { std::slice::from_raw_parts(ptr.cast::<f32>(), bytes / size_of::<f32>()) };
        model.raycast_rendered_model_surface(origin, end, hide_head != 0, positions)
    } else {
        model.raycast_model_surface(origin, end, hide_head != 0)
    };
    let Some((bone, point, rest, fraction, material)) = hit else { return -1 };
    let values = [point.x, point.y, point.z, rest.x, rest.y, rest.z, fraction, material as f32];
    if env.set_float_array_region(&output, 0, &values).is_err() { return -1; }
    bone as jint
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetTriangleContactBone(
    _env: JNIEnv, _class: JClass, model: jlong, first: jint, a: jfloat, b: jfloat, c: jfloat,
) -> jint {
    let models = MODELS.read().unwrap();
    models.get(&model).and_then(|slot| slot.lock().unwrap().triangle_contact_bone(first as usize, [a,b,c]))
        .map_or(-1, |bone| bone as jint)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetBodySleepPhase(
    _env: JNIEnv, _class: JClass, model: jlong, frame: jfloat, arm_weight: jfloat,
) {
    // Called every frame for a sleeping model, before its draw joins the background update.
    if let Some(input) = SLEEP_INPUTS.read().unwrap_or_else(|e| e.into_inner()).get(&model) {
        input.set(frame, arm_weight);
        return;
    }
    let Some(slot) = MODELS.read().unwrap().get(&model).cloned() else { return };
    let input = slot.lock().unwrap_or_else(|e| e.into_inner()).sleep_phase_input();
    input.set(frame, arm_weight);
    SLEEP_INPUTS.write().unwrap_or_else(|e| e.into_inner()).insert(model, input);
}

/// Per-handle sleep pose inputs, so a sleeping model's per-frame phase never waits on the model lock.
static SLEEP_INPUTS: Lazy<std::sync::RwLock<std::collections::HashMap<i64, Arc<crate::model::SleepPhaseInput>>>> =
    Lazy::new(|| std::sync::RwLock::new(std::collections::HashMap::new()));

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBodyPullRotation(
    env: JNIEnv, _class: JClass, model: jlong, rotation: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return 0 };
    let pose = slot.lock().unwrap().body_pull_rotation();
    env.set_float_array_region(&rotation, 0, &pose.to_array()).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneTransformByIndex(
    env: JNIEnv, _class: JClass, model: jlong, index: jint, matrix: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return 0 };
    let model = slot.lock().unwrap();
    let Some(bone) = model.bone_manager.get_bone(index as usize) else { return 0 };
    env.set_float_array_region(&matrix, 0, &bone.local_to_world.to_cols_array()).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetExternalCapsule(
    _env: JNIEnv, _class: JClass, model: jlong, owner: jlong, ax: jfloat, ay: jfloat, az: jfloat,
    bx: jfloat, by: jfloat, bz: jfloat, radius: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(slot) = models.get(&model) {
        slot.lock().unwrap().set_external_capsule(owner, Vec3::new(ax, ay, az), Vec3::new(bx, by, bz), radius);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelTouch(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone: jint,
    contact: JFloatArray,
    center: JFloatArray,
    radius: jfloat,
) {
    use crate::physics::touch_probe::TouchProbe;
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return };
    let mut model = slot.lock().unwrap();
    if bone < 0 {
        model.set_model_touch(None);
        return;
    }
    let mut anchor = [0.0; 3];
    let mut probe = [0.0; 6];
    if env.get_float_array_region(&contact, 0, &mut anchor).is_err()
        || env.get_float_array_region(&center, 0, &mut probe).is_err() {
        return;
    }
    model.set_model_touch(Some(TouchProbe {
        bone: bone as usize,
        contact: Vec3::from_array(anchor),
        center: Vec3::new(probe[0], probe[1], probe[2]),
        direction: Vec3::new(probe[3], probe[4], probe[5]).normalize_or_zero(),
        radius,
    }));
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneName(
    env: JNIEnv, _class: JClass, model: jlong, bone: jint,
) -> jstring {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return ptr::null_mut() };
    let model = slot.lock().unwrap();
    model.bone_manager.bone_name(bone as usize)
        .and_then(|name| env.new_string(name).ok()).map_or(ptr::null_mut(), JString::into_raw)
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelArrangements(
    mut env: JNIEnv, _class: JClass, model: jlong, names: JObjectArray, encoded: JFloatArray, flags: JIntArray,
) {
    let Ok(count) = env.get_array_length(&names) else { return };
    let count = count as usize;
    if count > 16_384
        || env.get_array_length(&encoded).ok() != Some((count * Arrangement::STRIDE) as jint)
        || env.get_array_length(&flags).ok() != Some(count as jint) { return; }
    let mut values = vec![0.0; count * Arrangement::STRIDE];
    let mut options = vec![0; count];
    if env.get_float_array_region(&encoded, 0, &mut values).is_err()
        || env.get_int_array_region(&flags, 0, &mut options).is_err() { return; }
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return };
    let mut model = slot.lock().unwrap();
    let mut entries = Vec::with_capacity(count);
    for (index, (values, flags)) in values.chunks_exact(Arrangement::STRIDE).zip(options).enumerate() {
        let Ok(object) = env.get_object_array_element(&names, index as jint) else { return };
        let name = JString::from(object);
        if !name.is_null() {
            let Ok(decoded) = env.get_string(&name) else { return };
            if let Some(entry) = model.bone_manager.find_bone_by_name(&decoded.to_string_lossy())
                .and_then(|bone| Arrangement::new(bone, values.try_into().unwrap(), flags)) {
                entries.push(entry);
            };
        }
        let _ = env.delete_local_ref(name);
    }
    model.arrangements = entries;
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetModelArrangementPreview(
    _env: JNIEnv, _class: JClass, model: jlong, bone: jint, x: jfloat, y: jfloat, z: jfloat,
    flags: jint, patch_radius: jfloat, sphere_radius: jfloat, hit_x: jfloat, hit_y: jfloat, hit_z: jfloat,
) {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return };
    let mut model = slot.lock().unwrap();
    let values = [x, y, z, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0, patch_radius, sphere_radius, hit_x, hit_y, hit_z];
    model.arrangement_preview = usize::try_from(bone).ok()
        .filter(|&bone| model.bone_manager.get_bone(bone).is_some())
        .and_then(|bone| Arrangement::new(bone, &values, flags & (1 | 8 | 16)));
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ReleaseModelArrangement(
    env: JNIEnv, _class: JClass, model: jlong, output: JFloatArray,
) -> jboolean {
    if env.get_array_length(&output).ok().is_none_or(|length| length < 7) { return 0; }
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return 0 };
    let anchor = slot.lock().unwrap().release_arrangement_preview();
    anchor.is_some_and(|anchor| env.set_float_array_region(&output, 0, &anchor).is_ok()) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetModelArrangementAnchor(
    mut env: JNIEnv, _class: JClass, model: jlong, name: JString, output: JFloatArray,
) -> jboolean {
    let Ok(decoded) = env.get_string(&name) else { return 0 };
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return 0 };
    let model = slot.lock().unwrap();
    model.bone_manager.find_bone_by_name(&decoded.to_string_lossy())
        .and_then(|bone| model.arrangement_anchor(bone))
        .is_some_and(|anchor| env.set_float_array_region(&output, 0, &anchor).is_ok()) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetClothTouchProbe(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    output: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(slot) = models.get(&model) else { return 0 };
    let model = slot.lock().unwrap();
    model.cloth_touch_parameters().is_some_and(|data| env.set_float_array_region(&output, 0, &data).is_ok()) as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneTransform(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_name: JString,
    matrix: JFloatArray,
) -> jboolean {
    let Ok(name) = env.get_string(&bone_name) else { return 0; };
    let name = name.to_string_lossy();
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    let Some(index) = model.bone_manager.find_bone_by_name(&name) else { return 0; };
    let transform = model.bone_manager.get_global_transform(index).to_cols_array();
    env.set_float_array_region(&matrix, 0, &transform).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneRestPosition(
    mut env: JNIEnv,
    _class: JClass,
    model: jlong,
    bone_name: JString,
    position: JFloatArray,
) -> jboolean {
    let Ok(name) = env.get_string(&bone_name) else { return 0; };
    let name = name.to_string_lossy();
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let model = model.lock().unwrap();
    let Some(index) = model.bone_manager.find_bone_by_name(&name) else { return 0; };
    let Some(bone) = model.bone_manager.get_bone(index) else { return 0; };
    let rest = bone.initial_position.to_array();
    env.set_float_array_region(&position, 0, &rest).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetItemGripTransform(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    left: jboolean,
    matrix: JFloatArray,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(model) = models.get(&model) else { return 0; };
    let Some(transform) = model.lock().unwrap().item_grip_matrix(left != 0) else { return 0; };
    env.set_float_array_region(&matrix, 0, &transform.to_cols_array()).is_ok() as jboolean
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetLayerFrame(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    layer: jlong,
) -> jfloat {
    let models = MODELS.read().unwrap();
    models.get(&model).map_or(0.0, |model| {
        model.lock().unwrap().get_layer_current_frame(layer as usize)
    })
}

/// 获取所有骨骼名称（JSON 数组格式）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetBoneNames(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jstring {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let bone_count = model.bone_manager.bone_count();
        let mut names = Vec::with_capacity(bone_count);
        for i in 0..bone_count {
            if let Some(bone) = model.bone_manager.get_bone(i) {
                names.push(format!("\"{}\"", bone.name.replace('"', "\\\"")));
            }
        }
        let json = format!("[{}]", names.join(","));
        if let Ok(s) = env.new_string(&json) {
            return s.into_raw();
        }
    }
    env.new_string("[]")
        .map(|s| s.into_raw())
        .unwrap_or(ptr::null_mut())
}

/// 复制所有骨骼的实时世界位置到 ByteBuffer
/// 每个骨骼 3 个 float (x, y, z)，共 boneCount * 12 字节
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyBonePositionsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let bone_count = model.bone_manager.bone_count();
        if bone_count == 0 {
            return 0;
        }

        let byte_size = bone_count * 12; // 3 floats * 4 bytes
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyBonePositionsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }

        // 逐骨骼写入位置
        let dst_floats = unsafe { std::slice::from_raw_parts_mut(dst as *mut f32, bone_count * 3) };
        for i in 0..bone_count {
            if let Some(bone) = model.bone_manager.get_bone(i) {
                let pos = bone.position();
                dst_floats[i * 3] = pos.x;
                dst_floats[i * 3 + 1] = pos.y;
                dst_floats[i * 3 + 2] = pos.z;
            }
        }
        return bone_count as jint;
    }
    0
}

/// 复制实时 UV 数据到 ByteBuffer（经过 UV Morph 变形后）
/// 每个顶点 2 个 float (u, v)，共 vertexCount * 8 字节
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyRealtimeUVsToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let model = model_arc.lock().unwrap();
        let uv_raw = &model.update_uvs_raw;
        if uv_raw.is_empty() {
            return 0;
        }

        let vertex_count = uv_raw.len() / 2;
        let byte_size = uv_raw.len() * 4; // f32 = 4 bytes
        let dst = match env.get_direct_buffer_address(&buffer) {
            Ok(p) => p,
            Err(_) => return 0,
        };
        let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
        if byte_size > capacity {
            log::error!(
                "CopyRealtimeUVsToBuffer: 需要 {} 字节, 容量 {}",
                byte_size,
                capacity
            );
            return 0;
        }

        unsafe {
            let src = uv_raw.as_ptr() as *const u8;
            ptr::copy_nonoverlapping(src, dst, byte_size);
        }
        return vertex_count as jint;
    }
    0
}

// ============================================================================
// 内存统计
// ============================================================================

/// 获取模型在 Rust 堆上的内存占用（字节）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetModelMemoryUsage(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jlong {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let m = model_arc.lock().unwrap();
        m.memory_usage() as jlong
    } else {
        0
    }
}

// ============================================================================
// VR 联动
// ============================================================================

/// 批量设置 VR 追踪数据（3 追踪点 × 7 float = 21）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRTrackingData(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
) {
    let mut buf = [0.0f32; 21];
    if env
        .get_float_array_region(&tracking_data, 0, &mut buf)
        .is_err()
    {
        return;
    }
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_tracking_data(&buf);
    }
}

/// 启用/禁用 VR 模式
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_ApplyVRTrackingInput(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    tracking_data: jni::objects::JFloatArray,
) {
    let mut buf = [0.0f32; 21];
    if env
        .get_float_array_region(&tracking_data, 0, &mut buf)
        .is_err()
    {
        return;
    }

    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.apply_java_vr_tracking_input_packet(&buf);
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVREnabled(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    enabled: jboolean,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_enabled(enabled != 0);
    }
}

/// 设置 VR IK 参数
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRIKParams(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    arm_ik_strength: jfloat,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_ik_strength(arm_ik_strength);
    }
}

/// 设置舞台模式腿部 IK 是否启用。
/// 设置 VR 手部渲染模式（0=全身, 1=仅左手, 2=仅右手）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_SetVRHandMode(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
    mode: jint,
) {
    let models = MODELS.read().unwrap();
    if let Some(model_arc) = models.get(&model) {
        let mut m = model_arc.lock().unwrap();
        m.set_vr_hand_mode(mode as u8);
    }
}

/// 加载 VRM 模型
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_LoadModelVRM(
    mut env: JNIEnv,
    _class: JClass,
    filename: JString,
    _dir: JString,
    _layer_count: jlong,
) -> jlong {
    let filename_str: String = match env.get_string(&filename) {
        Ok(s) => s.into(),
        Err(_) => return 0,
    };

    match load_vrm(&filename_str) {
        Ok(model) => register_model(model),
        Err(e) => {
            log::error!("Failed to load VRM: {}", e);
            0
        }
    }
}

/// 查询模型是否为 VRM 格式
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_IsVrmModel(
    _env: JNIEnv,
    _class: JClass,
    model: jlong,
) -> jboolean {
    let models = MODELS.read().unwrap();
    if let Some(m) = models.get(&model) {
        let m = m.lock().unwrap();
        if m.is_vrm() {
            1
        } else {
            0
        }
    } else {
        0
    }
}


// ============================================================================
// GPU 网格级 XPBD 布料解算与 3D 方块 SDF 桥接
// ============================================================================

/// 获取动态布料网格缓冲区尺寸头（4 个 uint32 = 16 字节），返回粒子数（0 表示无布料网格）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_GetClothMeshHeader(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out_header: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };
    let mut model = model_arc.lock().unwrap();
    let Some(mesh) = model.cloth_mesh_data() else {
        return 0;
    };
    let header = mesh.header();
    let byte_size = std::mem::size_of::<crate::physics::ClothMeshHeader>();
    if !out_header.is_null() {
        let Ok(dst) = env.get_direct_buffer_address(&out_header) else {
            return 0;
        };
        let capacity = env.get_direct_buffer_capacity(&out_header).unwrap_or(0);
        if byte_size > capacity {
            return 0;
        }
        unsafe {
            ptr::copy_nonoverlapping(&header as *const _ as *const u8, dst, byte_size);
        }
    }
    header.particle_count as jint
}

/// 按类型复制静态布料网格拓扑缓冲区（0..=9），返回写入字节数
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyClothMeshBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer_kind: jint,
    out_buf: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };
    let mut model = model_arc.lock().unwrap();
    let Some(mesh) = model.cloth_mesh_data() else {
        return 0;
    };
    let (src_ptr, byte_size): (*const u8, usize) = match buffer_kind {
        0 => (
            mesh.particle_rep_vertex.as_ptr() as *const u8,
            mesh.particle_rep_vertex.len() * std::mem::size_of::<u32>(),
        ),
        1 => (
            mesh.particle_params.as_ptr() as *const u8,
            mesh.particle_params.len() * std::mem::size_of::<f32>(),
        ),
        2 => (
            mesh.parent_links.as_ptr() as *const u8,
            mesh.parent_links.len() * std::mem::size_of::<u32>(),
        ),
        3 => (
            mesh.constraint_offsets.as_ptr() as *const u8,
            mesh.constraint_offsets.len() * std::mem::size_of::<u32>(),
        ),
        4 => (
            mesh.constraint_entries.as_ptr() as *const u8,
            mesh.constraint_entries.len() * std::mem::size_of::<u32>(),
        ),
        5 => (
            mesh.cloth_vert_info.as_ptr() as *const u8,
            mesh.cloth_vert_info.len() * std::mem::size_of::<u32>(),
        ),
        6 => (
            mesh.vert_tri_offsets.as_ptr() as *const u8,
            mesh.vert_tri_offsets.len() * std::mem::size_of::<u32>(),
        ),
        7 => (
            mesh.vert_tri_particles.as_ptr() as *const u8,
            mesh.vert_tri_particles.len() * std::mem::size_of::<u32>(),
        ),
        8 => (
            mesh.particle_rep_cloth_slot.as_ptr() as *const u8,
            mesh.particle_rep_cloth_slot.len() * std::mem::size_of::<u32>(),
        ),
        9 => (
            mesh.upper_vertex.as_ptr() as *const u8,
            mesh.upper_vertex.len() * std::mem::size_of::<u32>(),
        ),
        _ => return 0,
    };
    if byte_size == 0 {
        return 0;
    }
    let Ok(dst) = env.get_direct_buffer_address(&out_buf) else {
        return 0;
    };
    let capacity = env.get_direct_buffer_capacity(&out_buf).unwrap_or(0);
    if byte_size > capacity {
        return 0;
    }
    unsafe {
        ptr::copy_nonoverlapping(src_ptr, dst, byte_size);
    }
    byte_size as jint
}

/// 复制当前帧布料-地形坐标变换与 SDF 修订号（ClothTerrainFrameUniforms）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyClothTerrainFrameUniforms(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out_uniforms: JByteBuffer,
    consume_reset: jboolean,
) -> jboolean {
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };
    let mut model = model_arc.lock().unwrap();
    let Some(uniforms) = model.build_cloth_terrain_frame_uniforms(consume_reset != 0) else {
        return 0;
    };
    let byte_size = crate::physics::CLOTH_FRAME_UNIFORM_BYTES;
    let Ok(dst) = env.get_direct_buffer_address(&out_uniforms) else {
        return 0;
    };
    let capacity = env.get_direct_buffer_capacity(&out_uniforms).unwrap_or(0);
    if byte_size > capacity {
        return 0;
    }
    unsafe {
        ptr::copy_nonoverlapping(&uniforms as *const _ as *const u8, dst, byte_size);
    }
    1
}

/// 复制 64^3 局部 3D 方块 SDF 数据（float32，单位：米），返回边长 64（无实体返回 0）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyClothTerrainSdf(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out_sdf: JByteBuffer,
) -> jint {
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };
    let model = model_arc.lock().unwrap();
    let Some(data) = model.cloth_terrain_sdf_data() else {
        return 0;
    };
    let byte_size = data.len() * std::mem::size_of::<f32>();
    let Ok(dst) = env.get_direct_buffer_address(&out_sdf) else {
        return 0;
    };
    let capacity = env.get_direct_buffer_capacity(&out_sdf).unwrap_or(0);
    if byte_size > capacity {
        return 0;
    }
    unsafe {
        ptr::copy_nonoverlapping(data.as_ptr() as *const u8, dst, byte_size);
    }
    crate::physics::SDF_DIM as jint
}

/// 复制 3D 合并后的精确方块盒缓冲（供 GPU 解析式 90° 棱角 SDF 使用），返回写入的盒数
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyClothTerrainSdfBoxes(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    out_boxes: JByteBuffer,
    max_boxes: jint,
) -> jint {
    if max_boxes <= 0 {
        return 0;
    }
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };
    let model = model_arc.lock().unwrap();
    let floats = model.cloth_terrain_sdf_boxes();
    let stride = crate::physics::FLOATS_PER_GPU_SDF_BOX;
    let count = (floats.len() / stride).min(max_boxes as usize);
    if count == 0 {
        return 0;
    }
    let byte_size = count * stride * std::mem::size_of::<f32>();
    let Ok(dst) = env.get_direct_buffer_address(&out_boxes) else {
        return 0;
    };
    let capacity = env.get_direct_buffer_capacity(&out_boxes).unwrap_or(0);
    if byte_size > capacity {
        return 0;
    }
    unsafe {
        ptr::copy_nonoverlapping(floats.as_ptr() as *const u8, dst, byte_size);
    }
    count as jint
}

/// 仅复制身体代理胶囊数据（不含旧版地形 AABB，供网格布料模式使用）
#[no_mangle]
pub extern "system" fn Java_com_shiroha_mmdskin_NativeFunc_CopyGpuBodyCollidersToBuffer(
    env: JNIEnv,
    _class: JClass,
    model: jlong,
    buffer: JByteBuffer,
    max_colliders: jint,
) -> jint {
    if max_colliders <= 0 {
        return 0;
    }
    let models = MODELS.read().unwrap();
    let Some(model_arc) = models.get(&model) else {
        return 0;
    };
    let mut model = model_arc.lock().unwrap();
    let floats = model.pack_body_colliders_only();
    let stride = crate::physics::FLOATS_PER_COLLIDER;
    let count = (floats.len() / stride).min(max_colliders as usize);
    if count == 0 {
        return 0;
    }
    let byte_size = count * stride * std::mem::size_of::<f32>();
    let Ok(dst) = env.get_direct_buffer_address(&buffer) else {
        return 0;
    };
    let capacity = env.get_direct_buffer_capacity(&buffer).unwrap_or(0);
    if byte_size > capacity {
        return 0;
    }
    unsafe {
        ptr::copy_nonoverlapping(floats.as_ptr() as *const u8, dst, byte_size);
    }
    count as jint
}

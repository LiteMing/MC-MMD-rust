//! PMX 模型加载器

use std::fs::File;
use std::io::BufReader;
use std::path::Path;

use glam::{Vec2, Vec3, Vec4};
use mmd::pmx::types::DefaultConfig;
use mmd::pmx::weight_deform::WeightDeform;
use mmd::reader::{DisplayFrameReader, JointReader, RigidBodyReader};
use mmd::{
    BoneReader, HeaderReader, MaterialReader, MorphReader, SurfaceReader, TextureReader,
    VertexReader,
};

use crate::skeleton::Bone;
use crate::{MmdError, Result};

use super::{MmdMaterial, MmdModel, RuntimeVertex, SubMesh, VertexWeight};

/// 从 PMX 文件加载模型
pub fn load_pmx<P: AsRef<Path>>(path: P) -> Result<MmdModel> {
    let file = File::open(path.as_ref()).map_err(|e| MmdError::Io(e))?;
    bounded("model bytes", file.metadata()?.len() as i64, 64 * 1024 * 1024)?;
    let mut reader = BufReader::new(file);

    // 获取模型所在目录（用于组合纹理路径）
    let model_dir = path
        .as_ref()
        .parent()
        .map(|p| p.to_path_buf())
        .unwrap_or_default();

    // 读取头部
    let header_reader = HeaderReader::new(&mut reader)
        .map_err(|e| MmdError::PmxParse(format!("Header error: {:?}", e)))?;

    let model_name = header_reader.model_local_name.clone();

    // 读取顶点
    if header_reader.settings.additional_vec4_count > 4 {
        return Err(MmdError::PmxParse("Invalid PMX additional UV count".into()));
    }
    let mut vertex_reader = VertexReader::new(header_reader)
        .map_err(|e| MmdError::PmxParse(format!("Vertex reader error: {:?}", e)))?;
    bounded("vertices", i64::from(vertex_reader.count), 600000)?;

    let mut vertices = Vec::new();
    let mut weights = Vec::new();
    let mut sphere_uvs = Vec::new();

    while let Some(v) = vertex_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("Vertex error: {:?}", e)))?
    {
        // MMD使用左手坐标系，翻转Z轴转换为右手坐标系
        // UV坐标：与C++一致 glm::vec2 uv = glm::vec2(v.m_uv.x, 1.0f - v.m_uv.y)
        if !v.position.iter().chain(v.normal.iter()).chain(v.uv.iter()).all(|f| f.is_finite())
            || v.position.iter().any(|f| f.abs() > 10_000.0) {
            return Err(MmdError::PmxParse("Invalid PMX vertex".into()));
        }
        vertices.push(RuntimeVertex {
            position: Vec3::new(v.position[0], v.position[1], -v.position[2]),
            normal: Vec3::new(v.normal[0], v.normal[1], -v.normal[2]),
            uv: Vec2::new(v.uv[0], 1.0 - v.uv[1]),
        });

        weights.push(convert_weight_deform(v.weight_deform));
        if let Some(uv) = v.additional.first() {
            sphere_uvs.extend([uv[0], 1.0 - uv[1]]);
        }
    }

    // 读取面
    let mut surface_reader = SurfaceReader::new(vertex_reader)
        .map_err(|e| MmdError::PmxParse(format!("Surface reader error: {:?}", e)))?;
    bounded("indices", i64::from(surface_reader.count), 3600000)?;

    let mut indices: Vec<u32> = Vec::new();
    while let Some(triangle) = surface_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("Surface error: {:?}", e)))?
    {
        // 与C++一致：face.m_vertices[3 - i - 1] 即 [2,1,0] 顺序
        // 翻转Z轴后需要反转三角形顺序以保持正确的面朝向
        if triangle.iter().any(|index| *index as usize >= vertices.len()) {
            return Err(MmdError::PmxParse("PMX triangle index out of bounds".into()));
        }
        indices.push(triangle[2] as u32);
        indices.push(triangle[1] as u32);
        indices.push(triangle[0] as u32);
    }

    // 读取纹理（与C++版本一致，组合为完整路径）
    let mut texture_reader = TextureReader::new(surface_reader)
        .map_err(|e| MmdError::PmxParse(format!("Texture reader error: {:?}", e)))?;
    bounded("textures", i64::from(texture_reader.count), 1024)?;

    let mut texture_paths = Vec::new();
    while let Some(tex_path) = texture_reader
        .next()
        .map_err(|e| MmdError::PmxParse(format!("Texture error: {:?}", e)))?
    {
        // 将相对路径与模型目录组合，并规范化路径分隔符
        let texture_name = tex_path.replace('\\', "/");
        let relative = Path::new(&texture_name);
        let portable = !texture_name.starts_with('/') && !texture_name.contains(':')
            && relative.components().all(|part| matches!(part, std::path::Component::Normal(_) | std::path::Component::CurDir));
        let mut full_path = model_dir.join(relative);
        if portable && !full_path.exists() {
            if let Some(actual) = resolve_texture_spelling(&model_dir, relative) {
                full_path = actual;
            }
        }
        if !portable || full_path.canonicalize().ok().zip(model_dir.canonicalize().ok())
            .is_some_and(|(path, root)| !path.starts_with(root))
        {
            full_path.clear();
        }
        let normalized = normalize_path(&full_path);
        texture_paths.push(normalized);
    }

    // 读取材质
    let mut material_reader = MaterialReader::new(texture_reader)
        .map_err(|e| MmdError::PmxParse(format!("Material reader error: {:?}", e)))?;
    bounded("materials", i64::from(material_reader.count), 4096)?;

    let mut materials = Vec::new();
    let mut submeshes = Vec::new();
    let mut index_offset = 0u32;

    while let Some(mat) = material_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("Material error: {:?}", e)))?
    {
        let surface_count = mat.surface_count as u32;
        if surface_count % 3 != 0 || u64::from(index_offset) + u64::from(surface_count) > indices.len() as u64 {
            return Err(MmdError::PmxParse("Invalid PMX material index range".into()));
        }

        submeshes.push(SubMesh {
            begin_index: index_offset,
            index_count: surface_count,
            material_id: materials.len() as i32,
        });

        materials.push(MmdMaterial {
            name: mat.local_name.clone(),
            diffuse: vec4_from_arr(mat.diffuse_color),
            specular: vec3_from_arr(mat.specular_color),
            specular_strength: mat.specular_strength,
            ambient: vec3_from_arr(mat.ambient_color),
            edge_color: vec4_from_arr(mat.edge_color),
            edge_scale: mat.edge_scale,
            texture_index: mat.texture_index,
            environment_index: mat.environment_index,
            environment_mode: mat.environment_blend_mode as u8,
            toon_index: match mat.toon {
                mmd::pmx::material::Toon::Texture(idx) => idx,
                mmd::pmx::material::Toon::Internal(_) => -1,
            },
            shared_toon: match mat.toon {
                mmd::pmx::material::Toon::Internal(idx @ 0..=9) => Some(idx),
                _ => None,
            },
            draw_flags: mat.draw_flags.bits(),
        });

        index_offset += surface_count;
    }

    // 读取骨骼
    let mut bone_reader = BoneReader::new(material_reader)
        .map_err(|e| MmdError::PmxParse(format!("Bone reader error: {:?}", e)))?;
    bounded("bones", i64::from(bone_reader.count), 4096)?;

    let mut bone_manager = crate::skeleton::BoneManager::new();

    while let Some(bone) = bone_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("Bone error: {:?}", e)))?
    {
        if !bone.position.iter().all(|f| f.is_finite() && f.abs() <= 10_000.0) {
            return Err(MmdError::PmxParse("Invalid PMX bone position".into()));
        }
        bone_manager.add_bone(Bone::from_pmx_bone(&bone));
    }

    for index in 0..bone_manager.bone_count() {
        let mut next = Some(index);
        for depth in 0..=256 {
            let Some(parent) = next else { break; };
            next = bone_manager.get_bone(parent).and_then(|bone| bone.parent_id());
            if depth == 256 {
                return Err(MmdError::PmxParse("Cyclic or excessively deep PMX bone hierarchy".into()));
            }
        }
    }
    // 读取变形
    let mut morph_reader = MorphReader::new(bone_reader)
        .map_err(|e| MmdError::PmxParse(format!("Morph reader error: {:?}", e)))?;
    bounded("morphs", i64::from(morph_reader.count), 2048)?;

    let mut morph_manager = crate::morph::MorphManager::new();

    while let Some(pmx_morph) = morph_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("Morph error: {:?}", e)))?
    {
        let morph = convert_pmx_morph(&pmx_morph);
        morph_manager.add_morph(morph);
    }

    log::info!("加载 {} 个 Morph", morph_manager.morph_count());

    // 读取显示帧（跳过）
    let mut display_frame_reader = DisplayFrameReader::new(morph_reader)
        .map_err(|e| MmdError::PmxParse(format!("DisplayFrame reader error: {:?}", e)))?;
    bounded("display frames", i64::from(display_frame_reader.count), 2048)?;
    while display_frame_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("DisplayFrame error: {:?}", e)))?
        .is_some()
    {}

    // 读取刚体
    let mut rigid_body_reader = RigidBodyReader::new(display_frame_reader)
        .map_err(|e| MmdError::PmxParse(format!("RigidBody reader error: {:?}", e)))?;
    bounded("rigid bodies", i64::from(rigid_body_reader.count), 2048)?;
    let mut rigid_bodies = Vec::new();
    while let Some(rb) = rigid_body_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("RigidBody error: {:?}", e)))?
    {
        if !rb.position.iter().chain(&rb.rotation).chain(&rb.size).all(|f| f.is_finite() && f.abs() <= 10_000.0)
            || ![rb.mass, rb.friction, rb.repulsion, rb.move_attenuation, rb.rotation_attenuation]
                .iter().all(|f| f.is_finite())
        {
            return Err(MmdError::PmxParse("Invalid PMX rigid body".into()));
        }
        rigid_bodies.push(rb);
    }

    // 读取关节
    let mut joint_reader = JointReader::new(rigid_body_reader)
        .map_err(|e| MmdError::PmxParse(format!("Joint reader error: {:?}", e)))?;
    bounded("joints", i64::from(joint_reader.count), 4096)?;
    let mut joints = Vec::new();
    while let Some(j) = joint_reader
        .next::<DefaultConfig>()
        .map_err(|e| MmdError::PmxParse(format!("Joint error: {:?}", e)))?
    {
        joints.push(j);
    }

    attach_unparented_chest_bones(&mut bone_manager, &rigid_bodies, &joints);
    bone_manager.build_hierarchy();

    // 初始化更新缓冲区
    let update_positions: Vec<Vec3> = vertices.iter().map(|v| v.position).collect();
    let update_normals: Vec<Vec3> = vertices.iter().map(|v| v.normal).collect();
    let update_uvs: Vec<Vec2> = vertices.iter().map(|v| v.uv).collect();

    let mut model = MmdModel::new();
    let physics_file = path.as_ref().with_extension("physics.json");
    match File::open(&physics_file) {
        Ok(file) => match serde_json::from_reader(BufReader::new(file)) {
            Ok(pairs) => model.physics_contact_exclusions = pairs,
            Err(error) => log::warn!("Invalid collision exclusions {}: {error}", physics_file.display()),
        },
        Err(error) if error.kind() != std::io::ErrorKind::NotFound => {
            log::warn!("Could not read collision exclusions {}: {error}", physics_file.display());
        }
        Err(_) => {}
    }
    model.name = model_name;
    model.vertices = vertices;
    model.indices = indices;
    model.weights = weights;
    model.materials = materials;
    model.submeshes = submeshes;
    model.texture_paths = texture_paths;
    model.rigid_bodies = rigid_bodies;
    model.joints = joints;
    model.update_positions = update_positions;
    model.update_normals = update_normals;
    model.update_uvs = update_uvs;
    if model.materials.iter().any(|material| material.environment_mode == 3) {
        model.sphere_uvs = sphere_uvs;
    }
    model.bone_manager = bone_manager;
    model.morph_manager = morph_manager;
    model.rebuild_arrangement_rig();

    // 初始化 Morph 系统缓冲区（材质 Morph 结果 + UV Morph 偏移）
    model
        .morph_manager
        .set_material_count(model.materials.len());
    model.morph_manager.set_vertex_count(model.vertices.len());

    // 初始化材质可见性（默认全部可见）
    model.init_material_visibility();

    // 初始化后立即计算一次蒙皮，确保顶点位置正确
    model.update();

    Ok(model)
}

fn attach_unparented_chest_bones(
    bones: &mut crate::skeleton::BoneManager,
    bodies: &[mmd::pmx::rigid_body::RigidBody],
    joints: &[mmd::pmx::joint::Joint],
) {
    use crate::physics::breast_physics::is_breast_rigid_body_name;
    use mmd::pmx::joint::JointType;
    use mmd::pmx::rigid_body::RigidBodyMode;

    for (index, body) in bodies.iter().enumerate() {
        if body.mode == RigidBodyMode::Static || !is_breast_rigid_body_name(&body.local_name) {
            continue;
        }
        let child = body.bone_index as usize;
        let Some(child_bone) = bones.get_bone(child) else {
            continue;
        };
        if !child_bone.is_root() || child_bone.append_config.is_some()
            || !is_breast_rigid_body_name(&child_bone.name)
        {
            continue;
        }

        let mut anchors = joints.iter().filter_map(|joint| {
            if joint.type_ != JointType::Spring6DOF {
                return None;
            }
            let other = if joint.rigid_body_a_index == index as i32 {
                joint.rigid_body_b_index
            } else if joint.rigid_body_b_index == index as i32 {
                joint.rigid_body_a_index
            } else {
                return None;
            };
            let anchor = bodies.get(other as usize)?;
            let parent = bones.get_bone(anchor.bone_index as usize)?;
            (anchor.mode == RigidBodyMode::Static
                && !parent.is_root()
                && !parent.deform_after_physics()
                && is_breast_rigid_body_name(&parent.name)
                && parent.initial_position.distance_squared(child_bone.initial_position) < 0.25)
                .then_some(anchor.bone_index)
        });
        let Some(parent) = anchors.next() else {
            continue;
        };
        if anchors.any(|other| other != parent) {
            continue;
        }
        let mut ancestor = Some(parent as usize);
        let mut valid = true;
        for _ in 0..256 {
            let Some(index) = ancestor else {
                break;
            };
            if index == child {
                valid = false;
                break;
            }
            ancestor = bones.get_bone(index).and_then(|bone| bone.parent_id());
        }
        if !valid || ancestor.is_some() {
            continue;
        }

        // The dynamic bone still receives Bullet's result. Its animation pose
        // supplies the reset position and the reference for the writeback limits.
        let parent_level = bones.get_bone(parent as usize).unwrap().transform_level;
        let bone = bones.get_bone_mut(child).unwrap();
        bone.parent_index = parent;
        bone.transform_level = bone.transform_level.max(parent_level);
        log::debug!("Attached unparented PMX bone '{}' to its joint anchor", bone.name);
    }
}

fn resolve_texture_spelling(root: &Path, relative: &Path) -> Option<std::path::PathBuf> {
    let mut current = root.to_path_buf();
    for component in relative.components() {
        let std::path::Component::Normal(name) = component else { continue; };
        let exact = current.join(name);
        if exact.exists() {
            current = exact;
            continue;
        }

        let wanted = name.to_string_lossy().to_lowercase();
        let normalized_wanted = normalize_texture_dash(&wanted);
        let mut equivalent = None;
        let mut ambiguous = false;
        for entry in std::fs::read_dir(&current).ok()?.filter_map(std::result::Result::ok) {
            let candidate = entry.file_name().to_string_lossy().to_lowercase();
            if candidate == wanted {
                equivalent = Some(entry.path());
                ambiguous = false;
                break;
            }
            if normalize_texture_dash(&candidate) == normalized_wanted {
                ambiguous |= equivalent.replace(entry.path()).is_some();
            }
        }
        if ambiguous {
            return None;
        }
        current = equivalent?;
    }
    Some(current)
}

fn normalize_texture_dash(name: &str) -> std::borrow::Cow<'_, str> {
    if name.contains(['－', '−']) {
        name.replace(['－', '−'], "-").into()
    } else {
        name.into()
    }
}

#[cfg(test)]
mod texture_spelling_tests {
    use super::*;

    #[test]
    fn resolves_pmx_texture_dash_variant_only_when_unambiguous() {
        let root = std::env::temp_dir().join(format!("mmdskin-texture-spelling-{}", std::process::id()));
        let textures = root.join("tex");
        std::fs::create_dir_all(&textures).unwrap();
        let wanted = Path::new("tex/髪１－２.png");
        let actual = textures.join("髪１−２.png");
        std::fs::write(&actual, []).unwrap();
        assert_eq!(resolve_texture_spelling(&root, wanted), Some(actual));
        std::fs::write(textures.join("髪１-２.png"), []).unwrap();
        assert_eq!(resolve_texture_spelling(&root, wanted), None);
        let exact = root.join(wanted);
        std::fs::write(&exact, []).unwrap();
        assert_eq!(resolve_texture_spelling(&root, wanted), Some(exact));
        std::fs::remove_dir_all(root).unwrap();
    }
}

fn bounded(section: &str, count: i64, maximum: i64) -> Result<()> {
    if count < 0 || count > maximum {
        return Err(MmdError::PmxParse(format!("PMX {section} exceeds limit: {count}")));
    }
    Ok(())
}

#[allow(dead_code)]
fn vec2_from_arr(v: [f32; 2]) -> Vec2 {
    Vec2::new(v[0], v[1])
}

fn vec3_from_arr(v: [f32; 3]) -> Vec3 {
    Vec3::new(v[0], v[1], v[2])
}

fn vec4_from_arr(v: [f32; 4]) -> Vec4 {
    Vec4::new(v[0], v[1], v[2], v[3])
}

/// 规范化路径（统一使用正斜杠，与C++版本PathUtil::Normalize一致）
fn normalize_path(path: &Path) -> String {
    path.to_string_lossy().replace('\\', "/")
}

/// 转换 PMX Morph 到内部格式
fn convert_pmx_morph(pmx_morph: &mmd::pmx::morph::Morph<DefaultConfig>) -> crate::morph::Morph {
    use crate::morph::{
        BoneMorphOffset, GroupMorphOffset, MaterialMorphOffset, Morph, MorphType, UvMorphOffset,
        VertexMorphOffset,
    };
    use mmd::pmx::morph::Offsets;

    let morph = match &pmx_morph.offsets {
        Offsets::Vertex(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::Vertex);
            m.vertex_offsets = offsets
                .iter()
                .map(|o| VertexMorphOffset {
                    vertex_index: o.vertex as u32,
                    offset: Vec3::new(o.offset[0], o.offset[1], -o.offset[2]),
                })
                .collect();
            m
        }
        Offsets::Bone(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::Bone);
            m.bone_offsets = offsets
                .iter()
                .map(|o| BoneMorphOffset {
                    bone_index: o.bone as u32,
                    translation: Vec3::new(o.translation[0], o.translation[1], -o.translation[2]),
                    rotation: Vec4::new(
                        o.rotation[0],
                        o.rotation[1],
                        -o.rotation[2],
                        -o.rotation[3],
                    ),
                })
                .collect();
            m
        }
        Offsets::Group(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::Group);
            m.group_offsets = offsets
                .iter()
                .map(|o| GroupMorphOffset {
                    morph_index: o.morph as u32,
                    influence: o.influence,
                })
                .collect();
            m
        }
        Offsets::Material(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::Material);
            m.material_offsets = offsets
                .iter()
                .map(|o| MaterialMorphOffset {
                    material_index: o.material,
                    operation: o.method as u8,
                    diffuse: vec4_from_arr(o.diffuse_color),
                    specular: vec3_from_arr(o.specular_color),
                    specular_strength: o.specular_strength,
                    ambient: vec3_from_arr(o.ambient_color),
                    edge_color: vec4_from_arr(o.edge_color),
                    edge_size: o.edge_scale,
                    texture_tint: vec4_from_arr(o.texture_tint),
                    environment_tint: vec4_from_arr(o.environment_tint),
                    toon_tint: vec4_from_arr(o.toon_tint),
                })
                .collect();
            m
        }
        Offsets::UV(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::Uv);
            m.uv_offsets = offsets
                .iter()
                .map(|o| UvMorphOffset {
                    vertex_index: o.vertex as u32,
                    offset: vec4_from_arr(o.offset),
                })
                .collect();
            m
        }
        Offsets::AdditionalUV1(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::AdditionalUv1);
            m.uv_offsets = offsets
                .iter()
                .map(|o| UvMorphOffset {
                    vertex_index: o.vertex as u32,
                    offset: vec4_from_arr(o.offset),
                })
                .collect();
            m
        }
        Offsets::AdditionalUV2(_) => {
            Morph::new(pmx_morph.local_name.clone(), MorphType::AdditionalUv2)
        }
        Offsets::AdditionalUV3(_) => {
            Morph::new(pmx_morph.local_name.clone(), MorphType::AdditionalUv3)
        }
        Offsets::AdditionalUV4(_) => {
            Morph::new(pmx_morph.local_name.clone(), MorphType::AdditionalUv4)
        }
        Offsets::Flip(offsets) => {
            let mut m = Morph::new(pmx_morph.local_name.clone(), MorphType::Flip);
            m.group_offsets = offsets
                .iter()
                .map(|o| GroupMorphOffset {
                    morph_index: o.morph as u32,
                    influence: o.influence,
                })
                .collect();
            m
        }
        Offsets::Impulse(_) => Morph::new(pmx_morph.local_name.clone(), MorphType::Impulse),
    };

    morph
}

fn convert_weight_deform(wd: WeightDeform<DefaultConfig>) -> VertexWeight {
    match wd {
        WeightDeform::Bdef1(bdef1) => VertexWeight::Bdef1 {
            bone: bdef1.bone_index,
        },
        WeightDeform::Bdef2(bdef2) => VertexWeight::Bdef2 {
            bones: [bdef2.bone_1_index, bdef2.bone_2_index],
            weight: bdef2.bone_1_weight,
        },
        WeightDeform::Bdef4(bdef4) => VertexWeight::Bdef4 {
            bones: [
                bdef4.bone_1_index,
                bdef4.bone_2_index,
                bdef4.bone_3_index,
                bdef4.bone_4_index,
            ],
            weights: [
                bdef4.bone_1_weight,
                bdef4.bone_2_weight,
                bdef4.bone_3_weight,
                bdef4.bone_4_weight,
            ],
        },
        WeightDeform::Sdef(sdef) => VertexWeight::Sdef {
            bones: [sdef.bone_1_index, sdef.bone_2_index],
            weight: sdef.bone_1_weight,
            c: vec3_from_arr(sdef.c) * Vec3::new(1.0, 1.0, -1.0),
            r0: vec3_from_arr(sdef.r0) * Vec3::new(1.0, 1.0, -1.0),
            r1: vec3_from_arr(sdef.r1) * Vec3::new(1.0, 1.0, -1.0),
        },
        WeightDeform::Qdef(qdef) => VertexWeight::Qdef {
            bones: [
                qdef.bone_1_index,
                qdef.bone_2_index,
                qdef.bone_3_index,
                qdef.bone_4_index,
            ],
            weights: [
                qdef.bone_1_weight,
                qdef.bone_2_weight,
                qdef.bone_3_weight,
                qdef.bone_4_weight,
            ],
        },
    }
}

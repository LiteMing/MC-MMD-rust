//! 纹理加载

use image::{DynamicImage, GenericImageView};
use std::path::Path;

use super::Texture;
use crate::{MmdError, Result};

/// 从文件加载纹理
pub fn load_texture<P: AsRef<Path>>(path: P) -> Result<Texture> {
    let path = path.as_ref();
    if let Some(index) = path.to_str().and_then(|s| s.strip_prefix("mmdskin:toon/"))
        .and_then(|s| s.parse::<usize>().ok())
    {
        if let Some(ramp) = shared_toon(index) {
            return Ok(ramp);
        }
    }
    Ok(texture_from_image(decode_texture(path)?))
}

pub fn encode_relay_texture(path: &Path, limit: u32) -> Result<Vec<u8>> {
    let image = decode_texture(path)?;
    let image = if image.width().max(image.height()) > limit {
        image.resize(limit, limit, image::imageops::FilterType::Triangle)
    } else {
        image
    };
    let mut output = std::io::Cursor::new(Vec::new());
    image.write_to(&mut output, image::ImageFormat::Png)
        .map_err(|err| MmdError::Texture(format!("Could not encode relay texture: {err}")))?;
    Ok(output.into_inner())
}

fn decode_texture(path: &Path) -> Result<DynamicImage> {
    let file = std::fs::File::open(path)?;
    if file.metadata()?.len() > 64 * 1024 * 1024 {
        return Err(MmdError::Texture("Encoded texture exceeds byte budget".into()));
    }
    let mut reader = image::ImageReader::new(std::io::BufReader::new(file)).with_guessed_format()?;
    if reader.format().is_none() {
        if let Some(format) = path.extension().and_then(image::ImageFormat::from_extension) {
            reader.set_format(format);
        }
    }
    reader.limits(texture_limits());
    reader.decode().map_err(|e| MmdError::Texture(format!("Failed to load texture: {e}")))
}

fn texture_limits() -> image::Limits {
    let mut limits = image::Limits::default();
    limits.max_image_width = Some(8192);
    limits.max_image_height = Some(8192);
    limits.max_alloc = Some(128 * 1024 * 1024);
    limits
}

/// Original shared Toon ramps. Rows are stored in OpenGL order, dark to light.
fn shared_toon(index: usize) -> Option<Texture> {
    const PALETTES: [([u8; 3], [u8; 3], f32); 10] = [
        ([168, 168, 175], [225, 225, 231], 0.48),
        ([155, 161, 184], [213, 223, 242], 0.49),
        ([180, 154, 159], [238, 217, 218], 0.50),
        ([139, 148, 164], [208, 218, 228], 0.49),
        ([175, 159, 140], [232, 223, 207], 0.47),
        ([150, 143, 167], [215, 204, 231], 0.50),
        ([146, 166, 160], [209, 231, 221], 0.51),
        ([157, 157, 157], [219, 219, 219], 0.52),
        ([122, 127, 144], [189, 196, 214], 0.53),
        ([193, 193, 200], [237, 237, 242], 0.45),
    ];
    let &(shadow, midtone, edge) = PALETTES.get(index)?;
    let mut pixels = Vec::with_capacity(256 * 3);
    for row in 0..256 {
        let light = row as f32 / 255.0;
        let penumbra = ((light - (edge - 0.025)) / 0.05).clamp(0.0, 1.0);
        let lit = ((light - (edge + 0.045)) / 0.05).clamp(0.0, 1.0);
        for (shadow, midtone) in shadow.into_iter().zip(midtone) {
            let value = f32::from(shadow) + f32::from(midtone - shadow) * penumbra
                + f32::from(255 - midtone) * lit;
            pixels.push(value.round() as u8);
        }
    }
    Some(Texture::new(1, 256, pixels, false))
}

fn texture_from_image(img: DynamicImage) -> Texture {
    let (width, height) = img.dimensions();
    let has_alpha = has_alpha_channel(&img);

    // 与C++一致：垂直翻转图像，然后根据是否有alpha通道选择格式
    let data = if has_alpha {
        // RGBA格式（4字节/像素）
        let rgba = img.to_rgba8();
        let flipped = image::imageops::flip_vertical(&rgba);
        flipped.into_raw()
    } else {
        // RGB格式（3字节/像素）- 与C++的STBI_rgb一致
        let rgb = img.to_rgb8();
        let flipped = image::imageops::flip_vertical(&rgb);
        flipped.into_raw()
    };

    Texture::new(width, height, data, has_alpha)
}

/// 检查图片是否有透明通道
/// 与C++一致：comp == 4 时返回true
fn has_alpha_channel(img: &DynamicImage) -> bool {
    match img {
        DynamicImage::ImageRgba8(_)
        | DynamicImage::ImageRgba16(_)
        | DynamicImage::ImageRgba32F(_)
        | DynamicImage::ImageLumaA8(_)
        | DynamicImage::ImageLumaA16(_) => true,
        _ => false,
    }
}

/// 从内存加载纹理
#[allow(dead_code)]
pub fn load_texture_from_memory(data: &[u8]) -> Result<Texture> {
    let mut reader = image::ImageReader::new(std::io::Cursor::new(data)).with_guessed_format()?;
    reader.limits(texture_limits());
    let img = reader.decode()
        .map_err(|e| MmdError::Texture(format!("Failed to load texture from memory: {}", e)))?;

    Ok(texture_from_image(img))
}

#[cfg(test)]
mod tests {
    use super::{load_texture, load_texture_from_memory};
    use std::fs;
    use std::path::PathBuf;
    use std::time::{SystemTime, UNIX_EPOCH};

    #[test]
    fn loads_all_pmx_shared_toon_indices_without_files() {
        for index in 0..10 {
            let ramp = load_texture(format!("mmdskin:toon/{index}")).expect("shared PMX Toon ramp");
            assert_eq!((ramp.width, ramp.height, ramp.has_alpha), (1, 256, false));
            assert_eq!(&ramp.data[765..], &[255, 255, 255]);
            assert!(ramp.data[..3].iter().all(|&value| value < 255));
        }
    }
    #[test]
    fn load_texture_should_decode_dxt1_dds_file() {
        let bytes = dds_texture("DXT1", 8, &[0x00, 0xF8, 0x00, 0x00, 0, 0, 0, 0]);
        let path = write_temp_dds(&bytes);

        let texture = load_texture(&path).expect("DXT1 DDS should load");
        let _ = fs::remove_file(&path);

        assert_eq!(texture.width, 4);
        assert_eq!(texture.height, 4);
        assert!(!texture.has_alpha);
        assert_eq!(texture.byte_count(), 4 * 4 * 3);
        assert!(texture.data.chunks_exact(3).all(|px| px == [255, 0, 0]));
    }

    #[test]
    fn load_texture_from_memory_should_decode_dxt5_dds() {
        let bytes = dds_texture(
            "DXT5",
            16,
            &[255, 0, 0, 0, 0, 0, 0, 0, 0x00, 0xF8, 0x00, 0x00, 0, 0, 0, 0],
        );

        let texture = load_texture_from_memory(&bytes).expect("DXT5 DDS should load");

        assert_eq!(texture.width, 4);
        assert_eq!(texture.height, 4);
        assert!(texture.has_alpha);
        assert_eq!(texture.byte_count(), 4 * 4 * 4);
        assert!(texture
            .data
            .chunks_exact(4)
            .all(|px| px == [255, 0, 0, 255]));
    }

    fn dds_texture(fourcc: &str, linear_size: u32, block: &[u8]) -> Vec<u8> {
        let mut bytes = Vec::with_capacity(128 + block.len());
        bytes.extend_from_slice(b"DDS ");
        push_u32(&mut bytes, 124);
        push_u32(&mut bytes, 0x1007);
        push_u32(&mut bytes, 4);
        push_u32(&mut bytes, 4);
        push_u32(&mut bytes, linear_size);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        for _ in 0..11 {
            push_u32(&mut bytes, 0);
        }
        push_u32(&mut bytes, 32);
        push_u32(&mut bytes, 0x4);
        bytes.extend_from_slice(fourcc.as_bytes());
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0x1000);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        push_u32(&mut bytes, 0);
        bytes.extend_from_slice(block);
        bytes
    }

    fn push_u32(bytes: &mut Vec<u8>, value: u32) {
        bytes.extend_from_slice(&value.to_le_bytes());
    }

    fn write_temp_dds(bytes: &[u8]) -> PathBuf {
        let mut path = std::env::temp_dir();
        let nanos = SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .unwrap()
            .as_nanos();
        path.push(format!(
            "mmd_engine_dds_test_{}_{}.dds",
            std::process::id(),
            nanos
        ));
        fs::write(&path, bytes).unwrap();
        path
    }
}

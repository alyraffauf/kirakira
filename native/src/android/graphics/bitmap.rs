//! Decode media and render reusable layers on worker threads.
use super::*;
use crate::ui::{Image, Size};
use crate::{
    artwork::{self, blur, image, material},
    library::{embedded, entry::Component},
};
use jni::{
    JValue::Int,
    objects::{JIntArray, Reference},
};
use std::path::Path;

pub fn configure(
    env: &mut Env,
    decoder: &JObject,
    w: i32,
    h: i32,
    limit: i32,
    crop_height: i32,
) -> Result<()> {
    let [width, height, left, top, right, bottom] = if crop_height > 0 {
        image::cover(w, h, limit, crop_height, 0.5)
    } else {
        let [width, height] = image::bounded(w, h, (limit as f32 / w.max(h) as f32).min(1.));
        [width, height, 0, 0, width, height]
    };
    if w != width || h != height {
        call!(
            env,
            decoder,
            "setTargetSize",
            "(II)V",
            Int(width),
            Int(height)
        )?;
    }
    if (left, top, right, bottom) != (0, 0, width, height) {
        let crop = new!(
            env,
            "android/graphics/Rect",
            "(IIII)V",
            Int(left),
            Int(top),
            Int(right),
            Int(bottom)
        )?;
        call!(
            env,
            decoder,
            "setCrop",
            "(Landroid/graphics/Rect;)V",
            obj(&crop)
        )?;
    }
    call!(env, decoder, "setAllocator", "(I)V", Int(1))?;
    Ok(())
}
pub fn decode<'a>(env: &mut Env<'a>, path: &Path, max: i32) -> Result<Bitmap<'a>> {
    decode_file(env, path, max, 0)
}
pub fn decode_source<'a>(
    env: &mut Env<'a>,
    source: &JObject,
    header: &JObject,
) -> Result<JObject<'a>> {
    static_call!(
        env,
        "android/graphics/ImageDecoder",
        "decodeBitmap",
        "(Landroid/graphics/ImageDecoder$Source;Landroid/graphics/ImageDecoder$OnHeaderDecodedListener;)Landroid/graphics/Bitmap;",
        obj(source),
        obj(header)
    )?.l()
}
fn decode_file<'a>(env: &mut Env<'a>, path: &Path, width: i32, height: i32) -> Result<Bitmap<'a>> {
    let name = env.new_string(path.to_string_lossy())?;
    let file = new!(env, "java/io/File", "(Ljava/lang/String;)V", obj(&name))?;
    let source = static_call!(
        env,
        "android/graphics/ImageDecoder",
        "createSource",
        "(Ljava/io/File;)Landroid/graphics/ImageDecoder$Source;",
        obj(&file)
    )?
    .l()?;
    let header = new!(
        env,
        "town/aly/kirakira/Header",
        "(II)V",
        Int(width),
        Int(height)
    )?;
    let image = decode_source(env, &source, &header)?;
    env.cast_local::<Bitmap>(image)
}
fn bundled<'a>(env: &mut Env<'a>, ctx: &JObject, path: &str) -> Result<Bitmap<'a>> {
    let assets = call!(
        env,
        ctx,
        "getAssets",
        "()Landroid/content/res/AssetManager;"
    )?
    .l()?;
    let name = env.new_string(format!("{path}.webp"))?;
    let stream = call!(
        env,
        &assets,
        "open",
        "(Ljava/lang/String;)Ljava/io/InputStream;",
        obj(&name)
    )?
    .l()?;
    let image = static_call!(
        env,
        "android/graphics/BitmapFactory",
        "decodeStream",
        "(Ljava/io/InputStream;)Landroid/graphics/Bitmap;",
        obj(&stream)
    )?
    .l()?;
    call!(env, &stream, "close", "()V")?;
    env.cast_local::<Bitmap>(image)
}
pub fn empty<'a>(env: &mut Env<'a>, width: i32, height: i32) -> Result<Bitmap<'a>> {
    let config = constant!(
        env,
        "android/graphics/Bitmap$Config",
        "ARGB_8888",
        "Landroid/graphics/Bitmap$Config;"
    )?
    .l()?;
    let image = static_call!(
        env,
        "android/graphics/Bitmap",
        "createBitmap",
        "(IILandroid/graphics/Bitmap$Config;)Landroid/graphics/Bitmap;",
        Int(width),
        Int(height),
        obj(&config)
    )?
    .l()?;
    env.cast_local::<Bitmap>(image)
}
fn bitmap<'a>(env: &mut Env<'a>, pixels: &[i32], width: i32, height: i32) -> Result<Bitmap<'a>> {
    let image = empty(env, width, height)?;
    let data = JIntArray::new(env, pixels.len())?;
    data.set_region(env, 0, pixels)?;
    image.set_pixels(env, &data, 0, width, 0, 0, width, height)?;
    Ok(image)
}
fn pixels(env: &mut Env, image: &Bitmap) -> Result<Vec<i32>> {
    let (w, h) = (image.get_width(env)?, image.get_height(env)?);
    let mut v = vec![0; w as usize * h as usize];
    let raw = env.new_int_array(v.len())?;
    image.get_pixels(env, &raw, 0, w, 0, 0, w, h)?;
    raw.get_region(env, 0, &mut v)?;
    Ok(v)
}
fn icon<'a>(env: &mut Env<'a>, ctx: &JObject, app: &Component) -> Result<Bitmap<'a>> {
    let pm = call!(
        env,
        ctx,
        "getPackageManager",
        "()Landroid/content/pm/PackageManager;"
    )?
    .l()?;
    let component = super::component(env, app)?;
    let drawable = call!(
        env,
        &pm,
        "getActivityIcon",
        "(Landroid/content/ComponentName;)Landroid/graphics/drawable/Drawable;",
        obj(&component)
    )?
    .l()?;
    let width = 320;
    let image = empty(env, width, width)?;
    let canvas = Canvas::bitmap(env, &image)?;
    call!(
        env,
        &drawable,
        "setBounds",
        "(IIII)V",
        Int(0),
        Int(0),
        Int(width),
        Int(width)
    )?;
    call!(
        env,
        &drawable,
        "draw",
        "(Landroid/graphics/Canvas;)V",
        obj(&canvas)
    )?;
    Ok(image)
}
fn blur_image<'a>(env: &mut Env<'a>, source: Bitmap<'a>, transparent: bool) -> Result<Bitmap<'a>> {
    let w = source.get_width(env)?;
    let h = source.get_height(env)?;
    let mut data = pixels(env, &source)?;
    source.recycle(env)?;
    blur::backdrop(&mut data, w as usize, h as usize, transparent, 0.);
    bitmap(env, &data, w, h)
}
fn texture(env: &mut Env, image: Bitmap, focus: bool) -> Result<Option<Texture>> {
    if image.is_null() {
        return Ok(None);
    }
    let w = image.get_width(env)?;
    let h = image.get_height(env)?;
    let mut size = Size::new(w, h);
    if focus && w as f32 > h as f32 * 0.96 && w > 128 {
        let sample = static_call!(
            env,
            "android/graphics/Bitmap",
            "createScaledBitmap",
            "(Landroid/graphics/Bitmap;IIZ)Landroid/graphics/Bitmap;",
            obj(&image),
            Int(96),
            Int((h * 96 / w).max(1)),
            JValue::Bool(true)
        )?
        .l()?;
        let sample = env.cast_local::<Bitmap>(sample)?;
        let v = pixels(env, &sample)?;
        size.focus = artwork::focus_x(&v, 96, v.len() / 96, 0.64);
        sample.recycle(env)?;
    }
    let bytes = image.get_allocation_byte_count(env)? as usize;
    let bitmap = env.new_global_ref(image)?;
    Ok(Some(Texture {
        bitmap,
        size,
        bytes,
    }))
}
pub fn load(
    env: &mut Env,
    context: &JObject,
    cache: &Path,
    request: &Image,
) -> Result<Option<Texture>> {
    let mut focus = false;
    let image = match request {
        Image::Backdrop {
            width,
            height,
            theme,
            top,
        } => {
            use super::graphics::{Frame, Pens};
            use crate::ui::{Draw, Panel, THEMES};
            let panel = Panel::new(
                crate::ui::Metrics {
                    width: *width,
                    height: *height,
                    ..Default::default()
                },
                false,
            );
            let palette = THEMES.iter().find(|p| p.id == *theme).unwrap_or(&THEMES[0]);
            let image = empty(env, *width, *height)?;
            // Every theme paints an opaque gradient across the whole panel.
            image.set_has_alpha(env, false)?;
            let canvas = Canvas::bitmap(env, &image)?;
            let mut pens = Pens::new(env, context)?;
            let mut images = Cache::new(0);
            let mut frame = Frame {
                env,
                canvas: Some(&canvas),
                pens: &mut pens,
                images: &mut images,
                failed: false,
            };
            let mut draw = Draw::new(&mut frame, panel, palette, 0, false);
            draw.local(0., 0., panel.scale);
            draw.paint_backdrop(*top);
            draw.restore();
            image
        }
        Image::Glyph(name) => {
            bundled(env, context, &format!("glyphs/{name}"))?.extract_alpha(env)?
        }
        Image::Portrait(name) => bundled(env, context, &format!("systems/{name}"))?,
        Image::Surface {
            kind,
            tile,
            tint,
            dark,
        } => {
            let px = material::surface(320, *tile as i32, *tint as i32, *dark, *kind);
            bitmap(env, &px, 320, 320)?
        }
        Image::Icon(component) => icon(env, context, component)?,
        Image::Cover(path, max) => decode(env, path, i32::from(*max))?,
        Image::File(path, max) => {
            focus = *max >= 1024;
            decode(env, path, *max as i32)?
        }
        Image::EmbeddedCover(path, max) => {
            let Some(file) = embedded::cached(path, cache, false) else {
                return Ok(None);
            };
            decode(env, &file, i32::from(*max))?
        }
        Image::EmbeddedHero(path) => {
            let Some(file) = embedded::cached(path, cache, true) else {
                return Ok(None);
            };
            focus = true;
            decode(env, &file, 1536)?
        }
        Image::Blur(path) => {
            let source = decode_file(env, path, 224, 126)?;
            blur_image(env, source, false)?
        }
        Image::BlurIcon(app) => {
            let source = icon(env, context, app)?;
            blur_image(env, source, true)?
        }
        Image::Pdf(path, page, max) => pdf(env, path, *page, *max)?,
    };
    texture(env, image, focus)
}
fn pdf_open<'a>(env: &mut Env<'a>, path: &Path) -> Result<JObject<'a>> {
    let name = env.new_string(path.to_string_lossy())?;
    let file = new!(env, "java/io/File", "(Ljava/lang/String;)V", obj(&name))?;
    let fd = static_call!(
        env,
        "android/os/ParcelFileDescriptor",
        "open",
        "(Ljava/io/File;I)Landroid/os/ParcelFileDescriptor;",
        obj(&file),
        Int(0x10000000)
    )?
    .l()?;
    let renderer = new!(
        env,
        "android/graphics/pdf/PdfRenderer",
        "(Landroid/os/ParcelFileDescriptor;)V",
        obj(&fd)
    );
    if renderer.is_err() {
        clear(env);
        let _ = call!(env, &fd, "close", "()V");
    }
    renderer
}
pub fn page_count(env: &mut Env, path: &Path) -> Result<i32> {
    let renderer = pdf_open(env, path)?;
    let count = call!(env, &renderer, "getPageCount", "()I")?.i()?;
    call!(env, &renderer, "close", "()V")?;
    Ok(count)
}
fn pdf<'a>(env: &mut Env<'a>, path: &Path, page: usize, max: u16) -> Result<Bitmap<'a>> {
    let renderer = pdf_open(env, path)?;
    let result = (|| -> Result<_> {
        let sheet = call!(
            env,
            &renderer,
            "openPage",
            "(I)Landroid/graphics/pdf/PdfRenderer$Page;",
            Int(page as i32)
        )?
        .l()?;
        let decoded = (|| -> Result<_> {
            let w = call!(env, &sheet, "getWidth", "()I")?.i()?;
            let h = call!(env, &sheet, "getHeight", "()I")?.i()?;
            let (width, height) =
                crate::launcher::companion::manual::render_size(w, h, i32::from(max), 1.5);
            let output = empty(env, width, height)?;
            call!(env, &output, "eraseColor", "(I)V", Int(-1))?;
            let no = JObject::null();
            call!(
                env,
                &sheet,
                "render",
                "(Landroid/graphics/Bitmap;Landroid/graphics/Rect;Landroid/graphics/Matrix;I)V",
                obj(&output),
                obj(&no),
                obj(&no),
                Int(1)
            )?;
            Ok(output)
        })();
        if decoded.is_err() {
            clear(env);
        }
        call!(env, &sheet, "close", "()V")?;
        decoded
    })();
    if result.is_err() {
        clear(env);
    }
    call!(env, &renderer, "close", "()V")?;
    result
}
pub fn import(
    env: &mut Env,
    resolver: &JObject,
    uri: &JObject,
    art: &crate::library::media::Custom,
    private: &Path,
) -> anyhow::Result<String> {
    use jni::{JValue::Bool, objects::JByteArray};
    let (w, h) = art.size();
    let source = static_call!(
        env,
        "android/graphics/ImageDecoder",
        "createSource",
        "(Landroid/content/ContentResolver;Landroid/net/Uri;)Landroid/graphics/ImageDecoder$Source;",
        obj(resolver),
        obj(uri)
    )?.l()?;
    let header = new!(
        env,
        "town/aly/kirakira/Header",
        "(II)V",
        Int(w.max(h)),
        Int(0)
    )?;
    let image = decode_source(env, &source, &header)?;
    anyhow::ensure!(!image.is_null(), "Image could not be decoded");
    let source_w = call!(env, &image, "getWidth", "()I")?.i()?;
    let source_h = call!(env, &image, "getHeight", "()I")?.i()?;
    let scale = (w as f32 / source_w as f32).min(h as f32 / source_h as f32);
    let image = if scale < 1. {
        let [nw, nh] = image::bounded(source_w, source_h, scale);
        static_call!(
            env,
            "android/graphics/Bitmap",
            "createScaledBitmap",
            "(Landroid/graphics/Bitmap;IIZ)Landroid/graphics/Bitmap;",
            obj(&image),
            Int(nw),
            Int(nh),
            Bool(true)
        )?
        .l()?
    } else {
        image
    };
    let cover = matches!(art, crate::library::media::Custom::Cover(_));
    let format = if cover {
        constant!(
            env,
            "android/graphics/Bitmap$CompressFormat",
            "PNG",
            "Landroid/graphics/Bitmap$CompressFormat;"
        )?
    } else {
        constant!(
            env,
            "android/graphics/Bitmap$CompressFormat",
            "JPEG",
            "Landroid/graphics/Bitmap$CompressFormat;"
        )?
    }
    .l()?;
    let stream = new!(env, "java/io/ByteArrayOutputStream", "()V")?;
    anyhow::ensure!(
        call!(
            env,
            &image,
            "compress",
            "(Landroid/graphics/Bitmap$CompressFormat;ILjava/io/OutputStream;)Z",
            obj(&format),
            Int(if cover { 100 } else { 90 }),
            obj(&stream)
        )?
        .z()?,
        "Image conversion failed"
    );
    let raw = call!(env, &stream, "toByteArray", "()[B")?.l()?;
    let array = env.cast_local::<JByteArray>(raw)?;
    let bytes = env.convert_byte_array(&array)?;
    art.store(private, &bytes)
}

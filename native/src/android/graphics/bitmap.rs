//! Decode media and render reusable layers on worker threads.
use super::*;
use crate::artwork::spec::{self, BLUR_SIZE, SURFACE_PX};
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

const FLAG_HARDWARE: i32 = 1;
const FLAG_LOW_RAM: i32 = 2;
const ALLOCATOR_DEFAULT: i32 = 0;
const ALLOCATOR_SOFTWARE: i32 = 1;
const MEMORY_POLICY_LOW_RAM: i32 = 0;

pub struct DecodeSpec {
    pub w: i32,
    pub h: i32,
    pub limit: i32,
    pub crop_height: i32,
    pub flags: i32,
}

pub fn configure(env: &mut Env, decoder: &JObject, spec: DecodeSpec) -> Result<()> {
    let DecodeSpec {
        w,
        h,
        limit,
        crop_height,
        flags,
    } = spec;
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
    if flags & FLAG_LOW_RAM != 0 {
        call!(
            env,
            decoder,
            "setMemorySizePolicy",
            "(I)V",
            Int(MEMORY_POLICY_LOW_RAM)
        )?;
    }
    let allocator = if flags & FLAG_HARDWARE != 0 {
        ALLOCATOR_DEFAULT
    } else {
        ALLOCATOR_SOFTWARE
    };
    call!(env, decoder, "setAllocator", "(I)V", Int(allocator))?;
    Ok(())
}
pub fn decode<'a>(env: &mut Env<'a>, path: &Path, max: i32, hardware: bool) -> Result<Bitmap<'a>> {
    let flags = FLAG_LOW_RAM | if hardware { FLAG_HARDWARE } else { 0 };
    decode_file(env, path, max, 0, flags)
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
pub fn header_listener<'a>(
    env: &mut Env<'a>,
    width: i32,
    height: i32,
    flags: i32,
) -> Result<JObject<'a>> {
    new!(
        env,
        "town/aly/kirakira/Header",
        "(III)V",
        Int(width),
        Int(height),
        Int(flags)
    )
}
fn decode_file<'a>(
    env: &mut Env<'a>,
    path: &Path,
    width: i32,
    height: i32,
    flags: i32,
) -> Result<Bitmap<'a>> {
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
    let header = header_listener(env, width, height, flags)?;
    let image = decode_source(env, &source, &header)?;
    env.cast_local::<Bitmap>(image)
}
// JNI calls cannot run with a pending exception. Keep the original throwable
// for the caller even if cleanup itself throws.
fn cleanup(env: &mut Env, release: impl FnOnce(&mut Env) -> Result<()>) {
    let thrown = if env.exception_check() {
        let thrown = env.exception_occurred();
        env.exception_clear();
        thrown
    } else {
        None
    };
    if let Err(error) = release(env) {
        report(env, &format!("Releasing image resource: {error}"));
    }
    if let Some(exception) = thrown {
        let _ = env.throw(exception);
    }
}

fn with_closeable<'a, T>(
    env: &mut Env<'a>,
    resource: JObject<'a>,
    work: impl FnOnce(&mut Env<'a>, &JObject<'a>) -> Result<T>,
) -> Result<T> {
    let result = work(env, &resource);
    cleanup(env, |env| io::close(env, &resource));
    result
}

fn recycle(env: &mut Env, image: &Bitmap) {
    if !image.is_null() {
        cleanup(env, |env| image.recycle(env));
    }
}

fn with_bitmap<'a, T, E>(
    env: &mut Env<'a>,
    image: Bitmap<'a>,
    work: impl FnOnce(&mut Env<'a>, &Bitmap<'a>) -> std::result::Result<T, E>,
) -> std::result::Result<T, E> {
    let result = work(env, &image);
    recycle(env, &image);
    result
}

// Transfer ownership to the caller only after initialization succeeds.
fn initialize<'a>(
    env: &mut Env<'a>,
    mut image: Bitmap<'a>,
    draw: impl FnOnce(&mut Env<'a>, &mut Bitmap<'a>) -> Result<()>,
) -> Result<Bitmap<'a>> {
    draw(env, &mut image).inspect_err(|_| recycle(env, &image))?;
    Ok(image)
}

fn bundled<'a>(env: &mut Env<'a>, ctx: &JObject, path: &str) -> Result<Bitmap<'a>> {
    let assets = call!(
        env,
        ctx,
        "getAssets",
        "()Landroid/content/res/AssetManager;"
    )?
    .l()?;
    let name = env.new_string(path)?;
    let stream = call!(
        env,
        &assets,
        "open",
        "(Ljava/lang/String;)Ljava/io/InputStream;",
        obj(&name)
    )?
    .l()?;
    with_closeable(env, stream, |env, stream| {
        let image = static_call!(
            env,
            "android/graphics/BitmapFactory",
            "decodeStream",
            "(Ljava/io/InputStream;)Landroid/graphics/Bitmap;",
            obj(stream)
        )?
        .l()?;
        env.cast_local::<Bitmap>(image)
    })
}
fn bitmap_config<'a>(env: &mut Env<'a>, name: &str) -> Result<BitmapConfig<'a>> {
    let config = env
        .get_static_field(
            jstr!("android/graphics/Bitmap$Config"),
            jni::strings::JNIString::from(name),
            jni::jni_sig!("Landroid/graphics/Bitmap$Config;"),
        )?
        .l()?;
    env.cast_local::<BitmapConfig>(config)
}
fn empty_config<'a>(
    env: &mut Env<'a>,
    width: i32,
    height: i32,
    config_name: &str,
) -> Result<Bitmap<'a>> {
    let config = bitmap_config(env, config_name)?;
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
pub fn empty<'a>(env: &mut Env<'a>, width: i32, height: i32) -> Result<Bitmap<'a>> {
    empty_config(env, width, height, "ARGB_8888")
}
fn promote<'a>(env: &mut Env<'a>, source: &mut Bitmap<'a>) -> Result<()> {
    let config = bitmap_config(env, "HARDWARE")?;
    match source.copy(env, &config, false) {
        Ok(hw) if !hw.is_null() => {
            recycle(env, source);
            *source = hw;
        }
        _ => clear(env),
    }
    Ok(())
}
fn bitmap<'a>(env: &mut Env<'a>, pixels: &[i32], width: i32, height: i32) -> Result<Bitmap<'a>> {
    let image = empty(env, width, height)?;
    initialize(env, image, |env, image| {
        let data = JIntArray::new(env, pixels.len())?;
        data.set_region(env, 0, pixels)?;
        image.set_pixels(env, &data, 0, width, 0, 0, width, height)
    })
}
fn pixels(env: &mut Env, image: &Bitmap) -> Result<Vec<i32>> {
    let (w, h) = (image.get_width(env)?, image.get_height(env)?);
    let mut v = vec![0; w as usize * h as usize];
    let raw = env.new_int_array(v.len())?;
    image.get_pixels(env, &raw, 0, w, 0, 0, w, h)?;
    raw.get_region(env, 0, &mut v)?;
    Ok(v)
}
fn pack_asset_name(
    env: &mut Env,
    resources: &JObject,
    app: &Component,
    pack: &str,
) -> Result<String> {
    use jni::objects::JByteArray;
    if let Some(map) = crate::library::icon_pack::cached(pack) {
        return map
            .get(app)
            .cloned()
            .ok_or_else(|| jni::errors::Error::ParseFailed("icon not found".into()));
    }
    let assets = call!(
        env,
        resources,
        "getAssets",
        "()Landroid/content/res/AssetManager;"
    )?
    .l()?;
    let filename = env.new_string("appfilter.xml")?;
    let stream = call!(
        env,
        &assets,
        "open",
        "(Ljava/lang/String;)Ljava/io/InputStream;",
        obj(&filename)
    )?
    .l()?;
    let bytes = call!(env, &stream, "readAllBytes", "()[B")?.l()?;
    let bytes = env.cast_local::<JByteArray>(bytes)?;
    let bytes = env.convert_byte_array(bytes)?;
    let _ = call!(env, &stream, "close", "()V");
    let map = crate::library::icon_pack::parse(&bytes)
        .map_err(|_| jni::errors::Error::ParseFailed("invalid appfilter".into()))?;
    let result = map.get(app).cloned();
    crate::library::icon_pack::remember(pack, map);
    result.ok_or_else(|| jni::errors::Error::ParseFailed("icon not found".into()))
}
fn pack_xml_name(
    env: &mut Env,
    resources: &JObject,
    package: &JObject,
    app: &Component,
) -> Result<String> {
    let name = env.new_string("appfilter")?;
    let kind = env.new_string("xml")?;
    let id = call!(
        env,
        resources,
        "getIdentifier",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)I",
        obj(&name),
        obj(&kind),
        obj(package)
    )?
    .i()?;
    if id == 0 {
        return Err(jni::errors::Error::ParseFailed(
            "appfilter not found".into(),
        ));
    }
    let parser = call!(
        env,
        resources,
        "getXml",
        "(I)Landroid/content/res/XmlResourceParser;",
        Int(id)
    )?
    .l()?;
    let component_key = env.new_string("component")?;
    let drawable_key = env.new_string("drawable")?;
    loop {
        let event = call!(env, &parser, "next", "()I")?.i()?;
        if event == 1 {
            break;
        }
        if event != 2 {
            continue;
        }
        let tag = call!(env, &parser, "getName", "()Ljava/lang/String;")?.l()?;
        if string(env, tag)? != "item" {
            continue;
        }
        let value = call!(
            env,
            &parser,
            "getAttributeValue",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
            JValue::Object(&JObject::null()),
            obj(&component_key)
        )?
        .l()?;
        let value = string(env, value)?;
        let matches = value
            .strip_prefix("ComponentInfo{")
            .and_then(|s| s.strip_suffix('}'))
            .and_then(Component::parse)
            .as_ref()
            == Some(app);
        if matches {
            let name = call!(
                env,
                &parser,
                "getAttributeValue",
                "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
                JValue::Object(&JObject::null()),
                obj(&drawable_key)
            )?
            .l()?;
            let name = string(env, name)?;
            let _ = call!(env, &parser, "close", "()V");
            if !name.is_empty() {
                return Ok(name);
            }
            break;
        }
    }
    let _ = call!(env, &parser, "close", "()V");
    Err(jni::errors::Error::ParseFailed("icon not found".into()))
}
fn pack_drawable<'a>(
    env: &mut Env<'a>,
    pm: &JObject,
    app: &Component,
    pack: &str,
) -> Result<JObject<'a>> {
    let package = env.new_string(pack)?;
    let resources = call!(
        env,
        pm,
        "getResourcesForApplication",
        "(Ljava/lang/String;)Landroid/content/res/Resources;",
        obj(&package)
    )?
    .l()?;
    let name = match pack_asset_name(env, &resources, app, pack) {
        Ok(name) => name,
        Err(_) => {
            clear(env);
            pack_xml_name(env, &resources, &package, app)?
        }
    };
    let name = env.new_string(&name)?;
    let kind = env.new_string("drawable")?;
    let id = call!(
        env,
        &resources,
        "getIdentifier",
        "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;)I",
        obj(&name),
        obj(&kind),
        obj(&package)
    )?
    .i()?;
    if id == 0 {
        return Err(jni::errors::Error::ParseFailed(
            "icon resource not found".into(),
        ));
    }
    call!(
        env,
        &resources,
        "getDrawable",
        "(ILandroid/content/res/Resources$Theme;)Landroid/graphics/drawable/Drawable;",
        Int(id),
        JValue::Object(&JObject::null())
    )?
    .l()
}
fn icon<'a>(
    env: &mut Env<'a>,
    ctx: &JObject,
    app: &Component,
    pack: &str,
    width: i32,
) -> Result<Bitmap<'a>> {
    let pm = package_manager(env, ctx)?;
    let component = super::component(env, app)?;
    let themed = if pack.is_empty() {
        None
    } else {
        match pack_drawable(env, &pm, app, pack) {
            Ok(v) => Some(v),
            Err(_) => {
                clear(env);
                None
            }
        }
    };
    let drawable = if let Some(drawable) = themed {
        drawable
    } else {
        call!(
            env,
            &pm,
            "getActivityIcon",
            "(Landroid/content/ComponentName;)Landroid/graphics/drawable/Drawable;",
            obj(&component)
        )?
        .l()?
    };
    let image = empty(env, width, width)?;
    initialize(env, image, |env, image| {
        let canvas = Canvas::bitmap(env, image)?;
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
        Ok(())
    })
}
fn blur_image<'a>(env: &mut Env<'a>, source: Bitmap<'a>, transparent: bool) -> Result<Bitmap<'a>> {
    let (w, h, mut data) = with_bitmap(env, source, |env, source| -> Result<_> {
        Ok((
            source.get_width(env)?,
            source.get_height(env)?,
            pixels(env, source)?,
        ))
    })?;
    blur::backdrop(&mut data, w as usize, h as usize, transparent, 0.);
    if transparent {
        bitmap(env, &data, w, h)
    } else {
        let image = empty_config(env, w, h, "RGB_565")?;
        initialize(env, image, |env, image| {
            let raw = JIntArray::new(env, data.len())?;
            raw.set_region(env, 0, &data)?;
            image.set_pixels(env, &raw, 0, w, 0, 0, w, h)
        })
    }
}
fn texture<'a>(
    env: &mut Env<'a>,
    mut image: Bitmap<'a>,
    focus: bool,
    promote_hardware: bool,
) -> Result<Option<Texture>> {
    if image.is_null() {
        return Ok(None);
    }
    let result = (|| {
        let w = image.get_width(env)?;
        let h = image.get_height(env)?;
        let mut size = Size::new(w, h);
        if focus && let Some((sw, sh)) = spec::focus_sample_size(w, h) {
            let sample = static_call!(
                env,
                "android/graphics/Bitmap",
                "createScaledBitmap",
                "(Landroid/graphics/Bitmap;IIZ)Landroid/graphics/Bitmap;",
                obj(&image),
                Int(sw),
                Int(sh),
                JValue::Bool(true)
            )?
            .l()?;
            let sample = env.cast_local::<Bitmap>(sample)?;
            let v = with_bitmap(env, sample, pixels)?;
            size.focus = artwork::focus_x(&v, sw as usize, sh as usize, spec::FOCUS_BIAS);
        }
        if promote_hardware {
            promote(env, &mut image)?;
        }
        let bytes = image.get_allocation_byte_count(env)? as usize;
        let bitmap = env.new_global_ref(&image)?;
        Ok(Some(Texture {
            bitmap,
            shader: None,
            size,
            bytes,
        }))
    })();
    result.inspect_err(|_| recycle(env, &image))
}
pub fn load(
    env: &mut Env,
    context: &JObject,
    cache: &Path,
    request: &Image,
) -> Result<Option<Texture>> {
    let mut focus = false;
    let mut promote = true;
    let image = match request {
        Image::Backdrop {
            width,
            height,
            theme,
            top,
        } => {
            use super::graphics::{Frame, ShapePens};
            use crate::ui::Draw;
            let (panel, palette) = spec::backdrop(*width, *height, theme);
            // Keep half-res RGB_565 backdrops in software memory so both hardware
            // and software canvases can draw them without allocating a GPU copy.
            promote = false;
            let image = empty_config(env, *width, *height, "RGB_565")?;
            let mut failed = false;
            let image = initialize(env, image, |env, image| {
                // Every theme paints an opaque gradient across the whole panel.
                image.set_has_alpha(env, false)?;
                let canvas = Canvas::bitmap(env, image)?;
                let mut pens = ShapePens::new(env)?;
                let mut images = Cache::new(0);
                let mut frame = Frame::shapes(env, Some(&canvas), &mut pens, &mut images);
                let mut draw = Draw::new(&mut frame, panel, palette, 0, false);
                draw.local(0., 0., panel.scale);
                draw.paint_backdrop(*top);
                draw.restore();
                failed = frame.failed;
                Ok(())
            })?;
            if failed {
                recycle(env, &image);
                return Ok(None);
            }
            image
        }
        Image::Glyph(name) => {
            promote = false;
            let raw = bundled(env, context, &spec::glyph(name))?;
            with_bitmap(env, raw, |env, raw| raw.extract_alpha(env))?
        }
        Image::Portrait(name) => bundled(env, context, &spec::portrait(name))?,
        Image::Surface(surface) => {
            let px = material::surface(SURFACE_PX, *surface);
            bitmap(env, &px, SURFACE_PX as i32, SURFACE_PX as i32)?
        }
        Image::Icon(component, pack) => icon(env, context, component, pack, 192)?,
        Image::Cover(path, max) => {
            promote = false;
            decode(env, path, i32::from(*max), true)?
        }
        Image::File(path, max) => {
            focus = *max >= spec::FILE_FOCUS_MIN_PX;
            promote = focus;
            decode(env, path, *max as i32, !focus)?
        }
        Image::Alpha(path, max) => {
            promote = false;
            let raw = decode(env, path, *max as i32, false)?;
            with_bitmap(env, raw, |env, raw| raw.extract_alpha(env))?
        }
        Image::EmbeddedCover(path, max) => {
            let Some(file) = embedded::cached(path, cache, false) else {
                return Ok(None);
            };
            promote = false;
            decode(env, &file, i32::from(*max), true)?
        }
        Image::EmbeddedHero(path) => {
            let Some(file) = embedded::cached(path, cache, true) else {
                return Ok(None);
            };
            focus = true;
            decode(env, &file, spec::HERO_MAX_PX, false)?
        }
        Image::Blur(path) => {
            let source = decode_file(env, path, BLUR_SIZE.0, BLUR_SIZE.1, FLAG_LOW_RAM)?;
            blur_image(env, source, false)?
        }
        Image::BlurIcon(app) => {
            let source = icon(env, context, app, "", 128)?;
            blur_image(env, source, true)?
        }
        Image::Pdf(path, page, max) => pdf(env, path, *page, *max)?,
    };
    texture(env, image, focus, promote)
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
        cleanup(env, |env| io::close(env, &fd));
    }
    renderer
}
pub fn page_count(env: &mut Env, path: &Path) -> Result<i32> {
    let renderer = pdf_open(env, path)?;
    with_closeable(env, renderer, |env, renderer| {
        call!(env, renderer, "getPageCount", "()I")?.i()
    })
}
fn pdf<'a>(env: &mut Env<'a>, path: &Path, page: usize, max: u16) -> Result<Bitmap<'a>> {
    let renderer = pdf_open(env, path)?;
    with_closeable(env, renderer, |env, renderer| {
        let sheet = call!(
            env,
            renderer,
            "openPage",
            "(I)Landroid/graphics/pdf/PdfRenderer$Page;",
            Int(page as i32)
        )?
        .l()?;
        with_closeable(env, sheet, |env, sheet| {
            let w = call!(env, sheet, "getWidth", "()I")?.i()?;
            let h = call!(env, sheet, "getHeight", "()I")?.i()?;
            let (width, height) =
                crate::launcher::companion::manual::render_size(w, h, i32::from(max), 1.5);
            let output = empty(env, width, height)?;
            initialize(env, output, |env, output| {
                call!(env, &*output, "eraseColor", "(I)V", Int(-1))?;
                let no = JObject::null();
                call!(
                    env,
                    sheet,
                    "render",
                    "(Landroid/graphics/Bitmap;Landroid/graphics/Rect;Landroid/graphics/Matrix;I)V",
                    obj(output),
                    obj(&no),
                    obj(&no),
                    Int(1)
                )?;
                Ok(())
            })
        })
    })
}
pub fn import(
    env: &mut Env,
    resolver: &JObject,
    uri: &JObject,
    art: &crate::library::media::Custom,
) -> anyhow::Result<Vec<u8>> {
    use jni::JValue::Bool;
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
        "(III)V",
        Int(w.max(h)),
        Int(0),
        Int(0)
    )?;
    let image = decode_source(env, &source, &header)?;
    anyhow::ensure!(!image.is_null(), "Image could not be decoded");
    let image = env.cast_local::<Bitmap>(image)?;
    let cover = matches!(art, crate::library::media::Custom::Cover(_));
    let image = initialize(env, image, |env, image| {
        let source_w = image.get_width(env)?;
        let source_h = image.get_height(env)?;
        let scale = (w as f32 / source_w as f32).min(h as f32 / source_h as f32);
        if scale < 1. {
            let [nw, nh] = image::bounded(source_w, source_h, scale);
            if (nw, nh) == (source_w, source_h) {
                return Ok(());
            }
            let scaled = static_call!(
                env,
                "android/graphics/Bitmap",
                "createScaledBitmap",
                "(Landroid/graphics/Bitmap;IIZ)Landroid/graphics/Bitmap;",
                obj(image),
                Int(nw),
                Int(nh),
                Bool(true)
            )?
            .l()?;
            let scaled = env.cast_local::<Bitmap>(scaled)?;
            recycle(env, image);
            *image = scaled;
        }
        Ok(())
    })?;
    with_bitmap(env, image, |env, image| compress(env, image, cover))
}
fn compress(env: &mut Env, image: &Bitmap, cover: bool) -> anyhow::Result<Vec<u8>> {
    use jni::objects::JByteArray;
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
    let ok = call!(
        env,
        image,
        "compress",
        "(Landroid/graphics/Bitmap$CompressFormat;ILjava/io/OutputStream;)Z",
        obj(&format),
        Int(if cover { 100 } else { 90 }),
        obj(&stream)
    )?
    .z()?;
    anyhow::ensure!(ok, "Image conversion failed");
    let raw = call!(env, &stream, "toByteArray", "()[B")?.l()?;
    let array = env.cast_local::<JByteArray>(raw)?;
    Ok(env.convert_byte_array(&array)?)
}

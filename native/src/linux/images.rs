//! Decode artwork on worker threads and keep recently drawn textures within
//! a memory budget. A finished decode wakes the event loop through a pipe.
use super::paint::{Canvas, NoTextures, Texture, Textures};
use crate::{
    artwork::{self, blur, material},
    library::embedded,
    ui::{Draw, Image, Metrics, Panel, Size, THEMES},
};
use std::{
    collections::{HashMap, HashSet},
    path::{Path, PathBuf},
    rc::Rc,
    sync::{
        Arc, Mutex,
        mpsc::{Receiver, Sender, channel},
    },
};
use tiny_skia::{IntSize, Pixmap};

const BUDGET: usize = 96 << 20;
const SCALED_BUDGET: usize = 32 << 20;
/// The most one decode may allocate, so two workers stay well inside the
/// handheld's memory.
const DECODE_LIMIT: u64 = 64 << 20;

#[derive(Clone)]
pub struct Sources {
    pub assets: PathBuf,
    pub cache: PathBuf,
}
type Done = (Image, Option<Texture>);

pub struct Images {
    ready: HashMap<Image, (Rc<Texture>, u64)>,
    scaled: HashMap<(Image, u32, u32), (Rc<Texture>, u64)>,
    /// Sizes asked for without a copy, by frame. Only a size that holds for
    /// two frames is worth resampling; animated sizes draw unscaled.
    asked: HashMap<(Image, u32, u32), u64>,
    pending: HashSet<Image>,
    failed: HashSet<Image>,
    jobs: Sender<Image>,
    done: Receiver<Done>,
    frame: u64,
    bytes: usize,
    scaled_bytes: usize,
    generation: u64,
}
impl Images {
    pub fn new(sources: Sources, workers: usize, wake: impl Fn() + Send + Sync + 'static) -> Self {
        let (jobs, queue) = channel::<Image>();
        let (reply, done) = channel();
        let queue = Arc::new(Mutex::new(queue));
        let wake = Arc::new(wake);
        for _ in 0..workers.max(1) {
            let (queue, reply, sources, wake) =
                (queue.clone(), reply.clone(), sources.clone(), wake.clone());
            std::thread::spawn(move || {
                loop {
                    let Ok(image) = queue.lock().map(|q| q.recv()) else {
                        return;
                    };
                    let Ok(image) = image else {
                        return;
                    };
                    let texture = load(&sources, &image);
                    if reply.send((image, texture)).is_err() {
                        return;
                    }
                    wake();
                }
            });
        }
        Self {
            ready: HashMap::new(),
            scaled: HashMap::new(),
            asked: HashMap::new(),
            pending: HashSet::new(),
            failed: HashSet::new(),
            jobs,
            done,
            frame: 0,
            bytes: 0,
            scaled_bytes: 0,
            generation: 0,
        }
    }
    pub fn generation(&self) -> u64 {
        self.generation
    }
    /// Accept finished decodes. Returns true when something new can be drawn.
    pub fn collect(&mut self) -> bool {
        let mut any = false;
        while let Ok((image, texture)) = self.done.try_recv() {
            // A decode started before `clear` may describe old files.
            if !self.pending.remove(&image) {
                continue;
            }
            any = true;
            self.generation = self.generation.wrapping_add(1);
            match texture {
                Some(t) => {
                    self.bytes += t.bytes();
                    self.ready.insert(image, (Rc::new(t), self.frame));
                }
                None => {
                    self.failed.insert(image);
                }
            }
        }
        any
    }
    #[cfg(test)]
    pub fn drain_pending(&mut self) -> bool {
        let mut any = self.collect();
        while !self.pending.is_empty() {
            let Ok((image, texture)) = self.done.recv() else {
                break;
            };
            if !self.pending.remove(&image) {
                continue;
            }
            any = true;
            self.generation = self.generation.wrapping_add(1);
            match texture {
                Some(t) => {
                    self.bytes += t.bytes();
                    self.ready.insert(image, (Rc::new(t), self.frame));
                }
                None => {
                    self.failed.insert(image);
                }
            }
        }
        any
    }
    /// Evict the least recently drawn textures, never ones used this frame.
    pub fn finish_frame(&mut self) {
        let frame = self.frame;
        self.asked.retain(|_, asked| *asked >= frame);
        if self.scaled_bytes > SCALED_BUDGET {
            let mut by_age: Vec<_> = self
                .scaled
                .iter()
                .filter(|(_, (_, used))| *used < frame)
                .map(|(k, (t, used))| (*used, t.bytes(), k.clone()))
                .collect();
            by_age.sort_by_key(|(used, ..)| *used);
            for (_, bytes, key) in by_age {
                if self.scaled_bytes <= SCALED_BUDGET * 3 / 4 {
                    break;
                }
                self.scaled.remove(&key);
                self.scaled_bytes -= bytes;
            }
        }
        if self.bytes > BUDGET {
            let mut by_age: Vec<_> = self
                .ready
                .iter()
                .filter(|(_, (_, used))| *used < self.frame)
                .map(|(k, (t, used))| (*used, t.bytes(), k.clone()))
                .collect();
            by_age.sort_by_key(|(used, ..)| *used);
            for (_, bytes, key) in by_age {
                if self.bytes <= BUDGET * 3 / 4 {
                    break;
                }
                self.ready.remove(&key);
                self.bytes -= bytes;
            }
        }
        self.frame += 1;
    }
    /// Free every texture while another program runs. Artwork files can
    /// also change meanwhile, so everything decodes again afterwards.
    pub fn clear(&mut self) {
        self.ready.clear();
        self.scaled.clear();
        self.asked.clear();
        self.pending.clear();
        self.failed.clear();
        self.bytes = 0;
        self.scaled_bytes = 0;
        self.generation = self.generation.wrapping_add(1);
    }
}
impl Textures for Images {
    fn size(&mut self, image: &Image) -> Option<Size> {
        if let Some((t, used)) = self.ready.get_mut(image) {
            *used = self.frame;
            return Some(t.size);
        }
        if !self.failed.contains(image) && self.pending.insert(image.clone()) {
            let _ = self.jobs.send(image.clone());
        }
        None
    }
    fn get(&mut self, image: &Image) -> Option<Rc<Texture>> {
        self.size(image)?;
        self.ready.get(image).map(|(t, _)| t.clone())
    }
    fn scaled(&mut self, image: &Image, w: u32, h: u32, immediate: bool) -> Option<Rc<Texture>> {
        let key = (image.clone(), w, h);
        if let Some((t, used)) = self.scaled.get_mut(&key) {
            *used = self.frame;
            return Some(t.clone());
        }
        let source = self.get(image)?;
        if !immediate
            && self.asked.insert(key.clone(), self.frame) != Some(self.frame.wrapping_sub(1))
        {
            return None;
        }
        self.asked.remove(&key);
        let resized = Rc::new(source.resized(w, h)?);
        self.scaled_bytes += resized.bytes();
        self.scaled.insert(key, (resized.clone(), self.frame));
        Some(resized)
    }
    fn failed(&self, image: &Image) -> bool {
        self.failed.contains(image)
    }
}

/// Premultiply straight RGBA.
pub fn pixmap(rgba: Vec<u8>, w: u32, h: u32) -> Option<Pixmap> {
    let mut data = rgba;
    for px in data.chunks_exact_mut(4) {
        let a = u16::from(px[3]);
        for c in &mut px[..3] {
            *c = ((u16::from(*c) * a + 127) / 255) as u8;
        }
    }
    Pixmap::from_vec(data, IntSize::from_wh(w, h)?)
}
fn from_argb(pixels: &[i32], w: u32, h: u32) -> Option<Pixmap> {
    let rgba = pixels
        .iter()
        .flat_map(|&p| {
            let [a, r, g, b] = p.to_be_bytes();
            [r, g, b, a]
        })
        .collect();
    pixmap(rgba, w, h)
}
fn to_argb(img: &image::RgbaImage) -> Vec<i32> {
    img.pixels()
        .map(|p| i32::from_be_bytes([p[3], p[0], p[1], p[2]]))
        .collect()
}
fn decode(path: &Path) -> Option<image::DynamicImage> {
    let mut reader = image::ImageReader::open(path)
        .ok()?
        .with_guessed_format()
        .ok()?;
    let mut limits = image::Limits::default();
    limits.max_alloc = Some(DECODE_LIMIT);
    reader.limits(limits);
    reader.decode().ok()
}
/// Fit within `max` on the longest side. Never upscale.
fn bounded(path: &Path, max: u32, focus: bool) -> Option<Texture> {
    let mut img = decode(path)?;
    if img.width().max(img.height()) > max {
        img = img.thumbnail(max, max);
    }
    let rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    let mut size = Size::new(w as i32, h as i32);
    if focus && w as f32 > h as f32 * 0.96 && w > 128 {
        let sample = image::imageops::thumbnail(&rgba, 96, (h * 96 / w).max(1));
        let (sw, sh) = sample.dimensions();
        size.focus = artwork::focus_x(&to_argb(&sample), sw as usize, sh as usize, 0.64);
    }
    Some(Texture::new(pixmap(rgba.into_raw(), w, h)?, size, false))
}
fn bundled(sources: &Sources, path: &str) -> Option<image::RgbaImage> {
    Some(decode(&sources.assets.join(format!("{path}.webp")))?.to_rgba8())
}
fn load(sources: &Sources, request: &Image) -> Option<Texture> {
    let plain = |pixmap: Pixmap| {
        let size = Size::new(pixmap.width() as i32, pixmap.height() as i32);
        Some(Texture::new(pixmap, size, false))
    };
    match request {
        Image::Backdrop {
            width,
            height,
            theme,
            top,
        } => {
            let panel = Panel::new(
                Metrics {
                    width: *width,
                    height: *height,
                    ..Default::default()
                },
                false,
            );
            let palette = THEMES.iter().find(|p| p.id == *theme).unwrap_or(&THEMES[0]);
            let mut target = Pixmap::new((*width).try_into().ok()?, (*height).try_into().ok()?)?;
            let mut none = NoTextures;
            let mut canvas = Canvas::new(&mut target, None, &mut none);
            let mut draw = Draw::new(&mut canvas, panel, palette, 0, false);
            draw.local(0., 0., panel.scale);
            draw.paint_backdrop(*top);
            draw.restore();
            plain(target)
        }
        Image::Glyph(name) => {
            let img = bundled(sources, &format!("glyphs/{name}"))?;
            let (w, h) = img.dimensions();
            let white = img.pixels().flat_map(|p| [255, 255, 255, p[3]]).collect();
            let size = Size::new(w as i32, h as i32);
            Some(Texture::new(pixmap(white, w, h)?, size, true))
        }
        Image::Portrait(name) => {
            let img = bundled(sources, &format!("systems/{name}"))?;
            let (w, h) = img.dimensions();
            plain(pixmap(img.into_raw(), w, h)?)
        }
        Image::Surface {
            kind,
            tile,
            tint,
            dark,
        } => {
            const SURFACE_PX: usize = 256;
            let px = material::surface(SURFACE_PX, *tile as i32, *tint as i32, *dark, *kind);
            plain(from_argb(&px, SURFACE_PX as u32, SURFACE_PX as u32)?)
        }
        Image::Cover(path, max) => bounded(path, u32::from(*max), false),
        Image::File(path, max) => bounded(path, u32::from(*max), *max >= 1024),
        Image::EmbeddedCover(path, max) => bounded(
            &embedded::cached(path, &sources.cache, false)?,
            u32::from(*max),
            false,
        ),
        Image::EmbeddedHero(path) => {
            bounded(&embedded::cached(path, &sources.cache, true)?, 1536, true)
        }
        Image::Blur(path) => {
            let img = decode(path)?;
            let [w, h, l, t, r, b] =
                artwork::image::cover(img.width() as i32, img.height() as i32, 224, 126, 0.5);
            let img = img
                .resize_exact(w as u32, h as u32, image::imageops::FilterType::Triangle)
                .crop_imm(l as u32, t as u32, (r - l) as u32, (b - t) as u32)
                .to_rgba8();
            let (w, h) = img.dimensions();
            let mut px = to_argb(&img);
            blur::backdrop(&mut px, w as usize, h as usize, false, 0.);
            plain(from_argb(&px, w, h)?)
        }
        // Android app icons and PDF manuals have no Linux source.
        Image::Icon(_) | Image::BlurIcon(_) | Image::Pdf(..) => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    fn sources() -> Sources {
        Sources {
            assets: concat!(env!("CARGO_MANIFEST_DIR"), "/../assets").into(),
            cache: std::env::temp_dir(),
        }
    }
    #[test]
    fn bundled_artwork_and_backdrops_decode() {
        let s = sources();
        let glyph = load(&s, &Image::Glyph("heart-fill".into())).unwrap();
        assert!(glyph.mask && glyph.pixmap.pixels().iter().any(|p| p.alpha() > 0));
        assert!(load(&s, &Image::Portrait("gb".into())).is_some());
        let backdrop = Image::Backdrop {
            width: 64,
            height: 48,
            theme: THEMES[0].id,
            top: false,
        };
        let b = load(&s, &backdrop).unwrap();
        assert_eq!((b.size.w, b.size.h), (64., 48.));
        assert!(b.pixmap.pixels().iter().all(|p| p.alpha() == 255));
        assert!(load(&s, &Image::Cover("/missing.png".into(), 192)).is_none());
    }
    #[test]
    fn covers_never_exceed_their_decode_size() {
        let dir = tempfile::tempdir().unwrap();
        let path = dir.path().join("cover.png");
        image::RgbaImage::from_pixel(400, 200, image::Rgba([10, 20, 30, 255]))
            .save(&path)
            .unwrap();
        let t = load(&sources(), &Image::Cover(path.clone(), 192)).unwrap();
        assert_eq!((t.size.w, t.size.h), (192., 96.));
        let t = load(&sources(), &Image::Cover(path, 512)).unwrap();
        assert_eq!((t.size.w, t.size.h), (400., 200.));
    }
}

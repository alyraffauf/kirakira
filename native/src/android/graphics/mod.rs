//! Cached JNI method bindings for the hot drawing path.
use super::*;
use jni::objects::{Global, JFloatArray, JIntArray};
use std::collections::HashMap;
mod bindings;
use bindings::*;
pub(super) use bindings::{AccessibilityManager, Canvas, Paint, RenderNode, SystemClock, View};
pub(super) mod bitmap;
pub(super) mod cache;
use crate::ui::{self, Image, Ink, Op, Painter, Point, Shape, Size, Weight};
pub use cache::{Cache, Texture};
use jni::JValue::Int;

const MAX_LINEAR_SHADERS: usize = 64;
const MAX_RADIAL_SHADERS: usize = 32;
const MAX_TEXT_WIDTHS: usize = 512;

type LinearKey = ([u32; 4], Vec<u32>);
type RadialKey = ([u32; 3], Vec<u32>);
type TextKey = (Weight, u32, String);

struct Shaders {
    tile: Global<Tile<'static>>,
    linear: HashMap<LinearKey, Global<Shader<'static>>>,
    radial: HashMap<RadialKey, Global<Shader<'static>>>,
    unit_radial: HashMap<Vec<u32>, Global<Shader<'static>>>,
}
fn color_array<'a>(env: &mut Env<'a>, colors: &[u32]) -> Result<JIntArray<'a>> {
    let array = JIntArray::new(env, colors.len())?;
    let data: Vec<i32> = colors.iter().map(|c| *c as i32).collect();
    array.set_region(env, 0, &data)?;
    Ok(array)
}

fn cache_shader<'a, 'local, K: Eq + std::hash::Hash>(
    env: &mut Env<'local>,
    cache: &'a mut HashMap<K, Global<Shader<'static>>>,
    key: K,
    limit: usize,
    colors: &[u32],
    create: impl FnOnce(&mut Env<'local>, &JIntArray) -> Result<Shader<'local>>,
) -> Result<&'a Global<Shader<'static>>> {
    if cache.len() >= limit && !cache.contains_key(&key) {
        cache.clear();
    }
    match cache.entry(key) {
        std::collections::hash_map::Entry::Occupied(entry) => Ok(entry.into_mut()),
        std::collections::hash_map::Entry::Vacant(entry) => {
            let array = color_array(env, colors)?;
            let shader = create(env, &array)?;
            let global = env.new_global_ref(&shader)?;
            env.delete_local_ref(shader);
            env.delete_local_ref(array);
            Ok(entry.insert(global))
        }
    }
}

impl Shaders {
    fn new(tile: Global<Tile<'static>>) -> Self {
        Self {
            tile,
            linear: HashMap::new(),
            radial: HashMap::new(),
            unit_radial: HashMap::new(),
        }
    }
    fn clear(&mut self) {
        self.linear.clear();
        self.radial.clear();
        self.unit_radial.clear();
    }
    fn linear(
        &mut self,
        env: &mut Env,
        x: f32,
        y: f32,
        u: f32,
        v: f32,
        colors: &[u32],
    ) -> Result<&Global<Shader<'static>>> {
        let key: LinearKey = (
            [x.to_bits(), y.to_bits(), u.to_bits(), v.to_bits()],
            colors.to_vec(),
        );
        cache_shader(
            env,
            &mut self.linear,
            key,
            MAX_LINEAR_SHADERS,
            colors,
            |env, array| {
                let shader = Linear::new(env, x, y, u, v, array, JFloatArray::null(), &self.tile)?;
                env.cast_local::<Shader>(shader)
            },
        )
    }
    fn radial(
        &mut self,
        env: &mut Env,
        x: f32,
        y: f32,
        r: f32,
        colors: &[u32],
    ) -> Result<&Global<Shader<'static>>> {
        let key: RadialKey = ([x.to_bits(), y.to_bits(), r.to_bits()], colors.to_vec());
        cache_shader(
            env,
            &mut self.radial,
            key,
            MAX_RADIAL_SHADERS,
            colors,
            |env, array| {
                let shader = Radial::new(env, x, y, r, array, JFloatArray::null(), &self.tile)?;
                env.cast_local::<Shader>(shader)
            },
        )
    }
    fn unit_radial(&mut self, env: &mut Env, colors: &[u32]) -> Result<&Global<Shader<'static>>> {
        if self.unit_radial.contains_key(colors) {
            return Ok(&self.unit_radial[colors]);
        }
        cache_shader(
            env,
            &mut self.unit_radial,
            colors.to_vec(),
            MAX_RADIAL_SHADERS,
            colors,
            |env, array| {
                let shader = Radial::new(env, 0., 0., 1., array, JFloatArray::null(), &self.tile)?;
                env.cast_local::<Shader>(shader)
            },
        )
    }
    fn bitmap_shader(&self, env: &mut Env, bitmap: &Bitmap) -> Result<Global<Shader<'static>>> {
        let shader = BitmapShader::new(env, bitmap, &self.tile, &self.tile)?;
        let shader = env.cast_local::<Shader>(shader)?;
        let global = env.new_global_ref(&shader)?;
        env.delete_local_ref(shader);
        Ok(global)
    }
}

pub struct Pens {
    pub shapes: ShapePens,
    pub text: TextPens,
}
pub struct ShapePens {
    normal: Global<Paint<'static>>,
    line: Global<Paint<'static>>,
    path: Global<Path<'static>>,
    outline: Vec<Point>,
    dst: Global<BoxF<'static>>,
    matrix: Global<Matrix<'static>>,
    dir: Global<Dir<'static>>,
    shaders: Shaders,
    normal_color: Option<i32>,
    line_color: Option<i32>,
    line_width: Option<f32>,
    points: Option<(Vec<f32>, Global<JFloatArray<'static>>)>,
}
pub struct TextPens {
    text: Global<Paint<'static>>,
    faces: [Global<Typeface<'static>>; 3],
    aligns: [Global<Align<'static>>; 3],
    text_state: Option<(Weight, f32)>,
    alignment: Option<ui::Align>,
    text_color: Option<i32>,
    text_widths: HashMap<TextKey, f32>,
}

struct TextRun<'a> {
    s: &'a str,
    x: f32,
    y: f32,
    size: f32,
    color: u32,
    weight: Weight,
    align: ui::Align,
}

fn font(env: &mut Env, assets: &JObject, weight: i32) -> Result<Global<Typeface<'static>>> {
    let file = env.new_string("nunito.ttf")?;
    let variation = env.new_string(format!("'wght' {weight}"))?;
    let builder = new!(
        env,
        "android/graphics/Typeface$Builder",
        "(Landroid/content/res/AssetManager;Ljava/lang/String;)V",
        obj(assets),
        obj(&file)
    )?;
    call!(
        env,
        &builder,
        "setFontVariationSettings",
        "(Ljava/lang/String;)Landroid/graphics/Typeface$Builder;",
        obj(&variation)
    )?;
    call!(
        env,
        &builder,
        "setWeight",
        "(I)Landroid/graphics/Typeface$Builder;",
        Int(weight)
    )?;
    let face = call!(env, &builder, "build", "()Landroid/graphics/Typeface;")?.l()?;
    env.new_cast_global_ref::<Typeface>(&face)
}

impl ShapePens {
    fn new(env: &mut Env) -> Result<Self> {
        let normal = Paint::new(env, 1 | 2 | 4)?;
        let line = Paint::new(env, 1 | 4)?;
        let cap = constant!(
            env,
            "android/graphics/Paint$Cap",
            "ROUND",
            "Landroid/graphics/Paint$Cap;"
        )?
        .l()?;
        line.set_stroke_cap(env, &env.cast_local::<Cap>(cap)?)?;
        let join = constant!(
            env,
            "android/graphics/Paint$Join",
            "ROUND",
            "Landroid/graphics/Paint$Join;"
        )?
        .l()?;
        line.set_stroke_join(env, &env.cast_local::<Join>(join)?)?;
        let stroke = constant!(
            env,
            "android/graphics/Paint$Style",
            "STROKE",
            "Landroid/graphics/Paint$Style;"
        )?
        .l()?;
        line.set_style(env, &env.cast_local::<Style>(stroke)?)?;
        let dir = constant!(
            env,
            "android/graphics/Path$Direction",
            "CW",
            "Landroid/graphics/Path$Direction;"
        )?
        .l()?;
        let tile = constant!(
            env,
            "android/graphics/Shader$TileMode",
            "CLAMP",
            "Landroid/graphics/Shader$TileMode;"
        )?
        .l()?;
        let path = Path::new(env)?;
        let dst = BoxF::new(env)?;
        let matrix = Matrix::new(env)?;
        Ok(Self {
            normal: env.new_global_ref(normal)?,
            line: env.new_global_ref(line)?,
            path: env.new_global_ref(path)?,
            outline: Vec::new(),
            dst: env.new_global_ref(dst)?,
            matrix: env.new_global_ref(matrix)?,
            dir: env.new_cast_global_ref::<Dir>(&dir)?,
            shaders: Shaders::new(env.new_cast_global_ref::<Tile>(&tile)?),
            normal_color: None,
            line_color: None,
            line_width: None,
            points: None,
        })
    }
}

impl Pens {
    pub fn new(env: &mut Env, context: &JObject) -> Result<Self> {
        let assets = call!(
            env,
            context,
            "getAssets",
            "()Landroid/content/res/AssetManager;"
        )?
        .l()?;
        let faces = [
            font(env, &assets, 560)?,
            font(env, &assets, 735)?,
            font(env, &assets, 830)?,
        ];
        macro_rules! align {
            ($v:literal) => {{
                let value = constant!(
                    env,
                    "android/graphics/Paint$Align",
                    $v,
                    "Landroid/graphics/Paint$Align;"
                )?
                .l()?;
                env.new_cast_global_ref::<Align>(&value)?
            }};
        }
        let aligns = [align!("LEFT"), align!("CENTER"), align!("RIGHT")];
        let text = Paint::new(env, 1 | 128)?;
        text.set_letter_spacing(env, -0.012)?;
        Ok(Self {
            shapes: ShapePens::new(env)?,
            text: TextPens {
                text: env.new_global_ref(text)?,
                faces,
                aligns,
                text_state: None,
                alignment: None,
                text_color: None,
                text_widths: HashMap::new(),
            },
        })
    }

    pub fn trim_caches(&mut self) {
        self.shapes.trim_caches();
        self.text.trim_caches();
    }
}
impl ShapePens {
    fn trim_caches(&mut self) {
        self.shaders.clear();
    }

    fn set_normal_color(&mut self, env: &mut Env, color: i32) -> Result<()> {
        if self.normal_color != Some(color) {
            self.normal.set_color(env, color)?;
            self.normal_color = Some(color);
        }
        Ok(())
    }

    fn set_line_style(&mut self, env: &mut Env, color: i32, width: f32) -> Result<()> {
        if self.line_color != Some(color) {
            self.line.set_color(env, color)?;
            self.line_color = Some(color);
        }
        if self.line_width != Some(width) {
            self.line.set_stroke_width(env, width)?;
            self.line_width = Some(width);
        }
        Ok(())
    }

    fn shape(&mut self, env: &mut Env, s: Shape<'_>) -> Result<()> {
        // Reuse the outline across successive shadow, fill and rim passes,
        // and across particles drawn with different canvas transforms.
        if let Shape::Path(points) = s
            && !points.is_empty()
            && self.outline == points
        {
            return Ok(());
        }
        self.outline.clear();
        let path = &self.path;
        path.rewind(env)?;
        match s {
            Shape::Box(b, r) => path.add_round_rect(env, b.l, b.t, b.r, b.b, r, r, &self.dir)?,
            Shape::Path(points) => {
                for &p in points {
                    match p {
                        Point::Move(x, y) => path.move_to(env, x, y)?,
                        Point::Line(x, y) => path.line_to(env, x, y)?,
                        Point::Quad(x, y, u, v) => path.quad_to(env, x, y, u, v)?,
                        Point::Curve(x, y, u, v, a, b) => path.cubic_to(env, x, y, u, v, a, b)?,
                        Point::Close => path.close(env)?,
                    }
                }
                self.outline.extend_from_slice(points);
            }
            _ => {}
        }
        Ok(())
    }

    fn finish_shader(&self, env: &mut Env, drawn: Result<()>) -> Result<()> {
        finish_with(env, drawn, |env| {
            let cleared = self.normal.set_shader(env, Shader::null())?;
            env.delete_local_ref(cleared);
            Ok(())
        })
    }

    fn stroke(&mut self, env: &mut Env, canvas: &Canvas, s: Shape<'_>, ink: Ink<'_>) -> Result<()> {
        // Fast path for centered radial glows: reuse a unit RadialGradient under a canvas transform.
        if let (Shape::Circle(cx, cy, cr), Ink::Radial(x, y, r, colors)) = (s, ink)
            && cx == x
            && cy == y
            && cr == r
            && r > 0.
        {
            self.set_normal_color(env, -1)?;
            let shader = self.shaders.unit_radial(env, colors)?;
            let prior = self.normal.set_shader(env, shader)?;
            env.delete_local_ref(prior);
            let drawn = canvas.save(env).and_then(|_| {
                let res = (|| -> Result<()> {
                    canvas.translate(env, x, y)?;
                    canvas.scale(env, r, r)?;
                    canvas.draw_circle(env, 0., 0., 1., &self.normal)
                })();
                finish_with(env, res, |env| canvas.restore(env))
            });
            return self.finish_shader(env, drawn);
        }
        if matches!(s, Shape::Path(_)) {
            self.shape(env, s)?;
        }
        let has_shader = matches!(ink, Ink::Linear(..) | Ink::Radial(..));
        match ink {
            Ink::Stroke(color, w) => self.set_line_style(env, color as i32, w)?,
            Ink::Solid(color) => self.set_normal_color(env, color as i32)?,
            Ink::Radial(x, y, r, colors) => {
                self.set_normal_color(env, -1)?;
                let shader = self.shaders.radial(env, x, y, r, colors)?;
                let prior = self.normal.set_shader(env, shader)?;
                env.delete_local_ref(prior);
            }
            Ink::Linear(x, y, u, v, colors) => {
                self.set_normal_color(env, -1)?;
                let shader = self.shaders.linear(env, x, y, u, v, colors)?;
                let prior = self.normal.set_shader(env, shader)?;
                env.delete_local_ref(prior);
            }
        }
        let p = if matches!(ink, Ink::Stroke(..)) {
            &self.line
        } else {
            &self.normal
        };
        let drawn = (|| -> Result<()> {
            match s {
                Shape::Box(b, r) => {
                    if r > 0. {
                        canvas.draw_round_rect(env, b.l, b.t, b.r, b.b, r, r, p)
                    } else {
                        canvas.draw_rect(env, b.l, b.t, b.r, b.b, p)
                    }
                }
                Shape::Circle(x, y, r) => canvas.draw_circle(env, x, y, r, p),
                Shape::Line(x, y, u, v) => canvas.draw_line(env, x, y, u, v, p),
                Shape::Path(_) => canvas.draw_path(env, &self.path, p),
                Shape::Dots(points) => {
                    let data = match &mut self.points {
                        Some((old, data)) if old == points => data,
                        slot => {
                            let data = env.new_float_array(points.len())?;
                            data.set_region(env, 0, points)?;
                            &mut slot.insert((points.to_vec(), env.new_global_ref(data)?)).1
                        }
                    };
                    canvas.draw_points(env, data, p)
                }
            }
        })();
        if has_shader {
            self.finish_shader(env, drawn)
        } else {
            drawn
        }
    }

    fn clipped_image(
        &mut self,
        env: &mut Env,
        canvas: &Canvas,
        texture: &mut Texture,
        rect: ui::Rect,
        shape: Shape<'_>,
    ) -> Result<()> {
        if texture.size.w <= 0. || texture.size.h <= 0. {
            return Ok(());
        }
        let shader = match &mut texture.shader {
            Some(shader) => shader,
            slot => slot.insert(self.shaders.bitmap_shader(env, &texture.bitmap)?),
        };
        self.matrix
            .set_scale(env, rect.w() / texture.size.w, rect.h() / texture.size.h)?;
        self.matrix.post_translate(env, rect.l, rect.t)?;
        shader.set_local_matrix(env, &self.matrix)?;
        self.set_normal_color(env, -1)?;
        let prior = self.normal.set_shader(env, shader)?;
        env.delete_local_ref(prior);
        let drawn = match shape {
            Shape::Box(b, r) => {
                if r > 0. {
                    canvas.draw_round_rect(env, b.l, b.t, b.r, b.b, r, r, &self.normal)
                } else {
                    canvas.draw_rect(env, b.l, b.t, b.r, b.b, &self.normal)
                }
            }
            Shape::Path(_) => self
                .shape(env, shape)
                .and_then(|()| canvas.draw_path(env, &self.path, &self.normal)),
            _ => Ok(()),
        };
        self.finish_shader(env, drawn)
    }

    fn clip_shape(&mut self, env: &mut Env, canvas: &Canvas, shape: Shape<'_>) -> Result<()> {
        self.shape(env, shape)?;
        canvas.clip_path(env, &self.path)?;
        Ok(())
    }

    fn draw_bitmap(
        &mut self,
        env: &mut Env,
        canvas: &Canvas,
        bitmap: &Bitmap,
        rect: ui::Rect,
        tint: u32,
    ) -> Result<()> {
        self.dst.set(env, rect.l, rect.t, rect.r, rect.b)?;
        self.set_normal_color(env, tint as i32)?;
        canvas.draw_bitmap(env, bitmap, BoxI::null(), &self.dst, &self.normal)?;
        Ok(())
    }
}

pub struct Frame<'a, 'local> {
    pub env: &'a mut Env<'local>,
    pub canvas: Option<&'a Canvas<'local>>,
    pub pens: &'a mut ShapePens,
    pub text: Option<&'a mut TextPens>,
    pub images: &'a mut Cache,
    pub failed: bool,
    pub used_images: Option<&'a mut Vec<Image>>,
    pub missed_image: bool,
}
impl<'a, 'local> Frame<'a, 'local> {
    fn shapes(
        env: &'a mut Env<'local>,
        canvas: Option<&'a Canvas<'local>>,
        pens: &'a mut ShapePens,
        images: &'a mut Cache,
    ) -> Self {
        Self {
            env,
            canvas,
            pens,
            text: None,
            images,
            failed: false,
            used_images: None,
            missed_image: false,
        }
    }

    pub fn measure_only(
        env: &'a mut Env<'local>,
        pens: &'a mut Pens,
        images: &'a mut Cache,
    ) -> Self {
        Self {
            text: Some(&mut pens.text),
            ..Self::shapes(env, None, &mut pens.shapes, images)
        }
    }
    pub fn new(
        env: &'a mut Env<'local>,
        canvas: &'a Canvas<'local>,
        pens: &'a mut Pens,
        images: &'a mut Cache,
        used_images: Option<&'a mut Vec<Image>>,
    ) -> Self {
        Self {
            canvas: Some(canvas),
            used_images,
            ..Self::measure_only(env, pens, images)
        }
    }

    fn record_image(&mut self, image: &Image) {
        if let Some(used) = &mut self.used_images
            && !used.contains(image)
        {
            used.push(image.clone());
        }
    }
    fn op(&mut self, op: Op<'_>) -> Result<()> {
        let Some(c) = self.canvas else {
            return Ok(());
        };
        match op {
            Op::Save => {
                c.save(self.env)?;
            }
            Op::Layer(b, a) => {
                c.save_layer_alpha(self.env, b.l, b.t, b.r, b.b, a as i32)?;
            }
            Op::Restore => c.restore(self.env)?,
            Op::Translate(x, y) => c.translate(self.env, x, y)?,
            Op::Scale(x, y) => c.scale(self.env, x, y)?,
            Op::Rotate(a) => c.rotate(self.env, a)?,
            Op::Clip(Shape::Box(b, r)) if r <= 0. => {
                c.clip_rect(self.env, b.l, b.t, b.r, b.b)?;
            }
            Op::Clip(s) => self.pens.clip_shape(self.env, c, s)?,
            Op::Draw(shape, ink) => self.pens.stroke(self.env, c, shape, ink)?,
            Op::Text(s, x, y, size, color, weight, align) => {
                if let Some(text) = &mut self.text {
                    text.draw_text(
                        self.env,
                        c,
                        TextRun {
                            s,
                            x,
                            y,
                            size,
                            color,
                            weight,
                            align,
                        },
                    )?;
                } else {
                    self.failed = true;
                }
            }
            Op::Image(image, rect, tint) => {
                self.record_image(image);
                if let Some(texture) = self.images.get(image) {
                    self.pens
                        .draw_bitmap(self.env, c, &texture.bitmap, rect, tint)?;
                } else {
                    self.missed_image = true;
                }
            }
            Op::ClippedImage(image, rect, shape) => {
                self.record_image(image);
                if let Some(texture) = self.images.get_mut(image) {
                    self.pens.clipped_image(self.env, c, texture, rect, shape)?;
                } else {
                    self.missed_image = true;
                }
            }
        }
        Ok(())
    }
}
impl TextPens {
    fn trim_caches(&mut self) {
        self.text_widths.clear();
    }

    pub fn face(&self, weight: Weight) -> &JObject<'static> {
        self.faces[weight as usize].as_ref()
    }

    fn style(&mut self, env: &mut Env, weight: Weight, size: f32) -> Result<()> {
        if self.text_state == Some((weight, size)) {
            return Ok(());
        }
        if self.text_state.is_none_or(|(face, _)| face != weight) {
            let faces = &self.faces;
            let old = self.text.set_typeface(env, &faces[weight as usize])?;
            env.delete_local_ref(old);
        }
        self.text.set_text_size(env, size)?;
        self.text_state = Some((weight, size));
        Ok(())
    }
    fn draw_text(&mut self, env: &mut Env, canvas: &Canvas, run: TextRun<'_>) -> Result<()> {
        let TextRun {
            s,
            x,
            y,
            size,
            color,
            weight,
            align,
        } = run;
        self.style(env, weight, size)?;
        if self.alignment != Some(align) {
            let aligns = &self.aligns;
            self.text.set_text_align(env, &aligns[align as usize])?;
            self.alignment = Some(align);
        }
        if self.text_color != Some(color as i32) {
            self.text.set_color(env, color as i32)?;
            self.text_color = Some(color as i32);
        }
        let text = env.new_string(s)?;
        canvas.draw_text(env, &text, x, y, &self.text)?;
        env.delete_local_ref(text);
        Ok(())
    }

    fn measure_text(&mut self, env: &mut Env, s: &str, size: f32, weight: Weight) -> Result<f32> {
        let key = (weight, size.to_bits(), s.to_owned());
        if let Some(&w) = self.text_widths.get(&key) {
            return Ok(w);
        }
        self.style(env, weight, size)?;
        let text = env.new_string(s)?;
        let w = self.text.measure_text(env, &text)?;
        env.delete_local_ref(text);
        if self.text_widths.len() >= MAX_TEXT_WIDTHS {
            self.text_widths.clear();
        }
        self.text_widths.insert(key, w);
        Ok(w)
    }
}
impl Painter for Frame<'_, '_> {
    fn draw(&mut self, op: Op<'_>) {
        if !self.failed
            && let Err(e) = self.op(op)
        {
            self.failed = true;
            report(self.env, &format!("Canvas operation: {e}"));
        }
    }
    fn measure(&mut self, s: &str, size: f32, weight: Weight) -> f32 {
        if !self.failed {
            let Some(text) = &mut self.text else {
                self.failed = true;
                return 0.;
            };
            match text.measure_text(self.env, s, size, weight) {
                Ok(n) => return n,
                Err(e) => {
                    self.failed = true;
                    report(self.env, &format!("Text metrics: {e}"));
                }
            }
        }
        s.chars().count() as f32 * size * 0.55
    }
    fn failed(&self, image: &Image) -> bool {
        self.images.failed(image)
    }
    fn request(&mut self, image: &Image) -> Option<Size> {
        if self.canvas.is_some() {
            self.record_image(image);
            let size = self.images.get(image).map(|t| t.size);
            if size.is_none() && !self.images.failed(image) {
                self.missed_image = true;
            }
            size
        } else {
            self.images.peek(image).map(|t| t.size)
        }
    }
}

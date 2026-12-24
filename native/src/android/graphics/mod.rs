//! Cached JNI method bindings for the hot drawing path.
use super::*;
use jni::objects::{Global, JFloatArray, JIntArray};
mod bindings;
pub(super) use bindings::Canvas;
use bindings::*;
pub(super) mod bitmap;
mod cache;
use crate::ui::{self, Image, Ink, Op, Painter, Point, Shape, Size, Weight};
pub use cache::{Cache, Texture};
use jni::JValue::Int;

pub struct Pens {
    normal: Global<Paint<'static>>,
    line: Global<Paint<'static>>,
    text: Global<Paint<'static>>,
    path: Global<Path<'static>>,
    outline: Vec<Point>,
    dst: Global<BoxF<'static>>,
    dir: Global<Dir<'static>>,
    tile: Global<Tile<'static>>,
    faces: [Global<Typeface<'static>>; 3],
    aligns: [Global<Align<'static>>; 3],
    text_state: Option<(Weight, f32)>,
    alignment: Option<ui::Align>,
    points: Option<(Vec<f32>, Global<JFloatArray<'static>>)>,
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

impl Pens {
    pub fn face(&self, weight: Weight) -> &JObject<'static> {
        self.faces[weight as usize].as_ref()
    }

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
        let normal = Paint::new(env, 1 | 2 | 4)?;
        let line = Paint::new(env, 1 | 4)?;
        let text = Paint::new(env, 1 | 128)?;
        text.set_letter_spacing(env, -0.012)?;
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
        Ok(Self {
            normal: env.new_global_ref(normal)?,
            line: env.new_global_ref(line)?,
            text: env.new_global_ref(text)?,
            path: env.new_global_ref(path)?,
            outline: Vec::new(),
            dst: env.new_global_ref(dst)?,
            dir: env.new_cast_global_ref::<Dir>(&dir)?,
            tile: env.new_cast_global_ref::<Tile>(&tile)?,
            faces,
            aligns,
            text_state: None,
            alignment: None,
            points: None,
        })
    }
    fn style(&mut self, env: &mut Env, weight: Weight, size: f32) -> Result<()> {
        if self.text_state == Some((weight, size)) {
            return Ok(());
        }
        if self.text_state.is_none_or(|(face, _)| face != weight) {
            let old = self.text.set_typeface(env, &self.faces[weight as usize])?;
            env.delete_local_ref(old);
        }
        self.text.set_text_size(env, size)?;
        self.text_state = Some((weight, size));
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
    fn stroke(&mut self, env: &mut Env, canvas: &Canvas, s: Shape<'_>, ink: Ink<'_>) -> Result<()> {
        if matches!(s, Shape::Path(_)) {
            self.shape(env, s)?;
        }
        let p = match ink {
            Ink::Stroke(color, w) => {
                self.line.set_color(env, color as i32)?;
                self.line.set_stroke_width(env, w)?;
                &self.line
            }
            Ink::Solid(color) => {
                self.normal.set_color(env, color as i32)?;
                &self.normal
            }
            Ink::Radial(_, _, _, colors) | Ink::Linear(_, _, _, _, colors) => {
                let a = JIntArray::new(env, colors.len())?;
                let data: Vec<_> = colors.iter().map(|c| *c as i32).collect();
                a.set_region(env, 0, &data)?;
                let shader = match ink {
                    Ink::Radial(x, y, r, _) => {
                        let shader =
                            Radial::new(env, x, y, r, &a, JFloatArray::null(), &self.tile)?;
                        env.cast_local::<Shader>(shader)?
                    }
                    Ink::Linear(x, y, u, v, _) => {
                        let shader =
                            Linear::new(env, x, y, u, v, &a, JFloatArray::null(), &self.tile)?;
                        env.cast_local::<Shader>(shader)?
                    }
                    _ => unreachable!(),
                };
                self.normal.set_color(env, -1)?;
                let prior = self.normal.set_shader(env, &shader)?;
                env.delete_local_ref(prior);
                env.delete_local_ref(shader);
                env.delete_local_ref(a);
                &self.normal
            }
        };
        match s {
            Shape::Box(b, r) => {
                if r > 0. {
                    canvas.draw_round_rect(env, b.l, b.t, b.r, b.b, r, r, p)?;
                } else {
                    canvas.draw_rect(env, b.l, b.t, b.r, b.b, p)?;
                }
            }
            Shape::Circle(x, y, r) => canvas.draw_circle(env, x, y, r, p)?,
            Shape::Line(x, y, u, v) => canvas.draw_line(env, x, y, u, v, p)?,
            Shape::Path(_) => canvas.draw_path(env, &self.path, p)?,
            Shape::Dots(points) => {
                if self.points.as_ref().is_none_or(|(old, _)| old != points) {
                    let data = env.new_float_array(points.len())?;
                    data.set_region(env, 0, points)?;
                    self.points = Some((points.to_vec(), env.new_global_ref(data)?));
                }
                canvas.draw_points(env, &self.points.as_ref().unwrap().1, p)?;
            }
        }
        if matches!(ink, Ink::Linear(..) | Ink::Radial(..)) {
            let shader = self.normal.set_shader(env, Shader::null())?;
            env.delete_local_ref(shader);
        }
        Ok(())
    }
}

pub struct Frame<'a, 'local> {
    pub env: &'a mut Env<'local>,
    pub canvas: Option<&'a Canvas<'local>>,
    pub pens: &'a mut Pens,
    pub images: &'a mut Cache,
    pub failed: bool,
}
impl Frame<'_, '_> {
    fn op(&mut self, op: Op<'_>) -> Result<()> {
        let Some(c) = self.canvas else {
            return Ok(());
        };
        let (p, env) = (&mut self.pens, &mut *self.env);
        match op {
            Op::Save => {
                c.save(env)?;
            }
            Op::Layer(b, a) => {
                c.save_layer_alpha(env, b.l, b.t, b.r, b.b, a as i32)?;
            }
            Op::Restore => c.restore(env)?,
            Op::Translate(x, y) => c.translate(env, x, y)?,
            Op::Scale(x, y) => c.scale(env, x, y)?,
            Op::Rotate(a) => c.rotate(env, a)?,
            Op::Clip(Shape::Box(b, r)) if r <= 0. => {
                c.clip_rect(env, b.l, b.t, b.r, b.b)?;
            }
            Op::Clip(s) => {
                p.shape(env, s)?;
                c.clip_path(env, &p.path)?;
            }
            Op::Draw(shape, ink) => p.stroke(env, c, shape, ink)?,
            Op::Text(s, x, y, size, color, weight, align) => {
                p.style(env, weight, size)?;
                if p.alignment != Some(align) {
                    p.text.set_text_align(env, &p.aligns[align as usize])?;
                    p.alignment = Some(align);
                }
                p.text.set_color(env, color as i32)?;
                let text = env.new_string(s)?;
                c.draw_text(env, &text, x, y, &p.text)?;
                env.delete_local_ref(text);
            }
            Op::Image(image, rect, tint) => {
                if let Some(texture) = self.images.get(image) {
                    p.dst.set(env, rect.l, rect.t, rect.r, rect.b)?;
                    p.normal.set_color(env, tint as i32)?;
                    c.draw_bitmap(env, &texture.bitmap, BoxI::null(), &p.dst, &p.normal)?;
                }
            }
        }
        Ok(())
    }
}
impl Pens {
    fn measure_text(&mut self, env: &mut Env, s: &str, size: f32, weight: Weight) -> Result<f32> {
        self.style(env, weight, size)?;
        let text = env.new_string(s)?;
        let w = self.text.measure_text(env, &text)?;
        env.delete_local_ref(text);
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
            match self.pens.measure_text(self.env, s, size, weight) {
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
        let texture = if self.canvas.is_some() {
            self.images.get(image)
        } else {
            self.images.peek(image)
        };
        texture.map(|t| t.size)
    }
}

use super::*;
use crate::launcher::{
    interaction::Hit,
    layout::{Panel, Rect},
    palette::*,
};

#[derive(Clone, Copy)]
pub struct TextStyle {
    pub size: f32,
    pub color: Color,
    pub weight: Weight,
    pub align: Align,
}
impl TextStyle {
    pub fn new(size: f32, color: Color, weight: Weight, align: Align) -> Self {
        Self {
            size,
            color,
            weight,
            align,
        }
    }
    pub fn bold(size: f32, color: Color, align: Align) -> Self {
        Self::new(size, color, Weight::Bold, align)
    }
}
pub struct Draw<'a> {
    pub panel: Panel,
    pub p: &'static Palette,
    pub tree: Tree,
    pub next_frame: Option<u32>,
    pub now: i64,
    pub motion: bool,
    /// A covered layer keeps its selection for Back, but has no visible cursor.
    pub(crate) show_focus: bool,
    pub(crate) controller: bool,
    pub(crate) editing: Option<usize>,
    pub(crate) previous_focus: Option<FocusSlide>,
    pub(crate) slide: Option<FocusSlide>,
    pub painter: &'a mut dyn Painter,
}
impl<'a> Draw<'a> {
    pub fn new(
        painter: &'a mut dyn Painter,
        panel: Panel,
        p: &'static Palette,
        now: i64,
        motion: bool,
    ) -> Self {
        Self {
            panel,
            p,
            tree: Tree::default(),
            next_frame: None,
            now,
            motion,
            show_focus: true,
            controller: true,
            editing: None,
            previous_focus: None,
            slide: None,
            painter,
        }
    }
    pub fn foreground(&self, selected: bool, normal: Color) -> Color {
        if selected && self.show_focus {
            WHITE
        } else {
            normal
        }
    }
    pub(crate) fn slide_focus(&mut self, hit: Hit, target: Rect) -> Rect {
        if !self.motion || !self.show_focus {
            return target;
        }
        let slide = FocusSlide::next(self.previous_focus, hit, target, self.now);
        if slide.shown() != target {
            self.animate();
        }
        self.slide = Some(slide);
        slide.shown()
    }
    pub fn animate(&mut self) {
        if self.motion {
            self.after(0);
        }
    }
    pub fn after(&mut self, ms: u32) {
        self.next_frame = Some(self.next_frame.map_or(ms, |t| t.min(ms)));
    }
    pub fn node(&mut self, mut node: Node) -> usize {
        node.rect = node.rect.intersection(self.panel.screen());
        let index = self.tree.nodes.len();
        if node.rect.valid() {
            self.tree.nodes.push(node);
        }
        index
    }
    pub fn paint(&mut self, s: Shape, ink: Ink) {
        self.painter.draw(Op::Draw(s, ink));
    }
    pub fn fill(&mut self, rect: Rect, color: Color) {
        self.round(rect, 0., color);
    }
    pub fn round(&mut self, rect: Rect, r: f32, color: Color) {
        self.paint(Shape::Box(rect, r), Ink::Solid(color));
    }
    pub fn edge(&mut self, rect: Rect, r: f32, color: Color, width: f32) {
        self.paint(Shape::Box(rect, r), Ink::Stroke(color, width));
    }
    pub fn line(&mut self, x: f32, y: f32, x2: f32, y2: f32, color: Color, width: f32) {
        self.paint(Shape::Line(x, y, x2, y2), Ink::Stroke(color, width));
    }
    pub fn gradient(&mut self, rect: Rect, r: f32, colors: &[Color]) {
        self.paint(
            Shape::Box(rect, r),
            Ink::Linear(0., rect.t, 0., rect.b, colors),
        );
    }
    pub fn circle(&mut self, x: f32, y: f32, r: f32, color: Color) {
        self.paint(Shape::Circle(x, y, r), Ink::Solid(color));
    }
    pub fn ring(&mut self, x: f32, y: f32, r: f32, color: Color, width: f32) {
        self.paint(Shape::Circle(x, y, r), Ink::Stroke(color, width));
    }
    pub fn glow(&mut self, x: f32, y: f32, r: f32, color: Color) {
        self.paint(
            Shape::Circle(x, y, r),
            Ink::Radial(x, y, r, &[color, alpha(color, 0)]),
        );
    }
    pub fn path(&mut self, points: &[Point], ink: Ink) {
        self.paint(Shape::Path(points), ink);
    }
    pub fn clip(&mut self, r: Rect, radius: f32) {
        self.painter.draw(Op::Clip(Shape::Box(r, radius)));
    }
    pub fn save(&mut self) {
        self.painter.draw(Op::Save);
    }
    pub fn layer(&mut self, r: Rect, a: u8) {
        self.painter.draw(Op::Layer(r, a));
    }
    pub fn restore(&mut self) {
        self.painter.draw(Op::Restore);
    }
    /// Only a stationary page publishes touch and accessibility targets.
    pub fn sliding_pages(
        &mut self,
        swipe: &crate::launcher::interaction::Swipe,
        current: usize,
        count: usize,
        mut paint: impl FnMut(&mut Self, usize),
    ) {
        for (i, x) in swipe.visible(current, count, self.panel.w) {
            let nodes = self.tree.nodes.len();
            self.save();
            self.translate(x, 0.);
            paint(self, i);
            self.restore();
            // The paint transform does not move virtual controls. A tap
            // that starts mid-turn must not activate the destination page.
            if i != current || !swipe.settled() {
                self.tree.nodes.truncate(nodes);
            }
        }
    }
    pub fn translate(&mut self, x: f32, y: f32) {
        self.painter.draw(Op::Translate(x, y));
    }
    pub fn scale(&mut self, s: f32) {
        self.painter.draw(Op::Scale(s, s));
    }
    pub fn rotate(&mut self, a: f32) {
        self.painter.draw(Op::Rotate(a));
    }
    pub fn local(&mut self, x: f32, y: f32, s: f32) {
        self.save();
        self.translate(x, y);
        self.scale(s);
    }
    pub fn image(&mut self, img: &Image, rect: Rect, tint: Color) {
        self.painter.draw(Op::Image(img, rect, tint));
    }
    pub fn clipped_image(&mut self, img: &Image, rect: Rect, shape: Shape) {
        self.painter.draw(Op::ClippedImage(img, rect, shape));
    }
    pub fn glyph(&mut self, name: &str, x: f32, y: f32, size: f32, tint: Color) {
        if !name.is_empty() {
            self.image(&Image::Glyph(name.into()), Rect::square(x, y, size), tint);
        }
    }
    pub(in crate::launcher::view) fn with_palette(
        &mut self,
        palette: &'static Palette,
        draw: impl FnOnce(&mut Self),
    ) {
        let original = std::mem::replace(&mut self.p, palette);
        draw(self);
        self.p = original;
    }
    pub fn request_image(&mut self, img: &Image) -> Option<Size> {
        self.painter.request(img)
    }
    // A pending decode is not a failure. Request the next source only if
    // the preceding one actually failed, including embedded and fallback art.
    pub(in crate::launcher::view) fn first_image(
        &mut self,
        sources: impl IntoIterator<Item = Image>,
    ) -> Option<(Image, Size)> {
        for image in sources {
            if let Some(size) = self.request_image(&image) {
                return Some((image, size));
            }
            if !self.painter.failed(&image) {
                break;
            }
        }
        None
    }
    pub fn contain(&mut self, img: &Image, rect: Rect) -> bool {
        if let Some(size) = self.request_image(img) {
            self.image(img, rect.fit(size.w, size.h), WHITE);
            true
        } else {
            false
        }
    }
    pub fn cover(&mut self, img: &Image, rect: Rect, radius: f32) -> bool {
        if let Some(s) = self.request_image(img) {
            let dst = rect.cover(s.w, s.h, s.focus);
            if radius > 0. {
                self.clipped_image(img, dst, Shape::Box(rect, radius));
            } else {
                self.save();
                self.clip(rect, 0.);
                self.image(img, dst, WHITE);
                self.restore();
            }
            true
        } else {
            false
        }
    }

    pub fn label(&mut self, s: &str, (x, y): (f32, f32), style: TextStyle) {
        let TextStyle {
            size,
            color,
            weight,
            align,
        } = style;
        if size > 0. && !s.is_empty() {
            self.painter
                .draw(Op::Text(s, x, y, size, color, weight, align));
        }
    }
    pub fn center(&mut self, s: &str, x: f32, y: f32, size: f32, color: Color) {
        self.label(s, (x, y), TextStyle::bold(size, color, Align::Center));
    }
    pub fn fit(&mut self, s: &str, at: (f32, f32), mut style: TextStyle, max: f32) {
        let minimum = style.size * 0.72;
        while style.size > minimum {
            let width = self.measure(s, style.size, style.weight);
            if width <= max {
                return self.label(s, at, style);
            }
            // Recheck after scaling. Rounded glyph widths can still overshoot the edge.
            style.size = (style.size * max.floor() / width)
                .min(style.size - 1.)
                .max(minimum);
        }
        let s = self.ellipsis(s, max, minimum, style.weight);
        self.label(&s, at, style);
    }
}

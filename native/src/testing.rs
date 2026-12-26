//! A framework-free display for exercising the production render and input
//! paths with host tests. Android instrumentation separately checks the pixels,
//! window routing and actual AccessibilityNodeInfo instances.
use crate::{
    launcher::home::Home,
    library::{
        catalog::Platform,
        entry::{Component, Entry},
        scan::Scan,
    },
    ui::*,
};
use std::sync::Arc;

pub fn example(systems: usize, games: usize, apps: usize) -> Scan {
    let mut data = Scan::default();
    for i in 0..systems {
        let id = format!("sys{i}");
        let sys = Arc::new(Platform::new(&id, &format!("System {i}"), &id, ".bin"));
        for j in 0..games {
            let path = format!("{} game {j:03}.bin", (b'A' + (j % 26) as u8) as char);
            data.games.push(Entry::game(
                sys.clone(),
                path.as_str().into(),
                &path,
                Default::default(),
            ));
        }
        data.systems.push(sys);
    }
    for i in 0..apps {
        let app = Component::parse(&format!("net.example.app{i}/.Main")).unwrap();
        data.apps.push(Entry::application(app, format!("App {i}")));
    }
    data
}
pub fn screen(width: i32, height: i32) -> Metrics {
    Metrics {
        width,
        height,
        dpi: 400,
        ..Default::default()
    }
}
pub fn empty_home() -> Home {
    Home::new(
        "town.aly.kirakira".into(),
        Default::default(),
        Default::default(),
        Default::default(),
    )
}

pub fn home(dual: bool) -> Home {
    let mut h = empty_home();
    h.now = 15800;
    h.hw.time = "11:58 PM".into();
    h.hw.date = "Wed, Dec 23".into();
    h.attach([screen(1920, 1080), screen(1280, 960)], dual);
    h.install(example(7, 16, 31), Default::default());
    h
}
pub fn set_playing(h: &mut Home, title: Option<&str>) {
    let mut running = crate::sessions::now::Status::default();
    if let Some(title) = title
        && let Some(key) = h.b.app_keys().first()
    {
        running.title = title.into();
        running.suspended.insert(key.clone());
    }
    h.set_running(running);
}

#[derive(Default)]
pub struct Canvas {
    depth: usize,
    pub cover_size: Option<Size>,
    pub images: Vec<(Image, Rect)>,
    pub gradients: Vec<Rect>,
    pub fills: Vec<(Rect, Color)>,
    pub labels: Vec<String>,
}
impl Painter for Canvas {
    fn draw(&mut self, op: Op) {
        match op {
            Op::Save | Op::Layer(..) => self.depth += 1,
            Op::Restore => {
                self.depth = self
                    .depth
                    .checked_sub(1)
                    .expect("Unbalanced display operations")
            }
            Op::Image(i, r, _) | Op::ClippedImage(i, r, _) => {
                assert!(r.valid(), "{i:?} {r:?}");
                self.images.push((i.clone(), r));
            }
            Op::Draw(Shape::Box(rect, _), Ink::Solid(color)) => self.fills.push((rect, color)),
            Op::Draw(Shape::Box(rect, _), Ink::Linear(..)) => self.gradients.push(rect),
            Op::Text(s, x, y, size, _, _, _) => {
                assert!(
                    x.is_finite() && y.is_finite() && size > 0.,
                    "{s} {x} {y} {size}"
                );
                self.labels.push(s.to_owned());
            }
            Op::Scale(x, y) => assert!(x.is_finite() && y.is_finite() && x >= 0. && y >= 0.),
            _ => {}
        }
    }
    fn measure(&mut self, s: &str, size: f32, _: Weight) -> f32 {
        // A scaled label can round up past a fractional layout edge on Android.
        (s.chars().count() as f32 * size * 0.55).ceil()
    }
    fn request(&mut self, image: &Image) -> Option<Size> {
        if matches!(image, Image::Cover(..) | Image::EmbeddedCover(..))
            && let Some(size) = self.cover_size
        {
            return Some(size);
        }
        Some(Size::new(512, 512))
    }
}
pub fn render(panel: Panel, p: &'static Palette, now: i64, draw: impl FnOnce(&mut Draw)) -> Tree {
    let mut painter = Canvas::default();
    let mut d = Draw::new(&mut painter, panel, p, now, true);
    draw(&mut d);
    let editing = d.editing.is_some();
    let tree = d.tree;
    assert_eq!(painter.depth, 0);
    let mut marks = painter.fills.iter().filter(|(_, color)| *color == p.focus);
    if editing {
        assert!(tree.active().is_none(), "focus behind the native editor");
        assert!(marks.next().is_some(), "native field needs visible focus");
    } else if let Some(node) = tree.active() {
        let (r, _) = marks
            .next()
            .unwrap_or_else(|| panic!("Missing focus for {node:?}"));
        // A slider's touch target starts at the rounded midpoint of its row.
        assert!(
            node.rect.inset(-0.5).contains(r.x(), r.y()),
            "misplaced focus {r:?} for {node:?}"
        );
    }
    assert_eq!(marks.next(), None, "extra focus surface");
    for (i, n) in tree.nodes.iter().enumerate() {
        assert!(
            n.rect.valid() && n.rect == n.rect.intersection(panel.screen()),
            "{n:?}"
        );
        if let Some(j) = n.parent {
            assert!(j < i);
        }
    }
    tree
}
pub fn tree(h: &mut Home, slot: usize) -> Tree {
    render(h.panels[slot], h.palette(), h.now, |d| {
        crate::ui::home::library_screen(d, h, slot)
    })
}

// Observe only the calling test thread, even when the harness runs tests in parallel.
mod allocations {
    use std::alloc::{GlobalAlloc, Layout, System};
    use std::cell::Cell;

    thread_local! {
        static LARGEST: Cell<usize> = const { Cell::new(0) };
    }

    #[global_allocator]
    static ALLOCATOR: Tracking = Tracking;
    struct Tracking;

    // SAFETY: The counter uses no heap storage. All requests go to System
    // with the caller's original pointer and layout.
    unsafe impl GlobalAlloc for Tracking {
        unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
            let _ = LARGEST.try_with(|n| n.set(n.get().max(layout.size())));
            unsafe { System.alloc(layout) }
        }

        unsafe fn dealloc(&self, ptr: *mut u8, layout: Layout) {
            unsafe { System.dealloc(ptr, layout) }
        }
    }

    pub fn largest_allocation(run: impl FnOnce()) -> usize {
        LARGEST.set(0);
        run();
        LARGEST.get()
    }
}
pub use allocations::largest_allocation;

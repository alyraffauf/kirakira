//! The Linux handheld frontend, packaged as a NextUI pak. It runs the same
//! Home, pages and sheets as Android, drawn in software on the framebuffer.
//! Games start through NextUI's own emulator paks, one at a time.
mod display;
mod images;
mod input;
mod layers;
mod nextui;
mod paint;
mod pixels;
mod status;
mod text;

use crate::{
    device::Hardware,
    input::{Key, Pad, Step},
    launcher::{
        home::{Cue, Home, Route},
        pages::{Link, Output, Page, Pages},
        panels::{self, Command, ResultAction, Sheets},
    },
    library::{files, prefs::Prefs, storage::Storage},
    sessions::history::Tracker,
    ui::{Draw, FocusSlide, Metrics, ScreenId, home, screen_id},
};
use anyhow::{Context, Result};
use serde_json::{Map, Value};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    process::ExitCode,
    time::{Instant, SystemTime, UNIX_EPOCH},
};
use tiny_skia::Pixmap;

const APPLICATION: &str = "town.aly.kirakira";
/// Refresh the clock, battery and Wi-Fi this often while idle.
const STATUS_MS: i64 = 15_000;

fn env(name: &str) -> Option<String> {
    std::env::var(name).ok().filter(|v| !v.is_empty())
}
fn wall() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_millis() as i64
}

/// NextUI's launch loop exports SDCARD_PATH, PLATFORM and USERDATA_PATH.
/// The KIRAKIRA_ variables point a host check at fixtures instead.
struct Config {
    card: nextui::Card,
    data: PathBuf,
    assets: PathBuf,
    display: PathBuf,
    size: (u32, u32),
    input: Vec<PathBuf>,
    sys: PathBuf,
}
impl Config {
    fn read() -> Self {
        let root = PathBuf::from(env("SDCARD_PATH").unwrap_or_else(|| "/mnt/SDCARD".into()));
        let platform = env("PLATFORM").unwrap_or_else(|| "tg5040".into());
        let data = env("KIRAKIRA_DATA").map(PathBuf::from).unwrap_or_else(|| {
            env("USERDATA_PATH")
                .map(PathBuf::from)
                .unwrap_or_else(|| root.join(".userdata").join(&platform))
                .join("KiraKira")
        });
        let assets = env("KIRAKIRA_ASSETS")
            .map(PathBuf::from)
            .unwrap_or_else(|| {
                std::env::current_exe()
                    .ok()
                    .and_then(|p| Some(p.parent()?.join("assets")))
                    .unwrap_or_else(|| "assets".into())
            });
        let size = env("KIRAKIRA_SIZE")
            .and_then(|s| {
                let (w, h) = s.split_once('x')?;
                Some((w.parse().ok()?, h.parse().ok()?))
            })
            .unwrap_or((1024, 768));
        Self {
            card: nextui::Card { root, platform },
            data,
            assets,
            display: env("KIRAKIRA_DISPLAY")
                .unwrap_or_else(|| "/dev/fb0".into())
                .into(),
            size,
            input: env("KIRAKIRA_INPUT")
                .map(|s| s.split(':').map(PathBuf::from).collect())
                .unwrap_or_default(),
            sys: env("KIRAKIRA_SYS").unwrap_or_else(|| "/sys".into()).into(),
        }
    }
}

/// A pipe that wakes the event loop when a decode finishes.
struct Wake {
    read: i32,
    write: i32,
}
impl Wake {
    fn new() -> Result<Self> {
        let mut fds = [0; 2];
        // SAFETY: pipe fills both descriptors on success.
        anyhow::ensure!(unsafe { libc::pipe(fds.as_mut_ptr()) } == 0, "No wake pipe");
        for fd in fds {
            // SAFETY: Both are fds pipe just opened. Neither end may block
            // the event loop or a worker, and emulators must not inherit them.
            unsafe {
                libc::fcntl(fd, libc::F_SETFL, libc::O_NONBLOCK);
                libc::fcntl(fd, libc::F_SETFD, libc::FD_CLOEXEC);
            }
        }
        Ok(Self {
            read: fds[0],
            write: fds[1],
        })
    }
    fn notifier(&self) -> impl Fn() + Send + Sync + 'static {
        let fd = self.write;
        // SAFETY: The pipe lives as long as the process. A full pipe
        // already guarantees a wake, so a failed write is harmless.
        move || unsafe {
            libc::write(fd, [1u8].as_ptr().cast(), 1);
        }
    }
    fn drain(&self) {
        let mut buf = [0u8; 64];
        // SAFETY: Reads into a local buffer from a nonblocking pipe.
        while unsafe { libc::read(self.read, buf.as_mut_ptr().cast(), buf.len()) } > 0 {}
    }
}

struct App {
    h: Home,
    pages: Pages,
    sheets: Sheets,
    card: nextui::Card,
    emulators: HashMap<String, PathBuf>,
    images: images::Images,
    glyphs: text::Glyphs,
    frame: Pixmap,
    layers: layers::Layers,
    display: display::Display,
    input: input::Input,
    wake: Wake,
    pad: Pad,
    tracker: Tracker,
    prefs_file: PathBuf,
    saved: Map<String, Value>,
    sys: PathBuf,
    started: Instant,
    focus: Option<(ScreenId, FocusSlide)>,
    dirty: bool,
    due: Option<i64>,
    status_at: i64,
    trace: bool,
    launches: u64,
    display_path: PathBuf,
    quit: bool,
}

pub fn main() -> ExitCode {
    match run() {
        Ok(()) => ExitCode::SUCCESS,
        Err(e) => {
            eprintln!("KiraKira: {e:#}");
            ExitCode::FAILURE
        }
    }
}
fn run() -> Result<()> {
    let config = Config::read();
    let mut app = App::new(config)?;
    app.rescan();
    while !app.quit {
        app.step();
    }
    app.save_prefs();
    Ok(())
}

impl App {
    fn new(config: Config) -> Result<Self> {
        std::fs::create_dir_all(&config.data)
            .with_context(|| format!("Creating {}", config.data.display()))?;
        let prefs_file = config.data.join("prefs.json");
        let saved = load_prefs(&prefs_file)?;
        let display = display::Display::open(&config.display, config.size)?;
        let (width, height) = display.size();
        let frame = Pixmap::new(width, height).context("Empty display")?;
        let font = std::fs::read(config.assets.join("nunito.ttf"))
            .with_context(|| format!("Reading fonts in {}", config.assets.display()))?;
        let glyphs = text::Glyphs::new(text::Fonts::load(font)?);
        let wake = Wake::new()?;
        let cache = config.data.join("cache");
        let sources = images::Sources {
            assets: config.assets,
            cache: cache.clone(),
        };
        let images = images::Images::new(sources, 2, wake.notifier());
        let storage = Storage {
            private: config.data.clone(),
            cache,
            ..Default::default()
        };
        let mut prefs = Prefs::new(saved.clone());
        let tracker = Tracker::restore(&mut prefs, 0);
        let hw = Hardware {
            file_access: true,
            ..Default::default()
        };
        let mut h = Home::new(APPLICATION.into(), prefs, storage, hw);
        h.version = env!("CARGO_PKG_VERSION").into();
        let screen = Metrics {
            width: width as i32,
            height: height as i32,
            ..Default::default()
        };
        h.attach([screen, Metrics::default()], false);
        let mut app = Self {
            h,
            pages: Pages::default(),
            sheets: Sheets::default(),
            card: config.card,
            emulators: HashMap::new(),
            images,
            glyphs,
            frame,
            layers: layers::Layers::default(),
            display,
            input: input::Input::open(config.input),
            wake,
            pad: Pad::default(),
            tracker,
            prefs_file,
            saved,
            sys: config.sys,
            started: Instant::now(),
            focus: None,
            dirty: true,
            due: None,
            status_at: 0,
            trace: env("KIRAKIRA_TRACE").is_some(),
            launches: 0,
            display_path: config.display,
            quit: false,
        };
        app.refresh_status();
        Ok(app)
    }
    fn now(&self) -> i64 {
        self.started.elapsed().as_millis() as i64 + 1
    }
    fn refresh_status(&mut self) {
        status::refresh(&mut self.h.hw, &self.sys, wall() / 1000);
        self.status_at = self.now();
    }
    fn rescan(&mut self) {
        let library = self.card.scan();
        self.emulators = library.emulators;
        self.h.install(library.scan, Default::default());
        self.layers.mark_foreground_dirty();
        self.dirty = true;
    }
    /// Wait for input, a decode or the next animation frame, then draw.
    fn step(&mut self) {
        let now = self.now();
        let deadlines = [self.due, self.pad.next(), Some(self.status_at + STATUS_MS)];
        let next = deadlines
            .into_iter()
            .flatten()
            .min()
            .unwrap_or(now + STATUS_MS);
        let timeout = if self.dirty {
            0
        } else {
            (next - now).clamp(0, STATUS_MS) as i32
        };
        let started = self.started;
        let (events, woke) = self.input.wait(self.wake.read, timeout, move || {
            started.elapsed().as_millis() as i64 + 1
        });
        if woke {
            self.wake.drain();
        }
        // A controller removed while held must not keep repeating.
        self.pad.retain_devices(&self.input.ids());
        if self.images.collect() {
            self.layers.mark_foreground_dirty();
            self.dirty = true;
        }
        // Presses queued before a game started belong to that game.
        let launches = self.launches;
        for event in events {
            if self.quit || self.launches != launches {
                break;
            }
            self.event(event);
        }
        let now = self.now();
        let mut steps = vec![];
        self.pad.tick(now, &mut steps);
        self.steps(steps);
        if now >= self.status_at + STATUS_MS {
            let before = self.h.hw.clone();
            self.refresh_status();
            if before != self.h.hw {
                self.layers.mark_foreground_dirty();
                self.dirty = true;
            }
        }
        if self.dirty || self.due.is_some_and(|t| now >= t) {
            self.render();
        }
        self.save_prefs();
    }
    fn event(&mut self, event: input::Event) {
        match event {
            input::Event::Key {
                code,
                down,
                repeat,
                device,
            } => {
                let k = Key::from_code(code, self.h.prefs.flag("swapAB", false));
                if !down || matches!(k, Key::Other(_)) {
                    return;
                }
                if self.pad.key(k, device, self.now(), repeat) {
                    self.steps(vec![Step::Key(k, repeat)]);
                }
            }
            input::Event::Axes(axes) => {
                let mut steps = vec![];
                self.pad.axes(axes, &mut steps);
                self.steps(steps);
            }
        }
    }
    fn steps(&mut self, steps: Vec<Step>) {
        for step in steps {
            match step {
                Step::Key(k, repeat) => self.key(k, repeat),
                Step::Jump(delta, _) => self.jump(delta),
            }
            self.pad.dispatched(step, self.now());
        }
    }
    fn key(&mut self, k: Key, repeat: bool) {
        self.h.now = self.now();
        self.h.focus.touch_at = None;
        self.layers.mark_foreground_dirty();
        self.dirty = true;
        if self.sheets.open() {
            let result = self.sheets.key(&mut self.h, k);
            self.handle(result);
        } else if self.pages.open() {
            let output = self.pages.key(&mut self.h, k);
            self.page_action(output);
        } else {
            let route = self.h.key(k, repeat);
            self.route(route);
        }
    }
    fn jump(&mut self, delta: i32) {
        self.h.now = self.now();
        self.layers.mark_foreground_dirty();
        self.dirty = true;
        if self.sheets.open() {
            self.key(if delta > 0 { Key::Down } else { Key::Up }, false);
        } else if self.pages.open() {
            self.pages.scroll(&mut self.h, delta);
        } else {
            self.h.jump(None, delta);
        }
    }
    fn route(&mut self, route: Option<Route>) {
        let route = route.and_then(|route| self.sheets.route(&mut self.h, route));
        if self.sheets.open() {
            self.pad.reset();
        }
        let Some(route) = route else {
            return;
        };
        match route {
            Route::Finish => self.quit = true,
            Route::Launch(key) => self.launch(&key),
            Route::Menu => self.enter(Page::Menu),
            Route::Preference(section) => self.enter(section.into()),
            Route::SystemFolders => self.enter(Page::Folders),
            Route::Scan => self.rescan(),
            // One display, no Android apps, accounts or other activities.
            Route::Swap | Route::Playing | Route::Access | Route::Choose | Route::AppInfo(_) => {
                self.h.sound(Cue::Bump, 0)
            }
            Route::Quick
            | Route::Search
            | Route::Details
            | Route::Organize
            | Route::Move
            | Route::Density => {}
        }
    }
    fn enter(&mut self, page: Page) {
        self.pad.reset();
        self.pages.enter(&mut self.h, page);
    }
    fn page_action(&mut self, out: Option<Output>) {
        match out {
            Some(Output::Route(route)) => self.route(Some(route)),
            Some(Output::Link(Link::Prompt(request))) => self.sheets.prompt(&mut self.h, request),
            Some(Output::Link(Link::Activity)) => {
                let sheet = panels::sessions::activity(&self.h, status::offset_minutes);
                self.sheets.push(&mut self.h, sheet);
            }
            // The remaining links open Android settings, accounts or files.
            Some(Output::Link(_)) => self.h.sound(Cue::Bump, 0),
            None => {}
        }
    }
    fn handle(&mut self, action: ResultAction) {
        use Command::*;
        match action {
            ResultAction::Command(command, key) => match command {
                Back => self.sheets.back(&mut self.h),
                Search(a) => {
                    let result = panels::search::apply(&mut self.sheets, &mut self.h, a);
                    if !self.sheets.open() {
                        self.pages.close();
                    }
                    self.handle(result);
                }
                Route(route) => {
                    use crate::launcher::home::Route::{AppInfo, Details};
                    if !matches!(route, Details | AppInfo(_)) {
                        self.sheets.clear();
                        self.pages.close();
                    }
                    self.route(Some(route));
                }
                ToggleFavorite | MoveTo(_) | Reorder | ReplaceTray(_) | MoveTray(_) | Move
                | Hide | Rename | NewFolder(_) | DeleteFolder(_) | Remove | CustomArt
                | FolderArt | SetArt(_) | Emulator | Player(_) | Mode | SetMode(_) | Options
                | Gallery(_) => {
                    let result = panels::items::edit(&mut self.sheets, &mut self.h, command, &key);
                    self.handle(result);
                }
                LaunchAgain => self.launch(&key),
                Activity(key) => match self.h.b.entry(&key) {
                    Some(e) => {
                        let sheet = if e.rom().is_some() {
                            panels::items::details(&self.h, e)
                        } else {
                            panels::items::organize(&self.h, e)
                        };
                        self.sheets.push(&mut self.h, sheet);
                    }
                    None => self.h.sound(Cue::Bump, 0),
                },
                _ => self.h.sound(Cue::Bump, 0),
            },
            ResultAction::Notice(text) => eprintln!("KiraKira: {text}"),
            ResultAction::Edit(_) | ResultAction::Changed | ResultAction::Ignored => {}
        }
    }
    /// Run the emulator pak in the foreground, as NextUI does, and come back
    /// to the same tile when it exits.
    fn launch(&mut self, key: &str) {
        let Some(entry) = self.h.b.entry(key).filter(|e| !e.folder()).cloned() else {
            return;
        };
        let (Some(rom), Some(launch)) = (
            entry.rom(),
            entry
                .system()
                .and_then(|s| self.emulators.get(&s.id))
                .cloned(),
        ) else {
            self.h.sound(Cue::Bump, 0);
            return;
        };
        self.sheets.clear();
        self.pages.close();
        self.launches += 1;
        let started = self.now();
        let session = self
            .tracker
            .begin(&mut self.h.prefs, &entry, started, wall(), 0);
        self.save_prefs();
        self.input.close();
        // The emulator needs the memory more than our textures or layer caches do.
        self.images.clear();
        self.layers.clear();
        let rom = nextui::prepare(rom);
        // NextUI ignores a pak's exit status, and so do we. Only a pak
        // that never ran is left out of the history.
        let status = std::process::Command::new("/bin/sh")
            .arg(&launch)
            .arg(&rom)
            .status();
        self.input.reopen();
        self.pad.reset();
        self.reopen_display();
        if let Err(e) = status {
            eprintln!("KiraKira: Could not start {}: {e}", launch.display());
            self.tracker.cancel(&mut self.h.prefs);
            self.h.sound(Cue::Bump, 0);
            self.dirty = true;
            return;
        }
        self.h.prefs.set(format!("play/{key}"), wall());
        let ended = self.now();
        self.tracker
            .finish(&mut self.h.prefs, Some(session), ended, wall(), false);
        if let Some(e) = self.h.b.entry_mut(key) {
            e.refresh_stats(&self.h.prefs);
            self.h.b.rebuild();
        }
        self.refresh_status();
        self.focus = None;
        self.dirty = true;
    }
    /// An emulator may change the display mode or flip pages.
    fn reopen_display(&mut self) {
        let size = (self.frame.width(), self.frame.height());
        match display::Display::open(&self.display_path, size) {
            Ok(display) => self.display = display,
            Err(e) => eprintln!("KiraKira: {e:#}"),
        }
        let (w, h) = self.display.size();
        if (w, h) != size
            && let Some(frame) = Pixmap::new(w, h)
        {
            self.frame = frame;
            self.layers.clear();
            let screen = Metrics {
                width: w as i32,
                height: h as i32,
                ..Default::default()
            };
            self.h.attach([screen, Metrics::default()], false);
        }
    }
    fn render(&mut self) {
        let time = self.now();
        self.h.now = time;
        self.h.wall_time = wall();
        let screen = screen_id(&self.h, &self.sheets, &self.pages);
        let previous_focus = self.focus.filter(|(s, _)| *s == screen).map(|(_, f)| f);
        let (next, slide, dirty, should_present) = if !self.pages.open() && !self.sheets.open() {
            let res = self.layers.render_library(
                &mut self.frame,
                &mut self.h,
                &mut self.glyphs,
                &mut self.images,
                time,
                screen,
                previous_focus,
            );
            (res.next_frame, res.slide, res.dirty, res.present)
        } else {
            self.layers.mark_frame_unsynced();
            let covers = self.sheets.covers_display(&self.h, 0);
            if covers {
                self.frame.fill(tiny_skia::Color::BLACK);
            }
            let panel = self.h.panels[0];
            let palette = self.h.palette();
            let motion = self.h.hw.motion;
            let mut canvas =
                paint::Canvas::new(&mut self.frame, Some(&mut self.glyphs), &mut self.images);
            let mut draw = Draw::new(&mut canvas, panel, palette, time, motion);
            draw.show_focus = !self.sheets.open();
            draw.previous_focus = previous_focus;
            draw.local(0., 0., panel.scale);
            if !covers {
                if self.pages.open() {
                    self.pages.draw(&mut self.h, &mut draw, 0);
                } else {
                    home::library_screen(&mut draw, &mut self.h, 0);
                }
            }
            draw.show_focus = true;
            self.sheets.draw(&self.h, &mut draw, 0);
            draw.restore();
            let (next, slide) = (draw.next_frame, draw.slide);
            drop(draw);
            debug_assert!(canvas.balanced());
            drop(canvas);
            (next, slide, Vec::new(), true)
        };
        self.focus = slide.map(|f| (screen, f));
        self.images.finish_frame();
        // Animations run at most at 60 Hz. A pending decode redraws on wake.
        self.due = next.map(|ms| time + i64::from(ms).max(16));
        self.dirty = false;
        let drawn = self.now();
        if should_present && let Err(e) = self.display.present(&self.frame, &dirty) {
            eprintln!("KiraKira: {e:#}");
        }
        if self.trace {
            let shown = self.now();
            eprintln!(
                "KiraKira: drew in {} ms, presented in {} ms",
                drawn - time,
                shown - drawn
            );
        }
    }
    fn save_prefs(&mut self) {
        let (saved, path) = (&mut self.saved, &self.prefs_file);
        let result = self.h.prefs.flush(|changes| {
            for (key, value) in changes {
                if value.is_null() {
                    saved.remove(*key);
                } else {
                    saved.insert((*key).to_owned(), (*value).clone());
                }
            }
            let bytes = serde_json::to_vec(&*saved)?;
            files::replace(path, &bytes)
        });
        if let Err(e) = result {
            eprintln!("KiraKira: Could not save settings: {e:#}");
        }
    }
}
/// Start fresh only without a file. A damaged file is set aside rather than
/// overwritten, so favorites and play history can still be recovered.
fn load_prefs(path: &Path) -> Result<Map<String, Value>> {
    let bytes = match std::fs::read(path) {
        Ok(bytes) => bytes,
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Ok(Map::new()),
        Err(e) => return Err(e).with_context(|| format!("Reading {}", path.display())),
    };
    match serde_json::from_slice(&bytes) {
        Ok(map) => Ok(map),
        Err(e) => {
            let aside = unique_damaged_path(path);
            std::fs::rename(path, &aside)
                .with_context(|| format!("Moving aside {}", path.display()))?;
            eprintln!(
                "KiraKira: Moved unreadable settings to {}: {e}",
                aside.display()
            );
            Ok(Map::new())
        }
    }
}
fn unique_damaged_path(path: &Path) -> PathBuf {
    let base = path.with_extension("json.damaged");
    if !base.exists() {
        return base;
    }
    for n in 1u32..=1000 {
        let candidate = path.with_extension(format!("json.damaged.{n}"));
        if !candidate.exists() {
            return candidate;
        }
    }
    path.with_extension(format!("json.damaged.{}", wall()))
}

//! Read Linux evdev devices and translate them to Android key codes, so the
//! shared Key and Pad logic sees the same input as on Android handhelds.
use crate::input::Axes;
use std::{
    collections::HashMap,
    fs::{File, OpenOptions},
    io::Read,
    os::{fd::AsRawFd, unix::fs::OpenOptionsExt},
    path::{Path, PathBuf},
};

const EV_SYN: u16 = 0;
const EV_KEY: u16 = 1;
const EV_ABS: u16 = 3;
const BTN_MISC: u16 = 0x100;
const BTN_JOYSTICK: u16 = 0x120;
const BTN_DPAD_UP: u16 = 0x220;
const BTN_DPAD_RIGHT: u16 = 0x223;
const KEY_MAX: u16 = 0x2ff;
const ABS_HAT0X: u16 = 0x10;
const ABS_HAT0Y: u16 = 0x11;
/// struct input_event, whose timeval is two longs on 64-bit kernels.
#[repr(C)]
#[derive(Clone, Copy)]
struct RawEvent {
    time: libc::timeval,
    kind: u16,
    code: u16,
    value: i32,
}
const EVENT: usize = std::mem::size_of::<RawEvent>();

/// What a device reported, already in Android's vocabulary.
#[derive(Debug, Clone, Copy)]
pub enum Event {
    Key {
        code: i32,
        down: bool,
        repeat: bool,
        device: i32,
    },
    Axes(Axes),
}

/// Android's Generic.kl for keyboards and standard Linux gamepads.
fn generic(code: u16) -> Option<i32> {
    Some(match code {
        1 => 111,                          // Esc
        14 => 67,                          // Backspace
        15 => 61,                          // Tab
        28 | 96 => 66,                     // Enter
        57 => 62,                          // Space
        103 => 19,                         // Up
        108 => 20,                         // Down
        105 => 21,                         // Left
        106 => 22,                         // Right
        104 => 92,                         // Page up
        109 => 93,                         // Page down
        139 => 82,                         // Menu
        2..=10 => 8 + i32::from(code - 2), // 1-9
        11 => 7,                           // 0
        16..=25 => b"qwertyuiop"[usize::from(code - 16)] as i32 - 68,
        30..=38 => b"asdfghjkl"[usize::from(code - 30)] as i32 - 68,
        44..=50 => b"zxcvbnm"[usize::from(code - 44)] as i32 - 68,
        0x130 => 96,  // South: BUTTON_A
        0x131 => 97,  // East: BUTTON_B
        0x132 => 98,  // C
        0x133 => 99,  // North: BUTTON_X
        0x134 => 100, // West: BUTTON_Y
        0x135 => 101, // Z
        0x136 => 102, // L1
        0x137 => 103, // R1
        0x138 => 104, // L2
        0x139 => 105, // R2
        0x13a => 109, // Select
        0x13b => 108, // Start
        0x13c => 110, // Mode
        0x13d => 106, // L3
        0x13e => 107, // R3
        _ => return None,
    })
}
/// NextUI's tg5040 table, by SDL joystick button index. SDL numbers the
/// buttons a device supports from BTN_JOYSTICK upward, then BTN_MISC.
const TRIMUI: [i32; 11] = [97, 96, 100, 99, 102, 103, 109, 108, 82, 106, 107];
fn sdl_order(supported: &[u16]) -> Vec<u16> {
    let mut codes: Vec<_> = supported
        .iter()
        .copied()
        .filter(|c| (BTN_JOYSTICK..KEY_MAX).contains(c))
        .collect();
    codes.extend(
        supported
            .iter()
            .filter(|&&c| (BTN_MISC..BTN_JOYSTICK).contains(&c)),
    );
    codes
}
fn trimui(supported: &[u16]) -> HashMap<u16, i32> {
    sdl_order(supported).into_iter().zip(TRIMUI).collect()
}

#[derive(Clone, Copy)]
struct Range {
    min: i32,
    max: i32,
}
impl Range {
    fn centered(self, v: i32) -> f32 {
        let mid = (self.min + self.max) as f32 / 2.;
        let half = ((self.max - self.min) as f32 / 2.).max(1.);
        ((v as f32 - mid) / half).clamp(-1., 1.)
    }
    fn unit(self, v: i32) -> f32 {
        ((v - self.min) as f32 / (self.max - self.min).max(1) as f32).clamp(0., 1.)
    }
}
struct Device {
    file: File,
    id: i32,
    buttons: HashMap<u16, i32>,
    ranges: HashMap<u16, Range>,
    axes: Axes,
    dpad: [bool; 4],
    moved: bool,
    pending: Vec<u8>,
}
fn ioc_read(nr: u64, size: usize) -> libc::c_ulong {
    ((2u64 << 30) | ((size as u64) << 16) | (u64::from(b'E') << 8) | nr) as libc::c_ulong
}
impl Device {
    fn open(path: &Path, id: i32) -> Option<Self> {
        let file = OpenOptions::new()
            .read(true)
            .custom_flags(libc::O_NONBLOCK)
            .open(path)
            .ok()?;
        let fd = file.as_raw_fd();
        let mut name = [0u8; 256];
        let mut keys = [0u8; KEY_MAX as usize / 8 + 1];
        // SAFETY: EVIOCGNAME and EVIOCGBIT write at most the given length.
        // A FIFO used by host checks rejects them and keeps the defaults.
        let evdev = unsafe {
            libc::ioctl(fd, ioc_read(0x06, name.len()) as _, name.as_mut_ptr()) >= 0
                && libc::ioctl(
                    fd,
                    ioc_read(0x20 + u64::from(EV_KEY), keys.len()) as _,
                    keys.as_mut_ptr(),
                ) >= 0
        };
        let supported: Vec<u16> = (0..KEY_MAX)
            .filter(|&c| keys[usize::from(c / 8)] & (1 << (c % 8)) != 0)
            .collect();
        let name = String::from_utf8_lossy(&name);
        let name = name.trim_end_matches('\0');
        if evdev && supported.is_empty() {
            return None;
        }
        let buttons = if name.to_ascii_uppercase().contains("TRIMUI") {
            trimui(&supported)
        } else {
            HashMap::new()
        };
        let mut ranges = HashMap::new();
        for code in [0, 1, 2, 3, 4, 5, 9, 10, ABS_HAT0X, ABS_HAT0Y] {
            let mut info = [0i32; 6];
            // SAFETY: EVIOCGABS fills one input_absinfo of six i32 values.
            let ok = evdev
                && unsafe {
                    libc::ioctl(
                        fd,
                        ioc_read(0x40 + u64::from(code), 24) as _,
                        info.as_mut_ptr(),
                    )
                } >= 0;
            let range = if ok && info[2] > info[1] {
                Range {
                    min: info[1],
                    max: info[2],
                }
            } else {
                Range { min: -1, max: 1 }
            };
            ranges.insert(code, range);
        }
        Some(Self {
            file,
            id,
            buttons,
            ranges,
            axes: Axes {
                device: id,
                ..Default::default()
            },
            dpad: [false; 4],
            moved: false,
            pending: Vec::new(),
        })
    }
    fn fd(&self) -> i32 {
        self.file.as_raw_fd()
    }
    fn code(&self, code: u16) -> Option<i32> {
        if self.buttons.is_empty() {
            generic(code)
        } else {
            self.buttons
                .get(&code)
                .copied()
                .or_else(|| generic(code).filter(|_| code < BTN_MISC))
        }
    }
    fn apply(&mut self, kind: u16, code: u16, value: i32, time: i64, out: &mut Vec<Event>) {
        match kind {
            EV_KEY if (BTN_DPAD_UP..=BTN_DPAD_RIGHT).contains(&code) => {
                self.dpad[usize::from(code - BTN_DPAD_UP)] = value != 0;
                let [up, down, left, right] = self.dpad.map(f32::from);
                self.axes.hat = (right - left, down - up);
                self.moved = true;
            }
            EV_KEY => {
                if let Some(code) = self.code(code) {
                    out.push(Event::Key {
                        code,
                        down: value != 0,
                        repeat: value == 2,
                        device: self.id,
                    });
                }
            }
            EV_ABS => {
                let range = self
                    .ranges
                    .get(&code)
                    .copied()
                    .unwrap_or(Range { min: -1, max: 1 });
                let a = &mut self.axes;
                match code {
                    0 => a.left.0 = range.centered(value),
                    1 => a.left.1 = range.centered(value),
                    3 => a.right.0 = range.centered(value),
                    4 => a.right.1 = range.centered(value),
                    2 | 10 => a.triggers.0 = range.unit(value),
                    5 | 9 => a.triggers.1 = range.unit(value),
                    ABS_HAT0X => a.hat.0 = value.signum() as f32,
                    ABS_HAT0Y => a.hat.1 = value.signum() as f32,
                    _ => return,
                }
                self.moved = true;
            }
            EV_SYN if self.moved => {
                self.moved = false;
                self.axes.time = time;
                out.push(Event::Axes(self.axes));
            }
            _ => {}
        }
    }
    /// False once the device is gone.
    fn read(&mut self, time: i64, out: &mut Vec<Event>) -> bool {
        let mut buf = [0u8; EVENT * 32];
        let open = loop {
            match self.file.read(&mut buf) {
                Ok(0) => break false,
                Ok(n) => self.pending.extend_from_slice(&buf[..n]),
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => break true,
                Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => break false,
            }
        };
        let whole = self.pending.len() / EVENT * EVENT;
        let events: Vec<u8> = self.pending.drain(..whole).collect();
        for raw in events.chunks_exact(EVENT) {
            // SAFETY: input_event is plain data and the chunk has its size.
            let e: RawEvent = unsafe { std::ptr::read_unaligned(raw.as_ptr().cast()) };
            self.apply(e.kind, e.code, e.value, time, out);
        }
        open
    }
}

pub struct Input {
    paths: Vec<PathBuf>,
    devices: Vec<Device>,
}
impl Input {
    /// Watch the given devices, or every /dev/input/event node.
    pub fn open(paths: Vec<PathBuf>) -> Self {
        let mut input = Self {
            paths,
            devices: Vec::new(),
        };
        input.reopen();
        input
    }
    fn candidates(&self) -> Vec<PathBuf> {
        if !self.paths.is_empty() {
            return self.paths.clone();
        }
        let mut found: Vec<_> = std::fs::read_dir("/dev/input")
            .into_iter()
            .flatten()
            .flatten()
            .map(|e| e.path())
            .filter(|p| {
                p.file_name()
                    .is_some_and(|n| n.to_string_lossy().starts_with("event"))
            })
            .collect();
        found.sort();
        found
    }
    /// Release devices while another program owns the controls.
    pub fn close(&mut self) {
        self.devices.clear();
    }
    pub fn reopen(&mut self) {
        self.devices = self
            .candidates()
            .iter()
            .enumerate()
            .filter_map(|(i, p)| Device::open(p, i as i32 + 1))
            .collect();
    }
    /// Wait up to `timeout` ms for input or for `wake` to become readable.
    pub fn ids(&self) -> Vec<i32> {
        self.devices.iter().map(|d| d.id).collect()
    }
    pub fn wait(&mut self, wake: i32, timeout: i32, time: impl Fn() -> i64) -> (Vec<Event>, bool) {
        let mut fds: Vec<_> = std::iter::once(wake)
            .chain(self.devices.iter().map(Device::fd))
            .map(|fd| libc::pollfd {
                fd,
                events: libc::POLLIN,
                revents: 0,
            })
            .collect();
        // SAFETY: fds is a live, correctly sized pollfd array.
        let n = unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as _, timeout) };
        let mut out = Vec::new();
        if n <= 0 {
            return (out, false);
        }
        let woke = fds[0].revents != 0;
        let now = time();
        let mut gone = vec![];
        for (i, device) in self.devices.iter_mut().enumerate() {
            let revents = fds[i + 1].revents;
            if revents & libc::POLLIN != 0 {
                if !device.read(now, &mut out) {
                    gone.push(i);
                }
            } else if revents & (libc::POLLHUP | libc::POLLERR | libc::POLLNVAL) != 0 {
                gone.push(i);
            }
        }
        for i in gone.into_iter().rev() {
            self.devices.remove(i);
        }
        (out, woke)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::input::Key;
    #[test]
    fn trimui_buttons_follow_nextui_sdl_indices() {
        // South, east, north, west, shoulders, select, start, mode, thumbs.
        let supported = [
            0x130, 0x131, 0x133, 0x134, 0x136, 0x137, 0x13a, 0x13b, 0x13c, 0x13d, 0x13e,
        ];
        let map = trimui(&supported);
        let key = |code| Key::from_code(map[&code], false);
        assert_eq!(key(0x131), Key::Confirm, "SDL button 1 is A");
        assert_eq!(key(0x130), Key::Cancel, "SDL button 0 is B");
        assert_eq!(key(0x13a), Key::Swap);
        assert_eq!(key(0x13b), Key::Menu);
        assert_eq!(key(0x13c), Key::Menu);
    }
    #[test]
    fn keyboards_and_gamepads_use_android_generic_codes() {
        let key = |code| Key::from_code(generic(code).unwrap(), false);
        assert_eq!(key(28), Key::Confirm);
        assert_eq!(key(1), Key::Cancel);
        assert_eq!(key(103), Key::Up);
        assert_eq!(key(0x130), Key::Confirm);
        assert_eq!(key(0x133), Key::Details);
        assert_eq!(key(30), Key::Character('a'));
        assert_eq!(key(50), Key::Character('m'));
        assert_eq!(key(11), Key::Character('0'));
    }
    #[test]
    fn dpad_buttons_and_axes_report_on_sync() {
        let mut d = Device::open(Path::new("/dev/null"), 3).unwrap();
        let mut out = vec![];
        d.apply(EV_KEY, BTN_DPAD_UP, 1, 5, &mut out);
        d.apply(EV_ABS, 5, 1, 5, &mut out);
        assert!(out.is_empty());
        d.apply(EV_SYN, 0, 0, 7, &mut out);
        let [Event::Axes(a)] = out[..] else {
            panic!("{out:?}")
        };
        assert_eq!(
            (a.hat, a.triggers.1, a.time, a.device),
            ((0., -1.), 1., 7, 3)
        );
    }
}

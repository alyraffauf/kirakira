//! Read Linux evdev devices and translate them to Android key codes, so the
//! shared Key and Pad logic sees the same input as on Android handhelds.
use crate::input::Axes;
use std::{
    collections::HashMap,
    fs::{File, OpenOptions},
    io::Read,
    os::{
        fd::{AsRawFd, BorrowedFd},
        unix::fs::OpenOptionsExt,
    },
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
const ABS_X: u16 = 0x00;
const ABS_Y: u16 = 0x01;
const ABS_Z: u16 = 0x02;
const ABS_RX: u16 = 0x03;
const ABS_RY: u16 = 0x04;
const ABS_RZ: u16 = 0x05;
const ABS_GAS: u16 = 0x09;
const ABS_BRAKE: u16 = 0x0a;
const ABS_HAT0X: u16 = 0x10;
const ABS_HAT0Y: u16 = 0x11;
const QUERIED_AXES: [u16; 10] = [
    ABS_X, ABS_Y, ABS_Z, ABS_RX, ABS_RY, ABS_RZ, ABS_GAS, ABS_BRAKE, ABS_HAT0X, ABS_HAT0Y,
];

const IOC_READ_DIR: u64 = 2;
const EVDEV_IOC_TYPE: u8 = b'E';
const EVIOCGNAME_NR: u64 = 0x06;
const EVIOCGBIT_BASE: u64 = 0x20;
const EVIOCGABS_BASE: u64 = 0x40;

const READ_BATCH_EVENTS: usize = 32;
const MAX_EVENTS_PER_POLL: usize = 256;
const MAX_BYTES_PER_POLL: usize = EVENT_SIZE * MAX_EVENTS_PER_POLL;

/// Size of Linux's `struct input_event` for the current ABI. The trailing 8
/// bytes are always `(type: u16, code: u16, value: i32)` in native byte order,
/// on both 64-bit `timeval` and 32-bit time64 kernels.
#[cfg(all(
    target_os = "linux",
    not(all(target_arch = "riscv32", target_env = "gnu"))
))]
const EVENT_SIZE: usize = std::mem::size_of::<libc::input_event>();
// `libc` 0.2.192 omits `linux_time_bits64` on GNU riscv32 and lays out a
// 16-byte `timeval` instead of two 32-bit `__kernel_ulong_t` timestamp fields.
#[cfg(all(target_os = "linux", target_arch = "riscv32", target_env = "gnu"))]
const EVENT_SIZE: usize = 2 * std::mem::size_of::<libc::c_ulong>() + 8;
#[cfg(not(target_os = "linux"))]
const EVENT_SIZE: usize = std::mem::size_of::<libc::timeval>() + 8;

#[cfg(all(
    target_os = "linux",
    not(all(target_arch = "riscv32", target_env = "gnu"))
))]
const _: () = {
    assert!(EVENT_SIZE >= 8);
    assert!(std::mem::offset_of!(libc::input_event, type_) == EVENT_SIZE - 8);
    assert!(std::mem::offset_of!(libc::input_event, code) == EVENT_SIZE - 6);
    assert!(std::mem::offset_of!(libc::input_event, value) == EVENT_SIZE - 4);
};

#[cfg(target_os = "linux")]
type AbsInfo = libc::input_absinfo;
#[cfg(not(target_os = "linux"))]
#[repr(C)]
struct AbsInfo {
    value: i32,
    minimum: i32,
    maximum: i32,
    fuzz: i32,
    flat: i32,
    resolution: i32,
}

fn decode_event(raw: &[u8]) -> Option<(u16, u16, i32)> {
    let tail = raw.get(raw.len().checked_sub(8)?..)?;
    let kind = u16::from_ne_bytes([tail[0], tail[1]]);
    let code = u16::from_ne_bytes([tail[2], tail[3]]);
    let value = i32::from_ne_bytes([tail[4], tail[5], tail[6], tail[7]]);
    Some((kind, code, value))
}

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
        let min = f64::from(self.min);
        let max = f64::from(self.max);
        let mid = (min + max) / 2.0;
        let half = ((max - min) / 2.0).max(1.0);
        (((f64::from(v) - mid) / half).clamp(-1.0, 1.0)) as f32
    }
    fn unit(self, v: i32) -> f32 {
        let min = f64::from(self.min);
        let span = (f64::from(self.max) - min).max(1.0);
        (((f64::from(v) - min) / span).clamp(0.0, 1.0)) as f32
    }
}
struct DeviceState {
    id: i32,
    buttons: HashMap<u16, i32>,
    ranges: HashMap<u16, Range>,
    axes: Axes,
    dpad: [bool; 4],
    moved: bool,
}
struct Device {
    file: File,
    pending: Vec<u8>,
    state: DeviceState,
}
fn ioc_read(nr: u64, size: usize) -> libc::c_ulong {
    ((IOC_READ_DIR << 30) | ((size as u64) << 16) | (u64::from(EVDEV_IOC_TYPE) << 8) | nr)
        as libc::c_ulong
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
            libc::ioctl(
                fd,
                ioc_read(EVIOCGNAME_NR, name.len()) as _,
                name.as_mut_ptr(),
            ) >= 0
                && libc::ioctl(
                    fd,
                    ioc_read(EVIOCGBIT_BASE + u64::from(EV_KEY), keys.len()) as _,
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
        for code in QUERIED_AXES {
            let mut info = AbsInfo {
                value: 0,
                minimum: 0,
                maximum: 0,
                fuzz: 0,
                flat: 0,
                resolution: 0,
            };
            // SAFETY: EVIOCGABS writes one `input_absinfo` struct into `info`.
            let ok = evdev
                && unsafe {
                    libc::ioctl(
                        fd,
                        ioc_read(
                            EVIOCGABS_BASE + u64::from(code),
                            std::mem::size_of::<AbsInfo>(),
                        ) as _,
                        &mut info,
                    )
                } >= 0;
            let range = if ok && info.maximum > info.minimum {
                Range {
                    min: info.minimum,
                    max: info.maximum,
                }
            } else {
                Range { min: -1, max: 1 }
            };
            ranges.insert(code, range);
        }
        Some(Self {
            file,
            pending: Vec::new(),
            state: DeviceState {
                id,
                buttons,
                ranges,
                axes: Axes {
                    device: id,
                    ..Default::default()
                },
                dpad: [false; 4],
                moved: false,
            },
        })
    }
    fn fd(&self) -> i32 {
        self.file.as_raw_fd()
    }
    /// False once the device is gone.
    fn read(&mut self, time: i64, out: &mut Vec<Event>) -> bool {
        let mut buf = [0u8; EVENT_SIZE * READ_BATCH_EVENTS];
        let mut read_bytes = 0;
        let open = loop {
            let remaining = MAX_BYTES_PER_POLL.saturating_sub(read_bytes);
            if remaining == 0 {
                break true;
            }
            let limit = buf.len().min(remaining);
            match self.file.read(&mut buf[..limit]) {
                Ok(0) => break false,
                Ok(n) => {
                    self.pending.extend_from_slice(&buf[..n]);
                    read_bytes += n;
                }
                Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => break true,
                Err(e) if e.kind() == std::io::ErrorKind::Interrupted => continue,
                Err(_) => break false,
            }
        };
        let whole = (self.pending.len() / EVENT_SIZE) * EVENT_SIZE;
        for raw in self.pending[..whole].chunks_exact(EVENT_SIZE) {
            if let Some((kind, code, value)) = decode_event(raw) {
                self.state.apply(kind, code, value, time, out);
            }
        }
        self.pending.drain(..whole);
        open
    }
}
impl DeviceState {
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
                    ABS_X => a.left.0 = range.centered(value),
                    ABS_Y => a.left.1 = range.centered(value),
                    ABS_RX => a.right.0 = range.centered(value),
                    ABS_RY => a.right.1 = range.centered(value),
                    ABS_Z | ABS_BRAKE => a.triggers.0 = range.unit(value),
                    ABS_RZ | ABS_GAS => a.triggers.1 = range.unit(value),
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
}

pub struct Input {
    paths: Vec<PathBuf>,
    devices: Vec<Device>,
    pollfds: Vec<libc::pollfd>,
}
impl Input {
    /// Watch the given devices, or every /dev/input/event node.
    pub fn open(paths: Vec<PathBuf>) -> Self {
        let mut input = Self {
            paths,
            devices: Vec::new(),
            pollfds: Vec::new(),
        };
        input.reopen();
        input
    }
    #[cfg(test)]
    pub(super) fn empty() -> Self {
        Self {
            paths: Vec::new(),
            devices: Vec::new(),
            pollfds: Vec::new(),
        }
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
    pub fn ids(&self) -> Vec<i32> {
        self.devices.iter().map(|d| d.state.id).collect()
    }
    /// Wait up to `timeout` ms for input or for `wake` to become readable.
    pub fn wait(
        &mut self,
        wake: BorrowedFd<'_>,
        timeout: i32,
        time: impl Fn() -> i64,
    ) -> std::io::Result<(Vec<Event>, bool)> {
        self.pollfds.clear();
        self.pollfds.push(libc::pollfd {
            fd: wake.as_raw_fd(),
            events: libc::POLLIN,
            revents: 0,
        });
        self.pollfds
            .extend(self.devices.iter().map(|device| libc::pollfd {
                fd: device.fd(),
                events: libc::POLLIN,
                revents: 0,
            }));
        // SAFETY: `self.pollfds` is a live, correctly sized pollfd array whose
        // descriptors remain open for the duration of `poll`.
        let n = unsafe {
            libc::poll(
                self.pollfds.as_mut_ptr(),
                self.pollfds.len() as libc::nfds_t,
                timeout,
            )
        };
        if n < 0 {
            let err = std::io::Error::last_os_error();
            if err.kind() == std::io::ErrorKind::Interrupted {
                return Ok((Vec::new(), false));
            }
            return Err(err);
        }
        let mut out = Vec::new();
        if n == 0 {
            return Ok((out, false));
        }
        let wake_revents = self.pollfds[0].revents;
        let woke = wake_revents & libc::POLLIN != 0;
        let wake_terminal =
            !woke && wake_revents & (libc::POLLHUP | libc::POLLERR | libc::POLLNVAL) != 0;
        let now = time();
        let mut index = 0;
        self.devices.retain_mut(|device| {
            let revents = self.pollfds[index + 1].revents;
            index += 1;
            if revents & libc::POLLIN != 0 {
                device.read(now, &mut out)
            } else {
                revents & (libc::POLLHUP | libc::POLLERR | libc::POLLNVAL) == 0
            }
        });
        if wake_terminal {
            return Err(std::io::Error::new(
                std::io::ErrorKind::BrokenPipe,
                "Wake pipe closed or invalid",
            ));
        }
        Ok((out, woke))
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
        d.state.apply(EV_KEY, BTN_DPAD_UP, 1, 5, &mut out);
        d.state.apply(EV_ABS, ABS_RZ, 1, 5, &mut out);
        assert!(out.is_empty());
        d.state.apply(EV_SYN, 0, 0, 7, &mut out);
        let [Event::Axes(a)] = out[..] else {
            panic!("{out:?}")
        };
        assert_eq!(
            (a.hat, a.triggers.1, a.time, a.device),
            ((0., -1.), 1., 7, 3)
        );
    }
    #[test]
    fn range_normalization_handles_extreme_i32_bounds() {
        let full = Range {
            min: i32::MIN,
            max: i32::MAX,
        };
        assert_eq!(full.centered(i32::MIN), -1.0);
        assert_eq!(full.centered(i32::MAX), 1.0);
        assert!(full.centered(0).abs() < 1e-6);
        assert_eq!(full.unit(i32::MIN), 0.0);
        assert_eq!(full.unit(i32::MAX), 1.0);
        assert!((full.unit(0) - 0.5).abs() < 1e-6);

        let degenerate_max = Range {
            min: i32::MAX,
            max: i32::MAX,
        };
        assert_eq!(degenerate_max.centered(i32::MAX), 0.0);
        assert_eq!(degenerate_max.centered(i32::MIN), -1.0);
        assert_eq!(degenerate_max.unit(i32::MAX), 0.0);

        let degenerate_min = Range {
            min: i32::MIN,
            max: i32::MIN,
        };
        assert_eq!(degenerate_min.centered(i32::MIN), 0.0);
        assert_eq!(degenerate_min.unit(i32::MAX), 1.0);
    }
    #[test]
    fn decode_and_bounded_read_preserve_partial_frames_and_cap_batch() {
        use std::io::{Seek, SeekFrom, Write};
        use std::os::fd::FromRawFd;

        let encode = |kind: u16, code: u16, value: i32| {
            let mut raw = vec![0u8; EVENT_SIZE];
            let tail = EVENT_SIZE - 8;
            raw[tail..tail + 2].copy_from_slice(&kind.to_ne_bytes());
            raw[tail + 2..tail + 4].copy_from_slice(&code.to_ne_bytes());
            raw[tail + 4..tail + 8].copy_from_slice(&value.to_ne_bytes());
            raw
        };
        let make_device = |file: File| Device {
            file,
            pending: Vec::new(),
            state: DeviceState {
                id: 1,
                buttons: HashMap::new(),
                ranges: HashMap::new(),
                axes: Axes {
                    device: 1,
                    ..Default::default()
                },
                dpad: [false; 4],
                moved: false,
            },
        };

        let frame = encode(EV_KEY, 28, 1);
        assert_eq!(decode_event(&frame), Some((EV_KEY, 28, 1)));

        // Use a regular temporary file for the multi-kilobyte batch cap so the
        // test cannot block on a small pipe buffer.
        let mut file = tempfile::tempfile().unwrap();
        let total_events = MAX_EVENTS_PER_POLL + 5;
        for _ in 0..total_events {
            file.write_all(&frame).unwrap();
        }
        file.seek(SeekFrom::Start(0)).unwrap();

        let mut batch_device = make_device(file);
        let mut out = Vec::new();
        assert!(batch_device.read(1, &mut out));
        assert_eq!(out.len(), MAX_EVENTS_PER_POLL);
        assert!(batch_device.pending.is_empty());

        out.clear();
        assert!(!batch_device.read(2, &mut out));
        assert_eq!(out.len(), 5);
        assert!(batch_device.pending.is_empty());

        // Verify partial frames across nonblocking pipe reads with a single event.
        let mut fds = [-1; 2];
        // SAFETY: pipe fills both descriptors on success.
        assert_eq!(unsafe { libc::pipe(fds.as_mut_ptr()) }, 0);
        // SAFETY: Both descriptors are newly created by pipe.
        let (read_file, mut write_file) =
            unsafe { (File::from_raw_fd(fds[0]), File::from_raw_fd(fds[1])) };
        // SAFETY: Make the read end nonblocking like Device::open does.
        unsafe {
            let flags = libc::fcntl(read_file.as_raw_fd(), libc::F_GETFL);
            assert!(flags >= 0);
            assert!(
                libc::fcntl(
                    read_file.as_raw_fd(),
                    libc::F_SETFL,
                    flags | libc::O_NONBLOCK
                ) >= 0
            );
        }

        let mut pipe_device = make_device(read_file);
        write_file.write_all(&frame[..EVENT_SIZE / 2]).unwrap();
        out.clear();
        assert!(pipe_device.read(3, &mut out));
        assert!(out.is_empty());
        assert_eq!(pipe_device.pending.len(), EVENT_SIZE / 2);

        write_file.write_all(&frame[EVENT_SIZE / 2..]).unwrap();
        out.clear();
        assert!(pipe_device.read(4, &mut out));
        assert_eq!(out.len(), 1);
        assert!(pipe_device.pending.is_empty());
    }
    #[test]
    fn wait_reuses_pollfds_and_errors_on_wake_pollhup() {
        use std::os::fd::{AsFd, FromRawFd, OwnedFd};

        let mut fds = [-1; 2];
        // SAFETY: pipe fills both descriptors on success.
        assert_eq!(unsafe { libc::pipe(fds.as_mut_ptr()) }, 0);
        // SAFETY: Both descriptors are newly created by pipe.
        let (read_fd, write_fd) =
            unsafe { (OwnedFd::from_raw_fd(fds[0]), OwnedFd::from_raw_fd(fds[1])) };

        let mut input = Input::empty();
        let (_, woke) = input.wait(read_fd.as_fd(), 0, || 0).unwrap();
        assert!(!woke);
        let ptr_after_first = input.pollfds.as_ptr();
        let cap_after_first = input.pollfds.capacity();
        assert!(cap_after_first >= 1);

        // Linux reports a bare POLLHUP. Darwin also marks EOF readable,
        // and wait gives readable data precedence over a hangup.
        drop(write_fd);
        let result = input.wait(read_fd.as_fd(), 0, || 0);
        if cfg!(target_os = "macos") && input.pollfds[0].revents & libc::POLLIN != 0 {
            assert_ne!(input.pollfds[0].revents & libc::POLLHUP, 0);
            assert!(result.unwrap().1);
        } else {
            assert_eq!(result.unwrap_err().kind(), std::io::ErrorKind::BrokenPipe);
        }
        assert_eq!(input.pollfds.as_ptr(), ptr_after_first);
        assert_eq!(input.pollfds.capacity(), cap_after_first);
    }
}

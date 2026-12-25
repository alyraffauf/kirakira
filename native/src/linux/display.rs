//! Present finished frames on a Linux framebuffer. Any other path receives
//! a PNG of each frame, which host checks and screenshots read.
use anyhow::{Context, Result, bail};
use std::{
    fs::{File, OpenOptions},
    os::fd::AsRawFd,
    path::{Path, PathBuf},
};
use tiny_skia::Pixmap;

#[repr(C)]
#[derive(Default, Clone, Copy)]
struct Bitfield {
    offset: u32,
    length: u32,
    msb_right: u32,
}
#[repr(C)]
#[derive(Default, Clone, Copy)]
struct VarInfo {
    xres: u32,
    yres: u32,
    xres_virtual: u32,
    yres_virtual: u32,
    xoffset: u32,
    yoffset: u32,
    bits_per_pixel: u32,
    grayscale: u32,
    red: Bitfield,
    green: Bitfield,
    blue: Bitfield,
    transp: Bitfield,
    rest: [u32; 20],
}
#[repr(C)]
struct FixInfo {
    id: [u8; 16],
    smem_start: libc::c_ulong,
    smem_len: u32,
    kind: u32,
    type_aux: u32,
    visual: u32,
    xpanstep: u16,
    ypanstep: u16,
    ywrapstep: u16,
    line_length: u32,
    mmio_start: libc::c_ulong,
    mmio_len: u32,
    accel: u32,
    capabilities: u16,
    reserved: [u16; 2],
}
const FBIOGET_VSCREENINFO: libc::c_ulong = 0x4600;
const FBIOGET_FSCREENINFO: libc::c_ulong = 0x4602;

pub struct Framebuffer {
    file: File,
    map: *mut u8,
    len: usize,
    stride: usize,
    info: VarInfo,
}
impl Framebuffer {
    fn open(path: &Path) -> Result<Self> {
        let file = OpenOptions::new().read(true).write(true).open(path)?;
        let fd = file.as_raw_fd();
        let mut info = VarInfo::default();
        // SAFETY: Both structs match the kernel's fb_var_screeninfo and
        // fb_fix_screeninfo layouts, and the fd stays open for the calls.
        let mut fix: FixInfo = unsafe { std::mem::zeroed() };
        if unsafe { libc::ioctl(fd, FBIOGET_VSCREENINFO as _, &mut info) } != 0
            || unsafe { libc::ioctl(fd, FBIOGET_FSCREENINFO as _, &mut fix) } != 0
        {
            bail!("{} is not a framebuffer", path.display());
        }
        if !matches!(info.bits_per_pixel, 16 | 32) {
            bail!("Unsupported {} bit framebuffer", info.bits_per_pixel);
        }
        let len = fix.smem_len as usize;
        // SAFETY: Map the device's own reported memory length, shared so
        // writes reach the display. The mapping is released in Drop.
        let map = unsafe {
            libc::mmap(
                std::ptr::null_mut(),
                len,
                libc::PROT_READ | libc::PROT_WRITE,
                libc::MAP_SHARED,
                fd,
                0,
            )
        };
        if map == libc::MAP_FAILED {
            bail!("Could not map {}", path.display());
        }
        Ok(Self {
            file,
            map: map.cast(),
            len,
            stride: fix.line_length as usize,
            info,
        })
    }
    fn present(&mut self, frame: &Pixmap) {
        // Another program may have flipped pages. Draw on the visible one.
        // SAFETY: The struct matches fb_var_screeninfo.
        unsafe {
            libc::ioctl(
                self.file.as_raw_fd(),
                FBIOGET_VSCREENINFO as _,
                &mut self.info,
            )
        };
        let bytes = self.info.bits_per_pixel as usize / 8;
        let origin = self.info.yoffset as usize * self.stride + self.info.xoffset as usize * bytes;
        let (w, h) = (
            (frame.width() as usize).min(self.info.xres as usize),
            (frame.height() as usize).min(self.info.yres as usize),
        );
        let channel = |v: u8, field: Bitfield| {
            let v = u32::from(v) >> 8u32.saturating_sub(field.length);
            v << field.offset
        };
        let VarInfo {
            red,
            green,
            blue,
            transp,
            ..
        } = self.info;
        let pixels = frame.pixels();
        for y in 0..h {
            let start = origin + y * self.stride;
            if start + w * bytes > self.len {
                break;
            }
            // SAFETY: The row lies inside the mapped length checked above.
            let row = unsafe { std::slice::from_raw_parts_mut(self.map.add(start), w * bytes) };
            for (x, out) in row.chunks_exact_mut(bytes).enumerate() {
                // Frames start from an opaque backdrop, so premultiplied
                // channels are already the displayed color.
                let p = pixels[y * frame.width() as usize + x];
                let v = channel(p.red(), red)
                    | channel(p.green(), green)
                    | channel(p.blue(), blue)
                    | if transp.length > 0 {
                        channel(255, transp)
                    } else {
                        0
                    };
                out.copy_from_slice(&v.to_ne_bytes()[..bytes]);
            }
        }
    }
}
impl Drop for Framebuffer {
    fn drop(&mut self) {
        // SAFETY: Unmap exactly the region mapped in open.
        unsafe { libc::munmap(self.map.cast(), self.len) };
    }
}

pub enum Display {
    Framebuffer(Box<Framebuffer>),
    Png { path: PathBuf, size: (u32, u32) },
}
impl Display {
    /// A character device is a framebuffer. Anything else is a PNG target
    /// of the requested size.
    pub fn open(path: &Path, size: (u32, u32)) -> Result<Self> {
        use std::os::unix::fs::FileTypeExt;
        let device = path
            .metadata()
            .is_ok_and(|m| m.file_type().is_char_device());
        if device {
            let fb =
                Framebuffer::open(path).with_context(|| format!("Opening {}", path.display()))?;
            return Ok(Self::Framebuffer(Box::new(fb)));
        }
        Ok(Self::Png {
            path: path.to_owned(),
            size,
        })
    }
    pub fn size(&self) -> (u32, u32) {
        match self {
            Self::Framebuffer(fb) => (fb.info.xres, fb.info.yres),
            Self::Png { size, .. } => *size,
        }
    }
    pub fn present(&mut self, frame: &Pixmap) -> Result<()> {
        match self {
            Self::Framebuffer(fb) => fb.present(frame),
            Self::Png { path, .. } => {
                // Readers never observe a partly written screenshot.
                let partial = path.with_extension("partial");
                write_png(&partial, frame)?;
                std::fs::rename(&partial, path)?;
            }
        }
        Ok(())
    }
}

/// Frames are opaque, so premultiplied channels are the stored colors.
fn write_png(path: &Path, frame: &Pixmap) -> Result<()> {
    let file = std::io::BufWriter::new(File::create(path)?);
    let mut encoder = png::Encoder::new(file, frame.width(), frame.height());
    encoder.set_color(png::ColorType::Rgba);
    encoder.set_depth(png::BitDepth::Eight);
    let mut writer = encoder.write_header()?;
    writer.write_image_data(frame.data())?;
    writer.finish()?;
    Ok(())
}

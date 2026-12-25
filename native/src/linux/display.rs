//! Present finished frames on a Linux framebuffer. Any other path receives
//! a PNG of each frame, which host checks and screenshots read.
use super::paint::ClipRect;
use crate::library::files;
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

#[derive(Clone, Copy, Eq, PartialEq)]
enum PixelFormat {
    Rgba32,
    Bgra32,
    Generic,
}
impl PixelFormat {
    fn detect(info: &VarInfo) -> Self {
        if info.bits_per_pixel == 32
            && info.red.length == 8
            && info.green.length == 8
            && info.blue.length == 8
            && info.green.offset == 8
        {
            if info.red.offset == 0 && info.blue.offset == 16 {
                return Self::Rgba32;
            }
            if info.blue.offset == 0 && info.red.offset == 16 {
                return Self::Bgra32;
            }
        }
        Self::Generic
    }
}

/// Convert a row of RGBA8888 pixels to opaque RGBA8888.
#[inline]
fn rgba_to_opaque_rgba_row(dst: &mut [u8], src: &[u8]) {
    for (d, s) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)) {
        d[0] = s[0];
        d[1] = s[1];
        d[2] = s[2];
        d[3] = 255;
    }
}

/// Convert a row of RGBA8888 pixels to opaque BGRA8888.
#[inline]
fn rgba_to_bgra_row(dst: &mut [u8], src: &[u8]) {
    for (d, s) in dst.chunks_exact_mut(4).zip(src.chunks_exact(4)) {
        d[0] = s[2];
        d[1] = s[1];
        d[2] = s[0];
        d[3] = 255;
    }
}

/// Validate framebuffer geometry with checked arithmetic so row slices stay
/// inside both each scanline's stride and the mapped memory length.
fn validate_geometry(info: &VarInfo, stride: usize, len: usize) -> Result<(usize, usize)> {
    if !matches!(info.bits_per_pixel, 16 | 32) {
        bail!("Unsupported {} bit framebuffer", info.bits_per_pixel);
    }
    let bytes = info.bits_per_pixel as usize / 8;
    let xres = info.xres as usize;
    let yres = info.yres as usize;
    if xres == 0 || yres == 0 {
        bail!("Empty framebuffer resolution {}x{}", info.xres, info.yres);
    }
    let x_end = (info.xoffset as usize)
        .checked_add(xres)
        .and_then(|px| px.checked_mul(bytes))
        .context("Framebuffer horizontal geometry overflows")?;
    if x_end > stride {
        bail!("Framebuffer row ({x_end} bytes) exceeds stride ({stride} bytes)");
    }
    let last_row = (info.yoffset as usize)
        .checked_add(yres - 1)
        .and_then(|row| row.checked_mul(stride))
        .and_then(|off| off.checked_add(x_end))
        .context("Framebuffer vertical geometry overflows")?;
    if last_row > len {
        bail!("Framebuffer visible area ({last_row} bytes) exceeds mapping ({len} bytes)");
    }
    let origin = (info.yoffset as usize) * stride + (info.xoffset as usize) * bytes;
    Ok((bytes, origin))
}

/// The mapping outlives the device file, which closes once it is mapped.
pub struct Framebuffer {
    map: *mut u8,
    len: usize,
    stride: usize,
    origin: usize,
    bytes: usize,
    info: VarInfo,
    format: PixelFormat,
    /// Staging scanline so we write to uncached framebuffer memory in bulk.
    staging: Vec<u8>,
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
        let len = fix.smem_len as usize;
        let stride = fix.line_length as usize;
        let (bytes, origin) = validate_geometry(&info, stride, len)?;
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
        let format = PixelFormat::detect(&info);
        let staging = vec![0u8; info.xres as usize * bytes];
        Ok(Self {
            map: map.cast(),
            len,
            stride,
            origin,
            bytes,
            info,
            format,
            staging,
        })
    }
    fn write_staged_row(&mut self, y: usize, x0: usize, row_bytes: usize) -> bool {
        let Some(off) = y
            .checked_mul(self.stride)
            .and_then(|row| self.origin.checked_add(row))
            .and_then(|row| {
                x0.checked_mul(self.bytes)
                    .and_then(|col| row.checked_add(col))
            })
        else {
            return false;
        };
        let Some(end) = off.checked_add(row_bytes) else {
            return false;
        };
        if end > self.len || row_bytes > self.staging.len() {
            return false;
        }
        // SAFETY: `off..end` was checked against `self.len` and `self.stride`
        // (validated at open), and `&mut self` guarantees exclusive access.
        let dst = unsafe { std::slice::from_raw_parts_mut(self.map.add(off), row_bytes) };
        dst.copy_from_slice(&self.staging[..row_bytes]);
        true
    }
    fn present_rect(&mut self, frame: &Pixmap, rect: ClipRect) {
        let fw = frame.width() as i32;
        let fh = frame.height() as i32;
        let bounds = ClipRect {
            l: 0,
            t: 0,
            r: fw.min(self.info.xres as i32),
            b: fh.min(self.info.yres as i32),
        };
        let clip = rect.intersect(bounds);
        if clip.empty() {
            return;
        }
        let x0 = clip.l as usize;
        let count = (clip.r - clip.l) as usize;
        let row_bytes = count * self.bytes;
        let src_stride = frame.width() as usize * 4;
        let src_data = frame.data();

        if self.staging.len() < row_bytes {
            self.staging.resize(row_bytes, 0);
        }

        match self.format {
            PixelFormat::Rgba32 | PixelFormat::Bgra32 => {
                let convert: fn(&mut [u8], &[u8]) = match self.format {
                    PixelFormat::Rgba32 => rgba_to_opaque_rgba_row,
                    PixelFormat::Bgra32 => rgba_to_bgra_row,
                    PixelFormat::Generic => unreachable!(),
                };
                for y in clip.t as usize..clip.b as usize {
                    let src_off = y * src_stride + x0 * 4;
                    convert(
                        &mut self.staging[..row_bytes],
                        &src_data[src_off..src_off + row_bytes],
                    );
                    if !self.write_staged_row(y, x0, row_bytes) {
                        break;
                    }
                }
            }
            PixelFormat::Generic => {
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
                let alpha_bits = if transp.length > 0 {
                    channel(255, transp)
                } else {
                    0
                };
                let bytes = self.bytes;
                let pixels = frame.pixels();
                for y in clip.t as usize..clip.b as usize {
                    let row_pixels = &pixels[y * frame.width() as usize + x0..][..count];
                    for (p, out) in row_pixels
                        .iter()
                        .zip(self.staging[..row_bytes].chunks_exact_mut(bytes))
                    {
                        let v = channel(p.red(), red)
                            | channel(p.green(), green)
                            | channel(p.blue(), blue)
                            | alpha_bits;
                        out.copy_from_slice(&v.to_ne_bytes()[..bytes]);
                    }
                    if !self.write_staged_row(y, x0, row_bytes) {
                        break;
                    }
                }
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
    /// A `.png` path is a screenshot target of the requested size. Anything
    /// else must be a framebuffer, so a missing device fails instead of
    /// leaving the screen blank.
    pub fn open(path: &Path, size: (u32, u32)) -> Result<Self> {
        if files::extension(path).eq_ignore_ascii_case("png") {
            return Ok(Self::Png {
                path: path.to_owned(),
                size,
            });
        }
        let fb = Framebuffer::open(path).with_context(|| format!("Opening {}", path.display()))?;
        Ok(Self::Framebuffer(Box::new(fb)))
    }
    pub fn size(&self) -> (u32, u32) {
        match self {
            Self::Framebuffer(fb) => (fb.info.xres, fb.info.yres),
            Self::Png { size, .. } => *size,
        }
    }
    pub fn present(&mut self, frame: &Pixmap, dirty: &[ClipRect]) -> Result<()> {
        match self {
            Self::Framebuffer(fb) => {
                if dirty.is_empty() {
                    fb.present_rect(frame, ClipRect::full(frame.width(), frame.height()));
                } else {
                    for &rect in dirty {
                        fb.present_rect(frame, rect);
                    }
                }
            }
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

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn row_converters_preserve_colors_and_force_opaque_alpha() {
        let src = [10u8, 20, 30, 128, 200, 150, 50, 0];
        let mut bgra = [0u8; 8];
        rgba_to_bgra_row(&mut bgra, &src);
        assert_eq!(bgra, [30, 20, 10, 255, 50, 150, 200, 255]);
        let mut rgba = [0u8; 8];
        rgba_to_opaque_rgba_row(&mut rgba, &src);
        assert_eq!(rgba, [10, 20, 30, 255, 200, 150, 50, 255]);
    }
    #[test]
    fn geometry_validation_rejects_overflow_and_stride_spills() {
        let mut info = VarInfo {
            xres: 1024,
            yres: 768,
            bits_per_pixel: 32,
            ..Default::default()
        };
        assert!(validate_geometry(&info, 1024 * 4, 1024 * 768 * 4).is_ok());
        // Row spills past stride (both via width and via xoffset).
        assert!(validate_geometry(&info, 1020 * 4, 1024 * 768 * 4).is_err());
        info.xoffset = 4;
        assert!(validate_geometry(&info, 1024 * 4, 1024 * 768 * 4 * 2).is_err());
        info.xoffset = 0;
        // Visible area exceeds mapping length.
        assert!(validate_geometry(&info, 1024 * 4, 1024 * 767 * 4).is_err());
        // Vertical offset * stride overflow is rejected instead of wrapping.
        info.yoffset = u32::MAX;
        assert!(validate_geometry(&info, usize::MAX / 2, usize::MAX).is_err());
    }
}

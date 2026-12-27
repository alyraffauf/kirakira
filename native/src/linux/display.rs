//! Present finished frames on a Linux framebuffer. Any other path receives
//! a PNG of each frame, which host checks and screenshots read.
use super::paint::ClipRect;
use crate::library::files;
use anyhow::{Context, Result, bail};
use std::{
    fs::File,
    path::{Path, PathBuf},
};
use tiny_skia::Pixmap;

#[derive(Default, Clone, Copy)]
struct Bitfield {
    offset: u32,
    length: u32,
}
#[derive(Default, Clone, Copy)]
struct VarInfo {
    xres: u32,
    yres: u32,
    xoffset: u32,
    yoffset: u32,
    bits_per_pixel: u32,
    red: Bitfield,
    green: Bitfield,
    blue: Bitfield,
    transp: Bitfield,
}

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

/// Pack one 8-bit color channel into a framebuffer bitfield without shifting
/// past 31 bits or emitting bits when the field is disabled (`length == 0`).
#[inline]
fn pack_channel(value: u8, field: Bitfield) -> u32 {
    if field.length == 0 {
        return 0;
    }
    let scaled = u32::from(value) >> 8u32.saturating_sub(field.length);
    scaled.checked_shl(field.offset).unwrap_or(0)
}

/// Convert a row of premultiplied pixels into an arbitrary 16- or 32-bit
/// framebuffer bitfield layout with opaque alpha.
fn pack_generic_row(
    dst: &mut [u8],
    pixels: &[tiny_skia::PremultipliedColorU8],
    bytes: usize,
    info: &VarInfo,
) {
    let VarInfo {
        red,
        green,
        blue,
        transp,
        ..
    } = *info;
    let alpha_bits = pack_channel(255, transp);
    for (p, out) in pixels.iter().zip(dst.chunks_exact_mut(bytes)) {
        let packed = pack_channel(p.red(), red)
            | pack_channel(p.green(), green)
            | pack_channel(p.blue(), blue)
            | alpha_bits;
        out.copy_from_slice(&packed.to_ne_bytes()[..bytes]);
    }
}

/// Validate framebuffer geometry with checked arithmetic so row writes stay
/// inside both each scanline's stride and the mapped memory length.
fn validate_geometry(info: &VarInfo, stride: usize, len: usize) -> Result<(usize, usize)> {
    if len > isize::MAX as usize {
        bail!("Framebuffer mapping ({len} bytes) exceeds addressable range");
    }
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

#[derive(Clone, Copy)]
struct Layout {
    len: usize,
    stride: usize,
    origin: usize,
    bytes: usize,
    info: VarInfo,
    format: PixelFormat,
}
impl Layout {
    fn new(info: VarInfo, stride: usize, len: usize) -> Result<Self> {
        let (bytes, origin) = validate_geometry(&info, stride, len)?;
        let format = PixelFormat::detect(&info);
        Ok(Self {
            len,
            stride,
            origin,
            bytes,
            info,
            format,
        })
    }
    fn present_to_slice(
        self,
        dst: &mut [u8],
        staging: &mut Vec<u8>,
        frame: &Pixmap,
        rect: ClipRect,
    ) -> Result<()> {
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
            return Ok(());
        }
        let x0 = clip.l as usize;
        let count = (clip.r - clip.l) as usize;
        let row_bytes = count * self.bytes;
        if staging.len() < row_bytes {
            staging.resize(row_bytes, 0);
        }
        let limit = self.len.min(dst.len());
        let src_width = frame.width() as usize;
        for y in clip.t as usize..clip.b as usize {
            let row_start = y * src_width + x0;
            match self.format {
                PixelFormat::Rgba32 => {
                    let src_off = row_start * 4;
                    rgba_to_opaque_rgba_row(
                        &mut staging[..row_bytes],
                        &frame.data()[src_off..src_off + count * 4],
                    );
                }
                PixelFormat::Bgra32 => {
                    let src_off = row_start * 4;
                    rgba_to_bgra_row(
                        &mut staging[..row_bytes],
                        &frame.data()[src_off..src_off + count * 4],
                    );
                }
                PixelFormat::Generic => {
                    let row_pixels = &frame.pixels()[row_start..][..count];
                    pack_generic_row(
                        &mut staging[..row_bytes],
                        row_pixels,
                        self.bytes,
                        &self.info,
                    );
                }
            }
            let off = y
                .checked_mul(self.stride)
                .and_then(|row| self.origin.checked_add(row))
                .and_then(|row| {
                    x0.checked_mul(self.bytes)
                        .and_then(|col| row.checked_add(col))
                })
                .context("Framebuffer row offset overflows")?;
            let end = off
                .checked_add(row_bytes)
                .filter(|&end| end <= limit)
                .with_context(|| {
                    format!(
                        "Framebuffer write ({off}..+{row_bytes}) exceeds mapping ({limit} bytes)"
                    )
                })?;
            dst[off..end].copy_from_slice(&staging[..row_bytes]);
        }
        Ok(())
    }
}

pub struct Framebuffer {
    #[cfg(target_os = "linux")]
    device: framebuffer::Framebuffer,
    layout: Layout,
    /// Staging scanline so we write to uncached framebuffer memory in bulk.
    staging: Vec<u8>,
}
impl Framebuffer {
    #[cfg(target_os = "linux")]
    fn open(path: &Path) -> Result<Self> {
        let device = framebuffer::Framebuffer::new(path)
            .with_context(|| format!("{} is not a framebuffer", path.display()))?;
        let var = &device.var_screen_info;
        let bitfield = |field: &framebuffer::Bitfield| Bitfield {
            offset: field.offset,
            length: field.length,
        };
        let info = VarInfo {
            xres: var.xres,
            yres: var.yres,
            xoffset: var.xoffset,
            yoffset: var.yoffset,
            bits_per_pixel: var.bits_per_pixel,
            red: bitfield(&var.red),
            green: bitfield(&var.green),
            blue: bitfield(&var.blue),
            transp: bitfield(&var.transp),
        };
        let stride = device.fix_screen_info.line_length as usize;
        let len = device
            .frame
            .len()
            .min(device.fix_screen_info.smem_len as usize);
        let layout = Layout::new(info, stride, len)?;
        let staging = vec![0u8; info.xres as usize * layout.bytes];
        Ok(Self {
            device,
            layout,
            staging,
        })
    }
    #[cfg(not(target_os = "linux"))]
    fn open(path: &Path) -> Result<Self> {
        Err(std::io::Error::new(
            std::io::ErrorKind::Unsupported,
            "Linux framebuffer is only supported on Linux",
        ))
        .with_context(|| format!("{} is not a framebuffer", path.display()))
    }
    fn present_rect(&mut self, frame: &Pixmap, rect: ClipRect) -> Result<()> {
        #[cfg(target_os = "linux")]
        {
            self.layout
                .present_to_slice(&mut self.device.frame, &mut self.staging, frame, rect)
        }
        #[cfg(not(target_os = "linux"))]
        {
            let _ = (frame, rect, &self.layout, &mut self.staging);
            bail!("Linux framebuffer is only supported on Linux")
        }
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
            Self::Framebuffer(fb) => (fb.layout.info.xres, fb.layout.info.yres),
            Self::Png { size, .. } => *size,
        }
    }
    pub fn present(&mut self, frame: &Pixmap, dirty: &[ClipRect]) -> Result<()> {
        match self {
            Self::Framebuffer(fb) => {
                if dirty.is_empty() {
                    fb.present_rect(frame, ClipRect::full(frame.width(), frame.height()))?;
                } else {
                    for &rect in dirty {
                        fb.present_rect(frame, rect)?;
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
    #[test]
    fn framebuffer_open_rejects_non_fb_device() {
        let err = Framebuffer::open(Path::new("/dev/null"))
            .err()
            .expect("/dev/null should fail framebuffer ioctl");
        #[cfg(target_os = "linux")]
        {
            let fb_err = err
                .downcast_ref::<framebuffer::FramebufferError>()
                .expect("ioctl failure should preserve FramebufferError");
            assert!(matches!(
                fb_err.kind,
                framebuffer::FramebufferErrorKind::IoctlFailed
            ));
        }
        #[cfg(not(target_os = "linux"))]
        {
            let io_err = err
                .downcast_ref::<std::io::Error>()
                .expect("non-Linux open should return io::Error");
            assert_eq!(io_err.kind(), std::io::ErrorKind::Unsupported);
        }
    }
    #[test]
    fn present_to_slice_writes_full_and_partial_rects_at_expected_offsets() {
        let mut frame = Pixmap::new(2, 2).unwrap();
        frame.data_mut().copy_from_slice(&[
            10, 20, 30, 128, 40, 50, 60, 255, // row 0
            70, 80, 90, 0, 100, 110, 120, 200, // row 1
        ]);

        let bgra_info = VarInfo {
            xres: 2,
            yres: 2,
            bits_per_pixel: 32,
            red: Bitfield {
                offset: 16,
                length: 8,
            },
            green: Bitfield {
                offset: 8,
                length: 8,
            },
            blue: Bitfield {
                offset: 0,
                length: 8,
            },
            ..Default::default()
        };
        let layout = Layout::new(bgra_info, 8, 16).unwrap();
        let mut dst = vec![0u8; 16];
        let mut staging = Vec::new();
        layout
            .present_to_slice(&mut dst, &mut staging, &frame, ClipRect::full(2, 2))
            .unwrap();
        assert_eq!(
            dst,
            vec![
                30, 20, 10, 255, 60, 50, 40, 255, // row 0
                90, 80, 70, 255, 120, 110, 100, 255, // row 1
            ]
        );

        let padded_info = VarInfo {
            xoffset: 1,
            yoffset: 1,
            ..bgra_info
        };
        let padded_layout = Layout::new(padded_info, 16, 48).unwrap();
        let mut padded = vec![0u8; 48];
        padded_layout
            .present_to_slice(
                &mut padded,
                &mut staging,
                &frame,
                ClipRect {
                    l: 1,
                    t: 1,
                    r: 2,
                    b: 2,
                },
            )
            .unwrap();
        // origin = 1 * 16 + 1 * 4 = 20; pixel (1, 1) sits at 20 + 16 + 4 = 40.
        assert_eq!(&padded[40..44], &[120, 110, 100, 255]);
        assert!(padded[..40].iter().all(|&b| b == 0));

        // Short destination slice surfaces an error instead of silently dropping rows.
        let mut too_short = vec![0u8; 8];
        assert!(
            layout
                .present_to_slice(&mut too_short, &mut staging, &frame, ClipRect::full(2, 2))
                .is_err()
        );
    }
    #[test]
    fn generic_format_handles_large_offsets_and_zero_length_bitfields() {
        let info = VarInfo {
            bits_per_pixel: 32,
            red: Bitfield {
                offset: 32,
                length: 8,
            },
            green: Bitfield {
                offset: 40,
                length: 8,
            },
            blue: Bitfield {
                offset: 8,
                length: 0,
            },
            transp: Bitfield {
                offset: 0,
                length: 0,
            },
            ..Default::default()
        };
        assert!(matches!(PixelFormat::detect(&info), PixelFormat::Generic));
        let pixel = tiny_skia::PremultipliedColorU8::from_rgba(0xff, 0xaa, 0x55, 0xff).unwrap();
        let mut out = [0xffu8; 4];
        pack_generic_row(&mut out, &[pixel], 4, &info);
        assert_eq!(out, [0, 0, 0, 0]);

        // Valid RGB565 packs cleanly alongside a zero-length alpha field.
        let rgb565 = VarInfo {
            bits_per_pixel: 16,
            red: Bitfield {
                offset: 11,
                length: 5,
            },
            green: Bitfield {
                offset: 5,
                length: 6,
            },
            blue: Bitfield {
                offset: 0,
                length: 5,
            },
            ..Default::default()
        };
        let mut out16 = [0u8; 2];
        pack_generic_row(&mut out16, &[pixel], 2, &rgb565);
        let expected = ((0xffu16 >> 3) << 11) | ((0xaau16 >> 2) << 5) | (0x55u16 >> 3);
        assert_eq!(out16, expected.to_ne_bytes());
    }
}

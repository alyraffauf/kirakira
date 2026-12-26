//! Silent looping previews on the artwork display. Android owns SurfaceTexture
//! lifetimes. Creation, track selection and release are serialized off the UI
//! thread and every asynchronous result belongs to one particular dwell.
use crate::android::{jobs::Queue, runtime::Runtime, *};
mod feedback;
use jni::refs::IntoAuto;
use jni::{
    JValue::{Bool, Float, Int, Long},
    objects::{Global, JObjectArray},
};
use std::{
    path::{Path, PathBuf},
    sync::{
        Arc, Mutex,
        atomic::{AtomicBool, Ordering},
    },
};

type Owned = Global<JObject<'static>>;
const DWELL_MS: i64 = 1500;
const FADE_MS: i64 = 220;
const RENDERING_STARTED: i32 = 3;

pub enum VideoEvent<'a> {
    Available(&'a JObject<'a>),
    Resized,
    Destroyed,
    VideoSize(i32, i32),
    Info(i32),
    Error,
}

#[derive(Default)]
struct Decoder {
    cancelled: AtomicBool,
    player: Mutex<Option<Owned>>,
}
impl Decoder {
    fn cancel(&self) {
        self.cancelled.store(true, Ordering::Release);
    }
    fn cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Acquire)
    }
    fn stop(&self, env: &mut Env) {
        let handle = self.player.lock().unwrap_or_else(|e| e.into_inner()).take();
        if let Some(mp) = handle {
            release(env, &mp);
        }
    }
    fn start(
        &self,
        env: &mut Env,
        surface: &JObject,
        callbacks: &JObject,
        file: &Path,
    ) -> Result<bool> {
        if self.cancelled.load(Ordering::Acquire) {
            return Ok(false);
        }
        let mp = new!(env, "android/media/MediaPlayer", "()V")?;
        let ready = maybe(env, |env| {
            call!(
                env,
                &mp,
                "setOnInfoListener",
                "(Landroid/media/MediaPlayer$OnInfoListener;)V",
                obj(callbacks)
            )?;
            call!(
                env,
                &mp,
                "setOnErrorListener",
                "(Landroid/media/MediaPlayer$OnErrorListener;)V",
                obj(callbacks)
            )?;
            call!(
                env,
                &mp,
                "setOnVideoSizeChangedListener",
                "(Landroid/media/MediaPlayer$OnVideoSizeChangedListener;)V",
                obj(callbacks)
            )?;
            call!(
                env,
                &mp,
                "setSurface",
                "(Landroid/view/Surface;)V",
                obj(surface)
            )?;
            let path = env.new_string(file.to_string_lossy())?;
            call!(
                env,
                &mp,
                "setDataSource",
                "(Ljava/lang/String;)V",
                obj(&path)
            )?;
            call!(env, &mp, "setVolume", "(FF)V", Float(0.), Float(0.))?;
            call!(env, &mp, "setLooping", "(Z)V", Bool(true))?;
            call!(env, &mp, "prepare", "()V")?;
            if self.cancelled.load(Ordering::Acquire) {
                return Ok(None);
            }
            // Some vendor decoders don't let callers deselect the default
            // audio track. Volume remains zero on those devices.
            maybe(env, |env| deselect_audio(env, &mp));
            let player = env.new_global_ref(&mp)?;
            call!(env, &mp, "start", "()V")?;
            Ok(Some(player))
        })
        .flatten();
        if let Some(player) = ready {
            *self.player.lock().unwrap_or_else(|e| e.into_inner()) = Some(player);
            Ok(true)
        } else {
            release(env, &mp);
            Ok(false)
        }
    }
}
fn release(env: &mut Env, handle: &JObject) {
    maybe(env, |env| call!(env, handle, "release", "()V").map(drop));
}
fn deselect_audio(env: &mut Env, mp: &JObject) -> Result<()> {
    let tracks = call!(
        env,
        mp,
        "getTrackInfo",
        "()[Landroid/media/MediaPlayer$TrackInfo;"
    )?
    .l()?;
    let tracks = env.cast_local::<JObjectArray>(tracks)?;
    for i in 0..tracks.len(env)? {
        let track = tracks.get_element(env, i)?.auto();
        if call!(env, &*track, "getTrackType", "()I")?.i()? == 2 {
            maybe(env, |env| {
                call!(env, mp, "deselectTrack", "(I)V", Int(i as i32)).map(drop)
            });
        }
    }
    Ok(())
}

#[derive(Default)]
pub struct Video {
    playing: bool,
    token: i64,
    target: Option<(PathBuf, usize)>,
    view: Option<Owned>,
    decoder: Option<Arc<Decoder>>,
    thread: Option<Queue>,
    dimensions: (i32, i32),
}
impl Video {
    pub fn playing(&self) -> bool {
        self.playing
    }
    fn reset(&mut self, env: &mut Env) {
        self.token = self.token.wrapping_add(1);
        self.playing = false;
        self.target = None;
        self.dimensions = (0, 0);
        if let Some(d) = self.decoder.take() {
            d.cancel();
            if let Some(q) = &self.thread {
                let _ = q.post(env, move |env| {
                    d.stop(env);
                    Ok(())
                });
                clear(env);
            }
        }
        if let Some(v) = self.view.take() {
            // Detach the listener before removeView so TextureView detachment
            // does not synchronously re-enter Runtime::with while HOSTS is borrowed.
            maybe(env, |env| {
                call!(
                    env,
                    &*v,
                    "setSurfaceTextureListener",
                    "(Landroid/view/TextureView$SurfaceTextureListener;)V",
                    obj(&JObject::null())
                )
                .map(drop)
            });
            maybe(env, |env| {
                let parent = call!(env, &*v, "getParent", "()Landroid/view/ViewParent;")?.l()?;
                if !parent.is_null() {
                    call!(
                        env,
                        &parent,
                        "removeView",
                        "(Landroid/view/View;)V",
                        obj(&*v)
                    )?;
                }
                Ok(())
            });
        }
    }
    pub fn close(&mut self, env: &mut Env) {
        self.reset(env);
        if let Some(q) = self.thread.take() {
            q.close(env);
        }
    }
    fn transform(&self, env: &mut Env) -> Result<()> {
        let Some(view) = self.view.as_deref() else {
            return Ok(());
        };
        let w = call!(env, view, "getWidth", "()I")?.i()?;
        let h = call!(env, view, "getHeight", "()I")?.i()?;
        if let Some((x, y)) = crop(w, h, self.dimensions.0, self.dimensions.1) {
            let m = new!(env, "android/graphics/Matrix", "()V")?;
            call!(
                env,
                &m,
                "setScale",
                "(FFFF)V",
                Float(x),
                Float(y),
                Float(w as f32 / 2.),
                Float(h as f32 / 2.)
            )?;
            call!(
                env,
                view,
                "setTransform",
                "(Landroid/graphics/Matrix;)V",
                obj(&m)
            )?;
        }
        Ok(())
    }
    fn reveal(&mut self, env: &mut Env, motion: bool) -> Result<()> {
        let Some(view) = self.view.as_deref() else {
            return Ok(());
        };
        self.transform(env)?;
        self.playing = true;
        if !motion {
            call!(env, view, "setAlpha", "(F)V", Float(1.))?;
        } else {
            let anim = call!(
                env,
                view,
                "animate",
                "()Landroid/view/ViewPropertyAnimator;"
            )?
            .l()?;
            call!(
                env,
                &anim,
                "alpha",
                "(F)Landroid/view/ViewPropertyAnimator;",
                Float(1.)
            )?;
            call!(
                env,
                &anim,
                "setDuration",
                "(J)Landroid/view/ViewPropertyAnimator;",
                Long(FADE_MS)
            )?;
            call!(env, &anim, "start", "()V")?;
        }
        Ok(())
    }
}
fn crop(w: i32, h: i32, vw: i32, vh: i32) -> Option<(f32, f32)> {
    if [w, h, vw, vh].into_iter().any(|v| v <= 0) {
        return None;
    }
    let relative = (vw as f32 / vh as f32) / (w as f32 / h as f32);
    Some((relative.max(1.), relative.recip().max(1.)))
}

impl Runtime {
    pub fn stop_video(&mut self, env: &mut Env) {
        self.session.video.reset(env);
    }
    pub fn sync_video(&mut self, env: &mut Env) {
        let target = self.video_target();
        if self
            .session
            .video
            .target
            .as_ref()
            .map(|(p, s)| (p.as_path(), *s))
            == target
        {
            return;
        }
        let target = target.map(|(p, s)| (p.to_owned(), s));
        self.stop_video(env);
        if let Some(target) = target {
            self.session.video.target = Some(target);
            let token = self.session.video.token;
            let id = self.host.id;
            if let Err(e) = self.host.main.delay(env, DWELL_MS, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if token == rt.session.video.token && rt.video_target().is_some() {
                        rt.attach_video(env)?;
                    }
                    Ok(())
                })
            }) {
                report(env, &format!("Could not schedule preview: {e}"));
            }
        }
    }
    fn attach_video(&mut self, env: &mut Env) -> Result<()> {
        let Some((_, slot)) = self.session.video.target else {
            return Ok(());
        };
        let Some(display) = &self.rig.displays[slot] else {
            return Ok(());
        };
        let host = &*display.surface.view;
        let parent = call!(env, host, "getParent", "()Landroid/view/ViewParent;")?.l()?;
        if parent.is_null() {
            return Ok(());
        }
        let ctx = call!(env, host, "getContext", "()Landroid/content/Context;")?.l()?;
        let p = self.h.panels[slot];
        let edge = (p.pick(32., 26.) * p.scale).round() as i32;
        let top = ((p.header_height() + 2.) * p.scale).round() as i32;
        let lp = new!(
            env,
            "android/widget/FrameLayout$LayoutParams",
            "(II)V",
            Int(-1),
            Int(-1)
        )?;
        call!(
            env,
            &lp,
            "setMargins",
            "(IIII)V",
            Int(edge),
            Int(top),
            Int(edge),
            Int(edge)
        )?;
        let callback = new!(
            env,
            "town/aly/kirakira/Snap",
            "(IJF)V",
            Int(self.host.id),
            Long(self.session.video.token),
            Float(p.pick(64., 50.) * p.scale)
        )?;
        let view = new!(
            env,
            "android/view/TextureView",
            "(Landroid/content/Context;)V",
            obj(&ctx)
        )?;
        call!(env, &view, "setImportantForAccessibility", "(I)V", Int(2))?;
        call!(env, &view, "setFocusable", "(Z)V", Bool(false))?;
        call!(env, &view, "setAlpha", "(F)V", Float(0.))?;
        call!(
            env,
            &view,
            "setOutlineProvider",
            "(Landroid/view/ViewOutlineProvider;)V",
            obj(&callback)
        )?;
        call!(env, &view, "setClipToOutline", "(Z)V", Bool(true))?;
        call!(
            env,
            &view,
            "setSurfaceTextureListener",
            "(Landroid/view/TextureView$SurfaceTextureListener;)V",
            obj(&callback)
        )?;
        self.session.video.view = Some(env.new_global_ref(&view)?);
        call!(
            env,
            &parent,
            "addView",
            "(Landroid/view/View;Landroid/view/ViewGroup$LayoutParams;)V",
            obj(&view),
            obj(&lp)
        )?;
        Ok(())
    }
    fn decode_video(&mut self, env: &mut Env, texture: &JObject) -> Result<()> {
        if self.session.video.decoder.is_some() {
            return Ok(());
        }
        let Some((file, _)) = self.session.video.target.clone() else {
            return Ok(());
        };
        let Some(view) = self.session.video.view.as_deref() else {
            return Ok(());
        };
        let listener = call!(
            env,
            view,
            "getSurfaceTextureListener",
            "()Landroid/view/TextureView$SurfaceTextureListener;"
        )?
        .l()?;
        let listener = env.new_global_ref(listener)?;
        if self.session.video.thread.is_none() {
            self.session.video.thread = Some(Queue::worker(env, 1)?);
        }
        let surface = new!(
            env,
            "android/view/Surface",
            "(Landroid/graphics/SurfaceTexture;)V",
            obj(texture)
        )?;
        let surface = env.new_global_ref(surface)?;
        let (id, main, token) = (
            self.host.id,
            self.host.main.clone(),
            self.session.video.token,
        );
        let decoder = Arc::new(Decoder::default());
        self.session.video.decoder = Some(decoder.clone());
        self.session
            .video
            .thread
            .as_ref()
            .unwrap()
            .post(env, move |env| {
                let ok = maybe(env, |env| decoder.start(env, &surface, &listener, &file))
                    .unwrap_or(false);
                release(env, &surface);
                if !ok && !decoder.cancelled() {
                    main.post(env, move |env| {
                        Runtime::with(env, id, (), |env, rt| {
                            rt.snap_event(env, token, VideoEvent::Error)
                        })
                    })?;
                }
                Ok(())
            })
    }
    pub fn snap_event(&mut self, env: &mut Env, token: i64, event: VideoEvent<'_>) -> Result<()> {
        use VideoEvent::*;
        if self.session.video.token != token || self.session.video.view.is_none() {
            return Ok(());
        }
        match event {
            Available(source) => self.decode_video(env, source)?,
            Resized => self.session.video.transform(env)?,
            Destroyed | Error => {
                // Keep this target marked as attempted until selection changes.
                let failed = self.session.video.target.take();
                self.stop_video(env);
                if matches!(event, Error) {
                    self.session.video.target = failed;
                }
                self.sync_music(env);
                self.redraw(env)?;
            }
            VideoSize(w, h) => {
                self.session.video.dimensions = (w, h);
                self.session.video.transform(env)?;
            }
            Info(RENDERING_STARTED) => {
                self.session.video.reveal(env, self.h.hw.motion)?;
                self.sync_music(env);
                self.redraw(env)?;
            }
            Info(_) => {}
        }
        Ok(())
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn texture_always_fills_and_preserves_aspect() {
        assert_eq!(crop(4, 3, 0, 3), None);
        assert_eq!(crop(16, 9, 16, 9), Some((1., 1.)));
        for (w, h, x, y) in [
            (1920, 1080, 640, 480),
            (500, 720, 1920, 1078),
            (640, 480, 320, 240),
        ] {
            let (a, b) = crop(w, h, x, y).unwrap();
            assert!(a >= 1. && b >= 1.);
            assert!(((w as f32 * a) / (h as f32 * b) - x as f32 / y as f32).abs() < 0.001);
        }
    }
}

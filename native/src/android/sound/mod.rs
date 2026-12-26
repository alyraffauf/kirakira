//! Android audio boundary. The main thread owns framework handles. Creating
//! and preparing tracks, synthesis and all cache access run on a worker.
use super::*;
use crate::{
    audio::{self, policy::*, track},
    launcher::home::{Cue, Home},
    library::storage::Storage,
    library::{
        files,
        prefs::{AMBIENT_MUSIC, CUSTOM_SHA, CUSTOM_TRACK, Prefs},
    },
};
use jni::{
    JValue::{Bool, Float, Int, Long},
    objects::{Global, JBooleanArray, Reference},
};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
};
type Owned = Global<JObject<'static>>;

const USAGE_GAME: i32 = 14;
const USAGE_MEDIA: i32 = 1;
const CONTENT_TYPE_SONIFICATION: i32 = 4;
const CONTENT_TYPE_MUSIC: i32 = 2;
fn attributes<'a>(env: &mut Env<'a>, game: bool) -> Result<JObject<'a>> {
    let b = new!(env, "android/media/AudioAttributes$Builder", "()V")?;
    call!(
        env,
        &b,
        "setUsage",
        "(I)Landroid/media/AudioAttributes$Builder;",
        Int(if game { USAGE_GAME } else { USAGE_MEDIA })
    )?;
    call!(
        env,
        &b,
        "setContentType",
        "(I)Landroid/media/AudioAttributes$Builder;",
        Int(if game {
            CONTENT_TYPE_SONIFICATION
        } else {
            CONTENT_TYPE_MUSIC
        })
    )?;
    call!(env, &b, "build", "()Landroid/media/AudioAttributes;")?.l()
}
pub(super) fn release(env: &mut Env, handle: &JObject) {
    maybe(env, |env| call!(env, handle, "release", "()V").map(|_| ()));
}
fn cached(path: &Path, make: impl FnOnce() -> Vec<u8>) -> bool {
    if path.metadata().is_ok_and(|m| m.len() > 44) {
        return true;
    }
    let content = make();
    content.len() > 44 && files::replace(path, &content).is_ok()
}

mod effects;
mod focus;
mod haptics;
mod music;
use effects::EffectsState;
pub(super) use effects::Pool;
use focus::Listener;
pub(super) use haptics::Rumble;
use music::TrackState;
pub(super) use music::{Music, open};
#[derive(Default)]
pub struct Sound {
    gate: Gate,
    listener: Option<Listener>,
    effects: EffectsState,
    effects_epoch: u64,
    motor: Option<Rumble>,
    normal: bool,
    external: bool,
    interactive: bool,
    focus: FocusState,
    track: TrackState,
    volume: f32,
    target_volume: f32,
    tick: bool,
    last: i64,
    generation: u64,
}
#[derive(Copy, Clone, PartialEq, Eq)]
pub enum Foreground {
    Hidden,
    Paused,
    Launching,
    Browsing,
}
impl Sound {
    fn state(&mut self, env: &mut Env, ctx: &JObject, video: bool) -> Result<()> {
        let Some(listener) = self.listener.as_ref() else {
            return Ok(());
        };
        self.normal = listener.audible(env)?;
        let power = service(env, ctx, "power")?;
        self.interactive = call!(env, &power, "isInteractive", "()Z")?.z()?;
        let own = self.track.playing() as usize + video as usize;
        self.external = listener.streams(env)? > own;
        Ok(())
    }
    pub fn listen(&mut self, env: &mut Env, ctx: &JObject, id: i32, video: bool) {
        if self.listener.is_none() {
            self.listener = maybe(env, |env| Listener::register(env, ctx, id));
        }
        maybe(env, |env| self.state(env, ctx, video));
        if self.focus == FocusState::Lost && !self.external && !self.track.playing() {
            self.focus = FocusState::Free;
        }
    }

    pub fn close(&mut self, env: &mut Env) {
        self.drop_music(env);
        if let Some(pool) = self.effects.take_pool() {
            pool.close(env);
        }
        if let Some(cb) = self.listener.take() {
            cb.unregister(env);
        }
        self.motor = None;
        self.effects = EffectsState::Uninitialized;
        self.focus = FocusState::Free;
        self.gate = Gate::default();
    }
}

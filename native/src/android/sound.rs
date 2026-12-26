//! Android audio boundary. The main thread owns framework handles. Creating
//! and preparing tracks, synthesis and all cache access run on a worker.
use super::*;
use crate::{
    audio::{self, policy::*, track},
    launcher::home::{Cue, Home},
    library::storage::Storage,
    library::{
        files,
        prefs::{CUSTOM_SHA, CUSTOM_TRACK, Prefs},
    },
};
use jni::{
    JValue::{Bool, Float, Int, Long},
    objects::{Global, JBooleanArray, Reference},
};
use std::{
    collections::HashMap,
    path::{Path, PathBuf},
    sync::Arc,
};
type Owned = Global<JObject<'static>>;

fn attributes<'a>(env: &mut Env<'a>, game: bool) -> Result<JObject<'a>> {
    let b = new!(env, "android/media/AudioAttributes$Builder", "()V")?;
    call!(
        env,
        &b,
        "setUsage",
        "(I)Landroid/media/AudioAttributes$Builder;",
        Int(if game { 14 } else { 1 })
    )?;
    call!(
        env,
        &b,
        "setContentType",
        "(I)Landroid/media/AudioAttributes$Builder;",
        Int(if game { 4 } else { 2 })
    )?;
    call!(env, &b, "build", "()Landroid/media/AudioAttributes;")?.l()
}
pub(super) fn release(env: &mut Env, handle: &JObject) {
    maybe(env, |env| call!(env, handle, "release", "()V").map(|_| ()));
}
struct Listener {
    manager: Owned,
    callback: Owned,
    request: Owned,
}
impl Listener {
    fn audible(&self, env: &mut Env) -> Result<bool> {
        Ok(call!(env, &*self.manager, "getRingerMode", "()I")?.i()? == 2)
    }
    fn register(env: &mut Env, ctx: &JObject, id: i32) -> Result<Self> {
        let manager = service(env, ctx, "audio")?;
        let cb = new!(env, "town/aly/kirakira/AudioEvents", "(I)V", Int(id))?;
        let attrs = attributes(env, false)?;
        let b = new!(
            env,
            "android/media/AudioFocusRequest$Builder",
            "(I)V",
            Int(1)
        )?;
        call!(
            env,
            &b,
            "setAudioAttributes",
            "(Landroid/media/AudioAttributes;)Landroid/media/AudioFocusRequest$Builder;",
            obj(&attrs)
        )?;
        call!(
            env,
            &b,
            "setOnAudioFocusChangeListener",
            "(Landroid/media/AudioManager$OnAudioFocusChangeListener;)Landroid/media/AudioFocusRequest$Builder;",
            obj(&cb)
        )?;
        let request = call!(env, &b, "build", "()Landroid/media/AudioFocusRequest;")?.l()?;
        call!(
            env,
            &manager,
            "registerAudioPlaybackCallback",
            "(Landroid/media/AudioManager$AudioPlaybackCallback;Landroid/os/Handler;)V",
            obj(&cb),
            obj(&JObject::null())
        )?;
        Ok(Self {
            manager: env.new_global_ref(manager)?,
            callback: env.new_global_ref(cb)?,
            request: env.new_global_ref(request)?,
        })
    }
    fn unregister(self, env: &mut Env) {
        maybe(env, |env| {
            call!(
                env,
                &*self.manager,
                "unregisterAudioPlaybackCallback",
                "(Landroid/media/AudioManager$AudioPlaybackCallback;)V",
                obj(&*self.callback)
            )?;
            Ok(())
        });
    }
    fn abandon(&self, env: &mut Env) {
        maybe(env, |env| {
            call!(
                env,
                &*self.manager,
                "abandonAudioFocusRequest",
                "(Landroid/media/AudioFocusRequest;)I",
                obj(&*self.request)
            )?;
            Ok(())
        });
    }
    fn request(&self, env: &mut Env) -> Result<bool> {
        Ok(call!(
            env,
            &*self.manager,
            "requestAudioFocus",
            "(Landroid/media/AudioFocusRequest;)I",
            obj(&*self.request)
        )?
        .i()?
            == 1)
    }
    fn streams(&self, env: &mut Env) -> Result<usize> {
        let list = call!(
            env,
            &*self.manager,
            "getActivePlaybackConfigurations",
            "()Ljava/util/List;"
        )?
        .l()?;
        let count = call!(env, &list, "size", "()I")?.i()?;
        let mut active = 0;
        for index in 0..count.min(128) {
            let entry = call!(env, &list, "get", "(I)Ljava/lang/Object;", Int(index))?.l()?;
            let attrs = call!(
                env,
                &entry,
                "getAudioAttributes",
                "()Landroid/media/AudioAttributes;"
            )?
            .l()?;
            if !attrs.is_null()
                && call!(env, &attrs, "getUsage", "()I")?.i()? == 1
                && call!(env, &attrs, "getContentType", "()I")?.i()? != 4
            {
                active += 1;
            }
            env.delete_local_ref(attrs);
            env.delete_local_ref(entry);
        }
        Ok(active)
    }
}
pub(super) struct Pool {
    pool: Owned,
    ids: HashMap<&'static str, i32>,
}
fn cached(path: &Path, make: impl FnOnce() -> Vec<u8>) -> bool {
    if path.metadata().is_ok_and(|m| m.len() > 44) {
        return true;
    }
    let content = make();
    content.len() > 44 && files::replace(path, &content).is_ok()
}
impl Pool {
    pub(super) fn close(&self, env: &mut Env) {
        release(env, &self.pool);
    }
    pub(super) fn prepare(env: &mut Env, dir: &Path) -> Result<Self> {
        let b = new!(env, "android/media/SoundPool$Builder", "()V")?;
        let attrs = attributes(env, true)?;
        call!(
            env,
            &b,
            "setAudioAttributes",
            "(Landroid/media/AudioAttributes;)Landroid/media/SoundPool$Builder;",
            obj(&attrs)
        )?;
        call!(
            env,
            &b,
            "setMaxStreams",
            "(I)Landroid/media/SoundPool$Builder;",
            Int(6)
        )?;
        let pool = call!(env, &b, "build", "()Landroid/media/SoundPool;")?.l()?;
        let mut ids = HashMap::new();
        for cue in CUES {
            let name = cue.id();
            let path = dir.join("sfx-v1").join(format!("{name}.wav"));
            if cached(&path, || {
                audio::cue(&name.to_ascii_uppercase(), duration(cue))
            }) {
                let path = env.new_string(path.to_string_lossy())?;
                let id = call!(
                    env,
                    &pool,
                    "load",
                    "(Ljava/lang/String;I)I",
                    obj(&path),
                    Int(1)
                )?
                .i()?;
                if id != 0 {
                    ids.insert(name, id);
                }
            }
        }
        Ok(Self {
            pool: env.new_global_ref(pool)?,
            ids,
        })
    }
    fn play(&self, env: &mut Env, cue: Cue, volume: f32, rate: f32) -> Result<()> {
        if let Some(&id) = self.ids.get(cue.id()) {
            call!(
                env,
                &*self.pool,
                "play",
                "(IFFIIF)I",
                Int(id),
                Float(volume),
                Float(volume),
                Int(priority(cue)),
                Int(0),
                Float(rate)
            )?;
        }
        Ok(())
    }
}
// Android VibrationEffect.Composition, VibrationEffect and HapticFeedbackConstants.
impl Primitive {
    fn android_id(self) -> i32 {
        match self {
            Self::Click => 1,
            Self::Thud => 2,
            Self::QuickRise => 4,
            Self::Tick => 7,
            Self::LowTick => 8,
        }
    }
}
impl PredefinedEffect {
    fn android_id(self) -> i32 {
        match self {
            Self::Click => 0,
            Self::DoubleClick => 1,
            Self::Tick => 2,
            Self::HeavyClick => 5,
        }
    }
}
impl Feedback {
    fn android_id(self) -> i32 {
        match self {
            Self::LongPress => 0,
            Self::ClockTick => 4,
            Self::ContextClick => 6,
            Self::Confirm => 16,
            Self::Reject => 17,
        }
    }
}
pub(super) struct Rumble {
    motor: Owned,
    effects: HashMap<Pulse, Owned>,
}
fn make_effect<'a>(env: &mut Env<'a>, plan: Vibration) -> Result<JObject<'a>> {
    match plan {
        Vibration::Composition(steps) => {
            let compose = static_call!(
                env,
                "android/os/VibrationEffect",
                "startComposition",
                "()Landroid/os/VibrationEffect$Composition;"
            )?
            .l()?;
            for &(id, gain, delay) in steps {
                call!(
                    env,
                    &compose,
                    "addPrimitive",
                    "(IFI)Landroid/os/VibrationEffect$Composition;",
                    Int(id.android_id()),
                    Float(gain),
                    Int(delay)
                )?;
            }
            call!(env, &compose, "compose", "()Landroid/os/VibrationEffect;")?.l()
        }
        Vibration::OneShot(ms, strength) => static_call!(
            env,
            "android/os/VibrationEffect",
            "createOneShot",
            "(JI)Landroid/os/VibrationEffect;",
            Long(ms),
            Int(strength)
        )?
        .l(),
        Vibration::Predefined(id) => static_call!(
            env,
            "android/os/VibrationEffect",
            "createPredefined",
            "(I)Landroid/os/VibrationEffect;",
            Int(id.android_id())
        )?
        .l(),
    }
}
impl Rumble {
    pub(super) fn probe(env: &mut Env, ctx: &JObject) -> Result<Option<Self>> {
        let manager = service(env, ctx, "vibrator_manager")?;
        let v = call!(
            env,
            &manager,
            "getDefaultVibrator",
            "()Landroid/os/Vibrator;"
        )?
        .l()?;
        if !call!(env, &v, "hasVibrator", "()Z")?.z()? {
            return Ok(None);
        }
        let mut caps = Motor {
            amplitude: call!(env, &v, "hasAmplitudeControl", "()Z")?.z()?,
            ..Motor::default()
        };
        let probes = [
            (Primitive::Click, &mut caps.click),
            (Primitive::Tick, &mut caps.tick),
            (Primitive::LowTick, &mut caps.low),
            (Primitive::Thud, &mut caps.thud),
            (Primitive::QuickRise, &mut caps.rise),
        ];
        let keys = env.new_int_array(probes.len())?;
        keys.set_region(
            env,
            0,
            &probes.each_ref().map(|(kind, _)| kind.android_id()),
        )?;
        let supported = call!(env, &v, "arePrimitivesSupported", "([I)[Z", obj(&keys))?.l()?;
        let mut flags = probes.each_ref().map(|_| false);
        env.cast_local::<JBooleanArray>(supported)?
            .get_region(env, 0, &mut flags)?;
        for ((_, supported), flag) in probes.into_iter().zip(flags) {
            *supported = flag;
        }
        let mut effects = HashMap::new();
        for p in PULSES {
            if let Some(effect) = maybe(env, |env| {
                let effect = make_effect(env, p.effect(caps))?;
                env.new_global_ref(effect)
            }) {
                effects.insert(p, effect);
            }
        }
        Ok(Some(Self {
            motor: env.new_global_ref(v)?,
            effects,
        }))
    }
    fn play(&self, env: &mut Env, p: Pulse) -> Result<bool> {
        if let Some(effect) = self.effects.get(&p) {
            call!(
                env,
                &*self.motor,
                "vibrate",
                "(Landroid/os/VibrationEffect;)V",
                obj(&**effect)
            )?;
            return Ok(true);
        }
        Ok(false)
    }
}

#[derive(Clone, PartialEq, Eq)]
pub(super) struct Theme {
    id: &'static str,
    night: bool,
    pub(super) custom: String,
    sha: String,
}
impl Theme {
    pub(super) fn source(&self, storage: &Storage, p: &Prefs) -> PathBuf {
        if let Some(file) = track::resolve(p, &storage.private) {
            return file;
        }
        self.bundled(storage)
    }
    pub(super) fn bundled(&self, storage: &Storage) -> PathBuf {
        let path = storage
            .cache
            .join("bgm-v1")
            .join(format!("{}.wav", self.id.to_ascii_lowercase()));
        cached(&path, || audio::theme(self.id, self.night));
        path
    }
}
pub(super) fn open(env: &mut Env, file: &Path) -> Result<Option<Owned>> {
    let mp = new!(env, "android/media/MediaPlayer", "()V")?;
    let ready = maybe(env, |env| {
        let attr = attributes(env, false)?;
        call!(
            env,
            &mp,
            "setAudioAttributes",
            "(Landroid/media/AudioAttributes;)V",
            obj(&attr)
        )?;
        let path = env.new_string(file.to_string_lossy())?;
        call!(
            env,
            &mp,
            "setDataSource",
            "(Ljava/lang/String;)V",
            obj(&path)
        )?;
        call!(env, &mp, "setLooping", "(Z)V", Bool(true))?;
        call!(env, &mp, "setVolume", "(FF)V", Float(0.), Float(0.))?;
        call!(env, &mp, "prepare", "()V")?;
        Ok(())
    })
    .is_some();
    if ready {
        Ok(Some(env.new_global_ref(mp)?))
    } else {
        release(env, &mp);
        Ok(None)
    }
}
#[derive(Default)]
pub struct Sound {
    gate: Gate,
    listener: Option<Listener>,
    pool: Option<Arc<Pool>>,
    loading: jobs::InFlight,
    effects_epoch: u64,
    prepared: bool,
    motor: Option<Rumble>,
    normal: bool,
    external: bool,
    interactive: bool,
    focus: FocusState,
    key: Option<Theme>,
    player: Option<Owned>,
    playing: bool,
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
    pub(super) fn drop_music(&mut self, env: &mut Env) {
        self.generation += 1;
        self.tick = false;
        self.key = None;
        if let Some(track) = self.player.take() {
            release(env, &track);
        }
        self.volume = 0.;
        self.playing = false;
        if self.focus != FocusState::Free && self.focus != FocusState::Lost {
            if let Some(listener) = &self.listener {
                listener.abandon(env);
            }
            self.focus = FocusState::Free;
        }
    }
    pub fn close(&mut self, env: &mut Env) {
        self.drop_music(env);
        if let Some(pool) = self.pool.take() {
            pool.close(env);
        }
        if let Some(cb) = self.listener.take() {
            cb.unregister(env);
        }
        self.motor = None;
        self.effects_epoch = self.effects_epoch.wrapping_add(1);
        self.loading = jobs::InFlight::default();
        self.prepared = false;
        self.focus = FocusState::Free;
        self.gate = Gate::default();
    }
    fn state(&mut self, env: &mut Env, ctx: &JObject, video: bool) -> Result<()> {
        let Some(listener) = self.listener.as_ref() else {
            return Ok(());
        };
        self.normal = listener.audible(env)?;
        let power = service(env, ctx, "power")?;
        self.interactive = call!(env, &power, "isInteractive", "()Z")?.z()?;
        let own = self.playing as usize + video as usize;
        self.external = listener.streams(env)? > own;
        Ok(())
    }
    pub fn listen(&mut self, env: &mut Env, ctx: &JObject, id: i32, video: bool) {
        if self.listener.is_none() {
            self.listener = maybe(env, |env| Listener::register(env, ctx, id));
        }
        maybe(env, |env| self.state(env, ctx, video));
        if self.focus == FocusState::Lost && !self.external && !self.playing {
            self.focus = FocusState::Free;
        }
    }
    pub fn focus_change(&mut self, change: i32) -> bool {
        if self.listener.is_none() {
            return false;
        }
        self.focus = match change {
            1 => FocusState::Granted,
            -1 => FocusState::Lost,
            -2 => FocusState::Transient,
            -3 => FocusState::Ducked,
            _ => return false,
        };
        true
    }

    pub fn prepare(&mut self, env: &mut Env, effects: bool) -> Option<(u64, Arc<()>)> {
        if !effects && let Some(pool) = self.pool.take() {
            pool.close(env);
        }
        if self.loading.active() || self.prepared && (!effects || self.pool.is_some()) {
            return None;
        }
        self.effects_epoch = self.effects_epoch.wrapping_add(1);
        Some((self.effects_epoch, self.loading.start()))
    }
    pub fn ready(
        &mut self,
        epoch: u64,
        motor: Option<Rumble>,
        pool: &mut Option<Arc<Pool>>,
        effects: bool,
    ) {
        if epoch != self.effects_epoch {
            return;
        }
        self.motor = motor;
        self.prepared = true;
        if self.pool.is_none() && effects {
            self.pool = pool.take();
        }
    }
    pub fn pulse(&mut self, env: &mut Env, view: Option<&JObject>, time: i64, kind: Pulse) {
        if !self.gate.pulse(time, kind) {
            return;
        }
        if let Some(rumble) = &self.motor
            && maybe(env, |env| rumble.play(env, kind)).unwrap_or(false)
        {
            return;
        }
        if let Some(host) = view {
            maybe(env, |env| {
                call!(
                    env,
                    host,
                    "performHapticFeedback",
                    "(I)Z",
                    Int(kind.fallback().android_id())
                )?
                .z()
            });
        }
    }
    pub fn cue(&mut self, env: &mut Env, time: i64, cue: Cue, dir: i32, video: bool) {
        if let Some(pool) = &self.pool
            && self.normal
            && let Some((volume, rate)) = self.gate.sound(time, cue, dir, self.external || video)
        {
            maybe(env, |env| pool.play(env, cue, volume, rate));
        }
    }
    pub fn music(
        &mut self,
        env: &mut Env,
        h: &Home,
        foreground: Foreground,
        video: bool,
    ) -> Result<Music> {
        let enabled =
            foreground != Foreground::Hidden && h.prefs.flag("appearance.ambientMusic", true);
        let target = Target::evaluate(MusicContext {
            enabled,
            foreground: self.interactive
                && matches!(foreground, Foreground::Launching | Foreground::Browsing),
            launching: foreground == Foreground::Launching,
            suppressed: video || self.external || !self.normal,
            focus: self.focus,
        });
        let current = now(env)?;
        if target.volume == 0. && (target.fade == 0 || !self.playing) {
            if target.release && (self.key.is_some() || self.player.is_some()) {
                self.drop_music(env);
            }
            return Ok(Music::Idle);
        }
        if target.volume > 0. {
            let theme = h.palette();
            let key = Theme {
                id: theme.id,
                night: theme.dark,
                custom: h.prefs.string(CUSTOM_TRACK).into(),
                sha: h.prefs.string(CUSTOM_SHA).into(),
            };
            if self.key.as_ref() != Some(&key) {
                self.drop_music(env);
                self.key = Some(key.clone());
                return Ok(Music::Load(key, self.generation));
            }
        }
        let Some(player) = self.player.as_ref() else {
            return Ok(Music::Idle);
        };
        if !self.playing && target.volume > 0. {
            if self.focus == FocusState::Free {
                let Some(listener) = &self.listener else {
                    return Ok(Music::Idle);
                };
                if !listener.request(env)? {
                    self.focus = FocusState::Lost;
                    self.drop_music(env);
                    return Ok(Music::Idle);
                }
                self.focus = FocusState::Granted;
            }
            call!(env, &**player, "start", "()V")?;
            self.playing = true;
            self.last = current;
        }
        if self.target_volume != target.volume {
            self.target_volume = target.volume;
            self.last = current;
        }
        let volume = target.step(self.volume, current - self.last);
        if volume != self.volume {
            call!(
                env,
                &**player,
                "setVolume",
                "(FF)V",
                Float(volume),
                Float(volume)
            )?;
            self.volume = volume;
            self.last = current;
        }
        if volume == target.volume {
            if volume == 0. {
                if target.release {
                    self.drop_music(env);
                } else if self.playing {
                    call!(env, &**player, "pause", "()V")?;
                    self.playing = false;
                }
            }
        } else if !self.tick {
            self.tick = true;
            return Ok(Music::Tick(self.generation));
        }
        Ok(Music::Idle)
    }
    pub fn begin_tick(&mut self, generation: u64) -> bool {
        if self.generation != generation {
            return false;
        }
        self.tick = false;
        true
    }
    pub fn set_track(&mut self, generation: u64, key: &Theme, player: &mut Option<Owned>) -> bool {
        if generation != self.generation || self.key.as_ref() != Some(key) {
            return false;
        }
        self.player = player.take();
        true
    }
}
pub enum Music {
    Idle,
    Load(Theme, u64),
    Tick(u64),
}

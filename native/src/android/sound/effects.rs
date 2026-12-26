use super::*;
use std::sync::Arc;
pub(in crate::android) struct Pool {
    pool: Owned,
    ids: HashMap<&'static str, i32>,
}
impl Pool {
    pub(in crate::android) fn close(&self, env: &mut Env) {
        release(env, &self.pool);
    }
    pub(in crate::android) fn prepare(env: &mut Env, dir: &Path) -> Result<Self> {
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

#[derive(Default)]
pub(super) enum EffectsState {
    #[default]
    Uninitialized,
    Loading {
        epoch: u64,
        job: jobs::InFlight,
    },
    Ready(Option<Arc<Pool>>),
}
impl EffectsState {
    pub(super) fn take_pool(&mut self) -> Option<Arc<Pool>> {
        if let Self::Ready(pool) = self {
            pool.take()
        } else {
            None
        }
    }
}
impl Sound {
    pub fn prepare(&mut self, env: &mut Env, effects: bool) -> Option<(u64, Arc<()>)> {
        if !effects && let Some(pool) = self.effects.take_pool() {
            pool.close(env);
        }
        self.begin_effects(effects)
    }
    fn begin_effects(&mut self, effects: bool) -> Option<(u64, Arc<()>)> {
        if matches!(&self.effects, EffectsState::Loading { job, .. } if job.active())
            || matches!(&self.effects, EffectsState::Ready(pool) if !effects || pool.is_some())
        {
            return None;
        }

        self.effects_epoch = self.effects_epoch.wrapping_add(1);
        let mut job = jobs::InFlight::default();
        let ticket = job.start();
        self.effects = EffectsState::Loading {
            epoch: self.effects_epoch,
            job,
        };
        Some((self.effects_epoch, ticket))
    }
    pub fn ready(
        &mut self,
        epoch: u64,
        motor: Option<Rumble>,
        pool: &mut Option<Arc<Pool>>,
        effects: bool,
    ) {
        if !matches!(self.effects, EffectsState::Loading {epoch:active,..} if active == epoch) {
            return;
        }
        self.motor = motor;
        self.effects = EffectsState::Ready(if effects { pool.take() } else { None });
    }
    pub fn cue(&mut self, env: &mut Env, time: i64, cue: Cue, dir: i32, video: bool) {
        if let EffectsState::Ready(Some(pool)) = &self.effects
            && self.normal
            && let Some((volume, rate)) = self.gate.sound(time, cue, dir, self.external || video)
        {
            maybe(env, |env| pool.play(env, cue, volume, rate));
        }
    }
}

#[test]
fn rejected_effects_load_can_retry_without_accepting_a_stale_completion() {
    let mut sound = Sound::default();
    let (first, ticket) = sound.begin_effects(true).unwrap();
    assert!(sound.begin_effects(true).is_none());
    drop(ticket);
    let (second, _ticket) = sound.begin_effects(true).unwrap();
    sound.ready(first, None, &mut None, true);
    assert!(sound.begin_effects(true).is_none());
    assert!(matches!(sound.effects, EffectsState::Loading { .. }));
    sound.ready(second, None, &mut None, false);
    assert!(matches!(sound.effects, EffectsState::Ready(None)));
}

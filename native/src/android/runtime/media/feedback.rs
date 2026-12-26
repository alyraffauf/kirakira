//! Schedule work on the activity queues. Audio focus and playback belong to Sound.
use crate::android::{
    runtime::Runtime,
    sound::{Music, Pool, Rumble, open, release},
    *,
};
use crate::audio::policy::Pulse;
impl Runtime {
    pub fn audio_state(&mut self, env: &mut Env) {
        if self.role == 0 && self.visible {
            self.sound
                .listen(env, &self.activity, self.id, self.video.playing());
        }
    }
    pub fn focus_change(&mut self, env: &mut Env, change: i32) {
        if self.sound.focus_change(change) {
            self.sync_music(env);
        }
    }
    fn warm_sounds(&mut self, env: &mut Env) -> Result<()> {
        let effects = self.h.prefs.flag("appearance.uiSounds", true);
        let Some((epoch, loading)) = self.sound.prepare(env, effects) else {
            return Ok(());
        };
        let id = self.id;
        let main = self.main.clone();
        let ctx = self.context.clone();
        let cache = self.h.storage.cache.clone();
        self.worker.post(env, move |env| {
            let motor = maybe(env, |env| Rumble::probe(env, &ctx)).flatten();
            let prepared = if effects {
                maybe(env, |env| Pool::prepare(env, &cache)).map(std::sync::Arc::new)
            } else {
                None
            };
            let mut pool = prepared.clone();
            let posted = main.post(env, move |env| {
                Runtime::with(env, id, (), |_, rt| {
                    drop(loading);
                    rt.sound.ready(
                        epoch,
                        motor,
                        &mut pool,
                        rt.visible && rt.h.prefs.flag("appearance.uiSounds", true),
                    );
                    Ok(())
                })?;
                if let Some(unused) = pool {
                    unused.close(env);
                }
                Ok(())
            });
            if posted.is_err()
                && let Some(unused) = prepared
            {
                clear(env);
                unused.close(env);
            }
            posted
        })
    }
    pub fn pulse(&mut self, env: &mut Env, kind: Pulse) {
        if self.role != 0
            || !self.visible
            || !self.h.hw.haptic_feedback_enabled
            || !self.h.prefs.flag("appearance.haptics", true)
        {
            return;
        }
        let view = self.displays[self.h.grid_slot()]
            .as_ref()
            .map(|d| &**d.surface.view);
        self.sound.pulse(env, view, self.h.now, kind);
    }
    pub fn sync_audio(&mut self, env: &mut Env) {
        let cue = self.h.cue.take();
        if self.role != 0 || !self.visible {
            return;
        }
        if let Err(error) = self.warm_sounds(env) {
            report(env, &format!("Sound preparation unavailable: {error}"));
        }
        if let Some((cue, dir)) = cue {
            self.pulse(env, Pulse::from(cue));
            if !self.h.hw.muted && self.h.hw.volume > 0 {
                self.sound
                    .cue(env, self.h.now, cue, dir, self.video.playing());
            }
        }
        self.sync_music(env);
    }
    pub fn sync_music(&mut self, env: &mut Env) {
        if let Err(e) = self.music(env) {
            report(env, &format!("Music playback unavailable: {e}"));
            self.sound.drop_music(env);
        }
    }
    fn music(&mut self, env: &mut Env) -> Result<()> {
        let id = self.id;
        match self
            .sound
            .music(env, &self.h, self.foreground(), self.video.playing())?
        {
            Music::Idle => Ok(()),
            Music::Tick(generation) => self.main.delay(env, 35, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.sound.begin_tick(generation) {
                        rt.sync_music(env);
                    }
                    Ok(())
                })
            }),
            Music::Load(key, generation) => {
                let main = self.main.clone();
                let storage = self.h.storage.clone();
                let prefs = self.h.prefs.clone();
                self.worker.post(env, move |env| {
                    let file = key.source(&storage, &prefs);
                    let mut player = maybe(env, |env| open(env, &file)).flatten();
                    if player.is_none() && !key.custom.is_empty() {
                        player = maybe(env, |env| open(env, &key.bundled(&storage))).flatten();
                    }
                    main.post(env, move |env| {
                        Runtime::with(env, id, (), |env, rt| {
                            if rt.visible && rt.sound.set_track(generation, &key, &mut player) {
                                rt.sync_music(env);
                            }
                            Ok(())
                        })?;
                        if let Some(unused) = player {
                            release(env, &unused);
                        }
                        Ok(())
                    })
                })
            }
        }
    }
}

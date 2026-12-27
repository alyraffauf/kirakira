//! Schedule work on the activity queues. Audio focus and playback belong to Sound.
use crate::android::{
    runtime::Runtime,
    sound::{Music, Pool, Rumble, open, release},
    *,
};
use crate::audio::policy::Pulse;
impl Runtime {
    pub fn audio_state(&mut self, env: &mut Env) {
        if self.host.role == 0 && self.life.visible() {
            self.session.sound.listen(
                env,
                &self.host.activity,
                self.host.id,
                self.session.video.playing(),
            );
        }
    }
    pub fn focus_change(&mut self, env: &mut Env, change: i32) {
        if self.session.sound.focus_change(change) {
            self.sync_music(env);
        }
    }
    fn warm_sounds(&mut self, env: &mut Env) -> Result<()> {
        let effects = self.h.prefs.flag("appearance.uiSounds", true);
        let Some((epoch, loading)) = self.session.sound.prepare(env, effects) else {
            return Ok(());
        };
        let id = self.host.id;
        let main = self.host.main.clone();
        let ctx = self.host.context.clone();
        let cache = self.h.storage.cache.clone();
        self.host.worker.post(env, move |env| {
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
                    rt.session.sound.ready(
                        epoch,
                        motor,
                        &mut pool,
                        rt.life.visible() && rt.h.prefs.flag("appearance.uiSounds", true),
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
        if self.host.role != 0
            || !self.life.visible()
            || !self.h.hw.haptic_feedback_enabled
            || !self.h.prefs.flag("appearance.haptics", true)
        {
            return;
        }
        let view = self.rig.displays[self.h.grid_slot()]
            .as_ref()
            .map(|d| &**d.surface.view);
        self.session.sound.pulse(env, view, self.h.now, kind);
    }
    pub fn sync_audio(&mut self, env: &mut Env) {
        let cue = self.h.cue.take();
        if self.host.role != 0 || !self.life.visible() {
            return;
        }
        if let Err(error) = self.warm_sounds(env) {
            report(env, &format!("Sound preparation unavailable: {error}"));
        }
        if let Some((cue, dir)) = cue {
            self.pulse(env, Pulse::from(cue));
            if !self.h.hw.muted && self.h.hw.volume > 0 {
                self.session
                    .sound
                    .cue(env, self.h.now, cue, dir, self.session.video.playing());
            }
        }
        self.sync_music(env);
    }
    pub fn sync_music(&mut self, env: &mut Env) {
        if let Err(e) = self.music(env) {
            report(env, &format!("Music playback unavailable: {e}"));
            self.session.sound.drop_music(env);
        }
    }
    fn music(&mut self, env: &mut Env) -> Result<()> {
        let id = self.host.id;
        match self.session.sound.music(
            env,
            &self.h,
            self.foreground(),
            self.session.video.playing(),
        )? {
            Music::Idle => Ok(()),
            Music::Tick(generation) => self.host.main.delay(env, 35, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.session.sound.begin_tick(generation) {
                        rt.sync_music(env);
                    }
                    Ok(())
                })
            }),
            Music::Load(key, generation) => {
                let main = self.host.main.clone();
                let storage = self.h.storage.clone();
                let prefs = self.h.prefs.clone();
                self.host.worker.post(env, move |env| {
                    let file = key.source(&storage, &prefs);
                    let mut player = maybe(env, |env| open(env, &file)).flatten();
                    if player.is_none() && !key.custom.is_empty() {
                        player = maybe(env, |env| open(env, &key.bundled(&storage))).flatten();
                    }
                    main.post(env, move |env| {
                        Runtime::with(env, id, (), |env, rt| {
                            if rt.life.visible()
                                && rt.session.sound.set_track(generation, &key, &mut player)
                            {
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

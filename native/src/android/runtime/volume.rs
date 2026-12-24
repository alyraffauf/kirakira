use crate::android::{
    hardware::{Volume, audio, set_window, volume},
    runtime::Runtime,
    *,
};
impl Runtime {
    pub fn window_level(&mut self, env: &mut Env, level: Option<i32>) -> Result<()> {
        self.brightness_override = level;
        let value = level.map_or(-1., |n| n as f32 / 100.);
        for display in self.displays.iter().flatten() {
            let host = display.peer.as_deref().unwrap_or(&self.activity);
            set_window(env, host, value)?;
        }
        Ok(())
    }
    pub fn volume_key(&mut self, env: &mut Env, key: i32, down: bool) -> Result<bool> {
        if !down {
            return Ok(self.handled_volume);
        }
        self.handled_volume = false;
        let level = match key {
            24 => Volume::Up,
            25 => Volume::Down,
            164 => Volume::ToggleMute,
            _ => return Ok(false),
        };
        if maybe(env, |env| volume(env, &self.activity, level)).is_none() {
            return Ok(false);
        }
        self.handled_volume = true;
        audio(env, &self.activity, &mut self.h.hw)?;
        if !self
            .sheets
            .current()
            .is_some_and(|s| matches!(s.body, crate::launcher::panels::Body::Quick(_)))
        {
            let id = self.id;
            let stop = now(env)? + 1800;
            self.volume_until = stop;
            self.main.delay(env, 250, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.volume_until == stop
                        && let Some(display) = &rt.displays[0]
                    {
                        let desc = if rt.h.hw.muted {
                            "Volume muted".into()
                        } else {
                            format!("Volume {} percent", rt.h.hw.volume_percent())
                        };
                        let label = env.new_string(desc)?;
                        call!(
                            env,
                            &*display.surface.view,
                            "announceForAccessibility",
                            "(Ljava/lang/CharSequence;)V",
                            obj(&label)
                        )?;
                    }
                    Ok(())
                })
            })?;
            self.main.delay(env, 1800, move |env| {
                Runtime::with(env, id, (), |env, rt| {
                    if rt.volume_until == stop {
                        rt.volume_until = 0;
                        rt.redraw(env)?;
                    }
                    Ok(())
                })
            })?;
        }
        self.redraw(env)?;
        Ok(true)
    }
}

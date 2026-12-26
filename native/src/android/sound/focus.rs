use super::*;
const RINGER_MODE_NORMAL: i32 = 2;
const AUDIOFOCUS_GAIN: i32 = 1;
const AUDIOFOCUS_LOSS: i32 = -1;
const AUDIOFOCUS_LOSS_TRANSIENT: i32 = -2;
const AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: i32 = -3;
const AUDIOFOCUS_REQUEST_GRANTED: i32 = 1;

pub(super) struct Listener {
    manager: Owned,
    callback: Owned,
    request: Owned,
}
impl Listener {
    pub(super) fn audible(&self, env: &mut Env) -> Result<bool> {
        Ok(call!(env, &*self.manager, "getRingerMode", "()I")?.i()? == RINGER_MODE_NORMAL)
    }
    pub(super) fn register(env: &mut Env, ctx: &JObject, id: i32) -> Result<Self> {
        let manager = service(env, ctx, "audio")?;
        let cb = new!(env, "town/aly/kirakira/AudioEvents", "(I)V", Int(id))?;
        let attrs = attributes(env, false)?;
        let b = new!(
            env,
            "android/media/AudioFocusRequest$Builder",
            "(I)V",
            Int(AUDIOFOCUS_GAIN)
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
    pub(super) fn unregister(self, env: &mut Env) {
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
    pub(super) fn abandon(&self, env: &mut Env) {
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
    pub(super) fn request(&self, env: &mut Env) -> Result<bool> {
        Ok(call!(
            env,
            &*self.manager,
            "requestAudioFocus",
            "(Landroid/media/AudioFocusRequest;)I",
            obj(&*self.request)
        )?
        .i()?
            == AUDIOFOCUS_REQUEST_GRANTED)
    }
    pub(super) fn streams(&self, env: &mut Env) -> Result<usize> {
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
                && call!(env, &attrs, "getUsage", "()I")?.i()? == USAGE_MEDIA
                && call!(env, &attrs, "getContentType", "()I")?.i()? != CONTENT_TYPE_SONIFICATION
            {
                active += 1;
            }
            env.delete_local_ref(attrs);
            env.delete_local_ref(entry);
        }
        Ok(active)
    }
}
impl Sound {
    pub fn focus_change(&mut self, change: i32) -> bool {
        if self.listener.is_none() {
            return false;
        }
        self.focus = match change {
            AUDIOFOCUS_GAIN => FocusState::Granted,
            AUDIOFOCUS_LOSS => FocusState::Lost,
            AUDIOFOCUS_LOSS_TRANSIENT => FocusState::Transient,
            AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK => FocusState::Ducked,
            _ => return false,
        };
        true
    }
}

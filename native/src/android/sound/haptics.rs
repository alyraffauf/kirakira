use super::*;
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
pub(in crate::android) struct Rumble {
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
    pub(in crate::android) fn probe(env: &mut Env, ctx: &JObject) -> Result<Option<Self>> {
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

impl Sound {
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
}

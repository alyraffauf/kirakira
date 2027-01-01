use super::*;
use crate::device::{Hardware, Network, Transport};
use jni::{
    JValue::Int,
    objects::{JIntArray, JObjectArray, Reference},
};

pub fn clock(env: &mut Env, ctx: &JObject) -> Result<(String, String, u32)> {
    static DISCOVER: std::sync::Once = std::sync::Once::new();
    DISCOVER.call_once(|| {
        if let Some(packs) = maybe(env, |env| super::system::icon_packs(env, ctx)) {
            crate::library::icon_pack::set_packs(packs);
        }
    });
    let date = new!(env, "java/util/Date", "()V")?;
    let format = static_call!(
        env,
        "android/text/format/DateFormat",
        "getTimeFormat",
        "(Landroid/content/Context;)Ljava/text/DateFormat;",
        obj(ctx)
    )?
    .l()?;
    let clock = call!(
        env,
        &format,
        "format",
        "(Ljava/util/Date;)Ljava/lang/String;",
        obj(&date)
    )?
    .l()?;
    let locale = static_call!(
        env,
        "java/util/Locale",
        "getDefault",
        "()Ljava/util/Locale;"
    )?
    .l()?;
    if let Ok(lang) = call!(env, &locale, "getLanguage", "()Ljava/lang/String;").and_then(|v| v.l())
        && let Ok(tag) = string(env, lang)
    {
        crate::launcher::language::set_system(&tag);
    }
    let skeleton = env.new_string("EEEMMMd")?;
    let pattern = static_call!(
        env,
        "android/text/format/DateFormat",
        "getBestDateTimePattern",
        "(Ljava/util/Locale;Ljava/lang/String;)Ljava/lang/String;",
        obj(&locale),
        obj(&skeleton)
    )?
    .l()?;
    let day = static_call!(
        env,
        "android/text/format/DateFormat",
        "format",
        "(Ljava/lang/CharSequence;Ljava/util/Date;)Ljava/lang/CharSequence;",
        obj(&pattern),
        obj(&date)
    )?
    .l()?;
    let month = call!(env, &date, "getMonth", "()I")?.i()? as u32 + 1;
    Ok((string(env, clock)?, text(env, &day)?, month))
}
pub fn network(env: &mut Env, ctx: &JObject) -> Result<Network> {
    let service = service(env, ctx, "connectivity")?;
    let network = call!(env, &service, "getActiveNetwork", "()Landroid/net/Network;")?.l()?;
    if network.is_null() {
        return Ok(Network::default());
    }
    let caps = call!(
        env,
        &service,
        "getNetworkCapabilities",
        "(Landroid/net/Network;)Landroid/net/NetworkCapabilities;",
        obj(&network)
    )?
    .l()?;
    if caps.is_null() {
        return Ok(Network::default());
    }
    let mut transport = Transport::Other;
    for (i, kind) in [
        (4, Transport::Vpn),
        (1, Transport::Wifi),
        (3, Transport::Ethernet),
        (0, Transport::Mobile),
    ] {
        if call!(env, &caps, "hasTransport", "(I)Z", Int(i))?.z()? {
            transport = kind;
            break;
        }
    }
    let verified = call!(env, &caps, "hasCapability", "(I)Z", Int(16))?.z()?;
    let captive = call!(env, &caps, "hasCapability", "(I)Z", Int(17))?.z()?;
    let info = call!(
        env,
        &caps,
        "getTransportInfo",
        "()Landroid/net/TransportInfo;"
    )?
    .l()?;
    let (frequency, rssi) =
        if !info.is_null() && env.is_instance_of(&info, jstr!("android/net/wifi/WifiInfo"))? {
            (
                call!(env, &info, "getFrequency", "()I")?.i()?,
                call!(env, &info, "getRssi", "()I")?.i()?,
            )
        } else {
            (0, call!(env, &caps, "getSignalStrength", "()I")?.i()?)
        };
    Ok(Network::connected(
        transport,
        crate::device::NetworkReading {
            verified,
            captive,
            frequency_mhz: frequency,
            rssi_dbm: rssi,
        },
    ))
}
fn battery(env: &mut Env, ctx: &JObject) -> Result<Option<crate::device::BatteryStatus>> {
    let action = env.new_string("android.intent.action.BATTERY_CHANGED")?;
    let filter = new!(
        env,
        "android/content/IntentFilter",
        "(Ljava/lang/String;)V",
        obj(&action)
    )?;
    let intent = call!(
        env,
        ctx,
        "registerReceiver",
        "(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;)Landroid/content/Intent;",
        obj(&JObject::null()),
        obj(&filter)
    )?.l()?;
    let service = service(env, ctx, "batterymanager")?;
    let pct = call!(env, &service, "getIntProperty", "(I)I", Int(4))?.i()?;
    if intent.is_null() {
        return Ok(Hardware::battery(crate::device::BatteryReading {
            level: -1,
            scale: 0,
            status: 0,
            plugged: 0,
            fallback: pct,
        }));
    }
    let mut get = |key: &str, default: i32| -> Result<i32> {
        let name = env.new_string(key)?;
        call!(
            env,
            &intent,
            "getIntExtra",
            "(Ljava/lang/String;I)I",
            obj(&name),
            Int(default)
        )?
        .i()
    };
    Ok(Hardware::battery(crate::device::BatteryReading {
        level: get("level", -1)?,
        scale: get("scale", 100)?,
        status: get("status", 0)?,
        plugged: get("plugged", 0)?,
        fallback: pct,
    }))
}
pub fn audio(env: &mut Env, ctx: &JObject, hw: &mut Hardware) -> Result<()> {
    let audio = service(env, ctx, "audio")?;
    hw.max_volume = call!(env, &audio, "getStreamMaxVolume", "(I)I", Int(3))?.i()?;
    hw.volume = call!(env, &audio, "getStreamVolume", "(I)I", Int(3))?.i()?;
    hw.muted = call!(env, &audio, "isStreamMute", "(I)Z", Int(3))?.z()? || hw.volume == 0;
    let devices = call!(
        env,
        &audio,
        "getDevices",
        "(I)[Landroid/media/AudioDeviceInfo;",
        Int(2)
    )?
    .l()?;
    let devices = env.cast_local::<JObjectArray>(devices)?;
    hw.bluetooth = None;
    for i in 0..devices.len(env)? {
        let bluetooth = env.with_local_frame(8, |env| -> Result<Option<String>> {
            let device = devices.get_element(env, i)?;
            let kind = call!(env, &device, "getType", "()I")?.i()?;
            if matches!(kind, 7 | 8 | 23 | 26 | 27 | 30) {
                let name =
                    call!(env, &device, "getProductName", "()Ljava/lang/CharSequence;")?.l()?;
                return Ok(Some(text(env, &name)?));
            }
            Ok(None)
        })?;
        if bluetooth.is_some() {
            hw.bluetooth = bluetooth;
            break;
        }
    }
    Ok(())
}
pub enum Volume {
    Set(i32),
    Up,
    Down,
    ToggleMute,
}
pub fn volume(env: &mut Env, ctx: &JObject, level: Volume) -> Result<()> {
    let audio = service(env, ctx, "audio")?;
    let direction = match level {
        Volume::Set(value) => {
            return call!(
                env,
                &audio,
                "setStreamVolume",
                "(III)V",
                Int(3),
                Int(value),
                Int(0)
            )
            .map(|_| ());
        }
        Volume::Up => 1,
        Volume::Down => -1,
        Volume::ToggleMute => 101,
    };
    call!(
        env,
        &audio,
        "adjustStreamVolume",
        "(III)V",
        Int(3),
        Int(direction),
        Int(0)
    )?;
    Ok(())
}
pub(super) fn input_device_ids(env: &mut Env) -> Result<Vec<i32>> {
    let ids = static_call!(env, "android/view/InputDevice", "getDeviceIds", "()[I")?.l()?;
    let ids = env.cast_local::<JIntArray>(ids)?;
    let mut values = vec![0; ids.len(env)?];
    ids.get_region(env, 0, &mut values)?;
    Ok(values)
}
fn controllers(env: &mut Env, hw: &mut Hardware) -> Result<()> {
    for id in input_device_ids(env)? {
        env.with_local_frame(12, |env| -> Result<()> {
            let device = static_call!(
                env,
                "android/view/InputDevice",
                "getDevice",
                "(I)Landroid/view/InputDevice;",
                Int(id)
            )?
            .l()?;
            if device.is_null()
                || !call!(env, &device, "isExternal", "()Z")?.z()?
                || call!(env, &device, "isVirtual", "()Z")?.z()?
                || !call!(env, &device, "isEnabled", "()Z")?.z()?
            {
                return Ok(());
            }
            let sources = call!(env, &device, "getSources", "()I")?.i()?;
            if sources & 0x401 != 0x401 && sources & 0x1000010 != 0x1000010 {
                return Ok(());
            }
            hw.controllers += 1;
            let label = call!(env, &device, "getName", "()Ljava/lang/String;")?.l()?;
            hw.controller_name = string(env, label)?;
            let state = call!(
                env,
                &device,
                "getBatteryState",
                "()Landroid/hardware/BatteryState;"
            )?
            .l()?;
            if !state.is_null() && call!(env, &state, "isPresent", "()Z")?.z()? {
                let pct = call!(env, &state, "getCapacity", "()F")?.f()?;
                if (0.0..=1.).contains(&pct) {
                    let battery = (pct * 100.).round() as i32;
                    if hw
                        .controller_battery
                        .and_then(|b| b.percent())
                        .is_none_or(|current| battery < current)
                    {
                        hw.controller_battery = Some(crate::device::BatteryStatus::Known {
                            percent: battery,
                            charging: call!(env, &state, "getStatus", "()I")?.i()? == 2,
                        });
                    }
                }
            }
            Ok(())
        })?;
    }
    Ok(())
}
pub fn resolver<'a>(env: &mut Env<'a>, ctx: &JObject) -> Result<JObject<'a>> {
    call!(
        env,
        ctx,
        "getContentResolver",
        "()Landroid/content/ContentResolver;"
    )?
    .l()
}
pub fn brightness(env: &mut Env, ctx: &JObject, value: i32) -> Result<bool> {
    brightness_raw(
        env,
        ctx,
        (value.clamp(Hardware::MIN_BRIGHTNESS, 100) * 255 + 50) / 100,
    )
}
pub fn brightness_raw(env: &mut Env, ctx: &JObject, n: i32) -> Result<bool> {
    if !static_call!(
        env,
        "android/provider/Settings$System",
        "canWrite",
        "(Landroid/content/Context;)Z",
        obj(ctx)
    )?
    .z()?
    {
        return Ok(false);
    }
    let resolver = resolver(env, ctx)?;
    let key = env.new_string("screen_brightness")?;
    static_call!(
        env,
        "android/provider/Settings$System",
        "putInt",
        "(Landroid/content/ContentResolver;Ljava/lang/String;I)Z",
        obj(&resolver),
        obj(&key),
        Int(n)
    )?
    .z()
}
pub fn set_window(env: &mut Env, host: &JObject, level: Option<f32>) -> Result<()> {
    let win = window::window(env, host)?;
    let params = call!(
        env,
        &win,
        "getAttributes",
        "()Landroid/view/WindowManager$LayoutParams;"
    )?
    .l()?;
    set_field!(
        env,
        &params,
        "screenBrightness",
        "F",
        JValue::Float(level.unwrap_or(-1.))
    )?;
    call!(
        env,
        &win,
        "setAttributes",
        "(Landroid/view/WindowManager$LayoutParams;)V",
        obj(&params)
    )?;
    Ok(())
}
fn system_touch(env: &mut Env, ctx: &JObject) -> Result<bool> {
    let resolver = resolver(env, ctx)?;
    let key = env.new_string("haptic_feedback_enabled")?;
    Ok(static_call!(
        env,
        "android/provider/Settings$System",
        "getInt",
        "(Landroid/content/ContentResolver;Ljava/lang/String;I)I",
        obj(&resolver),
        obj(&key),
        Int(1)
    )?
    .i()?
        != 0)
}
fn screen_brightness(env: &mut Env, ctx: &JObject) -> Result<i32> {
    let res = resolver(env, ctx)?;
    let key = env.new_string("screen_brightness")?;
    let level = static_call!(
        env,
        "android/provider/Settings$System",
        "getInt",
        "(Landroid/content/ContentResolver;Ljava/lang/String;I)I",
        obj(&res),
        obj(&key),
        Int(128)
    )?
    .i()?;
    Ok(((level as f32 * 100. / 255.).round() as i32).clamp(Hardware::MIN_BRIGHTNESS, 100))
}
/// Lightweight startup snapshot with only what first-frame layout and session
/// restoration need. Full network, battery, audio, controller and brightness
/// queries run asynchronously on resume.
pub fn snapshot_startup(env: &mut Env, ctx: &JObject) -> Hardware {
    let mut hw = Hardware {
        file_access: system::file_access(env),
        haptic_feedback_enabled: maybe(env, |env| system_touch(env, ctx)).unwrap_or(false),
        ..Default::default()
    };
    if let Some(timeout) = maybe(env, |env| {
        static_call!(
            env,
            "android/view/ViewConfiguration",
            "getLongPressTimeout",
            "()I"
        )?
        .i()
    }) {
        hw.long_press_ms = i64::from(timeout);
    }
    if let Some((time, date, month)) = maybe(env, |env| clock(env, ctx)) {
        hw.time = time;
        hw.date = date;
        hw.month = month;
    }
    if let Some(motion) = maybe(env, |env| {
        static_call!(
            env,
            "android/animation/ValueAnimator",
            "areAnimatorsEnabled",
            "()Z"
        )?
        .z()
    }) {
        hw.motion = motion;
    }
    if let Some(night) = maybe(env, |env| {
        let config = call!(
            env,
            ctx,
            "getResources",
            "()Landroid/content/res/Resources;"
        )?
        .l()?;
        let cfg = call!(
            env,
            &config,
            "getConfiguration",
            "()Landroid/content/res/Configuration;"
        )?
        .l()?;
        Ok(field!(env, &cfg, "uiMode", "I")?.i()? & 0x30 == 0x20)
    }) {
        hw.night = night;
    }
    if let Some(boot) = maybe(env, |env| {
        let res = resolver(env, ctx)?;
        let key = env.new_string("boot_count")?;
        static_call!(
            env,
            "android/provider/Settings$Global",
            "getInt",
            "(Landroid/content/ContentResolver;Ljava/lang/String;I)I",
            obj(&res),
            obj(&key),
            Int(-1)
        )?
        .i()
    }) {
        hw.boot = boot;
    }
    if let Some(write_settings) = maybe(env, |env| {
        static_call!(
            env,
            "android/provider/Settings$System",
            "canWrite",
            "(Landroid/content/Context;)Z",
            obj(ctx)
        )?
        .z()
    }) {
        hw.write_settings = write_settings;
    }
    if let Some(home) = maybe(env, |env| {
        let role = service(env, ctx, "role")?;
        let name = env.new_string("android.app.role.HOME")?;
        call!(
            env,
            &role,
            "isRoleHeld",
            "(Ljava/lang/String;)Z",
            obj(&name)
        )?
        .z()
    }) {
        hw.home = home;
    }
    hw
}

pub fn snapshot(env: &mut Env, ctx: &JObject) -> Hardware {
    let mut hw = snapshot_startup(env, ctx);
    hw.network = maybe(env, |env| network(env, ctx)).unwrap_or_default();
    hw.battery = maybe(env, |env| battery(env, ctx)).flatten();
    maybe(env, |env| audio(env, ctx, &mut hw));
    maybe(env, |env| controllers(env, &mut hw));
    if let Some(level) = maybe(env, |env| screen_brightness(env, ctx)) {
        hw.brightness = level;
    }
    hw
}

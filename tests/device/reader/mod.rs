//! Black-box checks of the installed launcher through Android UiAutomation.
//! The only tests of platform services run entirely in the test app's sandbox.
use super::*;
use anyhow::{Context, Result as Check, bail, ensure};
use jni::{
    JValue::{Bool, Float, Int, Long},
    objects::{Global, Reference},
};
use std::{
    sync::Arc,
    thread::sleep,
    time::{Duration, Instant},
};
pub(super) mod callbacks;
mod tree;
use tree::*;
mod input;
use input::*;
mod fuzz;
mod home;
mod library;
mod platform;
mod sessions;
mod settings;

const PACKAGE: &str = "town.aly.kirakira";

pub(super) fn create(env: &mut Env, reader: JObject, args: JObject) -> Result<()> {
    let key = env.new_string("screen")?;
    let home = env.new_string("home")?;
    let scenario = if args.is_null() {
        home.into()
    } else {
        call!(
            env,
            &args,
            "getString",
            "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
            obj(&key),
            obj(&home)
        )?
        .l()?
    };
    set_field!(env, &reader, "screen", "Ljava/lang/String;", obj(&scenario))?;
    call!(env, &reader, "start", "()V")?;
    Ok(())
}

pub(super) fn start(env: &mut Env, reader: JObject) -> Result<()> {
    let name = field!(env, &reader, "screen", "Ljava/lang/String;")?.l()?;
    let scenario = string(env, name)?;
    let result = match scenario.as_str() {
        "platform" => platform::run(env, &reader),
        other => Driver::start(env, &reader).and_then(|mut d| d.run(other)),
    };
    let (code, message) = match result {
        Ok(()) => (-1, "KiraKira accessibility passed".to_owned()),
        Err(e) => {
            if env.exception_check() {
                env.exception_describe();
                env.exception_clear();
            }
            (0, format!("{scenario}: {e:#}"))
        }
    };
    let bundle = new!(env, "android/os/Bundle", "()V")?;
    let key = env.new_string("stream")?;
    let report = env.new_string(format!("\n{message}\n"))?;
    call!(
        env,
        &bundle,
        "putString",
        "(Ljava/lang/String;Ljava/lang/String;)V",
        obj(&key),
        obj(&report)
    )?;
    call!(
        env,
        &reader,
        "finish",
        "(ILandroid/os/Bundle;)V",
        Int(code),
        obj(&bundle)
    )?;
    Ok(())
}

const FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES: i32 = 1;
const FLAG_RETRIEVE_INTERACTIVE_WINDOWS: i32 = 64;
const FLAG_INCLUDE_NOT_IMPORTANT_VIEWS: i32 = 2;

type Handle = Global<JObject<'static>>;
struct Driver<'e, 'j> {
    env: &'e mut Env<'j>,
    reader: Handle,
    ui: Handle,
    nodes: Vec<Node>,
    sdk: i32,
}
impl<'e, 'j> Driver<'e, 'j> {
    fn start(env: &'e mut Env<'j>, inst: &JObject) -> Check<Self> {
        let ui = call!(
            env,
            inst,
            "getUiAutomation",
            "(I)Landroid/app/UiAutomation;",
            Int(FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)
        )?
        .l()?;
        let info = call!(
            env,
            &ui,
            "getServiceInfo",
            "()Landroid/accessibilityservice/AccessibilityServiceInfo;"
        )?
        .l()?;
        // Retrieve interactive windows on all displays. Ignore nodes excluded
        // from accessibility, as a screen reader would.
        let flags = field!(env, &info, "flags", "I")?.i()?;
        set_field!(
            env,
            &info,
            "flags",
            "I",
            Int((flags | FLAG_RETRIEVE_INTERACTIVE_WINDOWS) & !FLAG_INCLUDE_NOT_IMPORTANT_VIEWS)
        )?;
        call!(
            env,
            &ui,
            "setServiceInfo",
            "(Landroid/accessibilityservice/AccessibilityServiceInfo;)V",
            obj(&info)
        )?;
        let sdk = constant!(env, "android/os/Build$VERSION", "SDK_INT", "I")?.i()?;
        Ok(Self {
            reader: env.new_global_ref(inst)?,
            ui: env.new_global_ref(ui)?,
            nodes: Vec::new(),
            env,
            sdk,
        })
    }
    fn run(&mut self, name: &str) -> Check<()> {
        if let Some(seed) = name.strip_prefix("fuzz-") {
            return self.fuzz(seed.parse()?);
        }
        match name {
            "home" => self.home(),
            "gestures" => self.gestures(),
            "first-run" => self.first_run(),
            "prepare-upgrade" => self.prepare_upgrade(),
            "verify-upgrade" => self.verify_upgrade(),
            "settings" | "settings-defaults" => self.settings(name == "settings"),
            "library" => self.library(),
            "status" => self.status(),
            "move" => self.move_game(),
            "swap" => self.swap(),
            "displays" => self.displays(),
            "details" => self.details(),
            "item-menu" => self.item_menu(),
            "options" => self.options(),
            "sessions" => self.sessions(),
            "companion" => self.companion(),
            "empty-tray" => self.empty_tray(),
            "full-tray" => self.full_tray(),
            "tray" => self.tray(),
            "achievements" => self.achievements(),
            "scraper" => self.scraper(),
            "update" => self.update(),
            "video" => self.video(),
            "journey" | "open-companion" => self.play(name == "open-companion"),
            "management" => self.management(),
            _ => bail!("Unknown scenario {name}"),
        }
    }
}

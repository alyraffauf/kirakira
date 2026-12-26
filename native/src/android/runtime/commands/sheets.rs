use crate::android::{runtime::Runtime, *};
use crate::{
    launcher::{
        home::Route,
        panels::{
            self, Submission,
            quick::{Action, TileAction},
        },
    },
    players::intent::Intent,
};
impl Runtime {
    pub(super) fn submit(&mut self, env: &mut Env) -> Result<()> {
        match self.forms.sheets.submit(&mut self.h) {
            Submission::Invalid => self.redraw(env),
            Submission::Login(login) => self.verify_login(env, login),
            Submission::Folder(result) => {
                self.pages.close();
                self.handle(env, result)
            }
            Submission::Path(path) => {
                self.check_folder(env, panels::Document::Screenshots, path, true)
            }
        }
    }
    pub fn request_write(&self, env: &mut Env) -> Result<()> {
        if !self.external(
            env,
            &Intent::uri(
                "android.settings.action.MANAGE_WRITE_SETTINGS",
                format!("package:{}", self.h.application),
            ),
            None,
        )? {
            self.message(
                env,
                "Allow KiraKira to change system settings for brightness control.",
            )?;
        }
        Ok(())
    }
    pub fn quick_action(&mut self, env: &mut Env, a: Action) -> Result<()> {
        use Action::*;
        use TileAction::*;
        match a {
            Volume(_) | Mute => {
                let level = if let Volume(v) = a {
                    hardware::Volume::Set(v)
                } else {
                    hardware::Volume::ToggleMute
                };
                if maybe(env, |env| hardware::volume(env, &self.host.activity, level)).is_some() {
                    hardware::audio(env, &self.host.activity, &mut self.h.hw)?;
                } else {
                    self.message(env, "Can't adjust media volume on this device.")?;
                }
            }
            Brightness(n) if self.host.role == 1 => self.slide_light(env, n)?,
            Brightness(n) => {
                if maybe(env, |env| hardware::brightness(env, &self.host.activity, n))
                    .unwrap_or(false)
                {
                    if self.rig.brightness_override.is_some() {
                        self.window_level(env, None)?;
                    }
                    self.h.hw.write_settings = true;
                } else {
                    self.window_level(env, Some(n))?;
                }
                self.h.hw.brightness = n;
            }
            Link if self.host.role == 1 => self.link_light(env)?,
            Link => {
                if !self.h.hw.write_settings {
                    if self.h.dual {
                        self.h.prefs.set("linkBrightness", true);
                    }
                    self.request_write(env)?;
                } else if self.h.dual {
                    self.h
                        .prefs
                        .set("linkBrightness", !self.h.linked_brightness());
                } else {
                    self.open_first(env, &["android.settings.DISPLAY_SETTINGS"])?;
                }
            }
            Tile(Wifi) => self.open_first(
                env,
                &[
                    "android.settings.panel.action.INTERNET_CONNECTIVITY",
                    "android.settings.WIFI_SETTINGS",
                    "android.settings.SETTINGS",
                ],
            )?,
            Tile(Bluetooth) => self.open_first(
                env,
                &[
                    "android.settings.BLUETOOTH_SETTINGS",
                    "android.settings.WIRELESS_SETTINGS",
                    "android.settings.SETTINGS",
                ],
            )?,
            Tile(Swap) => {
                self.forms.sheets.pop();
                return self.route(env, Some(Route::Swap));
            }
            Tile(Switch) => {
                self.forms.sheets.pop();
                self.h
                    .prefs
                    .set("singleScreen", !self.h.prefs.flag("singleScreen", false));
                self.attach(env)?;
            }
            Tile(Blank) => {
                if let Some(c) = &mut self.session.companion {
                    self.forms.sheets.pop();
                    c.blank = true;
                }
            }
            Tile(Screenshot) => return self.system_key(env, management::Quick::Screenshot),
            Tile(Sleep) => return self.system_key(env, management::Quick::Sleep),
        }
        self.changed(env)
    }
}

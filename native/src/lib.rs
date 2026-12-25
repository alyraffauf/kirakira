//! The launcher runs the same model and renderer in the app and host tests.
//! Android framework calls and native callbacks live under android.
mod android;
mod artwork;
mod audio;
mod device;
mod input;
mod launcher;
mod library;
#[cfg(not(target_os = "android"))]
pub mod linux;
mod players;
mod services;
mod sessions;
use launcher::view as ui;

#[cfg(test)]
#[path = "../../tests/properties/mod.rs"]
mod properties;
#[cfg(test)]
mod testing;

//! The launcher runs the same model and renderer in the app and host tests.
//! Android framework calls and native callbacks live under android.
#![deny(unsafe_code)]

mod android;
#[forbid(unsafe_code)]
mod artwork;
#[forbid(unsafe_code)]
mod audio;
#[forbid(unsafe_code)]
mod device;
#[forbid(unsafe_code)]
mod input;
#[forbid(unsafe_code)]
mod launcher;
#[forbid(unsafe_code)]
mod library;
#[cfg(not(target_os = "android"))]
#[forbid(unsafe_code)]
pub mod linux;
#[forbid(unsafe_code)]
mod players;
#[forbid(unsafe_code)]
mod services;
#[forbid(unsafe_code)]
mod sessions;
use launcher::view as ui;

#[cfg(test)]
#[forbid(unsafe_code)]
#[path = "../../tests/properties/mod.rs"]
mod properties;
#[cfg(test)]
#[forbid(unsafe_code)]
mod testing;

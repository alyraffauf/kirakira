//! The Linux handheld frontend. Android loads the library instead.
#![forbid(unsafe_code)]

#[cfg(not(target_os = "android"))]
fn main() -> std::process::ExitCode {
    kirakira::linux::main()
}
#[cfg(target_os = "android")]
fn main() {}

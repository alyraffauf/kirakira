//! Clock, battery and Wi-Fi from libc and sysfs.
use crate::device::{Access, Hardware, Network, Transport};
use std::path::Path;

const DAYS: [&str; 7] = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS: [&str; 12] = [
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
];

/// `11:58 PM`, `Wed, Dec 23` and the month from 1 to 12, in local time.
pub fn clock(seconds: i64) -> (String, String, u32) {
    // SAFETY: localtime_r writes only the tm it is given.
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    let t = seconds;
    unsafe { libc::localtime_r(&t, &mut tm) };
    let hour = match tm.tm_hour % 12 {
        0 => 12,
        h => h,
    };
    let half = if tm.tm_hour < 12 { "AM" } else { "PM" };
    let day = DAYS[tm.tm_wday.rem_euclid(7) as usize];
    let month = tm.tm_mon.rem_euclid(12) as usize;
    (
        format!("{hour}:{:02} {half}", tm.tm_min),
        format!("{day}, {} {}", MONTHS[month], tm.tm_mday),
        month as u32 + 1,
    )
}
/// The local UTC offset at a wall time in milliseconds.
pub fn offset_minutes(ms: i64) -> i32 {
    let t = ms / 1000;
    // SAFETY: localtime_r writes only the tm it is given.
    let mut tm: libc::tm = unsafe { std::mem::zeroed() };
    unsafe { libc::localtime_r(&t, &mut tm) };
    (tm.tm_gmtoff / 60) as i32
}
fn read(path: &Path) -> Option<String> {
    Some(std::fs::read_to_string(path).ok()?.trim().to_owned())
}
fn battery(sys: &Path) -> Option<(i32, bool)> {
    for supply in std::fs::read_dir(sys.join("class/power_supply"))
        .ok()?
        .flatten()
    {
        let dir = supply.path();
        if read(&dir.join("type")).as_deref() != Some("Battery") {
            continue;
        }
        let Some(level) = read(&dir.join("capacity")).and_then(|c| c.parse::<i32>().ok()) else {
            continue;
        };
        let charging = read(&dir.join("status")).is_some_and(|s| s == "Charging" || s == "Full");
        return Some((level.clamp(0, 100), charging));
    }
    None
}
fn network(sys: &Path) -> Network {
    let up = std::fs::read_dir(sys.join("class/net"))
        .into_iter()
        .flatten()
        .flatten()
        .filter(|e| e.path().join("wireless").is_dir())
        .any(|e| read(&e.path().join("operstate")).as_deref() == Some("up"));
    if !up {
        return Network::default();
    }
    Network {
        access: Access::Online,
        transport: Transport::Wifi,
        ..Default::default()
    }
}
pub fn refresh(hw: &mut Hardware, sys: &Path, seconds: i64) {
    (hw.time, hw.date, hw.month) = clock(seconds);
    (hw.battery, hw.charging) = battery(sys).unwrap_or((-1, false));
    hw.network = network(sys);
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn battery_and_wifi_come_from_sysfs() {
        let sys = tempfile::tempdir().unwrap();
        let write = |p: &str, v: &str| {
            let p = sys.path().join(p);
            std::fs::create_dir_all(p.parent().unwrap()).unwrap();
            std::fs::write(p, v).unwrap();
        };
        write("class/power_supply/ac/type", "Mains\n");
        write("class/power_supply/axp2202-battery/type", "Battery\n");
        write("class/power_supply/axp2202-battery/capacity", "87\n");
        write("class/power_supply/axp2202-battery/status", "Charging\n");
        write("class/net/wlan0/operstate", "up\n");
        std::fs::create_dir_all(sys.path().join("class/net/wlan0/wireless")).unwrap();
        let mut hw = Hardware::default();
        refresh(&mut hw, sys.path(), 0);
        assert_eq!((hw.battery, hw.charging), (87, true));
        assert_eq!(hw.network.label(), "Wi-Fi");
        assert!(hw.time.ends_with('M') && hw.date.contains(", ") && (1..=12).contains(&hw.month));
    }
}

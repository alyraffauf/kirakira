//! Clock, battery and Wi-Fi from libc and sysfs.
use crate::device::{Access, Hardware, Network, Transport};
use std::path::Path;

const DAYS: [&str; 7] = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS: [&str; 12] = [
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
];

fn local_tm(seconds: i64) -> Option<libc::tm> {
    // `time_t` is 32-bit on some targets and 64-bit on others.
    #[allow(clippy::useless_conversion)]
    let time = seconds.try_into().ok()?;
    // SAFETY: `local` is zero-initialized before `localtime_r` writes into it,
    // and we check for a null return before reading any fields.
    unsafe {
        let mut local: libc::tm = std::mem::zeroed();
        let res = libc::localtime_r(&time, &mut local);
        (!res.is_null()).then_some(local)
    }
}

/// `11:58 PM`, `Wed, Dec 23` and the month from 1 to 12, in local time.
pub fn clock(seconds: i64) -> (String, String, u32) {
    let Some(tm) = local_tm(seconds) else {
        return (String::new(), String::new(), 0);
    };
    let hour = match tm.tm_hour.rem_euclid(12) {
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
    local_tm(ms / 1000).map_or(0, |tm| (tm.tm_gmtoff / 60) as i32)
}
fn read(path: &Path) -> Option<String> {
    Some(std::fs::read_to_string(path).ok()?.trim().to_owned())
}
fn battery(sys: &Path) -> Option<crate::device::BatteryStatus> {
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
        return Some(crate::device::BatteryStatus::Known {
            percent: level.clamp(0, 100),
            charging,
        });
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
    hw.battery = battery(sys);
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
        assert_eq!(
            hw.battery,
            Some(crate::device::BatteryStatus::Known {
                percent: 87,
                charging: true
            })
        );
        assert_eq!(hw.network.label(), "Wi-Fi");
        assert!(hw.time.ends_with('M') && hw.date.contains(", ") && (1..=12).contains(&hw.month));
    }
    #[test]
    fn out_of_range_timestamps_do_not_panic_or_emit_jan_zero() {
        for seconds in [i64::MAX, i64::MIN] {
            assert!(local_tm(seconds).is_none());
            let (time, date, month) = clock(seconds);
            assert!(
                !date.contains("Jan 0"),
                "unexpected date for {seconds}: {date}"
            );
            assert!(time.is_empty() && date.is_empty() && month == 0);
            // `offset_minutes` divides ms by 1000, which fits in `tm_year` on 64-bit glibc
            // or falls back to 0 when `localtime_r` rejects the timestamp.
            let offset = offset_minutes(seconds);
            assert!((-24 * 60..=24 * 60).contains(&offset));
        }
    }
}

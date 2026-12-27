//! Clock, battery and Wi-Fi from local time and sysfs.
use crate::device::{Access, Hardware, Network, Transport};
use chrono::{DateTime, Datelike, Local, Timelike, Utc};
use std::path::Path;

const DAYS: [&str; 7] = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
const MONTHS: [&str; 12] = [
    "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
];

// Keep a one-day margin inside Chrono's UTC bounds so adding any valid local
// timezone offset cannot overflow `NaiveDateTime`.
const MIN_LOCAL_SECONDS: i64 = DateTime::<Utc>::MIN_UTC.timestamp() + 86_400;
const MAX_LOCAL_SECONDS: i64 = DateTime::<Utc>::MAX_UTC.timestamp() - 86_400;

fn local_time(seconds: i64) -> Option<DateTime<Local>> {
    if !(MIN_LOCAL_SECONDS..=MAX_LOCAL_SECONDS).contains(&seconds) {
        return None;
    }
    Some(DateTime::from_timestamp(seconds, 0)?.with_timezone(&Local))
}

/// `11:58 PM`, `Wed, Dec 23` and the month from 1 to 12, in local time.
pub fn clock(seconds: i64) -> (String, String, u32) {
    let Some(local) = local_time(seconds) else {
        return (String::new(), String::new(), 0);
    };
    let (is_pm, hour) = local.hour12();
    let half = if is_pm { "PM" } else { "AM" };
    let day = DAYS[local.weekday().num_days_from_sunday() as usize];
    let month = local.month0() as usize;
    (
        format!("{hour}:{:02} {half}", local.minute()),
        format!("{day}, {} {}", MONTHS[month], local.day()),
        local.month(),
    )
}
/// The local UTC offset at a wall time in milliseconds.
pub fn offset_minutes(ms: i64) -> i32 {
    local_time(ms / 1000).map_or(0, |local| local.offset().local_minus_utc() / 60)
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
        for seconds in [
            i64::MAX,
            i64::MIN,
            DateTime::<Utc>::MAX_UTC.timestamp(),
            DateTime::<Utc>::MIN_UTC.timestamp(),
        ] {
            assert!(local_time(seconds).is_none());
            let (time, date, month) = clock(seconds);
            assert!(
                !date.contains("Jan 0"),
                "unexpected date for {seconds}: {date}"
            );
            assert!(time.is_empty() && date.is_empty() && month == 0);
            let offset = offset_minutes(seconds);
            assert!((-24 * 60..=24 * 60).contains(&offset));
        }
    }
}

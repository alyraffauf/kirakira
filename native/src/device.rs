//! Live device state. Derive labels and percentages once, before drawing.
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Access {
    #[default]
    Offline,
    SignIn,
    Limited,
    Online,
}
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub enum Transport {
    Wifi,
    Ethernet,
    Mobile,
    Vpn,
    #[default]
    Other,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum SignalLevel {
    VeryWeak,
    Weak,
    Fair,
    Strong,
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum WifiBand {
    Ghz24,
    Ghz5,
    Ghz6,
}
impl WifiBand {
    fn label(self) -> &'static str {
        match self {
            Self::Ghz24 => "2.4 GHz",
            Self::Ghz5 => "5 GHz",
            Self::Ghz6 => "6 GHz",
        }
    }
}
#[derive(Clone, Copy, Debug, Default, Eq, PartialEq)]
pub struct Network {
    pub access: Access,
    pub transport: Transport,
    pub band: Option<WifiBand>,
    pub signal: Option<SignalLevel>,
}
pub struct NetworkReading {
    pub verified: bool,
    pub captive: bool,
    pub frequency_mhz: i32,
    pub rssi_dbm: i32,
}

impl Network {
    pub fn connected(
        transport: Transport,
        NetworkReading {
            verified,
            captive,
            frequency_mhz,
            rssi_dbm,
        }: NetworkReading,
    ) -> Self {
        let access = if captive {
            Access::SignIn
        } else if verified {
            Access::Online
        } else {
            Access::Limited
        };
        let mut n = Self {
            transport,
            access,
            ..Default::default()
        };
        if transport == Transport::Wifi {
            n.band = match frequency_mhz {
                2400..=2500 => Some(WifiBand::Ghz24),
                4900..=5924 => Some(WifiBand::Ghz5),
                5925..=7125 => Some(WifiBand::Ghz6),
                _ => None,
            };
            n.signal = match rssi_dbm {
                -60..=-1 => Some(SignalLevel::Strong),
                -70..=-61 => Some(SignalLevel::Fair),
                -80..=-71 => Some(SignalLevel::Weak),
                -126..=-81 => Some(SignalLevel::VeryWeak),
                _ => None,
            };
        }
        n
    }
    fn name(&self) -> &'static str {
        match self.transport {
            Transport::Wifi => "Wi-Fi",
            Transport::Ethernet => "Ethernet",
            Transport::Mobile => "Mobile",
            Transport::Vpn => "VPN",
            Transport::Other => "Online",
        }
    }
    pub fn label(&self) -> &'static str {
        match self.access {
            Access::Offline => "Offline",
            Access::SignIn => "Sign in",
            Access::Limited => "Limited",
            Access::Online => self.band.map_or_else(|| self.name(), WifiBand::label),
        }
    }
    pub fn description(&self) -> String {
        let mut s = vec![];
        if self.transport != Transport::Other {
            s.push(self.name());
        }
        if let Some(band) = self.band {
            s.push(band.label());
        }
        if let Some(b) = self.signal {
            s.push(match b {
                SignalLevel::VeryWeak => "very weak signal",
                SignalLevel::Weak => "weak signal",
                SignalLevel::Fair => "fair signal",
                SignalLevel::Strong => "strong signal",
            });
        }
        s.push(match self.access {
            Access::Offline => "offline",
            Access::SignIn => "sign-in required",
            Access::Limited => "limited connectivity",
            Access::Online => "online",
        });
        s.join(", ")
    }
}
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum BatteryStatus {
    Known { percent: i32, charging: bool },
    ChargingUnknown,
}
impl BatteryStatus {
    pub fn charging(self) -> bool {
        matches!(
            self,
            Self::ChargingUnknown | Self::Known { charging: true, .. }
        )
    }
    pub fn percent(self) -> Option<i32> {
        match self {
            Self::Known { percent, .. } => Some(percent),
            Self::ChargingUnknown => None,
        }
    }
}
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Hardware {
    pub network: Network,
    pub time: String,
    pub date: String,
    pub battery: Option<BatteryStatus>,
    pub volume: i32,
    pub max_volume: i32,
    pub muted: bool,
    pub brightness: i32,
    pub bluetooth: Option<String>,
    pub controllers: usize,
    pub controller_name: String,
    pub controller_battery: Option<BatteryStatus>,
    pub file_access: bool,
    pub write_settings: bool,
    pub haptic_feedback_enabled: bool,
    pub long_press_ms: i64,
    pub motion: bool,
    pub night: bool,
    pub home: bool,
    pub boot: i32,
    pub month: u32,
}
impl Default for Hardware {
    fn default() -> Self {
        Self {
            network: Network::default(),
            time: String::new(),
            date: String::new(),
            battery: None,
            volume: 0,
            max_volume: 15,
            muted: false,
            brightness: 50,
            bluetooth: None,
            controllers: 0,
            controller_name: String::new(),
            controller_battery: None,
            file_access: false,
            write_settings: false,
            haptic_feedback_enabled: false,
            long_press_ms: 500,
            motion: true,
            night: false,
            home: false,
            boot: -1,
            month: 0,
        }
    }
}
pub struct BatteryReading {
    pub level: i32,
    pub scale: i32,
    pub status: i32,
    pub plugged: i32,
    pub fallback: i32,
}

impl Hardware {
    pub const MIN_BRIGHTNESS: i32 = 2;
    pub fn battery(
        BatteryReading {
            level,
            scale,
            status,
            plugged,
            fallback,
        }: BatteryReading,
    ) -> Option<BatteryStatus> {
        let charging = status == 2 || plugged != 0 && !matches!(status, 3 | 4);
        let pct = if scale > 0 && level >= 0 {
            ((level as f32 * 100. / scale as f32).round() as i32).clamp(0, 100)
        } else if (0..=100).contains(&fallback) {
            fallback
        } else {
            return charging.then_some(BatteryStatus::ChargingUnknown);
        };
        Some(BatteryStatus::Known {
            percent: pct,
            charging,
        })
    }
    pub fn volume_percent(&self) -> i32 {
        if self.muted || self.max_volume <= 0 {
            return 0;
        }
        ((self.volume as f32 * 100. / self.max_volume as f32).round() as i32).clamp(0, 100)
    }
    pub fn volume_index(&self, percent: i32) -> i32 {
        if self.max_volume <= 0 || percent <= 0 {
            return 0;
        }
        ((percent.clamp(1, 100) as f32 * self.max_volume as f32 / 100.).round() as i32)
            .clamp(1, self.max_volume)
    }
    pub fn controllers(&self) -> String {
        let mut summary = match self.controllers {
            0 => return "Built-in controls".into(),
            1 if self.controller_name.is_empty() => "External controller".into(),
            1 => self.controller_name.clone(),
            n => format!("{n} controllers"),
        };
        if let Some(b) = self.controller_battery {
            if let Some(percent) = b.percent() {
                summary += &format!(" · {percent}%");
            }
            if b.charging() {
                summary += " charging";
            }
        }
        summary
    }
    pub fn quick_label(&self) -> String {
        format!("Quick controls, {}, {}", self.date, self.summary())
    }
    pub fn summary(&self) -> String {
        let mut labels = vec![self.network.description(), self.time.clone()];
        if let Some(b) = self.battery {
            if let Some(percent) = b.percent() {
                labels.push(format!("Battery {percent} percent"));
            }
            if b.charging() {
                labels.push("charging".into());
            }
        }
        if self.muted {
            labels.push("muted".into());
        }
        if self.bluetooth.is_some() {
            labels.push("Bluetooth audio".into());
        }
        if self.controllers > 0 {
            labels.push(self.controllers());
        }
        labels.join(", ")
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn wifi_signal_descriptions_follow_rssi() {
        for (rssi, label) in [
            (-81, "very weak"),
            (-80, "weak"),
            (-70, "fair"),
            (-60, "strong"),
        ] {
            let n = Network::connected(
                Transport::Wifi,
                NetworkReading {
                    verified: true,
                    captive: false,
                    frequency_mhz: 0,
                    rssi_dbm: rssi,
                },
            );
            assert_eq!(n.description(), format!("Wi-Fi, {label} signal, online"));
        }
    }
    #[test]
    fn hardware_readings() {
        assert_eq!(
            Hardware::battery(BatteryReading {
                level: -1,
                scale: 0,
                status: 2,
                plugged: 1,
                fallback: -1
            }),
            Some(BatteryStatus::ChargingUnknown)
        );
        assert_eq!(
            Hardware::battery(BatteryReading {
                level: -1,
                scale: 0,
                status: 0,
                plugged: 0,
                fallback: -1
            }),
            None
        );
        assert_eq!(
            Hardware::battery(BatteryReading {
                level: 1,
                scale: 3,
                status: 5,
                plugged: 1,
                fallback: -1
            }),
            Some(BatteryStatus::Known {
                percent: 33,
                charging: true
            })
        );
        assert_eq!(
            Hardware::battery(BatteryReading {
                level: 23,
                scale: 0,
                status: 4,
                plugged: 1,
                fallback: 65
            }),
            Some(BatteryStatus::Known {
                percent: 65,
                charging: false
            })
        );
        let n = Network::connected(
            Transport::Wifi,
            NetworkReading {
                verified: true,
                captive: true,
                frequency_mhz: 5190,
                rssi_dbm: -68,
            },
        );
        assert_eq!(n.label(), "Sign in");
        assert_eq!(
            n.description(),
            "Wi-Fi, 5 GHz, fair signal, sign-in required"
        );
        assert_eq!(
            Network::connected(
                Transport::Wifi,
                NetworkReading {
                    verified: true,
                    captive: false,
                    frequency_mhz: 5925,
                    rssi_dbm: -200
                }
            )
            .label(),
            "6 GHz"
        );
        let hw = Hardware::default();
        assert_eq!(hw.volume_index(0), 0);
        assert_eq!(hw.volume_index(1), 1);
        assert_eq!(hw.volume_index(100), 15);
    }
}

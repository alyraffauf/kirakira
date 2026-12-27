use crate::device::Hardware;

#[derive(Default)]
pub(super) struct Lifecycle {
    visible: bool,
    active: bool,
    epoch: u64,
    hardware: u64,
    audio: u64,
    network: u64,
}

pub(super) struct HardwareRequest {
    callback: CallbackTicket,
    hardware: u64,
    audio: u64,
    network: u64,
}

#[derive(Clone, Copy)]
pub(super) struct CallbackTicket {
    epoch: u64,
    scope: Scope,
}

#[derive(Clone, Copy)]
enum Scope {
    Visible,
    Foreground,
    Background,
}

impl Lifecycle {
    // Visibility changes before attachment or teardown. Advance the epoch
    // after that work succeeds, before scheduling delayed callbacks.
    pub(super) fn begin_start(&mut self) {
        self.visible = true;
    }

    pub(super) fn finish_start(&mut self) {
        self.epoch += 1;
    }

    pub(super) fn begin_stop(&mut self) {
        self.visible = false;
    }

    pub(super) fn finish_stop(&mut self) -> CallbackTicket {
        self.epoch += 1;
        CallbackTicket {
            epoch: self.epoch,
            scope: Scope::Background,
        }
    }

    pub(super) fn resume(&mut self) {
        self.active = true;
    }

    pub(super) fn pause(&mut self) {
        self.active = false;
    }

    pub(super) fn visible(&self) -> bool {
        self.visible
    }

    pub(super) fn active(&self) -> bool {
        self.active
    }

    pub(super) fn foreground(&self) -> bool {
        self.visible && self.active
    }

    pub(super) fn while_visible(&self) -> CallbackTicket {
        CallbackTicket {
            epoch: self.epoch,
            scope: Scope::Visible,
        }
    }

    pub(super) fn while_foreground(&self) -> CallbackTicket {
        CallbackTicket {
            epoch: self.epoch,
            scope: Scope::Foreground,
        }
    }

    pub(super) fn accepts(&self, callback: CallbackTicket) -> bool {
        self.epoch == callback.epoch
            && match callback.scope {
                Scope::Visible => self.visible,
                Scope::Foreground => self.foreground(),
                Scope::Background => !self.visible,
            }
    }

    pub(super) fn invalidate_hardware(&mut self) {
        self.hardware = self.hardware.wrapping_add(1);
    }

    pub(super) fn audio_changed(&mut self) {
        self.audio = self.audio.wrapping_add(1);
    }

    pub(super) fn network_changed(&mut self) {
        self.network = self.network.wrapping_add(1);
    }

    pub(super) fn request_hardware(&mut self) -> HardwareRequest {
        self.invalidate_hardware();
        HardwareRequest {
            callback: self.while_visible(),
            hardware: self.hardware,
            audio: self.audio,
            network: self.network,
        }
    }

    pub(super) fn merge_hardware(
        &self,
        request: HardwareRequest,
        mut snapshot: Hardware,
        current: &Hardware,
    ) -> Option<Hardware> {
        if !self.accepts(request.callback) || request.hardware != self.hardware {
            return None;
        }
        // Broadcasts supersede only their own readings. Keep battery,
        // controller and permission updates from the worker.
        if request.audio != self.audio {
            snapshot.volume = current.volume;
            snapshot.muted = current.muted;
        }
        if request.network != self.network {
            snapshot.network = current.network;
        }
        Some(snapshot)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::device::Access;

    fn started() -> Lifecycle {
        let mut life = Lifecycle::default();
        life.begin_start();
        life.finish_start();
        life
    }

    #[test]
    fn pause_blocks_warmup_but_keeps_visible_work_until_stop() {
        let mut life = started();
        life.resume();
        assert!(life.accepts(life.while_foreground()));
        let tick = life.while_visible();
        let warmup = life.while_foreground();
        life.pause();
        assert!(life.accepts(tick));
        assert!(!life.accepts(warmup));

        let enter = life.while_visible();
        life.begin_stop();
        assert!(!life.accepts(enter));
        let cleanup = life.finish_stop();
        assert!(life.accepts(cleanup));
        life.begin_start();
        assert!(!life.accepts(cleanup));
        life.finish_start();
        life.resume();
        assert!(!life.accepts(enter));
        assert!(!life.accepts(warmup));
    }

    #[test]
    fn interrupted_teardown_and_attachment_change_visibility_before_the_epoch() {
        let mut life = started();
        let tick = life.while_visible();
        life.begin_stop();
        assert!(!life.accepts(tick));
        // Preserve the existing failure path. If teardown and attachment
        // both fail, callbacks still belong to the previous epoch.
        life.begin_start();
        assert!(life.accepts(tick));
        life.finish_start();
        assert!(!life.accepts(tick));
    }

    #[test]
    fn hardware_updates_preserve_only_newer_readings() {
        let mut life = started();
        let mut current = Hardware {
            volume: 8,
            muted: true,
            ..Default::default()
        };
        current.network.access = Access::Online;
        for (audio, network) in [(false, false), (true, false), (false, true), (true, true)] {
            let request = life.request_hardware();
            if audio {
                life.audio_changed();
            }
            if network {
                life.network_changed();
            }
            let snapshot = Hardware {
                controllers: 2,
                ..Default::default()
            };
            let merged = life.merge_hardware(request, snapshot, &current).unwrap();
            assert_eq!(merged.controllers, 2);
            assert_eq!(merged.volume, if audio { 8 } else { 0 });
            assert_eq!(merged.muted, audio);
            assert_eq!(
                merged.network.access,
                if network {
                    Access::Online
                } else {
                    Access::Offline
                }
            );
        }
    }

    #[test]
    fn newer_requests_configuration_and_restart_supersede_snapshots() {
        let mut life = started();
        let older = life.request_hardware();
        let before_config = life.request_hardware();
        let hardware = Hardware::default();
        assert!(
            life.merge_hardware(older, hardware.clone(), &hardware)
                .is_none()
        );
        life.invalidate_hardware();
        assert!(
            life.merge_hardware(before_config, hardware.clone(), &hardware)
                .is_none()
        );
        let before_stop = life.request_hardware();
        life.begin_stop();
        let cleanup = life.finish_stop();
        life.begin_start();
        life.finish_start();
        assert!(
            life.merge_hardware(before_stop, hardware.clone(), &hardware)
                .is_none()
        );
        life.begin_stop();
        life.finish_stop();
        assert!(!life.accepts(cleanup));
    }
}

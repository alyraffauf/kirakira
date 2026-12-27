use anyhow::{Context, Result};
use std::{
    io::{ErrorKind, Read, Write},
    os::{
        fd::{AsFd, BorrowedFd},
        unix::net::UnixStream,
    },
    sync::Arc,
};

/// A nonblocking socket pair that wakes the event loop when a decode finishes.
pub(super) struct Wake {
    read: UnixStream,
    write: Arc<UnixStream>,
}
impl Wake {
    pub(super) fn new() -> Result<Self> {
        // `UnixStream::pair` sets close-on-exec so launched emulators never inherit the fds.
        let (read, write) = UnixStream::pair().context("No wake socket")?;
        read.set_nonblocking(true)
            .context("Configuring wake socket")?;
        write
            .set_nonblocking(true)
            .context("Configuring wake socket")?;
        Ok(Self {
            read,
            write: Arc::new(write),
        })
    }
    pub(super) fn notifier(&self) -> impl Fn() + Send + Sync + 'static {
        let write = Arc::clone(&self.write);
        move || {
            loop {
                match (&*write).write(&[1u8]) {
                    Err(err) if err.kind() == ErrorKind::Interrupted => continue,
                    // A full buffer already guarantees a wake, and a closed read end
                    // means the event loop has already shut down.
                    _ => break,
                }
            }
        }
    }
    pub(super) fn drain(&self) {
        let mut buf = [0u8; 64];
        loop {
            match (&self.read).read(&mut buf) {
                Ok(n) if n > 0 => continue,
                Err(err) if err.kind() == ErrorKind::Interrupted => continue,
                _ => break,
            }
        }
    }
}
impl AsFd for Wake {
    fn as_fd(&self) -> BorrowedFd<'_> {
        self.read.as_fd()
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::linux::input::Input;

    #[test]
    fn wake_notifies_drains_and_closes_fds_cleanly() {
        let wake = Wake::new().unwrap();
        let write_weak = Arc::downgrade(&wake.write);
        let notify = wake.notifier();
        assert_eq!(write_weak.strong_count(), 2);
        let mut input = Input::empty();

        let (_, woke_before) = input.wait(wake.as_fd(), 0, || 0).unwrap();
        assert!(!woke_before);

        notify();
        let (_, woke_after) = input.wait(wake.as_fd(), 0, || 0).unwrap();
        assert!(woke_after);

        wake.drain();
        let (_, woke_drained) = input.wait(wake.as_fd(), 0, || 0).unwrap();
        assert!(!woke_drained);

        // Dropping `Wake` closes the read end while `notify` retains the write `Arc<UnixStream>`.
        drop(wake);
        assert_eq!(write_weak.strong_count(), 1);
        // Detached worker notifications after `Wake` drops stay safe and non-blocking.
        notify();
        drop(notify);
        assert_eq!(write_weak.strong_count(), 0);
        assert!(write_weak.upgrade().is_none());
    }
}

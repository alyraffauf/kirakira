use anyhow::{Context, Result};
use std::{
    os::fd::{AsFd, AsRawFd, BorrowedFd, FromRawFd, OwnedFd},
    sync::Arc,
};

/// A pipe that wakes the event loop when a decode finishes.
pub(super) struct Wake {
    read: OwnedFd,
    write: Arc<OwnedFd>,
}
impl Wake {
    pub(super) fn new() -> Result<Self> {
        let mut fds = [-1; 2];
        #[cfg(target_os = "linux")]
        let (read, write) = {
            // SAFETY: pipe2 fills both descriptors on success with nonblocking
            // and close-on-exec set atomically.
            if unsafe { libc::pipe2(fds.as_mut_ptr(), libc::O_NONBLOCK | libc::O_CLOEXEC) } != 0 {
                return Err(std::io::Error::last_os_error()).context("No wake pipe");
            }
            // SAFETY: pipe2 returned 0, so both descriptors are newly opened and uniquely owned.
            unsafe { (OwnedFd::from_raw_fd(fds[0]), OwnedFd::from_raw_fd(fds[1])) }
        };
        #[cfg(not(target_os = "linux"))]
        let (read, write) = {
            // SAFETY: pipe fills both descriptors on success.
            if unsafe { libc::pipe(fds.as_mut_ptr()) } != 0 {
                return Err(std::io::Error::last_os_error()).context("No wake pipe");
            }
            // SAFETY: pipe returned 0, so both descriptors are newly opened and uniquely owned.
            // Wrap immediately so any fcntl failure closes both ends.
            let (read, write) =
                unsafe { (OwnedFd::from_raw_fd(fds[0]), OwnedFd::from_raw_fd(fds[1])) };
            for fd in [read.as_raw_fd(), write.as_raw_fd()] {
                // SAFETY: Both descriptors are open and owned by this function. Neither end
                // may block the event loop or a worker, and emulators must not inherit them.
                unsafe {
                    let flags = libc::fcntl(fd, libc::F_GETFL);
                    if flags < 0 || libc::fcntl(fd, libc::F_SETFL, flags | libc::O_NONBLOCK) < 0 {
                        return Err(std::io::Error::last_os_error())
                            .context("Configuring wake pipe");
                    }
                    let fd_flags = libc::fcntl(fd, libc::F_GETFD);
                    if fd_flags < 0
                        || libc::fcntl(fd, libc::F_SETFD, fd_flags | libc::FD_CLOEXEC) < 0
                    {
                        return Err(std::io::Error::last_os_error())
                            .context("Configuring wake pipe");
                    }
                }
            }
            (read, write)
        };
        Ok(Self {
            read,
            write: Arc::new(write),
        })
    }
    pub(super) fn notifier(&self) -> impl Fn() + Send + Sync + 'static {
        let write = Arc::clone(&self.write);
        move || {
            let byte = 1u8;
            loop {
                // SAFETY: `write` owns an open pipe descriptor for the duration of
                // the call, and `&byte` points to one readable byte. Rust's runtime
                // ignores SIGPIPE by default, so a closed read end returns EPIPE
                // and a full pipe returns EAGAIN; both are harmless here.
                let written =
                    unsafe { libc::write(write.as_raw_fd(), (&raw const byte).cast(), 1) };
                if written < 0
                    && std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR)
                {
                    continue;
                }
                break;
            }
        }
    }
    pub(super) fn drain(&self) {
        let mut buf = [0u8; 64];
        loop {
            // SAFETY: Reads into a local buffer from an open nonblocking pipe owned by `self`.
            let read =
                unsafe { libc::read(self.read.as_raw_fd(), buf.as_mut_ptr().cast(), buf.len()) };
            if read > 0 {
                continue;
            }
            if read < 0 && std::io::Error::last_os_error().raw_os_error() == Some(libc::EINTR) {
                continue;
            }
            break;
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

        // Dropping `Wake` closes the read end while `notify` retains the write `Arc<OwnedFd>`.
        drop(wake);
        assert_eq!(write_weak.strong_count(), 1);
        // Detached worker notifications after `Wake` drops stay safe and non-blocking.
        notify();
        drop(notify);
        assert_eq!(write_weak.strong_count(), 0);
        assert!(write_weak.upgrade().is_none());
    }
}

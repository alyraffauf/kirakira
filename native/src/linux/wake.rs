use anyhow::Result;
/// A pipe that wakes the event loop when a decode finishes.
pub(super) struct Wake {
    pub(super) read: i32,
    write: i32,
}
impl Wake {
    pub(super) fn new() -> Result<Self> {
        let mut fds = [0; 2];
        // SAFETY: pipe fills both descriptors on success.
        anyhow::ensure!(unsafe { libc::pipe(fds.as_mut_ptr()) } == 0, "No wake pipe");
        for fd in fds {
            // SAFETY: Both are fds pipe just opened. Neither end may block
            // the event loop or a worker, and emulators must not inherit them.
            unsafe {
                libc::fcntl(fd, libc::F_SETFL, libc::O_NONBLOCK);
                libc::fcntl(fd, libc::F_SETFD, libc::FD_CLOEXEC);
            }
        }
        Ok(Self {
            read: fds[0],
            write: fds[1],
        })
    }
    pub(super) fn notifier(&self) -> impl Fn() + Send + Sync + 'static {
        let fd = self.write;
        // SAFETY: The pipe lives as long as the process. A full pipe
        // already guarantees a wake, so a failed write is harmless.
        move || unsafe {
            libc::write(fd, [1u8].as_ptr().cast(), 1);
        }
    }
    pub(super) fn drain(&self) {
        let mut buf = [0u8; 64];
        // SAFETY: Reads into a local buffer from a nonblocking pipe.
        while unsafe { libc::read(self.read, buf.as_mut_ptr().cast(), buf.len()) } > 0 {}
    }
}

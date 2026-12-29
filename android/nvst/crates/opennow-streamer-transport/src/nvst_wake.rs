//! Local notification only. Commands and their ordering stay on the session's mpsc channel.
use std::io;
use std::net::{SocketAddr, UdpSocket};
use std::sync::Arc;
use std::time::Duration;
#[cfg(unix)]
use std::{
    io::{Read, Write},
    os::{fd::AsRawFd, unix::net::UnixStream},
};

pub(super) const COMMAND_BATCH: usize = 32;

pub(super) struct Wake {
    #[cfg(unix)]
    reader: UnixStream,
    #[cfg(unix)]
    writer: UnixStream,
}

impl Wake {
    #[cfg(unix)]
    pub(super) fn new() -> Option<Arc<Self>> {
        let (reader, writer) = UnixStream::pair().ok()?;
        reader.set_nonblocking(true).ok()?;
        writer.set_nonblocking(true).ok()?;
        Some(Arc::new(Self { reader, writer }))
    }

    #[cfg(not(unix))]
    pub(super) fn new() -> Option<Arc<Self>> {
        None
    }

    pub(super) fn notify(&self) {
        // Publish the command first. A full socket is already readable. Even if a
        // notification fails, the regular RTC timer bounds the next queue check.
        #[cfg(unix)]
        let _ = (&self.writer).write(&[1]);
    }

    #[cfg(unix)]
    fn wait(&self, socket: &UdpSocket, timeout: Duration) -> io::Result<Ready> {
        let mut fds = [socket.as_raw_fd(), self.reader.as_raw_fd()].map(|fd| libc::pollfd {
            fd,
            events: libc::POLLIN,
            revents: 0,
        });
        let ms = timeout.as_nanos().div_ceil(1_000_000).min(i32::MAX as u128) as i32;
        // SAFETY: both descriptors are borrowed for this call and fds contains exactly
        // two initialized, writable pollfd entries. poll retains no pointers.
        let n = unsafe { libc::poll(fds.as_mut_ptr(), fds.len() as _, ms) };
        if n < 0 {
            return Err(io::Error::last_os_error());
        }
        if n == 0 {
            return Ok(Ready::Timer);
        }
        if fds[1].revents & (libc::POLLERR | libc::POLLHUP | libc::POLLNVAL) != 0 {
            return Err(io::ErrorKind::BrokenPipe.into());
        }
        if fds[1].revents & libc::POLLIN != 0 {
            // Leave a wake pending for bursts larger than one command drain.
            (&self.reader).read(&mut [0; COMMAND_BATCH])?;
        }
        Ok(if fds[0].revents != 0 && fds[1].revents & libc::POLLIN != 0 {
            Ready::Both
        } else if fds[0].revents != 0 {
            Ready::Network
        } else {
            Ready::Commands
        })
    }
}

#[cfg(unix)]
#[derive(Debug, PartialEq)]
enum Ready {
    Both,
    Network,
    Commands,
    Timer,
}

#[derive(Default)]
pub(super) struct BundleWait {
    pub(super) wake: Option<Arc<Wake>>,
    socket_timeout: Option<Duration>,
    #[cfg(unix)]
    network_due: bool,
}

impl BundleWait {
    /// None means recheck commands without injecting an early RTC timeout.
    pub(super) fn receive(
        &mut self,
        socket: &UdpSocket,
        datagram: &mut [u8],
        timeout: Duration,
    ) -> io::Result<Option<(usize, SocketAddr)>> {
        #[cfg(unix)]
        if let Some(wake) = &self.wake {
            match wake.wait(socket, timeout) {
                // Give a waiting controller command one bounded drain before
                // processing a simultaneous datagram. If both remain ready,
                // alternate so bursts cannot starve audio or video.
                Ok(Ready::Both) if !self.network_due => {
                    self.network_due = true;
                    return Ok(None);
                }
                Ok(Ready::Commands) => return Ok(None),
                Ok(Ready::Timer) => return Err(io::ErrorKind::TimedOut.into()),
                Ok(Ready::Network | Ready::Both) => {
                    self.network_due = false;
                    return socket.recv_from(datagram).map(Some);
                }
                Err(e) if e.kind() == io::ErrorKind::Interrupted => return Ok(None),
                Err(_) => self.wake = None,
            }
        }
        if self.socket_timeout != Some(timeout) {
            socket.set_read_timeout(Some(timeout))?;
            self.socket_timeout = Some(timeout);
        }
        socket.recv_from(datagram).map(Some)
    }
}

#[cfg(all(test, unix))]
mod tests {
    use super::*;

    #[test]
    fn input_interrupts_an_idle_socket_and_does_not_leave_a_busy_loop() {
        let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
        let wake = Wake::new().unwrap();
        let sender = wake.clone();
        let thread = std::thread::spawn(move || {
            std::thread::sleep(Duration::from_millis(10));
            sender.notify();
        });
        assert_eq!(wake.wait(&socket, Duration::from_secs(1)).unwrap(), Ready::Commands);
        thread.join().unwrap();
        assert_eq!(wake.wait(&socket, Duration::ZERO).unwrap(), Ready::Timer);
    }

    #[test]
    fn simultaneous_network_and_input_preserve_network_progress_and_batch_limit() {
        let socket = UdpSocket::bind("127.0.0.1:0").unwrap();
        let wake = Wake::new().unwrap();
        socket.set_read_timeout(Some(Duration::from_secs(1))).unwrap();
        socket.send_to(&[42], socket.local_addr().unwrap()).unwrap();
        // Sending on loopback can complete before the datagram reaches the read queue.
        socket.peek_from(&mut [0]).unwrap();
        for _ in 0..=COMMAND_BATCH {
            wake.notify();
        }
        let mut wait = BundleWait {
            wake: Some(wake),
            ..Default::default()
        };
        let mut buf = [0; 8];
        let timeout = Duration::from_millis(100);
        assert!(wait.receive(&socket, &mut buf, timeout).unwrap().is_none());
        assert!(wait.receive(&socket, &mut buf, timeout).unwrap().is_some());
        assert_eq!(buf[0], 42);
        let error = wait.receive(&socket, &mut buf, Duration::from_millis(1)).unwrap_err();
        assert_eq!(error.kind(), io::ErrorKind::TimedOut);
    }
}

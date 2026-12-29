//! Drain queued video packets without waiting for a batch to fill. Never share
//! this socket or a packet queue with the input/audio workers.
use std::{
    io,
    net::{SocketAddr, UdpSocket},
};

#[cfg(any(test, target_os = "android"))]
const MAX_BATCH: usize = 16;
const DATAGRAM: usize = 65_536;
#[cfg(target_os = "android")]
const LIMIT: usize = MAX_BATCH;
#[cfg(not(target_os = "android"))]
const LIMIT: usize = 1;

pub(super) struct VideoBatch {
    bytes: Vec<u8>,
    packets: [(usize, SocketAddr); LIMIT],
    #[cfg(any(test, target_os = "android"))]
    limit: usize,
    pub reads: u64,
    pub full: u64,
    pub fallback: bool,
}

impl VideoBatch {
    pub fn new() -> Self {
        Self {
            bytes: vec![0; DATAGRAM * LIMIT],
            packets: [(0, SocketAddr::from(([0; 4], 0))); LIMIT],
            #[cfg(any(test, target_os = "android"))]
            limit: 4,
            reads: 0,
            full: 0,
            fallback: false,
        }
    }

    pub fn packet(&self, index: usize) -> (&[u8], SocketAddr) {
        let (len, source) = self.packets[index];
        let start = index * DATAGRAM;
        (&self.bytes[start..start + len], source)
    }

    pub fn receive(&mut self, socket: &UdpSocket) -> io::Result<usize> {
        #[cfg(target_os = "android")]
        if !self.fallback {
            match self.receive_many(socket) {
                Ok(count) => {
                    self.record(count);
                    return Ok(count);
                }
                Err(e)
                    if matches!(
                        e.raw_os_error(),
                        Some(libc::ENOSYS | libc::EPERM | libc::EINVAL | libc::EACCES)
                    ) =>
                {
                    self.fallback = true;
                }
                Err(e) => return Err(e),
            }
        }
        self.packets[0] = socket.recv_from(&mut self.bytes[..DATAGRAM])?;
        self.reads += 1;
        Ok(1)
    }

    // A full read signals backlog. Amortize housekeeping across more packets
    // until caught up, with a hard bound before servicing commands and reports.
    #[cfg(any(test, target_os = "android"))]
    fn record(&mut self, count: usize) {
        self.reads += 1;
        if count == self.limit {
            self.full += 1;
            self.limit = (2 * self.limit).min(MAX_BATCH);
        } else if count <= 2 {
            self.limit = 4;
        }
    }

    #[cfg(target_os = "android")]
    fn receive_many(&mut self, socket: &UdpSocket) -> io::Result<usize> {
        use std::{mem, os::fd::AsRawFd};
        // Bionic exports recvmmsg but libc's Android bindings omit the function.
        unsafe extern "C" {
            fn recvmmsg(
                fd: libc::c_int,
                msgs: *mut libc::mmsghdr,
                count: libc::c_uint,
                flags: libc::c_int,
                timeout: *const libc::timespec,
            ) -> libc::c_int;
        }
        // SAFETY: all-zero is valid for these plain C headers and addresses.
        let mut names: [libc::sockaddr_storage; LIMIT] = unsafe { mem::zeroed() };
        let mut iovs: [libc::iovec; LIMIT] = unsafe { mem::zeroed() };
        let mut msgs: [libc::mmsghdr; LIMIT] = unsafe { mem::zeroed() };
        for (i, buf) in self
            .bytes
            .chunks_exact_mut(DATAGRAM)
            .take(self.limit)
            .enumerate()
        {
            iovs[i].iov_base = buf.as_mut_ptr().cast();
            iovs[i].iov_len = buf.len();
            let header = &mut msgs[i].msg_hdr;
            header.msg_name = std::ptr::addr_of_mut!(names[i]).cast();
            header.msg_namelen = mem::size_of::<libc::sockaddr_storage>() as _;
            header.msg_iov = &mut iovs[i];
            header.msg_iovlen = 1;
        }
        // SAFETY: distinct writable buffers and per-packet addresses live through
        // the synchronous call. MSG_WAITFORONE keeps SO_RCVTIMEO for packet one
        // and switches to nonblocking reads for all remaining slots.
        let n = unsafe {
            recvmmsg(
                socket.as_raw_fd(),
                msgs.as_mut_ptr(),
                self.limit as _,
                libc::MSG_WAITFORONE,
                std::ptr::null(),
            )
        };
        if n < 0 {
            return Err(io::Error::last_os_error());
        }
        for i in 0..n as usize {
            let len = msgs[i].msg_hdr.msg_namelen;
            // SAFETY: a successful UDP receive supplies a kernel-initialized
            // sockaddr and its length, with space for either IP family.
            let source = unsafe { socket2::SockAddr::new(names[i], len) }
                .as_socket()
                .ok_or(io::ErrorKind::InvalidData)?;
            self.packets[i] = (msgs[i].msg_len as usize, source);
        }
        Ok(n as usize)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn burst_limit_is_bounded_and_resets_on_catchup() {
        let mut b = VideoBatch::new();

        for next in [8, 16, 16] {
            b.record(b.limit);
            assert_eq!(b.limit, next);
        }
        b.record(1);
        assert_eq!((b.limit, b.full, b.reads), (4, 3, 4));
    }
    #[test]
    fn lone_packet_and_distinct_sources() {
        let bind = || UdpSocket::bind("127.0.0.1:0").unwrap();
        let rx = bind();
        rx.set_read_timeout(Some(std::time::Duration::from_millis(100)))
            .unwrap();
        let mut b = VideoBatch::new();
        for tx in [bind(), bind()] {
            tx.send_to(b"hello", rx.local_addr().unwrap()).unwrap();
            assert_eq!(b.receive(&rx).unwrap(), 1);
            assert_eq!(b.packet(0), (&b"hello"[..], tx.local_addr().unwrap()));
        }
    }

    #[cfg(target_os = "android")]
    #[test]
    fn burst_drains_in_order_with_per_packet_source() {
        let bind = || UdpSocket::bind("127.0.0.1:0").unwrap();
        let rx = bind();
        rx.set_read_timeout(Some(std::time::Duration::from_millis(100)))
            .unwrap();
        let tx = [bind(), bind()];
        let mut b = VideoBatch::new();
        for i in 0..29 {
            tx[i % 2]
                .send_to(&[i as u8], rx.local_addr().unwrap())
                .unwrap();
        }
        let mut i = 0;
        for count in [4, 8, 16, 1] {
            assert_eq!(b.receive(&rx).unwrap(), count);
            for slot in 0..count {
                assert_eq!(
                    b.packet(slot),
                    (&[i as u8][..], tx[i % 2].local_addr().unwrap())
                );
                i += 1;
            }
        }
        assert!(!b.fallback);
        assert_eq!(b.limit, 4);
    }
}

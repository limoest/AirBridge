//! AF_PACKET raw 802.11 monitor socket on `wonder0` with Radiotap framing.

use std::collections::VecDeque;
use std::ffi::CStr;
use std::io;
use std::mem::{size_of, zeroed};
use std::os::fd::{AsRawFd, FromRawFd, OwnedFd};
use std::ptr;

use owly_awdl::driver::{Air, Received};
use owly_awdl::frame::Frame;
use owly_awdl::Time;
use tokio::io::unix::AsyncFd;

#[path = "../../owly/crates/owly-radio/src/radiotap.rs"]
#[allow(dead_code)]
mod radiotap;

const MONITOR_IFACE: &CStr = c"wonder0";
const ETH_P_ALL: u16 = 3;
const PACKET_IGNORE_OUTGOING: libc::c_int = 23;
const RCVBUF_BYTES: libc::c_int = 8 * 1024 * 1024;
const SNDBUF_BYTES: libc::c_int = 4 * 1024 * 1024;
const RX_BUF_SIZE: usize = 16 * 1024;
const TX_BATCH_CAP: usize = 32;

fn check_rc(rc: libc::ssize_t) -> io::Result<usize> {
    if rc < 0 {
        Err(io::Error::last_os_error())
    } else {
        Ok(rc as usize)
    }
}

fn set_buf(fd: libc::c_int, force_opt: libc::c_int, std_opt: libc::c_int, bytes: libc::c_int) {
    let rc = unsafe {
        libc::setsockopt(
            fd,
            libc::SOL_SOCKET,
            force_opt,
            (&raw const bytes).cast(),
            size_of::<libc::c_int>() as _,
        )
    };
    if rc < 0 {
        unsafe {
            libc::setsockopt(
                fd,
                libc::SOL_SOCKET,
                std_opt,
                (&raw const bytes).cast(),
                size_of::<libc::c_int>() as _,
            );
        }
    }
}

pub struct Monitor {
    fd: AsyncFd<OwnedFd>,
    rx_buf: Vec<u8>,
}

impl Monitor {
    pub fn open() -> io::Result<Self> {
        let ifindex = unsafe { libc::if_nametoindex(MONITOR_IFACE.as_ptr()) };
        if ifindex == 0 {
            return Err(io::Error::last_os_error());
        }
        let proto = ETH_P_ALL.to_be();
        let raw = unsafe {
            libc::socket(
                libc::AF_PACKET,
                libc::SOCK_RAW | libc::SOCK_CLOEXEC | libc::SOCK_NONBLOCK,
                i32::from(proto),
            )
        };
        check_rc(raw as libc::ssize_t)?;
        let fd = unsafe { OwnedFd::from_raw_fd(raw) };
        set_buf(raw, libc::SO_RCVBUFFORCE, libc::SO_RCVBUF, RCVBUF_BYTES);
        set_buf(raw, libc::SO_SNDBUFFORCE, libc::SO_SNDBUF, SNDBUF_BYTES);

        let addr = libc::sockaddr_ll {
            sll_family: libc::AF_PACKET as _,
            sll_protocol: proto,
            sll_ifindex: ifindex as _,
            sll_hatype: 0,
            sll_pkttype: 0,
            sll_halen: 0,
            sll_addr: [0; 8],
        };
        check_rc(unsafe {
            libc::bind(raw, (&raw const addr).cast(), size_of::<libc::sockaddr_ll>() as _)
        } as libc::ssize_t)?;

        let one: libc::c_int = 1;
        let _ = unsafe {
            libc::setsockopt(
                raw,
                libc::SOL_PACKET,
                PACKET_IGNORE_OUTGOING,
                (&raw const one).cast(),
                size_of::<libc::c_int>() as _,
            )
        };

        Ok(Self {
            fd: unsafe { AsyncFd::register(fd)? },
            rx_buf: vec![0u8; RX_BUF_SIZE],
        })
    }

    fn try_read_raw(raw_fd: libc::c_int, rx_buf: &mut [u8]) -> io::Result<Option<Received>> {
        loop {
            let n = unsafe { libc::recv(raw_fd, rx_buf.as_mut_ptr().cast(), rx_buf.len(), 0) };
            if n < 0 {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::Interrupted {
                    continue;
                }
                if err.kind() == io::ErrorKind::WouldBlock {
                    return Ok(None);
                }
                return Err(err);
            }
            let len = n as usize;
            if let Some(parsed) = radiotap::parse(&rx_buf[..len]) {
                return Ok(Some(Received {
                    bytes: parsed.frame.to_vec(),
                    rssi: parsed.rssi,
                }));
            }
        }
    }

    fn try_read_frame(&mut self) -> io::Result<Option<Received>> {
        Self::try_read_raw(self.fd.get_ref().as_raw_fd(), &mut self.rx_buf)
    }

    fn send_one(&self, frame: &Frame) -> Result<(), io::Error> {
        let mut hdr = [0u8; 16];
        let hdr_len = radiotap::write_tx_header(frame.rate, frame.no_ack, &mut hdr);
        let iov = [
            libc::iovec {
                iov_base: hdr.as_ptr().cast_mut().cast(),
                iov_len: hdr_len,
            },
            libc::iovec {
                iov_base: frame.bytes.as_ptr().cast_mut().cast(),
                iov_len: frame.bytes.len(),
            },
        ];
        loop {
            let rc = unsafe { libc::writev(self.fd.get_ref().as_raw_fd(), iov.as_ptr(), 2) };
            if rc < 0 {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::Interrupted {
                    continue;
                }
                return Err(err);
            }
            return Ok(());
        }
    }
}

impl Air for Monitor {
    async fn recv(&mut self) -> io::Result<Received> {
        loop {
            if let Some(pkt) = Self::try_read_raw(self.fd.get_ref().as_raw_fd(), &mut self.rx_buf)? {
                return Ok(pkt);
            }
            let mut guard = self.fd.readable().await?;
            match Self::try_read_raw(self.fd.get_ref().as_raw_fd(), &mut self.rx_buf) {
                Ok(Some(pkt)) => return Ok(pkt),
                Ok(None) => guard.clear_ready(),
                Err(e) => return Err(e),
            }
        }
    }

    fn try_recv(&mut self) -> io::Result<Option<Received>> {
        self.try_read_frame()
    }

    fn send(&mut self, frame: Frame) -> Result<(), Frame> {
        match self.send_one(&frame) {
            Ok(()) => Ok(()),
            Err(_) => Err(frame),
        }
    }

    fn supports_batch(&self) -> bool {
        true
    }

    fn send_batch(
        &mut self,
        frames: &mut VecDeque<(Time, Frame)>,
        recycled: &mut Vec<Vec<u8>>,
    ) -> (usize, bool) {
        let mut total_sent = 0usize;
        let raw_fd = self.fd.get_ref().as_raw_fd();
        while !frames.is_empty() {
            let batch_len = frames.len().min(TX_BATCH_CAP);
            let mut hdrs = [[0u8; 16]; TX_BATCH_CAP];
            let mut iovs = [[libc::iovec {
                iov_base: ptr::null_mut(),
                iov_len: 0,
            }; 2]; TX_BATCH_CAP];
            let mut msgs: [libc::mmsghdr; TX_BATCH_CAP] = unsafe { zeroed() };

            for (i, (_, frame)) in frames.iter().take(batch_len).enumerate() {
                let hdr_len = radiotap::write_tx_header(frame.rate, frame.no_ack, &mut hdrs[i]);
                iovs[i][0].iov_base = hdrs[i].as_ptr().cast_mut().cast();
                iovs[i][0].iov_len = hdr_len;
                iovs[i][1].iov_base = frame.bytes.as_ptr().cast_mut().cast();
                iovs[i][1].iov_len = frame.bytes.len();
                msgs[i].msg_hdr.msg_iov = iovs[i].as_mut_ptr();
                msgs[i].msg_hdr.msg_iovlen = 2 as _;
            }

            let rc = unsafe { libc::sendmmsg(raw_fd, msgs.as_mut_ptr(), batch_len as _, 0) };
            if rc > 0 {
                let n = rc as usize;
                for _ in 0..n {
                    if let Some((_, mut f)) = frames.pop_front() {
                        f.bytes.clear();
                        recycled.push(f.bytes);
                        total_sent += 1;
                    }
                }
                if n < batch_len {
                    return (total_sent, true);
                }
            } else {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::Interrupted {
                    continue;
                }
                if matches!(err.raw_os_error(), Some(libc::EAGAIN) | Some(libc::ENOBUFS)) {
                    return (total_sent, true);
                }
                if let Some((_, mut f)) = frames.pop_front() {
                    f.bytes.clear();
                    recycled.push(f.bytes);
                }
            }
        }
        (total_sent, false)
    }
}

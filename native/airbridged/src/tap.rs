//! Linux L2 TAP interface (`airbridge0`) with NDP synthesis and dynamic peer sync.

use std::collections::{BTreeSet, VecDeque};
use std::fs::OpenOptions;
use std::io;
use std::mem::zeroed;
use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::fs::OpenOptionsExt;
use std::process::Command;

use owly_awdl::driver::Netif;
use owly_awdl::{Ipv6Packet, MacAddr, PeerCaps};
use tokio::io::unix::AsyncFd;

use crate::ndp;
use crate::peer_ctl::PeerCtl;

pub const TAP_IFACE: &str = "airbridge0";
const RX_BUF_SIZE: usize = 8192;

fn run_ip(args: &[&str]) -> io::Result<()> {
    let out = Command::new("/system/bin/ip").args(args).output()?;
    if !out.status.success() {
        let msg = String::from_utf8_lossy(&out.stderr);
        return Err(io::Error::other(format!("ip {}: {}", args.join(" "), msg.trim())));
    }
    Ok(())
}

pub struct Tap {
    fd: AsyncFd<OwnedFd>,
    rx_buf: Vec<u8>,
    own: MacAddr,
    peer_ctl: PeerCtl,
    active_peers: BTreeSet<MacAddr>,
    pending_tx: VecDeque<Ipv6Packet>,
    mdns_scratch: Vec<u8>,
}

impl Tap {
    pub fn open(own: MacAddr, peer_ctl: PeerCtl) -> io::Result<Self> {
        let file = OpenOptions::new()
            .read(true)
            .write(true)
            .custom_flags(libc::O_NONBLOCK | libc::O_CLOEXEC)
            .open("/dev/net/tun")?;

        let mut req: libc::ifreq = unsafe { zeroed() };
        for (slot, b) in req.ifr_name.iter_mut().zip(TAP_IFACE.bytes()) {
            *slot = b as _;
        }
        req.ifr_ifru.ifru_flags = (libc::IFF_TAP | libc::IFF_NO_PI) as libc::c_short;
        let rc = unsafe { libc::ioctl(file.as_raw_fd(), libc::TUNSETIFF as _, &mut req) };
        if rc < 0 {
            return Err(io::Error::last_os_error());
        }
        let fd: OwnedFd = file.into();

        let mac_str = own.to_string();
        run_ip(&[
            "link",
            "set",
            "dev",
            TAP_IFACE,
            "address",
            &mac_str,
            "mtu",
            "1450",
            "txqueuelen",
            "8192",
            "addrgenmode",
            "none",
        ])?;
        let ll = format!("{}/64", own.link_local());
        run_ip(&["-6", "addr", "add", &ll, "dev", TAP_IFACE, "nodad"])?;
        run_ip(&["link", "set", "dev", TAP_IFACE, "up"])?;

        Ok(Self {
            fd: unsafe { AsyncFd::register(fd)? },
            rx_buf: vec![0u8; RX_BUF_SIZE],
            own,
            peer_ctl,
            active_peers: BTreeSet::new(),
            pending_tx: VecDeque::new(),
            mdns_scratch: Vec::with_capacity(2048),
        })
    }

    fn write_eth_fd(raw_fd: libc::c_int, eth: &[u8]) {
        let mut offset = 0;
        while offset < eth.len() {
            let rc = unsafe {
                libc::write(raw_fd, eth[offset..].as_ptr().cast(), eth.len() - offset)
            };
            if rc < 0 {
                let err = io::Error::last_os_error();
                if err.kind() == io::ErrorKind::Interrupted {
                    continue;
                }
                break;
            }
            offset += rc as usize;
        }
    }

    fn write_eth(&self, eth: &[u8]) {
        Self::write_eth_fd(self.fd.get_ref().as_raw_fd(), eth);
    }

    fn read_tap_raw(
        raw_fd: libc::c_int,
        rx_buf: &mut [u8],
        own: MacAddr,
        active_peers: &BTreeSet<MacAddr>,
        pending_tx: &mut VecDeque<Ipv6Packet>,
    ) -> io::Result<Option<Ipv6Packet>> {
        if let Some(pkt) = pending_tx.pop_front() {
            return Ok(Some(pkt));
        }
        loop {
            let n = unsafe { libc::read(raw_fd, rx_buf.as_mut_ptr().cast(), rx_buf.len()) };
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
            let frame = &rx_buf[..n as usize];
            let Some(pkt) = Ipv6Packet::from_ethernet(frame) else {
                continue;
            };
            if let Some(na_eth) = ndp::answer_neighbor_solicitation(pkt.src, &pkt.data, own) {
                Self::write_eth_fd(raw_fd, &na_eth);
                continue;
            }
            // Fan out local multicast mDNS queries over L2 unicast to active peers as well,
            // improving discovery reliability on cross-channel Apple devices.
            if is_multicast_mdns_query(&pkt) {
                for &peer_mac in active_peers {
                    pending_tx.push_back(Ipv6Packet {
                        dst: peer_mac,
                        src: pkt.src,
                        data: pkt.data.clone(),
                    });
                }
            }
            return Ok(Some(pkt));
        }
    }

    fn read_tap_once(&mut self) -> io::Result<Option<Ipv6Packet>> {
        Self::read_tap_raw(
            self.fd.get_ref().as_raw_fd(),
            &mut self.rx_buf,
            self.own,
            &self.active_peers,
            &mut self.pending_tx,
        )
    }
}

fn is_multicast_mdns_query(pkt: &Ipv6Packet) -> bool {
    if pkt.dst != MacAddr([0x33, 0x33, 0, 0, 0, 0xfb]) || pkt.data.len() < 40 + 20 {
        return false;
    }
    pkt.data[6] == 17 && u16::from_be_bytes([pkt.data[42], pkt.data[43]]) == 5353 && (pkt.data[50] & 0x80) == 0
}

impl Netif for Tap {
    async fn recv(&mut self) -> io::Result<Ipv6Packet> {
        loop {
            if let Some(pkt) = Self::read_tap_raw(
                self.fd.get_ref().as_raw_fd(),
                &mut self.rx_buf,
                self.own,
                &self.active_peers,
                &mut self.pending_tx,
            )? {
                return Ok(pkt);
            }
            let mut guard = self.fd.readable().await?;
            match Self::read_tap_raw(
                self.fd.get_ref().as_raw_fd(),
                &mut self.rx_buf,
                self.own,
                &self.active_peers,
                &mut self.pending_tx,
            ) {
                Ok(Some(pkt)) => return Ok(pkt),
                Ok(None) => guard.clear_ready(),
                Err(e) => return Err(e),
            }
        }
    }

    fn try_recv(&mut self) -> io::Result<Option<Ipv6Packet>> {
        self.read_tap_once()
    }

    fn deliver(&mut self, packet: Ipv6Packet) {
        self.deliver_slice(packet.dst, packet.src, &packet.data);
    }

    fn deliver_slice(&mut self, dst: MacAddr, src: MacAddr, data: &[u8]) {
        let (eff_dst, payload) = match ndp::rewrite_unicast_mdns_to_multicast(
            dst,
            data,
            self.own,
            &mut self.mdns_scratch,
        ) {
            Some((mcast_dst, len)) => (mcast_dst, &self.mdns_scratch[..len]),
            None => (dst, data),
        };
        let pkt = Ipv6Packet {
            dst: eff_dst,
            src,
            data: payload.to_vec(),
        };
        self.write_eth(&pkt.to_ethernet());
    }

    fn peer_up(&mut self, mac: MacAddr) {
        self.active_peers.insert(mac);
        self.peer_ctl.peer_up(mac, None);
    }

    fn peer_up_caps(&mut self, mac: MacAddr, caps: PeerCaps) {
        self.active_peers.insert(mac);
        self.peer_ctl.peer_up(mac, Some(caps));
    }

    fn peer_caps(&mut self, mac: MacAddr, caps: PeerCaps) {
        self.peer_ctl.peer_caps(mac, caps);
    }

    fn peer_down(&mut self, mac: MacAddr) {
        self.active_peers.remove(&mac);
        self.peer_ctl.peer_down(mac);
    }
}

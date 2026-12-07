//! Linux L2 TAP interface (`airbridge0`) with NDP synthesis, kernel neighbor sync,
//! active mDNS peer probing, and dynamic Qualcomm `pt_remote_peer_ctl` sync.

use std::collections::{BTreeMap, BTreeSet, VecDeque};
use std::fs::OpenOptions;
use std::io;
use std::mem::zeroed;
use std::os::fd::{AsRawFd, OwnedFd};
use std::os::unix::fs::OpenOptionsExt;
use std::process::Command;
use std::time::Duration;

use owly_awdl::driver::Netif;
use owly_awdl::{Ipv6Packet, MacAddr, PeerCaps};
use tokio::io::unix::AsyncFd;
use tokio::sync::mpsc;
use tokio::task::JoinHandle;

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

enum TapInject {
    Outbound(Ipv6Packet),
    InboundEth(Vec<u8>),
}

pub struct Tap {
    fd: AsyncFd<OwnedFd>,
    rx_buf: Vec<u8>,
    own: MacAddr,
    peer_ctl: PeerCtl,
    active_peers: BTreeSet<MacAddr>,
    pending_tx: VecDeque<Ipv6Packet>,
    mdns_scratch: Vec<u8>,
    inject_tx: mpsc::UnboundedSender<TapInject>,
    inject_rx: mpsc::UnboundedReceiver<TapInject>,
    discovery_tasks: BTreeMap<MacAddr, JoinHandle<()>>,
    neigh_tx: mpsc::UnboundedSender<(MacAddr, bool)>,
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

        let (inject_tx, inject_rx) = mpsc::unbounded_channel();
        let (neigh_tx, mut neigh_rx) = mpsc::unbounded_channel::<(MacAddr, bool)>();
        std::thread::Builder::new()
            .name("airbridge-neigh".into())
            .spawn(move || {
                while let Some((mac, add)) = neigh_rx.blocking_recv() {
                    let ll = mac.link_local().to_string();
                    let mac_s = mac.to_string();
                    if add {
                        let _ = run_ip(&[
                            "-6", "neigh", "replace", &ll, "lladdr", &mac_s, "dev", TAP_IFACE, "nud", "permanent",
                        ]);
                    } else {
                        let _ = run_ip(&["-6", "neigh", "del", &ll, "dev", TAP_IFACE]);
                    }
                }
            })?;

        Ok(Self {
            fd: unsafe { AsyncFd::register(fd)? },
            rx_buf: vec![0u8; RX_BUF_SIZE],
            own,
            peer_ctl,
            active_peers: BTreeSet::new(),
            pending_tx: VecDeque::new(),
            mdns_scratch: Vec::with_capacity(2048),
            inject_tx,
            inject_rx,
            discovery_tasks: BTreeMap::new(),
            neigh_tx,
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

    fn start_peer_discovery(&mut self, mac: MacAddr) {
        let _ = self.neigh_tx.send((mac, true));
        if let Some(prev) = self.discovery_tasks.remove(&mac) {
            prev.abort();
        }
        let own = self.own;
        let _ = self.inject_tx.send(TapInject::Outbound(
            ndp::build_airdrop_mdns_ptr_query(own, mac, true),
        ));
        let _ = self.inject_tx.send(TapInject::Outbound(
            ndp::build_airdrop_mdns_ptr_query(own, MacAddr([0x33, 0x33, 0, 0, 0, 0xfb]), true),
        ));
        let tx = self.inject_tx.clone();
        let handle = tokio::spawn(async move {
            for delay_ms in [80u64, 250, 700, 1200] {
                tokio::time::sleep(Duration::from_millis(delay_ms)).await;
                let _ = tx.send(TapInject::Outbound(
                    ndp::build_airdrop_mdns_ptr_query(own, mac, true),
                ));
                let _ = tx.send(TapInject::InboundEth(
                    ndp::build_airdrop_mdns_ptr_query(mac, MacAddr([0x33, 0x33, 0, 0, 0, 0xfb]), false)
                        .to_ethernet(),
                ));
            }
            loop {
                tokio::time::sleep(Duration::from_secs(3)).await;
                if tx
                    .send(TapInject::Outbound(
                        ndp::build_airdrop_mdns_ptr_query(own, mac, true),
                    ))
                    .is_err()
                {
                    break;
                }
            }
        });
        self.discovery_tasks.insert(mac, handle);
    }

    fn handle_inject(&self, inj: TapInject) -> Option<Ipv6Packet> {
        match inj {
            TapInject::Outbound(pkt) => Some(pkt),
            TapInject::InboundEth(eth) => {
                self.write_eth(&eth);
                None
            }
        }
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
}

fn is_multicast_mdns_query(pkt: &Ipv6Packet) -> bool {
    if pkt.dst != MacAddr([0x33, 0x33, 0, 0, 0, 0xfb]) || pkt.data.len() < 40 + 20 {
        return false;
    }
    pkt.data[6] == 17 && u16::from_be_bytes([pkt.data[42], pkt.data[43]]) == 5353 && (pkt.data[50] & 0x80) == 0
}

impl Netif for Tap {
    async fn recv(&mut self) -> io::Result<Ipv6Packet> {
        if let Some(pkt) = self.pending_tx.pop_front() {
            return Ok(pkt);
        }
        loop {
            while let Ok(inj) = self.inject_rx.try_recv() {
                if let Some(pkt) = self.handle_inject(inj) {
                    return Ok(pkt);
                }
            }
            if let Some(pkt) = Self::read_tap_raw(
                self.fd.get_ref().as_raw_fd(),
                &mut self.rx_buf,
                self.own,
                &self.active_peers,
                &mut self.pending_tx,
            )? {
                return Ok(pkt);
            }
            tokio::select! {
                biased;
                maybe = self.inject_rx.recv() => {
                    let Some(inj) = maybe else {
                        return Err(io::ErrorKind::BrokenPipe.into());
                    };
                    if let Some(pkt) = self.handle_inject(inj) {
                        return Ok(pkt);
                    }
                }
                guard = self.fd.readable() => {
                    let mut guard = guard?;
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
        }
    }

    fn try_recv(&mut self) -> io::Result<Option<Ipv6Packet>> {
        while let Ok(inj) = self.inject_rx.try_recv() {
            if let Some(pkt) = self.handle_inject(inj) {
                return Ok(Some(pkt));
            }
        }
        Self::read_tap_raw(
            self.fd.get_ref().as_raw_fd(),
            &mut self.rx_buf,
            self.own,
            &self.active_peers,
            &mut self.pending_tx,
        )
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
        self.start_peer_discovery(mac);
    }

    fn peer_up_caps(&mut self, mac: MacAddr, caps: PeerCaps) {
        self.active_peers.insert(mac);
        self.peer_ctl.peer_up(mac, Some(caps));
        self.start_peer_discovery(mac);
    }

    fn peer_caps(&mut self, mac: MacAddr, caps: PeerCaps) {
        self.peer_ctl.peer_caps(mac, caps);
    }

    fn peer_down(&mut self, mac: MacAddr) {
        self.active_peers.remove(&mac);
        self.peer_ctl.peer_down(mac);
        if let Some(task) = self.discovery_tasks.remove(&mac) {
            task.abort();
        }
        let _ = self.neigh_tx.send((mac, false));
    }
}

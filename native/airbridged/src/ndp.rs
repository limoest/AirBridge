//! IPv6 Neighbor Discovery synthesis, unicast mDNS fanout, and targeted mDNS PTR probing.

use std::net::Ipv6Addr;

use owly_awdl::{Ipv6Packet, MacAddr};

const HDR_LEN: usize = 40;
const NEXT_UDP: u8 = 17;
const NEXT_ICMPV6: u8 = 58;
const MDNS_PORT: u16 = 5353;
const ICMPV6_NS: u8 = 135;
const ICMPV6_NA: u8 = 136;

pub fn internet_checksum(src: Ipv6Addr, dst: Ipv6Addr, proto: u8, payload: &[u8]) -> u16 {
    let mut sum: u32 = 0;
    let mut feed = |bytes: &[u8]| {
        for pair in bytes.chunks(2) {
            let hi = u32::from(pair[0]);
            let lo = u32::from(pair.get(1).copied().unwrap_or(0));
            sum += (hi << 8) | lo;
        }
    };
    feed(&src.octets());
    feed(&dst.octets());
    feed(&(payload.len() as u32).to_be_bytes());
    feed(&[0, 0, 0, proto]);
    feed(payload);
    while sum >> 16 != 0 {
        sum = (sum & 0xffff) + (sum >> 16);
    }
    !(sum as u16)
}

/// Build an `_airdrop._tcp.local.` mDNS PTR query over IPv6 UDP (`ff02::fb:5353`).
/// When `dst_mac` is a peer's unicast MAC and `unicast_response` is true, Apple
/// `mDNSResponder` receives it in the shared AWDL slot and replies promptly.
pub fn build_airdrop_mdns_ptr_query(
    src_mac: MacAddr,
    dst_mac: MacAddr,
    unicast_response: bool,
) -> Ipv6Packet {
    const QNAME: &[u8] = b"\x08_airdrop\x04_tcp\x05local\x00";
    let dst_ip = Ipv6Addr::new(0xff02, 0, 0, 0, 0, 0, 0, 0xfb);
    let src_ip = src_mac.link_local();

    let mut dns = Vec::with_capacity(12 + QNAME.len() + 4);
    dns.extend_from_slice(&[0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0]);
    dns.extend_from_slice(QNAME);
    dns.extend_from_slice(&[0x00, 0x0c]); // PTR
    dns.extend_from_slice(if unicast_response { &[0x80, 0x01] } else { &[0x00, 0x01] });

    let udp_len = (8 + dns.len()) as u16;
    let mut udp = Vec::with_capacity(usize::from(udp_len));
    udp.extend_from_slice(&MDNS_PORT.to_be_bytes());
    udp.extend_from_slice(&MDNS_PORT.to_be_bytes());
    udp.extend_from_slice(&udp_len.to_be_bytes());
    udp.extend_from_slice(&[0, 0]);
    udp.extend_from_slice(&dns);
    let mut csum = internet_checksum(src_ip, dst_ip, NEXT_UDP, &udp);
    if csum == 0 {
        csum = 0xffff;
    }
    udp[6..8].copy_from_slice(&csum.to_be_bytes());

    let mut data = Vec::with_capacity(HDR_LEN + udp.len());
    data.extend_from_slice(&[0x60, 0, 0, 0]);
    data.extend_from_slice(&udp_len.to_be_bytes());
    data.push(NEXT_UDP);
    data.push(255);
    data.extend_from_slice(&src_ip.octets());
    data.extend_from_slice(&dst_ip.octets());
    data.extend_from_slice(&udp);

    Ipv6Packet {
        dst: dst_mac,
        src: src_mac,
        data,
    }
}

/// Synthesize an ICMPv6 Neighbor Advertisement for an OS Neighbor Solicitation
/// targeting an AWDL peer's modified EUI-64 link-local address.
pub fn answer_neighbor_solicitation(src_mac: MacAddr, data: &[u8], own_mac: MacAddr) -> Option<Vec<u8>> {
    if data.len() < HDR_LEN + 24 || (data[0] >> 4) != 6 || data[6] != NEXT_ICMPV6 {
        return None;
    }
    let payload_len = usize::from(u16::from_be_bytes([data[4], data[5]]));
    if payload_len < 24 || data.len() < HDR_LEN + payload_len {
        return None;
    }
    if data[HDR_LEN] != ICMPV6_NS || data[HDR_LEN + 1] != 0 {
        return None;
    }
    let target = Ipv6Addr::from(<[u8; 16]>::try_from(&data[48..64]).ok()?);
    let target_mac = MacAddr::from_link_local(target)?;
    if target_mac == own_mac {
        return None;
    }
    let src_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&data[8..24]).ok()?);
    let (dst_ip, dst_mac, flags) = if src_ip.is_unspecified() {
        (
            Ipv6Addr::new(0xff02, 0, 0, 0, 0, 0, 0, 1),
            MacAddr([0x33, 0x33, 0, 0, 0, 1]),
            [0x20, 0, 0, 0],
        )
    } else {
        (src_ip, src_mac, [0x60, 0, 0, 0])
    };

    let mut icmp = Vec::with_capacity(32);
    icmp.extend_from_slice(&[ICMPV6_NA, 0, 0, 0]);
    icmp.extend_from_slice(&flags);
    icmp.extend_from_slice(&target.octets());
    icmp.extend_from_slice(&[2, 1]);
    icmp.extend_from_slice(&target_mac.0);
    let csum = internet_checksum(target, dst_ip, NEXT_ICMPV6, &icmp);
    icmp[2..4].copy_from_slice(&csum.to_be_bytes());

    let mut ipv6 = Vec::with_capacity(HDR_LEN + icmp.len());
    ipv6.extend_from_slice(&[0x60, 0, 0, 0]);
    ipv6.extend_from_slice(&(icmp.len() as u16).to_be_bytes());
    ipv6.push(NEXT_ICMPV6);
    ipv6.push(255);
    ipv6.extend_from_slice(&target.octets());
    ipv6.extend_from_slice(&dst_ip.octets());
    ipv6.extend_from_slice(&icmp);

    Some(
        Ipv6Packet {
            dst: dst_mac,
            src: target_mac,
            data: ipv6,
        }
        .to_ethernet(),
    )
}

/// Fan out unicast mDNS responses addressed to `own_mac` to `ff02::fb` so our
/// bound mDNS socket receives them reliably even if Android's NsdService exists.
pub fn rewrite_unicast_mdns_to_multicast(
    dst: MacAddr,
    data: &[u8],
    own_mac: MacAddr,
    scratch: &mut Vec<u8>,
) -> Option<(MacAddr, usize)> {
    if data.len() < HDR_LEN + 20 || (data[0] >> 4) != 6 || data[6] != NEXT_UDP {
        return None;
    }
    let payload_len = usize::from(u16::from_be_bytes([data[4], data[5]]));
    if payload_len < 20 || data.len() < HDR_LEN + payload_len {
        return None;
    }
    let src_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&data[8..24]).ok()?);
    let dst_ip = Ipv6Addr::from(<[u8; 16]>::try_from(&data[24..40]).ok()?);
    if dst_ip != own_mac.link_local() || dst != own_mac {
        return None;
    }
    let udp = &data[HDR_LEN..HDR_LEN + payload_len];
    let dport = u16::from_be_bytes([udp[2], udp[3]]);
    let udp_len = usize::from(u16::from_be_bytes([udp[4], udp[5]]));
    if dport != MDNS_PORT || udp_len < 20 || udp_len > payload_len || (udp[10] & 0x80) == 0 {
        return None;
    }
    if internet_checksum(src_ip, dst_ip, NEXT_UDP, &udp[..udp_len]) != 0 {
        return None;
    }

    let mdns_group = Ipv6Addr::new(0xff02, 0, 0, 0, 0, 0, 0, 0xfb);
    scratch.clear();
    scratch.extend_from_slice(data);
    scratch[24..40].copy_from_slice(&mdns_group.octets());
    scratch[HDR_LEN + 6..HDR_LEN + 8].copy_from_slice(&[0, 0]);
    let mut sum = internet_checksum(src_ip, mdns_group, NEXT_UDP, &scratch[HDR_LEN..HDR_LEN + udp_len]);
    if sum == 0 {
        sum = 0xffff;
    }
    scratch[HDR_LEN + 6..HDR_LEN + 8].copy_from_slice(&sum.to_be_bytes());
    Some((MacAddr([0x33, 0x33, 0, 0, 0, 0xfb]), scratch.len()))
}

//! AirBridge root daemon: drives AWDL over `wonder0` + `airbridge0` and hosts AirDrop.

mod monitor;
mod ndp;
mod peer_ctl;
mod service;
mod tap;

use std::fs;
use std::io;
use std::path::PathBuf;

use owly_awdl::driver;
use owly_awdl::{Channel, Config, MacAddr, Presence, RadioConstraints, VhtProfile};
use tokio::signal::unix::{SignalKind, signal};
use tokio::sync::watch;

use monitor::Monitor;
use peer_ctl::PeerCtl;
use tap::{TAP_IFACE, Tap};

fn parse_mac(s: &str) -> io::Result<MacAddr> {
    let parts: Vec<&str> = s.trim().split(':').collect();
    if parts.len() != 6 {
        return Err(io::Error::other(format!("invalid MAC: {s}")));
    }
    let mut bytes = [0u8; 6];
    for (i, p) in parts.iter().enumerate() {
        bytes[i] = u8::from_str_radix(p, 16)
            .map_err(|_| io::Error::other(format!("invalid MAC byte: {p}")))?;
    }
    Ok(MacAddr(bytes))
}

#[tokio::main(flavor = "current_thread")]
async fn main() -> io::Result<()> {
    tracing_subscriber::fmt()
        .with_ansi(false)
        .without_time()
        .init();

    let app_dir: PathBuf = std::env::var("AIRBRIDGE_APP_DIR")
        .map_err(|_| io::Error::other("AIRBRIDGE_APP_DIR is required"))?
        .into();
    let app_uid: u32 = std::env::var("AIRBRIDGE_APP_UID")
        .map_err(|_| io::Error::other("AIRBRIDGE_APP_UID is required"))?
        .parse()
        .map_err(io::Error::other)?;
    let device_name = std::env::var("AIRBRIDGE_DEVICE_NAME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "AirBridge".to_owned());
    let model_name = std::env::var("AIRBRIDGE_MODEL_NAME")
        .ok()
        .filter(|s| !s.trim().is_empty())
        .unwrap_or_else(|| "Android".to_owned());

    let own = parse_mac(&fs::read_to_string("/sys/class/net/wondertap0/address")?)?;

    let mut cfg = Config::new(
        own,
        &device_name,
        RadioConstraints {
            channel: Channel(149),
            presence: Presence::Fixed,
        },
    );
    cfg.no_ack = false;
    cfg.accept_addba = true;
    cfg.accept_addba_amsdu = true;
    cfg.initiate_addba = true;
    cfg.initiate_addba_window = 64;
    cfg.unicast_queue = 512;
    cfg.burst_limit = 256;
    cfg.vht_profile = VhtProfile::PsfAndMif2ssSgi { max_ampdu_exp: 7 };
    cfg.amsdu = true;
    cfg.amsdu_coalesce_us = 1_000;
    cfg.max_frame = 7935;
    cfg.rssi_threshold = None;
    cfg.fast_discovery = true;

    let peer_ctl = PeerCtl::from_sysfs();
    if peer_ctl.is_enabled() {
        cfg.max_peers = 8;
    }

    let mut sigterm = signal(SignalKind::terminate())?;
    let mut sigint = signal(SignalKind::interrupt())?;
    let (peers_tx, peers_rx) = watch::channel(Vec::new());

    let running = driver::spawn(
        cfg,
        move || {
            let air = Monitor::open()?;
            let netif = Tap::open(own, peer_ctl)?;
            Ok((air, netif))
        },
        peers_tx,
    )?;

    let mut failed = running.failed();
    let svc_rx = peers_rx.clone();
    let mut svc_task = tokio::spawn(async move {
        service::run(app_dir, app_uid, own, device_name, model_name, svc_rx).await
    });

    println!("AIRBRIDGE_READY iface={TAP_IFACE} addr={}", own.link_local());

    let res = loop {
        tokio::select! {
            _ = sigterm.recv() => break Ok(()),
            _ = sigint.recv() => break Ok(()),
            svc_res = &mut svc_task => {
                break match svc_res {
                    Ok(r) => r,
                    Err(e) => Err(io::Error::other(e)),
                };
            }
            _ = failed.changed() => {
                let msg = failed.borrow().clone().unwrap_or_else(|| "awdl driver exited".into());
                break Err(io::Error::other(msg));
            }
        }
    };

    running.stop();
    svc_task.abort();
    res
}

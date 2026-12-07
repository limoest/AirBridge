//! AirDrop receiver/sender service and JSON-file IPC with the AirBridge Android app.

use std::collections::HashMap;
use std::fs;
use std::io;
use std::net::SocketAddrV6;
use std::os::unix::ffi::OsStrExt;
use std::os::unix::fs::PermissionsExt;
use std::path::{Path, PathBuf};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use owly_airdrop::driver::mdns::Mdns;
use owly_airdrop::driver::receiver::{Options, Receiver, ReceiverEvent, Request};
use owly_airdrop::driver::sender::{Event as SendEvent, Payload, Sender};
use owly_airdrop::driver::tls::Identity;
use owly_airdrop::proto::mdns::{BrowseEvent, Burst, RECEIVER_FLAGS, Service};
use owly_airdrop::proto::messages::Offer;
use owly_airdrop::proto::{receiver, sender};
use owly_awdl::{MacAddr, PeerInfo};
use serde_json::{Value, json};
use tokio::sync::{mpsc, watch};

use crate::tap::TAP_IFACE;

#[derive(Clone)]
struct DiscoveredPeer {
    instance: String,
    addr: SocketAddrV6,
    flags: u32,
    computer_name: Option<String>,
    model_name: Option<String>,
    mac: String,
}

fn copy_selinux_label(path: &Path, template_dir: &Path) -> io::Result<()> {
    let src = std::ffi::CString::new(template_dir.as_os_str().as_bytes())?;
    let dst = std::ffi::CString::new(path.as_os_str().as_bytes())?;
    let mut buf = [0u8; 512];
    let n = unsafe {
        libc::getxattr(
            src.as_ptr(),
            c"security.selinux".as_ptr(),
            buf.as_mut_ptr().cast(),
            buf.len(),
        )
    };
    if n < 0 {
        return Err(io::Error::last_os_error());
    }
    if unsafe {
        libc::setxattr(
            dst.as_ptr(),
            c"security.selinux".as_ptr(),
            buf.as_ptr().cast(),
            n as usize,
            0,
        )
    } != 0
    {
        return Err(io::Error::last_os_error());
    }
    Ok(())
}

fn hand_over_to_app(path: &Path, uid: u32, app_dir: &Path) -> io::Result<()> {
    let meta = fs::symlink_metadata(path)?;
    if meta.file_type().is_symlink() {
        return Err(io::Error::other("refusing symlink in received payload"));
    }
    let c_path = std::ffi::CString::new(path.as_os_str().as_bytes())?;
    if unsafe { libc::chown(c_path.as_ptr(), uid, uid) } != 0 {
        return Err(io::Error::last_os_error());
    }
    fs::set_permissions(
        path,
        fs::Permissions::from_mode(if meta.is_dir() { 0o700 } else { 0o600 }),
    )?;
    let _ = copy_selinux_label(path, app_dir);
    if meta.is_dir() {
        for entry in fs::read_dir(path)? {
            hand_over_to_app(&entry?.path(), uid, app_dir)?;
        }
    }
    Ok(())
}

fn write_status(dir: &Path, state: &Value) -> io::Result<()> {
    let tmp = dir.join("status.tmp");
    fs::write(&tmp, serde_json::to_vec(state)?)?;
    fs::set_permissions(&tmp, fs::Permissions::from_mode(0o644))?;
    let _ = copy_selinux_label(&tmp, dir);
    fs::rename(tmp, dir.join("status.json"))
}

fn build_peer_list(
    receivers: &HashMap<String, DiscoveredPeer>,
    awdl_peers: &[PeerInfo],
) -> Vec<Value> {
    let mut out: Vec<Value> = receivers
        .values()
        .map(|r| {
            let awdl = awdl_peers
                .iter()
                .find(|p| p.mac.to_string().eq_ignore_ascii_case(&r.mac));
            let display = r
                .computer_name
                .clone()
                .or_else(|| awdl.map(|p| p.name.clone()).filter(|n| !n.is_empty()))
                .unwrap_or_else(|| format!("Apple ({})", &r.instance));
            json!({
                "instance": r.instance,
                "name": display,
                "model": r.model_name.clone().unwrap_or_default(),
                "mac": r.mac,
                "rssi": awdl.map(|p| p.rssi),
                "deviceClass": awdl.map(|p| p.devclass),
                "ready": true
            })
        })
        .collect();
    out.sort_by(|a, b| a["name"].as_str().cmp(&b["name"].as_str()));
    out
}

pub async fn run(
    app_dir: PathBuf,
    app_uid: u32,
    own: MacAddr,
    device_name: String,
    model_name: String,
    mut awdl_peers: watch::Receiver<Vec<PeerInfo>>,
) -> io::Result<()> {
    let res = serve(&app_dir, app_uid, own, &device_name, &model_name, &mut awdl_peers).await;
    if let Err(err) = &res {
        let _ = write_status(
            &app_dir,
            &json!({
                "state": "error",
                "message": err.to_string()
            }),
        );
    }
    res
}

async fn serve(
    app_dir: &Path,
    app_uid: u32,
    own: MacAddr,
    device_name: &str,
    model_name: &str,
    awdl_peers: &mut watch::Receiver<Vec<PeerInfo>>,
) -> io::Result<()> {
    fs::create_dir_all(app_dir.join("commands"))?;
    fs::create_dir_all(app_dir.join("received"))?;
    fs::create_dir_all(app_dir.join("outbox"))?;

    let scope = unsafe { libc::if_nametoindex(c"airbridge0".as_ptr()) };
    if scope == 0 {
        return Err(io::Error::other(format!("interface {TAP_IFACE} not found")));
    }

    rustls::crypto::ring::default_provider().install_default().ok();
    let identity = Identity::generate()?;
    let mut rx_cfg = receiver::Config::new(device_name);
    rx_cfg.model_name = model_name.to_owned();
    rx_cfg.limits.max_upload_body = 8 << 30;

    let (server, mut rx_events) = Receiver::bind(
        SocketAddrV6::new(own.link_local(), 8771, 0, scope),
        &identity,
        Options::new(rx_cfg, app_dir.join("received")).with_progress(true),
    )
    .await?;
    tokio::spawn(server.run());

    let id = own.to_string().replace(':', "");
    let mdns = Mdns::new(scope).with_burst(Some(Burst {
        count: 3,
        interval: Duration::from_millis(250),
        pause: Duration::from_secs(2),
    }));
    let (_reg, mut browse) = mdns
        .register_and_browse(Service {
            instance: id.clone(),
            host: format!("airbridge-{id}"),
            port: 8771,
            addr: own.link_local(),
            flags: RECEIVER_FLAGS,
        })
        .await?;

    let session = format!(
        "{}-{}",
        std::process::id(),
        SystemTime::now()
            .duration_since(UNIX_EPOCH)
            .map_err(io::Error::other)?
            .as_millis()
    );

    let mut receivers: HashMap<String, DiscoveredPeer> = HashMap::new();
    let mut pending_asks: HashMap<u64, Request> = HashMap::new();
    let mut state = json!({
        "session": session,
        "state": "ready",
        "deviceName": device_name,
        "ownMac": own.to_string(),
        "peers": [],
        "rawAwdlPeers": [],
        "pendingRequest": null,
        "sendBusy": false,
        "transfer": null,
        "receivedFiles": [],
        "message": "AirBridge ready — discoverable by iPhone / Mac"
    });
    write_status(app_dir, &state)?;

    let (bg_tx, mut bg_rx) = mpsc::unbounded_channel::<Value>();
    let (probe_tx, mut probe_rx) = mpsc::unbounded_channel::<(String, Option<String>, Option<String>)>();
    let mut tick = tokio::time::interval(Duration::from_millis(250));

    loop {
        tokio::select! {
            _ = awdl_peers.changed() => {
                let raw: Vec<PeerInfo> = awdl_peers.borrow_and_update().clone();
                state["rawAwdlPeers"] = json!(raw.iter().map(|p| json!({
                    "mac": p.mac.to_string(),
                    "name": p.name,
                    "rssi": p.rssi,
                    "deviceClass": p.devclass
                })).collect::<Vec<_>>());
                state["peers"] = json!(build_peer_list(&receivers, &raw));
            }
            Some(event) = browse.events.recv() => match event {
                BrowseEvent::Found(found) => {
                    if found.addr == own.link_local() {
                        continue;
                    }
                    let addr = SocketAddrV6::new(found.addr, found.port, 0, scope);
                    let mac = MacAddr::from_link_local(found.addr)
                        .map(|m| m.to_string())
                        .unwrap_or_default();
                    let need_probe = !receivers.contains_key(&found.instance);
                    receivers.insert(
                        found.instance.clone(),
                        DiscoveredPeer {
                            instance: found.instance.clone(),
                            addr,
                            flags: found.flags,
                            computer_name: receivers.get(&found.instance).and_then(|p| p.computer_name.clone()),
                            model_name: receivers.get(&found.instance).and_then(|p| p.model_name.clone()),
                            mac,
                        },
                    );
                    if need_probe {
                        let inst = found.instance.clone();
                        let ptx = probe_tx.clone();
                        let dev = device_name.to_owned();
                        let sid = id.clone();
                        tokio::spawn(async move {
                            let mut cfg = sender::Config::new(dev, sid);
                            cfg.model_name = "Android".into();
                            if let Ok(s) = Sender::new(cfg)
                                && let Ok(Some(info)) = s.discover(addr).await
                            {
                                let _ = ptx.send((inst, Some(info.computer_name), info.model_name));
                            }
                        });
                    }
                    let raw = awdl_peers.borrow().clone();
                    state["peers"] = json!(build_peer_list(&receivers, &raw));
                }
                BrowseEvent::Lost(instance) => {
                    receivers.remove(&instance);
                    let raw = awdl_peers.borrow().clone();
                    state["peers"] = json!(build_peer_list(&receivers, &raw));
                }
            },
            Some((inst, cname, mname)) = probe_rx.recv() => {
                if let Some(entry) = receivers.get_mut(&inst) {
                    entry.computer_name = cname;
                    entry.model_name = mname;
                    let raw = awdl_peers.borrow().clone();
                    state["peers"] = json!(build_peer_list(&receivers, &raw));
                }
            }
            Some(event) = rx_events.recv() => match event {
                ReceiverEvent::Discovered { .. } => {
                    state["message"] = json!("Nearby Apple device discovered us");
                }
                ReceiverEvent::Request(req) => {
                    let files = match &req.ask.offer {
                        Offer::Files(files) => files.iter().map(|f| f.name.clone()).collect::<Vec<_>>(),
                        Offer::Urls(urls) => urls.clone(),
                    };
                    pending_asks.clear();
                    state["pendingRequest"] = json!({
                        "id": req.id,
                        "sender": req.ask.sender_computer_name,
                        "files": files
                    });
                    pending_asks.insert(req.id, req);
                }
                ReceiverEvent::Withdrawn { id } => {
                    pending_asks.remove(&id);
                    if state["pendingRequest"]["id"].as_u64() == Some(id) {
                        state["pendingRequest"] = Value::Null;
                    }
                }
                ReceiverEvent::Progress { id: _, written, wire_bytes, total, elapsed } => {
                    let secs = elapsed.as_secs_f64();
                    let mbps = if secs > 0.0 { (written as f64 / 1_000_000.0) / secs } else { 0.0 };
                    state["transfer"] = json!({
                        "active": true,
                        "ok": Value::Null,
                        "direction": "recv",
                        "bytes": written,
                        "wireBytes": wire_bytes,
                        "total": total,
                        "elapsedMs": elapsed.as_millis() as u64,
                        "speedMbps": mbps
                    });
                }
                ReceiverEvent::Received { id: _, paths, bytes, wire_bytes, duration } => {
                    for p in &paths {
                        let _ = hand_over_to_app(p, app_uid, app_dir);
                    }
                    let secs = duration.as_secs_f64();
                    let mbps = if secs > 0.0 { (bytes as f64 / 1_000_000.0) / secs } else { 0.0 };
                    state["receivedFiles"] = json!(paths.iter().map(|p| p.to_string_lossy()).collect::<Vec<_>>());
                    state["message"] = json!(format!("Received {} item(s) ({:.2} MB/s)", paths.len(), mbps));
                    state["transfer"] = json!({
                        "active": false,
                        "ok": true,
                        "direction": "recv",
                        "files": paths.len(),
                        "bytes": bytes,
                        "wireBytes": wire_bytes,
                        "total": bytes,
                        "elapsedMs": duration.as_millis() as u64,
                        "speedMbps": mbps
                    });
                }
                ReceiverEvent::Urls { id: _, urls } => {
                    state["receivedUrls"] = json!(urls);
                    state["message"] = json!(format!("Received {} URL(s)", urls.len()));
                }
                ReceiverEvent::Failed { id: _, reason } => {
                    state["message"] = json!(format!("Receive failed: {reason}"));
                    state["transfer"] = json!({
                        "active": false,
                        "ok": false,
                        "direction": "recv",
                        "error": reason
                    });
                }
            },
            Some(patch) = bg_rx.recv() => {
                if let Some(obj) = patch.as_object() {
                    for (k, v) in obj {
                        state[k] = v.clone();
                    }
                }
            }
            _ = tick.tick() => {
                if let Ok(entries) = fs::read_dir(app_dir.join("commands")) {
                    for entry in entries.flatten() {
                        let path = entry.path();
                        if path.extension().and_then(|s| s.to_str()) != Some("json") {
                            continue;
                        }
                        let raw = fs::read(&path).ok();
                        let _ = fs::remove_file(&path);
                        let Some(cmd): Option<Value> = raw
                            .filter(|b| b.len() <= 32768)
                            .and_then(|b| serde_json::from_slice(&b).ok())
                        else {
                            continue;
                        };
                        match cmd["op"].as_str().unwrap_or("") {
                            "accept" => {
                                if let Some(req) = cmd["id"].as_u64().and_then(|rid| pending_asks.remove(&rid)) {
                                    req.accept();
                                    state["pendingRequest"] = Value::Null;
                                    state["message"] = json!("Receiving...");
                                }
                            }
                            "decline" => {
                                if let Some(req) = cmd["id"].as_u64().and_then(|rid| pending_asks.remove(&rid)) {
                                    req.decline();
                                    state["pendingRequest"] = Value::Null;
                                    state["message"] = json!("Declined");
                                }
                            }
                            "send" if state["sendBusy"] != true => {
                                let target = cmd["target"].as_str().unwrap_or("");
                                let Some(peer) = receivers.get(target).cloned() else {
                                    state["message"] = json!("Target device is no longer visible");
                                    continue;
                                };
                                let allowed_dir = app_dir.join("outbox").canonicalize().unwrap_or_else(|_| app_dir.join("outbox"));
                                let mut files: Vec<PathBuf> = Vec::new();
                                if let Some(arr) = cmd["paths"].as_array() {
                                    for item in arr {
                                        if let Some(s) = item.as_str()
                                            && let Ok(canon) = PathBuf::from(s).canonicalize()
                                            && canon.starts_with(&allowed_dir)
                                            && canon.is_file()
                                        {
                                            files.push(canon);
                                        }
                                    }
                                }
                                if files.is_empty() {
                                    state["message"] = json!("No valid files to send");
                                    continue;
                                }
                                let total_bytes: u64 = files
                                    .iter()
                                    .map(|p| fs::metadata(p).map(|m| m.len()).unwrap_or(0))
                                    .sum();
                                let file_count = files.len();
                                let tx = bg_tx.clone();
                                let dev = device_name.to_owned();
                                let mname = model_name.to_owned();
                                let sid = id.clone();
                                state["sendBusy"] = json!(true);
                                state["message"] = json!("Waiting for Apple device to accept...");
                                tokio::spawn(async move {
                                    let (ptx, mut prx) = mpsc::unbounded_channel();
                                    let mon_tx = tx.clone();
                                    let monitor = tokio::spawn(async move {
                                        let mut started: Option<Instant> = None;
                                        let mut last_emit: Option<Instant> = None;
                                        while let Some(ev) = prx.recv().await {
                                            match ev {
                                                SendEvent::Accepted => {
                                                    let now = Instant::now();
                                                    started = Some(now);
                                                    last_emit = Some(now);
                                                    let _ = mon_tx.send(json!({
                                                        "message": "Accepted, uploading...",
                                                        "transfer": {
                                                            "active": true, "ok": Value::Null, "direction": "send",
                                                            "bytes": 0, "total": total_bytes, "elapsedMs": 0, "speedMbps": 0.0
                                                        }
                                                    }));
                                                }
                                                SendEvent::Progress(p) => {
                                                    let now = Instant::now();
                                                    let st = *started.get_or_insert(now);
                                                    if p.sent == p.total || last_emit.is_none_or(|t| now.duration_since(t) >= Duration::from_millis(200)) {
                                                        last_emit = Some(now);
                                                        let secs = now.duration_since(st).as_secs_f64();
                                                        let est = if p.total > 0 && total_bytes > 0 {
                                                            ((p.sent as u128 * total_bytes as u128) / p.total as u128) as u64
                                                        } else {
                                                            p.sent
                                                        };
                                                        let mbps = if secs > 0.0 { (est as f64 / 1_000_000.0) / secs } else { 0.0 };
                                                        let _ = mon_tx.send(json!({
                                                            "transfer": {
                                                                "active": true, "ok": Value::Null, "direction": "send",
                                                                "bytes": est, "total": total_bytes,
                                                                "elapsedMs": now.duration_since(st).as_millis() as u64,
                                                                "speedMbps": mbps
                                                            }
                                                        }));
                                                    }
                                                }
                                            }
                                        }
                                        started
                                    });
                                    let t0 = Instant::now();
                                    let mut cfg = sender::Config::new(dev, sid);
                                    cfg.model_name = mname;
                                    let outcome = match Sender::new(cfg) {
                                        Ok(s) => s.send(peer.addr, &Payload::Files(files), peer.flags, Some(ptx)).await,
                                        Err(e) => Err(e),
                                    };
                                    let started = monitor.await.unwrap_or(None);
                                    let secs = started.unwrap_or(t0).elapsed().as_secs_f64();
                                    let mbps = if secs > 0.0 { (total_bytes as f64 / 1_000_000.0) / secs } else { 0.0 };
                                    let patch = match outcome {
                                        Ok(sender::Outcome::Delivered) => json!({
                                            "sendBusy": false,
                                            "message": format!("Sent {file_count} item(s) ({:.2} MB/s)", mbps),
                                            "transfer": {
                                                "active": false, "ok": true, "direction": "send",
                                                "files": file_count, "bytes": total_bytes, "total": total_bytes,
                                                "elapsedMs": (secs * 1000.0) as u64, "speedMbps": mbps
                                            }
                                        }),
                                        Ok(sender::Outcome::Declined) => json!({
                                            "sendBusy": false,
                                            "message": "Declined or timed out",
                                            "transfer": {"active": false, "ok": false, "direction": "send"}
                                        }),
                                        Ok(sender::Outcome::Failed(e)) => json!({
                                            "sendBusy": false,
                                            "message": format!("Send failed: {e}"),
                                            "transfer": {"active": false, "ok": false, "direction": "send", "error": e}
                                        }),
                                        Err(e) => json!({
                                            "sendBusy": false,
                                            "message": format!("Send error: {e}"),
                                            "transfer": {"active": false, "ok": false, "direction": "send", "error": e.to_string()}
                                        }),
                                    };
                                    let _ = tx.send(patch);
                                });
                            }
                            "send_url" if state["sendBusy"] != true => {
                                let target = cmd["target"].as_str().unwrap_or("");
                                let url = cmd["url"].as_str().unwrap_or("").trim().to_owned();
                                let Some(peer) = receivers.get(target).cloned() else {
                                    state["message"] = json!("Target device is no longer visible");
                                    continue;
                                };
                                if url.is_empty() {
                                    state["message"] = json!("Empty URL");
                                    continue;
                                }
                                let tx = bg_tx.clone();
                                let dev = device_name.to_owned();
                                let mname = model_name.to_owned();
                                let sid = id.clone();
                                state["sendBusy"] = json!(true);
                                state["message"] = json!("Sending link to Apple device...");
                                tokio::spawn(async move {
                                    let mut cfg = sender::Config::new(dev, sid);
                                    cfg.model_name = mname;
                                    let outcome = match Sender::new(cfg) {
                                        Ok(s) => s.send(peer.addr, &Payload::Urls(vec![url]), peer.flags, None).await,
                                        Err(e) => Err(e),
                                    };
                                    let patch = match outcome {
                                        Ok(sender::Outcome::Delivered) => json!({
                                            "sendBusy": false,
                                            "message": "Link delivered",
                                            "transfer": {"active": false, "ok": true, "direction": "send"}
                                        }),
                                        Ok(sender::Outcome::Declined) => json!({
                                            "sendBusy": false,
                                            "message": "Link declined",
                                            "transfer": {"active": false, "ok": false, "direction": "send"}
                                        }),
                                        Ok(sender::Outcome::Failed(e)) => json!({
                                            "sendBusy": false,
                                            "message": format!("Link failed: {e}"),
                                            "transfer": {"active": false, "ok": false, "direction": "send", "error": e}
                                        }),
                                        Err(e) => json!({
                                            "sendBusy": false,
                                            "message": format!("Link error: {e}"),
                                            "transfer": {"active": false, "ok": false, "direction": "send", "error": e.to_string()}
                                        }),
                                    };
                                    let _ = tx.send(patch);
                                });
                            }
                            _ => {}
                        }
                    }
                }
            }
        }
        write_status(app_dir, &state)?;
    }
}

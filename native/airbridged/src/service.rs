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

fn is_uuid_like(s: &str) -> bool {
    let t = s.trim();
    if t.len() == 36 {
        let b = t.as_bytes();
        if b[8] == b'-' && b[13] == b'-' && b[18] == b'-' && b[23] == b'-' {
            return b
                .iter()
                .enumerate()
                .all(|(i, c)| matches!(i, 8 | 13 | 18 | 23) || c.is_ascii_hexdigit());
        }
    }
    (t.len() == 32 || t.len() == 12) && t.bytes().all(|c| c.is_ascii_hexdigit())
}

fn sanitize_peer_text(s: Option<&str>) -> Option<String> {
    let raw = s?;
    let cleaned: String = raw
        .chars()
        .filter(|c| !c.is_control())
        .collect::<String>()
        .trim()
        .to_owned();
    if cleaned.is_empty() || is_uuid_like(&cleaned) {
        None
    } else {
        Some(cleaned)
    }
}

fn device_class_label(devclass: Option<u8>) -> &'static str {
    match devclass {
        Some(1) => "Mac",
        Some(2) => "iPhone / iPad",
        Some(8) => "Apple TV",
        _ => "Apple 设备",
    }
}

fn short_tag(mac: &str, instance: &str) -> String {
    let hex: String = mac.chars().filter(|c| c.is_ascii_hexdigit()).collect();
    if hex.len() >= 4 {
        return hex[hex.len() - 4..].to_ascii_uppercase();
    }
    let inst: String = instance.chars().take(4).collect();
    inst.to_ascii_uppercase()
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
            let resolved_name = sanitize_peer_text(r.computer_name.as_deref());
            let awdl_clean = awdl.and_then(|p| sanitize_peer_text(Some(p.name.as_str())));
            let devclass = awdl.map(|p| p.devclass);
            let name_resolved = resolved_name.is_some();
            let display = resolved_name
                .or(awdl_clean)
                .unwrap_or_else(|| {
                    format!(
                        "{} · {}",
                        device_class_label(devclass),
                        short_tag(&r.mac, &r.instance)
                    )
                });
            let model = sanitize_peer_text(r.model_name.as_deref())
                .unwrap_or_else(|| device_class_label(devclass).to_owned());
            json!({
                "instance": r.instance,
                "name": display,
                "nameResolved": name_resolved,
                "model": model,
                "mac": r.mac,
                "rssi": awdl.map(|p| p.rssi),
                "deviceClass": devclass,
                "ready": true
            })
        })
        .collect();
    out.sort_by(|a, b| a["name"].as_str().cmp(&b["name"].as_str()));
    out
}

enum ProbeResult {
    Alive {
        inst: String,
        cname: Option<String>,
        mname: Option<String>,
    },
    Offline {
        inst: String,
    },
}

fn spawn_discover_probe(
    inst: String,
    addr: SocketAddrV6,
    dev: String,
    sid: String,
    evict_on_none: bool,
    ptx: mpsc::UnboundedSender<ProbeResult>,
) {
    tokio::spawn(async move {
        let mut cfg = sender::Config::new(dev, sid);
        cfg.model_name = "Android".into();
        match Sender::new(cfg) {
            Ok(s) => match s.discover(addr).await {
                Ok(Some(info)) => {
                    tracing::info!(instance = %inst, name = %info.computer_name, model = ?info.model_name, "Discover resolved peer");
                    let _ = ptx.send(ProbeResult::Alive {
                        inst,
                        cname: Some(info.computer_name),
                        mname: info.model_name,
                    });
                }
                Ok(None) => {
                    tracing::debug!(instance = %inst, evict_on_none, "Discover returned no computer_name (Contacts Only or Off)");
                    if evict_on_none {
                        let _ = ptx.send(ProbeResult::Offline { inst });
                    }
                }
                Err(e) => {
                    tracing::debug!(instance = %inst, err = %e, "Discover probe failed; marking peer offline");
                    let _ = ptx.send(ProbeResult::Offline { inst });
                }
            },
            Err(e) => {
                tracing::debug!(instance = %inst, err = %e, "Sender::new failed during probe");
            }
        }
    });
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
    for sub in ["commands", "received", "outbox"] {
        let _ = hand_over_to_app(&app_dir.join(sub), app_uid, app_dir);
    }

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
    let mut known_names: HashMap<String, (Option<String>, Option<String>)> = HashMap::new();
    let mut last_probe_at: HashMap<String, Instant> = HashMap::new();
    let mut pending_asks: HashMap<u64, Request> = HashMap::new();
    let mut active_recv_meta: (String, String) = ("Apple 设备".into(), "文件".into());
    let mut transfer_seq: u64 = 0;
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
        "message": "隔空投送已就绪 · 可被 iPhone / Mac 发现"
    });
    write_status(app_dir, &state)?;

    let (bg_tx, mut bg_rx) = mpsc::unbounded_channel::<Value>();
    let (probe_tx, mut probe_rx) = mpsc::unbounded_channel::<ProbeResult>();
    let mut prev_awdl_macs: std::collections::HashSet<String> = std::collections::HashSet::new();
    let mut tick = tokio::time::interval(Duration::from_millis(250));

    loop {
        tokio::select! {
            _ = awdl_peers.changed() => {
                let raw: Vec<PeerInfo> = awdl_peers.borrow_and_update().clone();
                let cur_macs: std::collections::HashSet<String> = raw.iter().map(|p| p.mac.to_string()).collect();
                if cur_macs.iter().any(|m| !prev_awdl_macs.contains(m)) {
                    browse.refresh();
                }
                prev_awdl_macs = cur_macs;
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
                    tracing::info!(instance = %found.instance, addr = %found.addr, flags = found.flags, "mDNS AirDrop peer found");
                    let addr = SocketAddrV6::new(found.addr, found.port, 0, scope);
                    let mac = MacAddr::from_link_local(found.addr)
                        .map(|m| m.to_string())
                        .unwrap_or_default();
                    let mac_key = mac.to_ascii_lowercase();
                    let prev_cname = receivers
                        .get(&found.instance)
                        .and_then(|p| p.computer_name.clone())
                        .or_else(|| known_names.get(&mac_key).and_then(|k| k.0.clone()));
                    let prev_mname = receivers
                        .get(&found.instance)
                        .and_then(|p| p.model_name.clone())
                        .or_else(|| known_names.get(&mac_key).and_then(|k| k.1.clone()));
                    let need_probe = prev_cname.is_none() || !receivers.contains_key(&found.instance);
                    receivers.insert(
                        found.instance.clone(),
                        DiscoveredPeer {
                            instance: found.instance.clone(),
                            addr,
                            flags: found.flags,
                            computer_name: prev_cname,
                            model_name: prev_mname,
                            mac,
                        },
                    );
                    if need_probe {
                        last_probe_at.insert(found.instance.clone(), Instant::now());
                        spawn_discover_probe(
                            found.instance.clone(),
                            addr,
                            device_name.to_owned(),
                            id.clone(),
                            false,
                            probe_tx.clone(),
                        );
                    }
                    let raw = awdl_peers.borrow().clone();
                    state["peers"] = json!(build_peer_list(&receivers, &raw));
                }
                BrowseEvent::Lost(instance) => {
                    receivers.remove(&instance);
                    last_probe_at.remove(&instance);
                    let raw = awdl_peers.borrow().clone();
                    state["peers"] = json!(build_peer_list(&receivers, &raw));
                }
            },
            Some(res) = probe_rx.recv() => match res {
                ProbeResult::Alive { inst, cname, mname } => {
                    if let Some(entry) = receivers.get_mut(&inst) {
                        let clean_c = sanitize_peer_text(cname.as_deref());
                        let clean_m = sanitize_peer_text(mname.as_deref());
                        if clean_c.is_some() {
                            entry.computer_name = clean_c.clone();
                        }
                        if clean_m.is_some() {
                            entry.model_name = clean_m.clone();
                        }
                        if clean_c.is_some() || clean_m.is_some() {
                            let k = known_names.entry(entry.mac.to_ascii_lowercase()).or_insert((None, None));
                            if clean_c.is_some() { k.0 = clean_c; }
                            if clean_m.is_some() { k.1 = clean_m; }
                        }
                        let raw = awdl_peers.borrow().clone();
                        state["peers"] = json!(build_peer_list(&receivers, &raw));
                    }
                }
                ProbeResult::Offline { inst } => {
                    if receivers.remove(&inst).is_some() {
                        last_probe_at.remove(&inst);
                        browse.forget(inst);
                        let raw = awdl_peers.borrow().clone();
                        state["peers"] = json!(build_peer_list(&receivers, &raw));
                    }
                }
            },
            Some(event) = rx_events.recv() => match event {
                ReceiverEvent::Discovered { peer, request } => {
                    state["message"] = json!("附近 Apple 设备已发现本机");
                    if let Some(pmac) = MacAddr::from_link_local(*peer.ip()).map(|m| m.to_string().to_ascii_lowercase()) {
                        let cname = sanitize_peer_text(request.sender_computer_name.as_deref());
                        let mname = sanitize_peer_text(request.sender_model_name.as_deref());
                        if cname.is_some() || mname.is_some() {
                            let k = known_names.entry(pmac.clone()).or_insert((None, None));
                            if cname.is_some() { k.0 = cname.clone(); }
                            if mname.is_some() { k.1 = mname.clone(); }
                            for entry in receivers.values_mut() {
                                if entry.mac.eq_ignore_ascii_case(&pmac) {
                                    if cname.is_some() { entry.computer_name = cname.clone(); }
                                    if mname.is_some() { entry.model_name = mname.clone(); }
                                }
                            }
                            let raw = awdl_peers.borrow().clone();
                            state["peers"] = json!(build_peer_list(&receivers, &raw));
                        }
                    }
                }
                ReceiverEvent::Request(req) => {
                    if let Some(pmac) = MacAddr::from_link_local(*req.peer.ip()).map(|m| m.to_string().to_ascii_lowercase()) {
                        let cname = sanitize_peer_text(Some(req.ask.sender_computer_name.as_str()));
                        let mname = sanitize_peer_text(Some(req.ask.sender_model_name.as_str()));
                        if cname.is_some() || mname.is_some() {
                            let k = known_names.entry(pmac.clone()).or_insert((None, None));
                            if cname.is_some() { k.0 = cname.clone(); }
                            if mname.is_some() { k.1 = mname.clone(); }
                            for entry in receivers.values_mut() {
                                if entry.mac.eq_ignore_ascii_case(&pmac) {
                                    if cname.is_some() { entry.computer_name = cname.clone(); }
                                    if mname.is_some() { entry.model_name = mname.clone(); }
                                }
                            }
                            let raw = awdl_peers.borrow().clone();
                            state["peers"] = json!(build_peer_list(&receivers, &raw));
                        }
                    }
                    let files = match &req.ask.offer {
                        Offer::Files(files) => files.iter().map(|f| f.name.clone()).collect::<Vec<_>>(),
                        Offer::Urls(urls) => urls.clone(),
                    };
                    let summary = if files.is_empty() {
                        "文件".into()
                    } else if files.len() == 1 {
                        files[0].clone()
                    } else {
                        format!("{} 等 {} 项", files[0], files.len())
                    };
                    active_recv_meta = (req.ask.sender_computer_name.clone(), summary);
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
                ReceiverEvent::Progress { id, written, wire_bytes, total, elapsed } => {
                    let secs = elapsed.as_secs_f64();
                    let mbps = if secs > 0.0 { (written as f64 / 1_000_000.0) / secs } else { 0.0 };
                    state["transfer"] = json!({
                        "id": format!("recv-{id}"),
                        "active": true,
                        "ok": Value::Null,
                        "direction": "recv",
                        "peerName": active_recv_meta.0,
                        "label": active_recv_meta.1,
                        "bytes": written,
                        "wireBytes": wire_bytes,
                        "total": total,
                        "elapsedMs": elapsed.as_millis() as u64,
                        "speedMbps": mbps
                    });
                }
                ReceiverEvent::Received { id, paths, bytes, wire_bytes, duration } => {
                    for p in &paths {
                        let _ = hand_over_to_app(p, app_uid, app_dir);
                    }
                    let secs = duration.as_secs_f64();
                    let mbps = if secs > 0.0 { (bytes as f64 / 1_000_000.0) / secs } else { 0.0 };
                    state["receivedFiles"] = json!(paths.iter().map(|p| p.to_string_lossy()).collect::<Vec<_>>());
                    state["message"] = json!(format!("已接收 {} 项 ({:.2} MB/s)", paths.len(), mbps));
                    state["transfer"] = json!({
                        "id": format!("recv-{id}"),
                        "active": false,
                        "ok": true,
                        "direction": "recv",
                        "peerName": active_recv_meta.0,
                        "label": active_recv_meta.1,
                        "files": paths.len(),
                        "bytes": bytes,
                        "wireBytes": wire_bytes,
                        "total": bytes,
                        "elapsedMs": duration.as_millis() as u64,
                        "speedMbps": mbps
                    });
                }
                ReceiverEvent::Urls { id, urls } => {
                    state["receivedUrls"] = json!(urls);
                    state["message"] = json!(format!("已接收 {} 条链接", urls.len()));
                    state["transfer"] = json!({
                        "id": format!("recv-url-{id}"),
                        "active": false,
                        "ok": true,
                        "direction": "recv",
                        "peerName": active_recv_meta.0,
                        "label": urls.first().cloned().unwrap_or_else(|| "链接".into()),
                        "files": urls.len(),
                        "bytes": 0,
                        "total": 0,
                        "elapsedMs": 0,
                        "speedMbps": 0.0
                    });
                }
                ReceiverEvent::Failed { id, reason } => {
                    state["message"] = json!(format!("接收失败：{reason}"));
                    state["transfer"] = json!({
                        "id": format!("recv-{id}"),
                        "active": false,
                        "ok": false,
                        "direction": "recv",
                        "peerName": active_recv_meta.0,
                        "label": active_recv_meta.1,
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
                let now = Instant::now();
                for (inst, peer) in &receivers {
                    let interval = if peer.computer_name.is_none() {
                        Duration::from_secs(3)
                    } else {
                        Duration::from_secs(8)
                    };
                    if last_probe_at
                        .get(inst)
                        .is_none_or(|t| now.duration_since(*t) >= interval)
                    {
                        last_probe_at.insert(inst.clone(), now);
                        spawn_discover_probe(
                            inst.clone(),
                            peer.addr,
                            device_name.to_owned(),
                            id.clone(),
                            peer.computer_name.is_some(),
                            probe_tx.clone(),
                        );
                    }
                }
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
                                let rid = cmd["id"].as_u64();
                                tracing::info!(?rid, pending_count = pending_asks.len(), "command accept");
                                if let Some(req) = rid.and_then(|id| pending_asks.remove(&id)) {
                                    req.accept();
                                    state["pendingRequest"] = Value::Null;
                                    state["message"] = json!("正在接收文件...");
                                }
                            }
                            "decline" => {
                                let rid = cmd["id"].as_u64();
                                tracing::info!(?rid, "command decline");
                                if let Some(req) = rid.and_then(|id| pending_asks.remove(&id)) {
                                    req.decline();
                                    state["pendingRequest"] = Value::Null;
                                    state["message"] = json!("已拒绝接收");
                                }
                            }
                            "send" if state["sendBusy"] != true => {
                                let target = cmd["target"].as_str().unwrap_or("");
                                let Some(peer) = receivers.get(target).cloned() else {
                                    state["message"] = json!("目标设备已离线");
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
                                    state["message"] = json!("未选择有效文件");
                                    continue;
                                }
                                let total_bytes: u64 = files
                                    .iter()
                                    .map(|p| fs::metadata(p).map(|m| m.len()).unwrap_or(0))
                                    .sum();
                                let file_count = files.len();
                                let first_name = files
                                    .first()
                                    .and_then(|p| p.file_name())
                                    .map(|n| n.to_string_lossy().into_owned())
                                    .unwrap_or_else(|| "文件".into());
                                let item_label = if file_count > 1 {
                                    format!("{first_name} 等 {file_count} 项")
                                } else {
                                    first_name
                                };
                                let peer_display = peer
                                    .computer_name
                                    .clone()
                                    .unwrap_or_else(|| format!("Apple ({})", peer.instance));
                                transfer_seq += 1;
                                let tid = format!("send-{transfer_seq}");
                                let tx = bg_tx.clone();
                                let dev = device_name.to_owned();
                                let mname = model_name.to_owned();
                                let sid = id.clone();
                                state["sendBusy"] = json!(true);
                                state["message"] = json!("正在等待 Apple 设备确认...");
                                state["transfer"] = json!({
                                    "id": tid,
                                    "active": true,
                                    "waitingAccept": true,
                                    "ok": Value::Null,
                                    "direction": "send",
                                    "peerName": peer_display,
                                    "label": item_label,
                                    "bytes": 0,
                                    "total": total_bytes,
                                    "elapsedMs": 0,
                                    "speedMbps": 0.0
                                });
                                tokio::spawn(async move {
                                    let (ptx, mut prx) = mpsc::unbounded_channel();
                                    let mon_tx = tx.clone();
                                    let tid_m = tid.clone();
                                    let p_m = peer_display.clone();
                                    let l_m = item_label.clone();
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
                                                        "message": "对方已接受，正在高速传输...",
                                                        "transfer": {
                                                            "id": tid_m, "active": true, "ok": Value::Null, "direction": "send",
                                                            "peerName": p_m, "label": l_m,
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
                                                                "id": tid_m, "active": true, "ok": Value::Null, "direction": "send",
                                                                "peerName": p_m, "label": l_m,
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
                                                "id": tid, "active": false, "ok": true, "direction": "send",
                                                "peerName": peer_display, "label": item_label,
                                                "files": file_count, "bytes": total_bytes, "total": total_bytes,
                                                "elapsedMs": (secs * 1000.0) as u64, "speedMbps": mbps
                                            }
                                        }),
                                        Ok(sender::Outcome::Declined) => json!({
                                            "sendBusy": false,
                                            "message": "Declined or timed out",
                                            "transfer": {
                                                "id": tid, "active": false, "ok": false, "direction": "send",
                                                "peerName": peer_display, "label": item_label, "error": "对方已拒绝或超时"
                                            }
                                        }),
                                        Ok(sender::Outcome::Failed(e)) => json!({
                                            "sendBusy": false,
                                            "message": format!("Send failed: {e}"),
                                            "transfer": {
                                                "id": tid, "active": false, "ok": false, "direction": "send",
                                                "peerName": peer_display, "label": item_label, "error": e
                                            }
                                        }),
                                        Err(e) => json!({
                                            "sendBusy": false,
                                            "message": format!("Send error: {e}"),
                                            "transfer": {
                                                "id": tid, "active": false, "ok": false, "direction": "send",
                                                "peerName": peer_display, "label": item_label, "error": e.to_string()
                                            }
                                        }),
                                    };
                                    let _ = tx.send(patch);
                                });
                            }
                            "send_url" if state["sendBusy"] != true => {
                                let target = cmd["target"].as_str().unwrap_or("");
                                let url = cmd["url"].as_str().unwrap_or("").trim().to_owned();
                                let Some(peer) = receivers.get(target).cloned() else {
                                    state["message"] = json!("目标设备已离线");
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
                                state["message"] = json!("正在等待 Apple 设备确认...");
                                state["transfer"] = json!({
                                    "id": format!("send-url-{}", std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0)),
                                    "active": true,
                                    "waitingAccept": true,
                                    "ok": Value::Null,
                                    "direction": "send",
                                    "peerName": peer.computer_name.as_deref().unwrap_or("Apple 设备"),
                                    "label": "链接",
                                    "bytes": 0,
                                    "total": 1,
                                    "elapsedMs": 0,
                                    "speedMbps": 0.0
                                });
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
                            "refresh" => {
                                browse.refresh();
                                let now = Instant::now();
                                for (inst, peer) in &receivers {
                                    last_probe_at.insert(inst.clone(), now);
                                    spawn_discover_probe(
                                        inst.clone(),
                                        peer.addr,
                                        device_name.to_owned(),
                                        id.clone(),
                                        true,
                                        probe_tx.clone(),
                                    );
                                }
                                let raw = awdl_peers.borrow().clone();
                                state["peers"] = json!(build_peer_list(&receivers, &raw));
                                state["message"] = json!("正在刷新附近 Apple 设备...");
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

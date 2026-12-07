//! Asynchronous sysfs peer synchronizer for Qualcomm `pt_remote_multi=1` drivers.

use std::collections::BTreeMap;
use std::fs::{self, OpenOptions};
use std::io::{self, Write};
use std::path::PathBuf;
use std::sync::{Arc, Condvar, Mutex};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use owly_awdl::{MacAddr, PeerCaps};

const SYSFS_MULTI_FLAG: &str = "/sys/module/qca_cld3_kiwi_v2/parameters/pt_remote_multi";
const SYSFS_PEER_CTL: &str = "/sys/module/qca_cld3_kiwi_v2/parameters/pt_remote_peer_ctl";
const RETRY_DELAYS_MS: [u64; 4] = [30, 80, 200, 500];

#[derive(Debug, Clone)]
struct Entry {
    desired: bool,
    applied: bool,
    desired_caps: Option<PeerCaps>,
    applied_caps: Option<PeerCaps>,
    generation: u64,
    retries: usize,
    next_retry: Option<Instant>,
    exhausted: bool,
}

impl Entry {
    fn pending(&self) -> bool {
        if self.exhausted {
            return false;
        }
        self.desired != self.applied || (self.desired && self.desired_caps != self.applied_caps)
    }
}

struct State {
    peers: BTreeMap<MacAddr, Entry>,
    shutdown: bool,
}

pub struct PeerCtl {
    inner: Option<Arc<(Mutex<State>, Condvar)>>,
    worker: Option<JoinHandle<()>>,
}

impl PeerCtl {
    pub fn from_sysfs() -> Self {
        let enabled = fs::read_to_string(SYSFS_MULTI_FLAG)
            .map(|s| matches!(s.trim(), "Y" | "y" | "1" | "true"))
            .unwrap_or(false);
        if !enabled {
            return Self {
                inner: None,
                worker: None,
            };
        }
        let inner = Arc::new((
            Mutex::new(State {
                peers: BTreeMap::new(),
                shutdown: false,
            }),
            Condvar::new(),
        ));
        let worker_inner = Arc::clone(&inner);
        let worker = thread::Builder::new()
            .name("airbridge-peer-ctl".into())
            .spawn(move || sync_loop(worker_inner, PathBuf::from(SYSFS_PEER_CTL)))
            .expect("spawn peer_ctl thread");
        Self {
            inner: Some(inner),
            worker: Some(worker),
        }
    }

    pub fn is_enabled(&self) -> bool {
        self.inner.is_some()
    }

    pub fn peer_up(&self, mac: MacAddr, caps: Option<PeerCaps>) {
        let Some(inner) = &self.inner else { return };
        let (lock, cv) = &**inner;
        let mut st = lock.lock().unwrap();
        let e = st.peers.entry(mac).or_insert(Entry {
            desired: false,
            applied: false,
            desired_caps: None,
            applied_caps: None,
            generation: 0,
            retries: 0,
            next_retry: None,
            exhausted: false,
        });
        if !e.desired || e.desired_caps != caps {
            e.desired = true;
            e.desired_caps = caps;
            e.generation = e.generation.wrapping_add(1);
            e.retries = 0;
            e.next_retry = None;
            e.exhausted = false;
            cv.notify_all();
        }
    }

    pub fn peer_caps(&self, mac: MacAddr, caps: PeerCaps) {
        self.peer_up(mac, Some(caps));
    }

    pub fn peer_down(&self, mac: MacAddr) {
        let Some(inner) = &self.inner else { return };
        let (lock, cv) = &**inner;
        let mut st = lock.lock().unwrap();
        let Some(e) = st.peers.get_mut(&mac) else { return };
        if !e.applied && !e.desired {
            st.peers.remove(&mac);
            return;
        }
        if e.desired {
            e.desired = false;
            e.generation = e.generation.wrapping_add(1);
            e.retries = 0;
            e.next_retry = None;
            e.exhausted = false;
            cv.notify_all();
        }
    }
}

impl Drop for PeerCtl {
    fn drop(&mut self) {
        if let Some(inner) = self.inner.take() {
            let (lock, cv) = &*inner;
            let mut st = lock.lock().unwrap();
            st.shutdown = true;
            cv.notify_all();
        }
        if let Some(worker) = self.worker.take() {
            let _ = worker.join();
        }
    }
}

fn format_cmd(mac: MacAddr, want_add: bool, caps: Option<PeerCaps>) -> String {
    if !want_add {
        return format!("del {mac}\n");
    }
    match caps {
        Some(c) => format!(
            "add {mac} ht={} vht={} nss={} bw={} mcs={} sgi={} ldpc={} ht_bw40={} ht_sgi20={} ht_sgi40={} ht_ldpc={} vht_sgi80={} vht_ldpc={} max_mpdu={} ampdu_exp={} mpdu_density={} ht_mcs={}\n",
            u8::from(c.ht),
            u8::from(c.vht),
            c.nss,
            c.bw,
            c.max_mcs,
            u8::from(c.sgi),
            u8::from(c.ldpc),
            u8::from(c.ht_bw40),
            u8::from(c.ht_sgi20),
            u8::from(c.ht_sgi40),
            u8::from(c.ht_ldpc),
            u8::from(c.vht_sgi80),
            u8::from(c.vht_ldpc),
            c.max_mpdu,
            c.ampdu_exp,
            c.mpdu_density,
            c.ht_mcs_mask,
        ),
        None => format!("add {mac}\n"),
    }
}

fn write_sysfs(path: &PathBuf, cmd: &str) -> io::Result<()> {
    let mut f = OpenOptions::new().write(true).open(path)?;
    f.write_all(cmd.as_bytes())?;
    f.flush()
}

fn sync_loop(inner: Arc<(Mutex<State>, Condvar)>, sysfs_path: PathBuf) {
    let (lock, cv) = &*inner;
    loop {
        let task = {
            let mut st = lock.lock().unwrap();
            loop {
                if st.shutdown {
                    return;
                }
                let now = Instant::now();
                let next = st
                    .peers
                    .iter()
                    .filter(|(_, e)| e.pending() && e.next_retry.is_none_or(|t| t <= now))
                    .min_by_key(|(mac, e)| (e.generation, **mac))
                    .map(|(&mac, e)| (mac, e.desired, e.desired_caps, e.generation));
                if let Some(t) = next {
                    break t;
                }
                let soonest = st
                    .peers
                    .values()
                    .filter(|e| e.pending())
                    .filter_map(|e| e.next_retry)
                    .min();
                match soonest {
                    Some(deadline) => {
                        let wait = deadline.saturating_duration_since(now);
                        let (guard, _) = cv.wait_timeout(st, wait).unwrap();
                        st = guard;
                    }
                    None => {
                        st = cv.wait(st).unwrap();
                    }
                }
            }
        };

        let (mac, want_add, caps, generation) = task;
        let cmd = format_cmd(mac, want_add, caps);
        let res = write_sysfs(&sysfs_path, &cmd);

        let mut st = lock.lock().unwrap();
        let Some(e) = st.peers.get_mut(&mac) else {
            continue;
        };
        if e.generation != generation {
            continue;
        }
        match res {
            Ok(()) => {
                e.applied = want_add;
                e.applied_caps = if want_add { caps } else { None };
                e.retries = 0;
                e.next_retry = None;
                if !e.desired && !e.applied {
                    st.peers.remove(&mac);
                }
            }
            Err(err) => {
                tracing::warn!(%mac, %err, "pt_remote_peer_ctl write failed");
                if e.retries < RETRY_DELAYS_MS.len() {
                    let delay = Duration::from_millis(RETRY_DELAYS_MS[e.retries]);
                    e.retries += 1;
                    e.next_retry = Some(Instant::now() + delay);
                } else {
                    e.exhausted = true;
                }
            }
        }
    }
}

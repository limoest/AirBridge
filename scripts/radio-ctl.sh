#!/system/bin/sh
# AirBridge unified root radio controller (no HyperOS/MIShare dependency).
set -eu

BASE="/data/local/tmp/airbridge"
STATE="$BASE/state"
RADIO="$BASE/radio"
W="/sys/module/qca_cld3_kiwi_v2"
AMSS="/vendor/firmware_mnt/image/kiwi/amss20.bin"
STOCK="/vendor_dlkm/lib/modules/qca_cld3_kiwi_v2.ko"
PCI="/sys/bus/pci/devices/0000:01:00.0/power/control"
TABLE=10075
IFACE="airbridge0"

find_busybox() {
  for cand in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
    if [ -x "$cand" ]; then
      printf '%s\n' "$cand"
      return 0
    fi
  done
  return 1
}

BB="$(find_busybox || true)"

ensure_root_mnt_ns() {
  [ "$(id -u)" = 0 ] || { echo "ROOT_REQUIRED" >&2; exit 1; }
  [ -n "$BB" ] || { echo "BUSYBOX_MISSING" >&2; exit 1; }
  if [ "$(readlink /proc/self/ns/mnt)" != "$(readlink /proc/1/ns/mnt)" ]; then
    exec "$BB" nsenter -t 1 -m /system/bin/sh "$0" "$@"
  fi
}

bounded() { "$BB" timeout -s TERM -k 2 25 "$@"; }

set_state() {
  mkdir -p "$STATE"
  printf '%s\n' "$1" > "$STATE/status"
  echo "AIRBRIDGE_RADIO_STATE=$1"
}

cmd_probe() {
  dev="$(getprop ro.product.device 2>/dev/null || echo unknown)"
  model="$(getprop ro.product.marketname 2>/dev/null || true)"
  [ -n "$model" ] || model="$(getprop ro.product.model 2>/dev/null || echo Android)"
  sdk="$(getprop ro.build.version.sdk 2>/dev/null || echo 0)"
  kernel="$(uname -r 2>/dev/null || echo unknown)"
  chip="unknown"
  if [ -e /sys/module/qca_cld3_kiwi_v2 ] || [ -f "$STOCK" ]; then
    chip="qca_cld3_kiwi_v2"
  else
    for m in /vendor_dlkm/lib/modules/qca_cld3_*.ko; do
      if [ -e "$m" ]; then
        chip="$(basename "$m" .ko)"
        break
      fi
    done
  fi
  fw_ok=false
  [ -r "$AMSS" ] && fw_ok=true
  ko_ok=false
  [ -r "$STOCK" ] && ko_ok=true
  root_prov="none"
  if [ -x /data/adb/ksu/bin/busybox ]; then
    root_prov="KernelSU"
  elif [ -x /data/adb/ap/bin/busybox ]; then
    root_prov="APatch"
  elif [ -x /data/adb/magisk/busybox ]; then
    root_prov="Magisk"
  fi
  cur_state="STOPPED"
  [ -r "$STATE/status" ] && cur_state="$(cat "$STATE/status" 2>/dev/null || echo STOPPED)"
  printf '{"device":"%s","model":"%s","sdk":%s,"kernel":"%s","chipsetModule":"%s","firmwareExists":%s,"stockKoExists":%s,"rootProvider":"%s","radioState":"%s"}\n' \
    "$dev" "$model" "$sdk" "$kernel" "$chip" "$fw_ok" "$ko_ok" "$root_prov" "$cur_state"
}

clean_routes() {
  for prio in 10990 10991 10992; do
    while ip -6 rule del priority "$prio" 2>/dev/null; do :; done
  done
  ip -6 route flush table "$TABLE" 2>/dev/null || true
}

setup_routes() {
  addr="$(ip -6 -o addr show dev "$IFACE" scope link 2>/dev/null | grep -vE 'tentative|dadfailed' | awk '$3=="inet6"{sub(/\/.*/, "", $4); print $4; exit}')"
  case "$addr" in fe80:*) ;; *) return 1 ;; esac
  ip -6 -b - <<EOF
route replace fe80::/64 dev $IFACE table $TABLE
route replace ff00::/8 dev $IFACE table $TABLE
EOF
  while ip -6 rule del priority 10990 2>/dev/null; do :; done
  while ip -6 rule del priority 10991 2>/dev/null; do :; done
  while ip -6 rule del priority 10992 2>/dev/null; do :; done
  ip -6 rule add priority 10990 to fe80::/64 oif "$IFACE" uidrange 0-0 lookup "$TABLE"
  ip -6 rule add priority 10991 to ff00::/8 oif "$IFACE" uidrange 0-0 lookup "$TABLE"
  ip -6 rule add priority 10992 from "$addr/128" lookup "$TABLE"
}

stop_daemon() {
  pid="$(cat "$STATE/daemon.pid" 2>/dev/null || true)"
  case "$pid" in
    ''|*[!0-9]*) ;;
    *)
      if kill -0 "$pid" 2>/dev/null; then
        kill -TERM "$pid" 2>/dev/null || true
        for _ in $(seq 1 20); do
          if ! kill -0 "$pid" 2>/dev/null; then break; fi
          sleep 0.2
        done
        if kill -0 "$pid" 2>/dev/null; then
          kill -KILL "$pid" 2>/dev/null || true
          sleep 0.3
        fi
      fi
      ;;
  esac
  rm -f "$STATE/daemon.pid"
  for _ in $(seq 1 15); do
    if [ ! -e "/sys/class/net/$IFACE" ]; then break; fi
    sleep 0.2
  done
  if [ -e /sys/class/net/wonder0 ] && command -v iw >/dev/null 2>&1; then
    iw dev wonder0 del 2>/dev/null || true
  fi
  clean_routes
}

wait_wifi() {
  for i in $(seq 1 18); do
    if cmd wifi status 2>/dev/null | grep -q 'Wifi is connected to'; then
      return 0
    fi
    if [ "$i" = 2 ] || [ "$i" = 6 ] || [ "$i" = 11 ]; then
      if cmd wifi status 2>/dev/null | grep -q 'Wifi is disabled'; then
        cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || svc wifi enable >/dev/null 2>&1 || true
      fi
      cmd wifi start-scan >/dev/null 2>&1 || true
    fi
    sleep 1
  done
  if cmd wifi status 2>/dev/null | grep -q 'Wifi is disabled'; then
    cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || svc wifi enable >/dev/null 2>&1 || true
    sleep 2
    cmd wifi start-scan >/dev/null 2>&1 || true
  fi
}

restore_service() {
  if [ "$(getprop "init.svc.$1" 2>/dev/null || true)" != "$2" ]; then
    case "$2" in
      running) start "$1" ;;
      stopped) stop "$1" ;;
    esac
  fi
  for _ in $(seq 1 12); do
    if [ "$(getprop "init.svc.$1" 2>/dev/null || true)" = "$2" ]; then return 0; fi
    sleep 1
  done
  return 0
}

cmd_stop() {
  ensure_root_mnt_ns "$@"
  skip_wifi=0
  for arg in "$@"; do
    if [ "$arg" = "--no-wifi" ]; then skip_wifi=1; fi
  done
  mkdir -p "$STATE" "$RADIO"
  if [ -e "$STATE/saved.env" ]; then
    . "$STATE/saved.env"
  fi
  set_state RESTORING
  stop_daemon
  if [ -e /sys/module/wonder ]; then
    bounded rmmod wonder || true
  fi
  if [ -e /sys/module/houji_wonder_bridge ]; then
    for _ in $(seq 1 15); do
      bounded sh -c 'echo 1 > /sys/module/houji_wonder_bridge/parameters/pt_release' 2>/dev/null || true
      if grep -qx 'armed=0 releasing=0 released=1 result=0' /sys/module/houji_wonder_bridge/parameters/pt_release 2>/dev/null; then
        break
      fi
      sleep 0.2
    done
    if [ -e "$W" ]; then
      bounded rmmod qca_cld3_kiwi_v2 || true
    fi
    bounded rmmod houji_wonder_bridge || true
  fi
  if grep -q " $AMSS " /proc/1/mountinfo 2>/dev/null; then
    umount "$AMSS" || true
  fi
  if [ ! -e "$W" ] && [ -f "$STOCK" ]; then
    bounded insmod "$STOCK" || true
  fi
  [ -n "${saved_pci:-}" ] && [ -w "$PCI" ] && echo "$saved_pci" > "$PCI" 2>/dev/null || true
  restore_service vendor.cnd "${saved_cnd:-running}"
  restore_service vendor.wifi_hal_legacy "${saved_hal:-running}"
  for _ in $(seq 1 16); do
    if [ -e /sys/class/net/wlan0 ]; then break; fi
    sleep 0.5
  done
  if [ "${saved_scan:-1}" = 1 ]; then
    cmd wifi set-scan-always-available enabled >/dev/null 2>&1 || true
  else
    cmd wifi set-scan-always-available disabled >/dev/null 2>&1 || true
  fi
  if [ "$skip_wifi" = 0 ]; then
    cmd wifi set-wifi-enabled enabled >/dev/null 2>&1 || svc wifi enable >/dev/null 2>&1 || true
    sleep 0.5
    svc wifi enable >/dev/null 2>&1 || true
    wait_wifi
  fi
  mv "$STATE/saved.env" "$STATE/last-restored.env" 2>/dev/null || rm -f "$STATE/saved.env"
  set_state STOCK_RESTORED
}

cmd_start() {
  ensure_root_mnt_ns "$@"
  DRIVER_DIR="${2:?missing driver_dir}"
  DAEMON_BIN="${3:?missing daemon_bin}"
  APP_DIR="${4:?missing app_dir}"
  APP_UID="${5:?missing app_uid}"
  DEV_NAME="${6:-AirBridge}"
  MODEL_NAME="${7:-Android}"

  mkdir -p "$STATE" "$RADIO" "$APP_DIR"
  exec 9>"$BASE/control.lock"
  "$BB" flock -n 9 9>&9 || { echo "BUSY_LOCKED" >&2; exit 1; }

  # If already running, recover cleanly first
  if [ -e "$STATE/saved.env" ] || [ -e /sys/module/wonder ] || [ -e /sys/module/houji_wonder_bridge ]; then
    cmd_stop --no-wifi
  fi

  [ -x "$DAEMON_BIN" ] || { echo "DAEMON_NOT_EXECUTABLE path=$DAEMON_BIN" >&2; exit 1; }
  (cd "$DRIVER_DIR" && sha256sum -c SHA256SUMS >/dev/null)
  /system/bin/sh "$DRIVER_DIR/check-ko-crc.sh" "$DRIVER_DIR" "$STOCK" "6.1.*-android14-11-*"

  if [ ! -r "$W/notes/.note.gnu.build-id" ] && [ -f "$STOCK" ]; then
    bounded insmod "$STOCK" || true
  fi
  [ -r "$W/notes/.note.gnu.build-id" ] || { echo "STOCK_WLAN_NOT_LOADED" >&2; exit 1; }

  wifi="$(settings get global wifi_on 2>/dev/null || echo 1)"
  scan="$(settings get global wifi_scan_always_enabled 2>/dev/null || echo 1)"
  cnd="$(getprop init.svc.vendor.cnd 2>/dev/null || echo running)"
  hal="$(getprop init.svc.vendor.wifi_hal_legacy 2>/dev/null || echo running)"
  pci="$(cat "$PCI" 2>/dev/null || echo auto)"
  country="$(cmd wifi get-country-code 2>/dev/null | sed -n 's/^Wifi Country Code = \([A-Z][A-Z]\)$/\1/p' || true)"
  [ -n "$country" ] || country="CN"

  umask 077
  printf 'saved_wifi=%s\nsaved_scan=%s\nsaved_cnd=%s\nsaved_hal=%s\nsaved_pci=%s\nsaved_boot=%s\n' \
    "$wifi" "$scan" "$cnd" "$hal" "$pci" "$(cat /proc/sys/kernel/random/boot_id)" > "$STATE/saved.env"

  trap 'rc=$?; trap - EXIT; if [ "$rc" != 0 ]; then echo "START_FAILED=$rc" >&2; cmd_stop || true; fi; exit "$rc"' EXIT
  set_state ENTERING

  cp "$DRIVER_DIR/ezif.bin" "$RADIO/amss20.bin"
  chown system:system "$RADIO/amss20.bin"
  chmod 440 "$RADIO/amss20.bin"
  chcon u:object_r:firmware_file:s0 "$RADIO/amss20.bin"

  cmd wifi set-scan-always-available disabled >/dev/null 2>&1 || true
  cmd wifi set-wifi-enabled disabled >/dev/null 2>&1 || true
  for _ in $(seq 1 100); do
    if cmd wifi status 2>/dev/null | grep -q 'Wifi is disabled'; then break; fi
    sleep 0.03
  done
  stop vendor.cnd >/dev/null 2>&1 || true
  stop vendor.wifi_hal_legacy >/dev/null 2>&1 || true
  for i in $(seq 1 300); do
    if [ "$(getprop init.svc.vendor.cnd)" = "stopped" ] && \
       [ "$(getprop init.svc.vendor.wifi_hal_legacy)" = "stopped" ] && \
       [ "$(cat "$W/refcnt" 2>/dev/null || echo 1)" = "0" ]; then
      break
    fi
    if [ $((i % 40)) = 0 ]; then stop vendor.wifi_hal_legacy >/dev/null 2>&1 || true; fi
    sleep 0.02
  done
  bounded rmmod qca_cld3_kiwi_v2

  mount --bind "$RADIO/amss20.bin" "$AMSS"
  "$BB" mount -i -o remount,bind,ro,nosuid,relatime "$RADIO/amss20.bin" "$AMSS"
  insmod "$DRIVER_DIR/houji_wonder_bridge.ko"
  [ -w "$PCI" ] && echo on > "$PCI" 2>/dev/null || true

  bounded insmod "$DRIVER_DIR/qca_cld3_kiwi_v2-three-findings.ko" \
    pt_exclusive=1 \
    pt_sta_coexist=0 \
    pt_zero_serial=1 \
    pt_rx_metadata=1 \
    pt_vht80=1 \
    pt_vht80_2ss=1 \
    pt_rx_capacity_4224=1 \
    pt_rx_phy_peer=02:00:00:00:00:01 \
    pt_remote_multi=1 \
    pt_remote_assoc=0 \
    pt_remote_ast_override=1 \
    pt_remote_hash_override=1 \
    pt_remote_reo=2 \
    pt_remote_rx_window=256 \
    pt_tx_ampdu=1 \
    pt_dynamic_rate=1 \
    pt_tx_backpressure=1 \
    pt_fw_addba=0 \
    pt_rx_msdu_buf=1 \
    pt_rx_ezif_marked=1 \
    pt_coex_5g_override=0

  [ -w "$PCI" ] && echo on > "$PCI" 2>/dev/null || true
  activated=0
  for _ in $(seq 1 200); do
    if grep -q '^ready=1 ' "$W/parameters/pt_fw_caps" 2>/dev/null && \
       sh -c 'echo 1 > /sys/module/qca_cld3_kiwi_v2/parameters/pt_activate' 2>/dev/null && \
       grep -q 'published=1' "$W/parameters/pt_activate" 2>/dev/null; then
      activated=1
      break
    fi
    sleep 0.02
  done
  [ "$activated" = 1 ] || { echo "PT_ACTIVATE_FAILED" >&2; exit 1; }

  insmod "$DRIVER_DIR/wonder.ko" synthetic_provider=1
  phy="$(cat /sys/class/ieee80211/wonder/index 2>/dev/null || true)"
  if [ -z "$phy" ] && command -v iw >/dev/null 2>&1; then
    phy="$(iw phy | awk '$0 == "Wiphy wonder" { found=1; next } found && $1 == "wiphy" && $2 == "index:" { print $3; exit }')"
  fi
  case "$phy" in ''|*[!0-9]*) echo "WONDER_PHY_NOT_FOUND" >&2; exit 1 ;; esac

  bounded "$DRIVER_DIR/wonder-init" create "$phy"
  bounded "$DRIVER_DIR/wonder-init" cache "$phy" "$(cat /sys/class/net/wonder0/ifindex)" vht80-2ss-mcs9-sgi "$country" 149
  ip link set dev wonder0 mtu 8192
  bounded ip link set dev wonder0 up
  if command -v iw >/dev/null 2>&1; then
    if ! iw dev wonder0 info | grep -q 'channel 149 (5745 MHz)'; then
      bounded iw dev wonder0 set channel 149 HT20
    fi
  fi
  cat "$W/parameters/pt_activate" >&2 || true

  rm -f "$STATE/daemon.log"
  prev_dad="$(cat /proc/sys/net/ipv6/conf/default/accept_dad 2>/dev/null || true)"
  prev_tx="$(cat /proc/sys/net/ipv6/conf/default/dad_transmits 2>/dev/null || true)"
  echo 0 > /proc/sys/net/ipv6/conf/default/accept_dad 2>/dev/null || true
  echo 0 > /proc/sys/net/ipv6/conf/default/dad_transmits 2>/dev/null || true

  (
    for fd in 3 4 5 6 7 8 9; do eval "exec $fd>&-" 2>/dev/null || true; done
    exec "$BB" setsid env \
      AIRBRIDGE_APP_DIR="$APP_DIR" \
      AIRBRIDGE_APP_UID="$APP_UID" \
      AIRBRIDGE_DEVICE_NAME="$DEV_NAME" \
      AIRBRIDGE_MODEL_NAME="$MODEL_NAME" \
      "$DAEMON_BIN" </dev/null >"$STATE/daemon.log" 2>&1
  ) &
  echo $! > "$STATE/daemon.pid"

  ready=0
  for _ in $(seq 1 400); do
    if grep -q "^AIRBRIDGE_READY iface=$IFACE " "$STATE/daemon.log" 2>/dev/null && \
       ip -6 -o addr show dev "$IFACE" scope link 2>/dev/null | grep -vE 'tentative|dadfailed' | grep -q 'fe80:'; then
      ready=1
      break
    fi
    pid="$(cat "$STATE/daemon.pid" 2>/dev/null || true)"
    [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null || break
    sleep 0.02
  done

  [ -n "$prev_dad" ] && echo "$prev_dad" > /proc/sys/net/ipv6/conf/default/accept_dad 2>/dev/null || true
  [ -n "$prev_tx" ] && echo "$prev_tx" > /proc/sys/net/ipv6/conf/default/dad_transmits 2>/dev/null || true

  [ "$ready" = 1 ] || { echo "DAEMON_START_TIMEOUT" >&2; cat "$STATE/daemon.log" >&2 || true; exit 1; }
  setup_routes
  set_state AIRBRIDGE_READY
  trap - EXIT
}

case "${1:-probe}" in
  probe) cmd_probe ;;
  check-crc)
    ensure_root_mnt_ns "$@"
    DRIVER_DIR="${2:?missing driver_dir}"
    (cd "$DRIVER_DIR" && sha256sum -c SHA256SUMS >/dev/null)
    /system/bin/sh "$DRIVER_DIR/check-ko-crc.sh" "$DRIVER_DIR" "$STOCK" "6.1.*-android14-11-*"
    ;;
  start) cmd_start "$@" ;;
  stop|recover) cmd_stop "$@" ;;
  status)
    [ -r "$STATE/status" ] && cat "$STATE/status" || echo STOPPED
    ;;
  export-probe)
    ensure_root_mnt_ns "$@"
    OUT_TAR="${2:-/sdcard/Download/AirBridge/airbridge-request.tar.gz}"
    OUT_DIR="$(dirname "$OUT_TAR")"
    TMP_P="$BASE/probe-stage-$$"
    rm -rf "$TMP_P"
    mkdir -p "$TMP_P" "$OUT_DIR"
    cmd_probe > "$TMP_P/probe.json"
    uname -a > "$TMP_P/uname.txt" 2>/dev/null || true
    [ -r /proc/config.gz ] && cp /proc/config.gz "$TMP_P/config.gz" 2>/dev/null || true
    lsmod > "$TMP_P/lsmod.txt" 2>/dev/null || true
    STOCK_WLAN=""
    for m in /vendor_dlkm/lib/modules/qca_cld3_*.ko /vendor_dlkm/lib/modules/*wlan*.ko; do
      if [ -r "$m" ]; then
        STOCK_WLAN="$m"
        break
      fi
    done
    if [ -n "$STOCK_WLAN" ]; then
      /system/bin/modinfo "$STOCK_WLAN" > "$TMP_P/wlan-modinfo.txt" 2>/dev/null || true
      sz="$(stat -c %s "$STOCK_WLAN" 2>/dev/null || echo 99999999)"
      if [ "$sz" -le 26214400 ]; then
        cp "$STOCK_WLAN" "$TMP_P/$(basename "$STOCK_WLAN")"
      fi
    fi
    "$BB" tar -czf "$OUT_TAR" -C "$TMP_P" .
    rm -rf "$TMP_P"
    echo "PROBE_EXPORTED=$OUT_TAR"
    ;;
  *)
    echo "usage: radio-ctl.sh probe|check-crc|start|stop|recover|status|export-probe" >&2
    exit 2
    ;;
esac

#!/system/bin/sh
# Universal GKI KMI & ELF __versions symbol CRC verifier for AirBridge driver packs.
# Usage: check-ko-crc.sh <driver_dir> <stock_ko_path> <kmi_glob>
set -eu

DRIVER_DIR="${1:-}"
STOCK_KO="${2:-/vendor_dlkm/lib/modules/qca_cld3_kiwi_v2.ko}"
KMI_GLOB="${3:-6.1.*-android14-11-*}"
STOCK_DIR="$(dirname "$STOCK_KO")"

[ -n "$DRIVER_DIR" ] || { echo "CRC_AUDIT_FAIL reason=missing_driver_dir" >&2; exit 1; }

BB=""
for cand in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox /data/adb/magisk/busybox; do
  if [ -x "$cand" ]; then
    BB="$cand"
    break
  fi
done
[ -n "$BB" ] || { echo "CRC_AUDIT_FAIL reason=missing_busybox" >&2; exit 1; }
[ -x /system/bin/readelf ] || { echo "CRC_AUDIT_FAIL reason=missing_readelf" >&2; exit 1; }
[ -x /system/bin/modinfo ] || { echo "CRC_AUDIT_FAIL reason=missing_modinfo" >&2; exit 1; }

KERNEL="$(uname -r)"
# Match KMI glob safely via case
eval "case \"\$KERNEL\" in $KMI_GLOB) ;; *) echo \"CRC_AUDIT_FAIL reason=unsupported_kmi kernel=\$KERNEL expected=$KMI_GLOB\" >&2; exit 1 ;; esac"

[ -r "$STOCK_KO" ] || { echo "CRC_AUDIT_FAIL reason=missing_stock_ko path=$STOCK_KO" >&2; exit 1; }
VERMAGIC="$(/system/bin/modinfo "$STOCK_KO" 2>/dev/null | "$BB" awk -F':[[:space:]]*' '$1=="vermagic"{print $2; exit}')"
eval "case \"\$VERMAGIC\" in $KMI_GLOB) ;; *) echo \"CRC_AUDIT_FAIL reason=unsupported_vermagic vermagic=\$VERMAGIC\" >&2; exit 1 ;; esac"

extract_versions() {
  ko="$1"
  line="$(/system/bin/readelf -SW "$ko" 2>/dev/null | "$BB" awk '{ for(i=1;i<=NF;i++) if($i=="__versions") { print $(i+3), $(i+4); exit } }')"
  [ -n "$line" ] || return 1
  set -- $line
  off=$((0x$1))
  sz=$((0x$2))
  [ "$sz" -gt 0 ] || return 1
  "$BB" tail -c "+$((off + 1))" "$ko" | "$BB" head -c "$sz" \
    | "$BB" hexdump -v -e '1/4 "%08x " 1/4 "%08x " 56/1 "%_p" "\n"' \
    | "$BB" awk '{ crc=$1; sym=$3; sub(/\..*$/, "", sym); if (sym != "") print sym, crc }'
}

TMP_DIR="/data/local/tmp/airbridge-crc-$$"
rm -rf "$TMP_DIR"
mkdir -p "$TMP_DIR"
trap 'rm -rf "$TMP_DIR"' EXIT

REF_FILE="$TMP_DIR/ref.crc"
: > "$REF_FILE"
for dep in "$STOCK_DIR"/*.ko /system_dlkm/lib/modules/*.ko; do
  if [ -r "$dep" ]; then
    extract_versions "$dep" >> "$REF_FILE" || true
  fi
done

audit_one() {
  label="$1"
  ko="$2"
  min_req="$3"
  [ -r "$ko" ] || { echo "CRC_AUDIT_FAIL reason=missing_candidate label=$label path=$ko" >&2; return 1; }
  cand="$TMP_DIR/$label.crc"
  extract_versions "$ko" > "$cand" || { echo "CRC_AUDIT_FAIL reason=extract_failed label=$label" >&2; return 1; }
  res="$("$BB" awk -v label="$label" '
    NR==FNR { ref[$1]="x" $2; next }
    {
      total++
      if ($1 in ref) {
        if (ref[$1] == ("x" $2)) {
          matched++
        } else {
          mismatch++
          printf "CRC_MISMATCH module=%s sym=%s cand=%s stock=%s\n", label, $1, $2, substr(ref[$1], 2) > "/dev/stderr"
        }
      }
    }
    END { printf "%d %d %d\n", total+0, matched+0, mismatch+0 }
  ' "$REF_FILE" "$cand")"
  set -- $res
  total="$1"
  matched="$2"
  mismatch="$3"
  if [ "$mismatch" -ne 0 ]; then
    echo "CRC_AUDIT_FAIL reason=crc_mismatch label=$label total=$total matched=$matched mismatch=$mismatch" >&2
    return 1
  fi
  if [ "$matched" -lt "$min_req" ]; then
    echo "CRC_AUDIT_FAIL reason=insufficient_overlap label=$label total=$total matched=$matched min_req=$min_req" >&2
    return 1
  fi
  printf '%s=%s/%s' "$label" "$matched" "$total"
}

QCA_RES="$(audit_one qca "$DRIVER_DIR/qca_cld3_kiwi_v2-three-findings.ko" 500)"
WONDER_RES="$(audit_one wonder "$DRIVER_DIR/wonder.ko" 40)"
BRIDGE_RES="$(audit_one bridge "$DRIVER_DIR/houji_wonder_bridge.ko" 15)"

echo "CRC_AUDIT_OK kernel=$KERNEL $QCA_RES $WONDER_RES $BRIDGE_RES mismatches=0"

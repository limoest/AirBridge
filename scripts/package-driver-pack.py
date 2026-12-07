#!/usr/bin/env python3
"""Package an AirBridge hardware driver pack and update drivers/drivers-manifest.json."""
import argparse
import hashlib
import json
import os
import shutil
import tarfile
import tempfile
from pathlib import Path

REQUIRED_FILES = [
    "qca_cld3_kiwi_v2-three-findings.ko",
    "wonder.ko",
    "houji_wonder_bridge.ko",
    "ezif.bin",
    "wonder-init",
]


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--blobs-dir", required=True, type=Path)
    parser.add_argument("--driver-id", default="qca-kiwi-v2-k6.1-android14-11")
    parser.add_argument("--output-dir", default=Path("dist"), type=Path)
    args = parser.parse_args()

    repo_root = Path(__file__).resolve().parent.parent
    manifest_path = repo_root / "drivers" / "drivers-manifest.json"
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))

    entry = next((d for d in manifest["drivers"] if d["id"] == args.driver_id), None)
    if entry is None:
        raise SystemExit(f"Unknown driver id: {args.driver_id}")

    args.output_dir.mkdir(parents=True, exist_ok=True)
    archive_path = args.output_dir / entry["archiveName"]

    with tempfile.TemporaryDirectory() as tmp:
        stage = Path(tmp) / "pack"
        stage.mkdir(parents=True, exist_ok=True)

        hashes = {}
        for name in REQUIRED_FILES:
            src = args.blobs_dir / name
            if not src.is_file():
                raise SystemExit(f"Missing required driver file: {src}")
            dst = stage / name
            shutil.copy2(src, dst)
            if name == "wonder-init":
                os.chmod(dst, 0o755)
            else:
                os.chmod(dst, 0o644)
            hashes[name] = sha256_file(dst)

        check_crc = repo_root / "scripts" / "check-ko-crc.sh"
        radio_ctl = repo_root / "scripts" / "radio-ctl.sh"
        shutil.copy2(check_crc, stage / "check-ko-crc.sh")
        shutil.copy2(radio_ctl, stage / "radio-ctl.sh")
        os.chmod(stage / "check-ko-crc.sh", 0o755)
        os.chmod(stage / "radio-ctl.sh", 0o755)

        meta = {
            "id": entry["id"],
            "chipsetModule": entry["chipsetModule"],
            "kmiGlob": entry["kmiGlob"],
            "firmwarePath": entry["firmwarePath"],
            "stockKoPath": entry["stockKoPath"],
            "files": hashes,
        }
        (stage / "pack-meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")

        sha_lines = [f"{hashes[name]}  {name}" for name in REQUIRED_FILES]
        (stage / "SHA256SUMS").write_text("\n".join(sha_lines) + "\n", encoding="utf-8")

        with tarfile.open(archive_path, "w:gz") as tar:
            for item in sorted(stage.iterdir()):
                tar.add(item, arcname=item.name)

    archive_sha = sha256_file(archive_path)
    archive_size = archive_path.stat().st_size
    entry["sha256"] = archive_sha
    entry["sizeBytes"] = archive_size
    manifest_path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"PACKED {archive_path} size={archive_size} sha256={archive_sha}")


if __name__ == "__main__":
    main()

# Third-Party Notices

AirBridge incorporates and builds upon open-source projects under their respective licenses:

1. **Owly (`native/owly/`)** — MIT License, Copyright (c) 2026 T4T5. See `native/owly/LICENSE`.
   Provides the AWDL protocol state machine (`owly-awdl`), AirDrop TLS/HTTP/CPIO/DVZip/mDNS stack (`owly-airdrop`), and Radiotap parser/builder (`owly-radio`).

2. **Hardware Driver Packs (distributed separately via GitHub Releases)**
   Kernel modules (`qca_cld3_kiwi_v2`, `wonder`, `houji_wonder_bridge`, `wonder-init`) and radio firmware blobs are NOT stored in this Git repository.
   Compatible driver packs are indexed in `drivers/drivers-manifest.json` and downloaded on demand by the AirBridge app after verifying SHA-256 and kernel symbol CRCs.
   - `wonder-init`: GPL-2.0-only
   - Qualcomm `qcacld-3.0` / `wonder`: respective GPL-2.0-only / BSD notices

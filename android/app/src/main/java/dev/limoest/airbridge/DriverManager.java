package dev.limoest.airbridge;

import android.content.Context;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;

public final class DriverManager {
    public static final String REPO_SLUG = "limoest/AirBridge";
    public static final String MANIFEST_RAW_URL =
            "https://raw.githubusercontent.com/" + REPO_SLUG + "/main/drivers/drivers-manifest.json";
    public static final String MIRROR_PREFIX = "https://ghfast.top/";
    public static final String DEFAULT_UPLOAD_ENDPOINT = "https://airbridge-upload.limovo.workers.dev";

    public static final class ProbeInfo {
        public String device = "unknown";
        public String model = "Android";
        public int sdk = 0;
        public String kernel = "unknown";
        public String chipsetModule = "unknown";
        public boolean firmwareExists = false;
        public boolean stockKoExists = false;
        public String rootProvider = "none";
        public String radioState = "STOPPED";
        public boolean rootOk = false;
    }

    public static final class DriverEntry {
        public String id;
        public String displayName;
        public String description;
        public String chipsetModule;
        public String kmiGlob;
        public String downloadUrl;
        public String sha256;
        public long sizeBytes;
    }

    public interface ProgressListener {
        void onProgress(String msg);
    }

    public static ProbeInfo probe(Context ctx) {
        ProbeInfo info = new ProbeInfo();
        if (!RootShell.hasRoot()) {
            info.device = android.os.Build.DEVICE;
            info.model = android.os.Build.MODEL;
            info.sdk = android.os.Build.VERSION.SDK_INT;
            info.kernel = System.getProperty("os.version", "unknown");
            return info;
        }
        info.rootOk = true;
        RootShell.stageCoreScripts(ctx);
        RootShell.Result r = RootShell.runSu("sh '" + RootShell.RADIO_CTL + "' probe");
        if (r.ok()) {
            try {
                JSONObject o = new JSONObject(r.out.trim());
                info.device = o.optString("device", info.device);
                info.model = o.optString("model", info.model);
                info.sdk = o.optInt("sdk", info.sdk);
                info.kernel = o.optString("kernel", info.kernel);
                info.chipsetModule = o.optString("chipsetModule", "unknown");
                info.firmwareExists = o.optBoolean("firmwareExists", false);
                info.stockKoExists = o.optBoolean("stockKoExists", false);
                info.rootProvider = o.optString("rootProvider", "Root");
                info.radioState = o.optString("radioState", "STOPPED");
            } catch (Exception ignored) {
            }
        }
        return info;
    }

    public static boolean globMatches(String text, String glob) {
        if (text == null || glob == null) return false;
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') regex.append(".*");
            else if (c == '?') regex.append('.');
            else if ("\\[]{}()^$.+|".indexOf(c) >= 0) regex.append('\\').append(c);
            else regex.append(c);
        }
        regex.append('$');
        return text.matches(regex.toString());
    }

    public static List<DriverEntry> loadManifest(Context ctx, boolean useMirror) {
        String jsonStr = null;
        try {
            String url = applyMirror(MANIFEST_RAW_URL, useMirror);
            jsonStr = fetchText(url);
        } catch (Exception ignored) {
        }
        if (jsonStr == null || jsonStr.isEmpty()) {
            try (InputStream in = ctx.getAssets().open("drivers-manifest.json")) {
                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) baos.write(buf, 0, n);
                jsonStr = new String(baos.toByteArray(), StandardCharsets.UTF_8);
            } catch (Exception ignored) {
            }
        }
        List<DriverEntry> list = new ArrayList<>();
        if (jsonStr == null) return list;
        try {
            JSONObject root = new JSONObject(jsonStr);
            JSONArray arr = root.optJSONArray("drivers");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    DriverEntry d = new DriverEntry();
                    d.id = o.optString("id");
                    d.displayName = o.optString("displayName");
                    d.description = o.optString("description");
                    d.chipsetModule = o.optString("chipsetModule");
                    d.kmiGlob = o.optString("kmiGlob");
                    d.downloadUrl = o.optString("downloadUrl");
                    d.sha256 = o.optString("sha256");
                    d.sizeBytes = o.optLong("sizeBytes", 0);
                    list.add(d);
                }
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    public static DriverEntry matchDriver(ProbeInfo probe, List<DriverEntry> list) {
        for (DriverEntry d : list) {
            if (d.chipsetModule.equals(probe.chipsetModule) && globMatches(probe.kernel, d.kmiGlob)) {
                return d;
            }
        }
        return null;
    }

    public static String driverInstallDir(String driverId) {
        return RootShell.BASE_DIR + "/drivers/" + driverId;
    }

    public static boolean isDriverInstalled(String driverId) {
        if (driverId == null || driverId.isEmpty()) return false;
        String dir = driverInstallDir(driverId);
        RootShell.Result r = RootShell.runSu("test -f '" + dir + "/SHA256SUMS' && test -f '" + dir + "/qca_cld3_kiwi_v2-three-findings.ko'");
        return r.ok();
    }

    public static RootShell.Result downloadAndInstall(
            Context ctx, DriverEntry entry, boolean useMirror, ProgressListener listener) {
        try {
            File tmpGz = new File(ctx.getCacheDir(), "driver-pack.tar.gz");
            File stageDir = new File(ctx.getFilesDir(), "driver-stage");
            deleteRecursive(stageDir);
            stageDir.mkdirs();

            String url = applyMirror(entry.downloadUrl, useMirror);
            listener.onProgress("正在从 GitHub 下载驱动包...");
            downloadFile(url, tmpGz, listener);

            if (entry.sha256 != null && !entry.sha256.isEmpty()) {
                listener.onProgress("正在校验 SHA-256...");
                String actual = sha256(tmpGz);
                if (!actual.equalsIgnoreCase(entry.sha256)) {
                    return new RootShell.Result(-1, "SHA-256 校验失败: " + actual);
                }
            }

            listener.onProgress("正在解压驱动包...");
            extractTarGz(tmpGz, stageDir);
            tmpGz.delete();

            String targetDir = driverInstallDir(entry.id);
            listener.onProgress("正在部署并校验内核符号 CRC...");
            RootShell.Result stage = RootShell.runSu(
                    "rm -rf '" + targetDir + "' && mkdir -p '" + targetDir + "' && cp -a '"
                            + stageDir.getAbsolutePath() + "'/* '" + targetDir + "/' && chmod 755 '"
                            + targetDir + "/wonder-init' '" + targetDir + "/check-ko-crc.sh' '"
                            + targetDir + "/radio-ctl.sh'");
            deleteRecursive(stageDir);
            if (!stage.ok()) return stage;

            return RootShell.runSu("sh '" + RootShell.RADIO_CTL + "' check-crc '" + targetDir + "'");
        } catch (Exception e) {
            return new RootShell.Result(-1, e.toString());
        }
    }

    public static String buildDiagnosticsReport(ProbeInfo p, boolean lspActive) {
        return "### AirBridge 设备硬件报告\n"
                + "- **设备型号**: " + p.model + " (`" + p.device + "`)\n"
                + "- **Android SDK**: " + p.sdk + "\n"
                + "- **内核版本 (`uname -r`)**: `" + p.kernel + "`\n"
                + "- **检测无线模块**: `" + p.chipsetModule + "`\n"
                + "- **原厂驱动存在**: `" + p.stockKoExists + "`\n"
                + "- **原厂固件存在**: `" + p.firmwareExists + "`\n"
                + "- **Root 管理器**: `" + p.rootProvider + "`\n"
                + "- **LSPosed 增强**: `" + (lspActive ? "已激活" : "未启用") + "`\n";
    }

    public static RootShell.Result exportProbeArchive(Context ctx, ProbeInfo p, String outPath) {
        RootShell.stageCoreScripts(ctx);
        return RootShell.runSu("sh '" + RootShell.RADIO_CTL + "' export-probe '" + outPath + "'");
    }

    public static String uploadProbeArchive(String endpoint, File archive, ProbeInfo p) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(endpoint).openConnection();
        conn.setRequestMethod("POST");
        conn.setDoOutput(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(60000);
        conn.setRequestProperty("Content-Type", "application/gzip");
        conn.setRequestProperty("X-AirBridge-Device", p.device);
        conn.setRequestProperty("X-AirBridge-Model", p.model);
        conn.setRequestProperty("X-AirBridge-Kernel", p.kernel);
        conn.setRequestProperty("X-AirBridge-Chipset", p.chipsetModule);
        conn.setFixedLengthStreamingMode(archive.length());
        try (InputStream in = new BufferedInputStream(new FileInputStream(archive));
             java.io.OutputStream out = conn.getOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        }
        int code = conn.getResponseCode();
        InputStream respStream = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        if (respStream != null) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = respStream.read(buf)) > 0) baos.write(buf, 0, n);
        }
        String resp = new String(baos.toByteArray(), StandardCharsets.UTF_8);
        if (code >= 400) throw new Exception("HTTP " + code + ": " + resp);
        return resp;
    }

    private static String applyMirror(String rawUrl, boolean useMirror) {
        if (!useMirror) return rawUrl;
        if (rawUrl.startsWith("https://github.com/") || rawUrl.startsWith("https://raw.githubusercontent.com/")) {
            return MIRROR_PREFIX + rawUrl;
        }
        return rawUrl;
    }

    private static String fetchText(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setInstanceFollowRedirects(true);
        if (conn.getResponseCode() >= 400) return null;
        try (InputStream in = conn.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void downloadFile(String urlStr, File dst, ProgressListener listener) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(10000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        int code = conn.getResponseCode();
        if (code >= 400) throw new Exception("HTTP " + code);
        long total = conn.getContentLengthLong();
        long read = 0;
        long lastEmit = 0;
        try (InputStream in = new BufferedInputStream(conn.getInputStream());
             FileOutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                read += n;
                long now = System.currentTimeMillis();
                if (now - lastEmit > 250) {
                    lastEmit = now;
                    if (total > 0) {
                        int pct = (int) ((read * 100) / total);
                        listener.onProgress(String.format("正在下载驱动包 %d%% (%.1f / %.1f MB)",
                                pct, read / 1e6, total / 1e6));
                    } else {
                        listener.onProgress(String.format("正在下载驱动包 %.1f MB", read / 1e6));
                    }
                }
            }
        }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        byte[] d = md.digest();
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static void extractTarGz(File gz, File outDir) throws Exception {
        byte[] hdr = new byte[512];
        try (GZIPInputStream gis = new GZIPInputStream(new BufferedInputStream(new FileInputStream(gz)))) {
            while (readFully(gis, hdr) == 512) {
                boolean allZero = true;
                for (byte b : hdr) {
                    if (b != 0) {
                        allZero = false;
                        break;
                    }
                }
                if (allZero) break;

                String name = readTarString(hdr, 0, 100);
                String prefix = readTarString(hdr, 345, 155);
                if (!prefix.isEmpty()) name = prefix + "/" + name;
                long size = parseOctal(hdr, 124, 12);
                byte type = hdr[156];

                File target = new File(outDir, name).getCanonicalFile();
                if (!target.getPath().startsWith(outDir.getCanonicalPath() + File.separator)) {
                    throw new SecurityException("Blocked tar traversal: " + name);
                }

                if (type == '5') {
                    target.mkdirs();
                } else if (type == '0' || type == 0) {
                    if (target.getParentFile() != null) target.getParentFile().mkdirs();
                    try (FileOutputStream fos = new FileOutputStream(target)) {
                        long left = size;
                        byte[] buf = new byte[8192];
                        while (left > 0) {
                            int want = (int) Math.min(buf.length, left);
                            int got = gis.read(buf, 0, want);
                            if (got <= 0) throw new Exception("Unexpected EOF in tar");
                            fos.write(buf, 0, got);
                            left -= got;
                        }
                    }
                    long pad = (512 - (size % 512)) % 512;
                    skipFully(gis, pad);
                } else {
                    long pad = (512 - (size % 512)) % 512;
                    skipFully(gis, size + pad);
                }
            }
        }
    }

    private static int readFully(InputStream in, byte[] buf) throws Exception {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) return off;
            off += n;
        }
        return off;
    }

    private static void skipFully(InputStream in, long n) throws Exception {
        byte[] buf = new byte[512];
        long left = n;
        while (left > 0) {
            int got = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (got <= 0) break;
            left -= got;
        }
    }

    private static String readTarString(byte[] buf, int off, int len) {
        int end = off;
        while (end < off + len && buf[end] != 0) end++;
        return new String(buf, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseOctal(byte[] buf, int off, int len) {
        long val = 0;
        for (int i = off; i < off + len; i++) {
            byte b = buf[i];
            if (b == 0 || b == ' ') continue;
            if (b >= '0' && b <= '7') val = (val << 3) + (b - '0');
        }
        return val;
    }

    private static void deleteRecursive(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteRecursive(c);
        }
        f.delete();
    }
}

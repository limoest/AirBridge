package dev.limoest.airbridge;

import android.content.Context;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

public final class RootShell {
    public static final String BASE_DIR = "/data/local/tmp/airbridge";
    public static final String RADIO_CTL = BASE_DIR + "/radio-ctl.sh";
    public static final String DAEMON_PATH = BASE_DIR + "/airbridged";

    public static final class Result {
        public final int code;
        public final String out;

        public Result(int code, String out) {
            this.code = code;
            this.out = out;
        }

        public boolean ok() {
            return code == 0;
        }
    }

    public static Result runSu(String cmd) {
        try {
            Process p = new ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start();
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (sb.length() > 0) sb.append('\n');
                    sb.append(line);
                }
            }
            int rc = p.waitFor();
            return new Result(rc, sb.toString());
        } catch (Exception e) {
            return new Result(-1, e.toString());
        }
    }

    public static boolean hasRoot() {
        Result r = runSu("id -u");
        return r.ok() && r.out.trim().equals("0");
    }

    public static Result stageCoreScripts(Context ctx) {
        try {
            long apkTime = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0).lastUpdateTime;
            android.content.SharedPreferences sp =
                    ctx.getSharedPreferences("airbridge_prefs", Context.MODE_PRIVATE);
            long stagedTime = sp.getLong("staged_apk_time", -1);
            if (stagedTime == apkTime) {
                Result quick = runSu("test -x '" + RADIO_CTL + "' && test -x '" + DAEMON_PATH + "'");
                if (quick.ok()) return quick;
            }

            File tmpCtl = new File(ctx.getFilesDir(), "radio-ctl.sh");
            try (InputStream in = ctx.getAssets().open("radio-ctl.sh");
                 FileOutputStream out = new FileOutputStream(tmpCtl)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
            }
            String nativeLibDir = ctx.getApplicationInfo().nativeLibraryDir;
            String bundledDaemon = nativeLibDir + "/libairbridged.so";
            String cmd = "mkdir -p " + BASE_DIR + "/drivers " + BASE_DIR + "/state " + BASE_DIR + "/radio && "
                    + "cp '" + tmpCtl.getAbsolutePath() + "' '" + RADIO_CTL + ".tmp' && chmod 755 '" + RADIO_CTL + ".tmp' && mv -f '" + RADIO_CTL + ".tmp' '" + RADIO_CTL + "' && "
                    + "if [ -f '" + bundledDaemon + "' ]; then cp '" + bundledDaemon + "' '" + DAEMON_PATH + ".tmp' && chmod 755 '" + DAEMON_PATH + ".tmp' && mv -f '" + DAEMON_PATH + ".tmp' '" + DAEMON_PATH + "'; fi";
            Result res = runSu(cmd);
            if (res.ok()) {
                sp.edit().putLong("staged_apk_time", apkTime).apply();
            }
            return res;
        } catch (Exception e) {
            return new Result(-1, e.toString());
        }
    }
}

package dev.limoest.airbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.MediaStore;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class AirBridgeService extends Service {
    public static final String ACTION_START = "dev.limoest.airbridge.ACTION_START";
    public static final String ACTION_STOP = "dev.limoest.airbridge.ACTION_STOP";
    public static final String ACTION_ACCEPT = "dev.limoest.airbridge.ACTION_ACCEPT";
    public static final String ACTION_DECLINE = "dev.limoest.airbridge.ACTION_DECLINE";
    public static final String ACTION_REFRESH_BLE = "dev.limoest.airbridge.ACTION_REFRESH_BLE";
    public static final String BROADCAST_STATE = "dev.limoest.airbridge.STATE_UPDATE";
    public static final String EXTRA_DRIVER_ID = "driver_id";
    public static final String EXTRA_DEVICE_NAME = "device_name";
    public static final String EXTRA_ASK_ID = "ask_id";

    private static final String CH_SERVICE = "airbridge_service";
    private static final String CH_INCOMING = "airbridge_incoming";
    private static final String CH_TRANSFER = "airbridge_transfer";
    private static final String CH_DONE = "airbridge_done";
    private static final int NOTIF_SERVICE_ID = 1001;
    private static final int NOTIF_ASK_ID = 1002;
    private static final int NOTIF_TRANSFER_ID = 1003;
    private static final int NOTIF_DONE_BASE_ID = 1100;

    private static final long IDLE_TIMEOUT_MS = 5 * 60 * 1000L;

    private static volatile boolean running = false;
    private static volatile String lastStatusJson = "";
    private static volatile long lastActivityMs = 0L;

    private final ExecutorService ioExec = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final BleWakeAdvertiser bleWake = new BleWakeAdvertiser();
    private final Set<String> exportedPaths = new HashSet<>();
    private long lastPromptedAskId = -1;
    private String lastRecordedTransferId = "";
    private int doneSeq = 0;

    public static boolean isRunning() {
        return running;
    }

    public static String getLastStatusJson() {
        return lastStatusJson;
    }

    public static boolean writeCommand(Context ctx, JSONObject cmd) {
        lastActivityMs = System.currentTimeMillis();
        try {
            File dir = new File(ctx.getFilesDir(), "commands");
            dir.mkdirs();
            long ts = System.nanoTime();
            File tmp = new File(dir, "cmd-" + ts + ".tmp");
            File dst = new File(dir, "cmd-" + ts + ".json");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(cmd.toString().getBytes(StandardCharsets.UTF_8));
            }
            return tmp.renameTo(dst);
        } catch (Exception e) {
            // Fallback via Root if directory permissions were altered
            try {
                int uid = ctx.getApplicationInfo().uid;
                String dirPath = new File(ctx.getFilesDir(), "commands").getAbsolutePath();
                RootShell.runSu("mkdir -p '" + dirPath + "' && chown -R " + uid + ":" + uid + " '" + dirPath + "' && chmod 700 '" + dirPath + "'");
                File dir = new File(ctx.getFilesDir(), "commands");
                long ts = System.nanoTime();
                File tmp = new File(dir, "cmd-" + ts + ".tmp");
                File dst = new File(dir, "cmd-" + ts + ".json");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(cmd.toString().getBytes(StandardCharsets.UTF_8));
                }
                return tmp.renameTo(dst);
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        ensureChannels();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : ACTION_START;
        if (ACTION_STOP.equals(action)) {
            stopRadioAndSelf();
            return START_NOT_STICKY;
        }
        if (ACTION_REFRESH_BLE.equals(action)) {
            lastActivityMs = System.currentTimeMillis();
            if (running) bleWake.pulseRefresh(this);
            return START_STICKY;
        }
        if (ACTION_ACCEPT.equals(action) || ACTION_DECLINE.equals(action)) {
            long askId = intent.getLongExtra(EXTRA_ASK_ID, -1);
            if (askId >= 0) {
                try {
                    JSONObject cmd = new JSONObject();
                    cmd.put("op", ACTION_ACCEPT.equals(action) ? "accept" : "decline");
                    cmd.put("id", askId);
                    writeCommand(this, cmd);
                } catch (Exception ignored) {
                }
            }
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(NOTIF_ASK_ID);
            return START_STICKY;
        }

        final String driverId = intent != null ? intent.getStringExtra(EXTRA_DRIVER_ID) : "qca-kiwi-v2-k6.1-android14-11";
        final String rawName = intent != null ? intent.getStringExtra(EXTRA_DEVICE_NAME) : null;
        final String devName = (rawName != null && !rawName.trim().isEmpty())
                ? rawName
                : DesignSystem.defaultDeviceName(this);
        new File(getFilesDir(), "commands").mkdirs();
        new File(getFilesDir(), "received").mkdirs();
        new File(getFilesDir(), "outbox").mkdirs();
        startForeground(NOTIF_SERVICE_ID, buildServiceNotif("正在开启隔空投送..."));
        running = true;
        lastActivityMs = System.currentTimeMillis();
        bleWake.start(this);
        AirBridgeTileService.requestRefresh(this);

        ioExec.execute(() -> {
            RootShell.stageCoreScripts(this);
            String driverDir = DriverManager.driverInstallDir(
                    driverId != null && !driverId.isEmpty() ? driverId : "qca-kiwi-v2-k6.1-android14-11");
            int uid = getApplicationInfo().uid;
            String appDir = getFilesDir().getAbsolutePath();
            String safeName = (devName != null && !devName.trim().isEmpty()) ? devName.trim() : "AirBridge";
            String cmd = "sh '" + RootShell.RADIO_CTL + "' start '" + driverDir + "' '"
                    + RootShell.DAEMON_PATH + "' '" + appDir + "' '" + uid + "' '"
                    + safeName.replace("'", "") + "' '" + android.os.Build.MODEL.replace("'", "") + "'";
            RootShell.Result res = RootShell.runSu(cmd);
            if (!res.ok()) {
                running = false;
                bleWake.stop();
                broadcastError(res.out);
                stopForeground(STOP_FOREGROUND_REMOVE);
                stopSelf();
                AirBridgeTileService.requestRefresh(this);
                return;
            }
            updateServiceNotif("隔空投送已开启 · 对所有人可见");
            handler.post(pollTask);
        });
        return START_STICKY;
    }

    private final Runnable pollTask = new Runnable() {
        @Override
        public void run() {
            if (!running) return;
            readAndHandleStatus();
            if (running && lastActivityMs > 0
                    && getSharedPreferences("airbridge_prefs", MODE_PRIVATE).getBoolean("auto_stop_idle", true)
                    && System.currentTimeMillis() - lastActivityMs >= IDLE_TIMEOUT_MS) {
                lastActivityMs = 0L;
                stopRadioAndSelf();
                return;
            }
            handler.postDelayed(this, 350);
        }
    };

    private void readAndHandleStatus() {
        File f = new File(getFilesDir(), "status.json");
        if (!f.exists()) return;
        try {
            byte[] data = new byte[(int) Math.min(f.length(), 262144)];
            try (FileInputStream fis = new FileInputStream(f)) {
                int n = fis.read(data);
                if (n <= 0) return;
                lastStatusJson = new String(data, 0, n, StandardCharsets.UTF_8);
            }
            JSONObject st = new JSONObject(lastStatusJson);
            JSONObject req = st.optJSONObject("pendingRequest");
            if (req != null) {
                lastActivityMs = System.currentTimeMillis();
                long askId = req.optLong("id", -1);
                if (askId >= 0 && askId != lastPromptedAskId) {
                    lastPromptedAskId = askId;
                    String sender = req.optString("sender", "Apple 设备");
                    JSONArray files = req.optJSONArray("files");
                    String summary = (files != null && files.length() > 0)
                            ? files.optString(0) + (files.length() > 1 ? " 等 " + files.length() + " 项" : "")
                            : "文件";
                    showIncomingNotification(askId, sender, summary);
                }
            } else {
                NotificationManager nm = getSystemService(NotificationManager.class);
                if (nm != null) nm.cancel(NOTIF_ASK_ID);
            }

            JSONArray received = st.optJSONArray("receivedFiles");
            if (received != null) {
                for (int i = 0; i < received.length(); i++) {
                    String p = received.optString(i);
                    if (!p.isEmpty() && exportedPaths.add(p)) {
                        ioExec.execute(() -> exportReceivedItem(new File(p)));
                    }
                }
            }

            JSONObject tr = st.optJSONObject("transfer");
            if (tr != null) {
                String tid = tr.optString("id", "");
                boolean active = tr.optBoolean("active", false);
                String dir = tr.optString("direction", "recv");
                String peerName = tr.optString("peerName", "Apple 设备");
                String label = tr.optString("label", "文件");
                long bytes = tr.optLong("bytes", 0);
                long total = Math.max(1, tr.optLong("total", 1));
                double speed = tr.optDouble("speedMbps", 0.0);
                if (active) {
                    lastActivityMs = System.currentTimeMillis();
                    int pct = (int) Math.min(100, (bytes * 100) / total);
                    showProgressNotification(dir, peerName, label, pct, speed);
                } else if (!tr.isNull("ok")) {
                    cancelProgressNotification();
                    if (!tid.isEmpty() && !tid.equals(lastRecordedTransferId)) {
                        lastRecordedTransferId = tid;
                        boolean ok = tr.optBoolean("ok", false);
                        String err = tr.optString("error", "");
                        TransferHistory.add(this, dir, peerName, label, bytes, speed, ok, err);
                        if (ok) {
                            showDoneNotification(dir, peerName, label, bytes);
                        }
                    }
                }
            }

            Intent b = new Intent(BROADCAST_STATE);
            b.setPackage(getPackageName());
            b.putExtra("status_json", lastStatusJson);
            sendBroadcast(b);
        } catch (Exception ignored) {
        }
    }

    private void exportReceivedItem(File src) {
        if (!src.exists()) return;
        if (src.isDirectory()) {
            File[] children = src.listFiles();
            if (children != null) {
                for (File c : children) exportReceivedItem(c);
            }
            return;
        }
        String name = src.getName();
        String lower = name.toLowerCase();
        String mime = guessMime(lower);
        try {
            if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png")
                    || lower.endsWith(".heic") || lower.endsWith(".webp") || lower.endsWith(".gif")) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Images.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Images.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/AirBridge");
                Uri uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (InputStream in = new FileInputStream(src);
                         OutputStream out = getContentResolver().openOutputStream(uri)) {
                        copyStream(in, out);
                    }
                    TransferHistory.attachUri(this, name, uri.toString(), mime);
                    src.delete();
                    return;
                }
            } else if (lower.endsWith(".mp4") || lower.endsWith(".mov")) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Video.Media.DISPLAY_NAME, name);
                cv.put(MediaStore.Video.Media.MIME_TYPE, mime);
                cv.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/AirBridge");
                Uri uri = getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (InputStream in = new FileInputStream(src);
                         OutputStream out = getContentResolver().openOutputStream(uri)) {
                        copyStream(in, out);
                    }
                    TransferHistory.attachUri(this, name, uri.toString(), mime);
                    src.delete();
                    return;
                }
            } else {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, name);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AirBridge");
                Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri != null) {
                    try (InputStream in = new FileInputStream(src);
                         OutputStream out = getContentResolver().openOutputStream(uri)) {
                        copyStream(in, out);
                    }
                    TransferHistory.attachUri(this, name, uri.toString(), mime);
                    src.delete();
                    return;
                }
            }
        } catch (Exception ignored) {
        }
        File dlDir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AirBridge");
        dlDir.mkdirs();
        File dst = new File(dlDir, name);
        try (InputStream in = new FileInputStream(src);
             OutputStream out = new FileOutputStream(dst)) {
            copyStream(in, out);
            MediaScannerConnection.scanFile(this, new String[] { dst.getAbsolutePath() }, null, null);
            src.delete();
        } catch (Exception ignored) {
        }
    }

    private static void copyStream(InputStream in, OutputStream out) throws Exception {
        if (out == null) return;
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }

    private static String guessMime(String lower) {
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".heic")) return "image/heic";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".gif")) return "image/gif";
        if (lower.endsWith(".mp4")) return "video/mp4";
        if (lower.endsWith(".mov")) return "video/quicktime";
        if (lower.endsWith(".pdf")) return "application/pdf";
        if (lower.endsWith(".txt") || lower.endsWith(".md") || lower.endsWith(".log")) return "text/plain";
        if (lower.endsWith(".zip")) return "application/zip";
        if (lower.endsWith(".mp3")) return "audio/mpeg";
        if (lower.endsWith(".m4a")) return "audio/mp4";
        return "application/octet-stream";
    }

    private void stopRadioAndSelf() {
        running = false;
        bleWake.stop();
        handler.removeCallbacks(pollTask);
        AirBridgeTileService.requestRefresh(this);
        ioExec.execute(() -> {
            RootShell.runSu("sh '" + RootShell.RADIO_CTL + "' stop");
            lastStatusJson = "";
            Intent b = new Intent(BROADCAST_STATE);
            b.setPackage(getPackageName());
            b.putExtra("stopped", true);
            sendBroadcast(b);
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            AirBridgeTileService.requestRefresh(this);
        });
    }

    private void broadcastError(String msg) {
        Intent b = new Intent(BROADCAST_STATE);
        b.setPackage(getPackageName());
        b.putExtra("error", msg);
        sendBroadcast(b);
    }

    private void ensureChannels() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        NotificationChannel svc = new NotificationChannel(CH_SERVICE, "AirBridge 后台服务", NotificationManager.IMPORTANCE_LOW);
        NotificationChannel inc = new NotificationChannel(CH_INCOMING, "隔空投送接收请求", NotificationManager.IMPORTANCE_HIGH);
        NotificationChannel tr = new NotificationChannel(CH_TRANSFER, "隔空投送传输进度", NotificationManager.IMPORTANCE_LOW);
        NotificationChannel done = new NotificationChannel(CH_DONE, "隔空投送完成通知", NotificationManager.IMPORTANCE_HIGH);
        nm.createNotificationChannel(svc);
        nm.createNotificationChannel(inc);
        nm.createNotificationChannel(tr);
        nm.createNotificationChannel(done);
    }

    private void showProgressNotification(String dir, String peer, String label, int pct, double speedMbps) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        String verb = "send".equals(dir) ? "正在发送到 " : "正在从 ";
        String title = verb + peer + ("send".equals(dir) ? "" : " 接收");
        String text = String.format("%s · %d%% (%.2f MB/s)", label, pct, speedMbps);
        PendingIntent openPi = PendingIntent.getActivity(this, 20,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_TRANSFER)
                .setSmallIcon(R.drawable.ic_airbridge)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(100, pct, false)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setContentIntent(openPi)
                .build();
        nm.notify(NOTIF_TRANSFER_ID, n);
    }

    private void cancelProgressNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.cancel(NOTIF_TRANSFER_ID);
    }

    private void showDoneNotification(String dir, String peer, String label, long bytes) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        String title = "send".equals(dir) ? "已发送到 " + peer : "已从 " + peer + " 接收";
        String sizeStr = bytes >= 1_000_000
                ? String.format("%.2f MB", bytes / 1e6)
                : String.format("%.1f KB", bytes / 1e3);
        String text = label + (bytes > 0 ? " (" + sizeStr + ")" : "");
        PendingIntent openPi = PendingIntent.getActivity(this, 21,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_DONE)
                .setSmallIcon(R.drawable.ic_airbridge)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .build();
        doneSeq = (doneSeq + 1) % 20;
        nm.notify(NOTIF_DONE_BASE_ID + doneSeq, n);
    }

    private Notification buildServiceNotif(String text) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, NotificationReceiver.class).setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getBroadcast(this, 1, stop, PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CH_SERVICE)
                .setSmallIcon(R.drawable.ic_airbridge)
                .setContentTitle("AirBridge")
                .setContentText(text)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(null, "关闭并恢复 Wi-Fi", stopPi).build())
                .setOngoing(true)
                .build();
    }

    private void updateServiceNotif(String text) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIF_SERVICE_ID, buildServiceNotif(text));
    }

    private void showIncomingNotification(long askId, String sender, String summary) {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm == null) return;
        PendingIntent accPi = PendingIntent.getBroadcast(this, 10,
                new Intent(this, NotificationReceiver.class).setAction(ACTION_ACCEPT).putExtra(EXTRA_ASK_ID, askId),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent decPi = PendingIntent.getBroadcast(this, 11,
                new Intent(this, NotificationReceiver.class).setAction(ACTION_DECLINE).putExtra(EXTRA_ASK_ID, askId),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent openPi = PendingIntent.getActivity(this, 12,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, CH_INCOMING)
                .setSmallIcon(R.drawable.ic_airbridge)
                .setContentTitle("“" + sender + "”想隔空投送")
                .setContentText(summary)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "接受", accPi).build())
                .addAction(new Notification.Action.Builder(null, "拒绝", decPi).build())
                .setAutoCancel(true)
                .build();
        nm.notify(NOTIF_ASK_ID, n);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onDestroy() {
        running = false;
        bleWake.stop();
        handler.removeCallbacks(pollTask);
        ioExec.shutdownNow();
        super.onDestroy();
    }
}

package dev.limoest.airbridge;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class ShareTargetActivity extends Activity {
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final List<String> stagedPaths = new ArrayList<>();
    private String stagedUrl = null;
    private TextView summaryView;
    private TextView statusView;
    private LinearLayout peersBox;
    private boolean sentStarted = false;

    private final BroadcastReceiver receiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.hasExtra("error")) {
                statusView.setText("启动失败：" + intent.getStringExtra("error"));
                return;
            }
            String json = intent.getStringExtra("status_json");
            if (json != null) renderStatus(json);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(48, 44, 48, 44);

        TextView title = new TextView(this);
        title.setText("AirBridge · 隔空投送");
        title.setTextSize(20);
        title.setPadding(0, 0, 0, 12);
        root.addView(title);

        summaryView = new TextView(this);
        summaryView.setText("正在准备要发送的文件...");
        summaryView.setTextSize(14);
        summaryView.setPadding(0, 0, 0, 16);
        root.addView(summaryView);

        statusView = new TextView(this);
        statusView.setText("正在搜索附近的 Apple 设备...");
        statusView.setTextSize(13);
        statusView.setPadding(0, 0, 0, 20);
        root.addView(statusView);

        ScrollView scroll = new ScrollView(this);
        peersBox = new LinearLayout(this);
        peersBox.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(peersBox);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 420);
        root.addView(scroll, lp);

        Button cancelBtn = new Button(this);
        cancelBtn.setText("关闭");
        cancelBtn.setOnClickListener(v -> finish());
        root.addView(cancelBtn);

        setContentView(root);
        stageSharedIntent(getIntent());
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(receiver, new IntentFilter(AirBridgeService.BROADCAST_STATE), RECEIVER_NOT_EXPORTED);
        String cached = AirBridgeService.getLastStatusJson();
        if (cached != null && !cached.isEmpty()) renderStatus(cached);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(receiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }

    private void stageSharedIntent(Intent intent) {
        if (intent == null) {
            finish();
            return;
        }
        exec.execute(() -> {
            List<Uri> uris = new ArrayList<>();
            if (Intent.ACTION_SEND.equals(intent.getAction())) {
                Uri u = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
                if (u != null) uris.add(u);
            } else if (Intent.ACTION_SEND_MULTIPLE.equals(intent.getAction())) {
                ArrayList<Uri> list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
                if (list != null) uris.addAll(list);
            }
            if (uris.isEmpty()) {
                String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
                if (sharedText != null && !sharedText.trim().isEmpty()) {
                    String trimmed = sharedText.trim();
                    if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                        stagedUrl = trimmed;
                        runOnUiThread(() -> {
                            summaryView.setText("已准备链接，点击下方设备即可发送");
                            ensureRadioStarted();
                        });
                        return;
                    }
                    File outbox = new File(getFilesDir(), "outbox");
                    outbox.mkdirs();
                    File txt = new File(outbox, "shared-text.txt");
                    try (FileOutputStream fos = new FileOutputStream(txt)) {
                        fos.write(trimmed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        stagedPaths.clear();
                        stagedPaths.add(txt.getAbsolutePath());
                        runOnUiThread(() -> {
                            summaryView.setText("已准备文本文件，点击下方设备即可发送");
                            ensureRadioStarted();
                        });
                        return;
                    } catch (Exception ignored) {
                    }
                }
                runOnUiThread(() -> {
                    Toast.makeText(this, "暂未检测到可发送的内容", Toast.LENGTH_SHORT).show();
                    finish();
                });
                return;
            }
            File outbox = new File(getFilesDir(), "outbox");
            outbox.mkdirs();
            File[] old = outbox.listFiles();
            if (old != null) {
                for (File f : old) f.delete();
            }
            stagedPaths.clear();
            long totalBytes = 0;
            for (int i = 0; i < uris.size(); i++) {
                Uri u = uris.get(i);
                String name = resolveFileName(u, "share-" + i);
                File dst = new File(outbox, name);
                try (InputStream in = getContentResolver().openInputStream(u);
                     FileOutputStream fos = new FileOutputStream(dst)) {
                    if (in == null) continue;
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                    stagedPaths.add(dst.getAbsolutePath());
                    totalBytes += dst.length();
                } catch (Exception ignored) {
                }
            }
            final long mbBytes = totalBytes;
            runOnUiThread(() -> {
                summaryView.setText(String.format("已准备 %d 个文件 (%.2f MB)，点击下方设备即可发送",
                        stagedPaths.size(), mbBytes / 1e6));
                ensureRadioStarted();
            });
        });
    }

    private void ensureRadioStarted() {
        if (AirBridgeService.isRunning()) return;
        SharedPreferences sp = getSharedPreferences("airbridge_prefs", MODE_PRIVATE);
        String driverId = sp.getString("driver_id", "");
        if (driverId.isEmpty() || !DriverManager.isDriverInstalled(driverId)) {
            statusView.setText("请先在 AirBridge 主界面下载并校验当前机型的驱动包");
            return;
        }
        String devName = sp.getString("device_name", android.os.Build.MODEL);
        Intent start = new Intent(this, AirBridgeService.class)
                .setAction(AirBridgeService.ACTION_START)
                .putExtra(AirBridgeService.EXTRA_DRIVER_ID, driverId)
                .putExtra(AirBridgeService.EXTRA_DEVICE_NAME, devName);
        startForegroundService(start);
    }

    private void renderStatus(String json) {
        try {
            JSONObject st = new JSONObject(json);
            String msg = st.optString("message", "");
            JSONObject tr = st.optJSONObject("transfer");
            if (sentStarted && tr != null) {
                boolean active = tr.optBoolean("active", false);
                if (active) {
                    long bytes = tr.optLong("bytes", 0);
                    long total = Math.max(1, tr.optLong("total", 1));
                    double speed = tr.optDouble("speedMbps", 0.0);
                    statusView.setText(String.format("正在发送 %d%% · %.2f MB/s", (int) ((bytes * 100) / total), speed));
                } else if (!tr.isNull("ok")) {
                    boolean ok = tr.optBoolean("ok", false);
                    statusView.setText(ok ? "发送成功：" + msg : "发送未完成：" + msg);
                }
            } else if (!msg.isEmpty()) {
                statusView.setText(msg);
            }

            peersBox.removeAllViews();
            JSONArray peers = st.optJSONArray("peers");
            if (peers == null || peers.length() == 0) {
                TextView empty = new TextView(this);
                empty.setText("暂未发现苹果设备（请确保 iPhone/Mac 开启「所有人 10 分钟」）");
                empty.setPadding(8, 24, 8, 24);
                empty.setGravity(Gravity.CENTER);
                peersBox.addView(empty);
                return;
            }
            for (int i = 0; i < peers.length(); i++) {
                JSONObject p = peers.getJSONObject(i);
                String instance = p.optString("instance");
                String name = p.optString("name", "Apple 设备");
                String model = p.optString("model", "");
                Button b = new Button(this);
                b.setAllCaps(false);
                b.setText(model.isEmpty() ? name : (name + " (" + model + ")"));
                GradientDrawable gd = new GradientDrawable();
                gd.setCornerRadius(24);
                gd.setColor(Color.parseColor("#2563EB"));
                b.setBackground(gd);
                b.setTextColor(Color.WHITE);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.setMargins(0, 8, 0, 8);
                b.setOnClickListener(v -> sendToPeer(instance, name));
                peersBox.addView(b, lp);
            }
        } catch (Exception ignored) {
        }
    }

    private void sendToPeer(String instance, String name) {
        if (stagedUrl != null) {
            sentStarted = true;
            statusView.setText("正在向 " + name + " 发送链接...");
            try {
                JSONObject cmd = new JSONObject();
                cmd.put("op", "send_url");
                cmd.put("target", instance);
                cmd.put("url", stagedUrl);
                AirBridgeService.writeCommand(this, cmd);
            } catch (Exception ignored) {
            }
            return;
        }
        if (stagedPaths.isEmpty()) return;
        sentStarted = true;
        statusView.setText("正在向 " + name + " 请求接收...");
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("op", "send");
            cmd.put("target", instance);
            JSONArray arr = new JSONArray();
            for (String p : stagedPaths) arr.put(p);
            cmd.put("paths", arr);
            AirBridgeService.writeCommand(this, cmd);
        } catch (Exception ignored) {
        }
    }

    private String resolveFileName(Uri uri, String fallback) {
        String name = null;
        try (Cursor c = getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {
        }
        if (name == null || name.trim().isEmpty()) name = fallback;
        return name.replace('/', '_');
    }
}

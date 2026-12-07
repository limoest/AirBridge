package dev.limoest.airbridge;

import android.animation.ObjectAnimator;
import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import dev.limoest.airbridge.DesignSystem.BrandEmblemView;
import dev.limoest.airbridge.DesignSystem.Palette;
import dev.limoest.airbridge.DesignSystem.VectorIcon;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class ShareTargetActivity extends Activity {
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final List<String> stagedPaths = new ArrayList<>();
    private SharedPreferences prefs;
    private Palette pal;
    private String stagedUrl = null;
    private TextView summaryView;
    private TextView statusView;
    private ProgressBar progressBar;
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

    private int dp(int v) {
        return DesignSystem.dp(this, v);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("airbridge_prefs", MODE_PRIVATE);
        pal = DesignSystem.palette(this);

        FrameLayout backdrop = new FrameLayout(this);
        backdrop.setBackgroundColor(Color.TRANSPARENT);
        backdrop.setOnClickListener(v -> finish());

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(18), dp(20), dp(16));
        root.setBackground(DesignSystem.roundedCard(pal.surface, pal.divider, 1, dp(24)));
        root.setClickable(true);
        root.setElevation(dp(12));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        BrandEmblemView emblem = new BrandEmblemView(this, true, pal.dark);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(34), dp(34));
        elp.setMarginEnd(dp(10));
        header.addView(emblem, elp);

        TextView title = new TextView(this);
        title.setText("AirBridge 隔空投送");
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(pal.ink);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView closeBtn = new TextView(this);
        closeBtn.setText("取消");
        closeBtn.setTextSize(14);
        closeBtn.setTextColor(pal.sub);
        closeBtn.setPadding(dp(10), dp(6), dp(6), dp(6));
        DesignSystem.attachPressFeedback(closeBtn);
        closeBtn.setOnClickListener(v -> finish());
        header.addView(closeBtn);
        root.addView(header);

        summaryView = new TextView(this);
        summaryView.setText("正在准备项目...");
        summaryView.setFontFeatureSettings("tnum");
        summaryView.setTextSize(13);
        summaryView.setTextColor(pal.sub);
        summaryView.setPadding(0, dp(10), 0, dp(2));
        root.addView(summaryView);

        statusView = new TextView(this);
        statusView.setText("正在搜索附近的 Apple 设备...");
        statusView.setFontFeatureSettings("tnum");
        statusView.setTextSize(13);
        statusView.setTypeface(Typeface.DEFAULT_BOLD);
        statusView.setTextColor(pal.blue);
        statusView.setPadding(0, dp(2), 0, dp(10));
        root.addView(statusView);

        progressBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progressBar.setMax(100);
        GradientDrawable track = DesignSystem.roundedRect(pal.surfaceElevated, dp(4));
        GradientDrawable fill = DesignSystem.roundedRect(pal.blue, dp(4));
        progressBar.setProgressDrawable(new LayerDrawable(new android.graphics.drawable.Drawable[] {
                track, new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL)
        }));
        progressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        pbLp.setMargins(0, 0, 0, dp(12));
        root.addView(progressBar, pbLp);

        ScrollView scroll = new ScrollView(this);
        peersBox = new LinearLayout(this);
        peersBox.setOrientation(LinearLayout.VERTICAL);
        peersBox.setBackground(DesignSystem.roundedRect(pal.surfaceElevated, dp(14)));
        peersBox.setPadding(dp(12), dp(6), dp(12), dp(6));
        scroll.addView(peersBox);
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240)));

        FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        cardLp.setMargins(dp(12), dp(12), dp(12), dp(12));
        backdrop.addView(root, cardLp);
        setContentView(backdrop);
        DesignSystem.applyEdgeToEdge(this, null, backdrop, pal);
        if (DesignSystem.animationsEnabled(this)) {
            root.setAlpha(0f);
            root.setTranslationY(dp(28));
            root.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(240)
                    .setInterpolator(DesignSystem.EASE_SHEET)
                    .start();
        }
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
                            summaryView.setText("链接已就绪，选择下方 Apple 设备发送");
                            ensureRadioStarted();
                        });
                        return;
                    }
                    File outbox = new File(getFilesDir(), "outbox");
                    outbox.mkdirs();
                    File txt = new File(outbox, "shared-text.txt");
                    try (FileOutputStream fos = new FileOutputStream(txt)) {
                        fos.write(trimmed.getBytes(StandardCharsets.UTF_8));
                        stagedPaths.clear();
                        stagedPaths.add(txt.getAbsolutePath());
                        runOnUiThread(() -> {
                            summaryView.setText("文本内容已就绪，选择设备发送");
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
            if (old != null) for (File f : old) f.delete();
            stagedPaths.clear();
            long totalBytes = 0;
            for (int i = 0; i < uris.size(); i++) {
                Uri u = uris.get(i);
                String name = resolveFileName(u, "share-" + i);
                if (i == 0) {
                    TransferHistory.rememberPendingSend(name, u.toString(), getContentResolver().getType(u));
                }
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
                summaryView.setText(String.format("%d 个项目 (%.2f MB)", stagedPaths.size(), mbBytes / 1e6));
                ensureRadioStarted();
            });
        });
    }

    private void ensureRadioStarted() {
        if (AirBridgeService.isRunning()) return;
        String driverId = prefs.getString("driver_id", "");
        if (driverId.isEmpty() || !DriverManager.isDriverInstalled(driverId)) {
            statusView.setText("请先打开 AirBridge 主应用下载并校验驱动包");
            return;
        }
        String devName = DesignSystem.resolveDeviceName(this, prefs);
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
                    progressBar.setVisibility(View.VISIBLE);
                    if (tr.optBoolean("waitingAccept", false)) {
                        animateProgress(0);
                        statusView.setText("等待对方同意...");
                        statusView.setTextColor(pal.blue);
                    } else {
                        long bytes = tr.optLong("bytes", 0);
                        long total = Math.max(1, tr.optLong("total", 1));
                        double speed = tr.optDouble("speedMbps", 0.0);
                        int pct = (int) Math.min(100, (bytes * 100) / total);
                        animateProgress(pct);
                        statusView.setText(String.format("正在发送 %d%% · %.2f MB/s", pct, speed));
                    }
                } else if (!tr.isNull("ok")) {
                    boolean ok = tr.optBoolean("ok", false);
                    animateProgress(ok ? 100 : 0);
                    progressBar.setVisibility(ok ? View.VISIBLE : View.GONE);
                    statusView.setText(ok ? "发送成功" : ("发送未完成：" + tr.optString("error", msg)));
                    statusView.setTextColor(ok ? pal.green : pal.red);
                }
            } else if (!msg.isEmpty()) {
                progressBar.setVisibility(View.GONE);
                statusView.setText(msg);
                statusView.setTextColor(pal.blue);
            }

            JSONArray peers = st.optJSONArray("peers");
            if (peers == null || peers.length() == 0) {
                if (!"EMPTY".equals(peersBox.getTag())) {
                    peersBox.setTag("EMPTY");
                    peersBox.removeAllViews();
                    TextView empty = new TextView(this);
                    empty.setText("未发现设备 · 请将 iPhone / Mac 设为「所有人 10 分钟」");
                    empty.setTextSize(13);
                    empty.setTextColor(pal.sub);
                    empty.setPadding(dp(8), dp(28), dp(8), dp(28));
                    empty.setGravity(Gravity.CENTER);
                    peersBox.addView(empty);
                }
                return;
            }
            StringBuilder sig = new StringBuilder();
            for (int i = 0; i < peers.length(); i++) {
                JSONObject p = peers.getJSONObject(i);
                String mac = p.optString("mac", "");
                String rawName = p.optString("name", "Apple 设备");
                sig.append(p.optString("instance")).append('|')
                        .append(DesignSystem.resolveAliasOrName(prefs, mac, rawName)).append('|')
                        .append(p.optString("model", "")).append('|')
                        .append(p.optInt("deviceClass", 0)).append(';');
            }
            String newSig = sig.toString();
            if (newSig.equals(peersBox.getTag())) {
                return;
            }
            peersBox.setTag(newSig);
            peersBox.removeAllViews();
            for (int i = 0; i < peers.length(); i++) {
                JSONObject p = peers.getJSONObject(i);
                String instance = p.optString("instance");
                String rawName = p.optString("name", "Apple 设备");
                String mac = p.optString("mac", "");
                String model = p.optString("model", "");
                int devClass = p.optInt("deviceClass", 0);
                String name = DesignSystem.resolveAliasOrName(prefs, mac, rawName);

                if (i > 0) {
                    View line = new View(this);
                    line.setBackgroundColor(pal.divider);
                    peersBox.addView(line, new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, 1));
                }

                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setMinimumHeight(dp(50));
                row.setPadding(dp(4), dp(10), dp(4), dp(10));
                DesignSystem.attachPressFeedback(row);

                int iconType = devClass == 1 ? VectorIcon.MAC
                        : (devClass == 2 ? VectorIcon.IPHONE : VectorIcon.APPLE_OTHER);
                FrameLayout badgeWrap = new FrameLayout(this);
                badgeWrap.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
                badgeWrap.addView(new VectorIcon(this, iconType, pal.blue),
                        new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(38), dp(38));
                blp.setMarginEnd(dp(12));
                row.addView(badgeWrap, blp);

                LinearLayout info = new LinearLayout(this);
                info.setOrientation(LinearLayout.VERTICAL);
                TextView nTv = new TextView(this);
                nTv.setText(name);
                nTv.setTextSize(15);
                nTv.setTypeface(Typeface.DEFAULT_BOLD);
                nTv.setTextColor(pal.ink);
                info.addView(nTv);
                if (!model.isEmpty()) {
                    TextView mTv = new TextView(this);
                    mTv.setText(model);
                    mTv.setTextSize(12);
                    mTv.setTextColor(pal.sub);
                    info.addView(mTv);
                }
                row.addView(info, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                TextView sendPill = new TextView(this);
                sendPill.setText("发送");
                sendPill.setTextSize(13);
                sendPill.setTypeface(Typeface.DEFAULT_BOLD);
                sendPill.setTextColor(pal.blue);
                sendPill.setPadding(dp(10), dp(5), dp(10), dp(5));
                sendPill.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(10)));
                row.addView(sendPill);

                row.setOnClickListener(v -> sendToPeer(instance, name));
                peersBox.addView(row);
            }
        } catch (Exception ignored) {
        }
    }

    private void animateProgress(int target) {
        if (!DesignSystem.animationsEnabled(this)) {
            progressBar.setProgress(target);
            return;
        }
        ObjectAnimator anim = ObjectAnimator.ofInt(progressBar, "progress", progressBar.getProgress(), target);
        anim.setDuration(180);
        anim.setInterpolator(DesignSystem.EASE_OUT);
        anim.start();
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
        statusView.setText("正在等待 " + name + " 接受...");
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

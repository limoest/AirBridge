package dev.limoest.airbridge;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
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

public class MainActivity extends Activity {
    private static final int REQ_PICK_FILES = 2001;
    private static final int REQ_PERMS = 2002;

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;

    private DriverManager.ProbeInfo probeInfo = new DriverManager.ProbeInfo();
    private DriverManager.DriverEntry matchedDriver = null;
    private boolean driverInstalled = false;
    private String pendingSendTarget = null;

    private TextView envBadgeView;
    private EditText deviceNameInput;
    private Button toggleRadioBtn;
    private TextView radioStatusView;
    private TextView driverSummaryView;
    private Switch mirrorSwitch;
    private Button downloadDriverBtn;
    private LinearLayout askCard;
    private TextView askTextView;
    private long currentAskId = -1;
    private LinearLayout peersListBox;
    private TextView transferInfoView;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.getBooleanExtra("stopped", false)) {
                updateToggleUi();
                radioStatusView.setText("已关闭隔空投送，普通 Wi-Fi 已恢复");
                peersListBox.removeAllViews();
                askCard.setVisibility(View.GONE);
                return;
            }
            if (intent.hasExtra("error")) {
                updateToggleUi();
                radioStatusView.setText("启动异常：" + intent.getStringExtra("error"));
                return;
            }
            String json = intent.getStringExtra("status_json");
            if (json != null) renderStatus(json);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("airbridge_prefs", MODE_PRIVATE);
        requestNeededPermissions();
        buildUi();
        refreshEnvironment();
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(stateReceiver, new IntentFilter(AirBridgeService.BROADCAST_STATE), RECEIVER_NOT_EXPORTED);
        updateToggleUi();
        String cached = AirBridgeService.getLastStatusJson();
        if (cached != null && !cached.isEmpty()) renderStatus(cached);
    }

    @Override
    protected void onPause() {
        super.onPause();
        try {
            unregisterReceiver(stateReceiver);
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onDestroy() {
        exec.shutdownNow();
        super.onDestroy();
    }

    private void requestNeededPermissions() {
        List<String> req = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.READ_MEDIA_IMAGES);
        }
        if (!req.isEmpty()) {
            requestPermissions(req.toArray(new String[0]), REQ_PERMS);
        }
    }

    private boolean isDark() {
        int mode = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mode == Configuration.UI_MODE_NIGHT_YES;
    }

    private void buildUi() {
        boolean dark = isDark();
        int bg = dark ? Color.parseColor("#111318") : Color.parseColor("#F3F6FB");
        int cardBg = dark ? Color.parseColor("#1C2029") : Color.WHITE;
        int fg = dark ? Color.parseColor("#F1F5F9") : Color.parseColor("#0F172A");
        int sub = dark ? Color.parseColor("#94A3B8") : Color.parseColor("#475569");

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(bg);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(40, 64, 40, 48);

        TextView title = new TextView(this);
        title.setText("AirBridge 空桥");
        title.setTextSize(26);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(fg);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("通用 AOSP 原生 Apple AirDrop 桥梁 · 驱动按需适配");
        subtitle.setTextSize(13);
        subtitle.setTextColor(sub);
        subtitle.setPadding(0, 6, 0, 24);
        root.addView(subtitle);

        // Card 1: Control & Status
        LinearLayout c1 = makeCard(cardBg);
        envBadgeView = new TextView(this);
        envBadgeView.setText("正在检测硬件、内核、Root 与 LSPosed 状态...");
        envBadgeView.setTextSize(13);
        envBadgeView.setTextColor(sub);
        c1.addView(envBadgeView);

        deviceNameInput = new EditText(this);
        deviceNameInput.setHint("对外显示的设备名称（默认 " + android.os.Build.MODEL + "）");
        deviceNameInput.setText(prefs.getString("device_name", android.os.Build.MODEL));
        deviceNameInput.setTextColor(fg);
        c1.addView(deviceNameInput);

        toggleRadioBtn = makeAccentButton("开启隔空投送", "#2563EB");
        toggleRadioBtn.setOnClickListener(v -> onToggleRadio());
        c1.addView(toggleRadioBtn);

        radioStatusView = new TextView(this);
        radioStatusView.setText("待机中");
        radioStatusView.setTextSize(13);
        radioStatusView.setTextColor(sub);
        radioStatusView.setPadding(0, 12, 0, 0);
        c1.addView(radioStatusView);
        root.addView(c1);

        // Card 2: Auto Driver Manager
        LinearLayout c2 = makeCard(cardBg);
        TextView dTitle = new TextView(this);
        dTitle.setText("底层无线驱动包（按芯片 + 内核自动匹配）");
        dTitle.setTextSize(15);
        dTitle.setTypeface(Typeface.DEFAULT_BOLD);
        dTitle.setTextColor(fg);
        c2.addView(dTitle);

        driverSummaryView = new TextView(this);
        driverSummaryView.setText("正在匹配 GitHub Releases 驱动清单...");
        driverSummaryView.setTextSize(13);
        driverSummaryView.setTextColor(sub);
        driverSummaryView.setPadding(0, 8, 0, 12);
        c2.addView(driverSummaryView);

        mirrorSwitch = new Switch(this);
        mirrorSwitch.setText("使用 GitHub 国内下载加速镜像");
        mirrorSwitch.setTextColor(fg);
        mirrorSwitch.setChecked(prefs.getBoolean("use_mirror", true));
        mirrorSwitch.setOnCheckedChangeListener((b, checked) -> prefs.edit().putBoolean("use_mirror", checked).apply());
        c2.addView(mirrorSwitch);

        downloadDriverBtn = makeAccentButton("自动下载并校验驱动包", "#059669");
        downloadDriverBtn.setOnClickListener(v -> onDownloadDriver());
        c2.addView(downloadDriverBtn);
        root.addView(c2);

        // Card 3: Incoming Ask Prompt
        askCard = makeCard(dark ? Color.parseColor("#1E3A5F") : Color.parseColor("#EFF6FF"));
        askCard.setVisibility(View.GONE);
        askTextView = new TextView(this);
        askTextView.setTextSize(15);
        askTextView.setTextColor(fg);
        askCard.addView(askTextView);
        LinearLayout askBtns = new LinearLayout(this);
        askBtns.setOrientation(LinearLayout.HORIZONTAL);
        askBtns.setPadding(0, 16, 0, 0);
        Button acc = makeAccentButton("接受", "#16A34A");
        Button dec = makeAccentButton("拒绝", "#DC2626");
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.setMargins(8, 0, 8, 0);
        acc.setOnClickListener(v -> replyAsk(true));
        dec.setOnClickListener(v -> replyAsk(false));
        askBtns.addView(acc, half);
        askBtns.addView(dec, half);
        askCard.addView(askBtns);
        root.addView(askCard);

        // Card 4: Nearby Apple Devices & Transfer
        LinearLayout c4 = makeCard(cardBg);
        TextView pTitle = new TextView(this);
        pTitle.setText("附近 Apple 设备（iPhone / iPad / Mac）");
        pTitle.setTextSize(15);
        pTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pTitle.setTextColor(fg);
        c4.addView(pTitle);

        transferInfoView = new TextView(this);
        transferInfoView.setText("开启空桥后自动发现附近设备，接收的图片/文件会自动存入相册与 Download/AirBridge");
        transferInfoView.setTextSize(12);
        transferInfoView.setTextColor(sub);
        transferInfoView.setPadding(0, 6, 0, 12);
        c4.addView(transferInfoView);

        peersListBox = new LinearLayout(this);
        peersListBox.setOrientation(LinearLayout.VERTICAL);
        c4.addView(peersListBox);
        root.addView(c4);

        // Card 5: Community Contribute Driver / Adaptation
        LinearLayout c5 = makeCard(cardBg);
        TextView contribTitle = new TextView(this);
        contribTitle.setText("多机型生态 · 贡献驱动 / 申请适配");
        contribTitle.setTextSize(15);
        contribTitle.setTypeface(Typeface.DEFAULT_BOLD);
        contribTitle.setTextColor(fg);
        c5.addView(contribTitle);

        TextView contribDesc = new TextView(this);
        contribDesc.setText("如果你的机型暂未适配，可一键导出硬件与内核信息到 GitHub 申请适配或提交驱动 PR。");
        contribDesc.setTextSize(12);
        contribDesc.setTextColor(sub);
        contribDesc.setPadding(0, 6, 0, 12);
        c5.addView(contribDesc);

        Button contribBtn = makeAccentButton("导出硬件报告 / 贡献驱动", "#6366F1");
        contribBtn.setOnClickListener(v -> showContributeDialog());
        c5.addView(contribBtn);
        root.addView(c5);

        scroll.addView(root);
        setContentView(scroll);
    }

    private LinearLayout makeCard(int color) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(36, 32, 36, 32);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(28);
        gd.setColor(color);
        card.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, 24);
        card.setLayoutParams(lp);
        return card;
    }

    private Button makeAccentButton(String label, String hexColor) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        GradientDrawable gd = new GradientDrawable();
        gd.setCornerRadius(22);
        gd.setColor(Color.parseColor(hexColor));
        b.setBackground(gd);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 14, 0, 4);
        b.setLayoutParams(lp);
        return b;
    }

    private void refreshEnvironment() {
        exec.execute(() -> {
            probeInfo = DriverManager.probe(this);
            List<DriverManager.DriverEntry> list = DriverManager.loadManifest(this, mirrorSwitch.isChecked());
            matchedDriver = DriverManager.matchDriver(probeInfo, list);
            if (matchedDriver != null) {
                prefs.edit().putString("driver_id", matchedDriver.id).apply();
                driverInstalled = DriverManager.isDriverInstalled(matchedDriver.id);
            } else {
                driverInstalled = false;
            }
            boolean lspActive = ShareSheetHook.isLspActive();
            runOnUiThread(() -> {
                String rootText = probeInfo.rootOk ? ("Root: " + probeInfo.rootProvider) : "Root: 未授权";
                String lspText = lspActive ? "LSPosed 增强: 已激活" : "LSPosed 增强: 未启用(可选)";
                envBadgeView.setText(String.format("机型: %s (%s) · SDK %d\n内核: %s\n无线芯片: %s · %s · %s",
                        probeInfo.model, probeInfo.device, probeInfo.sdk,
                        probeInfo.kernel, probeInfo.chipsetModule, rootText, lspText));
                if (matchedDriver != null) {
                    driverSummaryView.setText(String.format("匹配驱动：%s\n状态：%s",
                            matchedDriver.displayName,
                            driverInstalled ? "已安装并就绪" : "尚未下载（约 " + String.format("%.1f", matchedDriver.sizeBytes / 1e6) + " MB）"));
                    downloadDriverBtn.setText(driverInstalled ? "重新下载 / 校验驱动包" : "下载并安装适配驱动包");
                    downloadDriverBtn.setEnabled(probeInfo.rootOk);
                } else {
                    driverSummaryView.setText("当前无线芯片 (" + probeInfo.chipsetModule + ") 或内核暂未在清单中，请点击下方「贡献驱动 / 申请适配」。");
                    downloadDriverBtn.setEnabled(false);
                }
                updateToggleUi();
            });
        });
    }

    private void updateToggleUi() {
        boolean on = AirBridgeService.isRunning();
        toggleRadioBtn.setText(on ? "关闭空桥并恢复普通 Wi-Fi" : "开启隔空投送 (AirBridge)");
        GradientDrawable gd = (GradientDrawable) toggleRadioBtn.getBackground();
        gd.setColor(Color.parseColor(on ? "#DC2626" : "#2563EB"));
    }

    private void onToggleRadio() {
        String name = deviceNameInput.getText().toString().trim();
        if (!name.isEmpty()) prefs.edit().putString("device_name", name).apply();

        if (AirBridgeService.isRunning()) {
            radioStatusView.setText("正在关闭并恢复普通 Wi-Fi...");
            startService(new Intent(this, AirBridgeService.class).setAction(AirBridgeService.ACTION_STOP));
            return;
        }
        if (!probeInfo.rootOk) {
            Toast.makeText(this, "请先在 KernelSU / Magisk 授予 Root 权限", Toast.LENGTH_LONG).show();
            return;
        }
        if (matchedDriver == null || !driverInstalled) {
            Toast.makeText(this, "请先下载并校验匹配的驱动包", Toast.LENGTH_LONG).show();
            return;
        }
        radioStatusView.setText("正在加载驱动并启动 AWDL 无线电...");
        Intent start = new Intent(this, AirBridgeService.class)
                .setAction(AirBridgeService.ACTION_START)
                .putExtra(AirBridgeService.EXTRA_DRIVER_ID, matchedDriver.id)
                .putExtra(AirBridgeService.EXTRA_DEVICE_NAME, name.isEmpty() ? probeInfo.model : name);
        startForegroundService(start);
        updateToggleUi();
    }

    private void onDownloadDriver() {
        if (matchedDriver == null) return;
        downloadDriverBtn.setEnabled(false);
        exec.execute(() -> {
            RootShell.Result res = DriverManager.downloadAndInstall(
                    this, matchedDriver, mirrorSwitch.isChecked(),
                    msg -> runOnUiThread(() -> driverSummaryView.setText(msg)));
            runOnUiThread(() -> {
                downloadDriverBtn.setEnabled(true);
                if (res.ok()) {
                    driverInstalled = true;
                    driverSummaryView.setText("驱动安装与内核 CRC 校验通过！\n" + res.out);
                    Toast.makeText(this, "驱动已就绪，可以开启隔空投送", Toast.LENGTH_SHORT).show();
                } else {
                    driverSummaryView.setText("安装失败：\n" + res.out);
                }
            });
        });
    }

    private void replyAsk(boolean accept) {
        if (currentAskId < 0) return;
        try {
            JSONObject cmd = new JSONObject();
            cmd.put("op", accept ? "accept" : "decline");
            cmd.put("id", currentAskId);
            AirBridgeService.writeCommand(this, cmd);
            askCard.setVisibility(View.GONE);
        } catch (Exception ignored) {
        }
    }

    private void renderStatus(String json) {
        try {
            JSONObject st = new JSONObject(json);
            String msg = st.optString("message", "");
            if (!msg.isEmpty()) radioStatusView.setText(msg);

            JSONObject req = st.optJSONObject("pendingRequest");
            if (req != null) {
                currentAskId = req.optLong("id", -1);
                String sender = req.optString("sender", "Apple 设备");
                JSONArray files = req.optJSONArray("files");
                String first = (files != null && files.length() > 0) ? files.optString(0) : "文件";
                askTextView.setText("“" + sender + "” 想隔空投送：" + first
                        + (files != null && files.length() > 1 ? " 等 " + files.length() + " 项" : ""));
                askCard.setVisibility(View.VISIBLE);
            } else {
                askCard.setVisibility(View.GONE);
            }

            JSONObject tr = st.optJSONObject("transfer");
            if (tr != null) {
                boolean active = tr.optBoolean("active", false);
                long bytes = tr.optLong("bytes", 0);
                long total = Math.max(1, tr.optLong("total", 1));
                double speed = tr.optDouble("speedMbps", 0.0);
                String dir = "send".equals(tr.optString("direction")) ? "发送" : "接收";
                if (active) {
                    transferInfoView.setText(String.format("正在%s %d%% (%.2f / %.2f MB) · %.2f MB/s",
                            dir, (int) ((bytes * 100) / total), bytes / 1e6, total / 1e6, speed));
                } else if (!tr.isNull("ok")) {
                    transferInfoView.setText(tr.optBoolean("ok")
                            ? String.format("%s完成 · %.2f MB · 平均 %.2f MB/s", dir, bytes / 1e6, speed)
                            : (dir + "未完成：" + tr.optString("error", msg)));
                }
            }

            peersListBox.removeAllViews();
            JSONArray peers = st.optJSONArray("peers");
            if (peers == null || peers.length() == 0) {
                TextView empty = new TextView(this);
                empty.setText("暂未发现苹果设备（请确认 iPhone/Mac 开启「所有人 10 分钟」）");
                empty.setTextSize(13);
                empty.setPadding(0, 8, 0, 8);
                peersListBox.addView(empty);
            } else {
                for (int i = 0; i < peers.length(); i++) {
                    JSONObject p = peers.getJSONObject(i);
                    String inst = p.optString("instance");
                    String name = p.optString("name", "Apple 设备");
                    String model = p.optString("model", "");
                    Button btn = makeAccentButton(
                            (model.isEmpty() ? name : name + " (" + model + ")") + " · 点击选文件发送",
                            "#0284C7");
                    btn.setOnClickListener(v -> {
                        pendingSendTarget = inst;
                        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE)
                                .setType("*/*")
                                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                        startActivityForResult(pick, REQ_PICK_FILES);
                    });
                    peersListBox.addView(btn);
                }
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null && pendingSendTarget != null) {
            List<Uri> uris = new ArrayList<>();
            if (data.getClipData() != null) {
                for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                    uris.add(data.getClipData().getItemAt(i).getUri());
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) return;
            final String target = pendingSendTarget;
            exec.execute(() -> {
                File outbox = new File(getFilesDir(), "outbox");
                outbox.mkdirs();
                File[] old = outbox.listFiles();
                if (old != null) for (File f : old) f.delete();
                JSONArray paths = new JSONArray();
                for (int i = 0; i < uris.size(); i++) {
                    Uri u = uris.get(i);
                    String fname = resolveName(u, "file-" + i);
                    File dst = new File(outbox, fname);
                    try (InputStream in = getContentResolver().openInputStream(u);
                         FileOutputStream fos = new FileOutputStream(dst)) {
                        if (in == null) continue;
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
                        paths.put(dst.getAbsolutePath());
                    } catch (Exception ignored) {
                    }
                }
                if (paths.length() > 0) {
                    try {
                        JSONObject cmd = new JSONObject();
                        cmd.put("op", "send");
                        cmd.put("target", target);
                        cmd.put("paths", paths);
                        AirBridgeService.writeCommand(this, cmd);
                    } catch (Exception ignored) {
                    }
                }
            });
        }
    }

    private String resolveName(Uri u, String fallback) {
        try (Cursor c = getContentResolver().query(u, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) return c.getString(idx).replace('/', '_');
            }
        } catch (Exception ignored) {
        }
        return fallback;
    }

    private void showContributeDialog() {
        String report = DriverManager.buildDiagnosticsReport(probeInfo, ShareSheetHook.isLspActive());
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(48, 24, 48, 12);

        TextView msg = new TextView(this);
        msg.setText(report + "\n两种提交方式：\n1) 免登录一键上传（需填写或内置 Worker 上传地址）\n2) 导出适配包到 Download/AirBridge/，自行拖入 GitHub Issue 提交");
        msg.setTextSize(13);
        box.addView(msg);

        EditText endpointInput = new EditText(this);
        endpointInput.setHint("可选：免登录上传接口 URL (Cloudflare Worker)");
        endpointInput.setText(prefs.getString("upload_endpoint", DriverManager.DEFAULT_UPLOAD_ENDPOINT));
        box.addView(endpointInput);

        new AlertDialog.Builder(this)
                .setTitle("贡献驱动 / 申请新机型适配")
                .setView(box)
                .setPositiveButton("免登录一键上传", (d, w) -> {
                    String ep = endpointInput.getText().toString().trim();
                    prefs.edit().putString("upload_endpoint", ep).apply();
                    if (ep.isEmpty()) {
                        Toast.makeText(this, "尚未配置免登录上传接口，请先导出本地包并提交 Issue", Toast.LENGTH_LONG).show();
                        return;
                    }
                    if (!probeInfo.rootOk) {
                        Toast.makeText(this, "需要 Root 权限才能提取原厂无线模块信息", Toast.LENGTH_LONG).show();
                        return;
                    }
                    Toast.makeText(this, "正在打包并上传...", Toast.LENGTH_SHORT).show();
                    exec.execute(() -> {
                        File cacheTar = new File(getCacheDir(), "airbridge-request-" + probeInfo.device + ".tar.gz");
                        RootShell.Result exp = DriverManager.exportProbeArchive(this, probeInfo, cacheTar.getAbsolutePath());
                        if (!exp.ok() || !cacheTar.exists()) {
                            runOnUiThread(() -> Toast.makeText(this, "打包失败: " + exp.out, Toast.LENGTH_LONG).show());
                            return;
                        }
                        try {
                            String resp = DriverManager.uploadProbeArchive(ep, cacheTar, probeInfo);
                            cacheTar.delete();
                            runOnUiThread(() -> Toast.makeText(this, "上传成功！已自动提交适配申请: " + resp, Toast.LENGTH_LONG).show());
                        } catch (Exception e) {
                            runOnUiThread(() -> Toast.makeText(this, "上传失败: " + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    });
                })
                .setNegativeButton("导出适配包并去提 Issue", (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("AirBridge Hardware Report", report));
                    }
                    String outPath = "/sdcard/Download/AirBridge/airbridge-request-" + probeInfo.device + ".tar.gz";
                    if (probeInfo.rootOk) {
                        exec.execute(() -> {
                            RootShell.Result exp = DriverManager.exportProbeArchive(this, probeInfo, outPath);
                            runOnUiThread(() -> {
                                Toast.makeText(this,
                                        exp.ok() ? "已保存适配包：" + outPath + "（报告已复制）" : ("导出失败：" + exp.out),
                                        Toast.LENGTH_LONG).show();
                                String url = "https://github.com/" + DriverManager.REPO_SLUG + "/issues/new";
                                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                            });
                        });
                    } else {
                        Toast.makeText(this, "硬件报告已复制，请登录 GitHub 粘贴提交", Toast.LENGTH_SHORT).show();
                        String url = "https://github.com/" + DriverManager.REPO_SLUG + "/issues/new";
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
                    }
                })
                .setNeutralButton("取消", null)
                .show();
    }
}

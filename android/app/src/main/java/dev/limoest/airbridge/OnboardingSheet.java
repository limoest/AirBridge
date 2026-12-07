package dev.limoest.airbridge;

import android.Manifest;
import android.app.Dialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import dev.limoest.airbridge.DesignSystem.BrandEmblemView;
import dev.limoest.airbridge.DesignSystem.Palette;
import dev.limoest.airbridge.DesignSystem.VectorIcon;

/**
 * Custom 4-step interactive onboarding sheet with actionable Root, permission, and driver checks.
 */
final class OnboardingSheet {
    interface Host {
        void onRequestPermissions();
        void onProbeRefresh(Runnable doneUi);
        void onDownloadDriver(DriverManager.ProgressListener progress, Runnable doneUi);
        void onOpenContribute();
        DriverManager.ProbeInfo getProbe();
        DriverManager.DriverEntry getMatchedDriver();
        boolean isDriverInstalled();
        boolean isLspActive();
    }

    private static OnboardingSheet activeInstance;

    private final MainActivity act;
    private final SharedPreferences prefs;
    private final Host host;
    private final Dialog dialog;
    private final LinearLayout card;
    private int step = 0;

    private OnboardingSheet(MainActivity act, SharedPreferences prefs, Host host, int startStep) {
        this.act = act;
        this.prefs = prefs;
        this.host = host;
        this.step = startStep;

        Palette p = DesignSystem.palette(act);
        dialog = new Dialog(act);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCancelable(false);
        dialog.setOnDismissListener(d -> {
            if (activeInstance == this) activeInstance = null;
        });

        LinearLayout backdrop = new LinearLayout(act);
        backdrop.setGravity(Gravity.CENTER);
        int pad = DesignSystem.dp(act, 18);
        backdrop.setPadding(pad, pad, pad, pad);

        card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(DesignSystem.roundedCard(
                p.surface, p.divider, Math.max(1, DesignSystem.dp(act, 1) / 2),
                DesignSystem.dp(act, 24)));
        int cp = DesignSystem.dp(act, 22);
        card.setPadding(cp, cp, cp, cp);
        backdrop.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        dialog.setContentView(backdrop);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
        }
        renderStep(false);
    }

    static void show(MainActivity act, SharedPreferences prefs, Host host, int startStep) {
        if (activeInstance != null && activeInstance.dialog.isShowing()) {
            activeInstance.step = startStep;
            activeInstance.renderStep(false);
            return;
        }
        activeInstance = new OnboardingSheet(act, prefs, host, startStep);
        activeInstance.dialog.show();
    }

    static void refreshIfVisible() {
        if (activeInstance != null && activeInstance.dialog.isShowing()) {
            activeInstance.renderStep(false);
        }
    }

    private int dp(int v) {
        return DesignSystem.dp(act, v);
    }

    private void renderStep(boolean animate) {
        Palette p = DesignSystem.palette(act);
        if (animate && DesignSystem.animationsEnabled(act)) {
            card.setAlpha(0f);
            card.setTranslationY(dp(8));
            card.animate().alpha(1f).translationY(0f)
                    .setDuration(200).setInterpolator(DesignSystem.EASE_OUT).start();
        }
        card.removeAllViews();

        LinearLayout top = new LinearLayout(act);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        BrandEmblemView logo = new BrandEmblemView(act, true, p.dark);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(dp(40), dp(40));
        llp.setMarginEnd(dp(12));
        top.addView(logo, llp);

        LinearLayout dots = new LinearLayout(act);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER_VERTICAL);
        for (int i = 0; i < 4; i++) {
            View pill = new View(act);
            boolean cur = (i == step);
            boolean past = (i < step);
            pill.setBackground(DesignSystem.roundedRect(
                    cur ? p.blue : (past ? p.green : p.divider), dp(3)));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    dp(cur ? 24 : 8), dp(6));
            plp.setMarginEnd(dp(6));
            dots.addView(pill, plp);
        }
        top.addView(dots, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView stepLbl = new TextView(act);
        stepLbl.setText((step + 1) + " / 4");
        stepLbl.setFontFeatureSettings("tnum");
        stepLbl.setTextSize(12);
        stepLbl.setTextColor(p.sub);
        top.addView(stepLbl);
        card.addView(top);

        TextView title = new TextView(act);
        title.setTextSize(21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(p.ink);
        title.setPadding(0, dp(16), 0, dp(6));
        card.addView(title);

        TextView desc = new TextView(act);
        desc.setTextSize(14);
        desc.setLineSpacing(0, 1.35f);
        desc.setTextColor(p.sub);
        desc.setPadding(0, 0, 0, dp(12));
        card.addView(desc);

        LinearLayout infoBox = new LinearLayout(act);
        infoBox.setOrientation(LinearLayout.VERTICAL);
        infoBox.setBackground(DesignSystem.roundedRect(p.surfaceElevated, dp(14)));
        infoBox.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.addView(infoBox);

        LinearLayout footer = new LinearLayout(act);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(0, dp(18), 0, 0);

        if (step == 0) {
            DriverManager.ProbeInfo probe = host.getProbe();
            title.setText("授予 Root 与系统权限");
            desc.setText("AirBridge 需要 Root 权限将无线网卡切换至苹果 AWDL 信道，并需要通知与相册权限弹出收件提醒及发送照片。");
            populateStep0Info(infoBox, p);

            if (!probe.rootOk) {
                TextView rootTip = new TextView(act);
                rootTip.setText("KernelSU / Magisk 授权指引：\n1. 若未自动弹出 Root 授权框，请打开「KernelSU 管理器 → 超级用户」找到 AirBridge 并开启开关\n2. 授权后点击下方「申请权限并重检」");
                rootTip.setTextSize(12);
                rootTip.setLineSpacing(0, 1.3f);
                rootTip.setTextColor(p.ink);
                rootTip.setBackground(DesignSystem.roundedRect(p.blueSoft, dp(12)));
                rootTip.setPadding(dp(12), dp(10), dp(12), dp(10));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.setMargins(0, dp(10), 0, 0);
                card.addView(rootTip, rlp);
            }

            LinearLayout actRow = new LinearLayout(act);
            actRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams arlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            arlp.setMargins(0, dp(12), 0, 0);

            TextView checkBtn = makePillButton("申请权限并重检", p.blueSoft, p.blue);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, dp(44), 1f);
            checkBtn.setOnClickListener(v -> {
                host.onRequestPermissions();
                checkBtn.setText("正在检测...");
                host.onProbeRefresh(() -> renderStep(false));
            });
            actRow.addView(checkBtn, clp);

            if (!probe.rootOk) {
                TextView openMgrBtn = makePillButton("打开 Root 管理器", p.surfaceElevated, p.ink);
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, dp(44), 1f);
                olp.setMarginStart(dp(8));
                openMgrBtn.setOnClickListener(v -> openRootOrAppSettings());
                actRow.addView(openMgrBtn, olp);
            }
            card.addView(actRow, arlp);

            TextView skip = makeTextButton("跳过", p.sub);
            skip.setOnClickListener(v -> {
                prefs.edit().putBoolean("onboarded", true).apply();
                dialog.dismiss();
            });
            footer.addView(skip);
            footer.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
            TextView next = makePrimaryButton("下一步", p.blue);
            next.setOnClickListener(v -> {
                step = 1;
                renderStep(true);
            });
            footer.addView(next);
        } else if (step == 1) {
            DriverManager.ProbeInfo probe = host.getProbe();
            DriverManager.DriverEntry matched = host.getMatchedDriver();
            boolean installed = host.isDriverInstalled();
            title.setText("无线驱动检查与安装");
            desc.setText("安装包保持精简，底层 AWDL 驱动按设备芯片与内核精确校验后安装。");

            if (!probe.rootOk) {
                addStatusRow(infoBox, "Root 状态", "未授权（需先授权才能检测无线芯片）", p.red, p);
                addStatusRow(infoBox, "当前机型", probe.model, p.ink, p);

                TextView recheckBtn = makePillButton("已授权，重新检测芯片与驱动", p.blueSoft, p.blue);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
                rlp.setMargins(0, dp(12), 0, 0);
                card.addView(recheckBtn, rlp);
                recheckBtn.setOnClickListener(v -> {
                    recheckBtn.setText("正在检测...");
                    host.onProbeRefresh(() -> renderStep(false));
                });
            } else {
                addStatusRow(infoBox, "当前机型", probe.model + " · " + probe.chipsetModule, p.ink, p);
                addStatusRow(infoBox, "适配驱动",
                        matched != null ? matched.displayName : "暂未适配（可在「关于」提交反馈）", p.ink, p);
                TextView dlState = addStatusRow(infoBox, "安装状态",
                        installed ? "已安装就绪" : (matched != null ? "尚未下载" : "暂未匹配"),
                        installed ? p.green : p.sub, p);

                if (matched != null) {
                    TextView dlBtn = makePillButton(
                            installed ? "重新校验并更新驱动" : "一键下载并校验驱动包",
                            installed ? p.greenSoft : p.blueSoft,
                            installed ? p.green : p.blue);
                    LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
                    dlp.setMargins(0, dp(12), 0, 0);
                    card.addView(dlBtn, dlp);
                    dlBtn.setOnClickListener(v -> {
                        dlBtn.setEnabled(false);
                        dlBtn.setText("正在下载...");
                        host.onDownloadDriver(msg -> act.runOnUiThread(() -> dlState.setText(msg)),
                                () -> renderStep(false));
                    });
                } else {
                    TextView contribBtn = makePillButton("暂未适配 · 去提交适配申请", p.blue, Color.WHITE);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
                    clp.setMargins(0, dp(12), 0, 0);
                    card.addView(contribBtn, clp);
                    contribBtn.setOnClickListener(v -> host.onOpenContribute());

                    TextView recheckBtn = makePillButton("重新检查驱动", p.blueSoft, p.blue);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
                    rlp.setMargins(0, dp(8), 0, 0);
                    card.addView(recheckBtn, rlp);
                    recheckBtn.setOnClickListener(v -> {
                        recheckBtn.setText("正在检查...");
                        host.onProbeRefresh(() -> renderStep(false));
                    });
                }
            }

            TextView prev = makeTextButton("上一步", p.sub);
            prev.setOnClickListener(v -> {
                step = 0;
                renderStep(true);
            });
            footer.addView(prev);
            footer.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
            TextView next = makePrimaryButton("下一步", p.blue);
            next.setOnClickListener(v -> {
                step = 2;
                renderStep(true);
            });
            footer.addView(next);
        } else if (step == 2) {
            boolean lspOk = host.isLspActive();
            title.setText("LSPosed 分享面板增强（可选）");
            desc.setText("想在系统分享界面把 AirBridge 置顶展示，可在 LSPosed 管理器中启用本模块并勾选系统框架后重启。");
            addStatusRow(infoBox, "增强状态", lspOk ? "已激活" : "未启用（不影响正常收发）",
                    lspOk ? p.green : p.sub, p);
            addStatusRow(infoBox, "推荐作用域", "系统框架 · Intent Resolver", p.ink, p);

            TextView prev = makeTextButton("上一步", p.sub);
            prev.setOnClickListener(v -> {
                step = 1;
                renderStep(true);
            });
            footer.addView(prev);
            footer.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
            TextView next = makePrimaryButton("下一步", p.blue);
            next.setOnClickListener(v -> {
                step = 3;
                renderStep(true);
            });
            footer.addView(next);
        } else {
            title.setText("准备好跨生态传输");
            desc.setText("一切准备就绪！开启前请确认以下几个使用细节，传输更稳定。");
            addTipRow(infoBox, VectorIcon.IPHONE, "将 iPhone / Mac 隔空投送设为「所有人 10 分钟」", p);
            addTipRow(infoBox, VectorIcon.HOME, "打开主页或控制中心磁贴的开关即可被 Apple 发现", p);
            addTipRow(infoBox, VectorIcon.SHIELD, "开启期间将接管 Wi-Fi 信道，关闭开关后秒级自动恢复联网", p);

            TextView prev = makeTextButton("上一步", p.sub);
            prev.setOnClickListener(v -> {
                step = 2;
                renderStep(true);
            });
            footer.addView(prev);
            footer.addView(new View(act), new LinearLayout.LayoutParams(0, 1, 1f));
            TextView done = makePrimaryButton("开始使用", p.blue);
            done.setOnClickListener(v -> {
                prefs.edit().putBoolean("onboarded", true).apply();
                dialog.dismiss();
            });
            footer.addView(done);
        }

        card.addView(footer);
    }

    private void openRootOrAppSettings() {
        PackageManager pm = act.getPackageManager();
        String[] pkgs = new String[] {
                "me.weishu.kernelsu",
                "com.rifsxd.ksunext",
                "com.sukisu.ultra",
                "me.bmax.apatch",
                "com.topjohnwu.magisk"
        };
        for (String pkg : pkgs) {
            Intent launch = pm.getLaunchIntentForPackage(pkg);
            if (launch != null) {
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                act.startActivity(launch);
                return;
            }
        }
        Toast.makeText(act, "请手动打开 KernelSU / Magisk 授予 AirBridge Root 权限", Toast.LENGTH_LONG).show();
    }

    private void populateStep0Info(LinearLayout box, Palette p) {
        DriverManager.ProbeInfo probe = host.getProbe();
        boolean notifOk = act.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
        boolean mediaOk = act.checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES)
                == PackageManager.PERMISSION_GRANTED;
        boolean bleOk = act.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
                == PackageManager.PERMISSION_GRANTED;
        addStatusRow(box, "Root 权限",
                probe.rootOk ? ("已授权 · " + probe.rootProvider) : "未授权（请在 KernelSU 中开启）",
                probe.rootOk ? p.green : p.red, p);
        addStatusRow(box, "通知权限", notifOk ? "已允许" : "未允许", notifOk ? p.green : p.sub, p);
        addStatusRow(box, "附近设备", bleOk ? "已允许（支持蓝牙唤醒 Mac）" : "未允许（建议开启以秒扫 Mac）", bleOk ? p.green : p.sub, p);
        addStatusRow(box, "媒体读取", mediaOk ? "已允许" : "未允许（用于发送照片）", mediaOk ? p.green : p.sub, p);
    }

    private TextView addStatusRow(LinearLayout box, String label, String val, int valColor, Palette p) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(4), 0, dp(4));

        TextView l = new TextView(act);
        l.setText(label);
        l.setTextSize(13);
        l.setTextColor(p.sub);
        row.addView(l, new LinearLayout.LayoutParams(dp(74), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView v = new TextView(act);
        v.setText(val);
        v.setTextSize(13);
        v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setTextColor(valColor);
        v.setGravity(Gravity.END);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        box.addView(row);
        return v;
    }

    private void addTipRow(LinearLayout box, int iconType, String text, Palette p) {
        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(5));

        VectorIcon iv = new VectorIcon(act, iconType, p.blue);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(18), dp(18));
        ilp.setMarginEnd(dp(10));
        row.addView(iv, ilp);

        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(p.ink);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(row);
    }

    private TextView makePillButton(String text, int bg, int fg) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setBackground(DesignSystem.roundedRect(bg, dp(12)));
        DesignSystem.attachPressFeedback(tv);
        return tv;
    }

    private TextView makePrimaryButton(String text, int bg) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(22), dp(11), dp(22), dp(11));
        tv.setMinimumHeight(dp(44));
        tv.setBackground(DesignSystem.roundedRect(bg, dp(22)));
        DesignSystem.attachPressFeedback(tv);
        return tv;
    }

    private TextView makeTextButton(String text, int fg) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextSize(14);
        tv.setTextColor(fg);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(12), dp(10), dp(12), dp(10));
        tv.setMinimumHeight(dp(44));
        DesignSystem.attachPressFeedback(tv);
        return tv;
    }
}

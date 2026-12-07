package dev.limoest.airbridge;

import android.Manifest;
import android.animation.ObjectAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import dev.limoest.airbridge.DesignSystem.BrandEmblemView;
import dev.limoest.airbridge.DesignSystem.Palette;
import dev.limoest.airbridge.DesignSystem.SmoothToggle;
import dev.limoest.airbridge.DesignSystem.VectorIcon;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

public class MainActivity extends Activity implements OnboardingSheet.Host {
    private static final int REQ_PICK_FILES = 2001;
    private static final int REQ_PERMS = 2002;

    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private SharedPreferences prefs;
    private Palette pal;

    private DriverManager.ProbeInfo probeInfo = new DriverManager.ProbeInfo();
    private DriverManager.DriverEntry matchedDriver = null;
    private boolean driverInstalled = false;
    private boolean lspActive = false;
    private String pendingSendTarget = null;
    private boolean programmaticToggle = false;
    private int currentTab = 0;

    private ScrollView homeScroll;
    private ScrollView settingsScroll;
    private ScrollView aboutScroll;
    private TextView navTitleView;
    private View statusDot;
    private TextView headerStatusText;
    private LinearLayout headerPill;
    private final VectorIcon[] tabIcons = new VectorIcon[3];
    private final TextView[] tabLabels = new TextView[3];

    // Home views
    private LinearLayout heroCard;
    private BrandEmblemView heroEmblem;
    private SmoothToggle airDropToggle;
    private TextView heroHeadlineView;
    private TextView radioSubtext;
    private LinearLayout askCard;
    private TextView askTextView;
    private long currentAskId = -1;
    private LinearLayout transferCard;
    private TextView transferTitleView;
    private TextView transferMetaView;
    private ProgressBar transferProgressBar;
    private LinearLayout peersListBox;
    private LinearLayout historyListBox;
    private TextView historyClearBtn;
    private int lastProgressTarget = -1;

    // Settings views
    private TextView deviceNameValue;
    private TextView hwModelValueView;
    private TextView hwKernelValueView;
    private TextView hwChipValueView;
    private TextView hwRootValueView;
    private TextView lspValueView;
    private TextView driverValueView;
    private TextView driverActionView;
    private ProgressBar driverProgressBar;

    // About views
    private TextView aboutDeviceSummary;

    private final BroadcastReceiver stateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent.getBooleanExtra("stopped", false)) {
                syncSwitchState(false);
                radioSubtext.setText("普通 Wi-Fi 已恢复正常使用");
                DesignSystem.hideCard(transferCard);
                DesignSystem.hideCard(askCard);
                peersListBox.setTag(null);
                peersListBox.removeAllViews();
                showEmptyPeers(0);
                refreshHistoryList();
                return;
            }
            if (intent.hasExtra("error")) {
                syncSwitchState(false);
                radioSubtext.setText("启动异常：" + intent.getStringExtra("error"));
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
        new File(getFilesDir(), "commands").mkdirs();
        new File(getFilesDir(), "received").mkdirs();
        new File(getFilesDir(), "outbox").mkdirs();
        requestNeededPermissions();
        buildUi();
        hydrateCachedEnvironment();
        refreshEnvironment(null);
        refreshHistoryList();
        if (!prefs.getBoolean("onboarded", false)) {
            OnboardingSheet.show(this, prefs, this, 0);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        registerReceiver(stateReceiver, new IntentFilter(AirBridgeService.BROADCAST_STATE), RECEIVER_NOT_EXPORTED);
        syncSwitchState(AirBridgeService.isRunning());
        String cached = AirBridgeService.getLastStatusJson();
        if (cached != null && !cached.isEmpty()) renderStatus(cached);
        refreshHistoryList();
        if (!probeInfo.rootOk || matchedDriver == null) {
            refreshEnvironment(null);
        } else {
            OnboardingSheet.refreshIfVisible();
        }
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

    @Override
    public void onBackPressed() {
        if (currentTab != 0) {
            switchTab(0);
            return;
        }
        super.onBackPressed();
    }

    private void requestNeededPermissions() {
        List<String> req = new ArrayList<>();
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.BLUETOOTH_ADVERTISE);
        }
        if (checkSelfPermission(Manifest.permission.READ_MEDIA_IMAGES) != PackageManager.PERMISSION_GRANTED) {
            req.add(Manifest.permission.READ_MEDIA_IMAGES);
        }
        if (!req.isEmpty()) {
            requestPermissions(req.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_PERMS) {
            syncSwitchState(AirBridgeService.isRunning());
            OnboardingSheet.refreshIfVisible();
        }
    }

    private void buildUi() {
        LinearLayout shell = new LinearLayout(this);
        shell.setOrientation(LinearLayout.VERTICAL);
        shell.setBackgroundColor(pal.bg);

        // Top App Bar
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(20), dp(14), dp(20), dp(12));

        navTitleView = new TextView(this);
        navTitleView.setText("AirBridge");
        navTitleView.setTextSize(28);
        navTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        navTitleView.setLetterSpacing(-0.02f);
        navTitleView.setTextColor(pal.ink);
        topBar.addView(navTitleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        headerPill = new LinearLayout(this);
        headerPill.setOrientation(LinearLayout.HORIZONTAL);
        headerPill.setGravity(Gravity.CENTER_VERTICAL);
        headerPill.setPadding(dp(10), dp(6), dp(12), dp(6));
        headerPill.setBackground(DesignSystem.roundedRect(pal.surfaceElevated, dp(16)));

        statusDot = new View(this);
        GradientDrawable dotGd = new GradientDrawable();
        dotGd.setShape(GradientDrawable.OVAL);
        dotGd.setColor(pal.muted);
        statusDot.setBackground(dotGd);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dlp.setMarginEnd(dp(6));
        headerPill.addView(statusDot, dlp);

        headerStatusText = new TextView(this);
        headerStatusText.setText("未开启");
        headerStatusText.setTextSize(12);
        headerStatusText.setTypeface(Typeface.DEFAULT_BOLD);
        headerStatusText.setTextColor(pal.sub);
        headerPill.addView(headerStatusText);
        topBar.addView(headerPill);
        shell.addView(topBar);

        // Main Tab Container
        FrameLayout contentFrame = new FrameLayout(this);
        homeScroll = buildHomePage();
        settingsScroll = buildSettingsPage();
        aboutScroll = buildAboutPage();
        contentFrame.addView(homeScroll);
        contentFrame.addView(settingsScroll);
        contentFrame.addView(aboutScroll);
        shell.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Navigation Bar
        View tabTopDiv = new View(this);
        tabTopDiv.setBackgroundColor(pal.divider);
        shell.addView(tabTopDiv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout tabBar = new LinearLayout(this);
        tabBar.setOrientation(LinearLayout.HORIZONTAL);
        tabBar.setBackgroundColor(pal.barBg);
        tabBar.setPadding(dp(8), dp(8), dp(8), dp(8));

        String[] titles = new String[] { "传输", "设置", "关于" };
        int[] iconTypes = new int[] { VectorIcon.HOME, VectorIcon.SETTINGS, VectorIcon.ABOUT };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout tabItem = new LinearLayout(this);
            tabItem.setOrientation(LinearLayout.VERTICAL);
            tabItem.setGravity(Gravity.CENTER);
            tabItem.setMinimumHeight(dp(50));
            tabItem.setPadding(0, dp(4), 0, dp(4));
            DesignSystem.attachPressFeedback(tabItem);
            tabItem.setOnClickListener(v -> switchTab(idx));

            VectorIcon iv = new VectorIcon(this, iconTypes[i], pal.sub);
            tabIcons[i] = iv;
            tabItem.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));

            TextView tv = new TextView(this);
            tv.setText(titles[i]);
            tv.setTextSize(11);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(2), 0, 0);
            tabLabels[i] = tv;
            tabItem.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            tabBar.addView(tabItem, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        shell.addView(tabBar);

        setContentView(shell);
        DesignSystem.applyEdgeToEdge(this, topBar, tabBar, pal);
        switchTab(0);
    }

    private void switchTab(int idx) {
        int prevTab = currentTab;
        currentTab = idx;
        ScrollView[] pages = new ScrollView[] { homeScroll, settingsScroll, aboutScroll };
        String[] headers = new String[] { "AirBridge", "设置", "关于" };
        navTitleView.setText(headers[idx]);
        int slideDir = idx >= prevTab ? 1 : -1;
        for (int i = 0; i < 3; i++) {
            boolean active = (i == idx);
            pages[i].animate().cancel();
            pages[i].setVisibility(active ? View.VISIBLE : View.GONE);
            tabIcons[i].setTint(active ? pal.blue : pal.muted);
            tabLabels[i].setTextColor(active ? pal.blue : pal.muted);
            tabLabels[i].setTypeface(active ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            if (active && DesignSystem.animationsEnabled(this)) {
                pages[i].setAlpha(0.6f);
                pages[i].setTranslationX(prevTab == idx ? 0f : slideDir * dp(14));
                pages[i].animate()
                        .alpha(1f)
                        .translationX(0f)
                        .setDuration(220)
                        .setInterpolator(DesignSystem.EASE_OUT)
                        .start();
                tabIcons[i].setScaleX(0.88f);
                tabIcons[i].setScaleY(0.88f);
                tabIcons[i].animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(200)
                        .setInterpolator(DesignSystem.EASE_SHEET)
                        .start();
            }
        }
        if (idx == 0) refreshHistoryList();
    }

    private ScrollView buildHomePage() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(pal.bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(24));
        DesignSystem.enableLayoutTransition(root);

        // Hero Radio Control Card
        heroCard = new LinearLayout(this);
        heroCard.setOrientation(LinearLayout.HORIZONTAL);
        heroCard.setGravity(Gravity.CENTER_VERTICAL);
        heroCard.setPadding(dp(16), dp(16), dp(14), dp(16));
        heroCard.setBackground(DesignSystem.roundedCard(
                pal.surface, pal.divider, 1, dp(18)));
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.setMargins(0, 0, 0, dp(10));
        heroCard.setLayoutParams(hlp);

        heroEmblem = new BrandEmblemView(this, true, pal.dark);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(dp(50), dp(50));
        elp.setMarginEnd(dp(14));
        heroCard.addView(heroEmblem, elp);

        LinearLayout heroTextCol = new LinearLayout(this);
        heroTextCol.setOrientation(LinearLayout.VERTICAL);
        heroHeadlineView = new TextView(this);
        heroHeadlineView.setText("隔空投送已关闭");
        heroHeadlineView.setTextSize(17);
        heroHeadlineView.setTypeface(Typeface.DEFAULT_BOLD);
        heroHeadlineView.setTextColor(pal.ink);
        heroTextCol.addView(heroHeadlineView);

        radioSubtext = new TextView(this);
        radioSubtext.setText("开启后可与 iPhone、iPad 和 Mac 互传");
        radioSubtext.setTextSize(13);
        radioSubtext.setTextColor(pal.sub);
        radioSubtext.setPadding(0, dp(2), dp(8), 0);
        heroTextCol.addView(radioSubtext);
        heroCard.addView(heroTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        airDropToggle = new SmoothToggle(this, pal.green, pal.divider);
        airDropToggle.setOnChangedListener(isChecked -> {
            if (!programmaticToggle) onToggleRadio(isChecked);
        });
        heroCard.addView(airDropToggle);
        root.addView(heroCard);

        // Incoming Request Card
        askCard = makeGroupedCard();
        askCard.setVisibility(View.GONE);
        askCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        TextView askBadge = new TextView(this);
        askBadge.setText("隔空投送收件请求");
        askBadge.setTextSize(12);
        askBadge.setTypeface(Typeface.DEFAULT_BOLD);
        askBadge.setTextColor(pal.blue);
        askCard.addView(askBadge);

        askTextView = new TextView(this);
        askTextView.setTextSize(16);
        askTextView.setTextColor(pal.ink);
        askTextView.setPadding(0, dp(6), 0, dp(14));
        askCard.addView(askTextView);

        LinearLayout askBtns = new LinearLayout(this);
        askBtns.setOrientation(LinearLayout.HORIZONTAL);
        TextView decBtn = new TextView(this);
        decBtn.setText("拒绝");
        decBtn.setTextSize(14);
        decBtn.setTypeface(Typeface.DEFAULT_BOLD);
        decBtn.setTextColor(pal.red);
        decBtn.setGravity(Gravity.CENTER);
        decBtn.setMinimumHeight(dp(44));
        decBtn.setBackground(DesignSystem.roundedRect(pal.redSoft, dp(12)));
        DesignSystem.attachPressFeedback(decBtn);
        decBtn.setOnClickListener(v -> replyAsk(false));

        TextView accBtn = new TextView(this);
        accBtn.setText("接受");
        accBtn.setTextSize(14);
        accBtn.setTypeface(Typeface.DEFAULT_BOLD);
        accBtn.setTextColor(Color.WHITE);
        accBtn.setGravity(Gravity.CENTER);
        accBtn.setMinimumHeight(dp(44));
        accBtn.setBackground(DesignSystem.roundedRect(pal.blue, dp(12)));
        DesignSystem.attachPressFeedback(accBtn);
        accBtn.setOnClickListener(v -> replyAsk(true));

        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dl.setMarginEnd(dp(10));
        askBtns.addView(decBtn, dl);
        askBtns.addView(accBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        askCard.addView(askBtns);
        root.addView(askCard);

        // Live Transfer Progress Card
        transferCard = makeGroupedCard();
        transferCard.setVisibility(View.GONE);
        transferCard.setPadding(dp(16), dp(14), dp(16), dp(14));

        transferTitleView = new TextView(this);
        transferTitleView.setTextSize(15);
        transferTitleView.setTypeface(Typeface.DEFAULT_BOLD);
        transferTitleView.setTextColor(pal.ink);
        transferCard.addView(transferTitleView);

        transferProgressBar = createPillProgressBar();
        LinearLayout.LayoutParams pbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(7));
        pbLp.setMargins(0, dp(10), 0, dp(8));
        transferCard.addView(transferProgressBar, pbLp);

        transferMetaView = new TextView(this);
        transferMetaView.setTextSize(12);
        transferMetaView.setFontFeatureSettings("tnum");
        transferMetaView.setTextColor(pal.sub);
        transferCard.addView(transferMetaView);
        root.addView(transferCard);

        // Nearby Devices Card
        LinearLayout peersHdr = new LinearLayout(this);
        peersHdr.setOrientation(LinearLayout.HORIZONTAL);
        peersHdr.setGravity(Gravity.CENTER_VERTICAL);
        peersHdr.setPadding(dp(6), dp(16), dp(6), dp(6));
        TextView pTitle = new TextView(this);
        pTitle.setText("附近设备");
        pTitle.setTextSize(13);
        pTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pTitle.setTextColor(pal.sub);
        peersHdr.addView(pTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        final TextView peersRefreshBtn = new TextView(this);
        peersRefreshBtn.setText("刷新");
        peersRefreshBtn.setTextSize(12);
        peersRefreshBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        peersRefreshBtn.setTextColor(pal.blue);
        peersRefreshBtn.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
        peersRefreshBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        DesignSystem.attachPressFeedback(peersRefreshBtn);
        peersRefreshBtn.setOnClickListener(v -> {
            if (!AirBridgeService.isRunning()) {
                Toast.makeText(this, "请先开启隔空投送开关", Toast.LENGTH_SHORT).show();
                return;
            }
            try {
                JSONObject cmd = new JSONObject();
                cmd.put("op", "refresh");
                AirBridgeService.writeCommand(this, cmd);
                startService(new Intent(this, AirBridgeService.class).setAction(AirBridgeService.ACTION_REFRESH_BLE));
                peersRefreshBtn.setText("刷新中...");
                peersRefreshBtn.setEnabled(false);
                peersRefreshBtn.postDelayed(() -> {
                    peersRefreshBtn.setText("刷新");
                    peersRefreshBtn.setEnabled(true);
                }, 1200);
            } catch (Exception ignored) {
            }
        });
        peersHdr.addView(peersRefreshBtn);
        root.addView(peersHdr);

        LinearLayout peersCard = makeGroupedCard();
        peersListBox = new LinearLayout(this);
        peersListBox.setOrientation(LinearLayout.VERTICAL);
        peersCard.addView(peersListBox);
        showEmptyPeers(0);
        root.addView(peersCard);

        // Transfer History Card
        LinearLayout histHdr = new LinearLayout(this);
        histHdr.setOrientation(LinearLayout.HORIZONTAL);
        histHdr.setGravity(Gravity.CENTER_VERTICAL);
        histHdr.setPadding(dp(6), dp(16), dp(6), dp(6));
        TextView hTitle = new TextView(this);
        hTitle.setText("最近传输");
        hTitle.setTextSize(13);
        hTitle.setTypeface(Typeface.DEFAULT_BOLD);
        hTitle.setTextColor(pal.sub);
        histHdr.addView(hTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        historyClearBtn = new TextView(this);
        historyClearBtn.setText("清空记录");
        historyClearBtn.setTextSize(12);
        historyClearBtn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        historyClearBtn.setTextColor(pal.blue);
        historyClearBtn.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
        historyClearBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        DesignSystem.attachPressFeedback(historyClearBtn);
        historyClearBtn.setOnClickListener(v -> {
            TransferHistory.clear(this);
            refreshHistoryList();
        });
        histHdr.addView(historyClearBtn);
        root.addView(histHdr);

        LinearLayout histCard = makeGroupedCard();
        historyListBox = new LinearLayout(this);
        historyListBox.setOrientation(LinearLayout.VERTICAL);
        histCard.addView(historyListBox);
        root.addView(histCard);

        sv.addView(root);
        return sv;
    }

    private ProgressBar createPillProgressBar() {
        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(100);
        GradientDrawable track = DesignSystem.roundedRect(pal.surfaceElevated, dp(4));
        GradientDrawable fill = DesignSystem.roundedRect(pal.blue, dp(4));
        ClipDrawable clip = new ClipDrawable(fill, Gravity.START, ClipDrawable.HORIZONTAL);
        LayerDrawable layer = new LayerDrawable(new android.graphics.drawable.Drawable[] { track, clip });
        layer.setId(0, android.R.id.background);
        layer.setId(1, android.R.id.progress);
        pb.setProgressDrawable(layer);
        return pb;
    }

    private ScrollView buildSettingsPage() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(pal.bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(4), dp(16), dp(24));
        DesignSystem.enableLayoutTransition(root);

        addSectionLabel(root, "设备身份");
        LinearLayout genCard = makeGroupedCard();
        LinearLayout nameRow = makeRow(true);
        nameRow.setMinimumHeight(dp(56));
        nameRow.addView(makeRowTitle("本机显示名称", pal.ink),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        deviceNameValue = new TextView(this);
        deviceNameValue.setText(DesignSystem.resolveDeviceName(this, prefs));
        deviceNameValue.setTextSize(16);
        deviceNameValue.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        deviceNameValue.setTextColor(pal.ink);
        nameRow.addView(deviceNameValue);
        nameRow.addView(makeRowChevron());
        nameRow.setOnClickListener(v -> showRenameDialog());
        genCard.addView(nameRow);
        addDivider(genCard);
        LinearLayout idleRow = makeRow(false);
        LinearLayout idleInfo = new LinearLayout(this);
        idleInfo.setOrientation(LinearLayout.VERTICAL);
        idleInfo.addView(makeRowTitle("无操作 5 分钟自动关闭", pal.ink));
        TextView idleSub = new TextView(this);
        idleSub.setText("空闲超时后自动关闭隔空投送并恢复 Wi-Fi");
        idleSub.setTextSize(12);
        idleSub.setTextColor(pal.sub);
        idleInfo.addView(idleSub);
        idleRow.addView(idleInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        SmoothToggle autoStopToggle = new SmoothToggle(this, pal.blue, pal.divider);
        autoStopToggle.setChecked(prefs.getBoolean("auto_stop_idle", true), false);
        autoStopToggle.setOnChangedListener(c -> prefs.edit().putBoolean("auto_stop_idle", c).apply());
        idleRow.addView(autoStopToggle);
        genCard.addView(idleRow);
        root.addView(genCard);

        addSectionLabel(root, "硬件与运行环境");
        LinearLayout hwCard = makeGroupedCard();
        hwModelValueView = addInfoRow(hwCard, "设备型号", "检测中...");
        addDivider(hwCard);
        hwKernelValueView = addInfoRow(hwCard, "内核版本", "检测中...");
        addDivider(hwCard);
        hwChipValueView = addInfoRow(hwCard, "无线芯片", "检测中...");
        addDivider(hwCard);
        hwRootValueView = addInfoRow(hwCard, "Root 权限", "检测中...");
        addDivider(hwCard);
        lspValueView = addInfoRow(hwCard, "LSPosed 增强", "检测中...");
        root.addView(hwCard);

        addSectionLabel(root, "底层驱动");
        LinearLayout drvCard = makeGroupedCard();
        DesignSystem.enableLayoutTransition(drvCard);
        LinearLayout drvRow = makeRow(true);
        drvRow.addView(makeRowTitle("底层驱动包", pal.ink),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        driverValueView = new TextView(this);
        driverValueView.setText("检查中");
        driverValueView.setTextSize(13);
        driverValueView.setTextColor(pal.sub);
        driverActionView = new TextView(this);
        driverActionView.setText("");
        driverActionView.setTextSize(13);
        driverActionView.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        driverActionView.setTextColor(pal.blue);
        driverActionView.setPadding(dp(10), dp(4), dp(4), dp(4));
        drvRow.addView(driverValueView);
        drvRow.addView(driverActionView);
        drvRow.setOnClickListener(v -> onDownloadDriverAction(null));
        drvCard.addView(drvRow);

        driverProgressBar = createPillProgressBar();
        driverProgressBar.setVisibility(View.GONE);
        LinearLayout.LayoutParams dpbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(6));
        dpbLp.setMargins(dp(16), 0, dp(16), dp(14));
        drvCard.addView(driverProgressBar, dpbLp);
        root.addView(drvCard);

        sv.addView(root);
        return sv;
    }

    private ScrollView buildAboutPage() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(pal.bg);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(8), dp(16), dp(24));

        // Brand Showcase Card
        LinearLayout brandCard = makeGroupedCard();
        brandCard.setGravity(Gravity.CENTER_HORIZONTAL);
        brandCard.setPadding(dp(20), dp(24), dp(20), dp(22));

        BrandEmblemView emblem = new BrandEmblemView(this, true, pal.dark);
        brandCard.addView(emblem, new LinearLayout.LayoutParams(dp(72), dp(72)));

        TextView appTitle = new TextView(this);
        appTitle.setText("AirBridge");
        appTitle.setTextSize(22);
        appTitle.setTypeface(Typeface.DEFAULT_BOLD);
        appTitle.setTextColor(pal.ink);
        appTitle.setGravity(Gravity.CENTER);
        appTitle.setPadding(0, dp(10), 0, dp(2));
        brandCard.addView(appTitle);

        TextView appSub = new TextView(this);
        appSub.setText("版本 " + DriverManager.currentVersionName(this) + " · AOSP 原生跨生态隔空投送");
        appSub.setFontFeatureSettings("tnum");
        appSub.setTextSize(13);
        appSub.setTextColor(pal.sub);
        appSub.setGravity(Gravity.CENTER);
        brandCard.addView(appSub);

        aboutDeviceSummary = new TextView(this);
        aboutDeviceSummary.setText("正在检测运行环境...");
        aboutDeviceSummary.setTextSize(12);
        aboutDeviceSummary.setTextColor(pal.blue);
        aboutDeviceSummary.setGravity(Gravity.CENTER);
        aboutDeviceSummary.setPadding(dp(12), dp(5), dp(12), dp(5));
        aboutDeviceSummary.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(0, dp(12), 0, 0);
        brandCard.addView(aboutDeviceSummary, slp);
        root.addView(brandCard);

        addSectionLabel(root, "关于作者");
        LinearLayout authorCard = makeGroupedCard();
        LinearLayout authorRow = makeRow(true);
        android.widget.ImageView avatar = new android.widget.ImageView(this);
        avatar.setImageResource(R.drawable.avatar_author);
        avatar.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
        avatar.setClipToOutline(true);
        avatar.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override
            public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(44), dp(44));
        avLp.setMarginEnd(dp(12));
        authorRow.addView(avatar, avLp);

        LinearLayout authorInfo = new LinearLayout(this);
        authorInfo.setOrientation(LinearLayout.VERTICAL);
        TextView authorName = new TextView(this);
        authorName.setText("limoest");
        authorName.setTextSize(16);
        authorName.setTypeface(Typeface.DEFAULT_BOLD);
        authorName.setTextColor(pal.ink);
        authorInfo.addView(authorName);

        TextView authorBio = new TextView(this);
        authorBio.setText("@limoest · AirBridge 作者");
        authorBio.setTextSize(12);
        authorBio.setTextColor(pal.sub);
        authorInfo.addView(authorBio);
        authorRow.addView(authorInfo, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        authorRow.addView(makeRowChevron());
        authorRow.setOnClickListener(v -> startActivity(new Intent(Intent.ACTION_VIEW,
                Uri.parse("https://github.com/limoest"))));
        authorCard.addView(authorRow);
        root.addView(authorCard);

        addSectionLabel(root, "帮助与支持");
        LinearLayout actCard = makeGroupedCard();

        actCard.addView(makeActionRow(VectorIcon.DOWNLOAD, "检查更新",
                v -> showCheckUpdateDialog()));
        addDivider(actCard);
        actCard.addView(makeActionRow(VectorIcon.GUIDE, "重新查看首次使用引导",
                v -> OnboardingSheet.show(this, prefs, this, 0)));
        addDivider(actCard);
        actCard.addView(makeActionRow(VectorIcon.SHIELD, "申请适配新机型",
                v -> showContributeDialog()));
        addDivider(actCard);
        actCard.addView(makeActionRow(VectorIcon.UPLOAD, "发布地址",
                v -> startActivity(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://github.com/" + DriverManager.REPO_SLUG)))));
        root.addView(actCard);

        TextView foot = new TextView(this);
        foot.setText("收到的照片和视频会自动存入系统相册（Pictures/AirBridge、Movies/AirBridge），其它文件存放在 Download/AirBridge");
        foot.setTextSize(12);
        foot.setLineSpacing(0, 1.3f);
        foot.setTextColor(pal.sub);
        foot.setGravity(Gravity.CENTER);
        foot.setPadding(dp(8), dp(14), dp(8), dp(12));
        root.addView(foot);

        sv.addView(root);
        return sv;
    }

    private LinearLayout makeActionRow(int iconType, String label, View.OnClickListener click) {
        LinearLayout row = makeRow(true);
        VectorIcon iv = new VectorIcon(this, iconType, pal.blue);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(20), dp(20));
        ilp.setMarginEnd(dp(12));
        row.addView(iv, ilp);
        row.addView(makeRowTitle(label, pal.ink),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(makeRowChevron());
        row.setOnClickListener(click);
        return row;
    }

    private VectorIcon makeRowChevron() {
        VectorIcon chev = new VectorIcon(this, VectorIcon.CHEVRON, pal.muted);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(16), dp(16));
        lp.setMarginStart(dp(6));
        chev.setLayoutParams(lp);
        return chev;
    }

    private void addSectionLabel(LinearLayout parent, String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(pal.sub);
        tv.setPadding(dp(6), dp(16), dp(6), dp(6));
        parent.addView(tv);
    }

    private LinearLayout makeGroupedCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(DesignSystem.roundedCard(pal.surface, pal.divider, 1, dp(16)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, 0, 0, dp(6));
        card.setLayoutParams(lp);
        return card;
    }

    private LinearLayout makeRow(boolean clickable) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(50));
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        if (clickable) {
            row.setClickable(true);
            DesignSystem.attachPressFeedback(row);
        }
        return row;
    }

    private TextView makeRowTitle(String text, int color) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(15);
        tv.setTextColor(color);
        return tv;
    }

    private TextView addInfoRow(LinearLayout card, String label, String val) {
        LinearLayout row = makeRow(false);
        row.addView(makeRowTitle(label, pal.ink),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView v = new TextView(this);
        v.setText(val);
        v.setTextSize(13);
        v.setTextColor(pal.sub);
        v.setGravity(Gravity.END);
        v.setPadding(dp(12), 0, 0, 0);
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(row);
        return v;
    }

    private void addDivider(LinearLayout card) {
        View d = new View(this);
        d.setBackgroundColor(pal.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.setMarginStart(dp(16));
        card.addView(d, lp);
    }

    private void showEmptyPeers(int rawCount) {
        peersListBox.removeAllViews();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(18), dp(22), dp(18), dp(22));

        VectorIcon icon = new VectorIcon(this, VectorIcon.APPLE_OTHER, pal.muted);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(26), dp(26));
        ilp.setMargins(0, 0, 0, dp(8));
        box.addView(icon, ilp);

        TextView empty = new TextView(this);
        empty.setText(rawCount > 0
                ? ("已感知周围 " + rawCount + " 台 Apple 无线设备，等待对方打开隔空投送接收")
                : "暂未发现附近可发送的 Apple 设备");
        empty.setTextSize(14);
        empty.setTypeface(Typeface.DEFAULT_BOLD);
        empty.setTextColor(rawCount > 0 ? pal.blue : pal.sub);
        empty.setGravity(Gravity.CENTER);
        box.addView(empty);

        TextView hint = new TextView(this);
        hint.setText("请将 iPhone 或 Mac 的隔空投送设为「所有人 10 分钟」");
        hint.setTextSize(12);
        hint.setTextColor(pal.muted);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(4), 0, 0);
        box.addView(hint);

        peersListBox.addView(box);
    }

    private void refreshHistoryList() {
        if (historyListBox == null) return;
        List<TransferHistory.Record> list = TransferHistory.list(this);
        StringBuilder hsig = new StringBuilder();
        hsig.append(pal.dark ? '1' : '0').append(':').append(list.size()).append(':');
        int limit = Math.min(list.size(), 15);
        for (int i = 0; i < limit; i++) {
            TransferHistory.Record r = list.get(i);
            hsig.append(r.timestamp).append('|').append(r.direction).append('|')
                    .append(r.ok ? '1' : '0').append('|').append(r.uri != null ? r.uri : "").append(';');
        }
        String newSig = hsig.toString();
        if (newSig.equals(historyListBox.getTag())) {
            return;
        }
        historyListBox.setTag(newSig);
        historyListBox.removeAllViews();
        historyClearBtn.setVisibility(list.isEmpty() ? View.GONE : View.VISIBLE);
        if (list.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("暂无传输记录");
            empty.setTextSize(13);
            empty.setTextColor(pal.muted);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(16), dp(20), dp(16), dp(20));
            historyListBox.addView(empty);
            return;
        }
        for (int i = 0; i < limit; i++) {
            TransferHistory.Record r = list.get(i);
            if (i > 0) addDivider(historyListBox);
            boolean isSend = "send".equals(r.direction);
            boolean canOpen = r.ok;
            LinearLayout row = makeRow(canOpen);

            FrameLayout badgeWrap = new FrameLayout(this);
            badgeWrap.setBackground(DesignSystem.roundedRect(isSend ? pal.blueSoft : pal.greenSoft, dp(12)));
            VectorIcon dirIcon = new VectorIcon(this,
                    isSend ? VectorIcon.UPLOAD : VectorIcon.DOWNLOAD,
                    isSend ? pal.blue : pal.green);
            FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER);
            badgeWrap.addView(dirIcon, dlp);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(dp(36), dp(36));
            blp.setMarginEnd(dp(12));
            row.addView(badgeWrap, blp);

            LinearLayout left = new LinearLayout(this);
            left.setOrientation(LinearLayout.VERTICAL);
            TextView t = new TextView(this);
            t.setText((isSend ? "发送至 " : "接收自 ") + r.peerName);
            t.setTextSize(15);
            t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            t.setTextColor(pal.ink);
            t.setMaxLines(1);
            t.setEllipsize(android.text.TextUtils.TruncateAt.END);
            left.addView(t);

            String sz = r.bytes >= 1_000_000
                    ? String.format("%.2f MB", r.bytes / 1e6)
                    : String.format("%.1f KB", r.bytes / 1e3);
            TextView subTv = new TextView(this);
            subTv.setFontFeatureSettings("tnum");
            subTv.setText(r.label + " · " + (r.bytes > 0 ? sz + String.format(" · %.1f MB/s", r.speedMbps) : r.error));
            subTv.setTextSize(12);
            subTv.setTextColor(pal.sub);
            subTv.setMaxLines(1);
            subTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(2);
            left.addView(subTv, slp);
            row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            LinearLayout right = new LinearLayout(this);
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            TextView stTv = new TextView(this);
            stTv.setText(r.ok ? "已完成" : "失败");
            stTv.setTextSize(12);
            stTv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            stTv.setTextColor(r.ok ? pal.green : pal.red);
            stTv.setGravity(Gravity.END);
            stTv.setIncludeFontPadding(false);
            right.addView(stTv);
            TextView tmTv = new TextView(this);
            tmTv.setFontFeatureSettings("tnum");
            tmTv.setText(r.timeText());
            tmTv.setTextSize(11);
            tmTv.setTextColor(pal.muted);
            tmTv.setGravity(Gravity.END);
            tmTv.setIncludeFontPadding(false);
            LinearLayout.LayoutParams tmlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tmlp.topMargin = dp(3);
            right.addView(tmTv, tmlp);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rlp.setMarginStart(dp(12));
            row.addView(right, rlp);

            if (canOpen) {
                DesignSystem.attachPressFeedback(row);
                row.setOnClickListener(v -> openHistoryRecord(r));
            }

            historyListBox.addView(row);
        }
    }

    private void openHistoryRecord(TransferHistory.Record r) {
        try {
            Uri uri = (r.uri != null && !r.uri.isEmpty()) ? Uri.parse(r.uri) : null;
            String mime = (r.mime != null && !r.mime.isEmpty()) ? r.mime : null;
            if (uri == null && r.label != null && !r.label.isEmpty()) {
                uri = findMediaUriByName(r.label);
            }
            if (uri == null) {
                Toast.makeText(this, "未找到该文件，可能已被移动或删除", Toast.LENGTH_SHORT).show();
                return;
            }
            if (mime == null) {
                mime = getContentResolver().getType(uri);
            }
            if (mime == null || mime.isEmpty()) {
                mime = "*/*";
            }
            Intent view = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, mime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(view);
        } catch (Exception e) {
            Toast.makeText(this, "没有可用于打开此文件的应用", Toast.LENGTH_SHORT).show();
        }
    }

    private Uri findMediaUriByName(String displayName) {
        Uri[] tables = new Uri[]{
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI
        };
        String[] proj = new String[]{android.provider.MediaStore.MediaColumns._ID};
        String sel = android.provider.MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        String[] args = new String[]{displayName};
        for (Uri table : tables) {
            try (android.database.Cursor c = getContentResolver().query(
                    table, proj, sel, args,
                    android.provider.MediaStore.MediaColumns.DATE_ADDED + " DESC")) {
                if (c != null && c.moveToFirst()) {
                    long id = c.getLong(0);
                    return android.content.ContentUris.withAppendedId(table, id);
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private void syncSwitchState(boolean on) {
        programmaticToggle = true;
        airDropToggle.setChecked(on, true);
        programmaticToggle = false;
        heroEmblem.setPulsing(on);

        boolean notifOk = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED;
        boolean lacksRoot = !probeInfo.rootOk;
        boolean lacksPerms = lacksRoot || !notifOk;

        if (!on && lacksPerms) {
            heroHeadlineView.setText("权限不足");
            heroCard.setBackground(DesignSystem.roundedCard(
                    pal.surface, pal.red, 1, dp(18)));
            radioSubtext.setText(lacksRoot
                    ? "缺少 Root 权限，请在 KernelSU / Magisk 中授权 AirBridge"
                    : "缺少通知权限，请在系统设置中允许发送通知");
            radioSubtext.setTextColor(pal.red);
            GradientDrawable dotGd = (GradientDrawable) statusDot.getBackground();
            dotGd.setColor(pal.red);
            headerStatusText.setText("权限不足");
            headerStatusText.setTextColor(pal.red);
            headerPill.setBackground(DesignSystem.roundedRect(pal.redSoft, dp(16)));
            return;
        }

        heroHeadlineView.setText(on ? "隔空投送已开启" : "隔空投送已关闭");
        heroCard.setBackground(DesignSystem.roundedCard(
                on ? pal.heroTint : pal.surface,
                on ? pal.heroStroke : pal.divider, 1, dp(18)));
        radioSubtext.setTextColor(pal.sub);
        CharSequence subCur = radioSubtext.getText();
        if (!on && subCur != null && (subCur.toString().startsWith("缺少 Root 权限")
                || subCur.toString().startsWith("缺少通知权限"))) {
            radioSubtext.setText("开启后可与 iPhone、iPad 和 Mac 互传");
        }
        GradientDrawable dotGd = (GradientDrawable) statusDot.getBackground();
        dotGd.setColor(on ? pal.green : pal.muted);
        headerStatusText.setText(on ? "可被所有人发现" : "未开启");
        headerStatusText.setTextColor(on ? pal.green : pal.sub);
        headerPill.setBackground(DesignSystem.roundedRect(
                on ? pal.greenSoft : pal.surfaceElevated, dp(16)));
    }

    // --- OnboardingSheet.Host implementation ---

    @Override
    public void onRequestPermissions() {
        requestNeededPermissions();
    }

    @Override
    public void onProbeRefresh(Runnable doneUi) {
        refreshEnvironment(doneUi);
    }

    @Override
    public void onDownloadDriver(DriverManager.ProgressListener progress, Runnable doneUi) {
        onDownloadDriverAction(msg -> {
            if (progress != null) progress.onProgress(msg);
            if (doneUi != null && ("驱动校验通过，已安装就绪！".equals(msg) || msg.startsWith("安装失败"))) {
                runOnUiThread(doneUi);
            }
        });
    }

    @Override
    public void onOpenContribute() {
        showContributeDialog();
    }

    @Override
    public DriverManager.ProbeInfo getProbe() {
        return probeInfo;
    }

    @Override
    public DriverManager.DriverEntry getMatchedDriver() {
        return matchedDriver;
    }

    @Override
    public boolean isDriverInstalled() {
        return driverInstalled;
    }

    @Override
    public boolean isLspActive() {
        return lspActive;
    }

    private void hydrateCachedEnvironment() {
        String cachedDrvId = prefs.getString("driver_id", "");
        boolean cachedInstalled = prefs.getBoolean("cached_driver_installed", false);
        boolean cachedRoot = prefs.getBoolean("cached_root_ok", false);
        if (!cachedDrvId.isEmpty() && cachedInstalled && cachedRoot) {
            probeInfo.rootOk = true;
            probeInfo.rootProvider = prefs.getString("cached_root_provider", "KernelSU");
            probeInfo.model = prefs.getString("cached_model", android.os.Build.MODEL);
            probeInfo.device = prefs.getString("cached_device", android.os.Build.DEVICE);
            probeInfo.sdk = android.os.Build.VERSION.SDK_INT;
            probeInfo.kernel = prefs.getString("cached_kernel", System.getProperty("os.version", ""));
            probeInfo.chipsetModule = prefs.getString("cached_chip", "qca_cld3_kiwi_v2");
            DriverManager.DriverEntry e = new DriverManager.DriverEntry();
            e.id = cachedDrvId;
            matchedDriver = e;
            driverInstalled = true;
            lspActive = prefs.getBoolean("cached_lsp", false);
            applyEnvironmentUi();
        }
    }

    private void refreshEnvironment(Runnable afterUi) {
        exec.execute(() -> {
            probeInfo = DriverManager.probe(this);
            // Instant 0ms local manifest check so installed drivers never wait on HTTP mirrors
            List<DriverManager.DriverEntry> localList = DriverManager.loadLocalManifest(this);
            matchedDriver = DriverManager.matchDriver(probeInfo, localList);
            if (matchedDriver != null) {
                prefs.edit().putString("driver_id", matchedDriver.id).apply();
                driverInstalled = DriverManager.isDriverInstalled(matchedDriver.id);
            } else {
                driverInstalled = false;
            }
            lspActive = LspStatus.isLspActive() || probeInfo.lspHookLogged;
            runOnUiThread(() -> {
                applyEnvironmentUi();
                if (afterUi != null) afterUi.run();
            });

            // Only hit remote manifest silently if unmatched or cache older than 6 hours
            long now = System.currentTimeMillis();
            long lastFetch = prefs.getLong("last_manifest_fetch", 0);
            if (!driverInstalled || now - lastFetch > 6L * 3600_000L) {
                new Thread(() -> {
                    List<DriverManager.DriverEntry> remoteList = DriverManager.loadManifest(this, true);
                    DriverManager.DriverEntry remoteMatch = DriverManager.matchDriver(probeInfo, remoteList);
                    prefs.edit().putLong("last_manifest_fetch", System.currentTimeMillis()).apply();
                    if (remoteMatch != null) {
                        matchedDriver = remoteMatch;
                        prefs.edit().putString("driver_id", remoteMatch.id).apply();
                        driverInstalled = DriverManager.isDriverInstalled(remoteMatch.id);
                        runOnUiThread(this::applyEnvironmentUi);
                    }
                }, "airbridge-manifest-sync").start();
            }
        });
    }

    private void applyEnvironmentUi() {
        String savedName = DesignSystem.resolveDeviceName(this, prefs);
        deviceNameValue.setText(savedName);

        String shortKernel = probeInfo.kernel.split("-g")[0];
        hwModelValueView.setText(probeInfo.model + " (" + probeInfo.device + ")");
        hwKernelValueView.setText(shortKernel);
        hwChipValueView.setText(probeInfo.chipsetModule);
        hwRootValueView.setText(probeInfo.rootOk ? ("已授权 · " + probeInfo.rootProvider) : "未授权");
        hwRootValueView.setTextColor(probeInfo.rootOk ? pal.green : pal.red);
        aboutDeviceSummary.setText(probeInfo.model + " · Android SDK " + probeInfo.sdk);

        lspValueView.setText(lspActive ? "已启用" : "未激活");
        lspValueView.setTextColor(lspActive ? pal.green : pal.sub);

        if (!probeInfo.rootOk) {
            driverValueView.setText("待 Root 授权");
            driverValueView.setTextColor(pal.red);
            driverActionView.setText("重检");
        } else if (matchedDriver != null) {
            driverValueView.setText(driverInstalled ? "已就绪" : "未下载");
            driverValueView.setTextColor(driverInstalled ? pal.green : pal.sub);
            driverActionView.setText(driverInstalled ? "更新" : "下载");
        } else {
            driverValueView.setText("暂未适配");
            driverValueView.setTextColor(pal.sub);
            driverActionView.setText("去适配");
        }
        OnboardingSheet.refreshIfVisible();
        prefs.edit()
                .putBoolean("cached_root_ok", probeInfo.rootOk)
                .putString("cached_root_provider", probeInfo.rootProvider)
                .putString("cached_model", probeInfo.model)
                .putString("cached_device", probeInfo.device)
                .putString("cached_kernel", probeInfo.kernel)
                .putString("cached_chip", probeInfo.chipsetModule)
                .putBoolean("cached_driver_installed", matchedDriver != null && driverInstalled)
                .putBoolean("cached_lsp", lspActive)
                .apply();
        syncSwitchState(AirBridgeService.isRunning());
    }

    private void onToggleRadio(boolean enable) {
        if (!enable) {
            radioSubtext.setText("正在关闭并恢复普通 Wi-Fi...");
            startService(new Intent(this, AirBridgeService.class).setAction(AirBridgeService.ACTION_STOP));
            return;
        }
        if (!probeInfo.rootOk) {
            syncSwitchState(false);
            Toast.makeText(this, "请先在 KernelSU / Magisk 授予 Root 权限", Toast.LENGTH_LONG).show();
            return;
        }
        if (matchedDriver == null || !driverInstalled) {
            syncSwitchState(false);
            switchTab(1);
            Toast.makeText(this, "请先在设置中下载并校验底层驱动包", Toast.LENGTH_LONG).show();
            return;
        }
        String devName = DesignSystem.resolveDeviceName(this, prefs);
        radioSubtext.setText("正在加载无线驱动并广播 AWDL...");
        headerStatusText.setText("正在开启...");
        Intent start = new Intent(this, AirBridgeService.class)
                .setAction(AirBridgeService.ACTION_START)
                .putExtra(AirBridgeService.EXTRA_DRIVER_ID, matchedDriver.id)
                .putExtra(AirBridgeService.EXTRA_DEVICE_NAME, devName);
        startForegroundService(start);
    }

    private void onDownloadDriverAction(DriverManager.ProgressListener extraCb) {
        if (!probeInfo.rootOk) {
            refreshEnvironment(null);
            Toast.makeText(this, "请先在 KernelSU / Magisk 中授予 Root 权限", Toast.LENGTH_LONG).show();
            return;
        }
        if (matchedDriver == null) {
            showContributeDialog();
            return;
        }
        driverActionView.setEnabled(false);
        driverProgressBar.setVisibility(View.VISIBLE);
        driverProgressBar.setProgress(10);
        driverValueView.setText("正在检查更新...");
        exec.execute(() -> {
            List<DriverManager.DriverEntry> remoteList = DriverManager.loadManifest(this, true);
            DriverManager.DriverEntry remoteMatch = DriverManager.matchDriver(probeInfo, remoteList);
            if (remoteMatch != null) {
                matchedDriver = remoteMatch;
                prefs.edit().putString("driver_id", remoteMatch.id).apply();
            }
            RootShell.Result res = DriverManager.downloadAndInstall(
                    this, matchedDriver, true,
                    msg -> {
                        runOnUiThread(() -> {
                            driverValueView.setText(msg);
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)%").matcher(msg);
                            if (m.find()) {
                                try {
                                    int pct = Math.max(10, Math.min(99, Integer.parseInt(m.group(1))));
                                    driverProgressBar.setProgress(pct, true);
                                } catch (Exception ignored) {}
                            }
                        });
                        if (extraCb != null) extraCb.onProgress(msg);
                    });
            runOnUiThread(() -> {
                driverActionView.setEnabled(true);
                if (res.ok()) {
                    driverProgressBar.setProgress(100, true);
                    driverProgressBar.postDelayed(() -> driverProgressBar.setVisibility(View.GONE), 450);
                    driverInstalled = true;
                    driverValueView.setText("已就绪");
                    driverValueView.setTextColor(pal.green);
                    driverActionView.setText("更新");
                    if (extraCb != null) extraCb.onProgress("驱动校验通过，已安装就绪！");
                    Toast.makeText(this, "驱动校验通过，可以开启隔空投送", Toast.LENGTH_SHORT).show();
                } else {
                    driverProgressBar.setVisibility(View.GONE);
                    driverValueView.setText("失败");
                    driverValueView.setTextColor(pal.red);
                    if (extraCb != null) extraCb.onProgress("安装失败：" + res.out);
                    Toast.makeText(this, "安装失败：" + res.out, Toast.LENGTH_LONG).show();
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
            boolean ok = AirBridgeService.writeCommand(this, cmd);
            if (!ok) {
                Toast.makeText(this, "指令写入失败，请重试", Toast.LENGTH_SHORT).show();
                return;
            }
            DesignSystem.hideCard(askCard);
            currentAskId = -1;
            radioSubtext.setText(accept ? "已接受，正在接收..." : "已拒绝本次接收");
        } catch (Exception ignored) {
        }
    }

    private void renderStatus(String json) {
        try {
            JSONObject st = new JSONObject(json);
            String msg = st.optString("message", "");
            if (!msg.isEmpty()) radioSubtext.setText(msg);
            syncSwitchState(true);

            JSONObject req = st.optJSONObject("pendingRequest");
            if (req != null) {
                currentAskId = req.optLong("id", -1);
                String sender = req.optString("sender", "Apple 设备");
                JSONArray files = req.optJSONArray("files");
                String first = (files != null && files.length() > 0) ? files.optString(0) : "文件";
                askTextView.setText("“" + sender + "” 想要发送 “" + first + "”"
                        + (files != null && files.length() > 1 ? " 等 " + files.length() + " 个项目" : ""));
                DesignSystem.revealCard(askCard);
            } else {
                DesignSystem.hideCard(askCard);
            }

            JSONObject tr = st.optJSONObject("transfer");
            if (tr != null) {
                boolean active = tr.optBoolean("active", false);
                long bytes = tr.optLong("bytes", 0);
                long total = Math.max(1, tr.optLong("total", 1));
                double speed = tr.optDouble("speedMbps", 0.0);
                String dir = "send".equals(tr.optString("direction")) ? "发送" : "接收";
                String peerName = tr.optString("peerName", "Apple 设备");
                String label = tr.optString("label", "文件");
                if (active) {
                    DesignSystem.revealCard(transferCard);
                    transferTitleView.setTextColor(pal.ink);
                    transferMetaView.setTextColor(pal.sub);
                    if (tr.optBoolean("waitingAccept", false)) {
                        transferTitleView.setText("等待对方同意 · " + label);
                        animateProgress(0);
                        transferMetaView.setText(peerName + " · 请在对方设备上点击“接受”");
                    } else {
                        int pct = (int) Math.min(100, (bytes * 100) / total);
                        transferTitleView.setText("正在" + dir + " · " + label);
                        animateProgress(pct);
                        transferMetaView.setText(String.format("%s · %d%% (%.2f / %.2f MB) · %.2f MB/s",
                                peerName, pct, bytes / 1e6, total / 1e6, speed));
                    }
                } else if (!tr.isNull("ok")) {
                    boolean ok = tr.optBoolean("ok", false);
                    DesignSystem.revealCard(transferCard);
                    animateProgress(ok ? 100 : 0);
                    transferTitleView.setText(ok ? (dir + "完成 · " + label) : (dir + "未完成"));
                    transferTitleView.setTextColor(ok ? pal.ink : pal.red);
                    transferMetaView.setText(ok
                            ? String.format("%s · %.2f MB · 平均 %.2f MB/s", peerName, bytes / 1e6, speed)
                            : tr.optString("error", msg));
                    transferMetaView.setTextColor(ok ? pal.sub : pal.red);
                    refreshHistoryList();
                }
            } else {
                DesignSystem.hideCard(transferCard);
            }

            JSONArray peers = st.optJSONArray("peers");
            JSONArray rawAwdl = st.optJSONArray("rawAwdlPeers");
            int rawCount = rawAwdl != null ? rawAwdl.length() : 0;
            if (peers == null || peers.length() == 0) {
                peersListBox.setTag(null);
                peersListBox.removeAllViews();
                showEmptyPeers(rawCount);
                return;
            }
            StringBuilder sig = new StringBuilder();
            for (int i = 0; i < peers.length(); i++) {
                JSONObject p = peers.getJSONObject(i);
                String mac = p.optString("mac", "");
                String rawName = p.optString("name", "Apple 设备");
                String displayName = DesignSystem.resolveAliasOrName(prefs, mac, rawName);
                sig.append(p.optString("instance")).append('|')
                        .append(displayName).append('|')
                        .append(p.optString("model", "")).append('|')
                        .append(p.optInt("deviceClass", 0)).append('|')
                        .append(p.optBoolean("nameResolved", true)).append('|')
                        .append(pal.dark ? '1' : '0').append(';');
            }
            String newSig = sig.toString();
            if (newSig.equals(peersListBox.getTag())) {
                return;
            }
            peersListBox.setTag(newSig);
            peersListBox.removeAllViews();

            int cols = 3;
            LinearLayout rowLayout = null;
            for (int i = 0; i < peers.length(); i++) {
                if (i % cols == 0) {
                    rowLayout = new LinearLayout(this);
                    rowLayout.setOrientation(LinearLayout.HORIZONTAL);
                    rowLayout.setWeightSum(cols);
                    rowLayout.setPadding(dp(6), dp(6), dp(6), dp(6));
                    peersListBox.addView(rowLayout);
                }
                JSONObject p = peers.getJSONObject(i);
                String inst = p.optString("instance");
                String rawName = p.optString("name", "Apple 设备");
                String mac = p.optString("mac", "");
                String model = p.optString("model", "");
                int devClass = p.optInt("deviceClass", 0);
                boolean nameResolved = p.optBoolean("nameResolved", true);
                String displayName = DesignSystem.resolveAliasOrName(prefs, mac, rawName);

                LinearLayout tile = new LinearLayout(this);
                tile.setOrientation(LinearLayout.VERTICAL);
                tile.setGravity(Gravity.CENTER_HORIZONTAL);
                tile.setPadding(dp(6), dp(8), dp(6), dp(8));

                int iconType = devClass == 1 ? VectorIcon.MAC
                        : (devClass == 2 ? VectorIcon.IPHONE : VectorIcon.APPLE_OTHER);
                android.graphics.drawable.GradientDrawable discBg = new android.graphics.drawable.GradientDrawable(
                        android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                        pal.dark ? new int[]{0xFF31446E, 0xFF1F2C4A} : new int[]{0xFF9DB4DF, 0xFF758FC6});
                discBg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                discBg.setStroke(dp(1), pal.dark ? 0x33FFFFFF : 0x26FFFFFF);

                FrameLayout discWrap = new FrameLayout(this);
                discWrap.setBackground(discBg);
                discWrap.setElevation(dp(2));
                VectorIcon devIcon = new VectorIcon(this, iconType, 0xFFFFFFFF);
                discWrap.addView(devIcon, new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
                tile.addView(discWrap, new LinearLayout.LayoutParams(dp(62), dp(62)));

                TextView nTv = new TextView(this);
                nTv.setText(displayName);
                nTv.setTextSize(13);
                nTv.setTypeface(Typeface.DEFAULT_BOLD);
                nTv.setTextColor(pal.ink);
                nTv.setGravity(Gravity.CENTER_HORIZONTAL);
                nTv.setMaxLines(2);
                nTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                nlp.topMargin = dp(8);
                tile.addView(nTv, nlp);

                String subLabel = !model.isEmpty() ? model
                        : ((!nameResolved && displayName.equals(rawName) && !mac.isEmpty()) ? "长按可备注" : "");
                if (!subLabel.isEmpty()) {
                    TextView mTv = new TextView(this);
                    mTv.setText(subLabel);
                    mTv.setTextSize(11);
                    mTv.setTextColor(pal.sub);
                    mTv.setGravity(Gravity.CENTER_HORIZONTAL);
                    mTv.setMaxLines(1);
                    mTv.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    mlp.topMargin = dp(2);
                    tile.addView(mTv, mlp);
                }

                DesignSystem.attachPressFeedback(tile);
                tile.setOnClickListener(v -> {
                    pendingSendTarget = inst;
                    Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                            .addCategory(Intent.CATEGORY_OPENABLE)
                            .setType("*/*")
                            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
                    startActivityForResult(pick, REQ_PICK_FILES);
                });
                if (!mac.isEmpty()) {
                    tile.setOnLongClickListener(v -> {
                        showPeerAliasDialog(mac, rawName);
                        return true;
                    });
                }
                rowLayout.addView(tile, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                if (DesignSystem.animationsEnabled(this)) {
                    tile.setAlpha(0f);
                    tile.setTranslationY(dp(8));
                    tile.animate()
                            .alpha(1f)
                            .translationY(0f)
                            .setStartDelay(Math.min(i, 6) * 30L)
                            .setDuration(220)
                            .setInterpolator(DesignSystem.EASE_OUT)
                            .start();
                }
            }
            int rem = peers.length() % cols;
            if (rem != 0 && rowLayout != null) {
                for (int k = rem; k < cols; k++) {
                    View spacer = new View(this);
                    rowLayout.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
                }
            }
        } catch (Exception ignored) {
        }
    }

    private void animateProgress(int target) {
        if (target == lastProgressTarget && transferProgressBar.getProgress() == target) {
            return;
        }
        lastProgressTarget = target;
        Object prev = transferProgressBar.getTag();
        if (prev instanceof ObjectAnimator) {
            ((ObjectAnimator) prev).cancel();
        }
        if (!DesignSystem.animationsEnabled(this)) {
            transferProgressBar.setProgress(target);
            return;
        }
        ObjectAnimator anim = ObjectAnimator.ofInt(transferProgressBar, "progress",
                transferProgressBar.getProgress(), target);
        anim.setDuration(200);
        anim.setInterpolator(DesignSystem.EASE_OUT);
        transferProgressBar.setTag(anim);
        anim.start();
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
                    try {
                        getContentResolver().takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    } catch (Exception ignored) {
                    }
                    String fname = resolveName(u, "file-" + i);
                    if (i == 0) {
                        TransferHistory.rememberPendingSend(fname, u.toString(), getContentResolver().getType(u));
                    }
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

    private void showStyledInputDialog(String title, String hint, String initial,
            String positiveLabel, String neutralLabel, java.util.function.Consumer<String> onSave, Runnable onNeutral) {
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(20), dp(20), dp(20));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(DesignSystem.roundedCard(pal.surface, pal.divider, 1, dp(20)));
        card.setPadding(dp(20), dp(20), dp(20), dp(16));

        TextView tTv = new TextView(this);
        tTv.setText(title);
        tTv.setTextSize(18);
        tTv.setTypeface(Typeface.DEFAULT_BOLD);
        tTv.setTextColor(pal.ink);
        card.addView(tTv);

        TextView hTv = new TextView(this);
        hTv.setText(hint);
        hTv.setTextSize(13);
        hTv.setTextColor(pal.sub);
        hTv.setPadding(0, dp(4), 0, dp(12));
        card.addView(hTv);

        EditText input = new EditText(this);
        input.setText(initial);
        input.setSelection(initial.length());
        input.setTextSize(15);
        input.setTextColor(pal.ink);
        input.setBackground(DesignSystem.roundedRect(pal.surfaceElevated, dp(12)));
        input.setPadding(dp(12), dp(11), dp(12), dp(11));
        card.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        actions.setPadding(0, dp(16), 0, 0);

        if (neutralLabel != null && onNeutral != null) {
            TextView nBtn = new TextView(this);
            nBtn.setText(neutralLabel);
            nBtn.setTextSize(14);
            nBtn.setTextColor(pal.sub);
            nBtn.setPadding(dp(10), dp(8), dp(10), dp(8));
            nBtn.setOnClickListener(v -> {
                onNeutral.run();
                dlg.dismiss();
            });
            actions.addView(nBtn);
            actions.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        }

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(14);
        cancel.setTextColor(pal.sub);
        cancel.setPadding(dp(14), dp(8), dp(14), dp(8));
        cancel.setOnClickListener(v -> dlg.dismiss());
        actions.addView(cancel);

        TextView save = new TextView(this);
        save.setText(positiveLabel);
        save.setTextSize(14);
        save.setTypeface(Typeface.DEFAULT_BOLD);
        save.setTextColor(Color.WHITE);
        save.setPadding(dp(18), dp(9), dp(18), dp(9));
        save.setBackground(DesignSystem.roundedRect(pal.blue, dp(16)));
        DesignSystem.attachPressFeedback(save);
        save.setOnClickListener(v -> {
            onSave.accept(input.getText().toString().trim());
            dlg.dismiss();
        });
        actions.addView(save);
        card.addView(actions);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(wrap);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
        }
        dlg.show();
    }

    private void showPeerAliasDialog(String mac, String rawName) {
        String current = DesignSystem.resolveAliasOrName(prefs, mac, rawName);
        showStyledInputDialog(
                "设置设备备注名",
                "当对方未开启「所有人可见」或需要区分多台设备时，可设置本地显示别名",
                current,
                "保存",
                "清除备注",
                val -> {
                    DesignSystem.saveAlias(prefs, mac, val);
                    String cached = AirBridgeService.getLastStatusJson();
                    if (cached != null && !cached.isEmpty()) renderStatus(cached);
                },
                () -> {
                    DesignSystem.saveAlias(prefs, mac, "");
                    String cached = AirBridgeService.getLastStatusJson();
                    if (cached != null && !cached.isEmpty()) renderStatus(cached);
                });
    }

    private void showRenameDialog() {
        String cur = DesignSystem.resolveDeviceName(this, prefs);
        showStyledInputDialog(
                "修改本机显示名称",
                "Mac 或 iPhone 上看到的隔空投送名称（修改后重新开启开关生效）",
                cur,
                "保存",
                null,
                n -> {
                    if (!n.isEmpty()) {
                        prefs.edit()
                                .putString("device_name", n)
                                .putBoolean("device_name_custom", true)
                                .apply();
                        deviceNameValue.setText(n);
                    }
                },
                null);
    }

    private void showContributeDialog() {
        String report = DriverManager.buildDiagnosticsReport(probeInfo, lspActive);
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(20), dp(20), dp(20));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(DesignSystem.roundedCard(pal.surface, pal.divider, 1, dp(20)));
        card.setPadding(dp(20), dp(20), dp(20), dp(18));

        TextView t = new TextView(this);
        t.setText("贡献驱动 / 申请适配");
        t.setTextSize(18);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setTextColor(pal.ink);
        card.addView(t);

        TextView msg = new TextView(this);
        msg.setText(report + "\n选择上传方式：");
        msg.setTextSize(13);
        msg.setTextColor(pal.sub);
        msg.setPadding(0, dp(8), 0, dp(14));
        card.addView(msg);

        TextView uploadBtn = new TextView(this);
        uploadBtn.setText("免登录一键上传并生成 Issue");
        uploadBtn.setTextSize(14);
        uploadBtn.setTypeface(Typeface.DEFAULT_BOLD);
        uploadBtn.setTextColor(Color.WHITE);
        uploadBtn.setGravity(Gravity.CENTER);
        uploadBtn.setMinimumHeight(dp(44));
        uploadBtn.setBackground(DesignSystem.roundedRect(pal.blue, dp(12)));
        DesignSystem.attachPressFeedback(uploadBtn);
        uploadBtn.setOnClickListener(v -> {
            dlg.dismiss();
            uploadProbeDirect();
        });
        card.addView(uploadBtn);

        TextView exportBtn = new TextView(this);
        exportBtn.setText("导出探测包并打开浏览器提 Issue");
        exportBtn.setTextSize(14);
        exportBtn.setTypeface(Typeface.DEFAULT_BOLD);
        exportBtn.setTextColor(pal.blue);
        exportBtn.setGravity(Gravity.CENTER);
        exportBtn.setMinimumHeight(dp(44));
        exportBtn.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
        DesignSystem.attachPressFeedback(exportBtn);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.setMargins(0, dp(8), 0, 0);
        exportBtn.setOnClickListener(v -> {
            dlg.dismiss();
            exportAndOpenBrowser(report);
        });
        card.addView(exportBtn, elp);

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(14);
        cancel.setTextColor(pal.sub);
        cancel.setGravity(Gravity.CENTER);
        cancel.setPadding(0, dp(12), 0, dp(2));
        cancel.setOnClickListener(v -> dlg.dismiss());
        card.addView(cancel);

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(wrap);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
        }
        dlg.show();
    }

    private void uploadProbeDirect() {
        if (!probeInfo.rootOk) {
            Toast.makeText(this, "需要 Root 权限", Toast.LENGTH_LONG).show();
            return;
        }
        final String ep = DriverManager.DEFAULT_UPLOAD_ENDPOINT;
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(false);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(dp(28), dp(28), dp(28), dp(28));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(DesignSystem.roundedCard(pal.surface, pal.divider, 1, dp(22)));
        card.setPadding(dp(24), dp(24), dp(24), dp(20));

        final DesignSystem.UploadStatusCircle circle = new DesignSystem.UploadStatusCircle(this, pal);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(56), dp(56));
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        clp.setMargins(0, 0, 0, dp(14));
        card.addView(circle, clp);

        final TextView titleTv = new TextView(this);
        titleTv.setText("正在上传硬件报告");
        titleTv.setTextSize(17);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(pal.ink);
        titleTv.setGravity(Gravity.CENTER);
        titleTv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        card.addView(titleTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView subTv = new TextView(this);
        subTv.setText("步骤 1/3 · 正在收集并打包硬件探测包...");
        subTv.setFontFeatureSettings("tnum");
        subTv.setTextSize(13);
        subTv.setLineSpacing(0, 1.3f);
        subTv.setTextColor(pal.sub);
        subTv.setGravity(Gravity.CENTER);
        subTv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        subTv.setPadding(0, dp(6), 0, dp(18));
        card.addView(subTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        btnRow.setVisibility(View.GONE);

        final TextView openIssueBtn = new TextView(this);
        openIssueBtn.setText("查看 Issue");
        openIssueBtn.setTextSize(14);
        openIssueBtn.setTypeface(Typeface.DEFAULT_BOLD);
        openIssueBtn.setTextColor(pal.blue);
        openIssueBtn.setGravity(Gravity.CENTER);
        openIssueBtn.setMinimumHeight(dp(42));
        openIssueBtn.setPadding(dp(18), dp(8), dp(18), dp(8));
        openIssueBtn.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
        DesignSystem.attachPressFeedback(openIssueBtn);

        final TextView closeBtn = new TextView(this);
        closeBtn.setText("完成");
        closeBtn.setTextSize(14);
        closeBtn.setTypeface(Typeface.DEFAULT_BOLD);
        closeBtn.setTextColor(Color.WHITE);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setMinimumHeight(dp(42));
        closeBtn.setPadding(dp(22), dp(8), dp(22), dp(8));
        closeBtn.setBackground(DesignSystem.roundedRect(pal.blue, dp(12)));
        DesignSystem.attachPressFeedback(closeBtn);
        closeBtn.setOnClickListener(v -> dlg.dismiss());

        LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        olp.setMarginEnd(dp(8));
        btnRow.addView(openIssueBtn, olp);
        btnRow.addView(closeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(wrap);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
        }
        dlg.show();

        exec.execute(() -> {
            File cacheTar = new File(getCacheDir(), "airbridge-request-" + probeInfo.device + ".tar.gz");
            RootShell.Result exp = DriverManager.exportProbeArchive(this, probeInfo, cacheTar.getAbsolutePath());
            if (!exp.ok() || !cacheTar.exists()) {
                runOnUiThread(() -> {
                    circle.setFailed();
                    titleTv.setText("打包失败");
                    titleTv.setTextColor(pal.red);
                    subTv.setText(exp.out);
                    openIssueBtn.setVisibility(View.GONE);
                    closeBtn.setText("关闭");
                    btnRow.setVisibility(View.VISIBLE);
                    dlg.setCancelable(true);
                });
                return;
            }
            try {
                runOnUiThread(() -> {
                    titleTv.setText("正在上传硬件报告");
                    subTv.setText(String.format("步骤 2/3 · 打包完成 (%.1f MB)，正在连接服务器...",
                            cacheTar.length() / 1e6));
                });
                String resp = DriverManager.uploadProbeArchive(ep, cacheTar, probeInfo,
                        msg -> runOnUiThread(() -> subTv.setText(msg)));
                cacheTar.delete();
                JSONObject o = new JSONObject(resp);
                String issueUrl = o.optString("issueUrl", "");
                runOnUiThread(() -> {
                    circle.setSuccess();
                    titleTv.setText("上传成功");
                    titleTv.setTextColor(pal.green);
                    subTv.setText("已提交适配申请，感谢反馈");
                    if (!issueUrl.isEmpty()) {
                        openIssueBtn.setText("查看 Issue");
                        openIssueBtn.setVisibility(View.VISIBLE);
                        openIssueBtn.setOnClickListener(v -> {
                            dlg.dismiss();
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(issueUrl)));
                        });
                    } else {
                        openIssueBtn.setVisibility(View.GONE);
                    }
                    btnRow.setVisibility(View.VISIBLE);
                    dlg.setCancelable(true);
                });
            } catch (Exception e) {
                final String rawErr = e.getMessage() != null ? e.getMessage() : "网络请求失败";
                final String lowerErr = rawErr.toLowerCase();
                final boolean blockedOrTimeout = lowerErr.contains("failed to connect")
                        || lowerErr.contains("timed out")
                        || lowerErr.contains("timeout")
                        || lowerErr.contains("unable to resolve")
                        || lowerErr.contains("ssl")
                        || lowerErr.contains("reset");
                final String friendlyMsg = blockedOrTimeout
                        ? "无法连接上传服务（国内网络可能拦截 *.workers.dev）。\n可切换代理后重试，或点下方「导出本地包」手动提交。"
                        : rawErr;
                runOnUiThread(() -> {
                    circle.setFailed();
                    titleTv.setText("上传失败");
                    titleTv.setTextColor(pal.red);
                    subTv.setText(friendlyMsg);
                    openIssueBtn.setText("导出本地包");
                    openIssueBtn.setVisibility(View.VISIBLE);
                    openIssueBtn.setOnClickListener(v -> {
                        dlg.dismiss();
                        exportAndOpenBrowser(DriverManager.buildDiagnosticsReport(probeInfo, lspActive));
                    });
                    closeBtn.setText("关闭");
                    btnRow.setVisibility(View.VISIBLE);
                    dlg.setCancelable(true);
                });
            }
        });
    }

    private void showCheckUpdateDialog() {
        final Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dlg.setCancelable(true);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setGravity(Gravity.CENTER);
        wrap.setPadding(dp(28), dp(28), dp(28), dp(28));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setBackground(DesignSystem.roundedCard(pal.surface, pal.divider, 1, dp(22)));
        card.setPadding(dp(24), dp(24), dp(24), dp(20));

        final DesignSystem.UploadStatusCircle circle = new DesignSystem.UploadStatusCircle(this, pal);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(56), dp(56));
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        clp.setMargins(0, 0, 0, dp(14));
        card.addView(circle, clp);

        final TextView titleTv = new TextView(this);
        titleTv.setText("正在检查更新");
        titleTv.setTextSize(17);
        titleTv.setTypeface(Typeface.DEFAULT_BOLD);
        titleTv.setTextColor(pal.ink);
        titleTv.setGravity(Gravity.CENTER);
        titleTv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        card.addView(titleTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final TextView subTv = new TextView(this);
        subTv.setText("正在连接 GitHub Releases...");
        subTv.setFontFeatureSettings("tnum");
        subTv.setTextSize(13);
        subTv.setLineSpacing(0, 1.35f);
        subTv.setTextColor(pal.sub);
        subTv.setGravity(Gravity.CENTER);
        subTv.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        subTv.setPadding(0, dp(6), 0, dp(18));
        card.addView(subTv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER);
        btnRow.setVisibility(View.GONE);

        final TextView secondaryBtn = new TextView(this);
        secondaryBtn.setText("稍后");
        secondaryBtn.setTextSize(14);
        secondaryBtn.setTypeface(Typeface.DEFAULT_BOLD);
        secondaryBtn.setTextColor(pal.blue);
        secondaryBtn.setGravity(Gravity.CENTER);
        secondaryBtn.setMinimumHeight(dp(42));
        secondaryBtn.setPadding(dp(16), dp(8), dp(16), dp(8));
        secondaryBtn.setBackground(DesignSystem.roundedRect(pal.blueSoft, dp(12)));
        DesignSystem.attachPressFeedback(secondaryBtn);

        final TextView primaryBtn = new TextView(this);
        primaryBtn.setText("好的");
        primaryBtn.setTextSize(14);
        primaryBtn.setTypeface(Typeface.DEFAULT_BOLD);
        primaryBtn.setTextColor(Color.WHITE);
        primaryBtn.setGravity(Gravity.CENTER);
        primaryBtn.setMinimumHeight(dp(42));
        primaryBtn.setPadding(dp(20), dp(8), dp(20), dp(8));
        primaryBtn.setBackground(DesignSystem.roundedRect(pal.blue, dp(12)));
        DesignSystem.attachPressFeedback(primaryBtn);
        primaryBtn.setOnClickListener(v -> dlg.dismiss());

        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        slp.setMarginEnd(dp(8));
        btnRow.addView(secondaryBtn, slp);
        btnRow.addView(primaryBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(btnRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        wrap.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.setContentView(wrap);
        Window w = dlg.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            w.setDimAmount(0.45f);
        }
        dlg.show();

        final String curVer = DriverManager.currentVersionName(this);
        exec.execute(() -> {
            try {
                DriverManager.AppRelease rel = DriverManager.checkAppUpdate(this);
                runOnUiThread(() -> {
                    if (!rel.hasUpdate) {
                        circle.setSuccess();
                        titleTv.setText("已是最新版本");
                        subTv.setText("当前版本 v" + curVer + " 已是最新");
                        secondaryBtn.setVisibility(View.GONE);
                        primaryBtn.setText("好的");
                        primaryBtn.setOnClickListener(v -> dlg.dismiss());
                        btnRow.setVisibility(View.VISIBLE);
                        return;
                    }
                    circle.setSuccess();
                    titleTv.setText("发现新版本 " + rel.tag);
                    String notePreview = rel.notes.isEmpty()
                            ? ("当前 v" + curVer + " → 最新 " + rel.tag)
                            : (rel.notes.length() > 160 ? rel.notes.substring(0, 160) + "..." : rel.notes);
                    subTv.setText(notePreview);
                    secondaryBtn.setText("稍后");
                    secondaryBtn.setVisibility(View.VISIBLE);
                    secondaryBtn.setOnClickListener(v -> dlg.dismiss());
                    primaryBtn.setText(rel.apkUrl.isEmpty() ? "前往下载" : "立即更新");
                    primaryBtn.setOnClickListener(v -> {
                        if (rel.apkUrl.isEmpty()) {
                            dlg.dismiss();
                            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(rel.htmlUrl)));
                            return;
                        }
                        dlg.setCancelable(false);
                        btnRow.setVisibility(View.GONE);
                        circle.setLoading();
                        titleTv.setText("正在更新至 " + rel.tag);
                        titleTv.setTextColor(pal.ink);
                        subTv.setText("正在准备下载更新...");
                        exec.execute(() -> {
                            if (AirBridgeService.isRunning()) {
                                runOnUiThread(() -> subTv.setText("正在关闭隔空投送并恢复 Wi-Fi..."));
                                startService(new Intent(this, AirBridgeService.class)
                                        .setAction(AirBridgeService.ACTION_STOP));
                                try {
                                    Thread.sleep(2500);
                                } catch (InterruptedException ignored) {
                                }
                            }
                            RootShell.Result res = DriverManager.downloadAndInstallApp(
                                    this, rel.apkUrl,
                                    msg -> runOnUiThread(() -> subTv.setText(msg)));
                            runOnUiThread(() -> {
                                if (res.ok()) {
                                    circle.setSuccess();
                                    titleTv.setText("更新安装成功");
                                    titleTv.setTextColor(pal.green);
                                    subTv.setText("正在重新启动 AirBridge...");
                                    card.postDelayed(() -> {
                                        dlg.dismiss();
                                        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
                                        if (launch != null) {
                                            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
                                            startActivity(launch);
                                        }
                                    }, 600);
                                } else {
                                    circle.setFailed();
                                    titleTv.setText("更新失败");
                                    titleTv.setTextColor(pal.red);
                                    subTv.setText(res.code == -2
                                            ? "未获取 Root 权限，请点击下方前往发布页手动下载安装"
                                            : res.out);
                                    secondaryBtn.setText("前往发布页");
                                    secondaryBtn.setVisibility(View.VISIBLE);
                                    secondaryBtn.setOnClickListener(x -> {
                                        dlg.dismiss();
                                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(rel.htmlUrl)));
                                    });
                                    primaryBtn.setText("关闭");
                                    primaryBtn.setOnClickListener(x -> dlg.dismiss());
                                    btnRow.setVisibility(View.VISIBLE);
                                    dlg.setCancelable(true);
                                }
                            });
                        });
                    });
                    btnRow.setVisibility(View.VISIBLE);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    circle.setFailed();
                    titleTv.setText("检查更新失败");
                    titleTv.setTextColor(pal.red);
                    subTv.setText("无法连接到 GitHub Releases，请检查网络或切换代理后重试");
                    secondaryBtn.setText("前往发布页");
                    secondaryBtn.setVisibility(View.VISIBLE);
                    secondaryBtn.setOnClickListener(v -> {
                        dlg.dismiss();
                        startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://github.com/" + DriverManager.REPO_SLUG + "/releases")));
                    });
                    primaryBtn.setText("关闭");
                    primaryBtn.setOnClickListener(v -> dlg.dismiss());
                    btnRow.setVisibility(View.VISIBLE);
                });
            }
        });
    }

    private void exportAndOpenBrowser(String report) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("AirBridge Report", report));
        String outPath = "/sdcard/Download/AirBridge/airbridge-request-" + probeInfo.device + ".tar.gz";
        String issueUrl = DriverManager.buildIssueUrl(probeInfo, lspActive);
        if (probeInfo.rootOk) {
            exec.execute(() -> {
                RootShell.Result exp = DriverManager.exportProbeArchive(this, probeInfo, outPath);
                runOnUiThread(() -> {
                    Toast.makeText(this,
                            exp.ok() ? "已保存：" + outPath + "，正打开浏览器" : ("导出失败：" + exp.out),
                            Toast.LENGTH_LONG).show();
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(issueUrl)));
                });
            });
        } else {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(issueUrl)));
        }
    }
}

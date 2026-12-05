package com.halfkite.kwifi;

import android.Manifest;
import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.halfkite.kwifi.core.ConfigStore;
import com.halfkite.kwifi.core.GuardService;
import com.halfkite.kwifi.core.HotspotEngine;
import com.halfkite.kwifi.core.Models.ActionResult;
import com.halfkite.kwifi.core.Models.DeviceInfo;
import com.halfkite.kwifi.core.Models.DeviceRule;
import com.halfkite.kwifi.core.Models.HotspotConfig;
import com.halfkite.kwifi.core.Models.PrivilegeMode;
import com.halfkite.kwifi.core.Models.StatusSnapshot;
import com.halfkite.kwifi.core.Models.StealthConfig;
import com.halfkite.kwifi.core.PrivilegeExecutor;
import com.halfkite.kwifi.ui.SparklineView;
import com.halfkite.kwifi.ui.ThemePalette;
import com.halfkite.kwifi.ui.UiFactory;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity implements HotspotEngine.Listener {
    private static final int TAB_OVERVIEW = 0;
    private static final int TAB_DEVICES = 1;
    private static final int TAB_SETTINGS = 2;

    private ConfigStore store;
    private PrivilegeExecutor priv;
    private HotspotEngine engine;
    private ThemePalette palette;

    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService actionExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "kwifi-ui-action");
        t.setDaemon(true);
        return t;
    });

    private int currentTab = TAB_OVERVIEW;
    private int deviceSubTab = 0; // 0 = connected, 1 = blacklist
    private boolean showPass = false;
    private boolean logsExpanded = false;
    private boolean bindingFlags = false;
    private StatusSnapshot lastSnap = new StatusSnapshot();

    // Root views rebuilt on theme switch
    private LinearLayout rootLayout;
    private FrameLayout contentFrame;
    private final ScrollView[] tabScrolls = new ScrollView[3];
    private final TextView[] navBtns = new TextView[3];

    // Header
    private TextView privBadge;
    private TextView themeQuickBtn;

    // Overview
    private View statusDot;
    private TextView statusTitle;
    private TextView statusSub;
    private TextView powerBtn;
    private TextView restartBtn;
    private TextView editNetBtn;
    private TextView sysHotspotBtn;
    private TextView kvSsid;
    private TextView kvPass;
    private TextView kvPassToggle;
    private TextView kvBand;
    private TextView kvUplink;
    private TextView kpiDown;
    private TextView kpiUp;
    private SparklineView sparkline;
    private TextView telemetrySummary;
    private EditText totalMbpsInput;
    private TextView totalMbpsApplyBtn;
    private final TextView[] prioBtns = new TextView[5];

    // Devices
    private TextView devSubBtn;
    private TextView blkSubBtn;
    private TextView devRefreshBtn;
    private LinearLayout deviceListContainer;

    // Stealth & Settings
    private Switch swIpv6;
    private Switch swMcast;
    private Switch swTtl;
    private TextView ttl64Btn;
    private TextView ttl128Btn;
    private TextView capHotspotBadge;
    private TextView capArpBadge;
    private TextView capBlockBadge;
    private TextView capLimitBadge;
    private TextView capStealthBadge;
    private Switch swGuard;
    private Switch swOfflineHotspot;
    private TextView themeSysBtn;
    private TextView themeLightBtn;
    private TextView themeDarkBtn;
    private TextView memText;
    private TextView logToggleLabel;
    private TextView logBody;
    private String lastDevicesSig = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        KwifiApp app = (KwifiApp) getApplication();
        store = app.getStore();
        priv = app.getPriv();
        engine = app.getEngine();

        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
        }

        buildRootUi();
        requestNotifPermIfNeeded();
    }

    @Override
    protected void onStart() {
        super.onStart();
        engine.addListener(this);
        engine.resumePolling();
        engine.requestRefresh();
    }

    @Override
    protected void onStop() {
        engine.removeListener(this);
        engine.pausePolling();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        actionExecutor.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onSnapshot(StatusSnapshot snapshot) {
        lastSnap = snapshot;
        uiHandler.post(() -> renderSnapshot(snapshot));
    }

    private void requestNotifPermIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33 && store.isGuardEnabled()) {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 102);
            }
        }
    }

    private void buildRootUi() {
        palette = ThemePalette.resolve(this, store.getThemeMode());

        rootLayout = new LinearLayout(this);
        rootLayout.setOrientation(LinearLayout.VERTICAL);
        rootLayout.setBackgroundColor(palette.bg);

        // Top Bar
        LinearLayout topbar = new LinearLayout(this);
        topbar.setOrientation(LinearLayout.HORIZONTAL);
        topbar.setGravity(Gravity.CENTER_VERTICAL);
        topbar.setBackgroundColor(palette.card);
        int hp = dp(16);
        int vp = dp(12);
        topbar.setPadding(hp, vp, hp, vp);

        View brandDot = new View(this);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(palette.ok);
        brandDot.setBackground(dotBg);
        LinearLayout.LayoutParams bdlp = new LinearLayout.LayoutParams(dp(9), dp(9));
        bdlp.rightMargin = dp(8);
        topbar.addView(brandDot, bdlp);

        TextView brandTitle = UiFactory.title(this, "kwifi", palette, 17);
        topbar.addView(brandTitle);

        TextView verBadge = UiFactory.badge(this, BuildConfig.VERSION_NAME, palette.panel, palette.text2);
        verBadge.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams vblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vblp.leftMargin = dp(8);
        topbar.addView(verBadge, vblp);

        View spacer = new View(this);
        topbar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        privBadge = UiFactory.badge(this, "检测中", palette.panel, palette.text2);
        privBadge.setOnClickListener(v -> {
            engine.reprobePrivileges();
            toast("正在重新检测 Root / Shizuku 权限…");
        });
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.rightMargin = dp(8);
        topbar.addView(privBadge, pblp);

        themeQuickBtn = UiFactory.button(this, palette.dark ? "浅色" : "深色",
                palette.panel, palette.stroke, palette.text, palette);
        themeQuickBtn.setTextSize(11.5f);
        themeQuickBtn.setPadding(dp(10), dp(4), dp(10), dp(4));
        themeQuickBtn.setOnClickListener(v -> {
            store.setThemeMode(palette.dark ? ConfigStore.THEME_LIGHT : ConfigStore.THEME_DARK);
            buildRootUi();
            renderSnapshot(lastSnap);
        });
        topbar.addView(themeQuickBtn);

        rootLayout.addView(topbar);
        rootLayout.addView(UiFactory.divider(this, palette));

        // Main Content Frame
        contentFrame = new FrameLayout(this);
        tabScrolls[TAB_OVERVIEW] = wrapScroll(buildOverviewPage());
        tabScrolls[TAB_DEVICES] = wrapScroll(buildDevicesPage());
        tabScrolls[TAB_SETTINGS] = wrapScroll(buildSettingsPage());
        for (int i = 0; i < 3; i++) {
            contentFrame.addView(tabScrolls[i], new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        rootLayout.addView(contentFrame, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Navigation Bar
        rootLayout.addView(UiFactory.divider(this, palette));
        LinearLayout navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setBackgroundColor(palette.card);
        navBar.setPadding(dp(12), dp(8), dp(12), dp(10));

        String[] navLabels = {"总览", "设备", "隐身与设置"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView nb = new TextView(this);
            nb.setText(navLabels[i]);
            nb.setGravity(Gravity.CENTER);
            nb.setTextSize(12.5f);
            nb.setTypeface(Typeface.DEFAULT_BOLD);
            nb.setPadding(dp(8), dp(9), dp(8), dp(9));
            nb.setOnClickListener(v -> selectTab(idx));
            LinearLayout.LayoutParams nblp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < 2) nblp.rightMargin = dp(6);
            navBar.addView(nb, nblp);
            navBtns[i] = nb;
        }
        rootLayout.addView(navBar);

        // Edge-to-edge WindowInsets
        rootLayout.setOnApplyWindowInsetsListener((v, insets) -> {
            int top = 0, bottom = 0;
            if (Build.VERSION.SDK_INT >= 30) {
                android.graphics.Insets sb = insets.getInsets(WindowInsets.Type.systemBars());
                top = sb.top;
                bottom = sb.bottom;
            } else {
                top = insets.getSystemWindowInsetTop();
                bottom = insets.getSystemWindowInsetBottom();
            }
            topbar.setPadding(hp, vp + top, hp, vp);
            navBar.setPadding(dp(12), dp(8), dp(12), dp(10) + bottom);
            return insets;
        });

        setContentView(rootLayout);
        applySystemBars(palette);
        lastDevicesSig = "";
        selectTab(currentTab);
        renderSnapshot(lastSnap);
    }

    private ScrollView wrapScroll(View child) {
        ScrollView sv = new ScrollView(this);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(child);
        return sv;
    }

    private void selectTab(int tab) {
        currentTab = tab;
        for (int i = 0; i < 3; i++) {
            boolean active = (i == tab);
            tabScrolls[i].setVisibility(active ? View.VISIBLE : View.GONE);
            navBtns[i].setTextColor(active ? palette.primaryInk : palette.text2);
            navBtns[i].setBackground(palette.clickableRoundRect(
                    this, active ? palette.primary : Color.TRANSPARENT, 0, 10));
        }
    }

    private void applySystemBars(ThemePalette p) {
        Window w = getWindow();
        if (w == null) return;
        View decor = w.getDecorView();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c != null) {
                int mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                c.setSystemBarsAppearance(p.dark ? 0 : mask, mask);
            }
        } else if (decor != null) {
            int flags = decor.getSystemUiVisibility();
            if (p.dark) {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    // ---------------- Page 1: Overview ----------------

    private LinearLayout buildOverviewPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(14), dp(14), dp(14));

        // Hero Card
        LinearLayout hero = UiFactory.card(this, palette);
        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setOrientation(LinearLayout.HORIZONTAL);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(this);
        LinearLayout.LayoutParams sdl = new LinearLayout.LayoutParams(dp(10), dp(10));
        sdl.rightMargin = dp(8);
        statusRow.addView(statusDot, sdl);

        statusTitle = UiFactory.title(this, "正在检测热点状态…", palette, 18);
        statusRow.addView(statusTitle);
        hero.addView(statusRow);

        statusSub = UiFactory.muted(this, "检测系统热点与网络接口", palette, 12.5f);
        LinearLayout.LayoutParams sslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sslp.topMargin = dp(4);
        sslp.bottomMargin = dp(14);
        hero.addView(statusSub, sslp);

        // Action Buttons Row
        powerBtn = UiFactory.button(this, "开启热点", palette.primary, 0, palette.primaryInk, palette);
        powerBtn.setTextSize(14);
        powerBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
        powerBtn.setOnClickListener(v -> runAction(() -> engine.toggleHotspot(!lastSnap.active)));
        hero.addView(powerBtn);

        LinearLayout secRow = new LinearLayout(this);
        secRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(8);
        srlp.bottomMargin = dp(14);

        restartBtn = UiFactory.button(this, "重启", palette.panel, palette.stroke, palette.text, palette);
        editNetBtn = UiFactory.button(this, "配置", palette.panel, palette.stroke, palette.text, palette);
        sysHotspotBtn = UiFactory.button(this, "系统热点", palette.panel, palette.stroke, palette.text, palette);

        restartBtn.setOnClickListener(v -> runAction(() -> engine.restartHotspot()));
        editNetBtn.setOnClickListener(v -> showNetworkDialog());
        sysHotspotBtn.setOnClickListener(v -> openSystemHotspotSettings());

        LinearLayout.LayoutParams third = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        third.rightMargin = dp(6);
        secRow.addView(restartBtn, third);
        secRow.addView(editNetBtn, new LinearLayout.LayoutParams(third));
        secRow.addView(sysHotspotBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        hero.addView(secRow, srlp);

        // 2x2 Credential Strip
        LinearLayout kvGrid = new LinearLayout(this);
        kvGrid.setOrientation(LinearLayout.VERTICAL);

        LinearLayout kvRow1 = new LinearLayout(this);
        kvRow1.setOrientation(LinearLayout.HORIZONTAL);
        kvSsid = buildKvCell(kvRow1, "热点名称 (点击复制)", true, false);
        kvSsid.setOnClickListener(v -> copyText("热点名称", kvSsid.getText().toString()));
        kvPass = buildKvCell(kvRow1, "密码 (点击复制)", false, true);
        kvGrid.addView(kvRow1);

        LinearLayout kvRow2 = new LinearLayout(this);
        kvRow2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2lp.topMargin = dp(8);
        kvBand = buildKvCell(kvRow2, "工作频段", true, false);
        kvUplink = buildKvCell(kvRow2, "上行接口", false, false);
        kvGrid.addView(kvRow2, r2lp);

        hero.addView(kvGrid);
        page.addView(hero);

        // Telemetry Card
        LinearLayout tele = UiFactory.card(this, palette);
        LinearLayout teleHead = new LinearLayout(this);
        teleHead.setOrientation(LinearLayout.HORIZONTAL);
        teleHead.setGravity(Gravity.CENTER_VERTICAL);
        teleHead.addView(UiFactory.title(this, "实时速率", palette, 14.5f),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        telemetrySummary = UiFactory.muted(this, "在线 0 · 封禁 0", palette, 11.5f);
        UiFactory.setTabular(telemetrySummary);
        teleHead.addView(telemetrySummary);
        tele.addView(teleHead);

        LinearLayout kpiRow = new LinearLayout(this);
        kpiRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams krlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        krlp.topMargin = dp(10);
        krlp.bottomMargin = dp(10);
        kpiDown = buildKpiBox(kpiRow, "实时下载", palette.down, true);
        kpiUp = buildKpiBox(kpiRow, "实时上传", palette.up, false);
        tele.addView(kpiRow, krlp);

        LinearLayout chartBox = new LinearLayout(this);
        chartBox.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 10));
        chartBox.setPadding(dp(8), dp(8), dp(8), dp(8));
        sparkline = new SparklineView(this, palette);
        chartBox.addView(sparkline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(86)));
        tele.addView(chartBox);
        page.addView(tele);

        // Bandwidth Policy Card
        LinearLayout pol = UiFactory.card(this, palette);
        pol.addView(UiFactory.title(this, "带宽与优先级策略", palette, 14.5f));
        TextView polSub = UiFactory.muted(this, "需 Root 下发 tc / iptables 生效；总带宽填 0 表示不限制", palette, 11.5f);
        LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pslp.topMargin = dp(3);
        pslp.bottomMargin = dp(10);
        pol.addView(polSub, pslp);

        LinearLayout bwRow = new LinearLayout(this);
        bwRow.setOrientation(LinearLayout.HORIZONTAL);
        bwRow.setGravity(Gravity.CENTER_VERTICAL);
        bwRow.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 10));
        bwRow.setPadding(dp(12), dp(8), dp(8), dp(8));

        TextView bwLbl = new TextView(this);
        bwLbl.setText("总带宽上限 (Mbps)");
        bwLbl.setTextColor(palette.text2);
        bwLbl.setTextSize(12.5f);
        bwRow.addView(bwLbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        totalMbpsInput = new EditText(this);
        totalMbpsInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        totalMbpsInput.setHint("自动");
        totalMbpsInput.setHintTextColor(palette.muted);
        totalMbpsInput.setTextColor(palette.text);
        totalMbpsInput.setTextSize(13f);
        totalMbpsInput.setGravity(Gravity.END);
        totalMbpsInput.setBackground(palette.roundRect(this, palette.card, palette.stroke, 7));
        totalMbpsInput.setPadding(dp(10), dp(6), dp(10), dp(6));
        UiFactory.setTabular(totalMbpsInput);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(76), ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.rightMargin = dp(6);
        bwRow.addView(totalMbpsInput, ilp);

        totalMbpsApplyBtn = UiFactory.button(this, "应用", palette.primary, 0, palette.primaryInk, palette);
        totalMbpsApplyBtn.setTextSize(12);
        totalMbpsApplyBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        totalMbpsApplyBtn.setOnClickListener(v -> {
            double mbps = parseDoubleSafe(totalMbpsInput.getText().toString());
            int prio = engine.getHotspotConfig().hostPrio;
            runAction(() -> engine.updateBandwidthPolicy(mbps, prio));
        });
        bwRow.addView(totalMbpsApplyBtn);
        pol.addView(bwRow);

        TextView prioTitle = UiFactory.muted(this, "本机优先级 (P1 最高 · P5 最低)", palette, 12);
        LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ptlp.topMargin = dp(12);
        ptlp.bottomMargin = dp(6);
        pol.addView(prioTitle, ptlp);

        LinearLayout prioSeg = new LinearLayout(this);
        prioSeg.setOrientation(LinearLayout.HORIZONTAL);
        prioSeg.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        prioSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        for (int i = 0; i < 5; i++) {
            final int pVal = i + 1;
            TextView pb = new TextView(this);
            pb.setText("P" + pVal);
            pb.setGravity(Gravity.CENTER);
            pb.setTextSize(12);
            pb.setTypeface(Typeface.DEFAULT_BOLD);
            pb.setPadding(0, dp(7), 0, dp(7));
            pb.setOnClickListener(v -> {
                double mbps = parseDoubleSafe(totalMbpsInput.getText().toString());
                runAction(() -> engine.updateBandwidthPolicy(mbps, pVal));
            });
            prioSeg.addView(pb, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            prioBtns[i] = pb;
        }
        pol.addView(prioSeg);
        page.addView(pol);

        return page;
    }

    private TextView buildKvCell(LinearLayout row, String label, boolean addRightMargin, boolean withPassToggle) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        cell.setPadding(dp(10), dp(8), dp(10), dp(8));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView lbl = UiFactory.muted(this, label, palette, 11);
        head.addView(lbl, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (withPassToggle) {
            kvPassToggle = new TextView(this);
            kvPassToggle.setText("显示");
            kvPassToggle.setTextSize(11);
            kvPassToggle.setTypeface(Typeface.DEFAULT_BOLD);
            kvPassToggle.setTextColor(palette.down);
            kvPassToggle.setPadding(dp(6), 0, 0, 0);
            kvPassToggle.setOnClickListener(v -> {
                showPass = !showPass;
                kvPassToggle.setText(showPass ? "隐藏" : "显示");
                renderPasswordField(engine.getHotspotConfig().password);
            });
            head.addView(kvPassToggle);
        }
        cell.addView(head);

        TextView val = new TextView(this);
        val.setText("—");
        val.setTextColor(palette.text);
        val.setTextSize(12);
        val.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        val.setSingleLine(true);
        val.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(3);
        cell.addView(val, vlp);

        if (withPassToggle) {
            val.setOnClickListener(v -> copyText("热点密码", engine.getHotspotConfig().password));
        }

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (addRightMargin) clp.rightMargin = dp(8);
        row.addView(cell, clp);
        return val;
    }

    private TextView buildKpiBox(LinearLayout row, String label, int dotColor, boolean addRightMargin) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 10));
        box.setPadding(dp(12), dp(9), dp(12), dp(9));

        LinearLayout lblRow = new LinearLayout(this);
        lblRow.setOrientation(LinearLayout.HORIZONTAL);
        lblRow.setGravity(Gravity.CENTER_VERTICAL);
        View sw = new View(this);
        sw.setBackground(palette.roundRect(this, dotColor, 0, 2));
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(dp(8), dp(8));
        swlp.rightMargin = dp(6);
        lblRow.addView(sw, swlp);
        lblRow.addView(UiFactory.muted(this, label, palette, 11.5f));
        box.addView(lblRow);

        TextView val = UiFactory.title(this, "0 B/s", palette, 16);
        UiFactory.setTabular(val);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(4);
        box.addView(val, vlp);

        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (addRightMargin) blp.rightMargin = dp(8);
        row.addView(box, blp);
        return val;
    }

    // ---------------- Page 2: Devices ----------------

    private LinearLayout buildDevicesPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(14), dp(14), dp(14));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = dp(12);

        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(palette.roundRect(this, palette.card, palette.stroke, 10));
        seg.setPadding(dp(3), dp(3), dp(3), dp(3));

        devSubBtn = new TextView(this);
        devSubBtn.setText("已连接 (0)");
        devSubBtn.setTextSize(12.5f);
        devSubBtn.setTypeface(Typeface.DEFAULT_BOLD);
        devSubBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        devSubBtn.setOnClickListener(v -> {
            deviceSubTab = 0;
            renderDevicesSection(lastSnap);
        });

        blkSubBtn = new TextView(this);
        blkSubBtn.setText("黑名单 (0)");
        blkSubBtn.setTextSize(12.5f);
        blkSubBtn.setTypeface(Typeface.DEFAULT_BOLD);
        blkSubBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        blkSubBtn.setOnClickListener(v -> {
            deviceSubTab = 1;
            renderDevicesSection(lastSnap);
        });

        seg.addView(devSubBtn);
        seg.addView(blkSubBtn);
        header.addView(seg, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        devRefreshBtn = UiFactory.button(this, "刷新", palette.card, palette.stroke, palette.text, palette);
        devRefreshBtn.setTextSize(12);
        devRefreshBtn.setPadding(dp(12), dp(8), dp(12), dp(8));
        devRefreshBtn.setOnClickListener(v -> {
            engine.requestRefresh();
            toast("正在刷新设备列表…");
        });
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.leftMargin = dp(8);
        header.addView(devRefreshBtn, rblp);
        page.addView(header, hlp);

        deviceListContainer = new LinearLayout(this);
        deviceListContainer.setOrientation(LinearLayout.VERTICAL);
        page.addView(deviceListContainer);

        return page;
    }

    // ---------------- Page 3: Stealth & Settings ----------------

    private LinearLayout buildSettingsPage() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(14), dp(14), dp(14), dp(14));

        // Stealth Card
        LinearLayout stealthCard = UiFactory.card(this, palette);
        LinearLayout shHead = new LinearLayout(this);
        shHead.setOrientation(LinearLayout.HORIZONTAL);
        shHead.setGravity(Gravity.CENTER_VERTICAL);
        shHead.addView(UiFactory.title(this, "隐身模式", palette, 15),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        shHead.addView(UiFactory.badge(this, "防共享检测", palette.panel, palette.text2));
        stealthCard.addView(shHead);

        swIpv6 = addSwitchRow(stealthCard, "屏蔽 IPv6", "阻止下游设备获取独立 IPv6 地址（需 Root）", true);
        swMcast = addSwitchRow(stealthCard, "屏蔽组播探测", "丢弃 mDNS / LLMNR / NetBIOS / SSDP 广播包", true);
        swTtl = addSwitchRow(stealthCard, "TTL 归一", "将下游出站包 TTL 改写为统一固定值", false);

        swIpv6.setOnCheckedChangeListener((b, checked) -> { if (!bindingFlags) saveStealthFromUi(); });
        swMcast.setOnCheckedChangeListener((b, checked) -> { if (!bindingFlags) saveStealthFromUi(); });
        swTtl.setOnCheckedChangeListener((b, checked) -> { if (!bindingFlags) saveStealthFromUi(); });

        LinearLayout ttlRow = new LinearLayout(this);
        ttlRow.setOrientation(LinearLayout.HORIZONTAL);
        ttlRow.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        ttlRow.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.topMargin = dp(8);

        ttl64Btn = new TextView(this);
        ttl64Btn.setText("64 · 手机伪装");
        ttl64Btn.setGravity(Gravity.CENTER);
        ttl64Btn.setTextSize(12);
        ttl64Btn.setTypeface(Typeface.DEFAULT_BOLD);
        ttl64Btn.setPadding(0, dp(7), 0, dp(7));
        ttl64Btn.setOnClickListener(v -> applyTtlTarget(64));

        ttl128Btn = new TextView(this);
        ttl128Btn.setText("128 · 电脑伪装");
        ttl128Btn.setGravity(Gravity.CENTER);
        ttl128Btn.setTextSize(12);
        ttl128Btn.setTypeface(Typeface.DEFAULT_BOLD);
        ttl128Btn.setPadding(0, dp(7), 0, dp(7));
        ttl128Btn.setOnClickListener(v -> applyTtlTarget(128));

        ttlRow.addView(ttl64Btn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ttlRow.addView(ttl128Btn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        stealthCard.addView(ttlRow, trlp);
        page.addView(stealthCard);

        // Privilege & Guard Card
        LinearLayout privCard = UiFactory.card(this, palette);
        privCard.addView(UiFactory.title(this, "权限与能力矩阵", palette, 15));
        TextView privHint = UiFactory.muted(this, "优先使用 Root；无 Root 时支持 Shizuku 免 Root 提权，或只读降级查看。", palette, 11.5f);
        LinearLayout.LayoutParams phlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phlp.topMargin = dp(3);
        phlp.bottomMargin = dp(8);
        privCard.addView(privHint, phlp);

        capHotspotBadge = addCapRow(privCard, "热点开关与重启");
        capArpBadge = addCapRow(privCard, "完整设备与 ARP 发现");
        capBlockBadge = addCapRow(privCard, "MAC + IP 双向封禁");
        capLimitBadge = addCapRow(privCard, "单设备限速与 P1–P5 优先级");
        capStealthBadge = addCapRow(privCard, "IPv6 / 组播屏蔽与 TTL 改写");

        LinearLayout privBtns = new LinearLayout(this);
        privBtns.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pblp.topMargin = dp(10);
        pblp.bottomMargin = dp(8);

        TextView recheckRoot = UiFactory.button(this, "重检 Root", palette.panel, palette.stroke, palette.text, palette);
        TextView reqShizuku = UiFactory.button(this, "Shizuku 授权", palette.panel, palette.stroke, palette.text, palette);
        recheckRoot.setOnClickListener(v -> {
            engine.reprobePrivileges();
            toast("正在重新检测 Root…");
        });
        reqShizuku.setOnClickListener(v -> {
            if (!priv.isShizukuAvailable()) {
                toast("未检测到运行中的 Shizuku 服务");
            } else if (!priv.requestShizukuPermission()) {
                toast("请在 Shizuku 应用中手动授予 kwifi 权限");
            } else {
                toast("已发起 Shizuku 授权请求");
            }
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        half.rightMargin = dp(8);
        privBtns.addView(recheckRoot, half);
        privBtns.addView(reqShizuku, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        privCard.addView(privBtns, pblp);

        swOfflineHotspot = addSwitchRow(privCard, "未联网也能开启热点", "未检测到外网上行时直接创建本地 SoftAP（默认开启）", true);
        swOfflineHotspot.setOnCheckedChangeListener((b, checked) -> {
            if (bindingFlags) return;
            runAction(() -> engine.updateOfflineHotspot(checked));
        });

        swGuard = addSwitchRow(privCard, "后台常驻守护", "常驻低功耗通知栏并保持规则监控（关闭即零后台）", false);
        swGuard.setOnCheckedChangeListener((b, checked) -> {
            if (bindingFlags) return;
            store.setGuardEnabled(checked);
            try {
                GuardService.sync(this, checked);
                requestNotifPermIfNeeded();
                toast(checked ? "已开启后台守护" : "已关闭后台守护");
            } catch (Throwable t) {
                toast("守护服务操作失败: " + t.getMessage());
            }
        });
        page.addView(privCard);

        // Theme, Memory & Diagnostics Card
        LinearLayout miscCard = UiFactory.card(this, palette);
        miscCard.addView(UiFactory.title(this, "外观与内存诊断", palette, 15));

        LinearLayout themeSeg = new LinearLayout(this);
        themeSeg.setOrientation(LinearLayout.HORIZONTAL);
        themeSeg.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        themeSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams tslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tslp.topMargin = dp(10);
        tslp.bottomMargin = dp(10);

        themeSysBtn = makeThemeSegBtn(themeSeg, "跟随系统", ConfigStore.THEME_SYSTEM);
        themeLightBtn = makeThemeSegBtn(themeSeg, "浅色", ConfigStore.THEME_LIGHT);
        themeDarkBtn = makeThemeSegBtn(themeSeg, "深色", ConfigStore.THEME_DARK);
        miscCard.addView(themeSeg, tslp);

        LinearLayout memBox = new LinearLayout(this);
        memBox.setOrientation(LinearLayout.VERTICAL);
        memBox.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        memBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        memText = UiFactory.title(this, "PSS 内存占用: —", palette, 13.5f);
        UiFactory.setTabular(memText);
        memBox.addView(memText);
        TextView memNote = UiFactory.muted(this, "纯 Android 原生视图架构 · 零 WebView / 零 Compose / 零冗余图片", palette, 11);
        LinearLayout.LayoutParams mnlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mnlp.topMargin = dp(3);
        memBox.addView(memNote, mnlp);
        miscCard.addView(memBox);

        TextView diagBtn = UiFactory.button(this, "运行环境诊断", palette.primary, 0, palette.primaryInk, palette);
        LinearLayout.LayoutParams dblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dblp.topMargin = dp(10);
        diagBtn.setOnClickListener(v -> showDoctorDialog());
        miscCard.addView(diagBtn, dblp);
        page.addView(miscCard);

        // Collapsible Log Card
        LinearLayout logCard = UiFactory.card(this, palette);
        LinearLayout logHead = new LinearLayout(this);
        logHead.setOrientation(LinearLayout.HORIZONTAL);
        logHead.setGravity(Gravity.CENTER_VERTICAL);
        logHead.addView(UiFactory.title(this, "运行日志", palette, 14),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        logToggleLabel = UiFactory.muted(this, logsExpanded ? "收起" : "展开", palette, 12);
        logHead.addView(logToggleLabel);

        logBody = new TextView(this);
        logBody.setTypeface(Typeface.MONOSPACE);
        logBody.setTextSize(11);
        logBody.setTextColor(palette.text2);
        logBody.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 8));
        logBody.setPadding(dp(10), dp(8), dp(10), dp(8));
        logBody.setVisibility(logsExpanded ? View.VISIBLE : View.GONE);
        LinearLayout.LayoutParams lblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lblp.topMargin = dp(10);

        logHead.setOnClickListener(v -> {
            logsExpanded = !logsExpanded;
            logToggleLabel.setText(logsExpanded ? "收起" : "展开");
            logBody.setVisibility(logsExpanded ? View.VISIBLE : View.GONE);
        });
        logCard.addView(logHead);
        logCard.addView(logBody, lblp);
        page.addView(logCard);

        return page;
    }

    private TextView makeThemeSegBtn(LinearLayout parent, String label, String mode) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(12);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, dp(7), 0, dp(7));
        tv.setOnClickListener(v -> {
            if (!mode.equals(store.getThemeMode())) {
                store.setThemeMode(mode);
                buildRootUi();
            }
        });
        parent.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return tv;
    }

    private Switch addSwitchRow(LinearLayout parent, String title, String desc, boolean addDivider) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout copy = new LinearLayout(this);
        copy.setOrientation(LinearLayout.VERTICAL);
        TextView t = UiFactory.title(this, title, palette, 13.5f);
        copy.addView(t);
        TextView d = UiFactory.muted(this, desc, palette, 11.5f);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dlp.topMargin = dp(2);
        copy.addView(d, dlp);

        row.addView(copy, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = UiFactory.styledSwitch(this, palette);
        row.addView(sw);
        parent.addView(row);
        if (addDivider) parent.addView(UiFactory.divider(this, palette));
        return sw;
    }

    private TextView addCapRow(LinearLayout parent, String label) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, dp(6));

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12.5f);
        tv.setTextColor(palette.text);
        row.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = UiFactory.badge(this, "—", palette.panel, palette.text2);
        row.addView(badge);
        parent.addView(row);
        return badge;
    }

    // ---------------- Render Snapshot ----------------

    private void renderSnapshot(StatusSnapshot s) {
        if (s == null) return;
        bindingFlags = true;
        try {
            // Topbar Privilege Badge
            if (s.privilegeMode == PrivilegeMode.ROOT) {
                UiFactory.styleBadge(this, privBadge, "ROOT", palette.okBg, palette.okInk);
            } else if (s.privilegeMode == PrivilegeMode.SHIZUKU) {
                UiFactory.styleBadge(this, privBadge, "SHIZUKU", palette.downFill, palette.down);
            } else {
                UiFactory.styleBadge(this, privBadge, "只读模式", palette.warnBg, palette.warnInk);
            }

            // Overview Hero
            GradientDrawable sd = new GradientDrawable();
            sd.setShape(GradientDrawable.OVAL);
            sd.setColor(s.active ? palette.ok : palette.muted);
            statusDot.setBackground(sd);

            statusTitle.setText(s.active ? "热点运行中" : "热点已关闭");
            String ifaceInfo;
            if (s.active && s.uplinkIface.isEmpty()) {
                ifaceInfo = (s.apIface.isEmpty() ? "离线热点运行中" : ("AP " + s.apIface)) + " · 未联网本地模式";
            } else if (s.apIface.isEmpty()) {
                ifaceInfo = s.privilegeMode == PrivilegeMode.NONE
                        ? "只读模式 · 点击「系统热点」管理开关"
                        : "开启后下游设备即可接入（支持未联网本地热点）";
            } else {
                ifaceInfo = "AP " + s.apIface + (s.uplinkIface.isEmpty() ? "" : " · 上行 " + s.uplinkIface);
            }
            statusSub.setText(ifaceInfo);

            powerBtn.setText(s.active ? "关闭热点" : "开启热点");
            powerBtn.setTextColor(s.active ? Color.WHITE : palette.primaryInk);
            powerBtn.setBackground(palette.clickableRoundRect(
                    this, s.active ? palette.ok : palette.primary, 0, 10));

            HotspotConfig hcfg = engine.getHotspotConfig();
            kvSsid.setText(!s.ssid.isEmpty() ? s.ssid : (hcfg.ssid.isEmpty() ? "未设置" : hcfg.ssid));
            renderPasswordField(hcfg.password);
            kvBand.setText("2.4".equals(hcfg.band) ? "2.4 GHz" : "5".equals(hcfg.band) ? "5 GHz" : "自动");
            kvUplink.setText(s.uplinkIface.isEmpty() ? "—" : (s.uplinkIface + (s.uplinkIp.isEmpty() ? "" : " " + s.uplinkIp)));

            kpiDown.setText(HotspotEngine.formatRate(s.inBps));
            kpiUp.setText(HotspotEngine.formatRate(s.outBps));
            sparkline.setSamples(s.history);

            int online = 0, blocked = 0;
            for (DeviceInfo c : s.clients) {
                if (c.online) online++;
                if (c.blocked) blocked++;
            }
            telemetrySummary.setText("在线 " + online + " · 封禁 " + blocked + " · " + s.shapingBackend);

            if (!totalMbpsInput.hasFocus()) {
                totalMbpsInput.setText(hcfg.totalMbps > 0 ? trimNum(hcfg.totalMbps) : "");
            }
            for (int i = 0; i < 5; i++) {
                boolean sel = (hcfg.hostPrio == i + 1);
                prioBtns[i].setTextColor(sel ? palette.primaryInk : palette.text2);
                prioBtns[i].setBackground(sel ? palette.roundRect(this, palette.primary, 0, 7) : null);
            }

            // Devices Tab
            renderDevicesSection(s);

            // Settings Tab
            StealthConfig scfg = engine.getStealthConfig();
            swIpv6.setChecked(scfg.blockIpv6);
            swMcast.setChecked(scfg.blockMulticast);
            swTtl.setChecked(scfg.ttlMode == 64 || scfg.ttlMode == 128);
            int targetTtl = (scfg.ttlMode == 64) ? 64 : 128;
            ttl64Btn.setTextColor(targetTtl == 64 ? palette.primaryInk : palette.text2);
            ttl64Btn.setBackground(targetTtl == 64 ? palette.roundRect(this, palette.primary, 0, 7) : null);
            ttl128Btn.setTextColor(targetTtl == 128 ? palette.primaryInk : palette.text2);
            ttl128Btn.setBackground(targetTtl == 128 ? palette.roundRect(this, palette.primary, 0, 7) : null);

            boolean canCtrl = (s.privilegeMode == PrivilegeMode.ROOT || s.privilegeMode == PrivilegeMode.SHIZUKU);
            boolean isRoot = (s.privilegeMode == PrivilegeMode.ROOT);
            paintCapBadge(capHotspotBadge, canCtrl, "Root / Shizuku");
            paintCapBadge(capArpBadge, canCtrl, "Root / Shizuku");
            paintCapBadge(capBlockBadge, isRoot, "需 Root");
            paintCapBadge(capLimitBadge, isRoot, "需 Root");
            paintCapBadge(capStealthBadge, isRoot, "需 Root");

            swOfflineHotspot.setChecked(hcfg.offlineHotspot);
            swGuard.setChecked(store.isGuardEnabled());

            String tm = store.getThemeMode();
            paintThemeSeg(themeSysBtn, ConfigStore.THEME_SYSTEM.equals(tm));
            paintThemeSeg(themeLightBtn, ConfigStore.THEME_LIGHT.equals(tm));
            paintThemeSeg(themeDarkBtn, ConfigStore.THEME_DARK.equals(tm));

            if (s.pssKb > 0) {
                memText.setText(String.format(Locale.ROOT, "PSS 内存占用: %.1f MB (%d KB)",
                        s.pssKb / 1024.0, s.pssKb));
            }

            if (s.logs != null && !s.logs.isEmpty()) {
                logToggleLabel.setText((logsExpanded ? "收起" : "展开") + " (" + s.logs.size() + ")");
                StringBuilder lsb = new StringBuilder();
                for (String line : s.logs) lsb.append(line).append('\n');
                logBody.setText(lsb.toString().trim());
            } else {
                logToggleLabel.setText(logsExpanded ? "收起 (0)" : "展开 (0)");
                logBody.setText("暂无日志");
            }
        } finally {
            bindingFlags = false;
        }
    }

    private void renderPasswordField(String pw) {
        if (pw == null || pw.isEmpty()) {
            kvPass.setText("未保存");
        } else if (showPass) {
            kvPass.setText(pw);
        } else {
            kvPass.setText("••••••••");
        }
    }

    private void paintCapBadge(TextView tv, boolean supported, String needText) {
        if (supported) {
            UiFactory.styleBadge(this, tv, "可用", palette.okBg, palette.okInk);
        } else {
            UiFactory.styleBadge(this, tv, needText, palette.warnBg, palette.warnInk);
        }
    }

    private void paintThemeSeg(TextView tv, boolean active) {
        tv.setTextColor(active ? palette.primaryInk : palette.text2);
        tv.setBackground(active ? palette.roundRect(this, palette.primary, 0, 7) : null);
    }

    private void renderDevicesSection(StatusSnapshot s) {
        List<DeviceInfo> all = s != null && s.clients != null ? s.clients : new ArrayList<>();
        List<DeviceInfo> blockedList = new ArrayList<>();
        int onlineCount = 0;
        for (DeviceInfo d : all) {
            if (d.online) onlineCount++;
            if (d.blocked) blockedList.add(d);
        }

        devSubBtn.setText("已连接 (" + onlineCount + "/" + all.size() + ")");
        blkSubBtn.setText("黑名单 (" + blockedList.size() + ")");

        devSubBtn.setTextColor(deviceSubTab == 0 ? palette.primaryInk : palette.text2);
        devSubBtn.setBackground(deviceSubTab == 0 ? palette.roundRect(this, palette.primary, 0, 7) : null);
        blkSubBtn.setTextColor(deviceSubTab == 1 ? palette.primaryInk : palette.text2);
        blkSubBtn.setBackground(deviceSubTab == 1 ? palette.roundRect(this, palette.primary, 0, 7) : null);

        List<DeviceInfo> shown = (deviceSubTab == 0) ? all : blockedList;
        StringBuilder sig = new StringBuilder(64);
        sig.append(deviceSubTab).append('|').append(palette.dark ? 'd' : 'l');
        for (DeviceInfo d : shown) {
            sig.append(';').append(d.mac).append(',').append(d.online).append(',').append(d.blocked)
                    .append(',').append(d.inBps).append(',').append(d.outBps).append(',').append(d.drops)
                    .append(',').append(d.displayName).append(',').append(d.ip);
            if (d.rule != null) {
                sig.append(',').append(d.rule.downMbps).append(',').append(d.rule.upMbps)
                        .append(',').append(d.rule.prio).append(',').append(d.rule.note);
            }
        }
        String nextSig = sig.toString();
        if (nextSig.equals(lastDevicesSig) && deviceListContainer.getChildCount() > 0) {
            return;
        }
        lastDevicesSig = nextSig;

        deviceListContainer.removeAllViews();
        if (shown.isEmpty()) {
            LinearLayout empty = UiFactory.card(this, palette);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(dp(20), dp(28), dp(20), dp(28));
            TextView et = UiFactory.title(this, deviceSubTab == 0 ? "暂无已连接设备" : "黑名单为空", palette, 14);
            empty.addView(et);
            TextView es = UiFactory.muted(this,
                    deviceSubTab == 0 ? "开启热点后，接入的设备将出现在此列表" : "在设备卡片点击「封禁」即可加入黑名单",
                    palette, 12);
            LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            elp.topMargin = dp(4);
            empty.addView(es, elp);
            deviceListContainer.addView(empty);
            return;
        }

        for (DeviceInfo d : shown) {
            deviceListContainer.addView(buildDeviceCard(d));
        }
    }

    private View buildDeviceCard(DeviceInfo d) {
        LinearLayout card = UiFactory.card(this, palette);
        if (d.blocked) {
            card.setBackground(palette.roundRect(this, palette.card, palette.danger, 14));
        }

        // Top row
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView avatar = new TextView(this);
        avatar.setText(d.kind.isEmpty() ? "设" : d.kind.substring(0, 1));
        avatar.setTextSize(13);
        avatar.setTypeface(Typeface.DEFAULT_BOLD);
        avatar.setTextColor(palette.text);
        avatar.setGravity(Gravity.CENTER);
        avatar.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        LinearLayout.LayoutParams avlp = new LinearLayout.LayoutParams(dp(36), dp(36));
        avlp.rightMargin = dp(10);
        top.addView(avatar, avlp);

        LinearLayout idCol = new LinearLayout(this);
        idCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout nameRow = new LinearLayout(this);
        nameRow.setOrientation(LinearLayout.HORIZONTAL);
        nameRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView nameTv = UiFactory.title(this, d.displayName, palette, 14);
        nameTv.setSingleLine(true);
        nameTv.setEllipsize(TextUtils.TruncateAt.END);
        nameRow.addView(nameTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String stateText = d.blocked ? "已封禁" : (d.online ? "在线" : "离线");
        int sBg = d.blocked ? palette.dangerBg : (d.online ? palette.okBg : palette.panel);
        int sFg = d.blocked ? palette.dangerInk : (d.online ? palette.okInk : palette.muted);
        TextView stateBadge = UiFactory.badge(this, stateText, sBg, sFg);
        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.leftMargin = dp(6);
        nameRow.addView(stateBadge, sblp);
        idCol.addView(nameRow);

        String sub = d.online
                ? ("↓ " + HotspotEngine.formatRate(d.inBps) + " · ↑ " + HotspotEngine.formatRate(d.outBps))
                : "当前离线";
        TextView rateTv = UiFactory.muted(this, sub, palette, 11.5f);
        UiFactory.setTabular(rateTv);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = dp(2);
        idCol.addView(rateTv, rlp);
        top.addView(idCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView blkBtn = UiFactory.button(this, d.blocked ? "解封" : "封禁",
                d.blocked ? palette.panel : palette.dangerBg,
                d.blocked ? palette.stroke : 0,
                d.blocked ? palette.text : palette.dangerInk, palette);
        blkBtn.setTextSize(11.5f);
        blkBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        blkBtn.setOnClickListener(v -> {
            DeviceRule r = copyRule(d.rule);
            r.blocked = !d.blocked;
            runAction(() -> engine.updateDeviceRule(r));
        });
        LinearLayout.LayoutParams bblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bblp.leftMargin = dp(8);
        top.addView(blkBtn, bblp);
        card.addView(top);

        // Middle metadata row
        StringBuilder meta = new StringBuilder();
        meta.append(d.ip == null || d.ip.isEmpty() ? "无 IP" : d.ip);
        meta.append("  ·  ").append(d.mac.toUpperCase(Locale.ROOT));
        if (d.randomMac) meta.append(" (随机)");
        if (d.blocked) meta.append("  ·  已拦截 ").append(d.drops).append(" 包");
        if (d.rule != null && !d.rule.note.isEmpty()) meta.append("\n备注: ").append(d.rule.note);

        TextView metaTv = UiFactory.muted(this, meta.toString(), palette, 11.5f);
        metaTv.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(8);
        mlp.bottomMargin = dp(8);
        card.addView(metaTv, mlp);

        // Bottom limit summary + Edit button
        LinearLayout bot = new LinearLayout(this);
        bot.setOrientation(LinearLayout.HORIZONTAL);
        bot.setGravity(Gravity.CENTER_VERTICAL);
        bot.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        bot.setPadding(dp(10), dp(7), dp(8), dp(7));

        String downStr = (d.rule != null && d.rule.downMbps > 0) ? trimNum(d.rule.downMbps) + "M" : "不限";
        String upStr = (d.rule != null && d.rule.upMbps > 0) ? trimNum(d.rule.upMbps) + "M" : "不限";
        int pVal = d.rule != null ? d.rule.prio : 3;
        TextView limTv = UiFactory.muted(this, "下载 " + downStr + "  ·  上传 " + upStr + "  ·  P" + pVal, palette, 12);
        UiFactory.setTabular(limTv);
        bot.addView(limTv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView editBtn = UiFactory.button(this, "编辑限速 / 备注", palette.card, palette.stroke, palette.text, palette);
        editBtn.setTextSize(11.5f);
        editBtn.setPadding(dp(10), dp(5), dp(10), dp(5));
        editBtn.setOnClickListener(v -> showDeviceEditDialog(d));
        bot.addView(editBtn);

        card.addView(bot);
        return card;
    }

    // ---------------- Dialogs ----------------

    private Dialog makeCleanDialog() {
        Dialog dlg = new Dialog(this);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);
        if (dlg.getWindow() != null) {
            dlg.getWindow().setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        return dlg;
    }

    private void showNetworkDialog() {
        Dialog dlg = makeCleanDialog();
        LinearLayout box = UiFactory.card(this, palette);
        box.setBackground(palette.roundRect(this, palette.card, palette.strokeStrong, 16));

        box.addView(UiFactory.title(this, "热点网络配置", palette, 16));
        TextView sub = UiFactory.muted(this, "保存后如热点运行中将自动按新配置重启。", palette, 12);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(3);
        slp.bottomMargin = dp(12);
        box.addView(sub, slp);

        HotspotConfig cfg = engine.getHotspotConfig();
        EditText ssidEt = addDialogField(box, "热点名称 (SSID)", cfg.ssid, false);
        EditText passEt = addDialogField(box, "密码（8–63 位）", cfg.password, false);

        TextView bandLbl = UiFactory.muted(this, "频段选择", palette, 12);
        box.addView(bandLbl);
        final String[] chosenBand = {cfg.band};
        LinearLayout bandSeg = new LinearLayout(this);
        bandSeg.setOrientation(LinearLayout.HORIZONTAL);
        bandSeg.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        bandSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams bslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bslp.topMargin = dp(5);
        bslp.bottomMargin = dp(14);

        final TextView[] bBtns = new TextView[3];
        final String[] bVals = {"auto", "2.4", "5"};
        final String[] bTitles = {"自动", "2.4 GHz", "5 GHz"};
        Runnable syncBand = () -> {
            for (int i = 0; i < 3; i++) {
                boolean active = bVals[i].equals(chosenBand[0]);
                bBtns[i].setTextColor(active ? palette.primaryInk : palette.text2);
                bBtns[i].setBackground(active ? palette.roundRect(this, palette.primary, 0, 7) : null);
            }
        };
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            TextView tv = new TextView(this);
            tv.setText(bTitles[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(12);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(0, dp(7), 0, dp(7));
            tv.setOnClickListener(v -> {
                chosenBand[0] = bVals[idx];
                syncBand.run();
            });
            bandSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            bBtns[i] = tv;
        }
        syncBand.run();
        box.addView(bandSeg, bslp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancel = UiFactory.button(this, "取消", palette.panel, palette.stroke, palette.text, palette);
        TextView save = UiFactory.button(this, "保存配置", palette.primary, 0, palette.primaryInk, palette);
        cancel.setOnClickListener(v -> dlg.dismiss());
        save.setOnClickListener(v -> {
            String ssid = ssidEt.getText().toString().trim();
            String pass = passEt.getText().toString();
            if (ssid.isEmpty()) {
                toast("请输入热点名称");
                return;
            }
            if (!pass.isEmpty() && pass.length() < 8) {
                toast("密码长度需 8 位及以上");
                return;
            }
            dlg.dismiss();
            runAction(() -> engine.updateHotspotConfig(ssid, pass, chosenBand[0]));
        });
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.rightMargin = dp(8);
        actions.addView(cancel, clp);
        actions.addView(save, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(actions);

        dlg.setContentView(box, new ViewGroup.LayoutParams(dp(336), ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.show();
    }

    private void showDeviceEditDialog(DeviceInfo d) {
        Dialog dlg = makeCleanDialog();
        LinearLayout box = UiFactory.card(this, palette);
        box.setBackground(palette.roundRect(this, palette.card, palette.strokeStrong, 16));

        box.addView(UiFactory.title(this, "设备规则设置", palette, 16));
        TextView hint = UiFactory.muted(this, (d.ip.isEmpty() ? "—" : d.ip) + " · " + d.mac.toUpperCase(Locale.ROOT), palette, 11.5f);
        hint.setTypeface(Typeface.MONOSPACE);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(3);
        hlp.bottomMargin = dp(12);
        box.addView(hint, hlp);

        DeviceRule cur = d.rule != null ? d.rule : new DeviceRule();
        EditText aliasEt = addDialogField(box, "设备别名", cur.alias, false);
        EditText noteEt = addDialogField(box, "备注信息", cur.note, false);
        EditText downEt = addDialogField(box, "下载限速 Mbps (0 = 不限)", cur.downMbps > 0 ? trimNum(cur.downMbps) : "0", true);
        EditText upEt = addDialogField(box, "上传限速 Mbps (0 = 不限)", cur.upMbps > 0 ? trimNum(cur.upMbps) : "0", true);

        TextView pLbl = UiFactory.muted(this, "优先级", palette, 12);
        box.addView(pLbl);
        final int[] prioVal = {cur.prio >= 1 && cur.prio <= 5 ? cur.prio : 3};
        LinearLayout pSeg = new LinearLayout(this);
        pSeg.setOrientation(LinearLayout.HORIZONTAL);
        pSeg.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        pSeg.setPadding(dp(3), dp(3), dp(3), dp(3));
        LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pslp.topMargin = dp(5);
        pslp.bottomMargin = dp(14);
        final TextView[] pBtns = new TextView[5];
        Runnable syncP = () -> {
            for (int i = 0; i < 5; i++) {
                boolean active = (prioVal[0] == i + 1);
                pBtns[i].setTextColor(active ? palette.primaryInk : palette.text2);
                pBtns[i].setBackground(active ? palette.roundRect(this, palette.primary, 0, 7) : null);
            }
        };
        for (int i = 0; i < 5; i++) {
            final int pv = i + 1;
            TextView tv = new TextView(this);
            tv.setText("P" + pv);
            tv.setGravity(Gravity.CENTER);
            tv.setTextSize(12);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setPadding(0, dp(7), 0, dp(7));
            tv.setOnClickListener(v -> {
                prioVal[0] = pv;
                syncP.run();
            });
            pSeg.addView(tv, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            pBtns[i] = tv;
        }
        syncP.run();
        box.addView(pSeg, pslp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        if (!d.online) {
            TextView del = UiFactory.button(this, "删除", palette.dangerBg, 0, palette.dangerInk, palette);
            del.setOnClickListener(v -> {
                dlg.dismiss();
                runAction(() -> engine.deleteDeviceRecord(d.mac));
            });
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            dlp.rightMargin = dp(6);
            actions.addView(del, dlp);
        }
        TextView cancel = UiFactory.button(this, "取消", palette.panel, palette.stroke, palette.text, palette);
        cancel.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.rightMargin = dp(6);
        actions.addView(cancel, clp);

        TextView save = UiFactory.button(this, "保存", palette.primary, 0, palette.primaryInk, palette);
        save.setOnClickListener(v -> {
            DeviceRule updated = copyRule(cur);
            updated.mac = d.mac;
            updated.alias = aliasEt.getText().toString().trim();
            updated.note = noteEt.getText().toString().trim();
            updated.downMbps = parseDoubleSafe(downEt.getText().toString());
            updated.upMbps = parseDoubleSafe(upEt.getText().toString());
            updated.prio = prioVal[0];
            dlg.dismiss();
            runAction(() -> engine.updateDeviceRule(updated));
        });
        actions.addView(save, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(actions);

        dlg.setContentView(box, new ViewGroup.LayoutParams(dp(340), ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.show();
    }

    private void showDoctorDialog() {
        Dialog dlg = makeCleanDialog();
        LinearLayout box = UiFactory.card(this, palette);
        box.setBackground(palette.roundRect(this, palette.card, palette.strokeStrong, 16));
        box.addView(UiFactory.title(this, "环境诊断报告", palette, 16));

        ScrollView sv = new ScrollView(this);
        TextView out = new TextView(this);
        out.setText("正在采集运行环境…");
        out.setTypeface(Typeface.MONOSPACE);
        out.setTextSize(11.5f);
        out.setTextColor(palette.text);
        out.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 9));
        out.setPadding(dp(10), dp(10), dp(10), dp(10));
        sv.addView(out);
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(240));
        svlp.topMargin = dp(10);
        svlp.bottomMargin = dp(12);
        box.addView(sv, svlp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView copy = UiFactory.button(this, "复制报告", palette.panel, palette.stroke, palette.text, palette);
        TextView close = UiFactory.button(this, "关闭", palette.primary, 0, palette.primaryInk, palette);
        copy.setOnClickListener(v -> copyText("诊断报告", out.getText().toString()));
        close.setOnClickListener(v -> dlg.dismiss());
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.rightMargin = dp(8);
        actions.addView(copy, clp);
        actions.addView(close, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(actions);

        dlg.setContentView(box, new ViewGroup.LayoutParams(dp(344), ViewGroup.LayoutParams.WRAP_CONTENT));
        dlg.show();

        actionExecutor.execute(() -> {
            String report = engine.runDoctor();
            uiHandler.post(() -> out.setText(report));
        });
    }

    private EditText addDialogField(LinearLayout parent, String label, String initial, boolean numeric) {
        TextView lbl = UiFactory.muted(this, label, palette, 12);
        parent.addView(lbl);

        EditText et = new EditText(this);
        et.setText(initial == null ? "" : initial);
        et.setTextColor(palette.text);
        et.setTextSize(13.5f);
        if (numeric) {
            et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        } else {
            et.setSingleLine(true);
        }
        et.setBackground(palette.roundRect(this, palette.panel, palette.stroke, 8));
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(10);
        parent.addView(et, lp);
        return et;
    }

    // ---------------- Helpers ----------------

    private void saveStealthFromUi() {
        StealthConfig sc = engine.getStealthConfig();
        sc.blockIpv6 = swIpv6.isChecked();
        sc.blockMulticast = swMcast.isChecked();
        int target = (sc.ttlMode == 64) ? 64 : 128;
        sc.ttlMode = swTtl.isChecked() ? target : 0;
        runAction(() -> engine.updateStealth(sc));
    }

    private void applyTtlTarget(int target) {
        StealthConfig sc = engine.getStealthConfig();
        sc.ttlMode = target;
        if (!swTtl.isChecked()) {
            bindingFlags = true;
            swTtl.setChecked(true);
            bindingFlags = false;
        }
        runAction(() -> engine.updateStealth(sc));
    }

    private void openSystemHotspotSettings() {
        Intent[] intents = new Intent[]{
                new Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
                new Intent(Settings.ACTION_WIRELESS_SETTINGS)
        };
        for (Intent i : intents) {
            try {
                startActivity(i);
                return;
            } catch (Exception ignored) {}
        }
        toast("无法直接打开系统热点设置，请从系统设置进入。");
    }

    private interface ActionTask {
        ActionResult run();
    }

    private void runAction(ActionTask task) {
        actionExecutor.execute(() -> {
            ActionResult r = task.run();
            uiHandler.post(() -> {
                if (r != null && r.message != null && !r.message.isEmpty()) {
                    toast(r.message);
                }
            });
        });
    }

    private void copyText(String label, String text) {
        if (text == null || text.isEmpty() || "—".equals(text)) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text));
            toast("已复制" + label);
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(float v) {
        return ThemePalette.dp(this, v);
    }

    private static DeviceRule copyRule(DeviceRule src) {
        DeviceRule r = new DeviceRule();
        if (src != null) {
            r.mac = src.mac;
            r.alias = src.alias;
            r.note = src.note;
            r.downMbps = src.downMbps;
            r.upMbps = src.upMbps;
            r.prio = src.prio;
            r.blocked = src.blocked;
            r.lastSeen = src.lastSeen;
            r.lastIp = src.lastIp;
            r.lastHostname = src.lastHostname;
        }
        return r;
    }

    private static double parseDoubleSafe(String s) {
        if (s == null || s.trim().isEmpty()) return 0;
        try {
            return Math.max(0, Double.parseDouble(s.trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String trimNum(double v) {
        if (Math.abs(v - Math.round(v)) < 1e-6) {
            return String.valueOf(Math.round(v));
        }
        return String.format(Locale.ROOT, "%.1f", v);
    }
}

package com.rea.tools;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 100% pure native Android Activity for REA Tools (zero WebView, zero Termux).
 * Embeds ARM64 Node.js v26.15.1 (lib/arm64-v8a/libnode_bin.so) and rea-agents v7.2.0.
 */
public class MainActivity extends Activity implements RuntimeManager.Listener {
    private static final String PREFS_NAME = "rea_tools_prefs";
    private static final int REQ_PICK_FILES = 1001;

    private final ExecutorService executor = Executors.newCachedThreadPool();
    private CatalogStore catalog = new CatalogStore();
    private TargetStore targetStore;
    private RuntimeManager runtimeManager;
    private SharedPreferences prefs;
    private DeviceProfile deviceProfile;

    // App state
    private int activeTab = 0; // 0=Home, 1=Tools, 2=Upload, 3=Config, 4=Docs
    private final Set<String> selectedFamilies = new LinkedHashSet<>();
    private String outputProfile = "off";
    private String catalogProfile = "full";
    private int timeoutSeconds = 450;
    private String bridgeUrl = "";
    private String activeFamilyFilter = "__all__";
    private String toolSearch = "";
    private boolean selectedOnly = false;
    private JSONObject lastHealth = null;
    private boolean catalogLoaded = false;

    // Persistent shell chrome (PCAPdroid Material Dashboard)
    private TextView headerSubtitle;
    private TextView statusPill;
    private Button appBarToggleBtn;
    private FrameLayout contentFrame;
    private final View[] tabPages = new View[5];
    private final TextView[] navButtons = new TextView[5];
    private final View[] navIndicators = new View[5];

    // Status dashboard dynamic refs
    private TextView statusOrbTv, statusOrbSubTv;
    private TextView homeCountTv, homeBytesTv, homeTargetsCountTv, homeOutputChip, homeCatalogChip;
    private TextView deviceBadgeTv, deviceDetailsTv;
    private TextView rtStateChip, rtMessageTv, rtLogsTv, cliMetaTv, cliOutTv, liveOutTitle, liveOutTv;
    private ProgressBar rtProgress;
    private LinearLayout homeMetersBox, liveOutCard;
    private EditText cliArgsEt;

    // Dedicated LOG tab ref
    private TextView logTabConsoleTv;

    // Tools dynamic refs
    private LinearLayout familyChipsRow, toolsListContainer;
    private TextView toolsCountTv;

    // Upload dynamic refs
    private LinearLayout targetsListContainer;
    private TextView uploadStatusTv, targetsHeaderTv;

    // Config dynamic refs
    private TextView cfgFamilyChip, cfgStatusTv, genJsonTv, genTomlTv, genCmdTv;
    private LinearLayout familyCheckboxContainer;
    private EditText timeoutEt;
    private RadioButton rbOutOff, rbOutCompact, rbCatFull, rbCatHotCold;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Window w = getWindow();
        if (w != null) {
            w.setStatusBarColor(UiKit.BG);
            w.setNavigationBarColor(UiKit.BG);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                w.getDecorView().setSystemUiVisibility(0);
            }
        }

        prefs = getSharedPreferences(PREFS_NAME, MODE_PRIVATE);
        restoreConfig();
        deviceProfile = DeviceProfile.detect(this);
        targetStore = new TargetStore(this);
        runtimeManager = new RuntimeManager(this, this);

        setContentView(buildRootView());
        switchTab(0);

        executor.execute(() -> {
            try {
                catalog.loadFromAssets(this);
                catalogLoaded = true;
            } catch (Exception e) {
                runOnUiThread(() -> toast("Catalog load failed: " + e.getMessage()));
            }
            runOnUiThread(this::bindAllViews);
        });

        runtimeManager.startAsync(false);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        rebuildForDetectedDevice();
    }

    private void rebuildForDetectedDevice() {
        int prevTab = activeTab;
        deviceProfile = DeviceProfile.detect(this);
        setContentView(buildRootView());
        if (catalogLoaded) {
            bindAllViews();
        } else {
            refreshHome();
            refreshTargetsList();
        }
        onStatus(runtimeManager.getState(), runtimeManager.getMessage(),
                runtimeManager.getProgress(), runtimeManager.getBridgeUrl());
        switchTab(prevTab);
    }

    private void bindAllViews() {
        refreshHome();
        rebuildToolsTabContent();
        rebuildConfigFamilies();
        refreshConfigOutputs();
        rebuildDocsPage();
        refreshTargetsList();
    }

    private void restoreConfig() {
        String famRaw = prefs.getString("families", "session,artifact");
        selectedFamilies.clear();
        if (!famRaw.trim().isEmpty()) {
            for (String f : famRaw.split(",")) {
                String t = f.trim();
                if (!t.isEmpty()) selectedFamilies.add(t);
            }
        }
        String op = prefs.getString("outputProfile", "off");
        outputProfile = "compact".equals(op) ? "compact" : "off";
        String cp = prefs.getString("catalogProfile", "full");
        catalogProfile = "hot-cold".equals(cp) ? "hot-cold" : "full";
        timeoutSeconds = Math.max(10, Math.min(3600, prefs.getInt("timeoutSeconds", 450)));
    }

    private void saveConfig() {
        prefs.edit()
                .putString("families", TextUtils.join(",", selectedFamilies))
                .putString("outputProfile", outputProfile)
                .putString("catalogProfile", catalogProfile)
                .putInt("timeoutSeconds", timeoutSeconds)
                .apply();
    }

    private View buildRootView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);

        // PCAPdroid-style Material AppBar (#1E1E1E) with Start/Stop action button
        LinearLayout header = UiKit.row(this);
        header.setBackgroundColor(UiKit.APP_BAR);
        int hp = UiKit.dp(this, 12);
        header.setPadding(hp, UiKit.dp(this, 10), hp, UiKit.dp(this, 10));

        TextView logo = new TextView(this);
        logo.setText("R");
        logo.setTextColor(UiKit.ACCENT_DARK);
        logo.setTypeface(Typeface.DEFAULT_BOLD);
        logo.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        logo.setGravity(Gravity.CENTER);
        logo.setBackground(UiKit.circleBg(UiKit.ACCENT, UiKit.ACCENT, 0));
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(UiKit.dp(this, 34), UiKit.dp(this, 34));
        logoLp.rightMargin = UiKit.dp(this, 10);
        header.addView(logo, logoLp);

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView appTitle = UiKit.title(this, "REA Tools");
        appTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f * deviceProfile.fontScale);
        headerSubtitle = UiKit.body(this, deviceProfile.summaryLine(), UiKit.MUTED, 10.5f);
        titleCol.addView(appTitle);
        titleCol.addView(headerSubtitle);
        header.addView(titleCol);

        statusPill = UiKit.chip(this, "INIT", UiKit.WARN_DIM, UiKit.WARN, UiKit.WARN);
        statusPill.setOnClickListener(v -> pingHealthAsync(false));
        header.addView(statusPill);

        appBarToggleBtn = UiKit.btn(this, "■ STOP", "danger");
        appBarToggleBtn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        appBarToggleBtn.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 4), UiKit.dp(this, 10), UiKit.dp(this, 4));
        appBarToggleBtn.setMinimumHeight(UiKit.dp(this, 30));
        appBarToggleBtn.setMinHeight(UiKit.dp(this, 30));
        appBarToggleBtn.setOnClickListener(v -> toggleRuntimeState());
        header.addView(appBarToggleBtn);
        root.addView(header);

        // PCAPdroid-style Material Top Tab Strip with teal underline indicator
        LinearLayout tabStrip = UiKit.row(this);
        tabStrip.setBackgroundColor(UiKit.APP_BAR);
        String[] tabTitles = {"STATUS", "TOOLS", "TARGETS", "LOG", "CONFIG"};
        for (int i = 0; i < 5; i++) {
            final int idx = i;
            LinearLayout tabWrap = new LinearLayout(this);
            tabWrap.setOrientation(LinearLayout.VERTICAL);
            tabWrap.setGravity(Gravity.CENTER_HORIZONTAL);
            tabWrap.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            tabWrap.setOnClickListener(v -> switchTab(idx));

            TextView tv = new TextView(this);
            tv.setText(tabTitles[i]);
            tv.setGravity(Gravity.CENTER);
            tv.setSingleLine(true);
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f * deviceProfile.fontScale);
            tv.setTypeface(Typeface.DEFAULT_BOLD);
            tv.setLetterSpacing(0.04f);
            tv.setPadding(UiKit.dp(this, 2), UiKit.dp(this, 10), UiKit.dp(this, 2), UiKit.dp(this, 9));
            tabWrap.addView(tv);

            View indicator = new View(this);
            indicator.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 2.5f)));
            indicator.setBackgroundColor(Color.TRANSPARENT);
            tabWrap.addView(indicator);

            navButtons[i] = tv;
            navIndicators[i] = indicator;
            tabStrip.addView(tabWrap);
        }
        root.addView(tabStrip);
        root.addView(UiKit.divider(this));

        // Content container
        contentFrame = new FrameLayout(this);
        contentFrame.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        tabPages[0] = buildHomePage();
        tabPages[1] = buildToolsPage();
        tabPages[2] = buildUploadPage();
        tabPages[3] = buildLogPage();
        tabPages[4] = buildConfigAndDocsPage();
        for (View p : tabPages) {
            p.setVisibility(View.GONE);
            contentFrame.addView(p);
        }
        root.addView(contentFrame);
        return root;
    }

    private void toggleRuntimeState() {
        String st = runtimeManager.getState();
        if ("running".equals(st) || "starting".equals(st) || "extracting".equals(st)) {
            runtimeManager.stopBridge();
        } else {
            runtimeManager.startAsync(false);
        }
    }

    private void switchTab(int idx) {
        activeTab = idx;
        for (int i = 0; i < 5; i++) {
            tabPages[i].setVisibility(i == idx ? View.VISIBLE : View.GONE);
            navButtons[i].setTextColor(i == idx ? UiKit.ACCENT : UiKit.MUTED);
            navIndicators[i].setBackgroundColor(i == idx ? UiKit.ACCENT : Color.TRANSPARENT);
        }
        if (idx == 0) refreshHome();
        else if (idx == 2) refreshTargetsList();
        else if (idx == 3) refreshLogTab();
        else if (idx == 4) refreshConfigOutputs();
    }

    private ScrollView makeScrollPage(LinearLayout inner) {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(UiKit.BG);
        sv.setFillViewport(true);
        inner.setOrientation(LinearLayout.VERTICAL);
        int p = UiKit.dp(this, deviceProfile.contentPadDp);
        inner.setPadding(p, p, p, UiKit.dp(this, 22));
        if (deviceProfile.maxContentWidthDp > 0) {
            FrameLayout wrap = new FrameLayout(this);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                    UiKit.dp(this, deviceProfile.maxContentWidthDp),
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    Gravity.CENTER_HORIZONTAL);
            wrap.addView(inner, lp);
            sv.addView(wrap);
        } else {
            sv.addView(inner);
        }
        return sv;
    }

    private View makeAdaptiveGrid(List<View> items) {
        int cols = Math.max(1, deviceProfile.gridColumns);
        LinearLayout grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < items.size(); i += cols) {
            LinearLayout r = UiKit.row(this);
            for (int c = 0; c < cols; c++) {
                if (c > 0) r.addView(UiKit.hSpacer(this, 8));
                int idx = i + c;
                if (idx < items.size()) {
                    View v = items.get(idx);
                    v.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                    r.addView(v);
                } else {
                    View blank = new View(this);
                    blank.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
                    r.addView(blank);
                }
            }
            grid.addView(r);
            if (i + cols < items.size()) grid.addView(UiKit.spacer(this, 8));
        }
        return grid;
    }

    private LinearLayout makeKpiCard(String label, String value) {
        LinearLayout c = UiKit.card(this, false);
        int p = UiKit.dp(this, deviceProfile.cardPadDp);
        c.setPadding(p, p, p, p);
        c.addView(UiKit.body(this, label, UiKit.MUTED, 11f * deviceProfile.fontScale));
        TextView tv = UiKit.title(this, value);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f * deviceProfile.fontScale);
        c.addView(tv);
        return c;
    }

    // ==================== TAB 0: STATUS DASHBOARD (PCAPdroid-style) ====================
    private View buildHomePage() {
        LinearLayout page = new LinearLayout(this);

        // PCAPdroid-style centered circular Status / Start-Stop Orb
        LinearLayout orbCard = UiKit.card(this, true);
        orbCard.setGravity(Gravity.CENTER_HORIZONTAL);
        statusOrbTv = new TextView(this);
        statusOrbTv.setText("INIT");
        statusOrbTv.setTextColor(UiKit.WARN);
        statusOrbTv.setTypeface(Typeface.DEFAULT_BOLD);
        statusOrbTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f * deviceProfile.fontScale);
        statusOrbTv.setGravity(Gravity.CENTER);
        statusOrbTv.setBackground(UiKit.circleBg(UiKit.WARN_DIM, UiKit.WARN, UiKit.dp(this, 3)));
        int orbSize = UiKit.dp(this, deviceProfile.smallestWidthDp >= 600 ? 132 : 112);
        LinearLayout.LayoutParams orbLp = new LinearLayout.LayoutParams(orbSize, orbSize);
        orbLp.bottomMargin = UiKit.dp(this, 8);
        statusOrbTv.setOnClickListener(v -> toggleRuntimeState());
        orbCard.addView(statusOrbTv, orbLp);

        statusOrbSubTv = UiKit.body(this, "Tap orb or AppBar button to start / stop native engine", UiKit.MUTED, 11.5f);
        statusOrbSubTv.setGravity(Gravity.CENTER);
        orbCard.addView(statusOrbSubTv);

        // 3-column live PCAPdroid-style telemetry bar
        LinearLayout statsRow = UiKit.row(this);
        statsRow.setPadding(0, UiKit.dp(this, 10), 0, 0);
        homeTargetsCountTv = new TextView(this);
        homeTargetsCountTv.setText("0");
        homeTargetsCountTv.setTextColor(UiKit.TEXT);
        homeTargetsCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f);
        homeTargetsCountTv.setTypeface(Typeface.DEFAULT_BOLD);
        homeTargetsCountTv.setGravity(Gravity.CENTER);

        LinearLayout sCol1 = new LinearLayout(this);
        sCol1.setOrientation(LinearLayout.VERTICAL);
        sCol1.setGravity(Gravity.CENTER_HORIZONTAL);
        sCol1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sCol1.addView(UiKit.body(this, "ACTIVE SCOPE", UiKit.MUTED, 9.5f));
        homeOutputChip = UiKit.chip(this, "output: off", UiKit.ACCENT_DIM, UiKit.ACCENT, UiKit.BORDER_ACCENT);
        sCol1.addView(UiKit.spacer(this, 3));
        sCol1.addView(homeOutputChip);

        LinearLayout sCol2 = new LinearLayout(this);
        sCol2.setOrientation(LinearLayout.VERTICAL);
        sCol2.setGravity(Gravity.CENTER_HORIZONTAL);
        sCol2.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sCol2.addView(UiKit.body(this, "CATALOG", UiKit.MUTED, 9.5f));
        homeCatalogChip = UiKit.chip(this, "catalog: full", UiKit.SURFACE_2, UiKit.TEXT_SOFT, UiKit.BORDER);
        sCol2.addView(UiKit.spacer(this, 3));
        sCol2.addView(homeCatalogChip);

        LinearLayout sCol3 = new LinearLayout(this);
        sCol3.setOrientation(LinearLayout.VERTICAL);
        sCol3.setGravity(Gravity.CENTER_HORIZONTAL);
        sCol3.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        sCol3.addView(UiKit.body(this, "TARGETS", UiKit.MUTED, 9.5f));
        sCol3.addView(homeTargetsCountTv);

        statsRow.addView(sCol1);
        statsRow.addView(sCol2);
        statsRow.addView(sCol3);
        orbCard.addView(UiKit.divider(this));
        orbCard.addView(statsRow);
        page.addView(orbCard);

        // Payload Budget Card
        LinearLayout hero = UiKit.card(this, false);
        LinearLayout topRow = UiKit.row(this);
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        left.addView(UiKit.eyebrow(this, "MCP Payload Budget"));
        homeCountTv = new TextView(this);
        homeCountTv.setText("— tools");
        homeCountTv.setTextColor(UiKit.TEXT);
        homeCountTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 24);
        homeCountTv.setTypeface(Typeface.DEFAULT_BOLD);
        left.addView(homeCountTv);
        homeBytesTv = UiKit.body(this, "— bytes tools/list", UiKit.MUTED, 12f);
        left.addView(homeBytesTv);
        topRow.addView(left);
        hero.addView(topRow);

        homeMetersBox = new LinearLayout(this);
        homeMetersBox.setOrientation(LinearLayout.VERTICAL);
        hero.addView(UiKit.spacer(this, 10));
        hero.addView(homeMetersBox);

        LinearLayout heroBtns = UiKit.row(this);
        Button btnBinSess = UiKit.btn(this, "Run binary_session", "primary");
        btnBinSess.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnBinSess.setOnClickListener(v -> runQuickTool("binary_session", new JSONObject()));
        Button btnRefresh = UiKit.btn(this, "Refresh Health", "secondary");
        btnRefresh.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnRefresh.setOnClickListener(v -> pingHealthAsync(false));
        heroBtns.addView(btnBinSess);
        heroBtns.addView(UiKit.hSpacer(this, 8));
        heroBtns.addView(btnRefresh);
        hero.addView(UiKit.spacer(this, 10));
        hero.addView(heroBtns);
        page.addView(hero);

        // Adaptive KPI grid (1 col compact, 2 cols phone, 3-4 cols tablet/landscape)
        List<View> kpis = new ArrayList<>();
        kpis.add(makeKpiCard("MCP Tools", "288"));
        kpis.add(makeKpiCard("Families", "19"));
        kpis.add(makeKpiCard("CLI Commands", "231"));
        kpis.add(makeKpiCard("Prompts / Docs", "6 + 24"));
        page.addView(makeAdaptiveGrid(kpis));
        page.addView(UiKit.spacer(this, 8));

        // Auto-detected Device & Adaptive Screen card
        LinearLayout devCard = UiKit.card(this, false);
        LinearLayout devHdr = UiKit.row(this);
        LinearLayout devTitleCol = new LinearLayout(this);
        devTitleCol.setOrientation(LinearLayout.VERTICAL);
        devTitleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        devTitleCol.addView(UiKit.eyebrow(this, "Auto-Detected Device"));
        devTitleCol.addView(UiKit.title(this, deviceProfile.displayModel()));
        devHdr.addView(devTitleCol);
        deviceBadgeTv = UiKit.chip(this,
                deviceProfile.isArm64 ? "ARM64 OK" : deviceProfile.primaryAbi,
                deviceProfile.isArm64 ? UiKit.OK_DIM : UiKit.ERR_DIM,
                deviceProfile.isArm64 ? UiKit.OK : UiKit.ERR,
                deviceProfile.isArm64 ? UiKit.OK : UiKit.ERR);
        devHdr.addView(deviceBadgeTv);
        devCard.addView(devHdr);
        deviceDetailsTv = UiKit.monoBox(this, deviceProfile.detailedReport(), 0);
        devCard.addView(deviceDetailsTv);
        LinearLayout devBtns = UiKit.row(this);
        Button bRedetect = UiKit.btn(this, "Re-detect Screen", "secondary");
        bRedetect.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bRedetect.setOnClickListener(v -> {
            rebuildForDetectedDevice();
            toast("Adapted: " + deviceProfile.screenClass + " (" + deviceProfile.gridColumns + " cols)");
        });
        Button bCopyDev = UiKit.btn(this, "Copy Report", "secondary");
        bCopyDev.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bCopyDev.setOnClickListener(v -> UiKit.copy(this, "Device Profile", deviceProfile.detailedReport()));
        devBtns.addView(bRedetect);
        devBtns.addView(UiKit.hSpacer(this, 8));
        devBtns.addView(bCopyDev);
        devCard.addView(UiKit.spacer(this, 8));
        devCard.addView(devBtns);
        page.addView(devCard);

        // Native Runtime Card
        LinearLayout rtCard = UiKit.card(this, true);
        LinearLayout rtRow = UiKit.row(this);
        LinearLayout rtLeft = new LinearLayout(this);
        rtLeft.setOrientation(LinearLayout.VERTICAL);
        rtLeft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        rtLeft.addView(UiKit.eyebrow(this, "Native ARM64 Engine"));
        rtLeft.addView(UiKit.title(this, "libnode_bin.so + rea-agents v7.2.0"));
        rtRow.addView(rtLeft);
        rtStateChip = UiKit.chip(this, "idle", UiKit.SURFACE_2, UiKit.MUTED, UiKit.BORDER);
        rtRow.addView(rtStateChip);
        rtCard.addView(rtRow);

        rtMessageTv = UiKit.body(this, "Preparing standalone runtime (no Termux required)...", UiKit.MUTED, 12f);
        rtCard.addView(UiKit.spacer(this, 4));
        rtCard.addView(rtMessageTv);

        rtProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        rtProgress.setMax(100);
        rtProgress.setProgress(0);
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 8));
        progLp.topMargin = UiKit.dp(this, 8);
        rtCard.addView(rtProgress, progLp);

        LinearLayout rtBtns = UiKit.row(this);
        Button bStart = UiKit.btn(this, "Start", "primary");
        Button bStop = UiKit.btn(this, "Stop", "secondary");
        Button bLogs = UiKit.btn(this, "Logs", "secondary");
        Button bRe = UiKit.btn(this, "Re-import", "secondary");
        bStart.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bStop.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bLogs.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bRe.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        rtBtns.addView(bStart);
        rtBtns.addView(UiKit.hSpacer(this, 6));
        rtBtns.addView(bStop);
        rtBtns.addView(UiKit.hSpacer(this, 6));
        rtBtns.addView(bLogs);
        rtBtns.addView(UiKit.hSpacer(this, 6));
        rtBtns.addView(bRe);
        rtCard.addView(UiKit.spacer(this, 10));
        rtCard.addView(rtBtns);

        rtLogsTv = UiKit.monoBox(this, "", 16);
        rtLogsTv.setVisibility(View.GONE);
        rtCard.addView(rtLogsTv);

        bStart.setOnClickListener(v -> runtimeManager.startAsync(false));
        bStop.setOnClickListener(v -> runtimeManager.stopBridge());
        bRe.setOnClickListener(v -> runtimeManager.startAsync(true));
        bLogs.setOnClickListener(v -> {
            if (rtLogsTv.getVisibility() == View.VISIBLE) {
                rtLogsTv.setVisibility(View.GONE);
            } else {
                String logs = runtimeManager.getLogs();
                rtLogsTv.setText(logs.isEmpty() ? "(no logs yet)" : logs);
                rtLogsTv.setVisibility(View.VISIBLE);
            }
        });
        page.addView(rtCard);

        // Run CLI Card
        LinearLayout cliCard = UiKit.card(this, false);
        LinearLayout cliHeader = UiKit.row(this);
        TextView ct = UiKit.title(this, "Run rea CLI (231 commands)");
        ct.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cliMetaTv = UiKit.body(this, "—", UiKit.MUTED, 11f);
        cliHeader.addView(ct);
        cliHeader.addView(cliMetaTv);
        cliCard.addView(cliHeader);

        LinearLayout cliInputRow = UiKit.row(this);
        cliArgsEt = UiKit.input(this, "--version, doctor --json, --help", "--version", false);
        cliArgsEt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bRunCli = UiKit.btn(this, "Run", "primary");
        bRunCli.setOnClickListener(v -> executeCli(cliArgsEt.getText().toString().trim()));
        cliInputRow.addView(cliArgsEt);
        cliInputRow.addView(UiKit.hSpacer(this, 8));
        cliInputRow.addView(bRunCli);
        cliCard.addView(UiKit.spacer(this, 8));
        cliCard.addView(cliInputRow);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        LinearLayout presets = UiKit.row(this);
        for (String cmd : new String[]{"--version", "--help", "doctor --json", "capabilities"}) {
            TextView ch = UiKit.chip(this, cmd, UiKit.SURFACE_2, UiKit.ACCENT, UiKit.BORDER);
            ch.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 5), UiKit.dp(this, 10), UiKit.dp(this, 5));
            ch.setOnClickListener(v -> {
                cliArgsEt.setText(cmd);
                executeCli(cmd);
            });
            presets.addView(ch);
        }
        hsv.addView(presets);
        cliCard.addView(UiKit.spacer(this, 8));
        cliCard.addView(hsv);

        cliOutTv = UiKit.monoBox(this, "", 20);
        cliOutTv.setVisibility(View.GONE);
        cliCard.addView(cliOutTv);
        page.addView(cliCard);

        // Live Output Card
        liveOutCard = UiKit.card(this, false);
        liveOutCard.setVisibility(View.GONE);
        liveOutTitle = UiKit.title(this, "Result");
        liveOutTv = UiKit.monoBox(this, "", 24);
        liveOutCard.addView(liveOutTitle);
        liveOutCard.addView(liveOutTv);
        page.addView(liveOutCard);

        // Quick family presets (adaptive columns)
        LinearLayout presetCard = UiKit.card(this, false);
        presetCard.addView(UiKit.title(this, "Quick Tool Scope Presets"));
        presetCard.addView(UiKit.spacer(this, 8));
        List<View> presetItems = new ArrayList<>();
        presetItems.add(makePresetBtn("Minimal (session)", "session"));
        presetItems.add(makePresetBtn("Trimmed (session,artifact)", "session,artifact"));
        presetItems.add(makePresetBtn("Standard (+application)", "session,artifact,application"));
        presetItems.add(makePresetBtn("Full (All 288)", ""));
        presetCard.addView(makeAdaptiveGrid(presetItems));
        page.addView(presetCard);

        return makeScrollPage(page);
    }

    private View makeKpiRow(String l1, String v1, String l2, String v2) {
        LinearLayout r = UiKit.row(this);
        LinearLayout c1 = UiKit.card(this, false);
        c1.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c1.addView(UiKit.body(this, l1, UiKit.MUTED, 11f));
        TextView tv1 = UiKit.title(this, v1);
        tv1.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        c1.addView(tv1);

        LinearLayout c2 = UiKit.card(this, false);
        c2.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c2.addView(UiKit.body(this, l2, UiKit.MUTED, 11f));
        TextView tv2 = UiKit.title(this, v2);
        tv2.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        c2.addView(tv2);

        r.addView(c1);
        r.addView(UiKit.hSpacer(this, 8));
        r.addView(c2);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(r);
        wrap.addView(UiKit.spacer(this, 8));
        return wrap;
    }

    private Button makePresetBtn(String label, String fams) {
        Button b = UiKit.btn(this, label, "secondary");
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        b.setOnClickListener(v -> {
            selectedFamilies.clear();
            if (!fams.isEmpty()) Collections.addAll(selectedFamilies, fams.split(","));
            saveConfig();
            rebuildConfigFamilies();
            refreshConfigOutputs();
            refreshHome();
            toast("Scope set: " + (fams.isEmpty() ? "all 288" : fams));
        });
        return b;
    }

    private void refreshHome() {
        long estBytes = 64;
        int count = 0;
        boolean live = false;
        if (lastHealth != null && lastHealth.optBoolean("running")) {
            JSONObject cfg = lastHealth.optJSONObject("config");
            JSONObject stats = lastHealth.optJSONObject("stats");
            if (cfg != null && stats != null) {
                List<String> lf = new ArrayList<>();
                JSONArray fa = cfg.optJSONArray("families");
                if (fa != null) for (int i = 0; i < fa.length(); i++) lf.add(fa.optString(i));
                Collections.sort(lf);
                List<String> sf = new ArrayList<>(selectedFamilies);
                Collections.sort(sf);
                if (lf.equals(sf)
                        && outputProfile.equals(cfg.optString("outputSchemaProfile"))
                        && catalogProfile.equals(cfg.optString("toolCatalogProfile"))) {
                    count = stats.optInt("tool_count");
                    estBytes = stats.optLong("tools_list_bytes");
                    live = true;
                }
            }
        }
        if (!live) {
            for (CatalogStore.Tool t : catalog.tools) {
                if (!matchesSelectedFamily(t)) continue;
                if ("hot-cold".equals(catalogProfile) && !t.hot) continue;
                count++;
                estBytes += ("compact".equals(outputProfile) ? t.bytesCompact : t.bytesOff) + 1;
            }
            if ("hot-cold".equals(catalogProfile)) {
                count += 1;
                estBytes += 1450;
            }
        }
        homeCountTv.setText(count + " tools");
        homeBytesTv.setText(UiKit.fmtBytes(estBytes) + " (" + String.format(Locale.US, "%,d", estBytes) + " B) · " + (live ? "live" : "estimated"));
        homeOutputChip.setText("output: " + outputProfile);
        homeCatalogChip.setText("catalog: " + catalogProfile);
        if (homeTargetsCountTv != null && targetStore != null) {
            homeTargetsCountTv.setText(String.valueOf(targetStore.listTargets().size()));
        }

        homeMetersBox.removeAllViews();
        long maxB = Math.max(Math.max(catalog.allBytesCompact, catalog.allBytesOff), Math.max(1, estBytes));
        homeMetersBox.addView(makeMeter("Current selection", estBytes, maxB, UiKit.ACCENT));
        homeMetersBox.addView(makeMeter("All 288 (output: off)", catalog.allBytesOff, maxB, Color.parseColor("#475569")));
        homeMetersBox.addView(makeMeter("All 288 (output: compact)", catalog.allBytesCompact, maxB, UiKit.WARN));
    }

    private View makeMeter(String label, long val, long maxVal, int color) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        LinearLayout lr = UiKit.row(this);
        TextView l = UiKit.body(this, label, UiKit.MUTED, 11f);
        l.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        lr.addView(l);
        lr.addView(UiKit.body(this, UiKit.fmtBytes(val), UiKit.TEXT_SOFT, 11f));
        box.addView(lr);

        ProgressBar pb = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        pb.setMax(1000);
        pb.setProgress((int) Math.max(15, Math.min(1000, (val * 1000L) / Math.max(1, maxVal))));
        pb.getProgressDrawable().setColorFilter(color, android.graphics.PorterDuff.Mode.SRC_IN);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 6));
        lp.topMargin = UiKit.dp(this, 2);
        lp.bottomMargin = UiKit.dp(this, 6);
        box.addView(pb, lp);
        return box;
    }

    // ==================== TAB 1: TOOLS & ALL 231 CLI COMMANDS ====================
    private boolean showCliMode = false;
    private Button btnModeMcp, btnModeCli;
    private HorizontalScrollView familyChipsScroll;
    private CheckBox cbSelectedOnly;

    private View buildToolsPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        int p = UiKit.dp(this, deviceProfile.contentPadDp);
        root.setPadding(p, p, p, 0);

        LinearLayout modeRow = UiKit.row(this);
        btnModeMcp = UiKit.btn(this, "MCP Tools (288)", showCliMode ? "secondary" : "primary");
        btnModeMcp.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnModeCli = UiKit.btn(this, "CLI Commands (231)", showCliMode ? "primary" : "secondary");
        btnModeCli.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btnModeMcp.setOnClickListener(v -> {
            showCliMode = false;
            updateToolsModeButtons();
            renderFilteredTools();
        });
        btnModeCli.setOnClickListener(v -> {
            showCliMode = true;
            updateToolsModeButtons();
            renderFilteredTools();
        });
        modeRow.addView(btnModeMcp);
        modeRow.addView(UiKit.hSpacer(this, 8));
        modeRow.addView(btnModeCli);
        root.addView(modeRow);
        root.addView(UiKit.spacer(this, 8));

        EditText searchEt = UiKit.input(this, "Search 288 MCP tools or 231 CLI commands...", toolSearch, false);
        searchEt.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {
                toolSearch = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                renderFilteredTools();
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        root.addView(searchEt);

        familyChipsScroll = new HorizontalScrollView(this);
        familyChipsScroll.setHorizontalScrollBarEnabled(false);
        familyChipsRow = UiKit.row(this);
        familyChipsScroll.addView(familyChipsRow);
        LinearLayout.LayoutParams hsvLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hsvLp.topMargin = UiKit.dp(this, 8);
        root.addView(familyChipsScroll, hsvLp);

        LinearLayout sumRow = UiKit.row(this);
        toolsCountTv = UiKit.body(this, "Loading...", UiKit.MUTED, 12f);
        toolsCountTv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cbSelectedOnly = new CheckBox(this);
        cbSelectedOnly.setText("Selected families only");
        cbSelectedOnly.setTextColor(UiKit.MUTED);
        cbSelectedOnly.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f);
        cbSelectedOnly.setChecked(selectedOnly);
        cbSelectedOnly.setOnCheckedChangeListener((btn, checked) -> {
            selectedOnly = checked;
            renderFilteredTools();
        });
        sumRow.addView(toolsCountTv);
        sumRow.addView(cbSelectedOnly);
        root.addView(sumRow);

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        toolsListContainer = new LinearLayout(this);
        toolsListContainer.setOrientation(LinearLayout.VERTICAL);
        toolsListContainer.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 18));
        sv.addView(toolsListContainer);
        root.addView(sv);
        updateToolsModeButtons();
        return root;
    }

    private void updateToolsModeButtons() {
        if (btnModeMcp == null) return;
        btnModeMcp.setTextColor(showCliMode ? UiKit.TEXT : UiKit.ACCENT_DARK);
        btnModeMcp.setBackground(UiKit.roundBg(showCliMode ? UiKit.SURFACE_2 : UiKit.ACCENT, showCliMode ? UiKit.BORDER : UiKit.ACCENT, UiKit.dp(this, 1), UiKit.dp(this, 10)));
        btnModeCli.setTextColor(showCliMode ? UiKit.ACCENT_DARK : UiKit.TEXT);
        btnModeCli.setBackground(UiKit.roundBg(showCliMode ? UiKit.ACCENT : UiKit.SURFACE_2, showCliMode ? UiKit.ACCENT : UiKit.BORDER, UiKit.dp(this, 1), UiKit.dp(this, 10)));
        if (familyChipsScroll != null) familyChipsScroll.setVisibility(showCliMode ? View.GONE : View.VISIBLE);
        if (cbSelectedOnly != null) cbSelectedOnly.setVisibility(showCliMode ? View.GONE : View.VISIBLE);
    }

    private void rebuildToolsTabContent() {
        familyChipsRow.removeAllViews();
        addFamilyFilterChip("__all__", "All (" + catalog.mcpToolCount + ")");
        for (CatalogStore.Family f : catalog.families) {
            addFamilyFilterChip(f.id, f.id + " (" + f.count + ")");
        }
        if (btnModeMcp != null) btnModeMcp.setText("MCP Tools (" + catalog.mcpToolCount + ")");
        if (btnModeCli != null) btnModeCli.setText("CLI Commands (" + catalog.cliCommands.size() + ")");
        renderFilteredTools();
    }

    private void addFamilyFilterChip(String id, String label) {
        boolean active = id.equals(activeFamilyFilter);
        TextView ch = UiKit.chip(this, label,
                active ? UiKit.ACCENT : UiKit.SURFACE,
                active ? UiKit.ACCENT_DARK : UiKit.MUTED,
                active ? UiKit.ACCENT : UiKit.BORDER);
        ch.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 5), UiKit.dp(this, 10), UiKit.dp(this, 5));
        ch.setOnClickListener(v -> {
            activeFamilyFilter = id;
            rebuildToolsTabContent();
        });
        familyChipsRow.addView(ch);
    }

    private void renderFilteredTools() {
        toolsListContainer.removeAllViews();
        String[] terms = toolSearch.isEmpty() ? new String[0] : toolSearch.split("\\s+");
        if (showCliMode) {
            int shown = 0;
            for (CatalogStore.CliCommand c : catalog.cliCommands) {
                if (terms.length > 0) {
                    String hay = (c.name + " " + c.description).toLowerCase(Locale.ROOT);
                    boolean ok = true;
                    for (String term : terms) if (!hay.contains(term)) { ok = false; break; }
                    if (!ok) continue;
                }
                shown++;
                LinearLayout card = UiKit.card(this, false);
                TextView nm = new TextView(this);
                nm.setText("rea " + c.name);
                nm.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                nm.setTextColor(UiKit.ACCENT);
                nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
                card.addView(nm);
                if (!c.description.isEmpty()) {
                    TextView desc = UiKit.body(this, c.description, UiKit.MUTED, 11.5f);
                    desc.setMaxLines(2);
                    desc.setEllipsize(TextUtils.TruncateAt.END);
                    card.addView(UiKit.spacer(this, 3));
                    card.addView(desc);
                }
                card.setOnClickListener(v -> showCliCommandDialog(c));
                toolsListContainer.addView(card);
            }
            toolsCountTv.setText(shown + " CLI command" + (shown == 1 ? "" : "s"));
            return;
        }
        int shown = 0;
        for (CatalogStore.Tool t : catalog.tools) {
            if (selectedOnly && !matchesSelectedFamily(t)) continue;
            if (!"__all__".equals(activeFamilyFilter) && !t.families.contains(activeFamilyFilter)) continue;
            if (terms.length > 0) {
                String hay = (t.name + " " + t.description + " " + TextUtils.join(" ", t.families)).toLowerCase(Locale.ROOT);
                boolean ok = true;
                for (String term : terms) if (!hay.contains(term)) { ok = false; break; }
                if (!ok) continue;
            }
            shown++;
            LinearLayout card = UiKit.card(this, false);
            LinearLayout top = UiKit.row(this);
            TextView nm = new TextView(this);
            nm.setText(t.name);
            nm.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            nm.setTextColor(Color.parseColor("#E0F2FE"));
            nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            long b = "compact".equals(outputProfile) ? t.bytesCompact : t.bytesOff;
            top.addView(nm);
            top.addView(UiKit.body(this, UiKit.fmtBytes(b), UiKit.MUTED, 11f));
            card.addView(top);

            TextView desc = UiKit.body(this, t.description, UiKit.MUTED, 11.5f);
            desc.setMaxLines(2);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(UiKit.spacer(this, 3));
            card.addView(desc);

            LinearLayout br = UiKit.row(this);
            if (t.hot) br.addView(UiKit.chip(this, "hot", UiKit.OK_DIM, UiKit.OK, UiKit.OK));
            if (t.readOnly) br.addView(UiKit.chip(this, "read-only", UiKit.ACCENT_DIM, UiKit.ACCENT, UiKit.BORDER_ACCENT));
            for (int k = 0; k < Math.min(3, t.families.size()); k++) {
                br.addView(UiKit.chip(this, t.families.get(k), UiKit.SURFACE_2, UiKit.MUTED, UiKit.BORDER));
            }
            card.addView(UiKit.spacer(this, 6));
            card.addView(br);
            card.setOnClickListener(v -> showToolDialog(t, "{}"));
            toolsListContainer.addView(card);
        }
        toolsCountTv.setText(shown + " tool" + (shown == 1 ? "" : "s"));
    }

    private void showToolDialog(CatalogStore.Tool t, String initialArgs) {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(UiKit.SURFACE);
        int p = UiKit.dp(this, 16);
        body.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText(t.name);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setTextColor(UiKit.ACCENT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        body.addView(title);
        body.addView(UiKit.spacer(this, 6));
        body.addView(UiKit.body(this, t.description, UiKit.TEXT_SOFT, 12.5f));
        body.addView(UiKit.spacer(this, 6));
        body.addView(UiKit.body(this,
                "off: " + UiKit.fmtBytes(t.bytesOff) + "  ·  compact: " + UiKit.fmtBytes(t.bytesCompact)
                        + "  ·  families: " + TextUtils.join(", ", t.families),
                UiKit.MUTED, 11f));

        body.addView(UiKit.spacer(this, 10));
        body.addView(UiKit.title(this, "Run via Native Embedded MCP"));
        EditText argsEt = UiKit.input(this, "{}", initialArgs, true);
        body.addView(UiKit.spacer(this, 4));
        body.addView(argsEt);

        TextView resBox = UiKit.monoBox(this, "", 20);
        resBox.setVisibility(View.GONE);

        LinearLayout btns = UiKit.row(this);
        Button bRun = UiKit.btn(this, "Run Tool", "primary");
        bRun.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bCopy = UiKit.btn(this, "Copy JSON-RPC", "secondary");
        bCopy.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        btns.addView(bRun);
        btns.addView(UiKit.hSpacer(this, 8));
        btns.addView(bCopy);
        body.addView(UiKit.spacer(this, 8));
        body.addView(btns);
        body.addView(resBox);

        bRun.setOnClickListener(v -> {
            if (bridgeUrl.isEmpty()) {
                resBox.setText("Embedded runtime is still starting. Wait a moment and retry.");
                resBox.setVisibility(View.VISIBLE);
                return;
            }
            JSONObject parsed;
            try {
                String raw = argsEt.getText().toString().trim();
                parsed = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            } catch (Exception e) {
                resBox.setText("Invalid JSON args: " + e.getMessage());
                resBox.setVisibility(View.VISIBLE);
                return;
            }
            resBox.setText("Calling " + t.name + "...");
            resBox.setVisibility(View.VISIBLE);
            final JSONObject fArgs = parsed;
            executor.execute(() -> {
                try {
                    JSONObject resp = BridgeClient.callTool(bridgeUrl, t.name, fArgs);
                    String pretty = resp.toString(2);
                    runOnUiThread(() -> resBox.setText(pretty));
                } catch (Exception e) {
                    runOnUiThread(() -> resBox.setText("Error: " + e.getMessage()));
                }
            });
        });

        bCopy.setOnClickListener(v -> {
            try {
                String raw = argsEt.getText().toString().trim();
                JSONObject rpc = new JSONObject()
                        .put("jsonrpc", "2.0").put("id", 1).put("method", "tools/call")
                        .put("params", new JSONObject().put("name", t.name).put("arguments", raw.isEmpty() ? new JSONObject() : new JSONObject(raw)));
                UiKit.copy(this, t.name, rpc.toString(2));
            } catch (Exception e) {
                UiKit.copy(this, t.name, t.name);
            }
        });

        body.addView(UiKit.spacer(this, 12));
        body.addView(UiKit.title(this, "Input Schema (compact)"));
        body.addView(UiKit.monoBox(this, t.inputSchemaJson, 0));
        sv.addView(body);

        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }

    private void showCliCommandDialog(CatalogStore.CliCommand cmd) {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(UiKit.SURFACE);
        int p = UiKit.dp(this, 16);
        body.setPadding(p, p, p, p);

        TextView title = new TextView(this);
        title.setText("rea " + cmd.name);
        title.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        title.setTextColor(UiKit.ACCENT);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f);
        body.addView(title);
        if (!cmd.description.isEmpty()) {
            body.addView(UiKit.spacer(this, 6));
            body.addView(UiKit.body(this, cmd.description, UiKit.TEXT_SOFT, 12.5f));
        }

        body.addView(UiKit.spacer(this, 10));
        body.addView(UiKit.title(this, "Arguments"));
        EditText argsEt = UiKit.input(this, "Optional args / file path / flags", "", false);
        body.addView(UiKit.spacer(this, 4));
        body.addView(argsEt);

        TextView outBox = UiKit.monoBox(this, "", 24);
        outBox.setVisibility(View.GONE);

        LinearLayout row1 = UiKit.row(this);
        Button bRun = UiKit.btn(this, "Run Command", "primary");
        bRun.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bHelp = UiKit.btn(this, "Load --help", "secondary");
        bHelp.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row1.addView(bRun);
        row1.addView(UiKit.hSpacer(this, 8));
        row1.addView(bHelp);

        LinearLayout row2 = UiKit.row(this);
        Button bPick = UiKit.btn(this, "Insert Uploaded File", "secondary");
        bPick.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bCopy = UiKit.btn(this, "Copy Cmd", "secondary");
        bCopy.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(bPick);
        row2.addView(UiKit.hSpacer(this, 8));
        row2.addView(bCopy);

        body.addView(UiKit.spacer(this, 8));
        body.addView(row1);
        body.addView(UiKit.spacer(this, 6));
        body.addView(row2);
        body.addView(outBox);

        bRun.setOnClickListener(v -> runCliIntoBox(cmd.name + " " + argsEt.getText().toString().trim(), outBox));
        bHelp.setOnClickListener(v -> runCliIntoBox(cmd.name + " --help", outBox));
        bCopy.setOnClickListener(v -> UiKit.copy(this, cmd.name, ("rea " + cmd.name + " " + argsEt.getText().toString().trim()).trim()));
        bPick.setOnClickListener(v -> {
            List<JSONObject> files = new ArrayList<>();
            for (JSONObject t : targetStore.listTargets()) {
                if (!"url".equals(t.optString("kind"))) files.add(t);
            }
            if (files.isEmpty()) {
                toast("Upload a file in the Upload tab first");
                return;
            }
            String[] names = new String[files.size()];
            for (int i = 0; i < files.size(); i++) names[i] = files.get(i).optString("name");
            new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                    .setTitle("Insert Target Path")
                    .setItems(names, (di, which) -> {
                        String lp = files.get(which).optString("localPath");
                        String cur = argsEt.getText().toString().trim();
                        argsEt.setText((cur.isEmpty() ? "" : cur + " ") + "\"" + lp + "\"");
                    })
                    .show();
        });

        sv.addView(body);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setView(sv)
                .setPositiveButton("Close", null)
                .show();
    }

    private void runCliIntoBox(String rawCmd, TextView box) {
        if (bridgeUrl.isEmpty()) {
            box.setText("Embedded runtime is still starting. Wait a moment and retry.");
            box.setVisibility(View.VISIBLE);
            return;
        }
        List<String> args = parseCliArgs(rawCmd.trim());
        box.setText("Running rea " + TextUtils.join(" ", args) + " ...");
        box.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            try {
                JSONObject res = BridgeClient.runCli(bridgeUrl, args);
                String out = res.optString("stdout", "");
                String err = res.optString("stderr", "");
                String txt = "[exit " + res.optInt("exitCode") + " · " + res.optLong("latency_ms") + " ms]\n"
                        + (out + (err.isEmpty() ? "" : "\n--- stderr ---\n" + err)).trim();
                runOnUiThread(() -> box.setText(txt));
            } catch (Exception e) {
                runOnUiThread(() -> box.setText("Error: " + e.getMessage()));
            }
        });
    }

    // ==================== TAB 2: UPLOAD ====================
    private View buildUploadPage() {
        LinearLayout page = new LinearLayout(this);

        LinearLayout hero = UiKit.card(this, true);
        hero.addView(UiKit.eyebrow(this, "Upload Anything"));
        hero.addView(UiKit.title(this, "APK, ZIP, Code, Binary, or Website URL"));
        hero.addView(UiKit.body(this,
                "Files stage directly into app storage with streaming SHA-256/SHA-1/MD5 hashing, offline APK/ZIP inspection, and direct native REA CLI/MCP execution.",
                UiKit.MUTED, 12f));

        hero.addView(UiKit.spacer(this, 10));
        List<View> uploadTiles = new ArrayList<>();
        uploadTiles.add(makeUploadTile("APK / AAB / DEX", "apk", "primary"));
        uploadTiles.add(makeUploadTile("ZIP / Archive", "archive", "secondary"));
        uploadTiles.add(makeUploadTile("Code / Text", "code", "secondary"));
        uploadTiles.add(makeUploadTile("Any File (*/*)", "any", "secondary"));
        hero.addView(makeAdaptiveGrid(uploadTiles));

        uploadStatusTv = UiKit.body(this, "", UiKit.ACCENT, 12f);
        uploadStatusTv.setVisibility(View.GONE);
        hero.addView(UiKit.spacer(this, 6));
        hero.addView(uploadStatusTv);
        page.addView(hero);

        // Website URL card
        LinearLayout urlCard = UiKit.card(this, false);
        urlCard.addView(UiKit.title(this, "Website Link / URL"));
        EditText urlEt = UiKit.input(this, "https://example.com", "", false);
        EditText labelEt = UiKit.input(this, "Optional label (e.g. Target API)", "", false);
        Button bAddUrl = UiKit.btn(this, "Add URL", "primary");
        urlCard.addView(UiKit.spacer(this, 6));
        urlCard.addView(urlEt);
        LinearLayout ulr = UiKit.row(this);
        labelEt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ulr.addView(labelEt);
        ulr.addView(UiKit.hSpacer(this, 8));
        ulr.addView(bAddUrl);
        urlCard.addView(UiKit.spacer(this, 6));
        urlCard.addView(ulr);
        bAddUrl.setOnClickListener(v -> {
            try {
                JSONObject rec = targetStore.addWebsiteUrl(urlEt.getText().toString(), labelEt.getText().toString());
                urlEt.setText("");
                labelEt.setText("");
                refreshTargetsList();
                showTargetDialog(rec);
            } catch (Exception e) {
                toast(e.getMessage());
            }
        });
        page.addView(urlCard);

        // Paste code card
        LinearLayout codeCard = UiKit.card(this, false);
        codeCard.addView(UiKit.title(this, "Paste Code / Text Snippet"));
        EditText fnEt = UiKit.input(this, "Filename (e.g. app.js)", "snippet.js", false);
        EditText codeEt = UiKit.input(this, "Paste JavaScript, Python, Java, JSON, XML, shell...", "", true);
        Button bSaveCode = UiKit.btn(this, "Save & Inspect Code", "secondary");
        codeCard.addView(UiKit.spacer(this, 6));
        codeCard.addView(fnEt);
        codeCard.addView(UiKit.spacer(this, 6));
        codeCard.addView(codeEt);
        codeCard.addView(UiKit.spacer(this, 8));
        codeCard.addView(bSaveCode);
        bSaveCode.setOnClickListener(v -> {
            String text = codeEt.getText().toString();
            if (text.trim().isEmpty()) {
                toast("Paste code or text first");
                return;
            }
            executor.execute(() -> {
                try {
                    JSONObject rec = targetStore.saveCodeSnippet(fnEt.getText().toString(), text);
                    runOnUiThread(() -> {
                        codeEt.setText("");
                        refreshTargetsList();
                        showTargetDialog(rec);
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> toast("Save failed: " + e.getMessage()));
                }
            });
        });
        page.addView(codeCard);

        // Targets list
        LinearLayout listCard = UiKit.card(this, false);
        targetsHeaderTv = UiKit.title(this, "Uploaded Targets (0)");
        listCard.addView(targetsHeaderTv);
        targetsListContainer = new LinearLayout(this);
        targetsListContainer.setOrientation(LinearLayout.VERTICAL);
        listCard.addView(UiKit.spacer(this, 8));
        listCard.addView(targetsListContainer);
        page.addView(listCard);

        return makeScrollPage(page);
    }

    private Button makeUploadTile(String label, String category, String style) {
        Button b = UiKit.btn(this, label, style);
        b.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        b.setOnClickListener(v -> launchFilePicker(category));
        return b;
    }

    private void launchFilePicker(String category) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        intent.setType("*/*");
        String title = "Select any file";
        if ("apk".equals(category)) {
            title = "Select APK / AAB / DEX";
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/vnd.android.package-archive", "application/zip", "application/octet-stream", "*/*"
            });
        } else if ("archive".equals(category)) {
            title = "Select ZIP / Archive";
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/zip", "application/x-tar", "application/gzip", "application/x-7z-compressed", "*/*"
            });
        } else if ("code".equals(category)) {
            title = "Select Code / Text File";
            intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "text/*", "application/json", "application/xml", "application/javascript", "*/*"
            });
        }
        startActivityForResult(Intent.createChooser(intent, title), REQ_PICK_FILES);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_FILES && resultCode == RESULT_OK && data != null) {
            List<Uri> uris = new ArrayList<>();
            ClipData clip = data.getClipData();
            if (clip != null) {
                for (int i = 0; i < clip.getItemCount(); i++) {
                    Uri u = clip.getItemAt(i).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (data.getData() != null) {
                uris.add(data.getData());
            }
            if (uris.isEmpty()) return;
            uploadStatusTv.setVisibility(View.VISIBLE);
            uploadStatusTv.setText("Staging & inspecting " + uris.size() + " file(s)...");
            executor.execute(() -> {
                JSONObject lastAdded = null;
                int ok = 0, fail = 0;
                String lastErr = "";
                for (Uri u : uris) {
                    try {
                        lastAdded = targetStore.stageUri(u);
                        ok++;
                    } catch (Exception e) {
                        fail++;
                        lastErr = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                }
                final int fOk = ok, fFail = fail;
                final String fErr = lastErr;
                final JSONObject fLast = lastAdded;
                runOnUiThread(() -> {
                    uploadStatusTv.setText(fFail > 0
                            ? "Staged " + fOk + ", " + fFail + " failed: " + fErr
                            : "Staged " + fOk + " file(s) locally.");
                    refreshTargetsList();
                    if (fOk == 1 && fFail == 0 && fLast != null) showTargetDialog(fLast);
                });
            });
        }
    }

    private void refreshTargetsList() {
        List<JSONObject> items = targetStore.listTargets();
        targetsHeaderTv.setText("Uploaded Targets (" + items.size() + ")");
        targetsListContainer.removeAllViews();
        if (items.isEmpty()) {
            targetsListContainer.addView(UiKit.body(this, "No targets yet. Upload an APK, ZIP, code file, binary, or website URL above.", UiKit.MUTED, 12f));
            return;
        }
        for (JSONObject t : items) {
            LinearLayout card = UiKit.card(this, false);
            String kind = t.optString("kind", "file");
            LinearLayout top = UiKit.row(this);
            TextView nm = new TextView(this);
            nm.setText(t.optString("name", t.optString("url", "target")));
            nm.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            nm.setTextColor(UiKit.TEXT);
            nm.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(nm);
            top.addView(UiKit.chip(this, kind.toUpperCase(Locale.ROOT), UiKit.ACCENT_DIM, UiKit.ACCENT, UiKit.BORDER_ACCENT));
            card.addView(top);

            String sub = "url".equals(kind)
                    ? t.optString("url")
                    : UiKit.fmtBytes(t.optLong("size")) + (t.optString("sha256").isEmpty() ? "" : " · " + t.optString("sha256").substring(0, 12) + "…");
            card.addView(UiKit.body(this, sub, UiKit.MUTED, 11.5f));

            LinearLayout br = UiKit.row(this);
            JSONObject arch = t.optJSONObject("archive");
            if (arch != null && arch.optBoolean("valid")) {
                br.addView(UiKit.chip(this, arch.optInt("entryCount") + " entries", UiKit.SURFACE_2, UiKit.TEXT_SOFT, UiKit.BORDER));
                if (arch.optBoolean("hasManifest")) br.addView(UiKit.chip(this, "manifest", UiKit.OK_DIM, UiKit.OK, UiKit.OK));
                if (arch.optInt("dexCount") > 0) br.addView(UiKit.chip(this, arch.optInt("dexCount") + " dex", UiKit.SURFACE_2, UiKit.TEXT_SOFT, UiKit.BORDER));
            }
            JSONObject prev = t.optJSONObject("preview");
            if (prev != null && prev.has("linesShown")) {
                br.addView(UiKit.chip(this, prev.optInt("linesShown") + " lines", UiKit.SURFACE_2, UiKit.TEXT_SOFT, UiKit.BORDER));
            }
            if (br.getChildCount() > 0) {
                card.addView(UiKit.spacer(this, 6));
                card.addView(br);
            }
            card.setOnClickListener(v -> showTargetDialog(t));
            targetsListContainer.addView(card);
        }
    }

    private void showTargetDialog(JSONObject t) {
        ScrollView sv = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setBackgroundColor(UiKit.SURFACE);
        int p = UiKit.dp(this, 16);
        body.setPadding(p, p, p, p);

        String id = t.optString("id");
        String kind = t.optString("kind", "file");
        body.addView(UiKit.title(this, t.optString("name", "Target")));
        body.addView(UiKit.body(this, "Type: " + kind.toUpperCase(Locale.ROOT) + (t.optLong("size") > 0 ? "  ·  " + UiKit.fmtBytes(t.optLong("size")) : ""), UiKit.MUTED, 11.5f));

        AlertDialog dialog = new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setView(sv)
                .setPositiveButton("Close", null)
                .create();

        if ("url".equals(kind)) {
            String url = t.optString("url");
            body.addView(UiKit.monoBox(this, url, 3));
            TextView probeOut = UiKit.monoBox(this, "", 18);
            probeOut.setVisibility(View.GONE);
            LinearLayout btns = UiKit.row(this);
            Button bProbe = UiKit.btn(this, "Inspect URL", "primary");
            bProbe.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button bExt = UiKit.btn(this, "Open Browser", "secondary");
            bExt.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            btns.addView(bProbe);
            btns.addView(UiKit.hSpacer(this, 8));
            btns.addView(bExt);
            body.addView(UiKit.spacer(this, 8));
            body.addView(btns);
            body.addView(probeOut);

            bExt.setOnClickListener(v -> {
                try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); }
                catch (Exception e) { toast("Cannot open browser"); }
            });
            bProbe.setOnClickListener(v -> {
                if (bridgeUrl.isEmpty()) {
                    probeOut.setText("Runtime still starting...");
                    probeOut.setVisibility(View.VISIBLE);
                    return;
                }
                probeOut.setText("Inspecting " + url + " via bundled TLS CA store...");
                probeOut.setVisibility(View.VISIBLE);
                executor.execute(() -> {
                    try {
                        JSONObject info = BridgeClient.inspectUrl(bridgeUrl, url);
                        String txt = info.toString(2);
                        runOnUiThread(() -> probeOut.setText(txt));
                    } catch (Exception e) {
                        runOnUiThread(() -> probeOut.setText("Error: " + e.getMessage()));
                    }
                });
            });
        } else {
            String lp = t.optString("localPath");
            if (!t.optString("sha256").isEmpty()) {
                body.addView(UiKit.spacer(this, 8));
                body.addView(UiKit.title(this, "Checksums"));
                body.addView(UiKit.monoBox(this,
                        "SHA-256: " + t.optString("sha256")
                                + "\nSHA-1:   " + t.optString("sha1")
                                + "\nMD5:     " + t.optString("md5"), 0));
            }
            LinearLayout acts = UiKit.row(this);
            Button bOpen = UiKit.btn(this, "open_binary", "primary");
            bOpen.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button bCopyPath = UiKit.btn(this, "Copy Path", "secondary");
            bCopyPath.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            acts.addView(bOpen);
            acts.addView(UiKit.hSpacer(this, 8));
            acts.addView(bCopyPath);
            body.addView(UiKit.spacer(this, 8));
            body.addView(acts);

            bCopyPath.setOnClickListener(v -> UiKit.copy(this, "path", lp));
            bOpen.setOnClickListener(v -> {
                dialog.dismiss();
                CatalogStore.Tool tool = catalog.findTool("open_binary");
                if (tool != null) {
                    try {
                        showToolDialog(tool, new JSONObject().put("path", lp).toString(2));
                    } catch (Exception ignored) {
                        showToolDialog(tool, "{}");
                    }
                } else {
                    toast("Catalog loading...");
                }
            });

            body.addView(UiKit.spacer(this, 10));
            body.addView(UiKit.title(this, "Run REA Analysis Directly"));
            TextView analysisOut = UiKit.monoBox(this, "", 20);
            analysisOut.setVisibility(View.GONE);
            List<View> qBtns = new ArrayList<>();
            for (String cmdName : new String[]{"inspect-artifact", "inspect-byte-entropy", "inspect-file-strings", "audit-release-exposure"}) {
                Button qb = UiKit.btn(this, cmdName, "secondary");
                qb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
                qb.setOnClickListener(v -> runCliIntoBox(cmdName + " \"" + lp + "\"", analysisOut));
                qBtns.add(qb);
            }
            body.addView(UiKit.spacer(this, 6));
            body.addView(makeAdaptiveGrid(qBtns));
            body.addView(analysisOut);

            JSONObject arch = t.optJSONObject("archive");
            if (arch != null) {
                body.addView(UiKit.spacer(this, 10));
                if (arch.optBoolean("valid")) {
                    JSONArray abis = arch.optJSONArray("abis");
                    String abiStr = abis == null || abis.length() == 0 ? "none" : abis.toString();
                    body.addView(UiKit.title(this, "Archive / APK Inspection"));
                    body.addView(UiKit.body(this,
                            "Entries: " + arch.optInt("entryCount")
                                    + " · Unpacked: " + UiKit.fmtBytes(arch.optLong("totalUncompressed"))
                                    + "\nManifest: " + (arch.optBoolean("hasManifest") ? "yes" : "no")
                                    + " · resources.arsc: " + (arch.optBoolean("hasResources") ? "yes" : "no")
                                    + " · DEX: " + arch.optInt("dexCount")
                                    + "\nSignatures: " + arch.optInt("signatureFiles")
                                    + " · Native libs: " + arch.optInt("nativeLibCount") + " · ABIs: " + abiStr,
                            UiKit.TEXT_SOFT, 11.5f));
                    StringBuilder sb = new StringBuilder();
                    JSONArray entries = arch.optJSONArray("entries");
                    if (entries != null) {
                        for (int i = 0; i < entries.length(); i++) {
                            JSONObject e = entries.optJSONObject(i);
                            if (e == null) continue;
                            sb.append(e.optString("name"))
                                    .append(e.optBoolean("dir") ? " [dir]\n" : "  (" + UiKit.fmtBytes(e.optLong("size")) + ")\n");
                        }
                    }
                    if (arch.optBoolean("truncated")) sb.append("... (truncated to first 80 entries)");
                    body.addView(UiKit.monoBox(this, sb.toString().trim(), 20));
                } else {
                    body.addView(UiKit.body(this, "Archive error: " + arch.optString("error"), UiKit.ERR, 12f));
                }
            }

            JSONObject prev = t.optJSONObject("preview");
            if (prev != null && prev.has("text")) {
                body.addView(UiKit.spacer(this, 10));
                body.addView(UiKit.title(this, "Preview (" + prev.optInt("linesShown") + " lines" + (prev.optBoolean("truncated") ? ", first 16 KB" : "") + ")"));
                body.addView(UiKit.monoBox(this, prev.optString("text"), 24));
            }
        }

        body.addView(UiKit.spacer(this, 12));
        Button bDel = UiKit.btn(this, "Remove Target", "danger");
        bDel.setOnClickListener(v -> {
            targetStore.deleteById(id);
            dialog.dismiss();
            refreshTargetsList();
            toast("Removed target");
        });
        body.addView(bDel);
        sv.addView(body);
        dialog.show();
    }

    // ==================== TAB 3: CONFIG ====================
    private View buildConfigPage() {
        LinearLayout page = new LinearLayout(this);

        // Output schema profile
        LinearLayout outCard = UiKit.card(this, false);
        outCard.addView(UiKit.title(this, "REA_MCP_OUTPUT_SCHEMA_PROFILE"));
        outCard.addView(UiKit.body(this,
                "Matches mcpOutputSchemaProfile.js: accepts \"off\" (default, omits output schemas) or \"compact\" (4,096-byte budget per tool). \"full\" was removed.",
                UiKit.MUTED, 11.5f));
        RadioGroup outRg = new RadioGroup(this);
        rbOutOff = new RadioButton(this);
        rbOutOff.setText("off (default — smallest tools/list)");
        rbOutOff.setTextColor(UiKit.TEXT);
        rbOutCompact = new RadioButton(this);
        rbOutCompact.setText("compact (4,096 B per-tool output schema budget)");
        rbOutCompact.setTextColor(UiKit.TEXT);
        outRg.addView(rbOutOff);
        outRg.addView(rbOutCompact);
        outRg.setOnCheckedChangeListener((g, cid) -> {
            if (cid == rbOutOff.getId()) outputProfile = "off";
            else if (cid == rbOutCompact.getId()) outputProfile = "compact";
            saveConfig();
            refreshConfigOutputs();
            refreshHome();
        });
        outCard.addView(outRg);
        page.addView(outCard);

        // Catalog profile
        LinearLayout catCard = UiKit.card(this, false);
        catCard.addView(UiKit.title(this, "REA_MCP_TOOL_CATALOG_PROFILE"));
        RadioGroup catRg = new RadioGroup(this);
        rbCatFull = new RadioButton(this);
        rbCatFull.setText("full (default — advertise selected families upfront)");
        rbCatFull.setTextColor(UiKit.TEXT);
        rbCatHotCold = new RadioButton(this);
        rbCatHotCold.setText("hot-cold (4 hot tools + discover_tools on demand)");
        rbCatHotCold.setTextColor(UiKit.TEXT);
        catRg.addView(rbCatFull);
        catRg.addView(rbCatHotCold);
        catRg.setOnCheckedChangeListener((g, cid) -> {
            if (cid == rbCatFull.getId()) catalogProfile = "full";
            else if (cid == rbCatHotCold.getId()) catalogProfile = "hot-cold";
            saveConfig();
            refreshConfigOutputs();
            refreshHome();
        });
        catCard.addView(catRg);
        page.addView(catCard);

        // Families card
        LinearLayout famCard = UiKit.card(this, false);
        LinearLayout fh = UiKit.row(this);
        TextView ft = UiKit.title(this, "REA_MCP_TOOL_FAMILIES");
        ft.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        cfgFamilyChip = UiKit.chip(this, "2 selected", UiKit.ACCENT_DIM, UiKit.ACCENT, UiKit.BORDER_ACCENT);
        fh.addView(ft);
        fh.addView(cfgFamilyChip);
        famCard.addView(fh);

        LinearLayout fbRow = UiKit.row(this);
        Button bAll = UiKit.btn(this, "All (default)", "secondary");
        bAll.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bTrim = UiKit.btn(this, "session,artifact", "secondary");
        bTrim.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bAll.setOnClickListener(v -> {
            selectedFamilies.clear();
            saveConfig();
            rebuildConfigFamilies();
            refreshConfigOutputs();
            refreshHome();
        });
        bTrim.setOnClickListener(v -> {
            selectedFamilies.clear();
            selectedFamilies.add("session");
            selectedFamilies.add("artifact");
            saveConfig();
            rebuildConfigFamilies();
            refreshConfigOutputs();
            refreshHome();
        });
        fbRow.addView(bAll);
        fbRow.addView(UiKit.hSpacer(this, 8));
        fbRow.addView(bTrim);
        famCard.addView(UiKit.spacer(this, 8));
        famCard.addView(fbRow);

        familyCheckboxContainer = new LinearLayout(this);
        familyCheckboxContainer.setOrientation(LinearLayout.VERTICAL);
        famCard.addView(UiKit.spacer(this, 8));
        famCard.addView(familyCheckboxContainer);
        page.addView(famCard);

        // Apply card
        LinearLayout applyCard = UiKit.card(this, true);
        LinearLayout tr = UiKit.row(this);
        TextView tl = UiKit.body(this, "timeoutSeconds", UiKit.MUTED, 12.5f);
        tl.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        timeoutEt = UiKit.input(this, "450", String.valueOf(timeoutSeconds), false);
        timeoutEt.setLayoutParams(new LinearLayout.LayoutParams(UiKit.dp(this, 90), ViewGroup.LayoutParams.WRAP_CONTENT));
        timeoutEt.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) {
                try {
                    timeoutSeconds = Math.max(10, Math.min(3600, Integer.parseInt(timeoutEt.getText().toString().trim())));
                } catch (Exception ignored) { timeoutSeconds = 450; }
                timeoutEt.setText(String.valueOf(timeoutSeconds));
                saveConfig();
                refreshConfigOutputs();
            }
        });
        tr.addView(tl);
        tr.addView(timeoutEt);
        applyCard.addView(tr);

        Button bRestart = UiKit.btn(this, "Apply & Restart Embedded rea mcp", "primary");
        bRestart.setOnClickListener(v -> restartEmbeddedMcp());
        applyCard.addView(UiKit.spacer(this, 10));
        applyCard.addView(bRestart);
        cfgStatusTv = UiKit.body(this, "", UiKit.ACCENT, 12f);
        applyCard.addView(UiKit.spacer(this, 4));
        applyCard.addView(cfgStatusTv);
        page.addView(applyCard);

        // Generated snippets
        genJsonTv = UiKit.monoBox(this, "", 0);
        page.addView(makeSnippetCard("Antigravity mcp_config.json", genJsonTv, "mcp_config.json"));
        genTomlTv = UiKit.monoBox(this, "", 0);
        page.addView(makeSnippetCard("Codex config.toml", genTomlTv, "config.toml"));
        genCmdTv = UiKit.monoBox(this, "", 0);
        page.addView(makeSnippetCard("CLI Setup Command", genCmdTv, "rea-setup.sh"));

        return makeScrollPage(page);
    }

    private View makeSnippetCard(String title, TextView box, String shareName) {
        LinearLayout card = UiKit.card(this, false);
        LinearLayout r = UiKit.row(this);
        TextView t = UiKit.title(this, title);
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bCopy = UiKit.btn(this, "Copy", "secondary");
        Button bShare = UiKit.btn(this, "Share", "secondary");
        bCopy.setOnClickListener(v -> UiKit.copy(this, shareName, box.getText().toString()));
        bShare.setOnClickListener(v -> UiKit.share(this, shareName, box.getText().toString()));
        r.addView(t);
        r.addView(bCopy);
        r.addView(UiKit.hSpacer(this, 6));
        r.addView(bShare);
        card.addView(r);
        card.addView(box);
        return card;
    }

    private void rebuildConfigFamilies() {
        familyCheckboxContainer.removeAllViews();
        for (CatalogStore.Family f : catalog.families) {
            CheckBox cb = new CheckBox(this);
            long b = "compact".equals(outputProfile) ? f.bytesCompactEst : f.bytesOff;
            cb.setText(f.id + "  (" + f.count + " tools · " + UiKit.fmtBytes(b) + ")");
            cb.setTextColor(UiKit.TEXT_SOFT);
            cb.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
            cb.setChecked(selectedFamilies.contains(f.id));
            cb.setOnCheckedChangeListener((btn, checked) -> {
                if (checked) selectedFamilies.add(f.id);
                else selectedFamilies.remove(f.id);
                saveConfig();
                refreshConfigOutputs();
                refreshHome();
            });
            familyCheckboxContainer.addView(cb);
        }
    }

    private void refreshConfigOutputs() {
        if (rbOutOff == null) return;
        rbOutOff.setChecked("off".equals(outputProfile));
        rbOutCompact.setChecked("compact".equals(outputProfile));
        rbCatFull.setChecked("full".equals(catalogProfile));
        rbCatHotCold.setChecked("hot-cold".equals(catalogProfile));
        cfgFamilyChip.setText(selectedFamilies.isEmpty() ? "All (288)" : selectedFamilies.size() + " selected");

        try {
            JSONObject env = new JSONObject();
            if (!selectedFamilies.isEmpty()) env.put("REA_MCP_TOOL_FAMILIES", TextUtils.join(",", selectedFamilies));
            env.put("REA_MCP_OUTPUT_SCHEMA_PROFILE", outputProfile);
            if ("hot-cold".equals(catalogProfile)) env.put("REA_MCP_TOOL_CATALOG_PROFILE", "hot-cold");
            JSONObject rea = new JSONObject()
                    .put("env", env)
                    .put("command", "node")
                    .put("args", new JSONArray(Arrays.asList("rea", "mcp")))
                    .put("timeoutSeconds", timeoutSeconds);
            genJsonTv.setText(new JSONObject().put("mcpServers", new JSONObject().put("rea", rea)).toString(2));
        } catch (Exception ignored) {}

        StringBuilder toml = new StringBuilder();
        toml.append("[mcp_servers.rea]\n");
        toml.append("command = \"node\"\n");
        toml.append("args = [\"rea\", \"mcp\"]\n");
        toml.append("startup_timeout_sec = 30\n");
        toml.append("tool_timeout_sec = ").append(timeoutSeconds).append("\n\n");
        toml.append("[mcp_servers.rea.env]\n");
        if (!selectedFamilies.isEmpty()) {
            toml.append("REA_MCP_TOOL_FAMILIES = \"").append(TextUtils.join(",", selectedFamilies)).append("\"\n");
        }
        toml.append("REA_MCP_OUTPUT_SCHEMA_PROFILE = \"").append(outputProfile).append("\"\n");
        if ("hot-cold".equals(catalogProfile)) {
            toml.append("REA_MCP_TOOL_CATALOG_PROFILE = \"hot-cold\"\n");
        }
        genTomlTv.setText(toml.toString().trim());

        StringBuilder cmd = new StringBuilder("rea setup");
        if (!selectedFamilies.isEmpty()) cmd.append(" --tool-families ").append(TextUtils.join(",", selectedFamilies));
        if ("hot-cold".equals(catalogProfile)) cmd.append(" --tool-catalog-profile hot-cold");
        cmd.append(" --yes");
        genCmdTv.setText(cmd.toString());
    }

    // ==================== TAB 3: LOG CONSOLE (PCAPdroid-style) ====================
    private View buildLogPage() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.BG);
        int p = UiKit.dp(this, deviceProfile.contentPadDp);
        root.setPadding(p, p, p, p);

        LinearLayout hdr = UiKit.row(this);
        TextView t = UiKit.title(this, "Native Runtime Log");
        t.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bRef = UiKit.btn(this, "Refresh", "secondary");
        Button bCopy = UiKit.btn(this, "Copy", "secondary");
        Button bRe = UiKit.btn(this, "Re-import", "danger");
        bRef.setOnClickListener(v -> refreshLogTab());
        bCopy.setOnClickListener(v -> UiKit.copy(this, "REA Logs", runtimeManager.getLogs()));
        bRe.setOnClickListener(v -> runtimeManager.startAsync(true));
        hdr.addView(t);
        hdr.addView(bRef);
        hdr.addView(UiKit.hSpacer(this, 6));
        hdr.addView(bCopy);
        hdr.addView(UiKit.hSpacer(this, 6));
        hdr.addView(bRe);
        root.addView(hdr);
        root.addView(UiKit.spacer(this, 8));

        ScrollView sv = new ScrollView(this);
        sv.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        sv.setBackground(UiKit.roundBg(Color.parseColor("#0A0A0A"), UiKit.BORDER, UiKit.dp(this, 1), UiKit.dp(this, 6)));
        int cp = UiKit.dp(this, 10);
        sv.setPadding(cp, cp, cp, cp);
        logTabConsoleTv = new TextView(this);
        logTabConsoleTv.setTextColor(Color.parseColor("#B2DFDB"));
        logTabConsoleTv.setTypeface(Typeface.MONOSPACE);
        logTabConsoleTv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f);
        logTabConsoleTv.setTextIsSelectable(true);
        logTabConsoleTv.setText("(waiting for runtime logs...)");
        sv.addView(logTabConsoleTv);
        root.addView(sv);
        return root;
    }

    private void refreshLogTab() {
        if (logTabConsoleTv != null && runtimeManager != null) {
            String logs = runtimeManager.getLogs();
            logTabConsoleTv.setText(logs.isEmpty() ? "(no logs yet)" : logs);
        }
    }

    // ==================== TAB 4: CONFIG + DOCS & PROMPTS ====================
    private LinearLayout docsInner;

    private View buildConfigAndDocsPage() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setBackgroundColor(UiKit.BG);

        LinearLayout toggleRow = UiKit.row(this);
        int tp = UiKit.dp(this, deviceProfile.contentPadDp);
        toggleRow.setPadding(tp, tp, tp, 0);
        Button bCfg = UiKit.btn(this, "Settings", "primary");
        bCfg.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button bDocs = UiKit.btn(this, "Docs & Prompts", "secondary");
        bDocs.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        toggleRow.addView(bCfg);
        toggleRow.addView(UiKit.hSpacer(this, 8));
        toggleRow.addView(bDocs);
        outer.addView(toggleRow);

        FrameLayout sub = new FrameLayout(this);
        sub.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        View cfgView = buildConfigPage();
        View docsView = buildDocsPage();
        docsView.setVisibility(View.GONE);
        sub.addView(cfgView);
        sub.addView(docsView);
        outer.addView(sub);

        bCfg.setOnClickListener(v -> {
            cfgView.setVisibility(View.VISIBLE);
            docsView.setVisibility(View.GONE);
            bCfg.setTextColor(UiKit.ACCENT_DARK);
            bCfg.setBackground(UiKit.roundBg(UiKit.ACCENT, UiKit.ACCENT, UiKit.dp(this, 1), UiKit.dp(this, 6)));
            bDocs.setTextColor(UiKit.TEXT);
            bDocs.setBackground(UiKit.roundBg(UiKit.SURFACE_2, UiKit.BORDER, UiKit.dp(this, 1), UiKit.dp(this, 6)));
        });
        bDocs.setOnClickListener(v -> {
            cfgView.setVisibility(View.GONE);
            docsView.setVisibility(View.VISIBLE);
            bDocs.setTextColor(UiKit.ACCENT_DARK);
            bDocs.setBackground(UiKit.roundBg(UiKit.ACCENT, UiKit.ACCENT, UiKit.dp(this, 1), UiKit.dp(this, 6)));
            bCfg.setTextColor(UiKit.TEXT);
            bCfg.setBackground(UiKit.roundBg(UiKit.SURFACE_2, UiKit.BORDER, UiKit.dp(this, 1), UiKit.dp(this, 6)));
        });
        return outer;
    }

    private View buildDocsPage() {
        docsInner = new LinearLayout(this);
        return makeScrollPage(docsInner);
    }

    private void rebuildDocsPage() {
        docsInner.removeAllViews();
        LinearLayout up = UiKit.card(this, true);
        up.addView(UiKit.eyebrow(this, "Upstream Source"));
        up.addView(UiKit.title(this, "morluto/rea (rea-agents v7.2.0)"));
        up.addView(UiKit.body(this,
                "All 288 MCP tools (19 families), 231 CLI commands, and 6 prompts are embedded natively via ARM64 libnode_bin.so (no Termux).\n"
                        + "Note: Desktop-only external engines (Ghidra, IDA, Hopper, JADX, Kuna, desktop Chromium/Playwright) cannot run natively on Android ARM64; all pure-JS static, artifact, strings, entropy, layout, session, upload, URL, CLI, and MCP features are included.",
                UiKit.TEXT_SOFT, 11.5f));
        LinearLayout upr = UiKit.row(this);
        Button bOpenUp = UiKit.btn(this, "Open morluto/rea", "primary");
        bOpenUp.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bOpenUp.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(catalog.upstreamUrl))); }
            catch (Exception e) { toast("Cannot open browser"); }
        });
        Button bCopyUp = UiKit.btn(this, "Copy Git URL", "secondary");
        bCopyUp.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bCopyUp.setOnClickListener(v -> UiKit.copy(this, "REA Repo", catalog.upstreamUrl + ".git"));
        upr.addView(bOpenUp);
        upr.addView(UiKit.hSpacer(this, 8));
        upr.addView(bCopyUp);
        up.addView(UiKit.spacer(this, 8));
        up.addView(upr);
        docsInner.addView(up);

        LinearLayout ph = UiKit.card(this, false);
        ph.addView(UiKit.eyebrow(this, "Bundled Workflows"));
        ph.addView(UiKit.title(this, "MCP Prompts (" + catalog.prompts.size() + ")"));
        docsInner.addView(ph);

        for (CatalogStore.Prompt p : catalog.prompts) {
            LinearLayout c = UiKit.card(this, false);
            LinearLayout r = UiKit.row(this);
            TextView nm = new TextView(this);
            nm.setText(p.name);
            nm.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            nm.setTextColor(UiKit.ACCENT);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Button bCopy = UiKit.btn(this, "Copy", "secondary");
            bCopy.setOnClickListener(v -> UiKit.copy(this, p.name, p.name + " " + TextUtils.join(" ", p.args)));
            r.addView(nm);
            r.addView(bCopy);
            c.addView(r);
            c.addView(UiKit.body(this, p.description, UiKit.MUTED, 12f));
            if (!p.args.isEmpty()) {
                c.addView(UiKit.body(this, "Args: " + TextUtils.join(", ", p.args), UiKit.TEXT_SOFT, 11f));
            }
            docsInner.addView(c);
        }

        LinearLayout dh = UiKit.card(this, false);
        dh.addView(UiKit.title(this, "Imported Plugin Skills & Docs (" + catalog.pluginDocs.size() + ")"));
        dh.addView(UiKit.body(this, "From rea-chatgpt-plugin-7.2.1.zip — readable offline.", UiKit.MUTED, 11.5f));
        docsInner.addView(dh);

        for (CatalogStore.PluginDoc d : catalog.pluginDocs) {
            LinearLayout c = UiKit.card(this, false);
            LinearLayout r = UiKit.row(this);
            TextView nm = new TextView(this);
            nm.setText(d.name);
            nm.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            nm.setTextColor(UiKit.TEXT);
            nm.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            r.addView(nm);
            r.addView(UiKit.body(this, UiKit.fmtBytes(d.size), UiKit.MUTED, 11f));
            c.addView(r);
            c.addView(UiKit.body(this, d.path, UiKit.MUTED, 11f));
            c.setOnClickListener(v -> showDocDialog(d));
            docsInner.addView(c);
        }
    }

    private void showDocDialog(CatalogStore.PluginDoc d) {
        ScrollView sv = new ScrollView(this);
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setBackgroundColor(UiKit.SURFACE);
        int p = UiKit.dp(this, 16);
        b.setPadding(p, p, p, p);
        b.addView(UiKit.title(this, d.name));
        b.addView(UiKit.body(this, d.path + (d.truncated ? " (first 16 KB)" : ""), UiKit.MUTED, 11f));
        b.addView(UiKit.monoBox(this, d.content, 0));
        sv.addView(b);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setView(sv)
                .setNeutralButton("Copy", (di, w) -> UiKit.copy(this, d.name, d.content))
                .setPositiveButton("Close", null)
                .show();
    }

    // ==================== RUNTIME & BRIDGE ACTIONS ====================
    @Override
    public void onStatus(String state, String message, int progress, String url) {
        rtStateChip.setText(state.toUpperCase(Locale.ROOT));
        if ("running".equals(state)) {
            rtStateChip.setBackground(UiKit.roundBg(UiKit.OK_DIM, UiKit.OK, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            rtStateChip.setTextColor(UiKit.OK);
            statusPill.setText("ACTIVE");
            statusPill.setBackground(UiKit.roundBg(UiKit.OK_DIM, UiKit.OK, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            statusPill.setTextColor(UiKit.OK);
            if (statusOrbTv != null) {
                statusOrbTv.setText("ACTIVE");
                statusOrbTv.setTextColor(UiKit.OK);
                statusOrbTv.setBackground(UiKit.circleBg(UiKit.OK_DIM, UiKit.OK, UiKit.dp(this, 3)));
            }
            if (statusOrbSubTv != null) statusOrbSubTv.setText("Engine live · tap to stop");
            if (appBarToggleBtn != null) {
                appBarToggleBtn.setText("■ STOP");
                appBarToggleBtn.setTextColor(UiKit.ERR);
                appBarToggleBtn.setBackground(UiKit.roundBg(UiKit.ERR_DIM, UiKit.ERR, UiKit.dp(this, 1), UiKit.dp(this, 6)));
            }
        } else if ("error".equals(state)) {
            rtStateChip.setBackground(UiKit.roundBg(UiKit.ERR_DIM, UiKit.ERR, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            rtStateChip.setTextColor(UiKit.ERR);
            statusPill.setText("ERR");
            statusPill.setBackground(UiKit.roundBg(UiKit.ERR_DIM, UiKit.ERR, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            statusPill.setTextColor(UiKit.ERR);
            if (statusOrbTv != null) {
                statusOrbTv.setText("ERROR");
                statusOrbTv.setTextColor(UiKit.ERR);
                statusOrbTv.setBackground(UiKit.circleBg(UiKit.ERR_DIM, UiKit.ERR, UiKit.dp(this, 3)));
            }
            if (statusOrbSubTv != null) statusOrbSubTv.setText("Tap orb to retry starting engine");
            if (appBarToggleBtn != null) {
                appBarToggleBtn.setText("▶ START");
                appBarToggleBtn.setTextColor(UiKit.ACCENT_DARK);
                appBarToggleBtn.setBackground(UiKit.roundBg(UiKit.OK, UiKit.OK, UiKit.dp(this, 1), UiKit.dp(this, 6)));
            }
        } else if ("stopped".equals(state) || "idle".equals(state)) {
            rtStateChip.setBackground(UiKit.roundBg(UiKit.SURFACE_2, UiKit.BORDER, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            rtStateChip.setTextColor(UiKit.MUTED);
            statusPill.setText("READY");
            statusPill.setBackground(UiKit.roundBg(UiKit.ACCENT_DIM, UiKit.ACCENT, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            statusPill.setTextColor(UiKit.ACCENT);
            if (statusOrbTv != null) {
                statusOrbTv.setText("READY");
                statusOrbTv.setTextColor(UiKit.ACCENT);
                statusOrbTv.setBackground(UiKit.circleBg(UiKit.ACCENT_DIM, UiKit.ACCENT, UiKit.dp(this, 3)));
            }
            if (statusOrbSubTv != null) statusOrbSubTv.setText("Tap orb or START to launch native REA engine");
            if (appBarToggleBtn != null) {
                appBarToggleBtn.setText("▶ START");
                appBarToggleBtn.setTextColor(UiKit.ACCENT_DARK);
                appBarToggleBtn.setBackground(UiKit.roundBg(UiKit.OK, UiKit.OK, UiKit.dp(this, 1), UiKit.dp(this, 6)));
            }
        } else {
            rtStateChip.setBackground(UiKit.roundBg(UiKit.WARN_DIM, UiKit.WARN, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            rtStateChip.setTextColor(UiKit.WARN);
            statusPill.setText(state.toUpperCase(Locale.ROOT));
            statusPill.setBackground(UiKit.roundBg(UiKit.WARN_DIM, UiKit.WARN, UiKit.dp(this, 1), UiKit.dp(this, 4)));
            statusPill.setTextColor(UiKit.WARN);
            if (statusOrbTv != null) {
                statusOrbTv.setText(progress > 0 && progress < 100 ? progress + "%" : "WAIT");
                statusOrbTv.setTextColor(UiKit.WARN);
                statusOrbTv.setBackground(UiKit.circleBg(UiKit.WARN_DIM, UiKit.WARN, UiKit.dp(this, 3)));
            }
            if (statusOrbSubTv != null) statusOrbSubTv.setText(message);
            if (appBarToggleBtn != null) {
                appBarToggleBtn.setText("■ STOP");
                appBarToggleBtn.setTextColor(UiKit.ERR);
                appBarToggleBtn.setBackground(UiKit.roundBg(UiKit.ERR_DIM, UiKit.ERR, UiKit.dp(this, 1), UiKit.dp(this, 6)));
            }
        }
        rtMessageTv.setText(message);
        rtProgress.setProgress(Math.max(0, Math.min(100, progress)));
        if (activeTab == 3) refreshLogTab();
        if ("running".equals(state) && url != null && !url.isEmpty()) {
            bridgeUrl = url;
            headerSubtitle.setText(deviceProfile.summaryLine() + " · " + url.replace("http://", ""));
            rtProgress.postDelayed(() -> pingHealthAsync(true), 1500);
            rtProgress.postDelayed(() -> pingHealthAsync(true), 5000);
            rtProgress.postDelayed(() -> pingHealthAsync(true), 9500);
        }
    }

    private void pingHealthAsync(boolean quiet) {
        if (bridgeUrl.isEmpty()) {
            if (!quiet) toast("Runtime is still starting");
            return;
        }
        executor.execute(() -> {
            try {
                JSONObject h = BridgeClient.getJson(bridgeUrl, "/health", 4000);
                lastHealth = h;
                runOnUiThread(() -> {
                    refreshHome();
                    if (h.optBoolean("running")) {
                        JSONObject st = h.optJSONObject("stats");
                        int tc = st == null ? 0 : st.optInt("tool_count");
                        statusPill.setText("Live (" + tc + ")");
                        if (!quiet) toast("Live MCP: " + tc + " tools");
                    } else if (!quiet) {
                        toast("Bridge reachable (starting rea mcp...)");
                    }
                });
            } catch (Exception e) {
                if (!quiet) runOnUiThread(() -> toast("Health check failed: " + e.getMessage()));
            }
        });
    }

    private void executeCli(String rawCmd) {
        if (bridgeUrl.isEmpty()) {
            cliOutTv.setText("Embedded runtime not ready yet.");
            cliOutTv.setVisibility(View.VISIBLE);
            return;
        }
        List<String> args = parseCliArgs(rawCmd.isEmpty() ? "--version" : rawCmd);
        cliMetaTv.setText("running...");
        cliOutTv.setText("Running rea " + TextUtils.join(" ", args) + " ...");
        cliOutTv.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            try {
                JSONObject res = BridgeClient.runCli(bridgeUrl, args);
                String out = res.optString("stdout", "");
                String err = res.optString("stderr", "");
                String combined = (out + (err.isEmpty() ? "" : "\n--- stderr ---\n" + err)).trim();
                String meta = "exit " + res.optInt("exitCode") + " · " + res.optLong("latency_ms") + " ms";
                runOnUiThread(() -> {
                    cliMetaTv.setText(meta);
                    cliOutTv.setText(combined.isEmpty() ? "(no output)" : combined);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    cliMetaTv.setText("error");
                    cliOutTv.setText("Error: " + e.getMessage());
                });
            }
        });
    }

    private void runQuickTool(String name, JSONObject args) {
        liveOutCard.setVisibility(View.VISIBLE);
        liveOutTitle.setText(name + " (calling...)");
        liveOutTv.setText("");
        if (bridgeUrl.isEmpty()) {
            liveOutTitle.setText(name + " (offline)");
            liveOutTv.setText("Embedded runtime is still starting.");
            return;
        }
        executor.execute(() -> {
            try {
                JSONObject resp = BridgeClient.callTool(bridgeUrl, name, args);
                String txt = resp.toString(2);
                long ms = resp.optLong("latency_ms");
                runOnUiThread(() -> {
                    liveOutTitle.setText(name + " (" + ms + " ms)");
                    liveOutTv.setText(txt);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    liveOutTitle.setText(name + " (error)");
                    liveOutTv.setText(e.getMessage());
                });
            }
        });
    }

    private void restartEmbeddedMcp() {
        if (bridgeUrl.isEmpty()) {
            cfgStatusTv.setText("Embedded runtime not ready yet.");
            return;
        }
        cfgStatusTv.setText("Restarting embedded rea mcp...");
        final List<String> fams = new ArrayList<>(selectedFamilies);
        executor.execute(() -> {
            try {
                JSONObject h = BridgeClient.restartSession(bridgeUrl, fams, outputProfile, catalogProfile);
                lastHealth = h;
                JSONObject st = h.optJSONObject("stats");
                String msg = st == null
                        ? "Restarted"
                        : "Live: " + st.optInt("tool_count") + " tools · " + UiKit.fmtBytes(st.optLong("tools_list_bytes")) + " (" + h.optLong("startup_ms") + " ms)";
                runOnUiThread(() -> {
                    cfgStatusTv.setText(msg);
                    refreshHome();
                });
            } catch (Exception e) {
                runOnUiThread(() -> cfgStatusTv.setText("Failed: " + e.getMessage()));
            }
        });
    }

    private boolean matchesSelectedFamily(CatalogStore.Tool t) {
        if (selectedFamilies.isEmpty()) return true;
        for (String f : t.families) if (selectedFamilies.contains(f)) return true;
        return false;
    }

    private static List<String> parseCliArgs(String raw) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        char quote = 0;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (quote != 0) {
                if (ch == quote) quote = 0;
                else if (ch == '\\' && i + 1 < raw.length()) cur.append(raw.charAt(++i));
                else cur.append(ch);
            } else if (ch == '"' || ch == '\'') {
                quote = ch;
            } else if (Character.isWhitespace(ch)) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(ch);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBackPressed() {
        if (activeTab != 0) {
            switchTab(0);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (runtimeManager != null) runtimeManager.stopBridge();
        executor.shutdownNow();
        super.onDestroy();
    }
}

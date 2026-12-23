package com.sufiyan.universalbridge;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileWriter;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.Enumeration;

/**
 * Universal AI-to-Device Bridge — dashboard.
 * Dark, card-based UI built programmatically (framework APIs only).
 */
public class MainActivity extends Activity implements BridgeState.Listener {

    private static final int BG = Color.parseColor("#0B1220");
    private static final int CARD = Color.parseColor("#131E33");
    private static final int TEXT = Color.parseColor("#E2E8F0");
    private static final int MUTED = Color.parseColor("#94A3B8");
    private static final int ACCENT = Color.parseColor("#38BDF8");
    private static final int GREEN = Color.parseColor("#22C55E");
    private static final int RED = Color.parseColor("#EF4444");
    private static final int AMBER = Color.parseColor("#F59E0B");

    private static final int REQ_NOTIFICATIONS = 42;
    private static final int REQ_SCREEN_CAPTURE = 43;

    private BridgeState state;

    private TextView bannerView;
    private TextView statusView;
    private TextView codeView;
    private TextView addressView;
    private TextView notifHintView;
    private TextView logView;
    private TextView accessibilityStatusView;
    private TextView sharingStatusView;
    private Switch screenSwitch;
    private Switch sharingSwitch;
    private boolean suppressScreenListener = false;
    private boolean suppressSharingListener = false;
    private boolean sharingConsentPending = false;
    private Button startStopBtn;

    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private final Runnable poller = new Runnable() {
        @Override public void run() {
            refresh();
            pollHandler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        state = BridgeState.get(this);
        state.setListener(this);
        // MediaProjection consent is per-session and cannot persist: if the
        // pref says sharing was on but no capture is live, the session ended.
        if (state.permSharing() && !ScreenStreamer.get().isLive()) {
            state.setPermSharing(false);
        }
        seedSampleFiles();
        buildUi();
        refresh();
    }

    @Override
    protected void onResume() {
        super.onResume();
        state.setListener(this);
        refresh();
        pollHandler.removeCallbacks(poller);
        pollHandler.postDelayed(poller, 2000);
    }

    @Override
    protected void onPause() {
        pollHandler.removeCallbacks(poller);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        // The bridge lives in BridgeService now — destroying the activity
        // (backgrounding, swiping away) must NOT stop the server.
        pollHandler.removeCallbacks(poller);
        super.onDestroy();
    }

    // ------------------------------------------------------------------- UI

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private TextView text(String s, int sizeSp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sizeSp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(rounded(CARD, 16));
        c.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, dp(8));
        c.setLayoutParams(lp);
        return c;
    }

    private Button button(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(fg);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setBackground(rounded(bg, 12));
        b.setAllCaps(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.setMargins(0, dp(6), 0, dp(6));
        b.setLayoutParams(lp);
        return b;
    }

    private void buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), dp(24), dp(20), dp(24));
        scroll.addView(root);

        // Header
        TextView title = text("Universal Bridge", 28, TEXT, true);
        root.addView(title);
        TextView sub = text("AI-to-Device Connector  •  Prototype v0.7", 14, MUTED, false);
        sub.setPadding(0, dp(2), 0, dp(10));
        root.addView(sub);

        // Active banner (visible indicator while AI bridge is running)
        bannerView = text("", 14, Color.WHITE, true);
        bannerView.setGravity(Gravity.CENTER);
        bannerView.setPadding(dp(12), dp(10), dp(12), dp(10));
        bannerView.setBackground(rounded(GREEN, 12));
        bannerView.setVisibility(View.GONE);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(0, dp(4), 0, dp(8));
        bannerView.setLayoutParams(blp);
        root.addView(bannerView);

        // Status card
        LinearLayout statusCard = card();
        statusCard.addView(text("BRIDGE STATUS", 12, ACCENT, true));
        statusView = text("Stopped", 22, TEXT, true);
        statusView.setPadding(0, dp(6), 0, dp(2));
        statusCard.addView(statusView);
        addressView = text("", 14, MUTED, false);
        statusCard.addView(addressView);
        notifHintView = text("", 13, AMBER, false);
        notifHintView.setPadding(0, dp(6), 0, 0);
        notifHintView.setVisibility(View.GONE);
        statusCard.addView(notifHintView);

        startStopBtn = button("Start Bridge", ACCENT, Color.parseColor("#06202F"));
        startStopBtn.setOnClickListener(v -> toggleServer());
        statusCard.addView(startStopBtn);

        Button emergency = button("Emergency Disconnect", RED, Color.WHITE);
        emergency.setOnClickListener(v -> emergencyDisconnect());
        statusCard.addView(emergency);
        root.addView(statusCard);

        // Pairing card
        LinearLayout pairCard = card();
        pairCard.addView(text("PAIRING CODE", 12, ACCENT, true));
        codeView = text("------", 40, TEXT, true);
        codeView.setGravity(Gravity.CENTER);
        codeView.setPadding(0, dp(8), 0, dp(4));
        pairCard.addView(codeView);
        TextView pairHint = text(
                "AI clients must send this code in the X-Bridge-Token header. "
                        + "Anyone on your Wi-Fi with this code can use the enabled tools — "
                        + "keep it private and regenerate it if shared.", 13, MUTED, false);
        pairCard.addView(pairHint);
        Button regen = button("Regenerate Code", Color.parseColor("#1E293B"), TEXT);
        regen.setOnClickListener(v -> {
            state.regenerateCode();
            state.log("pairing", true, "pairing code regenerated");
            refresh();
            Toast.makeText(this, "New pairing code generated", Toast.LENGTH_SHORT).show();
        });
        pairCard.addView(regen);
        root.addView(pairCard);

        // Permissions card
        LinearLayout permCard = card();
        permCard.addView(text("PERMISSIONS", 12, ACCENT, true));
        permCard.addView(permRow("File Access",
                "files.list / files.read in the approved folder only",
                state.permFiles(), v -> { state.setPermFiles(v); logPerm("File Access", v); }));
        permCard.addView(permRow("App Launch",
                "apps.list / apps.open",
                state.permApps(), v -> { state.setPermApps(v); logPerm("App Launch", v); }));
        permCard.addView(permRow("Device Info",
                "device.info (model, Android version, battery)",
                state.permDeviceInfo(), v -> { state.setPermDeviceInfo(v); logPerm("Device Info", v); }));
        permCard.addView(screenPermRow());
        permCard.addView(sharingPermRow());
        TextView folderHint = text("Approved folder: " + state.approvedDir().getAbsolutePath(),
                12, MUTED, false);
        folderHint.setPadding(0, dp(10), 0, 0);
        permCard.addView(folderHint);
        root.addView(permCard);

        // Screen control / accessibility card
        LinearLayout screenCard = card();
        screenCard.addView(text("SCREEN CONTROL — RAINBOW BORDER", 12, ACCENT, true));
        accessibilityStatusView = text("", 15, TEXT, true);
        accessibilityStatusView.setPadding(0, dp(8), 0, dp(4));
        screenCard.addView(accessibilityStatusView);
        TextView screenHint = text(
                "When Screen Control is ON and the accessibility service is enabled, "
                        + "a rainbow border frames your screen while the AI is in "
                        + "control — no cursor floating over your content. Only the "
                        + "tap itself shows, as a brief ripple where it lands (fading "
                        + "dots along a swipe), and every action is written to the "
                        + "activity log.\n\n"
                        + "Android does not let apps turn this on by themselves. Enable it "
                        + "yourself: Settings > Accessibility > Universal Bridge > ON.\n"
                        + "If the switch is greyed out (sideloaded app): Settings > Apps > "
                        + "Universal Bridge > ⋮ menu > Allow restricted settings, then "
                        + "come back and enable it.", 13, MUTED, false);
        screenCard.addView(screenHint);
        Button openA11y = button("Open Accessibility Settings",
                Color.parseColor("#1E293B"), TEXT);
        openA11y.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception e) {
                Toast.makeText(this, "Could not open Settings: " + e.getMessage(),
                        Toast.LENGTH_LONG).show();
            }
        });
        screenCard.addView(openA11y);
        sharingStatusView = text("", 15, TEXT, true);
        sharingStatusView.setPadding(0, dp(14), 0, dp(4));
        screenCard.addView(sharingStatusView);
        TextView sharingHint = text(
                "Screen Sharing streams your screen live to the AI "
                        + "(GET /stream MJPEG + screen.frame), so it sees changes "
                        + "without the ~1-per-second screenshot limit. Android shows "
                        + "its own consent dialog every session — no app can bypass "
                        + "it — and a notification stays visible while live. Turn "
                        + "Screen Sharing OFF or use Emergency Disconnect to stop "
                        + "instantly.", 13, MUTED, false);
        screenCard.addView(sharingHint);
        root.addView(screenCard);

        // Tools card
        LinearLayout toolsCard = card();
        toolsCard.addView(text("AVAILABLE TOOLS", 12, ACCENT, true));
        String[] tools = {
                "device.info — model, Android version, battery",
                "files.list — approved folder contents",
                "files.read — read a file (traversal blocked)",
                "apps.list — launchable apps",
                "apps.open — launch app by package",
                "screen.size — screen pixels + density",
                "screen.cursor_move — brief pulse at a point (no cursor)",
                "screen.tap / screen.long_press — tap, ripple shows where",
                "screen.swipe — swipe, fading dot trail",
                "screen.screenshot — see the screen (JPEG)",
                "screen.frame — latest live frame, no rate limit",
                "GET /stream — live MJPEG screen stream",
                "screen.type / screen.paste_text — type into focused field",
                "screen.key — back/home/enter/delete/...",
                "screen.actions — batch steps in one call",
                "screen.click_verify — tap + prove screen changed",
                "screen.back / screen.home — system buttons",
        };
        for (String t : tools) {
            TextView tv = text("•  " + t, 14, TEXT, false);
            tv.setPadding(0, dp(5), 0, dp(5));
            toolsCard.addView(tv);
        }
        root.addView(toolsCard);

        // Activity log card
        LinearLayout logCard = card();
        logCard.addView(text("ACTIVITY LOG", 12, ACCENT, true));
        logView = text("No activity yet.", 13, MUTED, false);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(0, dp(8), 0, 0);
        ScrollView logScroll = new ScrollView(this);
        logScroll.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(220)));
        logScroll.addView(logView);
        logCard.addView(logScroll);
        root.addView(logCard);

        setContentView(scroll);
    }

    private interface PermToggle { void apply(boolean v); }

    private View permRow(String label, String desc, boolean initial, PermToggle toggle) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(text(label, 16, TEXT, true));
        texts.addView(text(desc, 13, MUTED, false));
        row.addView(texts);

        Switch sw = new Switch(this);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> toggle.apply(isChecked));
        row.addView(sw);
        return row;
    }

    /** Screen Control row — kept separate so we hold the Switch reference. */
    private View screenPermRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(text("Screen Control", 16, TEXT, true));
        texts.addView(text("screen.* — rainbow border, tap, swipe, type (default OFF)",
                13, MUTED, false));
        row.addView(texts);

        screenSwitch = new Switch(this);
        screenSwitch.setChecked(state.permScreen());
        screenSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressScreenListener) return;
            state.setPermScreen(isChecked);
            logPerm("Screen Control", isChecked);
            BridgeAccessibilityService svc = BridgeAccessibilityService.get();
            if (svc != null) svc.syncBorderVisibility();
            if (isChecked && svc == null) {
                Toast.makeText(this,
                        "Now enable Universal Bridge in Accessibility Settings.",
                        Toast.LENGTH_LONG).show();
            }
            refresh();
        });
        row.addView(screenSwitch);
        return row;
    }

    /** Screen Sharing row — ON launches the system MediaProjection dialog. */
    private View sharingPermRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        texts.addView(text("Screen Sharing", 16, TEXT, true));
        texts.addView(text("Live stream + screen.frame (default OFF, "
                + "system dialog each session)", 13, MUTED, false));
        row.addView(texts);

        sharingSwitch = new Switch(this);
        sharingSwitch.setChecked(state.permSharing()
                && ScreenStreamer.get().isLive());
        sharingSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (suppressSharingListener) return;
            if (isChecked) {
                requestScreenCapture();
            } else {
                BridgeService.stopSharing(this);
                logPerm("Screen Sharing", false);
                pollHandler.postDelayed(this::refresh, 400);
                refresh();
            }
        });
        row.addView(sharingSwitch);
        return row;
    }

    private void requestScreenCapture() {
        // The stream is served by the bridge server, so make sure it runs.
        if (!BridgeService.isRunning) {
            if (state.pairingCode == null) state.regenerateCode();
            requestNotificationPermissionIfNeeded();
            try { BridgeService.start(this); } catch (Exception ignored) { }
        }
        MediaProjectionManager mpm = (MediaProjectionManager)
                getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            sharingConsentPending = true;
            startActivityForResult(mpm.createScreenCaptureIntent(),
                    REQ_SCREEN_CAPTURE);
        } catch (Exception e) {
            sharingConsentPending = false;
            state.setPermSharing(false);
            Toast.makeText(this, "Could not open screen-share dialog: "
                    + e.getMessage(), Toast.LENGTH_LONG).show();
            refresh();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SCREEN_CAPTURE) return;
        sharingConsentPending = false;
        if (resultCode == RESULT_OK && data != null) {
            BridgeService.startSharing(this, resultCode, data);
            logPerm("Screen Sharing", true);
            Toast.makeText(this, "Screen sharing starting…", Toast.LENGTH_SHORT).show();
        } else {
            state.setPermSharing(false);
            state.log("screen.sharing", false,
                    "user denied the system screen-share dialog");
            Toast.makeText(this,
                    "Screen sharing not started — permission denied.",
                    Toast.LENGTH_LONG).show();
        }
        pollHandler.postDelayed(this::refresh, 600);
        refresh();
    }

    // --------------------------------------------------------------- Actions

    private void toggleServer() {
        if (BridgeService.isRunning) {
            BridgeService.stop(this);
        } else {
            if (state.pairingCode == null) state.regenerateCode();
            requestNotificationPermissionIfNeeded();
            try {
                BridgeService.start(this);
            } catch (Exception e) {
                Toast.makeText(this, "Could not start: " + e.getMessage(), Toast.LENGTH_LONG).show();
                state.log("server", false, "start failed: " + e.getMessage());
            }
        }
        // Service state settles asynchronously; poller + listener refresh UI.
        pollHandler.postDelayed(this::refresh, 400);
        refresh();
    }

    /** Android 13+: ask for notification permission; bridge runs either way. */
    private void requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(
                    new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIFICATIONS);
        }
    }

    private boolean notificationsAllowed() {
        return Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_NOTIFICATIONS) {
            boolean granted = grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                Toast.makeText(this,
                        "Bridge still runs, but its notification will be hidden.",
                        Toast.LENGTH_LONG).show();
            }
            refresh();
        }
    }

    private void emergencyDisconnect() {
        // Stop live capture instantly, then the server.
        ScreenStreamer.get().stop();
        state.setPermSharing(false);
        BridgeService.stop(this);
        state.clearPairing();
        // Screen control off + rainbow border hidden immediately.
        state.setPermScreen(false);
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc != null) svc.hideBorder();
        state.log("pairing", true,
                "EMERGENCY DISCONNECT — sharing stopped, server stopped, "
                        + "pairing cleared, screen control off, border hidden");
        Toast.makeText(this, "Disconnected. Pairing code cleared.", Toast.LENGTH_LONG).show();
        pollHandler.postDelayed(this::refresh, 400);
        refresh();
    }

    private void logPerm(String name, boolean v) {
        state.log("permission", true, name + (v ? " enabled" : " disabled"));
    }

    // --------------------------------------------------------------- Refresh

    private void refresh() {
        runOnUiThread(() -> {
            boolean running = BridgeService.isRunning;
            bannerView.setVisibility(running ? View.VISIBLE : View.GONE);
            if (running) bannerView.setText("●  AI bridge active on port " + BridgeServer.PORT);
            statusView.setText(running ? "Running" : "Stopped");
            statusView.setTextColor(running ? GREEN : AMBER);
            String ip = localIp();
            addressView.setText(running
                    ? "Connect AI clients to  http://" + ip + ":" + BridgeServer.PORT
                    : "Server is off. No AI can reach this device.");
            boolean showNotifHint = running && !notificationsAllowed();
            notifHintView.setVisibility(showNotifHint ? View.VISIBLE : View.GONE);
            if (showNotifHint) {
                notifHintView.setText("⚠ Notification permission is off — the bridge "
                        + "is running, but its status notification is hidden. "
                        + "Enable notifications for Universal Bridge in Settings to see it.");
            }
            startStopBtn.setText(running ? "Stop Bridge" : "Start Bridge");
            codeView.setText(state.pairingCode != null ? state.pairingCode : "------");

            // Accessibility service status + Screen Control switch sync
            boolean a11y = BridgeAccessibilityService.isEnabled();
            boolean screenOn = state.permScreen();
            if (a11y && screenOn) {
                accessibilityStatusView.setText("● AI control active — rainbow border (tap, swipe, type)");
                accessibilityStatusView.setTextColor(GREEN);
            } else if (a11y) {
                accessibilityStatusView.setText("Accessibility service: Enabled "
                        + "(turn Screen Control ON to show the rainbow border)");
                accessibilityStatusView.setTextColor(ACCENT);
            } else {
                accessibilityStatusView.setText("Accessibility service: Not enabled");
                accessibilityStatusView.setTextColor(AMBER);
            }
            if (screenSwitch != null && screenSwitch.isChecked() != screenOn) {
                suppressScreenListener = true;
                screenSwitch.setChecked(screenOn);
                suppressScreenListener = false;
            }

            // Live sharing status + switch sync
            ScreenStreamer streamer = ScreenStreamer.get();
            boolean live = streamer.isLive();
            if (live) {
                sharingStatusView.setText("● Screen sharing LIVE — "
                        + streamer.frameWidth() + "×" + streamer.frameHeight()
                        + " @ ~" + streamer.fps() + " fps");
                sharingStatusView.setTextColor(RED);
            } else {
                sharingStatusView.setText("Screen sharing: Off");
                sharingStatusView.setTextColor(MUTED);
            }
            if (sharingSwitch != null && !sharingConsentPending
                    && sharingSwitch.isChecked() != live) {
                suppressSharingListener = true;
                sharingSwitch.setChecked(live);
                suppressSharingListener = false;
            }

            refreshLog();
        });
    }

    private void refreshLog() {
        java.util.List<String> entries = state.logSnapshot();
        if (entries.isEmpty()) {
            logView.setText("No activity yet.");
        } else {
            StringBuilder sb = new StringBuilder();
            for (String e : entries) sb.append(e).append("\n");
            logView.setText(sb.toString());
        }
    }

    @Override public void onLogChanged() { runOnUiThread(this::refreshLog); }
    @Override public void onServerStateChanged() { refresh(); }

    // ---------------------------------------------------------------- Helpers

    private String localIp() {
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        return a.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) { }
        return "127.0.0.1";
    }

    private void seedSampleFiles() {
        File dir = state.approvedDir();
        writeIfMissing(new File(dir, "welcome.txt"),
                "Welcome to Universal Bridge.\n\n"
                        + "This is the approved folder. AI tools connected through the bridge "
                        + "can list and read files ONLY inside this folder.\n");
        writeIfMissing(new File(dir, "notes.txt"),
                "Sample notes file.\n"
                        + "Try: POST /tools/call {\"name\":\"files.read\",\"arguments\":{\"name\":\"notes.txt\"}}\n");
        writeIfMissing(new File(dir, "about.json"),
                "{\n  \"app\": \"Universal AI-to-Device Bridge\",\n"
                        + "  \"version\": \"0.7.0-prototype\",\n"
                        + "  \"developer\": \"Muhammad Sufiyan\"\n}\n");
    }

    private void writeIfMissing(File f, String content) {
        if (f.exists()) return;
        try {
            FileWriter fw = new FileWriter(f);
            fw.write(content);
            fw.close();
        } catch (Exception ignored) { }
    }
}

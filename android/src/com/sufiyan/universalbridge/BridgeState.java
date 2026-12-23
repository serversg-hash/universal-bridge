package com.sufiyan.universalbridge;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;

/** Shared bridge state: pairing code, permissions, activity log. */
public class BridgeState {

    public interface Listener {
        void onLogChanged();
        void onServerStateChanged();
    }

    private static BridgeState instance;

    public static synchronized BridgeState get(Context ctx) {
        if (instance == null) instance = new BridgeState(ctx.getApplicationContext());
        return instance;
    }

    private final Context appContext;
    private final SharedPreferences prefs;
    private final List<String> logEntries = new ArrayList<>();
    private Listener listener;

    public volatile boolean serverRunning = false;
    public volatile String pairingCode;

    private BridgeState(Context ctx) {
        appContext = ctx;
        prefs = ctx.getSharedPreferences("bridge", Context.MODE_PRIVATE);
        pairingCode = prefs.getString("pairing_code", null);
        if (pairingCode == null) regenerateCode();
    }

    public void setListener(Listener l) { listener = l; }

    public String regenerateCode() {
        pairingCode = String.format(Locale.US, "%06d", new Random().nextInt(1000000));
        prefs.edit().putString("pairing_code", pairingCode).apply();
        return pairingCode;
    }

    public void clearPairing() {
        pairingCode = null;
        prefs.edit().remove("pairing_code").apply();
    }

    // Permissions (persisted, default ON)
    public boolean permFiles()      { return prefs.getBoolean("perm_files", true); }
    public boolean permApps()       { return prefs.getBoolean("perm_apps", true); }
    public boolean permDeviceInfo() { return prefs.getBoolean("perm_device", true); }
    // Screen Control defaults OFF — the AI may only tap/swipe when the user
    // explicitly turns this on (and has enabled the accessibility service).
    public boolean permScreen()     { return prefs.getBoolean("perm_screen", false); }
    // Screen Sharing (live MediaProjection stream) defaults OFF. Consent is
    // per-session (Android-enforced); this pref records the user's intent
    // and gates /stream + screen.frame server-side.
    public boolean permSharing()    { return prefs.getBoolean("perm_sharing", false); }

    public void setPermFiles(boolean v)      { prefs.edit().putBoolean("perm_files", v).apply(); }
    public void setPermApps(boolean v)       { prefs.edit().putBoolean("perm_apps", v).apply(); }
    public void setPermDeviceInfo(boolean v) { prefs.edit().putBoolean("perm_device", v).apply(); }
    public void setPermScreen(boolean v)     { prefs.edit().putBoolean("perm_screen", v).apply(); }
    public void setPermSharing(boolean v)    { prefs.edit().putBoolean("perm_sharing", v).apply(); }

    /** The only folder AI tools may touch. */
    public File approvedDir() {
        File dir = appContext.getExternalFilesDir(null);
        if (dir == null) dir = appContext.getFilesDir();
        if (!dir.exists()) dir.mkdirs();
        return dir;
    }

    public synchronized void log(String tool, boolean allowed, String summary) {
        String time = new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date());
        String line = time + "  " + (allowed ? "ALLOW" : "DENY ") + "  " + tool + "  —  " + summary;
        logEntries.add(0, line);
        if (logEntries.size() > 200) logEntries.remove(logEntries.size() - 1);
        // Append to log file in approved folder
        try {
            FileWriter fw = new FileWriter(new File(approvedDir(), "activity-log.txt"), true);
            fw.write(line + "\n");
            fw.close();
        } catch (Exception ignored) { }
        if (listener != null) listener.onLogChanged();
    }

    public synchronized List<String> logSnapshot() {
        return new ArrayList<>(logEntries);
    }

    public void notifyServerState() {
        if (listener != null) listener.onServerStateChanged();
    }
}

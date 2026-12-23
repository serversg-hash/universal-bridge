package com.sufiyan.universalbridge;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * Foreground service that owns the BridgeServer so the bridge keeps running
 * when the app is backgrounded or swiped away. Shows a persistent
 * notification with a Stop action while active.
 */
public class BridgeService extends Service {

    public static final String ACTION_START = "com.sufiyan.universalbridge.START";
    public static final String ACTION_STOP = "com.sufiyan.universalbridge.STOP";
    public static final String ACTION_START_SHARING = "com.sufiyan.universalbridge.START_SHARING";
    public static final String ACTION_STOP_SHARING = "com.sufiyan.universalbridge.STOP_SHARING";
    public static final String EXTRA_RESULT_CODE = "result_code";
    public static final String EXTRA_RESULT_DATA = "result_data";

    private static final String CHANNEL_ID = "bridge_active";
    private static final int NOTIFICATION_ID = 1001;

    /** True while the service (and its server) is running. Same-process flag. */
    public static volatile boolean isRunning = false;

    private BridgeServer server;
    private BridgeState state;

    public static void start(Context ctx) {
        Intent i = new Intent(ctx, BridgeService.class).setAction(ACTION_START);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, BridgeService.class));
    }

    /**
     * Hand a fresh MediaProjection consent grant to the service. The service
     * promotes itself to mediaProjection foreground type first (Android 14+
     * requirement), then creates the projection + virtual display.
     */
    public static void startSharing(Context ctx, int resultCode, Intent data) {
        Intent i = new Intent(ctx, BridgeService.class)
                .setAction(ACTION_START_SHARING)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    public static void stopSharing(Context ctx) {
        Intent i = new Intent(ctx, BridgeService.class).setAction(ACTION_STOP_SHARING);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            ctx.startForegroundService(i);
        } else {
            ctx.startService(i);
        }
    }

    private int foregroundTypes(boolean sharing) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0;
        int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC;
        if (sharing) types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        return types;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        state = BridgeState.get(this);
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent != null ? intent.getAction() : null;

        if (ACTION_STOP.equals(action)) {
            state.log("server", true, "Stop requested from notification");
            shutdown();
            return START_NOT_STICKY;
        }

        if (ACTION_STOP_SHARING.equals(action)) {
            stopSharingInternal("stopped by user");
            // startForegroundService() obliges a prompt startForeground()
            // even when we are about to stop.
            startForeground(NOTIFICATION_ID, buildNotification(),
                    foregroundTypes(false));
            if (isRunning) {
                refreshNotification();
            } else {
                stopForeground(true);
                stopSelf();
            }
            state.notifyServerState();
            return START_STICKY;
        }

        boolean startSharing = ACTION_START_SHARING.equals(action);
        // Must call startForeground promptly after startForegroundService().
        // For sharing, include the mediaProjection type BEFORE creating the
        // projection/virtual display (Android 14+ requirement).
        startForeground(NOTIFICATION_ID, buildNotification(),
                foregroundTypes(startSharing || ScreenStreamer.get().isLive()));

        if (server == null || !server.isRunning()) {
            if (state.pairingCode == null) state.regenerateCode();
            server = new BridgeServer(this);
            try {
                server.start();
                isRunning = true;
            } catch (Exception e) {
                state.log("server", false, "start failed: " + e.getMessage());
                isRunning = false;
                stopForeground(true);
                stopSelf();
                state.notifyServerState();
                return START_NOT_STICKY;
            }
        }
        if (startSharing) {
            int resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0);
            Intent data = intent.getParcelableExtra(EXTRA_RESULT_DATA);
            try {
                ScreenStreamer.get().start(this, resultCode, data);
                state.setPermSharing(true);
                state.log("screen.sharing", true,
                        "live screen sharing started (MediaProjection, max 720px)");
            } catch (Exception e) {
                state.setPermSharing(false);
                state.log("screen.sharing", false,
                        "sharing start failed: " + e.getMessage());
                startForeground(NOTIFICATION_ID, buildNotification(),
                        foregroundTypes(false));
            }
        }
        // Refresh notification now that pairing code is known.
        refreshNotification();
        state.notifyServerState();
        return START_STICKY;
    }

    private void refreshNotification() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.notify(NOTIFICATION_ID, buildNotification());
    }

    private void stopSharingInternal(String why) {
        if (ScreenStreamer.get().isLive()) {
            ScreenStreamer.get().stop();
            state.log("screen.sharing", true, "live screen sharing " + why);
        }
        state.setPermSharing(false);
    }

    @Override
    public void onDestroy() {
        stopSharingInternal("stopped (service destroyed)");
        if (server != null) server.stop();
        isRunning = false;
        state.notifyServerState();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void shutdown() {
        stopSharingInternal("stopped (bridge shutdown)");
        if (server != null) server.stop();
        isRunning = false;
        stopForeground(true);
        stopSelf();
        state.notifyServerState();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID, "Bridge active", NotificationManager.IMPORTANCE_LOW);
            channel.setDescription("Shown while the Universal Bridge server is running");
            channel.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(channel);
        }
    }

    private Notification buildNotification() {
        Intent openApp = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent contentIntent = PendingIntent.getActivity(
                this, 0, openApp,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stopIntent = new Intent(this, BridgeService.class).setAction(ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(
                this, 1, stopIntent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        String pairing = state.pairingCode != null
                ? "pairing code set"
                : "no pairing code — open app to generate";

        Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? new Notification.Builder(this, CHANNEL_ID)
                : new Notification.Builder(this);
        boolean sharing = ScreenStreamer.get().isLive();
        return builder
                .setContentTitle(sharing
                        ? "Universal Bridge — screen LIVE"
                        : "Universal Bridge active")
                .setContentText("Listening on port " + BridgeServer.PORT + " • " + pairing
                        + (sharing ? " • screen sharing on" : ""))
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentIntent(contentIntent)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .addAction(android.R.drawable.ic_media_pause, "Stop", stopPending)
                .build();
    }
}

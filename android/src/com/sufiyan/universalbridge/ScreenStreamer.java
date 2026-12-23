package com.sufiyan.universalbridge;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.DisplayMetrics;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

/**
 * Live screen capture via MediaProjection (v0.5; tunable in v0.7).
 *
 * The user grants consent through the system dialog every session
 * (Android-enforced, cannot be bypassed or persisted). Frames are captured
 * into an ImageReader (default max 720px wide), JPEG-compressed (default
 * quality 60, throttled to a target 10 fps), and the latest frame is kept
 * in memory for screen.frame and the MJPEG /stream endpoint. The
 * screen.frame tool may retune quality / maxWidth / fps for the live
 * session (configure()); a maxWidth change resizes the virtual display.
 * No frames are written to disk.
 */
public class ScreenStreamer {

    public static final int DEFAULT_MAX_WIDTH = 720;
    public static final int DEFAULT_JPEG_QUALITY = 60;
    public static final int DEFAULT_TARGET_FPS = 10;

    /** Immutable view of the newest frame (jpeg + when it was captured). */
    public static class FrameSnapshot {
        public final byte[] jpeg;
        public final long timestampMs;
        public final int width;
        public final int height;
        FrameSnapshot(byte[] jpeg, long timestampMs, int width, int height) {
            this.jpeg = jpeg;
            this.timestampMs = timestampMs;
            this.width = width;
            this.height = height;
        }
    }

    private static ScreenStreamer instance;

    public static synchronized ScreenStreamer get() {
        if (instance == null) instance = new ScreenStreamer();
        return instance;
    }

    private MediaProjection projection;
    private VirtualDisplay virtualDisplay;
    private ImageReader imageReader;
    private HandlerThread thread;
    private Handler handler;

    private volatile boolean live = false;
    private volatile byte[] latestJpeg;
    private volatile int frameWidth;
    private volatile int frameHeight;
    private volatile long frameTimestampMs;
    private volatile long frameCount;
    private long lastProcessedMs;
    private long fpsWindowStartMs;
    private int fpsWindowCount;
    private volatile int currentFps;

    // Live-tunable capture config (v0.7). Survives stop/start so a
    // screen.frame {quality,maxWidth} choice sticks for later sessions.
    private volatile int configMaxWidth = DEFAULT_MAX_WIDTH;
    private volatile int configQuality = DEFAULT_JPEG_QUALITY;
    private volatile int configTargetFps = DEFAULT_TARGET_FPS;
    private int srcWidth;
    private int srcHeight;
    private int srcDensityDpi;

    private final Object frameLock = new Object();

    private ScreenStreamer() { }

    public boolean isLive() { return live; }
    public byte[] latestJpeg() { return latestJpeg; }
    public int frameWidth() { return frameWidth; }
    public int frameHeight() { return frameHeight; }
    public long frameTimestampMs() { return frameTimestampMs; }
    public long frameCount() { return frameCount; }
    public int fps() { return live ? currentFps : 0; }
    public int configMaxWidth() { return configMaxWidth; }
    public int configQuality() { return configQuality; }
    public int configTargetFps() { return configTargetFps; }

    /** Newest frame as one consistent snapshot, or null if none yet. */
    public FrameSnapshot latestFrame() {
        synchronized (frameLock) {
            if (latestJpeg == null) return null;
            return new FrameSnapshot(latestJpeg, frameTimestampMs,
                    frameWidth, frameHeight);
        }
    }

    /**
     * Retune capture. Any argument <= 0 means "leave unchanged".
     * quality clamps 20-95, maxWidth 320-1440, fps 1-15. Quality/fps apply
     * to the very next frame; a maxWidth change while live resizes the
     * virtual display + ImageReader on the capture thread (blocking up to
     * ~2s) so following frames really are the new size.
     */
    public void configure(int quality, int maxWidth, int targetFps) {
        if (quality > 0) configQuality = Math.max(20, Math.min(quality, 95));
        if (targetFps > 0) configTargetFps = Math.max(1, Math.min(targetFps, 15));
        if (maxWidth <= 0) return;
        int wanted = Math.max(320, Math.min(maxWidth, 1440));
        if (wanted == configMaxWidth) return;
        configMaxWidth = wanted;
        if (!live || handler == null || virtualDisplay == null) return;
        final java.util.concurrent.CountDownLatch done =
                new java.util.concurrent.CountDownLatch(1);
        handler.post(() -> {
            try { resizeCaptureLocked(); }
            catch (Exception ignored) { /* next start() picks the config up */ }
            finally { done.countDown(); }
        });
        try { done.await(2, java.util.concurrent.TimeUnit.SECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** Runs on the capture handler thread. */
    private void resizeCaptureLocked() {
        if (!live || virtualDisplay == null || srcWidth <= 0) return;
        int[] cap = captureSize(srcWidth, srcHeight, configMaxWidth);
        if (cap[0] == frameWidth && cap[1] == frameHeight) return;
        ImageReader newReader = ImageReader.newInstance(
                cap[0], cap[1], PixelFormat.RGBA_8888, 2);
        newReader.setOnImageAvailableListener(reader -> onFrame(reader), handler);
        int density = Math.max(1, Math.round(
                srcDensityDpi * (cap[0] / (float) srcWidth)));
        virtualDisplay.resize(cap[0], cap[1], density);
        virtualDisplay.setSurface(newReader.getSurface());
        ImageReader old = imageReader;
        imageReader = newReader;
        if (old != null) old.close();
        frameWidth = cap[0];
        frameHeight = cap[1];
        lastProcessedMs = 0; // let the first resized frame through at once
    }

    private static int[] captureSize(int srcW, int srcH, int maxWidth) {
        float scale = srcW > maxWidth ? (float) maxWidth / srcW : 1f;
        return new int[]{Math.max(2, Math.round(srcW * scale)),
                Math.max(2, Math.round(srcH * scale))};
    }

    public long ageMs() {
        return frameTimestampMs == 0 ? -1
                : System.currentTimeMillis() - frameTimestampMs;
    }

    /**
     * Start capture. Caller (BridgeService) must already be a foreground
     * service of type mediaProjection (Android 14+ requirement) and pass the
     * fresh consent result — each consent grants exactly one MediaProjection.
     */
    public synchronized void start(Context ctx, int resultCode, Intent data) {
        stopInternal();
        MediaProjectionManager mpm = (MediaProjectionManager)
                ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        projection = mpm.getMediaProjection(resultCode, data);
        if (projection == null) {
            throw new IllegalStateException("MediaProjection grant was rejected");
        }
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() {
                // User stopped sharing from the system UI / cast chip.
                BridgeState state = BridgeState.get(ctx);
                state.setPermSharing(false);
                state.log("screen.sharing", true,
                        "sharing stopped by system/user (projection onStop)");
                stop();
                state.notifyServerState();
            }
        }, null);

        DisplayMetrics dm = new DisplayMetrics();
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        wm.getDefaultDisplay().getRealMetrics(dm);
        srcWidth = dm.widthPixels;
        srcHeight = dm.heightPixels;
        srcDensityDpi = dm.densityDpi;
        int[] cap = captureSize(srcWidth, srcHeight, configMaxWidth);
        int capW = cap[0];
        int capH = cap[1];
        int density = Math.max(1, Math.round(
                srcDensityDpi * (capW / (float) srcWidth)));

        thread = new HandlerThread("bridge-capture");
        thread.start();
        handler = new Handler(thread.getLooper());

        imageReader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2);
        imageReader.setOnImageAvailableListener(reader -> onFrame(reader), handler);

        virtualDisplay = projection.createVirtualDisplay(
                "UniversalBridgeCapture", capW, capH, density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader.getSurface(), null, handler);

        frameWidth = capW;
        frameHeight = capH;
        latestJpeg = null;
        frameTimestampMs = 0;
        frameCount = 0;
        currentFps = 0;
        fpsWindowStartMs = System.currentTimeMillis();
        fpsWindowCount = 0;
        live = true;
    }

    public synchronized void stop() {
        stopInternal();
    }

    private void stopInternal() {
        boolean wasLive = live;
        live = false;
        if (virtualDisplay != null) { virtualDisplay.release(); virtualDisplay = null; }
        if (imageReader != null) { imageReader.close(); imageReader = null; }
        if (projection != null) {
            try { projection.stop(); } catch (Exception ignored) { }
            projection = null;
        }
        if (thread != null) { thread.quitSafely(); thread = null; handler = null; }
        latestJpeg = null;
        frameTimestampMs = 0;
        currentFps = 0;
        synchronized (frameLock) { frameLock.notifyAll(); }
        if (wasLive) {
            // Logged by caller for user-initiated stops; system stops log in
            // the projection callback. Keep this class log-free otherwise.
        }
    }

    private void onFrame(ImageReader reader) {
        Image image = null;
        try {
            image = reader.acquireLatestImage();
            if (image == null) return;
            long now = System.currentTimeMillis();
            long minIntervalMs = Math.max(16, 1000 / Math.max(1, configTargetFps));
            if (now - lastProcessedMs < minIntervalMs) return; // throttle
            lastProcessedMs = now;

            Image.Plane plane = image.getPlanes()[0];
            ByteBuffer buffer = plane.getBuffer();
            int pixelStride = plane.getPixelStride();
            int rowStride = plane.getRowStride();
            int rowPadding = rowStride - pixelStride * image.getWidth();
            int paddedWidth = image.getWidth() + rowPadding / pixelStride;

            Bitmap padded = Bitmap.createBitmap(paddedWidth, image.getHeight(),
                    Bitmap.Config.ARGB_8888);
            padded.copyPixelsFromBuffer(buffer);
            Bitmap frame = (paddedWidth == image.getWidth())
                    ? padded
                    : Bitmap.createBitmap(padded, 0, 0,
                            image.getWidth(), image.getHeight());
            if (frame != padded) padded.recycle();

            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            frame.compress(Bitmap.CompressFormat.JPEG, configQuality, baos);
            frameWidth = frame.getWidth();
            frameHeight = frame.getHeight();
            frame.recycle();

            synchronized (frameLock) {
                latestJpeg = baos.toByteArray();
                frameTimestampMs = now;
                frameCount++;
                frameLock.notifyAll();
            }

            fpsWindowCount++;
            if (now - fpsWindowStartMs >= 1000) {
                currentFps = fpsWindowCount;
                fpsWindowCount = 0;
                fpsWindowStartMs = now;
            }
        } catch (Exception ignored) {
            // Transient capture errors (rotation, surface teardown) are
            // expected; the next frame recovers.
        } finally {
            if (image != null) image.close();
        }
    }

    /**
     * Wait until a frame newer than {@code afterTimestampMs} exists.
     * Returns its timestamp, or -1 on timeout / sharing stopped.
     */
    public long awaitFrame(long afterTimestampMs, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        synchronized (frameLock) {
            while (live && frameTimestampMs <= afterTimestampMs) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) return -1;
                try { frameLock.wait(remaining); }
                catch (InterruptedException e) { return -1; }
            }
            return live ? frameTimestampMs : -1;
        }
    }
}

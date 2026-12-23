package com.sufiyan.universalbridge;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Accessibility service that lets the AI tap / swipe / long-press via
 * dispatchGesture, with a RAINBOW BORDER BEZEL as the visible indicator
 * (v0.6, user request 2026-12-20): no persistent cursor arrow — instead a
 * rainbow frame around the screen edges while Screen Control is ON, plus a
 * brief ripple ring exactly where each tap lands (fading dots along a
 * swipe). The user always knows the AI is in control and sees every tap,
 * without a cursor floating over their content.
 *
 * The user must enable this service manually in Android Settings
 * (Settings > Accessibility > Universal Bridge) — an app cannot enable it
 * programmatically. Even then, gestures only run while the in-app
 * "Screen Control" permission toggle is ON (enforced server-side in
 * BridgeServer, default OFF). The overlay uses TYPE_ACCESSIBILITY_OVERLAY,
 * so no SYSTEM_ALERT_WINDOW permission is needed.
 */
public class BridgeAccessibilityService extends AccessibilityService {

    private static volatile BridgeAccessibilityService instance;

    public static BridgeAccessibilityService get() { return instance; }
    public static boolean isEnabled() { return instance != null; }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private WindowManager windowManager;
    private BorderView borderView;
    private WindowManager.LayoutParams borderParams;
    private boolean borderShown = false;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        BridgeState state = BridgeState.get(this);
        state.log("screen", true, "Accessibility service enabled by user");
        syncBorderVisibility();
        state.notifyServerState();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // We do not read window content; gestures only.
    }

    @Override
    public void onInterrupt() { }

    @Override
    public boolean onUnbind(android.content.Intent intent) {
        teardown();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        teardown();
        super.onDestroy();
    }

    private void teardown() {
        mainHandler.post(this::hideBorderInternal);
        if (instance == this) instance = null;
        try {
            BridgeState state = BridgeState.get(this);
            state.log("screen", true, "Accessibility service disabled");
            state.notifyServerState();
        } catch (Exception ignored) { }
    }

    // ------------------------------------------------------------- Screen info

    /** Real display size in pixels {width, height}. */
    public int[] screenSizePx() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowManager != null) {
            Rect b = windowManager.getCurrentWindowMetrics().getBounds();
            return new int[]{b.width(), b.height()};
        }
        Point p = new Point();
        if (windowManager != null) windowManager.getDefaultDisplay().getRealSize(p);
        return new int[]{p.x, p.y};
    }

    public float density() {
        return getResources().getDisplayMetrics().density;
    }

    private float clamp01(double v) {
        if (v < 0) return 0f;
        if (v > 1) return 1f;
        return (float) v;
    }

    private float[] toPx(double nx, double ny) {
        int[] s = screenSizePx();
        return new float[]{clamp01(nx) * (s[0] - 1), clamp01(ny) * (s[1] - 1)};
    }

    // ------------------------------------------------------ Rainbow border bezel

    /** Show/hide the rainbow border to match the Screen Control toggle. Any thread. */
    public void syncBorderVisibility() {
        mainHandler.post(() -> {
            boolean want = BridgeState.get(this).permScreen();
            if (want) showBorderInternal();
            else hideBorderInternal();
        });
    }

    /** Hide immediately (toggle off / emergency disconnect). Any thread. */
    public void hideBorder() {
        mainHandler.post(this::hideBorderInternal);
    }

    private void showBorderInternal() {
        if (borderShown || windowManager == null) return;
        if (borderView == null) {
            borderView = new BorderView(this);
            borderParams = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            borderParams.gravity = Gravity.TOP | Gravity.START;
        }
        try {
            windowManager.addView(borderView, borderParams);
            borderShown = true;
            borderView.startTicker();
        } catch (Exception e) {
            BridgeState.get(this).log("screen", false,
                    "border overlay failed: " + e.getMessage());
        }
    }

    private void hideBorderInternal() {
        if (!borderShown || windowManager == null || borderView == null) return;
        borderView.stopTicker();
        try { windowManager.removeView(borderView); } catch (Exception ignored) { }
        borderShown = false;
    }

    /** Brief expanding ripple at a pixel point (tap feedback). Any thread. */
    private void showRipple(float x, float y, long durationMs, float maxRadiusDp) {
        mainHandler.post(() -> {
            if (!borderShown) showBorderInternal();
            if (borderView != null) borderView.addRipple(x, y, durationMs, maxRadiusDp);
        });
    }

    /** Fading dots along a swipe path, spawned as the gesture travels. Any thread. */
    private void showSwipeTrail(float[] a, float[] b, long durationMs) {
        mainHandler.post(() -> {
            if (!borderShown) showBorderInternal();
            if (borderView == null) return;
            int dots = 14;
            for (int i = 0; i <= dots; i++) {
                final float f = i / (float) dots;
                final float x = a[0] + (b[0] - a[0]) * f;
                final float y = a[1] + (b[1] - a[1]) * f;
                mainHandler.postDelayed(() -> {
                    if (borderView != null && borderShown) borderView.addDot(x, y);
                }, Math.round(durationMs * f));
            }
        });
    }

    private static void awaitQuietly(CountDownLatch latch, long timeoutMs) {
        try { latch.await(timeoutMs, TimeUnit.MILLISECONDS); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    // ---------------------------------------------------------------- Gestures
    // All take normalized 0.0–1.0 coordinates. Called from server threads.
    // No cursor glide any more: the gesture fires immediately and only the
    // tap ripple / swipe trail is shown (v0.6 user request).

    /** No persistent marker — just a brief small pulse at the point. */
    public void cursorMove(double nx, double ny) {
        float[] p = toPx(nx, ny);
        showRipple(p[0], p[1], 320, 30f);
    }

    public boolean tap(double nx, double ny) {
        float[] p = toPx(nx, ny);
        showRipple(p[0], p[1], 450, 58f);
        Path path = new Path();
        path.moveTo(p[0], p[1]);
        return dispatch(path, 0, 60);
    }

    public boolean longPress(double nx, double ny, long durationMs) {
        float[] p = toPx(nx, ny);
        long dur = Math.max(300, Math.min(durationMs, 5000));
        showRipple(p[0], p[1], Math.max(600, dur), 58f);
        Path path = new Path();
        path.moveTo(p[0], p[1]);
        return dispatch(path, 0, dur);
    }

    public boolean swipe(double nx1, double ny1, double nx2, double ny2, long durationMs) {
        float[] a = toPx(nx1, ny1);
        float[] b = toPx(nx2, ny2);
        long dur = Math.max(80, Math.min(durationMs, 5000));
        showSwipeTrail(a, b, dur);
        Path path = new Path();
        path.moveTo(a[0], a[1]);
        path.lineTo(b[0], b[1]);
        return dispatch(path, 0, dur);
    }

    public boolean globalBack() { return performGlobalAction(GLOBAL_ACTION_BACK); }
    public boolean globalHome() { return performGlobalAction(GLOBAL_ACTION_HOME); }

    // ------------------------------------------------------------ Text input
    // v0.7 fast/accurate typing. Requires canRetrieveWindowContent=true in
    // the service config (to find the focused editable) — note this means
    // after updating from v0.6 Android may ask the user to re-enable the
    // accessibility service once, because the config changed. We only ever
    // touch the FOCUSED editable node; we never read other screen content,
    // and typed text is never written to the activity log (chars only).

    /** Outcome of a type/paste/key operation. */
    public static class TextResult {
        public final boolean ok;
        public final String method; // set_text | paste | ime_enter | global | edit
        public final String error;  // null when ok
        TextResult(boolean ok, String method, String error) {
            this.ok = ok; this.method = method; this.error = error;
        }
        static TextResult ok(String method) { return new TextResult(true, method, null); }
        static TextResult fail(String error) { return new TextResult(false, null, error); }
    }

    private interface MainTask<T> { T run() throws Exception; }

    /** Run on the main thread (clipboard + node actions are safest there). */
    private <T> T onMain(MainTask<T> task, T fallback) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            try { return task.run(); } catch (Exception e) { return fallback; }
        }
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<T> ref = new AtomicReference<>(fallback);
        mainHandler.post(() -> {
            try { ref.set(task.run()); }
            catch (Exception ignored) { }
            finally { done.countDown(); }
        });
        awaitQuietly(done, 4000);
        return ref.get();
    }

    /**
     * The focused editable node, or null. Tries the input-focus node first,
     * then a bounded tree walk for a focused editable (some apps focus a
     * wrapper). Caller must recycle the returned node.
     */
    private AccessibilityNodeInfo findFocusedEditable() {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) return null;
        AccessibilityNodeInfo focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focused != null && focused.isEditable()) {
            if (focused != root) root.recycle();
            return focused;
        }
        if (focused != null) focused.recycle();
        AccessibilityNodeInfo found = searchFocusedEditable(root, 0);
        if (found != root) root.recycle();
        return found;
    }

    private AccessibilityNodeInfo searchFocusedEditable(AccessibilityNodeInfo node, int depth) {
        if (node == null || depth > 40) return null;
        if (node.isFocused() && node.isEditable()) return AccessibilityNodeInfo.obtain(node);
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) continue;
            AccessibilityNodeInfo hit = searchFocusedEditable(child, depth + 1);
            child.recycle();
            if (hit != null) return hit;
        }
        return null;
    }

    private static String nodeText(AccessibilityNodeInfo node) {
        CharSequence t = node.getText();
        if (t == null) return "";
        // Hint text is reported as text on some Android versions when the
        // field is empty and unfocused-looking; isShowingHintText (API 26+)
        // tells them apart so append never glues onto a hint.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && node.isShowingHintText()) {
            return "";
        }
        return t.toString();
    }

    private boolean setNodeText(AccessibilityNodeInfo node, String value) {
        Bundle args = new Bundle();
        args.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value);
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args);
    }

    private void moveCursorToEnd(AccessibilityNodeInfo node, int length) {
        Bundle args = new Bundle();
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, length);
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, length);
        node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args);
    }

    /**
     * screen.type: set text into the focused editable in one shot via
     * ACTION_SET_TEXT (character-exact, no per-key events to drop).
     * append=false replaces the field (spec default); append=true keeps the
     * existing text. Falls back to clipboard + ACTION_PASTE when the app
     * rejects SET_TEXT (some custom editors do).
     */
    public TextResult typeText(final String text, final boolean append) {
        return onMain(() -> {
            AccessibilityNodeInfo node = findFocusedEditable();
            if (node == null) return TextResult.fail(noFocusError());
            try {
                String value = append ? nodeText(node) + text : text;
                if (setNodeText(node, value)) {
                    moveCursorToEnd(node, value.length());
                    return TextResult.ok("set_text");
                }
                // Custom editor rejected SET_TEXT — clipboard paste fallback.
                if (!append) selectAll(node);
                return pasteInto(node, text) ? TextResult.ok("paste")
                        : TextResult.fail("focused field rejected both ACTION_SET_TEXT "
                                + "and ACTION_PASTE; tap the field and retry");
            } finally {
                node.recycle();
            }
        }, TextResult.fail("type timed out on the phone"));
    }

    /**
     * screen.paste_text: clipboard set + ACTION_PASTE into the focused
     * editable (inserts at the cursor; append=false selects all first so
     * the paste replaces). The previous clipboard is restored afterwards
     * when it could be read.
     */
    public TextResult pasteText(final String text, final boolean append) {
        return onMain(() -> {
            AccessibilityNodeInfo node = findFocusedEditable();
            if (node == null) return TextResult.fail(noFocusError());
            try {
                if (!append) selectAll(node);
                return pasteInto(node, text) ? TextResult.ok("paste")
                        : TextResult.fail("focused field rejected ACTION_PASTE; "
                                + "tap the field and retry, or use screen.type");
            } finally {
                node.recycle();
            }
        }, TextResult.fail("paste timed out on the phone"));
    }

    /** No ACTION_SELECT_ALL exists; select-all = set selection 0..length. */
    private boolean selectAll(AccessibilityNodeInfo node) {
        Bundle args = new Bundle();
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0);
        args.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT,
                nodeText(node).length());
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, args);
    }

    /** Clipboard-set + paste; restores the old clipboard when readable. */
    private boolean pasteInto(AccessibilityNodeInfo node, String text) {
        ClipboardManager cm = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) return false;
        ClipData previous = null;
        try { previous = cm.getPrimaryClip(); } catch (Exception ignored) { }
        cm.setPrimaryClip(ClipData.newPlainText("universal-bridge", text));
        boolean ok = node.performAction(AccessibilityNodeInfo.ACTION_PASTE);
        if (previous != null) {
            final ClipData restore = previous;
            // Restore after the paste has landed so the user's clipboard
            // is not clobbered by bridge typing.
            mainHandler.postDelayed(() -> {
                try { cm.setPrimaryClip(restore); } catch (Exception ignored) { }
            }, 400);
        }
        return ok;
    }

    private static String noFocusError() {
        return "no focused text field: tap the input box first (screen.tap), "
                + "check the keyboard/caret is showing in a live frame, then retry";
    }

    /**
     * screen.key / batch key step. Android gives accessibility services no
     * raw key injection, so this maps the useful keys onto global actions
     * and focused-node actions: back, home, recents, notifications,
     * quick_settings, enter (IME action / newline), delete/backspace,
     * clear, select_all, copy, cut, paste. Anything else is a clear error.
     */
    public TextResult pressKey(final String rawKey) {
        final String key = rawKey == null ? "" : rawKey.trim().toLowerCase();
        switch (key) {
            case "back": return global(GLOBAL_ACTION_BACK, key);
            case "home": return global(GLOBAL_ACTION_HOME, key);
            case "recents": return global(GLOBAL_ACTION_RECENTS, key);
            case "notifications": return global(GLOBAL_ACTION_NOTIFICATIONS, key);
            case "quick_settings": return global(GLOBAL_ACTION_QUICK_SETTINGS, key);
            case "enter": case "return": case "send": case "search":
            case "delete": case "backspace": case "clear":
            case "select_all": case "copy": case "cut": case "paste":
                return onMain(() -> nodeKey(key),
                        TextResult.fail("key timed out on the phone"));
            default:
                return TextResult.fail("unsupported key '" + rawKey + "'. Supported: "
                        + "back, home, recents, notifications, quick_settings, enter, "
                        + "delete, clear, select_all, copy, cut, paste");
        }
    }

    private TextResult global(int action, String key) {
        return performGlobalAction(action) ? TextResult.ok("global")
                : TextResult.fail(key + " action rejected by Android");
    }

    private TextResult nodeKey(String key) {
        AccessibilityNodeInfo node = findFocusedEditable();
        if (node == null) return TextResult.fail(noFocusError());
        try {
            switch (key) {
                case "enter": case "return": case "send": case "search":
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                            && node.performAction(AccessibilityNodeInfo
                                    .AccessibilityAction.ACTION_IME_ENTER.getId())) {
                        return TextResult.ok("ime_enter");
                    }
                    // Multiline fields: insert a newline at the cursor.
                    String cur = nodeText(node);
                    int sel = Math.max(0, Math.min(
                            node.getTextSelectionStart() < 0
                                    ? cur.length() : node.getTextSelectionStart(),
                            cur.length()));
                    String next = cur.substring(0, sel) + "\n" + cur.substring(sel);
                    if (setNodeText(node, next)) {
                        moveCursorToEnd(node, sel + 1);
                        return TextResult.ok("set_text");
                    }
                    return TextResult.fail("enter rejected by the focused field");
                case "delete": case "backspace": {
                    String cur2 = nodeText(node);
                    if (cur2.isEmpty()) return TextResult.ok("edit");
                    int start = node.getTextSelectionStart();
                    int end = node.getTextSelectionEnd();
                    String next2;
                    int caret;
                    if (start >= 0 && end > start) {
                        next2 = cur2.substring(0, start) + cur2.substring(end);
                        caret = start;
                    } else {
                        int at = (start < 0 ? cur2.length() : start);
                        if (at == 0) return TextResult.ok("edit");
                        next2 = cur2.substring(0, at - 1) + cur2.substring(at);
                        caret = at - 1;
                    }
                    if (!setNodeText(node, next2)) {
                        return TextResult.fail("delete rejected by the focused field");
                    }
                    moveCursorToEnd(node, caret);
                    return TextResult.ok("edit");
                }
                case "clear":
                    return setNodeText(node, "") ? TextResult.ok("edit")
                            : TextResult.fail("clear rejected by the focused field");
                case "select_all":
                    return selectAll(node)
                            ? TextResult.ok("edit")
                            : TextResult.fail("select_all rejected by the focused field");
                case "copy":
                    return node.performAction(AccessibilityNodeInfo.ACTION_COPY)
                            ? TextResult.ok("edit")
                            : TextResult.fail("copy rejected (select text first)");
                case "cut":
                    return node.performAction(AccessibilityNodeInfo.ACTION_CUT)
                            ? TextResult.ok("edit")
                            : TextResult.fail("cut rejected (select text first)");
                case "paste":
                    return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
                            ? TextResult.ok("paste")
                            : TextResult.fail("paste rejected by the focused field");
                default:
                    return TextResult.fail("unsupported key '" + key + "'");
            }
        } finally {
            node.recycle();
        }
    }

    private boolean dispatch(Path path, long startMs, long durationMs) {
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, startMs, durationMs))
                .build();
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean ok = new AtomicBoolean(false);
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription g) {
                ok.set(true);
                done.countDown();
            }
            @Override public void onCancelled(GestureDescription g) {
                ok.set(false);
                done.countDown();
            }
        }, mainHandler);
        if (!accepted) return false;
        awaitQuietly(done, durationMs + 3000);
        return ok.get();
    }

    // -------------------------------------------------------------- Screenshot

    /**
     * Capture the screen (API 30+) and return a software Bitmap downscaled to
     * at most maxWidth px wide. The rainbow border + indicators are hidden
     * during capture so the shot stays clean, then restored. (The
     * MediaProjection live stream DOES show the border — that is intended:
     * it is the live "AI in control" indicator.) Called from a server
     * thread; blocks until the async system callback returns (5s timeout).
     * Secure/DRM screens come back blank/black — Android protection.
     */
    public Bitmap takeScreenshotBitmap(int maxWidth) throws Exception {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            throw new Exception("screen.screenshot needs Android 11 (API 30) or newer; "
                    + "this device is API " + Build.VERSION.SDK_INT);
        }
        // Hide border, give the compositor a beat to drop the overlay.
        boolean wasShown = borderShown;
        if (wasShown) {
            CountDownLatch hidden = new CountDownLatch(1);
            mainHandler.post(() -> { hideBorderInternal(); hidden.countDown(); });
            awaitQuietly(hidden, 1000);
            try { Thread.sleep(90); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        try {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Bitmap> result = new AtomicReference<>();
            AtomicReference<String> failure = new AtomicReference<>();
            takeScreenshot(Display.DEFAULT_DISPLAY,
                    Executors.newSingleThreadExecutor(),
                    new TakeScreenshotCallback() {
                        @Override
                        public void onSuccess(ScreenshotResult shot) {
                            try {
                                Bitmap hw = Bitmap.wrapHardwareBuffer(
                                        shot.getHardwareBuffer(), shot.getColorSpace());
                                if (hw != null) {
                                    // Copy off the hardware buffer so we can
                                    // scale/compress it, then release it.
                                    result.set(hw.copy(Bitmap.Config.ARGB_8888, false));
                                    hw.recycle();
                                } else {
                                    failure.set("screenshot returned empty buffer");
                                }
                            } catch (Exception e) {
                                failure.set("screenshot conversion failed: " + e.getMessage());
                            } finally {
                                try { shot.getHardwareBuffer().close(); }
                                catch (Exception ignored) { }
                                done.countDown();
                            }
                        }

                        @Override
                        public void onFailure(int errorCode) {
                            failure.set("screenshot failed (system error " + errorCode
                                    + "); Android rate-limits screenshots to about "
                                    + "one per second — wait and retry");
                            done.countDown();
                        }
                    });
            if (!done.await(5, TimeUnit.SECONDS)) {
                throw new Exception("screenshot timed out after 5s");
            }
            if (failure.get() != null) throw new Exception(failure.get());
            Bitmap bmp = result.get();
            if (bmp == null) throw new Exception("screenshot returned no image");
            int cap = Math.max(160, Math.min(maxWidth, 1440));
            if (bmp.getWidth() > cap) {
                int h = Math.max(1, Math.round(bmp.getHeight() * (cap / (float) bmp.getWidth())));
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, cap, h, true);
                if (scaled != bmp) bmp.recycle();
                bmp = scaled;
            }
            return bmp;
        } finally {
            if (wasShown) syncBorderVisibility();
        }
    }

    // ------------------------------------------------------------- Border view

    /**
     * Full-screen, non-touchable overlay drawing ONLY:
     *  - a rainbow gradient border frame at the screen edges (~8dp, rounded
     *    corners, hue slowly rotating around the perimeter), and
     *  - transient tap ripples / swipe-trail dots that fade out.
     * Nothing persistent in the middle of the screen. Redraws at ~12fps for
     * the hue rotation, ~60fps only while a ripple/dot is alive.
     */
    static class BorderView extends View {
        private static final int[] RAINBOW = {
                Color.parseColor("#FF3B30"), // red
                Color.parseColor("#FF9500"), // orange
                Color.parseColor("#FFCC00"), // yellow
                Color.parseColor("#34C759"), // green
                Color.parseColor("#00C7BE"), // teal
                Color.parseColor("#0A84FF"), // blue
                Color.parseColor("#BF5AF2"), // violet
                Color.parseColor("#FF3B30"), // back to red (seamless loop)
        };

        private final Paint borderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint glowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ripplePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dotPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float density;
        private final List<Ripple> ripples = new ArrayList<>();
        private final List<Dot> dots = new ArrayList<>();
        private float hueDeg = 0f;
        private boolean ticking = false;

        private static class Ripple {
            final float x, y, maxRadiusPx;
            final long startMs, durationMs;
            Ripple(float x, float y, long durationMs, float maxRadiusPx) {
                this.x = x; this.y = y;
                this.durationMs = durationMs;
                this.maxRadiusPx = maxRadiusPx;
                this.startMs = SystemClock.uptimeMillis();
            }
        }

        private static class Dot {
            final float x, y;
            final long startMs;
            Dot(float x, float y) {
                this.x = x; this.y = y;
                this.startMs = SystemClock.uptimeMillis();
            }
        }

        BorderView(Context ctx) {
            super(ctx);
            density = ctx.getResources().getDisplayMetrics().density;
            borderPaint.setStyle(Paint.Style.STROKE);
            glowPaint.setStyle(Paint.Style.STROKE);
            ripplePaint.setStyle(Paint.Style.STROKE);
            dotPaint.setStyle(Paint.Style.FILL);
            dotPaint.setColor(Color.WHITE);
        }

        void addRipple(float x, float y, long durationMs, float maxRadiusDp) {
            ripples.add(new Ripple(x, y, durationMs, maxRadiusDp * density));
            invalidate();
        }

        void addDot(float x, float y) {
            dots.add(new Dot(x, y));
            invalidate();
        }

        void startTicker() {
            if (ticking) return;
            ticking = true;
            post(ticker);
        }

        void stopTicker() {
            ticking = false;
            removeCallbacks(ticker);
            ripples.clear();
            dots.clear();
        }

        private final Runnable ticker = new Runnable() {
            @Override public void run() {
                if (!ticking) return;
                hueDeg = (hueDeg + 2.5f) % 360f; // full rotation ~12s at 12fps
                invalidate();
                boolean animating = !ripples.isEmpty() || !dots.isEmpty();
                postDelayed(this, animating ? 16 : 80);
            }
        };

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            long now = SystemClock.uptimeMillis();

            // --- Rainbow border frame (edges only) ---
            float thick = 8f * density;
            float radius = 28f * density;
            SweepGradient gradient = new SweepGradient(w / 2f, h / 2f, RAINBOW, null);
            Matrix m = new Matrix();
            m.setRotate(hueDeg, w / 2f, h / 2f);
            gradient.setLocalMatrix(m);

            // Soft outer glow, then the main frame.
            glowPaint.setShader(gradient);
            glowPaint.setStrokeWidth(thick * 1.9f);
            glowPaint.setAlpha(70);
            float gi = thick * 0.95f;
            canvas.drawRoundRect(new RectF(gi, gi, w - gi, h - gi),
                    radius, radius, glowPaint);

            borderPaint.setShader(gradient);
            borderPaint.setStrokeWidth(thick);
            borderPaint.setAlpha(255);
            float inset = thick / 2f;
            canvas.drawRoundRect(new RectF(inset, inset, w - inset, h - inset),
                    radius, radius, borderPaint);

            // --- Swipe trail dots (fade + shrink over 600ms) ---
            for (Iterator<Dot> it = dots.iterator(); it.hasNext(); ) {
                Dot d = it.next();
                float f = (now - d.startMs) / 600f;
                if (f >= 1f) { it.remove(); continue; }
                dotPaint.setAlpha((int) (200 * (1f - f)));
                canvas.drawCircle(d.x, d.y, 10f * density * (1f - 0.5f * f), dotPaint);
            }

            // --- Tap ripples (expanding ring, fade out) ---
            for (Iterator<Ripple> it = ripples.iterator(); it.hasNext(); ) {
                Ripple r = it.next();
                float f = (now - r.startMs) / (float) r.durationMs;
                if (f >= 1f) { it.remove(); continue; }
                float eased = 1f - (1f - f) * (1f - f); // decelerate
                float radiusPx = r.maxRadiusPx * (0.25f + 0.75f * eased);
                // White core ring + rainbow-tinted outer ring.
                ripplePaint.setColor(Color.WHITE);
                ripplePaint.setAlpha((int) (230 * (1f - f)));
                ripplePaint.setStrokeWidth(3.5f * density * (1f - f) + 1f);
                canvas.drawCircle(r.x, r.y, radiusPx, ripplePaint);
                float[] hsv = {(hueDeg + 180f) % 360f, 0.85f, 1f};
                ripplePaint.setColor(Color.HSVToColor(hsv));
                ripplePaint.setAlpha((int) (200 * (1f - f)));
                ripplePaint.setStrokeWidth(2.5f * density * (1f - f) + 1f);
                canvas.drawCircle(r.x, r.y, radiusPx * 1.18f, ripplePaint);
                // Centre dot so the exact tap point is unmistakable.
                dotPaint.setAlpha((int) (255 * (1f - f)));
                canvas.drawCircle(r.x, r.y, 4f * density, dotPaint);
            }
        }
    }
}

package com.sufiyan.universalbridge;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.Base64;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.BatteryManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Local HTTP bridge server (port 8765), MCP-style tool discovery + execution.
 * Auth: header X-Bridge-Token must equal the on-screen pairing code.
 * Permissions are enforced here, server-side, per tool group.
 */
public class BridgeServer {

    public static final int PORT = 8765;

    private final Context context;
    private final BridgeState state;
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running = false;
    private long frameCallCount = 0;

    public BridgeServer(Context ctx) {
        context = ctx.getApplicationContext();
        state = BridgeState.get(ctx);
    }

    public boolean isRunning() { return running; }

    public synchronized void start() throws Exception {
        if (running) return;
        serverSocket = new ServerSocket(PORT);
        running = true;
        state.serverRunning = true;
        acceptThread = new Thread(() -> {
            while (running) {
                try {
                    Socket client = serverSocket.accept();
                    new Thread(() -> handle(client)).start();
                } catch (Exception e) {
                    if (running) state.log("server", false, "accept error: " + e.getMessage());
                }
            }
        }, "bridge-accept");
        acceptThread.start();
        state.log("server", true, "Bridge started on port " + PORT);
        state.notifyServerState();
    }

    public synchronized void stop() {
        running = false;
        state.serverRunning = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Exception ignored) { }
        state.log("server", true, "Bridge stopped");
        state.notifyServerState();
    }

    // ------------------------------------------------------------------ HTTP

    private void handle(Socket client) {
        try {
            client.setSoTimeout(10000);
            BufferedReader in = new BufferedReader(
                    new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));

            String requestLine = in.readLine();
            if (requestLine == null) { client.close(); return; }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) { respond(client, 400, err("bad request")); return; }
            String method = parts[0];
            String path = parts[1];

            Map<String, String> headers = new HashMap<>();
            String line;
            int contentLength = 0;
            while ((line = in.readLine()) != null && !line.isEmpty()) {
                int idx = line.indexOf(':');
                if (idx > 0) {
                    String k = line.substring(0, idx).trim().toLowerCase();
                    String v = line.substring(idx + 1).trim();
                    headers.put(k, v);
                    if (k.equals("content-length")) {
                        try { contentLength = Integer.parseInt(v); } catch (Exception ignored) { }
                    }
                }
            }

            StringBuilder body = new StringBuilder();
            if (contentLength > 0) {
                char[] buf = new char[contentLength];
                int read = 0;
                while (read < contentLength) {
                    int n = in.read(buf, read, contentLength - read);
                    if (n == -1) break;
                    read += n;
                }
                body.append(buf, 0, read);
            }

            // Auth: pairing code as token
            String token = headers.get("x-bridge-token");
            if (state.pairingCode == null || token == null || !token.equals(state.pairingCode)) {
                state.log(path, false, "401 unauthorized (bad/missing token)");
                respond(client, 401, err("unauthorized: send header X-Bridge-Token with the pairing code shown in the app"));
                return;
            }

            if ("GET".equals(method) && "/tools".equals(path)) {
                state.log("tools.list", true, "tool discovery");
                respond(client, 200, toolsJson().toString());
            } else if ("GET".equals(method) && "/stream".equals(path)) {
                handleStream(client);
            } else if ("POST".equals(method) && "/tools/call".equals(path)) {
                handleCall(client, body.toString());
            } else if ("GET".equals(method) && "/".equals(path)) {
                JSONObject o = new JSONObject();
                o.put("service", "Universal AI-to-Device Bridge");
                o.put("version", "0.7.0-prototype");
                o.put("endpoints", new JSONArray().put("GET /tools")
                        .put("POST /tools/call").put("GET /stream (MJPEG)"));
                respond(client, 200, o.toString());
            } else {
                respond(client, 404, err("not found: " + method + " " + path));
            }
        } catch (Exception e) {
            try { respond(client, 500, err("server error: " + e.getMessage())); }
            catch (Exception ignored) { }
        } finally {
            try { client.close(); } catch (Exception ignored) { }
        }
    }

    private void respond(Socket client, int status, String json) throws Exception {
        String reason = status == 200 ? "OK" : status == 401 ? "Unauthorized"
                : status == 403 ? "Forbidden" : status == 404 ? "Not Found" : "Error";
        byte[] payload = json.getBytes(StandardCharsets.UTF_8);
        OutputStream out = client.getOutputStream();
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: application/json\r\n"
                + "Content-Length: " + payload.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.write(payload);
        out.flush();
    }

    /**
     * MJPEG live stream (multipart/x-mixed-replace). Runs on this client's
     * own thread, so it never blocks tool calls. Slow clients simply skip
     * frames: each iteration sends only the newest captured frame.
     */
    private void handleStream(Socket client) throws Exception {
        if (!state.permSharing()) {
            state.log("screen.stream", false, "403 screen sharing disabled by user");
            respond(client, 403, err("screen sharing is OFF: turn on Screen Sharing "
                    + "in the Universal Bridge app and approve the system dialog"));
            return;
        }
        ScreenStreamer streamer = ScreenStreamer.get();
        if (!streamer.isLive()) {
            state.log("screen.stream", false, "409 sharing enabled but not live");
            respond(client, 409, err("screen sharing is not live: open Universal "
                    + "Bridge, turn Screen Sharing ON and approve the system dialog"));
            return;
        }
        client.setSoTimeout(0); // long-lived stream
        OutputStream out = client.getOutputStream();
        String head = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.UTF_8));
        out.flush();
        state.log("screen.stream", true, "MJPEG stream client connected");
        long lastSentTs = 0;
        long sent = 0;
        try {
            while (running && streamer.isLive() && state.permSharing()) {
                long ts = streamer.awaitFrame(lastSentTs, 5000);
                if (ts < 0) continue;
                byte[] jpeg = streamer.latestJpeg();
                if (jpeg == null) continue;
                lastSentTs = ts;
                String partHead = "--frame\r\nContent-Type: image/jpeg\r\n"
                        + "Content-Length: " + jpeg.length + "\r\n\r\n";
                out.write(partHead.getBytes(StandardCharsets.UTF_8));
                out.write(jpeg);
                out.write("\r\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                sent++;
            }
        } catch (Exception ignored) {
            // Client disconnected — normal end of a stream.
        } finally {
            state.log("screen.stream", true,
                    "MJPEG stream client disconnected (" + sent + " frames sent)");
        }
    }

    private String err(String msg) {
        try { return new JSONObject().put("error", msg).toString(); }
        catch (Exception e) { return "{\"error\":\"unknown\"}"; }
    }

    // ----------------------------------------------------------------- Tools

    private JSONObject tool(String name, String desc, JSONObject schema) throws Exception {
        JSONObject t = new JSONObject();
        t.put("name", name);
        t.put("description", desc);
        t.put("inputSchema", schema);
        return t;
    }

    private JSONObject emptySchema() throws Exception {
        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", new JSONObject());
        return s;
    }

    private JSONObject numProp(String desc) throws Exception {
        return new JSONObject().put("type", "number").put("description", desc);
    }

    private JSONObject textSchema(String textDesc) throws Exception {
        JSONObject props = new JSONObject();
        props.put("text", new JSONObject().put("type", "string")
                .put("description", textDesc));
        props.put("append", new JSONObject().put("type", "boolean")
                .put("description", "false (default) replaces the field; "
                        + "true keeps existing text and adds to it"));
        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", props);
        s.put("required", new JSONArray().put("text"));
        return s;
    }

    private JSONObject xySchema(boolean withDuration) throws Exception {
        JSONObject props = new JSONObject();
        props.put("x", numProp("X coordinate, normalized 0.0-1.0 (0=left, 1=right)"));
        props.put("y", numProp("Y coordinate, normalized 0.0-1.0 (0=top, 1=bottom)"));
        if (withDuration) {
            props.put("durationMs", new JSONObject().put("type", "integer")
                    .put("description", "Press duration in ms (default 600)"));
        }
        JSONObject s = new JSONObject();
        s.put("type", "object");
        s.put("properties", props);
        s.put("required", new JSONArray().put("x").put("y"));
        return s;
    }

    private JSONObject toolsJson() throws Exception {
        JSONArray tools = new JSONArray();

        tools.put(tool("device.info",
                "Get device model, manufacturer, Android version and battery level.",
                emptySchema()));

        tools.put(tool("files.list",
                "List files in the user-approved bridge folder.",
                emptySchema()));

        JSONObject readProps = new JSONObject();
        readProps.put("name", new JSONObject().put("type", "string")
                .put("description", "File name inside the approved folder"));
        JSONObject readSchema = new JSONObject();
        readSchema.put("type", "object");
        readSchema.put("properties", readProps);
        readSchema.put("required", new JSONArray().put("name"));
        tools.put(tool("files.read",
                "Read a text file from the user-approved bridge folder. Path traversal is blocked.",
                readSchema));

        tools.put(tool("apps.list",
                "List launchable apps installed on the device (name + package).",
                emptySchema()));

        JSONObject openProps = new JSONObject();
        openProps.put("package", new JSONObject().put("type", "string")
                .put("description", "Package name, e.g. com.android.chrome"));
        JSONObject openSchema = new JSONObject();
        openSchema.put("type", "object");
        openSchema.put("properties", openProps);
        openSchema.put("required", new JSONArray().put("package"));
        tools.put(tool("apps.open",
                "Launch an app by package name. Requires App Launch permission.",
                openSchema));

        // --- Screen control (rainbow border + tap ripples + gestures). Coordinates are
        // normalized 0.0-1.0 (0,0 = top-left, 1,1 = bottom-right).
        tools.put(tool("screen.size",
                "Get screen width/height in pixels and density. "
                        + "Requires Screen Control permission.",
                emptySchema()));
        tools.put(tool("screen.cursor_move",
                "Show a brief pulse at normalized coordinates x,y (0.0-1.0). "
                        + "There is no persistent cursor; while Screen Control is "
                        + "ON a rainbow border frames the screen. Requires Screen "
                        + "Control permission and the "
                        + "Universal Bridge accessibility service enabled in Settings.",
                xySchema(false)));
        tools.put(tool("screen.tap",
                "Tap at normalized x,y (0.0-1.0); a ripple ring shows where the tap lands. "
                        + "Requires Screen Control permission and the accessibility service.",
                xySchema(false)));
        tools.put(tool("screen.long_press",
                "Long-press at normalized x,y (0.0-1.0); a ripple ring shows where. "
                        + "Optional durationMs (default 600). Requires Screen Control "
                        + "permission and the accessibility service.",
                xySchema(true)));
        JSONObject swipeProps = new JSONObject();
        swipeProps.put("x1", numProp("Start x, normalized 0.0-1.0"));
        swipeProps.put("y1", numProp("Start y, normalized 0.0-1.0"));
        swipeProps.put("x2", numProp("End x, normalized 0.0-1.0"));
        swipeProps.put("y2", numProp("End y, normalized 0.0-1.0"));
        swipeProps.put("durationMs", new JSONObject().put("type", "integer")
                .put("description", "Swipe duration in ms (default 300)"));
        JSONObject swipeSchema = new JSONObject();
        swipeSchema.put("type", "object");
        swipeSchema.put("properties", swipeProps);
        swipeSchema.put("required",
                new JSONArray().put("x1").put("y1").put("x2").put("y2"));
        tools.put(tool("screen.swipe",
                "Swipe from normalized (x1,y1) to (x2,y2); fading dots trace "
                        + "the path. Requires Screen Control permission and "
                        + "the accessibility service.",
                swipeSchema));
        JSONObject shotProps = new JSONObject();
        shotProps.put("maxWidth", new JSONObject().put("type", "integer")
                .put("description", "Max image width in px, aspect kept (default 720)"));
        JSONObject shotSchema = new JSONObject();
        shotSchema.put("type", "object");
        shotSchema.put("properties", shotProps);
        tools.put(tool("screen.screenshot",
                "Capture the current screen as a JPEG (base64), downscaled to "
                        + "maxWidth px wide (default 720). The rainbow border is "
                        + "hidden during capture. Secure/DRM screens return blank. "
                        + "Requires Screen Control permission and the accessibility "
                        + "service (Android 11+).",
                shotSchema));
        JSONObject frameProps = new JSONObject();
        frameProps.put("quality", new JSONObject().put("type", "integer")
                .put("description", "JPEG quality 20-95 (default 60); retunes "
                        + "the live capture for following frames"));
        frameProps.put("maxWidth", new JSONObject().put("type", "integer")
                .put("description", "Capture width cap 320-1440 px (default 720); "
                        + "resizes the live capture"));
        frameProps.put("fps", new JSONObject().put("type", "integer")
                .put("description", "Target capture fps 1-15 (default 10)"));
        JSONObject frameSchema = new JSONObject();
        frameSchema.put("type", "object");
        frameSchema.put("properties", frameProps);
        tools.put(tool("screen.frame",
                "Return the LATEST live screen frame immediately as JPEG (base64) "
                        + "with ageMs — no 1/sec screenshot rate limit. Optional "
                        + "quality/maxWidth/fps retune the live capture (defaults "
                        + "60/720/10fps). Requires Screen Sharing ON in the app "
                        + "(system consent dialog each session). For continuous "
                        + "video use GET /stream (MJPEG).",
                frameSchema));
        tools.put(tool("screen.type",
                "Type text into the FOCUSED text field in one shot "
                        + "(ACTION_SET_TEXT, character-exact; clipboard-paste "
                        + "fallback). append=false (default) replaces the field. "
                        + "Tap the field first and verify focus in a live frame. "
                        + "Returns {ok, chars, method}. Text is never logged. "
                        + "Requires Screen Control permission and the "
                        + "accessibility service.",
                textSchema("Text to put into the focused field")));
        tools.put(tool("screen.paste_text",
                "Clipboard-set + ACTION_PASTE into the focused text field "
                        + "(inserts at cursor; append=false selects all first "
                        + "so it replaces). Previous clipboard is restored when "
                        + "readable. Returns {ok, chars, method}. Text is never "
                        + "logged. Requires Screen Control permission and the "
                        + "accessibility service.",
                textSchema("Text to paste into the focused field")));
        JSONObject keyProps = new JSONObject();
        keyProps.put("key", new JSONObject().put("type", "string")
                .put("description", "back | home | recents | notifications | "
                        + "quick_settings | enter | delete | clear | select_all "
                        + "| copy | cut | paste"));
        JSONObject keySchema = new JSONObject();
        keySchema.put("type", "object");
        keySchema.put("properties", keyProps);
        keySchema.put("required", new JSONArray().put("key"));
        tools.put(tool("screen.key",
                "Press a system/editing key (no raw key injection exists on "
                        + "Android; mapped to global + focused-field actions). "
                        + "Requires Screen Control permission and the "
                        + "accessibility service.",
                keySchema));
        JSONObject verifyProps = new JSONObject();
        verifyProps.put("x", numProp("X coordinate, normalized 0.0-1.0"));
        verifyProps.put("y", numProp("Y coordinate, normalized 0.0-1.0"));
        verifyProps.put("settleMs", new JSONObject().put("type", "integer")
                .put("description", "Wait after tap before the after-frame "
                        + "(default 450, clamp 100-3000)"));
        JSONObject verifySchema = new JSONObject();
        verifySchema.put("type", "object");
        verifySchema.put("properties", verifyProps);
        verifySchema.put("required", new JSONArray().put("x").put("y"));
        tools.put(tool("screen.click_verify",
                "Tap at normalized x,y and VERIFY the screen changed: hashes "
                        + "the region around the point before/after (live frame "
                        + "when sharing, else screenshot) and returns "
                        + "{changed, diffScore, hashBefore, hashAfter, source}. "
                        + "changed=false means the tap likely missed. Requires "
                        + "Screen Control permission and the accessibility service.",
                verifySchema));
        JSONObject actionsProps = new JSONObject();
        actionsProps.put("actions", new JSONObject().put("type", "array")
                .put("description", "Up to 50 steps, executed server-side in "
                        + "ONE call. Step shapes: {type:\"tap\",x,y} "
                        + "{type:\"long_press\",x,y,durationMs} "
                        + "{type:\"swipe\",x1,y1,x2,y2,durationMs} "
                        + "{type:\"cursor_move\",x,y} {type:\"key\",key:\"back\"} "
                        + "{type:\"type\",text,append} {type:\"paste\",text,append} "
                        + "{type:\"wait\",ms}"));
        actionsProps.put("stopOnError", new JSONObject().put("type", "boolean")
                .put("description", "Stop at first failed step (default true)"));
        JSONObject actionsSchema = new JSONObject();
        actionsSchema.put("type", "object");
        actionsSchema.put("properties", actionsProps);
        actionsSchema.put("required", new JSONArray().put("actions"));
        tools.put(tool("screen.actions",
                "Batch screen steps (tap/key/type/paste/wait/swipe/...) "
                        + "executed on the phone in one request — kills "
                        + "per-step round-trips. Returns per-step "
                        + "{index,type,ok,ms}. Batch only safe, predictable "
                        + "sequences; verify with a live frame after. Requires "
                        + "Screen Control permission and the accessibility service.",
                actionsSchema));
        tools.put(tool("screen.back",
                "Press the system Back button. Requires Screen Control permission "
                        + "and the accessibility service.",
                emptySchema()));
        tools.put(tool("screen.home",
                "Press the system Home button. Requires Screen Control permission "
                        + "and the accessibility service.",
                emptySchema()));

        JSONObject root = new JSONObject();
        root.put("tools", tools);
        return root;
    }

    private void handleCall(Socket client, String body) throws Exception {
        JSONObject req;
        try {
            req = new JSONObject(body);
        } catch (Exception e) {
            respond(client, 400, err("invalid JSON body"));
            return;
        }
        String name = req.optString("name", "");
        JSONObject args = req.optJSONObject("arguments");
        if (args == null) args = new JSONObject();

        // Permission gate (server-side enforcement). screen.frame is gated by
        // the Screen Sharing toggle (its own consent), not Screen Control.
        String group = name.equals("screen.frame") ? "sharing"
                : name.startsWith("files.") ? "files"
                : name.startsWith("apps.") ? "apps"
                : name.startsWith("device.") ? "device"
                : name.startsWith("screen.") ? "screen" : null;
        if (group == null) {
            state.log(name, false, "404 unknown tool");
            respond(client, 404, err("unknown tool: " + name));
            return;
        }
        boolean permitted = group.equals("files") ? state.permFiles()
                : group.equals("apps") ? state.permApps()
                : group.equals("screen") ? state.permScreen()
                : group.equals("sharing") ? state.permSharing()
                : state.permDeviceInfo();
        if (!permitted) {
            state.log(name, false, "403 permission disabled by user");
            respond(client, 403, err("permission disabled for tool group: " + group));
            return;
        }

        try {
            JSONObject result;
            switch (name) {
                case "device.info": result = deviceInfo(); break;
                case "files.list":  result = filesList(); break;
                case "files.read":  result = filesRead(args.optString("name", "")); break;
                case "apps.list":   result = appsList(); break;
                case "apps.open":   result = appsOpen(args.optString("package", "")); break;
                case "screen.size":        result = screenSize(); break;
                case "screen.cursor_move": result = screenCursorMove(args); break;
                case "screen.tap":         result = screenTap(args); break;
                case "screen.long_press":  result = screenLongPress(args); break;
                case "screen.swipe":       result = screenSwipe(args); break;
                case "screen.screenshot":  result = screenScreenshot(args); break;
                case "screen.frame":       result = screenFrame(args); break;
                case "screen.type":        result = screenType(args, false); break;
                case "screen.paste_text":  result = screenType(args, true); break;
                case "screen.key":         result = screenKey(args); break;
                case "screen.click_verify": result = screenClickVerify(args); break;
                case "screen.actions":     result = screenActions(args); break;
                case "screen.back":        result = screenGlobal(true); break;
                case "screen.home":        result = screenGlobal(false); break;
                default:            result = new JSONObject().put("error", "unimplemented");
            }
            // Batch results carry ok:false without a top-level error so the
            // per-step detail still returns with HTTP 200.
            boolean ok = result.has("ok") ? result.optBoolean("ok")
                    : !result.has("error");
            // Screen actions are logged with their coordinates so the user can
            // audit exactly where the AI acted. screen.frame can be polled
            // many times per second, so log only the 1st and every 100th
            // frame of a sharing session to avoid log spam.
            boolean skipLog = false;
            if (ok && name.equals("screen.frame")) {
                frameCallCount++;
                skipLog = !(frameCallCount == 1 || frameCallCount % 100 == 0);
            }
            String summary = logSummary(name, args, ok, result);
            if (!skipLog) state.log(name, ok, summary);
            JSONObject wrap = new JSONObject();
            wrap.put("tool", name);
            wrap.put("result", result);
            respond(client, ok ? 200 : 400, wrap.toString());
        } catch (Exception e) {
            state.log(name, false, "error: " + e.getMessage());
            respond(client, 500, err(e.getMessage()));
        }
    }

    private JSONObject deviceInfo() throws Exception {
        JSONObject o = new JSONObject();
        o.put("model", Build.MODEL);
        o.put("manufacturer", Build.MANUFACTURER);
        o.put("androidVersion", Build.VERSION.RELEASE);
        o.put("sdkInt", Build.VERSION.SDK_INT);
        Intent battery = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (battery != null) {
            int level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
            int scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
            if (level >= 0 && scale > 0) o.put("batteryPercent", (int) (level * 100f / scale));
            int status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            o.put("charging", status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL);
        }
        return o;
    }

    private JSONObject filesList() throws Exception {
        File dir = state.approvedDir();
        JSONArray arr = new JSONArray();
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                JSONObject o = new JSONObject();
                o.put("name", f.getName());
                o.put("sizeBytes", f.length());
                o.put("isDirectory", f.isDirectory());
                arr.put(o);
            }
        }
        JSONObject o = new JSONObject();
        o.put("folder", dir.getAbsolutePath());
        o.put("files", arr);
        return o;
    }

    private JSONObject filesRead(String name) throws Exception {
        if (name == null || name.isEmpty()) return new JSONObject().put("error", "missing argument: name");
        File dir = state.approvedDir();
        File target = new File(dir, name);
        // Block path traversal: canonical path must stay inside approved folder
        String dirPath = dir.getCanonicalPath();
        String targetPath = target.getCanonicalPath();
        if (!targetPath.startsWith(dirPath + File.separator)) {
            return new JSONObject().put("error", "access denied: outside approved folder");
        }
        if (!target.exists() || !target.isFile()) {
            return new JSONObject().put("error", "file not found: " + name);
        }
        if (target.length() > 1024 * 1024) {
            return new JSONObject().put("error", "file too large (1MB limit)");
        }
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(
                new FileInputStream(target), StandardCharsets.UTF_8))) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) sb.append(buf, 0, n);
        }
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("content", sb.toString());
        return o;
    }

    private JSONObject appsList() throws Exception {
        PackageManager pm = context.getPackageManager();
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> infos = pm.queryIntentActivities(intent, 0);
        Collections.sort(infos, Comparator.comparing(
                ri -> ri.loadLabel(pm).toString().toLowerCase()));
        JSONArray arr = new JSONArray();
        for (ResolveInfo ri : infos) {
            ApplicationInfo ai = ri.activityInfo.applicationInfo;
            JSONObject o = new JSONObject();
            o.put("name", ri.loadLabel(pm).toString());
            o.put("package", ai.packageName);
            arr.put(o);
        }
        JSONObject o = new JSONObject();
        o.put("count", arr.length());
        o.put("apps", arr);
        return o;
    }

    private JSONObject appsOpen(String pkg) throws Exception {
        if (pkg == null || pkg.isEmpty()) return new JSONObject().put("error", "missing argument: package");
        PackageManager pm = context.getPackageManager();
        Intent launch = pm.getLaunchIntentForPackage(pkg);
        if (launch == null) return new JSONObject().put("error", "app not found or not launchable: " + pkg);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        context.startActivity(launch);
        JSONObject o = new JSONObject();
        o.put("launched", pkg);
        return o;
    }

    // ------------------------------------------------------- Screen control
    // Coordinates are normalized 0.0-1.0. The Screen Control permission gate
    // already ran in handleCall; here we additionally require the user to
    // have enabled the accessibility service in Android Settings.

    private JSONObject accessibilityOffError() throws Exception {
        return new JSONObject().put("error",
                "accessibility service not enabled: on the phone open "
                        + "Settings > Accessibility > Universal Bridge and turn it ON, "
                        + "then retry. (If it is greyed out: Settings > Apps > "
                        + "Universal Bridge > menu > Allow restricted settings.)");
    }

    private boolean hasXY(JSONObject args) {
        return args.has("x") && args.has("y");
    }

    private JSONObject screenSize() throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        JSONObject o = new JSONObject();
        if (svc != null) {
            int[] s = svc.screenSizePx();
            o.put("width", s[0]);
            o.put("height", s[1]);
            o.put("density", svc.density());
        } else {
            android.util.DisplayMetrics dm =
                    context.getResources().getDisplayMetrics();
            o.put("width", dm.widthPixels);
            o.put("height", dm.heightPixels);
            o.put("density", dm.density);
        }
        o.put("accessibilityEnabled", svc != null);
        o.put("coordinateSystem", "normalized 0.0-1.0, origin top-left");
        return o;
    }

    private JSONObject screenCursorMove(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        if (!hasXY(args)) return new JSONObject().put("error", "missing arguments: x, y");
        double x = args.optDouble("x"), y = args.optDouble("y");
        svc.cursorMove(x, y);
        return new JSONObject().put("cursor", new JSONObject().put("x", x).put("y", y));
    }

    private JSONObject screenTap(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        if (!hasXY(args)) return new JSONObject().put("error", "missing arguments: x, y");
        double x = args.optDouble("x"), y = args.optDouble("y");
        boolean ok = svc.tap(x, y);
        if (!ok) return new JSONObject().put("error", "tap gesture cancelled or rejected");
        return new JSONObject().put("tapped", new JSONObject().put("x", x).put("y", y));
    }

    private JSONObject screenLongPress(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        if (!hasXY(args)) return new JSONObject().put("error", "missing arguments: x, y");
        double x = args.optDouble("x"), y = args.optDouble("y");
        long dur = args.optLong("durationMs", 600);
        boolean ok = svc.longPress(x, y, dur);
        if (!ok) return new JSONObject().put("error", "long-press gesture cancelled or rejected");
        JSONObject o = new JSONObject();
        o.put("longPressed", new JSONObject().put("x", x).put("y", y));
        o.put("durationMs", dur);
        return o;
    }

    private JSONObject screenSwipe(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        if (!args.has("x1") || !args.has("y1") || !args.has("x2") || !args.has("y2")) {
            return new JSONObject().put("error", "missing arguments: x1, y1, x2, y2");
        }
        double x1 = args.optDouble("x1"), y1 = args.optDouble("y1");
        double x2 = args.optDouble("x2"), y2 = args.optDouble("y2");
        long dur = args.optLong("durationMs", 300);
        boolean ok = svc.swipe(x1, y1, x2, y2, dur);
        if (!ok) return new JSONObject().put("error", "swipe gesture cancelled or rejected");
        JSONObject o = new JSONObject();
        o.put("swiped", new JSONObject()
                .put("x1", x1).put("y1", y1).put("x2", x2).put("y2", y2));
        o.put("durationMs", dur);
        return o;
    }

    private JSONObject screenGlobal(boolean back) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        boolean ok = back ? svc.globalBack() : svc.globalHome();
        if (!ok) return new JSONObject().put("error",
                (back ? "back" : "home") + " action rejected");
        return new JSONObject().put("action", back ? "back" : "home");
    }

    /**
     * Activity-log summary. Coordinates/keys are logged for audit, but
     * typed/pasted TEXT never is — only its length (pitches, messages and
     * passwords must not land in the on-screen log).
     */
    private String logSummary(String name, JSONObject args, boolean ok,
                              JSONObject result) {
        if (!ok) {
            String e = result.optString("error", "");
            return e.isEmpty() ? "failed (see per-step results)" : e;
        }
        switch (name) {
            case "screen.type":
            case "screen.paste_text":
                return "ok " + result.optInt("chars") + " chars via "
                        + result.optString("method")
                        + (args.optBoolean("append") ? " (append)" : " (replace)");
            case "screen.actions":
                return "ok " + result.optInt("executed") + "/"
                        + result.optInt("total") + " steps";
            case "screen.click_verify":
                return "ok tap (" + args.optDouble("x") + "," + args.optDouble("y")
                        + ") changed=" + result.optBoolean("changed")
                        + " diff=" + result.optDouble("diffScore");
            case "screen.frame":
                return "ok " + result.optInt("width") + "x" + result.optInt("height")
                        + " q" + result.optInt("quality")
                        + " fps=" + result.optInt("fps")
                        + "/" + result.optInt("targetFps");
            default:
                return name.startsWith("screen.") ? "ok " + args.toString() : "ok";
        }
    }

    private JSONObject screenType(JSONObject args, boolean paste) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        if (!args.has("text")) {
            return new JSONObject().put("error", "missing argument: text");
        }
        String text = args.optString("text", "");
        boolean append = args.optBoolean("append", false);
        BridgeAccessibilityService.TextResult r = paste
                ? svc.pasteText(text, append)
                : svc.typeText(text, append);
        if (!r.ok) return new JSONObject().put("error", r.error);
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("chars", text.length());
        o.put("method", r.method);
        o.put("append", append);
        return o;
    }

    private JSONObject screenKey(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        String key = args.optString("key", "");
        if (key.isEmpty()) return new JSONObject().put("error", "missing argument: key");
        BridgeAccessibilityService.TextResult r = svc.pressKey(key);
        if (!r.ok) return new JSONObject().put("error", r.error);
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("key", key.trim().toLowerCase());
        o.put("method", r.method);
        return o;
    }

    /**
     * Batch executor: steps run sequentially on this server thread, so a
     * whole flow (tap field -> wait -> type -> key enter) costs ONE
     * network round-trip. Per-step timing + error; stopOnError default on.
     */
    private JSONObject screenActions(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        JSONArray steps = args.optJSONArray("actions");
        if (steps == null || steps.length() == 0) {
            return new JSONObject().put("error",
                    "missing argument: actions (non-empty array of steps)");
        }
        if (steps.length() > 50) {
            return new JSONObject().put("error",
                    "too many steps: " + steps.length() + " (max 50 per batch)");
        }
        boolean stopOnError = args.optBoolean("stopOnError", true);
        JSONArray results = new JSONArray();
        boolean allOk = true;
        long batchStart = System.currentTimeMillis();
        for (int i = 0; i < steps.length(); i++) {
            JSONObject step = steps.optJSONObject(i);
            long stepStart = System.currentTimeMillis();
            JSONObject r = new JSONObject();
            r.put("index", i);
            String type = step == null ? ""
                    : step.optString("type", step.optString("action",
                            step.optString("name", ""))).trim().toLowerCase();
            r.put("type", type);
            try {
                if (step == null) throw new Exception("step is not an object");
                runStep(svc, type, step, r);
                r.put("ok", true);
            } catch (Exception e) {
                r.put("ok", false);
                r.put("error", e.getMessage());
                allOk = false;
            }
            r.put("ms", System.currentTimeMillis() - stepStart);
            results.put(r);
            if (!allOk && stopOnError) break;
        }
        JSONObject o = new JSONObject();
        o.put("ok", allOk);
        o.put("total", steps.length());
        o.put("executed", results.length());
        o.put("ms", System.currentTimeMillis() - batchStart);
        o.put("results", results);
        return o;
    }

    private void runStep(BridgeAccessibilityService svc, String type,
                         JSONObject step, JSONObject r) throws Exception {
        switch (type) {
            case "tap":
                requireXY(step);
                if (!svc.tap(step.optDouble("x"), step.optDouble("y"))) {
                    throw new Exception("tap gesture cancelled or rejected");
                }
                break;
            case "long_press":
                requireXY(step);
                if (!svc.longPress(step.optDouble("x"), step.optDouble("y"),
                        step.optLong("durationMs", 600))) {
                    throw new Exception("long-press gesture cancelled or rejected");
                }
                break;
            case "swipe":
                if (!step.has("x1") || !step.has("y1")
                        || !step.has("x2") || !step.has("y2")) {
                    throw new Exception("swipe needs x1,y1,x2,y2");
                }
                if (!svc.swipe(step.optDouble("x1"), step.optDouble("y1"),
                        step.optDouble("x2"), step.optDouble("y2"),
                        step.optLong("durationMs", 300))) {
                    throw new Exception("swipe gesture cancelled or rejected");
                }
                break;
            case "cursor_move":
                requireXY(step);
                svc.cursorMove(step.optDouble("x"), step.optDouble("y"));
                break;
            case "key": {
                BridgeAccessibilityService.TextResult kr =
                        svc.pressKey(step.optString("key", ""));
                if (!kr.ok) throw new Exception(kr.error);
                r.put("method", kr.method);
                break;
            }
            case "type": case "paste": {
                if (!step.has("text")) throw new Exception(type + " needs text");
                String text = step.optString("text", "");
                boolean append = step.optBoolean("append", false);
                BridgeAccessibilityService.TextResult tr = type.equals("paste")
                        ? svc.pasteText(text, append)
                        : svc.typeText(text, append);
                if (!tr.ok) throw new Exception(tr.error);
                r.put("chars", text.length());
                r.put("method", tr.method);
                break;
            }
            case "wait": {
                long ms = Math.max(0, Math.min(
                        step.optLong("ms", step.optLong("durationMs", 300)), 10000));
                Thread.sleep(ms);
                r.put("waitedMs", ms);
                break;
            }
            case "back":
                if (!svc.globalBack()) throw new Exception("back action rejected");
                break;
            case "home":
                if (!svc.globalHome()) throw new Exception("home action rejected");
                break;
            default:
                throw new Exception("unknown step type '" + type + "'. Supported: "
                        + "tap, long_press, swipe, cursor_move, key, type, "
                        + "paste, wait, back, home");
        }
    }

    private void requireXY(JSONObject step) throws Exception {
        if (!step.has("x") || !step.has("y")) {
            throw new Exception("step needs x and y (normalized 0.0-1.0)");
        }
    }

    // ------------------------------------------------------- click + verify

    /**
     * Tap and prove it landed: sample-hash the region around the point
     * before and after. Live streamer frames when sharing is on (fast, no
     * rate limit); accessibility screenshot otherwise (border hidden during
     * capture, ~1/sec system limit, so the settle wait stretches).
     * The sampled region is inset from the screen edges so the animated
     * rainbow border can never fake a "changed" result.
     */
    private JSONObject screenClickVerify(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        if (!hasXY(args)) return new JSONObject().put("error", "missing arguments: x, y");
        double x = args.optDouble("x"), y = args.optDouble("y");
        long settleMs = Math.max(100, Math.min(args.optLong("settleMs", 450), 3000));
        ScreenStreamer streamer = ScreenStreamer.get();
        boolean useStream = streamer.isLive() && state.permSharing();

        Bitmap before;
        long beforeTs = 0;
        if (useStream) {
            ScreenStreamer.FrameSnapshot snap = streamer.latestFrame();
            if (snap == null) {
                streamer.awaitFrame(0, 2000);
                snap = streamer.latestFrame();
            }
            if (snap == null) {
                return new JSONObject().put("error",
                        "no live frame yet — retry in a moment");
            }
            before = BitmapFactory.decodeByteArray(snap.jpeg, 0, snap.jpeg.length);
            beforeTs = snap.timestampMs;
        } else {
            try {
                before = svc.takeScreenshotBitmap(720);
            } catch (Exception e) {
                return new JSONObject().put("error",
                        "click_verify needs a before-frame: " + e.getMessage()
                                + " (or turn Screen Sharing ON for live frames)");
            }
        }
        if (before == null) {
            return new JSONObject().put("error", "before-frame could not be decoded");
        }
        int[] hashBefore = regionHash(before, x, y);
        before.recycle();

        if (!svc.tap(x, y)) {
            return new JSONObject().put("error", "tap gesture cancelled or rejected");
        }

        Bitmap after;
        if (useStream) {
            // Wait for a frame captured after the tap + settle time.
            long target = System.currentTimeMillis() + settleMs;
            streamer.awaitFrame(beforeTs, settleMs + 2000);
            long remain = target - System.currentTimeMillis();
            if (remain > 0) Thread.sleep(remain);
            ScreenStreamer.FrameSnapshot snap = streamer.latestFrame();
            if (snap == null) {
                return new JSONObject().put("error",
                        "live frame stopped during click_verify");
            }
            after = BitmapFactory.decodeByteArray(snap.jpeg, 0, snap.jpeg.length);
        } else {
            // Screenshot rate limit is ~1/sec; the before-shot just used it.
            Thread.sleep(Math.max(settleMs, 1100));
            try {
                after = svc.takeScreenshotBitmap(720);
            } catch (Exception e) {
                return new JSONObject().put("error",
                        "tap sent but after-frame failed: " + e.getMessage());
            }
        }
        if (after == null) {
            return new JSONObject().put("error", "after-frame could not be decoded");
        }
        int[] hashAfter = regionHash(after, x, y);
        after.recycle();

        double diff = hashDiff(hashBefore, hashAfter);
        JSONObject o = new JSONObject();
        o.put("ok", true);
        o.put("tapped", new JSONObject().put("x", x).put("y", y));
        o.put("changed", diff > 2.0);
        o.put("diffScore", Math.round(diff * 100.0) / 100.0);
        o.put("hashBefore", hashHex(hashBefore));
        o.put("hashAfter", hashHex(hashAfter));
        o.put("source", useStream ? "live_frame" : "screenshot");
        o.put("settleMs", settleMs);
        return o;
    }

    /**
     * 16x16 grayscale sample grid over a 0.30x0.30 region centred on the
     * point, clamped inside a 4% edge inset (rainbow-border-proof).
     */
    private int[] regionHash(Bitmap bmp, double nx, double ny) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        double half = 0.15;
        // Region shrinks near edges instead of sliding away from the point,
        // so the tap point itself is always inside the sampled area.
        double x0 = Math.max(0.04, nx - half), x1 = Math.min(0.96, nx + half);
        double y0 = Math.max(0.04, ny - half), y1 = Math.min(0.96, ny + half);
        if (x1 - x0 < 0.02) { x0 = Math.max(0.04, nx - 0.01); x1 = x0 + 0.02; }
        if (y1 - y0 < 0.02) { y0 = Math.max(0.04, ny - 0.01); y1 = y0 + 0.02; }
        int[] grid = new int[16 * 16];
        for (int gy = 0; gy < 16; gy++) {
            for (int gx = 0; gx < 16; gx++) {
                int px = clampI((int) ((x0 + (gx + 0.5) / 16.0 * (x1 - x0)) * w), 0, w - 1);
                int py = clampI((int) ((y0 + (gy + 0.5) / 16.0 * (y1 - y0)) * h), 0, h - 1);
                int c = bmp.getPixel(px, py);
                int r = (c >> 16) & 0xFF, g = (c >> 8) & 0xFF, b = c & 0xFF;
                grid[gy * 16 + gx] = (r * 299 + g * 587 + b * 114) / 1000;
            }
        }
        return grid;
    }

    /** Mean absolute grayscale difference, 0-255. */
    private double hashDiff(int[] a, int[] b) {
        long sum = 0;
        for (int i = 0; i < a.length; i++) sum += Math.abs(a[i] - b[i]);
        return sum / (double) a.length;
    }

    private String hashHex(int[] grid) {
        // FNV-1a over the sample grid — stable, short, comparable.
        long hash = 0xcbf29ce484222325L;
        for (int v : grid) {
            hash ^= (v & 0xFF);
            hash *= 0x100000001b3L;
        }
        return String.format("%016x", hash);
    }

    private double clampD(double v, double lo, double hi) {
        return Math.max(lo, Math.min(v, hi));
    }

    private int clampI(int v, int lo, int hi) {
        return Math.max(lo, Math.min(v, hi));
    }

    private JSONObject screenFrame(JSONObject args) throws Exception {
        ScreenStreamer streamer = ScreenStreamer.get();
        // Optional retune first, so this very response already reflects
        // quality/fps and (after a resize) the new capture size.
        if (args.has("quality") || args.has("maxWidth") || args.has("fps")) {
            streamer.configure(args.optInt("quality", 0),
                    args.optInt("maxWidth", 0), args.optInt("fps", 0));
        }
        if (!streamer.isLive()) {
            return new JSONObject().put("error",
                    "screen sharing is not live: open Universal Bridge, turn "
                            + "Screen Sharing ON and approve the system dialog");
        }
        ScreenStreamer.FrameSnapshot snap = streamer.latestFrame();
        if (snap == null) {
            // Capture just started / resized; wait briefly for a frame.
            streamer.awaitFrame(0, 2000);
            snap = streamer.latestFrame();
            if (snap == null) {
                return new JSONObject().put("error",
                        "no frame captured yet — retry in a moment");
            }
        }
        JSONObject o = new JSONObject();
        o.put("format", "jpeg");
        o.put("width", snap.width);
        o.put("height", snap.height);
        o.put("ageMs", Math.max(0, System.currentTimeMillis() - snap.timestampMs));
        o.put("fps", streamer.fps());
        o.put("targetFps", streamer.configTargetFps());
        o.put("quality", streamer.configQuality());
        o.put("maxWidth", streamer.configMaxWidth());
        o.put("bytes", snap.jpeg.length);
        o.put("base64", Base64.encodeToString(snap.jpeg, Base64.NO_WRAP));
        return o;
    }

    private JSONObject screenScreenshot(JSONObject args) throws Exception {
        BridgeAccessibilityService svc = BridgeAccessibilityService.get();
        if (svc == null) return accessibilityOffError();
        int maxWidth = args.optInt("maxWidth", 720);
        Bitmap bmp;
        try {
            bmp = svc.takeScreenshotBitmap(maxWidth);
        } catch (Exception e) {
            return new JSONObject().put("error", e.getMessage());
        }
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.JPEG, 70, baos);
        JSONObject o = new JSONObject();
        o.put("format", "jpeg");
        o.put("width", bmp.getWidth());
        o.put("height", bmp.getHeight());
        o.put("base64", Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP));
        bmp.recycle();
        return o;
    }
}

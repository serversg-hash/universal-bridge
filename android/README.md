# Universal AI-to-Device Bridge — Android Prototype v0.7

Working prototype APK built 2026-12-20. Package `com.sufiyan.universalbridge`,
minSdk 26 (Android 8.0+), targetSdk 34. Pure Java + Android framework APIs,
zero external dependencies. Debug-signed.

## What's new in v0.7 — fast + accurate control tools
- **`screen.type {text, append?}`** — puts text into the **focused** text
  field in one shot via `ACTION_SET_TEXT` (character-exact, no per-key
  events to drop), clipboard-paste fallback for custom editors.
  `append=false` (default) replaces the field. Returns `{ok, chars, method}`.
- **`screen.paste_text {text, append?}`** — clipboard set + `ACTION_PASTE`
  at the cursor (`append=false` selects all first); your previous clipboard
  is restored afterwards when readable.
- **`screen.key {key}`** — back / home / recents / notifications /
  quick_settings / enter / delete / clear / select_all / copy / cut / paste,
  mapped onto global + focused-field actions (Android has no raw key
  injection for accessibility services).
- **`screen.actions {actions:[...], stopOnError?}`** — up to 50 steps
  (tap / long_press / swipe / cursor_move / key / type / paste / wait /
  back / home) executed **server-side in one call**, per-step
  `{index,type,ok,ms}` results. A tap-field → wait → type → enter flow now
  costs one round-trip instead of four.
- **`screen.click_verify {x,y,settleMs?}`** — taps, then proves it landed:
  sample-hashes the region around the point before/after (live frame when
  sharing, else screenshot; region inset from edges so the animated
  rainbow border can't fake a change) and returns
  `{changed, diffScore, hashBefore, hashAfter, source}`.
- **`screen.frame {quality?, maxWidth?, fps?}`** — live capture is now
  tunable (defaults quality 60 / 720px / **target 10 fps**, was ~8);
  passing params retunes the running capture, `maxWidth` resizes the
  virtual display. Response adds `targetFps/quality/maxWidth/bytes`.
- All new tools sit behind the same **Screen Control** toggle (403 when
  OFF) and the accessibility service; rainbow border + tap ripple
  unchanged. Typed/pasted **text is never written to the activity log** —
  only character counts.
- **Update note:** the accessibility config gained
  `canRetrieveWindowContent=true` (needed to find the focused field), so
  after installing v0.7 Android may ask you to **re-enable the Universal
  Bridge accessibility service once**. Installs over v0.6 (same signing
  key); pairing code and permissions are kept.

## What's new in v0.6 — rainbow border bezel (no cursor)
- **The visible cursor arrow is gone** (user request 2026-12-20: "cursor na
  dikhe, sirf tap dikhe"). While Screen Control is ON and the accessibility
  service is enabled, a **rainbow gradient border frame** (~8dp, rounded
  corners, hue slowly rotating around the perimeter) frames the screen
  edges only — nothing floats over your content.
- **Only the tap shows**: `screen.tap` / `screen.long_press` draw a brief
  expanding ripple ring (white + rainbow) exactly where the tap lands,
  fading in ~450ms; `screen.swipe` leaves fading dots along its path;
  `screen.cursor_move` is now just a brief small pulse (tool name and
  response shape unchanged for compatibility). Gestures fire immediately —
  no more 350ms cursor glide, so taps are faster too.
- Border visibility follows the same rules as the old cursor: shown only
  while Screen Control is ON, hidden instantly on toggle OFF / Emergency
  Disconnect. `screen.screenshot` hides the border during capture so shots
  stay clean; the MediaProjection live stream (`GET /stream`,
  `screen.frame`) **does** show the border — intended, it is the live
  "AI in control" indicator.
- Dashboard card renamed "SCREEN CONTROL — RAINBOW BORDER", status reads
  "● AI control active — rainbow border (tap & swipe)".
- Installs over v0.5 (same signing key); pairing code, permissions and
  files are kept. No re-enable of the accessibility service needed (config
  unchanged).

## What's new in v0.5 — live screen sharing (MediaProjection stream)
- **Screen Sharing toggle (default OFF)** in Permissions. Turning it ON shows
  Android's own screen-capture consent dialog — **every session**, enforced
  by Android; no app can bypass or persist it. Denying it leaves sharing off
  with a clear message. While live, the notification reads "screen LIVE" and
  the dashboard shows `● Screen sharing LIVE — 720×1600 @ ~8 fps`.
- **`GET /stream`** — MJPEG (`multipart/x-mixed-replace`) live stream,
  ~5–10 fps, JPEG quality ~60, max 720px wide, same `X-Bridge-Token` auth.
  Each stream client runs on its own thread and slow clients skip frames,
  so streaming never blocks tool calls. Open it in a browser or VLC, or
  read frames programmatically.
- **`screen.frame`** tool — returns the latest captured frame immediately
  (`{format:"jpeg", width, height, ageMs, fps, base64}`), **no ~1/sec
  screenshot rate limit**. Gated by the Screen Sharing toggle (403 when
  off, clear error when enabled but not live).
- `screen.screenshot` (accessibility) remains as the fallback when sharing
  is off.
- Logging: sharing start/stop and stream connect/disconnect are logged;
  `screen.frame` logs only the 1st and every 100th call per session to
  avoid log spam. Frames are never written to disk.
- **Emergency Disconnect** (or toggling Screen Sharing OFF, or stopping
  from the system cast chip) stops capture instantly.
- Installs over v0.4 (same signing key); pairing code, permissions and
  files are kept.

### Enable screen sharing (each session)
1. Open **Universal Bridge**, start the bridge if it isn't running.
2. Turn **Screen Sharing** ON → approve the system dialog
   ("Start recording or casting?" → **Start** / **Entire screen**).
3. Dashboard shows "● Screen sharing LIVE". Then:
   `curl http://<phone-ip>:8765/stream -H "X-Bridge-Token: <code>"`
   or call the `screen.frame` tool.

### Honest latency note
Streaming removes the screenshot tool's ~1 fps rate limit and the wait for
each capture: frames are already there, typically <200 ms old on local
Wi-Fi/Tailscale. What it does **not** remove is the AI's own decision time
per step (looking at a frame, reasoning, choosing coordinates), which is
seconds, not milliseconds. So menu navigation and client hunting get much
smoother, but real-time reaction (e.g. steering a racing game) is still
not possible — that bottleneck is model thinking time, not frame delivery.
Secure/DRM screens still capture blank/black. Rotating the phone mid-stream
keeps the original capture size (content is scaled by Android); restart
sharing after rotation for exact dimensions.

## What's new in v0.4 — screenshot tool (AI can see the screen)
- **`screen.screenshot`** via `AccessibilityService.takeScreenshot()` (Android
  11+ / API 30+; clear error on older). Returns
  `{format:"jpeg", width, height, base64}` — downscaled to max 720px wide by
  default (optional `maxWidth` argument, clamped 160–1440), JPEG quality 70.
- The **visible cursor is hidden during capture** and restored right after,
  so it doesn't photobomb the shot.
- Gated by the same **Screen Control** toggle (default OFF, 403 when off) and
  requires the accessibility service enabled; every screenshot is written to
  the activity log.
- **Secure/DRM screens return blank/black** — that's Android's protection
  (banking apps, DRM video, password fields), expected behaviour, not a bug.
  Android also rate-limits screenshots to about one per second.
- Installs over v0.3 (same signing key); pairing code, permissions and files
  are kept. Note: after updating, Android may ask you to re-enable the
  accessibility service once (the config gained `canTakeScreenshot`).

## What's new in v0.3 — visible cursor + screen control
- **Visible AI cursor**: a pointer overlay (arrow + blue ring) shown on the
  device while Screen Control is ON. It animates to the target before every
  tap/swipe and pulses on tap, so you always see where the AI acts.
- **Gesture tools** via an AccessibilityService (`dispatchGesture`):
  `screen.size`, `screen.cursor_move`, `screen.tap`, `screen.long_press`,
  `screen.swipe`, `screen.back`, `screen.home`. Coordinates are normalized
  **0.0–1.0** (0,0 = top-left, 1,1 = bottom-right).
- **Screen Control permission toggle, default OFF**, enforced server-side
  (403 when off). Every gesture is logged with its coordinates.
  **Emergency Disconnect** also turns Screen Control off and hides the cursor.
- Installs over v0.2 (same signing key); pairing code, permissions and files
  are kept.

### Enable screen control (one-time, on the phone)
Android does not let apps enable an accessibility service by themselves:
1. Install v0.3, open **Universal Bridge**, turn **Screen Control** ON.
2. Tap **Open Accessibility Settings** → **Universal Bridge** → turn **ON**
   (confirm the system warning).
3. If the switch is greyed out (Android 13+ restricted settings for
   sideloaded apps): **Settings > Apps > Universal Bridge > ⋮ menu >
   Allow restricted settings**, then repeat step 2.
4. The dashboard should read "● Cursor active" and the cursor appears.
   Turn Screen Control OFF (or Emergency Disconnect) to hide it instantly.

```bash
# Move the cursor to screen centre, then tap there
curl -X POST http://<phone-ip>:8765/tools/call \
  -H "X-Bridge-Token: <pairing-code>" -H "Content-Type: application/json" \
  -d '{"name":"screen.cursor_move","arguments":{"x":0.5,"y":0.5}}'
curl -X POST http://<phone-ip>:8765/tools/call \
  -H "X-Bridge-Token: <pairing-code>" -H "Content-Type: application/json" \
  -d '{"name":"screen.tap","arguments":{"x":0.5,"y":0.5}}'
# Swipe up (scroll): from lower-middle to upper-middle
curl -X POST http://<phone-ip>:8765/tools/call \
  -H "X-Bridge-Token: <pairing-code>" -H "Content-Type: application/json" \
  -d '{"name":"screen.swipe","arguments":{"x1":0.5,"y1":0.8,"x2":0.5,"y2":0.3,"durationMs":300}}'
```

### Screen-control limitations
- Gestures only in v0.3; text typing arrived in v0.7 (focused field only).
- Some apps (banking, DRM video, secure screens) block accessibility
  gestures/overlays; taps there will fail or the cursor won't show.
- The cursor overlay uses `TYPE_ACCESSIBILITY_OVERLAY`, so no
  "draw over other apps" permission is needed — but it only exists while
  the accessibility service is enabled.
- Play Store policy heavily restricts accessibility-service use; this
  sideloaded prototype is fine for personal testing, a store release would
  need a policy-compliant justification/declaration.

## What's new in v0.2
- **Foreground service**: the bridge server now runs in `BridgeService`, so it
  keeps running when the app is backgrounded or swiped away (v0.1 died with
  the Activity). A persistent "Universal Bridge active" notification shows the
  port and pairing status; tap it to open the app, or use its **Stop** button.
- On Android 13+ the app asks for notification permission when you start the
  bridge. If you deny it, the bridge still runs — only the notification is
  hidden, and the dashboard warns you about that.
- Installs over v0.1 (same signing key); pairing code, permissions and files
  are kept.

## Install
Copy `UniversalBridge-prototype.apk` to the phone and open it
(allow "install from unknown sources" when Android asks).

## Use
1. Open **Universal Bridge**. Note the 6-digit **pairing code**.
2. Tap **Start Bridge** (allow notifications when asked). The dashboard shows
   `http://<phone-ip>:8765` and a green "AI bridge active" banner while
   running, and a persistent notification keeps the bridge alive in the
   background. Stop it from the app or from the notification's Stop button.
3. From a computer on the **same Wi-Fi**:

```bash
# Tool discovery (MCP-style)
curl http://<phone-ip>:8765/tools -H "X-Bridge-Token: <pairing-code>"

# Call a tool
curl -X POST http://<phone-ip>:8765/tools/call \
  -H "X-Bridge-Token: <pairing-code>" \
  -H "Content-Type: application/json" \
  -d '{"name":"device.info","arguments":{}}'

curl -X POST http://<phone-ip>:8765/tools/call \
  -H "X-Bridge-Token: <pairing-code>" \
  -H "Content-Type: application/json" \
  -d '{"name":"files.read","arguments":{"name":"welcome.txt"}}'
```

## Tools
| Tool | Permission toggle | Notes |
|---|---|---|
| `device.info` | Device Info | model, manufacturer, Android version, battery % |
| `files.list` | File Access | approved folder only (`Android/data/com.sufiyan.universalbridge/files`) |
| `files.read` | File Access | traversal blocked, 1MB limit |
| `apps.list` | App Launch | launchable apps (name + package) |
| `apps.open` | App Launch | `{"package":"com.android.chrome"}` |
| `screen.size` | Screen Control | width/height px + density |
| `screen.cursor_move` | Screen Control | brief pulse at `{"x":0.5,"y":0.5}` normalized 0.0–1.0 (no persistent cursor) |
| `screen.tap` | Screen Control | taps immediately; ripple ring shows where |
| `screen.long_press` | Screen Control | optional `durationMs` (default 600) |
| `screen.swipe` | Screen Control | `{"x1":..,"y1":..,"x2":..,"y2":..,"durationMs":300}` |
| `screen.screenshot` | Screen Control | JPEG base64, max 720px wide default (`maxWidth` optional); rainbow border hidden during capture; secure screens blank |
| `screen.frame` | Screen Sharing | latest live frame JPEG base64 + `ageMs`/`fps`; optional `quality`/`maxWidth`/`fps` retune capture (default 60/720/10fps); no rate limit |
| `GET /stream` | Screen Sharing | MJPEG live stream, target 10 fps, max 720px wide default |
| `screen.type` | Screen Control | `{text, append?}` into focused field, one-shot set-text; returns `{ok,chars,method}`; text never logged |
| `screen.paste_text` | Screen Control | `{text, append?}` clipboard + paste into focused field; old clipboard restored |
| `screen.key` | Screen Control | `back/home/recents/notifications/quick_settings/enter/delete/clear/select_all/copy/cut/paste` |
| `screen.actions` | Screen Control | batch ≤50 steps server-side, per-step results |
| `screen.click_verify` | Screen Control | tap + region-hash before/after → `{changed,diffScore,...}` |
| `screen.back` / `screen.home` | Screen Control | system buttons |

Wrong/missing token → **401**. Disabled permission → **403** (enforced server-side).
Every call is written to the on-screen activity log and `activity-log.txt`
in the approved folder. **Emergency Disconnect** stops the server and clears
the pairing code instantly.

## Limitations (prototype)
- HTTP on local Wi-Fi only (no TLS, no cloud relay yet) — pairing code is the
  only credential; use on trusted networks, regenerate code if shared.
- The foreground service uses type `dataSync`; on Android 15+ that type has a
  ~6 hours/day runtime cap, after which Android stops the service. Force-stop
  or aggressive battery optimization can still kill it.
- MCP-style JSON over HTTP, not full MCP JSON-RPC transport yet.
- Debug signature — fine for testing, not Play Store.

## Rebuild
`./build.sh` (manual aapt2 → javac → d8 → zipalign → apksigner pipeline;
toolchain in `~/workspace/android-toolchain/`: Temurin JDK 17 +
Android platform 34 + build-tools 34.0.0).

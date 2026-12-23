# Universal Bridge — Desktop Agent for Windows (prototype v0.2)

The PC version of the Universal AI-to-Device Bridge. Same protocol as the
Android app: pairing code, permission toggles, tool discovery, screen
control + live screen sharing — plus a floating **"Control computer" pill
bar** (mic + stop button) and the **rainbow border** while the AI is in
control, exactly like the phone.

> **Roman Urdu summary:** Ye PC wala agent hai. Python install karo,
> `build_exe.bat` double-click karo, EXE ban jayegi. Agent kholo, pairing
> code note karo, Start Bridge dabao. Screen Control ON karte hi upar
> pill bar + rainbow border aa jayega. Bar par click karke chat khulti hai;
> mic se bol bhi sakte ho. Laal stop button = foran sab band. Sab free hai.

## Setup (5 minutes, all free)

1. **Install Python** from <https://www.python.org/downloads/> — during
   install, tick **"Add python.exe to PATH"**. (Only needed to build/run;
   the finished EXE runs without Python.)
2. Unzip this folder anywhere, e.g. `Desktop\UniversalBridgeDesktop`.
3. Double-click **`build_exe.bat`** — it installs PyInstaller (free) and
   builds `dist\UniversalBridgeAgent.exe`. Wait for "Done!".
   - No EXE needed? Double-click **`run_agent.bat`** to run directly.
4. Run **UniversalBridgeAgent.exe**. Windows SmartScreen may warn because
   the EXE is unsigned (normal for personal builds): click
   **More info → Run anyway**.
5. Note the **pairing code**, press **Start Bridge**. Windows Firewall will
   ask — allow access on **Private networks**.
6. For access from outside your home Wi-Fi (e.g. Muse in the cloud),
   install **Tailscale** (free) on the PC and log in with the same account
   as your phone. Your PC then gets a `100.x.x.x` address that works
   anywhere.

## Using it

- **Permissions** (dashboard checkboxes, enforced server-side): File
  Access, App Launch, Device Info, **Screen Control** and **Screen
  Sharing** (both default OFF, like Android).
- Turn **Screen Control** or **Screen Sharing** ON → the pill bar appears
  at the top of the screen and the rainbow border frames the edges.
  - **Black stop button** = emergency disconnect (server stops, control +
    sharing OFF, pairing code regenerated).
  - **Mic button** = push-to-talk voice (click = listening, click again =
    cancel). Bar shows Listening… / Heard: "…" / error with fix steps.
  - **Click "Control computer"** = chat panel expands (type or speak).
  - Drag the bar to move it. The bar and rainbow border never steal focus
    and no longer cause screen zoom/scale flicker (v0.2 DPI + overlay fix).

### Voice control (v0.2 — must work, no key needed for commands)

Dashboard mein **Voice status** line aur **Test voice** button hai — pehle
wahan check kar lo ke recognizer + mic ready hain. Phir bar par mic dabao
aur English mein bolo. Teen cheezein ho sakti hain:

1. **Local commands (bina API key, foran execute):**
   - `open notepad` / `open chrome` — app khulta hai
   - `type hello world` — text type hota hai
   - `press enter` / `press escape` / `press control c` / `press alt tab`
   - `screenshot` — `UniversalBridgeFiles` folder mein save hota hai
   - `scroll down` / `scroll up`, `show desktop`, `go back`
   - `stop` — emergency disconnect (sab band, code regenerate)
   Screen Control ON hona chahiye (bar tabhi dikhta hai).
2. **Gemini key hai to** baaki baat-cheet bar chat mein auto-send hokar
   Gemini PC control karta hai.
3. **Key nahi hai to** transcript clipboard par copy hokar muse.ai khulta
   hai — wahan **Ctrl+V** paste karke Muse ko bhej do.

Voice na chale to bar panel mein exact wajah + fix likha aata hai
(speech pack: Settings → Time & Language → Speech mein English;
mic permission: Settings → Privacy → Microphone). Roman Urdu dictation
Windows support nahi karta — commands English mein bolo.
- **Approved folder:** `%USERPROFILE%\UniversalBridgeFiles` — the only
  folder the AI can list/read. Everything is written to the activity log.

### Chat in the bar — honest explanation

The bar **cannot embed Muse itself**. Two real options:

1. **Free Gemini key:** get one at <https://aistudio.google.com/apikey>,
   paste it in the dashboard, Save. Then the bar chats with Gemini and
   Gemini can control this PC with the bridge tools (screenshot, click,
   type, open apps). The key is stored only in `bridge_config.json` next
   to the agent, never logged, never sent anywhere except Google.
2. **Muse:** press **Send to Muse** in the panel — your typed/spoken
   message is copied and muse.ai opens; paste with Ctrl+V. Muse
   controls this PC through the bridge using your pairing code + Tailscale
   IP — same as it controls your phone. **Direction samajh lo:** bar Muse
   ko dial nahi kar sakti (Muse ka koi server nahi jis par bar call
   kare); Muse is PC se connect karta hai. Dashboard ke upar wale card
   mein addresses + pairing code prominent hain, **Copy connect info**
   button se poora text copy karke Muse ko bhej do. The MCP wrapper
   (`universal-bridge-mcp.zip`) also works against this agent unchanged:
   point `BRIDGE_URL` at `http://<pc-tailscale-ip>:8765`.

## Protocol (identical to Android)

- `GET /tools` — tool discovery
- `POST /tools/call` — `{"name":"screen.tap","arguments":{"x":0.5,"y":0.5}}`
- `GET /stream` — MJPEG live stream (~6 fps; JPEG if Pillow installed,
  otherwise PNG frames)
- Header `X-Bridge-Token: <pairing code>` on every request.
  Wrong/missing → **401**. Permission OFF → **403**.

PowerShell test (replace IP + code):

```powershell
curl.exe http://100.x.x.x:8765/tools -H "X-Bridge-Token: 123456"
curl.exe -X POST http://100.x.x.x:8765/tools/call -H "X-Bridge-Token: 123456" `
  -H "Content-Type: application/json" `
  -d '{\"name\":\"device.info\",\"arguments\":{}}'
```

### Tools

| Tool | Permission | Notes |
|---|---|---|
| `device.info` | Device Info | hostname, Windows version, RAM, screen |
| `files.list` / `files.read` | File Access | approved folder only, traversal blocked, 1MB |
| `apps.list` / `apps.open` | App Launch | Start Menu shortcuts |
| `screen.size` | Screen Control | primary monitor pixels |
| `screen.screenshot` | Screen Control | base64 image (PNG, or JPEG if Pillow present); border hidden during capture |
| `screen.frame` | Screen Sharing | latest live frame + ageMs/fps |
| `GET /stream` | Screen Sharing | MJPEG ~6 fps |
| `screen.cursor_move` | Screen Control | move mouse, normalized 0.0–1.0 |
| `screen.tap` | Screen Control | mouse click (`button:"right"` optional) |
| `screen.long_press` | Screen Control | press-and-hold, `durationMs` |
| `screen.swipe` | Screen Control | mouse drag |
| `screen.type` | Screen Control | **new** — type text (unicode). Android should get this too |
| `screen.key` | Screen Control | **new** — `enter`, `esc`, `ctrl+c`, `alt+tab`, `win+d`, F1–F12 |
| `screen.back` / `screen.home` | Screen Control | Alt+Left / Win+D |

## Security model

- Pairing code is the only credential; HTTP (no TLS) — use on trusted
  Wi-Fi or over Tailscale only. Regenerate the code if you shared it.
- Screen Control/Sharing default OFF; every tool call is logged on screen
  and in `UniversalBridgeFiles\activity-log.txt`.
- The rainbow border + pill bar are always visible while control is
  active; the stop button kills everything instantly.
- Files are locked to the approved folder; no shell/command tool exists.

## Limitations (prototype)

- **Unsigned EXE** → SmartScreen "More info → Run anyway" (code-signing
  certificates cost money; skipped).
- **Admin windows** (Task Manager, installers, some games) can't be
  clicked unless the agent itself runs as administrator (right-click →
  Run as administrator).
- **Games with anti-cheat** may block synthetic mouse/keyboard input.
  Don't use this to cheat in online games — it can get accounts banned.
- Primary monitor only for screenshot/coordinates (multi-monitor = later).
- Voice dictation depends on Windows speech pack quality; Roman Urdu
  dictation is not supported by Windows — English works best. Local
  commands work offline with no API key; free-form chat needs the free
  Gemini key or the Send-to-Muse paste flow.
- v0.2 overlay/zoom fix: process is per-monitor-DPI-aware before any
  window is created; rainbow border is ONE click-through layered overlay
  (transparent + no-activate + tool-window) shown without activation, so
  the desktop no longer zooms/rescales or loses focus when it appears.
- Latency: same honesty as Android — frames are fast, AI decision time is
  seconds. Great for navigation/tasks, not real-time gaming.
- PyInstaller can't cross-compile, so the EXE is built on your PC by
  `build_exe.bat` (one double-click). `bridge_agent.py` is pure Python
  stdlib — no pip packages needed to run.

## v0.2.1 fix (20 Dec 2026)
v0.2.0 mein bar/border invisible thay: extended styles + ShowWindow Tk ke
child HWND par lag rahe thay (top-level wrapper hidden raha) aur
WS_EX_LAYERED bina SetLayeredWindowAttributes ke alpha 0 kar deta hai.
v0.2.1: parent HWND use hota hai, styles window mapped hone ke BAAD
dobara lagte hain, layered alpha 255 + colour key explicit set hota hai,
har ~2s topmost re-assert hota hai, overlay show/hide activity log mein
geometry + visible= ke saath likha jata hai, aur dashboard mein
"Show bar/border" test button hai. Border phir bhi na dikhe to v0.1-style
fallback strips aa jati hain — UI kabhi invisible nahi rahegi.

## v0.3.0 — fast + accurate control (20 Dec 2026)

Live session lessons: modal button clicks missed, typing landed in the
wrong field, tab-switching stole focus, every tool call cost a 2–10s
round-trip. v0.3 fixes each:

| New/changed | Speed/accuracy gain |
|---|---|
| `screen.actions` batch (≤50 steps: click/move/key/type/paste/wait/swipe/scroll) | One call instead of N round-trips — a 6-step Gmail/DM flow drops from ~30s of latency to one request. Per-step ok/ms/foreground reported; `stopOnError` default true. |
| `screen.type_fast` / `screen.paste_text` (clipboard Ctrl+V, restores old clipboard) | Long text instant + character-exact (no dropped/shifted keys, no `$env:` mangling). Falls back to typing if clipboard busy. |
| `screen.click {button,double,settleMs}` | Atomic move → 60ms settle (hover/modal registers) → 30ms real press (0ms clicks get dropped by some apps). Returns actual cursor pixels. |
| `screen.click_verify {expect_change}` | Hashes a 0.30×0.30 region around the point before/after (inset from edges so the animated rainbow border can't fake "changed"). `changed:false` = click missed, retry immediately instead of guessing. |
| `screen.frame` 1280px q55 target 10fps (was 960/6fps) + `{maxWidth,quality}` fresh capture | Sharper text for aiming; `screen.frame_config` tunes width/quality/fps live. |
| `screen.frame_region {x,y,w,h}` | 2x-upscaled crop — read small text, aim at tiny buttons precisely. |
| Focus guard | **Every** `screen.*` result now includes `foreground {title,pid}` + actual `cursor {x,y,pixelX,pixelY}`. If the title isn't the app you expect, input would land wrong — stop and refocus. |
| Coordinate accuracy | Per-monitor DPI aware; `norm_to_pixel` rounding + `GetCursorPos` readback with retry if >2px off. `cursor_move` returns where the cursor really is. |
| `screen.scroll {x,y,dy}` | Real wheel events (120 = one notch) instead of drag-scrolling. |

### Control best practices (trained playbook)
1. Live frame (`screen.frame`) whenever sharing is ON; screenshot only when off.
2. Before typing: click the field, frame-check focus/caret + `foreground.title`, then `type_fast`, frame-verify text in the RIGHT field before Enter/send.
3. State-changing/modal clicks: `screen.click_verify` with `expect_change:true`; keyboard flows (Tab/Enter) beat clicks inside modals.
4. Batch only safe, predictable sequences with `screen.actions`; one action + frame check on anything irreversible (send/post/delete).
5. Small target or small text: `screen.frame_region` first, click center of target.
6. PowerShell via bridge: short single commands in one `actions` batch, `~` paths, `curl.exe`, no `$env:` vars (paste mangles them less, but still avoid); unclosed quote = `>>` continuation, recover Ctrl+C twice.

## v0.3.1 — auto-start + remote shutdown (2026-12-20)

Masla: PC door ho aur agent band ho to Muse PC band nahi kar sakta tha.
Fix:
- **Start with Windows + bridge auto-on** (dashboard checkbox, default ON):
  agent HKCU Run key mein register hota hai, login par khud chalta hai aur
  bridge server khud start ho jata hai. Checkbox off karne se Run entry
  hat jati hai.
- **`device.shutdown {delaySeconds:30}`** — pairing code ke saath door se
  PC band; Windows notice dikhata hai, **`device.shutdown_cancel`** se
  ruk sakta hai. Dashboard mein "Remote Power" permission se band bhi ho
  sakta hai.
- Note: jo PC pehle se on hai aur agent band hai, use ye version bhi door
  se nahi band kar sakta — v0.3.1 ek dafa PC par lagna zaroori hai, us ke
  baad har dafa kaam karega.

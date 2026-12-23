# Universal Bridge

**Let an AI agent see and control your own phone or PC — with your permission, visibly, and with an instant stop button.**

🌐 **Website & downloads:** https://serversg-hash.github.io/universal-bridge/ · ⬇️ [Latest release](https://github.com/serversg-hash/universal-bridge/releases/latest) · 📖 [Wiki](https://github.com/serversg-hash/universal-bridge/wiki)

Universal Bridge is a prototype that turns an Android phone or a Windows PC into a small tool server an AI client can call: take a live screen frame, tap, type, open apps, read approved files. Every capability sits behind an on-device permission toggle that is enforced server-side, screen control shows a rainbow border while it is active, and an emergency disconnect kills access and regenerates the pairing code immediately.

Built by Muhammad Sufiyan (Karachi, Pakistan), December 2026.

> **Status: working prototype, not a finished product.** It was built and tested live on a Pixel 7a, an Infinix 10 Pro, and a Windows 10 PC. Expect rough edges. Read [SECURITY.md](SECURITY.md) before running it — this software gives remote control of a device, and it must never be exposed directly to the public internet.

## What's in here

| Folder | What it is |
|---|---|
| `android/` | Android app (pure Java, zero dependencies, minSdk 26). Pairing code, permission toggles, accessibility-based tap/swipe/type, MediaProjection live screen stream, rainbow border + tap ripple. |
| `desktop/` | Windows agent (Python 3 standard library only). Same protocol, plus a floating "Control computer" pill bar with mic + stop button, voice commands, optional Gemini chat, remote shutdown. |
| `mcp/` | MCP wrapper so MCP clients (e.g. Cursor, Claude Desktop) can call the bridge as tools. Zero dependencies. |

## How it works

```
AI client ──HTTP──▶ Bridge server (port 8765, on your device)
            X-Bridge-Token: <pairing code shown on device>

GET  /tools        → list available tools
POST /tools/call   → {"name": "screen.tap", "arguments": {"x": 0.5, "y": 0.5}}
GET  /stream       → MJPEG live screen stream (screen sharing must be ON)
```

- **Pairing code** — a 6-digit code shown on the device; every request must send it in the `X-Bridge-Token` header. Wrong or missing code → `401`.
- **Permissions** — files, apps, device info, screen control, screen sharing. Screen control and sharing default to **OFF**. A disabled permission → `403`, enforced by the server, not just hidden in the UI.
- **Visible control** — while screen control is on, a rainbow gradient border frames the screen and every tap shows a ripple. Nothing happens invisibly.
- **Emergency disconnect** — one tap stops the server, turns control/sharing off, and regenerates the pairing code.
- **Typed text is never logged** — only character counts.

## Quick start

**Android:** see [`android/README.md`](android/README.md). Build with `android/build.sh` (needs JDK 17 + Android SDK 34), install the APK, note the pairing code, turn on the permissions you want.

**Windows:** see [`desktop/README.md`](desktop/README.md). Install Python, double-click `desktop/build_exe.bat` to build the EXE (or `run_agent.bat` to run directly), note the pairing code, press **Start Bridge**.

**Reach it from another network:** put the device and the AI client on the same private network — e.g. [Tailscale](https://tailscale.com) (free). **Do not port-forward port 8765 to the internet.** See [SECURITY.md](SECURITY.md).

**MCP clients:** see [`mcp/README.md`](mcp/README.md).

## Example

```bash
curl http://<device-ip>:8765/tools -H "X-Bridge-Token: <pairing-code>"

curl -X POST http://<device-ip>:8765/tools/call \
  -H "X-Bridge-Token: <pairing-code>" -H "Content-Type: application/json" \
  -d '{"name":"screen.frame","arguments":{}}'
```

## Roadmap / known limits

- HTTP only (no TLS) — safe on a private network like Tailscale, unsafe on the open internet.
- 6-digit pairing code is a prototype-grade secret; a longer token + rate limiting is the obvious next step.
- Android and Windows so far; **iOS version coming soon**, macOS/Linux agents planned.
- No public relay yet — an AI client must be able to reach the device's private address.

## License

[MIT](LICENSE) — free to use, modify, and share. Contributions welcome, see [CONTRIBUTING.md](CONTRIBUTING.md).


## Code signing policy

Windows binaries in Releases are built automatically by GitHub Actions from this
public repository (`.github/workflows/release.yml`) on version tags. Only
CI-built artifacts from tagged releases of this repository are submitted for
signing; locally built binaries are never signed or distributed as official.

Free code signing provided by SignPath.io, certificate by SignPath Foundation
(application in progress — until it is approved, the EXE is unsigned and
Windows SmartScreen may show "unknown publisher": choose **More info → Run
anyway**, or build it yourself from source with `desktop/build_exe.bat`).

# Security — read this before running Universal Bridge

Universal Bridge gives an AI client **remote control of your phone or PC**: it can see the screen, tap, type, open apps, and read approved files. Treat the pairing code like a password to the device.

## Rules for safe use

1. **Never expose port 8765 to the public internet.** No port forwarding, no public tunnel without authentication in front of it. The bridge speaks plain HTTP (no TLS) and the pairing code is only 6 digits — on the open internet that is brute-forceable.
2. **Use a private network.** Same Wi-Fi, or a mesh VPN such as Tailscale, where only your own devices can reach the bridge.
3. **Keep screen control and screen sharing OFF** until you actually want the AI to act. They default to OFF; leave them that way.
4. **Watch the border.** The rainbow border means screen control is live. If you see it when you didn't expect it, hit emergency disconnect.
5. **Regenerate the pairing code** if it was ever shared in a screenshot, chat, video, or stream. Emergency disconnect also regenerates it.
6. **Only approve a files folder you are comfortable sharing.** File access is limited to that folder, but everything in it is readable by whoever holds the code.
7. **Remote shutdown (desktop)** needs the pairing code and the Remote Power permission; it runs with a 30-second cancellable delay.

## Known prototype limitations

- 6-digit pairing code, no rate limiting or lockout yet.
- Plain HTTP, no TLS.
- Android build is debug-signed; Windows EXE is unsigned (SmartScreen will warn).
- The activity log records tool names and character counts, never typed text or file contents.

## Reporting a problem

Open an issue on the repository (once published) — without including your pairing code, IP addresses, or screenshots that show them.

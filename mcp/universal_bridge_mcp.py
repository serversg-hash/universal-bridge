#!/usr/bin/env python3
"""Universal Bridge MCP server (stdio, zero dependencies).

Wraps the Universal Bridge Android app's HTTP API in the standard
Model Context Protocol, so MCP clients (Cursor, Claude Desktop, etc.)
can discover and call the phone's tools.

Configuration (environment variables, never hard-code secrets):
  BRIDGE_URL    e.g. http://100.x.x.x:8765  (Tailscale IP of the phone)
                or   http://192.168.1.50:8765 (same Wi-Fi)
  BRIDGE_TOKEN  the 6-digit pairing code shown in the app

Run:  BRIDGE_URL=... BRIDGE_TOKEN=... python3 universal_bridge_mcp.py
The MCP client normally launches this for you; see README.md.
"""

import json
import os
import sys
import urllib.error
import urllib.request

BRIDGE_URL = os.environ.get("BRIDGE_URL", "").rstrip("/")
BRIDGE_TOKEN = os.environ.get("BRIDGE_TOKEN", "")

COORD = {"type": "number", "minimum": 0.0, "maximum": 1.0,
         "description": "Normalized coordinate 0.0-1.0 (0,0 = top-left)."}

TOOLS = [
    {"name": "device_info",
     "description": "Phone model, manufacturer, Android version, battery %, charging state.",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "files_list",
     "description": "List files in the approved folder only.",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "files_read",
     "description": "Read a text file from the approved folder (1MB limit, traversal blocked).",
     "inputSchema": {"type": "object",
                     "properties": {"name": {"type": "string"}},
                     "required": ["name"]}},
    {"name": "apps_list",
     "description": "List launchable apps on the phone (name + package).",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "apps_open",
     "description": "Launch an app by package name, e.g. com.instagram.android. "
                    "Use apps_list first; never guess package names.",
     "inputSchema": {"type": "object",
                     "properties": {"package": {"type": "string"}},
                     "required": ["package"]}},
    {"name": "screen_size",
     "description": "Screen width/height in px, density, accessibility status.",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "screen_frame",
     "description": "PREFERRED way to see the phone: latest live frame from screen "
                    "sharing (app v0.5+), returned immediately as an image with "
                    "ageMs/fps metadata. No ~1/second rate limit. Requires the "
                    "Screen Sharing toggle ON in the app (user approves Android's "
                    "consent dialog each session). ALWAYS look before tapping; "
                    "never tap blind. If this returns 403, sharing is off: ask "
                    "the user to enable it, or fall back to screen_screenshot.",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "screen_screenshot",
     "description": "FALLBACK only, when screen sharing is off: JPEG screenshot "
                    "via accessibility. Rate-limited to ~1/second, so prefer "
                    "screen_frame whenever sharing is live. Secure/banking "
                    "screens return blank.",
     "inputSchema": {"type": "object",
                     "properties": {"maxWidth": {"type": "integer",
                                                 "minimum": 160, "maximum": 1440}}}},
    {"name": "screen_cursor_move",
     "description": "Brief pulse at (x,y) only. There is NO cursor arrow (app "
                    "v0.6+): a rainbow border around the screen edges shows the "
                    "user that AI control is active, and only taps/swipes show.",
     "inputSchema": {"type": "object",
                     "properties": {"x": COORD, "y": COORD},
                     "required": ["x", "y"]}},
    {"name": "screen_tap",
     "description": "Tap (x,y) immediately; a ripple ring shows the user where "
                    "it landed. Look with screen_frame first, verify after.",
     "inputSchema": {"type": "object",
                     "properties": {"x": COORD, "y": COORD},
                     "required": ["x", "y"]}},
    {"name": "screen_long_press",
     "description": "Long-press at (x,y).",
     "inputSchema": {"type": "object",
                     "properties": {"x": COORD, "y": COORD,
                                    "durationMs": {"type": "integer", "default": 600}},
                     "required": ["x", "y"]}},
    {"name": "screen_swipe",
     "description": "Swipe from (x1,y1) to (x2,y2); fading dots show the path. "
                    "Scroll up = swipe from y 0.8 to y 0.3.",
     "inputSchema": {"type": "object",
                     "properties": {"x1": COORD, "y1": COORD, "x2": COORD, "y2": COORD,
                                    "durationMs": {"type": "integer", "default": 400}},
                     "required": ["x1", "y1", "x2", "y2"]}},
    {"name": "screen_back",
     "description": "Press the system Back button.",
     "inputSchema": {"type": "object", "properties": {}}},
    {"name": "screen_home",
     "description": "Press the system Home button.",
     "inputSchema": {"type": "object", "properties": {}}},
]

# MCP tool names use underscores; the bridge API uses dots.
BRIDGE_NAME = {t["name"]: t["name"].replace("_", ".", 1) for t in TOOLS}


def call_bridge(tool, arguments):
    if not BRIDGE_URL or not BRIDGE_TOKEN:
        raise RuntimeError(
            "BRIDGE_URL / BRIDGE_TOKEN not set. Set them in the MCP client "
            "config (see README.md). BRIDGE_URL is the phone address, e.g. "
            "http://100.x.x.x:8765; BRIDGE_TOKEN is the pairing code in the app.")
    body = json.dumps({"name": BRIDGE_NAME[tool],
                       "arguments": arguments or {}}).encode()
    req = urllib.request.Request(
        BRIDGE_URL + "/tools/call", data=body, method="POST",
        headers={"Content-Type": "application/json",
                 "X-Bridge-Token": BRIDGE_TOKEN})
    try:
        with urllib.request.urlopen(req, timeout=20) as resp:
            return json.loads(resp.read().decode())
    except urllib.error.HTTPError as e:
        detail = e.read().decode(errors="replace")[:500]
        if e.code == 401:
            raise RuntimeError("401: pairing code wrong or regenerated. "
                               "Ask the user for the current code in the app.")
        if e.code == 403:
            raise RuntimeError("403: that permission toggle is OFF in the app. "
                               "Stop and ask the user to enable it. " + detail)
        raise RuntimeError(f"Bridge returned HTTP {e.code}: {detail}")
    except urllib.error.URLError as e:
        raise RuntimeError(
            f"Cannot reach the phone at {BRIDGE_URL} ({e.reason}). Check: bridge "
            "is Started in the app, phone is on the same Wi-Fi / Tailscale is "
            "connected, and the IP is current.")


def tool_result(tool, arguments):
    payload = call_bridge(tool, arguments)
    result = payload.get("result", payload)
    # Frames/screenshots go back as real MCP image content so the model can
    # see them, plus a text line with freshness metadata when available.
    if tool in ("screen_frame", "screen_screenshot") \
            and isinstance(result, dict) and result.get("base64"):
        content = [{"type": "image", "data": result["base64"],
                    "mimeType": "image/jpeg"}]
        meta = {k: result[k] for k in ("width", "height", "ageMs", "fps")
                if k in result}
        if meta:
            content.append({"type": "text",
                            "text": "frame metadata: " + json.dumps(meta)})
        return {"content": content}
    return {"content": [{"type": "text",
                         "text": json.dumps(result, indent=2, ensure_ascii=False)}]}


def handle(msg):
    method = msg.get("method", "")
    msg_id = msg.get("id")
    params = msg.get("params") or {}

    if method == "initialize":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {
            "protocolVersion": params.get("protocolVersion", "2024-11-05"),
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "universal-bridge", "version": "0.2.0"},
            "instructions": (
                "You control the user's Android phone through Universal Bridge "
                "(app v0.6+). There is no cursor arrow: a rainbow border around "
                "the screen edges shows the user AI control is active, taps show "
                "as a ripple, and the user can disconnect any time; every call "
                "is logged. To see the screen, ALWAYS prefer screen_frame (live "
                "screen sharing, no rate limit); use screen_screenshot only as "
                "a fallback when sharing is off (~1/second limit). Look before "
                "every tap, never tap blind, wait briefly after each action, "
                "then look again to verify. Never send messages, post, comment, "
                "like, follow, buy or delete anything unless the user explicitly "
                "asked in this conversation. Never open banking/payment/password "
                "screens; if one appears, stop. If unsure what a tap will do, "
                "look and ask the user.")}}
    if method == "tools/list":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {"tools": TOOLS}}
    if method == "tools/call":
        name = params.get("name", "")
        if name not in BRIDGE_NAME:
            return {"jsonrpc": "2.0", "id": msg_id,
                    "error": {"code": -32602, "message": f"Unknown tool: {name}"}}
        try:
            return {"jsonrpc": "2.0", "id": msg_id,
                    "result": tool_result(name, params.get("arguments"))}
        except Exception as e:  # surfaced to the model as a tool error
            return {"jsonrpc": "2.0", "id": msg_id,
                    "result": {"content": [{"type": "text", "text": str(e)}],
                               "isError": True}}
    if method == "ping":
        return {"jsonrpc": "2.0", "id": msg_id, "result": {}}
    if msg_id is None:  # notification, e.g. notifications/initialized
        return None
    return {"jsonrpc": "2.0", "id": msg_id,
            "error": {"code": -32601, "message": f"Method not found: {method}"}}


def main():
    for line in sys.stdin:
        line = line.strip()
        if not line:
            continue
        try:
            response = handle(json.loads(line))
        except Exception as e:
            response = {"jsonrpc": "2.0", "id": None,
                        "error": {"code": -32700, "message": str(e)}}
        if response is not None:
            sys.stdout.write(json.dumps(response) + "\n")
            sys.stdout.flush()


if __name__ == "__main__":
    main()

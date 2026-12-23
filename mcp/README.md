# Universal Bridge — MCP Server (free, zero dependencies)

Ye wrapper phone wali **Universal Bridge** app (v0.6+) ko standard **MCP
(Model Context Protocol)** mein badal deta hai, taake **Cursor, Claude
Desktop** aur doosre MCP clients phone ke tools seedha use kar saken —
**live screen frame**, tap ripple, swipe, files, apps, sab (kul **14
tools**). Koi paid cheez nahi: Python ki standard library hi use hoti hai,
kuch install nahi karna.

**v0.2 update (app v0.6 ke saath):** naya `screen_frame` tool — live screen
sharing se taaza frame foran, screenshot wali 1-second limit ke baghair.
AI ko instructions mein kaha gaya hai ke hamesha pehle `screen_frame` use
kare, `screen_screenshot` sirf fallback hai. Cursor arrow khatam hai;
rainbow border dikhata hai ke AI control active hai, sirf tap ka ripple
nazar aata hai.

ChatGPT ke liye note: ChatGPT local MCP server seedha connect nahi karta;
us ke liye public HTTPS relay + aam tor par ChatGPT Plus chahiye. Ye
wrapper Cursor/Claude ke liye hai, jo bilkul free connect hote hain.

## Pehle phone tayyar karein
1. Universal Bridge app kholein, **Start Bridge** dabayein.
2. Permissions ON karein jo chahiyein: **Screen Control** (rainbow border,
   tap/swipe) aur **Screen Sharing** (live frame ke liye — ON karne par
   Android ka consent dialog aayega, **Entire screen → Start**; dashboard
   par "● Screen sharing LIVE" aa jaye).
3. Pairing code note karein (purana code kahin share ho gaya ho to
   **Regenerate** kar lein).
4. Phone ka address: Tailscale app mein `100.x.x.x` wala IP (PC kahin bhi
   ho, chalega), ya same Wi-Fi par app mein dikhne wala `192.168.x.x` IP.

## PC par pehle connection test karein
PC par bhi Tailscale install karke wohi account se login karein, phir:

```
curl.exe http://100.x.x.x:8765/tools -H "X-Bridge-Token: <pairing-code>"
```

Windows PowerShell mein `curl` ki jagah **`curl.exe`** likhein — PowerShell
ka `curl` ek doosra command hai aur header is tarah nahi leta. Tools ki
list (14 tools, `screen.frame` समेत) aa jaye to connection tayyar hai.
401 aaye to pairing code ghalat hai; jawab hi na aaye to bridge/Tailscale
check karein.

## Cursor mein connect karein
Cursor Settings → MCP → Add new MCP server, ya `~/.cursor/mcp.json` mein:

```json
{
  "mcpServers": {
    "universal-bridge": {
      "command": "python3",
      "args": ["/path/to/universal_bridge_mcp.py"],
      "env": {
        "BRIDGE_URL": "http://100.x.x.x:8765",
        "BRIDGE_TOKEN": "<pairing-code>"
      }
    }
  }
}
```

Windows par `python3` ki jagah `python` likhein aur path apna wala dein,
masalan `C:\\Users\\you\\universal-bridge\\mcp\\universal_bridge_mcp.py`.

## Claude Desktop mein connect karein
Settings → Developer → Edit Config (`claude_desktop_config.json`) mein
wahi `mcpServers` wala block lagayein, phir Claude Desktop restart karein.

## Test
Client mein likhein: *"Universal Bridge se device_info aur screen_frame
call karke batao phone par kya dikh raha hai."*
Live frame asal image ki surat mein model ko milta hai (saath mein frame
kitni purani hai, `ageMs` mein), taake woh dekh kar sahi jagah tap kar
sake. Agar `screen_frame` par 403 aaye to phone par Screen Sharing ON
nahi hai — woh ON karke consent dein, ya fallback `screen_screenshot`
use hoga (slow, 1/second limit).

## Security
- Pairing code sirf config file mein rehta hai, code mein hard-code nahi.
- Har permission phone ki app se control hoti hai: toggle OFF = tool band
  (403). Screen Control band karte hi rainbow border gayab; Emergency
  Disconnect stream समेत sab foran band kar deta hai.
- Har call phone ke activity log mein record hoti hai.
- Server ki instructions mein safety rules shamil hain: dekhe baghair tap
  nahi, bina ijazat message/post/buy/delete nahi, banking screens par
  rukna hai.

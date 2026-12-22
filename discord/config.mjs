import { readFileSync, writeFileSync, existsSync, chmodSync } from "node:fs";
import { randomBytes } from "node:crypto";
import { homedir } from "node:os";
import { join } from "node:path";

export const HOME = process.env.JARVIS_HOME || join(homedir(), ".jarvis3");
export const CONFIG_FILE = join(HOME, "discord.json");

/** Der Bot-Token steht nur in ~/.jarvis3/discord.json (Rechte 600) oder in DISCORD_TOKEN, nie im Repo und nie im Log. */
export function loadConfig() {
  const file = existsSync(CONFIG_FILE) ? JSON.parse(readFileSync(CONFIG_FILE, "utf8")) : {};
  const token = process.env.DISCORD_TOKEN || file.token || "";
  // Die Anwendungs-ID steht im ersten Teil des Bot-Tokens (Base64).
  let clientId = file.clientId || "";
  if (!clientId && token) { try { clientId = Buffer.from(token.split(".")[0], "base64").toString("utf8"); } catch { /* */ } }
  // Geheimer Pfad für die Activity: die Seite ist über den Tunnel öffentlich erreichbar, die Untertitel sollen es nicht sein.
  let activitySecret = file.activitySecret || "";
  if (!activitySecret && existsSync(CONFIG_FILE)) {
    activitySecret = randomBytes(12).toString("hex");
    try { writeFileSync(CONFIG_FILE, JSON.stringify({ ...file, activitySecret }, null, 1)); chmodSync(CONFIG_FILE, 0o600); } catch { /* */ }
  }
  return {
    clientId, activitySecret, clientSecret: process.env.DISCORD_CLIENT_SECRET || file.clientSecret || "",
    whisperFastUrl: process.env.JARVIS_DISCORD_WHISPER_FAST_URL || file.whisperFastUrl || "http://127.0.0.1:7793",
    whisperUrl: process.env.JARVIS_DISCORD_WHISPER_URL || file.whisperUrl || "http://127.0.0.1:7792",
    token,
    guildId: process.env.DISCORD_GUILD_ID || file.guildId || "",
    channel: process.env.DISCORD_CHANNEL || file.channel || "Musik",
    daemon: process.env.JARVIS_DAEMON || file.daemon || "ws://127.0.0.1:7777/ui",
    voiceService: process.env.JARVIS_DISCORD_VOICE_URL || file.voiceService || "http://127.0.0.1:7791",
    overlayPort: Number(process.env.JARVIS_DISCORD_OVERLAY_PORT || file.overlayPort || 7790),
    allowedUsers: String(process.env.DISCORD_ALLOWED_USERS || (file.allowedUsers ?? []).join(",")).split(",").map((x) => x.trim()).filter(Boolean),
    activeSeconds: Number(file.activeSeconds ?? 0),
  };
}

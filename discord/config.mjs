import { readFileSync, existsSync } from "node:fs";
import { homedir } from "node:os";
import { join } from "node:path";

export const HOME = process.env.JARVIS_HOME || join(homedir(), ".jarvis3");
export const CONFIG_FILE = join(HOME, "discord.json");

/** Der Bot-Token steht nur in ~/.jarvis3/discord.json (Rechte 600) oder in DISCORD_TOKEN, nie im Repo und nie im Log. */
export function loadConfig() {
  const file = existsSync(CONFIG_FILE) ? JSON.parse(readFileSync(CONFIG_FILE, "utf8")) : {};
  return {
    token: process.env.DISCORD_TOKEN || file.token || "",
    guildId: process.env.DISCORD_GUILD_ID || file.guildId || "",
    channel: process.env.DISCORD_CHANNEL || file.channel || "Musik",
    daemon: process.env.JARVIS_DAEMON || file.daemon || "ws://127.0.0.1:7777/ui",
    voiceService: process.env.JARVIS_DISCORD_VOICE_URL || file.voiceService || "http://127.0.0.1:7791",
    overlayPort: Number(process.env.JARVIS_DISCORD_OVERLAY_PORT || file.overlayPort || 7790),
    allowedUsers: String(process.env.DISCORD_ALLOWED_USERS || (file.allowedUsers ?? []).join(",")).split(",").map((x) => x.trim()).filter(Boolean),
    activeSeconds: Number(file.activeSeconds || 25),
  };
}

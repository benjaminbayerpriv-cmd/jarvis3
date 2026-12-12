// Legt die Soundboard-Sounds (Mute Toggle, Chat beenden, …) auf dem Discord-Server an. Die Sprachclips erzeugt der Sprachdienst.
// Aufruf: node setup-sounds.mjs   (Bot-Token in ~/.jarvis3/discord.json, Sprachdienst läuft, Bot hat "Expressions erstellen")
import { execFileSync } from "node:child_process";
import { writeFileSync, readFileSync, mkdtempSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { loadConfig } from "./config.mjs";
import { SOUNDS } from "./sounds.mjs";

const cfg = loadConfig();
if (!cfg.token) { console.error("Kein Bot-Token."); process.exit(2); }
const api = async (method, path, body) => {
  const r = await fetch(`https://discord.com/api/v10${path}`, { method, headers: { Authorization: `Bot ${cfg.token}`, "Content-Type": "application/json" }, body: body && JSON.stringify(body) });
  const text = await r.text(); if (!r.ok) throw new Error(`${method} ${path}: ${r.status} ${text.slice(0, 300)}`);
  return text ? JSON.parse(text) : {};
};
const guildId = cfg.guildId || (await api("GET", "/users/@me/guilds"))[0]?.id;
if (!guildId) { console.error("Der Bot ist auf keinem Server."); process.exit(1); }
const have = new Set(((await api("GET", `/guilds/${guildId}/soundboard-sounds`)).items ?? []).map((s) => s.name.toLowerCase()));
const dir = mkdtempSync(join(tmpdir(), "jarvis-sounds-"));
for (const s of SOUNDS) {
  if (have.has(s.name.toLowerCase())) { console.log("vorhanden:", s.name); continue; }
  const pcm = Buffer.from(await (await fetch(`${cfg.voiceService}/tts`, { method: "POST", body: JSON.stringify({ text: s.say }) })).arrayBuffer());
  const raw = join(dir, "x.raw"), mp3 = join(dir, "x.mp3"); writeFileSync(raw, pcm);
  execFileSync("ffmpeg", ["-y", "-loglevel", "error", "-f", "s16le", "-ar", "48000", "-ac", "1", "-i", raw, "-t", "4.5", "-b:a", "96k", mp3]);
  const sound = `data:audio/mpeg;base64,${readFileSync(mp3).toString("base64")}`;
  await api("POST", `/guilds/${guildId}/soundboard-sounds`, { name: s.name, sound, volume: 1, emoji_name: s.emoji });
  console.log("angelegt:", s.name);
}

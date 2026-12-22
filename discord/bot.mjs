// Jarvis im Discord-Sprachkanal: hört zu, wartet auf "Hey Jarvis", antwortet per Stimme, beobachtet das Soundboard.
import { Client, GatewayIntentBits, ChannelType, Events } from "discord.js";
import {
  joinVoiceChannel, createAudioPlayer, createAudioResource, StreamType, EndBehaviorType, VoiceConnectionStatus, entersState,
  AudioPlayerStatus, NoSubscriberBehavior,
} from "@discordjs/voice";
import opus from "@discordjs/opus";
const { OpusEncoder } = opus;
import { Readable } from "node:stream";
import { loadConfig } from "./config.mjs";
import { Wake, worthAnswering } from "./wake.mjs";
import { parseBackendCommand, nextBackend } from "./backend.mjs";
import { SOUNDS, actionFor } from "./sounds.mjs";
import { JarvisClient } from "./jarvis-client.mjs";
import { startOverlay } from "./overlay-server.mjs";
import { stereo48ToMono16, mono48ToStereo, rms16, splitSentences, wav16 } from "./pcm.mjs";
import { wakeWord } from "./wake.mjs";

const cfg = loadConfig();
const log = (...a) => console.log(new Date().toISOString().slice(11, 19), ...a);
if (!cfg.token) { console.error("Kein Bot-Token. Lege ~/.jarvis3/discord.json mit {\"token\": \"…\"} an (siehe discord/README.md)."); process.exit(2); }

// ---------- Zustand und Overlay ----------
const wake = new Wake({ activeMs: cfg.activeSeconds * 1000 });
const view = { type: "state", state: "sleeping", caption: "", kind: "idle", muted: false, backend: "", level: 0, sounds: SOUNDS, flash: null, user: "" };
const allowedList = () => (cfg.allowedUsers.length ? cfg.allowedUsers : [guild?.ownerId]).filter(Boolean);
const overlay = startOverlay(cfg.overlayPort, () => view, { secret: cfg.activitySecret, clientId: cfg.clientId, clientSecret: cfg.clientSecret, allowedIds: allowedList, log });
// Die Original-Oberfläche (Activity) bekommt dieselben Ereignisse wie vom Sprach-Sidecar des Desktops.
const ui = (event, extra = {}) => overlay.toUi({ type: "speech", event, ...extra });
let uiLevel = 0;
let micLevelAt = 0;
let flashTimer;
function push(patch = {}) {
  Object.assign(view, patch);
  if (!view.muted && wake.awake && view.state === "sleeping") view.state = "listening";
  if (!wake.awake && !view.muted && view.state === "listening") view.state = "sleeping";
  overlay.broadcast(view);
}
function flash(sound, who) {
  clearTimeout(flashTimer);
  push({ flash: { name: sound.name, action: sound.action, label: sound.label, who } });
  flashTimer = setTimeout(() => push({ flash: null }), 4000);
}

// ---------- Jarvis, Sprache ----------
const jarvis = new JarvisClient(cfg.daemon, log);
const voiceUrl = cfg.voiceService;
jarvis.onBackend = () => push({ backend: jarvis.activeLabel });
let whisperOk = true;
async function stt(pcm16k, fast = false) {
  if (whisperOk) {     // whisper.cpp (Metal) ist deutlich schneller als der CPU-Weg im Sprachdienst
    try {
      const form = new FormData();
      form.append("file", new Blob([wav16(pcm16k)], { type: "audio/wav" }), "a.wav");
      form.append("response_format", "json"); form.append("language", "de"); form.append("temperature", "0");
      form.append("prompt", "Hey Jarvis. Jarvis, Discord, Claude, GitHub, Soundboard.");
      const w = await fetch(`${fast ? cfg.whisperFastUrl : cfg.whisperUrl}/inference`, { method: "POST", body: form, signal: AbortSignal.timeout(15000) });
      if (w.ok) return String((await w.json()).text ?? "").replace(/\[[^\]]*\]/g, "").trim();
    } catch { whisperOk = false; log("whisper-server nicht erreichbar, nutze den Sprachdienst"); setTimeout(() => { whisperOk = true; }, 30000); }
  }
  const r = await fetch(`${voiceUrl}/stt`, { method: "POST", body: pcm16k });
  if (!r.ok) throw new Error(`STT ${r.status}`);
  return String((await r.json()).text ?? "").trim();
}
async function tts(text) {
  const r = await fetch(`${voiceUrl}/tts`, { method: "POST", body: JSON.stringify({ text }) });
  if (!r.ok) throw new Error(`TTS ${r.status}`);
  return Buffer.from(await r.arrayBuffer());      // int16 mono 48 kHz
}

const player = createAudioPlayer({ behaviors: { noSubscriber: NoSubscriberBehavior.Play } });
let speakEpoch = 0, queue = [], playing = false, levelTimer = null, uiSpeaking = false;
const endUiSpeaking = () => { if (uiSpeaking) { uiSpeaking = false; ui("say_end"); ui("level", { mic: 0, out: 0 }); } };
function stopSpeaking() {
  speakEpoch++; queue = []; player.stop(true); clearInterval(levelTimer); endUiSpeaking();
  if (view.state === "speaking") push({ state: wake.awake ? "listening" : "sleeping", level: 0 });
}
async function playLoop(epoch) {
  if (playing) return; playing = true;
  try {
    while (queue.length && epoch === speakEpoch) {
      const item = queue.shift(), pcm = await item.p.catch(() => null);
      if (!pcm || !pcm.length || epoch !== speakEpoch) continue;
      if (!uiSpeaking) { uiSpeaking = true; ui("say_start"); }
      overlay.toUi({ type: "spoken", text: item.text });
      const start = Date.now();
      clearInterval(levelTimer);
      levelTimer = setInterval(() => {                       // Pegel passend zur Wiedergabe für den Leuchteffekt
        const at = Math.floor(((Date.now() - start) / 1000) * 96000 / 2) * 2;
        const lv = Math.min(1, rms16(pcm, at, at + 3840) * 4);
        push({ level: lv }); ui("level", { mic: 0, out: lv });
      }, 60);
      push({ state: "speaking" });
      player.play(createAudioResource(Readable.from([mono48ToStereo(pcm)]), { inputType: StreamType.Raw }));
      await entersState(player, AudioPlayerStatus.Playing, 5000).catch(() => {});
      await entersState(player, AudioPlayerStatus.Idle, 120000).catch(() => {});
      clearInterval(levelTimer);
    }
  } finally {
    playing = false; clearInterval(levelTimer); if (epoch === speakEpoch) endUiSpeaking();
    if (epoch === speakEpoch) { wake.active && wake.extend(); push({ state: wake.awake ? "listening" : "sleeping", level: 0 }); }
    else if (queue.length) playLoop(speakEpoch);
  }
}
function say(text) { queue.push({ text, p: tts(text) }); playLoop(speakEpoch); }

let askEpoch = 0;
async function ask(text) {
  const mine = ++askEpoch;
  stopSpeaking(); jarvis.stop();
  push({ state: "thinking", caption: text, kind: "user", user: text });
  let rest = "", shown = "", first = true;
  const out = (sentences) => { for (const s of sentences) say(s); };
  try {
    await jarvis.ask(text, (delta) => {
      if (mine !== askEpoch) return;
      shown += delta; rest += delta;
      const r = splitSentences(rest); rest = r.rest; out(r.sentences);
      if (first && shown.trim()) { first = false; push({ kind: "jarvis" }); }
      push({ caption: shown.slice(-280), kind: "jarvis" });
    });
    if (mine !== askEpoch) return;
    log(`Jarvis: ${shown.slice(0, 200)}`);
    out(splitSentences(rest, true).sentences);
    if (!shown.trim()) say("Dazu habe ich keine Antwort bekommen.");
  } catch (e) {
    if (mine !== askEpoch) return;
    log("Jarvis-Fehler:", e.message); push({ caption: "Jarvis ist gerade nicht erreichbar.", kind: "jarvis", state: wake.awake ? "listening" : "sleeping" });
    say("Ich komme gerade nicht an Jarvis heran.");
  }
}

// ---------- Backend wechseln ----------
function switchBackend(id) {
  const b = jarvis.backends[id];
  if (!b) { say("Das Backend kenne ich nicht."); return; }
  if (b.status !== "ready") { say(`${b.label} ist nicht bereit.`); return; }
  if (id === jarvis.active) { say(`Ich nutze schon ${b.label}.`); return; }
  askEpoch++; stopSpeaking();
  if (!jarvis.setBackend(id)) { say("Ich komme gerade nicht an Jarvis heran."); return; }
  push({ backend: b.label, caption: `Backend: ${b.label}`, kind: "idle" }); wake.arm();
  log(`Backend: ${b.label}`); say(`Jetzt mit ${b.label}. Neues Gespräch.`);
}

// ---------- Original-Oberfläche in der Activity ----------
function setMuted(m) {
  wake.muted = m; if (m) { stopSpeaking(); jarvis.stop(); }
  push({ muted: m, state: m ? "muted" : (wake.awake ? "listening" : "sleeping"), caption: m ? "Stumm – ich höre nicht zu" : "", kind: "idle" });
  if (m) ui("level", { mic: 0, out: 0 });
}
overlay.onVoice = (mode) => {
  if (mode === "muted") setMuted(true);
  else if (mode === "live") { if (wake.muted) setMuted(false); ui("speech_start"); ui("level", { mic: 0.05, out: 0 }); }
};
overlay.onClientMessage = (m) => { if (m.type === "stop") { askEpoch++; stopSpeaking(); jarvis.stop(); } };

// ---------- Aktionen (Soundboard und Sprache) ----------
function runAction(a, who = "") {
  switch (a) {
    case "mute": {
      wake.muted = !wake.muted; stopSpeaking(); jarvis.stop(); push({ muted: wake.muted, state: wake.muted ? "muted" : (wake.awake ? "listening" : "sleeping"), caption: wake.muted ? "Stumm – ich höre nicht zu" : "", kind: "idle" });
      if (!wake.muted) say("Ich höre wieder zu."); break;
    }
    case "end": askEpoch++; stopSpeaking(); jarvis.stop(); wake.end(); push({ state: "sleeping", caption: "", kind: "idle" }); say("Gespräch beendet. Sag Hey Jarvis, wenn du mich brauchst."); break;
    case "interrupt": askEpoch++; stopSpeaking(); jarvis.stop(); push({ state: wake.awake ? "listening" : "sleeping", caption: "", kind: "idle" }); break;
    case "new": askEpoch++; stopSpeaking(); jarvis.newChat(); wake.arm(); push({ state: "listening", caption: "Neues Gespräch", kind: "idle" }); say("Neues Gespräch. Ich höre zu."); break;
    case "backend": { const n = nextBackend(jarvis.active, jarvis.backends); if (n) switchBackend(n); else say("Es ist kein weiteres Backend bereit."); break; }
    case "wake": wake.muted = false; wake.extend(); wake.arm(); push({ muted: false, state: "listening", caption: "", kind: "idle" }); say("Ja?"); break;
  }
}

// ---------- Sprachkanal ----------
const client = new Client({ intents: [GatewayIntentBits.Guilds, GatewayIntentBits.GuildVoiceStates, GatewayIntentBits.GuildExpressions] });
const decoders = new Map();
const busyUsers = new Set(), warned = new Set();
let connection, guild;

async function onUtterance(userId, pcm) {
  if (wake.muted && !pcm.length) return;
  const user = await client.users.fetch(userId).catch(() => null);
  if (user?.bot) return;
  // Jarvis darf den Rechner bedienen: nur erlaubte Nutzer (Standard: Serverbesitzer) dürfen ihn ansprechen.
  const allowed = cfg.allowedUsers.length ? cfg.allowedUsers : [guild?.ownerId];
  if (!allowed.includes(userId)) { if (!warned.has(userId)) { warned.add(userId); log(`Ignoriere ${user?.username ?? userId} (${userId}): nicht in allowedUsers`); } return; }
  let text;
  const t0 = Date.now();
  try { text = await stt(pcm); } catch (e) { log("Erkennung fehlgeschlagen:", e.message); return; }
  log(`Erkennung ${Date.now() - t0} ms für ${(pcm.length / 32000).toFixed(1)} s Audio`);
  if (!text) return;
  log(`${user?.username ?? userId}: ${text}`);
  const r = wake.hear(text);
  if (r.woke || r.ask) ui("final", { text });
  if (r.woke && !r.ask) { push({ state: "listening", caption: "Ja?", kind: "idle" }); stopSpeaking(); say("Ja?"); return; }
  const cmd = r.ask ? parseBackendCommand(r.ask) : null;
  if (cmd?.query) { say(`Ich nutze ${jarvis.activeLabel || "ein unbekanntes Backend"}.`); return; }
  if (cmd?.next) { runAction("backend", ""); return; }
  if (cmd?.backend) { switchBackend(cmd.backend); return; }
  if (r.ask) ask(r.ask);
  else if (!wake.awake && !wake.muted) push({ user: text });
}

// Weckwort gehört: sofort leuchten und zuhören, noch bevor der Satz zu Ende ist.
function onWakeHeard() {
  log("Weckwort erkannt");
  stopSpeaking(); wake.arm();
  push({ state: "listening", caption: "Ich höre zu …", kind: "idle" });
  ui("speech_start"); ui("partial", { text: "" });
  let k = 0; const t = setInterval(() => { ui("level", { mic: Math.max(0.25, 0.95 - k * 0.07), out: 0 }); if (++k > 12) clearInterval(t); }, 50);
}
function listen(conn) {
  conn.receiver.speaking.on("start", (userId) => {
    if (busyUsers.has(userId) || userId === client.user.id) return;
    busyUsers.add(userId);
    const mine = allowedList().includes(userId);
    const opus = conn.receiver.subscribe(userId, { end: { behavior: EndBehaviorType.AfterSilence, duration: 650 } });
    let dec = decoders.get(userId); if (!dec) decoders.set(userId, dec = new OpusEncoder(48000, 2));
    const chunks = [];
    let early = false, inflight = false, lastCheck = 0, lastLevel = 0;
    if (mine && !wake.muted) ui("speech_start");
    opus.on("data", (packet) => {
      let frame; try { frame = dec.decode(packet); chunks.push(frame); } catch { return; }   // beschädigtes Paket
      if (chunks.length > 1500) { opus.destroy(); return; }
      if (!mine || wake.muted) return;
      const now = Date.now();
      if (now - lastLevel > 60) { lastLevel = now; const lv = Math.min(1, rms16(frame) * 4); ui("level", { mic: wake.awake || early ? lv : lv * 0.2, out: 0 }); }
      if (!wake.awake && !early && !inflight && now - lastCheck > 450 && chunks.length > 45) {   // ab ca. 0,9 s alle 0,45 s nach dem Weckwort suchen
        lastCheck = now; inflight = true;
        const pcm = stereo48ToMono16(Buffer.concat(chunks));
        stt(pcm.subarray(Math.max(0, pcm.length - 16000 * 2 * 4)), true)
          .then((t) => { if (!early && !wake.awake && wakeWord(t)) { early = true; onWakeHeard(); } })
          .catch(() => {}).finally(() => { inflight = false; });
      }
    });
    opus.on("end", () => {
      busyUsers.delete(userId);
      const pcm = stereo48ToMono16(Buffer.concat(chunks));
      if (pcm.length < 16000 * 2 * 0.5 || rms16(pcm) < 0.004) return;   // unter 0,5 s oder fast still
      onUtterance(userId, pcm);
    });
    opus.on("error", () => busyUsers.delete(userId));
  });
}

async function join() {
  guild = cfg.guildId ? await client.guilds.fetch(cfg.guildId) : client.guilds.cache.first();
  if (!guild) throw new Error("Der Bot ist auf keinem Server. Lade ihn mit dem Einladungslink ein.");
  await guild.channels.fetch();
  const want = cfg.channel.toLowerCase();
  const channel = guild.channels.cache.find((c) => (c.type === ChannelType.GuildVoice || c.type === ChannelType.GuildStageVoice) && c.name.toLowerCase().includes(want));
  if (!channel) throw new Error(`Sprachkanal "${cfg.channel}" nicht gefunden`);
  connection = joinVoiceChannel({ channelId: channel.id, guildId: guild.id, adapterCreator: guild.voiceAdapterCreator, selfDeaf: false, selfMute: false });
  await entersState(connection, VoiceConnectionStatus.Ready, 30000);
  connection.subscribe(player);
  listen(connection);
  connection.on(VoiceConnectionStatus.Disconnected, async () => {
    try { await Promise.race([entersState(connection, VoiceConnectionStatus.Signalling, 5000), entersState(connection, VoiceConnectionStatus.Connecting, 5000)]); }
    catch { connection.destroy(); log("Verbindung verloren, trete neu bei …"); setTimeout(() => join().catch((e) => log(e.message)), 3000); }
  });
  log(`Im Sprachkanal "${channel.name}" (${guild.name}). Sag "Hey Jarvis".`);
}

// ---------- Soundboard beobachten ----------
const soundNames = new Map();
async function refreshSounds() {
  try {
    const res = await client.rest.get(`/guilds/${guild.id}/soundboard-sounds`);
    for (const s of res.items ?? res) soundNames.set(String(s.sound_id), s.name);
  } catch (e) { log("Soundboard-Liste nicht lesbar:", e.message); }
}
client.on(Events.Raw ?? "raw", async (p) => {
  if (p.t !== "VOICE_CHANNEL_EFFECT_SEND" || !p.d?.sound_id) return;
  const id = String(p.d.sound_id);
  if (!soundNames.has(id)) { await refreshSounds(); if (!soundNames.has(id)) soundNames.set(id, ""); }
  const sound = actionFor(soundNames.get(id));
  const who = (await client.users.fetch(p.d.user_id).catch(() => null))?.username ?? "";
  if (sound) log(`Soundboard: ${sound.name} -> ${sound.action}`);
  if (sound) { flash(sound, who); runAction(sound.action, who); }
});

client.once(Events.ClientReady, async () => {
  log(`Eingeloggt als ${client.user.tag}`);
  await jarvis.connect();
  try { await join(); await refreshSounds(); push(); } catch (e) { console.error(e.message); process.exit(1); }
});
process.on("SIGINT", () => { jarvis.close(); connection?.destroy(); client.destroy(); overlay.close(); process.exit(0); });
client.login(cfg.token);
console.log(`Overlay: http://127.0.0.1:${cfg.overlayPort}/`);

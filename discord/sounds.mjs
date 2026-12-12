// Soundboard-Tasten: Name auf dem Discord-Soundboard -> Aktion im Bot. Die Overlay-Seite zeigt genau diese Zuordnung im Video.
export const SOUNDS = [
  { name: "Mute Toggle",   emoji: "🔇", action: "mute",      label: "Jarvis stumm / wieder zuhören", say: "Mute Toggle" },
  { name: "Chat beenden",  emoji: "👋", action: "end",       label: "Gespräch beenden",              say: "Chat beenden" },
  { name: "Jarvis stopp",  emoji: "✋", action: "interrupt", label: "Antwort unterbrechen",          say: "Jarvis stopp" },
  { name: "Neuer Chat",    emoji: "🆕", action: "new",       label: "Neues Gespräch beginnen",       say: "Neuer Chat" },
  { name: "Backend wechseln", emoji: "🔀", action: "backend", label: "Nächstes Backend (OpenCode, Hermes, Claude, Codex)", say: "Backend wechseln" },
  { name: "Hey Jarvis",    emoji: "🎙️", action: "wake",      label: "Jarvis aufwecken (ohne Sprechen)", say: "Hey Jarvis" },
];
const norm = (s) => String(s ?? "").toLowerCase().replace(/[^\p{L}\p{N}]+/gu, " ").trim();
export function actionFor(soundName) {
  const n = norm(soundName);
  return SOUNDS.find((s) => norm(s.name) === n) ?? null;
}

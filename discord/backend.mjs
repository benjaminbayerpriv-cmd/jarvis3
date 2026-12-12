// Backend-Wahl per Sprache: "Hey Jarvis, wechsel zu Claude" / "nächstes Backend" / "welches Backend".
export const BACKENDS = [
  { id: "opencode", re: /\bopen[\s-]?code\b/ },
  { id: "hermes", re: /\b(hermes|hermis|hermés)\b/ },
  { id: "claude", re: /\b(claude|klaut|clod|claud)\b/ },
  { id: "codex", re: /\b(codex|kodex|kodeks)\b/ },
];
const norm = (s) => String(s ?? "").toLowerCase().replace(/[^\p{L}\p{N}\s-]+/gu, " ").replace(/\s+/g, " ").trim();
const SWITCH = /\b(wechsel\w*|schalt\w*|nimm|nehm\w*|benutz\w*|verwend\w*|stell\w* um|umschalt\w*|switch\w*|wechseln)\b/;
/** Erkennt einen Backend-Befehl: {backend:id} | {next:true} | {query:true} | null. */
export function parseBackendCommand(text) {
  const t = norm(text);
  if (/\bwelches (backend|modell system|system)\b|\bwelches backend\b/.test(t)) return { query: true };
  const named = BACKENDS.find((b) => b.re.test(t));
  if (named && (SWITCH.test(t) || /\b(zu|auf)\s+(das\s+)?(backend\s+)?\w+/.test(t) && /\bbackend\b/.test(t))) return { backend: named.id };
  if (/\b(nächste\w*|anderes?|neues?|anderen)\s+backend\b|\bbackend\s+(wechsel\w*|umschalt\w*|ändern)\b|\bwechsel\w*\s+(das\s+|den\s+)?backend\b/.test(t)) return { next: true };
  return null;
}
/** Nächstes bereites Backend in fester Reihenfolge. backends: {id:{status,label}} */
export function nextBackend(active, backends) {
  const ids = BACKENDS.map((b) => b.id).filter((id) => backends?.[id]?.status === "ready");
  if (!ids.length) return null;
  const i = ids.indexOf(active);
  return ids[(i + 1) % ids.length];
}

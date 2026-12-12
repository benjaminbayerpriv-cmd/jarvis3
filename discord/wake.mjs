// Aktivierungswort "Hey Jarvis": erkennt es in einem Transkript (Whisper schreibt es oft anders) und liefert den Rest als Frage.
const GREET = "(?:hey|hay|hei|he|hi|hallo|hello|okay|ok|ey|na)";
const NAME = "(?:jarvis|jarwis|dscharwis|dscharvis|jarvies|jarvus|jarviss|charvis|scharvis|tscharvis|tschawis|tschavis|tschawies|chawis|garvis|jervis|jarvi)";
const HEY = new RegExp(`(?:^|[\\s,.!?;:-])${GREET}[\\s,.!?;:-]+${NAME}\\b[\\s,.!?;:-]*`, "i");
const BARE = new RegExp(`^[\\s,.!?;:-]*${NAME}\\b[\\s,.!?;:-]*`, "i");

/** @returns {{woke: boolean, rest: string}} woke = Aktivierungswort gehört; rest = was danach noch gesagt wurde */
export function wakeWord(text) {
  const t = String(text ?? "").trim();
  const m = t.match(HEY);
  if (m) return { woke: true, rest: t.slice(m.index + m[0].length).trim() };
  const b = t.match(BARE);   // auch "Jarvis, …" ganz am Anfang weckt (Whisper verschluckt das "Hey" oft)
  if (b) return { woke: true, rest: t.slice(b[0].length).trim() };
  return { woke: false, rest: t };
}

/** Im aktiven Gespräch genügt auch "Jarvis, …" am Anfang; Füllwörter und Geräusche zählen nicht als Frage. */
export function stripName(text) {
  const t = String(text ?? "").trim();
  const m = t.match(BARE);
  return m ? t.slice(m[0].length).trim() : t;
}

const NOISE = /^(?:[\s.,!?…-]*|(?:äh+m*|ähm|hm+|mhm|uh+|oh+|ah+|ja|nein|okay|ok|danke|tschüss|untertitel.*|vielen dank.*)[\s.,!?…-]*)$/i;
export function worthAnswering(text) {
  const t = String(text ?? "").trim();
  return t.length >= 3 && !NOISE.test(t) && /\p{L}{2,}/u.test(t);
}

/** Zustandsmaschine pro Sprachkanal: schlafend -> (Hey Jarvis) -> aktiv bis zur Stille oder "Chat beenden". */
export class Wake {
  constructor({ activeMs = 25000, now = () => Date.now() } = {}) { this.activeMs = activeMs; this.now = now; this.until = 0; this.muted = false; }
  get active() { return !this.muted && this.now() < this.until; }
  extend() { this.until = this.now() + this.activeMs; }
  end() { this.until = 0; }
  /** @returns {{ask: string|null, woke: boolean}} ask = Text, der an Jarvis geht (null: ignorieren) */
  hear(text) {
    if (this.muted) return { ask: null, woke: false };
    const w = wakeWord(text);
    if (w.woke) { this.extend(); return { ask: worthAnswering(w.rest) ? w.rest : null, woke: true }; }
    if (this.active) {
      const t = stripName(text);
      if (!worthAnswering(t)) return { ask: null, woke: false };
      this.extend();
      return { ask: t, woke: false };
    }
    return { ask: null, woke: false };
  }
}

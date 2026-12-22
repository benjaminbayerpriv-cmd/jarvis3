// PCM-Hilfen: Discord liefert 48 kHz Stereo (int16), die Erkennung will 16 kHz Mono, die Wiedergabe 48 kHz Stereo.
export function stereo48ToMono16(buf) {
  const frames = Math.floor(buf.length / 4), out = Buffer.alloc(Math.floor(frames / 3) * 2);
  for (let i = 0, o = 0; i + 2 < frames; i += 3, o += 2) {
    let sum = 0;
    for (let k = 0; k < 3; k++) sum += buf.readInt16LE((i + k) * 4) + buf.readInt16LE((i + k) * 4 + 2);
    out.writeInt16LE(Math.round(sum / 6), o);
  }
  return out;
}
export function mono48ToStereo(buf) {
  const n = Math.floor(buf.length / 2), out = Buffer.alloc(n * 4);
  for (let i = 0; i < n; i++) { const v = buf.readInt16LE(i * 2); out.writeInt16LE(v, i * 4); out.writeInt16LE(v, i * 4 + 2); }
  return out;
}
export function rms16(buf, from = 0, to = buf.length) {
  let sum = 0, n = 0;
  to = Math.min(to, buf.length);
  for (let i = Math.max(0, from); i + 1 < to; i += 2) { const v = buf.readInt16LE(i) / 32768; sum += v * v; n++; }
  return n ? Math.sqrt(sum / n) : 0;
}
/** Satzgrenzen für die Sprachausgabe im Strom: gibt fertige Sätze zurück und behält den Rest. */
export function splitSentences(buffer, final = false) {
  const out = []; let rest = buffer;
  for (;;) {
    const m = rest.match(/^([\s\S]{18,}?[.!?:])(\s+|$)/) ?? rest.match(/^([\s\S]{120,}?[,;])(\s+)/);
    if (!m || (!final && m[2] === "" && !/\s/.test(rest.slice(m[1].length)))) { if (!(m && final)) break; }
    out.push(m[1].trim()); rest = rest.slice(m[0].length);
  }
  if (final && rest.trim()) { out.push(rest.trim()); rest = ""; }
  return { sentences: out, rest };
}

/** WAV-Datei (16 kHz, mono, int16) aus rohen PCM-Daten, für whisper-server. */
export function wav16(pcm, rate = 16000) {
  const h = Buffer.alloc(44);
  h.write("RIFF", 0); h.writeUInt32LE(36 + pcm.length, 4); h.write("WAVEfmt ", 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22);
  h.writeUInt32LE(rate, 24); h.writeUInt32LE(rate * 2, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write("data", 36); h.writeUInt32LE(pcm.length, 40);
  return Buffer.concat([h, pcm]);
}

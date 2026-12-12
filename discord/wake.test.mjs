import test from "node:test";
import assert from "node:assert/strict";
import { wakeWord, worthAnswering, Wake, stripName } from "./wake.mjs";

test("Aktivierungswort in Varianten", () => {
  assert.deepEqual(wakeWord("Hey Jarvis, wie spät ist es?"), { woke: true, rest: "wie spät ist es?" });
  assert.deepEqual(wakeWord("hey jarvis"), { woke: true, rest: "" });
  assert.equal(wakeWord("Hallo Jarvis was geht").woke, true);
  assert.equal(wakeWord("Hey Dscharwis, mach Musik").rest, "mach Musik");
  assert.equal(wakeWord("Ich habe heute Jarvis gesehen").woke, false);
  assert.equal(wakeWord("Das ist ein Test").woke, false);
  assert.deepEqual(wakeWord("Jarvis, wer ist Einstein?"), { woke: true, rest: "wer ist Einstein?" });
  assert.equal(wakeWord("Na, was sagst du, Hey Jarvis erzähl einen Witz").rest, "erzähl einen Witz");
});
test("Geräusche sind keine Fragen", () => {
  for (const t of ["", "äh", "Hm.", "Untertitel der Amara.org-Community", "ja", "?"]) assert.equal(worthAnswering(t), false, t);
  assert.equal(worthAnswering("Wie wird das Wetter?"), true);
});
test("Zustandsmaschine: schlafen, wecken, aktiv, Ablauf", () => {
  let t = 0; const w = new Wake({ activeMs: 1000, now: () => t });
  assert.equal(w.hear("Wie wird das Wetter?").ask, null);          // schläft
  assert.deepEqual(w.hear("Hey Jarvis"), { ask: null, woke: true }); // nur geweckt
  t = 500; assert.equal(w.hear("Wie wird das Wetter morgen?").ask, "Wie wird das Wetter morgen?");
  t = 1400; assert.equal(w.active, true);                          // verlängert durch die Frage
  t = 3000; assert.equal(w.active, false); assert.equal(w.hear("Und morgen?").ask, null);
  assert.equal(w.hear("Hey Jarvis, Uhrzeit bitte").ask, "Uhrzeit bitte");
  w.muted = true; assert.equal(w.hear("Hey Jarvis hallo").woke, false);
});
test("Name am Anfang wird im aktiven Gespräch entfernt", () => { assert.equal(stripName("Jarvis, und jetzt?"), "und jetzt?"); });

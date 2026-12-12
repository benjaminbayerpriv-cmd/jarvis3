import test from "node:test";
import assert from "node:assert/strict";
import { stereo48ToMono16, mono48ToStereo, splitSentences, rms16 } from "./pcm.mjs";
test("48k Stereo -> 16k Mono und zurück", () => {
  const st = Buffer.alloc(4 * 960); for (let i = 0; i < 960; i++) { st.writeInt16LE(1000, i * 4); st.writeInt16LE(3000, i * 4 + 2); }
  const mono = stereo48ToMono16(st); assert.equal(mono.length, 320 * 2); assert.equal(mono.readInt16LE(0), 2000);
  const back = mono48ToStereo(mono); assert.equal(back.length, 320 * 4); assert.equal(back.readInt16LE(2), 2000);
  assert.ok(rms16(mono) > 0.05);
});
test("Satzteilung im Strom", () => {
  let r = splitSentences("Das ist der erste Satz. Und hier fängt der zwei");
  assert.deepEqual(r.sentences, ["Das ist der erste Satz."]); assert.equal(r.rest, "Und hier fängt der zwei");
  r = splitSentences(r.rest + "te an.", true); assert.deepEqual(r.sentences, ["Und hier fängt der zweite an."]); assert.equal(r.rest, "");
  r = splitSentences("Kurz.", true); assert.deepEqual(r.sentences, ["Kurz."]);
  r = splitSentences("Noch kein Ende", false); assert.deepEqual(r.sentences, []);
});
test("rms16 liest nie über das Ende hinaus", () => { assert.equal(rms16(Buffer.alloc(10), 8, 4000), 0); assert.equal(rms16(Buffer.alloc(10), 9000, 9100), 0); });

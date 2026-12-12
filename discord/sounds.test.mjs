import test from "node:test";
import assert from "node:assert/strict";
import { actionFor, SOUNDS } from "./sounds.mjs";
test("Soundboard-Name -> Aktion", () => {
  assert.equal(actionFor("mute toggle")?.action, "mute");
  assert.equal(actionFor("Chat  beenden!")?.action, "end");
  assert.equal(actionFor("Airhorn"), null);
  assert.equal(new Set(SOUNDS.map((s) => s.action)).size, SOUNDS.length);
});

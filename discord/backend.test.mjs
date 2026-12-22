import test from "node:test";
import assert from "node:assert/strict";
import { parseBackendCommand, nextBackend } from "./backend.mjs";

test("Wechsel zu einem Backend per Name", () => {
  assert.deepEqual(parseBackendCommand("wechsel zu Claude"), { backend: "claude" });
  assert.deepEqual(parseBackendCommand("Schalte auf Codex um."), { backend: "codex" });
  assert.deepEqual(parseBackendCommand("nimm Hermes"), { backend: "hermes" });
  assert.deepEqual(parseBackendCommand("benutze open code"), { backend: "opencode" });
  assert.deepEqual(parseBackendCommand("auf das Backend Claude"), { backend: "claude" });
});
test("nächstes Backend und Abfrage", () => {
  assert.deepEqual(parseBackendCommand("nächstes Backend"), { next: true });
  assert.deepEqual(parseBackendCommand("Backend wechseln"), { next: true });
  assert.deepEqual(parseBackendCommand("welches Backend nutzt du"), { query: true });
});
test("normale Fragen sind kein Befehl", () => {
  assert.equal(parseBackendCommand("Wer ist Claude Monet?"), null);
  assert.equal(parseBackendCommand("Wie wird das Wetter"), null);
});
test("nextBackend überspringt nicht bereite", () => {
  const b = { opencode: { status: "ready" }, hermes: { status: "unsupported" }, claude: { status: "ready" }, codex: { status: "missing" } };
  assert.equal(nextBackend("opencode", b), "claude");
  assert.equal(nextBackend("claude", b), "opencode");
  assert.equal(nextBackend("x", {}), null);
});

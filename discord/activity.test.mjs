import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { rewriteUi } from "./overlay-server.mjs";

const ui = (f) => readFileSync(new URL(`../app/ui/${f}`, import.meta.url), "utf8");

test("app.js: Adresse, wss und Anmelde-Token werden umgeschrieben", () => {
  const out = rewriteUi("app.js", ui("app.js"));
  assert.ok(out.startsWith('import { token } from "./discord-boot.js";'));
  assert.match(out, /const DAEMON = location\.host;/);
  assert.ok(out.includes('"wss" : "ws"'));
  assert.ok(!out.includes("ws://${DAEMON}/ui"));
  assert.ok(!out.includes("http://${DAEMON}"));
  assert.ok(!out.includes("127.0.0.1:7777\";"));
});
test("logo.js: kein festes http", () => {
  const out = rewriteUi("logo.js", ui("logo.js"));
  assert.ok(!out.includes("http://${host}"));
});
test("andere Dateien bleiben unverändert", () => {
  assert.equal(rewriteUi("styles.css", "a{}"), "a{}");
});

test("rewriteUi: app.js versteht follow (gemeinsamer Chat)", () => {
  const out = rewriteUi("app.js", 'const DAEMON = "x";\n  switch (m.type) {\n    case "state":\n      break;\n  }');
  assert.match(out, /case "follow": currentSession = m\.id/);
});

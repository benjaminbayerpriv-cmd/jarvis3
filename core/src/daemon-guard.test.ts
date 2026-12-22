// Echter jarvisd mit eigenem Benutzerordner: fremde Webseiten dürfen nichts auslösen oder lesen, kaputte Dateien verhindern den Start nicht,
// Fehler erreichen die Oberfläche, gelöschte Chats verschwinden auch aus den Projekten. Läuft unter macOS, Linux und Windows.
import { afterAll, beforeAll, expect, test } from "bun:test";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { delimiter, join } from "node:path";
import { tmpdir } from "node:os";

const freePort = () => { const s = Bun.serve({ port: 0, hostname: "127.0.0.1", fetch: () => new Response() }); const p = s.port!; s.stop(true); return p; };
const root = mkdtempSync(join(tmpdir(), "jarvis-guard-")), home = join(root, ".jarvis3"), port = freePort(), base = `http://127.0.0.1:${port}`;
let failSession = false;
const oc = Bun.serve({ hostname: "127.0.0.1", port: 0, fetch(req) {
  const path = new URL(req.url).pathname;
  if (path === "/global/health") return Response.json({ healthy: true });
  if (path === "/event") return new Response(new ReadableStream({ start(c) { c.enqueue(new TextEncoder().encode(": connected\n\n")); } }));
  if (path === "/session" && req.method === "POST") return failSession ? new Response("kaputt", { status: 500 }) : Response.json({ id: "ses_neu" });
  if (path === "/session") return Response.json([{ id: "ses_alt", title: "Alter Chat", time: { updated: 1 } }]);
  if (req.method === "DELETE") return new Response("weg", { status: 404 });
  return Response.json({});
} });
let proc: ReturnType<typeof Bun.spawn>;

beforeAll(async () => {
  const bin = join(root, "bin"); mkdirSync(bin); mkdirSync(home);
  writeFileSync(join(bin, "opencode"), '#!/bin/sh\n[ "$1" = models ] && echo opencode/test\n', { mode: 0o755 });
  writeFileSync(join(bin, "opencode.cmd"), "@echo opencode/test\r\n");
  writeFileSync(join(root, "geheim.txt"), "geheim");
  writeFileSync(join(home, "chat-meta.json"), '{"halb":');   // Absturz mitten im Schreiben
  const env: Record<string, string | undefined> = { ...process.env };
  const path = Object.entries(env).find(([k]) => /^path$/i.test(k))?.[1] ?? "";
  for (const k of Object.keys(env)) if (/^(path|JARVIS_.*)$/i.test(k)) delete env[k];
  proc = Bun.spawn([process.execPath, "run", "src/index.ts"], { cwd: join(import.meta.dir, ".."), stdout: "ignore", stderr: "ignore", env: { ...env, PATH: `${bin}${delimiter}${path}`,
    HOME: root, USERPROFILE: root, JARVIS_NO_SIDECAR: "1", JARVIS_SPEECH_URL: `ws://127.0.0.1:${freePort()}`, JARVIS_PORT: String(port), JARVIS_OPENCODE_PORT: String(oc.port) } });
  for (let i = 0; i < 200; i++) { try { if ((await fetch(`${base}/health`)).ok) return; } catch { /* startet noch */ } await Bun.sleep(50); }
  throw new Error("jarvisd startet nicht");
}, 20_000);
afterAll(async () => { proc?.kill(); await proc?.exited; oc.stop(true); rmSync(root, { recursive: true, force: true, maxRetries: 5 }); });

const post = (origin?: string) => fetch(`${base}/projects`, { method: "POST", headers: { "content-type": "text/plain", ...(origin ? { origin } : {}) }, body: '{"op":"unbekannt"}' }).then(r => r.status);
const socket = (origin?: string, path = "/ui") => new Promise<boolean>(resolve => {
  const ws = new WebSocket(`ws://127.0.0.1:${port}${path}`, (origin ? { headers: { origin } } : {}) as any);
  ws.onopen = () => { ws.close(); resolve(true); }; ws.onerror = () => resolve(false);
});

test("kaputte chat-meta.json: Daemon startet, Original bleibt als Sicherung", () => { expect(existsSync(join(home, "chat-meta.json.defekt"))).toBe(true); });

test("fremde Webseiten können keine Aktion auslösen und keine Oberfläche öffnen", async () => {
  for (const origin of ["https://evil.example", "null", `http://p0123.localhost:${port}`, "chrome-extension://abc"]) { expect(await post(origin)).toBe(403); expect(await socket(origin)).toBe(false); }
  for (const origin of [undefined, base, "http://tauri.localhost", "tauri://localhost"]) { expect(await post(origin)).toBe(400); expect(await socket(origin)).toBe(true); }   // 400 = angenommen, Aktion unbekannt
  expect((await fetch(`${base}/projects`, { headers: { host: `evil.example:${port}` } })).status).toBe(403);
});

test("die Chrome-Erweiterung darf sich weiter verbinden, fremde Webseiten nicht als Erweiterung ausgeben", async () => {
  expect(await socket("chrome-extension://abcdefghijklmnop", "/browser")).toBe(true);
  for (const origin of ["https://evil.example", "null", `http://p0123.localhost:${port}`]) expect(await socket(origin, "/browser")).toBe(false);
});

test("Visualisierungen liefern nichts außerhalb ihres Ordners", async () => {
  for (const path of ["x%2f..%2f..%2f..%2f..%2fgeheim.txt", "x%5c..%5c..%5c..%5c..%5cgeheim.txt", "%2e%2e%2f%2e%2e%2f%2e%2e%2fgeheim.txt", "%zz"])
    expect((await fetch(`${base}/visual/vaaaaaaa/${path}`)).status).toBe(404);
});

test("Fehler erreichen die Oberfläche; Löschen räumt auch das Projekt auf", async () => {
  const messages: any[] = [], ws = new WebSocket(`ws://127.0.0.1:${port}/ui`);
  ws.onmessage = e => { messages.push(JSON.parse(String(e.data))); };
  await new Promise(resolve => { ws.onopen = resolve; });
  const wait = async (pred: (m: any) => boolean) => { for (let i = 0; i < 100; i++) { const m = messages.find(pred); if (m) return m; await Bun.sleep(40); } throw new Error("Ereignis fehlt"); };
  await wait(m => m.type === "projects" && m.chats.some((c: any) => c.id === "ses_alt"));
  messages.length = 0; failSession = true;
  ws.send(JSON.stringify({ type: "chat", text: "Hallo", session: null }));
  expect((await wait(m => m.type === "error")).message).toContain("keinen Chat anlegen");
  messages.length = 0;
  ws.send(JSON.stringify({ type: "chat_action", action: "delete", id: "ses_alt" }));   // OpenCode kennt ihn nicht mehr (404): trotzdem aufräumen
  expect((await wait(m => m.type === "projects")).chats).toEqual([]);
  ws.close();
}, 15_000);

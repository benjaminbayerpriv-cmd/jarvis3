import http from "node:http";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { dirname, join, normalize, extname } from "node:path";
import { WebSocketServer } from "ws";

const HERE = dirname(fileURLToPath(import.meta.url));
const UI = join(HERE, "..", "app", "ui");
const TYPES = { ".html": "text/html; charset=utf-8", ".css": "text/css", ".js": "text/javascript", ".woff2": "font/woff2", ".woff": "font/woff", ".ttf": "font/ttf", ".svg": "image/svg+xml", ".png": "image/png" };

/** Overlay: Seite mit dem Live-Effekt der Web-Oberfläche. Wird in OBS / "Go Live" als Kamerabild geteilt (Bots können kein Video senden). */
export function startOverlay(port, snapshot, { secret = "", clientId = "" } = {}) {
  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, "http://x");
      let path = url.pathname;
      if (req.headers["cf-connecting-ip"]) console.log("Tunnel-Anfrage:", req.method, path.replace(secret, "<geheim>"));
      // Lokal (127.0.0.1) ohne Pfadgeheimnis; über den Tunnel nur unter /<secret>/ (sonst 404).
      const local = /^(127\.0\.0\.1|localhost)(:\d+)?$/.test(req.headers.host ?? "") && !req.headers["cf-connecting-ip"];
      if (secret && path.startsWith(`/${secret}`)) path = path.slice(secret.length + 1) || "/";
      else if (!local) { res.writeHead(404).end("nicht gefunden"); return; }
      let file;
      if (path === "/config.json") { res.writeHead(200, { "Content-Type": "application/json", "Cache-Control": "no-store" }).end(JSON.stringify({ clientId })); return; }
      if (path === "/sdk.js") file = join(HERE, "overlay", "sdk.js");
      else if (path === "/" || path === "/index.html") file = join(HERE, "overlay", "index.html");
      else if (path.startsWith("/ui/")) file = join(UI, normalize(decodeURIComponent(path.slice(4))).replace(/^(\.\.[/\\])+/, ""));
      else { res.writeHead(404).end("nicht gefunden"); return; }
      if (!file.startsWith(HERE) && !file.startsWith(UI)) { res.writeHead(403).end(); return; }
      const body = await readFile(file);
      res.writeHead(200, { "Content-Type": TYPES[extname(file)] ?? "application/octet-stream", "Cache-Control": "no-store" }).end(body);
    } catch { res.writeHead(404).end("nicht gefunden"); }
  });
  const wss = new WebSocketServer({ noServer: true });
  server.on("upgrade", (req, socket, head) => {
    const p = new URL(req.url, "http://x").pathname;
    const local = /^(127\.0\.0\.1|localhost)(:\d+)?$/.test(req.headers.host ?? "") && !req.headers["cf-connecting-ip"];
    if (p.endsWith("/events") && (local || (secret && p === `/${secret}/events`))) wss.handleUpgrade(req, socket, head, (ws) => wss.emit("connection", ws));
    else socket.destroy();
  });
  wss.on("connection", (ws) => ws.send(JSON.stringify(snapshot())));
  server.listen(port, "127.0.0.1");
  return {
    server,
    broadcast(message) { const data = JSON.stringify(message); for (const c of wss.clients) if (c.readyState === 1) c.send(data); },
    close() { wss.close(); server.close(); },
  };
}

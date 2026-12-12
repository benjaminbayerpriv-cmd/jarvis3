import http from "node:http";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { dirname, join, normalize, extname } from "node:path";
import { WebSocketServer } from "ws";

const HERE = dirname(fileURLToPath(import.meta.url));
const UI = join(HERE, "..", "app", "ui");
const TYPES = { ".html": "text/html; charset=utf-8", ".css": "text/css", ".js": "text/javascript", ".woff2": "font/woff2", ".woff": "font/woff", ".ttf": "font/ttf", ".svg": "image/svg+xml", ".png": "image/png" };

/** Overlay: Seite mit dem Live-Effekt der Web-Oberfläche. Wird in OBS / "Go Live" als Kamerabild geteilt (Bots können kein Video senden). */
export function startOverlay(port, snapshot) {
  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, "http://x");
      let file;
      if (url.pathname === "/" || url.pathname === "/index.html") file = join(HERE, "overlay", "index.html");
      else if (url.pathname.startsWith("/ui/")) file = join(UI, normalize(decodeURIComponent(url.pathname.slice(4))).replace(/^(\.\.[/\\])+/, ""));
      else { res.writeHead(404).end("nicht gefunden"); return; }
      if (!file.startsWith(HERE) && !file.startsWith(UI)) { res.writeHead(403).end(); return; }
      const body = await readFile(file);
      res.writeHead(200, { "Content-Type": TYPES[extname(file)] ?? "application/octet-stream", "Cache-Control": "no-store" }).end(body);
    } catch { res.writeHead(404).end("nicht gefunden"); }
  });
  const wss = new WebSocketServer({ server, path: "/events" });
  wss.on("connection", (ws) => ws.send(JSON.stringify(snapshot())));
  server.listen(port, "127.0.0.1");
  return {
    server,
    broadcast(message) { const data = JSON.stringify(message); for (const c of wss.clients) if (c.readyState === 1) c.send(data); },
    close() { wss.close(); server.close(); },
  };
}

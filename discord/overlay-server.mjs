import http from "node:http";
import { readFile } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import { dirname, join, normalize, extname } from "node:path";
import { randomBytes } from "node:crypto";
import { WebSocketServer, WebSocket } from "ws";

const HERE = dirname(fileURLToPath(import.meta.url));
const UI = join(HERE, "..", "app", "ui");
const TYPES = { ".html": "text/html; charset=utf-8", ".css": "text/css", ".js": "text/javascript", ".mjs": "text/javascript", ".woff2": "font/woff2", ".woff": "font/woff", ".ttf": "font/ttf", ".svg": "image/svg+xml", ".png": "image/png", ".json": "application/json" };
const STATIC_EXT = new Set([".html", ".css", ".js", ".woff2", ".woff", ".ttf", ".svg", ".png", ".ico", ".json"]);

/** Ersetzt in der ausgelieferten Oberfläche nur die Stellen, die "127.0.0.1:7777" und "ws://" festlegen. Die Dateien selbst bleiben unverändert. */
export function rewriteUi(name, text) {
  if (name === "index.html") return text.replace('<script type="module" src="app.js"></script>', '<script type="module" src="app.js"></script>');
  if (name === "app.js") {
    return `import { token } from "./discord-boot.js";\n` + text
      .replace(/const DAEMON = [^\n]*\n/, "const DAEMON = location.host;\n")
      .replace("ws://${DAEMON}/ui", "${location.protocol === \"https:\" ? \"wss\" : \"ws\"}://${DAEMON}/ui${token ? \"?t=\" + encodeURIComponent(token) : \"\"}")
      .replaceAll("http://${DAEMON}", "${location.protocol}//${DAEMON}")
      // Gemeinsamer Chat: der Bot schickt "follow", Zuschauer wechseln damit in den Chat des Besitzers
      .replace('    case "state":\n', '    case "follow": currentSession = m.id; renderState(); if (!m.id) { turns.innerHTML = ""; current = null; setZero(true); } break;\n    case "state":\n');
  }
  if (name === "logo.js") return text.replaceAll("http://${host}", "${location.protocol}//${host}");
  return text;
}

/**
 * Activity-Server: liefert die Original-Oberfläche des Daemons aus (nur die Anzeige-Dateien), leitet ihren WebSocket an den Daemon weiter
 * und ersetzt dort die Sprachsteuerung durch den Discord-Bot. Über den Tunnel nur unter /<secret>/ und nur nach Discord-Anmeldung.
 */
export function startOverlay(port, snapshot, opts = {}) {
  const { secret = "", clientId = "", clientSecret = "", allowedIds = () => [], daemonHttp = "http://127.0.0.1:7777", daemonWs = "ws://127.0.0.1:7777/ui", log = console.log } = opts;
  const sessions = new Map();               // Sitzungs-Token -> { id, name, role, color, until }
  const COLORS = ["#ff5c8a", "#5cc8ff", "#ffd65c", "#7dff8a", "#c58cff", "#ff9a5c", "#5cffd9", "#ff6b6b"];
  let guestNo = 0;
  const presence = new Set();                // verbundene Mauszeiger-Kanäle
  const uiClients = new Set();               // verbundene Oberflächen (für Einblendungen des Bots)
  const api = { onVoice: null, onClientMessage: null };
  const isLocal = (req) => /^(127\.0\.0\.1|localhost)(:\d+)?$/.test(req.headers.host ?? "") && !req.headers["cf-connecting-ip"];
  const strip = (req, p) => secret && p.startsWith(`/${secret}`) ? p.slice(secret.length + 1) || "/" : (isLocal(req) ? p : null);
  const validSession = (t) => { const s = sessions.get(t); if (!s || s.until < Date.now()) { sessions.delete(t); return null; } return s; };

  async function exchange(code) {
    if (!clientSecret) throw Object.assign(new Error("Client-Secret fehlt in discord.json"), { status: 503 });
    const r = await fetch("https://discord.com/api/v10/oauth2/token", { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ client_id: clientId, client_secret: clientSecret, grant_type: "authorization_code", code, redirect_uri: "https://127.0.0.1" }) });
    if (!r.ok) throw Object.assign(new Error("Discord-Anmeldung abgelehnt"), { status: 401 });
    const { access_token } = await r.json();
    const me = await (await fetch("https://discord.com/api/v10/users/@me", { headers: { Authorization: `Bearer ${access_token}` } })).json();
    if (!me?.id) throw Object.assign(new Error("Nutzer unbekannt"), { status: 401 });
    return { id: String(me.id), name: me.username ?? "" };
  }

  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, "http://x");
      if (req.headers["cf-connecting-ip"]) console.log("Tunnel-Anfrage:", req.method, url.pathname.replace(secret, "<geheim>"));
      const path = strip(req, url.pathname);
      if (path === null) { res.writeHead(404).end("nicht gefunden"); return; }
      const send = (code, body, type = "text/plain; charset=utf-8") => res.writeHead(code, { "Content-Type": type, "Cache-Control": "no-store" }).end(body);

      if (path === "/api/token" && req.method === "POST") {
        // Alle im Kanal dürfen zusehen ("viewer"); steuern ("owner") darf nur, wer über Discord als freigegebener Nutzer bestätigt ist.
        let raw = ""; for await (const c of req) { raw += c; if (raw.length > 4096) break; }
        try {
          const { code, authError } = JSON.parse(raw || "{}");
          if (authError) log("Activity-Anmeldung fehlgeschlagen:", String(authError).slice(0, 200));
          let who = { id: "", name: "" }, role = "viewer";
          if (clientSecret && code) {
            who = await exchange(String(code)).catch((e) => { log("Token-Tausch fehlgeschlagen:", e.message); return { id: "", name: "" }; });
            if (allowedIds().includes(who.id)) role = "owner";
          }
          const color = COLORS[sessions.size % COLORS.length];
          const name = who.name || `Gast ${++guestNo}`;
          const token = randomBytes(24).toString("hex"); sessions.set(token, { id: who.id || token.slice(0, 8), name, role, color, until: Date.now() + 12 * 3600e3 });
          log(`Activity: ${name} (${role})`);
          send(200, JSON.stringify({ token, role, name, color, canControl: role === "owner" }), "application/json");
        } catch (e) { send(e.status ?? 400, JSON.stringify({ error: e.message }), "application/json"); }
        return;
      }
      if (path === "/config.json") { send(200, JSON.stringify({ clientId, hasSecret: !!clientSecret }), "application/json"); return; }
      if (path === "/sdk.js") { send(200, await readFile(join(HERE, "overlay", "sdk.js")), TYPES[".js"]); return; }
      if (path === "/discord-boot.js") { send(200, await readFile(join(HERE, "overlay", "discord-boot.js")), TYPES[".js"]); return; }

      // Alte Overlay-Seite (nur Anzeige) unter /overlay/
      if (path === "/overlay" || path === "/overlay/") { send(200, await readFile(join(HERE, "overlay", "index.html")), TYPES[".html"]); return; }
      if (path.startsWith("/overlay/ui/")) {
        const file = join(UI, normalize(decodeURIComponent(path.slice(12))).replace(/^(\.\.[/\\])+/, ""));
        if (!file.startsWith(UI)) { res.writeHead(403).end(); return; }
        send(200, await readFile(file), TYPES[extname(file)] ?? "application/octet-stream"); return;
      }
      if (path === "/overlay/sdk.js") { send(200, await readFile(join(HERE, "overlay", "sdk.js")), TYPES[".js"]); return; }

      // Original-Oberfläche: nur Anzeige-Dateien aus dem Daemon, nie seine Schnittstellen
      let rel = path === "/" ? "index.html" : decodeURIComponent(path.slice(1));
      if (req.method === "GET" && !rel.includes("..") && STATIC_EXT.has(extname(rel))) {
        const r = await fetch(`${daemonHttp}/app/${rel}`);
        if (!r.ok) { send(404, "nicht gefunden"); return; }
        let body = Buffer.from(await r.arrayBuffer());
        const text = /\.(js|html)$/.test(rel);
        if (text) body = Buffer.from(rewriteUi(rel, body.toString("utf8")));
        send(200, body, TYPES[extname(rel)] ?? "application/octet-stream"); return;
      }
      if (req.method === "GET" && (path === "/logo" || path.startsWith("/visual/"))) {
        const r = await fetch(`${daemonHttp}${path}${url.search}`);
        send(r.status, Buffer.from(await r.arrayBuffer()), r.headers.get("content-type") ?? "application/octet-stream"); return;
      }
      send(404, "nicht gefunden");
    } catch { res.writeHead(404).end("nicht gefunden"); }
  });

  // WebSockets: /events (alte Overlay-Anzeige) und /ui (Original-Oberfläche, an den Daemon weitergereicht)
  const wssEvents = new WebSocketServer({ noServer: true }), wssUi = new WebSocketServer({ noServer: true }), wssPresence = new WebSocketServer({ noServer: true });
  server.on("upgrade", (req, socket, head) => {
    const u = new URL(req.url, "http://x"), p = strip(req, u.pathname);
    if (p === "/events" || p === "/overlay/events") return wssEvents.handleUpgrade(req, socket, head, (ws) => wssEvents.emit("connection", ws));
    if (p === "/ui" || p === "/presence") {
      const sess = validSession(u.searchParams.get("t") ?? "");
      if (!isLocal(req) && !sess) { socket.write("HTTP/1.1 401 Unauthorized\r\n\r\n"); socket.destroy(); return; }
      const who = sess ?? { id: "lokal", name: "Du", role: "owner", color: "#5cc8ff" };   // lokal im Browser des Rechners: volle Rechte
      const wss = p === "/ui" ? wssUi : wssPresence;
      return wss.handleUpgrade(req, socket, head, (ws) => { ws.who = who; wss.emit("connection", ws); });
    }
    socket.destroy();
  });
  wssEvents.on("connection", (ws) => ws.send(JSON.stringify(snapshot())));
  // Gemeinsamer Chat: alle Zuschauer folgen dem Chat, den ein Besitzer gerade geöffnet hat oder in dem er schreibt.
  const shared = { session: null };
  const follow = (client, reopen = true) => {
    if (client.readyState !== 1) return;
    client.send(JSON.stringify({ type: "follow", id: shared.session }));
    if (reopen && shared.session && client.up?.readyState === 1) client.up.send(JSON.stringify({ type: "open", id: shared.session }));
  };
  const followAll = (reopen = true) => { for (const c of uiClients) if (c.who?.role === "viewer") follow(c, reopen); };
  wssUi.on("connection", (client) => {
    uiClients.add(client);
    const up = client.up = new WebSocket(daemonWs);       // ohne Origin-Kopf: der Daemon behandelt ihn wie einen lokalen Client
    const pending = [];
    up.on("open", () => { for (const m of pending.splice(0)) up.send(m); if (client.who?.role === "viewer") follow(client); });
    up.on("message", (raw) => {
      let m; try { m = JSON.parse(String(raw)); } catch { client.send(String(raw)); return; }
      if (m.type === "speech") return;       // Mikrofon- und Lautsprecher-Ereignisse des Desktops gehören nicht in den Discord-Kanal
      if (m.type === "session" && m.id && client.who?.role !== "viewer" && m.id !== shared.session) { shared.session = m.id; followAll(); }   // neuer Chat eines Besitzers
      if (m.type === "state" && client.who?.role === "viewer" && up.readyState === 1) up.send('{"type":"history"}');                      // Seitenleiste der Zuschauer aktuell halten
      if (client.readyState === 1) client.send(String(raw));
    });
    up.on("close", () => client.close()); up.on("error", () => client.close());
    client.on("message", (raw) => {
      if (client.who?.role === "viewer") return;      // Zuschauer sehen alles, bedienen aber nichts
      let m; try { m = JSON.parse(String(raw)); } catch { return; }
      if (m.type === "voice") { api.onVoice?.(m.mode, client); return; }   // Sprache läuft über den Discord-Bot, nicht über das Mikrofon des Rechners
      if (m.type === "open") { shared.session = m.id ?? null; followAll(); }
      else if (m.type === "new") { shared.session = null; followAll(false); }
      else if (m.type === "chat") {
        if (m.session) shared.session = m.session;
        const n = JSON.stringify({ type: "notice", text: `${client.who?.name ?? "Jemand"} schreibt …` });
        for (const c of uiClients) if (c.who?.role === "viewer" && c.readyState === 1) c.send(n);
        setTimeout(() => followAll(), 500);          // Zuschauer laden den Chat neu und sehen die Frage und die laufende Antwort
      }
      api.onClientMessage?.(m);
      const data = String(raw);
      if (up.readyState === 1) up.send(data); else pending.push(data);
    });
    client.on("close", () => { uiClients.delete(client); try { up.close(); } catch { /* */ } });
    api.onClientConnected?.(client);
  });

  // Mauszeiger der anderen: jeder meldet seine Position (0..1), der Server verteilt sie mit Name und Farbe an alle anderen.
  wssPresence.on("connection", (ws) => {
    presence.add(ws);
    ws.on("message", (raw) => {
      let m; try { m = JSON.parse(String(raw)); } catch { return; }
      const x = Number(m.x), y = Number(m.y); if (!(x >= 0 && x <= 1 && y >= 0 && y <= 1)) return;
      const data = JSON.stringify({ type: "cursor", id: ws.who.id, name: ws.who.name, color: ws.who.color, role: ws.who.role, x, y });
      for (const c of presence) if (c !== ws && c.readyState === 1) c.send(data);
    });
    ws.on("close", () => { presence.delete(ws); const data = JSON.stringify({ type: "leave", id: ws.who.id }); for (const c of presence) if (c.readyState === 1) c.send(data); });
  });

  server.listen(port, "127.0.0.1");
  return Object.assign(api, {
    server, sessions,
    broadcast(message) { const data = JSON.stringify(message); for (const c of wssEvents.clients) if (c.readyState === 1) c.send(data); },
    /** Ereignis an alle Original-Oberflächen (zum Beispiel speech-Pegel oder gesprochene Sätze). */
    toUi(message) { const data = JSON.stringify(message); for (const c of uiClients) if (c.readyState === 1) c.send(data); },
    get uiCount() { return uiClients.size; },
    close() { wssEvents.close(); wssUi.close(); wssPresence.close(); server.close(); },
  });
}

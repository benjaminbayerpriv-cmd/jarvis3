// Läuft vor der Original-Oberfläche (die Dateien der Oberfläche bleiben unverändert).
// Im Discord-Fenster: Anmeldung beim Bot, Sitzungs-Token für den WebSocket, Mauszeiger der anderen und ein Hinweis für Zuschauer.
// Lokal im Browser des Rechners braucht es nichts davon.
export let token = "";
const params = new URLSearchParams(location.search);
const inDiscord = params.has("frame_id");

function startPresence(me) {
  const proto = location.protocol === "https:" ? "wss" : "ws";
  const layer = document.createElement("div");
  layer.style.cssText = "position:fixed;inset:0;pointer-events:none;z-index:2147483647;overflow:hidden";
  document.body.appendChild(layer);
  const cursors = new Map();
  const place = (c, x, y) => { c.el.style.transform = `translate(${x * innerWidth}px, ${y * innerHeight}px)`; };
  function cursor(m) {
    let c = cursors.get(m.id);
    if (!c) {
      const el = document.createElement("div");
      el.style.cssText = "position:absolute;left:0;top:0;transition:transform .08s linear;will-change:transform";
      el.innerHTML = `<svg width="22" height="22" viewBox="0 0 24 24" style="display:block;filter:drop-shadow(0 1px 2px rgba(0,0,0,.6))"><path d="M3 2l7.5 19 2.6-7.9L21 10.5z" fill="${m.color}" stroke="#fff" stroke-width="1.4" stroke-linejoin="round"/></svg>` +
        `<span style="position:absolute;left:16px;top:18px;padding:1px 7px;border-radius:9px;background:${m.color};color:#111;font:600 11px system-ui,sans-serif;white-space:nowrap"></span>`;
      el.lastChild.textContent = m.name + (m.role === "viewer" ? "" : " ★");
      layer.appendChild(el); c = { el, t: 0 }; cursors.set(m.id, c);
    }
    place(c, m.x, m.y); clearTimeout(c.t); c.t = setTimeout(() => { c.el.remove(); cursors.delete(m.id); }, 6000);
  }
  const ws = new WebSocket(`${proto}://${location.host}/presence?t=${encodeURIComponent(token)}`);
  ws.onmessage = (e) => { try { const m = JSON.parse(e.data); if (m.type === "cursor") cursor(m); else if (m.type === "leave") { const c = cursors.get(m.id); if (c) { c.el.remove(); cursors.delete(m.id); } } } catch { /* */ } };
  let last = 0;
  addEventListener("pointermove", (e) => { const n = performance.now(); if (n - last < 40 || ws.readyState !== 1) return; last = n; ws.send(JSON.stringify({ x: e.clientX / innerWidth, y: e.clientY / innerHeight })); }, { passive: true });
  if (!me.canControl) {
    const tag = document.createElement("div");
    tag.textContent = "Nur ansehen";
    tag.style.cssText = "position:fixed;left:50%;bottom:10px;transform:translateX(-50%);padding:4px 12px;border-radius:12px;background:rgba(0,0,0,.65);color:#fff;font:500 12px system-ui,sans-serif;z-index:2147483646;pointer-events:none";
    document.body.appendChild(tag);
  }
}

if (inDiscord) {
  try {
    const { clientId, hasSecret } = await (await fetch("config.json")).json();
    const { DiscordSDK } = await import("./sdk.js");
    const sdk = new DiscordSDK(clientId);
    await sdk.ready();
    let code = "", authError = "";
    if (hasSecret) {
      const ask = (prompt) => sdk.commands.authorize({ client_id: clientId, response_type: "code", state: "", ...(prompt ? { prompt } : {}), scope: ["identify"] });
      try { ({ code } = await ask("none")); } catch { try { ({ code } = await ask("")); } catch (e) { authError = String(e?.message ?? e?.code ?? e); console.warn("authorize:", e); } }   // beim ersten Mal fragt Discord einmal nach
    }
    const me = await (await fetch("api/token", { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ code, authError }) })).json();
    token = me.token ?? "";
    if (token) startPresence(me);
  } catch (e) { console.warn("Discord-Anmeldung:", e); }
}

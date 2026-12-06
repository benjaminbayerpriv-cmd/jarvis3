// Mock-jarvisd für die Java-CLI: bun cli/test/mock-daemon.mjs [--port 7792]
// Spricht nur den Teil von /ui, den die CLI braucht (state, commands, chat → user/reasoning/tool/delta/done, stop, history, open).
const port = Number(process.argv[process.argv.indexOf("--port") + 1]) || 7792;
const models = [{ id: "opencode/big-pickle", group: "Gratis" }, { id: "opencode/deepseek-v4.1-flash-free", group: "Gratis" }, { id: "claude/sonnet", group: "Claude Code" }];
const commands = [
  { name: "neu", description: "Neuen Chat beginnen", source: "builtin" }, { name: "stop", description: "Laufende Antwort abbrechen", source: "builtin" },
  { name: "modell", description: "Modell wählen", source: "builtin" }, { name: "computer", description: "Computer steuern", source: "function" },
  { name: "babysit", description: "PR beobachten", source: "skill" }, { name: "animate", description: "Animation bauen", source: "skill" },
];
let model = models[0].id, timer = null;
const reply = "Hier ist **fett**, `Code` und eine Liste:\n\n- erster Punkt mit einem sehr langen Satz, der umgebrochen werden muss, weil das Terminal nur begrenzt breit ist\n- zweiter Punkt\n\n# Überschrift\n\n```js\nconst x = 1;\n```\n\nFertig.";
Bun.serve({
  port, hostname: "127.0.0.1",
  fetch(req, srv) { return srv.upgrade(req) ? undefined : new Response("ws", { status: 400 }); },
  websocket: {
    open(ws) { ws.send(JSON.stringify({ type: "state", model, models, busy: false })); },
    message(ws, raw) {
      const m = JSON.parse(String(raw)), send = o => ws.send(JSON.stringify(o));
      if (m.type === "commands") send({ type: "commands", items: commands });
      else if (m.type === "history") send({ type: "history", sessions: [{ id: "ses_1", title: "Alter Chat", active: false }, { id: "ses_2", title: "Anderer Chat", running: false }] });
      else if (m.type === "open") send({ type: "messages", session: m.id, messages: [{ role: "user", text: "Hallo?" }, { role: "assistant", text: "Hallo zurück." }] });
      else if (m.type === "settings") { model = m.settings.model ?? model; send({ type: "state", model, models, busy: false }); }
      else if (m.type === "stop") { clearTimeout(timer); send({ type: "stopped", session: "ses_x" }); }
      else if (m.type === "chat" || m.type === "run_command") {
        const text = m.text ?? `/${m.name}`;
        send({ type: "user", text });
        send({ type: "session", id: "ses_x" });
        send({ type: "reasoning", text: "…" });
        const slow = /langsam/.test(text);
        setTimeout(() => send({ type: "tool", id: "t1", name: "jarvis_tab_open", status: "running", input: { url: "https://example.com" } }), 300);
        setTimeout(() => send({ type: "tool", id: "t1", name: "jarvis_tab_open", status: "completed", input: { url: "https://example.com" } }), 500);
        if (/fehler/.test(text)) { timer = setTimeout(() => send({ type: "error", message: "Modell am Limit" }), 600); return; }
        let i = 0;
        const step = () => {
          if (i >= reply.length) { send({ type: "latency", firstTokenMs: 640, model }); send({ type: "done" }); return; }
          send({ type: "delta", text: reply.slice(i, i + 7) }); i += 7; timer = setTimeout(step, slow ? 400 : 15);
        };
        timer = setTimeout(step, 700);
      }
    },
  },
});
console.log(`mock-jarvisd auf ws://127.0.0.1:${port}/ui`);

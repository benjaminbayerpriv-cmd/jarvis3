import WebSocket from "ws";

const STYLE = "[Antwort wird im Discord-Sprachkanal vorgelesen: antworte kurz, in gesprochenem Deutsch, ohne Markdown, Listen oder Links.] ";

/** Verbindung zum Jarvis-Daemon (/ui). Eine Chat-Sitzung pro Bot; ask() liefert die Antwort als Textstrom. */
export class JarvisClient {
  constructor(url, log = console.log) { this.url = url; this.log = log; this.ws = null; this.session = null; this.turn = null; this.closed = false; this.backends = {}; this.active = ""; this.onBackend = null; }
  connect() {
    return new Promise((resolve) => {
      const ws = this.ws = new WebSocket(this.url);
      ws.on("open", () => { this.log("Jarvis-Daemon verbunden"); try { ws.send(JSON.stringify({ type: "backend_get" })); } catch { /* */ } resolve(true); });
      ws.on("message", (raw) => { try { this.onMessage(JSON.parse(String(raw))); } catch { /* ignorieren */ } });
      ws.on("close", () => { if (!this.closed) setTimeout(() => this.connect(), 2000); });
      ws.on("error", () => resolve(false));
    });
  }
  get ready() { return this.ws?.readyState === WebSocket.OPEN; }
  onMessage(m) {
    if (m.type === "backend" && m.backends) { this.backends = m.backends; this.active = m.active ?? ""; this.onBackend?.(this.active, this.backends); return; }
    if (m.type === "session" && this.turn && !this.session && m.id) this.session = m.id;
    if (this.turn && !this.session && typeof m.session === "string" && m.type === "delta") this.session = m.session;
    const t = this.turn;
    if (!t || (m.session && this.session && m.session !== this.session)) return;
    if (m.type === "delta" && typeof m.text === "string") t.push(m.text);
    else if (m.type === "done") t.finish();
    // "stopped" kommt auch beim Start einer neuen Frage (Vorlauf) und beendet sie nicht; Abbruch macht stop() selbst.
    else if (m.type === "error") t.fail(new Error(String(m.message ?? "Fehler")));
  }
  /** Stellt eine Frage; onText bekommt jeden Textschnipsel, das Ergebnis ist der ganze Text. Löst beim Fertigwerden oder Stopp auf. */
  ask(text, onText) {
    if (!this.ready) return Promise.reject(new Error("Jarvis-Daemon nicht erreichbar"));
    this.stop();
    return new Promise((resolve, reject) => {
      let all = "", timer;
      const end = () => { clearTimeout(timer); if (this.turn === turn) this.turn = null; };
      const turn = this.turn = {
        push: (s) => { all += s; onText?.(s); clearTimeout(timer); timer = setTimeout(() => turn.finish(), 120000); },
        finish: () => { end(); resolve(all); },
        fail: (e) => { end(); all ? resolve(all) : reject(e); },
      };
      timer = setTimeout(() => turn.fail(new Error("Jarvis hat nicht geantwortet")), 90000);
      this.ws.send(JSON.stringify({ type: "chat", text: STYLE + text, ...(this.session ? { session: this.session } : {}) }));
    });
  }
  stop() { const t = this.turn; if (t) { try { this.ws?.send(JSON.stringify({ type: "stop" })); } catch { /* */ } t.finish(); } }
  get activeLabel() { return this.backends[this.active]?.label ?? this.active; }
  /** Wechselt das Backend; Sitzungen gehören zu einem Backend, also beginnt danach ein neues Gespräch. */
  setBackend(id) {
    if (!this.ready) return false;
    this.stop(); this.session = null;
    this.ws.send(JSON.stringify({ type: "backend_set", backend: id })); this.ws.send(JSON.stringify({ type: "new" }));
    return true;
  }
  newChat() { this.stop(); this.session = null; try { this.ws?.send(JSON.stringify({ type: "new" })); } catch { /* */ } }
  close() { this.closed = true; this.ws?.close(); }
}

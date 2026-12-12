import WebSocket from "ws";

const STYLE = "[Antwort wird im Discord-Sprachkanal vorgelesen: antworte kurz, in gesprochenem Deutsch, ohne Markdown, Listen oder Links.] ";

/** Verbindung zum Jarvis-Daemon (/ui). Eine Chat-Sitzung pro Bot; ask() liefert die Antwort als Textstrom. */
export class JarvisClient {
  constructor(url, log = console.log) { this.url = url; this.log = log; this.ws = null; this.session = null; this.turn = null; this.closed = false; }
  connect() {
    return new Promise((resolve) => {
      const ws = this.ws = new WebSocket(this.url);
      ws.on("open", () => { this.log("Jarvis-Daemon verbunden"); resolve(true); });
      ws.on("message", (raw) => { try { this.onMessage(JSON.parse(String(raw))); } catch { /* ignorieren */ } });
      ws.on("close", () => { if (!this.closed) setTimeout(() => this.connect(), 2000); });
      ws.on("error", () => resolve(false));
    });
  }
  get ready() { return this.ws?.readyState === WebSocket.OPEN; }
  onMessage(m) {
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
  newChat() { this.stop(); this.session = null; try { this.ws?.send(JSON.stringify({ type: "new" })); } catch { /* */ } }
  close() { this.closed = true; this.ws?.close(); }
}

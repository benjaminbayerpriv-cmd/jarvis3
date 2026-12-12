// Zeigt das Overlay mit Testdaten (ohne Discord): node overlay-demo.mjs  ->  http://127.0.0.1:7790/
import { startOverlay } from "./overlay-server.mjs";
import { SOUNDS } from "./sounds.mjs";
const view = { type: "state", state: "sleeping", caption: "", kind: "idle", muted: false, level: 0, sounds: SOUNDS, flash: null };
const o = startOverlay(Number(process.env.PORT || 7790), () => view);
const steps = [
  { state: "sleeping", caption: "", kind: "idle" },
  { state: "listening", caption: "", kind: "idle" },
  { state: "thinking", caption: "Wie wird das Wetter morgen?", kind: "user" },
  { state: "speaking", caption: "Morgen wird es in Berlin mild und bewölkt, mit etwa zehn Grad.", kind: "jarvis" },
  { state: "listening", caption: "", kind: "idle", flash: { name: "Mute Toggle", action: "mute", label: "Jarvis stumm / wieder zuhören", who: "Ben" } },
];
let i = 0;
setInterval(() => { Object.assign(view, { flash: null }, steps[i++ % steps.length]); o.broadcast(view); }, 3500);
setInterval(() => { if (view.state === "speaking") { view.level = Math.random() * .8; o.broadcast(view); } }, 80);

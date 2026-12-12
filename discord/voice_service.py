"""Sprachdienst für den Discord-Bot: Erkennung (faster-whisper) und Sprachausgabe (Supertonic) über HTTP auf 127.0.0.1.

Start (aus dem Repo): cd speech && uv run python ../discord/voice_service.py
  POST /stt   Body: PCM int16 little-endian, 16 kHz, mono  ->  {"text": "..."}
  POST /tts   Body: {"text": "..."}                          ->  PCM int16 little-endian, 48 kHz, mono
  GET  /health
Der Dienst ist vom Sidecar des Desktops getrennt (der Sidecar ist an das Mikrofon und die Lautsprecher des Rechners gebunden).
"""
import json
import logging
import os
import sys
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

import numpy as np

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "speech"))
from jarvis_speech.recognition import Whisper, warm  # noqa: E402
from jarvis_speech.synthesis import Synthesizer, Voice  # noqa: E402

LOG = logging.getLogger("discord-voice")
PROMPT = "Hey Jarvis. Jarvis, Discord, Claude, GitHub, Soundboard."
RATE_OUT = 48000
stt_lock, tts_lock = threading.Lock(), threading.Lock()
stt = tts = None
voice = Voice(voice=os.environ.get("JARVIS_DISCORD_VOICE", "M1"), speed=float(os.environ.get("JARVIS_DISCORD_SPEED", "1.15")))


class Handler(BaseHTTPRequestHandler):
    def log_message(self, *args):  # kein Zugriffslog
        pass

    def body(self):
        length = int(self.headers.get("Content-Length", "0"))
        if length > 16 * 1024 * 1024:
            raise ValueError("Anfrage zu groß")
        return self.rfile.read(length)

    def reply(self, code, data, kind):
        self.send_response(code)
        self.send_header("Content-Type", kind)
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        self.reply(200, json.dumps({"ok": stt is not None and tts is not None}).encode(), "application/json")

    def do_POST(self):
        try:
            data = self.body()
            if self.path == "/stt":
                samples = np.frombuffer(data[: len(data) // 2 * 2], dtype="<i2").astype(np.float32) / 32768.0
                with stt_lock:
                    text = stt.decode(samples, "de", PROMPT) if len(samples) > 1600 else ""
                self.reply(200, json.dumps({"text": text}, ensure_ascii=False).encode(), "application/json")
            elif self.path == "/tts":
                text = str(json.loads(data).get("text", ""))[:2000]
                with tts_lock:
                    samples = tts.render(text, voice, RATE_OUT)
                pcm = (np.clip(samples, -1, 1) * 32767).astype("<i2").tobytes()
                self.reply(200, pcm, "application/octet-stream")
            else:
                self.reply(404, b"{}", "application/json")
        except Exception as error:
            LOG.exception("Anfrage fehlgeschlagen")
            self.reply(500, json.dumps({"error": str(error)}).encode(), "application/json")


def main():
    global stt, tts
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    port = int(os.environ.get("JARVIS_DISCORD_VOICE_PORT", "7791"))
    LOG.info("Lade Spracherkennung und Sprachausgabe …")
    stt = warm(Whisper())
    tts = Synthesizer()
    LOG.info("Sprachdienst bereit auf http://127.0.0.1:%d (%s, %s)", port, stt.name, tts.name)
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()


if __name__ == "__main__":
    main()

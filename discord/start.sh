#!/bin/sh
# Startet Sprachdienst und Bot. Voraussetzungen: siehe README.md
cd "$(dirname "$0")" || exit 1
(cd ../speech && HF_HUB_OFFLINE=${HF_HUB_OFFLINE:-1} exec uv run python ../discord/voice_service.py) &
VOICE=$!
# Schnelle Spracherkennung (whisper.cpp mit Metal), falls Modell und Programm da sind: voll (7792) und verkürzt für die Weckwort-Suche (7793)
MODEL="$HOME/.jarvis3/models/ggml-large-v3-turbo-q5_0.bin"
if command -v whisper-server >/dev/null && [ -f "$MODEL" ]; then
  whisper-server -m "$MODEL" -l de --host 127.0.0.1 --port 7792 -t 6 -nt -sns >/dev/null 2>&1 & W1=$!
  whisper-server -m "$MODEL" -l de --host 127.0.0.1 --port 7793 -t 6 -nt -sns -ac 400 >/dev/null 2>&1 & W2=$!
fi
trap 'kill $VOICE $W1 $W2 2>/dev/null' EXIT INT TERM
until curl -sf http://127.0.0.1:${JARVIS_DISCORD_VOICE_PORT:-7791}/health | grep -q true; do sleep 2; done
node bot.mjs

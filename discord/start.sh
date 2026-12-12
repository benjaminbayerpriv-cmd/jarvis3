#!/bin/sh
# Startet Sprachdienst und Bot. Voraussetzungen: siehe README.md
cd "$(dirname "$0")" || exit 1
(cd ../speech && HF_HUB_OFFLINE=${HF_HUB_OFFLINE:-1} exec uv run python ../discord/voice_service.py) &
VOICE=$!
trap 'kill $VOICE 2>/dev/null' EXIT INT TERM
until curl -sf http://127.0.0.1:${JARVIS_DISCORD_VOICE_PORT:-7791}/health | grep -q true; do sleep 2; done
node bot.mjs

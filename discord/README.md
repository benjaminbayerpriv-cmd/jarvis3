# Jarvis im Discord-Sprachkanal

Ein Bot, der in einem Sprachkanal zuhört, auf **„Hey Jarvis“** wartet, die Frage an den Jarvis-Daemon schickt und die Antwort mit der Jarvis-Stimme im Kanal spricht. Das Soundboard des Servers dient als Fernbedienung (Mute Toggle, Chat beenden, …); eine Overlay-Seite zeigt den Live-Effekt der Web-Oberfläche und welche Soundboard-Taste was auslöst.

**Kamera:** Discord erlaubt Bots kein Videobild. Die Overlay-Seite (`http://127.0.0.1:7790/`) wird deshalb vom eigenen Discord-Konto als Kamera geteilt: OBS → „Virtuelle Kamera starten“ (Browserquelle auf die Seite, 1280×720) und in Discord die Kamera „OBS Virtual Camera“ wählen, oder „Bildschirm teilen“ auf das Browserfenster.

## Einrichten

1. Anwendung im [Developer Portal](https://discord.com/developers/applications) anlegen → Bot → Token kopieren. Unter *Privileged Gateway Intents* ist nichts nötig.
2. Einladung (OAuth2 → URL-Generator): Scope `bot`; Rechte *Verbinden*, *Sprechen*, *Soundboard verwenden*, *Expressions erstellen*, *Kanäle ansehen*.
3. Token ablegen (nur lokal, nie im Repo):
   ```sh
   mkdir -p ~/.jarvis3 && printf '{"token":"…","channel":"Musik"}' > ~/.jarvis3/discord.json && chmod 600 ~/.jarvis3/discord.json
   ```
   Weitere Felder: `guildId`, `daemon` (Standard `ws://127.0.0.1:7777/ui`), `activeSeconds` (Standard 0).
4. `npm install` in diesem Ordner. Der Jarvis-Daemon muss laufen.
5. `./start.sh` startet den Sprachdienst (faster-whisper + Supertonic, getrennt vom Desktop-Sidecar) und den Bot.
6. Einmalig die Soundboard-Sounds anlegen: `node setup-sounds.mjs`

## Bedienung

- Nur Sätze mit **„Hey Jarvis, …“** werden beantwortet. Sagst du nur „Hey Jarvis“, zählt der nächste Satz (8 s). Wer ein Gesprächsfenster ohne Weckwort will, setzt `activeSeconds` (z. B. 25) in `discord.json`.
- Soundboard-Tasten (`sounds.mjs`): **Mute Toggle** (stumm/zuhören), **Chat beenden**, **Jarvis stopp** (Antwort abbrechen), **Neuer Chat**, **Backend wechseln** (nächstes bereites Backend: OpenCode, Hermes, Claude, Codex), **Hey Jarvis** (aufwecken). Per Sprache geht es auch: „Hey Jarvis, wechsel zu Claude“, „Hey Jarvis, nächstes Backend“, „Hey Jarvis, welches Backend?“. Nach dem Wechsel beginnt ein neues Gespräch, das Overlay zeigt das aktive Backend im Abzeichen. Der Bot sieht sie über das Gateway-Ereignis `VOICE_CHANNEL_EFFECT_SEND` und zeigt die Zuordnung im Overlay an.
- Tests: `npm test`. Overlay ohne Discord ansehen: `node overlay-demo.mjs`.


## Activity mit der Original-Oberfläche
- Die Activity „Jarvis“ zeigt die Original-Oberfläche des Daemons im Sprachkanal. Alle im Kanal sehen dasselbe und die Mauszeiger der anderen; **steuern** darf nur, wer über Discord als freigegebener Nutzer bestätigt ist (Standard: Server-Besitzer, sonst `allowedUsers`). Alle anderen sind Zuschauer.
- Einrichtung: Developer Portal → Activities aktivieren, URL-Zuordnung `/` → `<tunnel>/<activitySecret>`, OAuth2-Redirect `https://127.0.0.1`, Client-Secret in `~/.jarvis3/discord.json` als `clientSecret`.
- Spracherkennung: `start.sh` startet zwei `whisper-server` (Metal, Modell `~/.jarvis3/models/ggml-large-v3-turbo-q5_0.bin`): voll (7792) und verkürzt (7793) für die Weckwort-Suche. Ohne sie nutzt der Bot den langsameren Sprachdienst.
- **Gemeinsamer Chat:** Zuschauer folgen automatisch dem Chat, den ein Besitzer öffnet oder in dem er schreibt (Nachricht „Name schreibt …“, laufende Antwort live). Die Seitenleiste der Zuschauer wird mit dem Laufzustand aktuell gehalten.

# Jarvis-CLI (Java)

Terminal-Oberfläche für `jarvisd`, im Stil der Hermes-CLI: Banner, Werkzeug-Kasten, Eingabefeld zwischen
zwei Linien mit Statuszeile, Werkzeugzeilen (`┊ 🌐 tab_open …`) und eine Antwort-Box mit Zeitangabe.
Eine Datei, keine Abhängigkeiten, Java 21 oder neuer.

```sh
cli/jarvis                  # Chat im Terminal (der Daemon muss laufen: Port 7777)
cli/jarvis -p "Frage"       # eine Antwort ausgeben, dann Ende (Exit-Code 1 bei Fehler)
echo "Frage" | cli/jarvis   # dasselbe über Stdin
cli/jarvis --url ws://127.0.0.1:7777/ui --no-color
```

Die CLI spricht denselben WebSocket (`/ui`) wie die App. Sie startet keinen Daemon und speichert keine Schlüssel.

## Knöpfe und Ansichten (Maus)
Unter dem Eingabefeld stehen anklickbare Knöpfe: **● Live**, **+ Neu**, **▾ Modell**, **☰ Verlauf**, **? Hilfe**.
- **Live** öffnet eine Vollbild-Ansicht wie die Live-Seite der App: Wellen (blau = Mikrofon, rosa = Ausgabe), Untertitel
  (was du sagst, dann was Jarvis spricht) und die Knöpfe *Stumm schalten*, *Unterbrechen*, *Beenden* (auch Esc, Leertaste, I).
  Nach dem Beenden steht das Gespräch im normalen Fenster. Das Sprachmodul läuft im Daemon, die CLI braucht kein Mikrofon.
- **Modell**, **Verlauf**, **Hilfe** öffnen Auswahllisten: Klick oder Enter wählt, Mausrad/Pfeile blättern, Tippen filtert, Esc schließt.
- Mit `/maus aus` lässt sich Text wieder wie gewohnt markieren (Mausberichte sind sonst im Terminal aktiv).

## Bedienung
| Eingabe | Wirkung |
|---|---|
| Enter | Nachricht senden |
| Strg+C | laufende Antwort abbrechen; im leeren Feld zweimal = beenden; mit Text = Feld leeren |
| Strg+D | im leeren Feld beenden |
| Pfeil hoch/runter | frühere Eingaben (gespeichert in `~/.jarvis3/cli-history`) |
| Tab | `/Befehl` vervollständigen (Vorschläge erscheinen in der Statuszeile) |
| Strg+A/E/K/U/W, Alt+←/→ | Anfang, Ende, Rest löschen, Zeile löschen, Wort löschen, Wortsprung |
| `!befehl` | Shell-Befehl lokal ausführen (ohne Modell) |

Befehle: `/hilfe`, `/neu`, `/stop`, `/modell [Name]`, `/verlauf`, `/oeffnen <Nr>`, `/befehle`, `/skills`, `/live`, `/diktat`,
`/beenden`. Alle anderen Befehle und Skills des Daemons (`/computer`, `/babysit` …) werden als `run_command` gesendet.
Nur in der App gibt es `/vorschau`, `/projekte`, `/einstellungen`, `/erweiterungen`, `/import`.

## Prüfen
```sh
java cli/Jarvis.java --selftest          # JSON, Textbreite, Kürzen
bun cli/test/mock-daemon.mjs &           # Mock-Daemon auf Port 7792
cli/jarvis --url ws://127.0.0.1:7792/ui -p "Hallo"
```

## Mit der Desktop-Hülle
Startet die App („alles öffnen“), öffnet sie zusätzlich ein Terminal mit der CLI, sobald `jarvisd` antwortet
(macOS: Terminal.app, Windows: neues `cmd`-Fenster; braucht Java im PATH). Abschalten mit `JARVIS_CLI_TERMINAL=0`.
Ohne Repo-Checkout (`JARVIS_REPO`) oder ohne `cli/Jarvis.java` passiert nichts.

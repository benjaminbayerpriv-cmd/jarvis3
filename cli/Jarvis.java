// Jarvis-CLI: Terminal-Oberfläche für jarvisd (WebSocket /ui), im Stil der Hermes-CLI.
// Start: cli/jarvis            (Java 21+, keine Abhängigkeiten)
//        cli/jarvis -p "Frage" (eine Antwort, dann Ende)     echo "Frage" | cli/jarvis
import java.io.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

public class Jarvis {
    static final String VERSION = "0.1.0";
    static final Object L = new Object();            // schützt Bildschirm und Zustand
    static String URL = System.getenv().getOrDefault("JARVIS_URL", "ws://127.0.0.1:7777/ui");

    // ---------- Farben (256er-Palette wie Hermes: Gold bis Orange) ----------
    static String GOLD = "\033[38;5;220m", AMBER = "\033[38;5;214m", ORANGE = "\033[38;5;208m", BRONZE = "\033[38;5;136m",
        TEXT = "\033[38;5;252m", DIM = "\033[38;5;245m", DIMMER = "\033[38;5;239m", RED = "\033[38;5;203m",
        GREEN = "\033[38;5;114m", CODE = "\033[38;5;180m", BOLD = "\033[1m", NOBOLD = "\033[22m", ITAL = "\033[3m",
        NOITAL = "\033[23m", NOFG = "\033[39m", RESET = "\033[0m";
    static boolean color = true;
    static void noColor() {
        GOLD = AMBER = ORANGE = BRONZE = TEXT = DIM = DIMMER = RED = GREEN = CODE = BOLD = NOBOLD = ITAL = NOITAL = NOFG = RESET = "";
        color = false;
    }

    // ---------- Zustand ----------
    static volatile boolean tty, outTty;
    static final PrintStream out = new PrintStream(new FileOutputStream(FileDescriptor.out), false, StandardCharsets.UTF_8);
    static WebSocket ws;
    static volatile boolean connected;
    static String model = "", session = null, sessionTitle = "";
    static boolean busy, reasoning, stopRequested, connLost;
    static long runStart, stopAt, firstTokenMs = -1, lastRunMs = -1, sessionStart = System.currentTimeMillis();
    static String pendingEcho = null;
    static List<Map<String, Object>> models = new ArrayList<>(), commands = new ArrayList<>(), sessions = new ArrayList<>();
    static final CountDownLatch ready = new CountDownLatch(2); // state + commands
    static boolean gotState, gotCommands, wantHistory, speechUp = true, spokenReplies = true, dictating;
    static int width = 100, height = 30;
    static String lastError = null;
    static final CountDownLatch finished = new CountDownLatch(1); // für -p
    static boolean oneShot, oneShotFailed;

    // ---------- Einstieg ----------
    public static void main(String[] args) throws Exception {
        String prompt = null;
        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "-h", "--help" -> { System.out.println(HELP_CLI); return; }
                case "--selftest" -> { SelfTest.run(); return; }
                case "--no-color" -> noColor();
                case "--url" -> URL = args[++i];
                case "-p", "--prompt" -> prompt = args[++i];
                case "-v", "--version" -> { System.out.println("jarvis-cli " + VERSION); return; }
                default -> { if (prompt == null && !args[i].startsWith("-")) prompt = args[i]; else { System.err.println("Unbekannte Option: " + args[i]); System.exit(2); } }
            }
        }
        tty = System.console() != null;
        outTty = tty && System.getenv("NO_COLOR") == null && !"dumb".equals(System.getenv("TERM"));
        if (!outTty) noColor();
        if (prompt == null && !tty) prompt = new String(System.in.readAllBytes(), StandardCharsets.UTF_8).strip();
        oneShot = prompt != null;

        if (!connect()) {
            System.err.println("jarvisd ist nicht erreichbar (" + URL + "). Zuerst den Daemon starten: bun run core/src/index.ts");
            System.exit(1);
        }
        if (oneShot) { runOneShot(prompt); return; }
        Terminal.enterRaw();
        Runtime.getRuntime().addShutdownHook(new Thread(Terminal::restore));
        send(Map.of("type", "commands"));
        ready.await(1500, TimeUnit.MILLISECONDS);
        synchronized (L) { Banner.print(); Editor.drawBlock(); }
        startTicker();
        Editor.loop();
    }

    static final String HELP_CLI = """
        jarvis-cli – Terminal-Oberfläche für Jarvis

          jarvis                 Chat im Terminal
          jarvis -p "Frage"      eine Antwort ausgeben und beenden
          echo "Frage" | jarvis  dasselbe über Stdin

          --url URL     Daemon-Adresse (Standard ws://127.0.0.1:7777/ui, auch JARVIS_URL)
          --no-color    ohne Farben (auch NO_COLOR)
          -h, -v        Hilfe, Version

        Im Chat zeigt /hilfe alle Befehle.""";

    static void runOneShot(String prompt) throws Exception {
        ready.await(1500, TimeUnit.MILLISECONDS);
        synchronized (L) { busy = true; runStart = System.nanoTime(); }
        send(chatMsg(prompt));
        if (!finished.await(600, TimeUnit.SECONDS)) oneShotFailed = true;
        synchronized (L) { out.flush(); }
        System.exit(oneShotFailed ? 1 : 0);
    }

    static Map<String, Object> chatMsg(String text) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("type", "chat"); m.put("text", text); m.put("session", session);
        return m;
    }

    // ---------- Verbindung ----------
    static boolean connect() {
        try {
            Listener l = new Listener();
            ws = HttpClient.newHttpClient().newWebSocketBuilder().connectTimeout(java.time.Duration.ofSeconds(3))
                .buildAsync(URI.create(URL), l).get(4, TimeUnit.SECONDS);
            connected = true;
            return true;
        } catch (Exception e) { return false; }
    }

    static void send(Map<String, Object> m) {
        WebSocket w = ws;
        if (w != null && connected) w.sendText(Json.write(m), true);
    }

    static final class Listener implements WebSocket.Listener {
        final StringBuilder buf = new StringBuilder();
        @Override public void onOpen(WebSocket w) { w.request(1); }
        @Override public CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
            buf.append(data);
            if (last) {
                String s = buf.toString(); buf.setLength(0);
                try { Object o = Json.parse(s); if (o instanceof Map<?, ?> m) { @SuppressWarnings("unchecked") var mm = (Map<String, Object>) m; Events.handle(mm); } }
                catch (RuntimeException e) { /* unlesbare Nachricht ignorieren */ }
            }
            w.request(1);
            return null;
        }
        @Override public CompletionStage<?> onClose(WebSocket w, int code, String reason) { lost(); return null; }
        @Override public void onError(WebSocket w, Throwable error) { lost(); }
    }

    static void lost() {
        synchronized (L) {
            if (!connected) return;
            connected = false;
            if (oneShot) { oneShotFailed = true; finished.countDown(); return; }
            if (busy) Events.finish("Verbindung zu jarvisd getrennt.");
            Out.notice("Verbindung zu jarvisd getrennt – ich versuche es erneut …", RED);
        }
        Thread t = new Thread(() -> {
            while (!connected) {
                try { Thread.sleep(2000); } catch (InterruptedException e) { return; }
                if (connect()) {
                    send(Map.of("type", "commands"));
                    synchronized (L) { Out.notice("Wieder verbunden.", GREEN); }
                }
            }
        }, "reconnect");
        t.setDaemon(true); t.start();
    }

    // ---------- Ticker: Spinner und Statuszeile ----------
    static final String[] SPIN = {"⠋", "⠙", "⠹", "⠸", "⠼", "⠴", "⠦", "⠧", "⠇", "⠏"};
    static void startTicker() {
        Thread t = new Thread(() -> {
            int n = 0;
            while (true) {
                try { Thread.sleep(90); } catch (InterruptedException e) { return; }
                synchronized (L) {
                    n++;
                    if (Live.on) { if (n % 20 == 0) { width = Terminal.width(); } Live.render(); continue; }
                    if (Picker.on) continue;
                    if (busy && !Out.respOpen && !oneShot) Out.spinner(SPIN[n % SPIN.length]);
                    else if (!busy && Editor.blockShown && n % 11 == 0) {
                        int w = Terminal.width();
                        if (w != width) { width = w; Editor.clearBlock(); Editor.drawBlock(); }
                        else Editor.refreshStatus();
                    }
                    if (busy && stopRequested && System.currentTimeMillis() - stopAt > 4000) Events.finish("Abgebrochen.");
                }
            }
        }, "ticker");
        t.setDaemon(true); t.start();
    }

    // ---------- Absenden ----------
    static void submit(String text) {
        text = text.strip();
        if (text.isEmpty()) return;
        if (text.startsWith("/")) { Commands.run(text); return; }
        if (text.startsWith("!")) { Commands.shell(text.substring(1).strip()); return; }
        if (!connected) { synchronized (L) { Out.notice("Nicht verbunden.", RED); Editor.drawBlock(); } return; }
        synchronized (L) {
            Out.userEcho(text);
            beginRun();
            pendingEcho = text;
        }
        send(chatMsg(text));
    }

    static void beginRun() {
        busy = true; reasoning = false; stopRequested = false; firstTokenMs = -1; runStart = System.nanoTime();
        Out.resetRun();
        Out.spinner(SPIN[0]);
    }

    static String shortModel(String m) {
        if (m == null || m.isEmpty()) return "kein Modell";
        String s = m.substring(m.lastIndexOf('/') + 1);
        return s.replace(":free", "");
    }

    // ================================================================================================
    // Ereignisse vom Daemon
    // ================================================================================================
    static final class Events {
        static final Set<String> toolSeen = new HashSet<>();

        @SuppressWarnings("unchecked")
        static void handle(Map<String, Object> m) {
            String type = Json.s(m.get("type"));
            synchronized (L) {
                switch (type) {
                    case "state" -> {
                        String mo = Json.s(m.get("model"));
                        if (!mo.isEmpty()) model = mo;
                        if (m.get("models") instanceof List<?> l) { models = new ArrayList<>(); for (Object o : l) if (o instanceof Map<?, ?> mm) models.add((Map<String, Object>) mm); }
                        speechUp = !Boolean.FALSE.equals(m.get("speech"));
                        spokenReplies = !Boolean.FALSE.equals(m.get("spokenReplies"));
                        if (!gotState) { gotState = true; ready.countDown(); }
                        if (Editor.blockShown && !busy) Editor.refreshStatus();
                    }
                    case "commands" -> {
                        commands = new ArrayList<>();
                        if (m.get("items") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> mm) commands.add((Map<String, Object>) mm);
                        if (!gotCommands) { gotCommands = true; ready.countDown(); }
                    }
                    case "session" -> { session = Json.s(m.get("id")); if (session.isEmpty()) session = null; }
                    case "latency" -> { if (m.get("firstTokenMs") instanceof Number n) firstTokenMs = n.longValue(); }
                    case "user" -> {
                        String t = Json.s(m.get("text"));
                        if (Live.on) { Live.heard(t); if (!busy) beginRun(); return; }
                        if (pendingEcho != null && pendingEcho.equals(t)) pendingEcho = null;
                        else if (!oneShot) { // eine andere Oberfläche hat geschrieben
                            if (Editor.blockShown) Editor.clearBlock();
                            Out.userEcho(t);
                            if (!busy) { beginRun(); }
                        }
                    }
                    case "reasoning" -> { if (busy) reasoning = true; }
                    case "delta" -> { if (busy) { if (Live.on) Live.delta(Json.s(m.get("text"))); else Out.text(Json.s(m.get("text"))); } }
                    case "tool" -> { if (busy) tool(m); }
                    case "notice" -> Out.notice(Json.s(m.get("text")), AMBER);
                    case "error" -> {
                        String msg = Json.s(m.get("message"));
                        if (busy) { lastError = msg; finish(msg); } else Out.notice(msg, RED);
                    }
                    case "done" -> { if (busy) finish(null); }
                    case "stopped" -> { if (busy) finish(stopRequested ? "Abgebrochen." : null); }
                    case "history" -> {
                        sessions = new ArrayList<>();
                        if (m.get("sessions") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> mm) sessions.add((Map<String, Object>) mm);
                        if (wantHistory) { wantHistory = false; if (tty) Picker.sessions(); else Commands.printHistory(); }
                    }
                    case "messages" -> {
                        String id = Json.s(m.get("session"));
                        if (!id.isEmpty() && m.get("messages") instanceof List<?> l) {
                            session = id;
                            Commands.printMessages(l);
                        }
                    }
                    case "speech" -> Live.speech(m);
                    case "spoken" -> { if (Live.on) Live.spoken(Json.s(m.get("text"))); }
                    case "live_unspoken" -> { if (Live.on) Live.unspoken(Json.s(m.get("text"))); }
                    default -> { /* Frames und Einstellungsereignisse betreffen das Terminal nicht */ }
                }
            }
        }

        static void tool(Map<String, Object> m) {
            String id = Json.s(m.get("id")), status = Json.s(m.get("status")), name = Json.s(m.get("name"));
            if (id.isEmpty()) id = name + "#" + toolSeen.size();
            if ("error".equals(status)) {
                String err = Json.s(m.get("error"));
                Out.toolLine(RED + "✗ " + cleanTool(name) + (err.isEmpty() ? "" : ": " + Out.clip(err, 90)) + RESET);
                return;
            }
            if (!toolSeen.add(id)) return;
            Map<?, ?> in = m.get("input") instanceof Map<?, ?> x ? x : Map.of();
            String detail = Json.s(m.get("title"));
            if (detail.isEmpty()) for (String k : new String[]{"url", "name", "query", "text", "cmd", "combo", "id", "filePath", "path", "command"})
                if (in.get(k) != null) { detail = Json.s(in.get(k)); break; }
            Out.toolLine(AMBER + icon(name) + " " + BOLD + cleanTool(name) + NOBOLD + RESET + (detail.isEmpty() ? "" : DIM + "  " + Out.clip(detail.replace('\n', ' '), 70) + RESET));
        }
        static String cleanTool(String n) { return n.startsWith("jarvis_") ? n.substring(7) : n; }
        static String icon(String n) {
            String s = n.toLowerCase();
            if (s.contains("click")) return "🖱 ";
            if (s.contains("type") || s.contains("key")) return "⌨ ";
            if (s.contains("scan")) return "🔎";
            if (s.contains("shot")) return "📸";
            if (s.contains("read") || s.contains("skill")) return "📖";
            if (s.contains("tab") || s.contains("navigate") || s.contains("browser") || s.contains("web")) return "🌐";
            if (s.contains("bash") || s.contains("shell")) return "💻";
            if (s.contains("edit") || s.contains("write") || s.contains("patch")) return "✏️ ";
            return "⚡";
        }

        // Antwort abschließen (error != null: Fehlermeldung anzeigen)
        static void finish(String problem) {
            if (!busy) return;
            long ms = (System.nanoTime() - runStart) / 1_000_000;
            busy = false; stopRequested = false; lastRunMs = ms;
            Out.endResponse(ms, problem);
            if (oneShot) { if (problem != null && !problem.equals("Abgebrochen.")) oneShotFailed = true; finished.countDown(); return; }
            Editor.drawBlock();
        }
    }

    // ================================================================================================
    // Ausgabe: Zeilenumbruch, Markdown-Auszeichnung, Werkzeugzeilen
    // ================================================================================================
    static final class Out {
        static boolean pendingSpace, respOpen, spinning, bold, code, ital, heading, fence, atLineStart = true, skipEol;
        static int col, wordW, ticks, stars;
        static StringBuilder word = new StringBuilder();
        static boolean sawText;

        static void resetRun() { pendingSpace = false; respOpen = false; sawText = false; col = 0; word.setLength(0); wordW = 0; ticks = 0; stars = 0; bold = code = ital = heading = fence = false; atLineStart = true; skipEol = false; Events.toolSeen.clear(); }

        static void raw(String s) { out.print(s); out.flush(); }
        static String rule(int w) { return "─".repeat(Math.max(0, w)); }
        static int cols() { return Math.max(40, Math.min(width, 140)); }

        static String clip(String s, int max) {
            if (visible(s) <= max) return s;
            StringBuilder b = new StringBuilder(); int w = 0;
            for (int i = 0; i < s.length(); ) { int cp = s.codePointAt(i); int cw = Text.cw(cp); if (w + cw > max - 1) break; b.appendCodePoint(cp); w += cw; i += Character.charCount(cp); }
            return b + "…";
        }
        static int visible(String s) { return Text.width(Text.stripAnsi(s)); }

        static void spinner(String frame) {
            if (oneShot || !outTty || view()) return;
            long s = (System.nanoTime() - runStart) / 1_000_000_000L;
            String label = stopRequested ? "bricht ab" : reasoning ? "denkt nach" : "arbeitet";
            raw("\r\033[2K  " + AMBER + frame + " " + label + " …" + DIM + " " + s + "s · Strg+C bricht ab" + RESET);
            spinning = true;
        }
        static void clearSpinner() { if (spinning) { raw("\r\033[2K"); spinning = false; } }

        static boolean view() { return Live.on || Picker.on; }
        static void userEcho(String text) {
            if (oneShot || view()) return;
            Editor.clearBlock();
            raw(AMBER + BOLD + "❯ " + NOBOLD + TEXT + text + RESET + "\n");
        }

        static void notice(String text, String c) {
            if (oneShot) { System.err.println(text); return; }
            if (Live.on) { Live.notice = text; return; }
            if (Picker.on) { Picker.deferred.add(text); return; }
            boolean redraw = Editor.blockShown;
            if (redraw) Editor.clearBlock();
            clearSpinner();
            if (respOpen && col > 0) { raw("\n"); col = 0; }
            raw(c + "ⓘ " + text + RESET + "\n");
            if (busy && !respOpen) spinner(SPIN[0]);
            if (redraw) Editor.drawBlock();
        }

        static void toolLine(String body) {
            if (oneShot || view()) return;
            clearSpinner();
            if (respOpen && col > 0) { flushWord(); raw("\n"); col = 0; atLineStart = true; }
            raw(DIMMER + "┊ " + RESET + body + "\n");
            if (busy && !respOpen) spinner(SPIN[0]);
        }

        static void header() {
            respOpen = true;
            if (oneShot || view()) return;
            clearSpinner();
            int w = cols();
            raw(BRONZE + "╭─ " + GOLD + BOLD + "✦ Jarvis " + NOBOLD + BRONZE + rule(w - 12) + RESET + "\n");
            col = 0;
        }

        // Textstrom einspeisen
        static void text(String s) {
            if (s.isEmpty()) return;
            if (firstTokenMs < 0) firstTokenMs = (System.nanoTime() - runStart) / 1_000_000;
            if (!respOpen) header();
            sawText = true;
            if (view()) return;
            if (oneShot || !outTty) { out.print(s); out.flush(); return; }
            feed(s);
            out.flush();
        }

        static void style(String s) { word.append(s); }
        static void put(int cp) { word.appendCodePoint(cp); wordW += Text.cw(cp); }

        static void flushWord() {
            if (word.length() == 0) return;
            int limit = cols() - 3;
            if (col > 0 && col + (pendingSpace ? 1 : 0) + wordW > limit) { out.print("\n"); col = 0; }
            else if (col > 0 && pendingSpace) { out.print(' '); col++; }
            pendingSpace = false;
            if (col == 0) { out.print("  "); col = 0; }
            out.print(word);
            col += wordW;
            word.setLength(0); wordW = 0;
        }
        static void newline() { flushWord(); pendingSpace = false; out.print("\n"); col = 0; atLineStart = true; skipEol = false; if (heading) { heading = false; style(NOBOLD + NOFG + TEXT); } }

        static void applyTicks(char next) {
            if (ticks == 0) return;
            if (ticks >= 3 && atLineStart) { fence = !fence; skipEol = true; style(fence ? DIM : TEXT); ticks = 0; atLineStart = false; return; }
            if (!fence) {
                if (ticks % 2 == 1) { code = !code; style(code ? CODE : NOFG + TEXT); }
            } else for (int i = 0; i < ticks; i++) put('`');
            ticks = 0; atLineStart = false;
        }
        static void applyStars(char next) {
            if (stars == 0) return;
            if (fence) { for (int i = 0; i < stars; i++) put('*'); stars = 0; return; }
            if (stars == 1 && atLineStart && next == ' ') { style(AMBER); put('•'); style(TEXT); stars = 0; atLineStart = false; return; }
            if (stars >= 2) { bold = !bold; style(bold ? BOLD : NOBOLD); stars -= 2; }
            if (stars == 1) { ital = !ital; style(ital ? ITAL : NOITAL); stars = 0; }
            atLineStart = false;
        }

        static void feed(String s) {
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i); i += Character.charCount(cp);
                char c = cp < 0x10000 ? (char) cp : '?';
                if (skipEol) { if (c == '\n') { skipEol = false; atLineStart = true; } continue; }
                if (c == '`') { ticks++; continue; }
                if (c == '*' && !fence) { stars++; continue; }
                applyTicks(c); applyStars(c);
                if (skipEol) { if (c == '\n') { skipEol = false; atLineStart = true; } continue; }
                if (c == '\r') continue;
                if (c == '\n') { newline(); continue; }
                if (fence) { // Codeblock: nichts umbrechen außer bei Zeilenbreite
                    if (col + wordW >= cols() - 3) { flushWord(); out.print("\n"); col = 0; }
                    if (c == ' ') { word.append(' '); wordW++; flushWord(); } else put(cp);
                    atLineStart = false; continue;
                }
                if (atLineStart && c == '#') { heading = true; continue; }
                if (heading && atLineStart && c == ' ') { atLineStart = false; style(BOLD + AMBER); continue; }
                if (atLineStart && c == '-' ) { // Aufzählung "- "
                    if (i < s.length() && s.charAt(i) == ' ') { style(AMBER); put('•'); style(TEXT); i++; atLineStart = false; word.append(' '); wordW++; flushWord(); continue; }
                }
                if (c == ' ' || c == '\t') { flushWord(); if (col > 0) pendingSpace = true; atLineStart = false; continue; }
                atLineStart = false;
                put(cp);
                if (wordW > cols() - 4) flushWord();
            }
        }

        static void endResponse(long ms, String problem) {
            if (Live.on) { Live.turnDone(problem); return; }
            clearSpinner();
            if (oneShot || !outTty) {
                if (respOpen && col >= 0) out.print("\n");
                if (problem != null) System.err.println(problem);
                out.flush(); return;
            }
            if (respOpen) {
                applyTicks(' '); applyStars(' ');
                flushWord();
                if (col > 0) out.print("\n");
                out.print(RESET);
                String t = fmt(ms) + (firstTokenMs >= 0 ? " · erstes Wort " + firstTokenMs + " ms" : "");
                int w = cols();
                out.print(BRONZE + "╰" + rule(Math.max(2, w - visible(t) - 5)) + " " + DIM + t + BRONZE + " ─" + RESET + "\n");
            } else if (problem == null && !sawText) {
                out.print(DIM + "(keine Textantwort · " + fmt(ms) + ")" + RESET + "\n");
            }
            if (problem != null) out.print((problem.equals("Abgebrochen.") ? DIM : RED + "✗ ") + problem + RESET + "\n");
            respOpen = false; col = 0;
            out.flush();
        }
        // Verlaufsanzeige: Antwort ohne Zeitangabe schließen
        static void closeQuiet() {
            applyTicks(' '); applyStars(' '); flushWord();
            if (col > 0) out.print("\n");
            out.print(RESET + BRONZE + "╰" + rule(cols() - 1) + RESET + "\n");
            respOpen = false; col = 0; out.flush();
        }
        static String fmt(long ms) { return ms < 1000 ? ms + " ms" : String.format(Locale.ROOT, "%.1f s", ms / 1000.0); }
    }

    // ================================================================================================
    // Banner und Startfeld
    // ================================================================================================
    static final class Banner {
        static final String[] LOGO = {
            "     ██╗ █████╗ ██████╗ ██╗   ██╗██╗███████╗",
            "     ██║██╔══██╗██╔══██╗██║   ██║██║██╔════╝",
            "     ██║███████║██████╔╝██║   ██║██║███████╗",
            "██   ██║██╔══██║██╔══██╗╚██╗ ██╔╝██║╚════██║",
            "╚█████╔╝██║  ██║██║  ██║ ╚████╔╝ ██║███████║",
            " ╚════╝ ╚═╝  ╚═╝╚═╝  ╚═╝  ╚═══╝  ╚═╝╚══════╝"};
        static final int[] GRAD = {226, 220, 214, 214, 208, 208};
        static final String[][] TOOLS = {
            {"desktop", "scan, click, type, focus, scroll, read, shot, key, open_app, windows"},
            {"browser", "tab_open, tab_list, tab_adopt, tab_release, tab_close, navigate, wait, back"},
            {"sprache", "live, diktat"}};
        static final String[] TIPS = {
            "Unten rechts sind Knöpfe zum Anklicken: Live, Modell, Verlauf, Hilfe.", "Strg+C bricht die laufende Antwort ab, /live öffnet die Live-Ansicht.",
            "!befehl führt einen Shell-Befehl direkt aus.", "Tab vervollständigt /Befehle, Pfeil hoch holt frühere Eingaben.",
            "jarvis -p \"Frage\" gibt eine einzelne Antwort aus."};

        static void print() {
            width = Terminal.width();
            int w = Math.min(width, 150);
            StringBuilder b = new StringBuilder("\n");
            if (w >= 62) for (int i = 0; i < LOGO.length; i++) b.append("\033[38;5;").append(GRAD[i]).append("m").append(color ? LOGO[i] : LOGO[i]).append(RESET).append("\n");
            else b.append(GOLD).append(BOLD).append("JARVIS").append(RESET).append("\n");
            b.append("\n");
            int toolCount = 0; for (String[] t : TOOLS) toolCount += t[1].split(",").length;
            List<String> cmds = new ArrayList<>(), skills = new ArrayList<>();
            for (Map<String, Object> c : commands) { String n = Json.s(c.get("name")); if ("skill".equals(Json.s(c.get("source")))) skills.add(n); else cmds.add(n); }
            String title = " Jarvis CLI v" + VERSION + " · lokal · " + URL.replaceFirst("^ws://", "").replaceFirst("/ui$", "") + " ";
            boolean two = w >= 96;
            int inner = w - 4;
            int leftW = two ? Math.min(58, inner * 11 / 20) : inner, rightW = two ? inner - leftW - 3 : inner;
            List<String> left = new ArrayList<>(), right = new ArrayList<>();
            left.add(AMBER + BOLD + "Verfügbare Werkzeuge" + RESET);
            for (String[] t : TOOLS) left.add(GOLD + t[0] + RESET + DIM + ": " + t[1] + RESET);
            right.add(AMBER + BOLD + "Befehle und Skills" + RESET);
            right.add(GOLD + "befehle" + RESET + DIM + ": " + join(cmds, 14) + RESET);
            right.add(GOLD + "skills" + RESET + DIM + ": " + (skills.isEmpty() ? "–" : join(skills, 10)) + RESET);
            List<String> foot = new ArrayList<>();
            foot.add(DIM + shortModel(model) + " · " + toolCount + " Werkzeuge · " + (cmds.size() + skills.size()) + " Befehle/Skills · /hilfe" + RESET);
            foot.add(DIM + Terminal.cwd() + RESET);
            foot.add(DIM + "Chat: " + (session == null ? "neu" : session.substring(0, Math.min(12, session.length()))) + RESET);
            List<String> body = new ArrayList<>();
            if (two) {
                List<String> l = wrapAll(left, leftW), r = wrapAll(right, rightW);
                int n = Math.max(l.size(), r.size());
                for (int i = 0; i < n; i++) body.add(pad(i < l.size() ? l.get(i) : "", leftW) + BRONZE + " │ " + RESET + pad(i < r.size() ? r.get(i) : "", rightW));
            } else { body.addAll(wrapAll(left, inner)); body.add(""); body.addAll(wrapAll(right, inner)); }
            body.add(""); for (String f : foot) body.addAll(wrapAll(List.of(f), inner));
            b.append(BRONZE).append("╭─").append(GOLD).append(title).append(BRONZE).append(Out.rule(w - 2 - 1 - Out.visible(title))).append("╮").append(RESET).append("\n");
            for (String line : body) b.append(BRONZE).append("│ ").append(RESET).append(pad(line, inner)).append(BRONZE).append(" │").append(RESET).append("\n");
            b.append(BRONZE).append("╰").append(Out.rule(w - 2)).append("╯").append(RESET).append("\n\n");
            b.append(AMBER).append("✦ Tipp: ").append(DIM).append(Out.clip(TIPS[(int) (System.currentTimeMillis() / 60000 % TIPS.length)], w - 10)).append(RESET).append("\n\n");
            Out.raw(b.toString());
        }
        static String join(List<String> l, int max) {
            if (l.isEmpty()) return "–";
            List<String> s = l.size() > max ? l.subList(0, max) : l;
            return String.join(", ", s) + (l.size() > max ? ", +" + (l.size() - max) + " weitere" : "");
        }
        static String pad(String s, int w) { int v = Out.visible(s); return v >= w ? s : s + " ".repeat(w - v); }
        static List<String> wrapAll(List<String> in, int w) {
            List<String> res = new ArrayList<>();
            for (String line : in) {
                if (Out.visible(line) <= w) { res.add(line); continue; }
                // einfacher Umbruch an Kommas/Leerzeichen, Farbe der Zeile bleibt in jedem Stück
                String prefix = line.startsWith("\033") ? line.substring(0, line.indexOf('m') + 1) : "";
                StringBuilder cur = new StringBuilder();
                for (String word : line.split("(?<= )")) {
                    if (Out.visible(cur + word) > w && cur.length() > 0) { res.add(cur.toString().stripTrailing() + RESET); cur = new StringBuilder("  " + prefix); }
                    cur.append(word);
                }
                if (cur.length() > 0) res.add(cur.toString());
            }
            return res;
        }
    }

    // ================================================================================================
    // Eingabefeld (rohes Terminal): Linie, ❯-Zeile, Linie, Statuszeile
    // ================================================================================================
    static final class Editor {
        static StringBuilder buf = new StringBuilder();
        static int cur = 0;
        static boolean blockShown;
        static final List<String> history = new ArrayList<>();
        static int hpos = -1; static String draft = "";
        static long lastCtrlC = 0;
        static final Path HFILE = Path.of(System.getProperty("user.home"), ".jarvis3", "cli-history");

        static void loadHistory() {
            try { if (Files.exists(HFILE)) history.addAll(Files.readAllLines(HFILE, StandardCharsets.UTF_8)); } catch (IOException e) { /* ohne Verlauf weiter */ }
        }
        static void remember(String t) {
            if (t.isBlank() || (!history.isEmpty() && history.get(history.size() - 1).equals(t))) return;
            history.add(t);
            try { Files.createDirectories(HFILE.getParent()); Files.write(HFILE, history.subList(Math.max(0, history.size() - 500), history.size()), StandardCharsets.UTF_8); } catch (IOException e) { /* ignorieren */ }
        }

        static String chip(String label) { return color ? "\033[48;5;238m" + TEXT + " " + label + " " + RESET : "[" + label + "]"; }
        static String statusLine() {
            int w = cols(), T = w - 1; // letzte Spalte frei lassen, sonst bricht das Terminal um
            zones.clear();
            if (!connected) return " " + RED + "✗ nicht verbunden" + RESET;
            String left = " " + GOLD + "✦ " + RESET + AMBER + shortModel(model) + RESET + DIM
                + (firstTokenMs >= 0 && lastRunMs >= 0 ? " · erstes Wort " + firstTokenMs + " ms" : "")
                + " · Sitzung " + clock((System.currentTimeMillis() - sessionStart) / 1000) + " · " + Terminal.cwdShort() + RESET;
            int nb = BUTTONS.length;
            while (nb > 0) { // so viele Knöpfe wie passen (von rechts weglassen)
                int need = 0; for (int i = 0; i < nb; i++) need += Out.visible(chip(BUTTONS[i][1])) + 1;
                if (need + 12 <= T) break;
                nb--;
            }
            int rw = 0; for (int i = 0; i < nb; i++) rw += Out.visible(chip(BUTTONS[i][1])) + 1;
            int leftMax = Math.max(0, T - rw - 1);
            if (Out.visible(left) > leftMax) left = Out.clip(Text.stripAnsi(left), Math.max(0, leftMax));
            StringBuilder b = new StringBuilder(left);
            int x = Out.visible(left) + 1;               // 1-basierte Spalte, ab der der nächste Text steht
            int gap = T - rw - Out.visible(left);
            b.append(" ".repeat(Math.max(0, gap))); x += Math.max(0, gap);
            for (int i = 0; i < nb; i++) {
                String c = chip(BUTTONS[i][1]); int cw = Out.visible(c);
                zones.add(new int[]{x, x + cw - 1, Integer.parseInt(BUTTONS[i][0])});
                b.append(c).append(' '); x += cw + 1;
            }
            return b.toString();
        }
        static String hintLine() {
            String s = buf.toString();
            if (s.startsWith("/") && !s.contains(" ")) {
                List<String> m = matches(s.substring(1));
                if (!m.isEmpty()) {
                    zones.clear();
                    StringBuilder b = new StringBuilder(" ");
                    int w = cols() - 2;
                    for (String n : m) { if (Out.visible(b.toString()) + n.length() + 4 > w) { b.append(DIM).append("…"); break; } b.append(AMBER).append("/").append(n).append(RESET).append("  "); }
                    return b.toString();
                }
            }
            return statusLine();
        }
        static int cols() { return Math.max(40, width); }
        static String clock(long s) { return s < 60 ? s + "s" : s < 3600 ? (s / 60) + "m" + (s % 60) + "s" : (s / 3600) + "h" + ((s % 3600) / 60) + "m"; }

        static List<String> allCommands() {
            LinkedHashSet<String> s = new LinkedHashSet<>(Commands.LOCAL.keySet());
            for (Map<String, Object> c : commands) s.add(Json.s(c.get("name")));
            s.removeIf(String::isEmpty);
            return new ArrayList<>(s);
        }
        static List<String> matches(String prefix) {
            List<String> r = new ArrayList<>();
            for (String n : allCommands()) if (n.startsWith(prefix)) r.add(n);
            return r;
        }

        // Block neu zeichnen; Cursor steht danach in der Eingabezeile
        static void drawBlock() {
            if (Live.on || Picker.on) return;
            width = Terminal.widthCached();
            int w = cols();
            StringBuilder b = new StringBuilder();
            b.append(DIMMER).append(Out.rule(w)).append(RESET).append("\n");
            b.append("\n");
            b.append(DIMMER).append(Out.rule(w)).append(RESET).append("\n");
            b.append(hintLine());
            b.append("\033[2A");
            blockShown = true;
            Out.raw(b.toString());
            redrawInput();
            if (tty) Out.raw("\033[6n"); // Terminal meldet die Zeile des Eingabefeldes (für Klicks auf die Knöpfe)
        }
        static void clearBlock() {
            if (!blockShown || Live.on || Picker.on) return;
            Out.raw("\r\033[1A\033[J");
            blockShown = false;
        }
        static void refreshStatus() { if (blockShown && !Live.on && !Picker.on) Out.raw("\0337\033[2B\r\033[2K" + hintLine() + "\0338"); }

        static int[] window() { // [start, end) der sichtbaren Zeichen
            int avail = cols() - 3;
            String s = buf.toString();
            int start = 0;
            while (Text.width(s.substring(start, cur)) > avail - 1 && start < cur) start += Character.charCount(s.codePointAt(start));
            int end = start, wd = 0;
            while (end < s.length()) { int cp = s.codePointAt(end); int cw = Text.cw(cp); if (wd + cw > avail) break; wd += cw; end += Character.charCount(cp); }
            return new int[]{start, end};
        }
        static void redrawInput() {
            if (!blockShown) return;
            int[] win = window();
            String s = buf.toString();
            String shown = s.substring(win[0], win[1]);
            int curCol = 2 + Text.width(s.substring(win[0], cur));
            Out.raw("\r\033[2K" + AMBER + BOLD + "❯ " + NOBOLD + TEXT + shown + RESET + "\r" + (curCol > 0 ? "\033[" + curCol + "C" : "")
                + "\0337\033[2B\r\033[2K" + hintLine() + "\0338");
        }

        static void insert(String t) { buf.insert(cur, t); cur += t.length(); hpos = -1; redrawInput(); }
        static void setBuf(String t) { buf = new StringBuilder(t); cur = t.length(); redrawInput(); }

        static void complete() {
            String s = buf.toString();
            if (!s.startsWith("/") || s.contains(" ")) return;
            List<String> m = matches(s.substring(1));
            if (m.isEmpty()) return;
            String common = m.get(0);
            for (String n : m) { int i = 0; while (i < common.length() && i < n.length() && common.charAt(i) == n.charAt(i)) i++; common = common.substring(0, i); }
            setBuf("/" + common + (m.size() == 1 ? " " : ""));
        }

        static void enter() {
            String text = buf.toString(); buf.setLength(0); cur = 0; hpos = -1;
            remember(text);
            if (text.isBlank()) { redrawInput(); return; }
            if (text.strip().startsWith("/") || text.strip().startsWith("!")) { clearBlock(); Out.raw(AMBER + BOLD + "❯ " + NOBOLD + TEXT + text + RESET + "\n"); }
            submit(text);
        }

        // ---------- Eingabe: Tastatur- und Mausereignisse ----------
        record Ev(String k, String t, int b, int x, int y) {}
        static Ev ev(String k) { return new Ev(k, "", 0, 0, 0); }
        static int inputRow = 0;                         // Bildschirmzeile der Eingabe (per Cursor-Abfrage)
        static final List<int[]> zones = new ArrayList<>(); // Knöpfe der Statuszeile: {x1, x2, id}

        static Ev read(InputStream in) throws IOException {
            int b = in.read();
            if (b < 0) return ev("eof");
            if (b == 0x1b) return readEsc(in);
            return switch (b) {
                case 13, 10 -> ev("enter"); case 9 -> ev("tab"); case 127, 8 -> ev("backspace");
                case 1 -> ev("home"); case 5 -> ev("end"); case 3 -> ev("ctrl-c"); case 4 -> ev("ctrl-d");
                case 11 -> ev("kill-end"); case 12 -> ev("clear"); case 21 -> ev("kill-start"); case 23 -> ev("kill-word");
                default -> b < 32 ? ev("ignore") : new Ev("char", readUtf8(in, b), 0, 0, 0);
            };
        }

        static Ev readEsc(InputStream in) throws IOException {
            for (int i = 0; i < 10 && in.available() == 0; i++) try { Thread.sleep(3); } catch (InterruptedException e) { return ev("ignore"); }
            if (in.available() == 0) return ev("esc");
            int c = in.read();
            if (c == 'O') { int d = in.read(); return d == 'H' ? ev("home") : d == 'F' ? ev("end") : ev("ignore"); }
            if (c != '[') return switch (c) { case 'b' -> ev("wordleft"); case 'f' -> ev("wordright"); case 127 -> ev("kill-word"); default -> ev("ignore"); };
            StringBuilder p = new StringBuilder(); int f;
            while (true) { f = in.read(); if (f < 0 || (f >= 0x40 && f <= 0x7e)) break; p.append((char) f); }
            String params = p.toString();
            if (f == '~' && params.equals("200")) return new Ev("paste", readPaste(in), 0, 0, 0);
            if (params.startsWith("<") && (f == 'M' || f == 'm')) {   // SGR-Maus: Taste;Spalte;Zeile
                String[] a = params.substring(1).split(";");
                try { if (a.length == 3) return new Ev(f == 'M' ? "mouse" : "mouse-up", "", Integer.parseInt(a[0]), Integer.parseInt(a[1]), Integer.parseInt(a[2])); }
                catch (NumberFormatException e) { /* ignorieren */ }
                return ev("ignore");
            }
            if (f == 'R') {                                          // Antwort auf die Cursor-Abfrage: Zeile;Spalte
                String[] a = params.split(";");
                try { if (a.length == 2) return new Ev("dsr", "", 0, Integer.parseInt(a[1]), Integer.parseInt(a[0])); }
                catch (NumberFormatException e) { /* ignorieren */ }
                return ev("ignore");
            }
            boolean word = params.contains(";5") || params.contains(";3");
            return switch (f) {
                case 'D' -> ev(word ? "wordleft" : "left"); case 'C' -> ev(word ? "wordright" : "right");
                case 'A' -> ev("up"); case 'B' -> ev("down"); case 'H' -> ev("home"); case 'F' -> ev("end");
                case '~' -> switch (params) { case "3" -> ev("delete"); case "1", "7" -> ev("home"); case "4", "8" -> ev("end"); case "5" -> ev("pgup"); case "6" -> ev("pgdn"); default -> ev("ignore"); };
                default -> ev("ignore");
            };
        }

        static String readPaste(InputStream in) throws IOException {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] end = "\033[201~".getBytes(StandardCharsets.US_ASCII);
            while (true) {
                int b = in.read(); if (b < 0) break;
                bo.write(b);
                byte[] a = bo.toByteArray();
                if (a.length >= end.length && Arrays.equals(Arrays.copyOfRange(a, a.length - end.length, a.length), end)) { bo.reset(); bo.write(a, 0, a.length - end.length); break; }
            }
            return bo.toString(StandardCharsets.UTF_8).replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ').replace("\t", " ");
        }

        static String readUtf8(InputStream in, int b) throws IOException {
            int n = b >= 0xF0 ? 3 : b >= 0xE0 ? 2 : b >= 0xC0 ? 1 : 0;
            byte[] bytes = new byte[n + 1]; bytes[0] = (byte) b;
            for (int i = 1; i <= n; i++) bytes[i] = (byte) in.read();
            return new String(bytes, StandardCharsets.UTF_8);
        }

        static void loop() throws IOException {
            loadHistory();
            InputStream in = System.in;
            while (true) {
                Ev e = read(in);
                if (e.k().equals("eof")) quit();
                synchronized (L) {
                    if (Live.on) Live.handle(e);
                    else if (Picker.on) Picker.handle(e);
                    else handle(e);
                }
            }
        }

        static void handle(Editor.Ev e) {
            if (e.k().equals("dsr")) { inputRow = e.y(); return; }
            if (busy) { if (e.k().equals("ctrl-c")) interrupt(); return; }
            switch (e.k()) {
                case "mouse" -> click(e);
                case "enter" -> enter();
                case "ctrl-c" -> ctrlC();
                case "ctrl-d" -> { if (buf.length() == 0) quit(); else if (cur < buf.length()) del(); }
                case "home" -> { cur = 0; redrawInput(); }
                case "end" -> { cur = buf.length(); redrawInput(); }
                case "kill-end" -> { buf.setLength(cur); redrawInput(); }
                case "kill-start" -> { buf.delete(0, cur); cur = 0; redrawInput(); }
                case "kill-word" -> { int st = wordStart(); buf.delete(st, cur); cur = st; redrawInput(); }
                case "clear" -> { Out.raw("\033[2J\033[H"); blockShown = false; drawBlock(); }
                case "tab" -> complete();
                case "backspace" -> { if (cur > 0) { int n = Character.charCount(buf.codePointBefore(cur)); buf.delete(cur - n, cur); cur -= n; hpos = -1; redrawInput(); } }
                case "delete" -> { if (cur < buf.length()) del(); }
                case "left" -> { if (cur > 0) cur -= Character.charCount(buf.codePointBefore(cur)); redrawInput(); }
                case "right" -> { if (cur < buf.length()) cur += Character.charCount(buf.codePointAt(cur)); redrawInput(); }
                case "wordleft" -> { cur = wordStart(); redrawInput(); }
                case "wordright" -> { cur = wordEnd(); redrawInput(); }
                case "up" -> { if (!history.isEmpty()) { if (hpos < 0) { draft = buf.toString(); hpos = history.size(); } if (hpos > 0) { hpos--; setBuf(history.get(hpos)); } } }
                case "down" -> { if (hpos >= 0) { hpos++; if (hpos >= history.size()) { hpos = -1; setBuf(draft); } else setBuf(history.get(hpos)); } }
                case "paste", "char" -> insert(e.t());
                default -> { }
            }
        }

        // Klick auf einen Knopf der Statuszeile
        static void click(Ev e) {
            if ((e.b() & 3) != 0 || e.b() >= 32 || !blockShown || inputRow == 0) return;
            if (e.y() != inputRow + 2) return;
            for (int[] z : zones) if (e.x() >= z[0] && e.x() <= z[1]) { press(z[2]); return; }
        }
        static final String[][] BUTTONS = {{"0", "● Live"}, {"1", "+ Neu"}, {"2", "▾ Modell"}, {"3", "☰ Verlauf"}, {"4", "? Hilfe"}};
        static void press(int id) {
            switch (id) {
                case 0 -> Live.open();
                case 1 -> Commands.run("/neu");
                case 2 -> Commands.run("/modell");
                case 3 -> Commands.run("/verlauf");
                case 4 -> Commands.run("/hilfe");
                default -> { }
            }
        }

        static void del() { int n = Character.charCount(buf.codePointAt(cur)); buf.delete(cur, cur + n); redrawInput(); }
        static int wordStart() { int i = cur; while (i > 0 && buf.charAt(i - 1) == ' ') i--; while (i > 0 && buf.charAt(i - 1) != ' ') i--; return i; }
        static int wordEnd() { int i = cur; while (i < buf.length() && buf.charAt(i) == ' ') i++; while (i < buf.length() && buf.charAt(i) != ' ') i++; return i; }

        static void ctrlC() {
            if (buf.length() > 0) { buf.setLength(0); cur = 0; redrawInput(); lastCtrlC = 0; return; }
            long now = System.currentTimeMillis();
            if (now - lastCtrlC < 1500) quit();
            lastCtrlC = now;
            Out.raw("\0337\033[2B\r\033[2K " + DIM + "Noch einmal Strg+C zum Beenden." + RESET + "\0338");
        }
        static void interrupt() {
            if (stopRequested) return;
            stopRequested = true; stopAt = System.currentTimeMillis();
            Map<String, Object> m = new LinkedHashMap<>(); m.put("type", "stop"); m.put("session", session);
            send(m);
        }
        static void quit() {
            synchronized (L) { if (blockShown) clearBlock(); Out.raw(DIM + "Bis bald.\n" + RESET); }
            Terminal.restore();
            System.exit(0);
        }
    }

    // ================================================================================================
    // Befehle mit Schrägstrich und !shell
    // ================================================================================================
    static final class Commands {
        static final LinkedHashMap<String, String> LOCAL = new LinkedHashMap<>();
        static {
            LOCAL.put("hilfe", "Alle Befehle anzeigen"); LOCAL.put("help", "Alle Befehle anzeigen");
            LOCAL.put("neu", "Neuen Chat beginnen"); LOCAL.put("new", "Neuen Chat beginnen");
            LOCAL.put("stop", "Laufende Antwort abbrechen");
            LOCAL.put("modell", "Modell wählen: /modell <Name> oder ohne Name die Liste"); LOCAL.put("model", "wie /modell");
            LOCAL.put("verlauf", "Frühere Chats auflisten"); LOCAL.put("history", "wie /verlauf");
            LOCAL.put("oeffnen", "Chat öffnen: /oeffnen <Nr oder ID>"); LOCAL.put("open", "wie /oeffnen");
            LOCAL.put("befehle", "Alle Befehle des Daemons"); LOCAL.put("skills", "Verfügbare Skills");
            LOCAL.put("live", "Live-Ansicht mit Sprache öffnen"); LOCAL.put("diktat", "Diktieren an/aus");
            LOCAL.put("maus", "Maus an/aus (aus = Text markieren wie gewohnt)");
            LOCAL.put("beenden", "CLI beenden"); LOCAL.put("quit", "CLI beenden"); LOCAL.put("exit", "CLI beenden");
        }
        static final Set<String> APP_ONLY = Set.of("vorschau", "projekte", "einstellungen", "erweiterungen", "import");

        static void run(String line) {
            String body = line.substring(1).strip();
            String name = body.contains(" ") ? body.substring(0, body.indexOf(' ')) : body;
            String args = body.substring(name.length()).strip();
            switch (name.toLowerCase(Locale.ROOT)) {
                case "hilfe", "help" -> { if (tty) synchronized (L) { Picker.commands(false); } else show(help()); }
                case "beenden", "quit", "exit" -> Editor.quit();
                case "neu", "new" -> {
                    synchronized (L) { session = null; sessionTitle = ""; }
                    send(Map.of("type", "new"));
                    show(DIM + "Neuer Chat." + RESET);
                }
                case "stop" -> { synchronized (L) { if (busy) Editor.interrupt(); } show(DIM + "Nichts zu stoppen." + RESET, false); }
                case "modell", "model" -> modell(args);
                case "verlauf", "history" -> { synchronized (L) { wantHistory = true; } send(Map.of("type", "history")); }
                case "oeffnen", "open", "öffnen" -> oeffnen(args);
                case "befehle" -> { if (tty) synchronized (L) { Picker.commands(false); } else show(listCommands(false)); }
                case "skills" -> { if (tty) synchronized (L) { Picker.commands(true); } else show(listCommands(true)); }
                case "maus" -> {
                    boolean off = args.equalsIgnoreCase("aus") || args.equalsIgnoreCase("off");
                    Out.raw(off ? "\033[?1000l\033[?1006l" : "\033[?1000h\033[?1006h");
                    show(DIM + (off ? "Maus aus – Text lässt sich wie gewohnt markieren." : "Maus an – Knöpfe sind anklickbar.") + RESET);
                }
                case "live" -> { synchronized (L) { if (args.equalsIgnoreCase("aus") || args.equalsIgnoreCase("off")) Live.close(); else Live.open(); } }
                case "diktat" -> {
                    boolean off = dictating || args.equalsIgnoreCase("aus") || args.equalsIgnoreCase("off");
                    dictating = !off;
                    send(Map.of("type", "voice", "mode", off ? "off" : "dictate"));
                    show(DIM + (off ? "Diktat aus." : "Diktat an – das Gesprochene landet im Eingabefeld.") + RESET);
                }
                default -> {
                    if (APP_ONLY.contains(name)) { show(DIM + "/" + name + " gibt es nur in der App." + RESET); return; }
                    boolean known = false;
                    for (Map<String, Object> c : commands) if (name.equals(Json.s(c.get("name")))) known = true;
                    if (!known) { show(RED + "Den Befehl „/" + name + "“ gibt es nicht. /hilfe zeigt alle." + RESET); return; }
                    synchronized (L) { beginRun(); }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("type", "run_command"); m.put("name", name); m.put("args", args); m.put("session", session);
                    send(m);
                }
            }
        }

        // Ausgabe eines Befehls: Block ausblenden, Text drucken, Block wieder zeigen
        static void show(String text) { show(text, true); }
        static void show(String text, boolean draw) {
            synchronized (L) {
                if (Editor.blockShown) Editor.clearBlock();
                if (!text.isEmpty()) Out.raw(text + "\n");
                if (!busy && draw) Editor.drawBlock();
            }
        }

        static String help() {
            StringBuilder b = new StringBuilder(AMBER + BOLD + "Befehle" + RESET + "\n");
            Set<String> shown = new HashSet<>();
            for (var e : LOCAL.entrySet()) {
                if (e.getValue().startsWith("wie ") || !shown.add(e.getValue())) continue;
                b.append("  ").append(GOLD).append(String.format("%-12s", "/" + e.getKey())).append(RESET).append(DIM).append(e.getValue()).append(RESET).append("\n");
            }
            b.append("  ").append(GOLD).append(String.format("%-12s", "!befehl")).append(RESET).append(DIM).append("Shell-Befehl lokal ausführen").append(RESET).append("\n");
            b.append(DIM + "Weitere Befehle und Skills des Daemons: /befehle, /skills." + RESET);
            return b.toString();
        }

        static String listCommands(boolean skills) {
            StringBuilder b = new StringBuilder(AMBER + BOLD + (skills ? "Skills" : "Befehle des Daemons") + RESET + "\n");
            int n = 0;
            for (Map<String, Object> c : commands) {
                boolean isSkill = "skill".equals(Json.s(c.get("source")));
                if (isSkill != skills) continue;
                n++;
                b.append("  ").append(GOLD).append(String.format("%-22s", "/" + Json.s(c.get("name")))).append(RESET).append(DIM).append(Out.clip(Json.s(c.get("description")), Math.max(20, width - 28))).append(RESET).append("\n");
            }
            if (n == 0) b.append(DIM + "  (keine)" + RESET + "\n");
            return b.toString().stripTrailing();
        }

        static void setModel(String pick) {
            Map<String, Object> st = new LinkedHashMap<>(); st.put("model", pick);
            Map<String, Object> m = new LinkedHashMap<>(); m.put("type", "settings"); m.put("settings", st);
            send(m);
            model = pick;
            if (Editor.blockShown) Editor.refreshStatus();
        }
        static void modell(String args) {
            if (args.isEmpty() && tty) { synchronized (L) { Picker.models(); } return; }
            if (args.isEmpty()) {
                StringBuilder b = new StringBuilder(AMBER + BOLD + "Modelle" + RESET + DIM + "  (aktuell: " + model + ")" + RESET + "\n");
                String group = null;
                synchronized (L) {
                    for (Map<String, Object> m : models) {
                        String g = Json.s(m.get("group"));
                        if (!g.equals(group)) { group = g; b.append("  ").append(GOLD).append(g.isEmpty() ? "Modelle" : g).append(RESET).append("\n"); }
                        String id = Json.s(m.get("id"));
                        b.append("    ").append(id.equals(model) ? AMBER + "★ " : "  ").append(TEXT).append(id).append(RESET).append("\n");
                    }
                    if (models.isEmpty()) b.append(DIM + "  (der Daemon hat keine Liste geschickt)" + RESET + "\n");
                }
                show(b.toString().stripTrailing()); return;
            }
            String pick = null; int hits = 0;
            synchronized (L) {
                for (Map<String, Object> m : models) { String id = Json.s(m.get("id")); if (id.equalsIgnoreCase(args)) { pick = id; hits = 1; break; } if (id.toLowerCase(Locale.ROOT).contains(args.toLowerCase(Locale.ROOT))) { pick = id; hits++; } }
            }
            if (hits == 0) { show(RED + "Kein Modell passt zu „" + args + "“. /modell zeigt die Liste." + RESET); return; }
            if (hits > 1) { show(RED + "„" + args + "“ passt auf mehrere Modelle – bitte genauer." + RESET); return; }
            Map<String, Object> st = new LinkedHashMap<>(); st.put("model", pick);
            Map<String, Object> m = new LinkedHashMap<>(); m.put("type", "settings"); m.put("settings", st);
            send(m);
            synchronized (L) { model = pick; }
            show(DIM + "Modell: " + RESET + AMBER + pick + RESET);
        }

        static void oeffnen(String args) {
            if (args.isEmpty()) { show(RED + "Welchen Chat? /verlauf zeigt die Nummern." + RESET); return; }
            String id = args;
            synchronized (L) {
                if (args.matches("\\d+")) {
                    int i = Integer.parseInt(args) - 1;
                    if (i < 0 || i >= sessions.size()) { Out.notice("Diese Nummer gibt es nicht. /verlauf zeigt die Liste.", RED); Editor.drawBlock(); return; }
                    id = Json.s(sessions.get(i).get("id"));
                }
            }
            send(Map.of("type", "open", "id", id));
        }

        static void printHistory() {
            if (Editor.blockShown) Editor.clearBlock();
            StringBuilder b = new StringBuilder(AMBER + BOLD + "Frühere Chats" + RESET + "\n");
            int i = 0;
            for (Map<String, Object> s : sessions) {
                i++;
                boolean active = Boolean.TRUE.equals(s.get("active")), running = Boolean.TRUE.equals(s.get("running"));
                b.append("  ").append(DIM).append(String.format("%2d ", i)).append(RESET).append(active ? AMBER + "● " : "  ").append(TEXT)
                    .append(Out.clip(Json.s(s.get("title")), Math.max(20, width - 14))).append(running ? DIM + "  (läuft)" : "").append(RESET).append("\n");
                if (i >= 30) break;
            }
            if (sessions.isEmpty()) b.append(DIM + "  (keine)" + RESET + "\n");
            b.append(DIM + "Öffnen mit /oeffnen <Nr>." + RESET + "\n");
            Out.raw(b.toString());
            if (!busy) Editor.drawBlock();
        }

        static void printMessages(List<?> l) {
            if (Editor.blockShown) Editor.clearBlock();
            Out.raw(DIM + "── Chat geöffnet ──" + RESET + "\n");
            for (Object o : l) {
                if (!(o instanceof Map<?, ?> m)) continue;
                String role = Json.s(m.get("role")), text = Json.s(m.get("text"));
                if (text.isBlank()) continue;
                if ("user".equals(role)) Out.raw(AMBER + BOLD + "❯ " + NOBOLD + TEXT + text.strip() + RESET + "\n");
                else {
                    Out.resetRun(); Out.header(); Out.feed(text.strip()); Out.closeQuiet();
                }
            }
            if (!busy) Editor.drawBlock();
        }

        // !befehl: lokal in der Shell ausführen (ohne Modell)
        static void shell(String cmd) {
            if (cmd.isEmpty()) return;
            synchronized (L) { if (Editor.blockShown) Editor.clearBlock(); Out.raw(AMBER + BOLD + "! " + NOBOLD + TEXT + cmd + RESET + "\n"); }
            StringBuilder res = new StringBuilder(); int code = -1;
            try {
                Process p = new ProcessBuilder("sh", "-c", cmd).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new File("/dev/null"))).start();
                byte[] data = p.getInputStream().readAllBytes();
                code = p.waitFor();
                res.append(new String(data, StandardCharsets.UTF_8));
            } catch (Exception e) { res.append(e.getMessage()); }
            String t = res.toString().stripTrailing();
            if (t.length() > 8000) t = t.substring(0, 8000) + "\n… (gekürzt)";
            synchronized (L) {
                if (!t.isEmpty()) Out.raw(DIM + t.replace("\n", "\r\n") + RESET + "\r\n");
                if (code != 0) Out.raw(RED + "Beendet mit Code " + code + RESET + "\r\n");
                Editor.drawBlock();
            }
        }
    }


    // ================================================================================================
    // Live-Ansicht (Vollbild wie die Live-Seite der App): Wellen, Untertitel, anklickbare Knöpfe
    // ================================================================================================
    static final class Live {
        static boolean on, muted;
        static String st = "listening";                // listening | hearing | thinking | speaking
        static String caption = "", kind = "user", notice = null, userText = "";
        static double micRaw, outRaw, micLvl, outLvl;
        static final StringBuilder spokenText = new StringBuilder(), reply = new StringBuilder();
        static final List<String[]> log = new ArrayList<>();      // {Nutzer, Antwort} für das Protokoll nach dem Beenden
        static final List<int[]> zones = new ArrayList<>();       // {x1, x2, y1, y2, id}
        static final int[] BLUE = {75, 69, 63, 61}, PINK = {211, 175, 139, 97};

        static void open() {
            if (on) return;
            if (!connected) { Out.notice("Nicht verbunden.", RED); Editor.drawBlock(); return; }
            if (!tty) return;
            Editor.zones.clear();
            on = true; muted = false; st = "listening"; caption = ""; kind = "user"; userText = ""; micLvl = outLvl = micRaw = outRaw = 0;
            notice = speechUp ? null : "Das Sprachmodul startet gerade (ca. 30 s). Live beginnt, sobald es bereit ist.";
            log.clear(); spokenText.setLength(0); reply.setLength(0);
            width = Terminal.width();
            Out.raw("\033[?1049h\033[?25l\033[2J");
            send(Map.of("type", "voice", "mode", "live"));
            render();
        }

        static void close() {
            if (!on) return;
            on = false;
            send(Map.of("type", "voice", "mode", dictating ? "dictate" : "off"));
            Out.raw("\033[?25h\033[?1049l");
            Editor.clearBlock();
            if (!log.isEmpty()) Out.raw(DIM + "── Live-Gespräch ──" + RESET + "\n");
            for (String[] t : log) {
                if (!t[0].isBlank()) Out.raw(AMBER + BOLD + "❯ " + NOBOLD + TEXT + t[0].strip() + RESET + "\n");
                if (!t[1].isBlank()) { Out.resetRun(); Out.header(); Out.feed(t[1].strip()); Out.closeQuiet(); }
            }
            log.clear();
            if (busy) { send(Map.of("type", "stop")); busy = false; stopRequested = false; Out.resetRun(); } // laufende Antwort beenden, Rest-Ereignisse ignorieren
            Editor.drawBlock();
        }

        // ---- Ereignisse ----
        static void heard(String text) { userText = text; caption = text; kind = "user"; st = "thinking"; reply.setLength(0); spokenText.setLength(0); }
        static void delta(String t) {
            reply.append(t);
            if (!spokenReplies) { caption = tail(reply.toString(), 260); kind = "jarvis"; }
        }
        static void spoken(String sentence) {
            if (sentence.isBlank()) return;
            spokenText.append(sentence.strip()).append(' ');
            caption = tail(spokenText.toString().strip(), 260); kind = "jarvis"; st = "speaking";
        }
        static void unspoken(String text) { caption = tail(text, 260); kind = "jarvis"; }
        static void turnDone(String problem) {
            if (!userText.isBlank() || reply.length() > 0) log.add(new String[]{userText, reply.toString()});
            userText = ""; reply.setLength(0); spokenText.setLength(0);
            if (!muted && !"speaking".equals(st)) st = "listening";
            if (problem != null && !problem.equals("Abgebrochen.")) notice = problem;
        }
        static void speech(Map<String, Object> m) {
            String ev = Json.s(m.get("event"));
            if (ev.equals("ready")) { speechUp = true; if (on && notice != null && notice.startsWith("Das Sprachmodul")) notice = null; return; }
            if (!on) { // Diktat: Gesprochenes ins Eingabefeld
                if (dictating && ev.equals("final") && !busy && Editor.blockShown) { String t = Json.s(m.get("text")).strip(); if (!t.isEmpty()) Editor.insert(t + " "); }
                return;
            }
            switch (ev) {
                case "level" -> { if (m.get("mic") instanceof Number n) micRaw = Math.max(micRaw, n.doubleValue()); if (m.get("out") instanceof Number n) outRaw = Math.max(outRaw, n.doubleValue()); }
                case "speech_start" -> { if (!"speaking".equals(st) && !"thinking".equals(st)) st = "hearing"; }
                case "partial", "final" -> { String t = Json.s(m.get("text")).strip(); if (!t.isEmpty()) { caption = t; kind = "user"; if (!"speaking".equals(st)) st = "hearing"; } }
                case "say_start" -> st = "speaking";
                case "say_end" -> { st = "listening"; }
                default -> { }
            }
        }
        static String tail(String s, int n) {
            if (s.length() <= n) return s;
            String t = s.substring(s.length() - n); int sp = t.indexOf(' ');
            return sp >= 0 && sp < 30 ? t.substring(sp + 1) : t;
        }

        // ---- Eingabe ----
        static void handle(Editor.Ev e) {
            switch (e.k()) {
                case "esc", "ctrl-c" -> close();
                case "char" -> { String c = e.t(); if (c.equalsIgnoreCase("q")) close(); else if (c.equals(" ") || c.equalsIgnoreCase("m")) mute(); else if (c.equalsIgnoreCase("i")) interrupt(); }
                case "mouse" -> {
                    if ((e.b() & 3) != 0 || e.b() >= 32) return;
                    for (int[] z : zones) if (e.x() >= z[0] && e.x() <= z[1] && e.y() >= z[2] && e.y() <= z[3]) { press(z[4]); return; }
                }
                default -> { }
            }
        }
        static void press(int id) { switch (id) { case 0 -> mute(); case 1 -> interrupt(); case 2 -> close(); default -> { } } }
        static void mute() { muted = !muted; send(Map.of("type", "voice", "mode", muted ? "muted" : "live")); render(); }
        static void interrupt() {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("type", "stop"); m.put("session", session); send(m);
            st = "listening";
        }

        // ---- Zeichnen ----
        static String center(String s, int W) { int v = Out.visible(s); return " ".repeat(Math.max(0, (W - 1 - v) / 2)) + s; }
        static String fg(int c) { return color ? "\033[38;5;" + c + "m" : ""; }

        // Zeichenraster: Hintergrund, Vordergrund, Zeichen pro Zelle (bg/fg = -1: Standard)
        static int[][] gbg, gfg; static char[][] gch;
        static void put(int row, int x, String s, int fgc, int bgc, boolean bold) {
            if (row < 0 || row >= gch.length) return;
            for (int i = 0; i < s.length(); ) {
                int cp = s.codePointAt(i); i += Character.charCount(cp);
                int w = Text.cw(cp);
                if (x < 0 || x + w > gch[row].length) { x += w; continue; }
                gch[row][x] = (char) cp; gfg[row][x] = fgc | (bold ? 1 << 20 : 0);
                if (bgc >= 0) gbg[row][x] = bgc;
                if (w == 2) { gch[row][x + 1] = '\0'; if (bgc >= 0) gbg[row][x + 1] = bgc; }
                x += w;
            }
        }
        static void putC(int row, String s, int fgc, boolean bold) { put(row, Math.max(0, (gch[0].length - Text.width(s)) / 2), s, fgc, -1, bold); }
        static final int[] GLOW = {234, 235, 53, 89, 90, 125, 132, 169};

        static void render() {
            int W = Math.max(40, width), H = Math.max(14, height);
            double t = System.currentTimeMillis() / 1000.0;
            micLvl = Math.max(micLvl * 0.82, micRaw); outLvl = Math.max(outLvl * 0.82, outRaw); micRaw = outRaw = 0;
            gbg = new int[H][W]; gfg = new int[H][W]; gch = new char[H][W];
            for (int r = 0; r < H; r++) { Arrays.fill(gbg[r], -1); Arrays.fill(gfg[r], -1); Arrays.fill(gch[r], ' '); }

            // Leuchten von unten (blau = Mikrofon, rosa = Ausgabe), wie auf der Live-Seite
            if (color) {
                double lvl = Math.min(1, Math.max(muted ? 0 : micLvl, outLvl) * 3);
                double base = 0.38 + 0.04 * Math.sin(t * 1.3), height1 = Math.min(0.85, base + lvl * 0.4) * H;
                boolean pink = st.equals("speaking") || outLvl > micLvl;
                for (int r = 0; r < H; r++) {
                    double up = (H - 1 - r);                              // Abstand vom unteren Rand
                    for (int x = 0; x < W; x++) {
                        double dx = (x - W / 2.0) / (W / 2.0);
                        double wob = 1 + 0.12 * Math.sin(t * 1.1 + x * 0.09) + 0.08 * Math.sin(t * 0.7 - x * 0.17);
                        double reach = height1 * wob * (1 - 0.45 * dx * dx);
                        double v = 1 - up / Math.max(1, reach);
                        if (v <= 0) continue;
                        int idx = (int) Math.min(GLOW.length - 1, Math.round(v * (GLOW.length - 1) * (muted ? 0.45 : 1)));
                        int c = GLOW[idx];
                        if (!pink && !muted && idx >= 2) c = new int[]{17, 18, 19, 24, 25, 61, 68, 75}[idx];   // kühle Variante
                        gbg[r][x] = c;
                    }
                }
            }

            // Kopf: Modell links, "● Live"-Pille oben in der Mitte
            put(0, 1, "✦ Jarvis", 214, -1, true);
            String mdl = shortModel(model); put(0, W - 1 - Text.width(mdl), mdl, 245, -1, false);
            boolean dotOn = ((int) (t * 1.6)) % 2 == 0;
            String pill = "  ● Live  ", pl = " ";
            int px = (W - Text.width(pill)) / 2;
            put(1, px, " ".repeat(Text.width(pill)), 255, 236, false);
            put(1, px, pill, 252, 236, false);
            put(1, px + 2, "●", dotOn ? 211 : 132, 236, false);

            // Untertitel groß in der Mitte
            int btnH = color ? 3 : 1;
            int btnTop = H - 4 - btnH;                                  // obere Kante der Knöpfe
            int capN = H >= 26 ? 4 : 3;
            int cw = Math.min(W - 12, 64);
            String state;
            if (!speechUp) state = "Sprachmodul startet …";
            else if (muted) state = "Stumm – ich höre nicht zu";
            else switch (st) {
                case "hearing" -> state = "Ich höre dich …";
                case "thinking" -> state = SPIN[(int) (System.currentTimeMillis() / 100) % SPIN.length] + " Denke nach …";
                case "speaking" -> state = "Jarvis spricht";
                default -> state = "Ich höre zu …";
            }
            List<String> lines = caption.isEmpty() ? List.of(state) : wrap(caption, cw);
            int from = Math.max(0, lines.size() - capN), n = lines.size() - from;
            int top = Math.max(3, (btnTop - 3 - n) / 2 + 1);
            for (int i = 0; i < n; i++) {
                String ln = lines.get(from + i);
                int c = caption.isEmpty() ? 250 : (kind.equals("jarvis") ? 255 : 146);
                putC(top + i, ln, c, !caption.isEmpty() && kind.equals("jarvis"));
            }
            if (!caption.isEmpty()) putC(top + n + 1, state, 244, false);
            if (notice != null) putC(btnTop - 2, Out.clip(notice, W - 8), 214, false);

            // Runde Knöpfe: Mikrofon, Unterbrechen, Beenden
            zones.clear();
            String[] icon = {muted ? "🎙" : "●", "❚❚", "✕"};
            String[] names = {muted ? "Mikrofon an" : "Stumm", "Unterbrechen", "Beenden"};
            int[] bg = {muted ? 136 : 238, 238, 124}, fgc = {muted ? 16 : 252, 252, 255};
            int bw = color ? 9 : 0, gap = 3;
            int total = 3 * Math.max(bw, 14) + 2 * gap;
            int slot = Math.max(bw, 14), x0 = Math.max(1, (W - total) / 2);
            for (int i = 0; i < 3; i++) {
                int bx = x0 + i * (slot + gap) + (slot - bw) / 2;
                if (color) {
                    put(btnTop, bx + 1, " ".repeat(bw - 2), bg[i], bg[i], false);
                    put(btnTop, bx, "▄", bg[i], -1, false); put(btnTop, bx + bw - 1, "▄", bg[i], -1, false);
                    put(btnTop + 1, bx, " ".repeat(bw), fgc[i], bg[i], true);
                    put(btnTop + 1, bx + (bw - Text.width(icon[i])) / 2, icon[i], fgc[i], bg[i], true);
                    put(btnTop + 2, bx + 1, " ".repeat(bw - 2), bg[i], bg[i], false);
                    put(btnTop + 2, bx, "▀", bg[i], -1, false); put(btnTop + 2, bx + bw - 1, "▀", bg[i], -1, false);
                    // gerundete Ecken: Ober-/Unterkante als Halbblöcke, nur die Mitte voll
                    for (int k = 1; k < bw - 1; k++) { gch[btnTop][bx + k] = '▄'; gfg[btnTop][bx + k] = bg[i]; gbg[btnTop][bx + k] = glowAt(btnTop, bx + k); gch[btnTop + 2][bx + k] = '▀'; gfg[btnTop + 2][bx + k] = bg[i]; gbg[btnTop + 2][bx + k] = glowAt(btnTop + 2, bx + k); }
                    zones.add(new int[]{bx, bx + bw - 1, btnTop + 1, btnTop + 3, i});
                    int lx = x0 + i * (slot + gap) + (slot - Text.width(names[i])) / 2;
                    put(btnTop + 3, lx, names[i], 252, -1, false);
                } else {
                    String b = "[ " + names[i] + " ]"; int tx = x0 + i * (slot + gap);
                    put(btnTop, tx, b, 255, -1, true);
                    zones.add(new int[]{tx, tx + Text.width(b) - 1, btnTop + 1, btnTop + 1, i});
                }
            }
            putC(H - 2, "Esc beendet · Leertaste stumm · I unterbricht", 244, false);

            StringBuilder o = new StringBuilder("\033[H");
            for (int r = 0; r < H; r++) {
                int lb = -2, lf = -2;
                for (int x = 0; x < W; x++) {
                    char c = gch[r][x]; if (c == '\0') continue;
                    int b = gbg[r][x], f = gfg[r][x];
                    if (color && (b != lb || f != lf)) {
                        o.append("\033[0m");
                        if (b >= 0) o.append("\033[48;5;").append(b).append('m');
                        if (f >= 0) o.append(f >> 20 != 0 ? "\033[1m" : "").append("\033[38;5;").append(f & 0xFFFFF).append('m');
                        lb = b; lf = f;
                    }
                    o.append(c);
                }
                o.append(color ? "\033[0m" : "").append("\033[K");
                if (r < H - 1) o.append('\n');
            }
            Out.raw(o.toString());
        }
        static int glowAt(int r, int x) { return gbg[r][x]; }

        static final double[][] WAVES = {{1.1, 1.0, 1.0}, {1.7, -1.3, .72}, {2.6, 1.8, .5}, {0.8, -.7, .85}}; // Frequenz, Tempo, Anteil
        static void wave(char[][] g, int[][] col, double amp, int[] colors, double shift, double t) {
            int R = g.length, C = g[0].length;
            for (int k = WAVES.length - 1; k >= 0; k--) {
                double[] w = WAVES[k];
                for (int x = 0; x < C; x++) {
                    double u = x / (double) (C - 1), env = Math.pow(Math.sin(Math.PI * u), 1.6);
                    double yv = Math.sin(u * Math.PI * 2 * w[0] * 1.5 + t * w[1] + shift) * env * w[2] * amp;
                    double center = (2 * R - 1) / 2.0;
                    int sub = (int) Math.round(center - yv * center);
                    sub = Math.max(0, Math.min(2 * R - 1, sub));
                    g[sub / 2][x] = sub % 2 == 0 ? '▀' : '▄';
                    col[sub / 2][x] = colors[k];
                }
            }
        }
        static List<String> wrap(String s, int w) {
            List<String> res = new ArrayList<>(); StringBuilder cur = new StringBuilder();
            for (String word : s.split("\\s+")) {
                if (word.isEmpty()) continue;
                if (cur.length() > 0 && Text.width(cur + " " + word) > w) { res.add(cur.toString()); cur = new StringBuilder(); }
                if (cur.length() > 0) cur.append(' ');
                cur.append(word);
            }
            if (cur.length() > 0) res.add(cur.toString());
            return res;
        }
    }

    // ================================================================================================
    // Auswahlliste (Vollbild): Modelle, Chats, Befehle – mit Maus, Pfeiltasten und Tippen zum Filtern
    // ================================================================================================
    static final class Picker {
        static boolean on;
        static String title = "", hint = "";
        static List<String[]> items = new ArrayList<>();      // {Text, Zusatz, Wert}
        static Consumer<String> action;
        static String filter = "";
        static int sel, top;
        static final List<String> deferred = new ArrayList<>();
        static int listTop = 3, listRows = 10;

        static void open(String t, List<String[]> its, int pre, Consumer<String> act) {
            if (on || Live.on) return;
            title = t; items = its; action = act; filter = ""; sel = Math.max(0, pre); top = 0;
            width = Terminal.width();
            Editor.zones.clear();
            on = true;
            Out.raw("\033[?1049h\033[?25l\033[2J");
            render();
        }
        static void close() {
            if (!on) return;
            on = false;
            Out.raw("\033[?25h\033[?1049l");
            Editor.clearBlock();
            for (String d : deferred) Out.raw(AMBER + "ⓘ " + d + RESET + "\n");
            deferred.clear();
            Editor.drawBlock();
        }
        static List<String[]> shown() {
            if (filter.isEmpty()) return items;
            String f = filter.toLowerCase(Locale.ROOT); List<String[]> r = new ArrayList<>();
            for (String[] it : items) if ((it[0] + " " + it[1]).toLowerCase(Locale.ROOT).contains(f)) r.add(it);
            return r;
        }
        static void choose() {
            List<String[]> l = shown();
            if (sel < 0 || sel >= l.size()) return;
            String v = l.get(sel)[2]; Consumer<String> a = action;
            close();
            a.accept(v);
        }
        static void move(int d) { int n = shown().size(); if (n == 0) return; sel = Math.max(0, Math.min(n - 1, sel + d)); scroll(); render(); }
        static void scroll() { if (sel < top) top = sel; if (sel >= top + listRows) top = sel - listRows + 1; }

        static void handle(Editor.Ev e) {
            switch (e.k()) {
                case "esc", "ctrl-c" -> close();
                case "enter" -> choose();
                case "up" -> move(-1);
                case "down" -> move(1);
                case "pgup" -> move(-listRows);
                case "pgdn" -> move(listRows);
                case "home" -> { sel = 0; scroll(); render(); }
                case "end" -> { sel = Math.max(0, shown().size() - 1); scroll(); render(); }
                case "backspace" -> { if (!filter.isEmpty()) { filter = filter.substring(0, filter.length() - 1); sel = 0; top = 0; render(); } }
                case "char" -> { filter += e.t(); sel = 0; top = 0; render(); }
                case "mouse" -> {
                    int b = e.b();
                    if (b == 64) { move(-3); return; }
                    if (b == 65) { move(3); return; }
                    if ((b & 3) != 0 || b >= 32) return;
                    int idx = top + (e.y() - 1 - listTop);
                    if (e.y() - 1 >= listTop && e.y() - 1 < listTop + listRows && idx < shown().size()) { sel = idx; choose(); }
                    else if (e.y() == height) close(); // Fußzeile = Schließen
                }
                default -> { }
            }
        }

        static void render() {
            int W = Math.max(40, width), H = Math.max(10, height);
            listRows = Math.max(3, H - listTop - 3);
            scroll();
            List<String[]> l = shown();
            String[] rows = new String[H]; Arrays.fill(rows, "");
            String lhs = " " + GOLD + BOLD + "✦ " + title + RESET, rhs = DIM + l.size() + " Einträge " + RESET;
            rows[0] = lhs + " ".repeat(Math.max(1, W - 1 - Out.visible(lhs) - Out.visible(rhs))) + rhs;
            rows[1] = " " + DIMMER + Out.rule(W - 2) + RESET;
            rows[2] = " " + AMBER + "Suche: " + RESET + TEXT + filter + RESET + (color ? "\033[7m \033[27m" : "_");
            for (int i = 0; i < listRows; i++) {
                int idx = top + i;
                if (idx >= l.size()) break;
                String[] it = l.get(idx);
                boolean cur = idx == sel;
                String text = " " + (cur ? "❯ " : "  ") + it[0];
                String line = text + (it[1].isEmpty() ? "" : "  " + it[1]);
                line = Out.clip(line, W - 2);
                String padded = line + " ".repeat(Math.max(0, W - 1 - Out.visible(line)));
                rows[listTop + i] = cur ? (color ? "\033[48;5;237m" + AMBER + BOLD + padded + RESET : padded)
                    : TEXT + Out.clip(" " + "  " + it[0], W - 2) + RESET + (it[1].isEmpty() ? "" : DIM + "  " + Out.clip(it[1], Math.max(4, W - 8 - Out.visible(it[0]))) + RESET);
            }
            if (l.isEmpty()) rows[listTop] = DIM + "  Nichts gefunden." + RESET;
            rows[H - 1] = " " + DIM + "Klick oder Enter wählt · Pfeile/Mausrad blättern · Tippen filtert · Esc schließt" + RESET;
            StringBuilder o = new StringBuilder("\033[H");
            for (int i = 0; i < H; i++) { o.append(rows[i]).append("\033[K"); if (i < H - 1) o.append('\n'); }
            Out.raw(o.toString());
        }

        static void models() {
            List<String[]> it = new ArrayList<>(); int pre = 0;
            for (Map<String, Object> m : models) {
                String id = Json.s(m.get("id"));
                if (id.equals(model)) pre = it.size();
                it.add(new String[]{(id.equals(model) ? "★ " : "") + id, Json.s(m.get("group")) + (Boolean.TRUE.equals(m.get("vision")) ? " · sieht Bilder" : ""), id});
            }
            if (it.isEmpty()) { Out.notice("Der Daemon hat keine Modellliste geschickt.", RED); Editor.drawBlock(); return; }
            open("Modell wählen", it, pre, id -> Commands.setModel(id));
        }
        static void sessions() {
            List<String[]> it = new ArrayList<>();
            it.add(new String[]{"+ Neuer Chat", "", "\0neu"});
            for (Map<String, Object> s : sessions) {
                boolean active = Boolean.TRUE.equals(s.get("active")), running = Boolean.TRUE.equals(s.get("running"));
                it.add(new String[]{(active ? "● " : "") + Json.s(s.get("title")), running ? "läuft" : "", Json.s(s.get("id"))});
            }
            open("Frühere Chats", it, 0, id -> { if (id.equals("\0neu")) Commands.run("/neu"); else send(Map.of("type", "open", "id", id)); });
        }
        static void commands(boolean skillsOnly) {
            List<String[]> it = new ArrayList<>(); Set<String> seen = new HashSet<>();
            Set<String> seenDesc = new HashSet<>();
            if (!skillsOnly) for (var e : Commands.LOCAL.entrySet()) if (!e.getValue().startsWith("wie ") && seenDesc.add(e.getValue()) && seen.add(e.getKey())) it.add(new String[]{"/" + e.getKey(), e.getValue(), e.getKey()});
            for (Map<String, Object> c : commands) {
                String n = Json.s(c.get("name")); boolean sk = "skill".equals(Json.s(c.get("source")));
                if (skillsOnly != sk && skillsOnly) continue;
                if (!seen.add(n)) continue;
                it.add(new String[]{"/" + n, Out.clip(Json.s(c.get("description")), 90), n});
            }
            open(skillsOnly ? "Skills" : "Befehle und Skills", it, 0, name -> { Editor.setBuf("/" + name + " "); });
        }
    }

    // ================================================================================================
    // Terminal: rohe Eingabe über stty, Größe
    // ================================================================================================
    static final class Terminal {
        static String saved;
        static int cachedW = 100;
        static String sh(String c) {
            try {
                Process p = new ProcessBuilder("sh", "-c", c).redirectInput(ProcessBuilder.Redirect.INHERIT).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                String s = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
                p.waitFor(); return s;
            } catch (Exception e) { return ""; }
        }
        static void enterRaw() {
            if (!tty) return;
            saved = sh("stty -g < /dev/tty");
            sh("stty -icanon -echo -isig -ixon min 1 time 0 < /dev/tty");
            Out.raw("\033[?2004h\033[?1000h\033[?1006h"); // Einfügen als Block, Mausklicks (SGR) erkennen
            width = width();
        }
        static void restore() {
            if (!tty || saved == null) return;
            Out.raw("\033[?1000l\033[?1006l\033[?2004l\033[?1049l\033[0m\033[?25h");
            sh("stty " + saved + " < /dev/tty");
            saved = null;
        }
        static int width() {
            String s = sh("stty size < /dev/tty");
            String[] p = s.split("\\s+");
            if (p.length == 2) try { cachedW = Math.max(20, Integer.parseInt(p[1])); height = Math.max(8, Integer.parseInt(p[0])); } catch (NumberFormatException e) { /* alter Wert */ }
            else try { cachedW = Integer.parseInt(System.getenv("COLUMNS")); } catch (Exception e) { /* alter Wert */ }
            return cachedW;
        }
        static int widthCached() { return cachedW; }
        static String cwd() { return System.getProperty("user.dir"); }
        static String cwdShort() {
            String c = cwd(), h = System.getProperty("user.home");
            if (c.equals(h)) return "~";
            if (c.startsWith(h + "/")) c = "~" + c.substring(h.length());
            return c.length() > 28 ? "…" + c.substring(c.length() - 27) : c;
        }
    }

    // ================================================================================================
    // Hilfsklassen: Text, JSON
    // ================================================================================================
    static final class Text {
        static String stripAnsi(String s) { return s.replaceAll("\033\\[[0-9;?]*[A-Za-z]|\0337|\0338", ""); }
        static int cw(int cp) {
            if (cp == 0 || cp < 32 || (cp >= 0x300 && cp <= 0x36F) || (cp >= 0x200B && cp <= 0x200F) || cp == 0xFE0F || cp == 0x20E3) return 0;
            if ((cp >= 0x1100 && cp <= 0x115F) || (cp >= 0x2E80 && cp <= 0xA4CF) || (cp >= 0xAC00 && cp <= 0xD7A3) || (cp >= 0xF900 && cp <= 0xFAFF)
                || (cp >= 0xFE30 && cp <= 0xFE6F) || (cp >= 0xFF00 && cp <= 0xFF60) || (cp >= 0xFFE0 && cp <= 0xFFE6) || (cp >= 0x1F300 && cp <= 0x1FAFF) || (cp >= 0x20000 && cp <= 0x3FFFD)) return 2;
            return 1;
        }
        static int width(String s) { int w = 0; for (int i = 0; i < s.length(); ) { int cp = s.codePointAt(i); w += cw(cp); i += Character.charCount(cp); } return w; }
    }

    static final class Json {
        final String s; int i;
        Json(String s) { this.s = s; }
        static Object parse(String s) { Json j = new Json(s); Object v = j.value(); return v; }
        static String s(Object o) { return o == null ? "" : o instanceof Double d && d == Math.rint(d) ? String.valueOf(d.longValue()) : String.valueOf(o); }
        void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        Object value() {
            ws();
            char c = s.charAt(i);
            switch (c) {
                case '{' -> { i++; Map<String, Object> m = new LinkedHashMap<>(); ws(); if (s.charAt(i) == '}') { i++; return m; }
                    while (true) { ws(); String k = string(); ws(); i++; m.put(k, value()); ws(); if (s.charAt(i++) == '}') return m; } }
                case '[' -> { i++; List<Object> l = new ArrayList<>(); ws(); if (s.charAt(i) == ']') { i++; return l; }
                    while (true) { l.add(value()); ws(); if (s.charAt(i++) == ']') return l; } }
                case '"' -> { return string(); }
                case 't' -> { i += 4; return Boolean.TRUE; }
                case 'f' -> { i += 5; return Boolean.FALSE; }
                case 'n' -> { i += 4; return null; }
                default -> { int st = i; while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) i++; return Double.parseDouble(s.substring(st, i)); }
            }
        }
        String string() {
            StringBuilder b = new StringBuilder(); i++;
            while (true) {
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c != '\\') { b.append(c); continue; }
                char e = s.charAt(i++);
                switch (e) {
                    case 'n' -> b.append('\n'); case 't' -> b.append('\t'); case 'r' -> b.append('\r'); case 'b' -> b.append('\b'); case 'f' -> b.append('\f');
                    case 'u' -> { b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; }
                    default -> b.append(e);
                }
            }
        }
        static String write(Object o) {
            StringBuilder b = new StringBuilder(); w(b, o); return b.toString();
        }
        static void w(StringBuilder b, Object o) {
            if (o == null) b.append("null");
            else if (o instanceof String t) { b.append('"'); for (char c : t.toCharArray()) switch (c) { case '"' -> b.append("\\\""); case '\\' -> b.append("\\\\"); case '\n' -> b.append("\\n"); case '\r' -> b.append("\\r"); case '\t' -> b.append("\\t"); default -> { if (c < 32) b.append(String.format("\\u%04x", (int) c)); else b.append(c); } } b.append('"'); }
            else if (o instanceof Map<?, ?> m) { b.append('{'); boolean f = true; for (var e : m.entrySet()) { if (!f) b.append(','); f = false; w(b, String.valueOf(e.getKey())); b.append(':'); w(b, e.getValue()); } b.append('}'); }
            else if (o instanceof List<?> l) { b.append('['); boolean f = true; for (Object x : l) { if (!f) b.append(','); f = false; w(b, x); } b.append(']'); }
            else b.append(o);
        }
    }

    // ================================================================================================
    // Eigenprüfung: java cli/Jarvis.java --selftest
    // ================================================================================================
    static final class SelfTest {
        static int fails;
        static void eq(String name, Object a, Object b) { if (!Objects.equals(a, b)) { fails++; System.out.println("FEHLER " + name + ": " + a + " != " + b); } }
        static void run() {
            noColor();
            eq("json-roundtrip", Json.write(Json.parse("{\"a\":[1,2,{\"b\":\"x\\ny\"}],\"c\":true,\"d\":null}")), "{\"a\":[1.0,2.0,{\"b\":\"x\\ny\"}],\"c\":true,\"d\":null}");
            eq("json-unicode", ((Map<?, ?>) Json.parse("{\"t\":\"\\u00e4\\ud83d\\ude00\"}")).get("t"), "ä😀");
            eq("json-s-zahl", Json.s(5.0), "5");
            eq("breite-cjk", Text.width("a世b"), 4);
            eq("breite-emoji", Text.width("😀"), 2);
            eq("ansi", Text.stripAnsi("\033[1mfett\033[0m"), "fett");
            eq("clip", Out.clip("abcdefghij", 5), "abcd…");
            eq("kurzmodell", shortModel("opencode/deepseek-v4.1-flash:free"), "deepseek-v4.1-flash");
            eq("versionsfeld", VERSION.isEmpty(), false);
            System.out.println(fails == 0 ? "Eigenprüfung ok" : fails + " Fehler");
            System.exit(fails == 0 ? 0 : 1);
        }
    }
}

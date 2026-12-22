import { constants, closeSync, fchmodSync, fstatSync, lstatSync, mkdirSync, openSync, readFileSync, renameSync, unlinkSync, writeFileSync } from "node:fs";
import { userInfo } from "node:os";
import { join } from "node:path";
import { hermesUrl } from "./hermes";
export type BackendConfig = { provider: string; model: string; baseUrl: string; modelBaseUrl: string; modelSupportsVision: boolean };
export const defaultHermesConfig: BackendConfig = { provider: "default", model: "hermes-agent", baseUrl: "http://127.0.0.1:8642", modelBaseUrl: "", modelSupportsVision: false };
export function parseBackendConfig(input: unknown): BackendConfig {
  if (!input || typeof input !== "object" || Array.isArray(input)) throw new Error("Ungültige Backend-Einstellungen");
  const v = input as Record<string, unknown>;
  if (typeof v.provider !== "string" || !/^[\w.-]{1,60}$/.test(v.provider) || typeof v.model !== "string" || !v.model.trim() || v.model.length > 200 || /[\x00-\x1f\x7f]/.test(v.model) || typeof v.baseUrl !== "string" || v.baseUrl.length > 300) throw new Error("Anbieter, Modell oder Adresse ungültig");
  let baseUrl: string;
  try { baseUrl = hermesUrl(v.baseUrl); } catch { throw new Error("Hermes-Gateway-Adresse ungültig"); }
  let modelBaseUrl = "";
  if (v.modelBaseUrl !== undefined && v.modelBaseUrl !== "") {
    if (typeof v.modelBaseUrl !== "string" || v.modelBaseUrl.length > 300) throw new Error("Modellanbieter-Adresse ungültig");
    try {
      const u = new URL(v.modelBaseUrl);
      if (!["http:", "https:"].includes(u.protocol) || u.username || u.password || u.search || u.hash) throw new Error();
      modelBaseUrl = u.toString().replace(/\/$/, "");
    } catch { throw new Error("Modellanbieter-Adresse ungültig"); }
  }
  if (v.modelSupportsVision !== undefined && typeof v.modelSupportsVision !== "boolean") throw new Error("Bildfähigkeit ungültig");
  return { provider: v.provider, model: v.model.trim(), baseUrl, modelBaseUrl, modelSupportsVision: v.modelSupportsVision === true };
}
const WINDOWS = process.platform === "win32";
/** Windows kennt keine 0700-Rechte: Vererbung aus und Zugriff nur für den angemeldeten Benutzer; neue Dateien im Ordner erben das. */
function restrictToUser(dir: string) {
  const system = join(process.env.SystemRoot ?? "C:\\Windows", "System32");
  const who = Bun.spawnSync([join(system, "whoami.exe"), "/user", "/fo", "csv", "/nh"], { stdout: "pipe", stderr: "ignore" }).stdout.toString();
  const sid = /S-1-[\d-]+/.exec(who)?.[0];
  const account = sid ? `*${sid}` : userInfo().username;
  const r = Bun.spawnSync([join(system, "icacls.exe"), dir, "/inheritance:r", "/grant:r", `${account}:(OI)(CI)F`, "/q"], { stdout: "ignore", stderr: "ignore" });
  if (r.exitCode !== 0) throw new Error("Backend-Verzeichnis ist nicht geschützt");
}
// Geschützte Datei (0600, unter Windows per Zugriffsliste nur für den Benutzer), keine Verschlüsselung.
export class BackendStore {
  private dir: string;
  private restricted = false;
  constructor(home: string) { this.dir = join(home, "backend"); }
  private prepare() {
    mkdirSync(this.dir, { recursive: true, mode: 0o700 });
    const s = lstatSync(this.dir);
    if (!s.isDirectory() || s.isSymbolicLink()) throw new Error("Backend-Verzeichnis ist nicht geschützt");
    if (WINDOWS) { if (!this.restricted) { restrictToUser(this.dir); this.restricted = true; } return; }
    if ((s.mode & 0o077) || (typeof process.getuid === "function" && s.uid !== process.getuid())) throw new Error("Backend-Verzeichnis ist nicht geschützt");
  }
  read(name: string): string | undefined {
    this.prepare(); let fd: number;
    try {
      if (WINDOWS && lstatSync(join(this.dir, name)).isSymbolicLink()) throw new Error("Backend-Datei ist nicht geschützt");   // O_NOFOLLOW gibt es dort nicht
      fd = openSync(join(this.dir, name), constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0));
    }
    catch (e: any) { if (e.code === "ENOENT") return undefined; throw e; }
    try { const s = fstatSync(fd); if (!s.isFile() || (!WINDOWS && (s.mode & 0o077)) || (typeof process.getuid === "function" && s.uid !== process.getuid())) throw new Error("Backend-Datei ist nicht geschützt"); return readFileSync(fd, "utf8"); }
    finally { closeSync(fd); }
  }
  write(name: string, value: string) {
    this.prepare(); const temp = join(this.dir, `.${name}.${crypto.randomUUID()}`); let fd: number | undefined;
    try { fd = openSync(temp, constants.O_WRONLY | constants.O_CREAT | constants.O_EXCL | (constants.O_NOFOLLOW ?? 0), 0o600); if (!WINDOWS) fchmodSync(fd, 0o600); writeFileSync(fd, value, "utf8"); closeSync(fd); fd = undefined; renameSync(temp, join(this.dir, name)); }
    finally { if (fd !== undefined) closeSync(fd); try { unlinkSync(temp); } catch {} }
  }
  /** Löscht eine Datei der Ablage (fehlende Datei ist kein Fehler). */
  remove(name: string) { this.prepare(); try { unlinkSync(join(this.dir, name)); } catch (e: any) { if (e.code !== "ENOENT") throw e; } }
  loadConfig(): BackendConfig { const raw = this.read("hermes.json"); return raw === undefined ? { ...defaultHermesConfig } : parseBackendConfig(JSON.parse(raw)); }
  saveConfig(input: unknown): BackendConfig { const config = parseBackendConfig(input); this.write("hermes.json", JSON.stringify(config)); return config; }
  getKey(kind: "server" | "provider" = "server"): string | null { return this.read(kind === "server" ? "hermes.key" : "hermes-provider.key") ?? null; }
  setKey(key: string | null, kind: "server" | "provider" = "server") {
    const name = kind === "server" ? "hermes.key" : "hermes-provider.key";
    this.prepare();
    if (key === null) { try { unlinkSync(join(this.dir, name)); } catch (e: any) { if (e.code !== "ENOENT") throw e; } return; }
    if (typeof key !== "string" || !key.length || key.length > 4096 || /[\r\n\x00]/.test(key)) throw new Error("Ungültiger API-Schlüssel");
    this.write(name, key);
  }
}

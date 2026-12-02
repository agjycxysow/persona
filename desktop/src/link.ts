import { spawn } from "node:child_process";
import { posix, win32 } from "node:path";
import { homedir } from "node:os";
import { existsSync, readFileSync } from "node:fs";
import { linkArguments, publicLinkStatus } from "./link-contract.cjs";
import type { LinkCommand } from "./link-contract.cjs";

export const MAC_BUNDLED_PERSONA_LINK = "/Applications/Persona Link.app/Contents/Helpers/persona-link";

export interface PersonaLinkOptions {
  readonly env?: NodeJS.ProcessEnv | undefined;
  readonly platform?: NodeJS.Platform | undefined;
  readonly exists?: ((path: string) => boolean) | undefined;
  readonly readFile?: ((path: string) => string) | undefined;
  readonly bundledExecutable?: string | undefined;
}

function pathModule(platform: NodeJS.Platform): typeof posix | typeof win32 {
  return platform === "win32" ? win32 : posix;
}

function hasControlChar(value: string): boolean {
  for (let i = 0; i < value.length; i += 1) {
    const code = value.charCodeAt(i);
    if (code < 0x20 || code === 0x7f) return true;
  }
  return false;
}

function hasDotDotSegment(value: string): boolean {
  return value.split("/").includes("..");
}

function validAbsolutePosixPath(value: unknown): string | undefined {
  if (typeof value !== "string" || value.trim() === "") return undefined;
  if (hasControlChar(value) || !value.startsWith("/") || hasDotDotSegment(value)) return undefined;
  const cleaned = posix.normalize(value).replace(/\/+$/, "") || "/";
  return cleaned === "/" ? undefined : cleaned;
}

export function macServiceProfilePath(home = homedir(), env: NodeJS.ProcessEnv = process.env): string {
  const xdg = env.XDG_CONFIG_HOME;
  if (xdg && xdg.startsWith("/") && !hasControlChar(xdg) && !hasDotDotSegment(xdg)) {
    const cleaned = posix.normalize(xdg).replace(/\/+$/, "") || "/";
    return posix.join(cleaned, "persona", "mac-service.json");
  }
  return posix.join(home, ".config", "persona", "mac-service.json");
}

function readMacServicePersonaHome(home: string, options: PersonaLinkOptions): string | undefined {
  const env = options.env ?? process.env;
  const readFile = options.readFile ?? ((path: string) => readFileSync(path, "utf8"));
  try {
    const raw = readFile(macServiceProfilePath(home, env));
    const parsed = JSON.parse(raw) as { persona_home?: unknown };
    return validAbsolutePosixPath(parsed?.persona_home);
  } catch {
    return undefined;
  }
}

export function personaLinkDataDir(home = homedir(), options: PersonaLinkOptions = {}): string {
  const env = options.env ?? process.env;
  const platform = options.platform ?? process.platform;
  const pathMod = pathModule(platform);
  const explicit = env.PERSONA_HOME;
  if (explicit !== undefined) {
    if (explicit === "") return pathMod.join(home, ".persona");
    if (explicit === "~") return home;
    if (explicit.startsWith("~/") || (platform === "win32" && explicit.startsWith("~\\"))) {
      return pathMod.join(home, explicit.slice(2));
    }
    if (pathMod.isAbsolute(explicit)) return pathMod.normalize(explicit);
    return pathMod.join(home, explicit);
  }
  if (platform === "darwin") {
    const configured = readMacServicePersonaHome(home, options);
    if (configured) return configured;
  }
  return pathMod.join(home, ".persona");
}

export function personaLinkEnvironment(home = homedir(), options: PersonaLinkOptions = {}): NodeJS.ProcessEnv {
  const env = options.env ?? process.env;
  const platform = options.platform ?? process.platform;
  if (env.PERSONA_HOME === undefined && platform === "darwin") {
    const configured = readMacServicePersonaHome(home, options);
    if (configured) return { ...env, PERSONA_HOME: configured };
  }
  return { ...env };
}

/** Only the separately installed connector is accepted, never a renderer-provided executable or arbitrary PATH program. */
export function personaLinkExecutable(home = homedir(), options: PersonaLinkOptions = {}): string {
  const platform = options.platform ?? process.platform;
  const pathMod = pathModule(platform);
  const exists = options.exists ?? existsSync;
  const name = platform === "win32" ? "persona-link.exe" : "persona-link";
  const primary = pathMod.join(personaLinkDataDir(home, options), "bin", name);
  if (exists(primary)) return primary;
  const bundled = options.bundledExecutable ?? MAC_BUNDLED_PERSONA_LINK;
  if (platform === "darwin" && exists(bundled)) return bundled;
  return primary;
}

export function linkInstalled(home = homedir(), options: PersonaLinkOptions = {}): boolean {
  const exists = options.exists ?? existsSync;
  return exists(personaLinkExecutable(home, options));
}
export interface CommandResult {
  readonly ok: boolean;
  readonly stdout: string;
  readonly stderr: string;
}

/** Fixed executable and argv: no shell, no arbitrary executable, no token on a command line. */
export function runPersonaLink(
  command: LinkCommand,
  executable = personaLinkExecutable(),
  env: NodeJS.ProcessEnv = personaLinkEnvironment(),
): Promise<CommandResult> {
  const parsed = linkArguments(command);
  if (!parsed) return Promise.resolve({ ok: false, stdout: "", stderr: "Unsupported Link command." });
  return new Promise(resolve => {
    const child = spawn(executable, parsed.args, { shell: false, env: { ...env }, stdio: ["pipe", "pipe", "pipe"] });
    let stdout = "", stderr = "", settled = false;
    const timer = setTimeout(() => { child.kill("SIGTERM"); }, 120_000);
    timer.unref();
    const finish = (result: CommandResult) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      resolve(result);
    };
    child.stdin.on("error", () => {});
    child.stdout.on("data", data => { if (stdout.length < 64 * 1024) stdout += data.toString("utf8").slice(0, 64 * 1024 - stdout.length); });
    child.stderr.on("data", data => { if (stderr.length < 16 * 1024) stderr += data.toString("utf8").slice(0, 16 * 1024 - stderr.length); });
    child.on("error", error => { finish({ ok: false, stdout, stderr: error.message }); });
    child.on("close", code => { finish({ ok: code === 0, stdout, stderr }); });
    if (parsed.stdin) child.stdin.write(parsed.stdin);
    child.stdin.end();
  });
}

export async function linkStatus(home = homedir(), options: PersonaLinkOptions = {}): Promise<Record<string, unknown>> {
  const executable = personaLinkExecutable(home, options);
  const env = personaLinkEnvironment(home, options);
  const result = await runPersonaLink({ action: "status" }, executable, env);
  if (!linkInstalled(home, options)) return { available: false, healthy: false, detail: "Install Persona Link separately to run Agents on this computer." };
  try {
    return { ...publicLinkStatus(JSON.parse(result.stdout)), available: true, healthy: result.ok, detail: result.ok ? undefined : result.stderr };
  } catch {
    return { available: false, healthy: false, detail: result.stderr || "Install Persona Link to run Agents on this computer." };
  }
}

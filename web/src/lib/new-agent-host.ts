// New Agent's launchers follow the engine a start opens in (#19313, docs/integrations/engines.md "Host sets"): on a
// computer with several engines, Open in (or a workspace of another engine) reads that host's launchers
// (GET /machines/{mid}/launchers?host=), and a pick its list lacks gives way to that host's default.
import type { Launcher } from "./types";

/** The host whose launchers the form lists: "" for the computer's default, which the hub answers without `?host=`, so the
 *  default and an explicit pick of it share one read. */
export function listedHost(startHost: string, defaultHost: string): string {
  return startHost && startHost !== defaultHost ? startHost : "";
}

/** The key of one computer's list for one host, which an opening of the form reads once. */
export const hostListKey = (machine: string, host: string) => JSON.stringify([machine, host]);

/** What a host's list does to the launcher picked: "keep" it (the list has it, or none was picked: the default follows the
 *  host), "restore" one a host before could not keep (`carried`) now that this list has it again, or "drop" it for the
 *  host's default, which the form says. */
export function hostListChoice(launcher: string, carried: boolean, launchers: readonly Pick<Launcher, "name">[]): "keep" | "restore" | "drop" {
  if (!launcher) return "keep";
  if (launchers.some((l) => l.name === launcher)) return carried ? "restore" : "keep";
  return "drop";
}

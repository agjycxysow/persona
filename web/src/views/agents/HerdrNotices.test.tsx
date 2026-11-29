// @vitest-environment jsdom
import { act, memo } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { initI18n } from "../../i18n";
import { HerdrWatch } from "../../lib/herdr-notice";
import { applyMachine, refresh, reset } from "../../lib/store";
import type { Machine } from "../../lib/types";
import { HerdrNotices } from "./HerdrNotices";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const machine: Machine = { id: "m1", name: "Laptop", online: true };
const Notices = memo(HerdrNotices);
let host: HTMLDivElement;
let root: Root;

beforeEach(async () => {
  await initI18n("en");
  vi.useFakeTimers();
  reset();
  vi.spyOn(document, "visibilityState", "get").mockReturnValue("visible");
  vi.stubGlobal("fetch", vi.fn(async (url: string) => new Response(JSON.stringify(
    new URL(url, "http://hub.example.com").pathname === "/api/v1/machines" ? { machines: [machine] } : {},
  ), { headers: { "Content-Type": "application/json" } })));
  await refresh();
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  reset();
  vi.clearAllTimers();
  vi.useRealTimers();
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it("updates a stopped engine's computer name without restarting its poll", async () => {
  const read = vi.fn(async () => ({ autostart: false, running: false, known: true }));
  const watch = new HerdrWatch({ read, start: read });
  await act(async () => root.render(<Notices watch={watch} />));
  expect(host.querySelector('[data-testid="herdr-notice"]')?.textContent).toContain("Laptop");
  expect(read).toHaveBeenCalledTimes(1);

  await act(async () => applyMachine({ ...machine, name: "Renamed computer" }));
  expect(host.querySelector('[data-testid="herdr-notice"]')?.textContent).toContain("Renamed computer");
  expect(host.textContent).not.toContain("Laptop");
  expect(read).toHaveBeenCalledTimes(1);

  await act(async () => applyMachine({ ...machine, online: false }));
  expect(host.querySelector('[data-testid="herdr-notice"]')).toBeNull();
  await act(async () => applyMachine({ ...machine, name: "Back online" }));
  expect(host.querySelector('[data-testid="herdr-notice"]')?.textContent).toContain("Back online");
  expect(read).toHaveBeenCalledTimes(2);
});

it("asks once a minute while shown, and at once when the tab comes back", async () => {
  const read = vi.fn(async () => ({ autostart: false, running: true, known: true }));
  const watch = new HerdrWatch({ read, start: read });
  await act(async () => root.render(<Notices watch={watch} />));
  expect(read).toHaveBeenCalledTimes(1);

  await act(async () => vi.advanceTimersByTime(59_000));
  expect(read).toHaveBeenCalledTimes(1);
  await act(async () => vi.advanceTimersByTime(1_000));
  expect(read).toHaveBeenCalledTimes(2);

  // coming back to the tab still reads right away, without waiting for the next minute
  await act(async () => document.dispatchEvent(new Event("visibilitychange")));
  expect(read).toHaveBeenCalledTimes(3);
});

it("shows the Orca row while the node says Orca is installed and stopped, and drops it when it runs (#17037)", async () => {
  const read = vi.fn(async () => ({ autostart: false, running: true, known: true }));
  const watch = new HerdrWatch({ read, start: read });
  const orca = (state: string, available = false): Machine => ({
    ...machine, engine: "orca", engine_hosts: ["orca"], engine_default: "orca",
    engines: [{ id: "orca", name: "Orca", available, state }],
  });
  await act(async () => applyMachine(orca("stopped")));
  await act(async () => root.render(<Notices watch={watch} />));
  const row = host.querySelector('[data-testid="orca-notice"]');
  expect(row?.textContent).toContain("The agent app (Orca) on Laptop has stopped.");
  expect(row?.textContent).toContain("Open Orca on that computer to reconnect.");
  expect(row?.querySelector("button")).toBeNull(); // Orca is opened on the computer, not from here
  expect(read).not.toHaveBeenCalled(); // no herdr in the set: herdr is not asked

  await act(async () => applyMachine(orca("running", true)));
  expect(host.querySelector('[data-testid="orca-notice"]')).toBeNull();
  await act(async () => applyMachine(orca("missing")));
  expect(host.querySelector('[data-testid="orca-notice"]')).toBeNull();
  await act(async () => applyMachine({ ...orca("stopped"), online: false }));
  expect(host.querySelector('[data-testid="orca-notice"]')).toBeNull();
});

it("restarts the service from its recovery row", async () => {
  const read = vi.fn(async () => ({ autostart: false, running: false, known: true }));
  const start = vi.fn(async () => ({ autostart: false, running: true, known: true }));
  await act(async () => root.render(<Notices watch={new HerdrWatch({ read, start })} />));
  const row = host.querySelector('[data-testid="herdr-notice"]');
  expect(row?.textContent).toContain("The agent service (herdr) on Laptop has stopped.");
  const action = row?.querySelector("button");
  expect(action?.textContent).toBe("Restart");
  await act(async () => action?.click());
  expect(start).toHaveBeenCalledWith(machine.id);
  expect(host.querySelector('[data-testid="herdr-notice"]')).toBeNull();
});

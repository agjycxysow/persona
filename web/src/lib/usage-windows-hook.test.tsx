// @vitest-environment jsdom
// useUsageWindows with replies that come back out of order: the tab coming back to the front starts a second
// request while the first is still out, and only the newest one may decide what the bars show.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UsageAccount } from "./usage-windows";

interface Deferred {
  resolve: (v: unknown) => void;
  reject: (e: unknown) => void;
}
const calls: Deferred[] = [];
vi.mock("./api", async (original) => ({
  ...(await original<typeof import("./api")>()),
  api: () =>
    new Promise((resolve, reject) => {
      calls.push({ resolve, reject });
    }),
}));

import { refreshUsageWindows } from "./usage-refresh";
import { usageCanRefresh, useHiddenUsageProviders, useUsageWindows, useUsageWindowsReady } from "./usage-windows";
import { ApiError } from "./api";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const account = (id: string): UsageAccount => ({ id, provider: "claude", name: id, windows: [], sampled_at: new Date().toISOString() });

function Bars() {
  const accounts = useUsageWindows();
  const ready = useUsageWindowsReady();
  const hidden = useHiddenUsageProviders();
  return <p data-ready={String(ready)} data-hidden={hidden.join(",")}>{accounts.map((a) => a.id).join(",")}</p>;
}

let root: Root | undefined;
let host: HTMLDivElement;
let visibility: DocumentVisibilityState = "visible";

beforeEach(() => {
  calls.length = 0;
  visibility = "visible";
  vi.spyOn(document, "visibilityState", "get").mockImplementation(() => visibility);
  host = document.createElement("div");
  root = createRoot(host);
  act(() => root!.render(<Bars />));
});

afterEach(() => {
  act(() => root?.unmount());
  root = undefined;
  vi.restoreAllMocks();
});

const backToFront = () => act(() => document.dispatchEvent(new Event("visibilitychange")));
const settle = async (f: () => void) => act(async () => f());

describe("useUsageWindows", () => {
  it("shares the request and response across consumers", async () => {
    act(() => root!.render(<><Bars /><Bars /></>));
    expect(calls).toHaveLength(1);
    await settle(() => calls[0].resolve({ accounts: [account("A")] }));
    expect(Array.from(host.querySelectorAll("p"), (p) => p.textContent)).toEqual(["A", "A"]);
    backToFront();
    expect(calls).toHaveLength(2);
  });

  it("passes on canonical hidden providers (#13179), and none from a hub without the field", async () => {
    await settle(() => calls[0].resolve({ accounts: [], hidden_providers: ["Claude", "codex", "agy"] }));
    expect(host.querySelector("p")?.getAttribute("data-hidden")).toBe("claude,codex,antigravity");
    backToFront();
    await settle(() => calls[1].resolve({ accounts: [] }));
    expect(host.querySelector("p")?.getAttribute("data-hidden")).toBe("");
  });

  it("keeps the newer reply when the older one lands after it", async () => {
    expect(calls).toHaveLength(1); // the mount's request, still out
    backToFront();
    expect(calls).toHaveLength(2);
    await settle(() => calls[1].resolve({ accounts: [account("B")] }));
    expect(host.textContent).toBe("B");
    await settle(() => calls[0].resolve({ accounts: [account("A")] }));
    expect(host.textContent).toBe("B");
  });

  it("keeps the bars when an older request fails after a newer one answered", async () => {
    backToFront();
    await settle(() => calls[1].resolve({ accounts: [account("B")] }));
    await settle(() => calls[0].reject(new Error("hub unreachable")));
    expect(host.textContent).toBe("B");
  });

  it("clears the bars only on a 404: an older hub has no such route, anything else keeps them", async () => {
    await settle(() => calls[0].resolve({ accounts: [account("A")] }));
    expect(host.textContent).toBe("A");
    backToFront();
    await settle(() => calls[1].reject(new TypeError("flaky link")));
    expect(host.textContent).toBe("A");
    backToFront();
    await settle(() => calls[2].reject(new ApiError(404, "no such route", {})));
    expect(host.textContent).toBe("");
  });

  it("joins Refresh now, skips the poll meanwhile and ignores an older poll's 404 after it", async () => {
    const receive = vi.fn();
    const again = vi.fn();
    const first = refreshUsageWindows(receive);
    expect(refreshUsageWindows(again)).toBe(first);
    backToFront();
    expect(calls).toHaveLength(2);
    const result = { accounts: [account("public")], hidden_providers: ["Claude"], details: [account("private")] };
    await settle(() => calls[1].resolve(result));
    expect(receive).toHaveBeenCalledWith(result);
    expect(again).toHaveBeenCalledWith(result);
    expect(host.textContent).toBe("public");
    expect(host.querySelector("p")?.getAttribute("data-hidden")).toBe("claude");
    expect(host.querySelector("p")?.getAttribute("data-ready")).toBe("true");
    await settle(() => calls[0].reject(new ApiError(404, "old", {})));
    expect(host.textContent).toBe("public");
    backToFront();
    expect(calls).toHaveLength(3);
  });

  it("keeps the last reading after a failed Refresh now and accepts a retry", async () => {
    await settle(() => calls[0].resolve({ accounts: [account("before")] }));
    const failed = refreshUsageWindows(vi.fn());
    const rejected = expect(failed).rejects.toThrow("no computer answered");
    await settle(() => calls[1].reject(new ApiError(503, "no computer answered", {})));
    await rejected;
    expect(host.textContent).toBe("before");
    const retry = refreshUsageWindows(vi.fn());
    await settle(() => calls[2].resolve({ accounts: [account("after")], details: [] }));
    await retry;
    expect(host.textContent).toBe("after");
  });

  it("offers Refresh now only while the hub's last answer announced it", async () => {
    expect(usageCanRefresh()).toBe(false);
    await settle(() => calls[0].resolve({ accounts: [], can_refresh: true }));
    expect(usageCanRefresh()).toBe(true);
    backToFront();
    await settle(() => calls[1].resolve({ accounts: [] })); // an older manager says nothing
    expect(usageCanRefresh()).toBe(false);
    backToFront();
    await settle(() => calls[2].resolve({ accounts: [], can_refresh: true }));
    backToFront();
    await settle(() => calls[3].reject(new ApiError(404, "no such route", {})));
    expect(usageCanRefresh()).toBe(false);
  });

  it("drops a refresh that lands after the strip went away", async () => {
    const receive = vi.fn();
    const request = refreshUsageWindows(receive);
    const superseded = expect(request).rejects.toThrow("Superseded");
    act(() => root!.unmount());
    root = undefined;
    await settle(() => calls[1].resolve({ accounts: [account("late")], details: [account("late")] }));
    await superseded;
    expect(receive).not.toHaveBeenCalled();
  });

  it("starts a new refresh once the strip came back, instead of joining the superseded one", async () => {
    const stale = refreshUsageWindows(vi.fn());
    const superseded = expect(stale).rejects.toThrow("Superseded");
    act(() => root!.unmount());
    root = createRoot(host);
    act(() => root!.render(<Bars />));
    expect(calls).toHaveLength(3); // the first poll, the refresh, the new poll
    const fresh = refreshUsageWindows(vi.fn());
    expect(fresh).not.toBe(stale);
    expect(calls).toHaveLength(4);
    await settle(() => calls[1].resolve({ accounts: [account("late")] }));
    await superseded;
    await settle(() => calls[3].resolve({ accounts: [account("fresh")] }));
    await fresh;
    expect(host.textContent).toBe("fresh");
  });

  it("drops a reply that lands after unmount", async () => {
    act(() => root!.unmount());
    root = undefined;
    await settle(() => calls[0].resolve({ accounts: [account("A")] }));
    expect(host.textContent).toBe("");
  });

  it("gates useUsageWindowsReady on a supported (non-404) response", async () => {
    const ready = () => host.querySelector("p")?.getAttribute("data-ready");
    expect(ready()).toBe("false");
    await settle(() => calls[0].reject(new ApiError(503, "assistant_offline", {})));
    expect(ready()).toBe("false");
    backToFront();
    await settle(() => calls[1].resolve({ accounts: [] }));
    expect(ready()).toBe("true");
    backToFront();
    await settle(() => calls[2].reject(new ApiError(404, "no such route", {})));
    expect(ready()).toBe("false");
  });

  it("does not ask while the tab is hidden", () => {
    visibility = "hidden";
    backToFront();
    expect(calls).toHaveLength(1);
  });
});

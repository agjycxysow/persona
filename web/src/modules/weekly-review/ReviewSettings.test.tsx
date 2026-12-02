// @vitest-environment jsdom
// Settings › Weekly review (docs/assistant/weekly-review.md "Settings"): every change sends the whole settings object,
// a refused one is put back, and Review my week opens the review being prepared.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const hub = vi.hoisted(() => ({
  settings: { enabled: false, weekday: 5, time: "17:00", sources: { todos: true, assistant: true, conversations: true, agents: true, chats: true, knowledge: true } },
  puts: [] as unknown[],
  refuse: false,
  reviews: [] as unknown[],
  started: 0,
  navigated: [] as string[],
}));
vi.mock("../../lib/api", async (orig) => ({
  ...(await orig<typeof import("../../lib/api")>()),
  api: (path: string, init: { method?: string; json?: unknown } = {}) => {
    if (path === "/weekly-review/settings" && init.method === "PUT") {
      hub.puts.push(init.json);
      return hub.refuse ? Promise.reject(new Error("refused")) : Promise.resolve(init.json);
    }
    if (path === "/weekly-review/settings") return Promise.resolve(hub.settings);
    if (path === "/weekly-reviews" && init.method === "POST") {
      hub.started++;
      return Promise.resolve({ id: "2026-W49", state: "preparing", from: "", to: "", version: 1, title: "Week 49 review", updated_at: "" });
    }
    if (path === "/weekly-reviews") return Promise.resolve({ reviews: hub.reviews });
    return Promise.reject(new Error(`unexpected ${path}`));
  },
}));
vi.mock("../../lib/router", async (orig) => ({
  ...(await orig<typeof import("../../lib/router")>()),
  navigate: (to: string) => void hub.navigated.push(to),
}));

import { t } from "../../i18n";
import { ReviewSettings } from "./ReviewSettings";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
const flush = async () => {
  for (let i = 0; i < 6; i++) await act(async () => { await Promise.resolve(); });
};
const toggle = (label: string) => host.querySelector<HTMLButtonElement>(`[role=switch][aria-label="${label}"]`)!;

beforeEach(() => {
  hub.puts = [];
  hub.refuse = false;
  hub.reviews = [];
  hub.started = 0;
  hub.navigated = [];
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
});

describe("weekly review settings", () => {
  it("sends the whole object on each change", async () => {
    act(() => root.render(<ReviewSettings tab="weekly-review" />));
    await flush();
    expect(toggle(t("weekly-review.enabled")).getAttribute("aria-checked")).toBe("false");
    // the day and time wait for the switch
    expect(host.querySelector<HTMLSelectElement>("select")!.disabled).toBe(true);
    act(() => toggle(t("weekly-review.enabled")).click());
    await flush();
    expect(hub.puts).toEqual([{ enabled: true, weekday: 5, time: "17:00", sources: { todos: true, assistant: true, conversations: true, agents: true, chats: true, knowledge: true } }]);
    expect(host.querySelector<HTMLSelectElement>("select")!.disabled).toBe(false);
    act(() => toggle(t("weekly-review.source_assistant")).click());
    await flush();
    expect(hub.puts[1]).toEqual({ enabled: true, weekday: 5, time: "17:00", sources: { ...hub.settings.sources, assistant: false } });
    // the sources the day digests read, each its own switch
    act(() => toggle(t("weekly-review.source_chats")).click());
    await flush();
    expect(hub.puts[2]).toEqual({ enabled: true, weekday: 5, time: "17:00", sources: { ...hub.settings.sources, assistant: false, chats: false } });
  });

  it("puts back a change the hub refuses", async () => {
    hub.refuse = true;
    act(() => root.render(<ReviewSettings tab="weekly-review" />));
    await flush();
    act(() => toggle(t("weekly-review.source_todos")).click());
    await flush();
    expect(hub.puts.length).toBe(1);
    expect(toggle(t("weekly-review.source_todos")).getAttribute("aria-checked")).toBe("true");
  });

  it("lists the past reviews and opens the one Review my week starts", async () => {
    hub.reviews = [{ id: "2026-W48", state: "failed", from: "2026-11-20T17:00:00+08:00", to: "2026-11-27T17:00:00+08:00", version: 1, title: "Week 48 review", updated_at: "" }];
    act(() => root.render(<ReviewSettings tab="weekly-review" />));
    await flush();
    expect(host.textContent).toContain("Week 48 review");
    expect(host.textContent).toContain(t("weekly-review.state_failed"));
    const start = [...host.querySelectorAll("button")].find((b) => b.textContent?.includes(t("weekly-review.review_now")))!;
    act(() => start.click());
    await flush();
    expect(hub.started).toBe(1);
    expect(hub.navigated).toEqual(["/reviews/2026-W49"]);
  });
});

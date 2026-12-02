// @vitest-environment jsdom
// The same canonical Agents number reaches the unscoped title/favicon source, the scoped sidebar, and the switcher.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { useScopedCounts } from "./current-assistant";
import { currentCountsHub, type KeptCountsViews } from "./counts-view";
import { countsEpoch, type CountsView } from "./counts-wire";
import { useManagerBadges, useOthersWaiting } from "./manager-attention";
import { chooseManager, resetManagerChoice } from "./manager-choice";
import { resetRoster, setRoster, type ManagerList } from "./managers";
import { useCounts } from "./sessions";
import { getState, reset } from "./store";
import type { Interaction, Session } from "./types";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const view = (n: number): CountsView => ({ epoch: countsEpoch("run"), rev: 1, as_of: 1, build: "test", counts: { agents_needs_you: { n, more: n } } });
const agent = (id: string, manager: string): Session => ({ machine_id: "mac", session_id: id, manager, title: id, cwd: "/work", status: "idle", state: "needs_you", updated_at: "2026-01-01T00:00:00Z" });
const personaCard = (id: string): Interaction => ({ id, machine_id: "mac", session_id: "chat", manager: "m-two", kind: "question", created_at: "2026-01-01T00:00:00Z" });
const addPersonaWaiting = () => {
  getState().sessions.mac.push({ ...agent("chat", "m-two"), assistant: true, state: "idle" });
  getState().interactions = [personaCard("owner-question")];
};
const roster: ManagerList = { default: "assistant", managers: [
  { id: "assistant", name: "Personal", online: true, counts_view: true, inbox_needs_you: 1 },
  { id: "m-two", name: "Studio", online: true, counts_view: true, inbox_needs_you: 2 },
] };
const views = (): KeptCountsViews => ({ [currentCountsHub()]: { assistant: view(7), "m-two": view(3) } });

let host: HTMLDivElement;
let root: Root;
let whole: ReturnType<typeof useCounts>;
let scoped: ReturnType<typeof useScopedCounts>;
let badges: Record<string, number>;
let othersWaiting: boolean;
function Probe() {
  whole = useCounts();
  scoped = useScopedCounts();
  badges = useManagerBadges();
  othersWaiting = useOthersWaiting();
  return null;
}
const render = async () => {
  await act(async () => { root.render(<Probe />); await Promise.resolve(); });
};
const seed = () => {
  Object.assign(getState(), {
    features: ["counts_view"], countsViews: views(), loaded: true,
    sessions: { mac: [agent("one", "assistant"), agent("two", "m-two")] }, sessionSummaries: [], interactions: [],
  });
};

beforeEach(() => {
  localStorage.clear();
  vi.stubGlobal("fetch", vi.fn((input: RequestInfo | URL) => {
    const path = new URL(String(input), "http://localhost").pathname;
    return Promise.resolve(new Response(JSON.stringify(path.endsWith("/managers") ? roster : {}), { status: 200, headers: { "Content-Type": "application/json" } }));
  }));
  resetRoster();
  resetManagerChoice();
  setRoster(roster);
  seed();
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  reset();
  resetRoster();
  resetManagerChoice();
  vi.unstubAllGlobals();
  localStorage.clear();
});

describe("canonical counts view consumption", () => {
  it("prefers server counts and keeps single/multi-assistant switching consistent", async () => {
    await render();
    expect(whole.badge).toBe(10); // title, favicon and desktop source: both managers
    expect(whole.needs).toBe(10);
    expect(scoped.badge).toBe(7); // the default assistant's Overview and shell switch
    expect(scoped.needs).toBe(7);
    expect(badges).toEqual({ assistant: 8, "m-two": 5 }); // the same Agents numbers plus each Inbox count

    await act(async () => chooseManager("m-two"));
    expect(whole.badge).toBe(10);
    expect(scoped.badge).toBe(3);
    expect(scoped.needs).toBe(3);
    expect(badges).toEqual({ assistant: 8, "m-two": 5 });

    await act(async () => chooseManager(null));
    expect(scoped.badge).toBe(7);
    expect(scoped.needs).toBe(7);
  });

  it("keeps a Persona conversation card in the switcher count and avatar waiting dot", async () => {
    setRoster({ ...roster, managers: roster.managers.map((m) => m.id === "m-two" ? { ...m, inbox_needs_you: 0 } : m) });
    getState().countsViews = { [currentCountsHub()]: { assistant: view(7), "m-two": view(0) } };
    getState().sessions = { mac: [{ ...agent("chat", "m-two"), assistant: true, state: "idle" }] };
    getState().interactions = [personaCard("owner-question")];
    await render();
    expect(badges).toEqual({ assistant: 8, "m-two": 1 });
    expect(othersWaiting).toBe(true);
  });

  it("adds only the local Persona conversation part to the canonical Agents count", async () => {
    addPersonaWaiting();
    getState().interactions.push(personaCard("second-owner-question"));
    await render();
    // m-two: 3 canonical Agents + 1 Persona conversation (two cards count once) + 2 Inbox, not the local Agent again.
    expect(badges).toEqual({ assistant: 8, "m-two": 6 });
  });

  it("keeps the existing local calculation on an old hub", async () => {
    addPersonaWaiting();
    getState().features = [];
    await render();
    expect(whole.badge).toBe(2);
    expect(scoped.badge).toBe(1);
    expect(badges).toEqual({ assistant: 2, "m-two": 4 });
    await act(async () => chooseManager("m-two"));
    expect(scoped.badge).toBe(1);
    expect(badges["m-two"]).toBe(4);
  });

  it("does not mix a server count with another manager's missing view", async () => {
    getState().countsViews = { [currentCountsHub()]: { assistant: view(7) } };
    await render();
    expect(whole.badge).toBe(2); // the whole scope falls back as one number
    expect(scoped.badge).toBe(7); // the default assistant alone has a complete view
    expect(badges).toEqual({ assistant: 8, "m-two": 3 }); // only m-two uses its own local fallback
    await act(async () => chooseManager("m-two"));
    expect(scoped.badge).toBe(1);
  });

  it("drops a kept view when an online manager explicitly loses the capability", async () => {
    setRoster({ ...roster, managers: roster.managers.map((m) => m.id === "m-two" ? { ...m, counts_view: undefined } : m) });
    expect(getState().countsViews[currentCountsHub()]["m-two"]).toBeUndefined();
    await render();
    expect(whole.badge).toBe(2);
    await act(async () => chooseManager("m-two"));
    expect(scoped.badge).toBe(1);
    expect(badges["m-two"]).toBe(3);
  });
});

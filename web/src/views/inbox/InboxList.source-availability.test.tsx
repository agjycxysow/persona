// @vitest-environment jsdom
// #17399: an unavailable source with no retained items leaves no filter choice or empty-state mention; archives and old hubs
// stay visible. The choices are the Source and Kind menus' (R1 / B, 2026-12).
import { registerTestMailbox } from "../../test/mailbox-fixture";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

vi.hoisted(() => {
  window.matchMedia ??= ((media: string) => ({
    matches: false, media, onchange: null,
    addEventListener() {}, removeEventListener() {}, addListener() {}, removeListener() {}, dispatchEvent: () => false,
  })) as typeof window.matchMedia;
  Object.assign(globalThis, {
    ResizeObserver: globalThis.ResizeObserver ?? class { observe() {} unobserve() {} disconnect() {} },
    IntersectionObserver: globalThis.IntersectionObserver ?? class { observe() {} disconnect() {} takeRecords() { return []; } },
  });
  globalThis.CSS ??= { escape: (s: string) => s } as unknown as typeof CSS;
});

type Stored = { lark: boolean; mail: boolean } | null;
const hub = vi.hoisted(() => ({
  features: ["modules"] as string[],
  loaded: true,
  stored: undefined as Stored | undefined,
}));

vi.mock("../../lib/api", async (original) => ({
  ...(await original<typeof import("../../lib/api")>()),
  api: async (path: string) => {
    if (path === "/mail/accounts") return { accounts: [] };
    if (path.startsWith("/inbox?")) return { items: [], ...(hub.stored !== undefined ? { stored_sources: hub.stored } : {}) };
    return {};
  },
}));
vi.mock("../../lib/store", async (original) => {
  const m = await original<typeof import("../../lib/store")>();
  return {
    ...m,
    useStore: <T,>(sel: (s: ReturnType<typeof m.getState>) => T) => m.useStore((s) => sel({ ...s, loaded: true, features: hub.features })),
  };
});

vi.mock("../../lib/inbox-sources", async (original) => ({
  ...(await original<typeof import("../../lib/inbox-sources")>()),
  useInboxSources: () => null,
}));

import { connectModuleHub, resetModulesForTest } from "../../core/module-host";
import { forgetModuleSwitches } from "../../core/module-switch";
import { initI18n } from "../../i18n";
import { resetInboxForTests } from "../../lib/inbox";
import { KIND_FILTERS } from "../../lib/inbox-page";
import { resetMailForTests } from "../../lib/mail";
import { resetManagerChoice, settleRosterDefault } from "../../lib/manager-choice";
import { reset, getState } from "../../lib/store";
import { InboxList } from "./InboxList";

let host: HTMLDivElement;
let root: Root;
const listeners = new Set<() => void>();
const flush = async () => { for (let i = 0; i < 8; i++) await act(async () => { await Promise.resolve(); }); };
// KIND_FILTERS labels are captured when the module loads (the zh-Hans test setup), so use that same label.
const mailKindLabel = KIND_FILTERS.find((k) => k.key === "mail")?.label ?? "Mail";
const hint = () => host.querySelector("[data-inbox-empty-hint]")?.textContent;
const sourceMenu = () => host.querySelector<HTMLButtonElement>('[data-filter-menu="source"]');
const kindMenu = () => host.querySelector<HTMLButtonElement>('[data-filter-menu="kind"]');
/** The choices a filter's menu offers, read with the menu open, which closes again. */
async function options(button: HTMLButtonElement | null): Promise<string[]> {
  if (!button) return [];
  await act(async () => button.click());
  const labels = [...document.querySelectorAll('[role="menuitemradio"]')].map((el) => el.textContent?.trim() ?? "");
  await act(async () => button.click());
  return labels;
}

beforeEach(async () => {
  await initI18n("en");
  localStorage.clear();
  resetModulesForTest();
  registerTestMailbox();
  forgetModuleSwitches();
  reset();
  hub.features = ["modules"];
  hub.loaded = true;
  hub.stored = undefined;
  listeners.clear();
  connectModuleHub(() => hub, (listener) => {
    listeners.add(listener);
    return () => listeners.delete(listener);
  });
  resetInboxForTests();
  resetMailForTests();
  resetManagerChoice();
  settleRosterDefault();
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  reset();
  listeners.clear();
  resetInboxForTests();
  resetModulesForTest();
  forgetModuleSwitches();
  localStorage.clear();
});

async function show() {
  Object.assign(getState(), { features: hub.features, loaded: true });
  await act(async () => root.render(<InboxList />));
  await flush();
  const all = host.querySelector<HTMLButtonElement>('[data-bar-choice="all"]');
  if (all) await act(async () => all.click());
  await flush();
}

describe("Inbox source availability", () => {
  it.each([
    {
      name: "offered without stored items",
      features: ["modules", "lark", "module.lark", "module.mail"], stored: { lark: false, mail: false },
      chip: true, mailChip: true, words: "New Lark messages and mail will show up here.",
    },
    {
      name: "offered and stored",
      features: ["modules", "lark", "module.lark", "module.mail"], stored: { lark: true, mail: true },
      chip: true, mailChip: true, words: "New Lark messages and mail will show up here.",
    },
    {
      name: "stored Lark without a capability",
      features: ["modules"], stored: { lark: true, mail: false },
      chip: true, mailChip: false, words: "New Lark messages will show up here.",
    },
    {
      name: "stored mail without a capability",
      features: ["modules"], stored: { lark: false, mail: true },
      chip: false, mailChip: true, words: "New mail will show up here.",
    },
    {
      name: "neither capability nor stored items",
      features: ["modules"], stored: { lark: false, mail: false },
      chip: false, mailChip: false, words: "New items will show up here.",
    },
    {
      name: "missing stored sources is unknown on an old or mixed hub",
      features: ["modules"], stored: undefined,
      chip: true, mailChip: true, words: "New Lark messages and mail will show up here.",
    },
    {
      name: "an explicit merged null is unknown too",
      features: ["modules"], stored: null,
      chip: true, mailChip: true, words: "New Lark messages and mail will show up here.",
    },
  ])("$name", async ({ features, stored, chip, mailChip: mailChipShown, words }) => {
    hub.features = features;
    hub.stored = stored;
    await show();
    const sources = await options(sourceMenu());
    const kinds = await options(kindMenu());
    expect(sources.includes("Lark")).toBe(chip);
    // #17814: the Mail kind follows the same offered/retained decision.
    expect(kinds.includes(mailKindLabel)).toBe(mailChipShown);
    // The other kinds stay: hiding Mail never removes the Kind menu.
    expect(kinds).toContain("Agent");
    // No mail account or connector in these fixtures: without Lark there is no source to choose, so no Source menu.
    expect(Boolean(sourceMenu())).toBe(chip);
    expect(hint()).toBe(words);
  });

  it("clears a persisted Mail kind selection when its chip becomes unavailable", async () => {
    localStorage.setItem("inbox.kind", "mail");
    hub.stored = { lark: false, mail: false };
    await show();
    expect(await options(kindMenu())).not.toContain(mailKindLabel);
    expect(kindMenu()?.textContent?.trim()).toBe("All types");
    expect(kindMenu()?.hasAttribute("data-on")).toBe(false);
    expect(sourceMenu()).toBeNull();
    expect(localStorage.getItem("inbox.kind")).toBeNull();
    expect(host.querySelector("[data-inbox-filtered-empty]")).toBeNull();
    expect(hint()).toBe("New items will show up here.");
  });

  it("keeps a persisted Mail kind selection while mail stays unknown", async () => {
    localStorage.setItem("inbox.kind", "mail");
    hub.stored = undefined;
    await show();
    expect(await options(kindMenu())).toContain(mailKindLabel);
    expect(kindMenu()?.textContent?.trim()).toBe(mailKindLabel);
    expect(kindMenu()?.dataset.on).toBe("true");
    expect(localStorage.getItem("inbox.kind")).toBe("mail");
  });

  it("clears a persisted Lark selection when its chip becomes unavailable", async () => {
    localStorage.setItem("inbox.source", "feishu");
    hub.stored = { lark: false, mail: false };
    await show();
    // no Lark to choose and nothing left chosen: no Source menu, and no filter on that nobody can see
    expect(sourceMenu()).toBeNull();
    expect(localStorage.getItem("inbox.source")).toBeNull();
    expect(host.querySelector("[data-inbox-filtered-empty]")).toBeNull();
    expect(hint()).toBe("New items will show up here.");
  });
});

// @vitest-environment jsdom
// SpaceExtensionEntry scopes space-conversations/home lookup to the selected assistant (shownManager)
// and waits calmly while that assistant's slots are loading instead of flashing an install prompt
// or redirecting based on another assistant's installation.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

const SPACE_HOME = {
  extension: "space-conversations",
  extension_name: "Space Conversations",
  id: "home",
  title: "Spaces",
  placement: "nav_page",
};

const hub = vi.hoisted(() => ({
  features: ["extensions", "extension_ui_slots"] as string[],
  listeners: new Map<string, ((msg: Record<string, unknown>) => void)[]>(),
}));

vi.mock("../../lib/store", async (original) => {
  const real = await original<typeof import("../../lib/store")>();
  return {
    ...real,
    getState: () => ({ ...real.getState(), features: hub.features, conn: "online", version: "1" }),
    useStore: <T,>(select: (s: ReturnType<typeof real.getState>) => T): T =>
      select({ ...real.getState(), features: hub.features, conn: "online", version: "1" } as ReturnType<typeof real.getState>),
    onHubEvent: (type: string, l: (msg: Record<string, unknown>) => void) => {
      hub.listeners.set(type, [...(hub.listeners.get(type) ?? []), l]);
      return () => {};
    },
  };
});

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

let host: HTMLDivElement;
let root: Root;
let slotResponses: Record<string, unknown[] | (() => Promise<unknown[]>)>;
let slotCalls: (string | null)[];

const flush = async () => {
  for (let i = 0; i < 8; i++) {
    await act(async () => {
      await Promise.resolve();
    });
  }
};

let i18n: typeof import("../../i18n");

beforeEach(async () => {
  vi.resetModules();
  i18n = await import("../../i18n");
  await i18n.initI18n("en");
  localStorage.clear();
  localStorage.setItem("persona.token", "test-token");
  history.replaceState(null, "", "/tracks/fitness");
  hub.features = ["extensions", "extension_ui_slots"];
  hub.listeners.clear();
  slotResponses = { assistant: [SPACE_HOME], work: [] };
  slotCalls = [];
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: string, init?: RequestInit) => {
      const url = new URL(String(input), location.href);
      if (url.pathname === "/api/v1/extensions/-/ui") {
        const manager = new Headers(init?.headers).get("X-Persona-Manager");
        slotCalls.push(manager);
        const entry = slotResponses[manager ?? "assistant"] ?? [];
        const list = typeof entry === "function" ? await entry() : entry;
        return Response.json({ ui: list });
      }
      return Response.json({});
    }),
  );
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
  vi.restoreAllMocks();
});

async function mount(props: { slug?: string; fresh?: boolean } = {}) {
  const { SpaceExtensionEntry } = await import("./SpaceExtensionEntry");
  const managers = await import("../../lib/manager-choice");
  await act(async () => {
    root.render(<SpaceExtensionEntry {...props} />);
  });
  return { managers };
}

describe("SpaceExtensionEntry per-assistant isolation and loading state", () => {
  it("shows a calm loading state while selected assistant slots load instead of flashing an install prompt", async () => {
    let resolveWork!: (list: unknown[]) => void;
    slotResponses = {
      assistant: [SPACE_HOME],
      work: () => new Promise((resolve) => { resolveWork = resolve; }),
    };
    const managers = await import("../../lib/manager-choice");
    managers.resetManagerChoice();
    managers.setRosterDefault("assistant");
    managers.chooseManager("work");

    await mount({ slug: "fitness" });
    await flush();

    // Waiting on work's slots: no premature install prompt, no jump based on default assistant.
    expect(slotCalls).toEqual(["work"]);
    expect(location.pathname).toBe("/tracks/fitness");
    expect(host.textContent).not.toContain(i18n.t("spaces.extension_required_title"));
    expect(host.querySelector('[role="status"]')).not.toBeNull();

    // Once work confirms space-conversations is missing, show the install prompt.
    resolveWork([]);
    await flush();
    expect(location.pathname).toBe("/tracks/fitness");
    expect(host.textContent).toContain(i18n.t("spaces.extension_required_title"));
  });

  it("redirects cleanly once the selected assistant's slots confirm space-conversations is installed", async () => {
    let resolveWork!: (list: unknown[]) => void;
    slotResponses = {
      assistant: [],
      work: () => new Promise((resolve) => { resolveWork = resolve; }),
    };
    const managers = await import("../../lib/manager-choice");
    managers.resetManagerChoice();
    managers.setRosterDefault("assistant");
    managers.chooseManager("work");

    await mount({ slug: "reading list" });
    await flush();
    expect(host.textContent).not.toContain(i18n.t("spaces.extension_required_title"));

    resolveWork([SPACE_HOME]);
    await flush();
    expect(location.pathname + location.search).toBe("/extension/space-conversations/space?state=reading%20list");
  });

  it("redirects to /extension/space-conversations/new when fresh is true on the selected assistant", async () => {
    slotResponses = { assistant: [], work: [SPACE_HOME] };
    const managers = await import("../../lib/manager-choice");
    managers.resetManagerChoice();
    managers.setRosterDefault("assistant");
    managers.chooseManager("work");

    await mount({ fresh: true });
    await flush();
    expect(location.pathname + location.search).toBe("/extension/space-conversations/new");
  });

  it("shows the install prompt immediately when the hub does not support ui_slots", async () => {
    hub.features = ["extensions"];
    const managers = await import("../../lib/manager-choice");
    managers.resetManagerChoice();
    managers.setRosterDefault("assistant");

    await mount({ slug: "fitness" });
    await flush();
    expect(slotCalls).toEqual([]);
    expect(host.textContent).toContain(i18n.t("spaces.extension_required_title"));
  });
});

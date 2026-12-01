// @vitest-environment jsdom
// Settings › General › Basics & navigation › Subscription limits opens the usage popover; it closes as the sidebar's does (Escape, a press
// outside), which only the sidebar's strip did before: opened from Settings it could not be closed.
import { act, useState } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { UsageAccount } from "../../lib/usage-windows";
import { useEscapeClose } from "../../ui/overlay";
import { UsageSettingsRow } from "./UsageSettingsRow";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const H = 3600_000;
const account: UsageAccount = {
  id: "codex-a",
  provider: "codex",
  name: "Codex Pro",
  sampled_at: new Date(Date.now() - 60_000).toISOString(),
  windows: [{ label: "5h", window_minutes: 300, used_percent: 10, resets_at: new Date(Date.now() + 3 * H).toISOString() }],
};

let host: HTMLDivElement;
let root: Root;

beforeEach(async () => {
  vi.spyOn(globalThis, "fetch").mockImplementation(async (url) =>
    String(url).includes("/usage/windows") ? Response.json({ accounts: [account] }) : Response.json({}));
  host = document.createElement("div");
  document.body.appendChild(host);
  root = createRoot(host);
  await act(async () => root.render(<UsageSettingsRow />));
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

const state = () => document.querySelector("[data-usage-popover]")?.getAttribute("data-state") ?? "closed";
const button = () => host.querySelector<HTMLButtonElement>("button")!;
const press = (target: EventTarget) => act(async () => {
  target.dispatchEvent(new PointerEvent("pointerdown", { bubbles: true }));
});
async function openIt() {
  await act(async () => button().click());
  // The first open loads the popover's chunk, which under a busy parallel run can take more than waitFor's 1 s.
  await vi.waitFor(() => expect(state()).toBe("open"), { timeout: 5000 });
  await act(async () => {}); // the lazily loaded popover's effects (its listeners) have run
}

describe("the usage popover opened from Settings", () => {
  it("closes on Escape", async () => {
    await openIt();
    await act(async () => {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
    });
    expect(state()).toBe("closing");
  });

  it("leaves Escape to an overlay opened above it, then closes on the next one", async () => {
    await openIt();
    function Above() {
      const [open, setOpen] = useState(true);
      useEscapeClose(open, () => setOpen(false));
      return open ? <p data-above /> : null;
    }
    const other = document.createElement("div");
    document.body.appendChild(other);
    const otherRoot = createRoot(other);
    try {
      await act(async () => otherRoot.render(<Above />));
      const escape = () => act(async () => {
        window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
      });
      await escape();
      expect(other.querySelector("[data-above]")).toBeNull();
      expect(state()).toBe("open");
      await escape();
      expect(state()).toBe("closing");
    } finally {
      await act(async () => otherRoot.unmount());
      other.remove();
    }
  });

  it("closes on a press outside, not on one inside it or on its button", async () => {
    await openIt();
    await press(document.querySelector("[role=dialog]")!);
    expect(state()).toBe("open");
    await press(button());
    await act(async () => button().click());
    expect(state()).toBe("open");
    await press(document.body);
    expect(state()).toBe("closing");
    await vi.waitFor(() => expect(state()).toBe("closed"), { timeout: 1000 });
    await openIt(); // and opens again
  });
});

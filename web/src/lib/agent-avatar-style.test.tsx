// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import {
  agentEngineBadgeShown,
  agentIconBackdrop,
  setAgentEngineBadgeShown,
  setAgentIconBackdrop,
  useAgentEngineBadgeShown,
  useAgentIconBackdrop,
} from "./agent-avatar-style";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

function Probe() {
  const backdrop = useAgentIconBackdrop();
  const badge = useAgentEngineBadgeShown();
  return <span data-backdrop={backdrop} data-badge={String(badge)} />;
}

describe("agent-avatar-style preferences", () => {
  let host: HTMLDivElement;
  let root: Root;

  beforeEach(() => {
    localStorage.clear();
    host = document.createElement("div");
    document.body.append(host);
    root = createRoot(host);
  });

  afterEach(() => {
    act(() => root.unmount());
    host.remove();
    localStorage.clear();
  });

  it("defaults to bare icon without circular backdrop and hosting engine badge shown without writing storage", () => {
    expect(agentIconBackdrop()).toBe("none");
    expect(agentEngineBadgeShown()).toBe(true);
    expect(localStorage.getItem("persona.agent-icon-backdrop")).toBeNull();
    expect(localStorage.getItem("persona.agent-engine-badge")).toBeNull();
  });

  it("persists non-default choices and clears storage keys when reset to defaults", () => {
    act(() => root.render(<Probe />));
    const el = () => host.querySelector<HTMLElement>("span")!;
    expect(el().dataset.backdrop).toBe("none");
    expect(el().dataset.badge).toBe("true");

    act(() => setAgentIconBackdrop("circle"));
    expect(agentIconBackdrop()).toBe("circle");
    expect(localStorage.getItem("persona.agent-icon-backdrop")).toBe("circle");
    expect(el().dataset.backdrop).toBe("circle");

    act(() => setAgentEngineBadgeShown(false));
    expect(agentEngineBadgeShown()).toBe(false);
    expect(localStorage.getItem("persona.agent-engine-badge")).toBe("0");
    expect(el().dataset.badge).toBe("false");

    act(() => {
      setAgentIconBackdrop("none");
      setAgentEngineBadgeShown(true);
    });
    expect(localStorage.getItem("persona.agent-icon-backdrop")).toBeNull();
    expect(localStorage.getItem("persona.agent-engine-badge")).toBeNull();
    expect(el().dataset.backdrop).toBe("none");
    expect(el().dataset.badge).toBe("true");
  });

  it("reacts to cross-tab storage events and storage clear", () => {
    act(() => root.render(<Probe />));
    const el = () => host.querySelector<HTMLElement>("span")!;

    act(() => {
      localStorage.setItem("persona.agent-icon-backdrop", "circle");
      localStorage.setItem("persona.agent-engine-badge", "0");
      dispatchEvent(new StorageEvent("storage", { key: "persona.agent-icon-backdrop" }));
      dispatchEvent(new StorageEvent("storage", { key: "persona.agent-engine-badge" }));
    });
    expect(el().dataset.backdrop).toBe("circle");
    expect(el().dataset.badge).toBe("false");

    act(() => {
      localStorage.clear();
      dispatchEvent(new StorageEvent("storage", { key: null }));
    });
    expect(el().dataset.backdrop).toBe("none");
    expect(el().dataset.badge).toBe("true");
  });
});

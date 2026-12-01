// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { NavRailTick } from "../../lib/nav-rail";
import { t } from "../../i18n";

const finePointer = vi.hoisted(() => {
  const state = { matches: true };
  const g = globalThis as Record<string, unknown>;
  g.matchMedia = (query: string) => ({
    get matches() { return query === "(any-pointer: fine)" ? state.matches : true; },
    addEventListener() {},
    removeEventListener() {},
  });
  g.ResizeObserver = class {
    observe() {}
    unobserve() {}
    disconnect() {}
  };
  return state;
});

const { NavRail } = await import("./NavRail");
const { TimelineHighlightsDrawer } = await import("./TimelineHighlightsDrawer");

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const scrollerWith = (width: number, height: number, contentWidth = Math.min(width, 500)) => {
  const el = document.createElement("div");
  Object.defineProperty(el, "clientWidth", { value: width, configurable: true });
  Object.defineProperty(el, "clientHeight", { value: height, configurable: true });
  const content = el.appendChild(document.createElement("div"));
  content.dataset.chatContent = "";
  Object.defineProperty(content, "clientWidth", { value: contentWidth, configurable: true });
  return el;
};

const settle = async () => {
  for (let i = 0; i < 3; i++) await act(async () => { await new Promise((r) => setTimeout(r, 20)); });
};

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  finePointer.matches = true;
  act(() => root.unmount());
  host.remove();
  vi.restoreAllMocks();
});

const mixedTicks: NavRailTick[] = [
  { id: "seg:1", seq: 1, ordinal: 1, preview: "Ordinary question", answerExcerpt: "Ordinary reply." },
  { id: "seg:2", seq: 3, ordinal: 2, preview: "Deploy check", answerExcerpt: "Waiting for approval.", marks: ["needs_you", "starred"], origin: "supervision" },
  { id: "seg:3", seq: 5, ordinal: 3, preview: "Nightly summary", answerExcerpt: "Provider returned 500.", marks: ["error"], origin: "scheduled" },
  { id: "seg:4", seq: 7, ordinal: 4, preview: "Split rollout plan", answerExcerpt: "Split into three PRs.", marks: ["starred", "decision", "delivered"], changedFiles: 4 },
  { id: "seg:5", seq: 9, ordinal: 5, preview: "Final wrap-up", answerExcerpt: "All done.", marks: ["delivered"] },
];

describe("NavRail timeline highlights", () => {
  it("renders zero highlight chrome when highlights is off (pixel-identical baseline)", async () => {
    act(() => root.render(<NavRail ticks={mixedTicks} total={5} scroller={scrollerWith(1000, 600)} onJump={() => {}} reset="off" highlights={false} />));
    await settle();
    expect(host.querySelector("[data-nav-rail]")).not.toBeNull();
    expect(host.querySelector("[data-nav-highlights]")).toBeNull();
    expect(host.querySelector("[data-nav-controls]")).toBeNull();
    expect(host.querySelector("[data-nav-shape]")).toBeNull();
    expect(host.querySelector("[data-nav-active-bar]")).toBeNull();
  });

  it("draws 4-way visual encoding, dashed non-user ticks, star overlay, and semantic preview tags when enabled", async () => {
    const sc = scrollerWith(1000, 600);
    act(() => root.render(<NavRail ticks={mixedTicks} total={5} scroller={sc} onJump={() => {}} reset="on" highlights />));
    await settle();

    expect(host.querySelector('[data-nav-highlights="true"]')).not.toBeNull();
    expect(host.querySelector('[data-nav-shape="diamond"]')).not.toBeNull();
    expect(host.querySelector('[data-nav-shape="triangle"]')).not.toBeNull();
    expect(host.querySelector('[data-nav-shape="star"]')).not.toBeNull();
    expect(host.querySelector('[data-nav-shape="square"]')).not.toBeNull();
    expect(host.querySelectorAll('[data-nav-dashed="true"]')).toHaveLength(2);
    expect(host.querySelector("[data-nav-star-overlay]")).not.toBeNull();

    // Hover supervision + needs_you + starred tick: preview card shows origin + pills.
    const supBtn = host.querySelector<HTMLButtonElement>('[data-highlight-origin="supervision"]')!;
    act(() => supBtn.dispatchEvent(new MouseEvent("mouseover", { bubbles: true })));
    expect(host.querySelector("[data-nav-preview-origin]")?.textContent).toBe(t("chat-navrail.origin_supervision"));
    expect([...host.querySelectorAll("[data-nav-mark-pill]")].map((el) => el.getAttribute("data-nav-mark-pill")))
      .toEqual(["needs_you", "starred"]);

    // Hover multi-mark tick: shows up to 3 pills including changed-files count.
    const starBtn = host.querySelector<HTMLButtonElement>('[data-highlight-primary="starred"]')!;
    act(() => starBtn.dispatchEvent(new MouseEvent("mouseover", { bubbles: true })));
    const pills = [...host.querySelectorAll("[data-nav-mark-pill]")];
    expect(pills.map((el) => el.getAttribute("data-nav-mark-pill"))).toEqual(["starred", "decision", "delivered"]);
    expect(pills[2].textContent).toContain(t("chat-navrail.mark_changed_files", { count: 4 }));
  });

  it("supports prev/next important jump buttons, Shift+Arrow shortcuts, and category filter popover without hiding chat body", async () => {
    const jumped: string[] = [];
    act(() => root.render(<NavRail ticks={mixedTicks} total={5} scroller={scrollerWith(1000, 600)} onJump={(id) => { jumped.push(id); }} reset="ctl" highlights />));
    await settle();

    // Next important button jumps to first important tick (seg:2), then next (seg:3).
    const nextBtn = host.querySelector<HTMLButtonElement>("[data-nav-jump-next]")!;
    act(() => nextBtn.click());
    expect(jumped.at(-1)).toBe("seg:2");
    act(() => nextBtn.click());
    expect(jumped.at(-1)).toBe("seg:3");

    // Shift+ArrowUp jumps back to seg:2.
    const rail = host.querySelector<HTMLElement>("[data-nav-rail]")!;
    act(() => rail.dispatchEvent(new KeyboardEvent("keydown", { key: "ArrowUp", shiftKey: true, bubbles: true })));
    expect(jumped.at(-1)).toBe("seg:2");

    // Open filter popover and filter by "starred" (2 matching ticks: seg:2 and seg:4).
    const filterBtn = host.querySelector<HTMLButtonElement>("[data-nav-filter-btn]")!;
    act(() => filterBtn.click());
    const popover = host.querySelector<HTMLElement>("[data-nav-filter-popover]")!;
    expect(popover).not.toBeNull();
    const starredOpt = popover.querySelector<HTMLButtonElement>('[data-nav-filter-option="starred"]')!;
    expect(starredOpt.textContent).toContain("2");
    act(() => starredOpt.click());

    expect(host.querySelectorAll("button[data-tick]")).toHaveLength(2);
    const chip = host.querySelector<HTMLButtonElement>("[data-nav-filter-chip]")!;
    expect(chip).not.toBeNull();
    // Clearing chip restores all 5 ticks.
    act(() => chip.click());
    expect(host.querySelectorAll("button[data-tick]")).toHaveLength(5);
  });

  it("compresses >120 turns into buckets while keeping all important turns and supports LOD toggle", async () => {
    const longTicks: NavRailTick[] = Array.from({ length: 180 }, (_, i) => ({
      id: `seg:${i + 1}`,
      seq: i * 2 + 1,
      ordinal: i + 1,
      preview: `Turn ${i + 1}`,
      ...(i === 20 ? { marks: ["starred"] } : i === 95 ? { marks: ["error"] } : i === 140 ? { marks: ["delivered"], changedFiles: 2 } : {}),
    }));
    act(() => root.render(<NavRail ticks={longTicks} total={180} scroller={scrollerWith(1000, 480)} onJump={() => {}} reset="long" highlights />));
    await settle();

    expect(host.querySelectorAll("[data-bucket]").length).toBeGreaterThan(0);
    expect(host.querySelector('[data-highlight-primary="starred"]')).not.toBeNull();
    expect(host.querySelector('[data-highlight-primary="error"]')).not.toBeNull();
    expect(host.querySelector('[data-highlight-primary="delivered"]')).not.toBeNull();

    // LOD toggle switches to All turns (no buckets).
    const lod = host.querySelector<HTMLButtonElement>("[data-nav-lod-toggle]")!;
    expect(lod).not.toBeNull();
    act(() => lod.click());
    expect(host.querySelectorAll("[data-bucket]")).toHaveLength(0);
  });

  it("renders the mobile Important turns bottom drawer with category filtering and jump-to-turn", async () => {
    const jumped: string[] = [];
    const closed = vi.fn();
    act(() => root.render(
      <TimelineHighlightsDrawer
        open
        onClose={closed}
        ticks={mixedTicks}
        onJump={(id) => { jumped.push(id); }}
      />,
    ));
    expect(host.querySelector("[data-timeline-highlights-drawer]")).not.toBeNull();
    // 4 important turns (seg:2, seg:3, seg:4, seg:5).
    expect(host.querySelectorAll("[data-drawer-turn]")).toHaveLength(4);

    // Filter to error only -> 1 turn (seg:3).
    act(() => host.querySelector<HTMLButtonElement>('[data-drawer-filter="error"]')!.click());
    expect(host.querySelectorAll("[data-drawer-turn]")).toHaveLength(1);

    // Tap row -> closes drawer and jumps.
    act(() => host.querySelector<HTMLButtonElement>('[data-drawer-turn="seg:3"]')!.click());
    expect(closed).toHaveBeenCalledOnce();
    expect(jumped).toEqual(["seg:3"]);
  });
});

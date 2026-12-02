// @vitest-environment jsdom
// The review meeting under the presenter (docs/assistant/weekly-review.md "Meeting", #19126): the offered times are one
// tap each, the hub's answer replaces the review, a booked meeting shows its time with Change, and a refused pick
// reads the review again for the times free now.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { WeeklyReview } from "../../lib/weekly-review-wire";

const hub = vi.hoisted(() => ({ picks: [] as unknown[], refuse: false, answer: null as unknown }));
vi.mock("../../lib/api", async (orig) => ({
  ...(await orig<typeof import("../../lib/api")>()),
  api: (path: string, init: { method?: string; json?: unknown } = {}) => {
    if (path === "/weekly-reviews/2026-W49/meeting" && init.method === "POST") {
      hub.picks.push(init.json);
      return hub.refuse ? Promise.reject(new Error("That time is no longer free. Pick another.")) : Promise.resolve(hub.answer);
    }
    return Promise.reject(new Error(`unexpected ${path}`));
  },
}));

import { t } from "../../i18n";
import { MeetingBar, meetingTime } from "./Meeting";
import samples from "../../../../spec/fixtures/weekly-review/cases.json";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const cases = samples as { cases: { name: string; expected: { definition: string; value: unknown } }[] };
const reviews = cases.cases.filter((c) => c.expected.definition === "WeeklyReview").map((c) => c.expected.value as WeeklyReview);
const offered = reviews.find((r) => r.meeting?.state === "offered")!;
const booked = reviews.find((r) => r.meeting?.state === "booked")!;

let host: HTMLDivElement;
let root: Root;
const flush = async () => {
  for (let i = 0; i < 6; i++) await act(async () => { await Promise.resolve(); });
};
const button = (text: string) => [...host.querySelectorAll("button")].find((b) => b.textContent === text);

beforeEach(() => {
  hub.picks = [];
  hub.refuse = false;
  hub.answer = booked;
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});
afterEach(() => {
  act(() => root.unmount());
  host.remove();
});

describe("the review meeting", () => {
  it("offers the hub's times, one tap each", async () => {
    const shown: WeeklyReview[] = [];
    act(() => root.render(<MeetingBar review={offered} onReview={(r) => shown.push(r)} onStale={() => {}} />));
    expect(host.textContent).toContain(t("weekly-review.meeting_offer"));
    const times = offered.meeting!.slots!;
    for (const at of times) expect(button(meetingTime(at))).toBeTruthy();
    expect(button(t("weekly-review.meeting_document"))).toBeTruthy();
    expect(button(t("weekly-review.meeting_skip"))).toBeTruthy();
    act(() => button(meetingTime(times[1]!))!.click());
    await flush();
    expect(hub.picks).toEqual([{ choice: "slot", at: times[1] }]);
    expect(shown).toEqual([booked]);
  });

  it("shows a booked meeting's time, and Change offers the others", async () => {
    const withTimes = { ...booked, meeting: { ...booked.meeting!, slots: ["2026-12-05T10:00:00+08:00"] } };
    act(() => root.render(<MeetingBar review={withTimes} onReview={() => {}} onStale={() => {}} />));
    expect(host.textContent).toContain(t("weekly-review.meeting_booked", { time: meetingTime(booked.meeting!.at!) }));
    expect(button(meetingTime("2026-12-05T10:00:00+08:00"))).toBeUndefined();
    act(() => button(t("weekly-review.meeting_change"))!.click());
    expect(button(meetingTime("2026-12-05T10:00:00+08:00"))).toBeTruthy();
    act(() => button(t("weekly-review.meeting_keep"))!.click());
    expect(button(meetingTime("2026-12-05T10:00:00+08:00"))).toBeUndefined();
  });

  it("reads the review again when the hub refuses a time", async () => {
    hub.refuse = true;
    let stale = 0;
    act(() => root.render(<MeetingBar review={offered} onReview={() => {}} onStale={() => stale++} />));
    act(() => button(meetingTime(offered.meeting!.slots![0]!))!.click());
    await flush();
    expect(stale).toBe(1);
    expect(host.querySelector("[role=alert]")?.textContent).toBe("That time is no longer free. Pick another.");
  });

  it("shows nothing for a review without a meeting or a newer state", () => {
    act(() => root.render(<MeetingBar review={{ ...offered, meeting: undefined }} onReview={() => {}} onStale={() => {}} />));
    expect(host.textContent).toBe("");
    act(() => root.render(<MeetingBar review={{ ...offered, meeting: { state: "tentative", minutes: 30 } } as unknown as WeeklyReview} onReview={() => {}} onStale={() => {}} />));
    expect(host.textContent).toBe("");
  });
});

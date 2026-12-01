import { readFileSync } from "node:fs";
import { join } from "node:path";
import { afterEach, describe, expect, it, vi } from "vitest";
import { t } from "../i18n";
import {
  cachedAgentsHighlights,
  fetchAgentsHighlights,
  filterHighlightGroups,
  formatHighlightGroupTitle,
  formatHighlightReason,
  HighlightsUnsupportedError,
  isHighlightsPayload,
  lockHighlightGroupsOrder,
  resetHighlightsCacheForTest,
  resolveHighlightSession,
  type AgentsHighlights,
  type HighlightsGroup,
  type HighlightsItem,
} from "./agent-highlights";
import { api, ApiError } from "./api";
import { MANAGER_HEADER } from "./manager-choice";
import { stateName } from "./state-labels";
import type { Session } from "./types";

vi.mock("./api", async (original) => ({ ...await original<typeof import("./api")>(), api: vi.fn() }));

afterEach(() => {
  vi.resetAllMocks();
  resetHighlightsCacheForTest();
});

const fixturePath = join(__dirname, "..", "..", "..", "spec", "fixtures", "agent-highlights", "ranking.json");
const fixture = JSON.parse(readFileSync(fixturePath, "utf8")) as {
  version: number;
  cases: { name: string; input: { now: string }; expected: AgentsHighlights }[];
};

describe("agent-highlights contract and helpers", () => {
  it("parses and formats every shared ranking fixture case cleanly", () => {
    expect(fixture.cases.length).toBeGreaterThanOrEqual(3);
    for (const tc of fixture.cases) {
      expect(isHighlightsPayload(tc.expected)).toBe(true);
      const nowMs = Date.parse(tc.input.now);
      for (const group of tc.expected.groups) {
        expect(formatHighlightGroupTitle(group)).not.toBe("");
        for (const item of group.items) {
          const s = resolveHighlightSession(item, {}, []);
          expect(s.machine_id).toBe(item.machine_id);
          expect(s.session_id).toBe(item.session_id);
          expect(formatHighlightReason(item, nowMs)).not.toBe("");
        }
      }
    }
  });

  it("caches successful responses per manager and translates 404 into HighlightsUnsupportedError", async () => {
    const payload = fixture.cases[1].expected;
    vi.mocked(api).mockResolvedValueOnce(payload);
    const got = await fetchAgentsHighlights("example");
    expect(got).toEqual(payload);
    expect(cachedAgentsHighlights("example")).toEqual(payload);
    expect(cachedAgentsHighlights("other")).toBeNull();
    expect(api).toHaveBeenCalledWith("/agents/highlights", expect.objectContaining({
      headers: { [MANAGER_HEADER]: "example" },
    }));

    vi.mocked(api).mockRejectedValueOnce(new ApiError(404, "not found", { error: "not found" }));
    await expect(fetchAgentsHighlights("example")).rejects.toBeInstanceOf(HighlightsUnsupportedError);
  });

  it("prefers live store sessions over summary snapshots while keeping summary view fallback", () => {
    const item = fixture.cases[1].expected.groups[0].items[0];
    const live: Session = {
      ...item.summary!,
      title: "Live Updated Title",
      state: "working",
      view: undefined,
    };
    const resolved = resolveHighlightSession(item, { m1: [live] }, []);
    expect(resolved.title).toBe("Live Updated Title");
    expect(resolved.state).toBe("working");
    expect(resolved.view).toEqual(item.summary!.view);
  });

  it("formats all explainable reason codes and relative ages", () => {
    const nowMs = Date.parse("2026-11-30T12:00:00Z");
    const base: HighlightsItem = {
      machine_id: "m1",
      session_id: "s1",
      score: 40,
      reason_code: "pinned",
      reason_arg: "",
      pinned: true,
    };
    expect(formatHighlightReason({ ...base, reason_code: "needs_you" }, nowMs)).toBe(stateName("needs_you"));
    expect(formatHighlightReason({ ...base, reason_code: "pinned" }, nowMs)).toBe(t("agents-highlights.reason_pinned"));
    expect(formatHighlightReason({ ...base, reason_code: "unread" }, nowMs)).toBe(t("agents-highlights.reason_unread"));
    expect(formatHighlightReason({ ...base, reason_code: "just_finished" }, nowMs)).toBe(stateName("just_finished"));
    expect(formatHighlightReason({ ...base, reason_code: "new_progress" }, nowMs)).toBe(t("agents-highlights.reason_new_progress"));
    expect(formatHighlightReason({ ...base, reason_code: "recent_msg" }, nowMs)).toBe(t("agents-highlights.reason_recent_msg"));
    expect(formatHighlightReason({ ...base, reason_code: "working" }, nowMs)).toBe(stateName("working"));
    expect(formatHighlightReason({ ...base, reason_code: "recent_open" }, nowMs)).toBe(t("agents-highlights.reason_recent_open"));
    expect(formatHighlightReason({ ...base, reason_code: "recent_open", last_opened_at: "2026-11-30T11:59:40Z" }, nowMs))
      .toBe(t("agents-highlights.reason_recent_open_ago", { age: t("agents-highlights.age_just_now") }));
    expect(formatHighlightReason({ ...base, reason_code: "recent_open", last_opened_at: "2026-11-30T11:48:00Z" }, nowMs))
      .toBe(t("agents-highlights.reason_recent_open_ago", { age: t("agents-highlights.age_minutes", { count: 12 }) }));
    expect(formatHighlightReason({ ...base, reason_code: "recent_open", last_opened_at: "2026-11-30T09:00:00Z" }, nowMs))
      .toBe(t("agents-highlights.reason_recent_open_ago", { age: t("agents-highlights.age_hours", { count: 3 }) }));
    expect(formatHighlightReason({ ...base, reason_code: "recent_open", last_opened_at: "2026-11-28T12:00:00Z" }, nowMs))
      .toBe(t("agents-highlights.reason_recent_open_ago", { age: t("agents-highlights.age_days", { count: 2 }) }));
    expect(formatHighlightReason({ ...base, reason_code: "direction" }, nowMs)).toBe(t("agents-highlights.reason_direction"));
    expect(formatHighlightReason({ ...base, reason_code: "direction", reason_arg: "Core Reliability" }, nowMs))
      .toBe(t("agents-highlights.reason_direction_named", { name: "Core Reliability" }));
    expect(formatHighlightReason({ ...base, reason_code: "todo" }, nowMs)).toBe(t("agents-highlights.reason_todo"));
    expect(formatHighlightReason({ ...base, reason_code: "todo", reason_arg: "Audit API" }, nowMs))
      .toBe(t("agents-highlights.reason_todo_named", { name: "Audit API" }));
  });

  it("freezes row order while hovered while updating item metadata in place and filters by query", () => {
    const groups = fixture.cases[1].expected.groups;
    const focused = groups[1];
    const reordered: HighlightsGroup[] = [
      groups[0],
      {
        ...focused,
        items: [...focused.items].reverse().map((it) => ({ ...it, score: it.score + 5 })),
      },
      groups[2],
    ];
    const locked = lockHighlightGroupsOrder(groups, reordered);
    expect(locked[1].items.map((it) => it.session_id)).toEqual(focused.items.map((it) => it.session_id));
    expect(locked[1].items[0].score).toBe(focused.items[0].score + 5);

    const filtered = filterHighlightGroups(groups, "benchmark", {}, []);
    expect(filtered).toHaveLength(1);
    expect(filtered[0].kind).toBe("focused");
    expect(filtered[0].items.map((it) => it.session_id)).toEqual(["s-unread"]);
  });
});

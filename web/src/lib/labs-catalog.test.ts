import { describe, expect, it } from "vitest";
import { LABS_CATALOG, unseenLabs, visibleLabs } from "./labs-catalog";

describe("the Labs catalog", () => {
  it("only offers supported experiments and keeps the browser renderer available on older hubs", () => {
    expect(visibleLabs({})).toEqual(["terminal"]);
    expect(visibleLabs({ todos_v2: false, integrations_v2: true, timeline_highlights: false, agents_highlights: false })).toEqual(LABS_CATALOG);
    expect(unseenLabs({ todos_v2: false, timeline_highlights: false, agents_highlights: false }, false, [])).toEqual(["todos_v2", "timeline_highlights", "agents_highlights", "terminal"]);
  });

  it("excludes enabled, seen and pending experiments", () => {
    const settings = { todos_v2: false, integrations_v2: false, timeline_highlights: false, agents_highlights: true };
    expect(unseenLabs(settings, true, ["todos_v2", "timeline_highlights", "retired_trial"])).toEqual(["integrations_v2"]);
    expect(unseenLabs({ ...settings, integrations_v2: true }, true, ["todos_v2", "timeline_highlights"])).toEqual([]);
    expect(unseenLabs(settings, false, ["terminal"], ["todos_v2", "integrations_v2", "timeline_highlights"])).toEqual([]);
  });
});

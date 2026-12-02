// Simplified Chinese screens that still read English: the Agents filter's and New work session's "Harness", the rename
// dialog's "标签名（herdr tab）", and the command palette's "Workspace · …" headings, which node-palette.ts wrote by
// hand. (herdr is an engine's name, kept as is; Claude's "(Recommended)" suffix is lib/answered.ts's.)
import { describe, expect, it } from "vitest";
import { t } from "./index";

describe("zh-Hans words that were English", () => {
  it("uses plain Agent-tool wording in the filter and consistent kind names in session fields", () => {
    expect(t("lib-agent-filter.filter_harness")).toBe("Agent 工具");
    for (const key of ["work-session.harness", "work-session-browser.harness"]) expect(t(key), key).toBe("Agent 类型");
    expect(t("work-session-browser.unknown_harness")).toBe("未知 Agent 类型");
    expect(t("work-session.harness_changed")).not.toMatch(/harness/i);
  });

  it("names the rename dialog's tab field in Chinese, the session's engine kept by its name", () => {
    expect(t("chat-sessiondialogs.tab_name", { engine: "herdr" })).toBe("herdr 标签名");
    expect(t("chat-sessiondialogs.tab_name", { engine: "Orca" })).toBe("Orca 标签名");
  });

  it("heads the palette's node commands in the menus' words", () => {
    expect(t("lib-node-palette.section_pane", { name: "整理发布说明" })).toBe("终端 · 整理发布说明");
    expect(t("lib-node-palette.section_tab", { name: "zsh" })).toBe("标签页 · zsh");
    expect(t("lib-node-palette.section_space", { name: "weather" })).toBe("空间 · weather");
  });
});

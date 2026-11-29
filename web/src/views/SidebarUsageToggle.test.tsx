// @vitest-environment jsdom
// The sidebar's usage card can be turned off (lib/sidebar-usage.ts, Settings › General › Appearance): shown by default,
// gone when off, and the setting's switch keeps nothing when it is back on.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initI18n, t } from "../i18n";
import { SIDEBAR_USAGE_KEY, sidebarUsageShown } from "../lib/sidebar-usage";
import type { UsageAccount } from "../lib/usage-windows";
import { SidebarUsage } from "./UsageBars";
import { SidebarUsageRow } from "./settings/LookSettings";
import { UsageSettingsRow } from "./settings/UsageSettingsRow";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const baseAccount: UsageAccount = {
  id: "a",
  provider: "codex",
  name: "账号 a",
  sampled_at: new Date().toISOString(),
  windows: [{ label: "5h", window_minutes: 300, used_percent: 86, resets_at: new Date(Date.now() + 3600_000).toISOString() }],
};
let accounts: UsageAccount[] = [baseAccount];

vi.mock("../lib/usage-windows", async (orig) => ({ ...(await orig<typeof import("../lib/usage-windows")>()), useUsageWindows: () => accounts }));
vi.mock("./UsageUnconnected", async () => {
  const { useEffect } = await import("react");
  return {
    UsageUnconnected: ({ onChange }: { onChange: (next: readonly { id: string; title: string; agent: string }[]) => void }) => {
      useEffect(() => onChange([{ id: "claude", title: "Claude Code", agent: "claude" }]), [onChange]);
      return null;
    },
  };
});

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  localStorage.clear();
  accounts = [{ ...baseAccount, windows: baseAccount.windows.map((window) => ({ ...window, used_percent: 86 })) }];
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});
afterEach(async () => {
  act(() => root.unmount());
  await act(async () => { await vi.dynamicImportSettled(); });
  host.remove();
  await initI18n("zh-Hans");
});

describe("sidebar usage card setting", () => {
  it("is shown by default", async () => {
    await act(async () => root.render(<SidebarUsage />));
    expect(sidebarUsageShown()).toBe(true);
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
    expect(host.textContent).toContain("账号 a");
  });

  it("stays hidden well below the limit and appears near it", async () => {
    accounts = [{ ...accounts[0], windows: [{ ...accounts[0].windows[0], used_percent: 24 }] }];
    await act(async () => root.render(<SidebarUsage />));
    expect(host.querySelector("[data-usage-bars]")).toBeNull();

    accounts = [{ ...accounts[0], windows: [{ ...accounts[0].windows[0], used_percent: 86 }] }];
    await act(async () => root.render(<SidebarUsage />));
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
  });

  it("keeps every window reachable from Settings while the sidebar card is hidden", async () => {
    accounts = [{ ...accounts[0], windows: [{ ...accounts[0].windows[0], used_percent: 24 }] }];
    await act(async () => root.render(<UsageSettingsRow />));
    expect(host.querySelector("[data-usage-bars]")).toBeNull();
    const view = [...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent?.trim() === "查看用量")!;
    await act(async () => view.click());
    await act(async () => { await vi.dynamicImportSettled(); });
    expect(document.body.querySelector("[data-usage-popover]")).not.toBeNull();
    expect(document.body.textContent).toContain("账号 a");
  });

  it("uses the sidebar's live-account filter in Settings and keeps unconnected setup", async () => {
    const now = Date.now();
    accounts = [
      { ...baseAccount, windows: [{ ...baseAccount.windows[0], used_percent: 86, resets_at: new Date(now + 3600_000).toISOString() }] },
      {
        id: "stale", provider: "codex", name: "四天前的账号",
        sampled_at: new Date(now - 4 * 86400_000).toISOString(),
        windows: [{ label: "5h", window_minutes: 300, used_percent: 99, resets_at: new Date(now + 3600_000).toISOString() }],
      },
      {
        id: "reset", provider: "codex", name: "已重置账号",
        sampled_at: new Date(now).toISOString(),
        windows: [{ label: "5h", window_minutes: 300, used_percent: 99, resets_at: new Date(now - 60_000).toISOString() }],
      },
      { id: "empty", provider: "codex", name: "空账号", sampled_at: new Date(now).toISOString(), windows: [] },
    ];
    await act(async () => root.render(<><SidebarUsage /><UsageSettingsRow /></>));
    expect(host.textContent).toContain("账号 a");
    for (const name of ["四天前的账号", "已重置账号", "空账号"]) expect(host.textContent).not.toContain(name);

    const view = [...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent?.trim() === "查看用量")!;
    await act(async () => view.click());
    await act(async () => { await vi.dynamicImportSettled(); });
    const popover = document.body.querySelector("[data-usage-popover]")!;
    expect(popover.textContent).toContain("账号 a");
    for (const name of ["四天前的账号", "已重置账号", "空账号"]) expect(popover.textContent).not.toContain(name);
    expect(popover.textContent).toContain("Claude Code");
    expect(popover.textContent).toContain(t("usage.connect_action"));
  });

  it("keeps a historical-only Codex reading visible and actionable", async () => {
    const now = Date.now();
    accounts = [{
      id: "rollout", provider: "codex", name: "Local Codex", reading_source: "rollout", stale: true,
      local: true, machines: ["MacBook"], sampled_at: new Date(now - 3600_000).toISOString(),
      windows: [{ label: "7d", window_minutes: 10080, used_percent: 68, resets_at: new Date(now + 86400_000).toISOString() }],
    }];
    await act(async () => root.render(<><SidebarUsage /><UsageSettingsRow /></>));
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
    expect(host.textContent).toContain(t("usage.codex_local_reading"));

    const view = [...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent?.trim() === "查看用量")!;
    await act(async () => view.click());
    await act(async () => { await vi.dynamicImportSettled(); });
    const popover = document.body.querySelector("[data-usage-popover]")!;
    expect(popover.textContent).toContain(t("usage.codex_local_reading"));
    expect(popover.textContent).toContain("Claude Code");
    expect(popover.textContent).toContain(t("usage.connect_action"));
  });

  it("keeps mixed calm live and historical readings in Settings without forcing the sidebar open", async () => {
    const now = Date.now();
    accounts = [
      { ...baseAccount, windows: [{ ...baseAccount.windows[0], used_percent: 24 }] },
      {
        id: "rollout", provider: "codex", name: "Local Codex", reading_source: "rollout", stale: true,
        local: true, machines: ["MacBook"], sampled_at: new Date(now - 3600_000).toISOString(),
        windows: [{ label: "7d", window_minutes: 10080, used_percent: 68, resets_at: new Date(now + 86400_000).toISOString() }],
      },
    ];
    await act(async () => root.render(<><SidebarUsage /><UsageSettingsRow /></>));
    expect(host.querySelector("[data-usage-bars]")).toBeNull();

    const view = [...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent?.trim() === "查看用量")!;
    await act(async () => view.click());
    await act(async () => { await vi.dynamicImportSettled(); });
    const popover = document.body.querySelector("[data-usage-popover]")!;
    expect(popover.textContent).toContain("账号 a");
    expect(popover.textContent).toContain(t("usage.codex_local_reading"));
  });

  it("keeps a notice-only extension visible even when no quota bar earns the card", async () => {
    accounts = [{ id: "cool", provider: "claude", name: "冷却席位", sampled_at: new Date().toISOString(), windows: [], notice: "冷却中 · 20 分钟后恢复" }];
    await act(async () => root.render(<SidebarUsage />));
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
    expect(host.querySelector('[data-usage-notice-strip="cool"]')).not.toBeNull();
    expect(host.textContent).toContain("冷却中 · 20 分钟后恢复");
  });

  it("shows the degraded account that opened the card instead of only calmer rows", async () => {
    const now = Date.now();
    accounts = [
      { ...baseAccount, id: "calm-a", name: "平静 A", windows: [{ ...baseAccount.windows[0], used_percent: 40 }] },
      { ...baseAccount, id: "calm-b", name: "平静 B", windows: [{ ...baseAccount.windows[0], used_percent: 60 }] },
      { ...baseAccount, id: "degraded", name: "不可达席位", sampled_at: new Date(now).toISOString(), problem: "unreachable", windows: [{ ...baseAccount.windows[0], used_percent: 10 }] },
    ];
    await act(async () => root.render(<SidebarUsage />));
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
    expect(host.textContent).toContain("不可达席位");
    expect(host.textContent).not.toContain("平静 A");
    expect(host.textContent).not.toContain("平静 B");
  });

  it("keeps provider setup reachable from Settings with no quota accounts", async () => {
    accounts = [];
    await act(async () => root.render(<UsageSettingsRow />));
    const view = [...host.querySelectorAll<HTMLButtonElement>("button")].find((b) => b.textContent?.trim() === "查看用量")!;
    await act(async () => view.click());
    await act(async () => { await vi.dynamicImportSettled(); });
    expect(document.body.querySelector("[data-usage-popover]")).not.toBeNull();
    expect(document.body.textContent).toContain("Claude Code");
    expect(document.body.textContent).toContain(t("usage.connect_action"));
  });

  it("probes and shows unconnected providers when there is no quota account", async () => {
    accounts = [];
    await act(async () => root.render(<SidebarUsage />));
    await act(async () => { await vi.dynamicImportSettled(); });
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
    expect(host.querySelector('[data-usage-unconnected="claude"]')).not.toBeNull();
    expect(host.textContent).toContain(t("usage.not_connected"));
  });

  it("keeps unconnected providers in the popover when quota accounts exist", async () => {
    accounts = [{ ...baseAccount, windows: [{ ...baseAccount.windows[0], used_percent: 86 }] }];
    await act(async () => root.render(<SidebarUsage />));
    await act(async () => { await vi.dynamicImportSettled(); });
    const strip = host.querySelector<HTMLButtonElement>("[data-usage-bars] button")!;
    await act(async () => strip.click());
    await act(async () => { await vi.dynamicImportSettled(); });
    const popover = document.body.querySelector("[data-usage-popover]")!;
    expect(popover.textContent).toContain("Claude Code");
    expect(popover.textContent).toContain(t("usage.connect_action"));
  });

  it("is gone once the setting is off, and back when it is turned on", async () => {
    await act(async () => root.render(<><SidebarUsageRow /><SidebarUsage /></>));
    const sw = () => host.querySelector<HTMLElement>("[role=switch]")!;
    expect(sw().getAttribute("aria-checked")).toBe("true");
    await act(async () => sw().click());
    expect(localStorage.getItem(SIDEBAR_USAGE_KEY)).toBe("0");
    expect(host.querySelector("[data-usage-bars]")).toBeNull();
    expect(host.textContent).not.toContain("账号 a");
    await act(async () => sw().click());
    expect(localStorage.getItem(SIDEBAR_USAGE_KEY)).toBeNull();
    expect(host.querySelector("[data-usage-bars]")).not.toBeNull();
  });
});

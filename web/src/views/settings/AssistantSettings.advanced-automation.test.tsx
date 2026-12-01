// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
vi.hoisted(() => { window.matchMedia ??= ((query: string) => ({ matches: false, media: query, onchange: null, addEventListener() {}, removeEventListener() {} })) as typeof window.matchMedia; });
vi.mock("../../ui/Markdown", () => ({ Markdown: () => null }));
vi.mock("../../lib/managers", () => ({
  useRoster: () => ({ default: "assistant", managers: [{ id: "assistant", name: "Personal" }] }),
  managerOrder: (r: { managers: unknown[] }) => r.managers,
}));
vi.mock("../assistant/Persona", () => ({ usePersona: () => ({ name: "Persona" }), PersonaAvatar: () => null }));
vi.mock("./Skills", () => ({ SkillsGroup: () => null }));
vi.mock("../../lib/store", () => ({ useStore: () => [], refreshAssistant: vi.fn() }));
import { initI18n, t } from "../../i18n";
import { resetManagerChoice, setRosterDefault } from "../../lib/manager-choice";
import { AssistantSettings } from "./AssistantSettings";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
let root: Root;
let host: HTMLDivElement;
let stored: Record<string, unknown>;
let writes: Record<string, unknown>[];
const json = (value: unknown) => new Response(JSON.stringify(value), { status: 200 });
const flush = async () => { for (let i = 0; i < 8; i++) await act(async () => { await Promise.resolve(); }); };
const disclosure = () => host.querySelector<HTMLButtonElement>('[data-settings-group="advanced-automation"] button[aria-expanded]');
const click = async (node: HTMLElement) => { await act(async () => { node.click(); }); await flush(); };
const mainSupervises = () => host.querySelector<HTMLButtonElement>(`[role="switch"][aria-label="${t("settings-assistantsettings.main_supervises")}"]`);

beforeEach(async () => {
  await initI18n("en");
  history.replaceState(null, "", "/settings?tab=persona");
  resetManagerChoice(); setRosterDefault("assistant");
  host = document.createElement("div"); document.body.append(host); root = createRoot(host);
  stored = {
    manager: "assistant", notes: "", agent_tasks: false,
    main_supervises_own_tasks: false, auto_supervision_mode: "all", auto_supervision_messages: true,
    supervision_triage: false, delivery_gate: "merged", orchestration_policy: "guided", claude_interactive: false,
  };
  writes = [];
  vi.stubGlobal("fetch", vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const path = String(input).split("?")[0];
    if (path.endsWith("/assistant")) {
      if (init?.method === "PUT") {
        const body = JSON.parse(String(init.body)); writes.push(body);
        stored = { ...stored, ...body };
      }
      return json(stored);
    }
    if (path.endsWith("/tasks")) return json({ tasks: [] });
    if (path.endsWith("/memory")) return json({ files: [] });
    throw new Error(`Unexpected path: ${path}`);
  }));
});

afterEach(() => { act(() => root.unmount()); host.remove(); vi.unstubAllGlobals(); });
async function render(revealAnchor?: string | null) { await act(async () => root.render(<AssistantSettings revealAnchor={revealAnchor} />)); await flush(); }

describe("Settings › Assistant › Advanced automation", () => {
  it("starts collapsed, saves through the original payloads, and keeps confirmed state across folds", async () => {
    await render();
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    expect(disclosure()?.textContent).toBe(t("settings-assistantsettings.advanced_automation"));
    expect(mainSupervises()).toBeNull();
    expect(host.textContent).not.toContain(t("settings-assistantsettings.delivery_gate"));

    await click(disclosure()!);
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("true");
    for (const key of ["main_supervises", "auto_supervision_mode", "supervision_triage", "delivery_gate", "orchestration_policy", "claude_interactive"]) {
      expect(host.textContent).toContain(t(`settings-assistantsettings.${key}`));
    }
    await click(mainSupervises()!);
    expect(writes).toEqual([{ main_supervises_own_tasks: true }]);
    expect(mainSupervises()?.getAttribute("aria-checked")).toBe("true");
    expect(disclosure()?.textContent).toContain(t("settings-assistantsettings.advanced_automation_customized"));
    const triage = host.querySelector<HTMLButtonElement>(`[role="switch"][aria-label="${t("settings-assistantsettings.supervision_triage")}"]`)!;
    await click(triage);
    expect(writes).toEqual([{ main_supervises_own_tasks: true }, { supervision_triage: true }]);
    expect(triage.getAttribute("aria-checked")).toBe("true");

    await click(disclosure()!);
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    await click(disclosure()!);
    expect(mainSupervises()?.getAttribute("aria-checked")).toBe("true");
    expect(triage.getAttribute("aria-checked")).toBe("true");
    expect(writes).toEqual([{ main_supervises_own_tasks: true }, { supervision_triage: true }]);
  });

  it("marks non-default values before the disclosure is opened", async () => {
    stored = { ...stored, delivery_gate: "live", orchestration_policy: "model_led" };
    await render();
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    expect(disclosure()?.textContent).toContain(t("settings-assistantsettings.advanced_automation_customized"));
    await click(disclosure()!);
    expect(host.querySelector<HTMLSelectElement>(`select[aria-label="${t("settings-assistantsettings.delivery_gate")}"]`)?.value).toBe("live");
    expect(host.querySelector<HTMLSelectElement>(`select[aria-label="${t("settings-assistantsettings.orchestration_policy")}"]`)?.value).toBe("model_led");
  });

  it.each([
    { auto_supervision_mode: "outcomes" },
    { supervision_triage: true },
    { claude_interactive: true },
  ])("marks another non-default control before opening", async (patch) => {
    stored = { ...stored, ...patch };
    await render();
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    expect(disclosure()?.textContent).toContain(t("settings-assistantsettings.advanced_automation_customized"));
  });

  it("opens existing deep links, follows a changed target, and still allows a manual fold", async () => {
    history.replaceState(null, "", "/settings?tab=persona#claude-interactive");
    await render();
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("true");
    expect(host.querySelector('[data-settings-row="claude-interactive"]')).not.toBeNull();

    await click(disclosure()!);
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    history.replaceState(null, "", "/settings?tab=persona#delivery-gate");
    await act(async () => root.render(<AssistantSettings />));
    await flush();
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("true");
    expect(host.querySelector('[data-settings-row="delivery-gate"]')).not.toBeNull();
  });

  it("opens for a settings search's row without the address naming it, and clearing the search leaves it as the user left it", async () => {
    await render("delivery-gate");
    expect(location.hash).toBe("");
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("true");
    expect(host.querySelector('[data-settings-row="delivery-gate"]')).not.toBeNull();
    // the search's anchor clears a moment after the jump: the fold stays open
    await render(null);
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("true");
    expect(host.querySelector('[data-settings-row="delivery-gate"]')).not.toBeNull();
  });

  it("opens again for a later search after a manual fold, and stays folded once that search clears", async () => {
    await render("delivery-gate");
    await click(disclosure()!);
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    // a cleared search does not reopen a fold the user closed
    await render(null);
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("false");
    // the next search names the row again
    await render("claude-interactive");
    expect(disclosure()?.getAttribute("aria-expanded")).toBe("true");
    expect(host.querySelector('[data-settings-row="claude-interactive"]')).not.toBeNull();
  });

  it("omits the disclosure when the hub has no advanced automation controls", async () => {
    for (const key of ["main_supervises_own_tasks", "auto_supervision_mode", "auto_supervision_messages", "supervision_triage", "delivery_gate", "orchestration_policy", "claude_interactive"]) delete stored[key];
    await render();
    expect(disclosure()).toBeNull();
    expect(host.textContent).toContain(t("settings-assistantsettings.agents_title"));
  });
});

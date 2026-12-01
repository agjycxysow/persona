// @vitest-environment jsdom
// Plan Edit keeps the task and common target on the first layer, with lossless engineering controls under Advanced options.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { PlanTask, TaskPlan } from "../../lib/feed";
import { getState } from "../../lib/store";
import { t } from "../../i18n";
import { PlanEditDialog } from "./PlanEdit";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const task: PlanTask = { title: "Write a report", prompt: "Summarize the notes", machine: "computer", cwd: "/work/report" };
const plan: TaskPlan = { id: "plan", conversation: "conversation", state: "open", tasks: [task] };
const before = { ...getState() };
let host: HTMLDivElement;
let root: Root;
let onStart: (edits: Partial<PlanTask>[]) => void;
let onClose: () => void;

const flush = () => act(async () => { await Promise.resolve(); });
const prompt = () => document.querySelector<HTMLTextAreaElement>("#plan-plan-0-prompt")!;
const advanced = () => document.querySelector<HTMLElement>('[data-testid="plan-edit-advanced-0"] > summary')!;
const advancedOpen = () => advanced().parentElement!.hasAttribute("open");
const click = async (element: HTMLElement) => {
  await act(async () => element.click());
  await flush();
};
async function change(element: HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement, value: string) {
  const prototype = element instanceof HTMLTextAreaElement ? HTMLTextAreaElement.prototype : element instanceof HTMLSelectElement ? HTMLSelectElement.prototype : HTMLInputElement.prototype;
  await act(async () => {
    Object.getOwnPropertyDescriptor(prototype, "value")!.set!.call(element, value);
    element.dispatchEvent(new Event(element instanceof HTMLInputElement || element instanceof HTMLTextAreaElement ? "input" : "change", { bubbles: true }));
  });
  await flush();
}

beforeEach(async () => {
  Object.assign(getState(), { features: [], machines: [{ id: "computer", name: "Work computer", online: true }] });
  vi.stubGlobal("matchMedia", () => ({ matches: false, addEventListener() {}, removeEventListener() {} }));
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
  onStart = vi.fn();
  onClose = vi.fn();
  await act(async () => root.render(<PlanEditDialog plan={plan} original={plan} onStart={onStart} onClose={onClose} />));
  await flush();
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  document.body.innerHTML = "";
  Object.assign(getState(), before);
  vi.unstubAllGlobals();
});

describe("Plan Edit two-layer form", () => {
  it("focuses the task first and folds the engineering controls by default", () => {
    expect(document.activeElement).toBe(prompt());
    expect(prompt().compareDocumentPosition(advanced()) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(advancedOpen()).toBe(false);
    expect(document.querySelector<HTMLInputElement>("#plan-plan-0-cwd")!.value).toBe("/work/report");
    expect(document.querySelector<HTMLInputElement>("#plan-plan-0-title")!.value).toBe("Write a report");
    expect(document.querySelector<HTMLSelectElement>("#plan-plan-0-machine")!.value).toBe("computer");
  });

  it("keeps edited values and the complete start payload across a fold", async () => {
    await click(advanced());
    expect(advancedOpen()).toBe(true);
    await change(document.querySelector<HTMLInputElement>("#plan-plan-0-cwd")!, "/work/custom");
    await change(document.querySelector<HTMLInputElement>("#plan-plan-0-model")!, "model-custom");
    await change(document.querySelector<HTMLSelectElement>("#plan-plan-0-permission")!, "bypassPermissions");
    await change(prompt(), "Summarize the expanded notes");
    await click(advanced());
    expect(advancedOpen()).toBe(false);
    expect(advanced().textContent).toContain("/work/custom");
    expect(advanced().textContent).toContain("model-custom");
    expect(advanced().textContent).toContain(t("assistant-taskeditor.plan_edit_advanced_configured"));
    expect(prompt().value).toBe("Summarize the expanded notes");
    expect(document.querySelector<HTMLInputElement>("#plan-plan-0-cwd")!.value).toBe("/work/custom");
    await click([...document.querySelectorAll<HTMLButtonElement>("button")].find((button) => button.textContent?.trim() === t("assistant-tasks.plan_start"))!);
    expect(onStart).toHaveBeenCalledWith([{
      title: "Write a report",
      prompt: "Summarize the expanded notes",
      machine: "computer",
      cwd: "/work/custom",
      model: "model-custom",
      permission: "bypassPermissions",
    }]);
    expect(onClose).not.toHaveBeenCalled();
  });

  it("keeps each task's disclosure and values independent", async () => {
    const multi: TaskPlan = { ...plan, tasks: [task, { ...task, title: "Second task", prompt: "Check the second task", cwd: "/work/second" }] };
    await act(async () => root.render(<PlanEditDialog key="multi" plan={multi} original={multi} onStart={onStart} onClose={onClose} />));
    await flush();
    expect(document.activeElement).toBe(document.querySelector("#plan-plan-0-prompt"));
    const rows = [...document.querySelectorAll<HTMLDetailsElement>('[data-testid^="plan-edit-advanced-"]')];
    expect(rows).toHaveLength(2);
    expect(rows.every((row) => !row.open)).toBe(true);
    const secondSummary = rows[1]!.querySelector("summary")!;
    secondSummary.focus();
    await click(secondSummary);
    expect(rows[0]!.open).toBe(false);
    expect(rows[1]!.open).toBe(true);
    expect(document.activeElement).toBe(secondSummary);
    expect(document.querySelector<HTMLInputElement>("#plan-plan-1-cwd")!.value).toBe("/work/second");
    expect(document.querySelector<HTMLTextAreaElement>("#plan-plan-0-prompt")!.value).toBe("Summarize the notes");
    await click(rows[0]!.querySelector("summary")!);
    expect(rows[0]!.open).toBe(true);
    expect(rows[1]!.open).toBe(true);
  });
});

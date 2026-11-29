// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { initI18n } from "../../i18n";
import type { api } from "../../lib/api";
import { memoryEntries, type MemoryFile } from "../../lib/memory";
import { MemoryDialog } from "./AssistantMemory";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
const file: MemoryFile = {
  name: "travel-preferences.md",
  content: "---\nprivate: metadata\n---\n",
  card: { title: "Travel preferences", category: "reference", body: "**Keep this plain.**", revision: "initial", edit_metadata: true },
};
const button = (text: string) => [...document.querySelectorAll<HTMLButtonElement>('[role="dialog"] button')].find((b) => b.textContent?.trim() === text)!;
const click = async (text: string) => { await act(async () => button(text).click()); };
let host: HTMLDivElement;
let root: Root;

beforeEach(async () => {
  window.matchMedia ??= ((query: string) => ({ matches: false, media: query, addEventListener() {}, removeEventListener() {} })) as typeof window.matchMedia;
  await initI18n("en");
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});
afterEach(() => { act(() => root.unmount()); host.remove(); });

it("edits the displayed fields and sends only the changed value plus the revision", async () => {
  const saved = { ...file, card: { ...file.card!, category: "project", revision: "updated" } };
  const request = vi.fn(async () => saved);
  await act(async () => root.render(<MemoryDialog entry={memoryEntries([file])[0]} scopedApi={request as unknown as typeof api} onClose={() => {}} onChanged={() => {}} />));
  expect(document.body.textContent).toContain("**Keep this plain.**");
  expect(document.body.textContent).not.toContain("travel-preferences.md");
  expect(document.body.textContent).not.toContain("private: metadata");
  await click("Edit");
  const editor = document.querySelector('[role="dialog"]')!;
  expect(editor.querySelector("input")?.value).toBe("Travel preferences");
  expect(editor.querySelector("textarea")?.value).toBe("**Keep this plain.**");
  const category = editor.querySelector("select")!;
  await act(async () => {
    category.value = "project";
    category.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await click("Save");
  expect(request).toHaveBeenCalledWith("/assistant/memory/travel-preferences.md", { method: "PATCH", json: { revision: "initial", category: "project" } });
  expect(editor.textContent).toContain("Project");
});

it("keeps an old hub's note readable and confirms before deleting", async () => {
  const request = vi.fn(async () => ({}));
  const close = vi.fn();
  const legacy = { ...file, card: undefined, content: "---\nname: Travel\n---\nRemember the train." };
  await act(async () => root.render(<MemoryDialog entry={memoryEntries([legacy])[0]} scopedApi={request as unknown as typeof api} onClose={close} onChanged={() => {}} />));
  expect(document.body.textContent).toContain("Remember the train.");
  expect(button("Edit")).toBeUndefined();
  await click("Delete");
  expect(request).not.toHaveBeenCalled();
  expect(document.body.textContent).toContain("Delete this memory?");
  await click("Cancel");
  expect(request).not.toHaveBeenCalled();
  await click("Delete");
  await click("Delete");
  expect(request).toHaveBeenCalledWith("/assistant/memory/travel-preferences.md", { method: "DELETE" });
  expect(close).toHaveBeenCalledOnce();
});

// @vitest-environment jsdom
// A file a conversation linked that is gone when it is opened (#18227): the hub answers 404 not_found, and the viewer
// says the file is no longer there, on which computer and at which path, with no Retry; any other failure still offers
// Retry with its own words.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
vi.hoisted(() => {
  window.matchMedia ??= ((query: string) => ({ matches: false, media: query, onchange: null, addEventListener() {}, removeEventListener() {}, addListener() {}, removeListener() {}, dispatchEvent: () => false })) as typeof window.matchMedia;
});
import { t } from "../../../i18n";
import { ApiError } from "../../../lib/api";
import { shortPath } from "../../../lib/format";

let answer: () => Promise<unknown> = () => Promise.reject(new Error("no answer"));
vi.mock("../../../lib/api", async (orig) => ({
  ...(await orig<typeof import("../../../lib/api")>()),
  api: () => answer(),
}));
vi.mock("../../../lib/store", async (orig) => {
  const real = await orig<typeof import("../../../lib/store")>();
  return { ...real, useStore: <T,>(select: (s: ReturnType<typeof real.getState>) => T) => select({ ...real.getState(), machines: [{ id: "m1", name: "Studio", online: true }] as never }) };
});

const { FileView } = await import("./FileView");

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const retry = () => [...document.querySelectorAll("button")].find((b) => b.textContent?.trim() === t("session-files-fileview.retry"));

let host: HTMLDivElement;
let root: Root;

beforeEach(() => {
  vi.stubGlobal("ResizeObserver", class { observe() {} unobserve() {} disconnect() {} });
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  vi.unstubAllGlobals();
});

async function open(path: string, cwd?: string) {
  await act(async () => root.render(<FileView mid="m1" path={path} cwd={cwd} onClose={() => {}} onOpenPath={() => {}} />));
  for (let i = 0; i < 10; i++) await act(async () => { await Promise.resolve(); });
}

describe("a file that is not there", () => {
  const gone = (words: string) => () => Promise.reject(new ApiError(404, words, { error: words, code: "not_found", retryable: false }));

  it("says it is gone and where it was, without Retry", async () => {
    answer = gone("lstat /home/me/projects/demo/notes.md: no such file or directory");
    await open("notes.md", "/home/me/projects/demo");
    const text = host.textContent ?? "";
    expect(text).toContain(t("session-files-fileview.open_failed"));
    expect(text).toContain(t("lib-file-ops.not_found"));
    expect(text).toContain(`Studio · ${shortPath("/home/me/projects/demo/notes.md")}`); // a relative path is in the conversation's folder
    expect(text).not.toContain("HTTP");
    expect(retry()).toBeUndefined();
  });

  it("keeps an absolute or home path as asked", async () => {
    answer = gone("lstat /private: no such file or directory");
    await open("/private/tmp/demo/out.txt", "/home/me/projects/demo");
    expect(host.textContent).toContain("Studio · /private/tmp/demo/out.txt");
    answer = gone("lstat /home/me/notes: no such file or directory");
    await open("~/notes/today.md");
    expect(host.textContent).toContain("Studio · ~/notes/today.md");
  });

  it("leaves every other failure as it was, with Retry", async () => {
    answer = () => Promise.reject(new ApiError(502, "rpc: connection closed", { error: "rpc: connection closed", code: "internal" }));
    await open("/home/me/projects/demo/notes.md");
    expect(host.textContent).not.toContain(t("lib-file-ops.not_found"));
    expect(retry()).toBeDefined();
  });
});

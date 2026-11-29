// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { initI18n, t } from "../../../i18n";
import { setPairedToken } from "../../../lib/api";
import { MANAGER_HEADER, resetManagerChoice } from "../../../lib/manager-choice";
import { resetRoster, setRoster } from "../../../lib/managers";
import { ownedAssistant } from "../../../lib/scoped-assistant-api";
import { useExtensionBinding, useExtensionConfiguration } from "./extensionDrafts";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;

const id = "example-notes";
const manager = "work";
const roster = { default: "assistant", managers: [
  { id: "assistant", name: "Home", online: true },
  { id: manager, name: "Work", online: true },
] };
let host: HTMLDivElement;
let root: Root;

function ConfigurationProbe() {
  const binding = useExtensionBinding(id, ownedAssistant(manager));
  const { draft, edit, save, saveNow, canSave, checkFailed } = useExtensionConfiguration(id, binding, undefined);
  return <>
    <output data-name>{String(draft.name ?? "")}</output>
    <output data-folder>{String(draft.folder ?? "")}</output>
    <button onClick={() => edit(["name"], "My draft")}>Edit</button>
    <button disabled={!canSave} onClick={() => void save()}>Save</button>
    <button onClick={() => void saveNow(["enabled"], true)}>Enable</button>
    {checkFailed && <p role="alert">{checkFailed}</p>}
  </>;
}

const click = (name: string) => act(async () => {
  [...host.querySelectorAll("button")].find((button) => button.textContent === name)!.click();
});
const shown = (name: string) => host.querySelector(`[data-${name}]`)?.textContent;
const config = (name: string, folder: string, enabled = false) => ({ name, folder, enabled });
const remote = (config: object, revision?: string) => ({
  id, name: "Example Notes", source: "installed", config, revision,
});

beforeEach(async () => {
  resetManagerChoice();
  setPairedToken("");
  setRoster(roster);
  await initI18n("en");
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(() => {
  act(() => root.unmount());
  host.remove();
  resetRoster();
  resetManagerChoice();
  vi.unstubAllGlobals();
});

function serve(read: () => object, write: (body: unknown, url: URL) => Response) {
  vi.stubGlobal("fetch", vi.fn(async (path: string, init?: RequestInit) => {
    const url = new URL(path, "https://app.example.test");
    if (url.pathname.endsWith("/managers")) return Response.json(roster);
    if (!url.pathname.includes(`/${id}/-/`)) return Response.json({});
    expect(new Headers(init?.headers).get(MANAGER_HEADER)).toBe(manager);
    return init?.method === "PUT" ? write(JSON.parse(String(init.body)), url) : Response.json(read());
  }));
}

it("rebases the unsaved draft on a 409 and submits its new version only after another Save", async () => {
  let saved = remote(config("Saved name", "Old folder"), "one");
  const latest = remote(config("Remote name", "New folder"), "two");
  const write = vi.fn((body: unknown) => {
    if (write.mock.calls.length === 1) {
      return Response.json({ code: "settings_moved", current: { config: latest.config, revision: latest.revision } }, { status: 409 });
    }
    return Response.json(saved = remote((body as { config: object }).config, "three"));
  });
  serve(() => saved, write);
  await act(async () => root.render(<ConfigurationProbe />));
  await vi.waitFor(() => expect(shown("name")).toBe("Saved name"));
  await click("Edit");
  expect(shown("name")).toBe("My draft");
  await click("Save");
  expect(write).toHaveBeenCalledExactlyOnceWith({ config: config("My draft", "Old folder"), expected_revision: "one" }, expect.any(URL));
  expect(shown("name")).toBe("My draft");
  expect(shown("folder")).toBe("New folder");
  expect(host.querySelector("[role=alert]")?.textContent).toBe(t("settings-extensions.config_conflict_review"));

  saved = latest;
  await click("Save");
  expect(write).toHaveBeenLastCalledWith({ config: config("My draft", "New folder"), expected_revision: "two" }, expect.any(URL));
  expect(host.querySelector("[role=alert]")).toBeNull();
  expect(host.querySelectorAll("button")[1].disabled).toBe(true);
});

it.each(["one", undefined])("uses the revision when present on immediate saves and keeps the older wire payload compatible (%s)", async (revision) => {
  const saved = remote(config("Saved name", "Old folder"), revision);
  const expected = { config: config("Saved name", "Old folder", true), ...(revision && { expected_revision: revision }) };
  const write = vi.fn(() => Response.json(remote(expected.config, revision ? "two" : undefined)));
  serve(() => saved, write);
  await act(async () => root.render(<ConfigurationProbe />));
  await click("Enable");
  expect(write).toHaveBeenCalledExactlyOnceWith(expected, expect.any(URL));
  expect(write.mock.calls).toHaveLength(1);
});

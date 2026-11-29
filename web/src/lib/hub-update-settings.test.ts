// @vitest-environment jsdom
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { setToken } from "./api";
import type { HubBackupEntriesResponse, HubBackupScopeResponse } from "./hub-update";
import { hubUpdateBackupEntries, hubUpdateBackupScope } from "./hub-update-settings";

beforeEach(() => setToken("fixture-token"));
afterEach(() => {
  setToken("");
  vi.unstubAllGlobals();
});

it("reads the declared scope at the root and carries a logical path as one GET query value", async () => {
  const root = { policy_version: 1, path: "", parent: "", breadcrumbs: [], entries: [] } satisfies HubBackupScopeResponse;
  const path = "data/Notes & plans+#";
  const folder = {
    ...root,
    path,
    parent: "data",
    breadcrumbs: [{ name: "data", path: "data" }, { name: "Notes & plans+#", path }],
  } satisfies HubBackupScopeResponse;
  const fetcher = vi.fn<(path: string, init: RequestInit) => Promise<Response>>()
    .mockImplementationOnce(async () => Response.json(root))
    .mockImplementationOnce(async () => Response.json(folder));
  vi.stubGlobal("fetch", fetcher);

  await expect(hubUpdateBackupScope()).resolves.toEqual(root);
  await expect(hubUpdateBackupScope(path)).resolves.toEqual(folder);
  expect(fetcher.mock.calls.map(([url]) => url)).toEqual([
    "/api/v1/hub/update/backup-scope",
    "/api/v1/hub/update/backup-scope?path=data%2FNotes+%26+plans%2B%23",
  ]);
  for (const [, init] of fetcher.mock.calls) expect(init.method ?? "GET").toBe("GET");
});

it("uses a separate path segment for a snapshot ID and accepts legacy snapshot metadata", async () => {
  const id = "snapshot-fixture";
  const response = {
    backup: { id, version: "saved", build: 42, commit: "a".repeat(40), updated_at: "", created_at: "2026-11-12T00:00:00Z" },
    path: "",
    parent: "",
    breadcrumbs: [],
    entries: [{
      name: "data", path: "data", kind: "dir", size: 0, file_count: 0, included: true,
      hub_version_coupled: true, category: "state", purpose_key: "knowledge_base",
      purpose: "Saved knowledge base", has_children: false, has_nested_exclusions: false,
    }],
  } satisfies HubBackupEntriesResponse;
  const fetcher = vi.fn<(path: string, init: RequestInit) => Promise<Response>>()
    .mockImplementationOnce(async () => Response.json(response))
    .mockImplementationOnce(async () => Response.json({ error: "Invalid snapshot" }, { status: 409 }));
  vi.stubGlobal("fetch", fetcher);

  await expect(hubUpdateBackupEntries(id, "")).resolves.toEqual(response);
  await expect(hubUpdateBackupEntries("invalid/id", "data/notes")).rejects.toMatchObject({ status: 409 });
  expect(fetcher.mock.calls.map(([url]) => url)).toEqual([
    "/api/v1/hub/update/backups/snapshot-fixture/entries",
    "/api/v1/hub/update/backups/invalid%2Fid/entries?path=data%2Fnotes",
  ]);
});

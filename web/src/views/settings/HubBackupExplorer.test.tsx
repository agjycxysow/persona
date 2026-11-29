/// <reference types="node" />
// @vitest-environment jsdom
import { readFileSync } from "node:fs";
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { initI18n } from "../../i18n";
import type {
  HubBackupBrowseEntry,
  HubBackupEntriesResponse,
  HubBackupScopeResponse,
  HubUpdateBackup,
} from "../../lib/hub-update";

const scopeMock = vi.fn<(path?: string, signal?: AbortSignal) => Promise<HubBackupScopeResponse>>();
const entriesMock = vi.fn<(id: string, path?: string, signal?: AbortSignal) => Promise<HubBackupEntriesResponse>>();

vi.mock("../../lib/hub-update-settings", async (original) => ({
  ...(await original<typeof import("../../lib/hub-update-settings")>()),
  hubUpdateBackupScope: (path?: string, signal?: AbortSignal) => scopeMock(path, signal),
  hubUpdateBackupEntries: (id: string, path?: string, signal?: AbortSignal) => entriesMock(id, path, signal),
}));

await initI18n("en");
const { HubBackupExplorer, backupEntryPurpose } = await import("./HubBackupExplorer");

let root: Root;
let host: HTMLDivElement;

const BACKUPS: HubUpdateBackup[] = [
  {
    id: "snapshot-20261114120000000000-aaaaaaaaaaaa",
    version: "web-dev-new",
    build: 202611140001,
    commit: "a".repeat(40),
    updated_at: "2026-11-14T10:00:00Z",
    created_at: "2026-11-14T12:00:00Z",
  },
  {
    id: "snapshot-20261112120000000000-bbbbbbbbbbbb",
    version: "web-dev-legacy",
    build: 202611120001,
    commit: "b".repeat(40),
    updated_at: "2026-11-12T08:00:00Z",
    created_at: "2026-11-12T12:00:00Z",
  },
];

const ROOT_SCOPE: HubBackupScopeResponse = {
  policy_version: 1,
  path: "",
  parent: "",
  breadcrumbs: [],
  entries: [
    {
      name: "data",
      path: "data",
      kind: "dir",
      included: true,
      hub_version_coupled: true,
      category: "state",
      purpose_key: "knowledge_base",
      purpose: "Default knowledge base fallback.",
      has_children: true,
      has_nested_exclusions: true,
    },
    {
      name: "task-workspaces",
      path: "task-workspaces",
      kind: "dir",
      included: false,
      hub_version_coupled: false,
      category: "excluded",
      purpose_key: "task_workspaces",
      purpose: "Task workspaces fallback.",
      has_children: true,
      has_nested_exclusions: false,
    },
    {
      name: "hub.json",
      path: "hub.json",
      kind: "file",
      size: 2048,
      included: true,
      hub_version_coupled: true,
      category: "config",
      purpose_key: "hub_config",
      purpose: "Hub config fallback.",
      has_children: false,
      has_nested_exclusions: false,
    },
    {
      name: "web",
      path: "web",
      kind: "symlink",
      included: true,
      hub_version_coupled: true,
      category: "programs",
      purpose_key: "active_web",
      purpose: "Active web fallback.",
      has_children: false,
      has_nested_exclusions: false,
    },
    {
      name: "Hub database",
      path: "@database-0.dump",
      kind: "database",
      included: true,
      hub_version_coupled: true,
      category: "databases",
      purpose_key: "hub_database",
      purpose: "Hub database fallback.",
      has_children: false,
      has_nested_exclusions: false,
    },
    {
      name: "Persona program",
      path: "@program-personad.gz",
      kind: "program",
      included: true,
      hub_version_coupled: true,
      category: "programs",
      purpose_key: "hub_program",
      purpose: "Hub program fallback.",
      has_children: false,
      has_nested_exclusions: false,
    },
    {
      name: "scratch.tmp",
      path: "scratch.tmp",
      kind: "file",
      size: 512,
      included: false,
      hub_version_coupled: false,
      category: "excluded",
      purpose_key: "undeclared",
      purpose: "Undeclared runtime paths are excluded by default.",
      has_children: false,
      has_nested_exclusions: false,
    },
    {
      name: "future-item",
      path: "future-item",
      kind: "file",
      size: 1024,
      included: false,
      hub_version_coupled: false,
      category: "excluded",
      purpose_key: "future_unknown_rule",
      purpose: "Custom server fallback explanation for a future policy rule.",
      has_children: false,
      has_nested_exclusions: false,
    },
  ],
};

const DATA_SCOPE: HubBackupScopeResponse = {
  policy_version: 1,
  path: "data",
  parent: "",
  breadcrumbs: [{ name: "data", path: "data" }],
  entries: [
    {
      name: ".search",
      path: "data/.search",
      kind: "dir",
      included: false,
      hub_version_coupled: false,
      category: "excluded",
      purpose_key: "knowledge_search_index",
      purpose: "Search index fallback.",
      has_children: true,
      has_nested_exclusions: false,
    },
    {
      name: "notes.md",
      path: "data/notes.md",
      kind: "file",
      size: 4096,
      included: true,
      hub_version_coupled: true,
      category: "state",
      purpose_key: "knowledge_base",
      purpose: "Knowledge base fallback.",
      has_children: false,
      has_nested_exclusions: false,
    },
  ],
};

const SNAPSHOT_ROOT_V1: HubBackupEntriesResponse = {
  backup: { ...BACKUPS[0], policy_version: 1 },
  path: "",
  parent: "",
  breadcrumbs: [],
  entries: [
    {
      name: "data",
      path: "data",
      kind: "dir",
      size: 4 * 1024 * 1024,
      file_count: 12,
      included: true,
      hub_version_coupled: true,
      category: "state",
      purpose_key: "knowledge_base",
      purpose: "Knowledge base fallback.",
      has_children: true,
      has_nested_exclusions: false,
    },
    {
      name: "single-folder",
      path: "single-folder",
      kind: "dir",
      size: 1536,
      file_count: 1,
      included: true,
      hub_version_coupled: true,
      category: "state",
      purpose_key: "assistant_workspace",
      purpose: "Assistant workspace fallback.",
      has_children: true,
      has_nested_exclusions: false,
    },
    {
      name: "database-0.dump",
      path: "@database-0.dump",
      kind: "database",
      size: 1024 * 1024,
      included: true,
      hub_version_coupled: true,
      category: "databases",
      purpose_key: "hub_database",
      purpose: "Hub database fallback.",
      has_children: false,
      has_nested_exclusions: false,
    },
  ],
};

const SNAPSHOT_ROOT_LEGACY: HubBackupEntriesResponse = {
  backup: { ...BACKUPS[1] },
  path: "",
  parent: "",
  breadcrumbs: [],
  entries: [
    {
      name: "legacy-extra",
      path: "legacy-extra",
      kind: "file",
      size: 256,
      included: true,
      hub_version_coupled: false,
      category: "excluded",
      purpose_key: "undeclared",
      purpose: "This path was saved in the snapshot and is undeclared in the current backup policy.",
      has_children: false,
      has_nested_exclusions: false,
    },
  ],
};

function entryEl(path: string): HTMLElement {
  const el = host.querySelector<HTMLElement>(`[data-backup-entry="${path}"]`);
  expect(el, `entry ${path}`).not.toBeNull();
  return el!;
}

beforeEach(async () => {
  await initI18n("en");
  scopeMock.mockReset();
  entriesMock.mockReset();
  (globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
});

describe("HubBackupExplorer", () => {
  it("renders live scope root, omits misleading 0 B on live directories, drills down via entry.path, and navigates back", async () => {
    scopeMock.mockImplementation(async (path) => (path === "data" ? DATA_SCOPE : ROOT_SCOPE));
    await act(async () => root.render(<HubBackupExplorer backups={BACKUPS} />));

    expect(scopeMock).toHaveBeenCalledWith(undefined, expect.any(AbortSignal));
    expect(host.textContent).toContain("Policy v1");

    const dataRow = entryEl("data");
    expect(dataRow.textContent).toContain("Backed up");
    expect(dataRow.textContent).toContain("Has excluded items");
    expect(dataRow.textContent).toContain("Default knowledge base, including history and attachments referenced by the Manager.");
    expect(dataRow.querySelector('[data-testid="backup-entry-metric"]')).toBeNull();
    expect(dataRow.textContent).not.toContain("0 B");

    const workspaceRow = entryEl("task-workspaces");
    expect(workspaceRow.textContent).toContain("Not backed up");
    expect(workspaceRow.textContent).toContain("Independent of Hub version");
    expect(workspaceRow.textContent).toContain("Node-managed worktrees");
    expect(workspaceRow.textContent).not.toContain("0 B");

    const hubConfigRow = entryEl("hub.json");
    expect(hubConfigRow.querySelector("button")).toBeNull();
    expect(hubConfigRow.querySelector('[data-testid="backup-entry-metric"]')?.textContent).toBe("2.0 KB");

    const undeclaredRow = entryEl("scratch.tmp");
    expect(undeclaredRow.textContent).toContain("Not backed up");
    expect(undeclaredRow.textContent).toContain("Undeclared");

    const unknownRow = entryEl("future-item");
    expect(unknownRow.textContent).toContain("Custom server fallback explanation for a future policy rule.");

    // Drill down into data/ using its exact logical entry.path.
    await act(async () => dataRow.querySelector("button")!.click());
    expect(scopeMock).toHaveBeenCalledWith("data", expect.any(AbortSignal));
    expect(entryEl("data/.search").textContent).toContain("Full-text search index can be rebuilt");
    expect(entryEl("data/notes.md").querySelector('[data-testid="backup-entry-metric"]')?.textContent).toBe("4.0 KB");

    const breadcrumbs = host.querySelector('[data-testid="backup-breadcrumbs"]')!;
    expect(breadcrumbs.querySelector('[data-backup-crumb="data"]')?.getAttribute("aria-current")).toBe("location");

    // Navigate back using the Up button.
    const upButton = [...host.querySelectorAll("button")].find((b) => b.textContent === "Up")!;
    expect(upButton.disabled).toBe(false);
    await act(async () => upButton.click());
    expect(scopeMock).toHaveBeenLastCalledWith(undefined, expect.any(AbortSignal));
    expect(host.querySelector('[data-backup-entry="hub.json"]')).not.toBeNull();

    // Drill down again, test Refresh, then jump directly to Root via breadcrumb.
    await act(async () => entryEl("data").querySelector("button")!.click());
    const callsBeforeRefresh = scopeMock.mock.calls.length;
    const refreshBtn = host.querySelector<HTMLButtonElement>('button[aria-label="Refresh"]')!;
    await act(async () => refreshBtn.click());
    expect(scopeMock.mock.calls.length).toBe(callsBeforeRefresh + 1);
    expect(scopeMock).toHaveBeenLastCalledWith("data", expect.any(AbortSignal));

    const rootCrumb = host.querySelector<HTMLButtonElement>('[data-backup-crumb=""]')!;
    await act(async () => rootCrumb.click());
    expect(scopeMock).toHaveBeenLastCalledWith(undefined, expect.any(AbortSignal));
    expect(host.querySelector('[data-backup-entry="hub.json"]')).not.toBeNull();
  });

  it("shows an empty-folder message when a directory contains no entries", async () => {
    scopeMock.mockResolvedValue({
      policy_version: 1,
      path: "uploads",
      parent: "",
      breadcrumbs: [{ name: "uploads", path: "uploads" }],
      entries: [],
    });
    await act(async () => root.render(<HubBackupExplorer backups={BACKUPS} />));
    expect(host.textContent).toContain("This folder is empty.");
  });

  it("filters live scope entries between All, Backed up, and Not backed up with live counts", async () => {
    scopeMock.mockResolvedValue(ROOT_SCOPE);
    await act(async () => root.render(<HubBackupExplorer backups={BACKUPS} />));

    const filterBtn = (prefix: string) =>
      [...host.querySelectorAll<HTMLButtonElement>('[role="group"] button')].find((b) => b.textContent?.startsWith(prefix))!;

    expect(filterBtn("All").textContent).toBe("All (8)");
    expect(filterBtn("Backed up").textContent).toBe("Backed up (5)");
    expect(filterBtn("Not backed up").textContent).toBe("Not backed up (3)");

    await act(async () => filterBtn("Not backed up").click());
    expect(host.querySelectorAll('[data-backup-entry]')).toHaveLength(3);
    expect(host.querySelector('[data-backup-entry="task-workspaces"]')).not.toBeNull();
    expect(host.querySelector('[data-backup-entry="hub.json"]')).toBeNull();

    await act(async () => filterBtn("Backed up").click());
    expect(host.querySelectorAll('[data-backup-entry]')).toHaveLength(5);
    expect(host.querySelector('[data-backup-entry="data"]')).not.toBeNull();
    expect(host.querySelector('[data-backup-entry="task-workspaces"]')).toBeNull();

    // Empty-filter state when a folder has no excluded items.
    scopeMock.mockResolvedValueOnce({
      policy_version: 1,
      path: "only-included",
      parent: "",
      breadcrumbs: [{ name: "only-included", path: "only-included" }],
      entries: [ROOT_SCOPE.entries[2]],
    });
    await act(async () => entryEl("data").querySelector("button")!.click());
    await act(async () => filterBtn("Not backed up").click());
    expect(host.textContent).toContain("No items match this filter in the current folder.");
    const showAll = [...host.querySelectorAll("button")].find((b) => b.textContent === "Show all")!;
    await act(async () => showAll.click());
    expect(host.querySelectorAll('[data-backup-entry]')).toHaveLength(1);
  });

  it("switches to saved snapshot mode, switches snapshots, handles legacy snapshots, and formats folder file counts", async () => {
    scopeMock.mockResolvedValue(ROOT_SCOPE);
    entriesMock.mockImplementation(async (id) => (id === BACKUPS[1].id ? SNAPSHOT_ROOT_LEGACY : SNAPSHOT_ROOT_V1));

    await act(async () => root.render(<HubBackupExplorer backups={BACKUPS} />));

    const snapshotTab = [...host.querySelectorAll<HTMLButtonElement>('[role="tab"]')].find((b) => b.textContent === "Saved snapshot")!;
    await act(async () => snapshotTab.click());

    expect(entriesMock).toHaveBeenCalledWith(BACKUPS[0].id, undefined, expect.any(AbortSignal));
    expect(host.textContent).toContain("Policy v1");
    expect(entryEl("data").querySelector('[data-testid="backup-entry-metric"]')?.textContent).toBe("12 files · 4.0 MB");
    expect(entryEl("single-folder").querySelector('[data-testid="backup-entry-metric"]')?.textContent).toBe("1 file · 1.5 KB");
    expect(entryEl("@database-0.dump").querySelector('[data-testid="backup-entry-metric"]')?.textContent).toBe("1.0 MB");

    const select = host.querySelector<HTMLSelectElement>('select[aria-label="Saved snapshot"]')!;
    await act(async () => {
      select.value = BACKUPS[1].id;
      select.dispatchEvent(new Event("change", { bubbles: true }));
    });
    expect(entriesMock).toHaveBeenCalledWith(BACKUPS[1].id, undefined, expect.any(AbortSignal));
    expect(host.textContent).toContain("Legacy snapshot");
    expect(host.textContent).toContain("Captured before the explicit backup policy manifest.");
    expect(entryEl("legacy-extra").textContent).toContain("Saved in this snapshot, though undeclared in the current backup policy.");
  });

  it("shows empty snapshot state when no snapshots exist yet", async () => {
    scopeMock.mockResolvedValue(ROOT_SCOPE);
    await act(async () => root.render(<HubBackupExplorer backups={[]} />));

    const snapshotTab = [...host.querySelectorAll<HTMLButtonElement>('[role="tab"]')].find((b) => b.textContent === "Saved snapshot")!;
    await act(async () => snapshotTab.click());

    expect(entriesMock).not.toHaveBeenCalled();
    expect(host.textContent).toContain("No saved snapshots yet.");
  });

  it("shows an inline error banner and recovers on Retry", async () => {
    scopeMock.mockRejectedValueOnce(new Error("hub unavailable")).mockResolvedValueOnce(ROOT_SCOPE);

    await act(async () => root.render(<HubBackupExplorer backups={BACKUPS} />));
    expect(host.querySelector('[role="alert"]')?.textContent).toContain("hub unavailable");

    const retry = [...host.querySelectorAll("button")].find((b) => b.textContent === "Retry")!;
    await act(async () => retry.click());
    expect(host.querySelector('[role="alert"]')).toBeNull();
    expect(host.querySelector('[data-backup-entry="data"]')).not.toBeNull();
  });

  it("cancels and ignores stale out-of-order responses when rapidly clicking folders", async () => {
    let resolveData!: (value: HubBackupScopeResponse) => void;
    let resolveWorkspaces!: (value: HubBackupScopeResponse) => void;
    let dataSignal: AbortSignal | undefined;

    scopeMock.mockImplementation((path, signal) => {
      if (!path) return Promise.resolve(ROOT_SCOPE);
      if (path === "data") {
        dataSignal = signal;
        return new Promise((resolve) => { resolveData = resolve; });
      }
      return new Promise((resolve) => { resolveWorkspaces = resolve; });
    });

    await act(async () => root.render(<HubBackupExplorer backups={BACKUPS} />));

    await act(async () => entryEl("data").querySelector("button")!.click());
    await act(async () => entryEl("task-workspaces").querySelector("button")!.click());
    expect(dataSignal?.aborted).toBe(true);

    const workspaceTree: HubBackupScopeResponse = {
      policy_version: 1,
      path: "task-workspaces",
      parent: "",
      breadcrumbs: [{ name: "task-workspaces", path: "task-workspaces" }],
      entries: [
        {
          name: "repo-a",
          path: "task-workspaces/repo-a",
          kind: "dir",
          included: false,
          hub_version_coupled: false,
          category: "excluded",
          purpose_key: "task_workspaces",
          purpose: "Task workspace fallback.",
          has_children: true,
          has_nested_exclusions: false,
        },
      ],
    };

    // Resolve the second request first, then let the stale first request resolve later.
    await act(async () => resolveWorkspaces(workspaceTree));
    expect(host.querySelector('[data-backup-entry="task-workspaces/repo-a"]')).not.toBeNull();

    await act(async () => resolveData(DATA_SCOPE));
    expect(host.querySelector('[data-backup-entry="task-workspaces/repo-a"]')).not.toBeNull();
    expect(host.querySelector('[data-backup-entry="data/notes.md"]')).toBeNull();
  });

  it.each([
    { lang: "en", expected: "Node-managed worktrees, private Git objects, and task execution state survive a Hub upgrade in place." },
    { lang: "zh-Hans", expected: "Node 管理的 worktree、私有 Git 对象和任务执行状态独立于 Hub 版本，升级时原地保留。" },
    { lang: "ja", expected: "ノード管理の worktree・非公開 Git オブジェクト・タスク実行状態はハブ更新時もそのまま維持されます。" },
  ])("localizes purpose_key explanations in $lang and falls back to entry.purpose for unknown keys", async ({ lang, expected }) => {
    await initI18n(lang);
    const known: Pick<HubBackupBrowseEntry, "purpose_key" | "purpose" | "included"> = {
      purpose_key: "task_workspaces",
      purpose: "English fallback",
      included: false,
    };
    const unknown: Pick<HubBackupBrowseEntry, "purpose_key" | "purpose" | "included"> = {
      purpose_key: "unmapped_future_key",
      purpose: "Future policy explanation",
      included: true,
    };
    expect(backupEntryPurpose(known)).toBe(expected);
    expect(backupEntryPurpose(unknown)).toBe("Future policy explanation");
  });

  it("keeps HubBackupExplorer lazy-loaded from HubSettings without a static runtime import", () => {
    const source = readFileSync("src/views/settings/HubSettings.tsx", "utf8");
    const staticValueImports = [...source.matchAll(/^import\s+(?!type\b)[^;]*from\s+["']([^"']+)["']/gm)].map((m) => m[1]);
    expect(staticValueImports).not.toContain("./HubBackupExplorer");
    expect(source).toMatch(/lazy\(\(\) => import\(["']\.\/HubBackupExplorer["']\)\)/);
  });
});

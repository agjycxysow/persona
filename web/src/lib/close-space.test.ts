// @vitest-environment jsdom
import { beforeAll, describe, expect, it, vi } from "vitest";
import { initI18n } from "../i18n";
import { ApiError, api } from "./api";
import { spaceCloseScope, type SpaceCloseTarget } from "./close-space-request";
import { confirmSpaceClose, groupCloseSpaceTarget, incompleteSpaceClose, previewSpaceClose, spaceCloseNeedsPreview, spaceClosePreviewRequest, undoSpaceClose } from "./close-space";
import { hasFullDeviceAccess } from "./full-device-access";
import type { Machine, Session } from "./types";

vi.mock("./api", async (original) => ({ ...(await original<typeof import("./api")>()), api: vi.fn() }));

const target: SpaceCloseTarget = { machineId: "computer", manager: "assistant", name: "Project", groupId: "work" };
const row = (id: string, fields: Partial<Session> = {}): Session => ({
  session_id: id, machine_id: target.machineId, space_id: "work", workspace_id: "work",
  space_kind: "herdr", status: "idle", title: id, cwd: "/example/project", ...fields,
});

beforeAll(() => initI18n("en"));

describe("Close Space target", () => {
  it("includes the complete group's sessions and adds pinned or folded live workspace Agents", () => {
    const sessions = [row("listed"), row("offline", { status: "offline" }),
      row("pinned", { space_id: "separate" }), row("child", { space_id: "", folded_under: "listed" }),
      row("offline-elsewhere", { status: "offline", space_id: "separate" }),
      row("foreign-computer", { machine_id: "other" }), row("foreign-manager", { manager: "other" }),
      row("assistant", { assistant: true }), row("already-archived", { archived: true }),
    ];
    expect(spaceClosePreviewRequest(target, sessions)).toEqual({
      preview: true, sessions: ["listed", "offline", "child", "pinned"], workspace_id: "work", kind: "herdr",
    });
  });

  it("targets a single sidebar workspace by identity, not by a shared directory", () => {
    const { groupId: _groupId, ...scope } = target;
    expect(spaceClosePreviewRequest({ ...scope, workspace: { id: "work", kind: "orca" } }, [
      row("direct", { space_id: "other", space_kind: "orca" }),
      row("child", { space_id: "child", workspace_id: "child", space_kind: "orca" }),
    ])).toEqual({ preview: true, sessions: ["direct"], workspace_id: "work", kind: "orca" });
    expect(() => spaceClosePreviewRequest({ ...scope, workspace: { id: "work", kind: "herdr" } }, [
      row("direct"), row("same-id-different-engine", { space_kind: "orca" }),
    ])).toThrow("share this identity");
    expect(() => spaceClosePreviewRequest({ ...scope, workspace: { id: "work", kind: "herdr" } }, [
      row("direct"), row("different-workspace", { workspace_id: "nested" }),
    ])).toThrow("share this identity");
  });

  it("archives a logical group's own Agents without claiming any of its separate workspaces", () => {
    expect(spaceClosePreviewRequest(target, [row("one", { workspace_id: "one", space_kind: "paseo" }),
      row("two", { workspace_id: "two", space_kind: "paseo" }),
    ])).toEqual({ preview: true, sessions: ["one", "two"] });
  });

  it("fails closed for empty, oversized or ambiguous computer targets", () => {
    expect(() => spaceClosePreviewRequest(target, [])).toThrow("no sessions");
    expect(() => spaceClosePreviewRequest(target, Array.from({ length: 201 }, (_, i) => row(`id-${i}`)))).toThrow("200 sessions");
    const match = { id: target.machineId, online: true, manager: "remote" } as Machine;
    expect(groupCloseSpaceTarget([match], match.id, "work", "Project")?.manager).toBe("remote");
    expect(groupCloseSpaceTarget([match, match], match.id, "work", "Project")).toBeUndefined();
    expect(groupCloseSpaceTarget([{ ...match, online: false }], match.id, "work", "Project")).toBeUndefined();
  });

  it("paginates full computer rows before posting the preview", async () => {
    const page = { revision: "rev", remove: [], total: 2 };
    vi.mocked(api).mockReset()
      .mockResolvedValueOnce({ ...page, has_more: true, next_cursor: "next", sessions: [row("listed")] })
      .mockResolvedValueOnce({ ...page, has_more: false, sessions: [row("pinned", { space_id: "separate" })] })
      .mockResolvedValueOnce({ ready: true, agents: [] });
    const controller = new AbortController();
    await previewSpaceClose({ target, scope: spaceCloseScope() }, controller.signal);
    expect(api).toHaveBeenNthCalledWith(1, "/sessions?summary=0&limit=200&machine_id=computer", { signal: controller.signal });
    expect(api).toHaveBeenNthCalledWith(2, "/sessions?summary=0&limit=200&cursor=next&machine_id=computer", { signal: controller.signal });
    expect(api).toHaveBeenNthCalledWith(3, "/machines/computer/spaces/close", expect.objectContaining({
      method: "POST", json: { preview: true, sessions: ["listed", "pinned"], workspace_id: "work", kind: "herdr" },
    }));
  });
});

it("requires a full current device or hub credential", async () => {
  const tokens = [{ id: "web", role: "full" }, { id: "watch", role: "answer" }];
  const signal = new AbortController().signal;
  vi.mocked(api).mockReset().mockResolvedValueOnce({ tokens, current: "watch" })
    .mockResolvedValueOnce({ tokens, current: "web" }).mockResolvedValueOnce({ tokens, current: "" });
  await expect(hasFullDeviceAccess("assistant", signal)).resolves.toBe(false);
  await expect(hasFullDeviceAccess("assistant", signal)).resolves.toBe(true);
  await expect(hasFullDeviceAccess("assistant", signal)).resolves.toBe(true);
});

it("requires a fresh preview for the protocol's precise stale responses", () => {
  for (const [status, code] of [[409, "agent_busy"], [409, "space_changed"], [410, "preview_expired"]] as const) {
    expect(spaceCloseNeedsPreview(new ApiError(status, "", { code }))).toBe(true);
  }
  expect(spaceCloseNeedsPreview(new ApiError(409, "", { code: "other" }))).toBe(false);
  expect(spaceCloseNeedsPreview(new ApiError(410, "", { code: "undo_expired" }))).toBe(false);
});

it("treats a refused Agent or a workspace that was expected to close as a partial result", () => {
  const preview = { ready: true, agents: [], workspace: { action: "close" } };
  const result = { agents: [{ session_id: "agent", outcome: "closed" }], workspace: { action: "closed" } };
  expect(incompleteSpaceClose(result, preview)).toBe(false);
  expect(incompleteSpaceClose({ ...result, workspace: { action: "keep" } }, preview)).toBe(true);
  expect(incompleteSpaceClose({ ...result, agents: [{ session_id: "agent", outcome: "refused" }] }, preview)).toBe(true);
  expect(incompleteSpaceClose({ agents: result.agents }, { ...preview, workspace: { action: "keep" } })).toBe(false);
});

it("sends only the issued token for confirmation and for undo", async () => {
  vi.mocked(api).mockReset().mockResolvedValue({});
  await confirmSpaceClose(target, "preview-token");
  await undoSpaceClose(target, "undo-token");
  expect(api).toHaveBeenNthCalledWith(1, "/machines/computer/spaces/close", expect.objectContaining({
    method: "POST", json: { token: "preview-token" },
  }));
  expect(api).toHaveBeenNthCalledWith(2, "/machines/computer/spaces/close", expect.objectContaining({
    method: "POST", json: { undo_token: "undo-token" },
  }));
});

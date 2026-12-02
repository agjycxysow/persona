import { t } from "../i18n";
import { sessionHost } from "./agent-groups";
import { api, ApiError } from "./api";
import { spaceCloseScope, type SpaceCloseRequest, type SpaceCloseTarget } from "./close-space-request";
import { CompleteSessions } from "./complete-sessions";
import { defaultManager, MANAGER_HEADER } from "./manager-choice";
import type { Machine, Session } from "./types";

const MAX_AGENTS = 200; // The limit of the hub's Close Space route.
const terminalWorkspaces = new Set(["herdr", "herdr-core", "orca", "paseo"]);
export const isCloseSpaceWorkspace = (kind: string) => terminalWorkspaces.has(kind);
const hostOf = (row: Session) => row.space_kind || row.host || sessionHost(row);
const belongsTo = (row: Session, workspace: string) => row.workspace_id === workspace || row.space_id === workspace;

export function groupCloseSpaceTarget(machines: readonly Machine[], machineId: string, groupId: string, name: string): SpaceCloseTarget | undefined {
  const matches = machines.filter((machine) => machine.id === machineId);
  if (matches.length !== 1 || !matches[0].online || !groupId) return;
  return { machineId, manager: matches[0].manager || defaultManager(), groupId, name };
}

export interface SpaceCloseAgent {
  session_id: string;
  title?: string;
  outcome: string;
  reason?: string;
  archived?: boolean;
}
interface SpaceCloseWorkspace {
  action: string;
  dirty?: number;
  reason?: string;
}
export interface SpaceClosePreview {
  ready: boolean;
  token?: string;
  agents: SpaceCloseAgent[];
  workspace?: SpaceCloseWorkspace;
}
export interface SpaceCloseResult {
  agents: SpaceCloseAgent[];
  workspace?: SpaceCloseWorkspace;
  undo_token?: string;
  undo_expires_at?: string;
}
export interface SpaceCloseUndo {
  restored: string[];
  failed?: SpaceCloseAgent[];
}

type PreviewRequest = { preview: true; sessions: string[]; workspace_id?: string; kind?: string };

/** The group uses the hub's catalog key. Unfiltered inventory adds the Agents the group leaves out, including pins. */
export function spaceClosePreviewRequest(target: SpaceCloseTarget, all: readonly Session[]): PreviewRequest {
  const rows = all.filter((row) => row.machine_id === target.machineId && (row.manager || defaultManager()) === target.manager
    && !row.archived && !row.assistant && !row.deleted);
  const group = target.groupId ? rows.filter((row) => (row.space_id || row.workspace_id) === target.groupId) : [];
  let workspace = target.workspace;
  if (!workspace && target.groupId && group.length) {
    const id = target.groupId;
    const kinds = new Set(group.map(hostOf).filter(Boolean));
    const kind = [...kinds][0];
    // A runtime project may contain several distinct workspaces. Only a group naming one terminal workspace closes it.
    if (kinds.size === 1 && isCloseSpaceWorkspace(kind) && group.every((row) => row.workspace_id === id ||
      (!row.workspace_id && row.space_id === id && (!row.source_kind || kind === "orca")))) {
      workspace = { id, kind };
    }
  }

  const sessions = new Set(group.map((row) => row.session_id));
  if (workspace) {
    for (const row of rows) {
      if (!belongsTo(row, workspace.id)) continue;
      // A group adds only live Agents from outside the group. An exact workspace also archives its own offline rows.
      const differentWorkspace = row.workspace_id && row.workspace_id !== workspace.id;
      if (row.status === "offline" && (target.groupId || differentWorkspace)) continue;
      const host = hostOf(row);
      if (differentWorkspace || (host && host !== workspace.kind)) throw new Error(t("close-space.ambiguous"));
      sessions.add(row.session_id);
    }
  }
  if (!sessions.size) throw new Error(t("close-space.empty"));
  if (sessions.size > MAX_AGENTS) throw new Error(t("close-space.limit_reached", { limit: MAX_AGENTS }));
  return { preview: true, sessions: [...sessions], ...(workspace && { workspace_id: workspace.id, kind: workspace.kind }) };
}

function post<T>(target: SpaceCloseTarget, json: PreviewRequest | { token: string } | { undo_token: string }, signal?: AbortSignal): Promise<T> {
  return api(`/machines/${encodeURIComponent(target.machineId)}/spaces/close`, {
    method: "POST", json, signal, headers: { [MANAGER_HEADER]: target.manager },
  });
}

export async function previewSpaceClose({ target, scope }: SpaceCloseRequest, signal: AbortSignal) {
  if (scope !== spaceCloseScope()) throw new DOMException("Aborted", "AbortError");
  const { sessions } = await new CompleteSessions(target.machineId).read(signal);
  signal.throwIfAborted();
  if (scope !== spaceCloseScope()) throw new DOMException("Aborted", "AbortError");
  return post<SpaceClosePreview>(target, spaceClosePreviewRequest(target, sessions), signal);
}

export const confirmSpaceClose = (target: SpaceCloseTarget, token: string) => post<SpaceCloseResult>(target, { token });
export const undoSpaceClose = (target: SpaceCloseTarget, token: string) => post<SpaceCloseUndo>(target, { undo_token: token });

export function spaceCloseNeedsPreview(error: unknown): boolean {
  return error instanceof ApiError && ((error.status === 409 && ["agent_busy", "space_changed"].includes(error.code ?? ""))
    || (error.status === 410 && error.code === "preview_expired"));
}

export function spaceCloseActionError(error: unknown): string | undefined {
  if (!(error instanceof ApiError)) return undefined;
  if (error.status === 403) return t("close-space.forbidden");
  if (spaceCloseNeedsPreview(error)) return error.message || t("close-space.preview_again");
  if (error.status === 404 || error.status === 501) return t("close-space.unavailable");
  return undefined;
}

export function incompleteSpaceClose(result: SpaceCloseResult, preview: SpaceClosePreview): boolean {
  return result.agents.some(({ outcome }) => !["closed", "not_running", "gone"].includes(outcome))
    || preview.workspace?.action === "close" && result.workspace?.action !== "closed";
}

/**
 * Pure domain types, parsers, and wording helpers for Close Space preview + token confirm + undo (`#19229`),
 * aligned with `apple/Persona/Views/Chats/CloseSpace.swift` (`POST /api/v1/machines/{mid}/spaces/close`).
 */

export interface SpaceCloseAgent {
  readonly sessionId: string;
  readonly title: string;
  readonly outcome: string; // 'close' | 'archive' | 'gone' | 'blocked' | 'closed' | 'not_running' | ...
  readonly archived: boolean;
  readonly reason: string;
  readonly detail: string;
}

export interface SpaceCloseWorkspace {
  readonly workspaceId: string;
  readonly kind: string;
  readonly action: string; // 'close' | 'keep' | 'closed'
  readonly worktree: boolean;
  readonly branch: string;
  readonly dirty: number;
  readonly reason: string;
  readonly detail: string;
}

export interface SpaceClosePreview {
  readonly ready: boolean;
  readonly token: string;
  readonly agents: SpaceCloseAgent[];
  readonly workspace: SpaceCloseWorkspace | null;
}

export interface SpaceCloseDone {
  readonly agents: SpaceCloseAgent[];
  readonly workspace: SpaceCloseWorkspace | null;
  readonly undoToken: string;
}

export interface SpaceCloseUndone {
  readonly restored: string[];
  readonly failed: SpaceCloseAgent[];
}

export interface CloseSpaceTarget {
  readonly group: string;
  readonly manager: string;
  readonly machineId: string;
  readonly name: string;
  readonly sessions: string[];
  readonly workspaceId: string;
  readonly kind: string;
}

function asObj(raw: Object | null | undefined): Record<string, Object> | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  return raw as Record<string, Object>;
}

function asStr(v: Object | undefined, fallback: string = ''): string {
  return typeof v === 'string' ? v : fallback;
}

function asInt(v: Object | undefined, fallback: number = 0): number {
  return typeof v === 'number' && Number.isFinite(v) ? Math.trunc(v) : fallback;
}

function asBool(v: Object | undefined, fallback: boolean = false): boolean {
  return typeof v === 'boolean' ? v : fallback;
}

export function parseSpaceCloseAgent(raw: Object | null | undefined): SpaceCloseAgent | null {
  const obj = asObj(raw);
  if (!obj) return null;
  const sessionId = asStr(obj['session_id']).trim();
  if (!sessionId) return null;
  return {
    sessionId,
    title: asStr(obj['title']),
    outcome: asStr(obj['outcome']),
    archived: asBool(obj['archived'], false),
    reason: asStr(obj['reason']),
    detail: asStr(obj['detail'])
  };
}

export function parseSpaceCloseWorkspace(raw: Object | null | undefined): SpaceCloseWorkspace | null {
  const obj = asObj(raw);
  if (!obj) return null;
  return {
    workspaceId: asStr(obj['workspace_id']),
    kind: asStr(obj['kind']),
    action: asStr(obj['action']),
    worktree: asBool(obj['worktree'], false),
    branch: asStr(obj['branch']),
    dirty: Math.max(0, asInt(obj['dirty'], 0)),
    reason: asStr(obj['reason']),
    detail: asStr(obj['detail'])
  };
}

export function parseSpaceClosePreview(raw: Object | null | undefined): SpaceClosePreview {
  const obj = asObj(raw) ?? {};
  const rawAgents = Array.isArray(obj['agents']) ? (obj['agents'] as Object[]) : [];
  const agents: SpaceCloseAgent[] = [];
  for (const entry of rawAgents) {
    const parsed = parseSpaceCloseAgent(entry);
    if (parsed) agents.push(parsed);
  }
  return {
    ready: asBool(obj['ready'], false),
    token: asStr(obj['token']),
    agents,
    workspace: parseSpaceCloseWorkspace(obj['workspace'])
  };
}

export function parseSpaceCloseDone(raw: Object | null | undefined): SpaceCloseDone {
  const obj = asObj(raw) ?? {};
  const rawAgents = Array.isArray(obj['agents']) ? (obj['agents'] as Object[]) : [];
  const agents: SpaceCloseAgent[] = [];
  for (const entry of rawAgents) {
    const parsed = parseSpaceCloseAgent(entry);
    if (parsed) agents.push(parsed);
  }
  return {
    agents,
    workspace: parseSpaceCloseWorkspace(obj['workspace']),
    undoToken: asStr(obj['undo_token'])
  };
}

export function parseSpaceCloseUndone(raw: Object | null | undefined): SpaceCloseUndone {
  const obj = asObj(raw) ?? {};
  const rawRestored = Array.isArray(obj['restored']) ? (obj['restored'] as Object[]) : [];
  const restored: string[] = rawRestored.filter((v): v is string => typeof v === 'string');
  const rawFailed = Array.isArray(obj['failed']) ? (obj['failed'] as Object[]) : [];
  const failed: SpaceCloseAgent[] = [];
  for (const entry of rawFailed) {
    const parsed = parseSpaceCloseAgent(entry);
    if (parsed) failed.push(parsed);
  }
  return { restored, failed };
}

export function buildCloseSpacePreviewRequest(target: CloseSpaceTarget): Record<string, Object> {
  const out: Record<string, Object> = {
    preview: true,
    sessions: target.sessions.slice() as Object
  };
  if (target.workspaceId) out['workspace_id'] = target.workspaceId;
  if (target.kind) out['kind'] = target.kind;
  return out;
}

export function buildCloseSpaceConfirmRequest(token: string): Record<string, Object> {
  return { token };
}

export function buildCloseSpaceUndoRequest(undoToken: string): Record<string, Object> {
  return { undo_token: undoToken };
}

export function describeCloseSpaceError(status: number, code: string, message: string): string {
  if ([404, 405, 501].includes(status) && code !== 'space_changed') {
    return 'close_space_too_old';
  }
  return code || message || 'failed';
}

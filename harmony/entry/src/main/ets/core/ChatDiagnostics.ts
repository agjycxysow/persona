/**
 * Pure diagnostics and navigation helpers for Chat Power-Reading (`#19529` / Wave 16):
 * - Session context usage & prompt cache hit-rate / expiry chip
 * - Per-reply token usage chip
 * - Unread message separator index
 * - Previous / Next user turn jump index
 */

import { TokenFormat } from './TokenFormat.ts';

export type ContextDiagnosticTier = 'ok' | 'warn' | 'danger';

export interface SessionContextDiagnostic {
  readonly contextTokens: number;
  readonly contextWindow: number;
  readonly usedPercent: number | null;
  readonly tier: ContextDiagnosticTier;
  readonly cacheHitPercent: number | null;
  readonly cacheExpired: boolean;
  readonly compactLabel: string;
}

export interface ReplyTokenUsage {
  readonly input: number;
  readonly output: number;
  readonly cacheRead: number;
  readonly cacheWrite: number;
  readonly total: number;
  readonly hitRatePercent: number | null;
  readonly compactLabel: string;
}

export interface DiagnosticLineLike {
  readonly id: string;
  readonly role: string;
  readonly at: number;
  readonly seenAt?: number;
  readonly unread?: boolean;
}

function asObj(raw: Object | null | undefined): Record<string, Object> | null {
  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  return raw as Record<string, Object>;
}

function asNonNegInt(raw: Object | undefined): number {
  return typeof raw === 'number' && Number.isFinite(raw) && raw > 0 ? Math.trunc(raw) : 0;
}

export function extractSessionContextDiagnostic(
  sessionData: Object | null | undefined,
  nowMs: number = Date.now()
): SessionContextDiagnostic | null {
  const s = asObj(sessionData);
  if (!s) return null;
  const contextTokens = asNonNegInt(s['context_tokens']);
  const contextWindow = asNonNegInt(s['context_window']);
  const promptCache = asObj(s['prompt_cache']);
  const usageObj = asObj(s['usage']);

  let cacheRead = asNonNegInt(usageObj?.['cache_read']);
  let cacheWrite = asNonNegInt(usageObj?.['cache_write']);
  let inputTokens = asNonNegInt(usageObj?.['in']);
  if (promptCache) {
    if (!cacheRead) cacheRead = asNonNegInt(promptCache['cache_read']);
    if (!cacheWrite) cacheWrite = asNonNegInt(promptCache['cache_write'] ?? promptCache['tokens']);
    if (!inputTokens) inputTokens = asNonNegInt(promptCache['in']);
  }

  let cacheHitPercent: number | null = null;
  if (typeof promptCache?.['hit_rate'] === 'number' && Number.isFinite(promptCache['hit_rate'] as number)) {
    const rawRate = promptCache['hit_rate'] as number;
    cacheHitPercent = Math.round((rawRate <= 1 ? rawRate * 100 : rawRate));
  } else {
    const promptDenom = inputTokens + cacheWrite + cacheRead;
    if (promptDenom > 0 && cacheRead > 0) {
      cacheHitPercent = Math.round((cacheRead / promptDenom) * 100);
    }
  }

  let cacheExpired = false;
  if (typeof promptCache?.['expires_at'] === 'string') {
    const exp = Date.parse(promptCache['expires_at'] as string);
    if (Number.isFinite(exp) && nowMs >= exp) {
      cacheExpired = true;
    }
  }

  if (contextTokens <= 0 && cacheHitPercent === null && !cacheExpired) {
    return null;
  }

  let usedPercent: number | null = null;
  let tier: ContextDiagnosticTier = 'ok';
  if (contextTokens > 0 && contextWindow > 0) {
    usedPercent = Math.min(100, Math.max(0, Math.round((contextTokens / contextWindow) * 100)));
    if (usedPercent >= 90) tier = 'danger';
    else if (usedPercent >= 80) tier = 'warn';
  }

  const parts: string[] = [];
  if (contextTokens > 0 && usedPercent !== null) {
    parts.push(`${TokenFormat.count(contextTokens)} / ${TokenFormat.count(contextWindow)} (${usedPercent}%)`);
  } else if (contextTokens > 0) {
    parts.push(`${TokenFormat.count(contextTokens)} ctx`);
  }
  if (cacheHitPercent !== null) {
    parts.push(`${cacheHitPercent}% cache`);
  } else if (cacheExpired) {
    parts.push('cache expired');
  }

  return {
    contextTokens,
    contextWindow,
    usedPercent,
    tier,
    cacheHitPercent,
    cacheExpired,
    compactLabel: parts.join(' · ')
  };
}

export function parseReplyTokenUsage(rawUsage: Object | null | undefined): ReplyTokenUsage | null {
  if (!rawUsage) return null;
  const list: Record<string, Object>[] = [];
  if (Array.isArray(rawUsage)) {
    for (const entry of rawUsage as Object[]) {
      const obj = asObj(entry);
      if (obj) list.push(obj);
    }
  } else {
    const obj = asObj(rawUsage);
    if (obj) list.push(obj);
  }
  if (list.length === 0) return null;

  let input = 0;
  let output = 0;
  let cacheRead = 0;
  let cacheWrite = 0;
  for (const u of list) {
    input += asNonNegInt(u['in'] ?? u['input']);
    output += asNonNegInt(u['out'] ?? u['output']);
    cacheRead += asNonNegInt(u['cache_read'] ?? u['cacheRead']);
    cacheWrite += asNonNegInt(u['cache_write'] ?? u['cacheWrite']);
  }
  const total = input + output + cacheRead + cacheWrite;
  if (total <= 0) return null;

  const prompt = input + cacheRead + cacheWrite;
  const hitRatePercent = prompt > 0 && cacheRead > 0 ? Math.round((cacheRead / prompt) * 100) : null;
  const parts: string[] = [`${TokenFormat.count(total)} tok`];
  if (output > 0) parts.push(`${TokenFormat.count(output)} out`);
  if (hitRatePercent !== null) parts.push(`${hitRatePercent}% cache`);

  return {
    input,
    output,
    cacheRead,
    cacheWrite,
    total,
    hitRatePercent,
    compactLabel: parts.join(' · ')
  };
}

export function findFirstUnreadLineIndex(
  lines: readonly DiagnosticLineLike[],
  seenAtMs: number
): number {
  let explicitIdx = -1;
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].unread === true) {
      explicitIdx = i;
      break;
    }
  }
  if (explicitIdx > 0) return explicitIdx;
  if (!Number.isFinite(seenAtMs) || seenAtMs <= 0) return -1;
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (line.role !== 'user' && line.at > seenAtMs) {
      // Only show separator when there is at least one earlier message before it
      return i > 0 ? i : -1;
    }
  }
  return -1;
}

export function findAdjacentUserTurnIndex(
  lines: readonly DiagnosticLineLike[],
  currentFirstVisible: number,
  direction: -1 | 1
): number {
  const userIndices: number[] = [];
  for (let i = 0; i < lines.length; i++) {
    if (lines[i].role === 'user') userIndices.push(i);
  }
  if (userIndices.length === 0) return -1;
  if (direction < 0) {
    for (let i = userIndices.length - 1; i >= 0; i--) {
      if (userIndices[i] < currentFirstVisible) return userIndices[i];
    }
    return userIndices[0];
  }
  for (let i = 0; i < userIndices.length; i++) {
    if (userIndices[i] > currentFirstVisible) return userIndices[i];
  }
  return userIndices[userIndices.length - 1];
}

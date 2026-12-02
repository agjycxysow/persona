/**
 * Pure-TS sanitizer & draft merge helpers for SuperHub drag-and-drop (`@kit.ArkData` `unifiedDataChannel`).
 */

export const MAX_DROP_TEXT_CHARS: number = 16000;
export const MAX_DROP_URIS: number = 8;
export const MAX_DROP_URI_CHARS: number = 2048;

export interface RawDropRecord {
  kind: string;
  text?: string;
  uri?: string;
}

export interface SanitizedDropPayload {
  texts: string[];
  uris: string[];
  rejectedCount: number;
}

const ALLOWED_URI_SCHEMES: readonly string[] = ['file://', 'datashare://', 'dataability://'];

export function sanitizeDropText(raw: string | undefined | null, limit: number = MAX_DROP_TEXT_CHARS): string {
  if (typeof raw !== 'string' || !raw) return '';
  const cap = Math.max(0, Math.floor(limit));
  let out = '';
  for (let i = 0; i < raw.length && out.length < cap; i++) {
    const ch = raw.charAt(i);
    const code = raw.charCodeAt(i);
    if (ch === '\r') {
      if (i + 1 < raw.length && raw.charAt(i + 1) === '\n') continue;
      out += '\n';
      continue;
    }
    if (ch === '\n' || ch === '\t' || (code >= 0x20 && code !== 0x7f)) {
      out += ch;
    }
  }
  return out;
}

function hasTraversalSegment(candidate: string): boolean {
  if (/%2e%2e/i.test(candidate)) return true;
  const check = (value: string): boolean => {
    const normalized = value.replace(/\\/g, '/');
    const parts = normalized.split('/');
    for (const part of parts) {
      if (part === '..') return true;
    }
    return false;
  };
  if (check(candidate)) return true;
  try {
    const decoded = decodeURIComponent(candidate);
    if (check(decoded)) return true;
  } catch (_) {
    return true;
  }
  return false;
}

export function isSafeDropUri(rawUri: string | undefined | null): boolean {
  if (typeof rawUri !== 'string') return false;
  const trimmed = rawUri.trim();
  if (!trimmed || trimmed.length > MAX_DROP_URI_CHARS) return false;
  for (let i = 0; i < trimmed.length; i++) {
    const code = trimmed.charCodeAt(i);
    if (code <= 0x1f || code === 0x7f || code === 0x20) return false;
  }
  const lower = trimmed.toLowerCase();
  let schemeMatched = false;
  let schemeLen = 0;
  for (const scheme of ALLOWED_URI_SCHEMES) {
    if (lower.startsWith(scheme)) {
      schemeMatched = true;
      schemeLen = scheme.length;
      break;
    }
  }
  if (!schemeMatched) return false;
  const remainder = trimmed.slice(schemeLen);
  if (!remainder) return false;
  if (hasTraversalSegment(remainder)) return false;
  return true;
}

export function sanitizeDropRecords(records: readonly RawDropRecord[]): SanitizedDropPayload {
  const texts: string[] = [];
  const uris: string[] = [];
  const seenUris: Set<string> = new Set();
  let totalTextLen = 0;
  let rejectedCount = 0;

  for (const record of records) {
    if (!record || typeof record !== 'object') {
      rejectedCount++;
      continue;
    }
    const kind = (record.kind || '').trim().toLowerCase();
    if (record.uri !== undefined || kind === 'uri' || kind === 'image' || kind === 'file') {
      const candidate = (record.uri || '').trim();
      if (!isSafeDropUri(candidate)) {
        rejectedCount++;
        continue;
      }
      if (!seenUris.has(candidate)) {
        if (uris.length < MAX_DROP_URIS) {
          seenUris.add(candidate);
          uris.push(candidate);
        } else {
          rejectedCount++;
        }
      }
      continue;
    }
    if (record.text !== undefined || kind === 'text' || kind === 'plain_text') {
      const remaining = MAX_DROP_TEXT_CHARS - totalTextLen - (texts.length > 0 ? 1 : 0);
      if (remaining <= 0) {
        rejectedCount++;
        continue;
      }
      const cleaned = sanitizeDropText(record.text, remaining);
      if (cleaned.trim().length > 0) {
        texts.push(cleaned);
        totalTextLen += cleaned.length + (texts.length > 1 ? 1 : 0);
      } else {
        rejectedCount++;
      }
      continue;
    }
    rejectedCount++;
  }

  return {
    texts: texts,
    uris: uris,
    rejectedCount: rejectedCount
  };
}

export function mergeDroppedTextIntoDraft(
  currentDraft: string,
  droppedText: string,
  maxLength: number = 100000
): string {
  const cleanDrop = sanitizeDropText(droppedText, MAX_DROP_TEXT_CHARS).trim();
  if (!cleanDrop) return currentDraft;
  if (!currentDraft) {
    return cleanDrop.slice(0, maxLength);
  }
  const needsGap = !/\s$/.test(currentDraft);
  const separator = needsGap ? '\n' : '';
  const combined = currentDraft + separator + cleanDrop;
  return combined.length <= maxLength ? combined : combined.slice(0, maxLength);
}

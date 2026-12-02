/**
 * Pure-TS privacy-safe payload sanitizer for Harmony Share (`knockShare` / `gesturesShare`).
 * Never leaks tokens, passwords, private keys, credentialed URLs, or demo-only conversations.
 */

export interface ShareTextPayload {
  title: string;
  text: string;
  url: string;
}

export interface ShareMessageLike {
  role: string;
  text: string;
}

const SENSITIVE_PATTERNS: readonly RegExp[] = [
  /\bBearer\s+[A-Za-z0-9._\-]{8,}/i,
  /\bsk-[A-Za-z0-9_\-]{8,}/i,
  /\b(?:token|password|secret|apikey|api_key|cookie)\s*[:=]\s*\S+/i,
  /https?:\/\/[^/\s:@]+:[^/\s@]+@/i,
  /-----BEGIN [A-Z ]*PRIVATE KEY-----/i
];

const MAX_SHARE_TITLE: number = 120;
const MAX_SHARE_TEXT: number = 4000;

export function containsSensitiveShareData(raw: string): boolean {
  if (!raw) return false;
  for (let i = 0; i < SENSITIVE_PATTERNS.length; i++) {
    if (SENSITIVE_PATTERNS[i].test(raw)) return true;
  }
  return false;
}

export function sanitizeShareTitle(raw: string, fallback: string = 'Persona'): string {
  const cleaned = (raw || '').replace(/[\u0000-\u001f\u007f]/g, ' ').replace(/\s+/g, ' ').trim();
  if (!cleaned || containsSensitiveShareData(cleaned)) return fallback;
  return cleaned.length > MAX_SHARE_TITLE ? cleaned.slice(0, MAX_SHARE_TITLE - 1).trimEnd() + '…' : cleaned;
}

export function sanitizeShareText(raw: string): string {
  const cleaned = (raw || '').replace(/[\u0000-\u0008\u000b\u000c\u000e-\u001f\u007f]/g, '').trim();
  if (!cleaned || containsSensitiveShareData(cleaned)) return '';
  return cleaned.length > MAX_SHARE_TEXT ? cleaned.slice(0, MAX_SHARE_TEXT - 1).trimEnd() + '…' : cleaned;
}

export function sanitizeShareUrl(raw: string): string {
  const trimmed = (raw || '').trim();
  if (!trimmed || trimmed.length > 1024 || /[\u0000-\u001f\u007f]/.test(trimmed)) return '';
  if (containsSensitiveShareData(trimmed)) return '';
  if (!/^(https?|persona):\/\/[^\s]+$/i.test(trimmed)) return '';
  return trimmed;
}

export function buildShareTextPayload(
  title: string,
  text: string,
  url: string = ''
): ShareTextPayload | undefined {
  const safeText = sanitizeShareText(text);
  const safeUrl = sanitizeShareUrl(url);
  if (!safeText && !safeUrl) return undefined;
  return {
    title: sanitizeShareTitle(title),
    text: safeText,
    url: safeUrl
  };
}

export function buildConversationSharePayload(
  demo: boolean,
  title: string,
  messages: readonly ShareMessageLike[]
): ShareTextPayload | undefined {
  if (demo) return undefined;
  for (let i = messages.length - 1; i >= 0; i--) {
    const msg = messages[i];
    if (!msg || (msg.role !== 'assistant' && msg.role !== 'user')) continue;
    const candidate = sanitizeShareText(msg.text);
    if (candidate) {
      return {
        title: sanitizeShareTitle(title),
        text: candidate,
        url: ''
      };
    }
  }
  return undefined;
}

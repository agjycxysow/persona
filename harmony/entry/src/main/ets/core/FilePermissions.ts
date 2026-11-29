/**
 * Pure TypeScript File Info & POSIX Permissions helpers aligned with
 * `apple/Persona/Views/Session/FileInfoSheet.swift`, `FilePermissionsSheet.swift`,
 * and `apple/PersonaTests/FilesNavigationTests.swift`.
 * Zero ArkUI dependencies so host Node test suites can import directly.
 */

export interface PermissionSummaryLabels {
  readonly owner: string;
  readonly group: string;
  readonly others: string;
  readonly access: (bits: number) => string;
}

export interface PermissionClassRow {
  readonly id: 'owner' | 'group' | 'others';
  readonly labelKey: string;
  readonly shift: number;
  readonly bits: number;
  readonly read: boolean;
  readonly write: boolean;
  readonly run: boolean;
  readonly accessKey: string;
}

export interface FileInfoData {
  readonly path: string;
  readonly kind: string;
  readonly size: number;
  readonly hasSize: boolean;
  readonly mode?: number;
  readonly owner: string;
  readonly group: string;
  readonly mtime: string;
  readonly ctime: string;
  readonly birthtime: string;
  readonly items?: number;
  readonly itemsMore: boolean;
  readonly symlink: boolean;
  readonly linkTarget: string;
  readonly linkReal: string;
  readonly linkBroken: boolean;
  readonly mime: string;
  readonly detailed: boolean;
}

const SPECIAL_BITS: readonly number[] = [0o4000, 0o2000, 0o1000];
const SHIFTS: readonly number[] = [6, 3, 0];

function asRecord(value: Object | undefined | null): Record<string, Object> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return {};
  return value as Record<string, Object>;
}

function str(rec: Record<string, Object>, key: string): string {
  const value = rec[key];
  return typeof value === 'string' ? value : '';
}

function bool(rec: Record<string, Object>, key: string, fallback: boolean = false): boolean {
  const value = rec[key];
  return typeof value === 'boolean' ? value : fallback;
}

function numOrUndefined(rec: Record<string, Object>, key: string): number | undefined {
  const value = rec[key];
  return typeof value === 'number' && Number.isFinite(value) ? Math.floor(value) : undefined;
}

/**
 * Formats POSIX mode bits as `rw-r--r--` (including `s`/`S`/`t`/`T` for setuid/setgid/sticky).
 */
export function symbolicPermissions(mode: number): string {
  let out = '';
  for (let i = 0; i < 3; i++) {
    const shift = SHIFTS[i];
    const bits = (mode >> shift) & 7;
    out += (bits & 4) !== 0 ? 'r' : '-';
    out += (bits & 2) !== 0 ? 'w' : '-';
    const special = (mode & SPECIAL_BITS[i]) !== 0;
    const x = (bits & 1) !== 0;
    if (special) {
      out += i === 2 ? (x ? 't' : 'T') : (x ? 's' : 'S');
    } else {
      out += x ? 'x' : '-';
    }
  }
  return out;
}

/**
 * Formats POSIX mode bits as octal string (`644`, `755`, `4755`, `000`).
 */
export function octalPermissions(mode: number): string {
  const raw = (mode & 0o7777).toString(8);
  return raw.length >= 3 ? raw : raw.padStart(3, '0');
}

/**
 * Maps a 3-bit rwx value (0..7) to its localization key.
 */
export function permissionAccessKey(bits: number): string {
  switch (bits & 7) {
    case 7: return 'file_perm_access_7';
    case 6: return 'file_perm_access_6';
    case 5: return 'file_perm_access_5';
    case 4: return 'file_perm_access_4';
    case 3: return 'file_perm_access_3';
    case 2: return 'file_perm_access_2';
    case 1: return 'file_perm_access_1';
    default: return 'file_perm_access_0';
  }
}

export function permissionMatrix(mode: number): PermissionClassRow[] {
  const defs: Array<{ id: 'owner' | 'group' | 'others'; labelKey: string; shift: number }> = [
    { id: 'owner', labelKey: 'file_perm_owner', shift: 6 },
    { id: 'group', labelKey: 'file_perm_group', shift: 3 },
    { id: 'others', labelKey: 'file_perm_others', shift: 0 }
  ];
  return defs.map((def): PermissionClassRow => {
    const bits = (mode >> def.shift) & 7;
    return {
      id: def.id,
      labelKey: def.labelKey,
      shift: def.shift,
      bits: bits,
      read: (bits & 4) !== 0,
      write: (bits & 2) !== 0,
      run: (bits & 1) !== 0,
      accessKey: permissionAccessKey(bits)
    };
  });
}

export function togglePermissionMatrixBit(mode: number, row: number, col: number, enabled: boolean): number {
  const safeMode = mode & 0o777;
  if (row < 0 || row > 2 || col < 0 || col > 2) return safeMode;
  const bit = 1 << ((2 - row) * 3 + (2 - col));
  return enabled ? (safeMode | bit) : (safeMode & ~bit);
}

export function permissionSummaryWords(
  mode: number,
  labels: PermissionSummaryLabels
): string {
  const owner = (mode >> 6) & 7;
  const group = (mode >> 3) & 7;
  const others = mode & 7;
  if (group === others) {
    return `${labels.owner}: ${labels.access(owner)} · ${labels.others}: ${labels.access(others)}`;
  }
  return `${labels.owner}: ${labels.access(owner)} · ${labels.group}: ${labels.access(group)} · ${labels.others}: ${labels.access(others)}`;
}

export function modeChangeSummaryWords(
  oldMode: number,
  newMode: number,
  labels: PermissionSummaryLabels
): string {
  const names = [labels.owner, labels.group, labels.others];
  const parts: string[] = [];
  for (let i = 0; i < 3; i++) {
    const shift = SHIFTS[i];
    const a = (oldMode >> shift) & 7;
    const b = (newMode >> shift) & 7;
    if (a !== b) {
      parts.push(`${names[i]}: ${labels.access(a)} → ${labels.access(b)}`);
    }
  }
  return parts.join(' · ');
}

export function formatStorageBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
  if (bytes < 1024) return `${Math.floor(bytes)} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  if (bytes < 1024 * 1024 * 1024) return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
  return `${(bytes / (1024 * 1024 * 1024)).toFixed(1)} GB`;
}

export function formatDetailedFileSize(bytes: number): string {
  const clean = Math.max(0, Math.floor(bytes));
  if (clean < 1024) return `${clean} bytes`;
  return `${formatStorageBytes(clean)} (${clean.toLocaleString('en-US')} bytes)`;
}

export function tildeFilePath(path: string, home: string = ''): string {
  const cleanHome = home.replace(/\/+$/, '');
  if (!cleanHome || cleanHome === '/') return path;
  if (path === cleanHome) return '~';
  if (path.startsWith(cleanHome + '/')) return '~/' + path.slice(cleanHome.length + 1);
  return path;
}

export function parentFilePath(path: string): string {
  const clean = path.replace(/\/+$/, '');
  const idx = clean.lastIndexOf('/');
  if (idx < 0) return '';
  if (idx === 0) return '/';
  return clean.slice(0, idx);
}

export function isWritableFileFolder(folderPath: string, home: string = ''): boolean {
  const cleanHome = home.replace(/\/+$/, '');
  if (!cleanHome) return true;
  if (folderPath !== cleanHome && !folderPath.startsWith(cleanHome + '/')) return false;
  const rel = folderPath.slice(cleanHome.length).replace(/^\/+/, '');
  if (!rel) return true;
  const first = rel.split('/')[0];
  return first !== '.persona' && first !== 'Library';
}

export function parseFileInfoResponse(raw: Object | undefined | null): FileInfoData | undefined {
  const top = asRecord(raw);
  const stats = Array.isArray(top['stats']) ? top['stats'] as Object[] : [];
  const item = stats.length > 0 ? asRecord(stats[0]) : top;
  const path = str(item, 'path');
  const kind = str(item, 'kind');
  if (!path && !kind) return undefined;
  const sizeVal = numOrUndefined(item, 'size');
  const modeVal = numOrUndefined(item, 'mode');
  const itemsVal = numOrUndefined(item, 'items');
  const mtime = str(item, 'mtime');
  return {
    path: path,
    kind: kind || 'file',
    size: sizeVal ?? 0,
    hasSize: sizeVal !== undefined,
    mode: modeVal,
    owner: str(item, 'owner'),
    group: str(item, 'group'),
    mtime: mtime,
    ctime: str(item, 'ctime'),
    birthtime: str(item, 'birthtime'),
    items: itemsVal,
    itemsMore: bool(item, 'items_more'),
    symlink: bool(item, 'symlink'),
    linkTarget: str(item, 'link_target'),
    linkReal: str(item, 'link_real'),
    linkBroken: bool(item, 'link_broken'),
    mime: str(item, 'mime'),
    detailed: modeVal !== undefined || !!mtime
  };
}

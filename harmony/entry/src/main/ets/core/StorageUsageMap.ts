/**
 * Pure TypeScript Machine Disk Storage Usage Map helpers aligned with
 * `apple/Packages/PersonaWire/Sources/PersonaWire/MachineUsageMap.swift`,
 * `apple/Shared/APIClient.swift` (`storageUsage`),
 * `apple/Persona/Views/Machines/UsageMapModel.swift`, and
 * `server/internal/devices/usagemap.go`.
 * Zero ArkUI dependencies so host `node --test` suites can import directly.
 */

export type StorageUsageKind = 'root' | 'group' | 'dir' | 'file' | 'app' | 'mount' | 'other' | 'free' | 'unmeasured';
export type StorageUsageCategory = 'apps' | 'personal' | 'appdata' | 'cache' | 'system' | 'free' | 'other';
export type StorageUsageState = 'scanning' | 'ready';
export type StorageUsageErrorKind =
  | 'node_outdated'
  | 'machine_offline'
  | 'read_only'
  | 'unsupported'
  | 'deadline'
  | 'failed';

export interface StorageUsageVolume {
  readonly mount: string;
  readonly total_bytes: number;
  readonly used_bytes: number;
  readonly free_bytes: number;
}

export interface StorageUsageNode {
  readonly id: string;
  readonly name: string;
  readonly path: string;
  readonly display: string;
  readonly kind: StorageUsageKind;
  readonly key: string;
  readonly category: StorageUsageCategory;
  readonly bytes: number;
  readonly items: number;
  readonly used_at: number;
  readonly has_children: boolean;
  readonly partial: boolean;
  readonly children: StorageUsageNode[];
  readonly can_trash: boolean;
  readonly can_offload: boolean;
  readonly refusal: string;
}

export interface StorageUsageReport {
  readonly machine_id: string;
  readonly at: number;
  readonly os: string;
  readonly path: string;
  readonly state: StorageUsageState;
  readonly partial: boolean;
  readonly cached: boolean;
  readonly scanned_at: number;
  readonly duration_ms: number;
  readonly home: string;
  readonly volume: StorageUsageVolume | null;
  readonly node: StorageUsageNode;
}

export interface StorageUsageChildBar {
  readonly node: StorageUsageNode;
  readonly displayName: string;
  readonly fraction: number;
  readonly percentText: string;
  readonly sizeText: string;
  readonly zoomable: boolean;
}

export interface StorageBreadcrumb {
  readonly label: string;
  readonly path: string;
}

export interface StorageMachineRef {
  readonly id: string;
  readonly group: string;
  readonly manager: string;
  readonly title: string;
}

export interface StorageUsageErrorInfo {
  readonly kind: StorageUsageErrorKind;
  readonly retryable: boolean;
  readonly messageKey: string;
  readonly rawMessage: string;
}

const KNOWN_KINDS: readonly string[] = ['root', 'group', 'dir', 'file', 'app', 'mount', 'other', 'free', 'unmeasured'];
const KNOWN_CATEGORIES: readonly string[] = ['apps', 'personal', 'appdata', 'cache', 'system', 'free', 'other'];

function asRecord(value: Object | undefined | null): Record<string, Object> {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return {};
  return value as Record<string, Object>;
}

function str(rec: Record<string, Object>, key: string, fallback: string = ''): string {
  const v = rec[key];
  return typeof v === 'string' ? v : fallback;
}

function num(rec: Record<string, Object>, key: string, fallback: number = 0): number {
  const v = rec[key];
  return typeof v === 'number' && Number.isFinite(v) ? v : fallback;
}

function bool(rec: Record<string, Object>, key: string, fallback: boolean = false): boolean {
  const v = rec[key];
  return typeof v === 'boolean' ? v : fallback;
}

export function storageUsagePath(
  machineId: string,
  path: string = '',
  rescan: boolean = false,
  waitMs: number = 1500
): string {
  const cleanMachine = encodeURIComponent((machineId || '').trim());
  const params: string[] = [
    'path=' + encodeURIComponent(path || ''),
    'wait_ms=' + String(Math.max(0, Math.floor(waitMs)))
  ];
  if (rescan) params.push('rescan=1');
  return '/api/v1/machines/' + cleanMachine + '/storage/usage?' + params.join('&');
}

function parseNode(raw: Object | undefined): StorageUsageNode {
  const rec = asRecord(raw);
  const rawKind = str(rec, 'kind', 'other');
  const kind = (KNOWN_KINDS.includes(rawKind) ? rawKind : 'other') as StorageUsageKind;
  const rawCategory = str(rec, 'category', 'other');
  const category = (KNOWN_CATEGORIES.includes(rawCategory) ? rawCategory : 'other') as StorageUsageCategory;
  const rawChildren = Array.isArray(rec['children']) ? (rec['children'] as Object[]) : [];
  const children: StorageUsageNode[] = [];
  for (const child of rawChildren) {
    children.push(parseNode(child));
  }
  const bytes = Math.max(0, num(rec, 'bytes', 0));
  const hasChildren = rec['has_children'] !== undefined
    ? bool(rec, 'has_children', false)
    : children.length > 0;
  return {
    id: str(rec, 'id'),
    name: str(rec, 'name'),
    path: str(rec, 'path'),
    display: str(rec, 'display'),
    kind,
    key: str(rec, 'key'),
    category,
    bytes,
    items: Math.max(0, Math.floor(num(rec, 'items', 0))),
    used_at: num(rec, 'used_at', 0),
    has_children: hasChildren,
    partial: bool(rec, 'partial', false),
    children,
    can_trash: bool(rec, 'can_trash', false),
    can_offload: bool(rec, 'can_offload', false),
    refusal: str(rec, 'refusal')
  };
}

export function parseStorageUsageReport(raw: Record<string, Object>): StorageUsageReport | null {
  const nodeRec = asRecord(raw['node']);
  if (!str(nodeRec, 'id') && !str(nodeRec, 'name') && !Array.isArray(nodeRec['children'])) {
    return null;
  }
  const volumeRaw = asRecord(raw['volume']);
  const hasVolume = typeof volumeRaw['total_bytes'] === 'number';
  const volume: StorageUsageVolume | null = hasVolume
    ? {
      mount: str(volumeRaw, 'mount', '/'),
      total_bytes: Math.max(0, num(volumeRaw, 'total_bytes', 0)),
      used_bytes: Math.max(0, num(volumeRaw, 'used_bytes', 0)),
      free_bytes: Math.max(0, num(volumeRaw, 'free_bytes', 0))
    }
    : null;
  const rawState = str(raw, 'state', 'ready');
  const state: StorageUsageState = rawState === 'scanning' ? 'scanning' : 'ready';
  return {
    machine_id: str(raw, 'machine_id'),
    at: num(raw, 'at', 0),
    os: str(raw, 'os'),
    path: str(raw, 'path'),
    state,
    partial: bool(raw, 'partial', false),
    cached: bool(raw, 'cached', false),
    scanned_at: num(raw, 'scanned_at', 0),
    duration_ms: num(raw, 'duration_ms', 0),
    home: str(raw, 'home'),
    volume,
    node: parseNode(nodeRec)
  };
}

export function classifyStorageUsageError(
  status: number,
  code: string = '',
  message: string = ''
): StorageUsageErrorInfo {
  const cleanCode = (code || '').trim();
  if (status === 409 && cleanCode === 'node_outdated' || cleanCode === 'node_outdated') {
    return {
      kind: 'node_outdated',
      retryable: false,
      messageKey: 'storage_map_error_node_outdated',
      rawMessage: message
    };
  }
  if (status === 503 || cleanCode === 'machine_offline') {
    return {
      kind: 'machine_offline',
      retryable: true,
      messageKey: 'storage_map_error_offline',
      rawMessage: message
    };
  }
  if (status === 403 || cleanCode === 'read_only') {
    return {
      kind: 'read_only',
      retryable: false,
      messageKey: 'storage_map_error_read_only',
      rawMessage: message
    };
  }
  if (status === 404) {
    return {
      kind: 'unsupported',
      retryable: false,
      messageKey: 'storage_map_error_unsupported',
      rawMessage: message
    };
  }
  if (status === 504 || cleanCode === 'deadline') {
    return {
      kind: 'deadline',
      retryable: true,
      messageKey: 'storage_map_error_deadline',
      rawMessage: message
    };
  }
  return {
    kind: 'failed',
    retryable: true,
    messageKey: 'storage_map_error_failed',
    rawMessage: message
  };
}

export function formatStorageBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) return '—';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let unit = 0;
  let value = bytes;
  while (unit < units.length - 1 && value >= 1024) {
    value /= 1024;
    unit++;
  }
  if (unit === 0) return String(Math.floor(value)) + ' B';
  const formatted = value >= 100 ? value.toFixed(0) : value >= 10 ? value.toFixed(1) : value.toFixed(2);
  return formatted + ' ' + units[unit];
}

export function isStorageNodeZoomable(node: StorageUsageNode): boolean {
  if (node.kind === 'app' || node.kind === 'file' || node.kind === 'free' || node.kind === 'unmeasured') {
    return false;
  }
  return node.children.length > 0 || (node.has_children && !!node.path);
}

export function storageFixedNameKey(node: StorageUsageNode): string {
  if (node.name) return '';
  switch (node.key) {
    case 'apps': return 'storage_map_box_apps';
    case 'home': return 'storage_map_box_personal';
    case 'appdata': return 'storage_map_box_appdata';
    case 'system': return 'storage_map_box_system';
    case 'free': return 'storage_map_box_free';
    case 'other': return 'storage_map_box_other';
    case 'unmeasured': return 'storage_map_box_unmeasured';
    case 'bundle': return 'storage_map_box_bundle';
    case 'cache': return 'storage_map_box_cache';
    case 'data': return 'storage_map_box_data';
    default: break;
  }
  if (node.kind === 'free') return 'storage_map_box_free';
  if (node.kind === 'other') return 'storage_map_box_other';
  if (node.kind === 'unmeasured') return 'storage_map_box_unmeasured';
  return '';
}

export function storageNodeFallbackName(node: StorageUsageNode, machineName: string): string {
  if (node.name) return node.name;
  if (node.kind === 'root') return machineName || node.id;
  if (node.path) {
    const clean = node.path.replace(/[\\/]+$/, '');
    const parts = clean.split(/[\\/]/).filter((p: string) => !!p);
    if (parts.length > 0) return parts[parts.length - 1];
  }
  return node.id;
}

export function storageCategoryLabelKey(category: StorageUsageCategory): string {
  switch (category) {
    case 'apps': return 'storage_map_box_apps';
    case 'personal': return 'storage_map_box_personal';
    case 'appdata': return 'storage_map_box_appdata';
    case 'cache': return 'storage_map_cat_cache';
    case 'system': return 'storage_map_box_system';
    case 'free': return 'storage_map_box_free';
    default: return 'storage_map_box_other';
  }
}

export function buildStorageChildBars(
  node: StorageUsageNode,
  machineName: string,
  resolveName: (node: StorageUsageNode) => string = (n: StorageUsageNode) => storageNodeFallbackName(n, machineName)
): StorageUsageChildBar[] {
  const sorted = node.children.slice().sort((a: StorageUsageNode, b: StorageUsageNode) => {
    if (b.bytes !== a.bytes) return b.bytes - a.bytes;
    return a.id.localeCompare(b.id);
  });
  let total = node.bytes;
  if (total <= 0) {
    total = sorted.reduce((sum: number, item: StorageUsageNode) => sum + item.bytes, 0);
  }
  return sorted.map((child: StorageUsageNode): StorageUsageChildBar => {
    const ratio = total > 0 ? Math.max(0, Math.min(1, child.bytes / total)) : 0;
    const pct = ratio * 100;
    const percentText = pct >= 10 ? Math.round(pct) + '%' : pct > 0 ? pct.toFixed(1) + '%' : '0%';
    return {
      node: child,
      displayName: resolveName(child),
      fraction: ratio,
      percentText,
      sizeText: formatStorageBytes(child.bytes),
      zoomable: isStorageNodeZoomable(child)
    };
  });
}

export function buildStorageBreadcrumbs(
  rootLabel: string,
  currentPath: string,
  homePath: string = ''
): StorageBreadcrumb[] {
  const crumbs: StorageBreadcrumb[] = [{ label: rootLabel, path: '' }];
  const clean = (currentPath || '').trim();
  if (!clean) return crumbs;
  const cleanHome = (homePath || '').trim().replace(/\/+$/, '');
  if (cleanHome && (clean === cleanHome || clean.startsWith(cleanHome + '/'))) {
    crumbs.push({ label: '~', path: cleanHome });
    const rest = clean.slice(cleanHome.length).replace(/^\/+/, '');
    if (rest) {
      let acc = cleanHome;
      for (const seg of rest.split('/').filter((s: string) => !!s)) {
        acc += '/' + seg;
        crumbs.push({ label: seg, path: acc });
      }
    }
    return crumbs;
  }
  let acc = '';
  for (const seg of clean.split('/').filter((s: string) => !!s)) {
    acc += '/' + seg;
    crumbs.push({ label: seg, path: acc });
  }
  return crumbs;
}

export function storageMachineKey(machine: StorageMachineRef | undefined | null): string {
  if (!machine) return '';
  return JSON.stringify([machine.group || '', machine.manager || '', machine.id || '']);
}

export function uniqueStorageMachineIndices(machines: readonly StorageMachineRef[]): number[] {
  const seen = new Set<string>();
  const indices: number[] = [];
  for (let i = 0; i < machines.length; i++) {
    const m = machines[i];
    if (!m.id) continue;
    const key = storageMachineKey(m);
    if (seen.has(key)) continue;
    seen.add(key);
    indices.push(i);
  }
  return indices;
}

export function resolveStorageTargetIndex(
  machines: readonly StorageMachineRef[],
  initialRow: StorageMachineRef | undefined | null,
  selectedKey: string,
  mainMachineId: string
): number {
  if (initialRow && initialRow.id) {
    if (initialRow.group || initialRow.manager) {
      const exact = machines.findIndex((m: StorageMachineRef) =>
        m.id === initialRow.id &&
        (!initialRow.group || m.group === initialRow.group) &&
        (!initialRow.manager || m.manager === initialRow.manager)
      );
      if (exact >= 0) return exact;
    }
    const byId = machines.findIndex((m: StorageMachineRef) => m.id === initialRow.id);
    if (byId >= 0) return byId;
  }
  if (selectedKey) {
    const existing = machines.findIndex((m: StorageMachineRef) => storageMachineKey(m) === selectedKey);
    if (existing >= 0) return existing;
  }
  if (mainMachineId) {
    const main = machines.findIndex((m: StorageMachineRef) => m.id === mainMachineId);
    if (main >= 0) return main;
  }
  return machines.length > 0 ? 0 : -1;
}

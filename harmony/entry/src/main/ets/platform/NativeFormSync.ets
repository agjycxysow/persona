import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { formBindingData, formProvider } from '@kit.FormKit';
import type { ClientModel } from '../models/ClientModel';
import { ResourceRow, Wire } from '../models/Wire';
import {
  buildWidgetSnapshot,
  defaultWidgetSnapshot,
  serializeWidgetSnapshot,
  toFormBindingObject,
  WidgetSnapshot
} from '../core/WidgetSnapshot';
import {
  WIDGET_FORM_DIMS_KEY,
  WIDGET_FORM_IDS_KEY,
  WIDGET_PREFS_NAME,
  WIDGET_SNAPSHOT_KEY
} from '../formability/PersonaFormAbility';

const WIDGET_SYNC_DEBOUNCE_MS: number = 600;

function readStoredFormIds(store: preferences.Preferences): string[] {
  try {
    const raw = store.getSync(WIDGET_FORM_IDS_KEY, '') as string;
    if (!raw) return [];
    const parsed = JSON.parse(raw) as Object;
    if (!Array.isArray(parsed)) return [];
    const items = parsed as Object[];
    const out: string[] = [];
    for (const item of items) {
      if (typeof item === 'string' && item.trim().length > 0 && !out.includes(item.trim())) {
        out.push(item.trim());
      }
    }
    return out;
  } catch (_) {
    return [];
  }
}

function readStoredFormDims(store: preferences.Preferences): Record<string, string> {
  const dims: Record<string, string> = {};
  try {
    const raw = store.getSync(WIDGET_FORM_DIMS_KEY, '') as string;
    if (!raw) return dims;
    const parsed = JSON.parse(raw) as Object;
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return dims;
    const rec = parsed as Record<string, Object>;
    for (const key of Object.keys(rec)) {
      const value = rec[key];
      if (value === '2*2' || value === '2*4' || value === '4*4') dims[key] = value as string;
    }
  } catch (_) {}
  return dims;
}

async function applyWidgetSnapshot(context: common.Context, snapshot: WidgetSnapshot): Promise<void> {
  try {
    const store = await preferences.getPreferences(context, WIDGET_PREFS_NAME);
    const serialized = serializeWidgetSnapshot(snapshot);
    await store.put(WIDGET_SNAPSHOT_KEY, serialized);
    const formIds = readStoredFormIds(store);
    const dims = readStoredFormDims(store);
    const staleIds: string[] = [];
    for (const formId of formIds) {
      try {
        const binding = formBindingData.createFormBindingData(toFormBindingObject(snapshot, dims[formId] || '2*4'));
        await formProvider.updateForm(formId, binding);
      } catch (_) {
        staleIds.push(formId);
      }
    }
    if (staleIds.length > 0) {
      const remaining = formIds.filter((id: string) => !staleIds.includes(id));
      await store.put(WIDGET_FORM_IDS_KEY, JSON.stringify(remaining));
      const nextDims: Record<string, string> = {};
      for (const key of Object.keys(dims)) {
        if (!staleIds.includes(key)) {
          nextDims[key] = dims[key];
        }
      }
      await store.put(WIDGET_FORM_DIMS_KEY, JSON.stringify(nextDims));
    }
    await store.flush();
  } catch (_) {}
}

class NativeFormSyncController {
  private debounceTimer: number = -1;
  private pendingContext: common.Context | undefined;
  private pendingSnapshot: WidgetSnapshot | undefined;
  private lastSerialized: string = '';

  schedule(context: common.Context, snapshot: WidgetSnapshot): void {
    const clean = buildWidgetSnapshot(snapshot);
    const serialized = serializeWidgetSnapshot(clean);
    if (serialized === this.lastSerialized && this.debounceTimer === -1) return;
    this.pendingContext = context;
    this.pendingSnapshot = clean;
    if (this.debounceTimer !== -1) {
      clearTimeout(this.debounceTimer);
      this.debounceTimer = -1;
    }
    this.debounceTimer = setTimeout(() => {
      this.debounceTimer = -1;
      const ctx = this.pendingContext;
      const snap = this.pendingSnapshot;
      this.pendingContext = undefined;
      this.pendingSnapshot = undefined;
      if (!ctx || !snap) return;
      this.lastSerialized = serializeWidgetSnapshot(snap);
      applyWidgetSnapshot(ctx, snap).catch(() => {});
    }, WIDGET_SYNC_DEBOUNCE_MS);
  }

  async syncNow(context: common.Context, snapshot: WidgetSnapshot): Promise<void> {
    if (this.debounceTimer !== -1) {
      clearTimeout(this.debounceTimer);
      this.debounceTimer = -1;
    }
    this.pendingContext = undefined;
    this.pendingSnapshot = undefined;
    const clean = buildWidgetSnapshot(snapshot);
    this.lastSerialized = serializeWidgetSnapshot(clean);
    await applyWidgetSnapshot(context, clean);
  }

  async clear(context: common.Context): Promise<void> {
    if (this.debounceTimer !== -1) {
      clearTimeout(this.debounceTimer);
      this.debounceTimer = -1;
    }
    this.pendingContext = undefined;
    this.pendingSnapshot = undefined;
    const empty = defaultWidgetSnapshot();
    this.lastSerialized = serializeWidgetSnapshot(empty);
    await applyWidgetSnapshot(context, empty);
  }
}

const formSyncController = new NativeFormSyncController();

export function buildWidgetSnapshotFromModel(model: ClientModel): WidgetSnapshot {
  let needsYouCount = 0;
  let workingCount = 0;
  let unreadCount = 0;
  let topTitle = '';
  let fallbackTitle = '';

  for (const row of model.sessions) {
    const data = row.data();
    if (Wire.bool(data, 'archived') || Wire.bool(data, 'assistant')) continue;
    const rawState = (row.state || Wire.text(data, 'status')).toLowerCase();
    const isNeedsYou = Wire.bool(data, 'needs_you') || rawState === 'needs_you' || rawState === 'blocked';
    const isWorking = Wire.bool(data, 'working') || rawState === 'working' || rawState === 'running';
    const isUnread = Wire.bool(data, 'unread') || rawState === 'unread' || rawState === 'done';
    if (isNeedsYou) {
      needsYouCount++;
      if (!topTitle && row.title) topTitle = row.title;
    } else if (isWorking) {
      workingCount++;
      if (!fallbackTitle && row.title) fallbackTitle = row.title;
    } else if (isUnread) {
      unreadCount++;
      if (!fallbackTitle && row.title) fallbackTitle = row.title;
    }
  }
  if (model.pendingDecisions.length > needsYouCount) {
    needsYouCount = model.pendingDecisions.length;
  }
  if (!topTitle) {
    topTitle = fallbackTitle || model.selected.title || '';
  }

  let openTodos = 0;
  for (const todo of model.todos) {
    const data = todo.data();
    const state = (todo.state || Wire.text(data, 'state') || Wire.text(data, 'status')).toLowerCase();
    if (state !== 'done' && state !== 'completed' && !Wire.bool(data, 'done')) {
      openTodos++;
    }
  }

  return buildWidgetSnapshot({
    needsYouCount: needsYouCount,
    workingCount: workingCount,
    unreadCount: unreadCount,
    topTitle: topTitle,
    todayTokens: 0,
    openTodos: openTodos,
    updatedAt: Date.now(),
    demoMode: model.demo
  });
}

export function syncWidgetSnapshot(context: common.Context, snapshot: WidgetSnapshot): Promise<void> {
  return formSyncController.syncNow(context, snapshot);
}

export function scheduleWidgetSnapshotSync(context: common.Context, model: ClientModel): void {
  if (!model.ready) return;
  formSyncController.schedule(context, buildWidgetSnapshotFromModel(model));
}

export function clearWidgetSnapshot(context: common.Context): Promise<void> {
  return formSyncController.clear(context);
}

export async function refreshWidgetFromModelNow(context: common.Context, model: ClientModel): Promise<void> {
  if (model.ready) {
    await formSyncController.syncNow(context, buildWidgetSnapshotFromModel(model));
    return;
  }
  try {
    const store = await preferences.getPreferences(context, WIDGET_PREFS_NAME);
    const raw = store.getSync(WIDGET_SNAPSHOT_KEY, '') as string;
    const snap = buildWidgetSnapshot(raw ? JSON.parse(raw) as Record<string, Object> : defaultWidgetSnapshot());
    await applyWidgetSnapshot(context, snap);
  } catch (_) {}
}

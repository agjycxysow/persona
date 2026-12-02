/**
 * Pure-TS bridge models, payload converters, and localization key helpers for Huawei Health Service Kit sync.
 */

export type HealthKitSyncState = 'unavailable' | 'unauthorized' | 'ready' | 'syncing' | 'error';

export interface HealthKitDailySummaryInput {
  date?: string;
  steps?: number;
  calories?: number;
  activeMinutes?: number;
  workoutCount?: number;
  waterMl?: number;
  proteinGrams?: number;
  updatedAt?: number;
}

export interface HealthKitDailySummary {
  date: string;
  steps: number;
  calories: number;
  activeMinutes: number;
  workoutCount: number;
  waterMl: number;
  proteinGrams: number;
  updatedAt: number;
}

export interface HealthKitWaterPayload {
  kind: 'water';
  amountMl: number;
  at: string;
}

export interface HealthKitProteinPayload {
  kind: 'protein';
  amountGrams: number;
  at: string;
}

export interface HealthKitWorkoutPayload {
  sportType: number;
  durationMin: number;
  calories: number;
  startedAt: string;
  endedAt: string;
}

function clampNonNegative(value: number | undefined): number {
  if (typeof value !== 'number' || !Number.isFinite(value) || value < 0) return 0;
  return value;
}

function clampNonNegativeInt(value: number | undefined): number {
  return Math.floor(clampNonNegative(value));
}

export function formatHealthKitDate(timestampMs: number): string {
  const safeMs = Number.isFinite(timestampMs) && timestampMs > 0 ? timestampMs : Date.now();
  const d = new Date(safeMs);
  const y = String(d.getUTCFullYear());
  const m = String(d.getUTCMonth() + 1).padStart(2, '0');
  const day = String(d.getUTCDate()).padStart(2, '0');
  return `${y}-${m}-${day}`;
}

export function buildHealthKitDailySummary(input: HealthKitDailySummaryInput): HealthKitDailySummary {
  const updatedAt = clampNonNegativeInt(input.updatedAt);
  const dateRaw = typeof input.date === 'string' && /^\d{4}-\d{2}-\d{2}$/.test(input.date.trim())
    ? input.date.trim()
    : formatHealthKitDate(updatedAt || Date.now());
  return {
    date: dateRaw,
    steps: clampNonNegativeInt(input.steps),
    calories: Math.round(clampNonNegative(input.calories)),
    activeMinutes: clampNonNegativeInt(input.activeMinutes),
    workoutCount: clampNonNegativeInt(input.workoutCount),
    waterMl: Math.round(clampNonNegative(input.waterMl)),
    proteinGrams: Math.round(clampNonNegative(input.proteinGrams) * 10) / 10,
    updatedAt: updatedAt
  };
}

export function toHealthKitWaterPayload(amountMl: number, atMs: number = Date.now()): HealthKitWaterPayload | undefined {
  if (typeof amountMl !== 'number' || !Number.isFinite(amountMl) || amountMl < 1 || amountMl > 5000) {
    return undefined;
  }
  const safeMs = Number.isFinite(atMs) && atMs > 0 ? atMs : Date.now();
  return {
    kind: 'water',
    amountMl: Math.round(amountMl),
    at: new Date(safeMs).toISOString()
  };
}

export function toHealthKitProteinPayload(amountGrams: number, atMs: number = Date.now()): HealthKitProteinPayload | undefined {
  if (typeof amountGrams !== 'number' || !Number.isFinite(amountGrams) || amountGrams < 0.1 || amountGrams > 500) {
    return undefined;
  }
  const safeMs = Number.isFinite(atMs) && atMs > 0 ? atMs : Date.now();
  return {
    kind: 'protein',
    amountGrams: Math.round(amountGrams * 10) / 10,
    at: new Date(safeMs).toISOString()
  };
}

export function toHealthKitWorkoutPayload(
  sportType: number,
  durationMs: number,
  calories: number,
  startedMs: number,
  endedMs: number
): HealthKitWorkoutPayload | undefined {
  if (!Number.isFinite(sportType) || sportType < 0) return undefined;
  if (!Number.isFinite(startedMs) || startedMs <= 0 || !Number.isFinite(endedMs) || endedMs < startedMs) {
    return undefined;
  }
  const effectiveDurationMs = Number.isFinite(durationMs) && durationMs > 0 ? durationMs : (endedMs - startedMs);
  return {
    sportType: Math.floor(sportType),
    durationMin: Math.max(1, Math.round(effectiveDurationMs / 60000)),
    calories: Math.round(clampNonNegative(calories)),
    startedAt: new Date(startedMs).toISOString(),
    endedAt: new Date(endedMs).toISOString()
  };
}

export function healthKitStatusStringKey(state: HealthKitSyncState): string {
  if (state === 'ready') return 'health_kit_sync_status_ready';
  if (state === 'syncing') return 'health_kit_sync_status_syncing';
  if (state === 'unauthorized') return 'health_kit_sync_status_unauthorized';
  if (state === 'error') return 'health_kit_sync_status_error';
  return 'health_kit_sync_status_unavailable';
}

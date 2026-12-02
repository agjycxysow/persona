import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { healthStore } from '@kit.HealthServiceKit';
import {
  buildHealthKitDailySummary,
  HealthKitDailySummary,
  HealthKitSyncState
} from '../core/HealthKitBridge';

const HEALTH_SYNC_PREFS: string = 'persona_health_kit_sync';
const OPT_IN_PREFIX: string = 'opt_in:';

export interface HealthSyncResult {
  state: HealthKitSyncState;
  summary: HealthKitDailySummary | undefined;
}

class NativeHealthSyncController {
  private initializedContext: common.Context | undefined;

  isCapable(): boolean {
    try {
      return canIUse('SystemCapability.Health.HealthStore') || canIUse('SystemCapability.Health.HealthService');
    } catch (_) {
      return false;
    }
  }

  private prefKey(scope: string): string {
    return OPT_IN_PREFIX + (scope || 'default');
  }

  async isOptedIn(context: common.Context | undefined, scope: string): Promise<boolean> {
    if (!context || !scope) return false;
    try {
      const store = await preferences.getPreferences(context, HEALTH_SYNC_PREFS);
      const val = await store.get(this.prefKey(scope), false);
      return val === true;
    } catch (_) {
      return false;
    }
  }

  async setOptIn(context: common.Context | undefined, scope: string, enabled: boolean): Promise<boolean> {
    if (!context || !scope) return false;
    try {
      const store = await preferences.getPreferences(context, HEALTH_SYNC_PREFS);
      await store.put(this.prefKey(scope), enabled);
      await store.flush();
      return true;
    } catch (_) {
      return false;
    }
  }

  private authRequest(): healthStore.AuthorizationRequest | undefined {
    try {
      const dailyType = healthStore.samplePointHelper?.dailyActivities?.DATA_TYPE;
      const workoutType = healthStore.exerciseSequenceHelper?.DATA_TYPE;
      const readTypes: healthStore.DataType[] = [];
      if (dailyType && typeof dailyType.id === 'number') readTypes.push(dailyType);
      if (workoutType && typeof workoutType.id === 'number') readTypes.push(workoutType);
      if (readTypes.length === 0) return undefined;
      return { readDataTypes: readTypes, writeDataTypes: [] };
    } catch (_) {
      return undefined;
    }
  }

  private async ensureInitialized(context: common.Context): Promise<boolean> {
    if (!this.isCapable()) return false;
    try {
      if (this.initializedContext !== context && typeof healthStore.init === 'function') {
        await healthStore.init(context);
        this.initializedContext = context;
      }
      return true;
    } catch (_) {
      return false;
    }
  }

  async checkStatus(context: common.Context | undefined): Promise<HealthKitSyncState> {
    if (!context || !this.isCapable()) return 'unavailable';
    try {
      const ok = await this.ensureInitialized(context);
      if (!ok) return 'unavailable';
      const request = this.authRequest();
      if (!request) return 'unavailable';
      const response = await healthStore.getAuthorizations(request);
      const granted = response?.readDataTypes;
      if (!Array.isArray(granted) || granted.length === 0) return 'unauthorized';
      return 'ready';
    } catch (_) {
      return 'unavailable';
    }
  }

  async requestAuthorization(context: common.UIAbilityContext | undefined): Promise<HealthKitSyncState> {
    if (!context || !this.isCapable()) return 'unavailable';
    try {
      const ok = await this.ensureInitialized(context);
      if (!ok) return 'unavailable';
      const request = this.authRequest();
      if (!request) return 'unavailable';
      const response = await healthStore.requestAuthorizations(context, request);
      const granted = response?.readDataTypes;
      if (!Array.isArray(granted) || granted.length === 0) return 'unauthorized';
      return 'ready';
    } catch (_) {
      return 'unavailable';
    }
  }

  async syncDailySummary(context: common.UIAbilityContext | undefined, waterMl: number = 0, proteinGrams: number = 0): Promise<HealthSyncResult> {
    if (!context || !this.isCapable()) {
      return { state: 'unavailable', summary: undefined };
    }
    try {
      const status = await this.checkStatus(context);
      if (status !== 'ready') {
        const authStatus = status === 'unauthorized' ? await this.requestAuthorization(context) : status;
        if (authStatus !== 'ready') {
          return { state: authStatus, summary: undefined };
        }
      }
      const dailyType = healthStore.samplePointHelper?.dailyActivities?.DATA_TYPE;
      const workoutType = healthStore.exerciseSequenceHelper?.DATA_TYPE;
      if (!dailyType) return { state: 'unavailable', summary: undefined };

      const now = Date.now();
      const startOfDay = new Date(now);
      startOfDay.setHours(0, 0, 0, 0);
      const startTime = startOfDay.getTime();

      let steps = 0;
      let calories = 0;
      let workoutCount = 0;
      let activeMinutes = 0;

      const sampleReq: healthStore.SamplePointReadRequest = {
        startTime: startTime,
        endTime: now,
        samplePointDataType: dailyType
      };
      const samples = await healthStore.readData(sampleReq);
      for (const point of samples) {
        const fields = point.fields as Record<string, Object>;
        const stepVal = fields['step'];
        const calVal = fields['calorie'];
        if (typeof stepVal === 'number' && Number.isFinite(stepVal)) steps += stepVal;
        if (typeof calVal === 'number' && Number.isFinite(calVal)) calories += calVal;
      }

      if (workoutType) {
        try {
          const workoutReq: healthStore.ExerciseSequenceReadRequest = {
            startTime: startTime,
            endTime: now,
            exerciseType: workoutType
          };
          const workouts = await healthStore.readData(workoutReq);
          workoutCount = workouts.length;
          for (const item of workouts) {
            const dur = typeof item.duration === 'number' && item.duration > 0
              ? item.duration
              : Math.max(0, item.endTime - item.startTime);
            activeMinutes += Math.round(dur / 60000);
          }
        } catch (_) {}
      }

      return {
        state: 'ready',
        summary: buildHealthKitDailySummary({
          steps: steps,
          calories: calories,
          activeMinutes: activeMinutes,
          workoutCount: workoutCount,
          waterMl: waterMl,
          proteinGrams: proteinGrams,
          updatedAt: now
        })
      };
    } catch (_) {
      return { state: 'unavailable', summary: undefined };
    }
  }

  async saveDailySample(context: common.Context | undefined, sample: healthStore.SamplePoint): Promise<boolean> {
    if (!context || !this.isCapable()) return false;
    try {
      const ok = await this.ensureInitialized(context);
      if (!ok) return false;
      await healthStore.saveData(sample);
      return true;
    } catch (_) {
      return false;
    }
  }
}

export const nativeHealthSync = new NativeHealthSyncController();

import { common } from '@kit.AbilityKit';
import { preferences } from '@kit.ArkData';
import { motion } from '@kit.MultimodalAwarenessKit';
import {
  DetectedHandState,
  EffectiveHandSide,
  HandPreferenceMode,
  normalizeHandPreferenceMode,
  resolveEffectiveHandSide,
  resolveOperatingHandStatus
} from '../core/HandPreference';

const PREFS_NAME: string = 'persona_hand_preference';
const PREF_MODE_KEY: string = 'hand_mode';

@ObservedV2
export class NativeHandPreference {
  @Trace mode: HandPreferenceMode = 'auto';
  @Trace detected: DetectedHandState = 'unknown';
  @Trace effectiveSide: EffectiveHandSide = 'right';
  @Trace motionSupported: boolean = false;
  @Trace ready: boolean = false;
  private context: common.Context | undefined = undefined;
  private store: preferences.Preferences | undefined = undefined;
  private subscribed: boolean = false;
  private foreground: boolean = true;

  private readonly onOperatingHand = (status: motion.OperatingHandStatus): void => {
    this.detected = resolveOperatingHandStatus(Number(status));
    this.recomputeEffective();
  };

  private recomputeEffective(): void {
    this.effectiveSide = resolveEffectiveHandSide(this.mode, this.detected);
  }

  private checkMotionCapability(): boolean {
    try {
      return canIUse('SystemCapability.MultimodalAwareness.Motion');
    } catch (_) {
      return false;
    }
  }

  async attach(context: common.Context): Promise<void> {
    this.context = context;
    this.foreground = true;
    try {
      const store = await preferences.getPreferences(context, PREFS_NAME);
      if (this.context !== context) return;
      this.store = store;
      const saved = store.getSync(PREF_MODE_KEY, 'auto') as string;
      this.mode = normalizeHandPreferenceMode(saved);
    } catch (_) {
      this.mode = 'auto';
    }
    this.ready = true;
    this.recomputeEffective();
    this.syncSubscription();
  }

  detach(): void {
    this.context = undefined;
    this.store = undefined;
    this.foreground = false;
    this.unsubscribe();
  }

  onForeground(): void {
    this.foreground = true;
    this.syncSubscription();
  }

  onBackground(): void {
    this.foreground = false;
    this.unsubscribe();
  }

  async setMode(nextMode: HandPreferenceMode): Promise<void> {
    const normalized = normalizeHandPreferenceMode(nextMode);
    if (this.mode === normalized) return;
    this.mode = normalized;
    this.recomputeEffective();
    this.syncSubscription();
    if (this.store) {
      try {
        await this.store.put(PREF_MODE_KEY, normalized);
        await this.store.flush();
      } catch (_) {}
    }
  }

  private syncSubscription(): void {
    if (!this.foreground || this.mode !== 'auto') {
      this.unsubscribe();
      return;
    }
    if (!this.checkMotionCapability()) {
      this.motionSupported = false;
      this.recomputeEffective();
      return;
    }
    if (!this.subscribed) {
      try {
        motion.on('operatingHandChanged', this.onOperatingHand);
        this.subscribed = true;
        this.motionSupported = true;
      } catch (_) {
        this.subscribed = false;
        this.motionSupported = false;
      }
    }
    if (this.subscribed) {
      try {
        const recent = motion.getRecentOperatingHandStatus();
        this.detected = resolveOperatingHandStatus(Number(recent));
        this.recomputeEffective();
      } catch (_) {
        // Emulator or devices without hand detection throw 801 / 201 cleanly.
        this.motionSupported = false;
        this.unsubscribe();
      }
    }
  }

  private unsubscribe(): void {
    if (!this.subscribed) return;
    this.subscribed = false;
    try {
      motion.off('operatingHandChanged', this.onOperatingHand);
    } catch (_) {}
  }
}

export const nativeHandPreference: NativeHandPreference = new NativeHandPreference();

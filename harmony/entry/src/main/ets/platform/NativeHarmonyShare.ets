import { uniformTypeDescriptor } from '@kit.ArkData';
import { harmonyShare, systemShare } from '@kit.ShareKit';
import { UIContext, window } from '@kit.ArkUI';
import { sanitizeShareText, sanitizeShareTitle } from '../core/HarmonySharePayload';

export interface HarmonyShareOutcome {
  data?: systemShare.SharedData;
  clarifyMessage?: string;
}

export type HarmonyShareProvider = () => Promise<HarmonyShareOutcome>;

interface RegisteredProvider {
  id: string;
  windowId: number;
  provider: HarmonyShareProvider;
}

class WindowShareListeners {
  readonly windowId: number;
  readonly onKnock: (target: harmonyShare.SharableTarget) => void;
  readonly onGesture: (target: harmonyShare.SharableTarget) => void;

  constructor(
    windowId: number,
    onKnock: (target: harmonyShare.SharableTarget) => void,
    onGesture: (target: harmonyShare.SharableTarget) => void
  ) {
    this.windowId = windowId;
    this.onKnock = onKnock;
    this.onGesture = onGesture;
  }
}

class NativeHarmonyShareController {
  private providers: RegisteredProvider[] = [];
  private listeners: Map<number, WindowShareListeners> = new Map();
  private suspended: boolean = false;

  private isSupported(): boolean {
    try {
      return canIUse('SystemCapability.Collaboration.HarmonyShare');
    } catch (_) {
      return false;
    }
  }

  resolveWindowId(uiContext: UIContext | undefined): number {
    if (!uiContext) return -1;
    try {
      const name = uiContext.getWindowName();
      if (!name) return -1;
      const win = window.findWindow(name);
      const id = win.getWindowProperties().id;
      return typeof id === 'number' && Number.isFinite(id) && id > 0 ? id : -1;
    } catch (_) {
      return -1;
    }
  }

  register(id: string, windowId: number, provider: HarmonyShareProvider): void {
    if (!id || windowId <= 0 || !this.isSupported()) return;
    this.providers = this.providers.filter((item: RegisteredProvider) => item.id !== id);
    this.providers.push({ id: id, windowId: windowId, provider: provider });
    if (!this.suspended) {
      this.ensureWindowListener(windowId);
    }
  }

  unregister(id: string): void {
    const existing = this.providers.find((item: RegisteredProvider) => item.id === id);
    if (!existing) return;
    this.providers = this.providers.filter((item: RegisteredProvider) => item.id !== id);
    const stillUsed = this.providers.some((item: RegisteredProvider) => item.windowId === existing.windowId);
    if (!stillUsed) {
      this.removeWindowListener(existing.windowId);
    }
  }

  suspend(): void {
    this.suspended = true;
    const ids = Array.from(this.listeners.keys());
    for (let i = 0; i < ids.length; i++) {
      this.removeWindowListener(ids[i]);
    }
  }

  resume(): void {
    this.suspended = false;
    if (!this.isSupported()) return;
    for (let i = 0; i < this.providers.length; i++) {
      this.ensureWindowListener(this.providers[i].windowId);
    }
  }

  unregisterAll(): void {
    this.suspended = false;
    this.providers = [];
    const ids = Array.from(this.listeners.keys());
    for (let i = 0; i < ids.length; i++) {
      this.removeWindowListener(ids[i]);
    }
  }

  providerCount(): number {
    return this.providers.length;
  }

  listenerCount(): number {
    return this.listeners.size;
  }

  private ensureWindowListener(windowId: number): void {
    if (this.listeners.has(windowId)) return;
    const handler = (target: harmonyShare.SharableTarget): void => {
      void this.handleShareTarget(windowId, target);
    };
    const entry = new WindowShareListeners(windowId, handler, handler);
    try {
      harmonyShare.on('knockShare', { windowId: windowId, sendOnly: false }, entry.onKnock);
      harmonyShare.on('gesturesShare', { windowId: windowId, sendOnly: false }, entry.onGesture);
      this.listeners.set(windowId, entry);
    } catch (_) {}
  }

  private removeWindowListener(windowId: number): void {
    const entry = this.listeners.get(windowId);
    if (!entry) return;
    this.listeners.delete(windowId);
    try {
      harmonyShare.off('knockShare', { windowId: windowId }, entry.onKnock);
    } catch (_) {}
    try {
      harmonyShare.off('gesturesShare', { windowId: windowId }, entry.onGesture);
    } catch (_) {}
  }

  private async handleShareTarget(windowId: number, target: harmonyShare.SharableTarget): Promise<void> {
    let active: RegisteredProvider | undefined = undefined;
    for (let i = this.providers.length - 1; i >= 0; i--) {
      if (this.providers[i].windowId === windowId) {
        active = this.providers[i];
        break;
      }
    }
    if (!active) {
      await this.clarifyOrReject(target, '');
      return;
    }
    try {
      const outcome = await active.provider();
      if (outcome.data) {
        await target.share(outcome.data);
        return;
      }
      await this.clarifyOrReject(target, outcome.clarifyMessage || '');
    } catch (_) {
      await this.clarifyOrReject(target, '');
    }
  }

  private async clarifyOrReject(target: harmonyShare.SharableTarget, message: string): Promise<void> {
    if (message) {
      try {
        await target.clarifyNonShare({ message: message });
        return;
      } catch (_) {}
    }
    try {
      await target.reject(harmonyShare.SharableErrorCode.NO_CONTENT_ERROR);
    } catch (_) {}
  }
}

export function buildTextSharedData(title: string, text: string): systemShare.SharedData | undefined {
  const safeText = sanitizeShareText(text);
  if (!safeText) return undefined;
  return new systemShare.SharedData({
    utd: uniformTypeDescriptor.UniformDataType.PLAIN_TEXT,
    content: safeText,
    title: sanitizeShareTitle(title)
  });
}

export function buildFileSharedData(
  utd: string,
  fileUriString: string,
  title: string,
  description: string = ''
): systemShare.SharedData | undefined {
  if (!fileUriString) return undefined;
  return new systemShare.SharedData({
    utd: utd,
    uri: fileUriString,
    title: sanitizeShareTitle(title),
    description: description ? sanitizeShareText(description) : undefined
  });
}

export const nativeHarmonyShare: NativeHarmonyShareController = new NativeHarmonyShareController();

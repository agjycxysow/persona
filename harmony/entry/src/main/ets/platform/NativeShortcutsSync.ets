import { common, shortcutManager } from '@kit.AbilityKit';
import { shouldShowPendingApprovalsShortcut } from '../core/NativeShortcuts';

class ShortcutsSyncController {
  private lastPendingVisible: boolean | undefined = undefined;

  private isSupported(): boolean {
    try {
      return canIUse('SystemCapability.BundleManager.BundleFramework.Launcher') &&
        shortcutManager.isShortcutSupported();
    } catch (_) {
      return false;
    }
  }

  async setPendingApprovalsVisible(visible: boolean): Promise<void> {
    if (this.lastPendingVisible === visible) return;
    if (!this.isSupported()) return;
    this.lastPendingVisible = visible;
    try {
      await shortcutManager.setShortcutVisibleForSelf('pending_approvals', visible);
    } catch (_) {}
  }

  resetCache(): void {
    this.lastPendingVisible = undefined;
  }
}

const shortcutsController = new ShortcutsSyncController();

export function syncShortcutsOnStatus(pendingCount: number, _workingCount: number, _context: common.Context): void {
  const visible = shouldShowPendingApprovalsShortcut(pendingCount, true, false);
  shortcutsController.setPendingApprovalsVisible(visible).catch(() => {});
}

export async function clearShortcutsOnForget(_hubId: string, _context: common.Context): Promise<void> {
  shortcutsController.resetCache();
  await shortcutsController.setPendingApprovalsVisible(false);
}

import type { BrowserWindow } from "electron";

/** Share one asynchronous hub-window creation. A hub change starts a new generation, so a retired pending create
 * cannot replace the current window or its IPC. */
export class HubWindowLifecycle<T> {
  #pending: Promise<T> | undefined;
  #generation = 0;

  get generation(): number { return this.#generation; }
  get pending(): boolean { return this.#pending !== undefined; }

  show(create: () => Promise<T>): Promise<T> {
    if (!this.#pending) {
      this.#pending = (async () => create())();
      const pending = this.#pending;
      const clear = () => { if (this.#pending === pending) this.#pending = undefined; };
      pending.then(clear, clear);
    }
    return this.#pending;
  }

  replace(): number {
    this.#generation++;
    this.#pending = undefined;
    return this.#generation;
  }
}

/** Clear the badge left by a page that can no longer update it. Closing to the tray keeps that page alive. */
export function installHubBadgeReset(
  window: BrowserWindow,
  currentWindow: () => BrowserWindow | undefined,
  setBadge: (window: BrowserWindow, count: number) => void,
): void {
  const clear = () => {
    const current = currentWindow();
    if (!current || current === window) setBadge(window, 0);
  };
  // A full main-frame navigation retires the old page, including a sign-out from an older hub.
  window.webContents.on("did-navigate", clear);
  window.webContents.on("render-process-gone", clear);
  window.webContents.once("destroyed", clear);
  window.once("closed", clear);
}

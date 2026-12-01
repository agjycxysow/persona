/** Only the currently installed hub window may remove the process-wide hub IPC channels. */
export class DesktopIPCOwner {
  private installed: object | undefined;

  install(): () => boolean {
    const release = {};
    this.installed = release;
    let owned = true;
    return () => {
      if (!owned) return false;
      owned = false;
      if (this.installed !== release) return false;
      this.installed = undefined;
      return true;
    };
  }

  get active(): boolean { return this.installed !== undefined; }
}

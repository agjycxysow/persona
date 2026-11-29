// The optional Lark connector module's code (module.ts `load`): draws the Settings › Connectors › Lark shortcut row.
import type { ModuleCode } from "../../core/module-host";
import { LarkHomeSwitch } from "./LarkHomeSwitch";

export const code: ModuleCode = {
  settingsRows: { "connectors.lark": LarkHomeSwitch },
};

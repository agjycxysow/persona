// Settings' way to every subscription window while the sidebar card is hidden below its attention threshold.
import { useRef, useState } from "react";
import { t } from "../../i18n";
import { liveAccounts, useUsageWindows, type UnconnectedProvider } from "../../lib/usage-windows";
import { Button } from "../../ui/atoms";
import { useEscapeClose } from "../../ui/overlay";
import { lazyDialog } from "../LazyOverlay";
import { UsageUnconnectedLoader } from "../UsageUnconnectedLoader";
import { Row } from "./SettingsParts";

const UsagePopover = lazyDialog<{ open: boolean; accounts: ReturnType<typeof useUsageWindows>; unconnected?: readonly UnconnectedProvider[]; anchor?: HTMLElement | null; onClose: () => void }>(
  () => import("../UsagePopover").then((m) => ({ open, accounts, unconnected, anchor, onClose }) => <m.UsagePopover open={open} accounts={accounts} unconnected={unconnected} anchor={anchor} onClose={onClose} />),
);

export function UsageSettingsRow() {
  const [open, setOpen] = useState(false);
  const [unconnected, setUnconnected] = useState<readonly UnconnectedProvider[]>([]);
  const trigger = useRef<HTMLButtonElement>(null);
  useEscapeClose(open, () => setOpen(false)); // a press outside: the popover's own
  const accounts = useUsageWindows();
  const live = liveAccounts(accounts);
  return (
    <>
      <Row label={t("usage.title")} hint={t("usage.settings_hint")} wrapHint anchor="usage">
        <Button ref={trigger} onClick={() => setOpen(true)}>{t("usage.view_all")}</Button>
      </Row>
      {open && <UsageUnconnectedLoader accounts={accounts} onChange={setUnconnected} />}
      <UsagePopover open={open} accounts={live} unconnected={unconnected} anchor={trigger.current} onClose={() => setOpen(false)} />
    </>
  );
}

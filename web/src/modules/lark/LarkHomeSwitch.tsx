// Settings › Connectors › Lark: Messages tab switches moved to the independent Settings › Messages page
// (/settings?tab=messaging). This row keeps a direct shortcut so users checking here land in the right place.
import { t } from "../../i18n";
import { navigate } from "../../lib/router";
import { Button } from "../../ui/atoms";

export function LarkHomeSwitch() {
  return (
    <div className="flex items-center gap-3 px-4 py-2.5">
      <div className="min-w-0 flex-1">
        <div className="text-meta text-ink">{t("lark-homeswitch.moved_label")}</div>
        <div className="mt-0.5 text-submeta leading-snug text-ink-3">{t("lark-homeswitch.moved_hint")}</div>
      </div>
      <Button tone="secondary" icon="gear" onClick={() => navigate("/settings?tab=messaging")}>
        {t("lark-homeswitch.open_settings")}
      </Button>
    </div>
  );
}

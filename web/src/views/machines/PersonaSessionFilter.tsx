import { useEffect, useId, useState } from "react";
import { t } from "../../i18n";
import { ApiError, api, errorText } from "../../lib/api";
import { onHello, onHubEvent } from "../../lib/store";
import { toast } from "../../ui/atoms";
import { Row, RowFailed, Switch } from "../settings/SettingsParts";

const PATH = "/machines/persona-session-filter";
interface FilterState { on: boolean; configured: boolean }

export function PersonaSessionFilter() {
  const hintID = useId();
  const [value, setValue] = useState<FilterState | null>(null);
  const [pending, setPending] = useState<boolean | null>(null);
  const [error, setError] = useState("");
  const [retry, setRetry] = useState(0);
  const refresh = () => setRetry((attempt) => attempt + 1);

  useEffect(() => {
    const offEvent = onHubEvent("persona_session_filter", refresh);
    const offHello = onHello(refresh);
    return () => { offEvent(); offHello(); };
  }, []);

  useEffect(() => {
    if (pending !== null) return;
    const controller = new AbortController();
    api<FilterState>(PATH, { signal: controller.signal }).then((state) => {
      if (controller.signal.aborted) return;
      setValue(state);
      setError("");
    }).catch((e) => {
      if (controller.signal.aborted) return;
      setValue(null);
      // Hubs and managers from before this setting have no route.
      setError(e instanceof ApiError && (e.status === 404 || e.status === 405) ? "" : errorText(e));
    });
    return () => controller.abort();
  }, [retry, pending]);

  async function change(on: boolean) {
    setPending(on);
    try {
      setValue(await api<FilterState>(PATH, { method: "PUT", json: { on } }));
    } catch (e) {
      toast(t("machines-machinedetail.persona_sessions_save_failed", { error: errorText(e) }), "error");
    } finally {
      setPending(null);
    }
  }

  if (!value && !error) return null;
  const label = t("machines-machinedetail.persona_sessions_only");
  return <div className="my-3 rounded-card bg-surface shadow-card">
    {value ? <Row label={label} wrapHint hint={<span id={hintID}>
      {t("machines-machinedetail.persona_sessions_hint")}
      {!value.configured && <> {t("machines-machinedetail.persona_sessions_defaults")}</>}
    </span>}>
      <Switch on={pending ?? value.on} disabled={pending !== null}
        label={label} describedBy={hintID} onChange={(on) => void change(on)} />
    </Row> : <RowFailed text={t("machines-machinedetail.persona_sessions_load_failed", { error })}
      retry={t("app.retry")} onRetry={refresh} />}
  </div>;
}

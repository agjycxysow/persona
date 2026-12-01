import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { t } from "../../i18n";
import { ApiError, credentialOwner, errorText, invalidateInFlightGets, subscribeCredentialOwner } from "../../lib/api";
import { onDefaultManager, onManagerChoice } from "../../lib/manager-choice";
import { modelPurpose, providerAgent, type ModelConfigurationBody, type ModelProvider, type ModelPurpose } from "../../lib/model-config";
import { modelConfiguration, permissionModesForLauncher, permissionModesForProvider, saveModelPurpose, supportsField } from "../../lib/model-config-execution";
import { BYPASS_MODE, BYPASS_WARNING, listedModeOption, modeTitle } from "../../lib/session-actions";
import { Button, Dialog, Loading, toast } from "../../ui/atoms";
import { Group, Row } from "./SettingsParts";

let managerGeneration = 0;
onManagerChoice(() => { managerGeneration++; });
onDefaultManager(() => { managerGeneration++; });
const profileContext = () => JSON.stringify([credentialOwner(), managerGeneration]);
const subscribeProfileContext = (listener: () => void) => {
  const stops = [subscribeCredentialOwner(listener), onManagerChoice(listener), onDefaultManager(listener)];
  return () => stops.forEach((stop) => stop());
};

/** Independent safety settings, isolated by manager and credential context. */
export function SafetyApprovalsSettings({ manager }: { manager?: string }) {
  const owner = useSyncExternalStore(subscribeCredentialOwner, credentialOwner, credentialOwner);
  const context = useSyncExternalStore(subscribeProfileContext, profileContext, profileContext);
  return <SafetyApprovalsForContext key={JSON.stringify([manager, context, owner])} manager={manager} owner={owner} context={context} />;
}

function permissionModeInEffect(p: ModelPurpose): string | undefined {
  // Inbox never inherits Agents' bypass: only its own override replaces the safe default.
  if (p.id === "inbox.agent") {
    const mode = p.override?.permission_mode || "default";
    return mode === "plan" ? "default" : mode;
  }
  return p.effective?.permission_mode;
}

function permissionModesForSafety(p: ModelPurpose, chosen: ModelProvider | undefined, agent: string) {
  if (p.kind !== "launcher" || !supportsField(p, "permission_mode")) return [];
  // Match the hub: Claude always has all five; a narrowed advertised list does not remove any of them.
  if (agent === "claude") return permissionModesForLauncher(undefined, agent);
  if (p.id === "inbox.agent" && agent === "traex") return permissionModesForProvider(p, chosen, agent);
  // The generic picker hides a one-item list because no choice is needed there. This dedicated editor still offers
  // that sole mode, plus Use default, so a new explicit choice can be saved and an old one cleared.
  if (chosen?.permission_modes?.length === 1) return chosen.permission_modes.map(listedModeOption);
  return permissionModesForLauncher(chosen, agent);
}

/** Independent safety settings in the existing lazy module. The initial catalog GET coalesces with the model page's. */
function SafetyApprovalsForContext({ manager, owner, context }: { manager?: string; owner: string; context: string }) {
  const [data, setData] = useState<ModelConfigurationBody | null>(null);
  const [error, setError] = useState("");
  const [openId, setOpenId] = useState<string | null>(null);
  const loads = useRef(0);
  const current = () => credentialOwner() === owner && profileContext() === context;
  const load = async (fresh = false) => {
    const at = ++loads.current;
    if (fresh) invalidateInFlightGets("/model-config");
    if (!current()) return false;
    try {
      const next = await modelConfiguration(manager);
      if (!current() || at !== loads.current) return false;
      setData(next);
      setError("");
      return true;
    } catch (e) {
      if (current() && at === loads.current) setError(errorText(e));
      return false;
    }
  };
  useEffect(() => { void load(true); }, [manager]);
  const openPurpose = async (p: ModelPurpose) => {
    const at = ++loads.current;
    invalidateInFlightGets("/model-config/purposes");
    setError("");
    if (!current()) return;
    try {
      // A model save or another device may have advanced the revision since the catalog row was drawn.
      const [latest, latestParent] = await Promise.all([
        modelPurpose(p.id, manager),
        p.parent ? modelPurpose(p.parent, manager) : Promise.resolve(undefined),
      ]);
      if (!current() || at !== loads.current) return;
      const replacements = new Map([[latest.purpose.id, latest.purpose], ...(latestParent ? [[latestParent.purpose.id, latestParent.purpose] as const] : [])]);
      setData((previous) => previous ? {
        purposes: previous.purposes.map((item) => replacements.get(item.id) ?? item),
        providers: latest.providers,
      } : { purposes: [latest.purpose], providers: latest.providers });
      setOpenId(p.id);
    } catch (e) {
      if (current() && at === loads.current) setError(errorText(e));
    }
  };
  const purposes = data?.purposes ?? [];
  const editable = purposes.filter((p) => p.kind === "launcher" && supportsField(p, "permission_mode"));
  const selected = editable.find((p) => p.id === openId);

  return (
    <div data-testid="safety-approvals" className="mb-5">
      <Group title={t("settings-modelconfiguration.safety_approvals_title")} footer={t("settings-modelconfiguration.safety_approvals_hint")} anchor="safety-approvals">
        {!data && !error && <Loading />}
        {error && (
          <div className="px-4 py-3">
            <p role="alert" className="mb-2 text-label text-red">{error}</p>
            <Button tone="secondary" size="sm" onClick={() => void load(true)}>{t("settings-modelconfiguration.retry")}</Button>
          </div>
        )}
        {data && editable.length === 0 && (
          <p className="px-4 py-3 text-label text-ink-3">{t("settings-modelconfiguration.safety_approvals_empty")}</p>
        )}
        {editable.map((p) => {
          const current = permissionModeInEffect(p);
          return (
            <div key={p.id} data-safety-purpose={p.id}>
              <Row label={p.id === "agent.new" ? t("newagent.title") : p.name} onClick={() => void openPurpose(p)} wrapValue>
                <span data-safety-current-mode>{current ? modeTitle(current) : t("settings-modelconfiguration.follow_default")}</span>
              </Row>
            </div>
          );
        })}
      </Group>
      {selected && data && (
        <SafetyPurposeEditor
          key={selected.id}
          manager={manager}
          purpose={selected}
          purposes={purposes}
          providers={data.providers}
          onChanged={() => { if (current()) void load(true); }}
          isCurrent={current}
          onClose={() => setOpenId(null)}
        />
      )}
    </div>
  );
}

function SafetyPurposeEditor({ manager, purpose: p, purposes, providers, onChanged, isCurrent, onClose }: {
  manager?: string;
  purpose: ModelPurpose;
  purposes: ModelPurpose[];
  providers: ModelProvider[];
  onChanged: () => void;
  isCurrent: () => boolean;
  onClose: () => void;
}) {
  const [draft, setDraft] = useState(() => {
    const saved = p.override?.permission_mode ?? "";
    return p.id === "inbox.agent" && saved === "plan" ? "" : saved;
  });
  const [busy, setBusy] = useState(false);
  const [openedRevision] = useState(p.revision);
  const [error, setError] = useState("");
  const [conflict, setConflict] = useState(false);
  const chosen = providers.find((provider) => provider.id === p.effective?.provider);
  const chosenAgent = providerAgent(chosen, p.effective?.provider);
  const modes = permissionModesForSafety(p, chosen, chosenAgent).filter((mode) => p.id !== "inbox.agent" || mode.id !== "plan");
  const parent = purposes.find((candidate) => candidate.id === p.parent);
  const inherited = p.id === "inbox.agent"
    ? "default"
    : !p.override?.provider || p.override.provider === parent?.effective?.provider
      ? parent?.effective?.permission_mode
      : undefined;
  const canSave = modes.length > 0 || Boolean(p.override?.permission_mode);

  const save = async () => {
    if (busy || !canSave) return;
    setBusy(true);
    setError("");
    try {
      await saveModelPurpose(p, { revision: openedRevision, permission_mode: draft.trim() || null }, manager);
      if (!isCurrent()) return;
      toast(t("settings-modelconfiguration.safety_approvals_saved"), "ok");
      onChanged();
      onClose();
    } catch (e) {
      const changed = e instanceof ApiError && e.status === 409;
      setConflict(changed);
      setError(changed ? t("settings-modelconfiguration.conflict") : errorText(e));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog open onClose={() => { if (!busy) onClose(); }} width={480} title={p.name} footer={<>
      <Button tone="quiet" disabled={busy} onClick={onClose}>{t("common.cancel")}</Button>
      <span className="flex-1" />
      <Button tone="primary" busy={busy} disabled={!canSave} onClick={() => void save()}>{t("common.save")}</Button>
    </>}>
      <label className="block">
        <span className="mb-1 block text-label font-medium text-ink-2">{t("settings-modelconfiguration.permission_mode")}</span>
        <select
          data-permission-mode-select
          aria-label={t("settings-modelconfiguration.permission_mode")}
          className="h-9 w-full rounded-control bg-field px-3 text-meta text-ink shadow-inset-field outline-none focus:shadow-[inset_0_0_0_1px_var(--accent)] disabled:opacity-60"
          value={draft}
          disabled={busy}
          onChange={(event) => { setDraft(event.target.value); setConflict(false); }}
        >
          <option value="">{inherited ? t("settings-modelconfiguration.permission_mode_inherit", { mode: modeTitle(inherited) }) : t("settings-modelconfiguration.follow_default")}</option>
          {draft && !modes.some((mode) => mode.id === draft) && <option value={draft}>{modeTitle(draft)}</option>}
          {modes.map((mode) => <option key={mode.id} value={mode.id}>{mode.title}</option>)}
        </select>
        <span className={`mt-1 block text-submeta ${draft === BYPASS_MODE ? "text-red" : "text-ink-3"}`}>
          {draft === BYPASS_MODE
            ? BYPASS_WARNING
            : modes.find((mode) => mode.id === draft)?.detail ?? t(p.id === "inbox.agent" ? "settings-modelconfiguration.permission_mode_hint_inbox" : "settings-modelconfiguration.permission_mode_hint")}
        </span>
      </label>
      {error && <p role="alert" className="mt-3 text-label text-red">{error}</p>}
      {conflict && <p className="mt-2 text-submeta text-ink-3">{t("settings-modelconfiguration.safety_approvals_conflict")}</p>}
    </Dialog>
  );
}

import { useCallback, useEffect, useRef, useState } from "react";
import { t } from "../../../i18n";
import { ApiError, errorText } from "../../../lib/api";
import { extRoot } from "../../../lib/extension-api";
import { readIntegrationDetail, readIntegrationsCatalog, supportsIntegrationsProjection } from "../../../lib/integrations-projection";
import type { IntegrationCatalog, IntegrationKind } from "../../../lib/integrations-projection-wire";
import { BUILTIN_MANAGER } from "../../../lib/manager-choice";
import { setRoster, useRoster, type ManagerList } from "../../../lib/managers";
import { currentScopedAssistantRoster, ownedAssistant, verifyScopedAssistantRoster, type ScopedAssistantClient } from "../../../lib/scoped-assistant-api";
import { useScopedAssistant } from "./useScopedAssistant";

type Decision = { mode: "pending" | "projection" | "legacy" } | { mode: "error"; error: string };

const unavailable = () => t("settings-integrations.projection_temporarily_unavailable");
const readError = (error: unknown) => error instanceof ApiError && error.status === 503 &&
  (error.code === "assistant_offline" || typeof error.body.error !== "string") ? unavailable() : errorText(error);

/** An unknown roster waits for negotiation. Only a confirmed absence selects the legacy catalog. */
export function useIntegrationProjectionMode(manager: string) {
  const observed = useRoster();
  const verifiedRoster = useRef<ManagerList | null>(null);
  const roster = currentScopedAssistantRoster() ?? (observed === verifiedRoster.current ? observed : null);
  const [decision, setDecision] = useState<Decision>({ mode: "pending" });
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    const decide = (checked: ManagerList | null) => {
      const target = checked?.managers.find(({ id }) => id === manager);
      if (checked ? !target : manager !== BUILTIN_MANAGER) {
        setDecision({ mode: "error", error: t("settings-managers.err_gone") });
      } else if (target?.online === false) {
        // The roster only advertises a connected assistant's capabilities. Keep a known projection.
        setDecision((previous) => previous.mode === "projection" ? previous : { mode: "error", error: unavailable() });
      } else {
        setDecision({ mode: supportsIntegrationsProjection(checked, manager) ? "projection" : "legacy" });
      }
    };
    if (roster && roster.managers.find(({ id }) => id === manager)?.online !== false) {
      decide(roster);
      return;
    }
    let active = true;
    void verifyScopedAssistantRoster().then(
      (checked) => {
        if (!active) return;
        const wasOffline = observed?.managers.some((target) => target.id === manager && target.online === false);
        if (checked && (!observed || wasOffline && checked.managers.some((target) => target.id === manager && target.online))) {
          verifiedRoster.current = checked;
          setRoster(checked);
        }
        decide(checked);
      },
      (error: unknown) => {
        if (active) setDecision((previous) => previous.mode === "projection" ? previous : { mode: "error", error: readError(error) });
      },
    );
    return () => { active = false; };
  }, [roster, observed, manager, attempt]);

  return {
    ...decision,
    retry: () => {
      setDecision({ mode: "pending" });
      setAttempt((n) => n + 1);
    },
  };
}

type ProjectionRead<T> = { key: string; routing: string; attempt: number; value?: T; error?: string };

function useProjectionRead<T>(
  manager: string, kind: string, id: string, read?: (client: ScopedAssistantClient, fresh: boolean) => Promise<T>,
  keepWhileUnavailable?: (value: T) => boolean,
) {
  const { client, routing } = useScopedAssistant(ownedAssistant(manager), kind, id);
  const [attempt, setAttempt] = useState(0);
  const readAttempt = useRef(0);
  const [snapshot, setSnapshot] = useState<ProjectionRead<T>>();
  const refresh = useCallback(() => setAttempt((n) => n + 1), []);

  useEffect(() => {
    if (!read) {
      setSnapshot(undefined);
      return;
    }
    let active = true;
    const request = { key: client.key, routing, attempt };
    const fresh = readAttempt.current !== attempt;
    readAttempt.current = attempt;
    void read(client, fresh).then(
      (value) => { if (active) setSnapshot({ ...request, value }); },
      (error: unknown) => {
        if (active) setSnapshot((previous) => ({
          ...request, value: previous?.key === request.key ? previous.value : undefined, error: readError(error),
        }));
      },
    );
    return () => { active = false; };
  }, [client, routing, read, attempt]);

  const current = read && snapshot?.key === client.key ? snapshot : undefined;
  const loading = !!read && (!current || current.routing !== routing || current.attempt !== attempt);
  const value = current?.value;
  const visible = value !== undefined && (loading || current?.error) && keepWhileUnavailable && !keepWhileUnavailable(value)
    ? undefined : value;
  return { value: visible, error: !loading || visible !== undefined ? current?.error : undefined, loading, refresh };
}

const catalogHasRows = (value: IntegrationCatalog) => value.items.some((item) => item.availability.state !== "module_off");

export function useIntegrationCatalogProjection(manager: string, enabled: boolean) {
  return useProjectionRead(manager, "integrations", "", enabled ? readIntegrationsCatalog : undefined, catalogHasRows);
}

export function useIntegrationDetailProjection(manager: string, resource: { kind: IntegrationKind; id: string } | null) {
  const kind = resource?.kind;
  const id = resource?.id ?? "";
  const read = useCallback((client: ScopedAssistantClient, fresh: boolean) => readIntegrationDetail(client, kind!, id, fresh), [kind, id]);
  return useProjectionRead(manager, kind ?? "", id, resource ? read : undefined);
}

export function useProjectedMarkets(manager: string, enabled: boolean) {
  const root = extRoot();
  const read = useCallback(async (client: ScopedAssistantClient, fresh: boolean) => {
    const result = await client.read<{ markets?: unknown[] }>(`${root}/-/markets`, { fresh });
    return Array.isArray(result.markets) && result.markets.length > 0;
  }, [root]);
  return useProjectionRead(manager, "extension-markets", "", enabled ? read : undefined);
}

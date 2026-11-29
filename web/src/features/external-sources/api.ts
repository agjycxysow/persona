// Wire types for the external source bindings and policies endpoints.
import { ApiError, enc } from "../../lib/api";
import type { LeaderInfo } from "../../lib/direction-names";
import { bindScopedAssistant, ownedAssistant } from "../../lib/scoped-assistant-api";

export interface ExternalNode {
  kind: string;
  id: string;
}

export interface ExternalRef {
  provider: string;
  channel?: string;
  container?: ExternalNode;
  item?: ExternalNode;
}

export type TargetKind = "direction" | "todo";
export type ExternalTargetStatus = "open" | "completed" | "cancelled";
export type ForwardMode = "off" | "realtime" | "digest" | "on_demand";
export type ActionRole = "owner" | "fyi";
export type NewItemPolicy = "ask_owner" | "auto_todo";
export type PreFilterField = "keywords" | "mentions" | "senders";
export type PreFilter = Partial<Record<PreFilterField, string[]>>;

export interface ExternalPolicy {
  mode?: ForwardMode;
  digest_interval_minutes?: number;
  action_role?: ActionRole;
  new_item_policy?: NewItemPolicy;
  pre_filter?: PreFilter;
}

export interface ExternalTarget {
  target_kind: TargetKind;
  target_id: string;
}

export interface BindingInput extends ExternalTarget {
  external_ref: ExternalRef;
  policy: ExternalPolicy;
}

export interface ExternalBinding extends BindingInput {
  id: string;
}

export type BindingMatch = ExternalTarget & {
  external_ref: ExternalRef;
  target_title?: string;
  target_done?: boolean;
  target_status?: ExternalTargetStatus;
} & (
  | { source: "explicit"; binding_id: string }
  | { source: "repository_link"; repository_role: "delivery" | "reference" }
);

export interface ExternalBindingSummary {
  bindings: BindingMatch[];
  omitted_done_count?: number;
  total_count?: number;
  done_only_supported?: boolean;
}

export interface NormalizedBindingSummary {
  bindings: BindingMatch[];
  omittedDoneCount: number;
  totalCount: number;
  hasServerCounts: boolean;
  doneOnlySupported: boolean;
}

type LookupMatch = BindingMatch | (ExternalTarget & { external_ref: ExternalRef; source: "lark_topic" });

export type PolicySource = "default" | "channel" | "container" | "item" | "binding";
export interface PolicyOrigin {
  source: PolicySource;
  external_ref?: ExternalRef;
  binding_id?: string;
}

export interface PolicyBaseline {
  policy: ExternalPolicy;
  provenance: Partial<Record<keyof ExternalPolicy, PolicyOrigin>>;
}

export interface EffectivePolicy extends PolicyBaseline {
  external_ref: ExternalRef;
}

interface ScopedPolicy {
  external_ref: ExternalRef;
  policy: ExternalPolicy;
}

const BINDINGS = "/assistant/external-source-bindings";
const POLICIES = "/assistant/external-source-policies";

function externalClient(manager: string, family: "bindings" | "policies" | "directions") {
  return bindScopedAssistant(ownedAssistant(manager), { kind: "external-sources", id: family });
}

function withQuery(path: string, params: Record<string, string | undefined>) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value !== undefined) query.set(key, value);
  }
  return query.size ? `${path}?${query}` : path;
}

export function isExternalSourcesUnsupported(error: unknown): boolean {
  return error instanceof ApiError && error.status === 404 &&
    (!error.isJson || !error.code || error.code === "not_found");
}

export function listExternalBindings(
  manager: string,
  filter: Partial<ExternalTarget & { provider: string; external_ref: ExternalRef }>,
  signal?: AbortSignal,
) {
  const client = externalClient(manager, "bindings");
  return client.read<{ bindings: ExternalBinding[] }>(withQuery(BINDINGS, {
    ...filter, external_ref: filter.external_ref ? JSON.stringify(filter.external_ref) : undefined,
  }), { signal });
}

export function saveExternalBinding(manager: string, input: BindingInput, id?: string) {
  const client = externalClient(manager, "bindings");
  return client.request<ExternalBinding>(id ? `${BINDINGS}/${enc(id)}` : BINDINGS, {
    method: id ? "PUT" : "POST", json: input,
  });
}

export function deleteExternalBinding(manager: string, id: string) {
  const client = externalClient(manager, "bindings");
  return client.request<void>(`${BINDINGS}/${enc(id)}`, { method: "DELETE" });
}

export function lookupExternalBindings(manager: string, ref: ExternalRef, signal?: AbortSignal) {
  const client = externalClient(manager, "bindings");
  return client.read<{ path: ExternalRef[]; matches: LookupMatch[] }>(
    withQuery(`${BINDINGS}/lookup`, { external_ref: JSON.stringify(ref) }),
    { signal },
  );
}

function summaryRepoKey(binding: BindingMatch): string {
  const { external_ref: ref, target_kind: kind, target_id: id } = binding;
  return JSON.stringify([
    ref.provider,
    ref.channel ?? "",
    ref.container?.kind ?? "",
    ref.container?.id ?? "",
    ref.item?.kind ?? "",
    ref.item?.id ?? "",
    kind,
    id,
  ]);
}

export function externalBindingSummaryKey(binding: BindingMatch): string {
  return binding.source === "explicit" ? `explicit:${binding.binding_id}` : `repo:${summaryRepoKey(binding)}`;
}

export function externalTargetStatus(binding: BindingMatch): ExternalTargetStatus | "unknown" | undefined {
  switch (binding.target_status) {
    case "open":
    case "completed":
    case "cancelled": return binding.target_status;
    case undefined: return binding.target_done ? "completed" : undefined;
    default: return "unknown";
  }
}

/**
 * Deduplicates repository-link projections for the same `(external_ref, target_kind, target_id)` (preferring
 * `delivery` over `reference`, keeping distinct targets and explicit bindings separate) and normalizes optional
 * summary counters so older hubs without the new fields degrade cleanly.
 */
export function normalizeExternalBindingSummary(raw?: ExternalBindingSummary): NormalizedBindingSummary {
  const rawBindings = Array.isArray(raw?.bindings) ? raw.bindings : [];
  const bindings: BindingMatch[] = [];
  const seenExplicit = new Set<string>();
  const repoIndex = new Map<string, number>();

  for (const binding of rawBindings) {
    if (binding.source === "explicit") {
      if (seenExplicit.has(binding.binding_id)) continue;
      seenExplicit.add(binding.binding_id);
      bindings.push(binding);
      continue;
    }
    const key = summaryRepoKey(binding);
    const existingIndex = repoIndex.get(key);
    if (existingIndex === undefined) {
      repoIndex.set(key, bindings.length);
      bindings.push(binding);
      continue;
    }
    const existing = bindings[existingIndex];
    if (existing.source === "repository_link" && existing.repository_role !== "delivery" && binding.repository_role === "delivery") {
      bindings[existingIndex] = {
        ...binding,
        target_title: binding.target_title?.trim() ? binding.target_title : existing.target_title,
        target_done: binding.target_done ?? existing.target_done,
        target_status: binding.target_status ?? existing.target_status,
      };
    }
  }

  const omittedDoneCount = typeof raw?.omitted_done_count === "number" && Number.isFinite(raw.omitted_done_count) && raw.omitted_done_count > 0
    ? Math.floor(raw.omitted_done_count)
    : 0;
  const serverTotal = typeof raw?.total_count === "number" && Number.isFinite(raw.total_count) && raw.total_count >= 0
    ? Math.floor(raw.total_count)
    : undefined;
  const hasServerCounts = serverTotal !== undefined || raw?.omitted_done_count !== undefined;
  const totalCount = serverTotal !== undefined && bindings.length === rawBindings.length ? serverTotal : bindings.length;

  return { bindings, omittedDoneCount, totalCount, hasServerCounts, doneOnlySupported: raw?.done_only_supported === true };
}

export function externalBindingSummary(
  manager: string,
  provider?: string,
  channel?: string,
  signal?: AbortSignal,
  range: "active" | "all" | "finished" = "active",
) {
  const client = externalClient(manager, "bindings");
  return client.read<ExternalBindingSummary>(withQuery(`${BINDINGS}/summary`, {
    provider,
    channel,
    include_done: range === "all" ? "true" : undefined,
    done_only: range === "finished" ? "true" : undefined,
  }), { signal });
}

/** Fetch finished work on demand. Older summary routes only offer their combined list. */
export async function externalFinishedBindingSummary(
  manager: string, provider?: string, channel?: string, signal?: AbortSignal, doneOnlySupported = true,
) {
  if (doneOnlySupported) {
    const finished = await externalBindingSummary(manager, provider, channel, signal, "finished");
    if (finished.done_only_supported === true) return normalizeExternalBindingSummary(finished);
  }
  const summary = normalizeExternalBindingSummary(await externalBindingSummary(manager, provider, channel, signal, "all"));
  const bindings = summary.bindings.filter((binding) => {
    const status = externalTargetStatus(binding);
    return status === "completed" || status === "cancelled";
  });
  return { ...summary, bindings, totalCount: bindings.length };
}

export function readExternalPolicy(manager: string, ref: ExternalRef, signal?: AbortSignal) {
  const client = externalClient(manager, "policies");
  return client.read<ScopedPolicy>(withQuery(POLICIES, { external_ref: JSON.stringify(ref) }), { signal });
}

export function saveExternalPolicy(manager: string, ref: ExternalRef, policy: ExternalPolicy) {
  const client = externalClient(manager, "policies");
  return client.request<ScopedPolicy>(withQuery(POLICIES, { external_ref: JSON.stringify(ref) }), {
    method: "PUT", json: policy,
  });
}

export function effectiveExternalPolicy(manager: string, ref: ExternalRef, signal?: AbortSignal, bindingId?: string) {
  const client = externalClient(manager, "policies");
  return client.read<EffectivePolicy>(withQuery(`${POLICIES}/effective`, {
    external_ref: JSON.stringify(ref), binding_id: bindingId,
  }), { signal });
}

export async function readExternalDirections(manager: string, signal?: AbortSignal) {
  const client = externalClient(manager, "directions");
  const result = await client.read<{ leaders: LeaderInfo[] }>("/assistant/leaders", { signal });
  return result.leaders ?? [];
}

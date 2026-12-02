// Peer entity links and resource entities client (docs/assistant/execution-pools.md):
// reads and writes core peer entity resources (`resource:*`) and graph links (`session:*`, `resource:*`, `ext:*`).
import { api, enc } from "./api";

export type ResourceEntityKind = "pr" | "issue" | "doc" | "branch" | "commit" | "link" | "note";
/** Where the resource stands in its own system; the hub refuses any other value (proto.ResourceEntityStatus). */
export type ResourceEntityStatus = "open" | "draft" | "merged" | "closed" | "done";
export type EntityLinkRelation = "parent" | "produced" | "references" | "fixes" | "continues" | "relates";

export interface ResourceEntity {
  id: string;
  kind: ResourceEntityKind;
  uri?: string;
  title: string;
  status?: ResourceEntityStatus;
  summary?: string;
  updated?: string;
}

export interface EntityLink {
  id: string;
  from: string;
  to: string;
  relation: EntityLinkRelation;
  note?: string;
  created?: string;
  updated?: string;
}

export interface EntityLinkInput {
  id?: string;
  peer: string;
  direction?: "to" | "from";
  relation?: EntityLinkRelation;
  note?: string;
}

export interface EntityResourcesView {
  revision: number;
  resources: ResourceEntity[];
}

export interface EntityLinksView {
  revision: number;
  links: EntityLink[];
  resources: ResourceEntity[];
}

export const entityResources = (params?: { kind?: string; uri?: string; q?: string }) => {
  const sp = new URLSearchParams();
  if (params?.kind) sp.set("kind", params.kind);
  if (params?.uri) sp.set("uri", params.uri);
  if (params?.q) sp.set("q", params.q);
  const qs = sp.toString();
  return api<EntityResourcesView>(`/entities/resources${qs ? `?${qs}` : ""}`);
};

export const saveEntityResource = (r: ResourceEntity) =>
  api<{ ok: boolean; resource: ResourceEntity; revision: number }>(`/entities/resources/${enc(r.id)}`, {
    method: "PUT",
    json: r,
  });

export const deleteEntityResource = (id: string) =>
  api<{ ok: boolean; revision: number }>(`/entities/resources/${enc(id)}`, { method: "DELETE" });

export const entityLinks = (params?: { node?: string; from?: string; to?: string; relation?: string }) => {
  const sp = new URLSearchParams();
  if (params?.node) sp.set("node", params.node);
  if (params?.from) sp.set("from", params.from);
  if (params?.to) sp.set("to", params.to);
  if (params?.relation) sp.set("relation", params.relation);
  const qs = sp.toString();
  return api<EntityLinksView>(`/entities/links${qs ? `?${qs}` : ""}`);
};

export const saveEntityLink = (l: EntityLink) =>
  api<{ ok: boolean; link: EntityLink; revision: number }>(`/entities/links/${enc(l.id)}`, {
    method: "PUT",
    json: l,
  });

export const deleteEntityLink = (id: string) =>
  api<{ ok: boolean; revision: number }>(`/entities/links/${enc(id)}`, { method: "DELETE" });

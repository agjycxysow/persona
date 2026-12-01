import { useSyncExternalStore } from "react";
import { credentialOwner, onCredentialChange } from "./api";
import { onManagerChoice } from "./manager-choice";

export const SPACE_CLOSE_FEATURE = "agent_session_archive_close";

export interface SpaceCloseTarget {
  machineId: string;
  manager: string;
  name: string;
  groupId?: string;
  workspace?: { id: string; kind: string };
}

export interface SpaceCloseRequest {
  target: SpaceCloseTarget;
  scope: number;
}

let scope = 0;
let request: SpaceCloseRequest | null = null;
const listeners = new Set<() => void>();
const subscribe = (listener: () => void) => {
  listeners.add(listener);
  return () => { listeners.delete(listener); };
};
const snapshot = () => request;
const notify = () => listeners.forEach((listener) => listener());

export function spaceCloseScope(): number {
  credentialOwner();
  return scope;
}

export function openCloseSpace(target: SpaceCloseTarget, openedIn: number): void {
  if (openedIn !== spaceCloseScope() || request) return;
  request = { target, scope: openedIn };
  notify();
}

export function dismissCloseSpace(active: SpaceCloseRequest): void {
  if (request !== active) return;
  request = null;
  notify();
}

export function useSpaceCloseRequest() {
  return useSyncExternalStore(subscribe, snapshot, snapshot);
}

function retireScope() {
  scope++;
  if (request) dismissCloseSpace(request);
}
onCredentialChange(retireScope);
onManagerChoice(retireScope);

// Refresh now (docs/server/usage-windows.md "Refresh now"): POST /api/v1/usage/windows/refresh. Only the usage dialog
// asks for it, so it stays off the first screen (FIRST_SCREEN_BUDGET); the shared store (lib/usage-windows.ts) takes
// the answer's accounts and pauses its poll while the request is out.
import { api, credentialOwner } from "./api";
import { startUsageRefresh, type UsageRefresh } from "./usage-windows";

type ReceiveUsage = (result: UsageRefresh) => void;
let manual: { owner: string; request: Promise<void>; receivers: Set<ReceiveUsage>; current: () => boolean } | undefined;

/** One request for every caller while it is out. `receive` gets the whole answer (details included) before the shared
 *  store, which takes only `accounts`, tells its subscribers. Rejects when the refresh failed (the store keeps what it
 *  had), and with an AbortError when a newer request or another credential superseded it. */
export function refreshUsageWindows(receive: ReceiveUsage): Promise<void> {
  const owner = credentialOwner();
  if (manual?.owner === owner && manual.current()) {
    manual.receivers.add(receive);
    return manual.request;
  }
  const receivers = new Set([receive]);
  const { current, take, end } = startUsageRefresh(owner);
  const request = api<UsageRefresh>("/usage/windows/refresh", { method: "POST", cache: "no-store", timeout: 120_000 })
    .then((r) => {
      if (!current()) throw new DOMException("Superseded", "AbortError");
      for (const accept of receivers) accept(r);
      take(r);
    })
    .finally(() => {
      end();
      if (manual?.request === request) manual = undefined;
    });
  manual = { owner, request, receivers, current };
  return request;
}

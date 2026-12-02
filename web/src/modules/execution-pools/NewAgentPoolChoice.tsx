// New Agent's execution pool choice (docs/assistant/execution-pools.md, #19426):
// rendered inside New Agent's Advanced options slot when the execution-pools module is enabled and the hub has
// at least one node pool; Manual computer & model remains the default.
import { useEffect, useState } from "react";
import type { NewAgentSlotProps } from "../../core/module-host";
import { t } from "../../i18n";
import { executionPools, type ExecutionPoolView } from "./api";

export function NewAgentPoolChoice({ open, machineId, offer }: NewAgentSlotProps) {
  const [nodePools, setNodePools] = useState<ExecutionPoolView[]>([]);
  const [selectedPool, setSelectedPool] = useState("");

  useEffect(() => {
    if (!open) {
      setSelectedPool("");
      return;
    }
    let live = true;
    executionPools()
      .then((v) => {
        if (!live) return;
        setNodePools((v?.pools ?? []).filter((p) => (p.kind || "node") === "node"));
      })
      .catch(() => {
        if (live) setNodePools([]);
      });
    return () => {
      live = false;
    };
  }, [open]);

  useEffect(() => {
    if (!open || !selectedPool) {
      offer(undefined);
      return;
    }
    offer({ pool: selectedPool, stickyMachine: machineId || undefined, launcher: "" });
  }, [open, selectedPool, machineId, offer]);

  if (nodePools.length === 0) return null;

  return (
    <div>
      <div className="mb-1.5 text-xs font-medium text-ink-2">{t("execution-pools.pool_new_agent_label")}</div>
      <select
        aria-label={t("execution-pools.pool_new_agent_label")}
        data-testid="new-agent-execution-pool"
        value={selectedPool}
        onChange={(e) => setSelectedPool(e.target.value)}
        className="h-9 w-full rounded-control bg-field px-3 text-meta text-ink shadow-inset-field outline-none focus:shadow-[inset_0_0_0_1px_var(--accent)]"
      >
        <option value="">{t("execution-pools.pool_new_agent_manual")}</option>
        {nodePools.map((p) => (
          <option key={p.id} value={p.id}>
            {p.name || p.id} ({p.ready_machines.length > 0 ? t("execution-pools.pool_short_ready", { count: p.ready_machines.length }) : t("execution-pools.pool_short_auto")})
          </option>
        ))}
      </select>
    </div>
  );
}

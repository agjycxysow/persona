import { supervisorHoldsCard } from './InteractionDecision';
import type { CoreAgentListProjection } from '../core/AgentListProjection';
import type { AgentDecisionSnapshot } from './AgentDecisionQueue';
import type { ClientModel } from './ClientModel';
import { ResourceRow, Wire } from './Wire';

export const projectQuickFilters: string[] = ['all','needsYou','unread','working','backgroundWaiting','feishu','terminal'];
export const projectQuickLabels: Record<string,string> = { 'all':'all', 'needsYou':'needs_you', 'unread':'agent_group_done',
  'working':'working', 'backgroundWaiting':'agent_group_background', 'feishu':'agent_source_lark_group', 'terminal':'terminal' };

export class ProjectSearchResult {
  counts: Record<string,Object> = {};
  rows: Set<string> = new Set();
}

function identity(group:string, manager:string, machine:string, session:string):string {
  return JSON.stringify([group,manager,machine,session]);
}

/** The repository outline admits only real rows. Its Needs you count is the core's: the matching sessions whose
 * five-phase view is `counted` (`Session.view`, else the core's fallback), plus one entry per sessionless card, as in
 * AgentsNeedsYou.rows on iPhone. */
export function projectSearchResult(root:ClientModel, sessions:ResourceRow[], projection:CoreAgentListProjection,
  pending:AgentDecisionSnapshot[], machineFilter:string, quick:string, coreID:(row:ResourceRow) => string):ProjectSearchResult {
  const result = new ProjectSearchResult();
  const counts = projection.filter_counts;
  if (counts) for (const key of Object.keys(counts)) result.counts[key] = counts[key];
  const selected = new Set(projection.filtered || []);
  for (const row of sessions) {
    const data = row.data();
    if (Wire.bool(data,'assistant') || Wire.bool(data,'hidden_by_directory') || Wire.bool(data,'archived')) continue;
    if (selected.has(coreID(row))) result.rows.add(row.key());
  }
  const sessionless = new Set<string>();
  const visibleOwners = new Set(root.directoryOwners());
  for (const snapshot of pending) {
    const owner = snapshot.owner;
    if (!visibleOwners.has(owner) || !owner.owns(snapshot.generation,snapshot.scope)) continue;
    for (const outer of snapshot.records) {
      const inner = Wire.object(outer,'interaction');
      const field = (key:string):string => Wire.text(outer,key) || Wire.text(inner,key);
      const manager = field('manager') || field('manager_id') || owner.profile.manager, group = owner.profile.id;
      const machine = field('machine_id'), id = field('id') || field('interaction_id');
      if (!id || field('session_id') || manager !== owner.profile.manager ||
        (machineFilter && machineFilter !== JSON.stringify([group,manager,machine]))) continue;
      const status = field('status');
      if (status && status !== 'open' && status !== 'pending') continue;
      if (!supervisorHoldsCard(field('kind'),Wire.bool(Object.keys(inner).length ? inner : outer,'delegating'))) {
        sessionless.add(JSON.stringify([group,manager,id]));
      }
    }
  }
  result.counts['needsYou'] = Wire.number(projection.counts,'needsYou') + sessionless.size;
  return result;
}

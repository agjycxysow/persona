import { parseAgentPhase } from './AgentViewWire';
import type { AgentPhase, AgentView } from './AgentViewWire';
import { ResourceRow, Wire } from './Wire';

/**
 * Every Agent's five-phase view (`Session.view`, docs/protocol/agent-states.md "Five phases"). The manager computes
 * it; a session from an older manager gets the shared Rust core's fallback (`persona_core::state::legacy_views`, the
 * NAPI `coreProjectAgentViews`). HarmonyOS never derives a phase, a count or an order of its own.
 */
export class AgentViewCore {
  /** The core's fallback, `{sessions, interactions, mutes, quiet, alone}` in, `{views: [{id, view}]}` out. The app
   * sets it at startup and tests set the host helper. */
  static fallback: ((input: string) => string) | null = null;
}

/** A pending card as the fallback reads it. */
export class AgentViewCard {
  machine_id: string = '';
  session_id: string = '';
  id: string = '';
  kind: string = '';
  delegating: boolean = false;
}

const HOST_UNKNOWN: AgentView = { phase: 'idle', reason: { kind: 'host_unknown' }, rank: 41 };

/** The manager's view on a session row, when it sent one. */
export function sessionView(data: Record<string, Object>): AgentView | undefined {
  const view = Wire.object(data, 'view');
  const rank = view['rank'];
  if (!Wire.text(view, 'phase') || typeof rank !== 'number') return undefined;
  return view as Object as AgentView;
}

/** A session row's view from the manager, decoded once per row snapshot. */
export function rowView(row: ResourceRow): AgentView | undefined {
  const view = row.badgeFields().view;
  return view ? view as Object as AgentView : undefined;
}

/** The phase this app knows, or `idle` for one a newer manager added (it is then drawn by its rank only). */
export function viewPhase(view: AgentView): AgentPhase {
  const phase = parseAgentPhase(String(view.phase));
  return typeof phase === 'string' ? phase : 'idle';
}

export function viewReason(view: AgentView): string {
  return view.reason ? Wire.text(view.reason as Object as Record<string, Object>, 'kind') : '';
}

function rowKey(row: ResourceRow): string {
  return row.machine + '/' + (row.session || row.id);
}

/**
 * The views of one manager's session rows, in their order. `cards` are that manager's pending cards, or undefined
 * before they were read (each session then reads alone, by its own pending count). `muted` and `quiet` are the
 * owner's switches, which the manager's view already applies.
 */
export function agentViews(rows: ResourceRow[], cards: AgentViewCard[] | undefined,
  muted: (row: ResourceRow) => boolean, quiet: Set<string>): AgentView[] {
  const sent = rows.map((row: ResourceRow): AgentView | undefined => rowView(row));
  if (sent.every((view: AgentView | undefined): boolean => view !== undefined)) return sent as AgentView[];
  const fallback = AgentViewCore.fallback;
  if (!fallback) throw new Error('missing_agent_view_core');
  const sessions = rows.map((row: ResourceRow): Record<string, Object> => {
    const data = Wire.parse(row.raw);
    data['machine_id'] = row.machine; data['session_id'] = row.session || row.id;
    return data;
  });
  const mutes: Record<string, Object> = {
    'sessions': rows.filter((row: ResourceRow): boolean => muted(row)).map(rowKey)
  };
  const input: Record<string, Object> = {
    'sessions': sessions, 'interactions': cards || [], 'alone': cards === undefined, 'quiet': Array.from(quiet),
    'mutes': mutes
  };
  const result = JSON.parse(fallback(JSON.stringify(input))) as Record<string, Object>;
  const byId = new Map<string, AgentView>();
  for (const keyed of Wire.rows(result, 'views')) {
    const view = sessionView(keyed);
    if (view) byId.set(Wire.text(keyed, 'id'), view);
  }
  return rows.map((row: ResourceRow, index: number): AgentView => sent[index] || byId.get(rowKey(row)) || HOST_UNKNOWN);
}

const shownViews: WeakMap<ResourceRow, [string, AgentView]> = new WeakMap();

/** The view one row is drawn with: the manager's, else the core's fallback read from the row alone (a list without
 * that manager's cards), decoded once per row snapshot. */
export function displayView(row: ResourceRow): AgentView {
  const known = shownViews.get(row);
  if (known && known[0] === row.raw) return known[1];
  const view = rowView(row) || agentViews([row], undefined, (): boolean => false, new Set<string>())[0];
  shownViews.set(row, [row.raw, view]);
  return view;
}

/** The resource key of the words a row's state reads as. */
export function viewStatusKey(view: AgentView): string {
  const reason = viewReason(view);
  switch (viewPhase(view)) {
    case 'needs_you': return 'needs_you';
    case 'error': return 'phone_session_error';
    case 'working': return reason === 'background' ? 'phone_session_background_work' : 'working';
    case 'done': return reason === 'asks' ? 'agent_group_awaiting' : reason === 'just_finished' ? 'agent_group_just_finished' :
      'agent_group_unread';
    default: return reason === 'not_running' ? 'phone_session_not_running' : reason === 'host_unknown' ? 'unknown' :
      'agent_group_idle';
  }
}

/** Whether a row's state words show beside its place: it needs, failed, works or has news. */
export function viewIsActive(view: AgentView): boolean {
  return viewPhase(view) !== 'idle';
}

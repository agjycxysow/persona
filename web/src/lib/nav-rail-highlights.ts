// Pure highlight tier rules, visual geometry, >120 adaptive compression, category filtering,
// and local optimistic overlays for the experimental chat timeline highlights (#18813, #18867).
import { NAV_RAIL_METRICS as M } from "../ui/nav-rail-metrics";
import { lineItemIds } from "./chat-search";
import { positionalStar } from "./starred-rows";
import type { ChatLine } from "./turns";
import type { Interaction, Item } from "./types";
import type { NavRailTick } from "./nav-rail";

export const HIGHLIGHT_MARKS = [
  "needs_you",
  "error",
  "interrupted",
  "starred",
  "decision",
  "delivered",
] as const;

export type HighlightMark = (typeof HIGHLIGHT_MARKS)[number];

export const HIGHLIGHT_ORIGINS = [
  "supervision",
  "scheduled",
  "relay",
  "extension",
  "system",
] as const;

export type HighlightOrigin = (typeof HIGHLIGHT_ORIGINS)[number];

export type HighlightFilter =
  | "all"
  | "important"
  | "needs_you"
  | "error"
  | "starred"
  | "decision"
  | "delivered";

export type HighlightShape = "diamond" | "triangle" | "star" | "diamond-open" | "square";
export type HighlightTone = "orange" | "red" | "attention" | "green";

export interface HighlightTierSpec {
  width: number;
  height: number;
  opacity: number;
  shape: HighlightShape;
  tone: HighlightTone;
  pulse?: boolean;
}

/** Exact static visual dimensions and semantic tones per tier (design doc Section 3.1). */
export const HIGHLIGHT_TIER_STYLE: Record<HighlightMark, HighlightTierSpec> = {
  needs_you: { width: 16, height: 2.5, opacity: 1, shape: "diamond", tone: "orange", pulse: true },
  error: { width: 14, height: 2, opacity: 1, shape: "triangle", tone: "red" },
  interrupted: { width: 14, height: 2, opacity: 1, shape: "triangle", tone: "red" },
  starred: { width: 14, height: 2, opacity: 1, shape: "star", tone: "attention" },
  decision: { width: 11, height: 1.5, opacity: 0.72, shape: "diamond-open", tone: "orange" },
  delivered: { width: 11, height: 1.5, opacity: 1, shape: "square", tone: "green" },
};

export const NAV_RAIL_COMPRESS_THRESHOLD = 120;
export const NAV_RAIL_RECENT_KEEP = 8;

const MARK_RANK = new Map<string, number>(HIGHLIGHT_MARKS.map((m, i) => [m, i]));
const ORIGIN_SET = new Set<string>(HIGHLIGHT_ORIGINS);

/** Return known highlight marks deduplicated and sorted in strict P0–P4 priority order. */
export function normalizeHighlightMarks(marks?: readonly string[]): HighlightMark[] {
  if (!marks || marks.length === 0) return [];
  const seen = new Set<HighlightMark>();
  for (const raw of marks) {
    if (MARK_RANK.has(raw)) seen.add(raw as HighlightMark);
  }
  if (seen.size <= 1) return [...seen];
  return [...seen].sort((a, b) => (MARK_RANK.get(a) ?? 99) - (MARK_RANK.get(b) ?? 99));
}

export function primaryHighlightMark(marks?: readonly string[]): HighlightMark | null {
  let best: HighlightMark | null = null;
  let bestRank = Infinity;
  if (!marks) return null;
  for (const raw of marks) {
    const rank = MARK_RANK.get(raw);
    if (rank !== undefined && rank < bestRank) {
      bestRank = rank;
      best = raw as HighlightMark;
    }
  }
  return best;
}

/** P0/P1 primary marks keep a 3px amber right-edge dot when the turn is also starred (Section 3.2). */
export function hasHighlightStarOverlay(marks?: readonly string[]): boolean {
  const primary = primaryHighlightMark(marks);
  if (primary !== "needs_you" && primary !== "error" && primary !== "interrupted") return false;
  return Boolean(marks?.includes("starred"));
}

export function isImportantTick(tick: Pick<NavRailTick, "marks">): boolean {
  return primaryHighlightMark(tick.marks) !== null;
}

export function normalizeHighlightOrigin(origin?: string): HighlightOrigin | null {
  return origin && ORIGIN_SET.has(origin) ? (origin as HighlightOrigin) : null;
}

export function tickMatchesFilter(tick: Pick<NavRailTick, "marks">, filter: HighlightFilter): boolean {
  if (filter === "all") return true;
  const marks = normalizeHighlightMarks(tick.marks);
  if (filter === "important") return marks.length > 0;
  if (filter === "error") return marks.includes("error") || marks.includes("interrupted");
  return marks.includes(filter);
}

export interface HighlightCategoryCounts {
  all: number;
  important: number;
  needs_you: number;
  error: number;
  starred: number;
  decision: number;
  delivered: number;
}

/** Single-pass category counts computed directly from the active UserInputIndex ticks. */
export function countHighlightCategories(ticks: readonly Pick<NavRailTick, "marks">[]): HighlightCategoryCounts {
  const counts: HighlightCategoryCounts = {
    all: ticks.length,
    important: 0,
    needs_you: 0,
    error: 0,
    starred: 0,
    decision: 0,
    delivered: 0,
  };
  for (const tick of ticks) {
    const marks = normalizeHighlightMarks(tick.marks);
    if (marks.length === 0) continue;
    counts.important++;
    if (marks.includes("needs_you")) counts.needs_you++;
    if (marks.includes("error") || marks.includes("interrupted")) counts.error++;
    if (marks.includes("starred")) counts.starred++;
    if (marks.includes("decision")) counts.decision++;
    if (marks.includes("delivered")) counts.delivered++;
  }
  return counts;
}

export function mergeTickMarks(base?: readonly string[], add?: readonly HighlightMark[], remove?: readonly HighlightMark[]): HighlightMark[] | undefined {
  const set = new Set<HighlightMark>(normalizeHighlightMarks(base));
  if (add) for (const m of add) set.add(m);
  if (remove) for (const m of remove) set.delete(m);
  if (set.size === 0) return undefined;
  return [...set].sort((a, b) => (MARK_RANK.get(a) ?? 99) - (MARK_RANK.get(b) ?? 99));
}

export interface HighlightTickGeometry {
  state: "idle" | "hover" | "current" | "current-hover";
  primary: HighlightMark | null;
  width: number;
  height: number;
  opacity: number;
  dashed: boolean;
  starOverlay: boolean;
  showActiveBar: boolean;
}

/** Visual bar geometry when timeline_highlights is enabled: preserves semantic color/shape on current & hover. */
export function navRailHighlightGeometry(
  index: number,
  count: number,
  current: number | null,
  preview: number | null,
  tick: Pick<NavRailTick, "marks" | "origin">,
  follows?: boolean,
): HighlightTickGeometry {
  const primary = primaryHighlightMark(tick.marks);
  const spec = primary ? HIGHLIGHT_TIER_STYLE[primary] : null;
  const dashed = Boolean(tick.origin && spec);
  const baseWidth = spec
    ? (dashed ? Math.max(6, spec.width - 3) : spec.width)
    : (follows ? 4 : M.tickWidth);
  const baseHeight = spec ? spec.height : M.tickHeight;
  const baseOpacity = spec ? spec.opacity : (follows ? 0.38 : M.tailOpacity);
  const isCurrent = index === current;
  const isPreview = index === preview;
  const starOverlay = hasHighlightStarOverlay(tick.marks);

  if (preview === null) {
    if (isCurrent) {
      return {
        state: "current",
        primary,
        width: spec ? (dashed ? 15 : 18) : (follows ? 12 : M.currentWidth),
        height: spec ? Math.max(2.5, spec.height) : M.currentHeight,
        opacity: 1,
        dashed,
        starOverlay,
        showActiveBar: true,
      };
    }
    return {
      state: "idle",
      primary,
      width: baseWidth,
      height: baseHeight,
      opacity: baseOpacity,
      dashed,
      starOverlay,
      showActiveBar: false,
    };
  }

  const sigma = Math.min(M.spread, Math.max(M.minSpread, (count - 1) / 2));
  const distance = index - preview;
  const bell = Math.exp(-(distance * distance) / (2 * sigma * sigma));
  const targetPeak = isCurrent && isPreview
    ? M.currentHoverWidth
    : Math.max(M.hoverWidth, baseWidth + 6);
  const idleOrCurrentWidth = isCurrent ? (spec ? (dashed ? 15 : 18) : M.currentWidth) : baseWidth;
  const width = idleOrCurrentWidth + (targetPeak - idleOrCurrentWidth) * bell;
  const height = isCurrent
    ? (isPreview ? M.currentHoverHeight : Math.max(2.5, baseHeight))
    : isPreview
      ? Math.max(M.hoverHeight, baseHeight)
      : baseHeight;
  const opacity = isCurrent || isPreview
    ? 1
    : Math.min(1, baseOpacity + M.shoulderOpacity * bell);

  return {
    state: isCurrent ? (isPreview ? "current-hover" : "current") : isPreview ? "hover" : "idle",
    primary,
    width,
    height,
    opacity,
    dashed,
    starOverlay,
    showActiveBar: isCurrent,
  };
}

export type NavRailSlot =
  | { kind: "tick"; id: string; tick: NavRailTick; tickIndex: number }
  | {
    kind: "bucket";
    id: string;
    startIndex: number;
    endIndex: number;
    startOrdinal: number;
    endOrdinal: number;
    count: number;
    midIndex: number;
    midTick: NavRailTick;
  };

export interface NavRailSlotResult {
  slots: NavRailSlot[];
  compressed: boolean;
  compressible: boolean;
}

/** Two-tier LOD slot planner for >120 turns (Section 3.4): never crowds out P0–P4, active, or latest turns. */
export function buildNavRailSlots(
  ticks: readonly NavRailTick[],
  viewportHeight: number,
  activeId: string | null,
  expandedBuckets?: ReadonlySet<string>,
  forceAll = false,
): NavRailSlotResult {
  const n = ticks.length;
  const compressible = n > NAV_RAIL_COMPRESS_THRESHOLD && viewportHeight > 0 && n * M.minTickPitch > viewportHeight;
  if (!compressible || forceAll) {
    return {
      slots: ticks.map((tick, tickIndex) => ({ kind: "tick", id: tick.id, tick, tickIndex })),
      compressed: false,
      compressible,
    };
  }

  const kept = new Uint8Array(n);
  let keptCount = 0;
  const keep = (i: number) => {
    if (i >= 0 && i < n && !kept[i]) {
      kept[i] = 1;
      keptCount++;
    }
  };
  for (let i = 0; i < n; i++) {
    if (isImportantTick(ticks[i]) || ticks[i].id === activeId) keep(i);
  }
  for (let i = Math.max(0, n - NAV_RAIL_RECENT_KEEP); i < n; i++) keep(i);

  // Collect contiguous runs of ordinary (unkept) ticks.
  interface Run { start: number; end: number; len: number; key: string }
  const runs: Run[] = [];
  let totalOrdinary = 0;
  let i = 0;
  while (i < n) {
    if (kept[i]) { i++; continue; }
    const start = i;
    while (i < n && !kept[i]) i++;
    const end = i - 1;
    const key = `bucket:${ticks[start].seq ?? start}-${ticks[end].seq ?? end}`;
    if (expandedBuckets?.has(key)) {
      for (let j = start; j <= end; j++) keep(j);
      continue;
    }
    const len = end - start + 1;
    runs.push({ start, end, len, key });
    totalOrdinary += len;
  }

  const S = Math.max(1, Math.floor(viewportHeight / M.minTickPitch));
  const budget = Math.max(0, S - keptCount);

  // Determine how many slots each ordinary run receives.
  const runAlloc = new Map<number, number>();
  if (runs.length > 0) {
    if (budget <= runs.length) {
      // K >= S or tight budget: collapse each non-empty ordinary stretch into a single bucket dot.
      for (const run of runs) runAlloc.set(run.start, 1);
    } else {
      let assigned = 0;
      const allocs = runs.map((run) => {
        const share = Math.min(run.len, Math.max(1, Math.floor((budget * run.len) / totalOrdinary)));
        assigned += share;
        return share;
      });
      // Distribute any leftover slots to the largest still-compressed runs.
      let spare = budget - assigned;
      if (spare > 0) {
        const order = runs.map((run, idx) => ({ idx, rem: run.len - allocs[idx] })).filter((r) => r.rem > 0);
        order.sort((a, b) => b.rem - a.rem);
        for (let k = 0; k < order.length && spare > 0; k++) {
          const take = Math.min(order[k].rem, spare);
          allocs[order[k].idx] += take;
          spare -= take;
        }
      }
      for (let idx = 0; idx < runs.length; idx++) runAlloc.set(runs[idx].start, allocs[idx]);
    }
  }

  const slots: NavRailSlot[] = [];
  let idx = 0;
  while (idx < n) {
    if (kept[idx]) {
      slots.push({ kind: "tick", id: ticks[idx].id, tick: ticks[idx], tickIndex: idx });
      idx++;
      continue;
    }
    const runStart = idx;
    while (idx < n && !kept[idx]) idx++;
    const runEnd = idx - 1;
    const runLen = runEnd - runStart + 1;
    const alloc = runAlloc.get(runStart) ?? 1;
    if (alloc >= runLen) {
      for (let j = runStart; j <= runEnd; j++) {
        slots.push({ kind: "tick", id: ticks[j].id, tick: ticks[j], tickIndex: j });
      }
      continue;
    }
    const runKey = `bucket:${ticks[runStart].seq ?? runStart}-${ticks[runEnd].seq ?? runEnd}`;
    for (let b = 0; b < alloc; b++) {
      const bStart = runStart + Math.floor((b * runLen) / alloc);
      const bEnd = runStart + Math.floor(((b + 1) * runLen) / alloc) - 1;
      const midIndex = Math.floor((bStart + bEnd) / 2);
      const startOrd = ticks[bStart].ordinal ?? bStart + 1;
      const endOrd = ticks[bEnd].ordinal ?? bEnd + 1;
      slots.push({
        kind: "bucket",
        id: alloc === 1 ? runKey : `${runKey}:${b}`,
        startIndex: bStart,
        endIndex: bEnd,
        startOrdinal: startOrd,
        endOrdinal: endOrd,
        count: bEnd - bStart + 1,
        midIndex,
        midTick: ticks[midIndex],
      });
    }
  }

  return { slots, compressed: slots.length < n, compressible };
}

export interface SlotOverflowInfo {
  aboveCount: number;
  belowCount: number;
  nearestAboveId: string | null;
  nearestBelowId: string | null;
}

/** Count off-screen important ticks above and below the mounted window for quick overflow jump pills. */
export function computeSlotOverflow(slots: readonly NavRailSlot[], visibleStart: number, visibleEnd: number): SlotOverflowInfo {
  let aboveCount = 0;
  let nearestAboveId: string | null = null;
  for (let i = 0; i < Math.min(visibleStart, slots.length); i++) {
    const slot = slots[i];
    if (slot.kind === "tick" && isImportantTick(slot.tick)) {
      aboveCount++;
      nearestAboveId = slot.tick.id; // closest to top of viewport
    }
  }
  let belowCount = 0;
  let nearestBelowId: string | null = null;
  for (let i = Math.max(0, visibleEnd); i < slots.length; i++) {
    const slot = slots[i];
    if (slot.kind === "tick" && isImportantTick(slot.tick)) {
      if (nearestBelowId === null) nearestBelowId = slot.tick.id; // closest to bottom of viewport
      belowCount++;
    }
  }
  return { aboveCount, belowCount, nearestAboveId, nearestBelowId };
}

/** Find the previous or next important tick relative to `fromIndex` (clamping cleanly without wrapping unexpectedly). */
export function findAdjacentImportant(
  ticks: readonly NavRailTick[],
  fromIndex: number,
  direction: -1 | 1,
  filter: HighlightFilter = "important",
): { tick: NavRailTick; index: number } | null {
  const effective: HighlightFilter = filter === "all" ? "important" : filter;
  if (ticks.length === 0) return null;
  const start = fromIndex < 0
    ? (direction > 0 ? 0 : ticks.length - 1)
    : fromIndex + direction;
  for (let i = start; i >= 0 && i < ticks.length; i += direction) {
    if (tickMatchesFilter(ticks[i], effective)) {
      return { tick: ticks[i], index: i };
    }
  }
  return null;
}

const LIVE_NEEDS_YOU_KINDS = new Set(["question", "plan", "permission", "screen", "elicitation"]);

/**
 * Overlay local client starred rows (including optimistic adds/removes on loaded turns, covering cold Agent sessions)
 * and live non-folded pending interactions onto the tick list for immediate local-first feedback.
 */
export function overlayLocalHighlights(
  ticks: readonly NavRailTick[],
  lines: readonly ChatLine[],
  items: readonly Item[],
  mid: string,
  sid: string,
  starredRows: ReadonlyMap<string, { id?: string; pending?: "add" | "remove" }>,
  interactions: readonly Interaction[],
): NavRailTick[] {
  if (ticks.length === 0) return ticks as NavRailTick[];

  // 1. Parse session-local starred item IDs and fingerprints.
  const starredAdded = new Map<string, string>(); // item_id -> proof fingerprint (or "")
  const starredRemoved = new Set<string>();
  for (const [rawKey, mark] of starredRows) {
    let parsed: unknown;
    try { parsed = JSON.parse(rawKey); } catch { continue; }
    if (!Array.isArray(parsed) || parsed.length < 5) continue;
    const [m, s, itemId, , proof] = parsed as [string, string, string, string, string];
    if (m !== mid || s !== sid || !itemId) continue;
    if (mark.pending === "remove") {
      starredRemoved.add(itemId);
    } else if (mark.id || mark.pending === "add") {
      starredAdded.set(itemId, typeof proof === "string" ? proof : "");
    }
  }

  // 2. Active non-folded pending interactions for this exact session.
  const activeIx = interactions.filter(
    (ix) => ix.machine_id === mid && ix.session_id === sid && !ix.folded_under && !ix.folded_side && LIVE_NEEDS_YOU_KINDS.has(ix.kind),
  );
  const activeToolUseIds = new Set(activeIx.map((ix) => ix.tool_use_id).filter((id): id is string => Boolean(id)));

  if (starredAdded.size === 0 && starredRemoved.size === 0 && activeIx.length === 0) {
    return ticks as NavRailTick[];
  }

  // Build item metadata lookup for fingerprint verification and tool_use_id -> item_id mapping.
  const itemFingerprint = new Map<string, string>();
  const toolUseItemIds = new Set<string>();
  for (const it of items) {
    if (it.source_fingerprint) itemFingerprint.set(it.id, it.source_fingerprint);
    if (it.tool_use_id && activeToolUseIds.has(it.tool_use_id)) toolUseItemIds.add(it.id);
  }

  // Map loaded line ID -> local star / pending overlays.
  const lineStarAdd = new Set<string>();
  const lineStarRemove = new Set<string>();
  const lineNeedsYou = new Set<string>();
  for (const line of lines) {
    const ids = lineItemIds(line);
    let anyStarred = false;
    let anyRemoved = false;
    for (const id of ids) {
      if (toolUseItemIds.has(id)) lineNeedsYou.add(line.id);
      const proof = starredAdded.get(id);
      if (proof !== undefined) {
        if (positionalStar(id)) {
          const fp = itemFingerprint.get(id) ?? "";
          if (!fp || proof !== fp) continue;
        }
        anyStarred = true;
      } else if (starredRemoved.has(id)) {
        anyRemoved = true;
      }
    }
    if (anyStarred) lineStarAdd.add(line.id);
    else if (anyRemoved) lineStarRemove.add(line.id);
  }

  const matchedToolNeedsYou = lineNeedsYou.size > 0;
  const anyServerNeedsYou = ticks.some((tk) => tk.marks?.includes("needs_you"));
  const fallbackNeedsYouIndex = activeIx.length > 0 && !matchedToolNeedsYou && !anyServerNeedsYou ? ticks.length - 1 : -1;

  let changed = false;
  const next = ticks.map((tick, idx) => {
    const localId = tick.lineId ?? tick.retainedLineId ?? tick.id;
    const add: HighlightMark[] = [];
    const remove: HighlightMark[] = [];
    if (lineStarAdd.has(localId)) add.push("starred");
    else if (lineStarRemove.has(localId)) remove.push("starred");
    if (lineNeedsYou.has(localId) || idx === fallbackNeedsYouIndex) add.push("needs_you");
    if (add.length === 0 && remove.length === 0) return tick;
    const merged = mergeTickMarks(tick.marks, add, remove);
    const prev = normalizeHighlightMarks(tick.marks);
    const same = (merged?.length ?? 0) === prev.length && prev.every((m, k) => merged?.[k] === m);
    if (same) return tick;
    changed = true;
    return { ...tick, marks: merged };
  });
  return changed ? next : (ticks as NavRailTick[]);
}

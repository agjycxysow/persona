// Local changes to an existing board last until the next authoritative list.
import { defaultManager } from "../../lib/manager-choice";
import type { State } from "../../lib/store";
import { seenCanFile } from "../../lib/todo-details";
import { hubNeedsYou, openByView } from "../../lib/todo-triage";
import { isCancelled, isClosedForHistory, type Todo, type TodoBoardProjection } from "../../lib/todos";

type Boards = Pick<State, "todoBoard" | "boardsByManager" | "scopedTodoBoard">;

function projectedSection(todo: Todo) {
  const view = todo.view;
  if (isCancelled(todo) || view?.reason === "canceled") return "cancelled";
  if (isClosedForHistory(todo) || view?.phase === "done" || view?.section === "done") return "done";
  switch (view?.section) {
    case "working": return "in_progress";
    case "just_finished": return "pending_review";
    default: return view?.section;
  }
}

const isClosed = (section: string | undefined) => section === "done" || section === "cancelled";
const isOpen = (section: string | undefined) => !!section && !isClosed(section) && section !== "someday";
const isActive = (section: string | undefined) => section === "in_progress" || section === "pending_review";
const count = (value: number, delta: number) => Math.max(0, value + delta);
const without = (ids: string[] | undefined, id: string) => ids?.includes(id) ? ids.filter((x) => x !== id) : ids;
const delta = (before: boolean, after: boolean) => Number(after) - Number(before);

function updateBoard(
  board: TodoBoardProjection,
  todos: readonly Todo[],
  before: Todo | undefined,
  next: Todo | undefined,
  seen: boolean,
): TodoBoardProjection {
  const todo = (next ?? before)!;
  const id = todo.id;
  const group = board.status_groups.find((g) => g.entries.some((e) => e.todo_id === id));
  const entry = group?.entries.find((e) => e.todo_id === id);
  const direction = board.direction_groups.find((g) => g.todo_ids.includes(id));
  if (before && !entry && !direction) return board;

  const from = before && (group?.key ?? projectedSection(before) ?? "todo");
  const open = openByView(todos);
  const carried = !!(todo.part_of && todo.part_of !== id && open(todo.part_of) && !id.startsWith("todo_od_"));
  const needsYou = (row: Todo | undefined, section: string | undefined) =>
    !!row && section === "needs_you" && !row.quiet && (!row.view || row.view.section === "needs_you");
  const attention = (row: Todo | undefined, section: string | undefined) =>
    needsYou(row, section) && (hubNeedsYou(row!, open) ?? !carried);

  let to = next ? from ?? projectedSection(next) ?? "todo" : undefined;
  if (before && next) {
    if (next.view && before.view !== next.view) to = projectedSection(next) ?? to;
    else if (isClosedForHistory(before) !== isClosedForHistory(next)) {
      to = isClosedForHistory(next) ? (isCancelled(next) ? "cancelled" : "done") : "todo";
    } else if (seen && next.seen_at !== before.seen_at && seenCanFile(next)) {
      if (from === "pending_review" && next.seen_at) to = "done";
      if (from === "done" && !next.seen_at && !isClosedForHistory(next)) to = "pending_review";
    }
  }
  const ownAttentionDelta = delta(needsYou(before, from), needsYou(next, to));
  const attentionDelta = delta(attention(before, from), attention(next, to));
  if (from === to && !ownAttentionDelta && before?.item_type === next?.item_type) return board;

  const counts = {
    ...board.counts,
    needs_you: count(board.counts.needs_you, attentionDelta),
    open_total: count(board.counts.open_total, carried ? 0 : delta(isOpen(from), isOpen(to))),
  };
  if (!carried && from !== to) {
    for (const key of ["can_wait", "in_progress", "pending_review", "waiting", "todo", "someday", "done", "cancelled"] as const) {
      if (key === from || key === to) counts[key] = count(counts[key] ?? 0, delta(from === key, to === key));
    }
  }

  const prune = !next;
  const childDone = delta(!!before && isClosedForHistory(before), !!next && isClosedForHistory(next));
  function summary<T extends { child_summary?: Todo["child_summary"]; todo_id: string }>(row: T): T {
    const progress = row.child_summary;
    if (!progress || todo.part_of !== row.todo_id || (!prune && !childDone)) return row;
    return { ...row, child_summary: {
      ...progress,
      total: count(progress.total, prune ? -1 : 0),
      done: count(progress.done, childDone),
      open: count(progress.open, delta(isOpen(from), isOpen(to))),
      needs_you: count(progress.needs_you, ownAttentionDelta),
      working: count(progress.working, delta(from === "in_progress", to === "in_progress")),
    } };
  }

  const moveEntry = from !== to && (!!entry || !before);
  const statusGroups = board.status_groups.map((g) => {
    let entries = moveEntry && g === group ? g.entries.filter((e) => e !== entry) : g.entries;
    if (moveEntry && g.key === to) entries = [entry ?? { todo_id: id }, ...entries];
    if (prune || childDone) entries = entries.map((e) => {
      const row = summary(e);
      if (!prune) return row;
      const folded = without(e.folded_child_ids, id);
      const surfaced = without(e.surfaced_child_ids, id);
      if (folded === e.folded_child_ids && surfaced === e.surfaced_child_ids) return row;
      return { ...row, folded_child_ids: folded, surfaced_child_ids: surfaced,
        folded_count: folded !== e.folded_child_ids ? count(e.folded_count ?? e.folded_child_ids!.length, -1) : e.folded_count };
    });
    const total = delta(g.key === from, g.key === to);
    return entries === g.entries && !total ? g : {
      ...g, entries, total_count: count(g.total_count, total),
      visible_count: count(g.visible_count, entries.length - g.entries.length),
    };
  });
  if (moveEntry && to && !statusGroups.some((g) => g.key === to)) {
    statusGroups.push({ key: to, total_count: 1, visible_count: 1, entries: [entry ?? { todo_id: id }] });
  }

  const directionId = todo.effective_direction_id ?? todo.direction_id ?? "";
  const addedDirection = !before && board.direction_groups.find((g) => g.direction_id === directionId);
  const newDirection = () => ({
    direction_id: directionId, todo_ids: [],
    counts: { needs_you: 0, in_progress: 0, pending_review: 0, waiting: 0, done: 0, total: 0 },
  });
  const directions = !before && !addedDirection ? [...board.direction_groups, newDirection()] : board.direction_groups;
  const directionGroups = directions.map((g) => {
    if (before ? g !== direction : g.direction_id !== directionId) return g;
    return {
      ...g,
      todo_ids: prune ? g.todo_ids.filter((tid) => tid !== id) : before ? g.todo_ids : [id, ...g.todo_ids],
      counts: {
        needs_you: count(g.counts.needs_you, attentionDelta),
        in_progress: count(g.counts.in_progress, delta(from === "in_progress", to === "in_progress")),
        pending_review: count(g.counts.pending_review, delta(from === "pending_review", to === "pending_review")),
        waiting: count(g.counts.waiting, delta(from === "waiting", to === "waiting")),
        done: count(g.counts.done, delta(from === "done", to === "done")),
        total: count(g.counts.total, delta(!!before, !!next)),
      },
    };
  });

  const sidebarTree = board.sidebar_tree.filter((node) => node.todo_id !== id || isOpen(to)).map((node) => {
    if (node.todo_id === id) {
      return { ...node, section: to!, item_type: next?.item_type ?? node.item_type,
        needs_you_count: count(node.needs_you_count, ownAttentionDelta),
        active_count: count(node.active_count, delta(isActive(from), isActive(to))) };
    }
    const row = summary(node);
    if (!node.child_ids?.includes(id) && !node.surfaced_child_ids?.includes(id)) return row;
    const children = prune ? without(node.child_ids, id) : node.child_ids;
    const parentNeedsYou = carried && node.section === "needs_you";
    return { ...row, child_ids: children, surfaced_child_ids: prune ? without(node.surfaced_child_ids, id) : node.surfaced_child_ids,
      folded_count: count(node.folded_count, children !== node.child_ids ? -1 : 0),
      needs_you_count: count(node.needs_you_count, parentNeedsYou ? 0 : ownAttentionDelta),
      active_count: count(node.active_count, delta(isActive(from), isActive(to))) };
  });
  if (next && moveEntry && isOpen(to) && !sidebarTree.some((node) => node.todo_id === id)) {
    sidebarTree.unshift({
      todo_id: id, section: to!, item_type: next.item_type ?? "personal", direction_id: directionId,
      child_ids: entry?.folded_child_ids, surfaced_child_ids: entry?.surfaced_child_ids,
      folded_count: entry?.folded_count ?? 0, active_count: Number(isActive(to)), needs_you_count: Number(needsYou(next, to)),
      child_summary: entry?.child_summary,
    });
  }
  return { status_groups: statusGroups, direction_groups: directionGroups, sidebar_tree: sidebarTree, counts };
}

/** Keep the merged board and this row's owner in the same local update. */
export function patchTodoBoards(
  { todoBoard, boardsByManager, scopedTodoBoard, todos }: Boards & { todos: readonly Todo[] },
  before: Todo | undefined,
  next: Todo | undefined,
  seen = false,
): Boards {
  const manager = (before ?? next)?.manager || defaultManager();
  const update = (board: TodoBoardProjection) => updateBoard(board, todos, before, next, seen);
  const owned = boardsByManager?.get(manager);
  if (owned) {
    const changed = update(owned);
    if (changed !== owned) boardsByManager = new Map(boardsByManager).set(manager, changed);
  }
  if (scopedTodoBoard?.manager === manager && scopedTodoBoard.board) {
    const board = update(scopedTodoBoard.board);
    if (board !== scopedTodoBoard.board) scopedTodoBoard = { manager, board };
  }
  return { todoBoard: todoBoard && (!boardsByManager || owned) ? update(todoBoard) : todoBoard, boardsByManager, scopedTodoBoard };
}

// @vitest-environment jsdom
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, expect, it, vi } from "vitest";
import { MANAGER_HEADER } from "./manager-choice";
import { todosV2LabsSource } from "./labs-todos-v2";
import { setTodoSeen } from "./todo-seen";
import { useTodoBoard } from "./todo-owner-needs";
import { connect, dropTodo, getState, putTodo, refreshAssistant, refreshTodos, reset } from "./store";
import type { Todo, TodoBoardProjection } from "./todos";

const row = (id: string, manager = "assistant", fields: Partial<Todo> = {}): Todo =>
  ({ id, manager, title: id, created_at: "", updated_at: "", ...fields });

function board(open: Todo[], review: Todo[] = [], needs: Todo[] = []): TodoBoardProjection {
  const rows = [...open, ...review, ...needs];
  const group = (key: string, todos: Todo[]) =>
    ({ key, total_count: todos.length, visible_count: todos.length, entries: todos.map((t) => ({ todo_id: t.id })) });
  return {
    status_groups: [group("needs_you", needs), group("pending_review", review), group("todo", open), group("done", [])],
    direction_groups: [{
      direction_id: "", todo_ids: rows.map((t) => t.id),
      counts: { needs_you: needs.length, pending_review: review.length, total: rows.length, in_progress: 0, waiting: 0, done: 0 },
    }],
    sidebar_tree: rows.map((t) => ({
      todo_id: t.id, section: review.includes(t) ? "pending_review" : needs.includes(t) ? "needs_you" : "todo",
      item_type: "personal", folded_count: 0, active_count: Number(review.includes(t)), needs_you_count: Number(needs.includes(t)),
    })),
    counts: {
      needs_you: needs.length, pending_review: review.length, open_total: rows.length,
      todo: open.length, in_progress: 0, waiting: 0, someday: 0, done: 0,
    },
  };
}

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => { resolve = done; });
  return { promise, resolve };
}

class Socket {
  static OPEN = 1;
  static latest: Socket;
  readyState = Socket.OPEN;
  onmessage?: (event: { data: string }) => void;
  constructor() { Socket.latest = this; }
  send() {}
  close() {}
  push(msg: unknown) { this.onmessage?.({ data: JSON.stringify(msg) }); }
}

const combined = (revision: string, todos: Todo[], projection?: TodoBoardProjection, scopes?: Record<string, TodoBoardProjection>) =>
  Response.json({ todos, board: projection, boards_by_manager: scopes }, { headers: { ETag: `W/"${revision}"`, "X-Persona-Todos-Revision": revision } });
const scope = (id: string) => ({ id, several: true, manager: null, has: (manager?: string) => manager === id });
const selected = (id: string, enabled = true) => Object.assign(getState(), { assistant: { main: "main", conversations: [], manager: id, todos_v2: enabled } });
let host: HTMLElement, root: Root;
const rendered: Array<{ id: string; rows: string[]; entries: string[] } | null> = [];
function BoardProbe({ id }: { id: string }) {
  const projection = useTodoBoard(scope(id));
  rendered.push(projection ? {
    id, rows: getState().todos.filter((t) => t.manager === id).map((t) => t.id),
    entries: projection.status_groups.flatMap((g) => g.entries.map((e) => e.todo_id)),
  } : null);
  return null;
}

beforeEach(() => {
  reset();
  vi.stubGlobal("IS_REACT_ACT_ENVIRONMENT", true);
  vi.stubGlobal("WebSocket", Socket);
  host = document.createElement("div");
  root = createRoot(host);
  rendered.length = 0;
});
afterEach(async () => {
  await act(async () => root.unmount());
  reset();
  vi.unstubAllGlobals();
});

it("applies each manager's rows and board in the same revision, with no scoped GET or downgrade", async () => {
  const a = row("primary");
  const b = row("secondary", "other");
  const created = row("new", "other");
  const late = deferred<Response>();
  let reply = combined("1", [a, b], board([a, b]), { assistant: board([a]), other: board([b]) });
  const reads = vi.fn(async () => reply);
  vi.stubGlobal("fetch", reads);
  await refreshTodos();
  selected("other");
  await act(async () => root.render(<BoardProbe id="other" />));
  expect(rendered.at(-1)).toEqual({ id: "other", rows: [b.id], entries: [b.id] });

  let stale!: Promise<void>;
  reads.mockImplementationOnce(() => late.promise);
  await act(async () => { stale = refreshTodos(); });
  reply = combined("2", [a, b, created], board([a, b, created]), { assistant: board([a]), other: board([b, created]) });
  await act(async () => refreshTodos({ invalidate: true }));
  await act(async () => { late.resolve(combined("1", [a, b], board([a, b]), { assistant: board([a]), other: board([b]) })); await stale; });
  expect(rendered).not.toContain(null);
  expect(rendered.at(-1)).toEqual({ id: "other", rows: [b.id, created.id], entries: [b.id, created.id] });
  selected("assistant");
  await act(async () => root.render(<BoardProbe id="assistant" />));
  expect(rendered.at(-1)).toEqual({ id: "assistant", rows: [a.id], entries: [a.id] });
  expect(reads).toHaveBeenCalledTimes(3);
});

it("fills a legacy scoped board and rejects its reply after an atomic projection arrives", async () => {
  const a = row("primary");
  const b = row("new");
  let reply = combined("legacy", [a], board([a]));
  let pending: ReturnType<typeof deferred<Response>> | undefined;
  const reads = vi.fn(async (_url: string, init?: RequestInit) =>
    new Headers(init?.headers).has(MANAGER_HEADER)
      ? pending?.promise ?? combined("legacy-scope", [a], board([a])) : reply.clone());
  vi.stubGlobal("fetch", reads);
  await refreshTodos();
  selected("assistant");
  await act(async () => root.render(<BoardProbe id="assistant" />));
  await act(async () => vi.waitFor(() => expect(getState().scopedTodoBoard?.board?.counts.todo).toBe(1)));
  expect(rendered.at(-1)).toEqual({ id: "assistant", rows: [a.id], entries: [a.id] });

  pending = deferred<Response>();
  await act(async () => refreshTodos());
  await vi.waitFor(() => expect(reads).toHaveBeenCalledTimes(4));
  expect(rendered.at(-1)).toEqual({ id: "assistant", rows: [a.id], entries: [a.id] });
  reply = combined("atomic", [a, b], board([a, b]), { assistant: board([a, b]) });
  await act(async () => refreshTodos());
  await act(async () => pending?.resolve(combined("legacy-scope", [a], board([a]))));
  expect(rendered.at(-1)).toEqual({ id: "assistant", rows: [a.id, b.id], entries: [a.id, b.id] });
  expect(getState().scopedTodoBoard).toBeUndefined();
  expect(reads).toHaveBeenCalledTimes(5);
});

it("updates local rows, counts and membership for the owning assistant and the merged board", async () => {
  const a = row("primary");
  const b = row("secondary", "other");
  const created = row("new", "other");
  vi.stubGlobal("fetch", vi.fn(async () => combined("1", [a, b], board([a], [], [b]), {
    assistant: board([a]), other: board([], [], [b]),
  })));
  await refreshTodos();
  const other = () => getState().boardsByManager?.get("other");
  const primary = getState().boardsByManager?.get("assistant");
  putTodo(created, true);
  expect(other()?.status_groups.find((g) => g.key === "todo")?.entries).toEqual([{ todo_id: created.id }]);
  expect(other()?.counts.open_total).toBe(2);
  dropTodo(b.id);
  expect(other()?.counts).toMatchObject({ open_total: 1, needs_you: 0 });
  expect(other()?.direction_groups[0].todo_ids).toEqual([created.id]);
  expect(other()?.sidebar_tree.map((n) => n.todo_id)).toEqual([created.id]);
  expect(getState().todoBoard?.counts).toMatchObject({ open_total: 2, needs_you: 0 });
  expect(getState().boardsByManager?.get("assistant")).toBe(primary);
});

it("retains an in-flight Seen mark across list reads and rolls it back to the latest confirmed row and board", async () => {
  const a = row("finished");
  const b = row("unrelated");
  const pending = deferred<Response>();
  let reply = combined("1", [a], board([], [a]), { assistant: board([], [a]) });
  vi.stubGlobal("fetch", vi.fn((url: string, init?: RequestInit) =>
    init?.method === "PUT" && url.endsWith("/seen") ? pending.promise : Promise.resolve(reply)));
  await refreshTodos();
  const mark = setTodoSeen(a.id, true);
  const failed = expect(mark).rejects.toThrow("Write failed");
  const counts = () => getState().boardsByManager?.get("assistant")?.counts;
  expect(counts()).toMatchObject({ pending_review: 0, done: 1 });
  const renamed = { ...a, title: "New title" };
  reply = combined("2", [renamed, b], board([b], [renamed]), { assistant: board([b], [renamed]) });
  await refreshTodos();
  expect(counts()).toMatchObject({ pending_review: 0, done: 1, todo: 1 });
  pending.resolve(Response.json({ error: "Write failed" }, { status: 409 }));
  await failed;
  expect(counts()).toMatchObject({ pending_review: 1, done: 0, todo: 1 });
  expect(getState().todos).toEqual([renamed, b]);
});

it("refreshes the assistant and invalidates the list when settings change in another tab", async () => {
  const a = row("primary");
  let enabled = true;
  const sent: (string | null)[] = [];
  const assistant = () => Response.json({ manager: "assistant", todos_v2: enabled, conversations: [] });
  const held = deferred<Response>();
  let hold = false;
  vi.stubGlobal("fetch", vi.fn(async (url: string, init?: RequestInit) => {
    const path = new URL(url, "http://example.com").pathname;
    if (path.endsWith("/assistant")) {
      if (hold) {
        hold = false;
        return held.promise;
      }
      return assistant();
    }
    if (path.endsWith("/todos")) {
      const headers = new Headers(init?.headers);
      expect(headers.has(MANAGER_HEADER)).toBe(false);
      sent.push(headers.get("If-None-Match"));
      return combined(enabled ? "v2" : "standard", [a], enabled ? board([a]) : undefined);
    }
    return Response.json({});
  }));
  await refreshAssistant();
  await refreshTodos();
  connect();
  Socket.latest.push({ type: "hello", resumed: true });
  const changed = vi.fn();
  const unsubscribe = todosV2LabsSource("assistant").subscribe!(changed);
  hold = true;
  const stale = refreshAssistant({ coalesce: true });
  const old = assistant();
  enabled = false;
  Socket.latest.push({ type: "assistant_settings", manager: "assistant" });
  await vi.waitFor(() => {
    expect(getState().assistant?.todos_v2).toBe(false);
    expect(getState().todoBoard).toBeNull();
  });
  held.resolve(old);
  expect(await stale).toBe(false);
  expect(changed).toHaveBeenCalledOnce();
  expect(sent).toEqual([null, null]);
  expect(getState().assistant?.todos_v2).toBe(false);
  unsubscribe();
});

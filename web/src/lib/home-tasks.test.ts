import { describe, expect, it } from "vitest";
import { homeTasks } from "./home-tasks";
import { makeSessionLookup, sortTodos, type Todo } from "./todos";
import type { Session } from "./types";

const todo = (id: string, o: Partial<Todo> = {}): Todo => ({ id, title: id, created_at: "2026-11-01T00:00:00Z", updated_at: "2026-11-01T00:00:00Z", ...o });
const on = (sid: string) => ({ machine_id: "mac", session_id: sid, linked_at: "x" });
const agent = (sid: string, state: Session["state"]): Session => ({ machine_id: "mac", session_id: sid, title: sid, cwd: "/c", status: "idle", state }) as Session;
const activeChildren = { done: 0, total: 1, working: 1, open: 1, needs_you: 0 };
const workingView: Todo["view"] = { phase: "working", section: "working", reason: "agent_running", rank: 0, steps: { done: 0, total: 1 } };

describe("homeTasks", () => {
  it("lists open tasks only, manual ones too, and counts the agents not released", () => {
    const { rows, total } = homeTasks(
      [todo("done", { done_at: "2026-11-02T00:00:00Z" }), todo("manual"), todo("run", { origin: "c1", agents: [on("s1"), { ...on("s2"), released_at: "y" }] })],
      makeSessionLookup([agent("s1", "working")]),
    );
    expect(total).toBe(2);
    expect(rows.find((r) => r.todo.id === "run")).toMatchObject({ status: "working", agents: 1 });
    expect(rows.some((r) => r.todo.id === "done")).toBe(false);
  });

  it("orders as the Tasks page does and caps the list", () => {
    const todos = [
      todo("old", { created_at: "2026-11-01T00:00:00Z", updated_at: "2026-11-09T00:00:00Z" }), // changed last, made first
      todo("new", { created_at: "2026-11-03T00:00:00Z" }),
      todo("ask", { created_at: "2026-10-01T00:00:00Z", agents: [on("s1")] }),
    ];
    const lookup = makeSessionLookup([agent("s1", "needs_you")]);
    const { rows, total } = homeTasks(todos, lookup, 2);
    expect(total).toBe(3);
    expect(rows.map((r) => r.todo.id)).toEqual(["ask", "new"]);
    expect(homeTasks(todos, lookup).rows.map((r) => r.todo.id)).toEqual(sortTodos(todos, lookup).map((x) => x.id));
  });

  it("names the agent working, else the one that moved last, of the rows read (#10904)", () => {
    const at = (s: Session, updated_at: string, state_since?: string) => ({ ...s, updated_at, state_since });
    const lookup = makeSessionLookup([
      at(agent("idle", "idle"), "2026-11-01T09:00:00Z"),
      at(agent("work", "working"), "2026-11-01T08:00:00Z"),
      at(agent("late", "unread"), "2026-11-01T08:00:00Z", "2026-11-01T10:00:00Z"),
      at(agent("gone", "working"), "2026-11-01T11:00:00Z"),
      { ...at(agent("deleted", "working"), "2026-11-01T11:00:00Z"), deleted: true },
    ]);
    const lead = (...sids: string[]) => homeTasks([todo("t", { agents: sids.map(on) })], lookup).rows[0]!.lead?.session_id;
    expect(lead("idle", "work", "late")).toBe("work");
    expect(lead("idle", "late")).toBe("late");
    expect(lead("idle", "missing")).toBe("idle");
    expect(lead("missing", "deleted")).toBeUndefined();
    // a released agent is not the task's any more
    expect(homeTasks([todo("t", { agents: [on("idle"), { ...on("gone"), released_at: "y" }] })], lookup).rows[0]).toMatchObject({ agents: 1, lead: { session_id: "idle" } });
  });

  it("reads an agent on an offline computer as the Tasks page does", () => {
    const { rows } = homeTasks([todo("t", { agents: [on("gone")] })], makeSessionLookup([]));
    expect(rows[0]).toMatchObject({ status: "follow_up", agents: 1 });
  });

  it.each<[string, Partial<Todo>]>([
    ["the v2 child summary", { child_summary: activeChildren }],
    ["the rolled-up view without v2", { view: workingView }],
  ])("ranks a stopped parent with work in %s before ordinary follow-up, within the existing cap", (_source, projection) => {
    const tasks = [
      todo("parent", { ...projection, agents: [on("idle")] }),
      todo("newer", { created_at: "2026-11-02T00:00:00Z", agents: [on("idle")] }),
      todo("due", { due_date: "2026-11-05", agents: [on("idle")] }),
      todo("ask", { agents: [on("ask")] }),
    ];
    const lookup = makeSessionLookup([agent("idle", "idle"), agent("ask", "needs_you")]);
    const { rows, total } = homeTasks(tasks, lookup, 3);
    expect(total).toBe(4);
    expect(rows.map((r) => r.todo.id)).toEqual(["ask", "due", "parent"]);
    expect(rows[2]).toMatchObject({ status: "follow_up", subtasksWorking: true, subtasks: { done: 0, total: 1 } });
  });

  it.each([false, true])("counts only direct children in legacy data, including background work (%s)", (background_working) => {
    const parent = todo("parent", { agents: [on("parent-agent")] });
    const child = todo("child", { part_of: parent.id, agents: [on("child-agent")] });
    const tasks = [
      parent, child,
      todo("finished", { part_of: parent.id, done_at: "2026-11-02T00:00:00Z" }),
      todo("unstarted", { part_of: parent.id }),
      todo("grandchild", { part_of: child.id, done_at: "2026-11-02T00:00:00Z" }),
    ];
    const lookup = makeSessionLookup([agent("parent-agent", "idle"), { ...agent("child-agent", "working"), background_working }]);
    expect(homeTasks(tasks, lookup).rows.find((r) => r.todo === parent))
      .toMatchObject({ status: "follow_up", subtasksWorking: true, subtasks: { done: 1, total: 3 } });
  });

  it.each<[string, Partial<Todo>]>([
    ["the v2 child summary", { child_summary: { ...activeChildren, done: 1, working: 0, open: 0 }, view: workingView }],
    ["the rolled-up view without v2", { view: { ...workingView, steps: { done: 1, total: 1 } } }],
    ["legacy data", {}],
  ])("restores follow-up when the last child completes in %s", (_source, projection) => {
    const parent = todo("parent", { ...projection, agents: [on("parent-agent")] });
    const child = todo("child", { part_of: parent.id, agents: [on("child-agent")], done_at: "2026-11-02T00:00:00Z" });
    const lookup = makeSessionLookup([agent("parent-agent", "idle"), agent("child-agent", "working")]);
    expect(homeTasks([parent, child], lookup).rows[0])
      .toMatchObject({ status: "follow_up", subtasksWorking: false, subtasks: { done: 1, total: 1 } });
  });

  it("uses a projected count with no active children even if a cached child Agent still looks busy", () => {
    const parent = todo("parent", { child_summary: { ...activeChildren, done: 1, total: 2, working: 0 } });
    const child = todo("child", { part_of: parent.id, agents: [on("child-agent")] });
    const lookup = makeSessionLookup([agent("child-agent", "working")]);
    expect(homeTasks([parent, child], lookup).rows.find((r) => r.todo === parent))
      .toMatchObject({ status: "not_started", subtasksWorking: false, subtasks: { done: 1, total: 2 } });
  });

  it("keeps a parent's projected attention ahead of newer working rows", () => {
    const parent = todo("parent", {
      child_summary: activeChildren,
      view: { phase: "needs_you", section: "needs_you", reason: "agent_asks", rank: 0 },
    });
    const working = todo("working", { created_at: "2026-11-03T00:00:00Z", agents: [on("worker")] });
    const { rows } = homeTasks([working, parent], makeSessionLookup([agent("worker", "working")]));
    expect(rows.map((row) => row.todo.id)).toEqual(["parent", "working"]);
    expect(rows[0]).toMatchObject({ status: "needs_you", subtasksWorking: false, subtasks: { done: 0, total: 1 } });
  });

  it.each(["needs_you", "working", "unread"] as const)("preserves a parent Agent's %s status", (state) => {
    const parent = todo("parent", { agents: [on("parent-agent")], child_summary: activeChildren });
    expect(homeTasks([parent], makeSessionLookup([agent("parent-agent", state)])).rows[0])
      .toMatchObject({ status: state, subtasksWorking: false });
  });
});

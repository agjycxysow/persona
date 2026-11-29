// @vitest-environment jsdom
import { afterEach, describe, expect, it, vi } from "vitest";
import { t } from "../i18n";
import type { RunningItem } from "./assistant-entries";
import {
  buildRunningOverview,
  loadRunningTrayMode,
  resolveTopLevelOpenTodoId,
  RUNNING_TRAY_MODE_KEY,
  sanitizeOneLine,
  saveRunningTrayMode,
} from "./assistant-overview";
import type { Todo } from "./todos";
import type { Session } from "./types";

function makeTodo(overrides: Partial<Todo> & { id: string; title: string }): Todo {
  return {
    created_at: "2026-11-29T01:00:00Z",
    updated_at: "2026-11-29T01:00:00Z",
    ...overrides,
  };
}

function makeSession(overrides: Partial<Session> & { machine_id: string; session_id: string }): Session {
  return {
    title: "Agent",
    cwd: "/workspace",
    agent: "codex",
    state: "idle",
    status: overrides.state ?? "idle",
    updated_at: "2026-11-29T01:00:00Z",
    ...overrides,
  };
}

function makeRunningTask(todo: Todo, overrides: Partial<Extract<RunningItem, { kind: "task" }>> = {}): Extract<RunningItem, { kind: "task" }> {
  return {
    kind: "task",
    key: `task:${todo.id}`,
    card: { id: `task:${todo.id}`, todo_id: todo.id, state: "working", at: todo.updated_at, updated_at: todo.updated_at },
    todo,
    status: "working",
    countsOpen: true,
    ...overrides,
  };
}

describe("assistant-overview", () => {
  afterEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
  });

  describe("localStorage mode persistence", () => {
    it("defaults to details and persists overview/details safely", () => {
      expect(loadRunningTrayMode()).toBe("details");
      saveRunningTrayMode("overview");
      expect(localStorage.getItem(RUNNING_TRAY_MODE_KEY)).toBe("overview");
      expect(loadRunningTrayMode()).toBe("overview");
      saveRunningTrayMode("details");
      expect(loadRunningTrayMode()).toBe("details");
    });

    it("falls back to details when localStorage throws", () => {
      vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
        throw new Error("storage blocked");
      });
      vi.spyOn(Storage.prototype, "setItem").mockImplementation(() => {
        throw new Error("storage blocked");
      });
      expect(loadRunningTrayMode()).toBe("details");
      expect(() => saveRunningTrayMode("overview")).not.toThrow();
    });
  });

  describe("resolveTopLevelOpenTodoId", () => {
    it("resolves multi-level part_of chains to the highest open ancestor", () => {
      const root = makeTodo({ id: "root", title: "Ship release", kind: "concern" });
      const mid = makeTodo({ id: "mid", title: "Web work", part_of: "root" });
      const leaf = makeTodo({ id: "leaf", title: "Update tray", part_of: "mid" });
      const byId = new Map([root, mid, leaf].map((t) => [t.id, t]));

      expect(resolveTopLevelOpenTodoId("leaf", byId)).toBe("root");
      expect(resolveTopLevelOpenTodoId("mid", byId)).toBe("root");
      expect(resolveTopLevelOpenTodoId("root", byId)).toBeUndefined();
    });

    it("defends against self-references, cycles, broken links, and closed parents", () => {
      const selfRef = makeTodo({ id: "self", title: "Self", part_of: "self" });
      const cycA = makeTodo({ id: "a", title: "Cycle A", part_of: "b" });
      const cycB = makeTodo({ id: "b", title: "Cycle B", part_of: "a" });
      const broken = makeTodo({ id: "broken", title: "Broken", part_of: "nonexistent" });
      const closedParent = makeTodo({ id: "closed", title: "Closed parent", done_at: "2026-11-29T00:00:00Z" });
      const childOfClosed = makeTodo({ id: "child", title: "Open child", part_of: "closed" });
      const byId = new Map([selfRef, cycA, cycB, broken, closedParent, childOfClosed].map((t) => [t.id, t]));

      expect(resolveTopLevelOpenTodoId("self", byId)).toBeUndefined();
      expect(resolveTopLevelOpenTodoId("a", byId)).toBeUndefined();
      expect(resolveTopLevelOpenTodoId("b", byId)).toBeUndefined();
      expect(resolveTopLevelOpenTodoId("broken", byId)).toBeUndefined();
      expect(resolveTopLevelOpenTodoId("child", byId)).toBeUndefined();
    });
  });

  describe("buildRunningOverview", () => {
    it("aggregates child tasks under their top-level concern with accurate progress and step links", () => {
      const root = makeTodo({ id: "goal-1", title: "Upgrade tray", kind: "concern" });
      const stepDone = makeTodo({
        id: "step-1",
        title: "Design model",
        part_of: "goal-1",
        done_at: "2026-11-29T01:10:00Z",
        agents: [{ machine_id: "m1", session_id: "s-hist", linked_at: "2026-11-29T01:00:00Z", released_at: "2026-11-29T01:09:00Z" }],
      });
      const stepActive = makeTodo({
        id: "step-2",
        title: "Build UI",
        part_of: "goal-1",
        agents: [{ machine_id: "m1", session_id: "s-live", linked_at: "2026-11-29T01:12:00Z" }],
        supervision: {
          supervisor: "main",
          progress: { kind: "progress", text: "Wiring segmented toggle", at: "2026-11-29T01:15:00Z" },
        },
      });
      const stepBlocked = makeTodo({
        id: "step-3",
        title: "Write tests",
        part_of: "goal-1",
        after: ["step-2"],
      });
      const stepCancelled = makeTodo({
        id: "step-4",
        title: "Obsolete draft",
        part_of: "goal-1",
        done_at: "2026-11-29T01:05:00Z",
        cancelled_at: "2026-11-29T01:05:00Z",
      });
      const liveSession = makeSession({ machine_id: "m1", session_id: "s-live", state: "working" });

      const overview = buildRunningOverview({
        running: [makeRunningTask(stepActive, { status: "working" }), makeRunningTask(stepBlocked, { status: "waiting" })],
        todos: [root, stepDone, stepActive, stepBlocked, stepCancelled],
        sessions: [liveSession],
      });

      expect(overview.active).toHaveLength(1);
      expect(overview.external).toHaveLength(0);
      const group = overview.active[0];
      expect(group.todoId).toBe("goal-1");
      expect(group.isConcern).toBe(true);
      expect(group.hasActiveAgent).toBe(true);
      expect(group.progress).toEqual({ done: 1, total: 3, ratio: 1 / 3, source: "children" });
      expect(group.summary).toBe("Wiring segmented toggle");
      expect(group.steps.map((s) => [s.todoId, s.state])).toEqual([
        ["step-1", "done"],
        ["step-2", "working"],
        ["step-3", "waiting"],
      ]);
      // Both historical and live bound agents remain directly reachable.
      expect(group.steps[0].agent).toEqual({ machineId: "m1", sessionId: "s-hist", live: false });
      expect(group.steps[1].agent).toEqual({ machineId: "m1", sessionId: "s-live", live: true });
      expect(group.steps[2].waitingOnTitles).toEqual(["Build UI"]);
    });

    it("falls back to single-agent step counts when a standalone task has no child todos", () => {
      const solo = makeTodo({
        id: "solo-1",
        title: "Run migration",
        supervision: {
          supervisor: "main",
          progress: { kind: "progress", step: 2, steps: 5, text: "Applying schema step 2", at: "2026-11-29T01:15:00Z" },
        },
        agents: [{ machine_id: "m1", session_id: "s-solo", linked_at: "2026-11-29T01:00:00Z" }],
      });
      const session = makeSession({ machine_id: "m1", session_id: "s-solo", state: "working" });

      const overview = buildRunningOverview({
        running: [makeRunningTask(solo, { status: "working" })],
        todos: [solo],
        sessions: [session],
      });

      expect(overview.active).toHaveLength(1);
      expect(overview.active[0].progress).toEqual({ done: 2, total: 5, ratio: 0.4, source: "steps" });
      expect(overview.active[0].agent).toEqual({ machineId: "m1", sessionId: "s-solo", live: true });
    });

    it("follows summary priority: active activity -> after prerequisite -> PR/wait -> note first line", () => {
      const prereq = makeTodo({ id: "dep-1", title: "Finish API contract" });
      const waitingAfter = makeTodo({
        id: "t-after",
        title: "Connect client",
        after: ["dep-1"],
        pr_status: { url: "https://example.com/pr/1", state: "open", draft: false, review: "required", checks: "success", conflicts: false, checked_at: "2026-11-29T01:00:00Z" },
        notes: "Fallback note line",
      });
      const prConflict = makeTodo({
        id: "t-pr",
        title: "Merge upstream fix",
        pr_status: { url: "https://example.com/pr/2", state: "open", draft: false, review: "approved", checks: "success", conflicts: true, checked_at: "2026-11-29T01:00:00Z" },
        notes: "Note should not win over PR conflict",
      });
      const noteOnly = makeTodo({
        id: "t-note",
        title: "Investigate layout",
        notes: "# Check header spacing on ses_1234567890\nSecond line details",
      });

      const overview = buildRunningOverview({
        running: [
          makeRunningTask(waitingAfter, { status: "waiting" }),
          makeRunningTask(prConflict, { status: "waiting" }),
          makeRunningTask(noteOnly, { status: "not_started" }),
        ],
        todos: [prereq, waitingAfter, prConflict, noteOnly],
        sessions: [],
      });

      const afterGroup = [...overview.active, ...overview.external].find((g) => g.todoId === "t-after")!;
      expect(afterGroup.summary).toContain("Finish API contract");

      const prGroup = overview.external.find((g) => g.todoId === "t-pr")!;
      expect(prGroup.externalWaiting).toBe(true);
      expect(prGroup.summary).toBe(t("assistant-tasks.pr_blocker_conflicts"));

      const noteGroup = overview.active.find((g) => g.todoId === "t-note")!;
      expect(noteGroup.summary).toBe("Check header spacing on");
      expect(noteGroup.summary).not.toContain("ses_1234567890");
    });

    it("routes quiet parked / external-PR groups to external and preserves standalone unbound agents", () => {
      const parked = makeTodo({
        id: "t-parked",
        title: "Upstream PR review",
        supervision: {
          supervisor: "main",
          state: "parked",
          parked: { reason: "Waiting on maintainer review", until: "2026-11-30T00:00:00Z", waiting_on: "someone_else", count: 1 },
        },
      });
      const standaloneSession = makeSession({ machine_id: "m2", session_id: "s-free", title: "Ad-hoc debug", state: "working" });

      const overview = buildRunningOverview({
        running: [
          makeRunningTask(parked, { status: "waiting" }),
          { kind: "agent", key: "agent:m2/s-free", session: standaloneSession },
        ],
        todos: [parked],
        sessions: [standaloneSession],
      });

      expect(overview.active).toHaveLength(0);
      expect(overview.external).toHaveLength(1);
      expect(overview.external[0].todoId).toBe("t-parked");
      expect(overview.external[0].summary).toBe("Waiting on maintainer review");
      expect(overview.standaloneAgents).toHaveLength(1);
      expect(overview.standaloneAgents[0].session.session_id).toBe("s-free");
    });
  });

  describe("sanitizeOneLine", () => {
    it("strips markdown markers, raw session IDs, and truncates long lines", () => {
      expect(sanitizeOneLine("- Working on agy-deadbeef-1234 fix\nNext line")).toBe("Working on fix");
      const longText = "a".repeat(120);
      const out = sanitizeOneLine(longText)!;
      expect(out.length).toBeLessThanOrEqual(96);
      expect(out.endsWith("…")).toBe(true);
    });
  });
});

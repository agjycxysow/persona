import { describe, expect, it } from "vitest";
import { findTaskSource, shortSourceName, SOURCE_NAME_MAX, taskSourceId, type SourceRow } from "./task-source";

const row = (session_id: string, title: string, archived?: boolean): SourceRow => ({ session_id, machine_id: "demo", title, cwd: "/demo", status: "idle", ...(archived ? { archived } : {}) });

describe("taskSourceId (#18618)", () => {
  it("is the conversation that opened the task", () => {
    expect(taskSourceId({ origin: "side-chat", supervision: { supervisor: "lead" } }, "main")).toBe("side-chat");
  });

  it("falls back to the supervising conversation when the task names no origin", () => {
    expect(taskSourceId({ supervision: { supervisor: "lead" } }, "main")).toBe("lead");
    expect(taskSourceId({ origin: " ", supervision: { supervisor: "lead" } }, "main")).toBe("lead");
  });

  it("is undefined when the task names neither", () => {
    expect(taskSourceId({}, "main")).toBeUndefined();
    expect(taskSourceId(undefined, "main")).toBeUndefined();
  });

  it("is undefined for a task this conversation opened, whoever supervises it", () => {
    expect(taskSourceId({ origin: "main", supervision: { supervisor: "lead" } }, "main")).toBeUndefined();
    expect(taskSourceId({ supervision: { supervisor: "main" } }, "main")).toBeUndefined();
  });
});

describe("findTaskSource (#18618)", () => {
  const conversations = [row("side-chat", "Release notes")];
  const sessions = [row("old-chat", "Last week", true)];

  it("names the main conversation as the main chat, row or not", () => {
    expect(findTaskSource("main", { main: "main", rows: [] })).toEqual({ id: "main", kind: "main", row: undefined, archived: false });
  });

  it("prefers a direction's name for a leader conversation", () => {
    const found = findTaskSource("side-chat", { rows: [conversations], directions: new Map([["side-chat", "Release"]]) });
    expect(found).toMatchObject({ kind: "direction", direction: "Release", row: conversations[0] });
  });

  it("finds a conversation's row, the assistant's list first, then archived session rows", () => {
    expect(findTaskSource("side-chat", { rows: [conversations, sessions] })).toMatchObject({ kind: "conversation", row: conversations[0], archived: false });
    expect(findTaskSource("old-chat", { rows: [conversations, sessions] })).toMatchObject({ kind: "conversation", row: sessions[0], archived: true });
  });

  it("marks the background supervisor, row or not", () => {
    expect(findTaskSource("bg", { backgroundSupervisor: "bg", rows: [[row("bg", "")]] }).kind).toBe("background");
    expect(findTaskSource("bg", { backgroundSupervisor: "bg", rows: [] })).toEqual({ id: "bg", kind: "background", row: undefined, archived: false });
  });

  it("knows nothing of a conversation it has no row or name for", () => {
    expect(findTaskSource("gone", { rows: [conversations, undefined] })).toEqual({ id: "gone", archived: false });
  });
});

describe("shortSourceName (#18618)", () => {
  it("keeps a name of up to 12 characters whole", () => {
    expect(shortSourceName("Release")).toBe("Release");
    expect(shortSourceName("Q4定价Review调研")).toBe("Q4定价Review调研");
    expect(Array.from("Q4定价Review调研")).toHaveLength(SOURCE_NAME_MAX);
  });

  it("cuts a longer one to 12 characters, the last an ellipsis", () => {
    expect(shortSourceName("Q4定价Review调研计划")).toBe("Q4定价Review调…");
    expect(Array.from(shortSourceName("A conversation with a long title"))).toHaveLength(SOURCE_NAME_MAX);
  });

  it("never splits a character outside the BMP", () => {
    expect(shortSourceName("😀".repeat(13))).toBe(`${"😀".repeat(11)}…`);
  });
});

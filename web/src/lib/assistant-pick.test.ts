import { expect, it } from "vitest";
import { conversationModelBody } from "./assistant-pick";
import type { ModelPick, Session } from "./types";

const session = { machine_id: "computer", session_id: "chat" } as Session;
it("puts only the pick's own fields and the machine in PUT …/model", () => {
  const pick = { launcher: "codex", model: "example-model", effort: "high", runtime: "codex", channel: "example-channel",
    label: "Example", spec: { runtime: "codex" } } as unknown as ModelPick;
  expect(Object.keys(conversationModelBody(session, pick)).sort()).toEqual(["channel", "effort", "launcher", "machine_id", "model", "runtime"]);
  expect(conversationModelBody(session, { launcher: "agy" })).toEqual({ launcher: "agy", machine_id: "computer" });
});

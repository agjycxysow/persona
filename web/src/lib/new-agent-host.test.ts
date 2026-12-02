// New Agent's list follows the engine a start opens in (#19313).
import { describe, expect, it } from "vitest";
import { hostListChoice, hostListKey, listedHost } from "./new-agent-host";

describe("the host New Agent lists (#19313)", () => {
  it("reads the computer's default without a host, another host by name", () => {
    expect(listedHost("orca", "orca")).toBe("");
    expect(listedHost("", "orca")).toBe("");
    expect(listedHost("paseo", "orca")).toBe("paseo");
    // an older hub that names no default: the host a workspace opens in still counts
    expect(listedHost("paseo", "")).toBe("paseo");
    expect(hostListKey("box", "paseo")).not.toBe(hostListKey("box", ""));
  });

  it("keeps a pick the list has, drops one it lacks and brings a dropped one back", () => {
    const paseo = [{ name: "claude-sub" }, { name: "codex-cpa" }, { name: "krcc" }];
    expect(hostListChoice("", false, paseo)).toBe("keep");
    expect(hostListChoice("krcc", false, paseo)).toBe("keep");
    expect(hostListChoice("codex", false, paseo)).toBe("drop");
    expect(hostListChoice("codex", true, paseo)).toBe("drop");
    expect(hostListChoice("codex", true, [{ name: "codex" }, { name: "krcc" }])).toBe("restore");
  });
});

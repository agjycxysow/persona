import assert from "node:assert/strict";
import test from "node:test";
import { DesktopIPCOwner } from "../src/ipc-owner.js";

test("old hub-window cleanup cannot remove a replacement's IPC ownership", () => {
  const owner = new DesktopIPCOwner();
  const oldCleanup = owner.install();
  const newCleanup = owner.install();
  assert.equal(oldCleanup(), false, "the retired window must not remove the replacement's process-wide channels");
  assert.equal(owner.active, true);
  assert.equal(newCleanup(), true, "the current window still owns its cleanup");
  assert.equal(owner.active, false);
  assert.equal(newCleanup(), false, "cleanup is idempotent");
});

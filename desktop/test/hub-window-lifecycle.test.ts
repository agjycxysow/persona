import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import test from "node:test";
import type { BrowserWindow } from "electron";
import { HubWindowLifecycle, installHubBadgeReset } from "../src/hub-window-lifecycle.js";

class FakeHubWindow extends EventEmitter {
  readonly webContents = new EventEmitter();
  readonly window = this as unknown as BrowserWindow;
}

test("setup close and Continue share one hub-window creation across the asynchronous state read", async () => {
  const lifecycle = new HubWindowLifecycle();
  let created = 0;
  let release: (() => void) | undefined;
  const reading = new Promise<void>(done => { release = done; });
  const show = () => lifecycle.show(async () => {
    created++;
    await reading;
    return { id: created };
  });
  const fromClosed = show();
  const fromContinue = show();
  assert.equal(created, 1);
  release!();
  const [first, second] = await Promise.all([fromClosed, fromContinue]);
  assert.equal(first, second);
  assert.equal(created, 1);
});

test("replacement starts a new generation while the previous creation is pending", async () => {
  const lifecycle = new HubWindowLifecycle();
  let rejectOld: ((error: Error) => void) | undefined;
  const old = lifecycle.show(() => new Promise((_, reject) => { rejectOld = reject; }));
  const generation = lifecycle.generation;
  lifecycle.replace();
  const replacement = lifecycle.show(async () => "new hub");
  assert.equal(await replacement, "new hub");
  rejectOld!(new Error("the old window was destroyed"));
  await assert.rejects(old, /destroyed/);
  assert.ok(lifecycle.generation > generation);
});

test("a failed hub-window creation clears its pending state and permits a retry", async () => {
  const lifecycle = new HubWindowLifecycle();
  let calls = 0;
  await assert.rejects(lifecycle.show(async () => { calls++; throw new Error("synthetic load failure"); }));
  await lifecycle.show(async () => { calls++; });
  assert.equal(calls, 2);
});

for (const [emitter, event] of [
  ["renderer", "did-navigate"],
  ["renderer", "render-process-gone"],
  ["renderer", "destroyed"],
  ["window", "closed"],
] as const) {
  test(`${event} clears the previous page's badge`, () => {
    const hub = new FakeHubWindow();
    const badges: number[] = [];
    installHubBadgeReset(hub.window, () => hub.window, (owner, count) => {
      assert.equal(owner, hub.window);
      badges.push(count);
    });

    const source = emitter === "renderer" ? hub.webContents : hub;
    source.emit(event);
    assert.deepEqual(badges, [0]);
  });
}

test("tray hiding, in-page navigation and retired windows leave the live page's badge alone", () => {
  const hub = new FakeHubWindow();
  let active: BrowserWindow | undefined = hub.window;
  const badges: number[] = [];
  installHubBadgeReset(hub.window, () => active, (_owner, count) => badges.push(count));
  hub.emit("close");
  hub.webContents.emit("did-navigate-in-page");
  active = new FakeHubWindow().window;
  hub.webContents.emit("render-process-gone");
  hub.webContents.emit("destroyed");
  hub.emit("closed");
  assert.deepEqual(badges, []);
});

test("a closing window clears its badge even after the connection stops owning it", () => {
  const hub = new FakeHubWindow();
  const badges: number[] = [];
  installHubBadgeReset(hub.window, () => undefined, (_owner, count) => badges.push(count));
  hub.emit("closed");
  assert.deepEqual(badges, [0]);
});

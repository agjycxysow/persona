import assert from "node:assert/strict";
import test from "node:test";
import { chmodSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { homedir, tmpdir } from "node:os";
import { join, posix } from "node:path";
import {
  MAC_BUNDLED_PERSONA_LINK,
  linkInstalled,
  macServiceProfilePath,
  personaLinkDataDir,
  personaLinkEnvironment,
  personaLinkExecutable,
  runPersonaLink,
} from "../src/link.js";

const name = process.platform === "win32" ? "persona-link.exe" : "persona-link";

test("the connector is a fixed separate installation, not a renderer-chosen executable", () => {
  const opts = { env: {}, exists: () => false, readFile: () => { throw new Error("ENOENT"); } };
  assert.equal(personaLinkExecutable(join("home", "example"), opts), join("home", "example", ".persona", "bin", name));
});

test("the connector is looked up in the person's home directory on every platform", () => {
  // Windows has no HOME variable by default; an empty home would make the path relative to the working directory.
  const opts = { env: {}, exists: () => false, readFile: () => { throw new Error("ENOENT"); } };
  assert.equal(personaLinkExecutable(undefined, opts), join(homedir(), ".persona", "bin", name));
  assert.notEqual(homedir(), "");
});

test("mac-service.json, PERSONA_HOME, and macOS bundle fallback resolve cleanly across platforms", () => {
  const home = "/Users/example";
  const customXdg = "/Users/example/xdg";
  const serviceRoot = "/Users/example/.persona-custom";
  const profileFile = macServiceProfilePath(home, { XDG_CONFIG_HOME: customXdg });
  assert.equal(profileFile, "/Users/example/xdg/persona/mac-service.json");

  const files = new Map<string, string>([
    [profileFile, JSON.stringify({ persona_home: serviceRoot })],
  ]);
  const readFile = (p: string): string => {
    const content = files.get(p);
    if (content === undefined) throw new Error(`ENOENT: ${p}`);
    return content;
  };

  const env = { XDG_CONFIG_HOME: customXdg };
  assert.equal(personaLinkDataDir(home, { env, platform: "darwin", readFile }), serviceRoot);
  assert.deepEqual(personaLinkEnvironment(home, { env, platform: "darwin", readFile }), {
    ...env,
    PERSONA_HOME: serviceRoot,
  });

  // Linux/Windows ignore mac-service.json.
  assert.equal(personaLinkDataDir(home, { env, platform: "linux", readFile }), posix.join(home, ".persona"));
  assert.deepEqual(personaLinkEnvironment(home, { env, platform: "linux", readFile }), env);
  assert.equal(personaLinkDataDir("C:\\Users\\example", { env, platform: "win32", readFile }), "C:\\Users\\example\\.persona");
  assert.deepEqual(personaLinkEnvironment("C:\\Users\\example", { env, platform: "win32", readFile }), env);

  // Explicit PERSONA_HOME wins over mac-service.json.
  const explicitRoot = "/Users/example/.persona-explicit";
  const explicitEnv = { ...env, PERSONA_HOME: explicitRoot };
  assert.equal(personaLinkDataDir(home, { env: explicitEnv, platform: "darwin", readFile }), explicitRoot);
  assert.deepEqual(personaLinkEnvironment(home, { env: explicitEnv, platform: "darwin", readFile }), explicitEnv);

  // When <persona_home>/bin/persona-link does not exist, darwin falls back to the app bundle helper.
  const existsBundledOnly = (p: string): boolean => p === MAC_BUNDLED_PERSONA_LINK;
  assert.equal(
    personaLinkExecutable(home, { env, platform: "darwin", readFile, exists: existsBundledOnly }),
    MAC_BUNDLED_PERSONA_LINK,
  );
  assert.equal(
    linkInstalled(home, { env, platform: "darwin", readFile, exists: existsBundledOnly }),
    true,
  );

  // Non-darwin platforms do not fall back to the macOS .app bundle.
  assert.equal(
    personaLinkExecutable(home, { env, platform: "linux", readFile, exists: existsBundledOnly }),
    posix.join(home, ".persona", "bin", "persona-link"),
  );
  assert.equal(
    personaLinkExecutable("C:\\Users\\example", { env, platform: "win32", readFile, exists: existsBundledOnly }),
    "C:\\Users\\example\\.persona\\bin\\persona-link.exe",
  );

  // Existing <persona_home>/bin/persona-link preserves precedence over the bundled helper.
  const installed = posix.join(serviceRoot, "bin", "persona-link");
  const existsBoth = (p: string): boolean => p === installed || p === MAC_BUNDLED_PERSONA_LINK;
  assert.equal(
    personaLinkExecutable(home, { env, platform: "darwin", readFile, exists: existsBoth }),
    installed,
  );
});

test("real filesystem resolution works on host platform and POSIX mac-service files", () => {
  const tempHome = mkdtempSync(join(tmpdir(), "persona-link-test-"));
  try {
    const defaultInstalled = join(tempHome, ".persona", "bin", name);
    mkdirSync(join(tempHome, ".persona", "bin"), { recursive: true });
    writeFileSync(defaultInstalled, "stub", "utf8");
    assert.equal(personaLinkExecutable(tempHome, { env: {} }), defaultInstalled);
    assert.equal(linkInstalled(tempHome, { env: {} }), true);

    if (process.platform !== "win32") {
      const customXdg = join(tempHome, "xdg");
      const serviceRoot = join(tempHome, ".persona-custom");
      const profileFile = macServiceProfilePath(tempHome, { XDG_CONFIG_HOME: customXdg });
      mkdirSync(join(customXdg, "persona"), { recursive: true });
      writeFileSync(profileFile, JSON.stringify({ persona_home: serviceRoot }), "utf8");

      const bundled = join(tempHome, "Applications", "Persona Link.app", "Contents", "Helpers", "persona-link");
      mkdirSync(join(tempHome, "Applications", "Persona Link.app", "Contents", "Helpers"), { recursive: true });
      writeFileSync(bundled, "#!/bin/sh\n", "utf8");
      chmodSync(bundled, 0o755);

      const env = { XDG_CONFIG_HOME: customXdg };
      assert.equal(
        personaLinkExecutable(tempHome, { env, platform: "darwin", bundledExecutable: bundled }),
        bundled,
      );

      const customInstalled = join(serviceRoot, "bin", "persona-link");
      mkdirSync(join(serviceRoot, "bin"), { recursive: true });
      writeFileSync(customInstalled, "#!/bin/sh\n", "utf8");
      chmodSync(customInstalled, 0o755);

      assert.equal(
        personaLinkExecutable(tempHome, { env, platform: "darwin", bundledExecutable: bundled }),
        customInstalled,
      );
    }
  } finally {
    rmSync(tempHome, { recursive: true, force: true });
  }
});

test("invalid mac-service.json payloads fall back cleanly and bundled constant stays canonical", () => {
  assert.equal(MAC_BUNDLED_PERSONA_LINK, "/Applications/Persona Link.app/Contents/Helpers/persona-link");
  for (const bad of ["{bad", "{}", "{\"persona_home\":\"relative\"}", "{\"persona_home\":\"/tmp/../escape\"}", "{\"persona_home\":\"/\"}"]) {
    const exe = personaLinkExecutable("/Users/example", {
      env: {},
      platform: "darwin",
      readFile: () => bad,
      exists: path => path === MAC_BUNDLED_PERSONA_LINK,
    });
    assert.equal(exe, MAC_BUNDLED_PERSONA_LINK);
    assert.equal(
      personaLinkDataDir("/Users/example", { env: {}, platform: "darwin", readFile: () => bad }),
      posix.join("/Users/example", ".persona"),
    );
  }
});

test("personaLinkDataDir expands backslash tilde PERSONA_HOME on win32", () => {
  assert.equal(
    personaLinkDataDir("C:\\Users\\example", { env: { PERSONA_HOME: "~\\custom-persona" }, platform: "win32" }),
    "C:\\Users\\example\\custom-persona",
  );
  assert.equal(
    personaLinkDataDir("C:\\Users\\example", { env: { PERSONA_HOME: "~/custom-persona" }, platform: "win32" }),
    "C:\\Users\\example\\custom-persona",
  );
});

test("runPersonaLink handles missing executables and early-closing helpers without unhandled stdin errors", async () => {
  const tempDir = mkdtempSync(join(tmpdir(), "persona-link-run-"));
  try {
    const missing = await runPersonaLink(
      { action: "pair-active", value: "persona://link?token=example" },
      join(tempDir, "missing-persona-link"),
      {},
    );
    assert.equal(missing.ok, false);

    if (process.platform !== "win32") {
      const earlyExit = join(tempDir, "early-exit");
      writeFileSync(earlyExit, "#!/bin/sh\nexec 0<&-\nsleep 0.05\nexit 1\n", "utf8");
      chmodSync(earlyExit, 0o755);
      const largeToken = "persona://link?token=" + "a".repeat(256 * 1024);
      const result = await runPersonaLink({ action: "pair-active", value: largeToken }, earlyExit, {});
      assert.equal(result.ok, false);
    }
    await new Promise<void>(resolve => setImmediate(resolve));
  } finally {
    rmSync(tempDir, { recursive: true, force: true });
  }
});

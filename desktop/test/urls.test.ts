import { readFileSync } from "node:fs";
import { resolve } from "node:path";
import assert from "node:assert/strict";
import test from "node:test";
import { externalBrowserURL, allowHubPermission, hubRoute, inHub, parseDeepLink, parseHubAddress } from "../src/urls.js";

test("hub session permissions scope media and local-fonts to the configured hub main document", () => {
  const rootHub = parseHubAddress("https://hub.example/");
  const subpathHub = parseHubAddress("https://hub.example/persona");

  assert.equal(allowHubPermission(undefined, "notifications", false, undefined), true);
  assert.equal(allowHubPermission(subpathHub, "notifications", true, "https://other.example/"), true);

  for (const permission of ["media", "local-fonts"]) {
    assert.equal(allowHubPermission(rootHub, permission, true, "https://hub.example/settings"), true, permission);
    assert.equal(allowHubPermission(subpathHub, permission, true, "https://hub.example/persona/"), true, permission);
    assert.equal(allowHubPermission(subpathHub, permission, true, "https://hub.example/persona/settings"), true, permission);
    assert.equal(allowHubPermission(subpathHub, permission, false, "https://hub.example/persona/settings"), false, permission);
    assert.equal(allowHubPermission(subpathHub, permission, true, "https://other.example/persona/settings"), false, permission);
    assert.equal(allowHubPermission(subpathHub, permission, true, "https://hub.example/other/"), false, permission);
    assert.equal(allowHubPermission(subpathHub, permission, true, undefined), false, permission);
    assert.equal(allowHubPermission(undefined, permission, true, "https://hub.example/persona/settings"), false, permission);
  }

  for (const denied of ["geolocation", "clipboard-read", "usb", "openExternal", "unknown"]) {
    assert.equal(allowHubPermission(subpathHub, denied, true, "https://hub.example/persona/settings"), false, denied);
  }
});

test("hub root and reverse-proxy subpath are preserved", () => {
  assert.equal(parseHubAddress("https://hub.example/persona").url.href, "https://hub.example/persona/");
  assert.equal(parseHubAddress("hub.example/persona/").prefix, "/persona/");
  assert.equal(hubRoute(parseHubAddress("https://hub.example/persona"), "/s/computer/session"), "https://hub.example/persona/s/computer/session");
  assert.equal(inHub(parseHubAddress("https://hub.example/persona"), "https://hub.example/persona/api/v1/ws"), true);
  assert.equal(inHub(parseHubAddress("https://hub.example/persona"), "https://hub.example/other"), false);
  assert.equal(inHub(parseHubAddress("https://hub.example/persona"), "https://hub.example.evil.test/persona/"), false);
});

test("hub addresses reject credentials, fragments and arbitrary schemes", () => {
  for (const input of ["file:///tmp/a", "javascript:alert(1)", "https://u:p@hub.example/", "https://hub.example/#a", "https://hub.example/a b", ""]) {
    assert.throws(() => parseHubAddress(input), input);
  }
});

test("external links are restricted to HTTP(S) without credentials", () => {
  assert.equal(externalBrowserURL("https://example.com/a"), "https://example.com/a");
  assert.equal(externalBrowserURL("file:///tmp/a"), undefined);
  assert.equal(externalBrowserURL("javascript:alert(1)"), undefined);
  assert.equal(externalBrowserURL("https://u:p@example.com/"), undefined);
});

test("deep links never auto-pair or navigate to an arbitrary origin", () => {
  assert.deepEqual(parseDeepLink("persona://open?route=%2Fs%2Fcomputer%2Fsession"), { kind: "open", url: "persona://open?route=%2Fs%2Fcomputer%2Fsession", route: "/s/computer/session" });
  assert.equal(parseDeepLink("persona://link?url=https%3A%2F%2Fhub.example")?.kind, "pair-link");
  assert.equal(parseDeepLink("persona://pair?token=temporary")?.kind, "pair-app");
  assert.equal(parseDeepLink("persona://open?route=//evil.test"), undefined);
  assert.equal(parseDeepLink("persona://open?route=https://evil.test"), undefined);
  assert.equal(parseDeepLink("file:///tmp/a"), undefined);
});

test("the route table's app links (spec/fixtures/deep-links): the route handed to the web app, malformed ones refused", () => {
  // docs/protocol/deep-links.md: persona://open<path> is the hub's web path after persona://open; only the keys a page
  // reads go with it (no `hub`, no token), and the web app opens it or says it is no page.
  const fixture = JSON.parse(readFileSync(resolve("../spec/fixtures/deep-links/cases.json"), "utf8")) as {
    parse: { name: string; url: string; route?: string; reason?: string }[];
  };
  let checked = 0;
  for (const c of fixture.parse) {
    if (!c.url.startsWith("persona://open")) continue;
    if (c.route !== undefined) {
      assert.equal(parseDeepLink(c.url)?.route, c.route, c.name);
      checked++;
    } else if (c.reason === "unsafe") {
      assert.equal(parseDeepLink(c.url), undefined, c.name);
      checked++;
    }
  }
  assert.ok(checked >= 8, `only ${checked} cases`);
  assert.deepEqual(parseDeepLink("persona://open/inbox/i-1?manager=m2&token=x#y"), undefined); // a fragment: not a page link
  assert.equal(parseDeepLink("persona://open/settings?tab=extensions&extension=gh&add=1")?.route, "/settings?tab=extensions&extension=gh");
  assert.equal(parseDeepLink("persona://open/s/m/%2F%2Fevil")?.route, "/s/m/%2F%2Fevil"); // escaped: still a path of the hub
});

test("hubRoute preserves query strings, parseDeepLink handles slash/query open forms, and inHub rejects credentials", () => {
  const rootHub = parseHubAddress("https://hub.example/");
  const subpathHub = parseHubAddress("https://hub.example/persona");
  assert.equal(hubRoute(subpathHub, "/settings?tab=extensions&extension=github"), "https://hub.example/persona/settings?tab=extensions&extension=github");
  assert.equal(hubRoute(rootHub, "/s/mac-1/0b5c7e2a?at=uuid%232"), "https://hub.example/s/mac-1/0b5c7e2a?at=uuid%232");
  assert.throws(() => hubRoute(subpathHub, "//evil.test"));

  assert.equal(parseDeepLink("persona://open/?route=%2Fpersona%2Fc-7f3a")?.route, "/persona/c-7f3a");
  assert.equal(parseDeepLink("persona://open/?route=%2Fsettings%3Ftab%3Dmodels%26add%3D1")?.route, "/settings?tab=models");
  assert.equal(parseDeepLink("persona://open?machine=mac-1&session=0b5c7e2a")?.route, "/s/mac-1/0b5c7e2a");
  assert.equal(parseDeepLink("persona://open/?machine=studio%20mac&session=0b5c7e2a&at=msg-1&token=secret")?.route, "/s/studio%20mac/0b5c7e2a?at=msg-1");
  assert.equal(parseDeepLink("persona://open?machine=..&session=0b5c7e2a"), undefined);

  assert.equal(inHub(rootHub, "https://user:pw@hub.example/s/mac-1/0b5c7e2a"), false);
  assert.equal(inHub(subpathHub, "https://user@hub.example/persona/settings"), false);
  assert.equal(allowHubPermission(rootHub, "media", true, "https://user:pw@hub.example/settings"), false);
});

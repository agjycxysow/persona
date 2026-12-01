// Run against a dedicated mock hub with MOCK_LOOSE=1, MOCK_AGENT_ARCHIVES=1, MOCK_SPACE_DIRTY=2,
// MOCK_SESSIONS_LIST=1, MOCK_SESSIONS_CATALOG=1 and MOCK_MANAGERS=1.
// node web/e2e/close-space.mjs <local web URL> <local mock hub URL> <screenshot directory> [Chrome executable]
import assert from "node:assert/strict";
import { mkdirSync } from "node:fs";
import { join } from "node:path";
import { chromium } from "playwright-core";

const [web, hub, output, executable] = process.argv.slice(2);
const large = process.env.PERSONA_CLOSE_SPACE_LARGE === "1";
const loopback = (value) => /^http:\/\/(?:127\.0\.0\.1|localhost):\d+$/.test(value ?? "");
assert(loopback(web) && loopback(hub) && output, "Use dedicated loopback web and mock URLs");
const fixture = await fetch(`${hub}/mock/agent_archives`, { signal: AbortSignal.timeout(3000) });
assert(fixture.ok && (await fixture.json()).archived?.includes("arch-1"), "The dedicated archive mock must be running");
mkdirSync(output, { recursive: true });
const browser = await chromium.launch(executable ? { executablePath: executable } : { channel: "chrome" });

try {
  for (const width of [1440, large ? 320 : 390]) {
    for (const theme of ["light", "dark"]) {
      const tag = `${width}-${theme}`;
      const context = await browser.newContext({ viewport: { width, height: 900 }, hasTouch: width < 768, colorScheme: theme, reducedMotion: "reduce" });
      await context.route("**/*", (route) => {
        const url = new URL(route.request().url());
        return url.origin === web || url.protocol === "data:" ? route.continue() : route.abort();
      });
      await context.addInitScript(({ theme, large }) => {
        localStorage.setItem("persona.token", "synthetic-space-token");
        localStorage.setItem("persona.language", "en");
        localStorage.setItem("persona.theme", theme);
        localStorage.setItem("persona.agentGrouping", "space");
        if (large) localStorage.setItem("persona.text-size", "large");
      }, { theme, large });
      const page = await context.newPage();
      page.setDefaultTimeout(6000);
      const mutations = [];
      let expire = width === 1440 && theme === "light";
      let releaseConfirm;
      const confirmGate = new Promise((resolve) => { releaseConfirm = resolve; });
      await page.route("**/api/v1/machines/*/spaces/close", async (route) => {
        const body = route.request().postDataJSON();
        mutations.push(body);
        if (body.token && expire) {
          expire = false;
          return route.fulfill({ status: 410, json: { code: "preview_expired", error: "The preview expired." } });
        }
        if (body.token) await confirmGate;
        const path = new URL(route.request().url()).pathname;
        const response = await route.fetch({ url: `${hub}${path}`, maxRedirects: 0 });
        return route.fulfill({ response });
      });
      await page.goto(`${web}/agents`);
      const heading = (name) => page.getByRole("button", { name: `Actions for space ${name}`, exact: true }).first();
      const dialog = page.getByRole("dialog");
      const confirm = dialog.getByRole("button", { name: "Close Space", exact: true });
      const action = page.getByRole("menuitem", { name: "Close Space…" });
      const shot = async (name) => {
        assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false);
        if (await dialog.isVisible()) {
          const footerFits = await dialog.evaluate((element) => {
            const { left, right } = element.getBoundingClientRect();
            return [...element.querySelectorAll("[data-dialog-footer] button")].every((button) => {
              const bounds = button.getBoundingClientRect();
              return bounds.left >= left + 8 && bounds.right <= right - 8;
            });
          });
          assert(footerFits, "The dialog footer keeps every button inside its side margins");
        }
        await page.screenshot({ path: join(output, `${tag}-${name}.png`), animations: "disabled" });
      };
      const openMenu = async (name) => {
        await heading(name).click();
        await action.click();
      };
      await openMenu("weather");
      await dialog.getByText("The space can’t be closed right now.").waitFor();
      assert.equal(await confirm.isDisabled(), true);
      assert.equal(mutations.filter((body) => body.token).length, 0);
      await shot("blocked");
      await dialog.getByRole("button", { name: "Cancel" }).click();
      await dialog.waitFor({ state: "hidden" });

      if (width === 1440) {
        // The heading's right click uses the same action as its More button.
        await heading("blog").click({ button: "right" });
        await action.click();
      } else {
        await openMenu("blog");
      }
      await dialog.getByText("2 files have uncommitted changes.", { exact: false }).waitFor();
      assert.equal(await confirm.isEnabled(), true);
      await shot("preview");
      if (width === 1440 && theme === "light") {
        await confirm.click();
        await dialog.getByText("The preview expired.").waitFor();
        assert.equal(await confirm.count(), 0);
        await dialog.getByRole("button", { name: "Refresh preview" }).click();
        await confirm.waitFor();
        assert.equal(await confirm.isEnabled(), true);
      }
      const started = performance.now();
      await confirm.click();
      await dialog.getByText("Closing space…", { exact: true }).waitFor();
      const feedbackMs = Math.round(performance.now() - started);
      assert.equal(await confirm.isDisabled(), true);
      await shot("confirming");
      releaseConfirm();
      const undo = page.getByRole("button", { name: "Undo", exact: true });
      await undo.waitFor();
      const completionMs = Math.round(performance.now() - started);
      await dialog.waitFor({ state: "hidden" });
      await shot("closed");
      await undo.click();
      await page.getByText("Sessions restored. Closed terminals stay closed.").waitFor();
      assert(mutations.some((body) => body.undo_token));
      await shot("undone");
      console.log(`${tag}: blocked → preview → close → undo (feedback ${feedbackMs} ms, including Playwright click; completion ${completionMs} ms, including held receipt and screenshot)`);
      await context.close();
    }
  }
} finally {
  await browser.close();
}

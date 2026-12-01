import { expect, test } from "./fixtures/mock-hub";

// A settings search result for an internal automation row opens the "Advanced automation" fold that holds it: the row
// used to be reachable by search when it was drawn inline, and the search does not name the row in the address.
const ASSISTANT = {
  manager: "assistant",
  machine_id: "demo",
  main: "main-chat",
  notes: "",
  main_supervises_own_tasks: false,
  auto_supervision_mode: "all",
  auto_supervision_messages: true,
  supervision_triage: false,
  delivery_gate: "merged",
  orchestration_policy: "guided",
  claude_interactive: false,
};

test("settings search opens the Advanced automation fold and lands on the row", async ({ openApp }) => {
  const page = await openApp({ path: "/settings?tab=appearance" });
  await page.route("**/api/v1/assistant", (route) => route.fulfill({ json: ASSISTANT }));

  const search = page.getByRole("textbox", { name: "Search settings" });
  const result = page.getByRole("button", { name: /PR\/Issue task closeout gate/ });
  const disclosure = page.locator('[data-settings-group="advanced-automation"] button[aria-expanded]');
  const row = page.locator('[data-settings-row="delivery-gate"]');

  await search.fill("PR/Issue task closeout gate");
  await result.click();
  await expect(page).toHaveURL(/\/settings\?tab=persona$/);
  await expect(disclosure).toHaveAttribute("aria-expanded", "true");
  await expect(row).toBeVisible();
  await expect(row).toContainText("PR/Issue task closeout gate");
  // the search's anchor scrolled it into view and lit it (Settings.tsx's scroll anchor)
  const viewport = page.viewportSize()!;
  const at = await row.boundingBox();
  expect(at).not.toBeNull();
  expect(at!.y).toBeGreaterThanOrEqual(0);
  expect(at!.y + at!.height).toBeLessThanOrEqual(viewport.height);
  expect(await row.evaluate((el) => (el as HTMLElement).style.boxShadow)).toContain("var(--accent)");

  // the search's anchor clears a moment later: the fold stays open
  await page.waitForTimeout(1_500);
  await expect(disclosure).toHaveAttribute("aria-expanded", "true");
  // a manual fold, then the same search again, opens it again
  await disclosure.click();
  await expect(disclosure).toHaveAttribute("aria-expanded", "false");
  await search.fill("PR/Issue task closeout gate");
  await result.click();
  await expect(disclosure).toHaveAttribute("aria-expanded", "true");
  await expect(row).toBeVisible();

  // a direct link still opens it, as before
  await page.goto("/settings?tab=persona#delivery-gate");
  await expect(disclosure).toHaveAttribute("aria-expanded", "true");
  await expect(row).toBeVisible();
});

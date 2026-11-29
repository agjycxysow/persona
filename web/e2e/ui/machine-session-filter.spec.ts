import { expect, MACHINE, test } from "./fixtures/mock-hub";

test("the session filter in machine settings is shared by every computer", async ({ openApp }) => {
  const page = await openApp();
  const other = { ...MACHINE, id: "studio", name: "Studio Mac" };
  let on = false;
  const writes: boolean[] = [];
  await page.route("**/api/v1/machines", (route) => route.fulfill({ json: { machines: [MACHINE, other] } }));
  await page.route("**/api/v1/machines/persona-session-filter", (route) => {
    if (route.request().method() === "PUT") {
      on = route.request().postDataJSON().on;
      writes.push(on);
    }
    return route.fulfill({ json: { on, configured: writes.length > 0 } });
  });

  const openSettings = (id: string) => page.goto(`/machines/${id}/management`);
  const filter = page.getByRole("switch", { name: "Only show Persona sessions" });

  await openSettings(MACHINE.id);
  await expect(filter).toHaveAttribute("aria-checked", "false");
  await filter.click();
  await expect(filter).toBeEnabled();
  await expect(filter).toBeChecked();

  await openSettings(other.id);
  await expect(filter).toBeChecked();
  await filter.press("Space");
  await expect(filter).toBeEnabled();
  await expect(filter).toHaveAttribute("aria-checked", "false");
  await openSettings(MACHINE.id);
  await expect(filter).toHaveAttribute("aria-checked", "false");
  expect(writes).toEqual([true, false]);
});

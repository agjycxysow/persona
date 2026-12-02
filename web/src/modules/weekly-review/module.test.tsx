// @vitest-environment jsdom
// The weekly review's descriptor (#19125): its Settings category and its /reviews page follow the hub's flag
// (module.weekly-review), and its code gives the page and the category it names.
import { afterEach, beforeEach, describe, expect, it } from "vitest";
import { connectModuleHub, MODULES_FEATURE, registerModule, resetModulesForTest } from "../../core/module-host";
import { enabledSettingsTabs } from "../../core/module-settings";
import { getState, reset, subscribe } from "../../lib/store";
import { weeklyReview } from "./module";

beforeEach(() => {
  connectModuleHub(getState, subscribe);
  resetModulesForTest();
  registerModule(weeklyReview);
});
afterEach(() => reset());

describe("the weekly review module", () => {
  it("has no sidebar entry: it lives in Settings and at /reviews", () => {
    expect(weeklyReview.navItems).toBeUndefined();
    expect(weeklyReview.routes?.map((r) => r.base)).toEqual(["reviews"]);
    expect(weeklyReview.i18nNamespaces).toEqual(["weekly-review"]);
  });

  it("lists its Settings category while the hub serves it, and not on a hub that publishes flags without it", () => {
    Object.assign(getState(), { loaded: true, features: [] }); // an older hub: no flags published, on
    expect(enabledSettingsTabs().map((x) => x.key)).toEqual(["weekly-review"]);
    Object.assign(getState(), { loaded: true, features: [MODULES_FEATURE, "module.weekly-review"] });
    expect(enabledSettingsTabs().map((x) => x.key)).toEqual(["weekly-review"]);
    Object.assign(getState(), { loaded: true, features: [MODULES_FEATURE] });
    expect(enabledSettingsTabs()).toEqual([]);
  });

  it("loads the page and the Settings category it names", async () => {
    const code = await weeklyReview.load();
    expect(code.Page).toBeTypeOf("function");
    expect(Object.keys(code.settings ?? {})).toEqual(["weekly-review"]);
  });
});

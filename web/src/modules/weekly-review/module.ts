// The weekly review's descriptor (#19125, docs/assistant/weekly-review.md): its Settings category (the switch, the
// time, the sources, Review my week and the past reviews) and its presenter at /reviews/<id>. No sidebar entry: the
// review comes to the owner (a push, a chat card) and lives in Settings otherwise, so the primary screens stay as they
// are with it off (docs/design/PRINCIPLES.md, principle 2). Its page and strings (weekly-review.json) load on first use.
//
// Its hub flag is module.weekly-review: a hub that publishes module flags turns it off by leaving the flag out.
import { byLanguage, t, type CatalogModule } from "../../i18n";
import { moduleFeature } from "../../core/module-flags";
import type { ModuleDescriptor } from "../../core/module-host";

export const weeklyReview: ModuleDescriptor = {
  id: "weekly-review",
  feature: moduleFeature("weekly-review"),
  title: () => t("settings-features.module_weekly_review"),
  description: () => t("settings-features.module_weekly_review_hint"),
  routes: [{ base: "reviews", title: () => t("app.title_weekly_review") }],
  settingsTabs: [{
    key: "weekly-review", group: "assistant", icon: "history",
    label: () => t("settings-features.module_weekly_review"), hint: () => t("settings-features.module_weekly_review_hint"),
  }],
  i18nNamespaces: ["weekly-review"],
  locales: byLanguage(import.meta.glob<CatalogModule>("../../i18n/locales/*/_meta.json", { query: "?catalog=module-weekly-review" })),
  load: () => Promise.all([import("./ReviewPage"), import("./ReviewSettings")])
    .then(([page, settings]) => ({ Page: page.ReviewPage, settings: { "weekly-review": settings.ReviewSettings } })),
};

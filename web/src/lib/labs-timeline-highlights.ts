// Adapt the selected Assistant's timeline_highlights Labs setting to the Labs form (#18813, #18863).
import { t } from "../i18n";
import { api, ApiError } from "./api";
import { MANAGER_HEADER, sameManager, shownManager } from "./manager-choice";
import { onHubEvent, patchAssistant } from "./store";
import { checkUpdate, CONFIGURATION_VERSION, ConfigurationError, type ConfigurationDocument, type ConfigurationSource } from "./configuration/contract";

const field = "timeline_highlights";
type Settings = { manager?: string; timeline_highlights?: boolean };

function document(manager: string, state: Settings, saved = false): ConfigurationDocument {
  if (state.manager !== manager) throw new ConfigurationError("configuration_unavailable");
  const supported = typeof state.timeline_highlights === "boolean";
  return {
    schema_version: CONFIGURATION_VERSION,
    id: "assistant-timeline-highlights",
    revision: String(state.timeline_highlights),
    title: t("settings-labs.work_area"),
    groups: [{ id: "timeline-highlights", title: t("settings-labs.trial"), fields: [{
      id: field, kind: "toggle", default: false,
      title: t("settings-labs.timeline_highlights_title"), description: t("settings-labs.timeline_highlights_hint"),
      ...(!supported && { read_only: true, disabled_reason: t("settings-labs.timeline_highlights_unsupported") }),
      details: [
        { title: t("settings-labs.scope"), description: t("settings-labs.timeline_highlights_scope") },
        { title: t("settings-labs.activation"), description: t("settings-labs.timeline_highlights_activation") },
        { title: t("settings-labs.rollback"), description: t("settings-labs.timeline_highlights_rollback") },
      ],
    }] }],
    values: { [field]: state.timeline_highlights === true },
    ...(saved && { notices: { [field]: { kind: "info", message: t("settings-labs.timeline_highlights_saved") } } }),
  };
}

export function timelineHighlightsLabsSource(manager: string): ConfigurationSource {
  const headers = { [MANAGER_HEADER]: manager };
  return {
    key: `labs:assistant-timeline-highlights:${manager}`,
    subscribe: (changed) => onHubEvent("assistant_settings", (event) => {
      if (event.manager === manager) changed();
    }),
    read: async (signal) => document(manager, await api<Settings>("/assistant", { headers, signal })),
    update: async (update, signal) => {
      const expected = update.revision === "true";
      const refused = checkUpdate(document(manager, { manager, timeline_highlights: expected }), update);
      if (refused) throw refused;
      const value = update.reset?.includes(field) ? false : update.changes?.[field];
      try {
        const state = await api<Settings>("/assistant", { method: "PUT", headers, signal,
          json: { timeline_highlights: value, expected_timeline_highlights: expected } });
        if (state.timeline_highlights !== value) throw new ConfigurationError("configuration_unavailable");
        if (sameManager(manager, shownManager())) patchAssistant({ timeline_highlights: state.timeline_highlights === true });
        return document(manager, state, true);
      } catch (e) {
        if (e instanceof ApiError) throw ConfigurationError.fromBody(e.body, e.status);
        throw e;
      }
    },
  };
}

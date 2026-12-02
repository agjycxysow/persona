import { afterEach, expect, it, vi } from "vitest";
import { api, ApiError } from "./api";
import { MANAGER_HEADER } from "./manager-choice";
import { parseDocument } from "./configuration/contract";
import { timelineHighlightsLabsSource } from "./labs-timeline-highlights";
import { t } from "../i18n";

vi.mock("./api", async (original) => ({ ...await original<typeof import("./api")>(), api: vi.fn() }));
afterEach(() => vi.resetAllMocks());

it("binds the Labs read, save, and reset to the manager whose form was opened", async () => {
  const manager = "example";
  const source = timelineHighlightsLabsSource(manager);
  expect(source.key).toBe(`labs:assistant-timeline-highlights:${manager}`);
  const request = vi.mocked(api);
  request.mockResolvedValueOnce({ manager, timeline_highlights: false });
  const { doc } = parseDocument(await source.read());
  expect(doc.id).toBe("assistant-timeline-highlights");
  expect(doc.values.timeline_highlights).toBe(false);
  expect(doc.groups[0].fields[0]).toMatchObject({ default: false });
  expect(doc.groups[0].fields[0].details?.map((d) => d.title)).toEqual([
    t("settings-labs.scope"),
    t("settings-labs.activation"),
    t("settings-labs.rollback"),
  ]);
  expect(request).toHaveBeenCalledWith("/assistant", expect.objectContaining({ headers: { [MANAGER_HEADER]: manager } }));
  request.mockResolvedValueOnce({ manager, timeline_highlights: true });
  const { doc: saved } = parseDocument(await source.update({ ...doc, changes: { timeline_highlights: true } }));
  expect(saved.values.timeline_highlights).toBe(true);
  expect(saved.notices?.timeline_highlights?.kind).toBe("info");
  expect(request).toHaveBeenLastCalledWith("/assistant", expect.objectContaining({
    headers: { [MANAGER_HEADER]: manager }, json: { timeline_highlights: true, expected_timeline_highlights: false },
  }));
  request.mockResolvedValueOnce({ manager, timeline_highlights: false });
  expect(parseDocument(await source.update({ ...saved, reset: ["timeline_highlights"] })).doc.values.timeline_highlights).toBe(false);
  expect(request).toHaveBeenLastCalledWith("/assistant", expect.objectContaining({
    json: { timeline_highlights: false, expected_timeline_highlights: true },
  }));
});

it("leaves older managers read-only, reports unconfirmed saves, and surfaces 409 conflicts", async () => {
  const source = timelineHighlightsLabsSource("example");
  vi.mocked(api).mockResolvedValueOnce({ manager: "example" });
  const { doc } = parseDocument(await source.read());
  expect(doc.groups[0].fields[0].read_only).toBe(true);
  expect(doc.values.timeline_highlights).toBe(false);
  expect(doc.groups[0].fields[0].disabled_reason).toBe(t("settings-labs.timeline_highlights_unsupported"));

  vi.mocked(api).mockResolvedValueOnce({ manager: "other", timeline_highlights: true });
  await expect(source.update({ schema_version: 1, id: doc.id, revision: "false", changes: { timeline_highlights: true } }))
    .rejects.toMatchObject({ code: "configuration_unavailable" });

  vi.mocked(api).mockRejectedValueOnce(new ApiError(409, "timeline_highlights setting changed", { code: "configuration_conflict", error: "timeline_highlights setting changed" }));
  await expect(source.update({ schema_version: 1, id: doc.id, revision: "false", changes: { timeline_highlights: true } }))
    .rejects.toMatchObject({ code: "configuration_conflict" });
});

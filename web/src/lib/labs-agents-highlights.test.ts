import { afterEach, expect, it, vi } from "vitest";
import { t } from "../i18n";
import { api, ApiError } from "./api";
import { parseDocument } from "./configuration/contract";
import { agentsHighlightsLabsSource } from "./labs-agents-highlights";
import { MANAGER_HEADER } from "./manager-choice";

vi.mock("./api", async (original) => ({ ...await original<typeof import("./api")>(), api: vi.fn() }));
afterEach(() => vi.resetAllMocks());

it("binds the Labs read, save, and reset to the manager whose form was opened", async () => {
  const manager = "example";
  const source = agentsHighlightsLabsSource(manager);
  expect(source.key).toBe(`labs:assistant-agents-highlights:${manager}`);
  const request = vi.mocked(api);
  request.mockResolvedValueOnce({ manager, agents_highlights: false });
  const { doc } = parseDocument(await source.read());
  expect(doc.id).toBe("assistant-agents-highlights");
  expect(doc.values.agents_highlights).toBe(false);
  expect(doc.groups[0].fields[0]).toMatchObject({ default: false });
  expect(doc.groups[0].fields[0].details?.map((d) => d.title)).toEqual([
    t("settings-labs.scope"),
    t("settings-labs.activation"),
    t("settings-labs.rollback"),
  ]);
  expect(request).toHaveBeenCalledWith("/assistant", expect.objectContaining({ headers: { [MANAGER_HEADER]: manager } }));

  request.mockResolvedValueOnce({ manager, agents_highlights: true });
  const { doc: saved } = parseDocument(await source.update({ ...doc, changes: { agents_highlights: true } }));
  expect(saved.values.agents_highlights).toBe(true);
  expect(saved.notices?.agents_highlights?.kind).toBe("info");
  expect(request).toHaveBeenLastCalledWith("/assistant", expect.objectContaining({
    headers: { [MANAGER_HEADER]: manager },
    json: { agents_highlights: true, expected_agents_highlights: false },
  }));

  request.mockResolvedValueOnce({ manager, agents_highlights: false });
  expect(parseDocument(await source.update({ ...saved, reset: ["agents_highlights"] })).doc.values.agents_highlights).toBe(false);
  expect(request).toHaveBeenLastCalledWith("/assistant", expect.objectContaining({
    json: { agents_highlights: false, expected_agents_highlights: true },
  }));
});

it("leaves older managers read-only, reports unconfirmed saves, and surfaces 409 conflicts", async () => {
  const source = agentsHighlightsLabsSource("example");
  vi.mocked(api).mockResolvedValueOnce({ manager: "example" });
  const { doc } = parseDocument(await source.read());
  expect(doc.groups[0].fields[0].read_only).toBe(true);
  expect(doc.values.agents_highlights).toBe(false);
  expect(doc.groups[0].fields[0].disabled_reason).toBe(t("settings-labs.agents_highlights_unsupported"));

  vi.mocked(api).mockResolvedValueOnce({ manager: "other", agents_highlights: true });
  await expect(source.update({ schema_version: 1, id: doc.id, revision: "false", changes: { agents_highlights: true } }))
    .rejects.toMatchObject({ code: "configuration_unavailable" });

  vi.mocked(api).mockRejectedValueOnce(new ApiError(409, "agents_highlights setting changed", { code: "configuration_conflict", error: "agents_highlights setting changed" }));
  await expect(source.update({ schema_version: 1, id: doc.id, revision: "false", changes: { agents_highlights: true } }))
    .rejects.toMatchObject({ code: "configuration_conflict" });
});

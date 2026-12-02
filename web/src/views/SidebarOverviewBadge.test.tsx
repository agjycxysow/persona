// @vitest-environment jsdom
// Overview and Inbox badges say what they count in their tooltip and to a screen reader in every shipped language.
import { act } from "react";
import { createRoot, type Root } from "react-dom/client";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
vi.hoisted(() => {
  globalThis.ResizeObserver ??= class { observe() {} unobserve() {} disconnect() {} } as unknown as typeof ResizeObserver;
  window.matchMedia ??= ((query: string) => ({ matches: false, media: query, onchange: null, addEventListener() {}, removeEventListener() {}, addListener() {}, removeListener() {}, dispatchEvent: () => false })) as typeof window.matchMedia;
});
import { initI18n, t } from "../i18n";
import { resetInboxForTests } from "../lib/inbox";
import { resetManagerChoice } from "../lib/manager-choice";
import { resetRoster } from "../lib/managers";
import { getState, reset } from "../lib/store";
import type { Session } from "../lib/types";
import { NavGrid, Sidebar, SidebarRail, useNavPages } from "./Sidebar";

(globalThis as { IS_REACT_ACT_ENVIRONMENT?: boolean }).IS_REACT_ACT_ENVIRONMENT = true;
const at = "2026-01-01T00:00:00Z";
const agent: Session = { machine_id: "mac", session_id: "waiting", title: "Waiting agent", cwd: "/work", status: "idle", state: "needs_you", updated_at: at };
const inboxItem = { id: "unread", source: "mail", account: "example", account_name: "Example mail", kind: "mail", title: "Unread example", preview: "Synthetic", tier: "action", read: false, count: 1, updated_at: at };
let host: HTMLDivElement;
let root: Root;
const flush = async () => { for (let i = 0; i < 6; i++) await act(async () => { await Promise.resolve(); }); };
const link = (path: string) => host.querySelector<HTMLAnchorElement>(`a[href="${path}"]`)!;
function DrawerPages() {
  const { pages } = useNavPages();
  return <NavGrid pages={pages} activeKey="home" go={() => () => {}} />;
}

beforeEach(() => {
  localStorage.clear();
  vi.stubGlobal("fetch", vi.fn((input: RequestInfo | URL) => {
    const path = new URL(String(input), "http://localhost").pathname;
    const body = path.endsWith("/inbox") ? { items: [inboxItem] } : {};
    return Promise.resolve(new Response(JSON.stringify(body), { status: 200, headers: { "Content-Type": "application/json" } }));
  }));
  Object.assign(getState(), { sessions: { mac: [agent] }, sessionSummaries: [], interactions: [], features: [], loaded: true });
  host = document.createElement("div");
  document.body.append(host);
  root = createRoot(host);
});

afterEach(async () => {
  await act(async () => root.unmount());
  host.remove();
  reset();
  resetInboxForTests();
  resetRoster();
  resetManagerChoice();
  vi.unstubAllGlobals();
  localStorage.clear();
  await initI18n("zh-Hans");
});

describe("sidebar count explanations", () => {
  it.each([
    { lang: "en", page: "Overview", said: "1 agent needs you" },
    { lang: "zh-Hans", page: "总览", said: "有 1 个 Agent 需要你处理" },
    { lang: "ja", page: "概要", said: "あなたの対応が必要なエージェント 1件" },
  ] as const)("explains Overview and Inbox in $lang", async ({ lang, page, said }) => {
    await initI18n(lang);
    expect(t("sidebar.home_badge_title", { count: 1 })).toBe(said);
    act(() => root.render(<Sidebar route={{ name: "home" }} onSearch={() => {}} onNewAgent={() => {}} />));
    await flush();

    // the page list's row: the count at its end in the attention tone (the digit hidden from a screen reader), its words
    // in the tooltip and, unseen, after the page's name, so the row is spoken as the name and what the count means
    const badge = (a: HTMLAnchorElement) => [...a.querySelectorAll("span[aria-hidden]")].find((el) => el.textContent === "1" && el.childElementCount === 0)?.parentElement;
    const home = link("/overview");
    expect(home.title).toBe(said);
    expect(home.querySelector(".sr-only")?.textContent).toBe(said);
    expect(home.textContent).toBe(`${page}1${said}`);
    expect(badge(home)?.className).toContain("text-attention");

    const inboxSaid = t("sidebar.inbox_badge_title", { count: 1 });
    const inbox = link("/inbox");
    expect(inbox.title).toBe(inboxSaid);
    expect(inbox.querySelector(".sr-only")?.textContent).toBe(inboxSaid);
    expect(inbox.textContent).toBe(`${t("sidebar.nav_inbox")}1${inboxSaid}`);
    expect(badge(inbox)?.className).toContain("text-attention");

    act(() => root.render(<SidebarRail route={{ name: "home" }} onSearch={() => {}} onNewAgent={() => {}} />));
    await flush();
    expect(link("/overview").getAttribute("aria-label")).toBe(`${page} ${said}`);
    expect(link("/inbox").getAttribute("aria-label")).toBe(`${t("sidebar.nav_inbox")} ${inboxSaid}`);

    act(() => root.render(<DrawerPages />));
    await flush();
    expect(link("/overview").getAttribute("aria-label")).toBe(`${page} ${said}`);
  });
});

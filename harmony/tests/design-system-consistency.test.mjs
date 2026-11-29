import test from 'node:test';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { stripTypeScriptTypes } from 'node:module';

const etsRoot = new URL('../entry/src/main/ets/', import.meta.url);
const resRoot = new URL('../entry/src/main/resources/', import.meta.url);

const readEts = (rel) => readFileSync(new URL(rel, etsRoot), 'utf8');
const listEtsFiles = (dir = etsRoot, prefix = '') => {
  const out = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      out.push(...listEtsFiles(new URL(entry.name + '/', dir), `${prefix}${entry.name}/`));
    } else if (entry.name.endsWith('.ets') || entry.name.endsWith('.ts')) {
      out.push(`${prefix}${entry.name}`);
    }
  }
  return out;
};
const readColorMap = (mode, onlyFile = '') => {
  const dir = new URL(`${mode}/element/`, resRoot);
  const files = onlyFile ? [onlyFile] : readdirSync(dir).filter((name) => name.endsWith('.json'));
  const map = new Map();
  for (const file of files) {
    const parsed = JSON.parse(readFileSync(new URL(file, dir), 'utf8'));
    if (!Array.isArray(parsed.color)) continue;
    for (const entry of parsed.color) {
      assert.equal(map.has(entry.name), false, `${mode}/element/${file} has duplicate key: ${entry.name}`);
      map.set(entry.name, entry.value);
    }
  }
  return map;
};

test('Colors.ets semantic app.color.* tokens exist in both base and dark color.json with expected pairs', () => {
  const allLight = readColorMap('base');
  const allDark = readColorMap('dark');
  const light = readColorMap('base', 'color.json');
  const dark = readColorMap('dark', 'color.json');
  const colorsSrc = readEts('design/Colors.ets');

  const refs = [...colorsSrc.matchAll(/\$r\('app\.color\.([a-z0-9_]+)'\)/g)].map((m) => m[1]);
  assert.ok(refs.length >= 30, 'expected semantic app.color.* references in Colors.ets');
  for (const name of refs) {
    assert.equal(allLight.has(name), true, `base/element/*.json missing ${name}`);
    assert.equal(allDark.has(name), true, `dark/element/*.json missing ${name}`);
  }

  for (const file of listEtsFiles()) {
    const src = readEts(file);
    for (const match of src.matchAll(/\$r\('app\.color\.([a-z0-9_]+)'\)/g)) {
      const name = match[1];
      assert.equal(allLight.has(name), true, `${file}: base/element/*.json missing ${name}`);
      assert.equal(allDark.has(name), true, `${file}: dark/element/*.json missing ${name}`);
      assert.match(allLight.get(name), /^#[0-9A-Fa-f]{6,8}$/, `base invalid hex for ${name}`);
      assert.match(allDark.get(name), /^#[0-9A-Fa-f]{6,8}$/, `dark invalid hex for ${name}`);
    }
  }

  const expectedNormalized = [
    ['needsWash', 'persona_needs_wash', '#1A0064C8', '#29409CFF'],
    ['workingWash', 'persona_working_wash', '#1A9B5500', '#28FFB224'],
    ['unreadWash', 'persona_unread_wash', '#161D7A4C', '#244CC38A'],
    ['dangerWash', 'persona_danger_wash', '#16BA1A1A', '#28FF453A'],
    ['aiWash', 'persona_ai_wash', '#165B4FD6', '#26B0A8FF'],
    ['tealWash', 'persona_teal_wash', '#16087F8C', '#2663D3DF'],
    ['pressOverlay', 'persona_press_overlay', '#0E000000', '#1FFFFFFF'],
    ['elevatedGlass', 'persona_elevated_glass', '#E6FFFFFF', '#CC1C1C1E'],
    ['hairlineGlass', 'persona_hairline_glass', '#14000000', '#28FFFFFF'],
    ['toastSurface', 'persona_toast_surface', '#F5FFFFFF', '#EB1C1C1E'],
    ['codeSurface', 'persona_code_surface', '#F4F5F7', '#1C1C1E'],
    ['subtleScrim', 'persona_subtle_scrim', '#33000000', '#73000000']
  ];

  for (const [prop, resource, lightHex, darkHex] of expectedNormalized) {
    assert.equal(light.get(resource), lightHex, `light ${resource}`);
    assert.equal(dark.get(resource), darkHex, `dark ${resource}`);
    assert.match(colorsSrc, new RegExp(`readonly\\s+${prop}\\s*:\\s*ResourceColor\\s*=\\s*\\$r\\('app\\.color\\.${resource}'\\)`));
  }
});

test('normalized surfaces and PhoneStyle contain zero hardcoded hex color literals', () => {
  const guardedFiles = [
    'components/QuickCommandSheet.ets',
    'components/FoldInspectorPanel.ets',
    'components/ComposerTopStrip.ets',
    'components/FloatingToastOverlay.ets',
    'components/WorkStepsCard.ets',
    'components/AssistantWelcome.ets',
    'components/LiveViewSettingsCard.ets',
    'components/XiaoYiSettingsPage.ets',
    'components/MarkdownText.ets',
    'design/PhoneStyle.ets',
    'design/NormalizedPrimitives.ets',
    'components/SessionTools.ets',
    'components/TodoWorkspacePage.ets',
    'components/StarredMessagesSheet.ets',
    'components/ChatExportSheet.ets',
    'components/ArchivedConversationsSheet.ets',
    'components/StandingAuthSheet.ets',
    'components/AlwaysGrantsSection.ets',
    'components/AssistantSearchSheet.ets',
    'components/AutoConversationsSheet.ets',
    'components/AssistantCards.ets',
    'components/KnowledgeWorkspacePage.ets',
    'components/InboxWorkspacePage.ets',
    'components/HealthWorkspacePage.ets',
    'components/HealthToday.ets',
    'components/HealthConversationHistory.ets',
    'components/TokenUsageSheet.ets',
    'components/PersonalAgentsSheet.ets',
    'components/MachineSubscriptionCards.ets',
    'components/AgentListPage.ets',
    'components/ProjectsPage.ets',
    'components/SettingsDirectory.ets',
    'components/SettingsPage.ets',
    'components/TodoStageBar.ets',
    'components/TodoDecisionsSection.ets',
    'components/RuleSuggestionBar.ets',
    'components/PhonePairingForm.ets',
    'components/PhoneFirstRun.ets',
    'components/PhoneMessageLift.ets',
    'components/SpacesSheet.ets',
    'components/DirectionsSheet.ets',
    'components/PushInterceptsSheet.ets',
    'components/OwnerApprovalSheet.ets',
    'components/StorageUsageSheet.ets',
    'components/ConnectorThreadSheet.ets',
    'components/FileInfoSheet.ets',
    'components/SessionComposerModeChip.ets',
    'models/KnowledgeListPresentation.ets'
  ];

  for (const file of guardedFiles) {
    const src = readEts(file);
    const matches = src.match(/#[0-9A-Fa-f]{6,8}\b/g) || [];
    assert.deepEqual(matches, [], `${file} still has hardcoded hex literals: ${matches.join(', ')}`);
  }
});

test('Tokens typography, 5-tier radii, 4vp spacing, and control sizes align with iOS Theme', () => {
  const tokensSrc = readEts('design/Tokens.ets');
  const Tokens = new Function(
    'return ' + stripTypeScriptTypes(tokensSrc.slice(tokensSrc.indexOf('export class Tokens')).replace('export class ', 'class '))
  )();

  const expected = {
    typeDisplay: 28,
    typeTitle: 22,
    typeHeading: 17,
    typeBody: 17,
    typeSecondary: 15,
    typeCaption: 13,
    typeSectionHeader: 13,
    typeLabel: 12,
    typeCode: 13,
    lineHeightDisplay: 34,
    lineHeightTitle: 28,
    lineHeightHeading: 22,
    lineHeightBody: 24,
    lineHeightSecondary: 21,
    lineHeightCaption: 18,
    lineHeightLabel: 16,
    radiusBadge: 6,
    radiusControl: 10,
    radiusCard: 14,
    radiusSheetCard: 20,
    radiusBubble: 20,
    radiusPanel: 22,
    radiusCapsule: 999,
    spaceXxs: 2,
    spaceXs: 4,
    spaceSm: 6,
    spaceS: 8,
    spaceM: 12,
    spaceL: 16,
    spaceXl: 24,
    controlCompact: 36,
    controlBar: 44,
    controlTouch: 48,
    // Legacy invariants preserved
    card: 20,
    body: 17,
    meta: 14,
    title: 20,
    touch: 48
  };

  for (const [key, value] of Object.entries(expected)) {
    assert.equal(Tokens[key], value, `Tokens.${key}`);
  }
});

test('NormalizedPrimitives defines PersonaSheetHeader, PersonaStatusPill, and PersonaSectionLabel with >=44vp touch targets', () => {
  const src = readEts('design/NormalizedPrimitives.ets');
  assert.match(src, /export struct PersonaSheetHeader/);
  assert.match(src, /export struct PersonaStatusPill/);
  assert.match(src, /export struct PersonaSectionLabel/);
  assert.match(src, /controlDiameter:\s*Tokens\.controlBar/);
  assert.match(src, /minWidth:\s*Tokens\.controlBar,\s*minHeight:\s*Tokens\.controlBar/);
  assert.match(src, /ButtonStyles\.touchRegion\(Tokens\.controlBar\)/);
  assert.match(src, /Tokens\.typeHeading/);
  assert.match(src, /Tokens\.typeSectionHeader/);
  assert.match(src, /Tokens\.typeLabel/);
  assert.match(src, /Colors\.hairlineGlass/);

  const sheet = readEts('components/QuickCommandSheet.ets');
  assert.match(sheet, /PersonaSheetHeader\(/);
  assert.match(sheet, /PersonaStatusPill\(/);
  assert.match(sheet, /PersonaSectionLabel\(/);
  assert.match(sheet, /closeIdentity:\s*'quick\.palette\.close'/);
  assert.match(sheet, /id\('quick\.palette\.search'\)/);
  assert.match(sheet, /id\('quick\.palette\.sheet'\)/);
});

test('InteractionDecisionForm prevents Plan header and Auto-Accept Edits dock truncation and uses design tokens', () => {
  const form = readEts('components/InteractionDecisionForm.ets');
  const header = form.slice(form.indexOf('@Builder taskHeader()'), form.indexOf('private approveTaskPlan'));
  assert.doesNotMatch(header, /interaction\.task\.skip_unavailable/);

  const secondary = form.slice(form.indexOf('@Builder dockSecondary('), form.indexOf('@Builder beautifulPlanChoice('));
  assert.match(secondary, /constraintSize\(\{\s*minHeight:\s*Math\.max\(Tokens\.controlBar,\s*this\.dockActionSize\(false\)\)/);
  assert.match(secondary, /fontSize\(Tokens\.typeSecondary\)/);
  assert.match(secondary, /labelStyle\(\{\s*maxLines:\s*2,\s*minFontSize:\s*12,\s*maxFontSize:\s*Tokens\.typeSecondary,\s*overflow:\s*TextOverflow\.Ellipsis\s*\}\)/);
  assert.match(form, /Colors\.pressOverlay/);
  assert.match(form, /Colors\.hairlineGlass/);
});

test('Wave 5 visual polish fixes: ellipsis dots, Starred MarkdownText, wrapping Todo status row, and native Status icon', () => {
  const strip = readEts('components/ComposerTopStrip.ets');
  assert.doesNotMatch(strip, /\$r\('sys\.symbol\.more'\)/);
  assert.match(strip, /id\('composer\.queue\.more\.' \+ item\.id\)/);

  const starred = readEts('components/StarredMessagesSheet.ets');
  assert.match(starred, /MarkdownText\(\{/);
  assert.match(starred, /id\('starred\.snapshot\.text\.' \+ star\.id\)/);

  const todo = readEts('components/TodoWorkspacePage.ets');
  const statusWords = todo.slice(todo.indexOf('@Builder phoneStatusWords('), todo.indexOf('@Builder seenChip('));
  assert.match(statusWords, /Flex\(\{\s*wrap:\s*FlexWrap\.Wrap/);
  const listControls = todo.slice(todo.indexOf('@Builder phoneListControls('), todo.indexOf('@Builder listContent('));
  assert.match(listControls, /SymbolGlyph\(\$r\('sys\.symbol\.list_checkmark'\)\)/);
  assert.match(listControls, /borderRadius\(Tokens\.radiusCapsule\)/);

  const index = readEts('pages/Index.ets');
  const slimHeader = index.slice(index.indexOf('@Builder slimSessionHeader('), index.indexOf('@Computed get floatingDraftHeader'));
  assert.match(slimHeader, /Colors\.elevatedGlass/);
  assert.match(slimHeader, /Colors\.hairlineGlass/);
  assert.match(slimHeader, /ButtonStyles\.touchRegion/);
});

test('all 4 locale string.json files (base, en_US, zh_CN, ja_JP) have identical unique key sets', () => {
  const locales = ['base', 'en_US', 'zh_CN', 'ja_JP'];
  const keySets = new Map();
  for (const loc of locales) {
    const parsed = JSON.parse(readFileSync(new URL(`${loc}/element/string.json`, resRoot), 'utf8'));
    assert.ok(Array.isArray(parsed.string), `${loc} string.json missing string array`);
    const seen = new Set();
    for (const entry of parsed.string) {
      assert.equal(typeof entry.name, 'string');
      assert.equal(seen.has(entry.name), false, `${loc}/element/string.json has duplicate key: ${entry.name}`);
      seen.add(entry.name);
    }
    keySets.set(loc, seen);
  }
  const baseKeys = keySets.get('base');
  for (const loc of ['en_US', 'zh_CN', 'ja_JP']) {
    const locKeys = keySets.get(loc);
    const missing = [...baseKeys].filter((k) => !locKeys.has(k));
    const extra = [...locKeys].filter((k) => !baseKeys.has(k));
    assert.deepEqual(missing, [], `${loc} missing keys vs base`);
    assert.deepEqual(extra, [], `${loc} extra keys vs base`);
  }
});

test('Wave 9: clipMarkdownPreview preserves tables & closes fences, formatSearchSnippet strips Markdown with remapped highlights', async () => {
  const { clipMarkdownPreview } = await import('../entry/src/main/ets/core/StarredMessages.ts');
  const { formatSearchSnippet, assistantSearchSnippetParts } = await import('../entry/src/main/ets/core/AssistantSearch.ts');

  // 3-row Markdown table from DemoRepository (7 lines total, 255 chars) stays intact without dangling '| Diff review |'
  const threeRowTable = 'Start with the release checks, then confirm the changelog and open issues.\n\n| Area | Status | Notes |\n| --- | --- | --- |\n| Host tests | Pass | 42/42 suites green |\n| Diff review | Needs You | Awaiting plan sign-off |\n| Docs | Working | Changelog draft in progress |';
  const clippedShortTable = clipMarkdownPreview(threeRowTable);
  assert.equal(clippedShortTable.truncated, false);
  assert.equal(clippedShortTable.preview, threeRowTable);

  // Table followed by extra prose stays complete while trailing prose is clipped cleanly
  const tablePlusTrailing = threeRowTable + '\n\nFollow up after the final tag.\nAnother line.\nOne more line.';
  const clippedWithTail = clipMarkdownPreview(tablePlusTrailing);
  assert.equal(clippedWithTail.truncated, true);
  assert.ok(clippedWithTail.preview.includes('| Docs | Working | Changelog draft in progress |'));
  assert.ok(!clippedWithTail.preview.includes('|…'));

  // Large table (>3 remaining rows) never slices mid-row
  const longTable = [
    '| Col A | Col B |',
    '| --- | --- |',
    '| R1 | V1 |',
    '| R2 | V2 |',
    '| R3 | V3 |',
    '| R4 | V4 |',
    '| R5 | V5 |',
    '| R6 | V6 |',
    '| R7 | V7 |',
    '| R8 | V8 |',
    '| R9 | V9 |',
    '| R10 | V10 |'
  ].join('\n');
  const clippedLongTable = clipMarkdownPreview(longTable);
  assert.equal(clippedLongTable.truncated, true);
  assert.ok(clippedLongTable.preview.endsWith('|\n…'));

  // Header-only table cut after intro stops cleanly BEFORE the incomplete table
  const introPlusTable = [
    'Line 1',
    'Line 2',
    'Line 3',
    'Line 4',
    '| Col A | Col B |',
    '| --- | --- |',
    '| R1 | V1 |',
    '| R2 | V2 |',
    '| R3 | V3 |',
    '| R4 | V4 |'
  ].join('\n');
  const clippedBeforeTable = clipMarkdownPreview(introPlusTable);
  assert.equal(clippedBeforeTable.truncated, true);
  assert.equal(clippedBeforeTable.preview.includes('| Col A |'), false);

  // Unclosed triple-backtick code fence gets closed cleanly
  const fencedCode = [
    'Here is the script:',
    '```ts',
    'const a = 1;',
    'const b = 2;',
    'const c = 3;',
    'const d = 4;',
    'const e = 5;'
  ].join('\n');
  const clippedFence = clipMarkdownPreview(fencedCode);
  assert.equal(clippedFence.truncated, true);
  assert.ok(clippedFence.preview.includes('\n```\n…'));

  // formatSearchSnippet strips **, __, *, `, and leading #+ while remapping highlight ranges accurately
  const rawSnippet = '### *Review release checks* - **Machines** & `quota_limit` __done__';
  const reviewStart = rawSnippet.indexOf('Review');
  const machinesStart = rawSnippet.indexOf('Machines');
  const quotaStart = rawSnippet.indexOf('quota_limit');
  const doneStart = rawSnippet.indexOf('done');
  const formatted = formatSearchSnippet(rawSnippet, [
    [reviewStart, reviewStart + 'Review'.length],
    [machinesStart, machinesStart + 'Machines'.length],
    [quotaStart, quotaStart + 'quota_limit'.length],
    [doneStart, doneStart + 'done'.length]
  ]);
  assert.equal(formatted.text, 'Review release checks - Machines & quota_limit done');
  assert.deepEqual(
    formatted.ranges.map(([s, e]) => formatted.text.slice(s, e)),
    ['Review', 'Machines', 'quota_limit', 'done']
  );

  const parts = assistantSearchSnippetParts('*Review release checks* - **Machines**', [[1, 7], [28, 36]], 1);
  assert.ok(parts.some((p) => p.matched && p.text === 'Review'));
  assert.ok(parts.some((p) => p.matched && p.text === 'Machines'));
  assert.equal(parts.some((p) => p.text.includes('*')), false);
});

test('Wave 9: Phone recording detail, Todo detail footer fog, Assistant tray edge fade, and search snippet wiring', () => {
  const kb = readEts('components/KnowledgeWorkspacePage.ets');
  const recScroll = kb.slice(kb.indexOf('@Builder recordingDetailScroll('), kb.indexOf('@Builder detailContent('));
  assert.match(recScroll, /if \(this\.phoneRecordingDetail\)[\s\S]*this\.recordingSection\(/);
  assert.match(kb, /\.id\('knowledge\.recording\.minutes'\)/);
  assert.match(kb, /\.id\('knowledge\.recording\.review_toggle'\)/);

  const todo = readEts('components/TodoWorkspacePage.ets');
  assert.match(todo, /detailBottomReserve\(\)/);
  assert.match(todo, /this\.detailFooterHeight\(\) \* 2 \+ 32/);
  assert.match(todo, /Colors\.canvasFogStart/);
  assert.match(todo, /Colors\.canvasFogEnd/);
  assert.match(todo, /\.id\('todo\.detail\.footer_fog'\)/);

  const cards = readEts('components/AssistantCards.ets');
  assert.match(cards, /GradientDirection\.Right/);
  assert.match(cards, /Colors\.canvasFogStart/);
  assert.match(cards, /Colors\.canvas/);
  assert.match(cards, /\.id\('chat\.tasks\.edge_fade'\)/);

  const starred = readEts('components/StarredMessagesSheet.ets');
  assert.match(starred, /clipMarkdownPreview\(/);

  const search = readEts('components/AssistantSearchSheet.ets');
  assert.match(search, /formatSearchSnippet\(/);
  assert.match(search, /searchHitRanges\(/);
});

test('Wave 10: Spaces, Directions, PushIntercepts, OwnerApproval, and StorageUsage sheets use normalized primitives and >=44vp targets', () => {
  const sheets = [
    ['components/SpacesSheet.ets', 'spaces.sheet.close'],
    ['components/DirectionsSheet.ets', 'directions.sheet.close'],
    ['components/PushInterceptsSheet.ets', 'push.intercepts.close'],
    ['components/OwnerApprovalSheet.ets', 'owner.approval.close'],
    ['components/StorageUsageSheet.ets', 'storage.map.close']
  ];
  for (const [rel, closeId] of sheets) {
    const src = readEts(rel);
    assert.match(src, /PersonaSheetHeader\(/, `${rel} uses PersonaSheetHeader`);
    assert.match(src, new RegExp(`closeIdentity:\\s*'${closeId.replace(/\./g, '\\.')}'`), `${rel} closeIdentity`);
    assert.match(src, /Tokens\.control(?:Bar|Touch)/, `${rel} enforces >=44vp touch targets`);
    assert.doesNotMatch(src, /#[0-9A-Fa-f]{6,8}\b/, `${rel} contains zero hardcoded hex literals`);
  }
});

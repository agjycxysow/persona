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
    'components/ComposerTalkCapsule.ets',
    'components/ConversationTopicsSection.ets',
    'models/KnowledgeListPresentation.ets',
    'widget/pages/PersonaWidgetCard.ets',
    'formability/PersonaFormAbility.ets',
    'platform/NativeFormSync.ets',
    'platform/NativeHealthSync.ets',
    'components/NativeImageInspectorSheet.ets',
    'platform/NativeShortcutsSync.ets',
    'platform/NativeReadAloud.ets',
    'platform/NativeHarmonyShare.ets',
    'platform/NativeVisionTools.ets',
    'platform/NativeHandPreference.ets'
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
  assert.match(secondary, /labelStyle\(\{\s*maxLines:\s*2,\s*minFontSize:\s*12,\s*maxFontSize:\s*Tokens\.typeSecondary,\s*overflow:\s*TextOverflow\.Ellipsis,\s*textAlign:\s*TextAlign\.Center\s*\}\)/);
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
  assert.match(todo, /Colors\.groupedTransparent/);
  assert.match(todo, /Colors\.grouped/);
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

test('Wave 12: Widget card, HealthKit sync, Continuation, and Drag-Drop wiring follow design-system and privacy rules', () => {
  const card = readEts('widget/pages/PersonaWidgetCard.ets');
  assert.match(card, /LocalStorage\.getShared\(\)/);
  assert.match(card, /@Entry\(cardStorage\)/);
  assert.match(card, /postCardAction\(/);
  assert.doesNotMatch(card, /#[0-9A-Fa-f]{6,8}\b/);
  assert.doesNotMatch(card, /ClientModel|UIAbility/);

  const healthPage = readEts('components/HealthWorkspacePage.ets');
  assert.match(healthPage, /isDemoSession\(\)/);
  assert.match(healthPage, /Tokens\.controlBar/);
  assert.match(healthPage, /health\.kit\.sync\.toggle/);
  assert.match(healthPage, /health\.kit\.sync\.now/);

  const conv = readEts('components/Conversation.ets');
  assert.match(conv, /\.allowDrop\(/);
  assert.match(conv, /\.onDrop\(/);
  assert.match(conv, /sanitizeDropRecords\(/);

  const moduleJson = JSON.parse(readFileSync(new URL('../entry/src/main/module.json5', import.meta.url), 'utf8'));
  const entryAbility = moduleJson.module.abilities.find((a) => a.name === 'EntryAbility');
  assert.equal(entryAbility?.continuable, true);
  const formAbility = moduleJson.module.extensionAbilities.find((e) => e.name === 'PersonaFormAbility');
  assert.equal(formAbility?.type, 'form');
});

test('Wave 14: slab-phone contrast, sheetCard over sheetBackground, groupedTransparent scrim, and grouped chat menu', () => {
  const quickSheet = readEts('components/QuickCommandSheet.ets');
  assert.match(quickSheet, /\.backgroundColor\(Colors\.sheetCard\)/);
  assert.match(quickSheet, /\.backgroundColor\(Colors\.sheetBackground\)/);
  assert.match(quickSheet, /Colors\.hairlineGlass/);
  assert.match(quickSheet, /bottom:\s*40/);
  assert.doesNotMatch(quickSheet, /\.backgroundColor\(Colors\.surface\)/);

  const form = readEts('components/InteractionDecisionForm.ets');
  const dockInk = form.slice(form.indexOf('private dockActionInk()'), form.indexOf('@Builder dockSecondary('));
  assert.doesNotMatch(dockInk, /Colors\.ink/);

  const owner = readEts('components/OwnerApprovalSheet.ets');
  assert.match(owner, /Colors\.onAction\s*:\s*Colors\.secondary/);

  const todo = readEts('components/TodoWorkspacePage.ets');
  assert.match(todo, /\[Colors\.groupedTransparent,\s*0\]/);
  assert.match(todo, /\[Colors\.grouped,\s*0\.28\]/);
  assert.match(todo, /\[Colors\.grouped,\s*1\]/);

  const exportSheet = readEts('components/ChatExportSheet.ets');
  assert.match(exportSheet, /MarkdownText\(\{/);
  assert.match(exportSheet, /PersonaStatusPill\(\{/);
  assert.match(exportSheet, /Colors\.sheetBackgroundTransparent/);
  assert.match(exportSheet, /Colors\.codeSurfaceTransparent/);

  const index = readEts('pages/Index.ets');
  assert.match(index, /MenuItemGroup\(\{/);
  assert.match(index, /symbolStartIcon:/);
  assert.match(index, /showShortcuts:\s*this\.wide\(\)/);
  assert.match(index, /shell\.header\.top_scrim/);

  const md = readEts('components/MarkdownText.ets');
  assert.match(md, /tableCellWidth\([^)]*\):\s*number\s*\{\s*if\s*\(this\.fitContent\)\s*return\s+Tokens\.markdownTableCell;/);
  assert.match(md, /onAreaChange\([\s\S]*?if\s*\(this\.fitContent\)\s*return;/);
  const codeCard = md.slice(md.indexOf('@Builder codeBlockCard('), md.indexOf('@Builder blockView('));
  assert.doesNotMatch(codeCard, /\bColors\.(link|secondary|pressOverlay|selection|positive|unreadWash)\b/);
  assert.doesNotMatch(codeCard, /this\.environment\.dark/);
});

test('Wave 15: ALL non-canvas UI .ets files contain zero hardcoded hex literals', () => {
  // Tiny documented allowlist ONLY for true canvas/palette renderers and accent default constants.
  const allowlist = new Set([
    'design/Colors.ets',
    'design/ThemeScope.ets',
    'components/PhoneComposerGlow.ets',
    'components/MachineChart.ets',
    'components/MachineDirectory.ets',
    'platform/ShareForwardImages.ets'
  ]);
  for (const file of listEtsFiles()) {
    if (!file.endsWith('.ets') || allowlist.has(file)) continue;
    const src = readEts(file);
    const matches = src.match(/#[0-9A-Fa-f]{6,8}\b/g) || [];
    assert.deepEqual(matches, [], `${file} contains hardcoded hex literals: ${matches.join(', ')}`);
  }
});

test('Wave 15: primary slab-phone interactive Buttons meet >=44vp height or declare responseRegion', () => {
  const guarded = [
    'components/TodoWorkspacePage.ets',
    'components/InteractionDecisionForm.ets',
    'components/WorkStepsCard.ets',
    'components/SessionTools.ets',
    'components/FloatingToastOverlay.ets',
    'components/TaskTrayStartActions.ets',
    'components/KnowledgeWorkspacePage.ets',
    'components/Conversation.ets',
    'components/SettingsPage.ets',
    'components/PhonePairingForm.ets',
    'components/LiveViewSettingsCard.ets',
    'components/ComposerTalkCapsule.ets',
    'components/ConversationTopicsSection.ets'
  ];
  for (const rel of guarded) {
    const lines = readEts(rel).split('\n');
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      if (!/\.(height|minHeight)\(\s*(1\d|2\d|3[0-9]|4[0-3]|Tokens\.controlCompact)\b/.test(line)) continue;
      // Ignore pure layout bars/containers/TextInputs where no Button starts nearby.
      const windowText = lines.slice(Math.max(0, i - 10), Math.min(lines.length, i + 8)).join('\n');
      if (!/\bButton\s*\(/.test(windowText)) continue;
      // Skip lines belonging to non-Button elements on the same line.
      if (/\b(TextInput|LoadingProgress|Circle|Rect|Divider|Stack|Image|SymbolGlyph|Row|Column|Text)\b/.test(line)) continue;
      const nearby = lines.slice(Math.max(0, i - 4), Math.min(lines.length, i + 6)).join('\n');
      const hasTouchRegion = /responseRegion\(/.test(nearby) || /ButtonStyles\.(icon|iconPrimary|primary|secondary|quiet|chrome)/.test(nearby);
      // Flag direct Button attribute lines (e.g. .height(30) right on Button).
      if (/^\s*\}\s*\.(height|minHeight)\(|^\s*Button\b[\s\S]*\.(height|minHeight)\(/.test(lines.slice(Math.max(0, i - 2), i + 1).join('\n'))) {
        assert.equal(hasTouchRegion, true, `${rel}:${i + 1} has <44vp Button without responseRegion: ${line.trim()}`);
      }
    }
  }
});

test('Wave 15 architecture guards: zero JSON.stringify in ForEach keys, cachedCount on primary Lists, Index back/pan parity, swipeAction, Refresh, and symbolEffect', () => {
  for (const file of listEtsFiles()) {
    if (!file.endsWith('.ets')) continue;
    const lines = readEts(file).split('\n');
    for (let i = 0; i < lines.length; i++) {
      if (!lines[i].includes('JSON.stringify')) continue;
      const ctx = lines.slice(Math.max(0, i - 5), i + 1).join('\n');
      assert.equal(/\bForEach\s*\(/.test(ctx), false, `${file}:${i + 1} uses JSON.stringify inside ForEach key`);
    }
  }

  assert.match(readEts('components/Conversation.ets'), /\.cachedCount\(6\)/);
  assert.match(readEts('components/Conversation.ets'), /reusable:\s*true/);
  for (const rel of [
    'components/AgentListPage.ets',
    'components/TodoWorkspacePage.ets',
    'components/InboxWorkspacePage.ets',
    'components/KnowledgeWorkspacePage.ets'
  ]) {
    assert.match(readEts(rel), /\.cachedCount\(5\)/, `${rel} sets .cachedCount(5)`);
  }

  const index = readEts('pages/Index.ets');
  assert.match(index, /private anyOverlayOpen\(\):\s*boolean/);
  assert.match(index, /if\s*\([^\n]*this\.anyOverlayOpen\(\)\)\s*return;/);
  assert.match(index, /private dismissTopOverlay\(\):\s*boolean/);
  assert.match(index, /onBackPress\(\):\s*boolean\s*\{\s*return this\.dismissTopOverlay\(\);\s*\}/);
  assert.match(index, /\.onBackPressed\(\(\):\s*boolean\s*=>\s*\{\s*if\s*\(this\.dismissTopOverlay\(\)\)\s*return true;/);
  assert.match(index, /this\.spacesSheetCanStepBack/);
  assert.match(index, /this\.directionsSheetCanStepBack/);

  for (const rel of [
    'components/TodoWorkspacePage.ets',
    'components/AgentListPage.ets',
    'components/InboxWorkspacePage.ets',
    'components/StarredMessagesSheet.ets',
    'components/SpacesSheet.ets'
  ]) {
    assert.match(readEts(rel), /\.swipeAction\(/, `${rel} wires ListItem.swipeAction`);
  }

  for (const rel of [
    'components/TodoWorkspacePage.ets',
    'components/InboxWorkspacePage.ets',
    'components/KnowledgeWorkspacePage.ets',
    'components/HealthWorkspacePage.ets',
    'components/SpacesSheet.ets',
    'components/DirectionsSheet.ets',
    'components/StorageUsageSheet.ets'
  ]) {
    assert.match(readEts(rel), /Refresh\(\{\s*refreshing:/, `${rel} wires native Refresh`);
  }

  for (const rel of [
    'components/MarkdownText.ets',
    'components/PhoneDictationControl.ets',
    'components/TodoWorkspacePage.ets',
    'components/StarredMessagesSheet.ets',
    'components/OwnerApprovalSheet.ets',
    'components/QuickCommandSheet.ets'
  ]) {
    assert.match(readEts(rel), /\.symbolEffect\(/, `${rel} wires native SymbolGlyph.symbolEffect`);
  }
});

test('Wave 16: TalkCapsule, ConversationTopics, NeedsYouTime, BottomToast, and Smoke selectors remain intact', () => {
  const talk = readEts('components/ComposerTalkCapsule.ets');
  assert.match(talk, /id\('composer\.talk\.toggle'\)/);
  assert.match(talk, /id\('composer\.talk\.capsule'\)/);

  const topics = readEts('components/ConversationTopicsSection.ets');
  assert.match(topics, /id\('chat\.topics\.badge'\)/);
  assert.match(topics, /PersonaSheetHeader\(/);

  const toast = readEts('components/FloatingToastOverlay.ets');
  assert.match(toast, /dockedBottom/);
  assert.match(toast, /bottomOffset/);

  const conv = readEts('components/Conversation.ets');
  assert.match(conv, /id\('chat\.turn\.prev'\)/);
  assert.match(conv, /id\('chat\.turn\.next'\)/);
  assert.match(conv, /id\('chat\.unread\.separator'\)/);
  assert.match(conv, /id\('chat\.suggestion\.' \+ String\(index\)\)/);

  // Verify NativeUiSmoke selectors across components
  const firstRun = readEts('components/PhoneFirstRun.ets');
  assert.match(firstRun, /\.id\('welcome\.' \+ kind\)/);
  assert.match(firstRun, /shortcut\('demo'/);
  assert.match(readEts('pages/Index.ets'), /shell\.quick\.palette/);
  assert.match(readEts('components/InteractionDecisionForm.ets'), /interaction\.task\.approve/);
  assert.match(readEts('components/InteractionDecisionForm.ets'), /interaction\.task\.edits/);
  assert.match(readEts('components/TodoWorkspacePage.ets'), /todo\.wait\.line\./);
  assert.match(readEts('components/TodoStageBar.ets'), /todo\.stage/);
  assert.match(readEts('components/TodoDecisionsSection.ets'), /todo\.decisions\.section/);
  assert.match(readEts('components/KnowledgeWorkspacePage.ets'), /knowledge\.kind\./);
  assert.match(readEts('components/KnowledgeWorkspacePage.ets'), /knowledge\.entry\./);
  assert.match(readEts('components/KnowledgeWorkspacePage.ets'), /knowledge\.recording\.minutes/);
  assert.match(readEts('components/StarredMessagesSheet.ets'), /starred\.card\./);
  assert.match(readEts('components/TokenUsageSheet.ets'), /token\.usage\.summary/);
  assert.match(readEts('components/SpacesSheet.ets'), /spaces\.md\.edit/);
  assert.match(readEts('components/DirectionsSheet.ets'), /directions\.sheet/);
  assert.match(readEts('components/StorageUsageSheet.ets'), /storage\.map\.volume/);
  assert.match(readEts('components/ChatExportSheet.ets'), /chat\.export\.card\.canvas/);
  assert.match(readEts('components/KnowledgeWorkspacePage.ets'), /knowledge\.recording\.read_aloud/);
  assert.match(readEts('components/NativeImageInspectorSheet.ets'), /image\.inspector\.sheet/);
  assert.match(readEts('components/XiaoYiSettingsPage.ets'), /AddFormMenuItem\(/);
  assert.match(readEts('components/MarkdownText.ets'), /SelectionContainer\(/);
});

function maskCommentsAndStrings(src) {
  let out = '';
  let i = 0;
  while (i < src.length) {
    const ch = src[i];
    const next = src[i + 1];
    if (ch === '/' && next === '/') {
      while (i < src.length && src[i] !== '\n') { out += ' '; i++; }
    } else if (ch === '/' && next === '*') {
      out += '  ';
      i += 2;
      while (i < src.length && !(src[i] === '*' && src[i + 1] === '/')) {
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) { out += '  '; i += 2; }
    } else if (ch === "'" || ch === '"' || ch === '`') {
      const quote = ch;
      out += ' ';
      i++;
      while (i < src.length && src[i] !== quote) {
        if (src[i] === '\\' && i + 1 < src.length) { out += '  '; i += 2; continue; }
        out += src[i] === '\n' ? '\n' : ' ';
        i++;
      }
      if (i < src.length) { out += ' '; i++; }
    } else {
      out += ch;
      i++;
    }
  }
  return out;
}

function isInsideTryCatch(masked, idx) {
  let depth = 0;
  for (let i = idx - 1; i >= 0; i--) {
    const ch = masked[i];
    if (ch === '}') {
      depth++;
    } else if (ch === '{') {
      depth--;
      if (depth < 0) {
        depth = 0;
        if (/\btry\s*$/.test(masked.slice(0, i))) {
          let fwd = 1;
          let j = i + 1;
          while (j < masked.length && fwd > 0) {
            if (masked[j] === '{') fwd++;
            else if (masked[j] === '}') fwd--;
            j++;
          }
          if (fwd === 0 && /^\s*catch\b/.test(masked.slice(j))) return true;
        }
      }
    }
  }
  return false;
}

test('every .requestFocus( call across harmony/entry/src/main/ets/ is guarded in try/catch or requestFocusSafely', () => {
  const convSrc = readEts('components/Conversation.ets');
  const convMasked = maskCommentsAndStrings(convSrc);
  const safeStart = convMasked.indexOf('private requestFocusSafely(');
  assert.ok(safeStart >= 0, 'Conversation.ets must define requestFocusSafely');
  let safeBodyStart = convMasked.indexOf('{', safeStart);
  let depth = 1;
  let safeEnd = safeBodyStart + 1;
  while (safeEnd < convMasked.length && depth > 0) {
    if (convMasked[safeEnd] === '{') depth++;
    else if (convMasked[safeEnd] === '}') depth--;
    safeEnd++;
  }
  assert.equal(depth, 0, 'requestFocusSafely block should be balanced');

  const unguarded = [];
  for (const file of listEtsFiles()) {
    const src = readEts(file);
    const masked = maskCommentsAndStrings(src);
    for (const m of masked.matchAll(/\.requestFocus\s*\(/g)) {
      const idx = m.index;
      const inSafeHelper = file === 'components/Conversation.ets' && idx >= safeStart && idx < safeEnd;
      if (!inSafeHelper && !isInsideTryCatch(masked, idx)) {
        const line = src.slice(0, idx).split('\n').length;
        unguarded.push(`${file}:${line}`);
      }
      if (file === 'components/Conversation.ets' && !inSafeHelper) {
        const line = src.slice(0, idx).split('\n').length;
        unguarded.push(`${file}:${line} (outside requestFocusSafely)`);
      }
    }
  }
  assert.deepEqual(unguarded, [], `Unguarded .requestFocus( occurrences: ${unguarded.join(', ')}`);
});

import { LengthMetrics } from '@kit.ArkUI';
import { util } from '@kit.ArkTS';
import { Colors } from '../design/Colors';
import { ButtonStyles } from '../design/Controls';
import { PersonaSectionLabel, PersonaSheetHeader, PersonaStatusPill } from '../design/NormalizedPrimitives';
import { PhoneStyle } from '../design/PhoneStyle';
import { tr, trError } from '../design/Strings';
import { Symbols } from '../design/Symbols';
import { Tokens } from '../design/Tokens';
import {
  assembleSpaceMarkdown,
  AssistantTrack,
  AssistantTrackKind,
  buildArchiveTrackPayload,
  buildCreateTrackPayload,
  buildSaveSpaceMdPayload,
  classifySpaceMdError,
  DEFAULT_SPACE_KIND,
  editableSpaceParts,
  INFO_CATEGORIES,
  infoCategoryLabelKey,
  parseSpaceConversationsResponse,
  parseSpaceMdResponse,
  parseTrack,
  parseTrackKindsResponse,
  parseTracksResponse,
  reconciledSpaceKind,
  sameManagedBlocks,
  sidebarSpaces,
  SPACE_ICON_TOKENS,
  spaceConversationsPath,
  spaceIconLabelKey,
  spaceKinds,
  SpaceMarkdownPart,
  SpaceMd,
  SpaceMdErrorKind,
  spaceMdErrorKey,
  spaceMarkdownBody,
  spaceMdPath,
  splitSpaceMarkdown,
  suggestSpaceSlug,
  trackDisplayName,
  trackIconToken,
  trackKindsPath,
  trackPath,
  tracksPath
} from '../core/SpacesWorkspace';
import { ClientModel } from '../models/ClientModel';
import { toastCenter } from '../models/ToastCenter';
import { ResourceRow, Wire } from '../models/Wire';
import { HttpFailure } from '../platform/HubTransport';
import { Haptics } from '../platform/Haptics';
import { NativeEnvironment, nativeEnvironment } from '../platform/NativeEnvironment';
import { buildTextSharedData, nativeHarmonyShare } from '../platform/NativeHarmonyShare';
import { MarkdownText } from './MarkdownText';

type SpacesMode = 'list' | 'home' | 'edit_md' | 'create';

function spaceSymbol(token: string): Resource {
  switch (token) {
    case 'book': return $r('sys.symbol.book');
    case 'wallet': return $r('sys.symbol.label');
    case 'home': return $r('sys.symbol.house');
    case 'leaf': return $r('sys.symbol.heart');
    case 'car': return $r('sys.symbol.bolt');
    case 'calendar': return $r('sys.symbol.calendar');
    case 'star': return $r('sys.symbol.star');
    case 'flag': return $r('sys.symbol.flag');
    case 'users': return $r('sys.symbol.person_2');
    case 'music': return $r('sys.symbol.waveform_circle');
    case 'camera': return $r('sys.symbol.picture_on_square');
    case 'chart': return $r('sys.symbol.gauge_with_dots_needle_33percent');
    case 'target': return $r('sys.symbol.list_checkmark');
    case 'smile': return $r('sys.symbol.wand_and_stars');
    case 'sun': return $r('sys.symbol.sun_max');
    default: return $r('sys.symbol.square_stack_3d');
  }
}

@ComponentV2
export struct SpacesSheet {
  @Require @Param model: ClientModel;
  @Param initialSlug: string = '';
  @Param backRevision: number = 0;
  @Event onCanStepBackChange: (canStepBack: boolean) => void = () => {};
  @Event onOpenConversation: (row: ResourceRow) => void = () => {};
  @Event onClose: () => void = () => {};

  @Local private env: NativeEnvironment = nativeEnvironment;
  @Local private mode: SpacesMode = 'list';
  @Local private supported: boolean = true;
  @Local private loading: boolean = false;
  @Local private pullRefreshing: boolean = false;
  @Local private pressedSlug: string = '';
  @Local private loadError: string = '';
  @Local private allTracks: AssistantTrack[] = [];
  @Local private selectedSlug: string = '';
  @Local private spaceConversations: Record<string, Object>[] = [];
  @Local private conversationsLoading: boolean = false;
  @Local private conversationsError: string = '';
  @Local private spaceMd: SpaceMd | undefined = undefined;
  @Local private mdLoading: boolean = false;
  @Local private mdUnavailable: boolean = false;
  @Local private mdExpanded: boolean = false;
  @Local private archiving: boolean = false;

  // Inline SPACE.md editor state
  @Local private editorMd: SpaceMd | undefined = undefined;
  @Local private editorParts: SpaceMarkdownPart[] = [];
  @Local private editorEditable: number[] = [];
  @Local private editorEdits: Record<number, string> = {};
  @Local private editorLoading: boolean = false;
  @Local private editorReadError: string = '';
  @Local private editorSaveErrorKind: SpaceMdErrorKind | '' = '';
  @Local private editorSaveDetail: string = '';
  @Local private editorSaving: boolean = false;
  @Local private editorSerial: number = 0;

  // Create Space form state
  @Local private createTitle: string = '';
  @Local private createAbout: string = '';
  @Local private createIcon: string = SPACE_ICON_TOKENS[0];
  @Local private createCategories: string[] = [];
  @Local private createKinds: AssistantTrackKind[] = [];
  @Local private createKind: string = DEFAULT_SPACE_KIND;
  @Local private createBusy: boolean = false;
  @Local private createError: string = '';

  private mounted: boolean = false;
  private listRevision: number = 0;
  private detailRevision: number = 0;
  private editorRevision: number = 0;
  private editorSaveSeq: number = 0;
  private archiveSeq: number = 0;
  private createSeq: number = 0;
  private lastScope: string = '';
  private harmonyShareId: string = 'spaces:' + util.generateRandomUUID();

  aboutToAppear(): void {
    this.mounted = true;
    this.editorSaving = false;
    this.archiving = false;
    this.createBusy = false;
    this.lastScope = this.model.scope();
    this.onCanStepBackChange(this.mode !== 'list');
    this.registerHarmonyShare();
    void this.loadTracks();
  }

  private registerHarmonyShare(): void {
    const winId = nativeHarmonyShare.resolveWindowId(this.getUIContext());
    if (winId <= 0) return;
    nativeHarmonyShare.register(this.harmonyShareId, winId, async () => {
      const track = this.activeTrack;
      if (!this.mounted || this.mode !== 'home' || !track) {
        return { clarifyMessage: tr('harmony_share_select_space') };
      }
      const title = trackDisplayName(track);
      const mdBody = this.spaceMd?.content ? spaceMarkdownBody(this.spaceMd.content, title) : '';
      const summary = [title, track.description, mdBody].filter((s: string) => s.trim().length > 0).join('\n\n');
      const data = buildTextSharedData(title, summary);
      if (!data) return { clarifyMessage: tr('harmony_share_empty') };
      return { data: data };
    });
  }

  @Monitor('mode')
  onModeChanged(): void {
    this.onCanStepBackChange(this.mode !== 'list');
  }

  @Monitor('backRevision')
  onBackRequested(): void {
    if (this.mode !== 'list') this.handleHeaderClose();
  }

  aboutToDisappear(): void {
    this.mounted = false;
    nativeHarmonyShare.unregister(this.harmonyShareId);
    this.listRevision++;
    this.detailRevision++;
    this.editorRevision++;
    this.editorSaveSeq++;
    this.archiveSeq++;
    this.createSeq++;
  }

  @Monitor('model', 'model.connected', 'model.profile')
  onModelChanged(): void {
    const scope = this.model.scope();
    this.editorSaveSeq++;
    this.archiveSeq++;
    this.createSeq++;
    this.editorSaving = false;
    this.archiving = false;
    this.createBusy = false;
    if (scope !== this.lastScope) {
      this.lastScope = scope;
      this.selectedSlug = '';
      this.mode = 'list';
      this.allTracks = [];
      this.spaceConversations = [];
      this.spaceMd = undefined;
      this.editorMd = undefined;
      this.editorParts = [];
      this.editorEditable = [];
      this.editorEdits = {};
      this.loadError = '';
    }
    void this.loadTracks();
  }

  @Computed get visibleSpaces(): AssistantTrack[] {
    return sidebarSpaces(this.allTracks);
  }

  @Computed get activeTrack(): AssistantTrack | undefined {
    return this.allTracks.find((t: AssistantTrack) => t.slug === this.selectedSlug);
  }

  private async loadTracks(): Promise<void> {
    const owner = this.model;
    const rev = ++this.listRevision;
    if (!owner.connected && !owner.demo) {
      this.loading = false;
      this.loadError = tr('offline');
      return;
    }
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    this.loading = true;
    this.loadError = '';
    try {
      const res = await owner.repo().call(tracksPath());
      if (!this.mounted || rev !== this.listRevision || owner !== this.model || !owner.owns(generation, scope)) return;
      const parsed = parseTracksResponse(res);
      if (!parsed.supported) {
        this.supported = false;
        this.allTracks = [];
        return;
      }
      this.supported = true;
      this.allTracks = parsed.tracks;
      if (this.initialSlug && !this.selectedSlug && this.visibleSpaces.some((t: AssistantTrack) => t.slug === this.initialSlug)) {
        this.openSpaceHome(this.initialSlug);
      }
    } catch (err) {
      if (!this.mounted || rev !== this.listRevision || owner !== this.model || !owner.owns(generation, scope)) return;
      const status = err instanceof HttpFailure ? err.status : 0;
      if (status === 404 || status === 405) {
        this.supported = false;
        this.allTracks = [];
        return;
      }
      this.loadError = trError((err as Error).message || 'failed');
    } finally {
      if (this.mounted && rev === this.listRevision && owner === this.model && owner.owns(generation, scope)) {
        this.loading = false;
      }
    }
  }

  private openSpaceHome(slug: string): void {
    Haptics.selection();
    this.selectedSlug = slug;
    this.mode = 'home';
    this.mdExpanded = false;
    void this.loadSpaceHome(slug);
  }

  private async loadSpaceHome(slug: string): Promise<void> {
    const owner = this.model;
    const rev = ++this.detailRevision;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const current = (): boolean => this.mounted && rev === this.detailRevision && owner === this.model && owner.owns(generation, scope);
    this.spaceConversations = [];
    this.conversationsError = '';
    this.conversationsLoading = true;
    this.spaceMd = undefined;
    this.mdUnavailable = false;
    this.mdLoading = true;

    const loadConvs = async (): Promise<void> => {
      try {
        const res = await owner.repo().call(spaceConversationsPath(slug));
        if (!current()) return;
        this.spaceConversations = parseSpaceConversationsResponse(res, slug).conversations;
      } catch (err) {
        if (!current()) return;
        this.conversationsError = trError((err as Error).message || 'failed');
      } finally {
        if (current()) this.conversationsLoading = false;
      }
    };

    const loadMd = async (): Promise<void> => {
      try {
        const res = await owner.repo().call(spaceMdPath(slug));
        if (!current()) return;
        this.spaceMd = parseSpaceMdResponse(res);
      } catch (_) {
        if (!current()) return;
        this.mdUnavailable = true;
      } finally {
        if (current()) this.mdLoading = false;
      }
    };

    await Promise.all([loadConvs(), loadMd()]);
  }

  private openSpaceConversation(conv: Record<string, Object>): void {
    const row = ResourceRow.from(conv, 'conversation');
    row.group = this.model.profile.id;
    row.manager = this.model.profile.manager;
    row.machine = Wire.text(conv, 'machine_id', this.model.mainMachineId);
    row.session = Wire.text(conv, 'session_id') || Wire.text(conv, 'id');
    Haptics.selection();
    this.onClose();
    this.onOpenConversation(row);
  }

  private openMdEditor(): void {
    if (!this.selectedSlug) return;
    Haptics.selection();
    this.mode = 'edit_md';
    void this.loadMdEditor(this.selectedSlug);
  }

  private async loadMdEditor(slug: string): Promise<void> {
    const owner = this.model;
    const rev = ++this.editorRevision;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const current = (): boolean => this.mounted && rev === this.editorRevision && owner === this.model && owner.owns(generation, scope);
    this.editorLoading = true;
    this.editorReadError = '';
    this.editorSaveErrorKind = '';
    this.editorSaveDetail = '';
    try {
      const res = await owner.repo().call(spaceMdPath(slug));
      if (!current()) return;
      const md = parseSpaceMdResponse(res);
      this.applyLoadedEditorMd(md, true);
    } catch (err) {
      if (!current()) return;
      const status = err instanceof HttpFailure ? err.status : 0;
      const kind = classifySpaceMdError(status);
      this.editorReadError = tr(spaceMdErrorKey(kind));
    } finally {
      if (this.mounted && rev === this.editorRevision) this.editorLoading = false;
    }
  }

  private applyLoadedEditorMd(md: SpaceMd, bumpSerial: boolean = false): void {
    this.editorMd = md;
    const shape = editableSpaceParts(splitSpaceMarkdown(md.content));
    this.editorParts = shape.parts;
    this.editorEditable = shape.editable;
    this.editorEdits = {};
    if (bumpSerial) {
      this.editorSerial++;
    }
  }

  private editorPartText(idx: number): string {
    if (this.editorEdits[idx] !== undefined) return this.editorEdits[idx];
    return idx >= 0 && idx < this.editorParts.length ? this.editorParts[idx].text : '';
  }

  private setEditorPartText(idx: number, value: string): void {
    const next: Record<number, string> = {};
    for (const k of Object.keys(this.editorEdits)) {
      const numKey = Number(k);
      next[numKey] = this.editorEdits[numKey];
    }
    next[idx] = value;
    this.editorEdits = next;
  }

  private assembledEditorContent(): string {
    return assembleSpaceMarkdown(this.editorParts, this.editorEdits);
  }

  private isEditorChanged(): boolean {
    if (!this.editorMd) return false;
    return this.assembledEditorContent() !== this.editorMd.content;
  }

  private async saveMdEditor(): Promise<void> {
    const owner = this.model;
    const md = this.editorMd;
    if (!md || this.editorSaving || !this.isEditorChanged()) return;
    const nextContent = this.assembledEditorContent();
    if (!sameManagedBlocks(md.content, nextContent)) {
      this.editorSaveErrorKind = 'managed';
      return;
    }
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const slug = this.selectedSlug;
    const seq = ++this.editorSaveSeq;
    const admit = (): boolean => this.mounted && seq === this.editorSaveSeq && owner === this.model && owner.owns(generation, scope);
    this.editorSaving = true;
    this.editorSaveErrorKind = '';
    this.editorSaveDetail = '';
    try {
      const res = await owner.repo().call(
        spaceMdPath(slug),
        'PUT',
        buildSaveSpaceMdPayload(nextContent, md.digest),
        '',
        admit
      );
      if (!admit()) return;
      const saved = parseSpaceMdResponse(res);
      this.spaceMd = saved;
      this.applyLoadedEditorMd(saved, true);
      Haptics.success();
      toastCenter.success(tr('space_md_saved_toast'));
      this.mode = 'home';
    } catch (err) {
      if (!admit()) return;
      const status = err instanceof HttpFailure ? err.status : 0;
      this.editorSaveErrorKind = classifySpaceMdError(status);
      this.editorSaveDetail = (err as Error).message || '';
      Haptics.error();
    } finally {
      if (this.mounted && seq === this.editorSaveSeq) {
        this.editorSaving = false;
      }
    }
  }

  private confirmArchiveSpace(track: AssistantTrack): void {
    const owner = this.model;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    this.getUIContext().showAlertDialog({
      title: tr('space_archive_confirm_title').replace('{name}', trackDisplayName(track)),
      message: tr('space_archive_confirm_message'),
      autoCancel: true,
      alignment: DialogAlignment.Center,
      primaryButton: { value: tr('cancel'), action: () => {} },
      secondaryButton: {
        value: tr('space_archive_action'),
        fontColor: Colors.danger,
        action: () => {
          if (owner !== this.model || !owner.owns(generation, scope)) return;
          void this.archiveSpace(track);
        }
      }
    });
  }

  private async archiveSpace(track: AssistantTrack): Promise<void> {
    const owner = this.model;
    if (this.archiving) return;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const seq = ++this.archiveSeq;
    const admit = (): boolean => this.mounted && seq === this.archiveSeq && owner === this.model && owner.owns(generation, scope);
    this.archiving = true;
    try {
      const res = await owner.repo().call(
        trackPath(track.slug),
        'PUT',
        buildArchiveTrackPayload(track.revision, true),
        '',
        admit
      );
      if (!admit()) return;
      const updated = parseTrackResponseFallback(res, track);
      this.allTracks = this.allTracks.map((item: AssistantTrack) => item.slug === updated.slug ? updated : item);
      Haptics.success();
      toastCenter.success(tr('space_archived_toast').replace('{name}', trackDisplayName(track)));
      this.selectedSlug = '';
      this.mode = 'list';
    } catch (err) {
      if (!admit()) return;
      Haptics.error();
      toastCenter.error(trError((err as Error).message || 'failed'));
    } finally {
      if (this.mounted && seq === this.archiveSeq) {
        this.archiving = false;
      }
    }
  }

  private openCreateSpace(): void {
    Haptics.selection();
    this.createTitle = '';
    this.createAbout = '';
    this.createIcon = SPACE_ICON_TOKENS[0];
    this.createCategories = [];
    this.createKind = DEFAULT_SPACE_KIND;
    this.createError = '';
    this.mode = 'create';
    void this.loadCreateKinds();
  }

  private async loadCreateKinds(): Promise<void> {
    const owner = this.model;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    try {
      const res = await owner.repo().call(trackKindsPath());
      if (!this.mounted || owner !== this.model || !owner.owns(generation, scope)) return;
      const filtered = spaceKinds(parseTrackKindsResponse(res));
      this.createKinds = filtered;
      this.createKind = reconciledSpaceKind(this.createKind, filtered);
    } catch (_) {}
  }

  private toggleCreateCategory(cat: string): void {
    Haptics.selection();
    if (this.createCategories.includes(cat)) {
      this.createCategories = this.createCategories.filter((c: string) => c !== cat);
    } else {
      this.createCategories = this.createCategories.concat([cat]);
    }
  }

  private async submitCreateSpace(): Promise<void> {
    const owner = this.model;
    const cleanTitle = this.createTitle.trim();
    if (!cleanTitle || this.createBusy) return;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const seq = ++this.createSeq;
    const admit = (): boolean => this.mounted && seq === this.createSeq && owner === this.model && owner.owns(generation, scope);
    this.createBusy = true;
    this.createError = '';
    const taken = this.allTracks.map((t: AssistantTrack) => t.slug);
    try {
      for (let attempt = 0; attempt < 2; attempt++) {
        const slug = suggestSpaceSlug(cleanTitle, taken);
        const body = buildCreateTrackPayload(
          slug,
          this.createKind,
          cleanTitle,
          this.createIcon,
          this.createAbout,
          this.createCategories
        );
        try {
          const res = await owner.repo().call(
            tracksPath(),
            'POST',
            body,
            '',
            admit
          );
          if (!admit()) return;
          const created = parseTrackResponseFallback(res, {
            slug,
            kind: this.createKind,
            title: cleanTitle,
            icon: this.createIcon,
            description: this.createAbout.trim(),
            default_categories: this.createCategories.slice(),
            template: '',
            config: { schema: 1, default_categories: this.createCategories.slice(), sidebar: { group: 'spaces', order: 99, icon: this.createIcon } },
            builtin: false,
            archived: false,
            revision: 1
          });
          this.allTracks = this.allTracks.concat([created]);
          Haptics.success();
          this.openSpaceHome(created.slug);
          return;
        } catch (err) {
          if (!admit()) return;
          const status = err instanceof HttpFailure ? err.status : 0;
          if (status === 409 && attempt === 0) {
            taken.push(slug);
            continue;
          }
          if (status === 409) {
            this.createError = tr('space_create_name_taken');
          } else {
            this.createError = trError((err as Error).message || 'failed');
          }
          Haptics.error();
          return;
        }
      }
    } finally {
      if (this.mounted && seq === this.createSeq) {
        this.createBusy = false;
      }
    }
  }

  private headerTitle(): string {
    if (this.mode === 'create') return tr('space_new_title');
    if (this.mode === 'edit_md') return tr('space_about_title');
    if (this.mode === 'home' && this.activeTrack) return trackDisplayName(this.activeTrack);
    return tr('spaces_title');
  }

  private headerTrailing(): string {
    if (this.mode === 'list' && this.supported && this.model.connected) return tr('space_new_action');
    if (this.mode === 'edit_md') return tr('save');
    return '';
  }

  private handleHeaderClose(): void {
    if (this.mode === 'edit_md') {
      this.mode = 'home';
      return;
    }
    if (this.mode === 'home' || this.mode === 'create') {
      this.mode = 'list';
      return;
    }
    this.onClose();
  }

  private handleHeaderTrailing(): void {
    if (this.mode === 'list') {
      this.openCreateSpace();
    } else if (this.mode === 'edit_md') {
      void this.saveMdEditor();
    }
  }

  @Builder emptyState(symbol: Resource, title: string, message: string, identity: string, showRetry: boolean = false) {
    Column({ space: Tokens.spaceS }) {
      Stack({ alignContent: Alignment.Center }) {
        SymbolGlyph(symbol).fontSize('26vp').fontColor([Colors.secondary])
      }
      .width(56)
      .height(56)
      .borderRadius(Tokens.radiusPanel)
      .backgroundColor(Colors.control)

      Text(title)
        .fontSize(Tokens.typeHeading)
        .maxFontScale(Tokens.interfaceFontMaxScale)
        .fontWeight(600)
        .fontColor(Colors.ink)
        .textAlign(TextAlign.Center)

      if (message) {
        Text(message)
          .fontSize(Tokens.typeSecondary)
          .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
          .fontColor(Colors.secondary)
          .textAlign(TextAlign.Center)
          .constraintSize({ maxWidth: 320 })
      }

      if (showRetry) {
        Button(tr('retry'), { type: ButtonType.Capsule })
          .constraintSize({ minWidth: 96, minHeight: Tokens.controlBar })
          .fontSize(Tokens.typeSecondary)
          .fontWeight(FontWeight.Medium)
          .fontColor(Colors.link)
          .backgroundColor(Colors.needsWash)
          .margin({ top: Tokens.spaceXs })
          .onClick(() => { void this.loadTracks(); })
          .id('spaces.retry')
      }
    }
    .width('100%')
    .layoutWeight(1)
    .padding(Tokens.spaceXl)
    .justifyContent(FlexAlign.Center)
    .alignItems(HorizontalAlign.Center)
    .id(identity)
  }

  @Builder spacesListContent() {
    if (this.loading && this.allTracks.length === 0) {
      Column() {
        LoadingProgress().width(32).height(32).color(Colors.link)
      }
      .width('100%')
      .layoutWeight(1)
      .justifyContent(FlexAlign.Center)
      .alignItems(HorizontalAlign.Center)
    } else if (!this.supported) {
      this.emptyState(
        $r('sys.symbol.square_stack_3d'),
        tr('spaces_unsupported_title'),
        tr('spaces_unsupported_message'),
        'spaces.unsupported'
      )
    } else if (this.loadError && this.allTracks.length === 0) {
      this.emptyState(
        $r('sys.symbol.exclamationmark_triangle_fill'),
        tr('spaces_failed_title'),
        this.loadError,
        'spaces.failed',
        true
      )
    } else if (this.visibleSpaces.length === 0) {
      Column({ space: Tokens.spaceM }) {
        this.emptyState(
          $r('sys.symbol.square_stack_3d'),
          tr('spaces_empty_title'),
          tr('spaces_empty_message'),
          'spaces.empty'
        )
        Button(tr('space_new_title'), { type: ButtonType.Capsule })
          .constraintSize({ minHeight: Tokens.controlBar })
          .padding({ left: Tokens.spaceXl, right: Tokens.spaceXl })
          .fontSize(Tokens.typeSecondary)
          .fontWeight(FontWeight.Medium)
          .fontColor(Colors.onAction)
          .backgroundColor(Colors.action)
          .onClick(() => this.openCreateSpace())
          .id('spaces.empty.create')
      }
      .width('100%')
      .layoutWeight(1)
      .padding({ bottom: Tokens.spaceXl })
    } else {
      Refresh({ refreshing: $$this.pullRefreshing }) {
      List({ space: Tokens.spaceS }) {
        ForEach(this.visibleSpaces, (track: AssistantTrack) => {
          ListItem() {
            Button({ type: ButtonType.Normal }) {
              Row({ space: Tokens.spaceM }) {
                Stack({ alignContent: Alignment.Center }) {
                  SymbolGlyph(spaceSymbol(trackIconToken(track)))
                    .fontSize('20vp')
                    .fontColor([Colors.link])
                }
                .width(Tokens.controlBar)
                .height(Tokens.controlBar)
                .borderRadius(Tokens.radiusControl)
                .backgroundColor(Colors.needsWash)
                .flexShrink(0)

                Column({ space: Tokens.spaceXxs }) {
                  Text(trackDisplayName(track))
                    .fontSize(Tokens.typeBody)
                    .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeBody))
                    .fontWeight(FontWeight.Medium)
                    .fontColor(Colors.ink)
                    .maxLines(1)
                    .textOverflow({ overflow: TextOverflow.Ellipsis })
                  if (track.description) {
                    Text(track.description)
                      .fontSize(Tokens.typeCaption)
                      .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
                      .fontColor(Colors.secondary)
                      .maxLines(2)
                      .textOverflow({ overflow: TextOverflow.Ellipsis })
                  }
                }
                .layoutWeight(1)
                .alignItems(HorizontalAlign.Start)

                if (track.default_categories.length > 0) {
                  PersonaStatusPill({
                    tone: 'teal',
                    label: String(track.default_categories.length)
                  })
                }
                SymbolGlyph(Symbols.expand)
                  .fontSize('12vp')
                  .fontColor([Colors.tertiary])
              }
              .width('100%')
              .constraintSize({ minHeight: Tokens.controlTouch })
              .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceM })
              .alignItems(VerticalAlign.Center)
            }
            .width('100%')
            .padding(0)
            .backgroundColor(this.pressedSlug === track.slug ? Colors.pressOverlay : Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .border({
              width: PhoneStyle.surfaceEdgeWidth(0.5),
              color: PhoneStyle.cardBorder(this.env.dark),
              radius: PhoneStyle.cardRadius
            })
            .shadow(PhoneStyle.cardElevation(this.env.dark))
            .onTouch((event: TouchEvent) => {
              if (event.type === TouchType.Down) this.pressedSlug = track.slug;
              else if (event.type === TouchType.Up || event.type === TouchType.Cancel) {
                if (this.pressedSlug === track.slug) this.pressedSlug = '';
              }
            })
            .onClick(() => this.openSpaceHome(track.slug))
            .id('spaces.item.' + track.slug)
          }.swipeAction(!track.archived && this.model.connected && !this.archiving ? {
            end: {
              builder: () => this.archiveSwipeEnd(track),
              actionAreaDistance: 56,
              onEnterActionArea: () => Haptics.selection(),
              onAction: () => {
                if (!this.archiving) {
                  Haptics.selection();
                  this.confirmArchiveSpace(track);
                }
              }
            },
            edgeEffect: SwipeEdgeEffect.Spring
          } : undefined)
        }, (track: AssistantTrack) => track.slug + ':' + String(track.revision) + ':' + track.title)
      }
      .width('100%')
      .height('100%')
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceL })
      }.layoutWeight(1).width('100%').onRefreshing(() => {
        this.pullRefreshing = true;
        this.loadTracks().finally(() => { this.pullRefreshing = false; });
      })
    }
  }

  @Builder archiveSwipeEnd(track: AssistantTrack) {
    Button({ type: ButtonType.Normal }) {
      Row({ space: Tokens.spaceXs }) {
        SymbolGlyph($r('sys.symbol.archivebox')).fontSize('18vp').fontColor([Color.White])
        Text(tr('space_archive_action')).fontSize(Tokens.typeCaption).fontWeight(FontWeight.Medium).fontColor(Color.White)
      }.padding({ left: Tokens.spaceL, right: Tokens.spaceL }).height('100%').alignItems(VerticalAlign.Center)
    }
    .backgroundColor(Colors.swipeDangerBg)
    .height('100%')
    .constraintSize({ minWidth: 88 })
    .borderRadius(PhoneStyle.cardRadius)
    .enabled(!this.archiving)
    .onClick(() => {
      Haptics.selection();
      this.confirmArchiveSpace(track);
    })
  }

  @Builder spaceHomeContent() {
    Scroll() {
      Column({ space: Tokens.spaceM }) {
        if (this.activeTrack) {
          Column({ space: Tokens.spaceS }) {
            Stack({ alignContent: Alignment.Center }) {
              SymbolGlyph(spaceSymbol(trackIconToken(this.activeTrack)))
                .fontSize('26vp')
                .fontColor([Colors.link])
            }
            .width(56)
            .height(56)
            .borderRadius(Tokens.radiusCapsule)
            .backgroundColor(Colors.needsWash)

            Text(trackDisplayName(this.activeTrack))
              .fontSize(Tokens.typeTitle)
              .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeTitle))
              .fontWeight(FontWeight.Bold)
              .fontColor(Colors.ink)
              .textAlign(TextAlign.Center)

            if (this.activeTrack.description) {
              Text(this.activeTrack.description)
                .fontSize(Tokens.typeSecondary)
                .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
                .fontColor(Colors.secondary)
                .textAlign(TextAlign.Center)
            }
          }
          .width('100%')
          .padding({ top: Tokens.spaceS, bottom: Tokens.spaceS })
          .alignItems(HorizontalAlign.Center)

          // Conversations section
          Column({ space: Tokens.spaceXs }) {
            PersonaSectionLabel({
              text: tr('spaces_conversations_title'),
              trailing: this.spaceConversations.length > 0 ? String(this.spaceConversations.length) : ''
            })
            Column() {
              if (this.conversationsLoading && this.spaceConversations.length === 0) {
                Row() {
                  LoadingProgress().width(24).height(24).color(Colors.link)
                }
                .width('100%')
                .constraintSize({ minHeight: Tokens.controlTouch })
                .justifyContent(FlexAlign.Center)
              } else if (this.conversationsError && this.spaceConversations.length === 0) {
                Text(this.conversationsError)
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.danger)
                  .width('100%')
                  .padding(Tokens.spaceL)
              } else if (this.spaceConversations.length === 0) {
                Text(tr('spaces_conversations_empty'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
                  .width('100%')
                  .padding(Tokens.spaceL)
              } else {
                ForEach(this.spaceConversations, (conv: Record<string, Object>, idx: number) => {
                  if (idx > 0) {
                    Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
                  }
                  Button({ type: ButtonType.Normal }) {
                    Row({ space: Tokens.spaceM }) {
                      Column({ space: Tokens.spaceXxs }) {
                        Text(Wire.text(conv, 'title') || tr('new_chat'))
                          .fontSize(Tokens.typeBody)
                          .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeBody))
                          .fontWeight(FontWeight.Medium)
                          .fontColor(Colors.ink)
                          .maxLines(1)
                          .textOverflow({ overflow: TextOverflow.Ellipsis })
                        if (Wire.text(conv, 'last_text')) {
                          Text(Wire.text(conv, 'last_text'))
                            .fontSize(Tokens.typeCaption)
                            .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
                            .fontColor(Colors.secondary)
                            .maxLines(1)
                            .textOverflow({ overflow: TextOverflow.Ellipsis })
                        }
                      }
                      .layoutWeight(1)
                      .alignItems(HorizontalAlign.Start)

                      SymbolGlyph(Symbols.expand).fontSize('12vp').fontColor([Colors.tertiary])
                    }
                    .width('100%')
                    .constraintSize({ minHeight: Tokens.controlTouch })
                    .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceM })
                  }
                  .width('100%')
                  .padding(0)
                  .backgroundColor(Color.Transparent)
                  .onClick(() => this.openSpaceConversation(conv))
                  .id('spaces.conv.' + (Wire.text(conv, 'session_id') || Wire.text(conv, 'id')))
                }, (conv: Record<string, Object>) => Wire.text(conv, 'session_id') || Wire.text(conv, 'id'))
              }
            }
            .width('100%')
            .backgroundColor(Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .border({
              width: PhoneStyle.surfaceEdgeWidth(0.5),
              color: PhoneStyle.cardBorder(this.env.dark),
              radius: PhoneStyle.cardRadius
            })
            .shadow(PhoneStyle.cardElevation(this.env.dark))
            .clip(true)
          }
          .width('100%')

          // About this space (SPACE.md)
          Column({ space: Tokens.spaceXs }) {
            Row() {
              PersonaSectionLabel({ text: tr('space_about_title') }).layoutWeight(1)
              if (!this.activeTrack.builtin && !this.activeTrack.archived) {
                Button(tr('edit'), { type: ButtonType.Normal })
                  .buttonStyle(ButtonStyleMode.TEXTUAL)
                  .constraintSize({ minWidth: Tokens.controlBar, minHeight: Tokens.controlBar })
                  .padding({ left: Tokens.spaceS, right: Tokens.spaceXs })
                  .fontSize(Tokens.typeSecondary)
                  .fontWeight(FontWeight.Medium)
                  .fontColor(Colors.link)
                  .backgroundColor(Color.Transparent)
                  .responseRegion(ButtonStyles.touchRegion(Tokens.controlBar))
                  .onClick(() => this.openMdEditor())
                  .id('spaces.md.edit')
              }
            }
            .width('100%')
            .alignItems(VerticalAlign.Center)

            Column({ space: Tokens.spaceS }) {
              if (this.mdLoading) {
                Text(tr('loading'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
              } else if (this.mdUnavailable || !this.spaceMd) {
                Text(tr('space_md_unavailable'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
              } else {
                if (!spaceMarkdownBody(this.spaceMd.content, trackDisplayName(this.activeTrack))) {
                  Text(tr('space_md_empty'))
                    .fontSize(Tokens.typeSecondary)
                    .fontColor(Colors.secondary)
                } else {
                  MarkdownText({
                    text: spaceMarkdownBody(this.spaceMd.content, trackDisplayName(this.activeTrack)),
                    fitContent: true
                  })
                }
                if (this.spaceMd.state.trim()) {
                  Divider().strokeWidth(Tokens.divider).color(Colors.divider)
                  Text(tr('space_md_state_prefix').replace('{state}', this.spaceMd.state.trim()))
                    .fontSize(Tokens.typeCaption)
                    .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
                    .fontColor(Colors.secondary)
                    .width('100%')
                    .id('spaces.md.state')
                }
              }
            }
            .width('100%')
            .padding(Tokens.spaceL)
            .alignItems(HorizontalAlign.Start)
            .backgroundColor(Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .border({
              width: PhoneStyle.surfaceEdgeWidth(0.5),
              color: PhoneStyle.cardBorder(this.env.dark),
              radius: PhoneStyle.cardRadius
            })
            .shadow(PhoneStyle.cardElevation(this.env.dark))
          }
          .width('100%')

          // Personal information categories
          Column({ space: Tokens.spaceXs }) {
            PersonaSectionLabel({ text: tr('space_categories_title') })
            Column({ space: Tokens.spaceS }) {
              if (this.activeTrack.default_categories.length > 0) {
                Flex({ wrap: FlexWrap.Wrap, space: { main: LengthMetrics.vp(Tokens.spaceS), cross: LengthMetrics.vp(Tokens.spaceS) } }) {
                  ForEach(this.activeTrack.default_categories, (cat: string) => {
                    PersonaStatusPill({
                      tone: 'teal',
                      label: infoCategoryLabelKey(cat) ? tr(infoCategoryLabelKey(cat)) : cat
                    })
                  }, (cat: string) => cat)
                }
                .width('100%')
              } else {
                Text(tr('space_categories_none'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
              }
            }
            .width('100%')
            .padding(Tokens.spaceL)
            .alignItems(HorizontalAlign.Start)
            .backgroundColor(Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .border({
              width: PhoneStyle.surfaceEdgeWidth(0.5),
              color: PhoneStyle.cardBorder(this.env.dark),
              radius: PhoneStyle.cardRadius
            })
            .shadow(PhoneStyle.cardElevation(this.env.dark))
          }
          .width('100%')

          if (!this.activeTrack.builtin && !this.activeTrack.archived) {
            Button(tr('space_archive_action'), { type: ButtonType.Capsule })
              .width('100%')
              .constraintSize({ minHeight: Tokens.controlBar })
              .fontSize(Tokens.typeSecondary)
              .fontWeight(FontWeight.Medium)
              .fontColor(Colors.danger)
              .backgroundColor(Colors.dangerWash)
              .enabled(!this.archiving)
              .onClick(() => this.confirmArchiveSpace(this.activeTrack!))
              .id('spaces.archive')
          }
        }
      }
      .width('100%')
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceS, bottom: Tokens.spaceXl })
    }
    .width('100%')
    .layoutWeight(1)
    .align(Alignment.TopStart)
  }

  @Builder editMdContent() {
    Scroll() {
      Column({ space: Tokens.spaceM }) {
        Text(tr('space_md_editor_hint'))
          .fontSize(Tokens.typeCaption)
          .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
          .fontColor(Colors.secondary)
          .width('100%')

        if (this.editorLoading) {
          Row() {
            LoadingProgress().width(28).height(28).color(Colors.link)
          }
          .width('100%')
          .padding(Tokens.spaceXl)
          .justifyContent(FlexAlign.Center)
        } else if (this.editorReadError) {
          Column({ space: Tokens.spaceS }) {
            Text(this.editorReadError)
              .fontSize(Tokens.typeSecondary)
              .fontColor(Colors.danger)
            Button(tr('retry'), { type: ButtonType.Capsule })
              .constraintSize({ minWidth: 96, minHeight: Tokens.controlBar })
              .fontColor(Colors.link)
              .backgroundColor(Colors.needsWash)
              .onClick(() => { void this.loadMdEditor(this.selectedSlug); })
          }
          .width('100%')
          .padding(Tokens.spaceL)
          .backgroundColor(Colors.sheetCard)
          .borderRadius(PhoneStyle.cardRadius)
        } else {
          ForEach(this.editorParts, (part: SpaceMarkdownPart, idx: number) => {
            if (part.kind === 'managed') {
              Column({ space: Tokens.spaceXs }) {
                Row({ space: Tokens.spaceXs }) {
                  SymbolGlyph($r('sys.symbol.lock_fill')).fontSize('12vp').fontColor([Colors.secondary])
                  Text(tr('space_md_managed_header'))
                    .fontSize(Tokens.typeCaption)
                    .fontWeight(FontWeight.Medium)
                    .fontColor(Colors.secondary)
                }
                Text(part.body.trim() || tr('space_md_managed_empty'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
                  .width('100%')
              }
              .width('100%')
              .padding(Tokens.spaceL)
              .alignItems(HorizontalAlign.Start)
              .backgroundColor(Colors.control)
              .borderRadius(PhoneStyle.cardRadius)
            } else if (this.editorEditable.includes(idx)) {
              TextArea({
                text: this.editorPartText(idx),
                placeholder: tr('space_md_editor_placeholder')
              })
                .width('100%')
                .constraintSize({ minHeight: 150 })
                .fontSize(Tokens.typeBody)
                .fontColor(Colors.ink)
                .backgroundColor(Colors.sheetCard)
                .borderRadius(PhoneStyle.cardRadius)
                .padding(Tokens.spaceM)
                .enabled(!this.editorSaving)
                .onChange((val: string) => this.setEditorPartText(idx, val))
                .id('spaces.md.field.' + String(idx))
            }
          }, (_part: SpaceMarkdownPart, idx: number) => (this.editorMd?.digest || '') + ':' + String(this.editorSerial) + ':' + String(idx))
        }

        if (this.editorSaveErrorKind) {
          Column({ space: Tokens.spaceS }) {
            Text(
              this.editorSaveErrorKind === 'other' && this.editorSaveDetail
                ? this.editorSaveDetail
                : tr(spaceMdErrorKey(this.editorSaveErrorKind as SpaceMdErrorKind))
            )
              .fontSize(Tokens.typeCaption)
              .fontColor(Colors.danger)
              .width('100%')
              .id('spaces.md.error')
            if (this.editorSaveErrorKind === 'stale') {
              Button(tr('space_md_load_latest'), { type: ButtonType.Capsule })
                .constraintSize({ minHeight: Tokens.controlBar })
                .fontColor(Colors.link)
                .backgroundColor(Colors.needsWash)
                .onClick(() => { void this.loadMdEditor(this.selectedSlug); })
                .id('spaces.md.reload')
            }
          }
          .width('100%')
          .padding(Tokens.spaceL)
          .alignItems(HorizontalAlign.Start)
          .backgroundColor(Colors.dangerWash)
          .borderRadius(PhoneStyle.cardRadius)
        }

        Button(tr('save'), { type: ButtonType.Capsule })
          .width('100%')
          .constraintSize({ minHeight: Tokens.controlBar })
          .fontSize(Tokens.typeBody)
          .fontWeight(FontWeight.Medium)
          .fontColor(Colors.onAction)
          .backgroundColor(this.isEditorChanged() && !this.editorSaving ? Colors.action : Colors.control)
          .enabled(this.isEditorChanged() && !this.editorSaving)
          .onClick(() => { void this.saveMdEditor(); })
          .id('spaces.md.save')
      }
      .width('100%')
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceXl })
    }
    .width('100%')
    .layoutWeight(1)
    .align(Alignment.TopStart)
  }

  @Builder createSpaceContent() {
    Scroll() {
      Column({ space: Tokens.spaceM }) {
        Text(tr('space_new_intro'))
          .fontSize(Tokens.typeCaption)
          .fontColor(Colors.secondary)
          .width('100%')

        Column({ space: Tokens.spaceXs }) {
          PersonaSectionLabel({ text: tr('space_new_name_label') })
          TextInput({ text: this.createTitle, placeholder: tr('space_new_name_placeholder') })
            .width('100%')
            .constraintSize({ minHeight: Tokens.controlBar })
            .fontSize(Tokens.typeBody)
            .fontColor(Colors.ink)
            .backgroundColor(Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .padding({ left: Tokens.spaceL, right: Tokens.spaceL })
            .onChange((val: string) => { this.createTitle = val; })
            .id('spaces.create.title')
        }
        .width('100%')

        Column({ space: Tokens.spaceXs }) {
          PersonaSectionLabel({ text: tr('space_new_about_label') })
          TextInput({ text: this.createAbout, placeholder: tr('space_new_about_placeholder') })
            .width('100%')
            .constraintSize({ minHeight: Tokens.controlBar })
            .fontSize(Tokens.typeBody)
            .fontColor(Colors.ink)
            .backgroundColor(Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .padding({ left: Tokens.spaceL, right: Tokens.spaceL })
            .onChange((val: string) => { this.createAbout = val; })
            .id('spaces.create.about')
        }
        .width('100%')

        Column({ space: Tokens.spaceXs }) {
          PersonaSectionLabel({ text: tr('space_new_icon_label') })
          Flex({ wrap: FlexWrap.Wrap, space: { main: LengthMetrics.vp(Tokens.spaceS), cross: LengthMetrics.vp(Tokens.spaceS) } }) {
            ForEach(SPACE_ICON_TOKENS.slice(), (token: string) => {
              Button({ type: ButtonType.Normal }) {
                SymbolGlyph(spaceSymbol(token))
                  .fontSize('20vp')
                  .fontColor([this.createIcon === token ? Colors.link : Colors.secondary])
              }
              .width(Tokens.controlBar)
              .height(Tokens.controlBar)
              .padding(0)
              .backgroundColor(this.createIcon === token ? Colors.needsWash : Colors.sheetCard)
              .borderRadius(Tokens.radiusControl)
              .accessibilityText(tr(spaceIconLabelKey(token)))
              .onClick(() => {
                Haptics.selection();
                this.createIcon = token;
              })
              .id('spaces.create.icon.' + token)
            }, (token: string) => token)
          }
          .width('100%')
        }
        .width('100%')

        Column({ space: Tokens.spaceXs }) {
          PersonaSectionLabel({ text: tr('space_categories_title') })
          Column() {
            ForEach(INFO_CATEGORIES.slice(), (cat: string, idx: number) => {
              if (idx > 0) Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
              Row({ space: Tokens.spaceM }) {
                Text(tr(infoCategoryLabelKey(cat)))
                  .fontSize(Tokens.typeBody)
                  .fontColor(Colors.ink)
                  .layoutWeight(1)
                Toggle({ type: ToggleType.Switch, isOn: this.createCategories.includes(cat) })
                  .selectedColor(Colors.action)
                  .onChange(() => this.toggleCreateCategory(cat))
                  .id('spaces.create.cat.' + cat)
              }
              .width('100%')
              .constraintSize({ minHeight: Tokens.controlTouch })
              .padding({ left: Tokens.spaceL, right: Tokens.spaceL })
            }, (cat: string) => cat)
          }
          .width('100%')
          .backgroundColor(Colors.sheetCard)
          .borderRadius(PhoneStyle.cardRadius)
          .border({
            width: PhoneStyle.surfaceEdgeWidth(0.5),
            color: PhoneStyle.cardBorder(this.env.dark),
            radius: PhoneStyle.cardRadius
          })
          .clip(true)
        }
        .width('100%')

        if (this.createKinds.length > 1) {
          Column({ space: Tokens.spaceXs }) {
            PersonaSectionLabel({ text: tr('space_new_kind_label') })
            Flex({ wrap: FlexWrap.Wrap, space: { main: LengthMetrics.vp(Tokens.spaceS), cross: LengthMetrics.vp(Tokens.spaceS) } }) {
              ForEach(this.createKinds, (k: AssistantTrackKind) => {
                Button(k.slug === DEFAULT_SPACE_KIND ? tr('spaces_title') : (k.title || k.slug), { type: ButtonType.Capsule })
                  .constraintSize({ minHeight: Tokens.controlBar })
                  .padding({ left: Tokens.spaceL, right: Tokens.spaceL })
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(this.createKind === k.slug ? Colors.link : Colors.secondary)
                  .backgroundColor(this.createKind === k.slug ? Colors.needsWash : Colors.sheetCard)
                  .onClick(() => {
                    Haptics.selection();
                    this.createKind = k.slug;
                  })
              }, (k: AssistantTrackKind) => k.slug)
            }
          }
          .width('100%')
        }

        if (this.createError) {
          Text(this.createError)
            .fontSize(Tokens.typeCaption)
            .fontColor(Colors.danger)
            .width('100%')
            .padding(Tokens.spaceM)
            .backgroundColor(Colors.dangerWash)
            .borderRadius(PhoneStyle.cardRadius)
        }

        Button(this.createBusy ? tr('space_creating') : tr('space_create_action'), { type: ButtonType.Capsule })
          .width('100%')
          .constraintSize({ minHeight: Tokens.controlBar })
          .fontSize(Tokens.typeBody)
          .fontWeight(FontWeight.Medium)
          .fontColor(Colors.onAction)
          .backgroundColor(this.createTitle.trim() && !this.createBusy ? Colors.action : Colors.control)
          .enabled(!!this.createTitle.trim() && !this.createBusy)
          .onClick(() => { void this.submitCreateSpace(); })
          .id('spaces.create.submit')
      }
      .width('100%')
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceXl })
    }
    .width('100%')
    .layoutWeight(1)
    .align(Alignment.TopStart)
  }

  build() {
    Column({ space: 0 }) {
      PersonaSheetHeader({
        title: this.headerTitle(),
        leadingMark: this.mode === 'list' ? 'navigationClose' : 'navigationBack',
        closeIdentity: 'spaces.sheet.close',
        trailingLabel: this.headerTrailing(),
        trailingIdentity: this.mode === 'list' ? 'spaces.new.open' : 'spaces.md.header_save',
        showDivider: true,
        onClose: () => this.handleHeaderClose(),
        onTrailing: () => this.handleHeaderTrailing()
      })

      if (this.mode === 'list') {
        this.spacesListContent()
      } else if (this.mode === 'home') {
        this.spaceHomeContent()
      } else if (this.mode === 'edit_md') {
        this.editMdContent()
      } else {
        this.createSpaceContent()
      }
    }
    .width('100%')
    .height('100%')
    .backgroundColor(Colors.sheetBackground)
    .id('spaces.sheet')
  }
}

function parseTrackResponseFallback(raw: Record<string, Object>, fallback: AssistantTrack): AssistantTrack {
  return parseTrack(raw) || fallback;
}

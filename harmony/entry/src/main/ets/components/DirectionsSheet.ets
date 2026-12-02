import { LengthMetrics } from '@kit.ArkUI';
import { Colors } from '../design/Colors';
import { ButtonStyles } from '../design/Controls';
import { PersonaSectionLabel, PersonaSheetHeader, PersonaStatusPill, PersonaStatusTone } from '../design/NormalizedPrimitives';
import { PhoneStyle } from '../design/PhoneStyle';
import { tr, trError } from '../design/Strings';
import { Symbols } from '../design/Symbols';
import { Tokens } from '../design/Tokens';
import {
  DIRECTION_FIRST_COUNT,
  directionActiveCount,
  DirectionAgentLine,
  directionDetailPath,
  DirectionDetailRead,
  directionDoneCount,
  DirectionFiledSession,
  DirectionNode,
  DirectionStandingInfo,
  DirectionTaskNode,
  directionTaskStateLabelKey,
  directionTaskStateTone,
  directionTreePath,
  flattenTaskAgents,
  isDirectionsRouteMissing,
  parseDirectionDetailResponse,
  parseDirectionTreeResponse,
  resolveFiledSessionStanding,
  shownFiledSessions
} from '../core/Directions';
import { ClientModel } from '../models/ClientModel';
import { ResourceRow, Wire } from '../models/Wire';
import { HttpFailure } from '../platform/HubTransport';
import { Haptics } from '../platform/Haptics';
import { NativeEnvironment, nativeEnvironment } from '../platform/NativeEnvironment';
import { NeedsYouPulseDot, WorkingArcSpinner } from './StatusMotionMarks';

@ComponentV2
export struct DirectionsSheet {
  @Require @Param model: ClientModel;
  @Param initialDirectionId: string = '';
  @Param backRevision: number = 0;
  @Event onCanStepBackChange: (canStepBack: boolean) => void = () => {};
  @Event onOpenSession: (row: ResourceRow) => void = () => {};
  @Event onClose: () => void = () => {};

  @Local private env: NativeEnvironment = nativeEnvironment;
  @Local private supported: boolean = true;
  @Local private loading: boolean = false;
  @Local private pullRefreshing: boolean = false;
  @Local private pressedDirId: string = '';
  @Local private loadError: string = '';
  @Local private directions: DirectionNode[] = [];
  @Local private selectedId: string = '';

  // Direction Detail state
  @Local private detail: DirectionDetailRead | undefined = undefined;
  @Local private detailLoading: boolean = false;
  @Local private detailError: string = '';
  @Local private detailGone: boolean = false;
  @Local private showsAllFiled: boolean = false;
  @Local private foldedFiled: boolean = false;
  @Local private openTasks: string[] = [];

  private mounted: boolean = false;
  private treeRevision: number = 0;
  private detailRevision: number = 0;

  aboutToAppear(): void {
    this.mounted = true;
    this.onCanStepBackChange(!!this.selectedId);
    void this.loadTree();
  }

  @Monitor('selectedId')
  onSelectedDirectionChanged(): void {
    this.onCanStepBackChange(!!this.selectedId);
  }

  @Monitor('backRevision')
  onBackRequested(): void {
    if (this.selectedId) this.selectedId = '';
  }

  aboutToDisappear(): void {
    this.mounted = false;
    this.treeRevision++;
    this.detailRevision++;
  }

  @Monitor('model', 'model.connected', 'model.profile')
  onModelChanged(): void {
    void this.loadTree();
  }

  @Computed get activeDirection(): DirectionNode | undefined {
    return this.directions.find((d: DirectionNode) => d.id === this.selectedId);
  }

  private async loadTree(): Promise<void> {
    const owner = this.model;
    const rev = ++this.treeRevision;
    if (!owner.connected && !owner.demo) {
      this.loading = false;
      this.loadError = tr('offline');
      return;
    }
    if (!owner.repo().isDefaultManager()) {
      this.supported = false;
      this.directions = [];
      this.loading = false;
      return;
    }
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    this.loading = true;
    this.loadError = '';
    try {
      const res = await owner.repo().call(directionTreePath());
      if (!this.mounted || rev !== this.treeRevision || owner !== this.model || !owner.owns(generation, scope)) return;
      this.supported = true;
      this.directions = parseDirectionTreeResponse(res).directions;
      if (this.initialDirectionId && !this.selectedId && this.directions.some((d: DirectionNode) => d.id === this.initialDirectionId)) {
        this.openDirection(this.initialDirectionId);
      }
    } catch (err) {
      if (!this.mounted || rev !== this.treeRevision || owner !== this.model || !owner.owns(generation, scope)) return;
      const status = err instanceof HttpFailure ? err.status : 0;
      const code = err instanceof HttpFailure ? err.code : '';
      if (isDirectionsRouteMissing(status, code)) {
        this.supported = false;
        this.directions = [];
        return;
      }
      this.loadError = trError((err as Error).message || 'failed');
    } finally {
      if (this.mounted && rev === this.treeRevision && owner === this.model && owner.owns(generation, scope)) {
        this.loading = false;
      }
    }
  }

  private openDirection(id: string): void {
    Haptics.selection();
    this.selectedId = id;
    this.showsAllFiled = false;
    this.foldedFiled = false;
    this.openTasks = [];
    void this.loadDirectionDetail(id);
  }

  private async loadDirectionDetail(id: string): Promise<void> {
    const owner = this.model;
    const rev = ++this.detailRevision;
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const current = (): boolean => this.mounted && rev === this.detailRevision && owner === this.model && owner.owns(generation, scope);
    this.detail = undefined;
    this.detailError = '';
    this.detailGone = false;
    this.detailLoading = true;
    try {
      const res = await owner.repo().call(directionDetailPath(id));
      if (!current()) return;
      this.detail = parseDirectionDetailResponse(res);
    } catch (err) {
      if (!current()) return;
      const status = err instanceof HttpFailure ? err.status : 0;
      const code = err instanceof HttpFailure ? err.code : '';
      if (status === 404 && code === 'direction_not_found') {
        this.detailGone = true;
        return;
      }
      if (isDirectionsRouteMissing(status, code)) {
        this.supported = false;
        this.selectedId = '';
        return;
      }
      this.detailError = trError((err as Error).message || 'failed');
    } finally {
      if (current()) this.detailLoading = false;
    }
  }

  private toggleTask(taskId: string): void {
    Haptics.selection();
    if (this.openTasks.includes(taskId)) {
      this.openTasks = this.openTasks.filter((id: string) => id !== taskId);
    } else {
      this.openTasks = this.openTasks.concat([taskId]);
    }
  }

  private openSessionTarget(machineId: string, sessionId: string, title: string, fallbackKind: string = 'session'): void {
    if (!sessionId) return;
    const pool = this.model.directorySessions.concat(this.model.sessions).concat(this.model.conversations);
    const existing = pool.find((r: ResourceRow) =>
      (!machineId || r.machine === machineId) && (r.session || r.id) === sessionId
    );
    if (existing) {
      Haptics.selection();
      this.onClose();
      this.onOpenSession(existing);
      return;
    }
    const payload = Wire.payload(
      ['id', 'session_id', 'machine_id', 'manager', 'title'],
      [sessionId, sessionId, machineId || this.model.mainMachineId, this.model.profile.manager, title || tr('agent_untitled')]
    );
    const row = ResourceRow.from(payload, fallbackKind);
    row.group = this.model.profile.id;
    row.manager = this.model.profile.manager;
    row.machine = machineId || this.model.mainMachineId;
    row.session = sessionId;
    Haptics.selection();
    this.onClose();
    this.onOpenSession(row);
  }

  private liveStateFor(machineId: string, sessionId: string): string {
    const pool = this.model.directorySessions.concat(this.model.sessions);
    const row = pool.find((r: ResourceRow) =>
      (!machineId || r.machine === machineId) && (r.session || r.id) === sessionId
    );
    return row ? (row.state || Wire.text(row.data(), 'status')) : '';
  }

  private dotColor(standing: DirectionStandingInfo): ResourceColor {
    if (standing.tone === 'needs') return Colors.needs;
    if (standing.tone === 'working') return Colors.working;
    if (standing.tone === 'unread') return Colors.unread;
    return Colors.secondary;
  }

  @Builder liveStatusDot(kind: string, tone: 'needs' | 'working' | 'unread' | 'neutral') {
    if (kind === 'needs_you' || tone === 'needs') {
      NeedsYouPulseDot({ dotSize: 8, tint: Colors.needs, surface: Colors.sheetCard, bordered: false })
    } else if (kind === 'working' || tone === 'working') {
      WorkingArcSpinner({ diameter: 12, tint: Colors.working, surface: Color.Transparent, showCoreDot: true })
    } else {
      Circle().width(8).height(8).fill(tone === 'unread' ? Colors.unread : Colors.secondary)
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
          .onClick(() => {
            if (this.selectedId) {
              void this.loadDirectionDetail(this.selectedId);
            } else {
              void this.loadTree();
            }
          })
          .id('directions.retry')
      }
    }
    .width('100%')
    .layoutWeight(1)
    .padding(Tokens.spaceXl)
    .justifyContent(FlexAlign.Center)
    .alignItems(HorizontalAlign.Center)
    .id(identity)
  }

  @Builder treeContent() {
    if (this.loading && this.directions.length === 0) {
      Column() {
        LoadingProgress().width(32).height(32).color(Colors.link)
      }
      .width('100%')
      .layoutWeight(1)
      .justifyContent(FlexAlign.Center)
      .alignItems(HorizontalAlign.Center)
    } else if (!this.supported) {
      this.emptyState(
        $r('sys.symbol.pin'),
        tr('directions_unsupported_title'),
        tr('directions_unsupported_message'),
        'directions.unsupported'
      )
    } else if (this.loadError && this.directions.length === 0) {
      this.emptyState(
        $r('sys.symbol.exclamationmark_triangle_fill'),
        tr('directions_failed_title'),
        this.loadError,
        'directions.failed',
        true
      )
    } else if (this.directions.length === 0) {
      this.emptyState(
        $r('sys.symbol.pin'),
        tr('directions_empty_title'),
        tr('directions_empty_message'),
        'directions.empty'
      )
    } else {
      Refresh({ refreshing: $$this.pullRefreshing }) {
      List({ space: Tokens.spaceS }) {
        ForEach(this.directions, (dir: DirectionNode) => {
          ListItem() {
            Button({ type: ButtonType.Normal }) {
              Row({ space: Tokens.spaceM }) {
                Stack({ alignContent: Alignment.Center }) {
                  if (dir.running) {
                    WorkingArcSpinner({ diameter: 16, tint: Colors.working, surface: Color.Transparent, showCoreDot: true })
                  } else {
                    SymbolGlyph($r('sys.symbol.pin')).fontSize('18vp').fontColor([Colors.link])
                  }
                }
                .width(Tokens.controlBar)
                .height(Tokens.controlBar)
                .borderRadius(Tokens.radiusControl)
                .backgroundColor(dir.running ? Colors.workingWash : Colors.needsWash)
                .flexShrink(0)

                Column({ space: Tokens.spaceXs }) {
                  Text(dir.secretary ? tr('directions_secretary') : (dir.name || dir.id))
                    .fontSize(Tokens.typeBody)
                    .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeBody))
                    .fontWeight(FontWeight.Medium)
                    .fontColor(Colors.ink)
                    .maxLines(1)
                    .textOverflow({ overflow: TextOverflow.Ellipsis })

                  Flex({ wrap: FlexWrap.Wrap, space: { main: LengthMetrics.vp(Tokens.spaceXs), cross: LengthMetrics.vp(Tokens.spaceXs) } }) {
                    if (dir.counts.needs_you > 0) {
                      PersonaStatusPill({
                        tone: 'needs',
                        label: dir.counts.needs_you === 1
                          ? tr('directions_count_needs_you_one')
                          : tr('directions_count_needs_you').replace('{count}', String(dir.counts.needs_you)),
                        showDot: true
                      })
                    }
                    PersonaStatusPill({
                      tone: 'working',
                      label: tr('directions_count_active').replace('{count}', String(directionActiveCount(dir)))
                    })
                    PersonaStatusPill({
                      tone: 'neutral',
                      label: tr('directions_count_done').replace('{count}', String(directionDoneCount(dir)))
                    })
                  }
                }
                .layoutWeight(1)
                .alignItems(HorizontalAlign.Start)

                SymbolGlyph(Symbols.expand).fontSize('12vp').fontColor([Colors.tertiary])
              }
              .width('100%')
              .constraintSize({ minHeight: Tokens.controlTouch })
              .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceM })
              .alignItems(VerticalAlign.Center)
            }
            .width('100%')
            .padding(0)
            .backgroundColor(this.pressedDirId === dir.id ? Colors.pressOverlay : Colors.sheetCard)
            .borderRadius(PhoneStyle.cardRadius)
            .border({
              width: PhoneStyle.surfaceEdgeWidth(0.5),
              color: PhoneStyle.cardBorder(this.env.dark),
              radius: PhoneStyle.cardRadius
            })
            .shadow(PhoneStyle.cardElevation(this.env.dark))
            .onTouch((event: TouchEvent) => {
              if (event.type === TouchType.Down) this.pressedDirId = dir.id;
              else if (event.type === TouchType.Up || event.type === TouchType.Cancel) {
                if (this.pressedDirId === dir.id) this.pressedDirId = '';
              }
            })
            .onClick(() => this.openDirection(dir.id))
            .id('directions.row.' + dir.id)
          }
        }, (dir: DirectionNode) => dir.id + ':' + String(dir.running) + ':' + String(dir.tasks.length))
      }
      .width('100%')
      .height('100%')
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceL })
      }.layoutWeight(1).width('100%').onRefreshing(() => {
        this.pullRefreshing = true;
        this.loadTree().finally(() => { this.pullRefreshing = false; });
      })
    }
  }

  @Builder detailContent() {
    if (this.detailGone) {
      this.emptyState(
        $r('sys.symbol.info_circle'),
        tr('directions_gone_title'),
        tr('directions_gone_message'),
        'directions.detail.gone'
      )
    } else if (!this.activeDirection && this.detailLoading && !this.detail) {
      Column() {
        LoadingProgress().width(32).height(32).color(Colors.link)
      }
      .width('100%')
      .layoutWeight(1)
      .justifyContent(FlexAlign.Center)
      .alignItems(HorizontalAlign.Center)
    } else if (!this.activeDirection && this.detailError && !this.detail) {
      this.emptyState(
        $r('sys.symbol.exclamationmark_triangle_fill'),
        tr('directions_failed_title'),
        this.detailError,
        'directions.detail.error',
        true
      )
    } else {
      Scroll() {
        Column({ space: Tokens.spaceM }) {
          if (this.detail?.ended_at) {
            Row({ space: Tokens.spaceS }) {
              SymbolGlyph($r('sys.symbol.info_circle')).fontSize('16vp').fontColor([Colors.secondary])
              Text(tr('directions_ended_banner'))
                .fontSize(Tokens.typeCaption)
                .fontColor(Colors.secondary)
                .layoutWeight(1)
            }
            .width('100%')
            .padding(Tokens.spaceM)
            .backgroundColor(Colors.control)
            .borderRadius(PhoneStyle.cardRadius)
            .id('directions.detail.ended')
          }

          if (this.activeDirection && this.activeDirection.tasks.length > 0) {
            Column({ space: Tokens.spaceXs }) {
              PersonaSectionLabel({
                text: tr('directions_in_progress_title'),
                trailing: String(this.activeDirection.tasks.length)
              })
              Column() {
                ForEach(this.activeDirection.tasks, (task: DirectionTaskNode, idx: number) => {
                  if (idx > 0) Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
                  Column({ space: 0 }) {
                    Button({ type: ButtonType.Normal }) {
                      Row({ space: Tokens.spaceS }) {
                        Text(task.title || tr('directions_untitled_todo'))
                          .fontSize(Tokens.typeSecondary)
                          .fontWeight(FontWeight.Medium)
                          .fontColor(Colors.ink)
                          .maxLines(1)
                          .textOverflow({ overflow: TextOverflow.Ellipsis })
                          .layoutWeight(1)

                        PersonaStatusPill({
                          tone: directionTaskStateTone(task.state) as PersonaStatusTone,
                          label: tr(directionTaskStateLabelKey(task.state))
                        })

                        if (task.agents.length > 0) {
                          SymbolGlyph(this.openTasks.includes(task.id) ? Symbols.down : Symbols.expand)
                            .fontSize('12vp')
                            .fontColor([Colors.secondary])
                        }
                      }
                      .width('100%')
                      .constraintSize({ minHeight: Tokens.controlBar })
                      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceS, bottom: Tokens.spaceS })
                    }
                    .width('100%')
                    .padding(0)
                    .backgroundColor(Color.Transparent)
                    .onClick(() => {
                      if (task.agents.length > 0) this.toggleTask(task.id);
                    })
                    .id('directions.task.' + task.id)

                    if (this.openTasks.includes(task.id)) {
                      ForEach(flattenTaskAgents(task), (line: DirectionAgentLine) => {
                        Button({ type: ButtonType.Normal }) {
                          Row({ space: Tokens.spaceS }) {
                            this.liveStatusDot(line.node.state, line.node.state === 'needs_you' ? 'needs' : line.node.state === 'working' ? 'working' : 'neutral')
                            Text(line.node.title || line.node.agent || tr('agent_untitled'))
                              .fontSize(Tokens.typeSecondary)
                              .fontColor(Colors.ink)
                              .maxLines(1)
                              .textOverflow({ overflow: TextOverflow.Ellipsis })
                              .layoutWeight(1)
                            SymbolGlyph(Symbols.expand).fontSize('12vp').fontColor([Colors.tertiary])
                          }
                          .width('100%')
                          .constraintSize({ minHeight: Tokens.controlBar })
                          .padding({
                            left: Tokens.spaceL + (line.depth + 1) * Tokens.spaceL,
                            right: Tokens.spaceL,
                            top: Tokens.spaceXs,
                            bottom: Tokens.spaceXs
                          })
                        }
                        .width('100%')
                        .padding(0)
                        .backgroundColor(Color.Transparent)
                        .onClick(() => this.openSessionTarget(line.node.machine_id, line.node.session_id, line.node.title))
                        .id('directions.task.agent.' + line.node.session_id)
                      }, (line: DirectionAgentLine) => line.node.machine_id + '/' + line.node.session_id)
                    }
                  }
                }, (task: DirectionTaskNode) => task.id + ':' + task.state + ':' + String(this.openTasks.includes(task.id)))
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
          }

          // Filed sessions ("Added Here")
          Column({ space: Tokens.spaceXs }) {
            Row() {
              PersonaSectionLabel({
                text: this.detail && this.detail.sessions.length > 0
                  ? tr('directions_added_here_title') + ' · ' + String(this.detail.sessions.length)
                  : tr('directions_added_here_title')
              }).layoutWeight(1)

              if (this.detail && this.detail.sessions.length > 0) {
                Button(tr(this.foldedFiled ? 'directions_expand_all' : 'directions_collapse_all'), { type: ButtonType.Normal })
                  .buttonStyle(ButtonStyleMode.TEXTUAL)
                  .constraintSize({ minWidth: Tokens.controlBar, minHeight: Tokens.controlBar })
                  .padding({ left: Tokens.spaceS, right: Tokens.spaceXs })
                  .fontSize(Tokens.typeCaption)
                  .fontColor(Colors.link)
                  .backgroundColor(Color.Transparent)
                  .responseRegion(ButtonStyles.touchRegion(Tokens.controlBar))
                  .onClick(() => {
                    Haptics.selection();
                    if (this.foldedFiled) {
                      this.foldedFiled = false;
                      this.showsAllFiled = true;
                    } else {
                      this.foldedFiled = true;
                    }
                  })
                  .id('directions.filed.fold')
              }
            }
            .width('100%')
            .alignItems(VerticalAlign.Center)

            Column() {
              if (this.detailLoading && !this.detail) {
                Row() {
                  LoadingProgress().width(24).height(24).color(Colors.link)
                }
                .width('100%')
                .constraintSize({ minHeight: Tokens.controlTouch })
                .justifyContent(FlexAlign.Center)
              } else if (this.detailError && !this.detail) {
                Row({ space: Tokens.spaceS }) {
                  Text(this.detailError)
                    .fontSize(Tokens.typeSecondary)
                    .fontColor(Colors.danger)
                    .layoutWeight(1)
                  Button(tr('retry'), { type: ButtonType.Normal })
                    .buttonStyle(ButtonStyleMode.TEXTUAL)
                    .constraintSize({ minWidth: Tokens.controlBar, minHeight: Tokens.controlBar })
                    .fontColor(Colors.link)
                    .onClick(() => { void this.loadDirectionDetail(this.selectedId); })
                }
                .width('100%')
                .padding(Tokens.spaceL)
              } else if (this.detail?.sessions_unavailable) {
                Text(tr('directions_sessions_unavailable'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
                  .width('100%')
                  .padding(Tokens.spaceL)
              } else if (!this.detail || this.detail.sessions.length === 0) {
                Text(tr('directions_filed_empty'))
                  .fontSize(Tokens.typeSecondary)
                  .fontColor(Colors.secondary)
                  .width('100%')
                  .padding(Tokens.spaceL)
              } else {
                ForEach(
                  shownFiledSessions(this.detail.sessions, this.showsAllFiled, this.foldedFiled),
                  (filed: DirectionFiledSession, idx: number) => {
                    if (idx > 0) Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
                    this.filedSessionRow(filed)
                  },
                  (filed: DirectionFiledSession) => filed.machine_id + '/' + filed.session_id + ':' + filed.state
                )

                if (!this.foldedFiled && this.detail.sessions.length > DIRECTION_FIRST_COUNT) {
                  Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
                  Button(
                    this.showsAllFiled
                      ? tr('directions_show_first').replace('{count}', String(DIRECTION_FIRST_COUNT))
                      : tr('directions_show_all').replace('{count}', String(this.detail.sessions.length)),
                    { type: ButtonType.Normal }
                  )
                    .buttonStyle(ButtonStyleMode.TEXTUAL)
                    .width('100%')
                    .constraintSize({ minHeight: Tokens.controlBar })
                    .fontSize(Tokens.typeSecondary)
                    .fontColor(Colors.link)
                    .backgroundColor(Color.Transparent)
                    .onClick(() => {
                      Haptics.selection();
                      this.showsAllFiled = !this.showsAllFiled;
                    })
                    .id('directions.filed.more')
                }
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
        }
        .width('100%')
        .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceXl })
      }
      .width('100%')
      .layoutWeight(1)
      .align(Alignment.TopStart)
    }
  }

  @Builder filedSessionRow(filed: DirectionFiledSession) {
    this.filedSessionRowContent(filed, resolveFiledSessionStanding(filed, this.liveStateFor(filed.machine_id, filed.session_id)))
  }

  @Builder filedSessionRowContent(filed: DirectionFiledSession, standing: DirectionStandingInfo) {
    Button({ type: ButtonType.Normal }) {
      Row({ space: Tokens.spaceM }) {
        this.liveStatusDot(standing.kind, standing.tone)
        Column({ space: Tokens.spaceXxs }) {
          Row({ space: Tokens.spaceS }) {
            Text(filed.title || tr('agent_untitled'))
              .fontSize(Tokens.typeBody)
              .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeBody))
              .fontWeight(FontWeight.Medium)
              .fontColor(Colors.ink)
              .maxLines(1)
              .textOverflow({ overflow: TextOverflow.Ellipsis })
              .layoutWeight(1)

            if (standing.labelKey) {
              PersonaStatusPill({
                tone: standing.tone,
                label: tr(standing.labelKey)
              })
            }
          }
          .width('100%')
          .alignItems(VerticalAlign.Center)

          Text(tr(filed.source === 'leader' ? 'directions_added_by_leader' : 'directions_added_by_you'))
            .fontSize(Tokens.typeCaption)
            .fontColor(Colors.secondary)
            .maxLines(1)
        }
        .layoutWeight(1)
        .alignItems(HorizontalAlign.Start)

        SymbolGlyph(Symbols.expand).fontSize('12vp').fontColor([Colors.tertiary])
      }
      .width('100%')
      .constraintSize({ minHeight: Tokens.controlTouch })
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceM })
      .alignItems(VerticalAlign.Center)
    }
    .width('100%')
    .padding(0)
    .backgroundColor(Color.Transparent)
    .onClick(() => this.openSessionTarget(filed.machine_id, filed.session_id, filed.title))
    .id('directions.filed.' + filed.session_id)
  }

  build() {
    Column({ space: 0 }) {
      PersonaSheetHeader({
        title: this.selectedId
          ? (this.activeDirection?.name || this.detail?.name || tr('directions_title'))
          : tr('directions_title'),
        leadingMark: this.selectedId ? 'navigationBack' : 'navigationClose',
        closeIdentity: 'directions.sheet.close',
        trailingLabel: this.selectedId ? tr('refresh') : '',
        trailingIdentity: 'directions.detail.refresh',
        showDivider: true,
        onClose: () => {
          if (this.selectedId) {
            this.selectedId = '';
          } else {
            this.onClose();
          }
        },
        onTrailing: () => {
          if (this.selectedId) void this.loadDirectionDetail(this.selectedId);
        }
      })

      if (this.selectedId) {
        this.detailContent()
      } else {
        this.treeContent()
      }
    }
    .width('100%')
    .height('100%')
    .backgroundColor(Colors.sheetBackground)
    .id('directions.sheet')
  }
}

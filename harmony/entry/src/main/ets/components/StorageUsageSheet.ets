import { Colors } from '../design/Colors';
import { ButtonStyles } from '../design/Controls';
import { PersonaSectionLabel, PersonaSheetHeader, PersonaStatusPill } from '../design/NormalizedPrimitives';
import { PhoneStyle } from '../design/PhoneStyle';
import { tr, trError } from '../design/Strings';
import { Symbols } from '../design/Symbols';
import { Tokens } from '../design/Tokens';
import {
  buildStorageBreadcrumbs,
  buildStorageChildBars,
  classifyStorageUsageError,
  formatStorageBytes,
  parseStorageUsageReport,
  resolveStorageTargetIndex,
  StorageBreadcrumb,
  StorageMachineRef,
  StorageUsageCategory,
  StorageUsageChildBar,
  StorageUsageErrorInfo,
  StorageUsageNode,
  StorageUsageReport,
  storageCategoryLabelKey,
  storageFixedNameKey,
  storageMachineKey,
  storageNodeFallbackName,
  storageUsagePath,
  uniqueStorageMachineIndices
} from '../core/StorageUsageMap';
import { ClientModel } from '../models/ClientModel';
import { ResourceRow } from '../models/Wire';
import { HttpFailure } from '../platform/HubTransport';
import { Haptics } from '../platform/Haptics';
import { NativeEnvironment, nativeEnvironment } from '../platform/NativeEnvironment';

const SCAN_POLL_MS = 1000;
const MAX_SCAN_POLLS = 15;

@ComponentV2
export struct StorageUsageSheet {
  @Require @Param model: ClientModel;
  @Param initialMachine: ResourceRow | undefined = undefined;
  @Event onClose: () => void = () => {};

  @Local private env: NativeEnvironment = nativeEnvironment;
  @Local private selectedMachineId: string = '';
  @Local private selectedMachineKey: string = '';
  @Local private currentPath: string = '';
  @Local private report: StorageUsageReport | undefined = undefined;
  @Local private loading: boolean = false;
  @Local private pullRefreshing: boolean = false;
  @Local private pressedBarId: string = '';
  @Local private scanning: boolean = false;
  @Local private errorInfo: StorageUsageErrorInfo | undefined = undefined;

  private mounted: boolean = false;
  private revision: number = 0;
  private pollTimer: number = -1;
  private pollCount: number = 0;
  private lastScope: string = '';

  aboutToAppear(): void {
    this.mounted = true;
    this.lastScope = this.model.scope();
    this.syncDefaultMachine();
    if (this.selectedMachineId) {
      void this.loadUsage('', false);
    }
  }

  aboutToDisappear(): void {
    this.mounted = false;
    this.revision++;
    this.clearPoll();
  }

  @Monitor('model', 'model.connected', 'model.profile', 'initialMachine')
  onContextChanged(): void {
    const scope = this.model.scope();
    if (scope !== this.lastScope) {
      this.lastScope = scope;
      this.report = undefined;
      this.currentPath = '';
      this.errorInfo = undefined;
      this.loading = false;
      this.scanning = false;
    }
    this.syncDefaultMachine();
    if (this.selectedMachineId) {
      void this.loadUsage(this.currentPath, false);
    }
  }

  private clearPoll(): void {
    if (this.pollTimer !== -1) {
      clearTimeout(this.pollTimer);
      this.pollTimer = -1;
    }
  }

  private toRef(row: ResourceRow): StorageMachineRef {
    return {
      id: row.id,
      group: row.group || this.model.profile.id,
      manager: row.manager || '',
      title: row.title || row.id
    };
  }

  private machineOptions(): ResourceRow[] {
    const base = this.model.directoryMachines.length > 0 ? this.model.directoryMachines : this.model.machines;
    const pool = this.initialMachine && !base.some((r: ResourceRow) =>
      storageMachineKey(this.toRef(r)) === storageMachineKey(this.toRef(this.initialMachine!))
    ) ? [this.initialMachine].concat(base) : base;
    const refs = pool.map((r: ResourceRow) => this.toRef(r));
    const indices = uniqueStorageMachineIndices(refs);
    return indices.map((idx: number) => pool[idx]);
  }

  private syncDefaultMachine(): void {
    const options = this.machineOptions();
    const refs = options.map((r: ResourceRow) => this.toRef(r));
    const initRef = this.initialMachine ? this.toRef(this.initialMachine) : undefined;
    const idx = resolveStorageTargetIndex(refs, initRef, this.selectedMachineKey, this.model.mainMachineId);
    if (idx >= 0 && options[idx]) {
      this.selectedMachineId = options[idx].id;
      this.selectedMachineKey = storageMachineKey(refs[idx]);
    } else if (this.initialMachine) {
      this.selectedMachineId = this.initialMachine.id;
      this.selectedMachineKey = storageMachineKey(this.toRef(this.initialMachine));
    } else {
      this.selectedMachineId = '';
      this.selectedMachineKey = '';
    }
  }

  private selectedMachineRow(): ResourceRow | undefined {
    const options = this.machineOptions();
    const byKey = options.find((r: ResourceRow) => storageMachineKey(this.toRef(r)) === this.selectedMachineKey);
    return byKey || this.initialMachine || options.find((r: ResourceRow) => r.id === this.selectedMachineId);
  }

  private selectedMachineName(): string {
    const row = this.selectedMachineRow();
    return row?.title || this.model.machineName(this.selectedMachineId) || this.selectedMachineId;
  }

  private ownerForMachine(): ClientModel {
    const row = this.selectedMachineRow();
    if (!row) return this.model;
    return this.model.directoryOwnerFor(row) || this.model;
  }

  private async loadUsage(path: string, rescan: boolean, isPoll: boolean = false): Promise<void> {
    const machineId = this.selectedMachineId;
    if (!machineId) return;
    this.clearPoll();
    if (!isPoll) {
      this.pollCount = 0;
    }
    const owner = this.ownerForMachine();
    const rev = ++this.revision;
    if (!owner.connected && !owner.demo) {
      this.loading = false;
      this.scanning = false;
      this.errorInfo = classifyStorageUsageError(503, 'machine_offline', tr('offline'));
      return;
    }
    const generation = owner.connectionGeneration();
    const scope = owner.scope();
    const current = (): boolean => this.mounted && rev === this.revision && owner.owns(generation, scope);
    this.currentPath = path;
    if (!isPoll) {
      this.loading = true;
    }
    this.errorInfo = undefined;
    try {
      const raw = await owner.repo().call(storageUsagePath(machineId, path, rescan, 1500));
      if (!current()) return;
      const parsed = parseStorageUsageReport(raw);
      if (!parsed) {
        this.errorInfo = classifyStorageUsageError(502, 'usage_failed', tr('failed'));
        this.scanning = false;
        return;
      }
      this.report = parsed;
      this.scanning = parsed.state === 'scanning';
      if (this.scanning && this.pollCount < MAX_SCAN_POLLS) {
        this.pollCount++;
        this.pollTimer = setTimeout(() => {
          if (current()) {
            void this.loadUsage(path, false, true);
          }
        }, SCAN_POLL_MS);
      }
    } catch (err) {
      if (!current()) return;
      const status = err instanceof HttpFailure ? err.status : 0;
      const code = err instanceof HttpFailure ? err.code : '';
      this.errorInfo = classifyStorageUsageError(status, code, trError((err as Error).message || 'failed'));
      this.scanning = false;
    } finally {
      if (current()) {
        this.loading = false;
      }
    }
  }

  private resolveNodeName(node: StorageUsageNode): string {
    const fixedKey = storageFixedNameKey(node);
    if (fixedKey) return tr(fixedKey);
    return storageNodeFallbackName(node, this.selectedMachineName());
  }

  private categoryColor(category: StorageUsageCategory): ResourceColor {
    switch (category) {
      case 'apps': return Colors.ai;
      case 'personal': return Colors.link;
      case 'appdata': return Colors.teal;
      case 'cache': return Colors.working;
      case 'system': return Colors.secondary;
      case 'free': return Colors.positive;
      default: return Colors.tertiary;
    }
  }

  private breadcrumbs(): StorageBreadcrumb[] {
    return buildStorageBreadcrumbs(
      this.selectedMachineName() || tr('storage_map_root'),
      this.currentPath,
      this.report?.home || ''
    );
  }

  private childBars(): StorageUsageChildBar[] {
    if (!this.report) return [];
    return buildStorageChildBars(
      this.report.node,
      this.selectedMachineName(),
      (n: StorageUsageNode) => this.resolveNodeName(n)
    );
  }

  private drillInto(bar: StorageUsageChildBar): void {
    if (!bar.zoomable || !bar.node.path) return;
    Haptics.selection();
    void this.loadUsage(bar.node.path, false);
  }

  private errorText(info: StorageUsageErrorInfo): string {
    const mapped = tr(info.messageKey);
    if (mapped && mapped !== info.messageKey) return mapped;
    return info.rawMessage || tr('failed');
  }

  @Builder machinePicker() {
    if (this.machineOptions().length > 1) {
      Scroll() {
        Row({ space: Tokens.spaceS }) {
          ForEach(this.machineOptions(), (row: ResourceRow) => {
            Button(row.title || row.id, { type: ButtonType.Capsule })
              .constraintSize({ minHeight: Tokens.controlBar })
              .padding({ left: Tokens.spaceM, right: Tokens.spaceM })
              .fontSize(Tokens.typeCaption)
              .fontWeight(storageMachineKey(this.toRef(row)) === this.selectedMachineKey ? FontWeight.Bold : FontWeight.Medium)
              .fontColor(storageMachineKey(this.toRef(row)) === this.selectedMachineKey ? Colors.link : Colors.secondary)
              .backgroundColor(storageMachineKey(this.toRef(row)) === this.selectedMachineKey ? Colors.needsWash : Colors.control)
              .onClick(() => {
                const nextKey = storageMachineKey(this.toRef(row));
                if (nextKey !== this.selectedMachineKey) {
                  Haptics.selection();
                  this.selectedMachineId = row.id;
                  this.selectedMachineKey = nextKey;
                  this.report = undefined;
                  void this.loadUsage('', false);
                }
              })
              .id('storage.map.machine.' + row.id)
          }, (row: ResourceRow) => storageMachineKey(this.toRef(row)))
        }
        .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceS })
      }
      .scrollable(ScrollDirection.Horizontal)
      .scrollBar(BarState.Off)
      .width('100%')
    }
  }

  @Builder breadcrumbBar() {
    Scroll() {
      Row({ space: Tokens.spaceXs }) {
        ForEach(this.breadcrumbs(), (crumb: StorageBreadcrumb, idx: number) => {
          if (idx > 0) {
            SymbolGlyph(Symbols.expand).fontSize('10vp').fontColor([Colors.tertiary])
          }
          Button(crumb.label, { type: ButtonType.Normal })
            .buttonStyle(ButtonStyleMode.TEXTUAL)
            .constraintSize({ minHeight: Tokens.controlBar })
            .padding({ left: Tokens.spaceS, right: Tokens.spaceS })
            .fontSize(Tokens.typeCaption)
            .fontWeight(crumb.path === this.currentPath ? FontWeight.Bold : FontWeight.Medium)
            .fontColor(crumb.path === this.currentPath ? Colors.ink : Colors.link)
            .backgroundColor(crumb.path === this.currentPath ? Colors.control : Color.Transparent)
            .borderRadius(Tokens.radiusControl)
            .responseRegion(ButtonStyles.touchRegion(Tokens.controlBar))
            .onClick(() => {
              if (crumb.path !== this.currentPath) {
                Haptics.selection();
                void this.loadUsage(crumb.path, false);
              }
            })
            .id('storage.map.crumb.' + String(idx))
        }, (crumb: StorageBreadcrumb, idx: number) => String(idx) + ':' + crumb.path)
      }
      .alignItems(VerticalAlign.Center)
    }
    .scrollable(ScrollDirection.Horizontal)
    .scrollBar(BarState.Off)
    .align(Alignment.Start)
    .width('100%')
  }

  build() {
    Column({ space: 0 }) {
      PersonaSheetHeader({
        title: tr('storage_map_title'),
        subtitle: this.selectedMachineName(),
        closeIdentity: 'storage.map.close',
        trailingLabel: this.selectedMachineId ? tr('storage_map_rescan') : '',
        trailingIdentity: 'storage.map.rescan',
        showDivider: true,
        onClose: () => this.onClose(),
        onTrailing: () => {
          if (this.selectedMachineId && !this.loading) {
            Haptics.tap();
            void this.loadUsage(this.currentPath, true);
          }
        }
      })

      this.machinePicker()

      if (!this.selectedMachineId) {
        Column({ space: Tokens.spaceS }) {
          SymbolGlyph($r('sys.symbol.externaldrive')).fontSize('26vp').fontColor([Colors.secondary])
          Text(tr('storage_map_no_machine'))
            .fontSize(Tokens.typeSecondary)
            .fontColor(Colors.secondary)
        }
        .width('100%')
        .layoutWeight(1)
        .justifyContent(FlexAlign.Center)
        .alignItems(HorizontalAlign.Center)
        .id('storage.map.empty_machine')
      } else if (this.errorInfo && !this.report) {
        Column({ space: Tokens.spaceS }) {
          Stack({ alignContent: Alignment.Center }) {
            SymbolGlyph($r('sys.symbol.exclamationmark_triangle_fill')).fontSize('26vp').fontColor([Colors.danger])
          }
          .width(56)
          .height(56)
          .borderRadius(Tokens.radiusPanel)
          .backgroundColor(Colors.dangerWash)

          Text(this.errorText(this.errorInfo))
            .fontSize(Tokens.typeSecondary)
            .fontColor(Colors.ink)
            .textAlign(TextAlign.Center)
            .constraintSize({ maxWidth: 320 })

          if (this.errorInfo.retryable) {
            Button(tr('retry'), { type: ButtonType.Capsule })
              .constraintSize({ minWidth: 96, minHeight: Tokens.controlBar })
              .fontSize(Tokens.typeSecondary)
              .fontColor(Colors.link)
              .backgroundColor(Colors.needsWash)
              .onClick(() => { void this.loadUsage(this.currentPath, false); })
              .id('storage.map.retry')
          }
        }
        .width('100%')
        .layoutWeight(1)
        .padding(Tokens.spaceXl)
        .justifyContent(FlexAlign.Center)
        .alignItems(HorizontalAlign.Center)
        .id('storage.map.error')
      } else if (this.loading && !this.report) {
        Column() {
          LoadingProgress().width(32).height(32).color(Colors.link)
        }
        .width('100%')
        .layoutWeight(1)
        .justifyContent(FlexAlign.Center)
        .alignItems(HorizontalAlign.Center)
        .id('storage.map.loading')
      } else if (this.report) {
        Refresh({ refreshing: $$this.pullRefreshing }) {
        Scroll() {
          Column({ space: Tokens.spaceM }) {
            if (this.breadcrumbs().length > 1) {
              this.breadcrumbBar()
            }

            if (this.scanning) {
              Row({ space: Tokens.spaceS }) {
                LoadingProgress().width(18).height(18).color(Colors.working)
                Text(tr('storage_map_scanning'))
                  .fontSize(Tokens.typeCaption)
                  .fontColor(Colors.working)
                  .layoutWeight(1)
                PersonaStatusPill({ tone: 'working', label: tr('working') })
              }
              .width('100%')
              .padding(Tokens.spaceM)
              .backgroundColor(Colors.workingWash)
              .borderRadius(PhoneStyle.cardRadius)
              .id('storage.map.scanning')
            }

            if (this.errorInfo) {
              Row({ space: Tokens.spaceS }) {
                Text(this.errorText(this.errorInfo))
                  .fontSize(Tokens.typeCaption)
                  .fontColor(Colors.danger)
                  .layoutWeight(1)
                if (this.errorInfo.retryable) {
                  Button(tr('retry'), { type: ButtonType.Normal })
                    .buttonStyle(ButtonStyleMode.TEXTUAL)
                    .constraintSize({ minWidth: Tokens.controlBar, minHeight: Tokens.controlBar })
                    .fontColor(Colors.link)
                    .onClick(() => { void this.loadUsage(this.currentPath, false); })
                }
              }
              .width('100%')
              .padding(Tokens.spaceM)
              .backgroundColor(Colors.dangerWash)
              .borderRadius(PhoneStyle.cardRadius)
            }

            if (this.report.volume) {
              Column({ space: Tokens.spaceS }) {
                Row({ space: Tokens.spaceS }) {
                  Text(tr('storage_map_volume_used')
                    .replace('{used}', formatStorageBytes(this.report.volume.used_bytes))
                    .replace('{total}', formatStorageBytes(this.report.volume.total_bytes)))
                    .fontSize(Tokens.typeSecondary)
                    .fontWeight(FontWeight.Medium)
                    .fontColor(Colors.ink)
                    .layoutWeight(1)
                  Text(tr('storage_map_volume_free').replace('{free}', formatStorageBytes(this.report.volume.free_bytes)))
                    .fontSize(Tokens.typeCaption)
                    .fontColor(Colors.positive)
                }
                .width('100%')

                Progress({
                  value: Math.min(this.report.volume.total_bytes, this.report.volume.used_bytes),
                  total: Math.max(1, this.report.volume.total_bytes),
                  type: ProgressType.Linear
                })
                  .width('100%')
                  .height(8)
                  .style({ strokeWidth: 8 })
                  .color(Colors.link)
                  .backgroundColor(Colors.control)
              }
              .width('100%')
              .padding(Tokens.spaceL)
              .backgroundColor(Colors.sheetCard)
              .borderRadius(PhoneStyle.cardRadius)
              .border({
                width: PhoneStyle.surfaceEdgeWidth(0.5),
                color: PhoneStyle.cardBorder(this.env.dark),
                radius: PhoneStyle.cardRadius
              })
              .id('storage.map.volume')
            }

            Column({ space: Tokens.spaceXs }) {
              PersonaSectionLabel({
                text: this.resolveNodeName(this.report.node),
                trailing: formatStorageBytes(this.report.node.bytes)
              })

              Column() {
                if (this.childBars().length === 0) {
                  Text(tr('storage_map_empty_folder'))
                    .fontSize(Tokens.typeSecondary)
                    .fontColor(Colors.secondary)
                    .width('100%')
                    .padding(Tokens.spaceL)
                } else {
                  ForEach(this.childBars(), (bar: StorageUsageChildBar, idx: number) => {
                    if (idx > 0) Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
                    Button({ type: ButtonType.Normal }) {
                      Column({ space: Tokens.spaceXs }) {
                        Row({ space: Tokens.spaceS }) {
                          Circle().width(8).height(8).fill(this.categoryColor(bar.node.category)).flexShrink(0)
                          Column({ space: Tokens.spaceXxs }) {
                            Text(bar.displayName)
                              .fontSize(Tokens.typeBody)
                              .fontWeight(FontWeight.Medium)
                              .fontColor(Colors.ink)
                              .maxLines(1)
                              .textOverflow({ overflow: TextOverflow.Ellipsis })
                            Text(tr(storageCategoryLabelKey(bar.node.category)))
                              .fontSize(Tokens.typeLabel)
                              .fontColor(Colors.secondary)
                              .maxLines(1)
                          }
                          .layoutWeight(1)
                          .alignItems(HorizontalAlign.Start)
                          Text(bar.sizeText)
                            .fontSize(Tokens.typeSecondary)
                            .fontFeature('tnum 1')
                            .fontWeight(FontWeight.Medium)
                            .fontColor(Colors.ink)
                          Stack({ alignContent: Alignment.Center }) {
                            if (bar.zoomable) {
                              SymbolGlyph(Symbols.expand).fontSize('12vp').fontColor([Colors.tertiary])
                            }
                          }
                          .width(14)
                          .flexShrink(0)
                        }
                        .width('100%')
                        .alignItems(VerticalAlign.Center)

                        Row({ space: Tokens.spaceS }) {
                          Progress({
                            value: Math.round(bar.fraction * 1000),
                            total: 1000,
                            type: ProgressType.Linear
                          })
                            .layoutWeight(1)
                            .height(6)
                            .style({ strokeWidth: 6 })
                            .color(this.categoryColor(bar.node.category))
                            .backgroundColor(Colors.control)
                          Text(bar.percentText)
                            .width(44)
                            .textAlign(TextAlign.End)
                            .fontSize(Tokens.typeCaption)
                            .fontFeature('tnum 1')
                            .fontColor(Colors.secondary)
                            .flexShrink(0)
                        }
                        .width('100%')
                        .alignItems(VerticalAlign.Center)
                      }
                      .width('100%')
                      .constraintSize({ minHeight: Tokens.controlTouch })
                      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceM })
                    }
                    .width('100%')
                    .padding(0)
                    .backgroundColor(this.pressedBarId === bar.node.id ? Colors.pressOverlay : Color.Transparent)
                    .onTouch((event: TouchEvent) => {
                      if (event.type === TouchType.Down) this.pressedBarId = bar.node.id;
                      else if (event.type === TouchType.Up || event.type === TouchType.Cancel) {
                        if (this.pressedBarId === bar.node.id) this.pressedBarId = '';
                      }
                    })
                    .onClick(() => this.drillInto(bar))
                    .id('storage.map.node.' + bar.node.id)
                  }, (bar: StorageUsageChildBar) => bar.node.id + ':' + String(bar.node.bytes))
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
          .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceS, bottom: Tokens.spaceXl })
        }
        .width('100%')
        .height('100%')
        .align(Alignment.TopStart)
        }.layoutWeight(1).width('100%').onRefreshing(() => {
          this.pullRefreshing = true;
          this.loadUsage(this.currentPath, false).finally(() => { this.pullRefreshing = false; });
        })
      }
    }
    .width('100%')
    .height('100%')
    .backgroundColor(Colors.sheetBackground)
    .id('storage.map.sheet')
  }
}

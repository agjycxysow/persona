import { common } from '@kit.AbilityKit';
import { uniformTypeDescriptor } from '@kit.ArkData';
import { util } from '@kit.ArkTS';
import { pasteboard } from '@kit.BasicServicesKit';
import { fileIo, fileUri } from '@kit.CoreFileKit';
import { image } from '@kit.ImageKit';
import { systemShare } from '@kit.ShareKit';
import {
  CHAT_EXPORT_DEFAULT_LIMIT,
  ChatExportMessageInput,
  ChatExportResult,
  exportChatToMarkdown
} from '../core/ChatExport';
import {
  buildChatExportCard,
  ChatExportCardMessage,
  ChatExportCardModel,
  ChatExportMode
} from '../core/ChatExportCard';
import { Colors } from '../design/Colors';
import { ButtonStyles } from '../design/Controls';
import { IconActions } from '../design/IconActions';
import { PersonaSheetHeader, PersonaStatusPill } from '../design/NormalizedPrimitives';
import { PhoneStyle } from '../design/PhoneStyle';
import { tr } from '../design/Strings';
import { Tokens } from '../design/Tokens';
import { ClientModel } from '../models/ClientModel';
import { toastCenter } from '../models/ToastCenter';
import { ChatMessage, Wire } from '../models/Wire';
import { Haptics } from '../platform/Haptics';
import { NativeEnvironment, nativeEnvironment } from '../platform/NativeEnvironment';
import { buildFileSharedData, buildTextSharedData, nativeHarmonyShare } from '../platform/NativeHarmonyShare';
import { MarkdownText } from './MarkdownText';

/**
 * Conversation export preview & share/copy sheet (Markdown + PNG Share Card `#9468`)
 * aligned with iOS `ChatExportSheet.swift` and `ChatExportRenderer.swift`.
 */
@ComponentV2
export struct ChatExportSheet {
  @Require @Param model: ClientModel;
  @Event onClose: () => void = () => {};

  @Local private mode: ChatExportMode = 'markdown';
  @Local private includeTimestamps: boolean = true;
  @Local private includeWorkSteps: boolean = false;
  @Local private cardDark: boolean = nativeEnvironment.dark;
  @Local private sharing: boolean = false;
  @Local private mounted: boolean = true;
  @Local private env: NativeEnvironment = nativeEnvironment;
  private harmonyShareId: string = 'chat-export:' + util.generateRandomUUID();

  aboutToAppear(): void {
    this.mounted = true;
    const winId = nativeHarmonyShare.resolveWindowId(this.getUIContext());
    if (winId > 0) {
      nativeHarmonyShare.register(this.harmonyShareId, winId, async () => {
        if (!this.mounted) return { clarifyMessage: tr('harmony_share_empty') };
        if (this.mode === 'card') {
          if (this.cardModel.messages.length === 0) {
            return { clarifyMessage: tr('harmony_share_empty') };
          }
          const pngUri = await this.captureCardPngUri();
          const fileData = pngUri
            ? buildFileSharedData(uniformTypeDescriptor.UniformDataType.PNG, pngUri, this.chatTitle)
            : undefined;
          if (fileData) return { data: fileData };
        }
        const textData = buildTextSharedData(this.chatTitle, this.exported.markdown);
        if (!textData) return { clarifyMessage: tr('harmony_share_empty') };
        return { data: textData };
      });
    }
  }

  aboutToDisappear(): void {
    this.mounted = false;
    this.sharing = false;
    nativeHarmonyShare.unregister(this.harmonyShareId);
  }

  private async captureCardPngUri(): Promise<string> {
    let pixelMap: image.PixelMap | undefined = undefined;
    let packer: image.ImagePacker | undefined = undefined;
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext | undefined;
      if (!context || !context.cacheDir) return '';
      pixelMap = await this.getUIContext().getComponentSnapshot().get('chat.export.card.canvas');
      packer = image.createImagePacker();
      const pngBuffer = await packer.packToData(pixelMap, { format: 'image/png', quality: 100 });
      const filePath = this.prepareExportDir(context, '.png');
      const file = fileIo.openSync(filePath, fileIo.OpenMode.CREATE | fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC);
      try {
        fileIo.writeSync(file.fd, pngBuffer);
      } finally {
        fileIo.closeSync(file);
      }
      return fileUri.getUriFromPath(filePath);
    } catch (_) {
      return '';
    } finally {
      try { await packer?.release(); } catch (_) {}
      try { await pixelMap?.release(); } catch (_) {}
    }
  }

  @Computed get chatTitle(): string {
    return this.model.selected.title || tr('conversation');
  }

  @Computed get exportInputs(): ChatExportMessageInput[] {
    return this.model.messages.map((msg: ChatMessage): ChatExportMessageInput => ({
      id: msg.id,
      role: msg.role,
      text: msg.text,
      work: msg.work,
      toolCount: msg.toolCount,
      thoughtCount: msg.thoughtCount,
      at: msg.at
    }));
  }

  @Computed get exported(): ChatExportResult {
    const data = this.model.selected.data();
    const machineName = this.model.machineName(this.model.selected.machine) || this.model.selected.machine;
    const modelName = Wire.text(data, 'model') || Wire.text(data, 'launcher');
    const assistantSpeaker = this.model.selected.kind === 'conversation'
      ? tr('persona')
      : (Wire.text(data, 'slot_name') || Wire.text(data, 'launcher') || tr('assistant'));

    return exportChatToMarkdown(this.exportInputs, {
      title: this.chatTitle,
      machineName: machineName,
      modelName: modelName,
      userSpeaker: tr('chat_lift_me'),
      assistantSpeaker: assistantSpeaker,
      workLabel: tr('work_summary'),
      includeTimestamps: this.includeTimestamps,
      includeWorkSteps: this.includeWorkSteps,
      limit: CHAT_EXPORT_DEFAULT_LIMIT,
      truncatedNotice: tr('export_truncated_notice')
    });
  }

  @Computed get cardModel(): ChatExportCardModel {
    const data = this.model.selected.data();
    const machineName = this.model.machineName(this.model.selected.machine) || this.model.selected.machine;
    const modelName = Wire.text(data, 'model') || Wire.text(data, 'launcher');
    const assistantSpeaker = this.model.selected.kind === 'conversation'
      ? tr('persona')
      : (Wire.text(data, 'slot_name') || Wire.text(data, 'launcher') || tr('assistant'));

    return buildChatExportCard(this.exportInputs, {
      title: this.chatTitle,
      machineName: machineName,
      modelName: modelName,
      userSpeaker: tr('chat_lift_me'),
      assistantSpeaker: assistantSpeaker,
      includeTimestamps: this.includeTimestamps,
      limit: CHAT_EXPORT_DEFAULT_LIMIT,
      truncatedNotice: tr('export_truncated_notice'),
      footerText: tr('persona')
    });
  }

  private cardBgColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkBg : Colors.exportCardLightBg;
  }

  private cardSurfaceColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkSurface : Colors.exportCardLightSurface;
  }

  private cardInkColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkInk : Colors.exportCardLightInk;
  }

  private cardSecondaryColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkSecondary : Colors.exportCardLightSecondary;
  }

  private cardBubbleColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkBubble : Colors.exportCardLightBubble;
  }

  private cardOnBubbleColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkOnBubble : Colors.exportCardLightOnBubble;
  }

  private cardBorderColor(): ResourceColor {
    return this.cardDark ? Colors.exportCardDarkBorder : Colors.exportCardLightBorder;
  }

  private cardMarkdownTheme(dark: boolean): CustomTheme {
    const ink = dark ? Colors.exportCardDarkInk : Colors.exportCardLightInk;
    const secondary = dark ? Colors.exportCardDarkSecondary : Colors.exportCardLightSecondary;
    const bubble = dark ? Colors.exportCardDarkBubble : Colors.exportCardLightBubble;
    const bg = dark ? Colors.exportCardDarkBg : Colors.exportCardLightBg;
    return {
      colors: {
        fontPrimary: ink,
        fontSecondary: secondary,
        fontEmphasize: bubble,
        compBackgroundTertiary: bg
      },
      darkColors: {
        fontPrimary: Colors.exportCardDarkInk,
        fontSecondary: Colors.exportCardDarkSecondary,
        fontEmphasize: Colors.exportCardDarkBubble,
        compBackgroundTertiary: Colors.exportCardDarkBg
      }
    };
  }

  @Builder bottomScrollFade(fadeStart: ResourceColor, fadeEnd: ResourceColor) {
    Row()
      .width('100%')
      .height(20)
      .linearGradient({
        direction: GradientDirection.Bottom,
        colors: [
          [fadeStart, 0],
          [fadeEnd, 1]
        ]
      })
      .hitTestBehavior(HitTestMode.None)
      .accessibilityLevel('no')
  }

  private copyMarkdown(toastKey: string = 'export_copied_toast'): void {
    try {
      pasteboard.getSystemPasteboard().setDataSync(
        pasteboard.createData(pasteboard.MIMETYPE_TEXT_PLAIN, this.exported.markdown)
      );
      Haptics.success();
      toastCenter.success(tr(toastKey));
    } catch (_) {
      Haptics.error();
      toastCenter.error(tr('failed'));
    }
  }

  private prepareExportDir(context: common.UIAbilityContext, extension: string): string {
    const dir = context.cacheDir + '/chat-export';
    if (!fileIo.accessSync(dir)) fileIo.mkdirSync(dir, true);
    for (const name of fileIo.listFileSync(dir)) {
      if (!name.endsWith(extension)) continue;
      const oldPath = dir + '/' + name;
      try {
        if (Date.now() - fileIo.statSync(oldPath).mtime * 1000 > 86400000) fileIo.unlinkSync(oldPath);
      } catch (_) {}
    }
    const safeBase = (this.chatTitle.replace(/[^a-zA-Z0-9\u4e00-\u9fa5_-]+/g, '-').replace(/^-+|-+$/g, '') || 'chat-export').slice(0, 48);
    return dir + '/' + safeBase + '-' + util.generateRandomUUID().slice(0, 8) + extension;
  }

  private async shareMarkdown(): Promise<void> {
    if (!this.mounted || this.sharing || !this.exported.markdown) return;
    this.sharing = true;
    let filePath = '';
    let shared = false;
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext | undefined;
      if (context && context.cacheDir) {
        filePath = this.prepareExportDir(context, '.md');
        const encoded = new util.TextEncoder().encodeInto(this.exported.markdown);
        const file = fileIo.openSync(filePath, fileIo.OpenMode.CREATE | fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC);
        try {
          fileIo.writeSync(file.fd, encoded.buffer as ArrayBuffer);
        } finally {
          fileIo.closeSync(file);
        }
        const record: systemShare.SharedRecord = {
          utd: uniformTypeDescriptor.UniformDataType.PLAIN_TEXT,
          uri: fileUri.getUriFromPath(filePath),
          title: this.chatTitle
        };
        await new systemShare.ShareController(new systemShare.SharedData(record)).show(context, {});
        if (!this.mounted) return;
        shared = true;
        Haptics.success();
      }
    } catch (_) {
      if (filePath && !shared) {
        try { fileIo.unlinkSync(filePath); } catch (_) {}
      }
    } finally {
      if (this.mounted) this.sharing = false;
    }
    if (!this.mounted) return;
    if (!shared) {
      this.copyMarkdown();
    }
  }

  private async shareCardImage(): Promise<void> {
    if (!this.mounted || this.sharing || this.cardModel.messages.length === 0) return;
    this.sharing = true;
    let pixelMap: image.PixelMap | undefined = undefined;
    let packer: image.ImagePacker | undefined = undefined;
    let filePath = '';
    let fileWritten = false;
    let shared = false;
    try {
      const context = this.getUIContext().getHostContext() as common.UIAbilityContext | undefined;
      pixelMap = await this.getUIContext().getComponentSnapshot().get('chat.export.card.canvas');
      if (!this.mounted) return;
      packer = image.createImagePacker();
      const pngBuffer = await packer.packToData(pixelMap, { format: 'image/png', quality: 100 });
      if (!this.mounted) return;
      if (context && context.cacheDir) {
        filePath = this.prepareExportDir(context, '.png');
        const file = fileIo.openSync(filePath, fileIo.OpenMode.CREATE | fileIo.OpenMode.WRITE_ONLY | fileIo.OpenMode.TRUNC);
        try {
          fileIo.writeSync(file.fd, pngBuffer);
          fileWritten = true;
        } finally {
          fileIo.closeSync(file);
        }
        const record: systemShare.SharedRecord = {
          utd: uniformTypeDescriptor.UniformDataType.PNG,
          uri: fileUri.getUriFromPath(filePath),
          title: this.chatTitle
        };
        await new systemShare.ShareController(new systemShare.SharedData(record)).show(context, {});
        if (!this.mounted) return;
        shared = true;
        Haptics.success();
      }
    } catch (_) {
      if (this.mounted && fileWritten && !shared) {
        toastCenter.show(tr('export_card_saved_fallback'));
      }
    } finally {
      try { await packer?.release(); } catch (_) {}
      try { await pixelMap?.release(); } catch (_) {}
      if (this.mounted) this.sharing = false;
    }
    if (!this.mounted) return;
    if (!shared && !fileWritten) {
      this.copyMarkdown('export_card_snapshot_fallback');
    }
  }

  @Builder modeSegmentButton(targetMode: ChatExportMode, label: string, identity: string) {
    Button(label, { type: ButtonType.Capsule })
      .layoutWeight(1)
      .height(Tokens.controlBar)
      .fontSize(Tokens.typeSecondary)
      .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
      .fontWeight(this.mode === targetMode ? FontWeight.Medium : FontWeight.Normal)
      .fontColor(this.mode === targetMode ? Colors.onAction : Colors.ink)
      .backgroundColor(this.mode === targetMode ? Colors.action : Color.Transparent)
      .enabled(!this.sharing)
      .onClick(() => {
        if (!this.sharing && this.mode !== targetMode) {
          Haptics.selection();
          this.mode = targetMode;
        }
      })
      .id(identity)
  }

  @Builder cardThemeButton(dark: boolean, label: string, symbol: Resource, identity: string) {
    Button({ type: ButtonType.Capsule }) {
      Row({ space: Tokens.spaceXs }) {
        SymbolGlyph(symbol)
          .fontSize(Tokens.interfaceFontVp(13, this.env.fontScale))
          .fontColor([this.cardDark === dark ? Colors.onAction : Colors.ink])
        Text(label)
          .fontSize(Tokens.typeCaption)
          .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
          .fontWeight(FontWeight.Medium)
          .fontColor(this.cardDark === dark ? Colors.onAction : Colors.ink)
          .maxLines(1)
      }
    }
    .height(Tokens.controlCompact)
    .padding({ left: Tokens.spaceM, right: Tokens.spaceM })
    .backgroundColor(this.cardDark === dark ? Colors.action : Color.Transparent)
    .responseRegion(ButtonStyles.touchRegion(Tokens.controlCompact))
    .enabled(!this.sharing)
    .onClick(() => {
      if (!this.sharing && this.cardDark !== dark) {
        Haptics.selection();
        this.cardDark = dark;
      }
    })
    .id(identity)
  }

  @Builder optionRow(label: string, checked: boolean, id: string, onChange: (value: boolean) => void) {
    Row({ space: Tokens.spaceM }) {
      Text(label)
        .fontSize(Tokens.typeBody)
        .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeBody))
        .fontColor(Colors.ink)
        .layoutWeight(1)
        .maxLines(1)
        .textOverflow({ overflow: TextOverflow.Ellipsis })
      Toggle({ type: ToggleType.Switch, isOn: checked })
        .selectedColor(Colors.action)
        .onChange((isOn: boolean) => {
          Haptics.tap();
          onChange(isOn);
        })
        .id(id)
    }
    .width('100%')
    .constraintSize({ minHeight: Tokens.controlBar })
    .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceXs, bottom: Tokens.spaceXs })
    .alignItems(VerticalAlign.Center)
  }

  @Builder shareCardCanvas() {
    Column({ space: Tokens.spaceM }) {
      Column({ space: Tokens.spaceXs }) {
        Row({ space: Tokens.spaceS }) {
          PersonaStatusPill({
            tone: 'ai',
            label: this.cardModel.footerText
          })
          if (this.cardModel.badgeText) {
            Text(this.cardModel.badgeText)
              .fontSize(Tokens.typeLabel)
              .fontWeight(FontWeight.Medium)
              .fontColor(this.cardSecondaryColor())
              .padding({ left: Tokens.spaceS, right: Tokens.spaceS, top: Tokens.spaceXxs, bottom: Tokens.spaceXxs })
              .backgroundColor(this.cardSurfaceColor())
              .borderRadius(Tokens.radiusCapsule)
              .border({ width: Tokens.divider, color: this.cardBorderColor(), radius: Tokens.radiusCapsule })
              .maxLines(1)
              .textOverflow({ overflow: TextOverflow.Ellipsis })
              .layoutWeight(1)
          }
        }
        .width('100%')
        .alignItems(VerticalAlign.Center)

        Text(this.cardModel.title)
          .fontSize(Tokens.typeTitle)
          .fontWeight(FontWeight.Bold)
          .fontColor(this.cardInkColor())
          .width('100%')

        if (this.cardModel.subtitle) {
          Text(this.cardModel.subtitle)
            .fontSize(Tokens.typeCaption)
            .fontColor(this.cardSecondaryColor())
            .width('100%')
        }
      }
      .width('100%')
      .alignItems(HorizontalAlign.Start)

      Divider().strokeWidth(Tokens.divider).color(this.cardBorderColor())

      Column({ space: Tokens.spaceM }) {
        ForEach(this.cardModel.messages, (msg: ChatExportCardMessage) => {
          if (msg.role === 'user') {
            Column({ space: Tokens.spaceXxs }) {
              Text(msg.text)
                .fontSize(Tokens.typeSecondary)
                .lineHeight(Tokens.lineHeightSecondary)
                .fontColor(this.cardOnBubbleColor())
                .padding({ left: Tokens.spaceM, right: Tokens.spaceM, top: Tokens.spaceS, bottom: Tokens.spaceS })
                .backgroundColor(this.cardBubbleColor())
                .borderRadius(Tokens.radiusBubble)
                .constraintSize({ maxWidth: '84%' })
              if (msg.timeLabel) {
                Text(msg.timeLabel)
                  .fontSize(Tokens.typeLabel)
                  .fontColor(this.cardSecondaryColor())
              }
            }
            .width('100%')
            .alignItems(HorizontalAlign.End)
          } else {
            Column({ space: Tokens.spaceXs }) {
              Row({ space: Tokens.spaceS }) {
                Text(msg.speaker)
                  .fontSize(Tokens.typeLabel)
                  .fontWeight(FontWeight.Bold)
                  .fontColor(this.cardSecondaryColor())
                  .layoutWeight(1)
                if (msg.timeLabel) {
                  Text(msg.timeLabel)
                    .fontSize(Tokens.typeLabel)
                    .fontColor(this.cardSecondaryColor())
                }
              }
              .width('100%')

              ForEach([this.cardDark], (dark: boolean) => {
                WithTheme({
                  colorMode: dark ? ThemeColorMode.DARK : ThemeColorMode.LIGHT,
                  theme: this.cardMarkdownTheme(dark)
                }) {
                  MarkdownText({
                    text: msg.text,
                    chatReply: true,
                    nativeTextSelection: false,
                    forceTheme: dark ? 'dark' : 'light'
                  })
                }
              }, (dark: boolean) => String(dark))
            }
            .width('100%')
            .padding(Tokens.spaceM)
            .alignItems(HorizontalAlign.Start)
            .backgroundColor(this.cardSurfaceColor())
            .borderRadius(Tokens.radiusCard)
            .border({ width: Tokens.divider, color: this.cardBorderColor(), radius: Tokens.radiusCard })
          }
        }, (msg: ChatExportCardMessage) => msg.id)
      }
      .width('100%')

      Divider().strokeWidth(Tokens.divider).color(this.cardBorderColor())

      Row({ space: Tokens.spaceS }) {
        Text(this.cardModel.footerText)
          .fontSize(Tokens.typeLabel)
          .fontWeight(FontWeight.Bold)
          .fontColor(this.cardSecondaryColor())
        if (this.cardModel.badgeText) {
          Text('· ' + this.cardModel.badgeText)
            .fontSize(Tokens.typeLabel)
            .fontColor(this.cardSecondaryColor())
            .maxLines(1)
            .textOverflow({ overflow: TextOverflow.Ellipsis })
        }
      }
      .width('100%')
      .justifyContent(FlexAlign.Center)
    }
    .width('100%')
    .padding(Tokens.spaceL)
    .backgroundColor(this.cardBgColor())
    .borderRadius(Tokens.radiusSheetCard)
    .border({
      width: PhoneStyle.surfaceEdgeWidth(0.5),
      color: this.cardBorderColor(),
      radius: Tokens.radiusSheetCard
    })
    .id('chat.export.card.canvas')
  }

  build() {
    Column({ space: 0 }) {
      PersonaSheetHeader({
        title: tr('export_chat'),
        subtitle: this.chatTitle,
        closeIdentity: 'export.close',
        showDivider: true,
        onClose: () => this.onClose()
      })

      Column({ space: Tokens.spaceM }) {
        Row({ space: Tokens.spaceXs }) {
          this.modeSegmentButton('markdown', tr('export_mode_markdown'), 'export.mode.markdown')
          this.modeSegmentButton('card', tr('export_mode_card'), 'export.mode.card')
        }
        .width('100%')
        .padding(Tokens.spaceXs)
        .backgroundColor(Colors.control)
        .borderRadius(Tokens.radiusCapsule)

        if (this.mode === 'card') {
          Row({ space: Tokens.spaceS }) {
            Row({ space: Tokens.spaceS }) {
              Text(tr('export_include_timestamps'))
                .fontSize(Tokens.typeSecondary)
                .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
                .fontColor(Colors.ink)
                .layoutWeight(1)
                .maxLines(1)
                .textOverflow({ overflow: TextOverflow.Ellipsis })
              Toggle({ type: ToggleType.Switch, isOn: this.includeTimestamps })
                .selectedColor(Colors.action)
                .onChange((isOn: boolean) => {
                  Haptics.tap();
                  this.includeTimestamps = isOn;
                })
                .id('export.toggle.timestamps')
            }
            .layoutWeight(1)
            .constraintSize({ minHeight: Tokens.controlBar })
            .alignItems(VerticalAlign.Center)

            Row({ space: Tokens.spaceXxs }) {
              this.cardThemeButton(false, tr('export_card_theme_light'), $r('sys.symbol.sun_max'), 'export.card.theme.light')
              this.cardThemeButton(true, tr('export_card_theme_dark'), $r('sys.symbol.moon'), 'export.card.theme.dark')
            }
            .padding(Tokens.spaceXxs)
            .backgroundColor(Colors.control)
            .borderRadius(Tokens.radiusCapsule)
          }
          .width('100%')
          .padding({ left: Tokens.spaceL, right: Tokens.spaceS, top: Tokens.spaceXs, bottom: Tokens.spaceXs })
          .backgroundColor(Colors.sheetCard)
          .borderRadius(Tokens.radiusCard)
          .border({
            width: PhoneStyle.surfaceEdgeWidth(0.5),
            color: Colors.hairlineGlass,
            radius: Tokens.radiusCard
          })
          .alignItems(VerticalAlign.Center)

          if (this.cardModel.omittedMessagesCount > 0) {
            Text(tr('export_card_omitted_notice').replace('{count}', String(this.cardModel.messages.length)))
              .fontSize(Tokens.typeLabel)
              .fontColor(Colors.secondary)
              .width('100%')
              .padding({ left: Tokens.spaceXs, right: Tokens.spaceXs })
          }

          Scroll() {
            this.shareCardCanvas()
          }
          .width('100%')
          .layoutWeight(1)
          .scrollBar(BarState.Auto)
          .overlay(this.bottomScrollFade(Colors.sheetBackgroundTransparent, Colors.sheetBackground), { align: Alignment.Bottom })

          Button({ type: ButtonType.Capsule }) {
            Row({ space: Tokens.spaceXs }) {
              if (this.sharing) {
                LoadingProgress().width(15).height(15).color(Colors.onAction)
              } else {
                SymbolGlyph($r('sys.symbol.share'))
                  .fontSize(Tokens.interfaceFontVp(15, this.env.fontScale))
                  .fontColor([Colors.onAction])
              }
              Text(tr('export_card_save_share'))
                .fontSize(Tokens.typeSecondary)
                .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
                .fontWeight(FontWeight.Medium)
                .fontColor(Colors.onAction)
                .maxLines(1)
            }
          }
          .width('100%')
          .height(Tokens.controlBar)
          .backgroundColor(Colors.action)
          .enabled(!this.sharing && this.cardModel.messages.length > 0)
          .onClick(() => { void this.shareCardImage(); })
          .id('export.card.share')
        } else {
          Column({ space: 0 }) {
            this.optionRow(tr('export_include_timestamps'), this.includeTimestamps, 'export.toggle.timestamps', (v: boolean) => {
              this.includeTimestamps = v;
            })
            Divider().strokeWidth(Tokens.divider).color(Colors.divider).margin({ left: Tokens.spaceL })
            this.optionRow(tr('export_include_work_steps'), this.includeWorkSteps, 'export.toggle.work', (v: boolean) => {
              this.includeWorkSteps = v;
            })
          }
          .width('100%')
          .backgroundColor(Colors.sheetCard)
          .borderRadius(Tokens.radiusCard)
          .border({
            width: PhoneStyle.surfaceEdgeWidth(0.5),
            color: Colors.hairlineGlass,
            radius: Tokens.radiusCard
          })

          Row({ space: Tokens.spaceS }) {
            Text(tr('export_preview_count').replace('{count}', String(this.exported.messageCount)))
              .fontSize(Tokens.typeCaption)
              .fontColor(Colors.secondary)
              .layoutWeight(1)
            if (this.exported.truncatedCount > 0) {
              PersonaStatusPill({
                tone: 'working',
                label: tr('export_truncated_badge').replace('{count}', String(this.exported.truncatedCount))
              })
            }
          }
          .width('100%')
          .padding({ left: Tokens.spaceXs, right: Tokens.spaceXs })

          Scroll() {
            Text(this.exported.markdown)
              .fontSize(Tokens.typeCode)
              .fontFamily('monospace')
              .lineHeight(Tokens.lineHeightCaption)
              .fontColor(Colors.ink)
              .width('100%')
              .copyOption(CopyOptions.LocalDevice)
              .id('export.preview.text')
          }
          .width('100%')
          .layoutWeight(1)
          .padding(Tokens.spaceL)
          .backgroundColor(Colors.codeSurface)
          .borderRadius(Tokens.radiusCard)
          .border({
            width: PhoneStyle.surfaceEdgeWidth(0.5),
            color: Colors.hairlineGlass,
            radius: Tokens.radiusCard
          })
          .scrollBar(BarState.Auto)
          .overlay(this.bottomScrollFade(Colors.codeSurfaceTransparent, Colors.codeSurface), { align: Alignment.Bottom })

          Row({ space: Tokens.spaceS }) {
            Button({ type: ButtonType.Capsule }) {
              Row({ space: Tokens.spaceXs }) {
                SymbolGlyph(IconActions.symbol('copy'))
                  .fontSize('15vp')
                  .fontColor([Colors.onAction])
                Text(tr('export_copy_markdown'))
                  .fontSize(Tokens.typeSecondary)
                  .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
                  .fontWeight(FontWeight.Medium)
                  .fontColor(Colors.onAction)
                  .maxLines(1)
              }
            }
            .layoutWeight(1)
            .height(Tokens.controlBar)
            .backgroundColor(Colors.action)
            .onClick(() => this.copyMarkdown())
            .id('export.copy')

            Button({ type: ButtonType.Capsule }) {
              Row({ space: Tokens.spaceXs }) {
                if (this.sharing) {
                  LoadingProgress().width(15).height(15).color(Colors.ink)
                } else {
                  SymbolGlyph($r('sys.symbol.share'))
                    .fontSize('15vp')
                    .fontColor([Colors.ink])
                }
                Text(tr('export_save_share'))
                  .fontSize(Tokens.typeSecondary)
                  .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
                  .fontWeight(FontWeight.Medium)
                  .fontColor(Colors.ink)
                  .maxLines(1)
              }
            }
            .layoutWeight(1)
            .height(Tokens.controlBar)
            .backgroundColor(Colors.control)
            .enabled(!this.sharing)
            .onClick(() => { void this.shareMarkdown(); })
            .id('export.share')
          }
          .width('100%')
        }
      }
      .width('100%')
      .layoutWeight(1)
      .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceL })
    }
    .width('100%')
    .height('100%')
    .backgroundColor(Colors.sheetBackground)
    .id('export.sheet')
  }
}

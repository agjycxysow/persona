import { i18n } from '@kit.LocalizationKit';
import { Colors } from '../design/Colors';
import { ButtonStyles } from '../design/Controls';
import { Motion } from '../design/Motion';
import { PhoneStyle } from '../design/PhoneStyle';
import { tr } from '../design/Strings';
import { Symbols } from '../design/Symbols';
import { Tokens } from '../design/Tokens';
import {
  TALK_PREVIEW_MAX_LINES,
  TalkCapsulePhase,
  TalkCapsuleStateMachine,
  TalkReleaseOutcome,
  TalkReleaseZone
} from '../core/TalkCapsuleState';
import { toastCenter } from '../models/ToastCenter';
import { Haptics } from '../platform/Haptics';
import { DictationListener, NativeDictation } from '../platform/NativeDictation';
import { nativeEnvironment } from '../platform/NativeEnvironment';

@ComponentV2
export struct ComposerTalkModeButton {
  @Param modeOn: boolean = false;
  @Param ink: ResourceColor = Colors.ink;
  @Param target: number = Tokens.controlBar;
  @Param symbolSize: number = 22;
  @Param active: boolean = true;
  @Event onToggle: () => void = () => {};

  build() {
    Button({ type: ButtonType.Circle }) {
      SymbolGlyph(this.modeOn ? $r('sys.symbol.keyboard') : $r('sys.symbol.waveform'))
        .fontSize(String(this.symbolSize) + 'vp')
        .fontWeight(FontWeight.Medium)
        .fontColor([this.ink])
    }
    .attributeModifier(ButtonStyles.quiet)
    .width(this.target)
    .height(this.target)
    .padding(0)
    .responseRegion(ButtonStyles.touchRegion(Math.max(Tokens.controlBar, this.target)))
    .accessibilityText(tr(this.modeOn ? 'talk_capsule_switch_keyboard' : 'talk_capsule_switch_hold'))
    .bindTips(tr(this.modeOn ? 'talk_capsule_switch_keyboard' : 'talk_capsule_switch_hold'))
    .enabled(this.active)
    .onClick(() => {
      Haptics.tap();
      this.onToggle();
    })
    .id('composer.talk.toggle')
  }
}

@ComponentV2
export struct ComposerTalkFloatingBubble {
  @Param visible: boolean = false;
  @Param phase: TalkCapsulePhase = 'idle';
  @Param zone: TalkReleaseZone = 'release-send';
  @Param heard: string = '';
  @Param transcribing: boolean = false;
  @Param pulseStep: number = 0;

  private readonly waveHeights: number[] = [8, 16, 22, 14, 10];

  private bubbleTint(): ResourceColor {
    if (this.zone === 'slide-up-cancel') return Colors.dangerWash;
    if (this.zone === 'slide-up-right-edit') return Colors.aiWash;
    return Colors.toastSurface;
  }

  private pillInk(target: TalkReleaseZone): ResourceColor {
    if (this.zone !== target) return Colors.secondary;
    return target === 'slide-up-cancel' ? Colors.danger : Colors.ai;
  }

  private pillFill(target: TalkReleaseZone): ResourceColor {
    if (this.zone !== target) return Colors.control;
    return target === 'slide-up-cancel' ? Colors.dangerWash : Colors.aiWash;
  }

  private pillBorder(target: TalkReleaseZone): ResourceColor {
    if (this.zone !== target) return Colors.hairlineGlass;
    return target === 'slide-up-cancel' ? Colors.danger : Colors.ai;
  }

  private waveBarHeight(index: number): number {
    const base = this.waveHeights[index % this.waveHeights.length];
    const delta = ((this.pulseStep + index) % 3) * 4;
    return this.phase === 'holding' ? Math.min(26, base + delta) : 6;
  }

  build() {
    if (this.visible) {
      Column({ space: Tokens.spaceS }) {
        Row({ space: Tokens.spaceM }) {
          Row({ space: Tokens.spaceXs }) {
            ForEach([0, 1, 2, 3, 4], (idx: number) => {
              Rect()
                .width(3)
                .height(this.waveBarHeight(idx))
                .borderRadius(Tokens.radiusCapsule)
                .fill(this.zone === 'slide-up-cancel' ? Colors.danger : this.zone === 'slide-up-right-edit' ? Colors.ai : Colors.link)
                .animation(nativeEnvironment.reduceMotion ? undefined : { duration: 180, curve: Curve.EaseInOut })
            }, (idx: number) => String(idx))
          }
          .height(26)
          .alignItems(VerticalAlign.Center)
          .accessibilityLevel('no')

          if (this.heard.trim()) {
            Text(this.heard.trim())
              .fontSize(Tokens.typeBody)
              .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeBody))
              .fontColor(Colors.ink)
              .maxLines(TALK_PREVIEW_MAX_LINES)
              .textOverflow({ overflow: TextOverflow.Ellipsis })
              .layoutWeight(1)
              .id('composer.talk.preview')
          } else {
            Text(tr(this.transcribing ? 'talk_capsule_transcribing' : 'talk_capsule_speak_now'))
              .fontSize(Tokens.typeSecondary)
              .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
              .fontColor(Colors.secondary)
              .maxLines(1)
              .layoutWeight(1)
              .id('composer.talk.preview')
          }
        }
        .width('100%')
        .padding({ left: Tokens.spaceL, right: Tokens.spaceL, top: Tokens.spaceM, bottom: Tokens.spaceM })
        .backgroundColor(this.bubbleTint())
        .backgroundBlurStyle(BlurStyle.COMPONENT_THICK)
        .borderRadius(Tokens.radiusSheetCard)
        .border({
          width: PhoneStyle.surfaceEdgeWidth(0.75),
          color: PhoneStyle.floatingBorder(nativeEnvironment.dark),
          radius: Tokens.radiusSheetCard
        })
        .shadow(PhoneStyle.heroElevation(nativeEnvironment.dark))

        if (!this.transcribing) {
          Row({ space: Tokens.spaceM }) {
            Row({ space: Tokens.spaceXs }) {
              SymbolGlyph($r('sys.symbol.xmark'))
                .fontSize('12vp')
                .fontColor([this.pillInk('slide-up-cancel')])
              Text(tr(this.zone === 'slide-up-cancel' ? 'talk_capsule_release_cancel' : 'talk_capsule_slide_cancel'))
                .fontSize(Tokens.typeCaption)
                .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
                .fontWeight(FontWeight.Medium)
                .fontColor(this.pillInk('slide-up-cancel'))
                .maxLines(1)
            }
            .padding({ left: Tokens.spaceM, right: Tokens.spaceM, top: Tokens.spaceS, bottom: Tokens.spaceS })
            .backgroundColor(this.pillFill('slide-up-cancel'))
            .borderRadius(Tokens.radiusCapsule)
            .border({ width: PhoneStyle.surfaceEdgeWidth(0.75), color: this.pillBorder('slide-up-cancel'), radius: Tokens.radiusCapsule })
            .scale({
              x: this.zone === 'slide-up-cancel' && !nativeEnvironment.reduceMotion ? 1.06 : 1,
              y: this.zone === 'slide-up-cancel' && !nativeEnvironment.reduceMotion ? 1.06 : 1
            })
            .animation(Motion.state(nativeEnvironment.reduceMotion))
            .id('composer.talk.target.cancel')

            Blank().layoutWeight(1)

            Row({ space: Tokens.spaceXs }) {
              SymbolGlyph(Symbols.edit)
                .fontSize('12vp')
                .fontColor([this.pillInk('slide-up-right-edit')])
              Text(tr(this.zone === 'slide-up-right-edit' ? 'talk_capsule_release_edit' : 'talk_capsule_slide_edit'))
                .fontSize(Tokens.typeCaption)
                .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeCaption))
                .fontWeight(FontWeight.Medium)
                .fontColor(this.pillInk('slide-up-right-edit'))
                .maxLines(1)
            }
            .padding({ left: Tokens.spaceM, right: Tokens.spaceM, top: Tokens.spaceS, bottom: Tokens.spaceS })
            .backgroundColor(this.pillFill('slide-up-right-edit'))
            .borderRadius(Tokens.radiusCapsule)
            .border({ width: PhoneStyle.surfaceEdgeWidth(0.75), color: this.pillBorder('slide-up-right-edit'), radius: Tokens.radiusCapsule })
            .scale({
              x: this.zone === 'slide-up-right-edit' && !nativeEnvironment.reduceMotion ? 1.06 : 1,
              y: this.zone === 'slide-up-right-edit' && !nativeEnvironment.reduceMotion ? 1.06 : 1
            })
            .animation(Motion.state(nativeEnvironment.reduceMotion))
            .id('composer.talk.target.edit')
          }
          .width('100%')
          .padding({ left: Tokens.spaceXs, right: Tokens.spaceXs })
        }
      }
      .width('100%')
      .hitTestBehavior(HitTestMode.None)
      .transition(Motion.fadeScale(nativeEnvironment.reduceMotion, 0.96))
      .id('composer.talk.floating')
    }
  }
}

@ComponentV2
export struct ComposerTalkCapsuleButton {
  @Require @Param owner: string;
  @Param draft: string = '';
  @Param queued: boolean = false;
  @Param active: boolean = true;
  @Param demo: boolean = false;
  @Param language: string = 'default';
  @Param minHeight: number = Tokens.controlBar;
  @Event chooseLanguage: () => string = () => '';
  @Event onStateChange: (
    visible: boolean,
    phase: TalkCapsulePhase,
    zone: TalkReleaseZone,
    heard: string,
    transcribing: boolean,
    pulseStep: number
  ) => void = () => {};
  @Event onSendText: (text: string, owner: string) => void = () => {};
  @Event onEditText: (text: string, owner: string) => void = () => {};
  @Event onAbandonText: (text: string, owner: string) => void = () => {};
  @Event onSwitchKeyboard: () => void = () => {};

  @Local private phase: TalkCapsulePhase = 'idle';
  @Local private zone: TalkReleaseZone = 'release-send';
  @Local private heard: string = '';
  @Local private transcribing: boolean = false;
  @Local private pulseStep: number = 0;

  private readonly machine: TalkCapsuleStateMachine = new TalkCapsuleStateMachine();
  private dictation: NativeDictation | undefined;
  private pulseTimer: number = -1;
  private startX: number = 0;
  private startY: number = 0;
  private holdingTouch: boolean = false;
  private activeRunId: number = 0;
  private heldOwner: string = '';

  @Monitor('owner', 'active')
  ownerOrActiveChanged(): void {
    if (this.heldOwner && this.owner !== this.heldOwner) {
      this.cancelSilently();
      return;
    }
    if (!this.active) {
      this.abandonInternal();
    }
  }

  aboutToDisappear(): void {
    this.stopPulse();
    this.abandonInternal();
  }

  private startPulse(): void {
    this.stopPulse();
    this.pulseTimer = setInterval(() => {
      this.pulseStep = (this.pulseStep + 1) % 6;
      this.publishState();
    }, 220);
  }

  private stopPulse(): void {
    if (this.pulseTimer !== -1) {
      clearInterval(this.pulseTimer);
      this.pulseTimer = -1;
    }
  }

  private publishState(): void {
    const visible = this.machine.isActive() || this.transcribing;
    this.phase = this.machine.phase;
    this.zone = this.machine.zone;
    this.heard = this.machine.heard;
    this.onStateChange(visible, this.phase, this.zone, this.heard, this.transcribing, this.pulseStep);
  }

  private cancelSilently(): void {
    this.holdingTouch = false;
    this.transcribing = false;
    this.heldOwner = '';
    this.stopPulse();
    const run = this.dictation;
    this.dictation = undefined;
    this.machine.cancelActive();
    run?.cancel();
    this.publishState();
  }

  private abandonInternal(): void {
    if (!this.machine.isActive() && !this.holdingTouch && !this.transcribing) return;
    this.holdingTouch = false;
    this.transcribing = false;
    this.stopPulse();
    const run = this.dictation;
    this.dictation = undefined;
    const owner = this.heldOwner || this.owner;
    this.heldOwner = '';
    const preserved = this.machine.abandonHold(this.heard, Tokens.maxMessage);
    run?.cancel();
    this.publishState();
    if (preserved !== this.draft) {
      this.onAbandonText(preserved, owner);
    }
  }

  private beginHold(x: number, y: number): void {
    if (!this.active || this.holdingTouch || this.transcribing) return;
    if (this.demo) {
      Haptics.error();
      toastCenter.info(tr('talk_capsule_demo_unavailable'));
      return;
    }
    const selectedLanguage = this.chooseLanguage() || this.language;
    if (selectedLanguage === 'keyboard') {
      toastCenter.info(tr('phone_dictation_keyboard_language'));
      this.onSwitchKeyboard();
      return;
    }
    const language = selectedLanguage === 'default' ? i18n.getSystemLanguage() : selectedLanguage;
    const context = this.getUIContext().getHostContext();
    if (!context || !/^zh(?:-hans|-cn|-sg|$)/i.test(language)) {
      this.machine.beginHold(this.draft, false, 'phone_dictation_keyboard_language');
      toastCenter.info(tr('phone_dictation_keyboard_language'));
      this.machine.clearUnavailable();
      return;
    }
    if (!this.machine.beginHold(this.draft, true)) return;

    this.holdingTouch = true;
    this.startX = x;
    this.startY = y;
    this.transcribing = false;
    const runId = this.machine.runId;
    this.activeRunId = runId;
    const owner = this.owner;
    this.heldOwner = owner;
    Haptics.tap();
    this.startPulse();
    this.publishState();

    const valid = (): boolean => this.active && this.owner === owner && this.heldOwner === owner && this.activeRunId === runId;
    const listener: DictationListener = {
      listening: (): void => {},
      preview: (text: string): void => {
        if (!valid()) return;
        this.machine.updatePreview(text, runId);
        this.publishState();
      },
      completed: (text: string): void => {
        if (!valid()) return;
        this.stopPulse();
        this.dictation = undefined;
        this.heldOwner = '';
        if (this.transcribing) {
          this.transcribing = false;
          const outcome = this.machine.releaseHold(text, Tokens.maxMessage);
          this.publishState();
          this.applyReleaseOutcome(outcome, owner);
        } else {
          const preserved = this.machine.abandonHold(text, Tokens.maxMessage);
          this.holdingTouch = false;
          this.publishState();
          if (preserved !== this.draft) this.onAbandonText(preserved, owner);
        }
      },
      failed: (key: string): void => {
        if (!valid()) return;
        this.stopPulse();
        this.dictation = undefined;
        this.heldOwner = '';
        const wasTranscribing = this.transcribing;
        this.holdingTouch = false;
        this.transcribing = false;
        if (wasTranscribing && this.machine.heard.trim()) {
          const outcome = this.machine.releaseHold(this.machine.heard, Tokens.maxMessage);
          this.publishState();
          this.applyReleaseOutcome(outcome, owner);
          return;
        }
        this.machine.failHold(key);
        this.publishState();
        toastCenter.error(tr(key || 'phone_dictation_unavailable'));
        this.machine.clearUnavailable();
      },
      cancelled: (): void => {
        if (this.activeRunId === runId) {
          this.stopPulse();
          this.holdingTouch = false;
          this.transcribing = false;
          this.heldOwner = '';
          this.dictation = undefined;
          this.machine.cancelActive();
          this.publishState();
        }
      }
    };
    const run = new NativeDictation(listener, owner);
    this.dictation = run;
    run.start(context);
  }

  private moveHold(x: number, y: number): void {
    if (!this.holdingTouch || !this.machine.isActive()) return;
    const prevZone = this.machine.zone;
    const nextZone = this.machine.moveHold(x - this.startX, y - this.startY);
    if (nextZone !== prevZone) {
      Haptics.selection();
    }
    this.publishState();
  }

  private endHold(): void {
    if (!this.holdingTouch) return;
    this.holdingTouch = false;
    const zone = this.machine.zone;
    const owner = this.heldOwner || this.owner;
    Haptics.tap();
    if (zone === 'slide-up-cancel') {
      this.stopPulse();
      this.heldOwner = '';
      const run = this.dictation;
      this.dictation = undefined;
      this.machine.releaseHold('');
      run?.cancel();
      this.publishState();
      return;
    }
    if (!this.dictation) {
      this.stopPulse();
      this.heldOwner = '';
      const outcome = this.machine.releaseHold(this.machine.heard, Tokens.maxMessage);
      this.publishState();
      this.applyReleaseOutcome(outcome, owner);
      return;
    }
    this.transcribing = true;
    this.publishState();
    this.dictation.finish();
  }

  private applyReleaseOutcome(outcome: TalkReleaseOutcome, owner: string): void {
    if (outcome.empty) {
      toastCenter.info(tr('talk_capsule_hold_hint'));
      return;
    }
    if (outcome.action === 'cancel') return;
    if (outcome.action === 'edit') {
      this.onEditText(outcome.text, owner);
    } else {
      this.onSendText(outcome.text, owner);
    }
  }

  private capsuleTitle(): string {
    if (this.transcribing) return tr('talk_capsule_transcribing');
    if (this.machine.isActive()) {
      if (this.zone === 'slide-up-cancel') return tr('talk_capsule_release_cancel');
      if (this.zone === 'slide-up-right-edit') return tr('talk_capsule_release_edit');
      return tr(this.queued ? 'talk_capsule_release_queue' : 'talk_capsule_release_send');
    }
    return tr(this.queued ? 'talk_capsule_hold_queue' : 'talk_capsule_hold');
  }

  private capsuleFill(): ResourceColor {
    if (this.zone === 'slide-up-cancel' && this.machine.isActive()) return Colors.dangerWash;
    if (this.zone === 'slide-up-right-edit' && this.machine.isActive()) return Colors.aiWash;
    if (this.machine.isActive()) return Colors.selection;
    return Colors.control;
  }

  private capsuleInk(): ResourceColor {
    if (this.zone === 'slide-up-cancel' && this.machine.isActive()) return Colors.danger;
    if (this.zone === 'slide-up-right-edit' && this.machine.isActive()) return Colors.ai;
    return Colors.ink;
  }

  build() {
    Row({ space: Tokens.spaceXs }) {
      SymbolGlyph(this.zone === 'slide-up-cancel' && this.machine.isActive()
        ? $r('sys.symbol.xmark')
        : this.zone === 'slide-up-right-edit' && this.machine.isActive()
          ? Symbols.edit
          : $r('sys.symbol.mic'))
        .fontSize('17vp')
        .fontColor([this.capsuleInk()])
      Text(this.capsuleTitle())
        .fontSize(Tokens.typeSecondary)
        .maxFontScale(Tokens.interfaceScaleFor(Tokens.typeSecondary))
        .fontWeight(FontWeight.Medium)
        .fontColor(this.capsuleInk())
        .maxLines(1)
        .textOverflow({ overflow: TextOverflow.Ellipsis })
        .flexShrink(1)
        .textAlign(TextAlign.Center)
    }
    .width('100%')
    .constraintSize({ minHeight: Math.max(Tokens.controlBar, this.minHeight) })
    .justifyContent(FlexAlign.Center)
    .alignItems(VerticalAlign.Center)
    .padding({ left: Tokens.spaceM, right: Tokens.spaceM })
    .clip(true)
    .backgroundColor(this.capsuleFill())
    .borderRadius(Tokens.radiusCapsule)
    .border({
      width: PhoneStyle.surfaceEdgeWidth(this.machine.isActive() ? 1 : 0.5),
      color: this.machine.isActive() ? this.capsuleInk() : Colors.hairlineGlass,
      radius: Tokens.radiusCapsule
    })
    .accessibilityText(this.capsuleTitle())
    .accessibilityDescription(tr('talk_capsule_hold_hint'))
    .onTouch((event: TouchEvent) => {
      if (!this.active) return;
      const t = event.touches[0];
      if (!t) return;
      if (event.type === TouchType.Down) {
        this.beginHold(t.windowX, t.windowY);
      } else if (event.type === TouchType.Move) {
        this.moveHold(t.windowX, t.windowY);
      } else if (event.type === TouchType.Up) {
        this.endHold();
      } else if (event.type === TouchType.Cancel) {
        this.abandonInternal();
      }
    })
    .id('composer.talk.capsule')
  }
}

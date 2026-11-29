import SwiftUI

struct SpeakerInterruptionHint: View {
    let call: VoiceConversation

    var body: some View {
        if call.mustTapToInterrupt, call.speaking, !call.held {
            VStack(spacing: Theme.Space.xxs) {
                Text("In speaker mode, use the button to interrupt.")
                    .font(Theme.Font.caption)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                Button {
                    Haptics.tap()
                    call.interruptSpeech()
                } label: {
                    Text("Interrupt Voice").lineLimit(1).tapTargetHeight()
                }
                .buttonStyle(.borderless)
            }
        }
    }
}

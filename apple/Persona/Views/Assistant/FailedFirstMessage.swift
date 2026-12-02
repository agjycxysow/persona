import SwiftUI

/// A space's own first message whose start failed (Health's, a domain space's; #19500), drawn over the space page's
/// composer as Persona's new conversation draws its own (#1368, `FirstMessagePending`): the chat's failed bubble, whose
/// red mark's menu has Resend and Delete, and under it why (`StartErrorNote`, `spaceReason`: a refusal's words too, as its
/// page has no readiness card). While it is there the page's composer sends nothing; what is typed meanwhile stays in the
/// composer.
struct FailedFirstMessage: View {
    var message: FailedStart.Message
    var resend: () -> Void
    var delete: () -> Void

    var body: some View {
        VStack(alignment: .trailing, spacing: Theme.Space.s) {
            PendingBubble(msg: PendingMessage(id: message.op, text: message.text, images: message.images, state: .failed,
                                              createdAt: message.at),
                          retry: resend, discard: delete)
                .chatMark("chat.outbox.failed.\(message.op.uuidString)")
            if let reason = message.spaceReason {
                StartErrorNote(text: reason)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .frame(maxWidth: .infinity, alignment: .trailing)
        .accessibilityElement(children: .contain)
        .accessibilityIdentifier("failed-first-message")
    }
}

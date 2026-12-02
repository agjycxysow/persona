import PersonaWire
import SwiftUI

/// The review meeting under the pages (docs/assistant/weekly-review.md "Meeting", #19126): the times the hub offers as
/// buttons, Just the Document and Skip This Week; once booked, the time and Change. A pick is one tap: the hub books
/// (or moves) the meeting's to-do and answers the review, which replaces the one shown.
struct WeeklyReviewMeetingBar: View {
    let review: WeeklyReview
    let picking: String?
    let failed: String?
    let pick: (WeeklyReviewMeetingPick, String) -> Void
    @State private var changing = false

    var body: some View {
        if let meeting = review.meeting, let state = Self.known(meeting.state) {
            let slots = meeting.slots ?? []
            let choosing = state != .booked || changing
            VStack(alignment: .leading, spacing: Theme.Space.s) {
                Text(changing ? Self.offer : Self.lead(state, meeting, slots: slots))
                    .font(Theme.Font.secondary).foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
                if choosing, !slots.isEmpty {
                    // In a row when they fit; else one under another, each the full width, as a list of options.
                    ViewThatFits(in: .horizontal) {
                        HStack(spacing: Theme.Space.s) { slotButtons(slots, full: false) }
                        VStack(spacing: Theme.Space.s) { slotButtons(slots, full: true) }
                    }
                }
                HStack(spacing: Theme.Space.l) {
                    if state == .booked, !changing, !slots.isEmpty {
                        Button(String(localized: "Change Time")) { changing = true }
                    }
                    if choosing, state == .offered || state == .booked {
                        Button(String(localized: "Just the Document")) { send(.init(choice: .document), key: "document") }
                        Button(String(localized: "Skip This Week")) { send(.init(choice: .skip), key: "skip") }
                    }
                    if changing {
                        Button(String(localized: "Keep the Time")) { changing = false }
                    }
                }
                .buttonStyle(.borderless)
                .font(Theme.Font.secondary)
                .disabled(picking != nil)
                if let failed {
                    Text(failed).font(Theme.Font.caption).foregroundStyle(Theme.danger)
                }
            }
            .padding(Theme.Space.l)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(Theme.Fill.well, in: .rect(cornerRadius: Theme.Radius.card, style: .continuous))
            .padding(.horizontal, Theme.Space.xl)
            .accessibilityIdentifier("weekly-review-meeting")
            .onChange(of: meeting) { changing = false }
        }
    }

    private func slotButtons(_ slots: [String], full: Bool) -> some View {
        ForEach(slots, id: \.self) { at in
            Button {
                send(.init(choice: .slot, at: at), key: at)
            } label: {
                Group {
                    if picking == at { ProgressView() } else { Text(WeeklyReviewText.meetingTime(at)).monospacedDigit() }
                }
                .frame(maxWidth: full ? .infinity : nil)
            }
            .buttonStyle(.bordered)
            .buttonBorderShape(.capsule)
            .disabled(picking != nil)
        }
    }

    private func send(_ p: WeeklyReviewMeetingPick, key: String) { pick(p, key) }

    /// The states this app knows; a newer one shows nothing.
    private static func known(_ s: WeeklyReviewMeetingState) -> WeeklyReviewMeetingState? {
        if case .unknown = s { return nil }
        return s
    }

    private static var offer: String { String(localized: "Go through it with Persona? Pick a time:") }

    private static func lead(_ state: WeeklyReviewMeetingState, _ m: WeeklyReviewMeeting, slots: [String]) -> String {
        switch state {
        case .booked:
            guard let at = m.at else { return offer }
            return String(localized: "Meeting \(WeeklyReviewText.meetingTime(at)), on your to-do calendar.",
                          comment: "Weekly review: the booked meeting's time")
        case .document: return String(localized: "Just the document this week. Changed your mind? Pick a time:")
        case .skipped: return String(localized: "No meeting this week. Changed your mind? Pick a time:")
        default: return slots.isEmpty ? String(localized: "No free time in the next few days.") : offer
        }
    }
}

import Foundation
import Observation
import PersonaWire

/// Settings › Weekly Review's state: the settings in force and the kept reviews, read from the hub when the page opens.
/// A change is the whole settings object, shown at once and put back if the hub refuses it.
@MainActor @Observable
final class WeeklyReviewModel {
    private(set) var settings: WeeklyReviewSettings?
    private(set) var reviews: [WeeklyReviewSummary]?
    private(set) var loadError: String?
    private(set) var saveError: String?
    private(set) var saving = false
    private(set) var starting = false

    @ObservationIgnored private let api: () -> APIClient?

    init(api: @escaping () -> APIClient? = { AppModel.shared.api }) { self.api = api }

    func load() async {
        #if DEBUG
        if let sample = WeeklyReviewSample.current {
            settings = sample.settings
            reviews = sample.list
            return
        }
        #endif
        guard let api = api() else { return }
        do {
            async let s = api.weeklyReviewSettings()
            async let l = api.weeklyReviews()
            let (settings, list) = try await (s, l)
            self.settings = settings
            reviews = list.reviews
            loadError = nil
        } catch {
            loadError = error.localizedDescription
        }
    }

    func save(_ next: WeeklyReviewSettings) async {
        guard let before = settings, next != before else { return }
        settings = next
        saveError = nil
        #if DEBUG
        if WeeklyReviewSample.current != nil { return }
        #endif
        guard let api = api() else {
            settings = before
            return
        }
        saving = true
        defer { saving = false }
        do {
            settings = try await api.saveWeeklyReviewSettings(next)
        } catch {
            settings = before
            saveError = error.localizedDescription
        }
    }

    /// Review My Week: the hub answers at once with the review being prepared, which the page then opens.
    func start() async -> WeeklyReviewID? {
        #if DEBUG
        if let sample = WeeklyReviewSample.current { return sample.review.id }
        #endif
        guard let api = api(), !starting else { return nil }
        starting = true
        defer { starting = false }
        do {
            let review = try await api.startWeeklyReview()
            saveError = nil
            return review.id
        } catch {
            saveError = error.localizedDescription
            return nil
        }
    }
}

/// One review as the presenter shows it: read again every `pollEvery` while the hub is still preparing it (the hub sends
/// no event when it is ready). The reading stops with the view (`.task`).
@MainActor @Observable
final class WeeklyReviewViewer {
    private(set) var review: WeeklyReview?
    private(set) var error: String?
    /// The meeting pick being sent (a time, "document" or "skip"), and why the last one failed.
    private(set) var picking: String?
    private(set) var pickError: String?

    static let pollEvery: Duration = .seconds(2)

    @ObservationIgnored private let api: () -> APIClient?

    init(api: @escaping () -> APIClient? = { AppModel.shared.api }) { self.api = api }

    func follow(_ id: WeeklyReviewID) async {
        #if DEBUG
        if let sample = WeeklyReviewSample.current {
            review = sample.review
            return
        }
        #endif
        while !Task.isCancelled {
            guard let api = api() else { return }
            do {
                let r = try await api.weeklyReview(id)
                review = r
                error = nil
                if r.state != .preparing { return }
            } catch is CancellationError {
                return
            } catch {
                self.error = error.localizedDescription
                return
            }
            try? await Task.sleep(for: Self.pollEvery)
        }
    }

    /// Sends the owner's meeting pick; the hub's answer replaces the review. A refused pick (a time taken meanwhile)
    /// says why and reads the review again for the times free now.
    func pick(_ pick: WeeklyReviewMeetingPick, key: String) async {
        guard let id = review?.id, picking == nil else { return }
        picking = key
        pickError = nil
        defer { picking = nil }
        #if DEBUG
        if WeeklyReviewSample.current != nil {
            review = WeeklyReviewSample.picked(review, pick)
            return
        }
        #endif
        guard let api = api() else { return }
        do {
            review = try await api.pickWeeklyReviewMeeting(id, pick)
        } catch is CancellationError {
            return
        } catch {
            pickError = error.localizedDescription
            if let r = try? await api.weeklyReview(id) { review = r }
        }
    }
}

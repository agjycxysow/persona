import Foundation
import Observation
import PersonaWire
import SwiftUI

/// A review's page asked for by a push (`persona://app/reviews/<id>`, #19126; `PushLink`): Settings › Weekly Review
/// opens and presents the review once it is on screen (`WeeklyReviewSettingsView`).
@MainActor @Observable
final class WeeklyReviewLinks {
    static let shared = WeeklyReviewLinks()

    /// The review asked for and not presented yet.
    var pending: WeeklyReviewID?

    /// The review a URL names (`persona://app/reviews/2026-W49`), or nil.
    nonisolated static func review(_ url: URL) -> WeeklyReviewID? {
        guard url.scheme == "persona", url.host == "app" else { return nil }
        let parts = url.path.split(separator: "/")
        guard parts.count == 2, parts[0] == "reviews", parts[1].wholeMatch(of: /[0-9]{4}-W[0-9]{2}/) != nil else { return nil }
        return WeeklyReviewID(String(parts[1]))
    }

    /// Claims a review's URL: Settings › Weekly Review opens and presents it. False for any other URL.
    func open(_ url: URL) -> Bool {
        guard let id = Self.review(url) else { return false }
        pending = id
        AppModel.shared.settingsPath = NavigationPath([SettingsPage.module(WeeklyReviewModule.page)])
        AppModel.shared.showSettings()
        return true
    }
}

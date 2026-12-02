import Foundation
import PersonaWire

/// The few words the app adds to a review (the hub writes the rest): dates, days, hours and units in the interface
/// language. A window's last date is inclusive: the day of its last instant (`to` is exclusive).
nonisolated enum WeeklyReviewText {
    static func window(from: String, to: String) -> String {
        guard let f = parse(from), let t = parse(to) else { return "" }
        let style = Date.FormatStyle().month(.abbreviated).day()
        return String(localized: "\(f.formatted(style)) – \(t.addingTimeInterval(-1).formatted(style))",
                      comment: "Weekly review: the window's first and last dates")
    }

    /// A row's quiet line: its detail, its project and its time, those it has.
    static func meta(_ item: WeeklyReviewItem) -> String {
        [item.detail, item.project, item.at.flatMap(parse).map { $0.formatted(date: .abbreviated, time: .shortened) }]
            .compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: " · ")
    }

    static func unit(_ m: WeeklyReviewMeasure) -> String {
        switch m.unit {
        case .todos: String(localized: "\(m.value) to-dos [Weekly Review]", comment: "Weekly review: a count of to-dos")
        case .messages: String(localized: "\(m.value) messages", comment: "Weekly review: a count of the owner's messages")
        case .unknown: m.value.formatted()
        }
    }

    /// Weekday d (1 Monday … 7 Sunday) in full; 2024-01-01 was a Monday.
    static func weekday(_ d: Int) -> String {
        var c = DateComponents(year: 2024, month: 1, day: d)
        c.timeZone = TimeZone(identifier: "UTC")
        guard let date = Calendar(identifier: .gregorian).date(from: c) else { return String(d) }
        var style = Date.FormatStyle().weekday(.wide)
        style.timeZone = TimeZone(identifier: "UTC") ?? .current
        return date.formatted(style)
    }

    /// A local date (YYYY-MM-DD) as its short weekday, read as that calendar day wherever the phone is.
    static func shortWeekday(_ date: String) -> String {
        guard let d = day(date) else { return date }
        var style = Date.FormatStyle().weekday(.abbreviated)
        style.timeZone = TimeZone(identifier: "UTC") ?? .current
        return d.formatted(style)
    }

    static func hour(_ h: Int) -> String { String(format: "%02d:00", h) }

    /// A meeting time (RFC 3339) as the owner reads it: weekday, date and time on the phone's clock.
    static func meetingTime(_ at: String) -> String {
        guard let d = parse(at) else { return at }
        return d.formatted(Date.FormatStyle().weekday(.abbreviated).month(.abbreviated).day().hour().minute())
    }

    /// A rhythm row for VoiceOver: the day and its busiest hour.
    static func rhythmLine(_ day: WeeklyReviewDay) -> String {
        let total = day.hours.reduce(0, +)
        guard total > 0, let busiest = day.hours.indices.max(by: { day.hours[$0] < day.hours[$1] }) else {
            return String(localized: "\(shortWeekday(day.date)): no messages", comment: "Weekly review: a day without messages")
        }
        return String(localized: "\(shortWeekday(day.date)): \(total) messages, most at \(hour(busiest))",
                      comment: "Weekly review: a day's messages and its busiest hour")
    }

    /// "HH:MM" as a time today, for the time picker; and back.
    static func date(clock: String) -> Date {
        let parts = clock.split(separator: ":").compactMap { Int($0) }
        let c = DateComponents(hour: parts.first ?? 17, minute: parts.count > 1 ? parts[1] : 0)
        return Calendar.current.date(from: c) ?? Date()
    }

    static func clock(_ date: Date) -> String {
        let c = Calendar.current.dateComponents([.hour, .minute], from: date)
        return String(format: "%02d:%02d", c.hour ?? 0, c.minute ?? 0)
    }

    private static func parse(_ s: String) -> Date? { try? Date(s, strategy: .iso8601) }

    private static func day(_ s: String) -> Date? {
        try? Date(s + "T12:00:00Z", strategy: .iso8601)
    }
}

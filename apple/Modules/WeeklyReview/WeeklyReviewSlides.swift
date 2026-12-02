import PersonaWire
import SwiftUI

/// One page at presentation size: its title and lead, then what its kind shows. A kind this app does not know shows its
/// rows and bars.
struct WeeklyReviewSlide: View {
    let page: WeeklyReviewPage

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.xl) {
            VStack(alignment: .leading, spacing: Theme.Space.s) {
                Text(page.title).font(Theme.Font.presentation).fixedSize(horizontal: false, vertical: true)
                if let lead = page.lead {
                    Text(lead).font(Theme.Font.title).fontWeight(.regular).foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            switch page.kind {
            case .summary:
                WeeklyReviewNumbers(measures: page.measures ?? [])
            case .effort:
                WeeklyReviewBars(measures: page.measures ?? [])
            case .rhythm:
                WeeklyReviewRhythm(days: page.days ?? [])
            default:
                WeeklyReviewItems(items: page.items ?? [], more: page.more ?? 0)
                if let measures = page.measures, !measures.isEmpty { WeeklyReviewBars(measures: measures) }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityIdentifier("weekly-review-page-\(page.kind.rawValue)")
    }
}

/// The summary's numbers, in cards: rows of two (three on a regular width); a last row with fewer cards stretches them
/// across it, so no row leaves a hole.
private struct WeeklyReviewNumbers: View {
    let measures: [WeeklyReviewMeasure]
    @Environment(\.horizontalSizeClass) private var width
    @ScaledMetric(relativeTo: .body) private var padding = Theme.Space.l

    private var rows: [[WeeklyReviewMeasure]] {
        let per = width == .regular ? 3 : 2
        return stride(from: 0, to: measures.count, by: per).map { Array(measures[$0..<min($0 + per, measures.count)]) }
    }

    var body: some View {
        VStack(spacing: Theme.Space.m) {
            ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                HStack(spacing: Theme.Space.m) {
                    ForEach(Array(row.enumerated()), id: \.offset) { _, m in
                        VStack(alignment: .leading, spacing: Theme.Space.xs) {
                            Text(m.value, format: .number).font(Theme.Font.presentation).monospacedDigit()
                            Text(m.label).font(Theme.Font.body).foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                        .padding(padding)
                        .background(Theme.Fill.well, in: .rect(cornerRadius: Theme.Radius.card, style: .continuous))
                        .accessibilityElement(children: .combine)
                    }
                }
                .fixedSize(horizontal: false, vertical: true)
            }
        }
    }
}

/// A page's rows: the text, then a quiet line of detail, project and time; then how many more there were.
private struct WeeklyReviewItems: View {
    let items: [WeeklyReviewItem]
    let more: Int

    var body: some View {
        if !items.isEmpty || more > 0 {
            VStack(alignment: .leading, spacing: 0) {
                ForEach(Array(items.enumerated()), id: \.offset) { i, item in
                    if i > 0 { Divider() }
                    VStack(alignment: .leading, spacing: Theme.Space.xxs) {
                        Text(item.text).font(Theme.Font.heading).fixedSize(horizontal: false, vertical: true)
                        let meta = WeeklyReviewText.meta(item)
                        if !meta.isEmpty {
                            Text(meta).font(Theme.Font.caption).foregroundStyle(.secondary)
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(.horizontal, Theme.Space.l)
                    .padding(.vertical, Theme.Space.m)
                }
                if more > 0 {
                    if !items.isEmpty { Divider() }
                    Text(String(localized: "And \(more) more", comment: "Weekly review: how many rows a page does not list"))
                        .font(Theme.Font.caption).foregroundStyle(.secondary)
                        .padding(.horizontal, Theme.Space.l)
                        .padding(.vertical, Theme.Space.m)
                }
            }
            .background(Theme.Fill.well, in: .rect(cornerRadius: Theme.Radius.card, style: .continuous))
        }
    }
}

/// Measures as thick bars, largest first as the hub ordered them, each against the largest.
private struct WeeklyReviewBars: View {
    let measures: [WeeklyReviewMeasure]
    @ScaledMetric(relativeTo: .body) private var thickness = Theme.Space.m

    var body: some View {
        let top = max(1, measures.map(\.value).max() ?? 1)
        VStack(alignment: .leading, spacing: Theme.Space.l) {
            ForEach(Array(measures.enumerated()), id: \.offset) { _, m in
                VStack(alignment: .leading, spacing: Theme.Space.xs) {
                    HStack {
                        Text(m.label).font(Theme.Font.heading).lineLimit(1)
                        Spacer(minLength: Theme.Space.s)
                        Text(WeeklyReviewText.unit(m)).font(Theme.Font.body).monospacedDigit().foregroundStyle(.secondary)
                    }
                    GeometryReader { g in
                        ZStack(alignment: .leading) {
                            Capsule().fill(Theme.Fill.well)
                            Capsule().fill(Theme.accent).frame(width: g.size.width * CGFloat(m.value) / CGFloat(top))
                        }
                    }
                    .frame(height: thickness)
                }
                .accessibilityElement(children: .combine)
            }
        }
    }
}

/// The owner's messages by day (rows) and hour (columns), each cell as strong as its count against the busiest.
private struct WeeklyReviewRhythm: View {
    let days: [WeeklyReviewDay]
    @ScaledMetric(relativeTo: .caption) private var cell = Theme.Space.l
    @ScaledMetric(relativeTo: .caption) private var dayColumn = Theme.Size.wellXL

    var body: some View {
        let top = max(1, days.flatMap(\.hours).max() ?? 1)
        VStack(alignment: .leading, spacing: Theme.Space.xs) {
            ForEach(days, id: \.date) { day in
                HStack(spacing: Theme.Space.xs) {
                    Text(WeeklyReviewText.shortWeekday(day.date))
                        .font(Theme.Font.caption).foregroundStyle(.secondary)
                        .frame(width: dayColumn, alignment: .leading)
                    Canvas { context, size in
                        let gap = Theme.Size.rule
                        let w = (size.width - gap * 23) / 24
                        for h in 0..<24 {
                            let n = h < day.hours.count ? day.hours[h] : 0
                            let rect = CGRect(x: CGFloat(h) * (w + gap), y: 0, width: w, height: size.height)
                            let path = Path(roundedRect: rect, cornerRadius: Theme.Size.rule)
                            if n > 0 {
                                context.fill(path, with: .color(Theme.accent.opacity(0.25 + 0.75 * Double(n) / Double(top))))
                            } else {
                                context.fill(path, with: .color(Theme.Fill.well))
                            }
                        }
                    }
                    .frame(height: cell)
                }
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(WeeklyReviewText.rhythmLine(day))
            }
            HStack(spacing: Theme.Space.xs) {
                Color.clear.frame(width: dayColumn, height: Theme.Size.line)
                HStack(spacing: Theme.Space.flush) {
                    ForEach([0, 6, 12, 18], id: \.self) { h in
                        Text(WeeklyReviewText.hour(h)).font(Theme.Font.caption).foregroundStyle(.secondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                }
            }
            .accessibilityHidden(true)
        }
    }
}

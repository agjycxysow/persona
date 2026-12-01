import SwiftUI

// The pieces of the to-dos' calendar (#2029, docs/assistant/todos.md "Calendar"): an entry's block and chip, the day
// view's week strip, the time axis of a day or a week, and the month. What goes where is `TodoCalendar` (Shared).

/// Where a new to-do made on the calendar is due: at `time`, or all day on `day` when it is nil.
struct TodoCalendarSlot: Identifiable, Equatable {
    var day: Date
    var time: Date?
    var id: Date { time ?? day }
}

/// An entry's colors, as the list draws its to-do: its state's, red once overdue (before the state: what is late is
/// what to see first), faded when done.
struct CalendarEntryLook {
    var entry: CalendarEntry

    /// An event (#18857) has its calendar's color, as in the system Calendar.
    var color: Color { entry.tint?.color ?? (entry.overdue ? Theme.danger : entry.state.todoTone.dot) }
    var text: Color { entry.overdue ? Theme.danger : entry.state.todoTone.text }
    /// A chip's ground: its state's color, faint; an overdue one keeps the neutral fill, its bar saying it is late
    /// (#18857: a whole evening of red hid what each to-do waits on).
    var ground: Color { entry.overdue ? Theme.Fill.chip : color.opacity(Theme.CalendarGrid.tint) }
    var fade: Double { entry.done ? Theme.CalendarGrid.doneFade : 1 }

    /// "18:00", or "Was due 11:30" once it has passed; an event's "9:00 – 10:30".
    var time: String {
        if let end = entry.end, end > entry.start {
            return (entry.start..<end).formatted(.interval.hour().minute())
        }
        let t = entry.start.formatted(date: .omitted, time: .shortened)
        return entry.overdue ? String(localized: "Was due \(t)") : t
    }

    /// What VoiceOver reads: the title, its state and when; an event's calendar.
    var spoken: String {
        let when = entry.allDay ? String(localized: "All Day") : time
        return [entry.title, entry.stateLabel, when, entry.calendarName ?? ""].filter { !$0.isEmpty }.joined(separator: ", ")
    }

    /// The one thing a row says at its trailing end (#18857): overdue, else a state someone acts on in its color
    /// (needs you, working, waiting, finished unread), else nothing.
    var trailing: (text: String, color: Color)? {
        if entry.done || entry.isEvent { return nil }
        if entry.overdue { return (String(localized: "Overdue [To-dos Due]"), Theme.danger) }
        switch entry.state {
        case .needsYou, .working, .waiting, .unread: return (entry.stateLabel, entry.state.todoTone.text)
        default: return nil
        }
    }
}

/// High priority and a pending reminder, as on the list's row.
struct CalendarEntryMarks: View {
    var entry: CalendarEntry

    var body: some View {
        if entry.highPriority {
            ThemedIcon(Theme.Icon.highPriority)
                .foregroundStyle(Theme.caution)
        }
        if entry.reminding {
            ThemedIcon(Theme.Icon.reminder)
                .foregroundStyle(.secondary)
        }
    }
}

/// A to-do's tick on the calendar (#18857), the list's ring (`TodoTickGlyph`): a tap marks it done, or open again,
/// with Undo; red while it is overdue. Hit well past its glyph, as the list's.
struct CalendarTick: View {
    var entry: CalendarEntry
    var small = false
    var action: () -> Void

    var body: some View {
        Button(action: action) {
            ThemedIcon(entry.done ? Theme.Icon.successFilled : Theme.Icon.unchecked)
                .font(small ? Theme.Font.label : Theme.Font.body)
                .foregroundStyle(entry.done ? AnyShapeStyle(Theme.accent)
                                 : entry.overdue ? AnyShapeStyle(Theme.danger) : AnyShapeStyle(.secondary))
                .tapTargetOutset(.all)
        }
        .buttonStyle(.plain)
        .accessibilityLabel(entry.title)
        .accessibilityValue(entry.done ? StateName.done.text : String(localized: "Not done [To-dos Actions]"))
        .accessibilityAddTraits(entry.done ? .isSelected : [])
        .accessibilityIdentifier("todo.calendar.tick")
    }
}

/// A to-do on the time axis as one line (#18857, the system Calendar's reminder): the title and its marks, and at the
/// trailing end one thing (`CalendarEntryLook.trailing`), or how many more share its row. Its top edge is when it is
/// due; the tick sits before it (`CalendarTodoLine`). `narrow` (a phone's week) keeps the title alone.
struct CalendarEntryRow: View {
    var entry: CalendarEntry
    var narrow = false
    /// Others whose rows would overlap this one's, folded into it.
    var more = 0
    /// The line's width: in a narrow column (an iPad's week, a phone's few days) the title takes it all.
    @State private var width: CGFloat = .infinity

    var body: some View {
        let look = CalendarEntryLook(entry: entry)
        let roomy = !narrow && width >= Theme.CalendarGrid.trailingRoom
        HStack(spacing: Theme.Space.xs) {
            Text(entry.title)
                .font(narrow ? Theme.Font.labelStrong : Theme.Font.captionStrong)
                .foregroundStyle(entry.done ? Color.secondary : Color.primary)
                .strikethrough(entry.done)
                .lineLimit(1)
                .layoutPriority(1)
            if !narrow {
                CalendarEntryMarks(entry: entry)
                    .font(Theme.Font.label)
            }
            Spacer(minLength: Theme.Space.flush)
            if more > 0 {
                // a phone's week column gives the title its first characters, the count what is left
                Text(narrow ? "+\(more)" : String(localized: "and \(more) more"))
                    .font(Theme.Font.label)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .fixedSize(horizontal: !narrow, vertical: false)
            } else if roomy, let word = look.trailing {
                Text(word.text)
                    .font(Theme.Font.labelMedium)
                    .foregroundStyle(word.color)
                    .lineLimit(1)
                    .fixedSize()
            }
        }
        .padding(.trailing, Theme.Space.xs)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        .tapTargetOutset(.vertical)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(more > 0 ? [look.spoken, String(localized: "and \(more) more")].joined(separator: ", ") : look.spoken)
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier(more > 0 ? "todo.calendar.stack" : "todo.calendar.entry")
    }
}

/// A to-do's line on the calendar: its tick (when the page can tick) and its row on the neutral fill, faded once done.
/// The row is given whole (`content`): on the axis it is the part that is picked up and carried.
struct CalendarTodoLine<Content: View>: View {
    var entry: CalendarEntry
    var narrow = false
    var tick: ((CalendarEntry) -> Void)? = nil
    /// A folded line's to-dos: their number where a tick would be, so the titles line up.
    var folded = 0
    @ViewBuilder var content: Content

    var body: some View {
        HStack(spacing: Theme.Space.xs) {
            if folded > 1, !narrow {
                Text(folded, format: .number)
                    .font(Theme.Font.labelHeavy)
                    .foregroundStyle(.secondary)
                    .scaledFrame(width: Theme.Size.iconXS, height: Theme.Size.iconXS)
                    .overlay { Circle().strokeBorder(.secondary, lineWidth: Theme.Size.lineMedium) }
                    .accessibilityHidden(true)
            } else if let tick, !narrow {
                CalendarTick(entry: entry, small: narrow) { tick(entry) }
            }
            content
        }
        .padding(.leading, narrow ? Theme.Space.xs : Theme.Space.s)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .background(Theme.Fill.chip, in: .rect(cornerRadius: Theme.Radius.badge))
        .opacity(CalendarEntryLook(entry: entry).fade)
    }
}

/// Where a new to-do would be made under a held finger (#18857, the system Calendar's long press): a line as a to-do's,
/// "New To-Do" in the accent, ringed as a dragged to-do's landing; its time is in the hours' column.
struct CalendarNewLine: View {
    var narrow = false

    var body: some View {
        HStack(spacing: Theme.Space.xs) {
            if !narrow {
                ThemedIcon(Theme.Icon.unchecked)
                    .font(Theme.Font.body)
            }
            Text("New To-Do")
                .font(narrow ? Theme.Font.labelStrong : Theme.Font.captionStrong)
                .lineLimit(1)
        }
        .foregroundStyle(Theme.accent)
        .padding(.leading, narrow ? Theme.Space.xs : Theme.Space.s)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
        .calendarLanding()
    }
}

/// Where a to-do's tick would be, an event's mark (#18857): a bar in its calendar's color (an event is shown, not ticked).
struct CalendarEventMark: View {
    var entry: CalendarEntry
    var small = false

    var body: some View {
        Capsule()
            .fill(CalendarEntryLook(entry: entry).color)
            .frame(width: small ? Theme.Size.rule : Theme.Size.bar)
            .scaledFrame(width: small ? Theme.Size.markXS : Theme.Size.iconXS, height: small ? Theme.Size.markXS : Theme.Size.iconXS)
            .accessibilityHidden(true)
    }
}

/// One of the phone's calendar events on the axis (#18857, as the system Calendar draws one): as long as it lasts, in its
/// calendar's color with a bar at its leading edge, its title and, where there is room, its time.
struct CalendarEventBlock: View {
    var entry: CalendarEntry
    var narrow = false

    var body: some View {
        let look = CalendarEntryLook(entry: entry)
        VStack(alignment: .leading, spacing: Theme.Space.flush) {
            Text(entry.title)
                .font(narrow ? Theme.Font.labelStrong : Theme.Font.captionStrong)
                .foregroundStyle(Color.primary)
                .lineLimit(2)
            if !narrow {
                Text(look.time)
                    .font(Theme.Font.label)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(1)
            }
        }
        .padding(.leading, narrow ? Theme.Space.xs : Theme.Space.s)
        .padding(.trailing, Theme.Space.xxs)
        .padding(.vertical, Theme.Space.xxs)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .background(alignment: .leading) {
            Rectangle().fill(look.color).frame(width: narrow ? Theme.Size.rule : Theme.Size.bar)
        }
        .background(look.ground)
        .clipShape(.rect(cornerRadius: Theme.Radius.badge))
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(look.spoken)
        .accessibilityAddTraits(.isButton)
        .accessibilityIdentifier("todo.calendar.event")
    }
}

/// A pinch of the axis under way (#18857): the hour's height now, the zoom it started from, and the moment that was
/// between the fingers, `y` below the top of the part in sight.
struct CalendarPinch: Equatable {
    var hour: CGFloat
    var zoom: Double
    var minutes: Double
    var y: CGFloat
}

/// What a folded row opens (#18857): each to-do that shares it on its own line, with its time, ticked or opened here.
struct CalendarStackList: View {
    var entries: [CalendarEntry]
    var tick: ((CalendarEntry) -> Void)?
    var open: (CalendarEntry) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.xs) {
            ForEach(entries) { e in
                HStack(spacing: Theme.Space.s) {
                    if e.isEvent {
                        CalendarEventMark(entry: e)
                    } else if let tick {
                        CalendarTick(entry: e) { tick(e) }
                    }
                    Button { open(e) } label: {
                        HStack(spacing: Theme.Space.xs) {
                            Text(e.title)
                                .font(Theme.Font.bodyStrong)
                                .foregroundStyle(e.done ? Color.secondary : Color.primary)
                                .strikethrough(e.done)
                                .lineLimit(1)
                            CalendarEntryMarks(entry: e)
                                .font(Theme.Font.label)
                            Spacer(minLength: Theme.Space.m)
                            Text(e.allDay ? String(localized: "All Day") : e.isEvent ? CalendarEntryLook(entry: e).time
                                 : e.start.formatted(date: .omitted, time: .shortened))
                                .font(Theme.Font.caption)
                                .foregroundStyle(e.overdue ? Theme.danger : Color.secondary)
                                .monospacedDigit()
                                .lineLimit(1)
                                .fixedSize()
                        }
                        .contentShape(.rect)
                    }
                    .buttonStyle(.plain)
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(CalendarEntryLook(entry: e).spoken)
                    .accessibilityAddTraits(.isButton)
                    .accessibilityIdentifier("todo.calendar.stackEntry")
                }
                .scaledFrame(minHeight: Theme.Size.tapTarget)
                .opacity(CalendarEntryLook(entry: e).fade)
            }
        }
        .padding(.horizontal, Theme.Space.l)
        .padding(.vertical, Theme.Space.s)
        .frame(minWidth: Theme.CalendarGrid.wide / 2, alignment: .leading)
    }
}

/// An entry in a row of its own: the all-day row, a day of the month. `compact` (a phone's week or month) is a few
/// characters with a thin bar.
struct CalendarEntryChip: View {
    var entry: CalendarEntry
    var compact = false
    var showsTime = false

    var body: some View {
        let look = CalendarEntryLook(entry: entry)
        // the time goes first only while it and the whole title fit the cell; otherwise the title alone (a time wrapped over
        // three lines beside a cut title told neither)
        ViewThatFits(in: .horizontal) {
            if showsTime && !entry.allDay { row(look: look, time: true) }
            row(look: look, time: false)
        }
        .font(compact ? Theme.Font.label : Theme.Font.caption)
        .padding(.leading, compact ? Theme.Space.xs : Theme.Space.s)
        .padding(.trailing, Theme.Space.xxs)
        .padding(.vertical, Theme.Space.xxs)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(alignment: .leading) {
            Rectangle().fill(look.color).frame(width: compact ? Theme.Size.rule : Theme.Size.bar)
        }
        .background(look.ground)
        .clipShape(.rect(cornerRadius: compact ? Theme.Radius.thumbnail : Theme.Radius.badge))
        .opacity(look.fade)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(look.spoken)
        .accessibilityIdentifier(entry.isEvent ? "todo.calendar.event" : "todo.calendar.entry")
    }

    private func row(look: CalendarEntryLook, time: Bool) -> some View {
        HStack(spacing: Theme.Space.xs) {
            if time {
                Text(entry.start.formatted(date: .omitted, time: .shortened))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .lineLimit(1)
            }
            Text(entry.title)
                .foregroundStyle(entry.overdue ? Theme.danger : Color.primary)
                .strikethrough(entry.done)
                .lineLimit(1)
            if !compact {
                CalendarEntryMarks(entry: entry)
            }
        }
    }
}

/// A day's figure as the calendar marks it (#18857, as the system Calendar's): today in a red disc, or in red figures
/// while another day is picked; the picked day in a disc of the text's color; the weekend's figures quieter. The Chinese
/// calendar's day under it in Simplified Chinese (`CalendarLunar`), inside the disc.
struct CalendarDayFigure: View {
    var day: Date
    var picked = false
    var size: CGFloat = Theme.Size.well
    private let calendar = TodoCalendar.userCalendar

    var body: some View {
        let today = calendar.isDateInToday(day)
        let filled = picked
        let ink: Color = filled ? (today ? Theme.onSolid : Theme.CalendarGrid.ground)
            : today ? Theme.CalendarGrid.today
            : calendar.isDateInWeekend(day) ? Color.secondary : Color.primary
        VStack(spacing: Theme.Space.flush) {
            Text(verbatim: String(calendar.component(.day, from: day)))
                .font(filled || today ? Theme.Font.bodyStrong : Theme.Font.body)
            if let lunar = CalendarLunar.day(day, calendar: calendar) {
                Text(verbatim: lunar)
                    .font(Theme.Font.label)
                    .lineLimit(1)
                    .minimumScaleFactor(0.7)
            }
        }
        .foregroundStyle(ink)
        .scaledFrame(width: size, height: size)
        .background {
            if filled { Circle().fill(today ? Theme.CalendarGrid.today : Theme.CalendarGrid.picked) }
        }
    }
}

/// The day view's week (#18857, as the system Calendar's): tap a day to show it, swipe it sideways for the week before
/// or after; the days the page shows (a phone's few days) on one shade; under each date a dot for each of its open
/// to-dos (a few), in their colors.
struct TodoCalendarWeekStrip: View {
    var anchor: Date
    var entries: [CalendarEntry]
    /// The days the page below shows: the picked day, or a phone's few days.
    var shown: [Date]
    var pick: (Date) -> Void
    /// Another week, swiped to: 1 the next, -1 the one before.
    var turn: (Int) -> Void

    private let calendar = TodoCalendar.userCalendar

    var body: some View {
        // the week laid out once, unseen, sets the strip's height; the pages follow the finger over it
        week(anchor)
            .hidden()
            .accessibilityHidden(true)
            .overlay {
                CalendarPager(turn: turn) { i in
                    week(TodoCalendar.step(anchor, mode: .week, by: i, calendar: calendar))
                }
            }
            .accessibilityIdentifier("todo.calendar.strip")
    }

    private func week(_ around: Date) -> some View {
        let days = TodoCalendar.days(.week, anchor: around, calendar: calendar)
        let names = TodoCalendar.weekdaySymbols(calendar: calendar, narrow: true)
        let several = shown.count > 1
        return HStack(spacing: Theme.Space.flush) {
            ForEach(Array(days.enumerated()), id: \.offset) { i, day in
                let inShown = shown.contains { calendar.isDate($0, inSameDayAs: day) }
                let open = TodoCalendar.on(day, entries, calendar: calendar).filter { !$0.done }
                Button { pick(day) } label: {
                    VStack(spacing: Theme.Space.xxs) {
                        Text(names[i])
                            .font(Theme.Font.label)
                            .foregroundStyle(.secondary)
                        CalendarDayFigure(day: day, picked: inShown && !several)
                        HStack(spacing: Theme.Space.xxs) {
                            ForEach(open.prefix(Theme.CalendarGrid.dots)) { e in
                                Circle().fill(CalendarEntryLook(entry: e).color)
                                    .frame(width: Theme.Size.dotXS, height: Theme.Size.dotXS)
                            }
                        }
                        .frame(height: Theme.Size.dotXS)
                    }
                    .padding(.vertical, Theme.Space.xxs)
                    .frame(maxWidth: .infinity)
                    .background {
                        if several && inShown { Theme.Fill.chip }
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(day.formatted(date: .complete, time: .omitted))
                .accessibilityValue(open.isEmpty ? "" : String(localized: "\(open.count) to-dos"))
                .accessibilityAddTraits(inShown ? .isSelected : [])
            }
        }
        .padding(.horizontal, Theme.Space.s)
        .padding(.bottom, Theme.Space.s)
    }
}

/// The day view's date under its week (#18857, as the system Calendar's): the whole date, and the Chinese calendar's in
/// Simplified Chinese. The page's heading for VoiceOver.
struct CalendarDateLine: View {
    var day: Date

    var body: some View {
        VStack(spacing: Theme.Space.flush) {
            Text(day.formatted(.dateTime.year().month().day().weekday(.abbreviated)))
                .font(Theme.Font.captionStrong)
            if let lunar = CalendarLunar.date(day) {
                Text(verbatim: lunar)
                    .font(Theme.Font.label)
                    .foregroundStyle(.secondary)
            }
        }
        .lineLimit(1)
        .minimumScaleFactor(0.7)
        .frame(maxWidth: .infinity)
        .padding(.bottom, Theme.Space.xs)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(.isHeader)
        .accessibilityIdentifier("todo.calendar.dateLine")
    }
}

/// A day or a week on a time axis: the all-day row on top, then the hours, each to-do a line at its due time, those
/// whose lines would overlap folded into one (#18857); a red line at the moment, its time in a red capsule. A finger
/// held on the empty axis places a new to-do, due where it is let go; two fingers pinch the hours taller or shorter.
struct TodoCalendarTimeline: View {
    var days: [Date]
    var entries: [CalendarEntry]
    /// A phone's week: the hours alone in the gutter, a few characters a block, overlapping ones as one.
    var narrow: Bool
    /// The week's row of days (the day view has its strip instead).
    var showsDayHeader: Bool
    var open: (CalendarEntry) -> Void
    var pickDay: (Date) -> Void
    var add: (TodoCalendarSlot) -> Void
    /// Moving a to-do to another time or day (#2045); nil: nothing is dragged (the Mac).
    var moves: CalendarMoves? = nil
    /// Marking a to-do done or open again from its tick (#18857); nil: no ticks.
    var tick: ((CalendarEntry) -> Void)? = nil
    /// Changed by Today: the axis scrolls to the moment again, though the days shown stay the same.
    var refocus = 0
    /// Where the axis is scrolled, shared by the pages before and after this one (`CalendarPager`, #18857): the page
    /// shown (`leads`) sets it, the others follow, so a page turned in keeps the hours in sight, as the system
    /// Calendar's days do. Nil until the first page has scrolled; without it each axis is on its own.
    var axisY: Binding<CGFloat?>? = nil
    var leads = true
    /// The pages around hold still (true) while a new to-do is placed or the axis pinched, and may turn again (false).
    var holdPage: (Bool) -> Void = { _ in }

    @Environment(\.displayScale) private var displayScale
    private let calendar = TodoCalendar.userCalendar
    /// An hour's height (#18857): taller with the text, so a to-do's line keeps a whole line of it, times the zoom the
    /// axis was last pinched to on this device; while a pinch is on, the fingers'.
    @ScaledMetric(relativeTo: .footnote) private var textHour = Theme.CalendarGrid.hour
    @ScaledMetric(relativeTo: .footnote) private var leastHour = Theme.CalendarGrid.hourLeast
    @StoredValue("todos.calendar.hourZoom") private var zoom = 1.0
    @State private var pinch: CalendarPinch?
    @GestureState private var pinching = false
    private var hour: CGFloat { pinch?.hour ?? zoomed(zoom) }
    /// A to-do being dragged, and the parts' frames and the axis's scroll that say where it would land.
    @State private var dragging: CalendarDragging?
    /// A new to-do being placed by a held finger (#18857, the system Calendar's long press): where the finger is.
    @State private var making: CGPoint?
    @State private var width: CGFloat = 0
    @State private var allDayFrame = CGRect.zero
    @State private var axisFrame = CGRect.zero
    @State private var scrolled: CGFloat = 0
    @State private var scroll = ScrollPosition()
    /// The folded line whose to-dos are listed (its first entry's id), and whether the All Day row shows all of its own.
    @State private var stackShown: String?
    @State private var stackOpens: CalendarEntry?
    /// The to-dos have been read once since this axis appeared.
    @State private var readOnce = false
    /// This axis has opened where it should (`axisY`): from then on, the page shown says where the others are.
    @State private var positioned = false
    @State private var allDayOpen = false
    private static let space = "todo.calendar.timeline"
    /// One device pixel: the grid's lines (0.5 pt is nothing on a 1x screen).
    private var pixel: CGFloat { 1 / displayScale }
    private var gutter: CGFloat { narrow ? Theme.CalendarGrid.gutterNarrow : Theme.CalendarGrid.gutter }
    /// 1 at the default text size: the minutes an hour's label gives way around the now line grow with its height.
    @ScaledMetric(relativeTo: .caption) private var labelRoomScale = 1.0
    /// How long a to-do's line is on the axis.
    private let rowMinutes = Theme.CalendarGrid.rowMinutes

    var body: some View {
        VStack(spacing: Theme.Space.flush) {
            if showsDayHeader { dayHeader }
            allDayRow
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { allDayFrame = $0 }
            Rectangle().fill(Theme.CalendarGrid.lineStrong).frame(height: pixel)
            ScrollViewReader { proxy in
                ScrollView(.vertical) {
                    TimelineView(.everyMinute) { context in
                        axis(now: context.date)
                    }
                }
                .scrollIndicators(.hidden)
                // a carried to-do or a new one's place moves, not the axis under it (near its edges it scrolls by
                // itself); a pinch zooms it about the fingers
                .scrollDisabled(dragging != nil || making != nil || pinch != nil)
                .scrollPosition($scroll)
                .simultaneousGesture(pinchGesture)
                .onChange(of: pinching) { _, on in if !on { endPinch() } }
                .onScrollGeometryChange(for: CGFloat.self) { $0.contentOffset.y + $0.contentInsets.top } action: { _, y in
                    scrolled = y
                    // once this axis has opened where it should: its first offset (the top) would move the others
                    if leads, positioned { axisY?.wrappedValue = y }
                }
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .named(Self.space)) } action: { axisFrame = $0 }
                // where the pages around are, else where this day opens; another day turned or picked keeps the hours
                // in sight (the system Calendar's way), Today goes back to the moment
                .onAppear {
                    if let y = axisY?.wrappedValue { scroll.scrollTo(y: y) } else { proxy.scrollTo(firstHour, anchor: .top) }
                    positioned = true
                }
                .onChange(of: axisY?.wrappedValue) { _, y in
                    guard !leads, let y, abs(y - scrolled) > 1 else { return }
                    scroll.scrollTo(y: y)
                }
                .onChange(of: refocus) {
                    guard leads else { return }
                    withAnimation(Theme.Motion.layout) { proxy.scrollTo(firstHour, anchor: .top) }
                }
                // the page may open before the to-dos are read: once they are, the morning's come into sight (once: a
                // page turned in later keeps the hours where they were)
                .onChange(of: timed.isEmpty) { _, empty in
                    guard !empty, leads, !readOnce else { return }
                    readOnce = true
                    proxy.scrollTo(firstHour, anchor: .top)
                }
            }
        }
        .coordinateSpace(.named(Self.space))
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { width = $0 }
        // another day: its All Day row folded again, no list left open
        .onChange(of: days.first) {
            allDayOpen = false
            stackShown = nil
        }
        // a tick at each new quarter hour or day it would land on, or a new one would be made
        .onChange(of: landing) { old, new in if old != nil, new != nil { Haptics.selection() } }
        .onChange(of: made) { old, new in if old != nil, new != nil { Haptics.selection() } }
        .task(id: autoscroll) { await scrollWhileHeld(autoscroll) }
        // gone mid-gesture (a page turned by VoiceOver): the pages are free again
        .onDisappear { if making != nil || pinch != nil { holdPage(false) } }
    }

    // MARK: Zooming the axis (#18857)

    private func zoomed(_ zoom: Double) -> CGFloat {
        CGFloat(TodoCalendar.zoomedHour(Double(textHour), zoom: zoom, least: Double(leastHour), most: Double(Theme.CalendarGrid.hourMost)))
    }

    /// Two fingers pinch the hours apart or together about the moment between them, which stays under them.
    private var pinchGesture: some Gesture {
        MagnifyGesture()
            .updating($pinching) { _, on, _ in on = true }
            .onChanged { value in
                if pinch == nil {
                    let y = value.startLocation.y
                    pinch = CalendarPinch(hour: hour, zoom: Double(hour / textHour), minutes: Double((scrolled + y) / hour) * 60, y: y)
                    holdPage(true)
                }
                guard var p = pinch else { return }
                p.hour = zoomed(p.zoom * Double(value.magnification))
                pinch = p
                let tail = TodoCalendar.axisTail(hour: Double(p.hour), rowMinutes: rowMinutes, margin: Double(Theme.Space.l))
                scroll.scrollTo(y: CGFloat(TodoCalendar.pinchedScroll(minutes: p.minutes, y: Double(p.y), hour: Double(p.hour),
                                                                      visible: Double(axisFrame.height) - tail)))
            }
    }

    /// The pinch ended or was cancelled: its zoom kept on this device.
    private func endPinch() {
        guard let p = pinch else { return }
        zoom = Double(p.hour / textHour)
        pinch = nil
        holdPage(false)
    }

    // MARK: A new to-do (#18857)

    /// Where the new to-do under a held finger would be: its time snapped down to `snapMinutes` on the axis, all day
    /// over the All Day row.
    private var made: TodoCalendarSlot? {
        guard let p = making, !days.isEmpty, let spot = dropMap.spot(p, grab: 0) else { return nil }
        switch spot {
        case .allDay(let i):
            return TodoCalendarSlot(day: days[i], time: nil)
        case .axis(let i, let minutes):
            return TodoCalendarSlot(day: days[i], time: TodoCalendar.slot(day: days[i], minutes: minutes,
                                                                          snap: Theme.CalendarGrid.snapMinutes, calendar: calendar))
        }
    }

    /// A finger held still where no to-do is: a new to-do's line follows it, and where it is let go one is made due
    /// there (`add`). A tap there does nothing (the system Calendar's way; "+" is a tap away). `refuses`: where it
    /// means nothing, in the view's coordinates.
    @ViewBuilder private func makesNew(_ content: some View, refuses: ((CGPoint) -> Bool)? = nil) -> some View {
        #if os(iOS)
        content.gesture(CalendarHold(
            space: Self.space, forNew: true, refuses: refuses,
            began: { p, _ in
                making = p
                holdPage(true)
                Haptics.tap()
                #if DEBUG
                CalendarDragTrace.shared.note("make began \(CalendarDragTrace.point(p))") // i18n-ignore: DEBUG trace
                #endif
            },
            moved: { making = $0 },
            ended: { letGo in
                let slot = letGo ? made : nil
                #if DEBUG
                CalendarDragTrace.shared.note("make \(letGo ? "let go" : "cancelled") \(slot.map { "\($0.time ?? $0.day)" } ?? "none")") // i18n-ignore: DEBUG trace
                #endif
                making = nil
                holdPage(false)
                if let slot { add(slot) }
            }))
        #else
        content
        #endif
    }

    // MARK: Moving a to-do (#2045)

    private var dropMap: TimelineDropMap {
        TimelineDropMap(width: width, gutter: gutter, days: days.count, allDay: allDayFrame, axis: axisFrame,
                        scrolled: scrolled, hour: hour)
    }

    /// Where the dragged to-do would land now: nowhere until it has moved.
    private var landing: CalendarDrop? {
        guard let d = dragging, d.moved, !days.isEmpty, let spot = dropMap.spot(d.point, grab: d.grab) else { return nil }
        switch spot {
        case .allDay(let i): return TodoCalendar.dropOnDay(d.entry, day: days[i], allDay: true, calendar: calendar)
        case .axis(let i, let minutes): return TodoCalendar.dropOnAxis(day: days[i], minutes: minutes, calendar: calendar)
        }
    }

    /// The dragged to-do as it would be drawn where it would land.
    private var landed: CalendarEntry? {
        guard let d = dragging, let landing else { return nil }
        return TodoCalendar.landed(d.entry, at: landing, calendar: calendar, now: .now)
    }

    private var autoscroll: Int {
        (dragging?.point ?? making).map { dropMap.autoscroll($0, edge: Theme.Size.tapTarget) } ?? 0
    }

    /// Scrolls the axis a step each frame while the dragged to-do or a new one's place is held near its edge `way` (-1
    /// up, 1 down).
    private func scrollWhileHeld(_ way: Int) async {
        guard way != 0 else { return }
        while !Task.isCancelled {
            let bottom = max(0, axisHeight - axisFrame.height)
            let y = min(max(scrolled + CGFloat(way) * Theme.CalendarGrid.autoscrollStep, 0), bottom)
            if y != scrolled { scroll.scrollTo(y: y) }
            try? await Task.sleep(for: .milliseconds(16))
        }
    }

    /// An entry's block or chip, a button that opens it, picked up and carried on this timeline.
    private func carried(_ content: some View, _ e: CalendarEntry) -> some View {
        content.calendarDraggable(e, in: Self.space, moves: moves, lifted: dragging?.entry.id == e.id,
                                  open: { open(e) },
                                  began: { p, grab in
                                      dragging = CalendarDragging(entry: e, point: p, grab: grab)
                                      moves?.carrying(true)
                                      Haptics.tap()
                                      #if DEBUG
                                      let m = dropMap
                                      CalendarDragTrace.shared.note("began \(CalendarDragTrace.point(p)) grab \(Int(grab)) allDay \(CalendarDragTrace.rect(m.allDay)) axis \(CalendarDragTrace.rect(m.axis)) scrolled \(Int(m.scrolled)) width \(Int(m.width))") // i18n-ignore: DEBUG trace
                                      #endif
                                  },
                                  moved: { p in
                                      dragging?.point = p
                                      dragging?.moved = true
                                  },
                                  ended: { dropped in
                                      guard let d = dragging else { return }
                                      let drop = dropped ? landing : nil
                                      #if DEBUG
                                      let spot = dropMap.spot(d.point, grab: d.grab).map { "\($0)" } ?? "none"
                                      CalendarDragTrace.shared.note("ended \(dropped ? "let go" : "cancelled") moved \(d.moved) at \(CalendarDragTrace.point(d.point)) scrolled \(Int(scrolled)) spot \(spot) drop \(drop.map { "\($0)" } ?? "none")") // i18n-ignore: DEBUG trace
                                      #endif
                                      dragging = nil
                                      moves?.carrying(false)
                                      if let drop { moves?.drop(d.entry, drop) }
                                  })
    }

    private var timed: [CalendarEntry] { entries.filter { !$0.allDay } }
    /// The timed to-dos, drawn as lines; the phone's timed events (#18857) are blocks under them.
    private var timedTodos: [CalendarEntry] { timed.filter { !$0.isEvent } }
    private var timedEvents: [CalendarEntry] { timed.filter(\.isEvent) }

    private var firstHour: Int {
        TodoCalendar.firstHour(days: days, timed: timed, now: .now, calendar: calendar)
    }

    // MARK: Header and all-day row

    /// The week's days over their columns (#18857): today in a red disc, the weekend's figures quieter, the Chinese
    /// calendar's day beside them in Simplified Chinese; a tap opens the day.
    private var dayHeader: some View {
        let names = TodoCalendar.weekdaySymbols(calendar: calendar, narrow: narrow)
        return HStack(spacing: Theme.Space.flush) {
            Spacer().frame(width: gutter)
            ForEach(Array(days.enumerated()), id: \.offset) { i, day in
                let today = calendar.isDateInToday(day)
                Button { pickDay(day) } label: {
                    let number = Text(verbatim: String(calendar.component(.day, from: day)))
                        .font(today ? Theme.Font.bodyStrong : Theme.Font.body)
                        .foregroundStyle(today ? Theme.onSolid : calendar.isDateInWeekend(day) ? Color.secondary : Color.primary)
                        .scaledFrame(width: Theme.Size.wellXS, height: Theme.Size.wellXS)
                        .background {
                            if today { Circle().fill(Theme.CalendarGrid.today) }
                        }
                    Group {
                        if narrow {
                            VStack(spacing: Theme.Space.xxs) {
                                Text(names[i]).font(Theme.Font.label).foregroundStyle(.secondary)
                                number
                            }
                            .frame(maxWidth: .infinity)
                        } else {
                            HStack(spacing: Theme.Space.xs) {
                                Text(names[i]).font(Theme.Font.caption).foregroundStyle(.secondary)
                                number
                                if let lunar = CalendarLunar.day(day, calendar: calendar) {
                                    Text(verbatim: lunar)
                                        .font(Theme.Font.label)
                                        .foregroundStyle(.secondary)
                                }
                            }
                            .lineLimit(1)
                            .minimumScaleFactor(0.7)
                            .padding(.leading, Theme.Space.s)
                            .frame(maxWidth: .infinity, alignment: .leading)
                        }
                    }
                    .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(day.formatted(date: .complete, time: .omitted))
                .accessibilityIdentifier("todo.calendar.dayHeader")
            }
        }
        .padding(.bottom, Theme.Space.xs)
    }

    private var allDayRow: some View {
        HStack(alignment: .top, spacing: Theme.Space.flush) {
            // "All" over "Day" when the column is too narrow for the one line at this text size
            Text("All Day")
                .font(Theme.Font.label)
                .foregroundStyle(.secondary)
                .lineLimit(2)
                .multilineTextAlignment(.trailing)
                .minimumScaleFactor(0.6)
                .padding(.trailing, Theme.Space.sm)
                .frame(width: gutter, alignment: .trailing)
                .padding(.top, Theme.Space.xs)
            ForEach(Array(days.enumerated()), id: \.offset) { _, day in
                let all = TodoCalendar.on(day, entries, calendar: calendar).filter(\.allDay)
                let ghost = landed.flatMap { $0.allDay && calendar.isDate($0.start, inSameDayAs: day) ? $0 : nil }
                let new = made.map { $0.time == nil && calendar.isDate($0.day, inSameDayAs: day) } ?? false
                makesNew(Group {
                    if days.count == 1 {
                        allDayGrid(all, ghost: ghost, new: new)
                    } else {
                        allDayColumn(all, ghost: ghost, new: new)
                    }
                }
                .padding(.horizontal, Theme.Space.xxs)
                .padding(.vertical, Theme.Space.xs)
                .frame(maxWidth: .infinity, minHeight: Theme.Size.iconS, alignment: .topLeading)
                .background(ghost != nil || new ? Theme.accent.opacity(Theme.CalendarGrid.tint) : .clear)
                .contentShape(.rect))
            }
        }
    }

    /// A day's All Day row (#18857, as the system Calendar's): its to-dos in two columns, each with its tick, at most two
    /// rows; more fold into "N more", which opens them all (and "Show Less" again).
    private func allDayGrid(_ all: [CalendarEntry], ghost: CalendarEntry?, new: Bool) -> some View {
        let cap = Theme.CalendarGrid.allDayColumns * Theme.CalendarGrid.allDayRows
        let fit: (shown: [CalendarEntry], more: Int) = allDayOpen ? (all, 0) : TodoCalendar.fit(all, lines: cap)
        let columns = Array(repeating: GridItem(.flexible(), spacing: Theme.Space.xs), count: Theme.CalendarGrid.allDayColumns)
        return LazyVGrid(columns: columns, alignment: .leading, spacing: Theme.Space.xs) {
            if new {
                CalendarNewLine()
                    .scaledFrame(height: Theme.Size.iconS)
            }
            if let ghost {
                CalendarEntryChip(entry: ghost)
                    .calendarLanding()
            }
            ForEach(fit.shown) { e in
                Group {
                    if e.isEvent {
                        Button { open(e) } label: { CalendarEntryChip(entry: e) }
                            .buttonStyle(.plain)
                    } else {
                        CalendarTodoLine(entry: e, tick: tick) {
                            carried(CalendarEntryRow(entry: e), e)
                        }
                    }
                }
                .scaledFrame(height: Theme.Size.iconS)
            }
            if fit.more > 0 || (allDayOpen && all.count > cap) {
                Button {
                    withAnimation(Theme.Motion.layout) { allDayOpen.toggle() }
                } label: {
                    Text(allDayOpen ? String(localized: "Show Less") : String(localized: "\(fit.more) more"))
                        .font(Theme.Font.captionStrong)
                        .foregroundStyle(Theme.accent)
                        .lineLimit(1)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(.leading, Theme.Space.s)
                        .scaledFrame(height: Theme.Size.iconS)
                        .contentShape(.rect)
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("todo.calendar.allDayMore")
            }
        }
    }

    /// A week's day in the All Day row: its to-dos one under another, two at most and how many more.
    private func allDayColumn(_ all: [CalendarEntry], ghost: CalendarEntry?, new: Bool) -> some View {
        let fit = TodoCalendar.fit(all, lines: Theme.CalendarGrid.allDayRows)
        return VStack(alignment: .leading, spacing: Theme.Space.xxs) {
            if new {
                CalendarNewLine(narrow: true)
            }
            if let ghost {
                CalendarEntryChip(entry: ghost, compact: narrow)
                    .calendarLanding()
            }
            ForEach(fit.shown) { e in
                if e.isEvent {
                    Button { open(e) } label: { CalendarEntryChip(entry: e, compact: narrow) }
                        .buttonStyle(.plain)
                } else {
                    carried(CalendarEntryChip(entry: e, compact: narrow), e)
                }
            }
            if fit.more > 0 {
                Text(verbatim: "+\(fit.more)")
                    .font(Theme.Font.label)
                    .foregroundStyle(.secondary)
            }
        }
    }

    // MARK: The axis

    private func axis(now: Date) -> some View {
        let todayShown = days.contains { calendar.isDate($0, inSameDayAs: now) }
        let nowMinutes = TodoCalendar.minutes(now, in: now, calendar: calendar)
        // where a dragged to-do would land on the axis, or a new one be made: its time in the gutter, over the hour's
        let dropAt = landed.flatMap { $0.allDay ? nil : $0.start } ?? made?.time
        let dropMinutes = dropAt.map { TodoCalendar.minutes($0, in: $0, calendar: calendar) }
        // the minutes a label's height takes: fewer as the hour is pinched taller
        let room = Double(TodoCalendar.nowLabelRoom) * labelRoomScale * Double(Theme.CalendarGrid.hour / hour)
        func near(_ minutes: Double?, _ h: Int) -> Bool {
            minutes.map { abs(Double(h * 60) - $0) < room } ?? false
        }
        return ZStack(alignment: .topLeading) {
            VStack(spacing: Theme.Space.flush) {
                ForEach(0..<24, id: \.self) { h in
                    hourRow(h, hideLabel: (todayShown && near(nowMinutes, h)) || near(dropMinutes, h))
                        .id(h)
                }
            }
            GeometryReader { geo in
                let column = (geo.size.width - gutter) / CGFloat(max(days.count, 1))
                ForEach(Array(days.enumerated()), id: \.offset) { i, day in
                    dayColumn(day, width: column, now: now)
                        .calendarPlaced(CGRect(x: gutter + column * CGFloat(i), y: .zero, width: column, height: axisHeight))
                }
            }
        }
        .frame(height: axisHeight, alignment: .top)
        // the moment across the other days of a week, faint (#18857, as the system Calendar's)
        .overlay(alignment: .topLeading) {
            if todayShown && days.count > 1 {
                Rectangle().fill(Theme.danger.opacity(Theme.CalendarGrid.nowElsewhere))
                    .frame(height: Theme.Size.lineMedium)
                    .padding(.leading, gutter)
                    .offset(y: y(nowMinutes))
                    .allowsHitTesting(false)
            }
        }
        // over the axis, so its height (half above the line) moves nothing under it
        .overlay(alignment: .topLeading) {
            // a dragged to-do's time near it takes its place
            if todayShown && !(dropMinutes.map { abs($0 - nowMinutes) < room } ?? false) {
                nowPill(now)
                    .offset(y: y(nowMinutes))
            }
        }
        .overlay(alignment: .topLeading) {
            if let dropAt, let dropMinutes {
                gutterLabel(dropAt, color: Theme.accent)
                    .offset(y: y(dropMinutes))
                    .accessibilityHidden(true)
            }
        }
    }

    /// A moment's time in the hours' column, centered on its line: the now line's, a dragged to-do's.
    private func gutterLabel(_ date: Date, color: Color) -> some View {
        // a phone's week keeps to the axis's 24-hour numbers ("15:02"), which fit the column; the day view has room for the 12-hour form
        Text(narrow ? clock(date) : date.formatted(date: .omitted, time: .shortened))
            .font(Theme.Font.labelHeavy)
            .foregroundStyle(color)
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .padding(.trailing, Theme.Space.xs)
            .frame(width: gutter, alignment: .trailing)
            .alignmentGuide(.top) { d in d[VerticalAlignment.center] }
    }

    /// The moment's time in the hours' column (#18857): white in a red capsule on the end of its line, as the system
    /// Calendar marks it.
    private func nowPill(_ date: Date) -> some View {
        Text(narrow ? clock(date) : date.formatted(date: .omitted, time: .shortened))
            .font(Theme.Font.labelHeavy)
            .foregroundStyle(Theme.onSolid)
            .monospacedDigit()
            .lineLimit(1)
            .minimumScaleFactor(0.6)
            .padding(.horizontal, Theme.Space.xs)
            .padding(.vertical, Theme.Space.xxs)
            .background(Theme.danger, in: .capsule)
            .padding(.trailing, Theme.Space.xxs)
            .frame(width: gutter, alignment: .trailing)
            .alignmentGuide(.top) { d in d[VerticalAlignment.center] }
    }

    /// An hour of the axis: its line at the top, its time centered on the line. Both over the row, so the hour's line is
    /// exactly where the to-dos due at that hour start, with a label or without. For VoiceOver the hour is one element,
    /// its time, with an action that makes a new to-do due then (on each day shown), where a finger would hold.
    private func hourRow(_ h: Int, hideLabel: Bool) -> some View {
        Color.clear
            .frame(height: hour)
            .accessibilityElement()
            .accessibilityLabel(hourLabel(h))
            .accessibilityActions {
                ForEach(days, id: \.self) { day in
                    Button(days.count == 1 ? String(localized: "New To-Do")
                           : String(localized: "New To-Do on \(day.formatted(.dateTime.weekday(.wide).day())) [To-dos Calendar]")) {
                        add(TodoCalendarSlot(day: day, time: calendar.date(bySettingHour: h, minute: 0, second: 0, of: day)))
                    }
                }
            }
            .accessibilityIdentifier("todo.calendar.hour")
            .overlay(alignment: .top) {
                Rectangle().fill(Theme.CalendarGrid.line)
                    .frame(height: pixel)
                    .padding(.leading, gutter)
            }
            .overlay(alignment: .topLeading) {
                if h > 0 && !hideLabel {
                    Text(hourLabel(h))
                        .font(Theme.Font.label)
                        .foregroundStyle(.secondary)
                        .monospacedDigit()
                        .lineLimit(1)
                        .minimumScaleFactor(0.6)
                        .padding(.trailing, Theme.Space.sm)
                        .frame(width: gutter, alignment: .trailing)
                        .alignmentGuide(.top) { d in d[VerticalAlignment.center] }
                        .accessibilityHidden(true)
                }
            }
    }

    private func clock(_ date: Date) -> String {
        let c = calendar.dateComponents([.hour, .minute], from: date)
        return String(format: "%d:%02d", c.hour ?? 0, c.minute ?? 0)
    }

    private func hourLabel(_ h: Int) -> String {
        let date = calendar.date(bySettingHour: h, minute: 0, second: 0, of: days.first ?? .now) ?? .now
        // a phone's week has the hour alone ("14", not the formatter's hour with its Chinese unit, which the narrow gutter cut short)
        return narrow ? String(h) : date.formatted(date: .omitted, time: .shortened)
    }

    private func y(_ minutes: Double) -> CGFloat { CGFloat(minutes / 60) * hour }

    /// The axis's height: the day's hours and room under 24:00 (#18857), so a line due late in the evening (a 23:59
    /// deadline runs half an hour past the day's end) scrolls into sight whole, its margin under it, with no pull past
    /// the end.
    private var axisHeight: CGFloat { hour * 24 + TodoCalendar.axisTail(hour: Double(hour), rowMinutes: rowMinutes, margin: Double(Theme.Space.l)) }

    /// An event's block in its day's column (#18857): from its start to its end within the day (a meeting past midnight
    /// runs to the axis's end, and on from its top the next day), at least a line high, in its lane's share of the width.
    private func eventFrame(_ e: CalendarEntry, lane: Int, lanes: Int, in day: Date, width: CGFloat) -> CGRect {
        let top = max(TodoCalendar.minutes(e.start, in: day, calendar: calendar), 0)
        let bottom = min(TodoCalendar.minutes(e.end ?? e.start, in: day, calendar: calendar), 24 * 60)
        let share = (width - Theme.Space.xs) / CGFloat(max(lanes, 1))
        let height = max(y(bottom) - y(top), hour * rowMinutes / 60) - Theme.Space.xxs
        return CGRect(x: Theme.Space.xxs + share * CGFloat(lane), y: y(top) + pixel, width: share - Theme.Space.xxs, height: height)
    }

    /// A to-do's line in its day's column (#18857): its top edge at the time it is due, half an hour high, the column wide.
    private func rowFrame(_ start: Date, in day: Date, width: CGFloat) -> CGRect {
        CGRect(x: Theme.Space.xxs, y: y(TodoCalendar.minutes(start, in: day, calendar: calendar)) + pixel,
               width: width - Theme.Space.xs, height: hour * rowMinutes / 60 - Theme.Space.xxs)
    }

    @ViewBuilder private func dayColumn(_ day: Date, width: CGFloat, now: Date) -> some View {
        let mine = TodoCalendar.on(day, timedTodos, calendar: calendar)
        let groups = TodoCalendar.clusters(mine, minutes: rowMinutes)
        let events = TodoCalendar.eventLanes(TodoCalendar.on(day, timedEvents, calendar: calendar), minutes: rowMinutes)
        let lines = groups.map { rowFrame($0[0].start, in: day, width: width) }
        // A finger held where no to-do is places a new one (`makesNew`). The column's, around its lines, as a month's
        // day is around its chips: on a view beside the lines it took an iPad's finger from them (#2045). A to-do's own
        // hold goes first; one held on a line's tick (or a folded line) means nothing.
        makesNew(ZStack(alignment: .topLeading) {
            Color.clear
                .accessibilityIdentifier("todo.calendar.axis")
            if days.count > 1 {
                Rectangle().fill(Theme.CalendarGrid.line).frame(width: pixel)
            }
            // the phone's events (#18857), under the to-dos' lines: as long as they last, side by side where they overlap
            ForEach(events, id: \.entry.id) { placed in
                Button { open(placed.entry) } label: { CalendarEventBlock(entry: placed.entry, narrow: narrow) }
                    .buttonStyle(.plain)
                    .calendarPlaced(eventFrame(placed.entry, lane: placed.lane, lanes: placed.lanes, in: day, width: width))
            }
            ForEach(groups, id: \.first?.id) { group in
                Group {
                    if group.count == 1 {
                        CalendarTodoLine(entry: group[0], narrow: narrow, tick: tick) {
                            carried(CalendarEntryRow(entry: group[0], narrow: narrow), group[0])
                        }
                    } else {
                        stack(group)
                    }
                }
                .calendarPlaced(rowFrame(group[0].start, in: day, width: width))
            }
            // where a new one would be made, and where a dragged to-do would land, over what is there, the whole column wide
            if let time = made?.time, calendar.isDate(time, inSameDayAs: day) {
                CalendarNewLine(narrow: narrow)
                    .calendarPlaced(rowFrame(time, in: day, width: width))
            }
            if let landed, !landed.allDay, calendar.isDate(landed.start, inSameDayAs: day) {
                CalendarTodoLine(entry: landed, narrow: narrow) {
                    CalendarEntryRow(entry: landed, narrow: narrow)
                }
                .calendarLanding()
                .calendarPlaced(rowFrame(landed.start, in: day, width: width))
            }
            if calendar.isDate(now, inSameDayAs: day) {
                Rectangle().fill(Theme.danger)
                    .frame(height: Theme.Size.lineMedium)
                    .offset(y: y(TodoCalendar.minutes(now, in: day, calendar: calendar)))
                    .allowsHitTesting(false)
            }
        }
        .contentShape(.rect), refuses: { p in lines.contains { $0.contains(p) } })
    }

    /// To-dos whose lines would overlap, folded into the first one's line, which says how many more (#18857, as the
    /// system Calendar folds reminders due together): a tap lists them all, each with its tick, each opened from there.
    private func stack(_ group: [CalendarEntry]) -> some View {
        let first = group[0]
        let shown = Binding(get: { stackShown == first.id }, set: { if !$0, stackShown == first.id { stackShown = nil } })
        return Button { stackShown = first.id } label: {
            CalendarTodoLine(entry: first, narrow: narrow, folded: group.count) {
                CalendarEntryRow(entry: first, narrow: narrow, more: group.count - 1)
            }
        }
        .buttonStyle(.plain)
        .popover(isPresented: shown) {
            CalendarStackList(entries: group, tick: tick) { e in
                // opened once the list is gone: a page pushed while it closes can be dropped
                stackOpens = e
                stackShown = nil
            }
            .presentationCompactAdaptation(.popover)
            .onDisappear {
                guard let e = stackOpens else { return }
                stackOpens = nil
                open(e)
            }
        }
    }
}

/// A day of the month for VoiceOver (#18857): on a phone one button that says the date and how many to-dos it has and
/// opens the day (its chips are a few characters each); wider, its chips are elements of their own, to open and move.
struct MonthDayAccess: ViewModifier {
    var wide: Bool
    var label: String
    var count: Int
    /// The phone's calendar events on it (#18857).
    var events = 0

    func body(content: Content) -> some View {
        if wide {
            content
                .accessibilityElement(children: .contain)
                .accessibilityLabel(label)
        } else {
            content
                .accessibilityElement(children: .ignore)
                .accessibilityLabel(label)
                .accessibilityValue([count > 0 ? String(localized: "\(count) to-dos") : "",
                                     events > 0 ? String(localized: "\(events) events [To-dos Calendar]") : ""]
                    .filter { !$0.isEmpty }.joined(separator: ", "))
                .accessibilityAddTraits(.isButton)
        }
    }
}

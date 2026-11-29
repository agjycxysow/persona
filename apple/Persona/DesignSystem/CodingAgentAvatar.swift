import SwiftUI

/// Primary identity for a coding Agent: resolves the Agent/harness brand mark (`Theme.Brand`) first so switching models
/// never changes a known Agent's icon (Principle 5). Falls back to model vendor only when the Agent is unrecognized
/// (or bare Paseo without a branded launcher/label), and finally to a single uppercase monogram letter.
/// Pure data, testable without SwiftUI rendering and aligned with Web's `resolveCodingAgentAvatar`.
nonisolated struct CodingAgentIdentity: Equatable, Sendable {
    var brand: String?
    var name: String
    var letter: String
    var model: String?

    init(brand: String?, name: String, model: String? = nil) {
        self.brand = brand
        self.name = name
        self.letter = Self.firstLetter(of: name)
        self.model = model
    }

    init(_ session: Session) {
        let kind = AgentKind(session)
        let rawAgent = (session.agent ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let trimmedModel = session.model?.trimmingCharacters(in: .whitespacesAndNewlines)
        let modelValue = trimmedModel?.isEmpty == false ? trimmedModel : nil
        self.model = modelValue

        let explicitHint = Session.namesOnlyEngine(agent: session.agent, label: session.agentLabelHint)
            ? nil
            : session.agentLabelHint

        // Known Agent/harness identity always wins so switching models never swaps the icon.
        if let brand = kind.brand,
           rawAgent != MachineEngine.paseo.rawValue
               || AgentKind.brand(named: session.launcher) != nil
               || AgentKind.brand(named: explicitHint) != nil {
            let displayName = Self.preferredProductName(brand: brand, rawName: kind.name, explicitHint: explicitHint)
            self.brand = brand
            self.name = displayName
            self.letter = Self.firstLetter(of: displayName)
            return
        }

        if let vendor = Self.modelVendor(named: modelValue) {
            self.brand = vendor.brand
            self.name = vendor.name
            self.letter = Self.firstLetter(of: vendor.name)
            return
        }

        let cleanHint = (explicitHint?.trimmingCharacters(in: .whitespacesAndNewlines))
            .flatMap { $0.isEmpty ? nil : $0 }
        let cleanLauncher = (session.launcher?.trimmingCharacters(in: .whitespacesAndNewlines))
            .flatMap { $0.isEmpty ? nil : $0 }
        let trimmedKind = kind.name.trimmingCharacters(in: .whitespacesAndNewlines)
        let cleanKind = trimmedKind.isEmpty
            || Session.namesOnlyEngine(agent: rawAgent, label: trimmedKind) ? nil : trimmedKind
        let fallbackName = cleanHint ?? cleanKind ?? "Agent"
        let letterSource = cleanHint
            ?? cleanKind
            ?? cleanLauncher
            ?? modelValue
            ?? fallbackName
        self.brand = nil
        self.name = fallbackName
        self.letter = Self.firstLetter(of: letterSource)
    }

    /// Maps a model ID (including vendor-prefixed gateway IDs like `google-antigravity/gemini-4-argon:high`
    /// or `anthropic/claude-sonnet-4-6[1m]`) to a bundled vendor mark when available.
    static func modelVendor(named model: String?) -> (brand: String, name: String)? {
        guard let raw = model?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !raw.isEmpty else {
            return nil
        }
        let withoutContext: String
        if let bracket = raw.firstIndex(of: "["), raw.hasSuffix("]") {
            withoutContext = String(raw[..<bracket])
        } else {
            withoutContext = raw
        }
        let parts = withoutContext.split(separator: "/").map(String.init)
        let last = parts.last ?? withoutContext
        let stem = String(last.split(separator: ":", maxSplits: 1).first ?? Substring(last))
            .trimmingCharacters(in: .whitespacesAndNewlines)
        let prefix = parts.count > 1 ? parts.dropLast().joined(separator: "/") : ""

        if stem.hasPrefix("claude") || prefix.contains("anthropic") {
            return (Theme.Brand.claude, "Claude")
        }
        if stem.hasPrefix("gpt") || stem.hasPrefix("chatgpt") || stem.hasPrefix("codex")
            || Self.isOpenAIReasoningModel(stem) || prefix.contains("openai") {
            return (Theme.Brand.openAI, "OpenAI")
        }
        if stem.hasPrefix("gemini") || prefix.contains("gemini") {
            return (Theme.Brand.gemini, "Gemini")
        }
        if stem.hasPrefix("deepseek") || prefix.contains("deepseek") {
            return (Theme.Brand.dsh, "DeepSeek")
        }
        if stem.hasPrefix("kimi") || prefix.contains("moonshot") || prefix.contains("kimi") {
            return (Theme.Brand.kimi, "Kimi")
        }
        if stem.hasPrefix("grok") || prefix.contains("xai") || prefix.contains("grok") {
            return (Theme.Brand.grok, "Grok")
        }
        return nil
    }

    private static func preferredProductName(brand: String, rawName: String, explicitHint: String?) -> String {
        if let hint = explicitHint?.trimmingCharacters(in: .whitespacesAndNewlines), !hint.isEmpty {
            return hint
        }
        switch brand {
        case Theme.Brand.claude: return "Claude Code"
        case Theme.Brand.openAI: return "Codex"
        case Theme.Brand.trae:
            let lowered = rawName.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
            return lowered == "trae" ? "TRAE" : Session.traeCLIName
        case Theme.Brand.agy: return "Antigravity CLI"
        case Theme.Brand.cursor: return "Cursor"
        case Theme.Brand.gemini: return "Gemini CLI"
        case Theme.Brand.grok: return "Grok"
        case Theme.Brand.kimi: return "Kimi"
        case Theme.Brand.dsh: return "DSH"
        case Theme.Brand.copilot: return "GitHub Copilot"
        case Theme.Brand.opencode: return "opencode"
        case Theme.Brand.pi: return "pi"
        default: return rawName
        }
    }

    private static func isOpenAIReasoningModel(_ stem: String) -> Bool {
        for p in ["o1", "o3", "o4"] where stem == p || stem.hasPrefix(p + "-") || stem.hasPrefix(p + ".") {
            return true
        }
        return false
    }

    private static func firstLetter(of text: String) -> String {
        text.first(where: { $0.isLetter || $0.isNumber }).map { String($0).uppercased() } ?? "?"
    }
}

/// Hosting software / engine that owns a coding Agent session (`orca`, `herdr`, `herdr-core`, `paseo`,
/// `t3code`, `cindy`, `tern`, `rex`, `botmux`, or a future custom host).
nonisolated enum HostingEngine: Equatable, Hashable, Sendable {
    case orca
    case herdr
    case herdrCore
    case paseo
    case t3code
    case cindy
    case tern
    case rex
    case botmux
    case custom(String)

    static let allKnown: [HostingEngine] = [
        .orca, .herdr, .herdrCore, .paseo, .t3code, .cindy, .tern, .rex, .botmux,
    ]

    init?(id raw: String?) {
        guard let trimmed = raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !trimmed.isEmpty else {
            return nil
        }
        switch trimmed {
        case "orca": self = .orca
        case "herdr": self = .herdr
        case "herdr-core": self = .herdrCore
        case "paseo": self = .paseo
        case "t3code": self = .t3code
        case "cindy": self = .cindy
        case "tern": self = .tern
        case "rex": self = .rex
        case "botmux": self = .botmux
        default: self = .custom(trimmed)
        }
    }

    /// Resolves the hosting engine from a session's `host`, known `spaceKind`, `paneID` prefix (`hostKind`),
    /// or runtime `sourceInstanceID`. Returns nil for unhosted/standalone sessions.
    static func of(_ session: Session) -> HostingEngine? {
        if let explicit = HostingEngine(id: session.host) {
            return explicit
        }
        if let space = HostingEngine(id: session.spaceKind), !space.isCustom {
            return space
        }
        if let paneHost = HostingEngine(id: session.hostKind) {
            return paneHost
        }
        if session.sourceKind == "runtime",
           let runtimeHost = HostingEngine(id: session.sourceInstanceID),
           !runtimeHost.isCustom {
            return runtimeHost
        }
        return nil
    }

    var isCustom: Bool {
        if case .custom = self { return true }
        return false
    }

    var id: String {
        switch self {
        case .orca: "orca"
        case .herdr: "herdr"
        case .herdrCore: "herdr-core"
        case .paseo: "paseo"
        case .t3code: "t3code"
        case .cindy: "cindy"
        case .tern: "tern"
        case .rex: "rex"
        case .botmux: "botmux"
        case .custom(let raw): raw
        }
    }

    var displayName: String {
        switch self {
        case .orca: "Orca"
        case .herdr: "herdr"
        case .herdrCore: "Herdr App"
        case .paseo: "Paseo"
        case .t3code: "T3 Code"
        case .cindy: "Cindy"
        case .tern: "Tern"
        case .rex: "Rex"
        case .botmux: "botmux"
        case .custom(let raw): raw
        }
    }

    var letter: String {
        displayName.first(where: { $0.isLetter || $0.isNumber }).map { String($0).uppercased() } ?? "?"
    }

    var badgeColor: Color {
        switch self {
        case .orca: EngineBadgeTokens.orca
        case .herdr: EngineBadgeTokens.herdr
        case .herdrCore: EngineBadgeTokens.herdrCore
        case .paseo: EngineBadgeTokens.paseo
        case .t3code: EngineBadgeTokens.t3code
        case .cindy: EngineBadgeTokens.cindy
        case .tern: EngineBadgeTokens.tern
        case .rex: EngineBadgeTokens.rex
        case .botmux: EngineBadgeTokens.botmux
        case .custom: EngineBadgeTokens.custom
        }
    }
}

/// Pure view model for `CodingAgentAvatar`, combining the Agent/fallback identity and optional hosting engine.
nonisolated struct CodingAgentAvatarModel: Equatable, Sendable {
    var identity: CodingAgentIdentity
    var engine: HostingEngine?

    init(identity: CodingAgentIdentity, engine: HostingEngine?) {
        self.identity = identity
        self.engine = engine
    }

    init(_ session: Session, showEngineBadge: Bool = true) {
        self.identity = CodingAgentIdentity(session)
        self.engine = showEngineBadge ? HostingEngine.of(session) : nil
    }

    /// Accessible name combining Agent and hosting engine (e.g. "Claude Code · Orca").
    var spokenLabel: String {
        if let engine {
            return "\(identity.name) · \(engine.displayName)"
        }
        return identity.name
    }
}

/// Device-local presentation preferences for `CodingAgentAvatar` (`Settings › Appearance`).
nonisolated enum AgentIconPrefs {
    enum Backdrop: String, CaseIterable, Identifiable, Equatable, Sendable {
        case none
        case circle
        var id: String { rawValue }

        var title: String {
            switch self {
            case .none: String(localized: "Bare")
            case .circle: String(localized: "Circle")
            }
        }
    }

    static let backdropKey = "persona.agentIconBackdrop"
    static let showEngineBadgeKey = "persona.agentEngineBadge"
}

/// Reusable bare colored coding Agent mark with a bold cutout hosting-engine corner badge:
/// - Main icon: bare Agent brand mark (colored for Claude/TRAE/Antigravity/Gemini/DeepSeek, foreground-adaptive for monochrome brands, or a compact monogram tile fallback), or inside a circular card disc when opted in (`AgentIconPrefs.Backdrop.circle`).
/// - Bottom-trailing corner: bold full-bleed official hosting-engine mark (`HostingEngineBadge`) with a surface-matched cutout halo.
/// - Top-trailing corner: optional live `StatusDot`, kept separate from the icon's accessibility element so VoiceOver announces both.
struct CodingAgentAvatar: View {
    struct Status: Equatable {
        var state: AgentState
        var size: CGFloat
        var waiting: Bool
        var justFinished: Bool
        /// Its view's phase is error (docs/protocol/agent-states.md "Five phases"): a red dot.
        var error = false
    }

    var model: CodingAgentAvatarModel
    var side: CGFloat = Theme.Size.iconL
    var ringColor: Color = Theme.card
    var status: Status? = nil
    var decorative = false
    var backdropOverride: AgentIconPrefs.Backdrop? = nil
    var engineBadgeOverride: Bool? = nil

    @StoredValue(AgentIconPrefs.backdropKey) private var backdropRaw = AgentIconPrefs.Backdrop.none.rawValue
    @StoredValue(AgentIconPrefs.showEngineBadgeKey) private var engineBadgePref = true

    init(
        session: Session,
        side: CGFloat = Theme.Size.iconL,
        ringColor: Color = Theme.card,
        status: Status? = nil,
        showEngineBadge: Bool = true,
        decorative: Bool = false,
        backdropOverride: AgentIconPrefs.Backdrop? = nil,
        engineBadgeOverride: Bool? = nil
    ) {
        self.model = CodingAgentAvatarModel(session, showEngineBadge: showEngineBadge)
        self.side = side
        self.ringColor = ringColor
        self.status = status
        self.decorative = decorative
        self.backdropOverride = backdropOverride
        self.engineBadgeOverride = engineBadgeOverride
    }

    init(
        model: CodingAgentAvatarModel,
        side: CGFloat = Theme.Size.iconL,
        ringColor: Color = Theme.card,
        status: Status? = nil,
        decorative: Bool = false,
        backdropOverride: AgentIconPrefs.Backdrop? = nil,
        engineBadgeOverride: Bool? = nil
    ) {
        self.model = model
        self.side = side
        self.ringColor = ringColor
        self.status = status
        self.decorative = decorative
        self.backdropOverride = backdropOverride
        self.engineBadgeOverride = engineBadgeOverride
    }

    private var effectiveBackdrop: AgentIconPrefs.Backdrop {
        backdropOverride ?? AgentIconPrefs.Backdrop(rawValue: backdropRaw) ?? .none
    }

    private var effectiveEngine: HostingEngine? {
        (engineBadgeOverride ?? engineBadgePref) ? model.engine : nil
    }

    static func markSide(for side: CGFloat) -> CGFloat {
        let ratio = side >= Theme.Size.avatar ? EngineBadgeTokens.largeMarkRatio : EngineBadgeTokens.markRatio
        return side * ratio
    }

    static func badgeSide(for side: CGFloat) -> CGFloat {
        min(EngineBadgeTokens.badgeMaxSide, max(EngineBadgeTokens.badgeMinSide, side * EngineBadgeTokens.badgeRatio))
    }

    static func badgeOffset(for side: CGFloat) -> CGFloat {
        side <= Theme.Size.iconXS ? EngineBadgeTokens.compactCornerOffset : EngineBadgeTokens.cornerOffset
    }

    var body: some View {
        let usesCircle = effectiveBackdrop == .circle
        let rawMarkSide = Self.markSide(for: side)
        let glyphSide = usesCircle ? rawMarkSide * 0.72 : rawMarkSide
        let tileSide = glyphSide * 0.92
        let badgeOffset = Self.badgeOffset(for: side)
        ZStack {
            if usesCircle {
                Circle()
                    .fill(Theme.card)
                    .overlay(Circle().strokeBorder(Theme.cardStroke, lineWidth: Theme.Size.hairline))
            }
            if let brand = model.identity.brand {
                BrandMark(brand, side: glyphSide)
                    .foregroundStyle(.primary)
            } else {
                Text(model.identity.letter)
                    .font(side >= Theme.Size.wellXS ? Theme.Font.secondaryStrong : Theme.Font.labelHeavy)
                    .minimumScaleFactor(0.5)
                    .lineLimit(1)
                    .foregroundStyle(.secondary)
                    .dynamicTypeSize(...DynamicTypeSize.xLarge)
                    .scaledFrame(width: tileSide, height: tileSide)
                    .background(
                        usesCircle ? Color.clear : Theme.Fill.chip,
                        in: RoundedRectangle(cornerRadius: Theme.Radius.thumbnail, style: .continuous)
                    )
            }
        }
        .scaledFrame(width: side, height: side)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(effectiveEngine == nil ? model.identity.name : model.spokenLabel)
        .accessibilityHidden(decorative)
        .accessibilityIdentifier("agent.mark")
        .overlay(alignment: .topTrailing) {
            if let status {
                StatusDot(state: status.state, size: status.size, waiting: status.waiting, justFinished: status.justFinished, error: status.error)
                    .padding(Theme.Size.rule)
                    .background(ringColor, in: Circle())
                    .offset(x: EngineBadgeTokens.cornerOffset, y: -EngineBadgeTokens.cornerOffset)
                    .accessibilityHidden(decorative)
            }
        }
        .overlay(alignment: .bottomTrailing) {
            if let engine = effectiveEngine {
                HostingEngineBadge(engine: engine, side: Self.badgeSide(for: side), ringColor: ringColor)
                    .offset(x: badgeOffset, y: badgeOffset)
            }
        }
    }
}

/// Compact bold full-bleed hosting-engine mark with a surface-matched cutout halo (no solid circle disc).
struct HostingEngineBadge: View {
    var engine: HostingEngine
    var side: CGFloat = Theme.Size.markXS
    var ringColor: Color = Theme.card

    var body: some View {
        engineGlyph
            .scaledFrame(width: side, height: side)
            .accessibilityHidden(true)
    }

    private var cutoutWidth: CGFloat {
        max(Theme.Size.lineMedium, side * EngineBadgeTokens.cutoutFactor)
    }

    private var strokeStyle: StrokeStyle {
        StrokeStyle(
            lineWidth: max(Theme.Size.line, side * EngineBadgeTokens.strokeFactor),
            lineCap: .round,
            lineJoin: .round
        )
    }

    private var cutoutStrokeStyle: StrokeStyle {
        StrokeStyle(
            lineWidth: max(Theme.Size.line, side * EngineBadgeTokens.strokeFactor) + cutoutWidth * 2,
            lineCap: .round,
            lineJoin: .round
        )
    }

    private func cutoutFilled<S: Shape>(_ shape: S) -> some View {
        ZStack {
            shape.stroke(ringColor, style: StrokeStyle(lineWidth: cutoutWidth * 2, lineCap: .round, lineJoin: .round))
            shape.fill(engine.badgeColor)
        }
    }

    private func cutoutStroked<S: Shape>(_ shape: S) -> some View {
        ZStack {
            shape.stroke(ringColor, style: cutoutStrokeStyle)
            shape.stroke(engine.badgeColor, style: strokeStyle)
        }
    }

    @ViewBuilder private var engineGlyph: some View {
        switch engine {
        case .orca:
            cutoutFilled(OrcaGlyph())
        case .herdr:
            cutoutFilled(HerdrGlyph())
        case .herdrCore:
            cutoutFilled(HerdrAppGlyph())
        case .paseo:
            cutoutStroked(PaseoGlyph())
        case .t3code:
            cutoutFilled(T3CodeGlyph())
        case .cindy:
            cutoutFilled(CindyGlyph())
        case .tern:
            cutoutFilled(TernGlyph())
        case .rex:
            cutoutFilled(RexGlyph())
        case .botmux:
            ZStack {
                BotmuxLinksShape().stroke(ringColor, style: cutoutStrokeStyle)
                BotmuxNodesShape().stroke(ringColor, style: StrokeStyle(lineWidth: cutoutWidth * 2, lineCap: .round, lineJoin: .round))
                BotmuxLinksShape().stroke(engine.badgeColor, style: strokeStyle)
                BotmuxNodesShape().fill(engine.badgeColor)
            }
        case .custom:
            let label = Text(engine.letter)
                .font(Theme.Font.labelHeavy)
                .minimumScaleFactor(0.4)
                .lineLimit(1)
                .dynamicTypeSize(...DynamicTypeSize.large)
            let d = cutoutWidth
            ZStack {
                ForEach(0..<8, id: \.self) { index in
                    let angle = Double(index) * (.pi / 4.0)
                    label
                        .foregroundStyle(ringColor)
                        .offset(x: cos(angle) * d, y: sin(angle) * d)
                        .accessibilityHidden(true)
                }
                label.foregroundStyle(engine.badgeColor)
            }
        }
    }
}

// MARK: - Hosting engine pure vector Shapes (zero GeometryReader; normalized to 16x16 / official proportions)

/// Official Orca sweeping silhouette (`stablyai/orca` `docs/site/public/docs/logo.svg`, normalized into 16x16).
private nonisolated struct OrcaGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let sx = min(rect.width, rect.height) / 319.0
        let sy = sx
        let yOff = rect.minY + (rect.height - 203.0 * sy) / 2.0
        let xOff = rect.minX + (rect.width - 319.0 * sx) / 2.0
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint {
            CGPoint(x: xOff + (x - 6.67) * sx, y: yOff + (y - 70.67) * sy)
        }
        return Path { p in
            // Upper sweeping fin + head wedge
            p.move(to: pt(177.81, 248.33))
            p.addCurve(to: pt(227.32, 172.67), control1: pt(201.63, 207.03), control2: pt(218.35, 181.48))
            p.addCurve(to: pt(247.40, 160.12), control1: pt(234.14, 165.97), control2: pt(237.40, 163.93))
            p.addCurve(to: pt(319.77, 122.88), control1: pt(281.98, 146.96), control2: pt(308.45, 133.33))
            p.addCurve(to: pt(296.33, 112.92), control1: pt(329.40, 113.99), control2: pt(329.11, 113.87))
            p.addCurve(to: pt(234.16, 124.24), control1: pt(260.61, 111.88), control2: pt(252.60, 113.34))
            p.addCurve(to: pt(191.41, 173.71), control1: pt(217.44, 134.12), control2: pt(199.96, 154.35))
            p.addCurve(to: pt(163.45, 261.62), control1: pt(188.84, 179.54), control2: pt(176.60, 218.02))
            p.addCurve(to: pt(162.58, 273.33), control1: pt(160.59, 271.10), control2: pt(160.42, 273.33))
            p.addCurve(to: pt(177.81, 248.33), control1: pt(163.03, 273.33), control2: pt(169.88, 262.08))
            p.closeSubpath()

            // Left fluke / lower sweep
            p.move(to: pt(112.67, 240.01))
            p.addCurve(to: pt(156.00, 231.18), control1: pt(128.00, 237.00), control2: pt(156.00, 232.00))
            p.addCurve(to: pt(181.92, 143.33), control1: pt(159.00, 222.00), control2: pt(173.00, 174.57))
            p.addCurve(to: pt(198.82, 70.67), control1: pt(195.00, 97.00), control2: pt(201.92, 70.67))
            p.addCurve(to: pt(182.10, 122.67), control1: pt(196.97, 70.67), control2: pt(194.75, 77.58))
            p.addCurve(to: pt(155.25, 202.39), control1: pt(160.31, 200.33), control2: pt(161.29, 197.41))
            p.addCurve(to: pt(119.14, 220.12), control1: pt(147.66, 208.65), control2: pt(130.21, 217.22))
            p.addCurve(to: pt(66.02, 218.10), control1: pt(102.05, 224.61), control2: pt(85.73, 223.99))
            p.addCurve(to: pt(32.38, 216.20), control1: pt(47.46, 212.56), control2: pt(42.88, 212.30))
            p.addCurve(to: pt(15.67, 228.19), control1: pt(26.51, 218.38), control2: pt(22.52, 221.24))
            p.addCurve(to: pt(6.67, 239.32), control1: pt(10.72, 233.21), control2: pt(6.67, 238.22))
            p.addCurve(to: pt(53.00, 241.29), control1: pt(6.67, 241.08), control2: pt(12.59, 241.33))
            p.addCurve(to: pt(112.67, 240.01), control1: pt(78.48, 241.26), control2: pt(105.33, 240.69))
            p.closeSubpath()

            // Dorsal eye / splash oval
            p.addEllipse(in: CGRect(
                x: xOff + (220.0 - 6.67) * sx,
                y: yOff + (90.0 - 70.67) * sy,
                width: 45.0 * sx,
                height: 17.5 * sy
            ))
        }
    }
}

private nonisolated struct HerdrGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        return Path { p in
            p.addRect(CGRect(x: 2.5 * s, y: 2.0 * s, width: 3.0 * s, height: 12.0 * s))
            p.addRect(CGRect(x: 10.5 * s, y: 2.0 * s, width: 3.0 * s, height: 12.0 * s))
            p.addRect(CGRect(x: 5.5 * s, y: 6.7 * s, width: 5.0 * s, height: 2.6 * s))
        }
    }
}

private nonisolated struct HerdrAppGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        return Path { p in
            p.addRoundedRect(in: CGRect(x: 1.4 * s, y: 2.4 * s, width: 5.2 * s, height: 11.2 * s), cornerSize: CGSize(width: 1.4 * s, height: 1.4 * s))
            p.addRoundedRect(in: CGRect(x: 8.4 * s, y: 2.4 * s, width: 6.2 * s, height: 11.2 * s), cornerSize: CGSize(width: 1.4 * s, height: 1.4 * s))
        }
    }
}

/// Official Paseo ribbon loop (`getpaseo/paseo` `assets/brand/marks/paseo-green.svg`).
private nonisolated struct PaseoGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 580.0
        let xOff = rect.minX - 60.0 * s
        let yOff = rect.minY - 60.0 * s
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: xOff + x * s, y: yOff + y * s) }
        return Path { p in
            p.move(to: pt(456.84, 526.11))
            p.addCurve(to: pt(584.63, 356.15), control1: pt(515.0, 480.0), control2: pt(585.0, 405.0))
            p.addCurve(to: pt(515.0, 340.0), control1: pt(583.0, 324.0), control2: pt(550.0, 315.0))
            p.addCurve(to: pt(339.47, 541.02), control1: pt(470.0, 375.0), control2: pt(395.0, 475.0))
            p.addCurve(to: pt(140.0, 534.0), control1: pt(280.0, 595.0), control2: pt(190.0, 605.0))
            p.addCurve(to: pt(180.0, 343.0), control1: pt(100.0, 475.0), control2: pt(112.0, 375.0))
            p.addCurve(to: pt(315.96, 398.78), control1: pt(245.0, 312.0), control2: pt(316.0, 350.0))
            p.addCurve(to: pt(230.0, 426.0), control1: pt(316.0, 445.0), control2: pt(270.0, 462.0))
            p.addCurve(to: pt(160.0, 188.0), control1: pt(180.0, 370.0), control2: pt(150.0, 265.0))
            p.addCurve(to: pt(310.0, 129.0), control1: pt(172.0, 115.0), control2: pt(240.0, 98.0))
            p.addCurve(to: pt(454.0, 344.0), control1: pt(380.0, 165.0), control2: pt(454.0, 255.0))
            p.addCurve(to: pt(402.0, 469.0), control1: pt(454.0, 395.0), control2: pt(435.0, 432.0))
        }
    }
}

/// Official bold geometric T3 (`pingdotgg/t3code` `assets/prod/logo.svg`).
private nonisolated struct T3CodeGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 110.0
        let xOff = rect.minX - 8.0 * s
        let yOff = rect.minY + (rect.height - 92.0 * s) / 2.0 - 18.0 * s
        func pt(_ x: CGFloat, _ y: CGFloat) -> CGPoint { CGPoint(x: xOff + x * s, y: yOff + y * s) }
        return Path { p in
            // Bold T
            p.move(to: pt(33.45, 93))
            p.addLine(to: pt(33.45, 47.56))
            p.addLine(to: pt(15.53, 47.56))
            p.addLine(to: pt(15.53, 37))
            p.addLine(to: pt(64.33, 37))
            p.addLine(to: pt(64.33, 47.56))
            p.addLine(to: pt(46.41, 47.56))
            p.addLine(to: pt(46.41, 93))
            p.closeSubpath()
            // Bold 3
            p.move(to: pt(86.73, 93.96))
            p.addCurve(to: pt(65.37, 87.96), control1: pt(78.97, 93.96), control2: pt(71.29, 91.37))
            p.addLine(to: pt(70.41, 78.04))
            p.addCurve(to: pt(86.41, 83.08), control1: pt(75.02, 80.81), control2: pt(80.67, 83.08))
            p.addCurve(to: pt(96.89, 75.88), control1: pt(94.09, 82.44), control2: pt(96.89, 79.88))
            p.addCurve(to: pt(86.41, 69), control1: pt(96.06, 72.07), control2: pt(92.75, 69.61))
            p.addLine(to: pt(80.49, 69))
            p.addLine(to: pt(80.49, 60.44))
            p.addLine(to: pt(96.09, 42.76))
            p.addLine(to: pt(97.53, 47.4))
            p.addLine(to: pt(68.17, 47.4))
            p.addLine(to: pt(68.17, 37))
            p.addLine(to: pt(107.37, 37))
            p.addLine(to: pt(107.37, 45.4))
            p.addLine(to: pt(91.85, 63.08))
            p.addLine(to: pt(85.29, 59.32))
            p.addLine(to: pt(89.05, 59.32))
            p.addCurve(to: pt(109.93, 75.88), control1: pt(101.13, 60.87), control2: pt(109.93, 67.05))
            p.addCurve(to: pt(86.73, 93.96), control1: pt(109.09, 87.48), control2: pt(99.85, 93.96))
            p.closeSubpath()
        }
    }
}

private nonisolated struct CindyGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        return Path { p in
            p.addArc(center: CGPoint(x: 7.4 * s, y: 8 * s), radius: 5.4 * s,
                     startAngle: .degrees(45), endAngle: .degrees(315), clockwise: false)
            p.addArc(center: CGPoint(x: 7.4 * s, y: 8 * s), radius: 2.7 * s,
                     startAngle: .degrees(315), endAngle: .degrees(45), clockwise: true)
            p.closeSubpath()
            let r = 2.0 * s
            p.addEllipse(in: CGRect(x: 12.7 * s - r, y: 8 * s - r, width: r * 2, height: r * 2))
        }
    }
}

private nonisolated struct TernGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        return Path { p in
            p.move(to: CGPoint(x: 1.4 * s, y: 4.2 * s))
            p.addLine(to: CGPoint(x: 8.0 * s, y: 10.6 * s))
            p.addLine(to: CGPoint(x: 14.6 * s, y: 4.2 * s))
            p.addLine(to: CGPoint(x: 16.0 * s, y: 5.8 * s))
            p.addLine(to: CGPoint(x: 8.0 * s, y: 13.5 * s))
            p.addLine(to: CGPoint(x: 0.0 * s, y: 5.8 * s))
            p.closeSubpath()
        }
    }
}

private nonisolated struct RexGlyph: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        return Path { p in
            p.move(to: CGPoint(x: 1.5 * s, y: 13.0 * s))
            p.addLine(to: CGPoint(x: 3.2 * s, y: 3.6 * s))
            p.addLine(to: CGPoint(x: 8.0 * s, y: 7.4 * s))
            p.addLine(to: CGPoint(x: 12.8 * s, y: 3.6 * s))
            p.addLine(to: CGPoint(x: 14.5 * s, y: 13.0 * s))
            p.closeSubpath()
        }
    }
}

private nonisolated struct BotmuxLinksShape: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        return Path { p in
            p.move(to: CGPoint(x: 3.6 * s, y: 4.2 * s))
            p.addLine(to: CGPoint(x: 12.2 * s, y: 8.0 * s))
            p.addLine(to: CGPoint(x: 3.6 * s, y: 11.8 * s))
        }
    }
}

private nonisolated struct BotmuxNodesShape: Shape {
    func path(in rect: CGRect) -> Path {
        let s = min(rect.width, rect.height) / 16
        let rSmall = 2.1 * s
        let rLarge = 2.2 * s
        return Path { p in
            p.addEllipse(in: CGRect(x: 3.5 * s - rSmall, y: 4.2 * s - rSmall, width: rSmall * 2, height: rSmall * 2))
            p.addEllipse(in: CGRect(x: 3.5 * s - rSmall, y: 11.8 * s - rSmall, width: rSmall * 2, height: rSmall * 2))
            p.addEllipse(in: CGRect(x: 12.5 * s - rLarge, y: 8.0 * s - rLarge, width: rLarge * 2, height: rLarge * 2))
        }
    }
}

extension CodingAgentAvatar.Status {
    /// A session's corner dot, read off its five-phase view (`Session.agentView`), as `StatusDot(session:)` does.
    init(session: Session, size: CGFloat, muted: Bool) {
        let view = session.agentView(muted: muted)
        self.init(state: view.legacyState, size: size, waiting: session.waitsInBackground,
                  justFinished: session.showsJustFinished(muted: muted), error: view.phase == .error)
    }
}

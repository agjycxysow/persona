import SwiftUI

/// Color and proportional layout tokens for `CodingAgentAvatar` and `HostingEngineBadge`
/// (docs/design/DESIGN_SYSTEM.md "Chips, badges, avatars, marks").
/// Every badge color pairs light/dark high-contrast tones for bare cutout glyphs against `Theme.card` / `Theme.pageBackground`,
/// matching the web `--engine-*` palette.
nonisolated enum EngineBadgeTokens {
    static let orca = Color(light: 0x1D68F0, dark: 0x3898FF)
    static let herdr = Color(light: 0x4338CA, dark: 0x818CF8)
    static let herdrCore = Color(light: 0x3730A3, dark: 0x818CF8)
    static let paseo = Color(light: 0x20744A, dark: 0x34D399)
    static let t3code = Color(light: 0x18181B, dark: 0xF3F4F6)
    static let cindy = Color(light: 0xBE185D, dark: 0xF472B6)
    static let tern = Color(light: 0x0369A1, dark: 0x38BDF8)
    static let rex = Color(light: 0xB45309, dark: 0xFBBF24)
    static let botmux = Color(light: 0x0E7490, dark: 0x22D3EE)
    static let custom = Color(light: 0x52525B, dark: 0xA1A1AA)

    /// Share of the avatar frame occupied by the centered bare Agent mark at standard sizes.
    static let markRatio: CGFloat = 0.92
    /// Share of the avatar frame occupied by the centered bare Agent mark at contact-avatar scale (`Theme.Size.avatar`+).
    static let largeMarkRatio: CGFloat = 0.84
    /// Share of the avatar frame occupied by the bottom-trailing hosting engine cutout badge.
    static let badgeRatio: CGFloat = 0.48
    /// Minimum point size for the hosting engine cutout badge before Dynamic Type scaling.
    static let badgeMinSide: CGFloat = 8
    /// Maximum point size for the hosting engine cutout badge before Dynamic Type scaling.
    static let badgeMaxSide: CGFloat = 16
    /// Outward corner overhang for the bottom-trailing engine badge (kept clear of the top-trailing status dot).
    static let cornerOffset: CGFloat = 2.5
    /// Tighter corner overhang for compact avatars (`Theme.Size.iconXS` and smaller).
    static let compactCornerOffset: CGFloat = 1.5
    /// Cutout halo stroke width factor (fraction of badge side) separating the engine mark from the Agent mark beneath it.
    static let cutoutFactor: CGFloat = 0.24
    /// Stroke scale for stroked vector glyphs (Paseo ribbon loop, Tern wings, Botmux mux lines).
    static let strokeFactor: CGFloat = 0.14
}

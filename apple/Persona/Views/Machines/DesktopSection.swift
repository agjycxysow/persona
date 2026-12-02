import SwiftUI

/// Desktop on a Linux computer's page (#18142): its own desktop over VNC, through the same live screen and authorized
/// hub relay as a Mac's Screen Sharing, with none of the Mac's controls (no Cua Driver, unlock, displays or video). The
/// hub sends `desktop` only while its screen-share module is on; the node read the RFB handshake on its loopback, so
/// the VNC server's own sign-in still decides whether the picture opens.
struct DesktopSection: View {
    @Environment(AppModel.self) private var model
    let ref: MachineRef
    var desktop: MachineDesktop
    var online: Bool
    /// What the hub said since the page opened (newer than the machine list's).
    @State private var fresh: MachineDesktop?

    private var shown: MachineDesktop { fresh ?? desktop }
    private var entry: Entry { Self.entry(shown, online: online, screenModule: model.liveScreen != nil) }

    /// What the section offers: nothing (the module off, or offline), how to set a server up, or VNC.
    enum Entry: Equatable {
        case hidden
        case noServer
        case unsupported
        case vnc(port: Int)
    }

    /// The iOS visibility decision: VNC only for an online computer whose VNC answered while the live screen (the
    /// screen-share module) is on, and whose offered sign-in this app can do; a server offering only sign-ins it can't
    /// gets a line instead. An offline computer and a switched-off module show nothing.
    static func entry(_ d: MachineDesktop?, online: Bool, screenModule: Bool) -> Entry {
        guard screenModule, online, let d else { return .hidden }
        guard d.vnc else { return .noServer }
        guard d.signsIn else { return .unsupported }
        return .vnc(port: d.vncPort)
    }

    var body: some View {
        if entry != .hidden {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                Text("Desktop").font(Theme.Font.heading).padding(.horizontal, Theme.Space.xs)
                VStack(alignment: .leading, spacing: Theme.Space.s) {
                    switch entry {
                    case .vnc:
                        Text("See and control this computer's desktop through its VNC server. You sign in with that server's password.")
                            .font(Theme.Font.label).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                        Button {
                            model.liveScreen?.openVNC(ref, from: nil)
                        } label: {
                            Label("VNC", systemImage: Theme.Icon.screen).font(Theme.Font.labelStrong).lineLimit(1)
                        }
                        .themedButton(prominent: true)
                        .accessibilityIdentifier("desktop-vnc")
                    case .unsupported:
                        Text("This computer's VNC server asks for a sign-in method that isn't supported yet. Allow VNC password sign-in on it.")
                            .font(Theme.Font.label).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("desktop-unsupported")
                    case .noServer, .hidden:
                        Text("To see this computer's desktop here, run a VNC server on it, such as TigerVNC, listening on this computer only.")
                            .font(Theme.Font.label).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                            .accessibilityIdentifier("desktop-no-server")
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .card()
            }
            .task(id: online) { await refresh() }
        } else {
            EmptyView().task(id: online) { await refresh() }
        }
    }

    /// The node is asked again when the page opens, so a VNC server started since it connected shows up.
    private func refresh() async {
        guard online, model.liveScreen != nil, let api = model.api(ref.group) else { return }
        if let d = try? await api.desktop(machine: ref.id) { fresh = d }
    }
}

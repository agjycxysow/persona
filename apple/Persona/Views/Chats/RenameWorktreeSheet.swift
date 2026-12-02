import SwiftUI

/// A container has one display name; it never borrows an Agent's tab or conversation title.
struct RenameWorktreeSheet: View {
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    var workspace: HostWorkspace
    var renamed: () async -> Void
    @State private var name = ""
    @State private var busy = false
    @State private var failure: String?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    WorktreeInput(title: String(localized: "worktree.name", defaultValue: "Worktree name"), text: $name)
                        .accessibilityIdentifier("worktree.rename.name")
                }
                if let failure { Section { Text(failure).foregroundStyle(Theme.danger) } }
            }
            .themedPage()
            .navigationTitle(String(localized: "worktree.rename", defaultValue: "Rename Worktree…"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                SheetClose(disabled: busy) { dismiss() }
                SheetConfirm(id: "worktree.rename.save", name: String(localized: "Save"),
                             disabled: busy || name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty) {
                    Task { await save() }
                }
            }
            .disabled(busy)
        }
        .onAppear { name = workspace.title }
        .interactiveDismissDisabled(busy)
    }

    private func save() async {
        guard let api = model.api(workspace.group) else { return }
        busy = true
        defer { busy = false }
        do {
            try await api.nodeAction(machine: workspace.machineID, "worktree/rename",
                                     ["workspace_id": workspace.sourceID, "kind": workspace.source, "name": name])
            await renamed()
            dismiss()
        } catch { failure = error.shown ?? error.localizedDescription }
    }
}

nonisolated enum SessionRenameForm {
    /// Whether the Rename dialog merges into a single "Name" field (#13899, web `RenameDialog` with `use_herdr_tab_name` on).
    static func isUnified(_ session: Session, preferHerdrTabName: Bool) -> Bool {
        session.usesUnifiedHerdrRename(preferTab: preferHerdrTabName)
    }

    /// Only a Claude in a pane whose host renames its tabs (`HostAbilities.rename`: herdr, Orca, Tern, Rex; #17056) edits
    /// both a tab and the conversation. Other runtimes expose one name.
    static func showsTab(_ session: Session, abilities: HostAbilities) -> Bool {
        session.paneID != nil && abilities.rename && (session.agent ?? "claude") == "claude"
    }

    /// `showsTab` with what the pane's host last reported (`HostAbilityMemory`).
    static func showsTab(_ session: Session) -> Bool {
        showsTab(session, abilities: HostAbilityMemory.shared.abilities(for: session))
    }

    /// Single-field label used when `use_herdr_tab_name` merges the Rename dialog.
    static var unifiedField: String {
        String(localized: "Name")
    }

    /// Hint text used when `use_herdr_tab_name` merges the Rename dialog (mirrors web `rename_hint_unified`): the tab is
    /// renamed in the session's engine (#17056).
    static func unifiedNote(_ session: Session) -> String {
        String(localized: "Updates the \(session.engineName) tab and, where supported, the CLI session name.")
    }

    /// The tab field and the line under it name the engine that renames the tab: Tern and Rex their own words, any other
    /// its name ("Orca", "herdr", #17056).
    static func tabField(_ session: Session) -> String {
        switch session.hostKind {
        case "tern": String(localized: "Tab name (Tern tab)")
        case "rex": String(localized: "Tab name (Rex tab)")
        default: String(localized: "Tab name (\(session.engineName) tab)", comment: "The tab field of an Agent's rename: its terminal engine's name")
        }
    }

    static func tabNote(_ session: Session) -> String {
        switch session.hostKind {
        case "tern":
            String(localized: "The tab name syncs to Tern. The session name uses Claude's /rename, so claude --resume on the Mac shows it too.")
        case "rex":
            String(localized: "The tab name syncs to Rex. The session name uses Claude's /rename, so claude --resume on the Mac shows it too.")
        default:
            String(localized: "The tab name syncs to \(session.engineName). The session name uses Claude's /rename, so claude --resume on the Mac shows it too.")
        }
    }

    static func body(_ session: Session, tab: String, title: String, unified: Bool = false) -> APIClient.RenameBody {
        if unified {
            let next = tab.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !next.isEmpty, let currentTab = session.herdrTabName else {
                return APIClient.RenameBody(tabName: nil, title: nil)
            }
            let cli = (session.agent?.isEmpty == false ? session.agent : nil) ?? "claude"
            let syncTitle = cli == "claude" || cli == "codex"
            if next == currentTab && (!syncTitle || next == session.title) {
                return APIClient.RenameBody(tabName: nil, title: nil)
            }
            return APIClient.RenameBody(tabName: next, title: syncTitle ? next : nil)
        }
        return APIClient.RenameBody(tabName: showsTab(session) && tab != (session.slotName ?? "") ? tab : nil,
                                    title: title != session.title ? title : nil)
    }
}

nonisolated enum SpaceRenameForm {
    /// The line under a space's name says what else it renames: its engine's workspace (herdr's, an Orca worktree,
    /// #17056), or a Tern/Rex session (their spaces are sessions); nothing for a Paseo project, as on the web.
    static func note(_ group: SpaceGroup?) -> String? {
        let kind = group.flatMap(NodeMenu.host)
        switch kind ?? "" {
        case "tern": return String(localized: "Also renames this session in Tern.")
        case "rex": return String(localized: "Also renames this session in Rex.")
        case MachineEngine.paseo.rawValue: return nil
        default:
            let engine = Session.engineName(host: nil, spaceKind: kind)
            return String(localized: "Also renames this workspace in \(engine).")
        }
    }
}

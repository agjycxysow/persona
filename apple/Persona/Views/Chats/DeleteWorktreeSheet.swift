import SwiftUI
import PersonaWire

// Delete Worktree… for an Orca worktree (#17056, as the web and Android's #17683): the node previews what deleting
// would remove (`POST /api/v1/machines/{mid}/worktree/delete` with `preview`, docs/protocol/protocol.md "Orca worktree
// composer and removal"), the sheet shows it, and only then deletes it with the preview's token. Uncommitted changes go
// only when ticked, the branch only when asked. A deletion spends its confirmation as soon as it is sent, even when its
// answer is lost: from then on the only way on is Check Status, which asks with the same token and never deletes again.

// MARK: - The hub's answers

/// What deleting would remove: the worktree, its folder, its branch and how many files have uncommitted changes, and the
/// token that confirms exactly this.
nonisolated struct WorktreeDeletionPreview: Decodable, Sendable, Equatable {
    var workspaceID: String
    var kind: String
    var hostID: String
    var instanceID: String
    var path: String
    var branch: String?
    var dirty: Int?
    /// A folder workspace: only its entry goes, its directory and files stay.
    var folder: Bool?
    var closeOnly: Bool
    var previewToken: String

    enum CodingKeys: String, CodingKey {
        case kind, path, branch, dirty, folder
        case workspaceID = "workspace_id", hostID = "host_id", instanceID = "instance_id", closeOnly = "close_only", previewToken = "preview_token"
    }

    init(workspaceID: String, kind: String, hostID: String = "local", instanceID: String, path: String, branch: String?, dirty: Int?,
         folder: Bool?, closeOnly: Bool = false, previewToken: String) {
        self.workspaceID = workspaceID
        self.kind = kind
        self.hostID = hostID
        self.instanceID = instanceID
        self.path = path
        self.branch = branch
        self.dirty = dirty
        self.folder = folder
        self.closeOnly = closeOnly
        self.previewToken = previewToken
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        workspaceID = try c.decodeIfPresent(String.self, forKey: .workspaceID) ?? ""
        kind = try c.decodeIfPresent(String.self, forKey: .kind) ?? ""
        hostID = try c.decodeIfPresent(String.self, forKey: .hostID) ?? ""
        instanceID = try c.decodeIfPresent(String.self, forKey: .instanceID) ?? ""
        path = try c.decodeIfPresent(String.self, forKey: .path) ?? ""
        branch = try c.decodeIfPresent(String.self, forKey: .branch)
        dirty = try c.decodeIfPresent(Int.self, forKey: .dirty)
        folder = try c.decodeIfPresent(Bool.self, forKey: .folder)
        closeOnly = try c.decodeIfPresent(Bool.self, forKey: .closeOnly) ?? false
        previewToken = try c.decodeIfPresent(String.self, forKey: .previewToken) ?? ""
    }
}

/// One request on the route: a preview, a confirmation, or a check of a confirmation already sent.
nonisolated struct WorktreeDeletionRequest: Encodable, Sendable, Equatable {
    var workspaceID: String
    var kind: String
    var preview: Bool? = nil
    var previewToken: String? = nil
    var force: Bool? = nil
    var deleteBranch: Bool? = nil
    var reconcile: Bool? = nil

    enum CodingKeys: String, CodingKey {
        case kind, preview, force, reconcile
        case workspaceID = "workspace_id", previewToken = "preview_token", deleteBranch = "delete_branch"
    }
}

/// What a confirmation or a check found: only `removed` with state `removed` is done; `removing`, `unknown` and
/// `present` are not.
nonisolated struct WorktreeDeletionResult: Decodable, Sendable, Equatable {
    var workspaceID: String
    var removed: Bool
    var state: String

    enum CodingKeys: String, CodingKey { case removed, state, workspaceID = "workspace_id" }

    init(workspaceID: String, removed: Bool, state: String) {
        self.workspaceID = workspaceID
        self.removed = removed
        self.state = state
    }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        workspaceID = try c.decodeIfPresent(String.self, forKey: .workspaceID) ?? ""
        removed = try c.decodeIfPresent(Bool.self, forKey: .removed) ?? false
        state = try c.decodeIfPresent(String.self, forKey: .state) ?? ""
    }

    var done: Bool { removed && state == "removed" }
}

extension APIClient {
    /// `POST /api/v1/machines/{mid}/worktree/delete`. The node's checks and Orca's removal share one deadline (145 s,
    /// inside the hub's 150 s), so the confirmation waits a little longer than that.
    func worktreeDeletion<T: Decodable>(machine: String, _ body: WorktreeDeletionRequest, as: T.Type = T.self) async throws -> T {
        let timeout: TimeInterval = body.preview == true ? 60 : 160
        return try JSON.decoder.decode(T.self, from: await nodeAction(machine: machine, "worktree/delete", body, timeout: timeout))
    }
}

// MARK: - What is deleted

/// The Orca worktree a Delete Worktree… is for: the catalog row's exact identity on its computer, its folder and its
/// name. Folders and names are never identities; the workspace id is.
nonisolated struct WorktreeDeletionTarget: Identifiable, Equatable, Sendable {
    var machine: MachineRef
    var workspaceID: String
    var kind: String
    var cwd: String
    var name: String
    var id: String { machine.path + "/" + kind + ":" + workspaceID }

    init(machine: MachineRef, workspaceID: String, kind: String = MachineEngine.orca.rawValue, cwd: String, name: String) {
        self.machine = machine
        self.workspaceID = workspaceID
        self.kind = kind
        self.cwd = cwd
        self.name = name
    }

    init(_ w: HostWorkspace) {
        self.init(machine: w.machineRef, workspaceID: w.sourceID, kind: w.source, cwd: w.cwd, name: w.title)
    }

    /// Delete Worktree… is offered for an Orca worktree that is there to delete: online and available, not the main
    /// checkout, and with no worktree under it (the node refuses both).
    static func offered(_ w: HostWorkspace) -> Bool { w.source == MachineEngine.orca.rawValue }

    static func allowed(_ w: HostWorkspace, hasChildren: Bool) -> Bool {
        offered(w) && w.online && w.available && w.isMain != true && !hasChildren
    }
}

// MARK: - The sheet's logic

/// One worktree's previewed deletion (the web's and Android's `WorktreeMutation`): one exact target and one token.
@MainActor @Observable
final class WorktreeDeletion {
    struct Deps {
        var api: (String) -> APIClient?
        /// After it went: the catalog and the Agents list read again.
        var removed: () async -> Void
        var toast: (Toast) -> Void
    }

    enum Phase: Equatable { case idle, previewing, ready, deleting, checking, uncertain, removed }

    let target: WorktreeDeletionTarget
    @ObservationIgnored private let deps: Deps
    private(set) var phase: Phase = .idle
    private(set) var preview: WorktreeDeletionPreview?
    private(set) var error: String?
    /// A deletion was sent: from here it can only be checked, never sent again.
    private(set) var dispatched = false

    init(target: WorktreeDeletionTarget, deps: Deps) {
        self.target = target
        self.deps = deps
    }

    var busy: Bool { phase == .previewing || phase == .deleting || phase == .checking }

    /// The preview is of this very worktree on this computer's own Orca, and complete.
    nonisolated static func matches(_ info: WorktreeDeletionPreview, _ target: WorktreeDeletionTarget) -> Bool {
        info.workspaceID == target.workspaceID && info.kind == target.kind && info.hostID == "local" && !info.instanceID.isEmpty
            && !info.closeOnly && !info.previewToken.isEmpty && info.path == target.cwd && info.branch != nil && info.folder != nil
            && (info.dirty ?? -1) >= 0
    }

    /// Delete may be pressed: a fresh preview, nothing sent yet, and uncommitted changes discarded on purpose.
    func canRemove(discardChanges: Bool) -> Bool {
        guard phase == .ready, !dispatched, let info = preview else { return false }
        return info.folder == true || (info.dirty ?? 0) == 0 || discardChanges
    }

    /// Asks what deleting would remove; the sheet shows it before anything can be deleted.
    func review() async {
        guard !dispatched, !busy, phase != .removed else { return }
        guard let api = deps.api(target.machine.group) else {
            error = String(localized: "Not connected to the hub yet")
            return
        }
        phase = .previewing
        error = nil
        preview = nil
        do {
            let request = WorktreeDeletionRequest(workspaceID: target.workspaceID, kind: target.kind, preview: true)
            let info: WorktreeDeletionPreview = try await api.worktreeDeletion(machine: target.machine.id, request)
            guard Self.matches(info, target) else {
                phase = .idle
                error = String(localized: "The deletion preview does not match this worktree. Close and review it.")
                return
            }
            preview = info
            phase = .ready
        } catch {
            phase = .idle
            self.error = error.shown ?? error.localizedDescription
        }
    }

    /// Deletes what the preview showed. A folder's entry is only unregistered: neither choice applies to it.
    func remove(discardChanges: Bool, deleteBranch: Bool) async {
        guard canRemove(discardChanges: discardChanges), let info = preview, let api = deps.api(target.machine.group) else { return }
        let folder = info.folder == true, dirty = info.dirty ?? 0
        dispatched = true
        phase = .deleting
        error = nil
        WorktreeDeletions.shared.keep(self)
        let request = WorktreeDeletionRequest(workspaceID: target.workspaceID, kind: target.kind, previewToken: info.previewToken,
                                              force: !folder && dirty > 0 ? true : nil, deleteBranch: !folder && deleteBranch ? true : nil)
        await finish(request, api: api)
    }

    /// After an uncertain answer: asks with the same token whether the worktree went.
    func check() async {
        guard dispatched, phase == .uncertain, let info = preview, let api = deps.api(target.machine.group) else { return }
        phase = .checking
        error = nil
        await finish(WorktreeDeletionRequest(workspaceID: target.workspaceID, kind: target.kind, previewToken: info.previewToken,
                                             reconcile: true), api: api)
    }

    private func finish(_ request: WorktreeDeletionRequest, api: APIClient) async {
        do {
            let result: WorktreeDeletionResult = try await api.worktreeDeletion(machine: target.machine.id, request)
            if result.workspaceID == target.workspaceID, result.done {
                phase = .removed
                WorktreeDeletions.shared.forget(target)
                Haptics.success()
                deps.toast(Toast(String(localized: "Worktree removed"), style: .success))
                await deps.removed()
            } else {
                phase = .uncertain
            }
        } catch {
            // Whatever went wrong, the deletion may have run: only a check says.
            phase = .uncertain
            self.error = error.shown ?? error.localizedDescription
        }
    }
}

/// Deletions sent and not confirmed, by worktree: reopening Delete Worktree… on one shows its Check Status, never a
/// second deletion. In memory only; a confirmed one is dropped.
@MainActor final class WorktreeDeletions {
    static let shared = WorktreeDeletions()
    private var sent: [String: WorktreeDeletion] = [:]

    func keep(_ deletion: WorktreeDeletion) { sent[deletion.target.id] = deletion }
    func forget(_ target: WorktreeDeletionTarget) { sent[target.id] = nil }

    /// The deletion of `target` already sent, else a new one. A sent one is found by the worktree's identity alone
    /// (computer, host, workspace id): a rename or a moved folder seen since must not offer a second deletion.
    func deletion(_ target: WorktreeDeletionTarget, deps: WorktreeDeletion.Deps) -> WorktreeDeletion {
        sent[target.id] ?? WorktreeDeletion(target: target, deps: deps)
    }
}

// MARK: - The sheet

/// Presents Delete Worktree… for the Agents list; a removal reads the catalog and the Agents again.
struct DeleteWorktreePrompt: ViewModifier {
    @Environment(AppModel.self) private var model
    @Binding var target: WorktreeDeletionTarget?
    let catalog: WorkspaceCatalog

    func body(content: Content) -> some View {
        content.sheet(item: $target) { target in
            DeleteWorktreeSheet(target: target, computer: model.machine(target.machine)?.title ?? target.machine.id, deps: deps)
        }
    }

    private var deps: WorktreeDeletion.Deps {
        let model = model, catalog = catalog
        return WorktreeDeletion.Deps(
            api: { model.api($0) },
            removed: {
                await catalog.refresh(model.groupIDs) { model.api($0) }
                await model.refresh()
            },
            toast: { model.toast = $0 })
    }
}

/// Delete Worktree…: what it is and where, that its Agents and shells stop and its files go, the uncommitted changes to
/// discard on purpose, and whether its branch goes too; Delete in the bar. Once sent, the bar's button is Check Status.
struct DeleteWorktreeSheet: View {
    @Environment(\.dismiss) private var dismiss
    @State private var deletion: WorktreeDeletion
    @State private var discard = false
    @State private var deleteBranch = false
    /// The computer's name, for the line under the worktree's.
    var computer: String

    init(target: WorktreeDeletionTarget, computer: String, deps: WorktreeDeletion.Deps) {
        _deletion = State(initialValue: WorktreeDeletions.shared.deletion(target, deps: deps))
        self.computer = computer
    }

    private var folder: Bool { deletion.preview?.folder == true }

    var body: some View {
        NavigationStack {
            form
                .themedPage()
                .navigationTitle(folder ? String(localized: "Remove Folder Workspace") : String(localized: "Delete Worktree"))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    SheetClose(disabled: deletion.busy) { dismiss() }
                    ToolbarItem(placement: .confirmationAction) { confirm }
                }
        }
        .task { if !deletion.dispatched && deletion.preview == nil { await deletion.review() } }
        .onChange(of: deletion.phase) { _, phase in if phase == .removed { dismiss() } }
        .presentationDetents([.medium, .large])
        .interactiveDismissDisabled(deletion.busy)
    }

    @ViewBuilder private var confirm: some View {
        if deletion.busy {
            ProgressView()
        } else if deletion.dispatched {
            Button { Task { await deletion.check() } } label: { Text("Check Status") }
                .lineLimit(1)
                .disabled(deletion.phase != .uncertain)
                .accessibilityIdentifier("worktree.delete.check")
        } else if deletion.preview != nil {
            let ready = deletion.canRemove(discardChanges: discard)
            Button(role: .destructive) {
                Task { await deletion.remove(discardChanges: discard, deleteBranch: deleteBranch) }
            } label: {
                Text(folder ? String(localized: "Remove Entry") : String(localized: "Delete"))
                    .foregroundStyle(ready ? Theme.danger : Color.secondary)
            }
            .lineLimit(1)
            .disabled(!ready)
            .accessibilityIdentifier("worktree.delete.confirm")
        }
    }

    private var form: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: Theme.Space.xxs) {
                    Text(deletion.target.name).font(Theme.Font.heading).lineLimit(2)
                    Text(verbatim: "\(computer) · \(MachineEngine.displayName(deletion.target.kind))")
                        .font(Theme.Font.caption).foregroundStyle(.secondary).lineLimit(1)
                    Text(verbatim: deletion.preview?.path ?? deletion.target.cwd).font(Theme.Font.code).foregroundStyle(.secondary)
                        .lineLimit(3).textSelection(.enabled)
                }
                .accessibilityElement(children: .combine)
                if deletion.busy {
                    HStack(spacing: Theme.Space.s) {
                        ProgressView()
                        Text(progress).font(Theme.Font.secondary).foregroundStyle(.secondary)
                    }
                }
            }
            if let info = deletion.preview {
                consequences(info)
            }
            if let error = deletion.error {
                Section { Text(error).font(Theme.Font.secondary).foregroundStyle(Theme.danger).accessibilityIdentifier("worktree.delete.error") }
            }
            if deletion.phase == .uncertain {
                Section {
                    Text("Removal is not confirmed. This worktree stays here until its status is checked. No deletion will be sent again.")
                        .font(Theme.Font.secondary).foregroundStyle(Theme.cautionText)
                }
            }
            if deletion.preview == nil, !deletion.busy, !deletion.dispatched {
                Section {
                    Button { Task { await deletion.review() } } label: {
                        Label { Text("Review Again").lineLimit(1) } icon: { ThemedIcon(Theme.Icon.retry) }
                    }
                    .accessibilityIdentifier("worktree.delete.review")
                }
            }
        }
    }

    private var progress: String {
        switch deletion.phase {
        case .checking: String(localized: "Checking removal status…")
        case .deleting: String(localized: "Waiting for removal…")
        default: String(localized: "Reviewing the worktree…")
        }
    }

    @ViewBuilder private func consequences(_ info: WorktreeDeletionPreview) -> some View {
        let locked = deletion.busy || deletion.dispatched
        Section {
            Text("Running agents and shells in this worktree will stop.").font(Theme.Font.secondary)
            Text(folder ? String(localized: "Only the folder workspace entry is removed. Its directory and files are kept.")
                 : String(localized: "The checkout directory and its files will be deleted."))
                .font(Theme.Font.secondary)
        }
        if !folder {
            let dirty = info.dirty ?? 0
            if dirty > 0 {
                Section {
                    Text("\(dirty) files have uncommitted changes. Those changes will be lost.")
                        .font(Theme.Font.secondary).foregroundStyle(Theme.danger)
                    Toggle(isOn: $discard) { Text("Discard these uncommitted changes").font(Theme.Font.body) }
                        .disabled(locked)
                        .accessibilityIdentifier("worktree.delete.discard")
                }
            }
            Section {
                if let branch = info.branch, !branch.isEmpty {
                    Text(verbatim: branch).font(Theme.Font.code).foregroundStyle(.secondary).lineLimit(2)
                    Toggle(isOn: $deleteBranch) { Text("Also delete the local branch if merged").font(Theme.Font.body) }
                        .disabled(locked)
                        .accessibilityIdentifier("worktree.delete.branch")
                }
            } footer: {
                Text("The branch is kept by default. Unmerged branches are always kept.")
            }
        }
    }
}

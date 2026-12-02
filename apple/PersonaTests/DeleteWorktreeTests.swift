import Foundation
import Testing
@testable import Persona
import PersonaWire

/// Delete Worktree… for an Orca worktree (#17056, the web's and Android's #17683): preview first, uncommitted changes and
/// the branch only on purpose, and a deletion sent once, then only checked.
@MainActor struct DeleteWorktreeTests {
    private static let path = "/api/v1/machines/m/worktree/delete"
    private static let target = WorktreeDeletionTarget(machine: MachineRef(id: "m"), workspaceID: "wt-1", cwd: "/work/app-feature", name: "feature")
    private static let removed = Data(#"{"workspace_id":"wt-1","removed":true,"state":"removed"}"#.utf8)
    private static let removing = Data(#"{"workspace_id":"wt-1","removed":false,"state":"removing"}"#.utf8)

    private static func preview(dirty: Int = 0, folder: Bool = false, path: String = "/work/app-feature") -> String {
        #"{"workspace_id":"wt-1","kind":"orca","host_id":"local","instance_id":"rt-1","path":"\#(path)","branch":"feature/login","dirty":\#(dirty),"folder":\#(folder),"preview_token":"tok-1"}"#
    }

    private static func body(_ req: LocalRequest) throws -> [String: Any] {
        let data = try #require(req.body) // a #require inside another one does not expand
        return try #require(try JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    private final class Seen {
        var removed = 0
        var toasts = 0
    }

    private func deletion(_ hub: FakeHub, seen: Seen) -> WorktreeDeletion {
        WorktreeDeletion(target: Self.target, deps: .init(api: { _ in hub.client }, removed: { seen.removed += 1 }, toast: { _ in seen.toasts += 1 }))
    }

    private static let noDeps = WorktreeDeletion.Deps(api: { _ in nil }, removed: {}, toast: { _ in })

    @Test func previewThenDeleteWithTheDirtyFilesDiscardedOnPurpose() async throws {
        let hub = FakeHub()
        let dirty = Data(Self.preview(dirty: 3).utf8)
        hub.on("POST", Self.path) { req in
            let sent = try Self.body(req)
            if sent["preview"] as? Bool == true {
                #expect(sent["workspace_id"] as? String == "wt-1" && sent["kind"] as? String == "orca")
                return dirty
            }
            #expect(sent["preview_token"] as? String == "tok-1")
            #expect(sent["force"] as? Bool == true, "the previewed uncommitted changes, discarded on purpose")
            #expect(sent["delete_branch"] == nil, "the branch is kept unless asked")
            #expect(sent["reconcile"] == nil)
            return Self.removed
        }
        let seen = Seen()
        let model = deletion(hub, seen: seen)
        await model.review()
        #expect(model.phase == .ready && model.preview?.dirty == 3)
        #expect(!model.canRemove(discardChanges: false), "three files would be lost: not without the tick")
        await model.remove(discardChanges: false, deleteBranch: false)
        #expect(hub.sent("POST", Self.path).count == 1, "nothing sent without discarding the changes")
        #expect(model.canRemove(discardChanges: true))
        await model.remove(discardChanges: true, deleteBranch: false)
        #expect(model.phase == .removed && model.dispatched)
        #expect(seen.removed == 1 && seen.toasts == 1)
    }

    /// An answer that does not confirm the removal leaves only Check Status, with the same token, never a second deletion;
    /// reopening the sheet finds the same deletion.
    @Test func anUncertainDeletionIsOnlyCheckedWithTheSameToken() async throws {
        let hub = FakeHub()
        let clean = Data(Self.preview().utf8)
        hub.on("POST", Self.path) { req in
            let sent = try Self.body(req)
            if sent["preview"] as? Bool == true { return clean }
            return sent["reconcile"] as? Bool == true ? Self.removed : Self.removing
        }
        let seen = Seen()
        let model = deletion(hub, seen: seen)
        await model.review()
        await model.remove(discardChanges: false, deleteBranch: true)
        #expect(model.phase == .uncertain && model.dispatched)
        let confirm = try Self.body(hub.sent("POST", Self.path)[1])
        #expect(confirm["delete_branch"] as? Bool == true && confirm["force"] == nil, "nothing to discard, the branch as asked")
        #expect(WorktreeDeletions.shared.deletion(Self.target, deps: Self.noDeps) === model, "reopening finds the deletion already sent")
        var renamed = Self.target
        renamed.name = "feature-renamed"
        renamed.cwd = "/work/app-moved"
        #expect(WorktreeDeletions.shared.deletion(renamed, deps: Self.noDeps) === model, "found by identity, not by name or folder")
        var other = Self.target
        other.workspaceID = "wt-2"
        #expect(WorktreeDeletions.shared.deletion(other, deps: Self.noDeps) !== model, "another worktree is not this deletion")

        await model.remove(discardChanges: false, deleteBranch: true)
        #expect(hub.sent("POST", Self.path).count == 2, "a sent deletion is never sent again")
        await model.check()
        let check = try Self.body(hub.sent("POST", Self.path)[2])
        #expect(check["reconcile"] as? Bool == true && check["preview_token"] as? String == "tok-1")
        #expect(check["force"] == nil && check["delete_branch"] == nil)
        #expect(model.phase == .removed && seen.removed == 1)
        #expect(WorktreeDeletions.shared.deletion(Self.target, deps: Self.noDeps) !== model, "a confirmed one is forgotten")
    }

    /// A failure after sending may still have removed it: only a check says.
    @Test func aFailedConfirmationIsUncertainNotRetried() async throws {
        let hub = FakeHub()
        let clean = Data(Self.preview().utf8)
        hub.on("POST", Self.path) { req in
            if try Self.body(req)["preview"] as? Bool == true { return clean }
            throw APIError(status: 504, message: "timed out")
        }
        let model = deletion(hub, seen: Seen())
        await model.review()
        await model.remove(discardChanges: false, deleteBranch: false)
        #expect(model.phase == .uncertain && model.dispatched && model.error != nil)
        WorktreeDeletions.shared.forget(Self.target)
    }

    /// A preview of another folder (or an incomplete one) is not this worktree: nothing can be deleted from it.
    @Test func aPreviewThatDoesNotMatchIsRefused() async throws {
        let hub = FakeHub()
        hub.on("POST", Self.path, json: Self.preview(path: "/work/somewhere-else"))
        let model = deletion(hub, seen: Seen())
        await model.review()
        #expect(model.phase == .idle && model.preview == nil && model.error != nil)
        #expect(!model.canRemove(discardChanges: true))
        let info = try JSON.decoder.decode(WorktreeDeletionPreview.self, from: Data(Self.preview().utf8))
        #expect(WorktreeDeletion.matches(info, Self.target))
        var closeOnly = info
        closeOnly.closeOnly = true
        #expect(!WorktreeDeletion.matches(closeOnly, Self.target))
        var remote = info
        remote.hostID = "ssh-1"
        #expect(!WorktreeDeletion.matches(remote, Self.target))
    }

    /// Offered for Orca worktrees; never the main checkout, a parent of other worktrees, or one that is away.
    @Test func whoMayBeDeleted() {
        let w = HostWorkspace(machineID: "m", source: "orca", sourceID: "wt-1", title: "feature", cwd: "/work/app-feature")
        #expect(WorktreeDeletionTarget.offered(w) && WorktreeDeletionTarget.allowed(w, hasChildren: false))
        #expect(!WorktreeDeletionTarget.allowed(w, hasChildren: true))
        var main = w
        main.isMain = true
        #expect(!WorktreeDeletionTarget.allowed(main, hasChildren: false))
        var away = w
        away.online = false
        #expect(!WorktreeDeletionTarget.allowed(away, hasChildren: false))
        let paseo = HostWorkspace(machineID: "m", source: "paseo", sourceID: "p", title: "p", cwd: "/work/p")
        #expect(!WorktreeDeletionTarget.offered(paseo))
        #expect(WorktreeDeletionTarget(w) == Self.target)
        #expect(WorktreeSidebarMenu.Command.allCases.contains(.delete))
    }
}
